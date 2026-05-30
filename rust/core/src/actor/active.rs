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
use crate::connection::{ConnectionEvent, ConnectionManager};
use crate::discovery::{DiscoveryEvent, DiscoveryManager, DiscoveryOutcome, EnableDiscoveryAction};
use crate::error::{NfcError, StackError};
use crate::framework;
use crate::packets::nci;
use crate::policy::FrameworkPolicy;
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

pub(crate) struct Active {
    discovery: DiscoveryManager,
    connections: ConnectionManager,
    capabilities: HalCapabilities,
    policy: FrameworkPolicy,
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
    ) -> Self {
        Self {
            capabilities,
            discovery: DiscoveryManager::new(),
            connections: ConnectionManager::new(),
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

    fn discovery_configurations(tech: PollTech) -> Vec<nci::DiscoverConfiguration> {
        tech.iter()
            .filter_map(|flag| {
                let technology_and_mode = match flag {
                    PollTech::A => nci::RfTechnologyAndMode::NfcAPassivePollMode,
                    PollTech::B => nci::RfTechnologyAndMode::NfcBPassivePollMode,
                    PollTech::F => nci::RfTechnologyAndMode::NfcFPassivePollMode,
                    PollTech::V => nci::RfTechnologyAndMode::NfcVPassivePollMode,
                    _ => return None,
                };
                Some(nci::DiscoverConfiguration { technology_and_mode, discovery_frequency: 1 })
            })
            .collect()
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
        }
        Ok(None)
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

        match self.assume_active().discovery.begin_enable(restart) {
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
        let configurations = Active::discovery_configurations(poll_tech);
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

        // Temporary M2 scaffolding: until tag dispatch/transceive/deactivation
        // is implemented, release the activated endpoint so polling can continue.
        let deactivate =
            nci::RfDeactivateCommand { deactivation_type: nci::DeactivationType::Discovery };
        if let Err(e) = self.send_control(deactivate).await {
            log::warn!("Failed to request RF discovery after activation: {:?}", e);
        }
        Ok(())
    }

    fn assume_active(&mut self) -> &mut Active {
        self.active.as_mut().expect("We are in an active context")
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
}
