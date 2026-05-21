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

//! Shared NCI DATA connection ownership.

use crate::error::NfcError;
use crate::packets::nci;
use bytes::Bytes;

const NCI_HEADER_LEN: usize = 3;
const NCI_MT_DATA: u8 = 0x00;
const NCI_MT_NOTIFICATION: u8 = 0x03;
const NCI_GID_CORE: u8 = 0x00;
const NCI_OID_CONN_CREDITS: u8 = 0x06;
const NCI_STATIC_RF_CONN_ID: u8 = 0x00;
const NCI_CONN_ID_MASK: u8 = 0x0f;
const NCI_GID_MASK: u8 = 0x0f;
const NCI_OID_MASK: u8 = 0x3f;
const NCI_PBF_INCOMPLETE_MASK: u8 = 0x10;
const NCI_DATA_CREDITS_MASK: u8 = 0x03;

/// Actor-owned NCI DATA connection manager.
#[derive(Debug, Default)]
pub(crate) struct ConnectionManager {
    static_rf: ConnectionState,
}

/// Bottom-up events emitted by NCI DATA connection handling.
#[derive(Debug)]
pub(crate) enum ConnectionEvent {
    /// A complete static RF DATA payload was received.
    StaticRfData {
        /// Complete static RF payload.
        payload: Bytes,
    },
    /// Static RF DATA fragment was buffered and more fragments are expected.
    StaticRfFragmentBuffered {
        /// Length of the fragment just received.
        fragment_len: usize,
        /// Total buffered length for the in-progress payload.
        buffered_len: usize,
    },
    /// Credits were updated for a connection.
    CreditsUpdated {
        /// NCI connection ID.
        conn_id: u8,
        /// Credits received in this notification.
        added_credits: u8,
        /// Current credit count if the connection is owned by this manager.
        total_credits: Option<u8>,
    },
    /// A logical connection reported an interface error.
    InterfaceError {
        /// NCI connection ID.
        conn_id: u8,
        /// Error status reported by CORE_INTERFACE_ERROR_NTF.
        status: nci::Status,
    },
    /// DATA arrived for a connection the scaffold does not own yet.
    UnsupportedDynamicData {
        /// NCI connection ID.
        conn_id: u8,
        /// Payload length.
        payload_len: usize,
    },
    /// Static RF DATA arrived while no RF endpoint is active.
    UnexpectedStaticRfData {
        /// Payload length.
        payload_len: usize,
    },
}

/// Whether a packet belonged to connection handling.
#[derive(Debug)]
pub(crate) enum ConnectionOutcome {
    /// The packet is not owned by the connection manager.
    NotHandled,
    /// The packet was consumed by connection handling.
    Handled(Vec<ConnectionEvent>),
}

#[derive(Debug, Default)]
struct ConnectionState {
    active: bool,
    credits: u8,
    max_payload_size: u8,
    inbound_fragments: Vec<u8>,
}

impl ConnectionManager {
    pub(crate) fn new() -> Self {
        Self::default()
    }

    pub(crate) fn reset(&mut self) {
        *self = Self::default();
    }

    pub(crate) fn configure_static_rf(&mut self, max_payload_size: u8, initial_credits: u8) {
        self.static_rf = ConnectionState {
            active: true,
            credits: initial_credits,
            max_payload_size,
            inbound_fragments: Vec::new(),
        };
        log::debug!(
            "Configured static RF connection: max_payload_size={} credits={}",
            max_payload_size,
            initial_credits
        );
    }

    pub(crate) fn reset_static_rf(&mut self) {
        self.static_rf = ConnectionState::default();
    }

    /// Builds outbound static RF DATA packets and consumes one credit per packet.
    ///
    /// This is a staged primitive for the upcoming tag/transceive path. The
    /// actor does not expose outbound RF DATA yet because it still needs
    /// credit-wait behavior.
    #[allow(dead_code)]
    pub(crate) fn prepare_static_rf_data_packets(
        &mut self,
        payload: Bytes,
    ) -> Result<Vec<Bytes>, NfcError> {
        if !self.static_rf.active {
            return Err(NfcError::NoActiveRfConnection);
        }

        let max_payload_size = usize::from(self.static_rf.max_payload_size);
        if max_payload_size == 0 {
            return Err(NfcError::ProtocolError);
        }

        let packet_count =
            if payload.is_empty() { 1 } else { payload.len().div_ceil(max_payload_size) };
        if packet_count > usize::from(self.static_rf.credits) {
            return Err(NfcError::InsufficientCredits {
                required: packet_count,
                available: self.static_rf.credits,
            });
        }

        self.static_rf.credits -= packet_count as u8;
        let mut packets = Vec::with_capacity(packet_count);
        if payload.is_empty() {
            packets.push(Bytes::from_static(&[NCI_STATIC_RF_CONN_ID, 0x00, 0x00]));
            return Ok(packets);
        }

        for (index, fragment) in payload.chunks(max_payload_size).enumerate() {
            let incomplete = index + 1 < packet_count;
            let pbf = if incomplete { NCI_PBF_INCOMPLETE_MASK } else { 0x00 };
            let mut packet = Vec::with_capacity(NCI_HEADER_LEN + fragment.len());
            packet.push(NCI_STATIC_RF_CONN_ID | pbf);
            packet.push(0x00);
            packet.push(fragment.len() as u8);
            packet.extend_from_slice(fragment);
            packets.push(Bytes::from(packet));
        }

        Ok(packets)
    }

