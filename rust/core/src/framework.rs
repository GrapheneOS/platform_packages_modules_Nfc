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

//! Support for relaying events to the framework

use crate::discovery::ActivationInfo;
use crate::packets::nci::{
    DeactivationReason, DeactivationType, DiscoverNotificationType, RfDiscoveryId, RfFieldStatus,
    RfProtocolType, RfTechnologyAndMode, Status,
};
use bytes::Bytes;
use tokio::sync::mpsc;

pub(crate) mod nfc_tech;

/// Technologies supported by Java Tag objects.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(i32)]
#[non_exhaustive]
pub enum TagTechnology {
    /// Unknown technology.
    Unknown = -1,
    /// ISO 14443-3A.
    Iso14443_3a = 1,
    /// ISO 14443-3B.
    Iso14443_3b = 2,
    /// ISO 14443-4 (IsoDep).
    Iso14443_4 = 3,
    /// FeliCa.
    Felica = 4,
    /// ISO 15693 (NfcV).
    V = 5,
    /// NDEF formatted.
    Ndef = 6,
    /// NDEF formattable.
    NdefFormatable = 7,
    /// MIFARE Classic.
    MifareClassic = 8,
    /// MIFARE Ultralight.
    MifareUl = 9,
    /// Kovio Barcode.
    KovioBarcode = 10,
}

/// NFC Technologies for HCE and reader mode.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[non_exhaustive]
pub enum NfcTechnology {
    /// NFC-A.
    A,
    /// NFC-B.
    B,
    /// NFC-F.
    F,
    /// NFC-V.
    V,
    /// NFC-B'.
    BPrime,
    /// Kovio.
    Kovio,
    /// Active mode.
    Active,
    /// FeliCa Active mode.
    FActive,
}

impl NfcTechnology {
    /// Maps NCI RF Technology and Mode to NfcTechnology.
    pub(crate) fn from_mode(mode: RfTechnologyAndMode) -> Option<Self> {
        match mode {
            RfTechnologyAndMode::NfcAPassiveListenMode => Some(NfcTechnology::A),
            RfTechnologyAndMode::NfcBPassiveListenMode => Some(NfcTechnology::B),
            RfTechnologyAndMode::NfcFPassiveListenMode => Some(NfcTechnology::F),
            RfTechnologyAndMode::NfcActiveListenMode => Some(NfcTechnology::Active),
            _ => None,
        }
    }
}

/// Wireless Power Transfer (WLC) end conditions.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
#[non_exhaustive]
pub enum WptEndCondition {
    /// Charging duration expired.
    DurationExpired = 0x00,
    /// Battery is full.
    BatteryFull = 0x01,
    /// Over temperature detected.
    OverTemperature = 0x02,
    /// Over current detected.
    OverCurrent = 0x03,
    /// Over voltage detected.
    OverVoltage = 0x04,
    /// Foreign object detected.
    ForeignObject = 0x05,
    /// User intervention.
    UserIntervention = 0x06,
    /// Unknown end condition.
    Unknown = 0x07,
}

/// Reason for RF deactivation.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
#[non_exhaustive]
pub enum DeactivateReason {
    /// Device Host request.
    DhReq = 0,
    /// Endpoint request.
    EndpointReq = 1,
    /// RF Link Loss.
    RfLinkLoss = 2,
    /// NFC-B Bad AFI.
    NfcbBadAfi = 3,
    /// DH Request Failed.
    DhReqFailed = 4,
    /// RF Remote Endpoint Removed.
    RfRemoteEpRemoved = 5,
    /// RF Timeout Exception.
    RfTimeoutException = 6,
    /// RF Protocol Exception.
    RfProtocolException = 7,
    /// Foreign Object Detected.
    FoDetected = 8,
}

/// Secure Element selection event details.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub enum SeSelected {
    /// AID selected.
    Aid(Vec<u8>),
    /// Protocol selected.
    Protocol(u8),
    /// Technology selected.
    Tech(u8),
}

