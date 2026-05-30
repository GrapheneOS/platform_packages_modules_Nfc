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

use std::sync::{Arc, RwLock};

use crate::tag::Tag;
use jni::Env;
use jni::objects::{JByteArray, JObjectArray, JString};
use jni::sys::{jint, jlong};

// This global is a hack to deal with poorly written existing JNI signatures.
// In theory, RoutingOptionManager should be required to either have its own reference to the stack or
// to present a NativeNfcManager to access it, but a shortcut was taken in the C++ stack by using a
// global variable.
//
// Since we don't want to modify the JNI interface during the migration, we provide an accessor for
// RoutingOptionManager to access the most recently initialized stack. Once the C++ stack is turned
// down, we should consider removing this by adjusting the Java interface.
static STACK: RwLock<Option<Arc<nfc_nci_rust::api::NfcStack>>> = RwLock::new(None);

pub fn with_config<R>(f: impl FnOnce(&nfc_nci_rust::config::Config) -> R) -> Option<R> {
    let stack = STACK.read().unwrap().clone()?;
    Some(f(stack.config()))
}

fn nfc_error_to_jni(context: &str, error: nfc_nci_rust::error::NfcError) -> jni::errors::Error {
    log::error!("{} failed: {:?}", context, error);
    jni::errors::Error::JniCall(jni::errors::JniError::Unknown)
}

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

impl<'local> Manager<'local> {
    /// Retrieves the `NfcStack` from the Java pointer.
    fn nfc_stack(
        &self,
        env: &mut Env<'local>,
    ) -> jni::errors::Result<Arc<nfc_nci_rust::api::NfcStack>> {
        let _guard = env.lock_obj(&self.0)?;

        let ptr = self.native(env)?;
        if ptr == 0 {
            log::error!("NfcStack pointer is null");
            return Err(jni::errors::Error::JniCall(jni::errors::JniError::Unknown));
        }

        // SAFETY: The pointer was created from Arc::into_raw, and initialization and deletion
        // guard access through the object's monitor, so we shouldn't see anyone drop this value
        // until after we return and the guard is dropped.
        unsafe {
            let arc = Arc::from_raw(ptr as usize as *const nfc_nci_rust::api::NfcStack);
            let clone = arc.clone();
            let _ = Arc::into_raw(arc);
            Ok(clone)
        }
    }
}

impl ManagerNativeInterface for ManagerAPI {
    type Error = jni::errors::Error;

    fn initialize_native_structure<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        log::debug!("initialize_native_structure");

        let _guard = env.lock_obj(&this.0)?;

        // Check if already initialized
        let existing = this.native(env)?;
        if existing != 0 {
            log::warn!("initialize_native_structure: already initialized");
            return Ok(true);
        }

        let stack = match nfc_nci_rust::api::NfcStack::new(None, None) {
            Ok(s) => s,
            Err(e) => {
                log::error!("Failed to create NfcStack: {:?}", e);
                return Ok(false);
            }
        };

        let arc_stack = Arc::new(stack);
        *STACK.write().unwrap() = Some(arc_stack.clone());
        let ptr_long = Arc::into_raw(arc_stack) as usize as jlong;

        if let Err(e) = this.set_native(env, ptr_long) {
            *STACK.write().unwrap() = None;
            log::error!("Failed to store NfcStack pointer: {:?}", e);
            // Clean up to avoid leak
            // SAFETY: The pointer was just created from Arc::into_raw and we are reclaiming it here.
            unsafe {
                let _ = Arc::from_raw(ptr_long as usize as *const nfc_nci_rust::api::NfcStack);
            }
            return Ok(false);
        }

