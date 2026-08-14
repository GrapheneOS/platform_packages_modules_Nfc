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

use jni::Env;
use jni::objects::{JByteArray, JIntArray};
use jni::sys::jint;

const NFCSTATUS_OK: jint = 0;
const NFCSTATUS_FAILED: jint = 1;

jni::bind_java_type! {
    pub Tag => com.android.nfc.dhimpl.NativeNfcTag,

    native_methods_export = false,
    native_methods_error_policy = jni::errors::LogErrorAndDefault,

    fields {
        tech_list {
            name = mTechList,
            sig = int[],
        },
        tech_handles {
            name = mTechHandles,
            sig = int[],
        },
        tech_lib_nfc_types {
            name = mTechLibNfcTypes,
            sig = int[],
        },
        uid {
            name = mUid,
            sig = byte[],
        },
        connected_handle {
            name = mConnectedHandle,
            sig = jint,
        },
        connected_tech_index {
            name = mConnectedTechIndex,
            sig = jint,
        },
        tech_poll_bytes {
            name = mTechPollBytes,
            sig = byte[][],
        },
        tech_act_bytes {
            name = mTechActBytes,
            sig = byte[][],
        },
    },

    constructors {
        fn new(),
    },

    native_methods {
        fn do_connect(jint, bool) -> jint,
        fn do_disconnect() -> bool,
        fn do_reconnect() -> jint,
        fn do_transceive(byte[], bool, int[]) -> byte[],
        fn do_check_ndef(int[]) -> jint,
        fn do_read() -> byte[],
        fn do_write(byte[]) -> bool,
        fn do_presence_check() -> bool,
        fn do_ndef_format(byte[]) -> bool,
        fn do_make_readonly(byte[]) -> bool,
        fn do_is_iso_dep_ndef_formatable(byte[], byte[]) -> bool,
        fn do_get_ndef_type(jint, jint) -> jint,
    }
}

impl TagNativeInterface for TagAPI {
    type Error = jni::errors::Error;

    fn do_connect<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        handle: jint,
        _force: bool,
    ) -> Result<jint, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(NFCSTATUS_FAILED);
        };
        match stack.connect(handle) {
            Ok(_) => Ok(NFCSTATUS_OK),
            Err(e) => {
                log::error!("do_connect failed: {:?}", e);
                Ok(NFCSTATUS_FAILED)
            }
        }
    }
    fn do_disconnect<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<bool, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(false);
        };
        match stack.disconnect() {
            Ok(_) => Ok(true),
            Err(e) => {
                log::error!("do_disconnect failed: {:?}", e);
                Ok(false)
            }
        }
    }
    fn do_reconnect<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<jint, Self::Error> {
        log::warn!("Stub do_reconnect is unimplemented");
        Ok(NFCSTATUS_OK)
    }
    fn do_transceive<'local>(
        env: &mut Env<'local>,
        this: Tag<'local>,
        data: JByteArray<'local>,
        _raw: bool,
        _return_code: JIntArray<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(JByteArray::default());
        };
        let bytes_vec = env.convert_byte_array(data)?;
        let bytes = bytes::Bytes::from(bytes_vec);

        let handle = this.connected_handle(env)?;

        match stack.transceive(handle, bytes) {
            Ok(resp) => {
                let arr = env.new_byte_array(resp.len())?;
                if !resp.is_empty() {
                    arr.set_region(env, 0, crate::manager::as_i8_slice(resp.as_ref()))?;
                }
                Ok(arr)
            }
            Err(e) => {
                log::error!("do_transceive failed: {:?}", e);
                Ok(JByteArray::default())
            }
        }
    }
    fn do_check_ndef<'local>(
        env: &mut Env<'local>,
        this: Tag<'local>,
        ndefinfo: JIntArray<'local>,
    ) -> Result<jint, Self::Error> {
        log::debug!("do_check_ndef: executing through Tokio actor");
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(NFCSTATUS_FAILED);
        };

        let handle = this.connected_handle(env)?;

        match stack.check_ndef(handle) {
            Ok(ndef_info) => {
                let info: [jint; 2] = [ndef_info.max_size as jint, ndef_info.mode as jint];
                ndefinfo.set_region(env, 0, &info)?;
                Ok(NFCSTATUS_OK)
            }
            Err(e) => {
                log::error!("do_check_ndef failed: {:?}", e);
                Ok(NFCSTATUS_FAILED)
            }
        }
    }
    fn do_read<'local>(
        env: &mut Env<'local>,
        this: Tag<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(JByteArray::default());
        };

        let handle = this.connected_handle(env)?;

        match stack.read_ndef(handle) {
            Ok(resp) => {
                let arr = env.new_byte_array(resp.len())?;
                if !resp.is_empty() {
                    arr.set_region(env, 0, crate::manager::as_i8_slice(resp.as_ref()))?;
                }
                Ok(arr)
            }
            Err(e) => {
                log::error!("do_read failed: {:?}", e);
                Ok(JByteArray::default())
            }
        }
    }
    fn do_write<'local>(
        env: &mut Env<'local>,
        this: Tag<'local>,
        buf: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(false);
        };

        let handle = this.connected_handle(env)?;
        let bytes_vec = env.convert_byte_array(buf)?;
        let bytes = bytes::Bytes::from(bytes_vec);

        match stack.write_ndef(handle, bytes) {
            Ok(_) => {
                log::debug!("do_write: NDEF write succeeded");
                Ok(true)
            }
            Err(e) => {
                log::error!("do_write failed: {:?}", e);
                Ok(false)
            }
        }
    }
    fn do_presence_check<'local>(
        env: &mut Env<'local>,
        this: Tag<'local>,
    ) -> Result<bool, Self::Error> {
        let Some(stack) = crate::manager::get_stack() else {
            return Ok(false);
        };

        let handle = this.connected_handle(env)?;

        match stack.presence_check(handle) {
            Ok(present) => Ok(present),
            Err(e) => {
                log::error!("do_presence_check failed: {:?}", e);
                Ok(false)
            }
        }
    }
    fn do_ndef_format<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        _key: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_ndef_format is unimplemented");
        Ok(true)
    }
    fn do_make_readonly<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        _key: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_make_readonly is unimplemented");
        Ok(true)
    }
    fn do_is_iso_dep_ndef_formatable<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        _poll: JByteArray<'local>,
        _act: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_is_iso_dep_ndef_formatable is unimplemented");
        Ok(false)
    }
    fn do_get_ndef_type<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        libnfctype: jint,
        javatype: jint,
    ) -> Result<jint, Self::Error> {
        log::debug!("do_get_ndef_type: libnfctype={libnfctype}, javatype={javatype}");
        // Maps NFA protocol values to NDEF tag type constants matching C++ nativeNfcTag_doGetNdefType.
        // NFA_PROTOCOL_T1T = 0x01, NFA_PROTOCOL_T2T = 0x02, NFA_PROTOCOL_T3T = 0x03, NFA_PROTOCOL_ISO_DEP = 0x04.
        // Mifare proprietary protocol is typically 0x80+.
        let ndef_type = match libnfctype {
            1 => 1,             // NDEF_TYPE1_TAG
            2 => 2,             // NDEF_TYPE2_TAG
            3 => 3,             // NDEF_TYPE3_TAG
            4 => 4,             // NDEF_TYPE4_TAG
            0x80..=0xFF => 101, // NDEF_MIFARE_CLASSIC_TAG
            _ => -1,            // NDEF_UNKNOWN_TYPE
        };
        log::debug!("do_get_ndef_type: returning ndef_type={ndef_type}");
        Ok(ndef_type)
    }
}
