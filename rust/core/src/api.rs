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

use crate::actor::NciCommand;
use crate::error::NfcError;
use tokio::runtime::Runtime;
use tokio::sync::{mpsc, oneshot};

use crate::config::Config;
use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;

const DEFAULT_ISO_DEP_MAX_TRANSCEIVE_LENGTH: u16 = 261;

/// The NFC Stack instance.
pub struct NfcStack {
    runtime: Runtime,
    command_sender: mpsc::Sender<NciCommand>,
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
        log::info!("Rust api: NfcStack::initialize waiting for boot completion");
        self.request(NciCommand::Initialize)
    }

    /// Deinitializes the NFC stack.
    pub fn deinitialize(&self) -> bool {
        log::info!("Rust api: deinitialize called");
        self.request(NciCommand::Deinitialize).is_ok()
    }

    /// Gets the active NCI protocol version reported by the NFCC.
    pub fn get_nci_version(&self) -> Result<u8, NfcError> {
        self.request(NciCommand::GetNciVersion)
    }

    /// Gets the maximum listen-mode routing table size reported by the NFCC.
    pub fn get_max_routing_table_size(&self) -> Result<u16, NfcError> {
        self.request(NciCommand::GetMaxRoutingTableSize)
    }

    /// Gets the maximum AID routing table size after reserved routing entries.
    pub fn get_aid_table_size(&self) -> Result<u16, NfcError> {
        self.request(NciCommand::GetAidTableSize)
    }

    /// Gets the ISO-DEP transceive length.
    ///
    /// This matches the current C++ default. A follow-up config CL should replace
    /// this with parsed `ISO_DEP_MAX_TRANSCEIVE` vendor config when available.
    pub fn get_iso_dep_max_transceive_length(&self) -> u16 {
        DEFAULT_ISO_DEP_MAX_TRANSCEIVE_LENGTH
    }

    /// Stores the framework screen-state policy for future discovery/routing updates.
    pub fn set_screen_state(
        &self,
        screen_state_mask: i32,
        always_poll: bool,
    ) -> Result<(), NfcError> {
        self.request(|reply| NciCommand::SetScreenState { screen_state_mask, always_poll, reply })
    }

    /// Stores the framework discovery-technology policy for future discovery setup.
    pub fn set_discovery_tech(&self, poll_tech: i32, listen_tech: i32) -> Result<(), NfcError> {
        self.request(|reply| NciCommand::SetDiscoveryTech { poll_tech, listen_tech, reply })
    }

    /// Clears the cached framework discovery-technology policy.
    pub fn reset_discovery_tech(&self) -> Result<(), NfcError> {
        self.request(NciCommand::ResetDiscoveryTech)
    }

    /// Stores whether NFC secure mode is enabled in framework policy.
    pub fn set_nfc_secure(&self, enable: bool) -> Result<bool, NfcError> {
        self.request(|reply| NciCommand::SetNfcSecure { enable, reply })
    }

    /// Enables minimal RF discovery.
    pub fn enable_discovery(
        &self,
        tech_mask: i32,
        enable_low_power_polling: bool,
        enable_reader_mode: bool,
        enable_host_routing: bool,
        restart: bool,
    ) -> Result<(), NfcError> {
        self.request(|reply| NciCommand::EnableDiscovery {
            tech_mask,
            enable_low_power_polling,
            enable_reader_mode,
            enable_host_routing,
            restart,
            reply,
        })
    }

    fn request<T>(
        &self,
        command: impl FnOnce(oneshot::Sender<Result<T, NfcError>>) -> NciCommand,
    ) -> Result<T, NfcError> {
        let (reply_tx, reply_rx) = oneshot::channel();
        self.command_sender
            .blocking_send(command(reply_tx))
            .map_err(|_| NfcError::ChannelClosed)?;

        self.runtime.block_on(reply_rx).map_err(|_| NfcError::ChannelClosed)?
    }
}

impl Drop for NfcStack {
    fn drop(&mut self) {
        log::info!("Rust api: NfcStack::drop called");
        self.deinitialize();
    }
}
