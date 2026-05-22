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
use crate::connection::{ConnectionEvent, ConnectionManager};
use crate::discovery::{
    DiscoveryEvent, DiscoveryManager, DiscoveryOutcome, EnableDiscoveryAction,
    default_mapping_configurations, poll_discovery_configurations,
};
use crate::error::{NfcError, StackError};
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
pub(crate) enum NciCommand {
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
    /// Enable minimal RF discovery using the current framework policy inputs.
    EnableDiscovery {
        /// Framework polling technology bit mask.
        tech_mask: i32,
        /// Whether low-power polling is enabled by framework policy.
        enable_low_power_polling: bool,
        /// Whether reader mode is enabled by framework policy.
        enable_reader_mode: bool,
        /// Whether host routing is enabled by framework policy.
        enable_host_routing: bool,
        /// Whether this request is restarting existing discovery.
        restart: bool,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
}

/// The core async actor responsible for handling NCI state and commands.
pub(crate) struct Actor {
    fw_rx: mpsc::Receiver<NciCommand>,
    hal: Strong<dyn INfcAsync<Tokio>>,
    hw_rx: mpsc::Receiver<NfcEventMsg>,
    callback: Strong<dyn INfcClientCallback>,
    state: NfcState,
    discovery: DiscoveryManager,
    connections: ConnectionManager,
    capabilities: HalCapabilities,
    policy: FrameworkPolicy,
}

impl Actor {
    /// Creates a new Actor.
    pub fn new(hal: Strong<dyn INfcAsync<Tokio>>, fw_rx: mpsc::Receiver<NciCommand>) -> Self {
        let (hw_tx, hw_rx) = mpsc::channel(32);
        let callback = crate::hal::callback::create_callback(hw_tx);
        Self {
            fw_rx,
            hal,
            hw_rx,
            callback,
            state: NfcState::Uninitialized,
            discovery: DiscoveryManager::new(),
            connections: ConnectionManager::new(),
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
                Err(StackError::ChannelClosed) => break,
                Err(e) => self.handle_actor_error(e).await,
            }
        }
        log::info!("Event loop stopped");
    }

    async fn inner(&mut self) -> Result<(), StackError> {
        tokio::select! {
            Some(cmd) = self.fw_rx.recv() => {
                self.handle_command(cmd).await
            }
            Some(msg) = self.hw_rx.recv() => self.handle_async_message(msg).await,
            else => Err(StackError::ChannelClosed),
        }
    }

    async fn handle_actor_error(&mut self, error: StackError) {
        log::error!("NFC actor error: {:?}", error);
        self.enter_error_state();
    }

    fn enter_error_state(&mut self) {
        self.state = NfcState::Error;
        self.discovery.reset();
        self.connections.reset();
        self.capabilities.clear();
    }

    async fn handle_command(&mut self, cmd: NciCommand) -> Result<(), StackError> {
        match cmd {
            NciCommand::Initialize(reply) => self.handle_initialize(reply).await,
            NciCommand::Deinitialize(reply) => self.handle_deinitialize(reply).await,
            NciCommand::GetNciVersion(reply) => {
                let _ = reply.send(self.get_nci_version());
                Ok(())
            }
            NciCommand::GetMaxRoutingTableSize(reply) => {
                let _ = reply.send(self.get_max_routing_table_size());
                Ok(())
            }
            NciCommand::GetAidTableSize(reply) => {
                let _ = reply.send(self.get_aid_table_size());
                Ok(())
            }
            NciCommand::SetScreenState { screen_state_mask, always_poll, reply } => {
                self.policy.set_screen_state(screen_state_mask, always_poll);
                self.log_policy("set screen state");
                let _ = reply.send(Ok(()));
                Ok(())
            }
            NciCommand::SetDiscoveryTech { poll_tech, listen_tech, reply } => {
                self.policy.set_discovery_tech(poll_tech, listen_tech);
                self.log_policy("set discovery tech");
                let _ = reply.send(Ok(()));
                Ok(())
            }
            NciCommand::ResetDiscoveryTech(reply) => {
                self.policy.reset_discovery_tech();
                self.log_policy("reset discovery tech");
                let _ = reply.send(Ok(()));
                Ok(())
            }
            NciCommand::SetNfcSecure { enable, reply } => {
                self.policy.set_nfc_secure(enable);
                self.log_policy("set NFC secure");
                let _ = reply.send(Ok(true));
                Ok(())
            }
            NciCommand::EnableDiscovery {
                tech_mask,
                enable_low_power_polling,
                enable_reader_mode,
                enable_host_routing,
                restart,
                reply,
            } => {
                self.handle_enable_discovery(
                    tech_mask,
                    enable_low_power_polling,
                    enable_reader_mode,
                    enable_host_routing,
                    restart,
                    reply,
                )
                .await
            }
        }
    }

