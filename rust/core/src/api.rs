// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//! NFC Core API.

use crate::actor::Command;
use crate::error::NfcError;
use crate::framework::{Callbacks, Notifier};
use tokio::runtime::Runtime;
use tokio::sync::{mpsc, oneshot};

use crate::config::Config;
use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;

const DEFAULT_ISO_DEP_MAX_TRANSCEIVE_LENGTH: u16 = 261;

/// The NFC Stack instance.
pub struct NfcStack {
    runtime: Runtime,
    command_sender: mpsc::Sender<Command>,
    /// The configuration for the NFC stack.
    config: Config,
}

impl NfcStack {
    /// Creates a new NfcStack instance, optionally using a provided HAL and callbacks.
    pub fn new(
        hal: Option<Strong<dyn INfcAsync<Tokio>>>,
        callbacks: Option<Box<dyn Callbacks + Send + Sync>>,
    ) -> Result<Self, NfcError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .enable_all()
            .build()
            .map_err(NfcError::RuntimeError)?;

        let (tx, rx) = mpsc::channel(32);
        let (event_tx, event_rx) = mpsc::unbounded_channel();

        let nfc_hal = match hal {
            Some(hal) => hal,
            None => rt.block_on(crate::hal::connect_nfc_hal())?,
        };

        let config = rt.block_on(async { Config::load(&*nfc_hal).await });

        let actor = crate::actor::Actor::new(nfc_hal, rx, event_tx);
        rt.spawn(actor.run());

        if let Some(callbacks) = callbacks {
            let mut notifier = Notifier::new(callbacks, event_rx);
            if let Some(cfg) = config.get_bytes("NFA_PROPRIETARY_CFG") {
                notifier.set_proprietary_cfg(cfg.to_vec());
            }
            // The framework notifier runs synchronous JNI callbacks which may block.
            // Since the tokio runtime is configured with a single worker thread,
            // we run the notifier loop on a blocking thread to avoid starving the executor.
            rt.spawn_blocking(move || {
                notifier.run();
            });
        } else {
            rt.spawn(async move {
                let mut rx = event_rx;
                while let Some(event) = rx.recv().await {
                    log::debug!("Drained event: {:?}", event);
                }
            });
        }

        Ok(NfcStack { runtime: rt, command_sender: tx, config })
    }

    /// Provides read-only config access
    pub fn config(&self) -> &Config {
        &self.config
    }

    /// Initializes the NFC stack.
    pub fn initialize(&self) -> Result<(), NfcError> {
        log::info!("Rust api: NfcStack::initialize waiting for boot completion");
        self.request(Command::Initialize)
    }

    /// Deinitializes the NFC stack.
    pub fn deinitialize(&self) -> bool {
        log::info!("Rust api: deinitialize called");
        self.request(Command::Deinitialize).is_ok()
    }

    /// Gets the active NCI protocol version reported by the NFCC.
    pub fn get_nci_version(&self) -> Result<u8, NfcError> {
        self.request(Command::GetNciVersion)
    }

    /// Gets the maximum listen-mode routing table size reported by the NFCC.
    pub fn get_max_routing_table_size(&self) -> Result<u16, NfcError> {
        self.request(Command::GetMaxRoutingTableSize)
    }

    /// Gets the maximum AID routing table size after reserved routing entries.
    pub fn get_aid_table_size(&self) -> Result<u16, NfcError> {
        self.request(Command::GetAidTableSize)
    }

    /// Gets the ISO-DEP transceive length.
    ///
    /// This matches the current C++ default. A follow-up config CL should replace
    /// this with parsed `ISO_DEP_MAX_TRANSCEIVE` vendor config when available.
    pub fn get_iso_dep_max_transceive_length(&self) -> u16 {
        DEFAULT_ISO_DEP_MAX_TRANSCEIVE_LENGTH
    }

    /// Stores the framework screen-state policy for future discovery/routing updates.
    pub fn set_screen_state(
        &self,
        screen_state_mask: i32,
        always_poll: bool,
    ) -> Result<(), NfcError> {
        self.request(|reply| Command::SetScreenState { screen_state_mask, always_poll, reply })
    }

    /// Stores the framework discovery-technology policy for future discovery setup.
    pub fn set_discovery_tech(&self, poll_tech: i32, listen_tech: i32) -> Result<(), NfcError> {
        self.request(|reply| Command::SetDiscoveryTech { poll_tech, listen_tech, reply })
    }

    /// Clears the cached framework discovery-technology policy.
    pub fn reset_discovery_tech(&self) -> Result<(), NfcError> {
        self.request(Command::ResetDiscoveryTech)
    }

    /// Stores whether NFC secure mode is enabled in framework policy.
    pub fn set_nfc_secure(&self, enable: bool) -> Result<bool, NfcError> {
        self.request(|reply| Command::SetNfcSecure { enable, reply })
    }

    /// Enables minimal RF discovery.
    pub fn enable_discovery(
        &self,
        tech_mask: i32,
        enable_low_power_polling: bool,
        enable_reader_mode: bool,
        enable_host_routing: bool,
        restart: bool,
    ) -> Result<(), NfcError> {
        self.request(|reply| Command::EnableDiscovery {
            tech_mask,
            enable_low_power_polling,
            enable_reader_mode,
            enable_host_routing,
            restart,
            reply,
        })
    }

    fn request<T>(
        &self,
        command: impl FnOnce(oneshot::Sender<Result<T, NfcError>>) -> Command,
    ) -> Result<T, NfcError> {
        let (reply_tx, reply_rx) = oneshot::channel();
        self.command_sender.blocking_send(command(reply_tx)).map_err(|_| NfcError::StackGone)?;

        self.runtime.block_on(reply_rx).map_err(|_| NfcError::StackGone)?
    }
}

