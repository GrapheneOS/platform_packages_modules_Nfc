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

use crate::manager::with_config;
use jni::Env;
use jni::objects::JByteArray;
use jni::sys::jint;

const NAME_DEFAULT_NDEF_NFCEE_ROUTE: &str = "DEFAULT_NDEF_NFCEE_ROUTE";
const NAME_DEFAULT_T4TNFCEE_AID_POWER_STATE: &str = "DEFAULT_T4TNFCEE_AID_POWER_STATE";
const NAME_T4T_NFCEE_ENABLE: &str = "T4T_NFCEE_ENABLE";

jni::bind_java_type! {
    pub T4tNfceeManager => com.android.nfc.dhimpl.NativeT4tNfceeManager,

    native_methods_export = false,
    native_methods_error_policy = jni::errors::LogErrorAndDefault,

    native_methods {
        fn do_write_data(byte[], byte[]) -> jint,
        fn do_read_data(byte[]) -> byte[],
        fn do_clear_ndef_data() -> bool,
        fn is_ndef_operation_ongoing() -> bool,
        fn is_ndef_nfcee_emulation_supported() -> bool,
        fn get_ndef_nfcee_route_id() -> jint,
        fn get_t4t_nfcee_power_state {
            sig = () -> jint,
            name = "getT4TNfceePowerState",
        },
        fn is_ndef_nfceefeature_enabled() -> bool,
        fn get_t4t_nfcee_aid() -> byte[],
    }
}

impl T4tNfceeManagerNativeInterface for T4tNfceeManagerAPI {
    type Error = jni::errors::Error;

    fn do_write_data<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
        _file_id: JByteArray<'local>,
        _data: JByteArray<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_write_data is unimplemented");
        Ok(0)
    }
    fn do_read_data<'local>(
        env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
        _file_id: JByteArray<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_read_data is unimplemented");
        env.new_byte_array(0)
    }
    fn do_clear_ndef_data<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_clear_ndef_data is unimplemented");
        Ok(true)
    }
    fn is_ndef_operation_ongoing<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub is_ndef_operation_ongoing is unimplemented");
        Ok(false)
    }
    fn is_ndef_nfcee_emulation_supported<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub is_ndef_nfcee_emulation_supported is unimplemented");
        Ok(false)
    }
    fn get_ndef_nfcee_route_id<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_NDEF_NFCEE_ROUTE)).flatten().unwrap_or(0x10)
            as jint)
    }
    fn get_t4t_nfcee_power_state<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_T4TNFCEE_AID_POWER_STATE))
            .flatten()
            .unwrap_or(0x01) as jint)
    }
    fn is_ndef_nfceefeature_enabled<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        Ok(with_config(|c| c.is_set(NAME_T4T_NFCEE_ENABLE)).unwrap_or(false))
    }
    fn get_t4t_nfcee_aid<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub get_t4t_nfcee_aid returning null");
        Ok(JByteArray::null())
    }
}
