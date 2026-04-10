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

use jni::objects::JByteArray;
use jni::sys::jint;
use jni::Env;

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
        unimplemented!()
    }
    fn do_read_data<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
        _file_id: JByteArray<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        unimplemented!()
    }
    fn do_clear_ndef_data<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn is_ndef_operation_ongoing<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn is_ndef_nfcee_emulation_supported<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn get_ndef_nfcee_route_id<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn get_t4t_nfcee_power_state<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn is_ndef_nfceefeature_enabled<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn get_t4t_nfcee_aid<'local>(
        _env: &mut Env<'local>,
        _this: T4tNfceeManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        unimplemented!()
    }
}
