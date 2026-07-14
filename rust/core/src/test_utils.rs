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

//! Test utilities and mocks.

use crate::actor::{Actor, Command};
use crate::config::Config;
use crate::framework;
pub use crate::framework::MockCallbacks;
use crate::packets::nci::{
    self, ConfigParameter, ConfigParameterId, CoreGetConfigCommand, CoreGetConfigResponse,
    PacketBoundaryFlag, Status,
};
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfc::{BnNfc, INfcAsync},
    INfcClientCallback::INfcClientCallback,
    NfcCloseType::NfcCloseType,
    NfcConfig::NfcConfig,
    NfcEvent::NfcEvent,
    NfcStatus::NfcStatus,
    ProtocolDiscoveryConfig::ProtocolDiscoveryConfig,
};
use android_hardware_nfc::binder::{BinderFeatures, Interface, Result as BinderResult, Strong};
use binder_tokio::Tokio;
use pdl_runtime::Packet;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::{
    sync::{mpsc, oneshot},
    time::timeout,
};

/// Events sent by MockNfc to notify tests of calls.
pub enum MockEvent {
    Open(Strong<dyn INfcClientCallback>),
    Close,
    Write(Vec<u8>),
    CoreInitialized,
}

impl std::fmt::Debug for MockEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            MockEvent::Open(_) => write!(f, "Open(...)"),
            MockEvent::Close => write!(f, "Close"),
            MockEvent::Write(data) => write!(f, "Write({:?})", data),
            MockEvent::CoreInitialized => write!(f, "CoreInitialized"),
        }
    }
}

/// Shared state for MockNfc to allow tests to verify writes and trigger callbacks.
#[derive(Default)]
pub struct SharedMockState {
    /// The callback registered by the stack during open()
    pub callback: Option<Strong<dyn INfcClientCallback>>,
    /// Chronological list of raw packets written to the HAL
    pub writes: Vec<Vec<u8>>,
    /// Status to return on controlGranted()
    pub control_granted_status: Option<NfcStatus>,
    /// Whether coreInitialized() was called
    pub core_initialized_called: bool,
    /// Whether open() should fail
    pub open_fail: bool,
    /// Whether close() was called
    pub close_called: bool,
    /// Channel to notify tests of events
    pub event_tx: Option<tokio::sync::mpsc::UnboundedSender<MockEvent>>,
}

/// Mock implementation of the INfc AIDL interface for testing.
#[derive(Clone, Default)]
pub struct MockNfc {
    /// Thread-safe shared state
    pub state: Arc<Mutex<SharedMockState>>,
}

impl Interface for MockNfc {}

impl android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfc for MockNfc {
    fn open(&self, cb: &Strong<dyn INfcClientCallback>) -> BinderResult<()> {
        if self.state.lock().unwrap().open_fail {
            return Err(android_hardware_nfc::binder::Status::new_exception(
                android_hardware_nfc::binder::ExceptionCode::ILLEGAL_STATE,
                Some(c"Mocked open failure"),
            ));
        }
        let mut state = self.state.lock().unwrap();
        state.callback = Some(cb.clone());
        if let Some(tx) = &state.event_tx {
            let _ = tx.send(MockEvent::Open(cb.clone()));
        }
        Ok(())
    }

    fn close(&self, _arg_type: NfcCloseType) -> BinderResult<()> {
        let mut state = self.state.lock().unwrap();
        state.close_called = true;
        if let Some(tx) = &state.event_tx {
            let _ = tx.send(MockEvent::Close);
        }
        Ok(())
    }

    fn coreInitialized(&self) -> BinderResult<()> {
        let mut state = self.state.lock().unwrap();
        state.core_initialized_called = true;
        if let Some(tx) = &state.event_tx {
            let _ = tx.send(MockEvent::CoreInitialized);
        }
        Ok(())
    }

    fn factoryReset(&self) -> BinderResult<()> {
        Ok(())
    }

    fn getConfig(&self) -> BinderResult<NfcConfig> {
        Ok(NfcConfig {
            nfaProprietaryCfg: ProtocolDiscoveryConfig {
                protocol18092Active: 0,
                protocolBPrime: 0,
                protocolDual: 0,
                protocol15693: 0,
                protocolKovio: 0,
                protocolMifare: 0,
                discoveryPollKovio: 0,
                discoveryPollBPrime: 0,
                discoveryListenBPrime: 0,
                protocolChineseId: 0,
            },
            nfaPollBailOutMode: true,
            offHostRouteUicc: vec![0x01, 0x02],
            offHostRouteEse: vec![0x03, 0x04],
            defaultOffHostRoute: 2,
            defaultRoute: 1,
            defaultOffHostRouteFelica: 3,
            defaultIsoDepRoute: 4,
            defaultSystemCodeRoute: 5,
            defaultSystemCodePowerState: 6,
            offHostSIMPipeId: 7,
            offHostESEPipeId: 8,
            t4tNfceeEnable: true,
            offHostSimPipeIds: vec![0x05, 0x06],
            maxIsoDepTransceiveLength: 500,
            hostAllowlist: vec![0x07, 0x08],
            presenceCheckAlgorithm: android_hardware_nfc::aidl::android::hardware::nfc::PresenceCheckAlgorithm::PresenceCheckAlgorithm::ISO_DEP_NAK,
        })
    }

    fn powerCycle(&self) -> BinderResult<()> {
        Ok(())
    }

    fn preDiscover(&self) -> BinderResult<()> {
        Ok(())
    }

