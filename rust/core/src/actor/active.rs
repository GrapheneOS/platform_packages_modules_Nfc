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

//! NFC Stack in a live state

use crate::capabilities::HalCapabilities;
use crate::config::Config;
use crate::connection::{ConnectionEvent, ConnectionManager};
use crate::discovery::{
    DiscoveryEvent, DiscoveryManager, DiscoveryOutcome, EnableDiscoveryAction, RfState,
};
use crate::error::{NfcError, StackError};
use crate::framework;
use crate::message::NfcEventMsg;
use crate::packets::nci;
use crate::policy::FrameworkPolicy;
use crate::routing::RoutingManager;
use tokio::sync::mpsc;
use tokio::sync::oneshot;

use super::{Actor, Command};

pub(crate) enum ControlOutcome {
    Handled { connection_events: Vec<ConnectionEvent> },
    NotHandled,
}

bitflags::bitflags! {
    #[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
    pub struct PollTech: i32 {
        const A = 0x01;
        const B = 0x02;
        const F = 0x04;
        const V = 0x08;
    }
}

bitflags::bitflags! {
    #[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
    pub struct ListenTech: i32 {
        const A = 0x40;
        const B = 0x80;
        const F = 0x100;
    }
}

pub(crate) struct Active {
    discovery: DiscoveryManager,
    pub(crate) connections: ConnectionManager,
    capabilities: HalCapabilities,
    policy: FrameworkPolicy,
    routing: RoutingManager,
    event_tx: mpsc::UnboundedSender<framework::Event>,
}

impl Active {
    pub(crate) fn handle_data(&mut self, packet: &nci::DataPacket) -> Vec<ConnectionEvent> {
        self.connections.handle_data(packet)
    }

    pub(crate) fn handle_async_control_packet(
        &mut self,
        packet: &nci::ControlPacket,
    ) -> Result<ControlOutcome, StackError> {
        use nci::ControlPacketChild::*;
        use nci::CorePacketChild::*;
        use nci::RfPacketChild::*;

        match packet.specialize()? {
            CorePacket(core_packet) => match core_packet.specialize()? {
                CoreConnCreditsNotification(ntf) => {
                    let events = self.connections.handle_core_conn_credits_notification(&ntf);
                    Ok(ControlOutcome::Handled { connection_events: events })
                }
                CoreInterfaceErrorNotification(ntf) => {
                    let events =
                        self.connections.handle_interface_error(ntf.status(), ntf.conn_id());
                    Ok(ControlOutcome::Handled { connection_events: events })
                }
                CoreGenericErrorNotification(ntf) => {
                    if let Some(outcome) = self.discovery.handle_core_generic_error(ntf.status())? {
                        self.handle_discovery_outcome(outcome)?;
                        Ok(ControlOutcome::Handled { connection_events: Vec::new() })
                    } else {
                        Ok(ControlOutcome::NotHandled)
                    }
                }
                _ => Ok(ControlOutcome::NotHandled),
            },
            RfPacket(rf_packet) => match rf_packet.specialize()? {
                RfFieldInfoNotification(ntf) => {
                    let outcome = self.discovery.handle_field_info_notification(ntf)?;
                    self.handle_discovery_outcome(outcome)?;
                    Ok(ControlOutcome::Handled { connection_events: Vec::new() })
                }
                RfDiscoverNotification(ntf) => {
                    let outcome = self.discovery.handle_discover_notification(ntf)?;
                    self.handle_discovery_outcome(outcome)?;
                    Ok(ControlOutcome::Handled { connection_events: Vec::new() })
                }
                RfDeactivateNotification(ntf) => {
                    let outcome = self.discovery.handle_deactivate_notification(ntf)?;
                    self.connections.reset_static_rf();
                    self.handle_discovery_outcome(outcome)?;
                    Ok(ControlOutcome::Handled { connection_events: Vec::new() })
                }
                _ => Ok(ControlOutcome::NotHandled),
            },
            _ => Ok(ControlOutcome::NotHandled),
        }
    }