    fn log_policy(&self, reason: &str) {
        log::info!("Framework NFC policy updated after {}: {}", reason, self.policy.describe());
    }

    fn ensure_initialized(&self) -> Result<(), NfcError> {
        if self.state == NfcState::Idle { Ok(()) } else { Err(NfcError::NotInitialized) }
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

    async fn handle_initialize(
        &mut self,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        if self.state != NfcState::Uninitialized {
            let err = if self.state == NfcState::Error {
                NfcError::InitFailed
            } else {
                NfcError::AlreadyInitialized
            };
            let _ = reply.send(Err(err));
            return Ok(());
        }
        let result = self.do_initialize().await;
        let reply_val = match &result {
            Ok(()) => Ok(()),
            Err(_) => Err(NfcError::InitFailed),
        };
        let _ = reply.send(reply_val);
        result
    }

    async fn do_initialize(&mut self) -> Result<(), StackError> {
        let mut hal_opened = false;
        let result = self.do_initialize_sequence(&mut hal_opened).await;
        match result {
            Ok(()) => Ok(()),
            Err(e) if hal_opened => {
                log::error!("Encountered {e:?} while initializing, attempting to recover");
                self.cleanup_failed_initialize(e).await
            }
            Err(e) => {
                self.state = NfcState::Uninitialized;
                Err(e)
            }
        }
    }

    async fn do_initialize_sequence(&mut self, hal_opened: &mut bool) -> Result<(), StackError> {
        self.state = NfcState::OpeningHal;
        self.discovery.reset();
        self.connections.reset();
        self.capabilities.clear();

        log::info!("Calling async HAL open()...");
        self.hal.open(&self.callback).await.map_err(|_| StackError::HalDesync)?;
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
        self.hal.coreInitialized().await.map_err(|_| StackError::HalDesync)?;

        let status = self.recv_hal_event(NfcEvent::POST_INIT_CPLT, HAL_POST_INIT_TIMEOUT).await?;
        Self::ensure_hal_status_ok(status, "POST_INIT_CPLT")?;

        self.state = NfcState::Idle;
        log::info!("Actor boot sequence complete");
        Ok(())
    }

    async fn cleanup_failed_initialize(
        &mut self,
        original_error: StackError,
    ) -> Result<(), StackError> {
        log::info!("Closing HAL after initialization failure...");
        self.state = NfcState::Closing;

        if let Err(e) = self.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close during initialization cleanup failed: {:?}", e);
            self.state = NfcState::Error;
            self.discovery.reset();
            self.connections.reset();
            self.capabilities.clear();
            return Err(StackError::HalError(e));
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

        self.discovery.reset();
        self.connections.reset();
        self.capabilities.clear();
        Err(original_error)
    }

    async fn handle_deinitialize(
        &mut self,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        if self.state == NfcState::Uninitialized {
            let _ = reply.send(Err(NfcError::DeinitFailed));
            return Ok(());
        }
        let result = self.do_deinitialize().await;
        match result {
            Ok(()) => {
                let _ = reply.send(Ok(()));
                Ok(())
            }
            Err(StackError::Timeout(elapsed)) => {
                let _ = reply.send(Err(NfcError::Timeout(elapsed)));
                Ok(())
            }
            Err(e) => {
                let _ = reply.send(Err(NfcError::DeinitFailed));
                Err(e)
            }
        }
    }

    async fn do_deinitialize(&mut self) -> Result<(), StackError> {
        log::info!("Calling async HAL close()...");
        self.state = NfcState::Closing;
        if let Err(e) = self.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close failed: {:?}", e);
            self.state = NfcState::Error;
            self.discovery.reset();
            self.connections.reset();
            self.capabilities.clear();
            return Err(StackError::HalError(e));
        }

        log::info!("Waiting for CLOSE_CPLT...");
        match self.recv_hal_event(NfcEvent::CLOSE_CPLT, HAL_CLOSE_TIMEOUT).await {
            Ok(status) if status == NfcStatus::OK => {
                self.state = NfcState::Uninitialized;
                self.discovery.reset();
                self.connections.reset();
                self.capabilities.clear();
                Ok(())
            }
            Ok(status) => {
                log::error!("CLOSE_CPLT returned status {:?}", status);
                self.state = NfcState::Error;
                self.discovery.reset();
                self.connections.reset();
                self.capabilities.clear();
                Err(StackError::Hal(status))
            }
            Err(e) => {
                log::error!("Failed waiting for CLOSE_CPLT: {:?}", e);
                self.state = NfcState::Error;
                self.discovery.reset();
                self.connections.reset();
                self.capabilities.clear();
                Err(e)
            }
        }
    }