/// Type of polling loop frame.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[non_exhaustive]
pub enum PollingFrameType {
    /// Type A frame.
    A,
    /// Type B frame.
    B,
    /// Type F frame.
    F,
    /// Polling loop turned on.
    On,
    /// Polling loop turned off.
    Off,
    /// Unknown frame type.
    Unknown,
}

/// Polling loop frame details.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub struct PollingFrame {
    /// Frame type.
    pub frame_type: PollingFrameType,
    /// Frame data if available.
    pub data: Option<Bytes>,
    /// Signal gain.
    pub gain: i32,
    /// Timestamp of the frame.
    pub timestamp: u64,
    /// Whether this frame triggered an action.
    pub trigger: bool,
}

/// Technology-specific extra parameters for Tags.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub enum TechExtras {
    /// NFC-A extras.
    NfcA {
        /// SAK (Sel_Rsp).
        sak: u16,
        /// ATQA (Sens_Res).
        atqa: [u8; 2],
    },
    /// NFC-B.
    NfcB {
        /// Application Data.
        app_data: [u8; 4],
        /// Protocol Info.
        prot_info: [u8; 3],
    },
    /// NFC-F.
    NfcF {
        /// PMm (Manufacturer Parameter).
        pmm: [u8; 8],
        /// System Code.
        sc: Option<[u8; 2]>,
    },
    /// ISO-DEP.
    IsoDep {
        /// Historical bytes (for Type A).
        historical_bytes: Option<Bytes>,
        /// High Layer Response (for Type B).
        hi_layer_response: Option<Bytes>,
    },
    /// NFC-V.
    NfcV {
        /// Response flags.
        resp_flags: u8,
        /// DSFID.
        dsfid: u8,
    },
    /// MIFARE Ultralight.
    MifareUltralight {
        /// Whether it is MIFARE Ultralight C.
        is_ul_c: bool,
    },
    /// MIFARE Classic.
    MifareClassic {
        /// SAK.
        sak: u16,
        /// ATQA.
        atqa: [u8; 2],
    },
    /// NFC Barcode.
    NfcBarcode {
        /// Barcode type.
        barcode_type: i32,
    },
    /// No extra parameters.
    None,
}

/// A target technology discovered on a Tag.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub struct Target {
    /// Tag technology type.
    pub technology: TagTechnology,
    /// RF protocol.
    pub protocol: RfProtocolType,
    /// Handle to interact with this target.
    pub handle: u32,
    /// Technology-specific extra parameters.
    pub extras: TechExtras,
}

/// Represents a discovered Tag.
#[derive(Debug, Clone, PartialEq, Eq)]
#[non_exhaustive]
pub struct Tag {
    /// Tag handle.
    pub handle: u32,
    /// Tag UID.
    pub uid: Vec<u8>,
    /// Discovered targets on this tag.
    pub targets: Vec<Target>,
}