impl Drop for NfcStack {
    fn drop(&mut self) {
        log::info!("Rust api: NfcStack::drop called");
        self.deinitialize();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packets::nci;
    use crate::test_utils::{MockEvent, setup_hal, to_bytes};
    use android_hardware_nfc::aidl::android::hardware::nfc::{
        NfcEvent::NfcEvent, NfcStatus::NfcStatus,
    };
    use pdl_runtime::Packet;
    use std::sync::Arc;
    use std::time::Duration;

    fn recv_event(
        rt: &Runtime,
        rx: &mut tokio::sync::mpsc::UnboundedReceiver<MockEvent>,
    ) -> MockEvent {
        rt.block_on(async {
            tokio::time::timeout(Duration::from_secs(1), rx.recv())
                .await
                .expect("Timeout waiting for event")
                .expect("Channel closed")
        })
    }

    #[test]
    fn test_api_flow() {
        let (mock, mock_async) = setup_hal();

        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();

        let stack = NfcStack::new(Some(mock_async), None).unwrap();

        // 1. Get NCI version before init should fail
        assert!(matches!(stack.get_nci_version(), Err(NfcError::NotInitialized)));

        // 2. Initialize in a separate thread
        let stack_shared = Arc::new(stack);
        let stack_clone = stack_shared.clone();
        let init_handle = std::thread::spawn(move || stack_clone.initialize());

        // Wait for Open event
        let callback = match recv_event(&rt, &mut event_rx) {
            MockEvent::Open(cb) => cb,
            other => panic!("Expected Open event, got {:?}", other),
        };

        // Simulate OPEN_CPLT
        callback.sendEvent(NfcEvent::OPEN_CPLT, NfcStatus::OK).unwrap();

        // Wait for CORE_RESET_CMD
        let reset_cmd_bytes = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (CORE_RESET_CMD) event, got {:?}", other),
        };
        let _reset_cmd = nci::CoreResetCommand::decode(&reset_cmd_bytes).unwrap();

        // Simulate CORE_RESET_RSP
        let reset_rsp = nci::CoreResetResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_rsp)).unwrap();

        // Simulate CORE_RESET_NTF (version 0x20)
        let reset_ntf = nci::CoreResetNotification {
            trigger: 0,
            config_status: 0,
            nci_version: 0x20,
            unparsed_info: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_ntf)).unwrap();

        // Wait for CORE_INIT_CMD
        let init_cmd_bytes = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (CORE_INIT_CMD) event, got {:?}", other),
        };
        let _init_cmd = nci::CoreInitCommand::decode(&init_cmd_bytes).unwrap();

        // Simulate CORE_INIT_RSP
        let init_rsp = nci::CoreInitResponse {
            max_logical_connections: 4,
            max_routing_table_size: 512,
            max_control_packet_payload_size: 255,
            max_data_packet_payload_size: 255,
            number_of_credits: 1,
            max_nfcv_rf_frame_size: 253,
            supported_rf_interfaces: vec![nci::RfInterface {
                interface: nci::RfInterfaceType::Frame,
                extensions: vec![],
            }],
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            ..Default::default()
        };
        callback.sendData(&to_bytes(init_rsp)).unwrap();

        // Wait for coreInitialized() called
        match recv_event(&rt, &mut event_rx) {
            MockEvent::CoreInitialized => {}
            other => panic!("Expected CoreInitialized event, got {:?}", other),
        }
        callback.sendEvent(NfcEvent::POST_INIT_CPLT, NfcStatus::OK).unwrap();

        // Wait for initialize to complete
        let init_result = init_handle.join().unwrap();
        assert!(init_result.is_ok());

        // 3. Call get_nci_version
        assert_eq!(stack_shared.get_nci_version().unwrap(), 0x20);

        // 4. Call get_max_routing_table_size
        assert_eq!(stack_shared.get_max_routing_table_size().unwrap(), 512);

        // 5. Call get_aid_table_size (512 - 60 = 452)
        assert_eq!(stack_shared.get_aid_table_size().unwrap(), 452);

        // 6. Call set_screen_state
        assert!(stack_shared.set_screen_state(1, /* always_poll= */ true).is_ok());

        // 6.1 Call config
        let _config = stack_shared.config();

        // 6.2 Call get_iso_dep_max_transceive_length
        assert_eq!(stack_shared.get_iso_dep_max_transceive_length(), 261);

        // 6.3 Call set_discovery_tech
        assert!(stack_shared.set_discovery_tech(/* poll_tech= */ 1, /* listen_tech= */ 2).is_ok());

        // 6.4 Call reset_discovery_tech
        assert!(stack_shared.reset_discovery_tech().is_ok());

        // 6.5 Call set_nfc_secure
        assert!(stack_shared.set_nfc_secure(true).unwrap());

        // 6.6 Call enable_discovery
        let stack_clone3 = stack_shared.clone();
        let discovery_handle = std::thread::spawn(move || {
            stack_clone3.enable_discovery(
                1, /* enable_low_power_polling= */ true, /* enable_reader_mode= */ false,
                /* enable_host_routing= */ true, /* restart= */ false,
            )
        });

        // Wait for RfDiscoverMapCommand
        let map_cmd_bytes = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (RfDiscoverMapCommand) event, got {:?}", other),
        };
        let _map_cmd = nci::RfDiscoverMapCommand::decode(&map_cmd_bytes).unwrap();

        // Simulate RfDiscoverMapResponse (Ok)
        let map_rsp = nci::RfDiscoverMapResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(map_rsp)).unwrap();

        // Wait for RfDiscoverCommand
        let discover_cmd_bytes = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (RfDiscoverCommand) event, got {:?}", other),
        };
        let _discover_cmd = nci::RfDiscoverCommand::decode(&discover_cmd_bytes).unwrap();

        // Simulate RfDiscoverResponse (Ok)
        let discover_rsp = nci::RfDiscoverResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(discover_rsp)).unwrap();

        // Wait for enable_discovery to complete
        assert!(discovery_handle.join().unwrap().is_ok());

        // 7. Deinitialize
        let stack_clone2 = stack_shared.clone();
        let deinit_handle = std::thread::spawn(move || stack_clone2.deinitialize());

        // Wait for Close event
        match recv_event(&rt, &mut event_rx) {
            MockEvent::Close => {}
            other => panic!("Expected Close event, got {:?}", other),
        }

        // Simulate CLOSE_CPLT
        callback.sendEvent(NfcEvent::CLOSE_CPLT, NfcStatus::OK).unwrap();

        assert!(deinit_handle.join().unwrap());
    }
}
