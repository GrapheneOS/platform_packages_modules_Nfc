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

//! JNI-compatible callbacks for the NFC HAL.

use crate::message::NfcEventMsg;
use crate::packets::nci;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfcClientCallback::{BnNfcClientCallback, INfcClientCallback},
    NfcEvent::NfcEvent,
    NfcStatus::NfcStatus,
};
use android_hardware_nfc::binder::{BinderFeatures, Interface, Result as BinderResult, Strong};
use pdl_runtime::Packet;
use tokio::sync::mpsc;

/// Implementation of the INfcClientCallback interface.
pub struct NfcCallbackImpl {
    tx: mpsc::Sender<NfcEventMsg>,
}

impl Interface for NfcCallbackImpl {}

fn decode_nfc_data(data: &[u8]) -> Result<NfcEventMsg, pdl_runtime::DecodeError> {
    let (header, _) = nci::PacketHeader::decode(data)?;
    if header.mt == nci::MessageType::Data {
        let (packet, _) = nci::DataPacket::decode(data)?;
        Ok(NfcEventMsg::DataPacket(packet))
    } else {
        let (packet, _) = nci::ControlPacket::decode(data)?;
        Ok(NfcEventMsg::ControlPacket(packet))
    }
}

impl INfcClientCallback for NfcCallbackImpl {
    fn sendData(&self, data: &[u8]) -> BinderResult<()> {
        match decode_nfc_data(data) {
            Ok(msg) => {
                self.tx.try_send(msg).map_err(|e| {
                    log::error!("NfcCallback: Failed to send data (queue full?): {:?}", e);
                    android_hardware_nfc::binder::Status::new_exception(
                        android_hardware_nfc::binder::ExceptionCode::ILLEGAL_STATE,
                        Some(c"Queue full"),
                    )
                })?;
            }
            Err(e) => {
                log::error!("Failed to decode data from HAL: {:?}", e);
            }
        }
        Ok(())
    }

    fn sendEvent(&self, event: NfcEvent, status: NfcStatus) -> BinderResult<()> {
        self.tx.try_send(NfcEventMsg::Event(event, status)).map_err(|e| {
            log::error!("NfcCallback: Failed to send event (queue full?): {:?}", e);
            android_hardware_nfc::binder::Status::new_exception(
                android_hardware_nfc::binder::ExceptionCode::ILLEGAL_STATE,
                Some(c"Queue full"),
            )
        })?;
        Ok(())
    }
}

/// Creates a new Strong pointer to the INfcClientCallback interface.
pub fn create_callback(tx: mpsc::Sender<NfcEventMsg>) -> Strong<dyn INfcClientCallback> {
    BnNfcClientCallback::new_binder(NfcCallbackImpl { tx }, BinderFeatures::default())
}
