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
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_default_route_destination is unimplemented");
        Ok(0)
    }

    fn do_get_default_iso_dep_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_default_iso_dep_route_destination is unimplemented");
        Ok(0)
    }

    fn do_get_default_off_host_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_default_off_host_route_destination is unimplemented");
        Ok(0)
    }

    fn do_get_default_felica_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_default_felica_route_destination is unimplemented");
        Ok(0)
    }

    fn do_get_default_sc_route_destination<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_default_sc_route_destination is unimplemented");
        Ok(0)
    }

    fn do_get_off_host_uicc_destination<'local>(
        env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_off_host_uicc_destination is unimplemented");
        env.new_byte_array(0)
    }

    fn do_get_off_host_ese_destination<'local>(
        env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_off_host_ese_destination is unimplemented");
        env.new_byte_array(0)
    }

    fn do_get_aid_matching_mode<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_aid_matching_mode is unimplemented");
        Ok(0)
    }

    fn do_get_euicc_mep_mode<'local>(
        _env: &mut Env<'local>,
        _this: RoutingOptionManager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_euicc_mep_mode is unimplemented");
        Ok(0)
    }
}
