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

//! RF discovery state and pure RF discovery configuration.
//!
//! This module does not send HAL commands. The actor owns ordered command I/O
//! and calls into this module for state transitions and discovery-owned command
//! contents.

use crate::error::StackError;
use crate::packets::nci;
use std::fmt;

/// NCI section 5.2 RF discovery state tracked by `DiscoveryManager`.
///
/// The variants intentionally mirror the RFST_* names from the specification,
/// using Rust-style CamelCase spelling to keep the state machine recognizable.
/// Future discovery work should extend this manager instead of scattering RF
/// state transitions through `actor.rs`.
#[derive(Debug, Default, PartialEq, Clone, Copy, Eq)]
pub(crate) enum RfState {
    /// RFST_IDLE: RF discovery is not running.
    #[default]
    RfstIdle,
    /// RFST_DISCOVERY: RF discovery is running and waiting for targets.
    RfstDiscovery,
    /// RFST_W4_ALL_DISCOVERIES: NFCC is reporting discovered poll-mode targets.
    RfstW4AllDiscoveries,
    /// RFST_W4_HOST_SELECT: NFCC is waiting for DH target selection.
    RfstW4HostSelect,
    /// RFST_POLL_ACTIVE: a poll-mode remote RF interface has activated.
    RfstPollActive,
    /// RFST_LISTEN_ACTIVE: a listen-mode remote RF interface has activated.
    RfstListenActive,
    /// RFST_LISTEN_SLEEP: a listen-mode endpoint is sleeping.
    RfstListenSleep,
}

impl RfState {
    fn spec_name(self) -> &'static str {
        match self {
            RfState::RfstIdle => "RFST_IDLE",
            RfState::RfstDiscovery => "RFST_DISCOVERY",
            RfState::RfstW4AllDiscoveries => "RFST_W4_ALL_DISCOVERIES",
            RfState::RfstW4HostSelect => "RFST_W4_HOST_SELECT",
            RfState::RfstPollActive => "RFST_POLL_ACTIVE",
            RfState::RfstListenActive => "RFST_LISTEN_ACTIVE",
            RfState::RfstListenSleep => "RFST_LISTEN_SLEEP",
        }
    }
}

impl fmt::Display for RfState {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.spec_name())
    }
}

/// Result of asking the discovery manager to start discovery.
pub(crate) enum EnableDiscoveryAction {
    /// Discovery is idle and the actor should send RF discovery commands.
    Start,
    /// Discovery is already active and no command should be sent.
    AlreadyEnabled,
}

/// Stable activation summary for future tag/HCE callback bridging.
#[derive(Clone, Debug, Eq, PartialEq)]
#[allow(dead_code)]
pub(crate) struct ActivationInfo {
    pub rf_discovery_id: nci::RfDiscoveryId,
    pub rf_interface: nci::RfInterfaceType,
    pub rf_protocol: nci::RfProtocolType,
    pub activation_rf_technology_and_mode: nci::RfTechnologyAndMode,
    pub rf_technology_specific_parameters: Vec<u8>,
    pub max_data_packet_payload_size: u8,
    pub initial_number_of_credits: u8,
    pub data_exchange_rf_technology_and_mode: nci::RfTechnologyAndMode,
    pub data_exchange_transmit_bit_rate: nci::BitRate,
    pub data_exchange_receive_bit_rate: nci::BitRate,
    pub activation_parameters: Vec<u8>,
}

impl ActivationInfo {
    pub fn is_listen(&self) -> bool {
        self.rf_interface == nci::RfInterfaceType::NfceeDirect
            || matches!(
                self.activation_rf_technology_and_mode,
                nci::RfTechnologyAndMode::NfcAPassiveListenMode
                    | nci::RfTechnologyAndMode::NfcBPassiveListenMode
                    | nci::RfTechnologyAndMode::NfcFPassiveListenMode
                    | nci::RfTechnologyAndMode::NfcActiveListenMode
                    | nci::RfTechnologyAndMode::ProprietaryListenMode(_)
            )
    }
}