    async fn handle_enable_discovery(
        &mut self,
        tech_mask: i32,
        enable_low_power_polling: bool,
        enable_reader_mode: bool,
        enable_host_routing: bool,
        restart: bool,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        if let Err(e) = self.ensure_initialized() {
            let _ = reply.send(Err(e));
            return Ok(());
        }
        match self.discovery.begin_enable(restart) {
            Ok(EnableDiscoveryAction::Start) => {}
            Ok(EnableDiscoveryAction::AlreadyEnabled) => {
                let _ = reply.send(Ok(()));
                return Ok(());
            }
            Err(err) => {
                log::error!("Enable discovery failed: {:?}", err);
                let nfc_err = match err {
                    StackError::Unsupported(s) => NfcError::Unsupported(s),
                    _ => NfcError::Internal,
                };
                let _ = reply.send(Err(nfc_err));
                return Ok(());
            }
        }
        match self
            .do_enable_discovery(
                tech_mask,
                enable_low_power_polling,
                enable_reader_mode,
                enable_host_routing,
                restart,
            )
            .await
        {
            Ok(()) => {
                let _ = reply.send(Ok(()));
                Ok(())
            }
            Err(StackError::Timeout(elapsed)) => {
                log::error!("Enable discovery timed out: {:?}", elapsed);
                let _ = reply.send(Err(NfcError::Timeout(elapsed)));
                Ok(())
            }
            Err(e) => {
                log::error!("Enable discovery failed with stack error: {:?}", e);
                let _ = reply.send(Err(NfcError::Internal));
                Err(e)
            }
        }
    }

    async fn do_enable_discovery(
        &mut self,
        tech_mask: i32,
        enable_low_power_polling: bool,
        enable_reader_mode: bool,
        enable_host_routing: bool,
        restart: bool,
    ) -> Result<(), StackError> {
        log::info!(
            "Enabling RF discovery: tech_mask=0x{:x} low_power={} reader_mode={} host_routing={} restart={} policy={}",
            tech_mask,
            enable_low_power_polling,
            enable_reader_mode,
            enable_host_routing,
            restart,
            self.policy.describe()
        );

        if restart {
            log::info!("Restarting RF discovery from state {:?}", self.discovery.state());
            self.discovery.reset();
        }

        let configurations = poll_discovery_configurations(tech_mask);
        if configurations.is_empty() {
            log::warn!("No polling technologies requested; leaving RF discovery disabled");
            return Ok(());
        }

        self.send_rf_discover_map_command(default_mapping_configurations()).await?;
        let rsp =
            self.recv_control_packet::<nci::RfDiscoverMapResponse>(NCI_RESPONSE_TIMEOUT).await?;
        Self::verify_rf_discover_map_response(&rsp)?;

        self.send_rf_discover_command(configurations).await?;
        let rsp = self.recv_control_packet::<nci::RfDiscoverResponse>(NCI_RESPONSE_TIMEOUT).await?;
        Self::verify_rf_discover_response(&rsp)?;

        let outcome = self.discovery.complete_enable()?;
        self.handle_discovery_outcome(outcome)?;
        log::info!("RF discovery enabled");
        Ok(())
    }

