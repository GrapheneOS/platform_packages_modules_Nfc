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
use crate::packets::nci::{
    ConnId, CoreConnCreditsNotification, DataPacket, PacketBoundaryFlag, Status,
};
use bytes::Bytes;
use std::collections::VecDeque;
use tokio::sync::oneshot;

/// Actor-owned NCI DATA connection manager.
#[derive(Debug, Default)]
pub(crate) struct ConnectionManager {
    static_rf: ConnectionState,
}

/// Bottom-up events emitted by NCI DATA connection handling.
#[derive(Clone, Debug, Eq, PartialEq)]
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
        status: Status,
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

#[allow(dead_code)]
#[derive(Debug, Default)]
struct ConnectionState {
    active: bool,
    credits: u8,
    max_payload_size: u8,
    inbound_fragments: Vec<u8>,
    tx_queue: VecDeque<DataPacket>,
    pending_reply: Option<oneshot::Sender<Result<Bytes, NfcError>>>,
}

impl ConnectionManager {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn configure_static_rf(&mut self, max_payload_size: u8, initial_credits: u8) {
        self.static_rf = ConnectionState {
            active: true,
            credits: initial_credits,
            max_payload_size,
            inbound_fragments: Vec::new(),
            ..Default::default()
        };
        log::debug!(
            "Configured static RF connection: max_payload_size={} credits={}",
            max_payload_size,
            initial_credits
        );
    }

    pub fn reset_static_rf(&mut self) {
        self.static_rf = ConnectionState::default();
    }

    #[allow(dead_code)]
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    #[allow(dead_code)]
    pub fn static_rf_credits(&self) -> u8 {
        self.static_rf.credits
    }

    #[allow(dead_code)]
    pub fn take_static_rf_reply(&mut self) -> Option<oneshot::Sender<Result<Bytes, NfcError>>> {
        self.static_rf.pending_reply.take()
    }

    #[allow(dead_code)]
    pub fn prepare_static_rf(
        &mut self,
        payload: Bytes,
        reply: oneshot::Sender<Result<Bytes, NfcError>>,
    ) {
        if !self.static_rf.active {
            let _ = reply.send(Err(NfcError::NoActiveRfConnection));
            return;
        }

        if let Some(ref pending) = self.static_rf.pending_reply {
            if !pending.is_closed() {
                let _ = reply.send(Err(NfcError::Busy));
                return;
            } else {
                self.static_rf.tx_queue.clear();
                self.static_rf.inbound_fragments.clear();
            }
        }

        let max_payload_size = usize::from(self.static_rf.max_payload_size);
        if max_payload_size == 0 {
            let _ = reply.send(Err(NfcError::CommandFailed));
            return;
        }

        if payload.is_empty() {
            self.static_rf.tx_queue.push_back(DataPacket {
                conn_id: ConnId::StaticRf,
                pbf: PacketBoundaryFlag::CompleteOrFinal,
                payload: Vec::new(),
                ..Default::default()
            });
        } else {
            let packet_count = payload.len().div_ceil(max_payload_size);
            for (index, fragment) in payload.chunks(max_payload_size).enumerate() {
                let incomplete = index + 1 < packet_count;
                let pbf = if incomplete {
                    PacketBoundaryFlag::Incomplete
                } else {
                    PacketBoundaryFlag::CompleteOrFinal
                };
                self.static_rf.tx_queue.push_back(DataPacket {
                    conn_id: ConnId::StaticRf,
                    pbf,
                    payload: fragment.to_vec(),
                    ..Default::default()
                });
            }
        }

        self.static_rf.pending_reply = Some(reply);
    }

    #[allow(dead_code)]
    pub fn pop_static_rf(&mut self) -> Option<DataPacket> {
        if let Some(ref pending) = self.static_rf.pending_reply {
            if pending.is_closed() {
                self.static_rf.tx_queue.clear();
                self.static_rf.inbound_fragments.clear();
                self.static_rf.pending_reply = None;
                return None;
            }
        }
        if self.static_rf.credits > 0 {
            if let Some(packet) = self.static_rf.tx_queue.pop_front() {
                self.static_rf.credits -= 1;
                return Some(packet);
            }
        }
        None
    }