/// Callbacks implemented by JNI to receive events from the Rust stack.
#[cfg_attr(test, mockall::automock)]
pub trait Callbacks {
    /// Notifies when NDEF message listeners should be triggered.
    fn notify_ndef_message_listeners(&self, _tag: &Tag) {}
    /// Notifies when Host Emulation (HCE) is activated.
    fn notify_host_emu_activated(&self, _technology: NfcTechnology) {}
    /// Relays data received during Host Emulation.
    fn notify_host_emu_data(&self, _technology: NfcTechnology, _data: &[u8]) {}
    /// Notifies when Host Emulation is deactivated.
    fn notify_host_emu_deactivated(&self, _technology: NfcTechnology) {}
    /// Notifies when RF field is activated.
    fn notify_rf_field_activated(&self) {}
    /// Notifies when RF field is deactivated.
    fn notify_rf_field_deactivated(&self) {}
    /// Notifies when a transaction event occurs (e.g., Secure Element transaction).
    fn notify_transaction_listeners(&self, _aid: &[u8], _data: &[u8], _evt_src: &str) {}
    /// Notifies when Execution Environment (EE) is updated.
    fn notify_ee_updated(&self) {}
    /// Notifies when hardware reports an error.
    fn notify_hw_report_error(&self) {}
    /// Notifies when polling loop frames are available.
    fn notify_polling_loop_frame(&self, _frames: &[PollingFrame]) {}
    /// Relays vendor-specific events.
    fn notify_vendor_specific_event(&self, _event: u8, _data: &[u8]) {}
    /// Notifies when Wireless Charging (WLC) is stopped.
    fn notify_wlc_stopped(&self, _wpt_end_condition: WptEndCondition) {}
    /// Notifies when tag discovery status changes (discovered or lost).
    fn notify_tag_discovered(&self, _discovered: bool) {}
    /// Notifies when a command times out.
    fn notify_command_timeout(&self) {}
    /// Notifies when observe mode is enabled/disabled by user.
    fn notify_observe_mode_changed(&self, _enabled: bool) {}
    /// Relays RF discovery events (started or stopped).
    fn notify_rf_discovery_event(&self, _started: bool) {}
    /// Notifies when EE listen mode is activated/deactivated.
    fn notify_ee_listen_activated(&self, _activated: bool) {}
    /// Notifies when a Secure Element is selected.
    fn notify_se_selected(&self, _event: &SeSelected, _ee_name: &str) {}
    /// Notifies when an endpoint is removed.
    fn notify_endpoint_removed(&self, _reason: DeactivateReason) {}
    /// Requests to restart RF discovery.
    fn on_restart_rf_discovery(&self) {}
    /// Notifies when observe mode is disabled in firmware, providing the exit frame.
    fn on_observe_mode_disabled_in_firmware(&self, _exit_frame: &PollingFrame) {}
    /// Notifies when observe mode is enabled in firmware.
    fn on_observe_mode_enabled_in_firmware(&self) {}
}

impl<T: Callbacks + ?Sized> Callbacks for Box<T> {
    fn notify_ndef_message_listeners(&self, tag: &Tag) {
        (**self).notify_ndef_message_listeners(tag);
    }
    fn notify_host_emu_activated(&self, technology: NfcTechnology) {
        (**self).notify_host_emu_activated(technology);
    }
    fn notify_host_emu_data(&self, technology: NfcTechnology, data: &[u8]) {
        (**self).notify_host_emu_data(technology, data);
    }
    fn notify_host_emu_deactivated(&self, technology: NfcTechnology) {
        (**self).notify_host_emu_deactivated(technology);
    }
    fn notify_rf_field_activated(&self) {
        (**self).notify_rf_field_activated();
    }
    fn notify_rf_field_deactivated(&self) {
        (**self).notify_rf_field_deactivated();
    }
    fn notify_transaction_listeners(&self, aid: &[u8], data: &[u8], evt_src: &str) {
        (**self).notify_transaction_listeners(aid, data, evt_src);
    }
    fn notify_ee_updated(&self) {
        (**self).notify_ee_updated();
    }
    fn notify_hw_report_error(&self) {
        (**self).notify_hw_report_error();
    }
    fn notify_polling_loop_frame(&self, frames: &[PollingFrame]) {
        (**self).notify_polling_loop_frame(frames);
    }
    fn notify_vendor_specific_event(&self, event: u8, data: &[u8]) {
        (**self).notify_vendor_specific_event(event, data);
    }
    fn notify_wlc_stopped(&self, wpt_end_condition: WptEndCondition) {
        (**self).notify_wlc_stopped(wpt_end_condition);
    }
    fn notify_tag_discovered(&self, discovered: bool) {
        (**self).notify_tag_discovered(discovered);
    }
    fn notify_command_timeout(&self) {
        (**self).notify_command_timeout();
    }
    fn notify_observe_mode_changed(&self, enabled: bool) {
        (**self).notify_observe_mode_changed(enabled);
    }
    fn notify_rf_discovery_event(&self, started: bool) {
        (**self).notify_rf_discovery_event(started);
    }
    fn notify_ee_listen_activated(&self, activated: bool) {
        (**self).notify_ee_listen_activated(activated);
    }
    fn notify_se_selected(&self, event: &SeSelected, ee_name: &str) {
        (**self).notify_se_selected(event, ee_name);
    }
    fn notify_endpoint_removed(&self, reason: DeactivateReason) {
        (**self).notify_endpoint_removed(reason);
    }
    fn on_restart_rf_discovery(&self) {
        (**self).on_restart_rf_discovery();
    }
    fn on_observe_mode_disabled_in_firmware(&self, exit_frame: &PollingFrame) {
        (**self).on_observe_mode_disabled_in_firmware(exit_frame);
    }
    fn on_observe_mode_enabled_in_firmware(&self) {
        (**self).on_observe_mode_enabled_in_firmware();
    }
}