    async fn handle_async_message(&mut self, msg: NfcEventMsg) -> Result<(), StackError> {
        log::debug!("Received async HAL message: {:?}", msg);
        match msg {
            NfcEventMsg::Event(event, status) => self.handle_async_hal_event(event, status).await,
            NfcEventMsg::DataPacket(packet) => self.handle_async_data_packet(packet).await,
            NfcEventMsg::ControlPacket(packet) => self.handle_async_control_packet(packet).await,
        }
    }

    async fn handle_async_hal_event(
        &mut self,
        event: NfcEvent,
        status: NfcStatus,
    ) -> Result<(), StackError> {
        match event {
            NfcEvent::ERROR => {
                log::error!("HAL reported error status {:?}", status);
                self.enter_error_state();
                Err(StackError::Hal(status))
            }
            NfcEvent::OPEN_CPLT | NfcEvent::CLOSE_CPLT | NfcEvent::POST_INIT_CPLT => {
                log::warn!("Unexpected HAL lifecycle event {:?} in state {:?}", event, self.state);
                self.enter_error_state();
                Err(StackError::ProtocolError)
            }
            _ => {
                log::debug!("Ignoring unhandled HAL event {:?} in state {:?}", event, self.state);
                Ok(())
            }
        }
    }

    async fn handle_async_data_packet(
        &mut self,
        packet: nci::DataPacket,
    ) -> Result<(), StackError> {
        let events = self.connections.handle_data(&packet);
        self.handle_connection_events(events)?;
        Ok(())
    }

    async fn handle_async_control_packet(
        &mut self,
        packet: nci::ControlPacket,
    ) -> Result<(), StackError> {
        if nci::CoreResetNotification::try_from(&packet).is_ok() {
            log::error!("Received unexpected CORE_RESET_NTF in state {:?}", self.state);
            self.enter_error_state();
            return Err(StackError::ProtocolError);
        }

        if let Ok(ntf) = nci::CoreGenericErrorNotification::try_from(&packet) {
            return self.handle_core_generic_error_notification(ntf);
        }

        if let Ok(ntf) = nci::CoreInterfaceErrorNotification::try_from(&packet) {
            return self.handle_core_interface_error_notification(ntf);
        }

        if let Ok(ntf) = nci::CoreConnCreditsNotification::try_from(&packet) {
            let events = self.connections.handle_core_conn_credits_notification(&ntf);
            self.handle_connection_events(events)?;
            return Ok(());
        }

        if let Ok(ntf) = nci::RfFieldInfoNotification::try_from(&packet) {
            self.handle_rf_field_info_notification(ntf)?;
            return Ok(());
        }

        if let Ok(ntf) = nci::RfDiscoverNotification::try_from(&packet) {
            self.handle_rf_discover_notification(ntf)?;
            return Ok(());
        }

        if let Ok(ntf) = nci::RfIntfActivatedNotification::try_from(&packet) {
            self.handle_rf_intf_activated_notification(ntf).await?;
            return Ok(());
        }

        if let Ok(rsp) = nci::RfDeactivateResponse::try_from(&packet) {
            Self::verify_rf_deactivate_response(&rsp)?;
            return Ok(());
        }

        if let Ok(ntf) = nci::RfDeactivateNotification::try_from(&packet) {
            self.handle_rf_deactivate_notification(ntf)?;
            return Ok(());
        }

        if nci::CoreResetResponse::try_from(&packet).is_ok()
            || nci::CoreInitResponse::try_from(&packet).is_ok()
        {
            log::warn!("Ignoring unexpected NCI response in state {:?}", self.state);
            return Ok(());
        }

        log::debug!(
            "Ignoring unhandled NCI control packet in state {:?} rf_state {:?}: {:?}",
            self.state,
            self.discovery.state(),
            packet
        );
        Ok(())
    }

    fn handle_core_generic_error_notification(
        &mut self,
        ntf: nci::CoreGenericErrorNotification,
    ) -> Result<(), StackError> {
        if let Some(outcome) = self.discovery.handle_core_generic_error(ntf.status())? {
            self.handle_discovery_outcome(outcome)?;
            return Ok(());
        }
        log::error!(
            "Received CORE_GENERIC_ERROR_NTF status={:?} in state {:?} rf_state={:?}",
            ntf.status(),
            self.state,
            self.discovery.state()
        );
        self.enter_error_state();
        Err(StackError::NciCoreError(ntf.status()))
    }

