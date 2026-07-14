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

use std::borrow::Cow;
use std::sync::{Arc, RwLock};

use crate::tag::Tag;
use jni::Env;
use jni::JavaVM;

use jni::objects::{Global, IntoAuto, JByteArray, JIntArray, JObject, JObjectArray, JString};
use jni::sys::{jint, jlong};
use nfc_nci_rust::api::NfcStack;
use nfc_nci_rust::config::Config;
use nfc_nci_rust::framework::{Callbacks, NfcTechnology, Tag as FwTag, TechExtras};

// This global is a hack to deal with poorly written existing JNI signatures.
// In theory, RoutingOptionManager should be required to either have its own reference to the stack or
// to present a NativeNfcManager to access it, but a shortcut was taken in the C++ stack by using a
// global variable.
//
// Since we don't want to modify the JNI interface during the migration, we provide an accessor for
// RoutingOptionManager to access the most recently initialized stack. Once the C++ stack is turned
// down, we should consider removing this by adjusting the Java interface.
static STACK: RwLock<Option<Arc<NfcStack>>> = RwLock::new(None);

pub fn with_config<R>(f: impl FnOnce(&Config) -> R) -> Option<R> {
    let stack = STACK.read().unwrap().clone()?;
    Some(f(stack.config()))
}

pub fn get_stack() -> Option<Arc<NfcStack>> {
    STACK.read().unwrap().clone()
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
        fn notify_host_emu_activated(jint),
        fn notify_host_emu_data(jint, byte[]),
        fn notify_host_emu_deactivated(jint),
        fn notify_rf_field_activated(),
        fn notify_rf_field_deactivated(),
        fn notify_tag_discovered(bool),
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
    fn nfc_stack(&self, env: &mut Env<'local>) -> jni::errors::Result<Arc<NfcStack>> {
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
            let arc = Arc::from_raw(ptr as usize as *const NfcStack);
            let clone = arc.clone();
            let _ = Arc::into_raw(arc);
            Ok(clone)
        }
    }
}

struct JniCallbacks {
    jvm: JavaVM,
    manager_global: Global<JObject<'static>>,
}

impl JniCallbacks {
    fn with_manager<F>(&self, method_name: &str, f: F)
    where
        F: FnOnce(&mut Env<'_>, &Manager<'_>) -> jni::errors::Result<()>,
    {
        let res = self.jvm.attach_current_thread(|env| {
            env.with_local_frame(16, |env| {
                let manager = Manager(env.new_local_ref(self.manager_global.as_obj())?);
                f(env, &manager)
            })
        });
        if let Err(e) = res {
            log::error!("Failed to call Java {}: {:?}", method_name, e);
        }
    }
}

/// Extracts the technology-specific poll bytes from TechExtras.
/// These bytes are packaged to match the expected format for Java Tag's `mTechPollBytes`.
///
/// * NFC-A: SENS_RES (ATQA) (2 bytes).
/// * NFC-B: Application Data (4 bytes) + Protocol Info (3 bytes) from SENSB_RES.
/// * NFC-F: PMm (8 bytes) + System Code (2 bytes, if present) from SENSF_RES.
/// * NFC-V: Response Flags (1 byte) + DSFID (1 byte).
/// * MIFARE Classic: SENS_RES (ATQA) (2 bytes).
fn extract_poll_bytes(extras: &TechExtras) -> Cow<'_, [u8]> {
    match extras {
        TechExtras::NfcA { sak: _, atqa } => Cow::Borrowed(atqa),
        TechExtras::NfcB { app_data, prot_info } => {
            let mut bytes = app_data.to_vec();
            bytes.extend_from_slice(prot_info);
            Cow::Owned(bytes)
        }
        TechExtras::NfcF { pmm, sc } => {
            let mut bytes = pmm.to_vec();
            if let Some(sc_bytes) = sc {
                bytes.extend_from_slice(sc_bytes);
            }
            Cow::Owned(bytes)
        }
        TechExtras::NfcV { resp_flags, dsfid } => Cow::Owned(vec![*resp_flags, *dsfid]),
        TechExtras::MifareClassic { sak: _, atqa } => Cow::Borrowed(atqa),
        _ => Cow::Borrowed(&[]),
    }
}