/// Events dispatched by the NFC stack.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Event {
    /// RF field status changed.
    #[cfg_attr(not(test), expect(dead_code))]
    RfFieldChanged {
        /// New RF field status.
        status: RfFieldStatus,
    },
    /// A remote target was discovered.
    #[cfg_attr(not(test), expect(dead_code))]
    RfTargetDiscovered {
        /// Discovery ID.
        rf_discovery_id: RfDiscoveryId,
        /// RF protocol.
        rf_protocol: RfProtocolType,
        /// Technology and mode.
        technology_and_mode: RfTechnologyAndMode,
        /// Technology-specific parameters.
        rf_technology_specific_parameters: Vec<u8>,
        /// Notification type (last or more).
        notification_type: DiscoverNotificationType,
    },
    /// A remote target was activated.
    #[cfg_attr(not(test), expect(dead_code))]
    RfActivated {
        /// Activation details.
        activation: ActivationInfo,
    },
    /// RF link was deactivated.
    #[cfg_attr(not(test), expect(dead_code))]
    RfDeactivated {
        /// Deactivation type.
        deactivation_type: DeactivationType,
        /// Deactivation reason.
        deactivation_reason: DeactivationReason,
    },
    /// RF discovery error occurred.
    #[cfg_attr(not(test), expect(dead_code))]
    RfDiscoveryError {
        /// Error status.
        status: Status,
    },
    /// Raw static RF data received.
    #[cfg_attr(not(test), expect(dead_code))]
    StaticRfData {
        /// Payload bytes.
        payload: Bytes,
    },
}

pub(crate) struct Notifier<C: Callbacks> {
    callbacks: C,
    event_rx: mpsc::UnboundedReceiver<Event>,
    discovered_targets: Vec<Target>,
    active_target: Option<Target>,
    is_listen_mode: bool,
    active_listen_tech: Option<NfcTechnology>,
    nfa_proprietary_cfg: Option<Vec<u8>>,
}

impl<C: Callbacks> Notifier<C> {
    pub fn new(callbacks: C, event_rx: mpsc::UnboundedReceiver<Event>) -> Self {
        Self {
            callbacks,
            event_rx,
            discovered_targets: Vec::new(),
            active_target: None,
            is_listen_mode: false,
            active_listen_tech: None,
            nfa_proprietary_cfg: None,
        }
    }

    pub fn set_proprietary_cfg(&mut self, cfg: Vec<u8>) {
        self.nfa_proprietary_cfg = Some(cfg);
    }

    /// Runs the notifier loop, processing events until the channel is closed.
    ///
    /// Note: To terminate the loop during shutdown, the sender side must be dropped.
    ///
    /// # Threading Contract
    /// This method performs blocking reads on the event channel and invokes JNI callbacks
    /// which may block. It must be executed on a thread that is allowed to block (e.g. spawned
    /// via `tokio::task::spawn_blocking`).
    pub fn run(mut self) {
        log::info!("Starting framework notifier loop");
        while let Some(event) = self.event_rx.blocking_recv() {
            self.handle_event(event);
        }
        log::info!("Framework notifier loop stopped");
    }

    fn handle_event(&mut self, event: Event) {
        match event {
            Event::RfFieldChanged { status } => match status {
                RfFieldStatus::FieldDetected => self.callbacks.notify_rf_field_activated(),
                RfFieldStatus::NoFieldDetected => self.callbacks.notify_rf_field_deactivated(),
            },
            Event::RfTargetDiscovered {
                rf_discovery_id,
                rf_protocol,
                technology_and_mode,
                rf_technology_specific_parameters,
                notification_type: _,
            } => self.handle_rf_target_discovered(
                rf_discovery_id,
                rf_protocol,
                technology_and_mode,
                rf_technology_specific_parameters,
            ),
            Event::RfActivated { activation } => self.handle_rf_activated(activation),
            Event::RfDeactivated { deactivation_type: _, deactivation_reason: _ } => {
                self.handle_rf_deactivated()
            }
            // C++ stack ignores NFC_GEN_ERROR_REVT (CORE_GENERIC_ERROR_NTF), so we mimic that behavior here.
            Event::RfDiscoveryError { status: _ } => {}
            Event::StaticRfData { payload } => self.handle_static_rf_data(&payload),
        }
    }

