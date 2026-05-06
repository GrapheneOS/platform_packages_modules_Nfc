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

//! NFC Core API.

use crate::error::NfcError;
use tokio::runtime::Runtime;
use tokio::sync::{mpsc, oneshot};

use crate::config::Config;
use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;

/// The NFC Stack instance.
pub struct NfcStack {
    /// The Tokio runtime used for the NFC stack.
    pub runtime: Runtime,
    /// The sender channel for NCI commands.
    pub command_sender: mpsc::Sender<crate::actor::NciCommand>,
    /// The configuration for the NFC stack.
    config: Config,
}

impl NfcStack {
    /// Creates a new NfcStack instance, optionally using a provided HAL.
    pub fn new(hal: Option<Strong<dyn INfcAsync<Tokio>>>) -> Result<Self, NfcError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .enable_all()
            .build()
            .map_err(NfcError::RuntimeError)?;

        let (tx, rx) = mpsc::channel(32);

        let nfc_hal = match hal {
            Some(hal) => hal,
            None => rt.block_on(crate::hal::connect_nfc_hal())?,
        };

        let config = rt.block_on(async { Config::load(&*nfc_hal).await });

        let actor = crate::actor::NfcActor::new(nfc_hal, rx);
        rt.spawn(actor.run());

        Ok(NfcStack { runtime: rt, command_sender: tx, config })
    }

    /// Provides read-only config access
    pub fn config(&self) -> &Config {
        &self.config
    }

    /// Initializes the NFC stack.
    pub fn initialize(&self) -> Result<(), NfcError> {
        let (init_reply_tx, init_reply_rx) = oneshot::channel();
        if self
            .command_sender
            .blocking_send(crate::actor::NciCommand::Initialize(init_reply_tx))
            .is_err()
        {
            log::error!("Rust api: Failed to send Initialize command to actor");
            return Err(NfcError::InitFailed);
        }

        log::info!("Rust api: NfcStack::initialize waiting for boot completion");
        let success = self.runtime.block_on(async { matches!(init_reply_rx.await, Ok(Ok(()))) });

        if success {
            Ok(())
        } else {
            Err(NfcError::InitFailed)
        }
    }

    /// Deinitializes the NFC stack.
    pub fn deinitialize(&self) -> bool {
        log::info!("Rust api: deinitialize called");
        let (deinit_reply_tx, deinit_reply_rx) = oneshot::channel();
        if self
            .command_sender
            .blocking_send(crate::actor::NciCommand::Deinitialize(deinit_reply_tx))
            .is_err()
        {
            log::error!("Rust api: Failed to send Deinitialize command to actor");
            return false;
        }

        let _ = self.runtime.block_on(deinit_reply_rx);
        true
    }
}

impl Drop for NfcStack {
    fn drop(&mut self) {
        log::info!("Rust api: NfcStack::drop called");
        self.deinitialize();
    }
}