    /// Handles an NCI DATA packet, or returns `NotHandled` if this is not DATA.
    pub(crate) fn handle_raw_data_packet(
        &mut self,
        data: Bytes,
    ) -> Result<ConnectionOutcome, NfcError> {
        if data.first().map(|byte| message_type(*byte)) != Some(NCI_MT_DATA) {
            return Ok(ConnectionOutcome::NotHandled);
        }

        let Some(header) = parse_data_header(&data)? else {
            return Ok(ConnectionOutcome::Handled(Vec::new()));
        };

        let payload = data.slice(NCI_HEADER_LEN..NCI_HEADER_LEN + header.payload_len);
        if header.conn_id != NCI_STATIC_RF_CONN_ID {
            let mut events = Vec::new();
            if header.credits != 0 {
                events.push(self.add_credits(header.conn_id, header.credits));
            }
            log::debug!(
                "Received DATA packet for unsupported dynamic conn_id=0x{:02x}, payload_len={}",
                header.conn_id,
                payload.len()
            );
            events.push(ConnectionEvent::UnsupportedDynamicData {
                conn_id: header.conn_id,
                payload_len: payload.len(),
            });
            return Ok(ConnectionOutcome::Handled(events));
        }

        if !self.static_rf.active {
            log::warn!("Received static RF DATA while no RF endpoint is active");
            return Ok(ConnectionOutcome::Handled(vec![ConnectionEvent::UnexpectedStaticRfData {
                payload_len: payload.len(),
            }]));
        }

        let mut events = Vec::new();
        if header.credits != 0 {
            events.push(self.add_credits(header.conn_id, header.credits));
        }

        if payload.len() > usize::from(self.static_rf.max_payload_size) {
            log::warn!(
                "Static RF DATA payload_len={} exceeds cached max_payload_size={}",
                payload.len(),
                self.static_rf.max_payload_size
            );
        }

        if header.incomplete {
            self.static_rf.inbound_fragments.extend_from_slice(&payload);
            log::debug!(
                "Buffered static RF DATA fragment: fragment_len={} buffered_len={}",
                payload.len(),
                self.static_rf.inbound_fragments.len()
            );
            events.push(ConnectionEvent::StaticRfFragmentBuffered {
                fragment_len: payload.len(),
                buffered_len: self.static_rf.inbound_fragments.len(),
            });
            return Ok(ConnectionOutcome::Handled(events));
        }

        if self.static_rf.inbound_fragments.is_empty() {
            log::debug!("Received complete static RF DATA payload_len={}", payload.len());
            events.push(ConnectionEvent::StaticRfData { payload });
            return Ok(ConnectionOutcome::Handled(events));
        }

        self.static_rf.inbound_fragments.extend_from_slice(&payload);
        let complete_payload = Bytes::copy_from_slice(&self.static_rf.inbound_fragments);
        let complete_len = self.static_rf.inbound_fragments.len();
        self.static_rf.inbound_fragments.clear();
        log::debug!("Reassembled static RF DATA payload_len={}", complete_len);
        events.push(ConnectionEvent::StaticRfData { payload: complete_payload });
        Ok(ConnectionOutcome::Handled(events))
    }

    /// Handles CORE_CONN_CREDITS_NTF, or returns `NotHandled` for other packets.
    pub(crate) fn handle_core_conn_credits_notification(
        &mut self,
        data: &[u8],
    ) -> Result<ConnectionOutcome, NfcError> {
        if !is_core_conn_credits_notification(data) {
            return Ok(ConnectionOutcome::NotHandled);
        }

        let Some(payload) = packet_payload(data)? else {
            return Ok(ConnectionOutcome::Handled(Vec::new()));
        };
        let Some((&entry_count, entries)) = payload.split_first() else {
            return Err(NfcError::ProtocolError);
        };

        let expected_len = usize::from(entry_count) * 2;
        if entries.len() < expected_len {
            return Err(NfcError::ProtocolError);
        }

        let mut events = Vec::new();
        for entry in entries[..expected_len].chunks_exact(2) {
            let conn_id = entry[0] & NCI_CONN_ID_MASK;
            let credits = entry[1];
            events.push(self.add_credits(conn_id, credits));
        }

        Ok(ConnectionOutcome::Handled(events))
    }