    fn handle_rf_target_discovered(
        &mut self,
        rf_discovery_id: RfDiscoveryId,
        rf_protocol: RfProtocolType,
        technology_and_mode: RfTechnologyAndMode,
        rf_technology_specific_parameters: Vec<u8>,
    ) {
        let handle = u8::from(rf_discovery_id) as u32;
        let new_targets = nfc_tech::expand_targets(
            rf_protocol,
            technology_and_mode,
            handle,
            &rf_technology_specific_parameters,
            None,
            self.nfa_proprietary_cfg.as_deref(),
        );
        let is_first_discovery = self.discovered_targets.is_empty();
        self.discovered_targets.extend(new_targets);
        // We only notify the framework about tag discovery on the very first target
        // discovered in a discovery cycle to avoid redundant notifications for multi-protocol tags.
        if self.active_target.is_none() && is_first_discovery && !self.discovered_targets.is_empty()
        {
            self.callbacks.notify_tag_discovered(true);
        }
    }

    fn handle_rf_activated(&mut self, activation: ActivationInfo) {
        let is_listen = activation.is_listen();
        self.is_listen_mode = is_listen;

        if is_listen {
            if let Some(technology) =
                NfcTechnology::from_mode(activation.activation_rf_technology_and_mode)
            {
                self.active_listen_tech = Some(technology);
                self.callbacks.notify_host_emu_activated(technology);
            } else {
                log::warn!(
                    "Unsupported listen mode: {:?}",
                    activation.activation_rf_technology_and_mode
                );
            }
        } else {
            let active_handle = u8::from(activation.rf_discovery_id) as u32;
            self.discovered_targets.retain(|t| t.handle != active_handle);
            let new_targets = nfc_tech::expand_targets(
                activation.rf_protocol,
                activation.activation_rf_technology_and_mode,
                active_handle,
                &activation.rf_technology_specific_parameters,
                Some(&activation.activation_parameters),
                self.nfa_proprietary_cfg.as_deref(),
            );
            self.discovered_targets.extend(new_targets);

            let uid = nfc_tech::extract_uid(
                activation.activation_rf_technology_and_mode,
                &activation.rf_technology_specific_parameters,
                &activation.activation_parameters,
            );

            let active_targets: Vec<Target> = self
                .discovered_targets
                .iter()
                .filter(|t| t.handle == active_handle)
                .cloned()
                .collect();

            let tag = Tag { handle: active_handle, uid, targets: active_targets };

            if let Some(target) = self.discovered_targets.iter().find(|t| t.handle == active_handle)
            {
                self.active_target = Some(target.clone());
            }

            self.callbacks.notify_tag_discovered(true);
            self.callbacks.notify_ndef_message_listeners(&tag);
        }
    }

    fn handle_rf_deactivated(&mut self) {
        if self.is_listen_mode {
            if let Some(tech) = self.active_listen_tech.take() {
                self.callbacks.notify_host_emu_deactivated(tech);
            }
        } else {
            self.callbacks.notify_tag_discovered(false);
            self.discovered_targets.clear();
            self.active_target = None;
        }
        self.is_listen_mode = false;
    }