    pub(crate) fn new(
        capabilities: HalCapabilities,
        event_tx: mpsc::UnboundedSender<framework::Event>,
        config: Config,
    ) -> Self {
        Self {
            capabilities,
            discovery: DiscoveryManager::new(),
            connections: ConnectionManager::new(),
            routing: RoutingManager::new(&config),
            policy: FrameworkPolicy::default(),
            event_tx,
        }
    }

    fn send_fw_event(&self, event: framework::Event) {
        if let Err(e) = self.event_tx.send(event) {
            log::warn!("Failed to send framework event: {:?}", e);
        }
    }

    fn log_policy(&self, reason: &str) {
        log::info!("Framework NFC policy updated after {}: {}", reason, self.policy.describe());
    }

    fn get_nci_version(&self) -> u8 {
        self.capabilities.nci_version()
    }

    fn get_max_routing_table_size(&self) -> u16 {
        self.capabilities.max_routing_table_size()
    }

    fn get_aid_table_size(&self) -> u16 {
        self.capabilities.aid_table_size()
    }

    fn discovery_configurations(
        poll_tech: PollTech,
        listen_tech: ListenTech,
    ) -> Vec<nci::DiscoverConfiguration> {
        let mut configs = Vec::new();

        configs.extend(poll_tech.iter().filter_map(|flag| {
            let technology_and_mode = match flag {
                PollTech::A => nci::RfTechnologyAndMode::NfcAPassivePollMode,
                PollTech::B => nci::RfTechnologyAndMode::NfcBPassivePollMode,
                PollTech::F => nci::RfTechnologyAndMode::NfcFPassivePollMode,
                PollTech::V => nci::RfTechnologyAndMode::NfcVPassivePollMode,
                _ => return None,
            };
            Some(nci::DiscoverConfiguration { technology_and_mode, discovery_frequency: 1 })
        }));

        configs.extend(listen_tech.iter().filter_map(|flag| {
            let technology_and_mode = match flag {
                ListenTech::A => nci::RfTechnologyAndMode::NfcAPassiveListenMode,
                ListenTech::B => nci::RfTechnologyAndMode::NfcBPassiveListenMode,
                ListenTech::F => nci::RfTechnologyAndMode::NfcFPassiveListenMode,
                _ => return None,
            };
            Some(nci::DiscoverConfiguration { technology_and_mode, discovery_frequency: 1 })
        }));

        configs
    }

    fn mapping_configurations() -> Vec<nci::MappingConfiguration> {
        fn poll_and_listen_mode() -> nci::MappingConfigurationMode {
            nci::MappingConfigurationMode {
                listen_mode: nci::FeatureFlag::Enabled,
                poll_mode: nci::FeatureFlag::Enabled,
            }
        }

        vec![
            nci::MappingConfiguration {
                rf_protocol: nci::RfProtocolType::IsoDep,
                mode: poll_and_listen_mode(),
                rf_interface: nci::RfInterfaceType::IsoDep,
            },
            nci::MappingConfiguration {
                rf_protocol: nci::RfProtocolType::NfcDep,
                mode: poll_and_listen_mode(),
                rf_interface: nci::RfInterfaceType::NfcDep,
            },
        ]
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
                self.send_fw_event(framework::Event::RfFieldChanged { status });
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
                self.send_fw_event(framework::Event::RfTargetDiscovered {
                    rf_discovery_id,
                    rf_protocol,
                    technology_and_mode,
                    rf_technology_specific_parameters,
                    notification_type,
                });
            }
            DiscoveryEvent::Activated(activation) => {
                log::debug!("RF endpoint activated: {:?}", activation);
                self.send_fw_event(framework::Event::RfActivated { activation });
            }
            DiscoveryEvent::Deactivated { deactivation_type, deactivation_reason } => {
                log::debug!(
                    "RF endpoint deactivated: type={:?} reason={:?}",
                    deactivation_type,
                    deactivation_reason
                );
                self.send_fw_event(framework::Event::RfDeactivated {
                    deactivation_type,
                    deactivation_reason,
                });
            }
            DiscoveryEvent::GenericError { status } => {
                log::debug!("RF discovery generic error: status={:?}", status);
                self.send_fw_event(framework::Event::RfDiscoveryError { status });
            }
        }
        Ok(())
    }
}