/// Extracts the technology-specific activation bytes from TechExtras.
/// These bytes are packaged to match the expected format for Java Tag's `mTechActBytes`.
///
/// * NFC-A: SAK (1 byte).
/// * ISO-DEP: Historical Bytes (Type A) or High Layer Response (Type B).
/// * MIFARE Classic: SAK (1 byte).
fn extract_act_bytes(extras: &TechExtras) -> Cow<'_, [u8]> {
    match extras {
        TechExtras::NfcA { sak, atqa: _ } => Cow::Owned(vec![*sak as u8]),
        TechExtras::IsoDep { historical_bytes, hi_layer_response } => {
            if let Some(hb) = historical_bytes {
                Cow::Borrowed(&hb[..])
            } else if let Some(hlr) = hi_layer_response {
                Cow::Borrowed(&hlr[..])
            } else {
                Cow::Borrowed(&[])
            }
        }
        TechExtras::MifareClassic { sak, atqa: _ } => Cow::Owned(vec![*sak as u8]),
        _ => Cow::Borrowed(&[]),
    }
}

/// Maps NfcTechnology to Java framework technology masks (defined in TagTechnology or NfcAdapter).
///
/// * NFC-A: 0x01
/// * NFC-B: 0x02
/// * NFC-F: 0x04
/// * NFC-V: 0x08
fn map_nfc_tech_to_mask(tech: NfcTechnology) -> i32 {
    match tech {
        NfcTechnology::A => 0x01,
        NfcTechnology::B => 0x02,
        NfcTechnology::F => 0x04,
        NfcTechnology::V => 0x08,
        _ => 0x01,
    }
}

impl Callbacks for JniCallbacks {
    fn notify_ndef_message_listeners(&self, tag: &FwTag) {
        log::trace!("JniCallbacks: notify_ndef_message_listeners");
        self.with_manager("notifyNdefMessageListeners", |env, manager| {
            let jni_tag = Tag::new(env)?;

            let tech_list: Vec<i32> = tag.targets.iter().map(|t| t.technology as i32).collect();
            let tech_list_arr = to_jint_array(env, &tech_list)?;
            jni_tag.set_tech_list(env, &tech_list_arr)?;

            let tech_handles: Vec<i32> = tag.targets.iter().map(|t| t.handle as i32).collect();
            let tech_handles_arr = to_jint_array(env, &tech_handles)?;
            jni_tag.set_tech_handles(env, &tech_handles_arr)?;

            let tech_protocols: Vec<i32> =
                tag.targets.iter().map(|t| u8::from(t.protocol) as i32).collect();
            let tech_protocols_arr = to_jint_array(env, &tech_protocols)?;
            jni_tag.set_tech_lib_nfc_types(env, &tech_protocols_arr)?;

            let uid_arr = env.new_byte_array(tag.uid.len())?;
            uid_arr.set_region(env, 0, as_i8_slice(&tag.uid))?;
            jni_tag.set_uid(env, &uid_arr)?;

            jni_tag.set_connected_handle(env, tag.handle as i32)?;
            jni_tag.set_connected_tech_index(env, 0)?;

            let poll_bytes = tag.targets.iter().map(|t| extract_poll_bytes(&t.extras));
            let poll_bytes_arr = to_jbyte_matrix(env, tag.targets.len(), poll_bytes)?;
            jni_tag.set_tech_poll_bytes(env, &poll_bytes_arr)?;

            let act_bytes = tag.targets.iter().map(|t| extract_act_bytes(&t.extras));
            let act_bytes_arr = to_jbyte_matrix(env, tag.targets.len(), act_bytes)?;
            jni_tag.set_tech_act_bytes(env, &act_bytes_arr)?;

            manager.notify_ndef_message_listeners(env, &jni_tag)
        });
    }

    fn notify_host_emu_activated(&self, technology: NfcTechnology) {
        log::trace!("JniCallbacks: notify_host_emu_activated");
        let tech_mask = map_nfc_tech_to_mask(technology);
        self.with_manager("notifyHostEmuActivated", |env, manager| {
            manager.notify_host_emu_activated(env, tech_mask)
        });
    }

    fn notify_host_emu_data(&self, technology: NfcTechnology, data: &[u8]) {
        log::trace!("JniCallbacks: notify_host_emu_data");
        let tech_mask = map_nfc_tech_to_mask(technology);
        self.with_manager("notifyHostEmuData", |env, manager| {
            let data_arr = env.new_byte_array(data.len())?;
            data_arr.set_region(env, 0, as_i8_slice(data))?;
            manager.notify_host_emu_data(env, tech_mask, &data_arr)
        });
    }

    fn notify_host_emu_deactivated(&self, technology: NfcTechnology) {
        log::trace!("JniCallbacks: notify_host_emu_deactivated");
        let tech_mask = map_nfc_tech_to_mask(technology);
        self.with_manager("notifyHostEmuDeactivated", |env, manager| {
            manager.notify_host_emu_deactivated(env, tech_mask)
        });
    }