    fn handle_static_rf_data(&self, payload: &[u8]) {
        if self.is_listen_mode {
            if let Some(tech) = self.active_listen_tech {
                self.callbacks.notify_host_emu_data(tech, payload);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packets::nci::{BitRate, RfInterfaceType};

    #[tokio::test]
    async fn test_rf_field_changed() {
        let mut mock = MockCallbacks::new();
        mock.expect_notify_rf_field_activated().times(1).return_const(());
        mock.expect_notify_rf_field_deactivated().times(1).return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);

        let handle = tokio::task::spawn_blocking(move || notifier.run());

        event_tx
            .send(Event::RfFieldChanged { status: RfFieldStatus::FieldDetected })
            .expect("Failed to send FieldDetected");
        event_tx
            .send(Event::RfFieldChanged { status: RfFieldStatus::NoFieldDetected })
            .expect("Failed to send NoFieldDetected");

        drop(event_tx); // Stop notifier
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_tag_discovery() {
        let mut mock = MockCallbacks::new();

        // We expect notify_tag_discovered(true)
        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(2)
            .return_const(());

        // We expect notify_ndef_message_listeners with the constructed Tag
        mock.expect_notify_ndef_message_listeners()
            .withf(|tag| {
                tag.handle == 1
                    && tag.uid == vec![0x01, 0x02, 0x03, 0x04]
                    && tag.targets.len() == 1
                    && tag.targets[0].technology == TagTechnology::Iso14443_3a
            })
            .times(1)
            .return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        // 1. Send RfTargetDiscovered
        // Let's use: SENS_RES = [0x01, 0x02], NFCID1 = [0x01, 0x02, 0x03, 0x04], SEL_RSP_LEN = 1, SEL_RSP = 0x08 (SAK), HR_LEN = 0
        let tech_data = vec![0x01, 0x02, 4, 0x01, 0x02, 0x03, 0x04, 1, 0x08, 0];
        event_tx
            .send(Event::RfTargetDiscovered {
                rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
                rf_protocol: RfProtocolType::T2t,
                technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
                rf_technology_specific_parameters: tech_data.clone(),
                notification_type: DiscoverNotificationType::LastNotification,
            })
            .expect("Failed to send RfTargetDiscovered");

        // 2. Send RfActivated
        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::T2t,
            activation_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            rf_technology_specific_parameters: tech_data,
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![], // T2T has no activation parameters in NCI
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_hce_flow() {
        let mut mock = MockCallbacks::new();

        mock.expect_notify_host_emu_activated()
            .with(mockall::predicate::eq(NfcTechnology::A))
            .times(1)
            .return_const(());

        mock.expect_notify_host_emu_data()
            .with(
                mockall::predicate::eq(NfcTechnology::A),
                mockall::predicate::eq(b"\x01\x02\x03".as_ref()),
            )
            .times(1)
            .return_const(());

        mock.expect_notify_host_emu_deactivated()
            .with(mockall::predicate::eq(NfcTechnology::A))
            .times(1)
            .return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::NfcDep,
            activation_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassiveListenMode,
            rf_technology_specific_parameters: vec![],
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassiveListenMode,
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        event_tx
            .send(Event::StaticRfData { payload: bytes::Bytes::from_static(b"\x01\x02\x03") })
            .expect("Failed to send StaticRfData");

        event_tx
            .send(Event::RfDeactivated {
                deactivation_type: DeactivationType::IdleMode,
                deactivation_reason: DeactivationReason::DhRequest,
            })
            .expect("Failed to send RfDeactivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_tag_deactivation() {
        let mut mock = MockCallbacks::new();

        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(2)
            .return_const(());

        mock.expect_notify_ndef_message_listeners().times(1).return_const(());

        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(false))
            .times(1)
            .return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        let tech_data = vec![0x01, 0x02, 4, 0x01, 0x02, 0x03, 0x04, 1, 0x08, 0];
        event_tx
            .send(Event::RfTargetDiscovered {
                rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
                rf_protocol: RfProtocolType::T2t,
                technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
                rf_technology_specific_parameters: tech_data.clone(),
                notification_type: DiscoverNotificationType::LastNotification,
            })
            .expect("Failed to send RfTargetDiscovered");

        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::T2t,
            activation_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            rf_technology_specific_parameters: tech_data,
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        event_tx
            .send(Event::RfDeactivated {
                deactivation_type: DeactivationType::IdleMode,
                deactivation_reason: DeactivationReason::DhRequest,
            })
            .expect("Failed to send RfDeactivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_discovery_error_ignored() {
        let mock = MockCallbacks::new();

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        event_tx
            .send(Event::RfDiscoveryError { status: crate::packets::nci::Status::Failed })
            .expect("Failed to send RfDiscoveryError");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_static_rf_data_ignored_in_poll_mode() {
        let mut mock = MockCallbacks::new();

        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(2)
            .return_const(());
        mock.expect_notify_ndef_message_listeners().times(1).return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        let tech_data = vec![0x01, 0x02, 4, 0x01, 0x02, 0x03, 0x04, 1, 0x08, 0];
        event_tx
            .send(Event::RfTargetDiscovered {
                rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
                rf_protocol: RfProtocolType::T2t,
                technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
                rf_technology_specific_parameters: tech_data.clone(),
                notification_type: DiscoverNotificationType::LastNotification,
            })
            .expect("Failed to send RfTargetDiscovered");

        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::T2t,
            activation_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            rf_technology_specific_parameters: tech_data,
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        event_tx
            .send(Event::StaticRfData { payload: bytes::Bytes::from_static(b"\x01\x02\x03") })
            .expect("Failed to send StaticRfData");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[test]
    fn test_set_proprietary_cfg() {
        let mock = MockCallbacks::new();
        let (_event_tx, event_rx) = mpsc::unbounded_channel();
        let mut notifier = Notifier::new(mock, event_rx);
        notifier.set_proprietary_cfg(vec![1, 2, 3]);
        assert_eq!(notifier.nfa_proprietary_cfg, Some(vec![1, 2, 3]));
    }

    #[tokio::test]
    async fn test_unsupported_listen_mode() {
        let mock = MockCallbacks::new();
        // Expect NO calls to mock.

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::NfcDep,
            activation_rf_technology_and_mode: RfTechnologyAndMode::try_from(0xf0).unwrap(),
            rf_technology_specific_parameters: vec![],
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::try_from(0xf0).unwrap(),
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        event_tx
            .send(Event::StaticRfData { payload: bytes::Bytes::from_static(b"\x01\x02\x03") })
            .expect("Failed to send StaticRfData");

        event_tx
            .send(Event::RfDeactivated {
                deactivation_type: DeactivationType::IdleMode,
                deactivation_reason: DeactivationReason::DhRequest,
            })
            .expect("Failed to send RfDeactivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_deactivate_without_activate() {
        let mut mock = MockCallbacks::new();
        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(false))
            .times(1)
            .return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        event_tx
            .send(Event::RfDeactivated {
                deactivation_type: DeactivationType::IdleMode,
                deactivation_reason: DeactivationReason::DhRequest,
            })
            .expect("Failed to send RfDeactivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }

    #[tokio::test]
    async fn test_unknown_protocol_poll_mode() {
        let mut mock = MockCallbacks::new();

        mock.expect_notify_tag_discovered()
            .with(mockall::predicate::eq(true))
            .times(1)
            .return_const(());

        mock.expect_notify_ndef_message_listeners()
            .withf(|tag| {
                tag.handle == 1
                    && tag.targets.len() == 1
                    && tag.targets[0].technology == TagTechnology::Unknown
            })
            .times(1)
            .return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);
        let handle = tokio::task::spawn_blocking(move || notifier.run());

        let activation = ActivationInfo {
            rf_discovery_id: RfDiscoveryId::try_from(1).expect("Valid RfDiscoveryId"),
            rf_interface: RfInterfaceType::Frame,
            rf_protocol: RfProtocolType::try_from(0x81).unwrap(),
            activation_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            rf_technology_specific_parameters: vec![],
            max_data_packet_payload_size: 255,
            initial_number_of_credits: 1,
            data_exchange_rf_technology_and_mode: RfTechnologyAndMode::NfcAPassivePollMode,
            data_exchange_transmit_bit_rate: BitRate::BitRate106KbitS,
            data_exchange_receive_bit_rate: BitRate::BitRate106KbitS,
            activation_parameters: vec![],
        };
        event_tx.send(Event::RfActivated { activation }).expect("Failed to send RfActivated");

        drop(event_tx);
        handle.await.expect("Notifier task panicked");
    }
}