    fn add_credits(&mut self, conn_id: u8, credits: u8) -> ConnectionEvent {
        if conn_id != NCI_STATIC_RF_CONN_ID {
            log::debug!(
                "Received credits for unsupported dynamic conn_id=0x{:02x}: credits={}",
                conn_id,
                credits
            );
            return ConnectionEvent::CreditsUpdated {
                conn_id,
                added_credits: credits,
                total_credits: None,
            };
        }

        self.static_rf.credits = self.static_rf.credits.saturating_add(credits);
        log::debug!("Static RF credits updated: credits={}", self.static_rf.credits);
        ConnectionEvent::CreditsUpdated {
            conn_id,
            added_credits: credits,
            total_credits: Some(self.static_rf.credits),
        }
    }

    pub(crate) fn handle_interface_error(
        &mut self,
        status: nci::Status,
        conn_id: u8,
    ) -> Vec<ConnectionEvent> {
        log::warn!(
            "Received CORE_INTERFACE_ERROR_NTF status={:?} conn_id=0x{:02x}",
            status,
            conn_id
        );
        if conn_id == NCI_STATIC_RF_CONN_ID {
            self.static_rf.inbound_fragments.clear();
        }
        vec![ConnectionEvent::InterfaceError { conn_id, status }]
    }
}

#[derive(Debug)]
struct ParsedPacketHeader {
    payload_len: usize,
}

#[derive(Debug)]
struct ParsedDataHeader {
    conn_id: u8,
    payload_len: usize,
    incomplete: bool,
    credits: u8,
}

fn parse_packet_header(data: &[u8]) -> Result<Option<ParsedPacketHeader>, NfcError> {
    if data.is_empty() {
        return Ok(None);
    }
    if data.len() < NCI_HEADER_LEN {
        return Err(NfcError::ProtocolError);
    }

    let payload_len = usize::from(data[2]);
    if data.len() < NCI_HEADER_LEN + payload_len {
        return Err(NfcError::ProtocolError);
    }

    Ok(Some(ParsedPacketHeader { payload_len }))
}

fn packet_payload(data: &[u8]) -> Result<Option<&[u8]>, NfcError> {
    let Some(header) = parse_packet_header(data)? else {
        return Ok(None);
    };
    Ok(Some(&data[NCI_HEADER_LEN..NCI_HEADER_LEN + header.payload_len]))
}

fn parse_data_header(data: &[u8]) -> Result<Option<ParsedDataHeader>, NfcError> {
    let Some(header) = parse_packet_header(data)? else {
        return Ok(None);
    };

    Ok(Some(ParsedDataHeader {
        conn_id: data[0] & NCI_CONN_ID_MASK,
        payload_len: header.payload_len,
        incomplete: data[0] & NCI_PBF_INCOMPLETE_MASK != 0,
        credits: data[1] & NCI_DATA_CREDITS_MASK,
    }))
}

fn is_core_conn_credits_notification(data: &[u8]) -> bool {
    if data.len() < NCI_HEADER_LEN {
        return false;
    }
    message_type(data[0]) == NCI_MT_NOTIFICATION
        && (data[0] & NCI_GID_MASK) == NCI_GID_CORE
        && (data[1] & NCI_OID_MASK) == NCI_OID_CONN_CREDITS
}

fn message_type(header_byte: u8) -> u8 {
    (header_byte >> 5) & 0x07
}

#[cfg(test)]
mod tests {
    use super::*;

    fn unwrap_events(outcome: ConnectionOutcome) -> Vec<ConnectionEvent> {
        match outcome {
            ConnectionOutcome::Handled(events) => events,
            ConnectionOutcome::NotHandled => panic!("expected connection packet to be handled"),
        }
    }

    #[test]
    fn non_data_packet_is_not_consumed_by_connection_manager() {
        let mut manager = ConnectionManager::new();
        let packet = Bytes::from_static(&[0x60, 0x00, 0x00]);

        assert!(matches!(
            manager.handle_raw_data_packet(packet).unwrap(),
            ConnectionOutcome::NotHandled
        ));
    }