    fn handle_core_interface_error_notification(
        &mut self,
        ntf: nci::CoreInterfaceErrorNotification,
    ) -> Result<(), StackError> {
        let conn_id = ntf.conn_id();
        log::error!(
            "Received CORE_INTERFACE_ERROR_NTF status={:?} conn_id=0x{:02x} in state {:?} rf_state={:?}",
            ntf.status(),
            conn_id,
            self.state,
            self.discovery.state()
        );
        let connection_events = self.connections.handle_interface_error(ntf.status(), conn_id);
        self.handle_connection_events(connection_events)?;
        self.enter_error_state();
        Err(StackError::NciInterfaceError { status: ntf.status(), conn_id })
    }

    fn handle_rf_field_info_notification(
        &mut self,
        ntf: nci::RfFieldInfoNotification,
    ) -> Result<(), StackError> {
        let outcome = self.discovery.handle_field_info_notification(ntf)?;
        self.handle_discovery_outcome(outcome)
    }

    fn handle_rf_discover_notification(
        &mut self,
        ntf: nci::RfDiscoverNotification,
    ) -> Result<(), StackError> {
        let outcome = self.discovery.handle_discover_notification(ntf)?;
        self.handle_discovery_outcome(outcome)
    }

    async fn handle_rf_intf_activated_notification(
        &mut self,
        ntf: nci::RfIntfActivatedNotification,
    ) -> Result<(), StackError> {
        let outcome = self.discovery.handle_activation_notification(ntf)?;
        if let Some(DiscoveryEvent::Activated(activation)) = outcome.event.as_ref() {
            self.connections.configure_static_rf(
                activation.max_data_packet_payload_size,
                activation.initial_number_of_credits,
            );
        }
        self.handle_discovery_outcome(outcome)?;

        // Temporary M2 scaffolding: until tag dispatch/transceive/deactivation
        // is implemented, release the activated endpoint so polling can continue.
        if let Err(e) = self.send_rf_deactivate_command(nci::DeactivationType::Discovery).await {
            log::warn!("Failed to request RF discovery after activation: {:?}", e);
        }
        Ok(())
    }

    fn handle_rf_deactivate_notification(
        &mut self,
        ntf: nci::RfDeactivateNotification,
    ) -> Result<(), StackError> {
        let outcome = self.discovery.handle_deactivate_notification(ntf)?;
        self.connections.reset_static_rf();
        self.handle_discovery_outcome(outcome)
    }

    fn handle_discovery_outcome(&self, outcome: DiscoveryOutcome) -> Result<(), StackError> {
        if outcome.previous_state != outcome.next_state {
            log::debug!(
                "Handled RF discovery transition {} -> {}",
                outcome.previous_state,
                outcome.next_state
            );
        }
        if let Some(event) = outcome.event {
            self.handle_discovery_event(event)?;
        }
        Ok(())
    }

    fn handle_discovery_event(&self, event: DiscoveryEvent) -> Result<(), StackError> {
        match event {
            DiscoveryEvent::FieldChanged { status } => {
                log::debug!("RF discovery field changed: status={:?}", status);
            }
            DiscoveryEvent::TargetDiscovered {
                rf_discovery_id,
                rf_protocol,
                technology_and_mode,
                rf_technology_specific_parameters,
                notification_type,
            } => {
                log::debug!(
                    "RF target discovered: id={:?} protocol={:?} tech_mode={:?} tech_params_len={} notification_type={:?}",
                    rf_discovery_id,
                    rf_protocol,
                    technology_and_mode,
                    rf_technology_specific_parameters.len(),
                    notification_type
                );
            }
            DiscoveryEvent::Activated(activation) => {
                log::debug!("RF endpoint activated: {:?}", activation);
            }
            DiscoveryEvent::Deactivated { deactivation_type, deactivation_reason } => {
                log::debug!(
                    "RF endpoint deactivated: type={:?} reason={:?}",
                    deactivation_type,
                    deactivation_reason
                );
            }
            DiscoveryEvent::GenericError { status } => {
                log::debug!("RF discovery generic error: status={:?}", status);
            }
        }
        Ok(())
    }

    fn handle_connection_events(&self, events: Vec<ConnectionEvent>) -> Result<(), StackError> {
        for event in events {
            self.handle_connection_event(event)?;
        }
        Ok(())
    }

