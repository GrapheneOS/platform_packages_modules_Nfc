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

//! Mandatory components of NFC stack, corresponding to the uninitialized state
use crate::error::StackError;
use crate::framework;
use crate::message::NfcEventMsg;
use crate::packets::nci;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfc::INfcAsync, INfcClientCallback::INfcClientCallback,
};
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;
use tokio::sync::mpsc;

use super::Command;
use super::WorkerCommand;

pub(crate) struct Base {
    pub(crate) fw_rx: mpsc::Receiver<Command>,
    pub(crate) hal: Strong<dyn INfcAsync<Tokio>>,
    pub(crate) hw_rx: mpsc::Receiver<NfcEventMsg>,
    pub(crate) event_tx: mpsc::UnboundedSender<framework::Event>,
    pub(crate) callback: Strong<dyn INfcClientCallback>,
    pub(crate) config: crate::config::Config,
    pub(crate) worker_tx: mpsc::Sender<WorkerCommand>,
    pub(crate) worker_rx: mpsc::Receiver<WorkerCommand>,
}

impl Base {
    pub(crate) fn send_fw_event(&self, event: framework::Event) {
        if let Err(e) = self.event_tx.send(event) {
            log::warn!("Failed to send framework event from base: {:?}", e);
        }
    }
    pub(crate) fn handle_async_control_packet(
        &mut self,
        packet: nci::ControlPacket,
    ) -> Result<(), StackError> {
        use nci::ControlPacketChild::*;
        use nci::CorePacketChild::*;

        if let CorePacket(core_packet) = packet.specialize()? {
            match core_packet.specialize()? {
                CoreResetNotification(_) => {
                    log::error!("Received unexpected CORE_RESET_NTF");
                    return Err(StackError::ProtocolError);
                }
                CoreGenericErrorNotification(ntf) => {
                    log::error!("Received {ntf:?}");
                    return Err(StackError::NciCoreError(ntf.status()));
                }
                CoreInterfaceErrorNotification(ntf) => {
                    log::error!("Received {ntf:?}");
                    return Err(StackError::NciInterfaceError {
                        status: ntf.status(),
                        conn_id: ntf.conn_id(),
                    });
                }
                _ => (),
            }
        }
        log::debug!("Ignoring unhandled NCI control packet: {:?}", packet);
        Ok(())
    }
}
