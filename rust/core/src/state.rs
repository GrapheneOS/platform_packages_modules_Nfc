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

//! NFC State definitions.

/// States for the NFC state machine.
///
/// TODO(b/502550146): Document state transitions in detail.
/// Typical transition flow:
/// * `Uninitialized` -> `OpeningHal` -> `Resetting` -> `Initializing`
///   -> `PostInitializing` -> `Idle`
/// * Any state -> `Uninitialized` (on deinitialization)
/// * Any state -> `Error` (on unrecoverable error)
#[derive(Debug, PartialEq, Clone, Copy)]
pub enum NfcState {
    /// Initial state before HAL initialization.
    Uninitialized,
    /// HAL open has been requested, waiting for OPEN_CPLT.
    OpeningHal,
    /// CORE_RESET is in progress.
    Resetting,
    /// CORE_INIT is in progress.
    Initializing,
    /// HAL post-initialize work is in progress.
    PostInitializing,
    /// Idle state, ready for commands.
    Idle,
    /// HAL close has been requested.
    Closing,
    /// Error state.
    Error,
}

/// Minimal RF discovery state tracked by the Rust actor.
#[derive(Debug, Default, PartialEq, Clone, Copy)]
pub enum RfState {
    /// RF discovery is not running.
    #[default]
    Idle,
    /// RF discovery is running and waiting for discovered targets.
    Discovery,
    /// A remote RF interface has activated.
    PollActive,
}