impl Actor {
    pub(crate) async fn handle_active_command(
        &mut self,
        cmd: Command,
    ) -> Result<Option<Command>, StackError> {
        let Some(active) = self.active.as_mut() else { return Ok(Some(cmd)) };
        match cmd {
            Command::Initialize { .. } => {
                cmd.fail(NfcError::AlreadyInitialized);
            }
            Command::Deinitialize(reply) => self.handle_deinitialize(reply).await?,
            Command::GetNciVersion(reply) => _ = reply.send(Ok(active.get_nci_version())),
            Command::GetMaxRoutingTableSize(reply) => {
                _ = reply.send(Ok(active.get_max_routing_table_size()))
            }
            Command::GetAidTableSize(reply) => _ = reply.send(Ok(active.get_aid_table_size())),
            Command::SetScreenState { screen_state_mask, always_poll, reply } => {
                active.policy.set_screen_state(screen_state_mask, always_poll);
                active.log_policy("set screen state");
                let _ = reply.send(Ok(()));
            }
            Command::SetDiscoveryTech { poll_tech, listen_tech, reply } => {
                active.policy.set_discovery_tech(poll_tech, listen_tech);
                active.log_policy("set discovery tech");
                let _ = reply.send(Ok(()));
            }
            Command::ResetDiscoveryTech(reply) => {
                active.policy.reset_discovery_tech();
                active.log_policy("reset discovery tech");
                let _ = reply.send(Ok(()));
            }
            Command::SetNfcSecure { enable, reply } => {
                active.policy.set_nfc_secure(enable);
                active.log_policy("set NFC secure");
                let _ = reply.send(Ok(true));
            }
            Command::EnableDiscovery {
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
                .await?;
            }
            Command::Connect { handle, reply } => {
                // NCI 2.0 maintains persistent logical tag connections in RfstPollActive.
                // No explicit NCI connect control command is required at the HAL level.
                let _ = reply.send(Ok(handle));
            }
            Command::Disconnect { reply } => {
                let deactivate = nci::RfDeactivateCommand {
                    deactivation_type: nci::DeactivationType::Discovery,
                };
                if let Err(e) = self.send_control(deactivate).await {
                    log::warn!("Failed to request RF deactivation on disconnect: {:?}", e);
                }
                let _ = reply.send(Ok(true));
            }
            Command::Transceive { data, reply } => {
                self.handle_transceive(data, reply).await?;
            }
            Command::ReadNdef { handle: _, reply } => {
                self.handle_read_ndef(reply).await?;
            }
            Command::CheckNdef { handle: _, reply } => {
                self.handle_check_ndef(reply).await?;
            }
            Command::AddAidRouting { aid, route, aid_info, power_state, reply } => {
                active.routing.add_aid_routing(
                    aid,
                    crate::routing::Route::from(route),
                    crate::routing::AidInfo::from(aid_info),
                    crate::routing::PowerState::from_bits_truncate(power_state),
                );
                let _ = reply.send(Ok(()));
            }
            Command::RemoveAidRouting { aid, reply } => {
                active.routing.remove_aid_routing(&aid);
                let _ = reply.send(Ok(()));
            }
            Command::ClearAidRouting(reply) => {
                active.routing.clear_aid_routing();
                let _ = reply.send(Ok(()));
            }
            Command::CommitRouting(reply) => {
                self.handle_commit_routing(reply).await?;
            }
            Command::SetIsoDepProtocolRoute { route, reply } => {
                active.routing.set_iso_dep_protocol_route(route);
                let _ = reply.send(Ok(()));
            }
            Command::SetTechnologyAbfRoute { route, felica_route, reply } => {
                active.routing.set_technology_abf_route(route, felica_route);
                let _ = reply.send(Ok(()));
            }
            Command::SetSystemCodeRoute { route, reply } => {
                active.routing.set_system_code_route(route);
                let _ = reply.send(Ok(()));
            }
        }
        Ok(None)
    }