/// Bottom-up events emitted by RF discovery state handling.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum DiscoveryEvent {
    /// External RF field changed.
    FieldChanged {
        /// RF field status reported by the NFCC.
        status: nci::RfFieldStatus,
    },
    /// A remote RF target was discovered.
    TargetDiscovered {
        /// RF discovery ID assigned by the NFCC.
        rf_discovery_id: nci::RfDiscoveryId,
        /// RF protocol reported by the NFCC.
        rf_protocol: nci::RfProtocolType,
        /// RF technology and mode reported by the NFCC.
        technology_and_mode: nci::RfTechnologyAndMode,
        /// RF technology-specific parameters reported by the NFCC.
        rf_technology_specific_parameters: Vec<u8>,
        /// Whether this is the final discovery notification.
        notification_type: nci::DiscoverNotificationType,
    },
    /// A remote RF endpoint was activated.
    Activated(ActivationInfo),
    /// Active RF endpoint was deactivated.
    Deactivated {
        /// Deactivation type reported by the NFCC.
        deactivation_type: nci::DeactivationType,
        /// Deactivation reason reported by the NFCC.
        deactivation_reason: nci::DeactivationReason,
    },
    /// RF discovery saw a generic error that is scoped to the RF state machine.
    GenericError {
        /// NCI status carried by CORE_GENERIC_ERROR_NTF.
        status: nci::Status,
    },
}

/// Ordered inputs that can drive the RF discovery state machine.
enum DiscoveryInput {
    /// RF_DISCOVER_CMD completed successfully.
    EnableCompleted,
    /// RF_FIELD_INFO_NTF.
    FieldInfo {
        /// RF field status reported by the NFCC.
        status: nci::RfFieldStatus,
    },
    /// RF_DISCOVER_NTF.
    TargetDiscovered {
        /// RF discovery ID assigned by the NFCC.
        rf_discovery_id: nci::RfDiscoveryId,
        /// RF protocol reported by the NFCC.
        rf_protocol: nci::RfProtocolType,
        /// RF technology and mode reported by the NFCC.
        technology_and_mode: nci::RfTechnologyAndMode,
        /// RF technology-specific parameters reported by the NFCC.
        rf_technology_specific_parameters: Vec<u8>,
        /// Whether this is the final discovery notification.
        notification_type: nci::DiscoverNotificationType,
    },
    /// RF_INTF_ACTIVATED_NTF.
    Activated(ActivationInfo),
    /// RF_DEACTIVATE_NTF.
    Deactivated {
        /// Deactivation type reported by the NFCC.
        deactivation_type: nci::DeactivationType,
        /// Deactivation reason reported by the NFCC.
        deactivation_reason: nci::DeactivationReason,
    },
    /// CORE_GENERIC_ERROR_NTF scoped to RF discovery when applicable.
    CoreGenericError {
        /// NCI status carried by CORE_GENERIC_ERROR_NTF.
        status: nci::Status,
    },
}

impl DiscoveryInput {
    fn name(&self) -> &'static str {
        match self {
            DiscoveryInput::EnableCompleted => "RF_DISCOVER_CMD complete",
            DiscoveryInput::FieldInfo { .. } => "RF_FIELD_INFO_NTF",
            DiscoveryInput::TargetDiscovered { .. } => "RF_DISCOVER_NTF",
            DiscoveryInput::Activated(_) => "RF_INTF_ACTIVATED_NTF",
            DiscoveryInput::Deactivated { .. } => "RF_DEACTIVATE_NTF",
            DiscoveryInput::CoreGenericError { .. } => "CORE_GENERIC_ERROR_NTF",
        }
    }
}

/// Result of one checked RF discovery state transition.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct DiscoveryOutcome {
    pub previous_state: RfState,
    pub next_state: RfState,
    pub event: Option<DiscoveryEvent>,
}

/// Actor-owned RF discovery state machine facade.
#[derive(Debug, Default)]
pub(crate) struct DiscoveryManager {
    state: RfState,
}

impl DiscoveryManager {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn state(&self) -> RfState {
        self.state
    }

    pub fn deactivate_to_idle(&mut self) {
        if !matches!(self.state, RfState::RfstPollActive | RfState::RfstListenActive) {
            self.state = RfState::RfstIdle;
            log::info!("RF state transitioned to RFST_IDLE after deactivate response");
        }
    }

