#![allow(dead_code)]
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

//! Type 4 Tag (T4T) NDEF Reader State Machine.

use crate::actor::Actor;
use crate::packets::t4t::{CapabilityContainer, ReadBinaryApdu, SelectAidApdu, SelectFileApdu};
use pdl_runtime::Packet;

#[derive(Debug)]
pub(crate) enum NdefError {
    NoActiveConnection,
    Timeout,
    InvalidResponse,
    InvalidData(String),
    ApduFailed(u8, u8),
    TransmissionError,
}

#[derive(Debug)]
pub enum NdefMode {
    ReadOnly = 1,
    ReadWrite = 2,
    Unknown = 3,
}

#[derive(Debug)]
pub struct NdefInfo {
    pub max_size: u32,
    pub mode: NdefMode,
}

const NDEF_TAG_APP_AID_V1: &[u8] = &[0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x00];
const NDEF_TAG_APP_AID_V2: &[u8] = &[0xD2, 0x76, 0x00, 0x00, 0x85, 0x01, 0x01];
const T4T_CC_FILE_ID: u16 = 0xE103;

pub(crate) async fn check_t4t_ndef(actor: &mut Actor) -> Result<NdefInfo, NdefError> {
    log::debug!("Executing T4T NDEF check state machine");

    // 1. Select AID (NDEF Tag Application)
    let select_aid_v2 = SelectAidApdu { aid: NDEF_TAG_APP_AID_V2.to_vec(), le: vec![0x00] };

    if let Err(e) = actor.send_apdu(select_aid_v2).await {
        log::debug!("V2 AID failed ({:?}), trying V1 AID", e);
        let select_aid_v1 = SelectAidApdu { aid: NDEF_TAG_APP_AID_V1.to_vec(), le: vec![] };
        actor.send_apdu(select_aid_v1).await?;
    }

    // 2. Select CC File (0xE103)
    let select_cc = SelectFileApdu { lc: 2, file_id: T4T_CC_FILE_ID };
    actor.send_apdu(select_cc).await?;

    // 3. Read CC File Header (15 bytes)
    let read_cc = ReadBinaryApdu { p1: 0, p2: 0, le: 15 };
    let cc_data = actor.send_apdu(read_cc).await?;

    let (cc, _) = CapabilityContainer::decode(&cc_data)
        .map_err(|_| NdefError::InvalidData("Invalid CC file".into()))?;
    let mle = cc.mle() as usize;
    let file_id = cc.file_id();
    let max_file_size = cc.max_file_size() as u32;
    log::debug!(
        "Parsed CC file: MLe={}, NDEF File ID=0x{:04X}, Max Size={}",
        mle,
        file_id,
        max_file_size
    );

    if let Some(active) = actor.active.as_mut() {
        active.connections.set_t4t_info(file_id, mle);
    }

    // Return max NDEF size and card state (NDEF_MODE_READ_ONLY = 1)
    Ok(NdefInfo { max_size: max_file_size, mode: NdefMode::ReadOnly })
}

pub(crate) async fn read_t4t_ndef(actor: &mut Actor) -> Result<bytes::Bytes, NdefError> {
    log::debug!("Executing T4T NDEF read state machine");

    let (file_id, mle) = {
        let active = actor.active.as_ref().ok_or(NdefError::NoActiveConnection)?;
        let file_id = active
            .connections
            .t4t_file_id()
            .ok_or_else(|| NdefError::InvalidData("NDEF file ID not cached".into()))?;
        let mle = active
            .connections
            .t4t_mle()
            .ok_or_else(|| NdefError::InvalidData("NDEF MLe not cached".into()))?;
        (file_id, mle)
    };

    // 4. Select NDEF File
    let select_ndef = SelectFileApdu { lc: 2, file_id };
    actor.send_apdu(select_ndef).await?;

    // 5. Read NLEN (first 2 bytes)
    let read_nlen = ReadBinaryApdu { p1: 0, p2: 0, le: 2 };
    let nlen_data = actor.send_apdu(read_nlen).await?;
    if nlen_data.len() < 2 {
        return Err(NdefError::InvalidResponse);
    }
    let nlen = ((nlen_data[0] as usize) << 8) | (nlen_data[1] as usize);
    log::debug!("NLEN determined: {} bytes", nlen);

    // 6. Read NDEF Payload Chunks
    let mut ndef_buf = Vec::with_capacity(nlen);
    let mut offset = 2; // Start reading after NLEN bytes
    let mut remaining = nlen;

    while remaining > 0 {
        let chunk_size = std::cmp::min(remaining, mle);
        let read_chunk = ReadBinaryApdu {
            p1: (offset >> 8) as u8,
            p2: (offset & 0xFF) as u8,
            le: chunk_size as u8,
        };
        let chunk_data = actor.send_apdu(read_chunk).await?;
        ndef_buf.extend_from_slice(&chunk_data);
        offset += chunk_size;
        remaining -= chunk_size;
    }

    log::debug!("T4T NDEF read complete, reassembled {} bytes", ndef_buf.len());
    Ok(bytes::Bytes::from(ndef_buf))
}