    async fn handle_check_ndef(
        &mut self,
        reply: oneshot::Sender<Result<crate::ndef::t4t::NdefInfo, NfcError>>,
    ) -> Result<(), StackError> {
        match crate::ndef::t4t::check_t4t_ndef(self).await {
            Ok(info) => {
                let _ = reply.send(Ok(info));
                Ok(())
            }
            Err(crate::ndef::t4t::NdefError::Timeout) => {
                let _ = reply.send(Err(NfcError::NdefReadError("Timeout".into())));
                Ok(())
            }
            Err(crate::ndef::t4t::NdefError::InvalidData(msg)) => {
                let _ = reply.send(Err(NfcError::NdefReadError(msg)));
                Ok(())
            }
            Err(_) => {
                let _ = reply.send(Err(NfcError::Internal));
                Ok(())
            }
        }
    }

    async fn handle_read_ndef(
        &mut self,
        reply: oneshot::Sender<Result<bytes::Bytes, NfcError>>,
    ) -> Result<(), StackError> {
        match crate::ndef::t4t::read_t4t_ndef(self).await {
            Ok(payload) => {
                let _ = reply.send(Ok(payload));
                Ok(())
            }
            Err(crate::ndef::t4t::NdefError::Timeout) => {
                let _ = reply.send(Err(NfcError::NdefReadError("Timeout".into())));
                Ok(())
            }
            Err(crate::ndef::t4t::NdefError::InvalidData(msg)) => {
                let _ = reply.send(Err(NfcError::NdefReadError(msg)));
                Ok(())
            }
            Err(_) => {
                let _ = reply.send(Err(NfcError::Internal));
                Ok(())
            }
        }
    }

    async fn handle_transceive(
        &mut self,
        data: bytes::Bytes,
        reply: oneshot::Sender<Result<bytes::Bytes, NfcError>>,
    ) -> Result<(), StackError> {
        let Some(active) = self.active.as_mut() else {
            let _ = reply.send(Err(NfcError::NotInitialized));
            return Ok(());
        };
        match active.connections.prepare_static_rf_data_packets(data) {
            Ok(packets) => {
                for packet in packets {
                    self.send_data(&packet).await?;
                }
                match self.recv_data_packet(std::time::Duration::from_secs(2)).await {
                    Ok(payload) => {
                        let _ = reply.send(Ok(payload));
                        Ok(())
                    }
                    Err(StackError::Timeout(elapsed)) => {
                        let _ = reply.send(Err(NfcError::Timeout(elapsed)));
                        Ok(())
                    }
                    Err(e) => {
                        let _ = reply.send(Err(NfcError::Internal));
                        Err(e)
                    }
                }
            }
            Err(StackError::InsufficientCredits { required, available }) => {
                let _ = reply.send(Err(NfcError::InsufficientCredits { required, available }));
                Ok(())
            }
            Err(StackError::NoActiveRfConnection) => {
                let _ = reply.send(Err(NfcError::NoActiveRfConnection));
                Ok(())
            }
            Err(e) => {
                let _ = reply.send(Err(NfcError::Internal));
                Err(e)
            }
        }
    }