    /// Handles an NCI DATA packet.
    pub fn handle_data(&mut self, packet: &DataPacket) -> Vec<ConnectionEvent> {
        let mut events = Vec::new();

        if packet.cr() != 0 {
            events.push(self.add_credits(packet.conn_id(), packet.cr()));
        }

        if packet.conn_id() != ConnId::StaticRf {
            log::debug!(
                "Received DATA packet for unsupported dynamic conn_id={:?}, payload_len={}",
                packet.conn_id(),
                packet.payload.len()
            );
            events.push(ConnectionEvent::UnsupportedDynamicData {
                conn_id: u8::from(packet.conn_id()),
                payload_len: packet.payload.len(),
            });
            return events;
        }

        if !self.static_rf.active {
            log::warn!("Received static RF DATA while no RF endpoint is active");
            events.push(ConnectionEvent::UnexpectedStaticRfData {
                payload_len: packet.payload.len(),
            });
            return events;
        }

        if packet.payload.len() > usize::from(self.static_rf.max_payload_size) {
            log::warn!(
                "Static RF DATA payload_len={} exceeds cached max_payload_size={}",
                packet.payload.len(),
                self.static_rf.max_payload_size
            );
        }

        if packet.pbf == PacketBoundaryFlag::Incomplete {
            self.static_rf.inbound_fragments.extend_from_slice(&packet.payload);
            log::debug!(
                "Buffered static RF DATA fragment: fragment_len={} buffered_len={}",
                packet.payload.len(),
                self.static_rf.inbound_fragments.len()
            );
            events.push(ConnectionEvent::StaticRfFragmentBuffered {
                fragment_len: packet.payload.len(),
                buffered_len: self.static_rf.inbound_fragments.len(),
            });
            return events;
        }

        if self.static_rf.inbound_fragments.is_empty() {
            log::debug!("Received complete static RF DATA payload_len={}", packet.payload.len());
            events.push(ConnectionEvent::StaticRfData {
                payload: Bytes::copy_from_slice(&packet.payload),
            });
            return events;
        }

        self.static_rf.inbound_fragments.extend_from_slice(&packet.payload);
        let complete_payload = Bytes::copy_from_slice(&self.static_rf.inbound_fragments);
        let complete_len = self.static_rf.inbound_fragments.len();
        self.static_rf.inbound_fragments.clear();
        log::debug!("Reassembled static RF DATA payload_len={}", complete_len);
        events.push(ConnectionEvent::StaticRfData { payload: complete_payload });
        events
    }

    /// Handles CORE_CONN_CREDITS_NTF.
    pub fn handle_core_conn_credits_notification(
        &mut self,
        ntf: &CoreConnCreditsNotification,
    ) -> Vec<ConnectionEvent> {
        let mut events = Vec::new();
        for entry in &ntf.connections {
            events.push(self.add_credits(entry.conn_id, entry.credits));
        }
        events
    }

    fn add_credits(&mut self, conn_id: ConnId, credits: u8) -> ConnectionEvent {
        if conn_id != ConnId::StaticRf {
            log::debug!(
                "Received credits for unsupported dynamic conn_id={:?}: credits={}",
                conn_id,
                credits
            );
            return ConnectionEvent::CreditsUpdated {
                conn_id: u8::from(conn_id),
                added_credits: credits,
                total_credits: None,
            };
        }

        self.static_rf.credits = self.static_rf.credits.saturating_add(credits);
        log::debug!("Static RF credits updated: credits={}", self.static_rf.credits);
        ConnectionEvent::CreditsUpdated {
            conn_id: u8::from(conn_id),
            added_credits: credits,
            total_credits: Some(self.static_rf.credits),
        }
    }

    pub fn handle_interface_error(&mut self, status: Status, conn_id: u8) -> Vec<ConnectionEvent> {
        log::warn!(
            "Received CORE_INTERFACE_ERROR_NTF status={:?} conn_id=0x{:02x}",
            status,
            conn_id
        );
        if conn_id == u8::from(ConnId::StaticRf) {
            self.static_rf.inbound_fragments.clear();
        }
        vec![ConnectionEvent::InterfaceError { conn_id, status }]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packets::nci::ConnectionCredits;

    fn setup_manager() -> ConnectionManager {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);
        manager
    }