    fn write(&self, data: &[u8]) -> BinderResult<i32> {
        let mut state = self.state.lock().unwrap();
        state.writes.push(data.to_vec());
        if let Some(tx) = &state.event_tx {
            let _ = tx.send(MockEvent::Write(data.to_vec()));
        }
        Ok(data.len() as i32)
    }

    fn setEnableVerboseLogging(&self, _arg_enable: bool) -> BinderResult<()> {
        Ok(())
    }

    fn isVerboseLoggingEnabled(&self) -> BinderResult<bool> {
        Ok(false)
    }

    fn controlGranted(&self) -> BinderResult<NfcStatus> {
        let status = self.state.lock().unwrap().control_granted_status.unwrap_or(NfcStatus::OK);
        Ok(status)
    }
}

/// Setup MockNfc HAL for testing.
pub(crate) fn setup_hal() -> (MockNfc, Strong<dyn INfcAsync<Tokio>>) {
    let mock_sync = MockNfc::default();
    let binder_strong = BnNfc::new_binder(mock_sync.clone(), BinderFeatures::default());
    let ibinder = binder_strong.as_binder();
    let mock_async = <dyn INfcAsync<binder_tokio::Tokio> as android_hardware_nfc::binder::FromIBinder>::try_from(ibinder).expect("Failed to convert");
    (mock_sync, mock_async)
}

/// Setup Actor with MockNfc HAL for testing.
pub(crate) async fn setup_actor()
-> (Actor, MockNfc, mpsc::Sender<Command>, mpsc::UnboundedReceiver<framework::Event>) {
    let (mock_sync, mock_async) = setup_hal();
    let (fw_tx, fw_rx) = mpsc::channel(32);
    let (event_tx, event_rx) = mpsc::unbounded_channel();
    let actor = Actor::new(mock_async, fw_rx, event_tx, Config::default());
    (actor, mock_sync, fw_tx, event_rx)
}

/// Helper to convert a NCI packet to raw bytes.
pub fn to_bytes<T>(packet: T) -> Vec<u8>
where
    T: TryInto<nci::ControlPacket>,
    <T as TryInto<nci::ControlPacket>>::Error: std::fmt::Debug,
{
    let control: nci::ControlPacket = packet.try_into().unwrap();
    control.encode_to_bytes().unwrap().to_vec()
}

/// Drives the initialization sequence for the actor in tests.
pub(crate) async fn initialize_actor(
    fw_tx: &mpsc::Sender<Command>,
    mock: &MockNfc,
) -> Strong<dyn INfcClientCallback> {
    let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
    mock.state.lock().unwrap().event_tx = Some(event_tx);

    let (reply_tx, reply_rx) = oneshot::channel();
    fw_tx.send(Command::Initialize(reply_tx)).await.unwrap();

    // Wait for Open event
    let callback = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
        Ok(Some(MockEvent::Open(cb))) => cb,
        _ => panic!("Expected Open event"),
    };

    callback.sendEvent(NfcEvent::OPEN_CPLT, NfcStatus::OK).unwrap();

    // Wait and respond to CORE_RESET_CMD
    let reset_cmd_bytes = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await
    {
        Ok(Some(MockEvent::Write(bytes))) => bytes,
        _ => panic!("Expected Write (CORE_RESET_CMD) event"),
    };
    let _ = nci::CoreResetCommand::decode(&reset_cmd_bytes).unwrap();

    callback
        .sendData(&to_bytes(nci::CoreResetResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        }))
        .unwrap();

    callback
        .sendData(&to_bytes(nci::CoreResetNotification {
            trigger: 0,
            config_status: 0,
            nci_version: 0x20,
            unparsed_info: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        }))
        .unwrap();

    // Wait and respond to CORE_INIT_CMD
    let init_cmd_bytes = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
        Ok(Some(MockEvent::Write(bytes))) => bytes,
        _ => panic!("Expected Write (CORE_INIT_CMD) event"),
    };
    let _ = nci::CoreInitCommand::decode(&init_cmd_bytes).unwrap();

    callback
        .sendData(&to_bytes(nci::CoreInitResponse {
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
        }))
        .unwrap();

    // Wait for coreInitialized
    match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
        Ok(Some(MockEvent::CoreInitialized)) => {}
        _ => panic!("Expected CoreInitialized event"),
    }

    callback.sendEvent(NfcEvent::POST_INIT_CPLT, NfcStatus::OK).unwrap();

    // Wait and respond to CORE_GET_CONFIG_COMMAND for LF_T3T_MAX.
    let get_config_command_bytes =
        match timeout(Duration::from_secs(1), event_rx.recv()).await.unwrap() {
            Some(MockEvent::Write(bytes)) => bytes,
            other => {
                panic!("Expected Write (CORE_GET_CONFIG_CMD) event, got {:?}", other);
            }
        };
    let (get_config_command, _) = CoreGetConfigCommand::decode(&get_config_command_bytes).unwrap();
    assert_eq!(get_config_command.parameters, [ConfigParameterId::LfT3tMax]);
    callback
        .sendData(&to_bytes(CoreGetConfigResponse {
            parameters: vec![ConfigParameter { id: ConfigParameterId::LfT3tMax, value: vec![4] }],
            pbf: PacketBoundaryFlag::CompleteOrFinal,
            status: Status::Ok,
        }))
        .unwrap();

    tokio::time::timeout(Duration::from_secs(1), reply_rx)
        .await
        .expect("Timeout waiting for reply")
        .unwrap()
        .unwrap();

    mock.state.lock().unwrap().writes.clear();
    callback
}