    async fn handle_commit_routing(
        &mut self,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        let entries = self.assume_active().routing.compile_routing_table();
        let max_payload =
            self.assume_active().capabilities.max_control_packet_payload_size() as usize;

        if entries.iter().any(|entry| 2 + entry.value.len() > max_payload) {
            log::error!("Routing entry too large for NCI packet!");
            let _ = reply.send(Err(NfcError::CommandFailed));
            return Ok(());
        }

        // NCI 2.0 Specification Section 7.1: The NFCC MUST be in the RFST_IDLE state
        // to accept the CORE_SET_LISTEN_MODE_ROUTING_CMD. If sent in RFST_DISCOVERY,
        // the NFCC will reject it with a SemanticError. We must pause polling here.
        let discovery_restart = self.deactivate_to_idle().await?;
        if discovery_restart {
            log::info!("Deactivated to IDLE for routing update");
        }

        let mut current_chunk = Vec::new();
        let mut current_size = 2; // 1 byte for more_to_follow, 1 byte for count
        let mut entry_iter = entries.into_iter().peekable();

        // If the table is completely empty, send a single empty packet to clear routing
        if entry_iter.peek().is_none() {
            let command = nci::RfSetListenModeRoutingCommand {
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
                more_to_follow: 0,
                routing_entries: Vec::new(),
            };
            self.send_control(command).await?;
            self.check_rf_response::<nci::RfSetListenModeRoutingResponse>().await?;
        }

        let mut chunk_count = 1;
        while let Some(entry) = entry_iter.next() {
            let entry_len = 2 + entry.value.len();
            current_chunk.push(entry);
            current_size += entry_len;

            let is_last_entry = entry_iter.peek().is_none();
            let next_too_large = entry_iter
                .peek()
                .is_some_and(|next| current_size + 2 + next.value.len() > max_payload);

            if is_last_entry || next_too_large {
                let more_to_follow = if is_last_entry { 0 } else { 1 };
                let command = nci::RfSetListenModeRoutingCommand {
                    pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
                    more_to_follow,
                    routing_entries: std::mem::take(&mut current_chunk),
                };

                log::info!("Sending RfSetListenModeRoutingCommand chunk {}", chunk_count);
                self.send_control(command).await?;
                self.check_rf_response::<nci::RfSetListenModeRoutingResponse>().await?;

                current_size = 2;
                chunk_count += 1;
            }
        }

        if discovery_restart {
            log::info!("Restarting discovery after routing update");

            let poll_tech =
                self.assume_active().policy.discovery_tech().map(|t| t.poll_tech).unwrap_or(0);

            let (tx, rx) = oneshot::channel();
            self.handle_enable_discovery(
                poll_tech, false, // enable_low_power_polling
                false, // enable_reader_mode
                false, // enable_host_routing
                false, // restart is false since we are already in IDLE
                tx,
            )
            .await?;

            if let Ok(Err(e)) = rx.await {
                log::error!("Failed to restart discovery after routing update: {:?}", e);
            }
        }

        let _ = reply.send(Ok(()));
        Ok(())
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
        log::info!(
            "Enabling RF discovery: tech_mask=0x{:x} low_power={} reader_mode={} host_routing={} restart={} policy={}",
            tech_mask,
            enable_low_power_polling,
            enable_reader_mode,
            enable_host_routing,
            restart,
            self.assume_active().policy.describe()
        );

        let mut discovery_restart = false;
        if restart {
            discovery_restart = self.deactivate_to_idle().await?;
            if discovery_restart {
                log::info!("Restarting discovery: deactivated to IDLE first");
            }
        }

        // If we performed manual restart, the state is now RfstIdle, so we pass restart=false to begin_enable
        let effective_restart = restart && !discovery_restart;

        match self.assume_active().discovery.begin_enable(effective_restart) {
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

        let poll_tech = PollTech::from_bits_truncate(tech_mask);
        let listen_tech = ListenTech::from_bits_truncate(tech_mask);
        let configurations = Active::discovery_configurations(poll_tech, listen_tech);
        if configurations.is_empty() {
            log::warn!("No polling technologies requested; leaving RF discovery disabled");
            let _ = reply.send(Ok(()));
            return Ok(());
        }

        let run_stack_cmds = async {
            let mapping_configurations = Active::mapping_configurations();
            self.send_control(nci::RfDiscoverMapCommand {
                mapping_configurations,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            })
            .await?;
            self.check_rf_response::<nci::RfDiscoverMapResponse>().await?;

            self.send_control(nci::RfDiscoverCommand {
                configurations,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            })
            .await?;
            self.check_rf_response::<nci::RfDiscoverResponse>().await?;
            Ok(())
        };

        match run_stack_cmds.await {
            Ok(()) => {
                let outcome = self.assume_active().discovery.complete_enable()?;
                self.assume_active().handle_discovery_outcome(outcome)?;
                log::info!("RF discovery enabled");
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

    // TODO move back to Active once M2 hack removed
    pub(crate) async fn handle_rf_intf_activated_notification(
        &mut self,
        ntf: nci::RfIntfActivatedNotification,
    ) -> Result<(), StackError> {
        let active = self.assume_active();
        let outcome = active.discovery.handle_activation_notification(ntf)?;
        if let Some(DiscoveryEvent::Activated(activation)) = outcome.event.as_ref() {
            active.connections.configure_static_rf(
                activation.max_data_packet_payload_size,
                activation.initial_number_of_credits,
            );
        }
        active.handle_discovery_outcome(outcome)?;
        Ok(())
    }

    fn assume_active(&mut self) -> &mut Active {
        self.active.as_mut().expect("We are in an active context")
    }

    /// Waits for the RF state to transition to `RfstIdle`.
    /// This is necessary because deactivation is asynchronous; after sending the deactivate
    /// command and receiving the response, we must wait for the `RF_DEACTIVATE_NTF` to
    /// arrive and be processed by the event loop.
    async fn wait_for_idle(&mut self) -> Result<(), StackError> {
        tokio::time::timeout(std::time::Duration::from_secs(2), async {
            while self.assume_active().discovery.state() != RfState::RfstIdle {
                let msg = self.base.hw_rx.recv().await.ok_or(StackError::ChannelClosed)?;
                self.handle_async_message(msg).await?;
            }
            Ok(())
        })
        .await?
    }

    /// Deactivates the RF discovery state to `RfstIdle` if it isn't already.
    /// Returns `true` if a deactivation was actually performed.
    async fn deactivate_to_idle(&mut self) -> Result<bool, StackError> {
        if self.assume_active().discovery.state() != RfState::RfstIdle {
            let deactivate =
                nci::RfDeactivateCommand { deactivation_type: nci::DeactivationType::IdleMode };
            self.send_control(deactivate).await?;
            self.check_rf_response::<nci::RfDeactivateResponse>().await?;
            self.assume_active().discovery.deactivate_to_idle();

            self.wait_for_idle().await?;
            Ok(true)
        } else {
            Ok(false)
        }
    }

    /// Wait for an expected NCI data packet to arrive. Other events or messages will be
    /// handled as though through `handle_async_message`.
    pub(crate) async fn recv_data_packet(
        &mut self,
        timeout: std::time::Duration,
    ) -> Result<bytes::Bytes, StackError> {
        tokio::time::timeout(timeout, async {
            loop {
                let msg = self.base.hw_rx.recv().await.ok_or(StackError::ChannelClosed)?;
                match msg {
                    NfcEventMsg::DataPacket(packet) => {
                        if let Some(active) = self.active.as_mut() {
                            let events = active.connections.handle_data(&packet);
                            for event in events {
                                match event {
                                    ConnectionEvent::StaticRfData { payload } => {
                                        return Ok(payload);
                                    }
                                    other => self.handle_connection_event(other)?,
                                }
                            }
                        }
                    }
                    other => {
                        self.handle_async_message(other).await?;
                    }
                }
            }
        })
        .await?
    }
}

#[cfg(test)]
mod tests {
    use crate::actor::Command;
    use crate::packets::nci;
    use crate::test_utils::{MockEvent, initialize_actor, setup_actor, to_bytes};
    use pdl_runtime::Packet;
    use std::time::Duration;
    use tokio::sync::oneshot;

    #[tokio::test]
    async fn test_enable_discovery_success() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let callback = initialize_actor(&fw_tx, &mock).await;

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: false,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Set up new channel for the rest of the test
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // 1. Wait for RfDiscoverMapCommand
        let map_cmd_bytes =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (RfDiscoverMapCommand) event"),
            };
        let _map_cmd = nci::RfDiscoverMapCommand::decode(&map_cmd_bytes).unwrap();

        // 2. Simulate RfDiscoverMapResponse (Ok)
        let map_rsp = nci::RfDiscoverMapResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(map_rsp)).unwrap();

        // 3. Wait for RfDiscoverCommand
        let discover_cmd_bytes =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (RfDiscoverCommand) event"),
            };
        let _discover_cmd = nci::RfDiscoverCommand::decode(&discover_cmd_bytes).unwrap();

        // 4. Simulate RfDiscoverResponse (Ok)
        let discover_rsp = nci::RfDiscoverResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(discover_rsp)).unwrap();