    #[test]
    fn complete_static_rf_data_is_consumed() {
        let mut manager = setup_manager();

        let packet = DataPacket { payload: vec![0xaa, 0xbb], ..Default::default() };

        let events = manager.handle_data(&packet);
        assert!(matches!(events.as_slice(), [ConnectionEvent::StaticRfData { .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn static_rf_data_without_active_endpoint_is_reported() {
        let mut manager = ConnectionManager::new();
        let packet = DataPacket { payload: vec![0xaa, 0xbb], ..Default::default() };

        let events = manager.handle_data(&packet);

        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::UnexpectedStaticRfData { payload_len: 2 }]
        ));
    }

    #[test]
    fn fragmented_static_rf_data_is_reassembled() {
        let mut manager = setup_manager();

        let first = DataPacket {
            pbf: PacketBoundaryFlag::Incomplete,
            payload: vec![0xaa, 0xbb],
            ..Default::default()
        };
        let second = DataPacket { payload: vec![0xcc], ..Default::default() };

        let events = manager.handle_data(&first);
        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::StaticRfFragmentBuffered { fragment_len: 2, buffered_len: 2 }]
        ));
        assert_eq!(manager.static_rf.inbound_fragments, vec![0xaa, 0xbb]);
        let events = manager.handle_data(&second);
        assert!(matches!(events.as_slice(), [ConnectionEvent::StaticRfData { .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn core_conn_credits_update_static_rf_credits() {
        let mut manager = setup_manager();

        let ntf = CoreConnCreditsNotification {
            connections: vec![ConnectionCredits { credits: 2, ..Default::default() }],
            ..Default::default()
        };

        let events = manager.handle_core_conn_credits_notification(&ntf);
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
    fn handle_data_ignored_for_non_static_rf_conn_id() {
        let mut manager = setup_manager();

        let packet = DataPacket {
            conn_id: ConnId::try_from(2).unwrap(),
            payload: vec![0xaa, 0xbb],
            ..Default::default()
        };

        let events = manager.handle_data(&packet);
        assert!(matches!(
            events.as_slice(),
            [ConnectionEvent::UnsupportedDynamicData { conn_id: 2, payload_len: 2 }]
        ));
    }

    #[test]
    fn data_packet_credits_are_accounted() {
        let mut manager = setup_manager();
        manager.static_rf.credits = 0;
        let packet = DataPacket { cr: 2, payload: vec![0xaa], ..Default::default() };

        let events = manager.handle_data(&packet);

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
        let mut manager = setup_manager();
        manager.static_rf.inbound_fragments.extend_from_slice(&[0xaa, 0xbb]);

        let events = manager.handle_interface_error(Status::RfProtocolException, 0);

        assert!(matches!(events.as_slice(), [ConnectionEvent::InterfaceError { conn_id: 0, .. }]));
        assert!(manager.static_rf.inbound_fragments.is_empty());
    }

    #[test]
    fn outbound_static_rf_data_is_fragmented_and_consumes_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(2, 3);
        let (tx, _rx) = oneshot::channel();

        manager.prepare_static_rf(Bytes::from_static(&[0xaa, 0xbb, 0xcc]), tx);
        assert_eq!(
            manager.pop_static_rf(),
            Some(DataPacket {
                conn_id: ConnId::StaticRf,
                pbf: PacketBoundaryFlag::Incomplete,
                payload: vec![0xaa, 0xbb],
                ..Default::default()
            })
        );
        assert_eq!(
            manager.pop_static_rf(),
            Some(DataPacket {
                conn_id: ConnId::StaticRf,
                pbf: PacketBoundaryFlag::CompleteOrFinal,
                payload: vec![0xcc],
                ..Default::default()
            })
        );
        assert_eq!(manager.pop_static_rf(), None);
        assert_eq!(manager.static_rf.credits, 1);
    }

    #[test]
    fn outbound_static_rf_data_respects_credits() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(2, 1);
        let (tx, _rx) = oneshot::channel();

        manager.prepare_static_rf(Bytes::from_static(&[0xaa, 0xbb, 0xcc]), tx);

        let packet = manager.pop_static_rf();
        assert!(packet.is_some());
        assert_eq!(manager.static_rf.credits, 0);

        // Add more credits to flush the remaining packet
        manager.handle_core_conn_credits_notification(&CoreConnCreditsNotification {
            connections: vec![ConnectionCredits { credits: 1, ..Default::default() }],
            ..Default::default()
        });

        let packet_2 = manager.pop_static_rf();
        assert!(packet_2.is_some());
        assert_eq!(manager.static_rf.credits, 0);
    }

    #[test]
    fn outbound_static_rf_rejects_concurrent_tx_when_busy() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);
        let (tx1, _rx1) = oneshot::channel();
        let (tx2, rx2) = oneshot::channel();

        // First enqueue succeeds
        assert!(manager.static_rf.pending_reply.is_none());
        manager.prepare_static_rf(Bytes::from_static(&[0xaa]), tx1);
        assert!(manager.static_rf.pending_reply.is_some());

        // Second enqueue must be rejected with NfcError::Busy
        manager.prepare_static_rf(Bytes::from_static(&[0xbb]), tx2);
        let res = rx2.blocking_recv().unwrap();
        assert!(matches!(res, Err(NfcError::Busy)));
    }

    #[test]
    fn reset_static_rf_clears_queue_and_reply() {
        let mut manager = ConnectionManager::new();
        manager.configure_static_rf(8, 1);
        let (tx, rx) = oneshot::channel();

        manager.prepare_static_rf(Bytes::from_static(&[0xaa]), tx);
        assert!(manager.static_rf.active);
        assert!(manager.static_rf.pending_reply.is_some());

        manager.reset_static_rf();
        assert!(!manager.static_rf.active);
        assert!(manager.static_rf.pending_reply.is_none());

        // The pending reply channel should be dropped
        assert!(rx.blocking_recv().is_err());
    }
}
