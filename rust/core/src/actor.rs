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

//! NFC Actor implementation.

use crate::capabilities::HalCapabilities;
use crate::error::NfcError;
use crate::message::NfcEventMsg;
use crate::packets::nci;
use crate::policy::FrameworkPolicy;
use crate::state::NfcState;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfc::INfcAsync, INfcClientCallback::INfcClientCallback, NfcCloseType::NfcCloseType,
    NfcEvent::NfcEvent, NfcStatus::NfcStatus,
};
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;
use pdl_runtime::Packet;
use std::time::Duration;
use tokio::sync::{mpsc, oneshot};

const HAL_OPEN_TIMEOUT: Duration = Duration::from_secs(5);
const NCI_RESPONSE_TIMEOUT: Duration = Duration::from_secs(2);
const HAL_POST_INIT_TIMEOUT: Duration = Duration::from_secs(5);
const HAL_CLOSE_TIMEOUT: Duration = Duration::from_secs(2);

/// Commands that can be sent to the NFC Actor.
pub enum NciCommand {
    /// Initialize the NFC NCI stack and HAL.
    Initialize(oneshot::Sender<Result<(), NfcError>>),
    /// Deinitialize the NFC NCI stack and HAL.
    Deinitialize(oneshot::Sender<Result<(), NfcError>>),
    /// Get the active NCI protocol version reported by the NFCC.
    GetNciVersion(oneshot::Sender<Result<u8, NfcError>>),
    /// Get the maximum listen-mode routing table size reported by the NFCC.
    GetMaxRoutingTableSize(oneshot::Sender<Result<u16, NfcError>>),
    /// Get the maximum AID routing table size available after reserved routing entries.
    GetAidTableSize(oneshot::Sender<Result<u16, NfcError>>),
    /// Cache the current Java framework screen-state policy.
    SetScreenState {
        /// Framework screen-state bit mask.
        screen_state_mask: i32,
        /// Whether polling should remain enabled regardless of screen state.
        always_poll: bool,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Cache the current Java framework discovery technology policy.
    SetDiscoveryTech {
        /// Poll technology bit mask selected by the framework.
        poll_tech: i32,
        /// Listen technology bit mask selected by the framework.
        listen_tech: i32,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Reset the cached Java framework discovery technology policy.
    ResetDiscoveryTech(oneshot::Sender<Result<(), NfcError>>),
    /// Cache whether NFC secure mode is enabled in framework policy.
    SetNfcSecure {
        /// Whether NFC secure mode is enabled.
        enable: bool,
        /// Reply channel used to return whether the policy was accepted.
        reply: oneshot::Sender<Result<bool, NfcError>>,
    },
}

/// The core async actor responsible for handling NCI state and commands.
pub struct NfcActor {
    fw_rx: mpsc::Receiver<NciCommand>,
    hal: Strong<dyn INfcAsync<Tokio>>,
    hw_rx: mpsc::Receiver<NfcEventMsg>,
    callback: Strong<dyn INfcClientCallback>,
    state: NfcState,
    capabilities: HalCapabilities,
    policy: FrameworkPolicy,
}

impl NfcActor {
    /// Creates a new NfcActor.
    pub fn new(hal: Strong<dyn INfcAsync<Tokio>>, fw_rx: mpsc::Receiver<NciCommand>) -> Self {
        let (hw_tx, hw_rx) = mpsc::channel(32);
        let callback = crate::hal::callback::create_callback(hw_tx);
        Self {
            fw_rx,
            hal,
            hw_rx,
            callback,
            state: NfcState::Uninitialized,
            capabilities: HalCapabilities::default(),
            policy: FrameworkPolicy::default(),
        }
    }

    /// Runs the actor loop.
    pub async fn run(mut self) {
        log::info!("Starting event loop");
        loop {
            match self.inner().await {
                Ok(()) => {}
                Err(NfcError::ChannelClosed) => break,
                Err(e) => self.handle_actor_error(e).await,
            }
        }
        log::info!("Event loop stopped");
    }

    async fn inner(&mut self) -> Result<(), NfcError> {
        tokio::select! {
            Some(cmd) = self.fw_rx.recv() => {
                self.handle_command(cmd).await;
                Ok(())
            }
            Some(msg) = self.hw_rx.recv() => self.handle_async_message(msg).await,
            else => Err(NfcError::ChannelClosed),
        }
    }

    async fn handle_actor_error(&mut self, error: NfcError) {
        log::error!("NFC actor error: {:?}", error);
        self.state = NfcState::Error;
        self.capabilities.clear();
    }

    async fn handle_command(&mut self, cmd: NciCommand) {
        match cmd {
            NciCommand::Initialize(reply) => self.handle_initialize(reply).await,
            NciCommand::Deinitialize(reply) => self.handle_deinitialize(reply).await,
            NciCommand::GetNciVersion(reply) => {
                let _ = reply.send(self.get_nci_version());
            }
            NciCommand::GetMaxRoutingTableSize(reply) => {
                let _ = reply.send(self.get_max_routing_table_size());
            }
            NciCommand::GetAidTableSize(reply) => {
                let _ = reply.send(self.get_aid_table_size());
            }
            NciCommand::SetScreenState { screen_state_mask, always_poll, reply } => {
                self.policy.set_screen_state(screen_state_mask, always_poll);
                self.log_policy("set screen state");
                let _ = reply.send(Ok(()));
            }
            NciCommand::SetDiscoveryTech { poll_tech, listen_tech, reply } => {
                self.policy.set_discovery_tech(poll_tech, listen_tech);
                self.log_policy("set discovery tech");
                let _ = reply.send(Ok(()));
            }
            NciCommand::ResetDiscoveryTech(reply) => {
                self.policy.reset_discovery_tech();
                self.log_policy("reset discovery tech");
                let _ = reply.send(Ok(()));
            }
            NciCommand::SetNfcSecure { enable, reply } => {
                self.policy.set_nfc_secure(enable);
                self.log_policy("set NFC secure");
                let _ = reply.send(Ok(true));
            }
        }
    }

    fn log_policy(&self, reason: &str) {
        log::info!("Framework NFC policy updated after {}: {}", reason, self.policy.describe());
    }

    fn ensure_initialized(&self) -> Result<(), NfcError> {
        if self.state == NfcState::Idle {
            Ok(())
        } else {
            Err(NfcError::NotInitialized)
        }
    }

    fn get_nci_version(&self) -> Result<u8, NfcError> {
        self.ensure_initialized()?;
        self.capabilities.nci_version().ok_or(NfcError::NotInitialized)
    }

    fn get_max_routing_table_size(&self) -> Result<u16, NfcError> {
        self.ensure_initialized()?;
        self.capabilities.max_routing_table_size().ok_or(NfcError::NotInitialized)
    }

    fn get_aid_table_size(&self) -> Result<u16, NfcError> {
        self.ensure_initialized()?;
        self.capabilities.aid_table_size().ok_or(NfcError::NotInitialized)
    }

    async fn handle_initialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        let result = self.do_initialize().await;
        if let Err(e) = &result {
            log::error!("Initialization failed: {:?}", e);
        }
        let _ = reply.send(result);
    }

    async fn do_initialize(&mut self) -> Result<(), NfcError> {
        match self.state {
            NfcState::Uninitialized => {}
            NfcState::Error => return Err(NfcError::InitFailed),
            _ => return Err(NfcError::AlreadyInitialized),
        }

        let mut hal_opened = false;
        let result = self.do_initialize_sequence(&mut hal_opened).await;
        match result {
            Ok(()) => Ok(()),
            Err(e) if hal_opened => self.cleanup_failed_initialize(e).await,
            Err(e) => {
                self.state = NfcState::Uninitialized;
                Err(e)
            }
        }
    }

    async fn do_initialize_sequence(&mut self, hal_opened: &mut bool) -> Result<(), NfcError> {
        self.state = NfcState::OpeningHal;
        self.capabilities.clear();

        log::info!("Calling async HAL open()...");
        self.hal.open(&self.callback).await.map_err(|_| NfcError::InitFailed)?;
        *hal_opened = true;

        log::info!("Waiting for OPEN_CPLT...");
        let status = self.recv_hal_event(NfcEvent::OPEN_CPLT, HAL_OPEN_TIMEOUT).await?;
        Self::ensure_hal_status_ok(status, "OPEN_CPLT")?;

        self.send_core_reset_command().await?;

        let rsp = self.recv_control_packet::<nci::CoreResetResponse>(NCI_RESPONSE_TIMEOUT).await?;
        Self::verify_core_reset_response(&rsp)?;

        let ntf =
            self.recv_control_packet::<nci::CoreResetNotification>(NCI_RESPONSE_TIMEOUT).await?;
        self.capabilities.update_from_core_reset_notification(&ntf);
        log::debug!("Received CORE_RESET_NTF");

        self.send_core_init_command().await?;

        let rsp = self.recv_control_packet::<nci::CoreInitResponse>(NCI_RESPONSE_TIMEOUT).await?;
        Self::verify_core_init_response(&rsp)?;
        self.capabilities.update_from_core_init_response(&rsp);

        self.state = NfcState::PostInitializing;
        log::debug!("Calling HAL coreInitialized()...");
        self.hal.coreInitialized().await.map_err(|_| NfcError::InitFailed)?;

        let status = self.recv_hal_event(NfcEvent::POST_INIT_CPLT, HAL_POST_INIT_TIMEOUT).await?;
        Self::ensure_hal_status_ok(status, "POST_INIT_CPLT")?;

        self.state = NfcState::Idle;
        log::info!("NfcActor boot sequence complete");
        Ok(())
    }

    async fn cleanup_failed_initialize(
        &mut self,
        original_error: NfcError,
    ) -> Result<(), NfcError> {
        log::info!("Closing HAL after initialization failure...");
        self.state = NfcState::Closing;

        if let Err(e) = self.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close during initialization cleanup failed: {:?}", e);
            self.state = NfcState::Error;
            self.capabilities.clear();
            return Err(original_error);
        }

        match self.recv_hal_event(NfcEvent::CLOSE_CPLT, HAL_CLOSE_TIMEOUT).await {
            Ok(status) if status == NfcStatus::OK => {
                self.state = NfcState::Uninitialized;
            }
            Ok(status) => {
                log::error!("Cleanup CLOSE_CPLT returned status {:?}", status);
                self.state = NfcState::Error;
            }
            Err(e) => {
                log::error!("Failed waiting for cleanup CLOSE_CPLT: {:?}", e);
                self.state = NfcState::Error;
            }
        }

        self.capabilities.clear();
        Err(original_error)
    }