    pub fn begin_enable(&self, restart: bool) -> Result<EnableDiscoveryAction, StackError> {
        if self.state == RfState::RfstIdle {
            return Ok(EnableDiscoveryAction::Start);
        }

        if !restart {
            log::info!("RF discovery already enabled in state {}", self.state);
            return Ok(EnableDiscoveryAction::AlreadyEnabled);
        }

        log::warn!(
            "RF discovery restart requested in state {}, but restart requires a real deactivate/disable sequence",
            self.state
        );
        Err(StackError::Unsupported("RF discovery restart"))
    }

    pub fn complete_enable(&mut self) -> Result<DiscoveryOutcome, StackError> {
        self.handle(DiscoveryInput::EnableCompleted)
    }

    pub fn handle_field_info_notification(
        &mut self,
        ntf: nci::RfFieldInfoNotification,
    ) -> Result<DiscoveryOutcome, StackError> {
        log::debug!("Received {ntf:?} in RF state {:?}", self.state);
        self.handle(DiscoveryInput::FieldInfo { status: ntf.rf_field_status() })
    }

    pub fn handle_discover_notification(
        &mut self,
        ntf: nci::RfDiscoverNotification,
    ) -> Result<DiscoveryOutcome, StackError> {
        log::info!("Received {ntf:?} in RF state {:?}", self.state);
        self.handle(DiscoveryInput::TargetDiscovered {
            rf_discovery_id: ntf.rf_discovery_id(),
            rf_protocol: ntf.rf_protocol(),
            technology_and_mode: ntf.rf_technology_and_mode(),
            rf_technology_specific_parameters: ntf.rf_technology_specific_parameters().to_vec(),
            notification_type: ntf.notification_type(),
        })
    }

    pub fn handle_activation_notification(
        &mut self,
        ntf: nci::RfIntfActivatedNotification,
    ) -> Result<DiscoveryOutcome, StackError> {
        let activation = ActivationInfo {
            rf_discovery_id: ntf.rf_discovery_id(),
            rf_interface: ntf.rf_interface(),
            rf_protocol: ntf.rf_protocol(),
            activation_rf_technology_and_mode: ntf.activation_rf_technology_and_mode(),
            rf_technology_specific_parameters: ntf.rf_technology_specific_parameters().to_vec(),
            max_data_packet_payload_size: ntf.max_data_packet_payload_size(),
            initial_number_of_credits: ntf.initial_number_of_credits(),
            data_exchange_rf_technology_and_mode: ntf.data_exchange_rf_technology_and_mode(),
            data_exchange_transmit_bit_rate: ntf.data_exchange_transmit_bit_rate(),
            data_exchange_receive_bit_rate: ntf.data_exchange_receive_bit_rate(),
            activation_parameters: ntf.activation_parameters().to_vec(),
        };

        log::info!(
            "Received RF_INTF_ACTIVATED_NTF id={:?} interface={:?} protocol={:?} tech_mode={:?}",
            activation.rf_discovery_id,
            activation.rf_interface,
            activation.rf_protocol,
            activation.activation_rf_technology_and_mode
        );
        self.handle(DiscoveryInput::Activated(activation))
    }

    pub fn handle_deactivate_notification(
        &mut self,
        ntf: nci::RfDeactivateNotification,
    ) -> Result<DiscoveryOutcome, StackError> {
        log::info!(
            "Received RF_DEACTIVATE_NTF type={:?} reason={:?}; rf_state={}",
            ntf.deactivation_type(),
            ntf.deactivation_reason(),
            self.state
        );
        self.handle(DiscoveryInput::Deactivated {
            deactivation_type: ntf.deactivation_type(),
            deactivation_reason: ntf.deactivation_reason(),
        })
    }

    pub fn handle_core_generic_error(
        &mut self,
        status: nci::Status,
    ) -> Result<Option<DiscoveryOutcome>, StackError> {
        let outcome = self.handle(DiscoveryInput::CoreGenericError { status })?;
        if outcome.event.is_some() {
            return Ok(Some(outcome));
        }
        Ok(None)
    }

    fn handle(&mut self, input: DiscoveryInput) -> Result<DiscoveryOutcome, StackError> {
        let previous_state = self.state;
        let input_name = input.name();
        let (next_state, event) = Self::transition(previous_state, input)?;
        self.state = next_state;
        if previous_state != next_state {
            log::debug!(
                "RF discovery state transition: {} -> {} on {}",
                previous_state,
                next_state,
                input_name
            );
        }

        Ok(DiscoveryOutcome { previous_state, next_state, event })
    }

