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
use crate::tag::NdefInfo;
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
    /// Creates a new NfcStack instance, optionally using a provided HAL, with the given callbacks.
    pub fn new(
        hal: Option<Strong<dyn INfcAsync<Tokio>>>,
        callbacks: Box<dyn Callbacks + Send + Sync>,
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

        let actor = crate::actor::Actor::new(nfc_hal, rx, event_tx, config.clone());
        rt.spawn(actor.run());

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

    /// Returns the maximum index of `LF_T3T_IDENTIFIERS` supported by the NFCC.
    pub fn get_lf_t3t_max(&self) -> Result<u8, NfcError> {
        self.request(Command::GetLfT3tMax)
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

    /// Connect to the active RF endpoint.
    pub fn connect(&self, handle: i32) -> Result<i32, NfcError> {
        self.request(|reply| Command::Connect { handle, reply })
    }

    /// Disconnect from the active RF endpoint.
    pub fn disconnect(&self) -> Result<bool, NfcError> {
        self.request(|reply| Command::Disconnect { reply })
    }

    /// Transceive data over the active RF endpoint.
    pub fn transceive(&self, handle: i32, data: bytes::Bytes) -> Result<bytes::Bytes, NfcError> {
        self.request(|reply| Command::Transceive { handle, data, reply })
    }

    /// Read NDEF message over the active RF endpoint.
    pub fn read_ndef(&self, handle: i32) -> Result<bytes::Bytes, NfcError> {
        self.request(|reply| Command::ReadNdef { handle, reply })
    }

    /// Check NDEF message availability over the active RF endpoint.
    pub fn check_ndef(&self, handle: i32) -> Result<NdefInfo, NfcError> {
        self.request(|reply| Command::CheckNdef { handle, reply })
    }

    /// Check if the tag is still present in the RF field.
    pub fn presence_check(&self, handle: i32) -> Result<bool, NfcError> {
        self.request(|reply| Command::PresenceCheck { handle, reply })
    }

    /// Write NDEF message over the active RF endpoint.
    pub fn write_ndef(&self, handle: i32, data: bytes::Bytes) -> Result<(), NfcError> {
        self.request(|reply| Command::WriteNdef { handle, data, reply })
    }

    /// Add an AID routing entry.
    pub fn add_aid_routing(
        &self,
        aid: Vec<u8>,
        route: u8,
        aid_info: u8,
        power_state: u8,
    ) -> Result<(), NfcError> {
        self.request(|reply| Command::AddAidRouting { aid, route, aid_info, power_state, reply })
    }

    /// Remove an AID routing entry.
    pub fn remove_aid_routing(&self, aid: Vec<u8>) -> Result<(), NfcError> {
        self.request(|reply| Command::RemoveAidRouting { aid, reply })
    }

    /// Clear all AID routing rules.
    pub fn clear_aid_routing(&self) -> Result<(), NfcError> {
        self.request(Command::ClearAidRouting)
    }

    /// Commit current routing table to NFCC.
    pub fn commit_routing(&self) -> Result<(), NfcError> {
        self.request(Command::CommitRouting)
    }

    /// Set ISO-DEP Protocol route.
    pub fn set_iso_dep_protocol_route(&self, route: u8) -> Result<(), NfcError> {
        self.request(|reply| Command::SetIsoDepProtocolRoute { route, reply })
    }

    /// Set Technology AB and F routes.
    pub fn set_technology_abf_route(&self, route: u8, felica_route: u8) -> Result<(), NfcError> {
        self.request(|reply| Command::SetTechnologyAbfRoute { route, felica_route, reply })
    }

    /// Set System Code route.
    pub fn set_system_code_route(&self, route: u8) -> Result<(), NfcError> {
        self.request(|reply| Command::SetSystemCodeRoute { route, reply })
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
    use crate::framework::Tag;
    use crate::packets::nci::{
        self, ConfigParameter, ConfigParameterId, CoreGetConfigCommand, CoreGetConfigResponse,
        PacketBoundaryFlag, Status,
    };
    use crate::test_utils::{MockCallbacks, MockEvent, setup_hal, to_bytes};
    use android_hardware_nfc::aidl::android::hardware::nfc::{
        INfcClientCallback::INfcClientCallback, NfcEvent::NfcEvent, NfcStatus::NfcStatus,
    };
    use pdl_runtime::Packet;
    use std::sync::Arc;
    use std::time::Duration;
    use tokio::sync::mpsc::UnboundedReceiver;

    fn recv_event(rt: &Runtime, rx: &mut UnboundedReceiver<MockEvent>) -> MockEvent {
        rt.block_on(async {
            tokio::time::timeout(Duration::from_secs(1), rx.recv())
                .await
                .expect("Timeout waiting for event")
                .expect("Channel closed")
        })
    }

    fn perform_init_handshake(
        rt: &Runtime,
        event_rx: &mut UnboundedReceiver<MockEvent>,
    ) -> Strong<dyn INfcClientCallback> {
        let callback = match recv_event(rt, event_rx) {
            MockEvent::Open(cb) => cb,
            other => panic!("Expected Open event, got {:?}", other),
        };
        callback.sendEvent(NfcEvent::OPEN_CPLT, NfcStatus::OK).unwrap();

        let reset_cmd_bytes = match recv_event(rt, event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (CORE_RESET_CMD) event, got {:?}", other),
        };
        let _reset_cmd = nci::CoreResetCommand::decode(&reset_cmd_bytes).unwrap();

        let reset_rsp = nci::CoreResetResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_rsp)).unwrap();

        let reset_ntf = nci::CoreResetNotification {
            trigger: 0,
            config_status: 0,
            nci_version: 0x20,
            unparsed_info: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_ntf)).unwrap();

        let init_cmd_bytes = match recv_event(rt, event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (CORE_INIT_CMD) event, got {:?}", other),
        };
        let _init_cmd = nci::CoreInitCommand::decode(&init_cmd_bytes).unwrap();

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

        match recv_event(rt, event_rx) {
            MockEvent::CoreInitialized => {}
            other => panic!("Expected CoreInitialized event, got {:?}", other),
        }
        callback.sendEvent(NfcEvent::POST_INIT_CPLT, NfcStatus::OK).unwrap();

        // Expect CORE_GET_CONFIG_COMMAND for LF_T3T_MAX and respond to it.
        let get_config_command_bytes = match recv_event(rt, event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => {
                panic!("Expected Write (CORE_GET_CONFIG_CMD) event, got {:?}", other);
            }
        };
        let (get_config_command, _) =
            CoreGetConfigCommand::decode(&get_config_command_bytes).unwrap();
        assert_eq!(get_config_command.parameters, [ConfigParameterId::LfT3tMax]);
        callback
            .sendData(&to_bytes(CoreGetConfigResponse {
                parameters: vec![ConfigParameter {
                    id: ConfigParameterId::LfT3tMax,
                    value: vec![4],
                }],
                pbf: PacketBoundaryFlag::CompleteOrFinal,
                status: Status::Ok,
            }))
            .unwrap();

        callback
    }

    fn perform_discovery_handshake(
        rt: &Runtime,
        event_rx: &mut UnboundedReceiver<MockEvent>,
        callback: &Strong<dyn INfcClientCallback>,
    ) {
        let map_cmd_bytes = match recv_event(rt, event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (RfDiscoverMapCommand) event, got {:?}", other),
        };
        let _map_cmd = nci::RfDiscoverMapCommand::decode(&map_cmd_bytes).unwrap();

        let map_rsp = nci::RfDiscoverMapResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(map_rsp)).unwrap();

        let discover_cmd_bytes = match recv_event(rt, event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (RfDiscoverCommand) event, got {:?}", other),
        };
        let _discover_cmd = nci::RfDiscoverCommand::decode(&discover_cmd_bytes).unwrap();

        let discover_rsp = nci::RfDiscoverResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(discover_rsp)).unwrap();
    }

    fn perform_deinit_handshake(
        rt: &Runtime,
        event_rx: &mut UnboundedReceiver<MockEvent>,
        callback: &Strong<dyn INfcClientCallback>,
        stack: Arc<NfcStack>,
    ) {
        let deinit_handle = rt.spawn_blocking(move || stack.deinitialize());
        match recv_event(rt, event_rx) {
            MockEvent::Close => {}
            other => panic!("Expected Close event, got {:?}", other),
        };
        callback.sendEvent(NfcEvent::CLOSE_CPLT, NfcStatus::OK).unwrap();
        assert!(rt.block_on(deinit_handle).unwrap());
    }

    #[test]
    fn test_api_flow() {
        let (mock, mock_async) = setup_hal();

        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();

        let stack = NfcStack::new(Some(mock_async), Box::new(MockCallbacks::new())).unwrap();

        // 1. Get NCI version before init should fail
        assert!(matches!(stack.get_nci_version(), Err(NfcError::NotInitialized)));

        // 2. Initialize in a separate thread
        let stack_shared = Arc::new(stack);
        let stack_clone = stack_shared.clone();
        let init_handle = rt.spawn_blocking(move || stack_clone.initialize());

        // Drive HAL during initialization
        let callback = perform_init_handshake(&rt, &mut event_rx);
        let init_result = rt.block_on(init_handle).unwrap();
        init_result.unwrap();

        // 3. Call get_nci_version
        assert_eq!(stack_shared.get_nci_version().unwrap(), 0x20);

        // 4. Call get_max_routing_table_size
        assert_eq!(stack_shared.get_max_routing_table_size().unwrap(), 512);

        // 5. Call get_aid_table_size (512 - 60 = 452)
        assert_eq!(stack_shared.get_aid_table_size().unwrap(), 452);

        // 6. Call get_lf_t3t_max
        assert_eq!(stack_shared.get_lf_t3t_max().unwrap(), 4);

        // 7. Call set_screen_state
        stack_shared.set_screen_state(1, /* always_poll= */ true).unwrap();

        // 7.1 Call config
        let _config = stack_shared.config();

        // 7.2 Call get_iso_dep_max_transceive_length
        assert_eq!(stack_shared.get_iso_dep_max_transceive_length(), 261);

        // 7.3 Call set_discovery_tech
        stack_shared.set_discovery_tech(/* poll_tech= */ 1, /* listen_tech= */ 2).unwrap();

        // 7.4 Call reset_discovery_tech
        stack_shared.reset_discovery_tech().unwrap();

        // 7.5 Call set_nfc_secure
        assert!(stack_shared.set_nfc_secure(true).unwrap());

        // 7.6 Call enable_discovery
        let stack_clone3 = stack_shared.clone();
        let discovery_handle = rt.spawn_blocking(move || {
            stack_clone3.enable_discovery(
                1, /* enable_low_power_polling= */ true, /* enable_reader_mode= */ false,
                /* enable_host_routing= */ true, /* restart= */ false,
            )
        });

        // Drive HAL during discovery
        perform_discovery_handshake(&rt, &mut event_rx, &callback);
        rt.block_on(discovery_handle).unwrap().unwrap();

        // 8. Deinitialize
        perform_deinit_handshake(&rt, &mut event_rx, &callback, stack_shared);
    }

    #[test]
    fn test_integration_tag_discovery() {
        let (mock, mock_async) = setup_hal();
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();

        let mut callbacks = MockCallbacks::new();

        let (tx, rx) = std::sync::mpsc::channel();
        let (tx2, rx2) = std::sync::mpsc::channel();

        callbacks
            .expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(2)
            .return_const(());

        callbacks
            .expect_notify_tag_discovered()
            .with(mockall::predicate::eq(false))
            .times(1)
            .returning(move |_| {
                tx2.send(()).unwrap();
            });

        callbacks
            .expect_notify_ndef_message_listeners()
            .withf(move |tag: &Tag| tag.handle == 1 && tag.uid == vec![0x01, 0x02, 0x03, 0x04])
            .times(1)
            .returning(move |_| {
                tx.send(()).unwrap();
            });

        let stack = NfcStack::new(Some(mock_async), Box::new(callbacks)).unwrap();
        let stack_shared = Arc::new(stack);

        // 1. Initialize Stack
        let stack_clone = stack_shared.clone();
        let init_handle = rt.spawn_blocking(move || stack_clone.initialize());

        // Drive HAL during initialization
        let callback = perform_init_handshake(&rt, &mut event_rx);
        rt.block_on(init_handle).unwrap().unwrap(); // Initialization complete!

        // Clear writes cached during init
        mock.state.lock().unwrap().writes.clear();

        // 2. Enable Discovery
        let stack_clone = stack_shared.clone();
        let disc_handle = rt
            .spawn_blocking(move || stack_clone.enable_discovery(0x01, false, false, false, false));

        // Drive HAL during discovery
        perform_discovery_handshake(&rt, &mut event_rx, &callback);
        rt.block_on(disc_handle).unwrap().unwrap(); // Discovery enabled!

        // 3. Simulate Target Discovery (RF_DISCOVER_NTF)
        // Tech A Poll params:
        // SENS_RES = [0x01, 0x02] (2 bytes)
        // NFCID1_LEN = 4 (1 byte)
        // NFCID1 = [0x01, 0x02, 0x03, 0x04] (4 bytes)
        // SEL_RSP_LEN = 1 (1 byte)
        // SEL_RSP = 0x08 (SAK) (1 byte)
        // HR_LEN = 0 (1 byte)
        let tech_data = vec![
            0x01, 0x02, // SENS_RES
            4,    // NFCID1_LEN
            0x01, 0x02, 0x03, 0x04, // NFCID1
            1,    // SEL_RSP_LEN
            0x08, // SEL_RSP
            0,    // HR_LEN
        ];
        callback
            .sendData(&to_bytes(nci::RfDiscoverNotification {
                rf_discovery_id: nci::RfDiscoveryId::try_from(1).unwrap(),
                rf_protocol: nci::RfProtocolType::T2t,
                rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                rf_technology_specific_parameters: tech_data.clone(),
                notification_type: nci::DiscoverNotificationType::LastNotification,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        // 4. Simulate Activation (RF_INTF_ACTIVATED_NTF)
        callback
            .sendData(&to_bytes(nci::RfIntfActivatedNotification {
                rf_discovery_id: nci::RfDiscoveryId::try_from(1).unwrap(),
                rf_interface: nci::RfInterfaceType::Frame,
                rf_protocol: nci::RfProtocolType::T2t,
                activation_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                max_data_packet_payload_size: 255,
                initial_number_of_credits: 1,
                rf_technology_specific_parameters: tech_data,
                data_exchange_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                data_exchange_transmit_bit_rate: nci::BitRate::BitRate106KbitS,
                data_exchange_receive_bit_rate: nci::BitRate::BitRate106KbitS,
                activation_parameters: vec![],
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        // 5. Wait for callback notification in test thread
        rx.recv_timeout(Duration::from_secs(2)).expect("Timeout waiting for callback");

        // 5.1 Host explicitly disconnects
        let stack_clone_disc = stack_shared.clone();
        let disc_handle = rt.spawn_blocking(move || stack_clone_disc.disconnect());

        // Expect the RfDeactivateCommand(Discovery)
        let deactivate_cmd = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (RfDeactivateCommand) event, got {:?}", other),
        };
        let (cmd_packet, _) = nci::ControlPacket::decode(&deactivate_cmd).unwrap();
        let deactivate_packet = nci::RfDeactivateCommand::try_from(cmd_packet).unwrap();
        assert_eq!(deactivate_packet.deactivation_type(), nci::DeactivationType::Discovery);

        // Respond to the deactivation
        let deactivate_rsp = nci::RfDeactivateResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(deactivate_rsp)).unwrap();

        rt.block_on(disc_handle).unwrap().unwrap();

        // 6. Simulate Deactivation (RF_DEACTIVATE_NTF)
        callback
            .sendData(&to_bytes(nci::RfDeactivateNotification {
                deactivation_type: nci::DeactivationType::Discovery,
                deactivation_reason: nci::DeactivationReason::DhRequest,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        // 7. Wait for tag lost notification
        rx2.recv_timeout(Duration::from_secs(2)).expect("Timeout waiting for tag lost");

        // 8. Deinitialize explicitly to avoid drop timeout
        perform_deinit_handshake(&rt, &mut event_rx, &callback, stack_shared);
    }

    #[test]
    fn test_integration_transceive() {
        let (mock, mock_async) = setup_hal();
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();

        let mut callbacks = MockCallbacks::new();
        let (tx, rx) = std::sync::mpsc::channel();

        callbacks
            .expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(1..=2)
            .return_const(());

        callbacks.expect_notify_ndef_message_listeners().times(1).returning(move |_| {
            tx.send(()).unwrap();
        });

        callbacks
            .expect_notify_tag_discovered()
            .with(mockall::predicate::eq(false))
            .times(0..=1)
            .return_const(());

        let stack = NfcStack::new(Some(mock_async), Box::new(callbacks)).unwrap();
        let stack_shared = Arc::new(stack);

        // 1. Initialize Stack
        let stack_clone = stack_shared.clone();
        let init_handle = rt.spawn_blocking(move || stack_clone.initialize());

        let callback = perform_init_handshake(&rt, &mut event_rx);
        rt.block_on(init_handle).unwrap().unwrap();

        mock.state.lock().unwrap().writes.clear();

        // 2. Enable Discovery
        let stack_clone = stack_shared.clone();
        let disc_handle = rt
            .spawn_blocking(move || stack_clone.enable_discovery(0x01, false, false, false, false));

        perform_discovery_handshake(&rt, &mut event_rx, &callback);
        rt.block_on(disc_handle).unwrap().unwrap();

        // 3. Simulate Target Discovery & Activation
        let tech_data = vec![0x01, 0x02, 4, 0x01, 0x02, 0x03, 0x04, 1, 0x08, 0];
        callback
            .sendData(&to_bytes(nci::RfDiscoverNotification {
                rf_discovery_id: nci::RfDiscoveryId::try_from(1).unwrap(),
                rf_protocol: nci::RfProtocolType::T2t,
                rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                rf_technology_specific_parameters: tech_data.clone(),
                notification_type: nci::DiscoverNotificationType::LastNotification,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        callback
            .sendData(&to_bytes(nci::RfIntfActivatedNotification {
                rf_discovery_id: nci::RfDiscoveryId::try_from(1).unwrap(),
                rf_interface: nci::RfInterfaceType::IsoDep,
                rf_protocol: nci::RfProtocolType::IsoDep,
                activation_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                max_data_packet_payload_size: 255,
                initial_number_of_credits: 1,
                rf_technology_specific_parameters: tech_data,
                data_exchange_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
                data_exchange_transmit_bit_rate: nci::BitRate::BitRate106KbitS,
                data_exchange_receive_bit_rate: nci::BitRate::BitRate106KbitS,
                activation_parameters: vec![],
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        rx.recv_timeout(Duration::from_secs(2)).expect("Timeout waiting for callback");

        // 4. Perform Transceive
        let stack_clone_tx = stack_shared.clone();
        let tx_handle = rt.spawn_blocking(move || {
            stack_clone_tx.transceive(0, bytes::Bytes::from_static(b"\x00\xA4\x04\x00"))
        });

        // Expect Outbound DataPacket
        let outbound_data = match recv_event(&rt, &mut event_rx) {
            MockEvent::Write(bytes) => bytes,
            other => panic!("Expected Write (DataPacket) event, got {:?}", other),
        };
        assert_eq!(&outbound_data[3..], b"\x00\xA4\x04\x00");

        // Simulate Inbound DataPacket (conn_id=0, pbf=0, len=2, payload=90 00)
        callback.sendData(b"\x00\x00\x02\x90\x00").unwrap();

        let res = rt.block_on(tx_handle).unwrap().expect("Transceive success");
        assert_eq!(res.as_ref(), b"\x90\x00");

        // 5. Deinitialize
        perform_deinit_handshake(&rt, &mut event_rx, &callback, stack_shared);
    }

    #[test]
    fn test_api_unconnected_coverage() {
        let (mock, mock_async) = setup_hal();
        let (event_tx, _event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let callbacks = MockCallbacks::new();
        let nfc = NfcStack::new(Some(mock_async), Box::new(callbacks)).unwrap();

        let _ = nfc.check_ndef(0);
        let _ = nfc.read_ndef(0);
        let _ = nfc.transceive(0, bytes::Bytes::new());
    }
}