    async fn handle_deinitialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        let result = self.do_deinitialize().await;
        if let Err(e) = &result {
            log::error!("Deinitialization failed: {:?}", e);
        }
        let _ = reply.send(result);
    }

    async fn do_deinitialize(&mut self) -> Result<(), NfcError> {
        if self.state == NfcState::Uninitialized {
            return Err(NfcError::DeinitFailed);
        }

        log::info!("Calling async HAL close()...");
        self.state = NfcState::Closing;
        if let Err(e) = self.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close failed: {:?}", e);
            self.state = NfcState::Error;
            self.capabilities.clear();
            return Err(NfcError::DeinitFailed);
        }

        log::info!("Waiting for CLOSE_CPLT...");
        match self.recv_hal_event(NfcEvent::CLOSE_CPLT, HAL_CLOSE_TIMEOUT).await {
            Ok(status) if status == NfcStatus::OK => {
                self.state = NfcState::Uninitialized;
                self.capabilities.clear();
                Ok(())
            }
            Ok(status) => {
                log::error!("CLOSE_CPLT returned status {:?}", status);
                self.state = NfcState::Error;
                self.capabilities.clear();
                Err(NfcError::DeinitFailed)
            }
            Err(e) => {
                log::error!("Failed waiting for CLOSE_CPLT: {:?}", e);
                self.state = NfcState::Error;
                self.capabilities.clear();
                Err(e)
            }
        }
    }

    async fn handle_async_message(&mut self, msg: NfcEventMsg) -> Result<(), NfcError> {
        log::debug!("Received async HAL message: {:?}", msg);
        match msg {
            NfcEventMsg::Event(event, status) => self.handle_async_hal_event(event, status).await,
            NfcEventMsg::Data(data) => self.handle_async_nci_data(data).await,
        }
    }

    async fn handle_async_hal_event(
        &mut self,
        event: NfcEvent,
        status: NfcStatus,
    ) -> Result<(), NfcError> {
        match event {
            NfcEvent::ERROR => {
                log::error!("HAL reported error status {:?}", status);
                Err(NfcError::Hal(status))
            }
            NfcEvent::OPEN_CPLT | NfcEvent::CLOSE_CPLT | NfcEvent::POST_INIT_CPLT => {
                log::warn!("Unexpected HAL lifecycle event {:?} in state {:?}", event, self.state);
                Err(NfcError::ProtocolError)
            }
            _ => {
                log::debug!("Ignoring unhandled HAL event {:?} in state {:?}", event, self.state);
                Ok(())
            }
        }
    }

    async fn handle_async_nci_data(&mut self, data: bytes::Bytes) -> Result<(), NfcError> {
        if Self::try_decode_control_packet::<nci::CoreResetNotification>(&data).is_some() {
            log::error!("Received unexpected CORE_RESET_NTF in state {:?}", self.state);
            self.state = NfcState::Error;
            return Err(NfcError::ProtocolError);
        }

        if let Some(ntf) = Self::try_decode_control_packet::<nci::RfFieldInfoNotification>(&data) {
            self.handle_rf_field_info_notification(ntf);
            return Ok(());
        }

        if Self::try_decode_control_packet::<nci::CoreResetResponse>(&data).is_some()
            || Self::try_decode_control_packet::<nci::CoreInitResponse>(&data).is_some()
        {
            log::warn!("Ignoring unexpected NCI response in state {:?}", self.state);
            return Ok(());
        }

        log::debug!("Ignoring unhandled NCI data in state {:?}: {:?}", self.state, data);
        Ok(())
    }

    fn handle_rf_field_info_notification(&self, ntf: nci::RfFieldInfoNotification) {
        log::debug!(
            "Received RF_FIELD_INFO_NTF {:?} in state {:?}",
            ntf.rf_field_status(),
            self.state
        );
    }

    async fn recv_control_packet<T>(&mut self, timeout_duration: Duration) -> Result<T, NfcError>
    where
        T: TryFrom<nci::ControlPacket>,
    {
        tokio::time::timeout(timeout_duration, self.recv_control_packet_inner::<T>()).await?
    }

    async fn recv_control_packet_inner<T>(&mut self) -> Result<T, NfcError>
    where
        T: TryFrom<nci::ControlPacket>,
    {
        loop {
            match self.hw_rx.recv().await.ok_or(NfcError::ChannelClosed)? {
                NfcEventMsg::Data(data) => {
                    if let Some(packet) = Self::try_decode_control_packet::<T>(&data) {
                        return Ok(packet);
                    }
                    self.handle_async_nci_data(data).await?;
                }
                NfcEventMsg::Event(event, status) => {
                    self.handle_async_hal_event(event, status).await?;
                }
            }
        }
    }

    async fn recv_hal_event(
        &mut self,
        expected_event: NfcEvent,
        timeout_duration: Duration,
    ) -> Result<NfcStatus, NfcError> {
        tokio::time::timeout(timeout_duration, self.recv_hal_event_inner(expected_event)).await?
    }

    async fn recv_hal_event_inner(
        &mut self,
        expected_event: NfcEvent,
    ) -> Result<NfcStatus, NfcError> {
        loop {
            match self.hw_rx.recv().await.ok_or(NfcError::ChannelClosed)? {
                NfcEventMsg::Event(event, status) => {
                    if event == expected_event {
                        return Ok(status);
                    }
                    self.handle_async_hal_event(event, status).await?;
                }
                NfcEventMsg::Data(data) => {
                    self.handle_async_nci_data(data).await?;
                }
            }
        }
    }

    fn try_decode_control_packet<T>(data: &[u8]) -> Option<T>
    where
        T: TryFrom<nci::ControlPacket>,
    {
        Self::decode_control_packet(data).ok().and_then(|packet| packet.try_into().ok())
    }

    fn decode_control_packet(data: &[u8]) -> Result<nci::ControlPacket, NfcError> {
        let (packet, _) = nci::ControlPacket::decode(data)?;
        Ok(packet)
    }

    async fn send_core_reset_command(&mut self) -> Result<(), NfcError> {
        self.state = NfcState::Resetting;

        let reset_cmd = nci::CoreResetCommand { len: 1, reset_type: nci::ResetType::ResetConfig };
        let core_packet: nci::CorePacket = reset_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_RESET_CMD...");
        self.hal.write(&bytes).await.map_err(|_| NfcError::InitFailed)?;
        Ok(())
    }

    async fn send_core_init_command(&mut self) -> Result<(), NfcError> {
        self.state = NfcState::Initializing;

        // Current CL targets the NCI 2.x initialization sequence. NCI 1.x uses
        // a zero-length CORE_INIT_CMD and should be added as an explicit
        // compatibility path if older controllers need support.
        let init_cmd = nci::CoreInitCommand { len: 2, feature_enable: nci::FeatureEnable {} };
        let core_packet: nci::CorePacket = init_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_INIT_CMD...");
        self.hal.write(&bytes).await.map_err(|_| NfcError::InitFailed)?;
        Ok(())
    }

    fn ensure_hal_status_ok(status: NfcStatus, name: &str) -> Result<(), NfcError> {
        if status != NfcStatus::OK {
            log::error!("{} returned status {:?}", name, status);
            return Err(NfcError::InitFailed);
        }
        Ok(())
    }

    fn verify_core_reset_response(rsp: &nci::CoreResetResponse) -> Result<(), NfcError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("CORE_RESET_RSP returned status {:?}", rsp.status());
            return Err(NfcError::InitFailed);
        }
        log::debug!("Received CORE_RESET_RSP");
        Ok(())
    }

    fn verify_core_init_response(rsp: &nci::CoreInitResponse) -> Result<(), NfcError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("CORE_INIT_RSP returned status {:?}", rsp.status());
            return Err(NfcError::InitFailed);
        }
        log::debug!("Received CORE_INIT_RSP");
        Ok(())
    }
}
