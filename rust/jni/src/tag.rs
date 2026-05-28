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
        _handle: jint,
        _force: bool,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_connect is unimplemented");
        Ok(0)
    }
    fn do_disconnect<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_disconnect is unimplemented");
        Ok(true)
    }
    fn do_reconnect<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_reconnect is unimplemented");
        Ok(0)
    }
    fn do_transceive<'local>(
        env: &mut Env<'local>,
        _this: Tag<'local>,
        _data: JByteArray<'local>,
        _raw: bool,
        _return_code: JIntArray<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_transceive is unimplemented");
        env.new_byte_array(0)
    }
    fn do_check_ndef<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        _ndefinfo: JIntArray<'local>,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_check_ndef is unimplemented");
        Ok(0)
    }
    fn do_read<'local>(
        env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<JByteArray<'local>, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_read is unimplemented");
        env.new_byte_array(0)
    }
    fn do_write<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
        _buf: JByteArray<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_write is unimplemented");
        Ok(true)
    }
    fn do_presence_check<'local>(
        _env: &mut Env<'local>,
        _this: Tag<'local>,
    ) -> Result<bool, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_presence_check is unimplemented");
        Ok(true)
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
        _libnfctype: jint,
        _javatype: jint,
    ) -> Result<jint, Self::Error> {
        // TODO(b/502469987): Temporary stub.
        log::warn!("Stub do_get_ndef_type is unimplemented");
        Ok(0)
    }
}
