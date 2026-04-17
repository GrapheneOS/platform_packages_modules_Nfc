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

//! NFC Actor implementation.

use crate::error::NfcError;
use crate::message::NfcEventMsg;
use crate::packets::nci;
use crate::state::NfcState;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfc::INfcAsync, INfcClientCallback::INfcClientCallback, NfcCloseType::NfcCloseType,
    NfcEvent::NfcEvent, NfcStatus::NfcStatus,
};
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;
use pdl_runtime::Packet;
use tokio::sync::{mpsc, oneshot};

/// Commands that can be sent to the NFC Actor.
pub enum NciCommand {
    /// Initialize the NFC NCI stack and HAL.
    Initialize(oneshot::Sender<Result<(), NfcError>>),
    /// Deinitialize the NFC NCI stack and HAL.
    Deinitialize(oneshot::Sender<Result<(), NfcError>>),
}

/// The core async actor responsible for handling NCI state and commands.
pub struct NfcActor {
    fw_rx: mpsc::Receiver<NciCommand>,
    #[allow(dead_code)] // Will be used when full actor loop is implemented
    hal: Strong<dyn INfcAsync<Tokio>>,
    hw_rx: mpsc::Receiver<NfcEventMsg>,
    #[allow(dead_code)] // Will be used when full actor loop is implemented
    callback: Strong<dyn INfcClientCallback>,
    state: NfcState,
}

impl NfcActor {
    /// Creates a new NfcActor.
    pub fn new(hal: Strong<dyn INfcAsync<Tokio>>, fw_rx: mpsc::Receiver<NciCommand>) -> Self {
        let (hw_tx, hw_rx) = mpsc::channel(32);
        let callback = crate::hal::callback::create_callback(hw_tx);
        Self { fw_rx, hal, hw_rx, callback, state: NfcState::Uninitialized }
    }

    /// Runs the actor loop.
    pub async fn run(mut self) {
        log::info!("Starting event loop");
        loop {
            tokio::select! {
                // Handle commands from JNI
                Some(cmd) = self.fw_rx.recv() => {
                    match cmd {
                        NciCommand::Initialize(reply) => self.handle_initialize(reply).await,
                        NciCommand::Deinitialize(reply) => self.handle_deinitialize(reply).await,
                    }
                }
                // Handle async events/data from HAL
                Some(msg) = self.hw_rx.recv() => {
                    self.handle_hal_message(msg).await;
                }
                else => break,
            }
        }
        log::info!("Event loop stopped");
    }

    async fn handle_hal_message(&mut self, msg: NfcEventMsg) {
        log::debug!("Received async HAL message: {:?}", msg);
        // TODO: Implement handling of async notifications and data
    }

