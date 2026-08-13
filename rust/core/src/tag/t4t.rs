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

//! Type 4 Tag (ISO-DEP / T4T) APDU Protocol Handler.

use super::{Endpoint, NdefInfo, NdefMode};
use crate::actor::WorkerCommand;
use crate::error::NfcError;
use crate::packets::t4t::{
    CapabilityContainer, ReadBinaryApdu, SelectAidApdu, SelectFileApdu, UpdateBinaryApdu,
};
use bytes::Bytes;
use pdl_runtime::Packet;
use std::time::Duration;
use tokio::sync::{mpsc, oneshot};

const STATUS_WORD_OK: [u8; 2] = [0x90, 0x00];
const DEFAULT_NDEF_FILE_ID: u16 = 0xe104;
const T4T_V2_AID: &[u8] = &[0xd2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01];
const T4T_V1_AID: &[u8] = &[0xd2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x00];
const CC_FILE_ID: u16 = 0xe103;
const CC_LENGTH: usize = 15;
const NDEF_NLEN_SIZE: usize = 2;

/// T4T ISO-DEP protocol handler with cross-command state persistence.
#[derive(Debug, Default)]
pub(crate) struct T4t {
    /// Cached NDEF file ID parsed from CC (Capability Container), e.g. 0xe104.
    file_id: Option<u16>,
    /// Maximum NDEF payload size in bytes from CC.
    max_ndef_size: usize,
    /// Read-only status indicator from CC access rights.
    is_read_only: bool,
    /// Max read length (mle)
    mle: Option<u16>,
    /// Max write length (mlc)
    mlc: Option<u16>,
}

impl T4t {
    /// Creates a new T4t instance with default empty state.
    #[allow(dead_code)]
    pub(crate) fn new() -> Self {
        Self::default()
    }

    /// Helper to encode a PDL packet, transceive it, and verify the status word.
    async fn transceive_packet<P: Packet>(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
        packet: P,
    ) -> Result<Bytes, NfcError> {
        let apdu = Bytes::from(packet.encode_to_vec().map_err(|_| NfcError::CommandFailed)?);
        let response = self.transceive(worker_tx, apdu).await?;

        if response.len() < 2 {
            return Err(NfcError::CommandFailed);
        }
        if response[response.len() - 2..] == STATUS_WORD_OK {
            Ok(response.slice(0..response.len() - 2))
        } else {
            Err(NfcError::CommandFailed)
        }
    }
}

impl Endpoint for T4t {
    async fn check_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<NdefInfo, NfcError> {
        // 1. Select NDEF Application APDU (Try V2 first, fallback to V1 on failure)
        let select_app_v2 = SelectAidApdu { aid: T4T_V2_AID.to_vec(), le: vec![0x00] };
        if match self.transceive_packet(worker_tx, select_app_v2).await {
            Ok(_) => false,
            Err(NfcError::Timeout(e)) => return Err(NfcError::Timeout(e)),
            Err(_) => true,
        } {
            let select_app_v1 = SelectAidApdu { aid: T4T_V1_AID.to_vec(), le: vec![] };
            self.transceive_packet(worker_tx, select_app_v1).await?;
        }

        // 2. Select CC (Capability Container) File APDU (CC_FILE_ID)
        let select_cc = SelectFileApdu { lc: 2, file_id: CC_FILE_ID };
        self.transceive_packet(worker_tx, select_cc).await?;

        // 3. Read Binary CC File APDU (15 bytes)
        let read_cc = ReadBinaryApdu { p1: 0, p2: 0, le: CC_LENGTH as u8 };
        let cc_payload = self.transceive_packet(worker_tx, read_cc).await?;

        if cc_payload.len() < CC_LENGTH {
            return Err(NfcError::CommandFailed);
        }

        let (cc, _) =
            CapabilityContainer::decode(&cc_payload).map_err(|_| NfcError::CommandFailed)?;

        let max_ndef_size = cc.max_file_size() as usize;
        let read_access = cc.read_access();
        let write_access = cc.write_access();
        let file_id = cc.file_id();
        let mle = cc.mle();
        let mlc = cc.mlc();

        // Enforce valid access rights and minimum buffer sizes (mlc >= 7 required for NLEN writing)
        if read_access != 0x00 || mle < CC_LENGTH as u16 || mlc < 7 {
            return Err(NfcError::CommandFailed);
        }

        let is_read_only = write_access != 0x00;
        let mode = if is_read_only { NdefMode::ReadOnly } else { NdefMode::ReadWrite };

        self.file_id = Some(file_id);
        self.max_ndef_size = max_ndef_size;
        self.is_read_only = is_read_only;
        self.mle = Some(mle);
        self.mlc = Some(mlc);

        // Account for 2-byte NLEN field when reporting max payload size
        let max_payload_size = max_ndef_size.saturating_sub(NDEF_NLEN_SIZE);
        Ok(NdefInfo { max_size: std::cmp::min(max_payload_size, 0x7FFE), mode })
    }