    fn notify_rf_field_activated(&self) {
        log::trace!("JniCallbacks: notify_rf_field_activated");
        self.with_manager("notifyRfFieldActivated", |env, manager| {
            manager.notify_rf_field_activated(env)
        });
    }

    fn notify_rf_field_deactivated(&self) {
        log::trace!("JniCallbacks: notify_rf_field_deactivated");
        self.with_manager("notifyRfFieldDeactivated", |env, manager| {
            manager.notify_rf_field_deactivated(env)
        });
    }

    fn notify_tag_discovered(&self, discovered: bool) {
        log::trace!("JniCallbacks: notify_tag_discovered");
        self.with_manager("notifyTagDiscovered", |env, manager| {
            manager.notify_tag_discovered(env, discovered)
        });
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

        let jvm = env.get_java_vm()?;
        let manager_global = env.new_global_ref(&this.0)?;
        let callbacks = Box::new(JniCallbacks { jvm, manager_global });

        let stack = match NfcStack::new(None, callbacks) {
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
                let _ = Arc::from_raw(ptr_long as usize as *const NfcStack);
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

            let ptr = ptr_long as usize as *const NfcStack;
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
        env: &mut Env<'local>,
        this: Manager<'local>,
        aid: JByteArray<'local>,
        route: jint,
        aid_info: jint,
        power: jint,
    ) -> Result<bool, Self::Error> {
        let aid_bytes = env.convert_byte_array(&aid)?;
        this.nfc_stack(env)?
            .add_aid_routing(aid_bytes, route as u8, aid_info as u8, power as u8)
            .map_err(|e| nfc_error_to_jni("route_aid", e))?;
        Ok(true)
    }
    fn unroute_aid<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        aid: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        let aid_bytes = env.convert_byte_array(&aid)?;
        this.nfc_stack(env)?
            .remove_aid_routing(aid_bytes)
            .map_err(|e| nfc_error_to_jni("unroute_aid", e))?;
        Ok(true)
    }
    fn commit_routing<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        this.nfc_stack(env)?.commit_routing().map_err(|e| nfc_error_to_jni("commit_routing", e))?;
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
        env: &mut Env<'local>,
        this: Manager<'local>,
    ) -> Result<jint, Self::Error> {
        this.nfc_stack(env)?
            .get_lf_t3t_max()
            .map(jint::from)
            .map_err(|e| nfc_error_to_jni("get_lf_t3t_max", e))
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
        env: &mut Env<'local>,
        this: Manager<'local>,
        _clear_flags: jint,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .clear_aid_routing()
            .map_err(|e| nfc_error_to_jni("clear_routing_entry", e))?;
        Ok(())
    }
    fn set_iso_dep_protocol_route<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        route: jint,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .set_iso_dep_protocol_route(route as u8)
            .map_err(|e| nfc_error_to_jni("set_iso_dep_protocol_route", e))?;
        Ok(())
    }
    fn set_technology_abf_route<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        route: jint,
        felica_route: jint,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .set_technology_abf_route(route as u8, felica_route as u8)
            .map_err(|e| nfc_error_to_jni("set_technology_abf_route", e))?;
        Ok(())
    }
    fn set_system_code_route<'local>(
        env: &mut Env<'local>,
        this: Manager<'local>,
        route: jint,
    ) -> Result<(), Self::Error> {
        this.nfc_stack(env)?
            .set_system_code_route(route as u8)
            .map_err(|e| nfc_error_to_jni("set_system_code_route", e))?;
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

fn to_jint_array<'local>(
    env: &mut Env<'local>,
    values: &[i32],
) -> jni::errors::Result<JIntArray<'local>> {
    let arr = env.new_int_array(values.len())?;
    arr.set_region(env, 0, values)?;
    Ok(arr)
}

fn to_jbyte_matrix<'local, I, T>(
    env: &mut Env<'local>,
    len: usize,
    byte_vectors: I,
) -> jni::errors::Result<JObjectArray<'local, JByteArray<'local>>>
where
    I: IntoIterator<Item = T>,
    T: AsRef<[u8]>,
{
    let arr = JObjectArray::<JByteArray>::new(env, len, &JByteArray::null())?;
    for (i, bytes) in byte_vectors.into_iter().enumerate() {
        let bytes_ref = bytes.as_ref();
        let jbytes = env.new_byte_array(bytes_ref.len())?.auto();
        jbytes.set_region(env, 0, as_i8_slice(bytes_ref))?;
        arr.set_element(env, i, &jbytes)?;
    }
    Ok(arr)
}

/// Casts a `&[u8]` slice to a `&[i8]` slice without copying.
pub(crate) fn as_i8_slice(bytes: &[u8]) -> &[i8] {
    zerocopy::transmute_ref!(bytes)
}