    fn transition(
        state: RfState,
        input: DiscoveryInput,
    ) -> Result<(RfState, Option<DiscoveryEvent>), StackError> {
        match input {
            DiscoveryInput::EnableCompleted => {
                if state != RfState::RfstIdle {
                    return Self::invalid_transition(state, "RF_DISCOVER_CMD complete");
                }
                Ok((RfState::RfstDiscovery, None))
            }
            DiscoveryInput::FieldInfo { status } => {
                Ok((state, Some(DiscoveryEvent::FieldChanged { status })))
            }
            DiscoveryInput::TargetDiscovered {
                rf_discovery_id,
                rf_protocol,
                technology_and_mode,
                rf_technology_specific_parameters,
                notification_type,
            } => {
                if !matches!(state, RfState::RfstDiscovery | RfState::RfstW4AllDiscoveries) {
                    return Self::invalid_transition(state, "RF_DISCOVER_NTF");
                }
                let next_state = match notification_type {
                    nci::DiscoverNotificationType::MoreNotifications => {
                        RfState::RfstW4AllDiscoveries
                    }
                    _ => RfState::RfstW4HostSelect,
                };
                Ok((
                    next_state,
                    Some(DiscoveryEvent::TargetDiscovered {
                        rf_discovery_id,
                        rf_protocol,
                        technology_and_mode,
                        rf_technology_specific_parameters,
                        notification_type,
                    }),
                ))
            }
            DiscoveryInput::Activated(activation) => {
                if !matches!(
                    state,
                    RfState::RfstDiscovery | RfState::RfstW4HostSelect | RfState::RfstListenSleep
                ) {
                    return Self::invalid_transition(state, "RF_INTF_ACTIVATED_NTF");
                }
                let next_state = if activation.is_listen() {
                    RfState::RfstListenActive
                } else {
                    RfState::RfstPollActive
                };
                Ok((next_state, Some(DiscoveryEvent::Activated(activation))))
            }
            DiscoveryInput::Deactivated { deactivation_type, deactivation_reason } => {
                if state == RfState::RfstIdle {
                    return Self::invalid_transition(state, "RF_DEACTIVATE_NTF");
                }
                Ok((
                    Self::state_after_deactivation(state, deactivation_type),
                    Some(DiscoveryEvent::Deactivated { deactivation_type, deactivation_reason }),
                ))
            }
            DiscoveryInput::CoreGenericError { status } => {
                if !Self::is_rf_scoped_generic_error(state, status) {
                    return Ok((state, None));
                }

                log::warn!(
                    "Received RF-scoped CORE_GENERIC_ERROR_NTF status={:?} in RF state {}",
                    status,
                    state
                );
                Ok((state, Some(DiscoveryEvent::GenericError { status })))
            }
        }
    }

    fn state_after_deactivation(
        state: RfState,
        deactivation_type: nci::DeactivationType,
    ) -> RfState {
        match deactivation_type {
            nci::DeactivationType::Discovery => RfState::RfstDiscovery,
            nci::DeactivationType::SleepMode | nci::DeactivationType::SleepAfMode => match state {
                RfState::RfstPollActive => RfState::RfstW4HostSelect,
                RfState::RfstListenActive | RfState::RfstListenSleep => RfState::RfstListenSleep,
                state => state,
            },
            _ => RfState::RfstIdle,
        }
    }

    fn is_rf_scoped_generic_error(state: RfState, status: nci::Status) -> bool {
        match status {
            nci::Status::DiscoveryTargetActivationFailed => {
                matches!(state, RfState::RfstDiscovery | RfState::RfstW4HostSelect)
            }
            nci::Status::DiscoveryTearDown => state == RfState::RfstDiscovery,
            _ => false,
        }
    }

