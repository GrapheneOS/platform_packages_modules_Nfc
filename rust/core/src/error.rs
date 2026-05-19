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

//! NFC Error definitions.

use android_hardware_nfc::aidl::android::hardware::nfc::NfcStatus::NfcStatus;
use thiserror::Error;

/// Error types for the NCI stack.
#[derive(Debug, Error)]
pub enum NfcError {
    /// Error from the HAL.
    #[error("HAL error: {0:?}")]
    Hal(NfcStatus),
    /// Operation timed out.
    #[error("Operation timed out: {0}")]
    Timeout(#[from] tokio::time::error::Elapsed),
    /// Channel closed.
    #[error("Channel closed")]
    ChannelClosed,
    /// Service not found.
    #[error("Service not found: {0}")]
    ServiceNotFound(String),
    /// Stack already initialized.
    #[error("Stack already initialized")]
    AlreadyInitialized,
    /// Stack is not initialized
    #[error("Stack is not initialized")]
    NotInitialized,
    /// Protocol error (e.g. unexpected message type).
    #[error("Protocol error")]
    ProtocolError,
    /// Initialization failed
    #[error("Initialization failed")]
    InitFailed,
    /// Deinitialization failed
    #[error("Deinitialization failed")]
    DeinitFailed,
    /// NCI command failed.
    #[error("NCI command failed")]
    CommandFailed,
    /// PDL Encode error
    #[error("PDL encode error: {0}")]
    Encode(#[from] pdl_runtime::EncodeError),
    /// PDL Decode error
    #[error("PDL decode error: {0}")]
    Decode(#[from] pdl_runtime::DecodeError),
    /// Runtime creation failed
    #[error("Runtime error: {0}")]
    RuntimeError(#[from] std::io::Error),
}
