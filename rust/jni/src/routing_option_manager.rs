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

const NAME_DEFAULT_ROUTE: &str = "DEFAULT_ROUTE";
const NAME_DEFAULT_ISODEP_ROUTE: &str = "DEFAULT_ISODEP_ROUTE";
const NAME_DEFAULT_OFFHOST_ROUTE: &str = "DEFAULT_OFFHOST_ROUTE";
const NAME_DEFAULT_NFCF_ROUTE: &str = "DEFAULT_NFCF_ROUTE";
const NAME_DEFAULT_SYS_CODE_ROUTE: &str = "DEFAULT_SYS_CODE_ROUTE";
const NAME_OFFHOST_ROUTE_UICC: &str = "OFFHOST_ROUTE_UICC";
const NAME_OFFHOST_ROUTE_ESE: &str = "OFFHOST_ROUTE_ESE";
const NAME_AID_MATCHING_MODE: &str = "AID_MATCHING_MODE";
const NAME_EUICC_MEP_MODE: &str = "EUICC_MEP_MODE";

jni::bind_java_type! {
    pub RoutingOptionManager => com.android.nfc.cardemulation.RoutingOptionManager,

    native_methods_export = false,
    native_methods_error_policy = jni::errors::LogErrorAndDefault,

    native_methods {
        fn do_get_default_route_destination() -> jint,
        fn do_get_default_iso_dep_route_destination() -> jint,
        fn do_get_default_off_host_route_destination() -> jint,
        fn do_get_default_felica_route_destination() -> jint,
        fn do_get_default_sc_route_destination() -> jint,
        fn do_get_off_host_uicc_destination() -> byte[],
        fn do_get_off_host_ese_destination() -> byte[],
        fn do_get_aid_matching_mode() -> jint,
        fn do_get_euicc_mep_mode() -> jint,
    }
}

impl RoutingOptionManagerNativeInterface for RoutingOptionManagerAPI {
    type Error = jni::errors::Error;

    fn do_get_default_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_ROUTE, 0x00)).unwrap_or(0x00) as jint)
    }

    fn do_get_default_iso_dep_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_ISODEP_ROUTE, 0x00)).unwrap_or(0x00) as jint)
    }

    fn do_get_default_off_host_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_OFFHOST_ROUTE, 0x00)).unwrap_or(0x00) as jint)
    }

    fn do_get_default_felica_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_NFCF_ROUTE, 0x00)).unwrap_or(0x00) as jint)
    }

    fn do_get_default_sc_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_DEFAULT_SYS_CODE_ROUTE, 0xC0)).unwrap_or(0xC0) as jint)
    }

    fn do_get_off_host_uicc_destination<'local>(
        env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        if let Some(bytes) =
            with_config(|c| c.get_bytes(NAME_OFFHOST_ROUTE_UICC).map(|b| b.to_vec())).flatten()
        {
            env.byte_array_from_slice(&bytes)
        } else {
            env.new_byte_array(0)
        }
    }

    fn do_get_off_host_ese_destination<'local>(
        env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        if let Some(bytes) =
            with_config(|c| c.get_bytes(NAME_OFFHOST_ROUTE_ESE).map(|b| b.to_vec())).flatten()
        {
            env.byte_array_from_slice(&bytes)
        } else {
            env.new_byte_array(0)
        }
    }

    fn do_get_aid_matching_mode<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_AID_MATCHING_MODE, 0x00)).unwrap_or(0x00) as jint)
    }

    fn do_get_euicc_mep_mode<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(with_config(|c| c.get_u32(NAME_EUICC_MEP_MODE, 0x00)).unwrap_or(0x00) as jint)
    }
}
