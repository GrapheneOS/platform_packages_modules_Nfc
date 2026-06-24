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

use crate::packets::nci;
use android_hardware_nfc::aidl::android::hardware::nfc::NfcStatus::NfcStatus;
use thiserror::Error;

/// Error types for the NCI stack.
#[derive(Debug, Error)]
#[non_exhaustive]
pub enum NfcError {
    /// Operation timed out.
    #[error("Operation timed out: {0}")]
    Timeout(#[from] tokio::time::error::Elapsed),
    /// Service not found.
    #[error("Service not found: {0}")]
    ServiceNotFound(String),
    /// Stack already initialized.
    #[error("Stack already initialized")]
    AlreadyInitialized,
    /// Stack is not initialized.
    #[error("Stack is not initialized")]
    NotInitialized,
    /// Initialization failed
    #[error("Initialization failed")]
    InitFailed,
    /// Deinitialization failed
    #[error("Deinitialization failed")]
    DeinitFailed,
    /// NCI command failed.
    #[error("NCI command failed")]
    CommandFailed,
    /// Unsupported operation in the current staged Rust implementation.
    #[error("Unsupported operation: {0}")]
    Unsupported(&'static str),
    /// No active static RF connection is available for DATA exchange.
    #[error("No active RF connection")]
    NoActiveRfConnection,
    /// Not enough credits are available to send the requested DATA payload.
    #[error("Insufficient NCI DATA credits: required={required}, available={available}")]
    InsufficientCredits {
        /// Number of DATA packet credits required.
        required: usize,
        /// Number of DATA packet credits currently available.
        available: u8,
    },
    /// Runtime creation failed
    #[error("Runtime error: {0}")]
    RuntimeError(#[from] std::io::Error),
    /// Stack has hit an internal issue and cannot complete the request
    #[error("Internal error")]
    Internal,
    /// The stack has crashed
    #[error("Stack died")]
    StackGone,
    /// NDEF read failed.
    #[error("NDEF read failed: {0}")]
    NdefReadError(String),
}

#[derive(Debug, Error)]
pub(crate) enum StackError {
    /// The HAL will not follow init/deinit/reset
    #[error("HAL state desynced")]
    HalDesync,
    /// Channel closed.
    #[error("Channel closed")]
    ChannelClosed,
    /// Error from the HAL.
    #[error("HAL error: {0:?}")]
    Hal(NfcStatus),
    /// Operation timed out.
    #[error("Operation timed out: {0}")]
    Timeout(#[from] tokio::time::error::Elapsed),
    /// CORE_GENERIC_ERROR_NTF reported by the NFCC.
    #[error("NCI core error: {0:?}")]
    NciCoreError(nci::Status),
    /// CORE_INTERFACE_ERROR_NTF reported by the NFCC.
    #[error("NCI interface error on conn_id=0x{conn_id:02x}: {status:?}")]
    NciInterfaceError {
        /// NCI status from CORE_INTERFACE_ERROR_NTF.
        status: nci::Status,
        /// NCI connection ID associated with the interface error.
        conn_id: u8,
    },
    /// Protocol error (e.g. unexpected message type).
    #[error("Protocol error")]
    ProtocolError,
    /// PDL Encode error
    #[error("PDL encode error: {0}")]
    Encode(#[from] pdl_runtime::EncodeError),
    /// PDL Decode error
    #[error("PDL decode error: {0}")]
    Decode(#[from] pdl_runtime::DecodeError),
    /// HAL did not accept the whole write() request
    #[error("Partial HAL write")]
    PartialWrite,
    /// HAL delivered error response
    #[error("HAL error response: {0:?}")]
    HalError(#[from] binder::Status),
    /// Error received in NCI response message
    #[error("Error received in NCI response message: {0:?}")]
    NciResponseError(nci::Status),
    /// Unsupported operation in the current staged Rust implementation.
    #[error("Unsupported operation: {0}")]
    Unsupported(&'static str),
    /// No active static RF connection is available for DATA exchange.
    #[error("No active RF connection")]
    NoActiveRfConnection,
    /// Not enough credits are available to send the requested DATA payload.
    #[error("Insufficient NCI DATA credits: required={required}, available={available}")]
    InsufficientCredits {
        /// Number of DATA packet credits required.
        required: usize,
        /// Number of DATA packet credits currently available.
        available: u8,
    },
}
