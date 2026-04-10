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

#![allow(clippy::too_many_arguments)]

use crate::tag::Tag;
use jni::objects::{JByteArray, JObjectArray, JString};
use jni::sys::jint;
use jni::Env;

jni::bind_java_type! {
    pub FileDescriptor => java.io.FileDescriptor
}

jni::bind_java_type! {
    pub Map => java.util.Map
}

jni::bind_java_type! {
    pub ExitFrame => com.android.nfc.ExitFrame
}

jni::bind_java_type! {
    pub NfcVendorNciResponse => com.android.nfc.NfcVendorNciResponse
}

jni::bind_java_type! {
    pub Manager => com.android.nfc.dhimpl.NativeNfcManager,

    type_map = {
        Tag => com.android.nfc.dhimpl.NativeNfcTag,
        FileDescriptor => java.io.FileDescriptor,
        Map => java.util.Map,
        ExitFrame => com.android.nfc.ExitFrame,
        NfcVendorNciResponse => com.android.nfc.NfcVendorNciResponse,
    },

    native_methods_export = false,
    native_methods_error_policy = jni::errors::LogErrorAndDefault,

    methods {
        fn notify_ndef_message_listeners(Tag),
    },

    fields {
        native {
            name = mNative,
            sig = jlong,
        },
    },

    native_methods {
        fn initialize_native_structure() -> bool,
        fn do_download() -> bool,
        fn do_initialize() -> bool,
        fn get_iso_dep_max_transceive_length() -> jint,
        fn do_set_partial_init_mode(jint),
        fn do_enable_dta_mode(),
        fn do_disable_dta_mode(),
        fn do_factory_reset(),
        fn do_set_power_saving_mode(bool) -> bool,
        fn do_shutdown(),
        fn do_deinitialize() -> bool,
        fn send_raw_frame(byte[]) -> bool,
        fn route_aid(byte[], jint, jint, jint) -> bool,
        fn unroute_aid(byte[]) -> bool,
        fn commit_routing() -> jint,
        fn do_register_t3t_identifier(byte[]) -> jint,
        fn inject_ntf(byte[]),
        fn set_observe_mode(bool) -> bool,
        fn is_observe_mode_enabled() -> bool,
        fn set_firmware_exit_frame_table(ExitFrame[], byte[]) -> bool,
        fn do_deregister_t3t_identifier(jint),
        fn get_lf_t3t_max() -> jint,
        fn do_set_screen_state(jint, bool),
        fn get_nci_version() -> jint,
        fn do_enable_discovery(jint, bool, bool, bool, byte[], byte[], bool),
        fn disable_discovery(),
        fn do_reset_timeouts(),
        fn do_abort(JString),
        fn do_set_timeout(jint, jint) -> bool,
        fn do_get_timeout(jint) -> jint,
        fn get_aid_table_size() -> jint,
        fn do_dump(FileDescriptor),
        fn do_restart_rf_discovery(),
        fn do_set_nfc_secure(bool) -> bool,
        fn do_start_stop_polling(bool),
        fn do_set_nfcee_power_and_link_ctrl(bool),
        fn get_routing_table() -> byte[],
        fn get_max_routing_table_size() -> jint,
        fn is_multi_tag() -> bool,
        fn dofetch_active_nfcee_list() -> Map,
        fn native_send_raw_vendor_cmd(jint, jint, jint, byte[]) -> NfcVendorNciResponse,
        fn do_detect_ep_removal(jint) -> bool,
        fn set_discovery_tech(jint, jint),
        fn reset_discovery_tech(),
        fn clear_routing_entry(jint),
        fn set_iso_dep_protocol_route(jint),
        fn set_technology_abf_route {
            sig = (jint, jint),
            name = "setTechnologyABFRoute",
        },
        fn set_system_code_route(jint),
        fn get_proprietary_caps() -> byte[],
        fn enable_vendor_nci_notifications(bool),
        fn set_nci_config(jint, byte[], jint, bool),
        fn get_rf_discover_config() -> byte[],
        fn do_set_default_frame(byte[]),
        fn is_removal_detection_in_poll_mode_supported() -> bool,
    },
}

impl ManagerNativeInterface for ManagerAPI {
    type Error = jni::errors::Error;

    fn initialize_native_structure<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_download<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_initialize<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn get_iso_dep_max_transceive_length<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn do_set_partial_init_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _mode: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_enable_dta_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_disable_dta_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_factory_reset<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_set_power_saving_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _flag: bool,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_shutdown<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_deinitialize<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn send_raw_frame<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _data: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn route_aid<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _aid: JByteArray<'local>,
        _route: jint,
        _aid_info: jint,
        _power: jint,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn unroute_aid<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _aid: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn commit_routing<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn do_register_t3t_identifier<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _t3t_identifier: JByteArray<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn inject_ntf<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _data: JByteArray<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn set_observe_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enabled: bool,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn is_observe_mode_enabled<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn set_firmware_exit_frame_table<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _exit_frames: JObjectArray<'local, ExitFrame<'local>>,
        _timeout_ms: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_deregister_t3t_identifier<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _handle: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn get_lf_t3t_max<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn do_set_screen_state<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _screen_state_mask: jint,
        _always_poll: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn get_nci_version<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn do_enable_discovery<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _tech_mask: jint,
        _enable_low_power_polling: bool,
        _enable_reader_mode: bool,
        _enable_host_routing: bool,
        _tech_a_polling_loop_annotation: JByteArray<'local>,
        _extra_annotation: JByteArray<'local>,
        _restart: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn disable_discovery<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_reset_timeouts<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_abort<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _msg: JString<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_set_timeout<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _tech: jint,
        _timeout: jint,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_get_timeout<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _tech: jint,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn get_aid_table_size<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn do_dump<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _fd: FileDescriptor<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_restart_rf_discovery<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_set_nfc_secure<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enable: bool,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn do_start_stop_polling<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _start: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn do_set_nfcee_power_and_link_ctrl<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enable: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn get_routing_table<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        unimplemented!()
    }
    fn get_max_routing_table_size<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        unimplemented!()
    }
    fn is_multi_tag<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn dofetch_active_nfcee_list<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<Map<'local>, Self::Error> {
        unimplemented!()
    }
    fn native_send_raw_vendor_cmd<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _mt: jint,
        _gid: jint,
        _oid: jint,
        _payload: JByteArray<'local>,
    ) -> Result<NfcVendorNciResponse<'local>, Self::Error> {
        unimplemented!()
    }
    fn do_detect_ep_removal<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _waiting_time_int: jint,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
    fn set_discovery_tech<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _poll_tech: jint,
        _listen_tech: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn reset_discovery_tech<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn clear_routing_entry<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _clear_flags: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn set_iso_dep_protocol_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn set_technology_abf_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
        _felica_route: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn set_system_code_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn get_proprietary_caps<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        unimplemented!()
    }
    fn enable_vendor_nci_notifications<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enabled: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn set_nci_config<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _param_id: jint,
        _param: JByteArray<'local>,
        _length: jint,
        _custom: bool,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn get_rf_discover_config<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        unimplemented!()
    }
    fn do_set_default_frame<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _frame: JByteArray<'local>,
    ) -> Result<(), Self::Error> {
        unimplemented!()
    }
    fn is_removal_detection_in_poll_mode_supported<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        unimplemented!()
    }
}
