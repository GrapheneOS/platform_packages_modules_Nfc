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

/// JNI-compatible callbacks for the NFC HAL.
pub mod callback;

use crate::error::NfcError;
use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;

/// Connects to the NFC AIDL HAL service.
pub async fn connect_nfc_hal() -> Result<Strong<dyn INfcAsync<Tokio>>, NfcError> {
    let instance_name = "android.hardware.nfc.INfc/default";
    binder_tokio::wait_for_interface::<dyn INfcAsync<Tokio>>(instance_name)
        .await
        .map_err(|e| NfcError::ServiceNotFound(format!("{:?}", e)))
}
