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
#[allow(dead_code)]
#[derive(Debug, Default)]
pub(crate) struct HalCapabilities {
    // TODO: expose these values through actor commands and JNI getters.
    nci_version: Option<u8>,
    max_logical_connections: Option<u8>,
    max_routing_table_size: Option<u16>,
    max_control_packet_payload_size: Option<u8>,
    max_data_packet_payload_size: Option<u8>,
    number_of_credits: Option<u8>,
    max_nfcv_rf_frame_size: Option<u16>,
    supported_rf_interface_count: Option<usize>,
}

impl HalCapabilities {
    pub fn clear(&mut self) {
        *self = Self::default();
    }

    pub fn nci_version(&self) -> Option<u8> {
        self.nci_version
    }

    pub fn max_routing_table_size(&self) -> Option<u16> {
        self.max_routing_table_size
    }

    pub fn aid_table_size(&self) -> Option<u16> {
        self.max_routing_table_size
            .map(|size| size.saturating_sub(NFA_EE_MAX_PROTO_TECH_EXT_ROUTE_LEN))
    }

    pub fn update_from_core_reset_notification(&mut self, ntf: &nci::CoreResetNotification) {
        self.nci_version = Some(ntf.nci_version());
        log::debug!("Cached NFCC NCI version: 0x{:02x}", ntf.nci_version());
    }

    pub fn update_from_core_init_response(&mut self, rsp: &nci::CoreInitResponse) {
        self.max_logical_connections = Some(rsp.max_logical_connections());
        self.max_routing_table_size = Some(rsp.max_routing_table_size());
        self.max_control_packet_payload_size = Some(rsp.max_control_packet_payload_size());
        self.max_data_packet_payload_size = Some(rsp.max_data_packet_payload_size());
        self.number_of_credits = Some(rsp.number_of_credits());
        self.max_nfcv_rf_frame_size = Some(rsp.max_nfcv_rf_frame_size());
        self.supported_rf_interface_count = Some(rsp.supported_rf_interfaces().len());

        log::debug!(
            "Cached NFCC capabilities: routing_table={} control_payload={} data_payload={} rf_interfaces={}",
            rsp.max_routing_table_size(),
            rsp.max_control_packet_payload_size(),
            rsp.max_data_packet_payload_size(),
            rsp.supported_rf_interfaces().len()
        );
    }
}