        Ok(true)
    }
    fn do_download<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_download is unimplemented");
        Ok(true)
    }
    fn do_initialize<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        log::info!("do_initialize called");
        this.nfc_stack(env)?.initialize().map_err(|e| {
            log::error!("Failed to initialize NFC stack: {:?}", e);
            jni::errors::Error::JniCall(jni::errors::JniError::Unknown)
        })?;
        Ok(true)
    }
    fn get_iso_dep_max_transceive_length<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        Ok(i32::from(this.nfc_stack(env)?.get_iso_dep_max_transceive_length()))
    }
    fn do_set_partial_init_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _mode: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_set_partial_init_mode is unimplemented");
        Ok(())
    }
    fn do_enable_dta_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_enable_dta_mode is unimplemented");
        Ok(())
    }
    fn do_disable_dta_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_disable_dta_mode is unimplemented");
        Ok(())
    }
    fn do_factory_reset<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_factory_reset is unimplemented");
        Ok(())
    }
    fn do_set_power_saving_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _flag: bool,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_set_power_saving_mode is unimplemented");
        Ok(true)
    }
    fn do_shutdown<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        log::debug!("do_shutdown");

        let _guard = env.lock_obj(&this.0)?;

        let ptr_long = this.native(env)?;
        if ptr_long != 0 {
            // Clear the field in Java
            this.set_native(env, 0)?;

            let ptr = ptr_long as usize as *const nfc_nci_rust::api::NfcStack;
            *STACK.write().unwrap() = None;
            // Reconstruct the Arc to drop it and free memory
            // SAFETY: The pointer was stored in Java and we are taking ownership back to free it.
            unsafe {
                drop(Arc::from_raw(ptr));
            }
        }
        Ok(())
    }
    fn do_deinitialize<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        log::info!("do_deinitialize called");

        let success = this.nfc_stack(env)?.deinitialize();
        Ok(success)
    }
    fn send_raw_frame<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _data: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub send_raw_frame is unimplemented");
        Ok(true)
    }
    fn route_aid<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _aid: JByteArray<'local>,
        _route: jint,
        _aid_info: jint,
        _power: jint,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub route_aid is unimplemented");
        Ok(true)
    }
    fn unroute_aid<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _aid: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub unroute_aid is unimplemented");
        Ok(true)
    }
    fn commit_routing<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub commit_routing is unimplemented");
        Ok(0)
    }
    fn do_register_t3t_identifier<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _t3t_identifier: JByteArray<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_register_t3t_identifier is unimplemented");
        Ok(0)
    }
    fn inject_ntf<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _data: JByteArray<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub inject_ntf is unimplemented");
        Ok(())
    }
    fn set_observe_mode<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enabled: bool,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_observe_mode is unimplemented");
        Ok(true)
    }
    fn is_observe_mode_enabled<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub is_observe_mode_enabled is unimplemented");
        Ok(false)
    }
    fn set_firmware_exit_frame_table<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _exit_frames: JObjectArray<'local, ExitFrame<'local>>,
        _timeout_ms: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_firmware_exit_frame_table is unimplemented");
        Ok(true)
    }
    fn do_deregister_t3t_identifier<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _handle: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_deregister_t3t_identifier is unimplemented");
        Ok(())
    }
    fn get_lf_t3t_max<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub get_lf_t3t_max is unimplemented");
        Ok(0)
    }
    fn do_set_screen_state<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        screen_state_mask: jint,
        always_poll: bool,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .set_screen_state(screen_state_mask, always_poll)
            .map_err(|e| nfc_error_to_jni("do_set_screen_state", e))
    }
    fn get_nci_version<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        let version = this
            .nfc_stack(env)?
            .get_nci_version()
            .map_err(|e| nfc_error_to_jni("get_nci_version", e))?;
        Ok(i32::from(version))
    }
    fn do_enable_discovery<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        tech_mask: jint,
        enable_low_power_polling: bool,
        enable_reader_mode: bool,
        enable_host_routing: bool,
        _tech_a_polling_loop_annotation: JByteArray<'local>,
        _extra_annotation: JByteArray<'local>,
        restart: bool,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .enable_discovery(
                tech_mask,
                enable_low_power_polling,
                enable_reader_mode,
                enable_host_routing,
                restart,
            )
            .map_err(|e| nfc_error_to_jni("do_enable_discovery", e))
    }
    fn disable_discovery<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        Err(nfc_error_to_jni(
            "disable_discovery",
            nfc_nci_rust::error::NfcError::Unsupported("RF discovery disable"),
        ))
    }
    fn do_reset_timeouts<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_reset_timeouts is unimplemented");
        Ok(())
    }
    fn do_abort<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _msg: JString<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_abort is unimplemented");
        Ok(())
    }
    fn do_set_timeout<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _tech: jint,
        _timeout: jint,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_set_timeout is unimplemented");
        Ok(true)
    }
    fn do_get_timeout<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _tech: jint,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_timeout is unimplemented");
        Ok(0)
    }
    fn get_aid_table_size<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        let size = this
            .nfc_stack(env)?
            .get_aid_table_size()
            .map_err(|e| nfc_error_to_jni("get_aid_table_size", e))?;
        Ok(i32::from(size))
    }
    fn do_dump<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _fd: FileDescriptor<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_dump is unimplemented");
        Ok(())
    }
    fn do_restart_rf_discovery<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        Err(nfc_error_to_jni(
            "do_restart_rf_discovery",
            nfc_nci_rust::error::NfcError::Unsupported("RF discovery restart"),
        ))
    }
    fn do_set_nfc_secure<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        enable: bool,
    ) -> Result<bool, Self::Error> {
        this.nfc_stack(env)?
            .set_nfc_secure(enable)
            .map_err(|e| nfc_error_to_jni("do_set_nfc_secure", e))
    }
    fn do_start_stop_polling<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _start: bool,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_start_stop_polling is unimplemented");
        Ok(())
    }
    fn do_set_nfcee_power_and_link_ctrl<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enable: bool,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_set_nfcee_power_and_link_ctrl is unimplemented");
        Ok(())
    }
    fn get_routing_table<'local>(
        env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub get_routing_table is unimplemented");
        env.new_byte_array(0)
    }
    fn get_max_routing_table_size<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        let size = this
            .nfc_stack(env)?
            .get_max_routing_table_size()
            .map_err(|e| nfc_error_to_jni("get_max_routing_table_size", e))?;
        Ok(i32::from(size))
    }
    fn is_multi_tag<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub is_multi_tag is unimplemented");
        Ok(false)
    }
    fn dofetch_active_nfcee_list<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<Map<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub dofetch_active_nfcee_list is unimplemented");
        Err(jni::errors::Error::JniCall(jni::errors::JniError::Unknown))
    }
    fn native_send_raw_vendor_cmd<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _mt: jint,
        _gid: jint,
        _oid: jint,
        _payload: JByteArray<'local>,
    ) -> Result<NfcVendorNciResponse<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub native_send_raw_vendor_cmd is unimplemented");
        Err(jni::errors::Error::JniCall(jni::errors::JniError::Unknown))
    }
    fn do_detect_ep_removal<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _waiting_time_int: jint,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_detect_ep_removal is unimplemented");
        Ok(false)
    }
    fn set_discovery_tech<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        poll_tech: jint,
        listen_tech: jint,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .set_discovery_tech(poll_tech, listen_tech)
            .map_err(|e| nfc_error_to_jni("set_discovery_tech", e))
    }
    fn reset_discovery_tech<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .reset_discovery_tech()
            .map_err(|e| nfc_error_to_jni("reset_discovery_tech", e))
    }
    fn clear_routing_entry<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _clear_flags: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub clear_routing_entry is unimplemented");
        Ok(())
    }
    fn set_iso_dep_protocol_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_iso_dep_protocol_route is unimplemented");
        Ok(())
    }
    fn set_technology_abf_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
        _felica_route: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_technology_abf_route is unimplemented");
        Ok(())
    }
    fn set_system_code_route<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _route: jint,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_system_code_route is unimplemented");
        Ok(())
    }
    fn get_proprietary_caps<'local>(
        env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub get_proprietary_caps is unimplemented");
        env.new_byte_array(0)
    }
    fn enable_vendor_nci_notifications<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _enabled: bool,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub enable_vendor_nci_notifications is unimplemented");
        Ok(())
    }
    fn set_nci_config<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _param_id: jint,
        _param: JByteArray<'local>,
        _length: jint,
        _custom: bool,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub set_nci_config is unimplemented");
        Ok(())
    }
    fn get_rf_discover_config<'local>(
        env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub get_rf_discover_config is unimplemented");
        env.new_byte_array(0)
    }
    fn do_set_default_frame<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
        _frame: JByteArray<'local>,
    ) -> Result<(), Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_set_default_frame is unimplemented");
        Ok(())
    }
    fn is_removal_detection_in_poll_mode_supported<'local>(
        _env: &mut Env<'local>,
        _this: Manager<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub is_removal_detection_in_poll_mode_supported is unimplemented");
        Ok(false)
    }
}