    fn invalid_transition<T>(state: RfState, input_name: &'static str) -> Result<T, StackError> {
        log::error!("Invalid RF discovery state transition: state={} input={}", state, input_name);
        Err(StackError::ProtocolError)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rf_discovery_id() -> nci::RfDiscoveryId {
        nci::RfDiscoveryId::try_from(1u8).unwrap()
    }

    fn target_discovered_input(notification_type: nci::DiscoverNotificationType) -> DiscoveryInput {
        DiscoveryInput::TargetDiscovered {
            rf_discovery_id: rf_discovery_id(),
            rf_protocol: nci::RfProtocolType::IsoDep,
            technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
            rf_technology_specific_parameters: vec![0x04],
            notification_type,
        }
    }

    fn activation_info(
        interface: nci::RfInterfaceType,
        technology_and_mode: nci::RfTechnologyAndMode,
    ) -> ActivationInfo {
        ActivationInfo {
            rf_discovery_id: rf_discovery_id(),
            rf_interface: interface,
            rf_protocol: nci::RfProtocolType::IsoDep,
            activation_rf_technology_and_mode: technology_and_mode,
            rf_technology_specific_parameters: vec![0x04],
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: technology_and_mode,
            data_exchange_transmit_bit_rate: nci::BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: nci::BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        }
    }

    #[test]
    fn begin_enable_starts_when_idle() {
        let discovery = DiscoveryManager::new();
        assert!(matches!(discovery.begin_enable(false), Ok(EnableDiscoveryAction::Start)));
    }

    #[test]
    fn begin_enable_is_noop_when_already_enabled_without_restart() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        assert!(matches!(discovery.begin_enable(false), Ok(EnableDiscoveryAction::AlreadyEnabled)));
    }