    async fn read_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<Bytes, NfcError> {
        let file_id = self.file_id.unwrap_or(DEFAULT_NDEF_FILE_ID);
        let mle = self.mle.unwrap_or(0xff) as usize;

        // 1. Select NDEF File APDU
        let select_file = SelectFileApdu { lc: 2, file_id };
        self.transceive_packet(worker_tx, select_file).await?;

        // 2. Read NLEN
        let read_nlen = ReadBinaryApdu { p1: 0, p2: 0, le: NDEF_NLEN_SIZE as u8 };
        let nlen_bytes = self.transceive_packet(worker_tx, read_nlen).await?;

        if nlen_bytes.len() < NDEF_NLEN_SIZE {
            return Err(NfcError::CommandFailed);
        }

        let nlen = usize::from(u16::from_be_bytes([nlen_bytes[0], nlen_bytes[1]]));
        if nlen == 0 {
            return Ok(Bytes::new());
        }

        // Prevent invalid or artificially large NLEN exceeding allocated file size
        if self.max_ndef_size > 0 && nlen + NDEF_NLEN_SIZE > self.max_ndef_size {
            return Err(NfcError::CommandFailed);
        }

        // 3. Read NDEF Payload (offset NDEF_NLEN_SIZE)
        let mut offset = NDEF_NLEN_SIZE as u16;
        let mut remain = nlen;
        let mut payload = Vec::with_capacity(nlen);
        let max_le = mle.saturating_sub(NDEF_NLEN_SIZE).min(0xff);

        while remain > 0 {
            let chunk_len = std::cmp::min(remain, max_le);
            if offset >= 0x8000 {
                return Err(NfcError::CommandFailed); // Prevent SFI conflict
            }
            let read_chunk = ReadBinaryApdu {
                p1: (offset >> 8) as u8,
                p2: (offset & 0xff) as u8,
                le: chunk_len as u8,
            };
            let chunk = self.transceive_packet(worker_tx, read_chunk).await?;

            if chunk.is_empty() {
                return Err(NfcError::CommandFailed);
            }

            payload.extend_from_slice(&chunk);
            offset += chunk.len() as u16;
            remain = remain.saturating_sub(chunk.len());
        }

        Ok(Bytes::from(payload))
    }

