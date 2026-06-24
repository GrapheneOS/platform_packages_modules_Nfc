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

//! This library provides the core functionality for the Rust-based NFC NCI stack.
//! It handles packet parsing, state management, and interaction with the HAL.

pub mod actor;
pub mod api;
pub mod config;
pub mod error;
pub mod framework;
pub mod message;
/// NDEF Protocol handling.
pub(crate) mod ndef;
pub mod packets;

pub(crate) mod capabilities;
pub(crate) mod connection;
pub(crate) mod discovery;
pub(crate) mod hal;
pub(crate) mod policy;
pub(crate) mod routing;

#[cfg(test)]
pub mod test_utils;
