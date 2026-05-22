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

//! NFC Startup + Shutdown
use crate::capabilities::HalCapabilities;
use crate::error::{NfcError, StackError};
use crate::packets::nci;
use android_hardware_nfc::aidl::android::hardware::nfc::{
    NfcCloseType::NfcCloseType, NfcEvent::NfcEvent,
};
use std::time::Duration;
use tokio::sync::oneshot;

use super::Actor;
use super::active::Active;

const HAL_OPEN_TIMEOUT: Duration = Duration::from_secs(5);
const HAL_POST_INIT_TIMEOUT: Duration = Duration::from_secs(5);
const HAL_CLOSE_TIMEOUT: Duration = Duration::from_secs(2);

impl Actor {
    pub(crate) async fn handle_initialize(
        &mut self,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        log::trace!("Calling async HAL open()...");
        if self.base.hal.open(&self.base.callback).await.is_err() {
            let _ = reply.send(Err(NfcError::InitFailed));
            return Ok(());
        }
        // Past here, the HAL open() was successful. If anything fails during the rest of
        // the boot sequence, we must call close() to clean up.
        match self.do_initialize_sequence().await {
            Ok(capabilities) => {
                self.active = Some(Active::new(capabilities));
                let _ = reply.send(Ok(()));
                Ok(())
            }
            Err(err) => {
                let _ = reply.send(Err(NfcError::InitFailed));
                log::error!("Encountered {err:?} while initializing, attempting to recover");
                self.cleanup_failed_initialize().await
            }
        }
    }

    async fn do_initialize_sequence(&mut self) -> Result<HalCapabilities, StackError> {
        log::trace!("Waiting for OPEN_CPLT...");
        self.recv_ok_hal_event(NfcEvent::OPEN_CPLT, HAL_OPEN_TIMEOUT).await?;

        self.send_control(nci::CoreResetCommand { reset_type: nci::ResetType::ResetConfig })
            .await?;
        self.check_core_response::<nci::CoreResetResponse>().await?;

        let mut capabilities: HalCapabilities = Default::default();
        let ntf = self.recv_control_packet::<nci::CoreResetNotification>().await?;
        capabilities.update_from_core_reset_notification(&ntf);
        log::trace!("Received CORE_RESET_NTF");

        // Current CL targets the NCI 2.x initialization sequence. NCI 1.x uses
        // a zero-length CORE_INIT_CMD and should be added as an explicit
        // compatibility path if older controllers need support.
        self.send_control(nci::CoreInitCommand { feature_enable: nci::FeatureEnable {} }).await?;

        let rsp = self.check_core_response::<nci::CoreInitResponse>().await?;
        capabilities.update_from_core_init_response(&rsp);

        log::trace!("Calling HAL coreInitialized()...");
        self.base.hal.coreInitialized().await.map_err(|_| StackError::HalDesync)?;
        self.recv_ok_hal_event(NfcEvent::POST_INIT_CPLT, HAL_POST_INIT_TIMEOUT).await?;

        log::trace!("Actor boot sequence complete");
        Ok(capabilities)
    }

    async fn cleanup_failed_initialize(&mut self) -> Result<(), StackError> {
        log::info!("Closing HAL after initialization failure...");

        self.base.hal.close(NfcCloseType::DISABLE).await.map_err(|err| {
            log::error!("HAL close during initialization cleanup failed: {err:?}");
            StackError::HalDesync
        })?;

        self.recv_ok_hal_event(NfcEvent::CLOSE_CPLT, HAL_CLOSE_TIMEOUT).await.map_err(|err| {
            log::error!("Cleaning up CLOSE_CPLT failed: {err:?}");
            StackError::HalDesync
        })
    }

    pub(crate) async fn handle_deinitialize(
        &mut self,
        reply: oneshot::Sender<Result<(), NfcError>>,
    ) -> Result<(), StackError> {
        log::trace!("Calling async HAL close()...");
        if let Err(e) = self.base.hal.close(NfcCloseType::DISABLE).await {
            log::error!("HAL close failed: {:?}", e);
            let _ = reply.send(Err(NfcError::DeinitFailed));
            return Ok(());
        }

        log::trace!("Waiting for CLOSE_CPLT...");
        if let Err(err) = self.recv_ok_hal_event(NfcEvent::CLOSE_CPLT, HAL_CLOSE_TIMEOUT).await {
            log::error!("CLOSE_CPLT failed: {err:?}");
            let _ = reply.send(Err(NfcError::DeinitFailed));
            return Err(StackError::HalDesync);
        }
        self.active = None;
        let _ = reply.send(Ok(()));
        Ok(())
    }
}