    async fn write_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
        data: Bytes,
    ) -> Result<(), NfcError> {
        if self.is_read_only {
            return Err(NfcError::CommandFailed);
        }

        let mlc = self.mlc.unwrap_or(0xff) as usize;
        if mlc < 7 {
            return Err(NfcError::CommandFailed);
        }

        // Ensure payload + NLEN fits within max allocated file size
        if self.max_ndef_size > 0 && data.len() + NDEF_NLEN_SIZE > self.max_ndef_size {
            return Err(NfcError::CommandFailed);
        }

        let file_id = self.file_id.unwrap_or(DEFAULT_NDEF_FILE_ID);

        // 1. Select NDEF File APDU
        let select_file = SelectFileApdu { lc: 2, file_id };
        self.transceive_packet(worker_tx, select_file).await?;

        // 2. Clear NLEN to 0x0000 (Update Binary at offset 0x0000)
        let clear_nlen = UpdateBinaryApdu { p1: 0, p2: 0, data: vec![0x00, 0x00] };
        self.transceive_packet(worker_tx, clear_nlen).await?;

        if data.is_empty() {
            return Ok(());
        }

        // 3. Write NDEF Payload (Update Binary at offset NDEF_NLEN_SIZE)
        let mut offset = NDEF_NLEN_SIZE as u16;
        let max_lc = mlc.saturating_sub(5).min(0xff);
        for chunk in data.chunks(max_lc) {
            if offset >= 0x8000 {
                return Err(NfcError::CommandFailed); // Prevent SFI conflict
            }
            let update_cmd = UpdateBinaryApdu {
                p1: (offset >> 8) as u8,
                p2: (offset & 0xff) as u8,
                data: chunk.to_vec(),
            };
            self.transceive_packet(worker_tx, update_cmd).await?;
            offset += chunk.len() as u16;
        }

        // 4. Update NLEN to actual payload length
        let nlen_bytes = (data.len() as u16).to_be_bytes();
        let update_nlen =
            UpdateBinaryApdu { p1: 0, p2: 0, data: vec![nlen_bytes[0], nlen_bytes[1]] };
        self.transceive_packet(worker_tx, update_nlen).await?;

        Ok(())
    }

    async fn transceive(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
        data: Bytes,
    ) -> Result<Bytes, NfcError> {
        let (tx, rx) = oneshot::channel();
        worker_tx
            .send(WorkerCommand::TransmitStaticRf { data, reply: tx })
            .await
            .map_err(|_| NfcError::CommandFailed)?;

        tokio::time::timeout(Duration::from_secs(2), rx)
            .await
            .map_err(NfcError::Timeout)?
            .map_err(|_| NfcError::CommandFailed)?
    }

    async fn presence_check(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<bool, NfcError> {
        Ok(self.transceive(worker_tx, Bytes::from_static(&[])).await.is_ok())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Mock worker channel responder simulating a T4T tag responding to APDUs
    fn mock_t4t_worker() -> (mpsc::Sender<WorkerCommand>, tokio::task::JoinHandle<()>) {
        let (worker_tx, mut worker_rx) = mpsc::channel::<WorkerCommand>(8);

        let handle = tokio::spawn(async move {
            while let Some(cmd) = worker_rx.recv().await {
                match cmd {
                    WorkerCommand::TransmitStaticRf { data, reply } => {
                        let resp = if data.is_empty() {
                            vec![]
                        } else if data.starts_with(&[0x00, 0xa4, 0x04]) {
                            // Select Application -> 9000
                            vec![0x90, 0x00]
                        } else if data.starts_with(&[0x00, 0xa4, 0x00, 0x0c, 0x02, 0xe1, 0x03]) {
                            // Select CC -> 9000
                            vec![0x90, 0x00]
                        } else if data.starts_with(&[0x00, 0xb0, 0x00, 0x00, 0x0f]) {
                            // Read CC -> 15 bytes header + 9000
                            vec![
                                0x00, 0x0f, 0x20, 0x00, 0x3b, 0x00, 0x34, 0x04, 0x06, 0xe1, 0x04,
                                0x04, 0x00, 0x00, 0x00, 0x90, 0x00,
                            ]
                        } else if data.starts_with(&[0x00, 0xa4, 0x00, 0x0c, 0x02, 0xe1, 0x04]) {
                            // Select NDEF File E104 -> 9000
                            vec![0x90, 0x00]
                        } else if data.starts_with(&[0x00, 0xb0, 0x00, 0x00, 0x02]) {
                            // Read NLEN -> 2 bytes (0x00, 0x04) + 9000
                            vec![0x00, 0x04, 0x90, 0x00]
                        } else if data.starts_with(&[0x00, 0xb0, 0x00, 0x02, 0x04]) {
                            // Read NDEF Payload -> 4 bytes payload + 9000
                            vec![0x03, 0x02, 0xd1, 0x01, 0x90, 0x00]
                        } else if data.starts_with(&[0x00, 0xd6]) {
                            // Update Binary -> 9000
                            vec![0x90, 0x00]
                        } else {
                            // Default APDU Echo -> 9000
                            vec![0x90, 0x00]
                        };
                        let _ = reply.send(Ok(Bytes::from(resp)));
                    }
                }
            }
        });

        (worker_tx, handle)
    }

    #[tokio::test]
    async fn test_t4t_check_read_write_flow() {
        let (worker_tx, worker_handle) = mock_t4t_worker();
        let mut t4t = T4t::new();

        // 1. Test check_ndef
        let info = t4t.check_ndef(&worker_tx).await.unwrap();
        assert_eq!(info, NdefInfo { max_size: 1022, mode: NdefMode::ReadWrite });
        assert_eq!(t4t.file_id, Some(0xe104));
        assert!(!t4t.is_read_only);

        // 2. Test read_ndef (reusing file_id state)
        let payload = t4t.read_ndef(&worker_tx).await.unwrap();
        assert_eq!(payload, Bytes::from_static(&[0x03, 0x02, 0xd1, 0x01]));

        // 3. Test write_ndef
        t4t.write_ndef(&worker_tx, Bytes::from_static(&[0xaa, 0xbb])).await.unwrap();

        // 4. Test raw transceive
        let echo = t4t
            .transceive(&worker_tx, Bytes::from_static(&[0x00, 0xa4, 0x04, 0x00]))
            .await
            .unwrap();
        assert_eq!(echo, Bytes::from_static(&[0x90, 0x00]));

        // 5. Test presence_check with empty block APDU
        assert!(t4t.presence_check(&worker_tx).await.unwrap());

        drop(worker_tx);
        worker_handle.await.unwrap();
    }
}
