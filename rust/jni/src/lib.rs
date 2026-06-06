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

//! This provides a compatibility layer between the Rust NFC stack and the existing JNI interface
//! used by the C/C++ stack.

#![allow(clippy::too_many_arguments)]
#![deny(deprecated)]

#[cfg(not(test))]
use android_logger::Config;
use jni::JNIVersion;
use jni::sys::jint;
#[cfg(not(test))]
use log::LevelFilter;
use log::error;
use thiserror::Error;

mod manager;
mod routing_option_manager;
mod t4t_nfcee_manager;
mod tag;

#[derive(Error, Debug)]
enum Error {
    #[error("JNI version too old, we only support 1.6+: {0:?}")]
    JniTooOld(JNIVersion),
    #[error(transparent)]
    Jni(#[from] jni::errors::Error),
}

const JNI_VERSION: JNIVersion = JNIVersion::V1_6;

#[allow(non_snake_case)]
#[unsafe(no_mangle)]
/// Loads and binds JNI methods
///
/// # Safety
/// The first parameter must be a pointer to a JNI Interface which supports at least version 1.4
/// which will remain valid indefinitely.
pub unsafe extern "system" fn JNI_OnLoad(
    raw_vm: *mut jni::sys::JavaVM,
    _unused: *const (),
) -> jint {
    #[cfg(not(test))]
    android_logger::init_once(
        Config::default().with_max_level(LevelFilter::Trace).with_tag("nfc-rust"),
    );
    // SAFETY: Our safety precondition guarantees this a non-null JVM pointer that supports at
    // least version 1.4
    let vm = unsafe { jni::JavaVM::from_raw(raw_vm) };

    if let Err(e) = vm.attach_current_thread(|env| {
        let version = env.version()?;
        if version < JNI_VERSION {
            return Err(Error::JniTooOld(version));
        }
        // Register all native methods for use by Java
        tag::TagAPI::get(env, &Default::default())?;
        t4t_nfcee_manager::T4tNfceeManagerAPI::get(env, &Default::default())?;
        manager::ManagerAPI::get(env, &Default::default())?;
        routing_option_manager::RoutingOptionManagerAPI::get(env, &Default::default())?;
        Ok(())
    }) {
        error!("{e}");
        jni::sys::JNI_ERR
    } else {
        JNI_VERSION.into()
    }
}