    #[test]
    fn begin_enable_rejects_restart_until_disable_flow_exists() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        assert!(matches!(
            discovery.begin_enable(true),
            Err(StackError::Unsupported("RF discovery restart"))
        ));
    }

    #[test]
    fn rf_state_display_uses_spec_names() {
        assert_eq!(RfState::RfstIdle.to_string(), "RFST_IDLE");
        assert_eq!(RfState::RfstW4HostSelect.to_string(), "RFST_W4_HOST_SELECT");
    }

    #[test]
    fn complete_enable_transitions_from_idle_to_discovery() {
        let mut discovery = DiscoveryManager::new();

        let outcome = discovery.complete_enable().unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstIdle);
        assert_eq!(outcome.next_state, RfState::RfstDiscovery);
        assert_eq!(discovery.state, RfState::RfstDiscovery);
        assert!(outcome.event.is_none());
    }

    #[test]
    fn complete_enable_rejects_non_idle_state() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        assert!(matches!(discovery.complete_enable(), Err(StackError::ProtocolError)));
        assert_eq!(discovery.state, RfState::RfstDiscovery);
    }

    #[test]
    fn discover_more_transitions_to_wait_for_all_discoveries() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        let outcome = discovery
            .handle(target_discovered_input(nci::DiscoverNotificationType::MoreNotifications))
            .unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstDiscovery);
        assert_eq!(outcome.next_state, RfState::RfstW4AllDiscoveries);
        assert!(matches!(outcome.event.as_ref(), Some(DiscoveryEvent::TargetDiscovered { .. })));
    }

    #[test]
    fn discover_last_transitions_to_wait_for_host_select() {
        let mut discovery = DiscoveryManager::new();
        discovery.state = RfState::RfstW4AllDiscoveries;

        let outcome = discovery
            .handle(target_discovered_input(nci::DiscoverNotificationType::LastNotification))
            .unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstW4AllDiscoveries);
        assert_eq!(outcome.next_state, RfState::RfstW4HostSelect);
        assert!(matches!(outcome.event.as_ref(), Some(DiscoveryEvent::TargetDiscovered { .. })));
    }

    #[test]
    fn activation_from_discovery_transitions_to_poll_active() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        let outcome = discovery
            .handle(DiscoveryInput::Activated(activation_info(
                nci::RfInterfaceType::IsoDep,
                nci::RfTechnologyAndMode::NfcAPassivePollMode,
            )))
            .unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstDiscovery);
        assert_eq!(outcome.next_state, RfState::RfstPollActive);
        assert!(matches!(outcome.event.as_ref(), Some(DiscoveryEvent::Activated(_))));
    }

    #[test]
    fn listen_activation_from_listen_sleep_transitions_to_listen_active() {
        let mut discovery = DiscoveryManager::new();
        discovery.state = RfState::RfstListenSleep;

        let outcome = discovery
            .handle(DiscoveryInput::Activated(activation_info(
                nci::RfInterfaceType::IsoDep,
                nci::RfTechnologyAndMode::NfcAPassiveListenMode,
            )))
            .unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstListenSleep);
        assert_eq!(outcome.next_state, RfState::RfstListenActive);
    }

    #[test]
    fn activation_from_idle_is_rejected() {
        let mut discovery = DiscoveryManager::new();

        assert!(matches!(
            discovery.handle(DiscoveryInput::Activated(activation_info(
                nci::RfInterfaceType::IsoDep,
                nci::RfTechnologyAndMode::NfcAPassivePollMode,
            ))),
            Err(StackError::ProtocolError)
        ));
        assert_eq!(discovery.state, RfState::RfstIdle);
    }

    #[test]
    fn deactivation_to_discovery_returns_to_discovery() {
        let mut discovery = DiscoveryManager::new();
        discovery.state = RfState::RfstPollActive;

        let outcome = discovery
            .handle(DiscoveryInput::Deactivated {
                deactivation_type: nci::DeactivationType::Discovery,
                deactivation_reason: nci::DeactivationReason::DhRequest,
            })
            .unwrap();

        assert_eq!(outcome.previous_state, RfState::RfstPollActive);
        assert_eq!(outcome.next_state, RfState::RfstDiscovery);
        assert!(matches!(outcome.event.as_ref(), Some(DiscoveryEvent::Deactivated { .. })));
    }

    #[test]
    fn poll_sleep_deactivation_returns_to_wait_for_host_select() {
        let mut discovery = DiscoveryManager::new();
        discovery.state = RfState::RfstPollActive;

        let outcome = discovery
            .handle(DiscoveryInput::Deactivated {
                deactivation_type: nci::DeactivationType::SleepMode,
                deactivation_reason: nci::DeactivationReason::DhRequest,
            })
            .unwrap();

        assert_eq!(outcome.next_state, RfState::RfstW4HostSelect);
    }

    #[test]
    fn listen_sleep_deactivation_returns_to_listen_sleep() {
        let mut discovery = DiscoveryManager::new();
        discovery.state = RfState::RfstListenActive;

        let outcome = discovery
            .handle(DiscoveryInput::Deactivated {
                deactivation_type: nci::DeactivationType::SleepMode,
                deactivation_reason: nci::DeactivationReason::DhRequest,
            })
            .unwrap();

        assert_eq!(outcome.next_state, RfState::RfstListenSleep);
    }

    #[test]
    fn rf_scoped_generic_error_is_consumed_in_discovery() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();

        let outcome = discovery
            .handle_core_generic_error(nci::Status::DiscoveryTargetActivationFailed)
            .unwrap()
            .unwrap();

        assert!(matches!(outcome.event.as_ref(), Some(DiscoveryEvent::GenericError { .. })));
        assert_eq!(discovery.state, RfState::RfstDiscovery);
    }

    #[test]
    fn non_rf_generic_error_is_not_consumed_by_discovery() {
        let mut discovery = DiscoveryManager::new();

        assert!(discovery.handle_core_generic_error(nci::Status::Failed).unwrap().is_none());
    }

    #[test]
    fn handle_activation_notification_updates_state_and_returns_info() {
        let mut discovery = DiscoveryManager::new();
        discovery.complete_enable().unwrap();
        assert_eq!(discovery.state, RfState::RfstDiscovery);

        let ntf = nci::RfIntfActivatedNotification {
            rf_discovery_id: nci::RfDiscoveryId::try_from(2).unwrap(),
            rf_interface: nci::RfInterfaceType::IsoDep,
            rf_protocol: nci::RfProtocolType::IsoDep,
            activation_rf_technology_and_mode: nci::RfTechnologyAndMode::NfcAPassivePollMode,
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            ..Default::default()
        };

        let outcome = discovery.handle_activation_notification(ntf).unwrap();

        assert_eq!(discovery.state, RfState::RfstPollActive);
        let info = match outcome.event.unwrap() {
            DiscoveryEvent::Activated(info) => info,
            _ => panic!("Expected Activated event"),
        };
        assert_eq!(info.rf_discovery_id, nci::RfDiscoveryId::try_from(2).unwrap());
        assert_eq!(info.rf_interface, nci::RfInterfaceType::IsoDep);
        assert_eq!(info.rf_protocol, nci::RfProtocolType::IsoDep);
        assert_eq!(info.max_data_packet_payload_size, 255);
        assert_eq!(info.initial_number_of_credits, 1);
    }
}