    async fn handle_initialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        let result = self.do_initialize().await;
        if let Err(e) = &result {
            log::error!("Initialization failed: {:?}", e);
            self.state = NfcState::Uninitialized;
        }
        let _ = reply.send(result);
    }

    async fn do_initialize(&mut self) -> Result<(), NfcError> {
        if self.state != NfcState::Uninitialized {
            return Err(NfcError::AlreadyInitialized);
        }

        log::info!("Calling async HAL open()...");
        self.hal.open(&self.callback).await.map_err(|_| NfcError::InitFailed)?;

        log::info!("Waiting for OPEN_CPLT...");
        let msg = Self::call_with_timeout(self.read_next_hw_msg(), 5000).await?;
        match msg {
            NfcEventMsg::Event(NfcEvent::OPEN_CPLT, status) => {
                if status != NfcStatus::OK {
                    return Err(NfcError::InitFailed);
                }
                log::info!("Received OPEN_CPLT with status {:?}", status);
            }
            _ => {
                return Err(NfcError::InitFailed);
            }
        }

        // Send CORE_RESET
        let reset_cmd = nci::CoreResetCommand { len: 1, reset_type: nci::ResetType::ResetConfig };
        let core_packet: nci::CorePacket = reset_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_RESET_CMD...");
        self.hal.write(&bytes).await.map_err(|_| NfcError::InitFailed)?;

        // Wait for CORE_RESET_RSP
        let data = self.read_nci_data_with_timeout(2000).await?;
        self.verify_core_reset_response(&data)?;

        // Wait for CORE_RESET_NTF
        let data = self.read_nci_data_with_timeout(2000).await?;
        self.verify_core_reset_notification(&data)?;

        // Send CORE_INIT
        let init_cmd = nci::CoreInitCommand { len: 2, feature_enable: nci::FeatureEnable {} };
        let core_packet: nci::CorePacket = init_cmd.try_into()?;
        let bytes = core_packet.encode_to_bytes()?;

        log::debug!("Sending CORE_INIT_CMD...");
        self.hal.write(&bytes).await.map_err(|_| NfcError::InitFailed)?;

        // Wait for CORE_INIT_RSP
        let data = self.read_nci_data_with_timeout(2000).await?;
        self.verify_core_init_response(&data)?;

        self.state = NfcState::Idle;
        log::info!("NfcActor Boot sequence COMPLETE!");
        Ok(())
    }

    async fn read_nci_data_with_timeout(
        &mut self,
        timeout_ms: u64,
    ) -> Result<bytes::Bytes, NfcError> {
        let msg = Self::call_with_timeout(self.read_next_hw_msg(), timeout_ms).await?;
        match msg {
            NfcEventMsg::Data(data) => Ok(data),
            // Expected data message, but got something else. This is a protocol violation.
            _ => Err(NfcError::ProtocolError),
        }
    }

    fn decode_core_packet(data: &[u8]) -> Result<nci::CorePacket, NfcError> {
        let (packet, _) = nci::ControlPacket::decode(data)?;
        let child: Result<nci::ControlPacketChild, _> = packet.specialize();
        match child {
            Ok(nci::ControlPacketChild::CorePacket(core_packet)) => Ok(core_packet),
            // Failed to specialize packet into CorePacket. This is a protocol violation.
            _ => Err(NfcError::ProtocolError),
        }
    }

    fn verify_core_reset_response(&self, data: &[u8]) -> Result<(), NfcError> {
        let core_packet = Self::decode_core_packet(data)?;
        let _: nci::CoreResetResponse = core_packet.try_into()?;
        log::debug!("Received CORE_RESET_RSP");
        Ok(())
    }

    fn verify_core_reset_notification(&self, data: &[u8]) -> Result<(), NfcError> {
        let core_packet = Self::decode_core_packet(data)?;
        let _: nci::CoreResetNotification = core_packet.try_into()?;
        log::debug!("Received CORE_RESET_NTF");
        Ok(())
    }

    fn verify_core_init_response(&self, data: &[u8]) -> Result<(), NfcError> {
        let core_packet = Self::decode_core_packet(data)?;
        let _: nci::CoreInitResponse = core_packet.try_into()?;
        log::debug!("Received CORE_INIT_RSP");
        Ok(())
    }

    async fn handle_deinitialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        if self.state == NfcState::Uninitialized {
            let _ = reply.send(Err(NfcError::DeinitFailed));
            return;
        }

        log::info!("Calling async HAL close()...");
        if let Err(e) = self.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close failed: {:?}", e);
            self.state = NfcState::Uninitialized;
            let _ = reply.send(Err(NfcError::DeinitFailed));
            return;
        }

        log::info!("Waiting for CLOSE_CPLT...");
        loop {
            match Self::call_with_timeout(self.read_next_hw_msg(), 2000).await {
                Ok(NfcEventMsg::Event(NfcEvent::CLOSE_CPLT, status)) => {
                    log::info!("Received CLOSE_CPLT with status {:?}", status);
                    self.state = NfcState::Uninitialized;
                    let _ = reply.send(Ok(()));
                    break;
                }
                Ok(NfcEventMsg::Data(_)) => {
                    log::debug!("Ignoring data while waiting for CLOSE_CPLT");
                }
                Ok(msg) => {
                    log::warn!("Unexpected message while waiting for CLOSE_CPLT: {:?}", msg);
                    self.state = NfcState::Uninitialized;
                    let _ = reply.send(Err(NfcError::DeinitFailed));
                    break;
                }
                Err(e) => {
                    log::error!("Failed to receive CLOSE_CPLT: {:?}", e);
                    self.state = NfcState::Uninitialized;
                    let _ = reply.send(Err(e));
                    break;
                }
            }
        }
    }

    #[allow(dead_code)] // Will be used when full actor loop is implemented
    async fn read_next_hw_msg(&mut self) -> Result<NfcEventMsg, NfcError> {
        self.hw_rx.recv().await.ok_or(NfcError::ChannelClosed)
    }

    /// Helper to call a future with a timeout.
    #[allow(dead_code)] // Will be used when full actor loop is implemented
    async fn call_with_timeout<T>(
        future: impl std::future::Future<Output = Result<T, NfcError>>,
        duration_ms: u64,
    ) -> Result<T, NfcError> {
        match tokio::time::timeout(std::time::Duration::from_millis(duration_ms), future).await {
            Ok(result) => result,
            Err(_) => Err(NfcError::Timeout),
        }
    }
}