    fn handle_connection_event(&self, event: ConnectionEvent) -> Result<(), StackError> {
        match event {
            ConnectionEvent::StaticRfData { payload } => {
                log::debug!("Static RF DATA available: payload_len={}", payload.len());
            }
            ConnectionEvent::StaticRfFragmentBuffered { fragment_len, buffered_len } => {
                log::debug!(
                    "Buffered static RF DATA fragment: fragment_len={} buffered_len={}",
                    fragment_len,
                    buffered_len
                );
            }
            ConnectionEvent::CreditsUpdated { conn_id, added_credits, total_credits } => {
                log::debug!(
                    "Connection credits updated: conn_id=0x{:02x} added={} total={:?}",
                    conn_id,
                    added_credits,
                    total_credits
                );
            }
            ConnectionEvent::UnsupportedDynamicData { conn_id, payload_len } => {
                log::debug!(
                    "Ignoring DATA for unsupported dynamic conn_id=0x{:02x}, payload_len={}",
                    conn_id,
                    payload_len
                );
            }
            ConnectionEvent::UnexpectedStaticRfData { payload_len } => {
                log::warn!(
                    "Ignoring static RF DATA while no RF endpoint is active: payload_len={}",
                    payload_len
                );
            }
            ConnectionEvent::InterfaceError { conn_id, status } => {
                log::warn!(
                    "Connection interface error: conn_id=0x{:02x} status={:?}",
                    conn_id,
                    status
                );
            }
        }
        Ok(())
    }

    async fn recv_control_packet<T>(&mut self, timeout_duration: Duration) -> Result<T, StackError>
    where
        for<'a> T: TryFrom<&'a nci::ControlPacket>,
    {
        tokio::time::timeout(timeout_duration, self.recv_control_packet_inner::<T>()).await?
    }