    #[test]
    fn complete_static_rf_data_is_consumed() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);

        let packet = Bytes::from_static(&[0x00, 0x00, 0x02, 0xaa, 0xbb]);

        let events = unwrap_events(manager.handle_raw_data_packet(packet).unwrap());
        assert!(matches!(events.as_slice(), [ConnectionEvent::StaticRfData { .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn static_rf_data_without_active_endpoint_is_reported() {
        let mut manager = ConnectionManager::new();
        let packet = Bytes::from_static(&[0x00, 0x00, 0x02, 0xaa, 0xbb]);

        let events = unwrap_events(manager.handle_raw_data_packet(packet).unwrap());

        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::UnexpectedStaticRfData { payload_len: 2 }]
        ));
    }

    #[test]
    fn fragmented_static_rf_data_is_reassembled() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);

        let first = Bytes::from_static(&[0x10, 0x00, 0x02, 0xaa, 0xbb]);
        let second = Bytes::from_static(&[0x00, 0x00, 0x01, 0xcc]);

        let events = unwrap_events(manager.handle_raw_data_packet(first).unwrap());
        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::StaticRfFragmentBuffered { fragment_len: 2, buffered_len: 2 }]
        ));
        assert_eq!(manager.static_rf.inbound_fragments, vec![0xaa, 0xbb]);
        let events = unwrap_events(manager.handle_raw_data_packet(second).unwrap());
        assert!(matches!(events.as_slice(), [ConnectionEvent::StaticRfData { .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn core_conn_credits_update_static_rf_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);

        let ntf = [0x60, 0x06, 0x03, 0x01, 0x00, 0x02];

        let events = unwrap_events(manager.handle_core_conn_credits_notification(&ntf).unwrap());
        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::CreditsUpdated {
                conn_id: 0,
                added_credits: 2,
                total_credits: Some(3)
            }]
        ));
        assert_eq!(manager.static_rf.credits, 3);
    }

    #[test]
    fn empty_core_conn_credits_notification_is_consumed_without_events() {
        let mut manager = ConnectionManager::new();
        let ntf = [0x60, 0x06, 0x01, 0x00];

        let events = unwrap_events(manager.handle_core_conn_credits_notification(&ntf).unwrap());

        assert!(events.is_empty());
    }

    #[test]
    fn non_core_conn_credits_notification_is_not_consumed_by_connection_manager() {
        let mut manager = ConnectionManager::new();
        let ntf = [0x61, 0x07, 0x01, 0x00];

        assert!(matches!(
            manager.handle_core_conn_credits_notification(&ntf).unwrap(),
            ConnectionOutcome::NotHandled
        ));
    }

    #[test]
    fn core_conn_credits_can_seed_zero_initial_static_rf_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 0);

        let ntf = [0x60, 0x06, 0x03, 0x01, 0x00, 0x01];

        let events = unwrap_events(manager.handle_core_conn_credits_notification(&ntf).unwrap());
        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::CreditsUpdated {
                conn_id: 0,
                added_credits: 1,
                total_credits: Some(1)
            }]
        ));
        assert_eq!(manager.static_rf.credits, 1);
    }

    #[test]
    fn dynamic_data_is_reported_as_unsupported() {
        let mut manager = ConnectionManager::new();
        let packet = Bytes::from_static(&[0x01, 0x00, 0x02, 0xaa, 0xbb]);

        let events = unwrap_events(manager.handle_raw_data_packet(packet).unwrap());

        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::UnsupportedDynamicData { conn_id: 1, payload_len: 2 }]
        ));
    }

    #[test]
    fn data_packet_credits_are_accounted() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);
        manager.static_rf.credits = 0;
        let packet = Bytes::from_static(&[0x00, 0x02, 0x01, 0xaa]);

        let events = unwrap_events(manager.handle_raw_data_packet(packet).unwrap());

        assert!(matches!(
            events.as_slice(),
            [
                ConnectionEvent::CreditsUpdated {
                    conn_id: 0,
                    added_credits: 2,
                    total_credits: Some(2),
                },
                ConnectionEvent::StaticRfData { .. }
            ]
        ));
        assert_eq!(manager.static_rf.credits, 2);
    }

    #[test]
    fn interface_error_clears_static_rf_reassembly() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);
        manager.static_rf.inbound_fragments.extend_from_slice(&[0xaa, 0xbb]);

        let events = manager.handle_interface_error(nci::Status::RfProtocolException, 0);

        assert!(matches!(events.as_slice(), [ConnectionEvent::InterfaceError { conn_id: 0, .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn outbound_static_rf_data_is_fragmented_and_consumes_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(2, 3);

        let packets = manager
            .prepare_static_rf_data_packets(Bytes::from_static(&[0xaa, 0xbb, 0xcc]))
            .unwrap();

        assert_eq!(
            packets,
            vec![
                Bytes::from_static(&[0x10, 0x00, 0x02, 0xaa, 0xbb]),
                Bytes::from_static(&[0x00, 0x00, 0x01, 0xcc])
            ]
        );
        assert_eq!(manager.static_rf.credits, 1);
    }

    #[test]
    fn outbound_static_rf_data_requires_enough_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(2, 1);

        let result =
            manager.prepare_static_rf_data_packets(Bytes::from_static(&[0xaa, 0xbb, 0xcc]));

        assert!(matches!(result, Err(NfcError::InsufficientCredits { required: 2, available: 1 })));
        assert_eq!(manager.static_rf.credits, 1);
    }
}
