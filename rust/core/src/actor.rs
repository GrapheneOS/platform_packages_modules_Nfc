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
use crate::state::NfcState;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    INfc::INfcAsync, INfcClientCallback::INfcClientCallback,
};
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;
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
        log::info!("NfcActor: Starting event loop");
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
        log::info!("NfcActor: Event loop stopped");
    }

    async fn handle_hal_message(&mut self, msg: NfcEventMsg) {
        log::debug!("NfcActor: Received async HAL message: {:?}", msg);
        // TODO: Implement handling of async notifications and data
    }

    async fn handle_initialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        log::info!("NfcActor: Stub Initialize called");
        if self.state != NfcState::Uninitialized {
            log::warn!("NfcActor: Initialize called in state {:?}", self.state);
            let _ = reply.send(Err(NfcError::AlreadyInitialized));
            return;
        }
        self.state = NfcState::Idle; // Fake success for skeleton
        let _ = reply.send(Ok(()));
    }
    async fn handle_deinitialize(&mut self, reply: oneshot::Sender<Result<(), NfcError>>) {
        log::info!("NfcActor: Stub Deinitialize called");
        self.state = NfcState::Uninitialized;
        let _ = reply.send(Ok(()));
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