    async fn recv_control_packet_inner<T>(&mut self) -> Result<T, StackError>
    where
        for<'a> T: TryFrom<&'a nci::ControlPacket>,
    {
        loop {
            match self.hw_rx.recv().await.ok_or(StackError::ChannelClosed)? {
                NfcEventMsg::ControlPacket(packet) => {
                    if let Ok(specialized) = T::try_from(&packet) {
                        return Ok(specialized);
                    }
                    self.handle_async_control_packet(packet).await?;
                }
                NfcEventMsg::DataPacket(packet) => {
                    self.handle_async_data_packet(packet).await?;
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
    ) -> Result<NfcStatus, StackError> {
        tokio::time::timeout(timeout_duration, self.recv_hal_event_inner(expected_event)).await?
    }

    async fn recv_hal_event_inner(
        &mut self,
        expected_event: NfcEvent,
    ) -> Result<NfcStatus, StackError> {
        loop {
            match self.hw_rx.recv().await.ok_or(StackError::ChannelClosed)? {
                NfcEventMsg::Event(event, status) => {
                    if event == expected_event {
                        return Ok(status);
                    }
                    self.handle_async_hal_event(event, status).await?;
                }
                NfcEventMsg::DataPacket(packet) => {
                    self.handle_async_data_packet(packet).await?;
                }
                NfcEventMsg::ControlPacket(packet) => {
                    self.handle_async_control_packet(packet).await?;
                }
            }
        }
    }

    fn rf_discover_map_payload_length(mapping_count: usize) -> Result<u8, StackError> {
        u8::try_from(1 + mapping_count * 3).map_err(|_| StackError::ProtocolError)
    }

    fn rf_discover_payload_length(configuration_count: usize) -> Result<u8, StackError> {
        u8::try_from(1 + configuration_count * 2).map_err(|_| StackError::ProtocolError)
    }

    async fn send_rf_discover_map_command(
        &mut self,
        mapping_configurations: Vec<nci::MappingConfiguration>,
    ) -> Result<(), StackError> {
        let cmd = nci::RfDiscoverMapCommand {
            len: Self::rf_discover_map_payload_length(mapping_configurations.len())?,
            mapping_configurations,
        };
        let rf_packet: nci::RfPacket = cmd.try_into()?;
        let bytes = rf_packet.encode_to_bytes()?;

        log::debug!("Sending RF_DISCOVER_MAP_CMD...");
        self.hal.write(&bytes).await.map_err(StackError::HalError)?;
        Ok(())
    }

    async fn send_rf_discover_command(
        &mut self,
        configurations: Vec<nci::DiscoverConfiguration>,
    ) -> Result<(), StackError> {
        let cmd = nci::RfDiscoverCommand {
            len: Self::rf_discover_payload_length(configurations.len())?,
            configurations,
        };
        let rf_packet: nci::RfPacket = cmd.try_into()?;
        let bytes = rf_packet.encode_to_bytes()?;

        log::debug!("Sending RF_DISCOVER_CMD...");
        self.hal.write(&bytes).await.map_err(StackError::HalError)?;
        Ok(())
    }

    async fn send_rf_deactivate_command(
        &mut self,
        deactivation_type: nci::DeactivationType,
    ) -> Result<(), StackError> {
        log::debug!("Sending RF_DEACTIVATE_CMD type={:?}...", deactivation_type);
        let cmd = nci::RfDeactivateCommand { len: 1, deactivation_type };
        let rf_packet: nci::RfPacket = cmd.try_into()?;
        let bytes = rf_packet.encode_to_bytes()?;

        self.hal.write(&bytes).await.map_err(StackError::HalError)?;
        Ok(())
    }

    async fn send_core_reset_command(&mut self) -> Result<(), StackError> {
        self.state = NfcState::Resetting;

        let reset_cmd = nci::CoreResetCommand { len: 1, reset_type: nci::ResetType::ResetConfig };
        let core_packet: nci::CorePacket = reset_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_RESET_CMD...");
        self.hal.write(&bytes).await.map_err(StackError::HalError)?;
        Ok(())
    }

    async fn send_core_init_command(&mut self) -> Result<(), StackError> {
        self.state = NfcState::Initializing;

        // Current CL targets the NCI 2.x initialization sequence. NCI 1.x uses
        // a zero-length CORE_INIT_CMD and should be added as an explicit
        // compatibility path if older controllers need support.
        let init_cmd = nci::CoreInitCommand { len: 2, feature_enable: nci::FeatureEnable {} };
        let core_packet: nci::CorePacket = init_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_INIT_CMD...");
        self.hal.write(&bytes).await.map_err(StackError::HalError)?;
        Ok(())
    }

    fn ensure_hal_status_ok(status: NfcStatus, name: &str) -> Result<(), StackError> {
        if status != NfcStatus::OK {
            log::error!("{} returned status {:?}", name, status);
            return Err(StackError::Hal(status));
        }
        Ok(())
    }

    fn verify_core_reset_response(rsp: &nci::CoreResetResponse) -> Result<(), StackError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("CORE_RESET_RSP returned status {:?}", rsp.status());
            return Err(StackError::NciResponseError(rsp.status()));
        }
        log::debug!("Received CORE_RESET_RSP");
        Ok(())
    }

    fn verify_core_init_response(rsp: &nci::CoreInitResponse) -> Result<(), StackError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("CORE_INIT_RSP returned status {:?}", rsp.status());
            return Err(StackError::NciResponseError(rsp.status()));
        }
        log::debug!("Received CORE_INIT_RSP");
        Ok(())
    }

    fn verify_rf_discover_map_response(rsp: &nci::RfDiscoverMapResponse) -> Result<(), StackError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("RF_DISCOVER_MAP_RSP returned status {:?}", rsp.status());
            return Err(StackError::NciResponseError(rsp.status()));
        }
        log::debug!("Received RF_DISCOVER_MAP_RSP");
        Ok(())
    }

    fn verify_rf_discover_response(rsp: &nci::RfDiscoverResponse) -> Result<(), StackError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("RF_DISCOVER_RSP returned status {:?}", rsp.status());
            return Err(StackError::NciResponseError(rsp.status()));
        }
        log::debug!("Received RF_DISCOVER_RSP");
        Ok(())
    }

    fn verify_rf_deactivate_response(rsp: &nci::RfDeactivateResponse) -> Result<(), StackError> {
        if rsp.status() != nci::Status::Ok {
            log::error!("RF_DEACTIVATE_RSP returned status {:?}", rsp.status());
            return Err(StackError::NciResponseError(rsp.status()));
        }
        log::debug!("Received RF_DEACTIVATE_RSP");
        Ok(())
    }
}
