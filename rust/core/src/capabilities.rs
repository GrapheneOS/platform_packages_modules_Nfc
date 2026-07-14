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

//! Cached NFCC capabilities learned during initialization.

use crate::packets::nci;

const NFA_EE_MAX_PROTO_TECH_EXT_ROUTE_LEN: u16 = 60;

/// NFCC capabilities needed by framework getters and discovery setup.
#[derive(Debug, Default)]
pub(crate) struct HalCapabilities {
    nci_version: u8,
    max_logical_connections: u8,
    max_routing_table_size: u16,
    max_control_packet_payload_size: u8,
    max_data_packet_payload_size: u8,
    number_of_credits: u8,
    max_nfcv_rf_frame_size: u16,
    supported_rf_interface_count: usize,
    pub lf_t3t_max: u8,
}

impl HalCapabilities {
    pub(crate) fn nci_version(&self) -> u8 {
        self.nci_version
    }

    pub(crate) fn max_routing_table_size(&self) -> u16 {
        self.max_routing_table_size
    }

    pub(crate) fn max_control_packet_payload_size(&self) -> u8 {
        self.max_control_packet_payload_size
    }

    pub(crate) fn aid_table_size(&self) -> u16 {
        self.max_routing_table_size.saturating_sub(NFA_EE_MAX_PROTO_TECH_EXT_ROUTE_LEN)
    }

    pub fn lf_t3t_max(&self) -> u8 {
        self.lf_t3t_max
    }

    pub(crate) fn update_from_core_reset_notification(&mut self, ntf: &nci::CoreResetNotification) {
        self.nci_version = ntf.nci_version();
        log::debug!("Cached NFCC NCI version: 0x{:02x}", ntf.nci_version());
    }

    pub(crate) fn update_from_core_init_response(&mut self, rsp: &nci::CoreInitResponse) {
        self.max_logical_connections = rsp.max_logical_connections();
        self.max_routing_table_size = rsp.max_routing_table_size();
        self.max_control_packet_payload_size = rsp.max_control_packet_payload_size();
        self.max_data_packet_payload_size = rsp.max_data_packet_payload_size();
        self.number_of_credits = rsp.number_of_credits();
        self.max_nfcv_rf_frame_size = rsp.max_nfcv_rf_frame_size();
        self.supported_rf_interface_count = rsp.supported_rf_interfaces().len();

        log::debug!(
            "Cached NFCC capabilities: routing_table={} control_payload={} data_payload={} rf_interfaces={}",
            rsp.max_routing_table_size(),
            rsp.max_control_packet_payload_size(),
            rsp.max_data_packet_payload_size(),
            rsp.supported_rf_interfaces().len()
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packets::nci;

    #[test]
    fn test_default_capabilities() {
        let caps = HalCapabilities::default();
        assert_eq!(caps.nci_version(), 0);
        assert_eq!(caps.max_routing_table_size(), 0);
        assert_eq!(caps.aid_table_size(), 0);
    }

    #[test]
    fn test_update_from_core_reset_notification() {
        let mut caps = HalCapabilities::default();
        let ntf = nci::CoreResetNotification {
            trigger: 0,
            config_status: 0,
            nci_version: 0x20, // NCI 2.0
            unparsed_info: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        caps.update_from_core_reset_notification(&ntf);
        assert_eq!(caps.nci_version(), 0x20);
    }

    #[test]
    fn test_update_from_core_init_response() {
        let mut caps = HalCapabilities::default();
        let rsp = nci::CoreInitResponse {
            max_logical_connections: 4,
            max_routing_table_size: 512,
            max_control_packet_payload_size: 255,
            max_data_packet_payload_size: 255,
            number_of_credits: 1,
            max_nfcv_rf_frame_size: 253,
            supported_rf_interfaces: vec![
                nci::RfInterface { interface: nci::RfInterfaceType::Frame, extensions: vec![] },
                nci::RfInterface { interface: nci::RfInterfaceType::IsoDep, extensions: vec![] },
            ],
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            ..Default::default()
        };

        caps.update_from_core_init_response(&rsp);
        assert_eq!(caps.max_logical_connections, 4);
        assert_eq!(caps.max_routing_table_size(), 512);
        assert_eq!(caps.max_control_packet_payload_size, 255);
        assert_eq!(caps.max_data_packet_payload_size, 255);
        assert_eq!(caps.number_of_credits, 1);
        assert_eq!(caps.max_nfcv_rf_frame_size, 253);
        assert_eq!(caps.supported_rf_interface_count, 2);
    }

    #[test]
    fn test_aid_table_size() {
        let caps = HalCapabilities { max_routing_table_size: 100, ..Default::default() };
        // 100 - 60 = 40
        assert_eq!(caps.aid_table_size(), 40);

        // Saturation check: 50 - 60 = 0 (saturated)
        let caps_saturated = HalCapabilities { max_routing_table_size: 50, ..Default::default() };
        assert_eq!(caps_saturated.aid_table_size(), 0);
    }
}