        // 5. Verify reply is Ok(())
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap();
        assert!(result.is_ok());

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_enable_discovery_no_tech() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let _callback = initialize_actor(&fw_tx, &mock).await;

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 0, // No technologies
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: false,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Verify reply is Ok(()) immediately (no writes to HAL)
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap();
        assert!(result.is_ok());

        // Verify no writes were made to HAL
        assert!(mock.state.lock().unwrap().writes.is_empty());

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_enable_discovery_timeout() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let _callback = initialize_actor(&fw_tx, &mock).await;

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: false,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Set up new channel for the rest of the test
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // 1. Wait for RfDiscoverMapCommand
        let _map_cmd_bytes =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (RfDiscoverMapCommand) event"),
            };

        // We do NOT send response, wait for timeout.
        let result = tokio::time::timeout(Duration::from_secs(4), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap();

        assert!(matches!(result, Err(crate::error::NfcError::Timeout(_))));

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_enable_discovery_restart() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let callback = initialize_actor(&fw_tx, &mock).await;

        // 1. Enable discovery first time
        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: false,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Drive HAL through first enable
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // Expect RfDiscoverMapCommand
        let _map_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverMapCommand"),
        };
        // Respond to map
        let map_rsp = to_bytes(nci::RfDiscoverMapResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&map_rsp).unwrap();

        // Expect RfDiscoverCommand
        let _disc_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverCommand"),
        };
        // Respond to discover
        let disc_rsp = to_bytes(nci::RfDiscoverResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&disc_rsp).unwrap();

        // Wait for reply
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx).await.unwrap().unwrap();
        assert!(result.is_ok());

        // Clear writes history in mock to make verification easier
        mock.state.lock().unwrap().writes.clear();

        // 2. Enable discovery second time with restart: true
        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: true,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Expect RfDeactivateCommand
        let deactivate_cmd =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected RfDeactivateCommand"),
            };
        // Verify it is deactivating to Idle
        let (cmd_packet, _) = nci::ControlPacket::decode(&deactivate_cmd).unwrap();
        let deactivate_packet = nci::RfDeactivateCommand::try_from(cmd_packet).unwrap();
        assert_eq!(deactivate_packet.deactivation_type(), nci::DeactivationType::IdleMode);

        // Respond to deactivate (status Ok)
        let deactivate_rsp = to_bytes(nci::RfDeactivateResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&deactivate_rsp).unwrap();

        // Since we were in RfstDiscovery, we transition to RfstIdle immediately.
        // The actor should now proceed to enable discovery again.

        // Expect RfDiscoverMapCommand
        let _map_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverMapCommand after restart"),
        };
        callback.sendData(&map_rsp).unwrap();

        // Expect RfDiscoverCommand
        let _disc_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverCommand after restart"),
        };
        callback.sendData(&disc_rsp).unwrap();

        // Wait for reply
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx).await.unwrap().unwrap();
        assert!(result.is_ok());

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_enable_discovery_restart_from_active() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let callback = initialize_actor(&fw_tx, &mock).await;

        // 1. Enable discovery first time
        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: false,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Drive HAL through first enable
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // Expect RfDiscoverMapCommand
        let _map_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverMapCommand"),
        };
        let map_rsp = to_bytes(nci::RfDiscoverMapResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&map_rsp).unwrap();

        // Expect RfDiscoverCommand
        let _disc_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverCommand"),
        };
        let disc_rsp = to_bytes(nci::RfDiscoverResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&disc_rsp).unwrap();

        // Wait for reply
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx).await.unwrap().unwrap();
        assert!(result.is_ok());

        // Simulate Tag Activation (RF_INTF_ACTIVATED_NTF) to transition to Active state
        let activated_ntf = to_bytes(nci::RfIntfActivatedNotification {
            rf_discovery_id: nci::RfDiscoveryId::try_from(1).unwrap(),
            rf_interface: nci::RfInterfaceType::Frame,
            rf_protocol: nci::RfProtocolType::T2t,
            activation_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            rf_technology_specific_parameters: vec![
                0x01, 0x02, // SENS_RES
                4,    // NFCID1_LEN
                0x01, 0x02, 0x03, 0x04, // NFCID1
                1,    // SEL_RSP_LEN
                0x08, // SEL_RSP
                0,    // HR_LEN
            ],
            data_exchange_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
            data_exchange_transmit_bit_rate: nci::BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: nci::BitRate::BitRate106KbitS,
            activation_parameters: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&activated_ntf).unwrap();

        // Clear writes history in mock to make verification easier
        mock.state.lock().unwrap().writes.clear();

        // 2. Enable discovery second time with restart: true
        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx
            .send(Command::EnableDiscovery {
                tech_mask: 1, // NFC_POLL_A
                enable_low_power_polling: true,
                enable_reader_mode: false,
                enable_host_routing: true,
                restart: true,
                reply: reply_tx,
            })
            .await
            .unwrap();

        // Expect RfDeactivateCommand
        let deactivate_cmd =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected RfDeactivateCommand"),
            };
        // Verify it is deactivating to Idle
        let (cmd_packet, _) = nci::ControlPacket::decode(&deactivate_cmd).unwrap();
        let deactivate_packet = nci::RfDeactivateCommand::try_from(cmd_packet).unwrap();
        assert_eq!(deactivate_packet.deactivation_type(), nci::DeactivationType::IdleMode);

        // Respond to deactivate (status Ok)
        let deactivate_rsp = to_bytes(nci::RfDeactivateResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&deactivate_rsp).unwrap();

        // Since we were active, the actor should wait for RfDeactivateNotification.
        // Simulate RfDeactivateNotification (IdleMode)
        let deactivate_ntf = to_bytes(nci::RfDeactivateNotification {
            deactivation_type: nci::DeactivationType::IdleMode,
            deactivation_reason: nci::DeactivationReason::DhRequest,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        });
        callback.sendData(&deactivate_ntf).unwrap();

        // The actor should now proceed to enable discovery again.

        // Expect RfDiscoverMapCommand
        let _map_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverMapCommand after restart"),
        };
        callback.sendData(&map_rsp).unwrap();

        // Expect RfDiscoverCommand
        let _disc_cmd = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Write(bytes))) => bytes,
            _ => panic!("Expected RfDiscoverCommand after restart"),
        };
        callback.sendData(&disc_rsp).unwrap();

        // Wait for reply
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx).await.unwrap().unwrap();
        assert!(result.is_ok());

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_commit_routing() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let _callback = initialize_actor(&fw_tx, &mock).await;

        // Set up new channel for the rest of the test to intercept mock HAL writes
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // 1. Add an AID route (AID: 0xA0 0x00 0x00 0x00 0x03, Route: 0x01, Info: 0x00, Power: 0x01)
        let (reply_tx, reply_rx) = tokio::sync::oneshot::channel();
        let aid = vec![0xA0, 0x00, 0x00, 0x00, 0x03];
        fw_tx
            .send(crate::actor::Command::AddAidRouting {
                aid,
                route: 0x01,
                aid_info: 0x00,
                power_state: 0x01,
                reply: reply_tx,
            })
            .await
            .unwrap();
        reply_rx.await.unwrap().unwrap();

        // 2. Commit the routing table
        let (reply_tx, reply_rx) = tokio::sync::oneshot::channel();
        fw_tx.send(crate::actor::Command::CommitRouting(reply_tx)).await.unwrap();

        // 3. Intercept the RfSetListenModeRoutingCommand from the mock HAL
        let _outing_cmd_bytes =
            match tokio::time::timeout(std::time::Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(crate::test_utils::MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (RfSetListenModeRoutingCommand) event"),
            };

        // 4. Simulate the NFCC hardware responding with a success packet
        _callback
            .sendData(&crate::test_utils::to_bytes(nci::RfSetListenModeRoutingResponse {
                status: nci::Status::Ok,
                pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            }))
            .unwrap();

        // 5. Now the commit command should successfully complete!
        reply_rx.await.unwrap().unwrap();

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }
}
