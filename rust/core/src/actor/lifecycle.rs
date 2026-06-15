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
use crate::config::{NfaTechnologyMask, keys::HOST_LISTEN_TECH_MASK};
use crate::error::{NfcError, StackError};
use crate::packets::nci::{self, ConfigParameterId};
use android_hardware_nfc::aidl::android::hardware::nfc::{
    NfcCloseType::NfcCloseType, NfcEvent::NfcEvent,
};
use log::error;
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
                self.active = Some(Active::new(
                    capabilities,
                    self.base.event_tx.clone(),
                    self.base.config.clone(),
                ));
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

        // Get LF_T3T_MAX.
        let host_listen_tech_mask = self
            .base
            .config
            .get_bitflags(HOST_LISTEN_TECH_MASK)
            .unwrap_or(NfaTechnologyMask::A | NfaTechnologyMask::F);
        if host_listen_tech_mask.contains(NfaTechnologyMask::F) {
            let config_parameters = self.get_config(&[ConfigParameterId::LfT3tMax]).await?;
            if config_parameters.len() != 1 {
                error!("Requested 1 config parameter but got {}", config_parameters.len());
                return Err(StackError::ProtocolError);
            }
            if config_parameters[0].id != ConfigParameterId::LfT3tMax {
                error!(
                    "Requested LF_T3T_MAX config parameter but got {:?}",
                    config_parameters[0].id
                );
                return Err(StackError::ProtocolError);
            }
            if config_parameters[0].value.len() != 1 {
                error!(
                    "Expected LF_T3T_MAX to be one byte but was {}",
                    config_parameters[0].value.len()
                );
                return Err(StackError::ProtocolError);
            }
            capabilities.lf_t3t_max = config_parameters[0].value[0];
        }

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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::actor::Command;
    use crate::packets::nci::{
        self, ConfigParameter, ConfigParameterId, CoreGetConfigCommand, CoreGetConfigResponse,
        PacketBoundaryFlag, Status,
    };
    use crate::test_utils::{MockEvent, initialize_actor, setup_actor, to_bytes};
    use android_hardware_nfc::aidl::android::hardware::nfc::{
        NfcEvent::NfcEvent, NfcStatus::NfcStatus,
    };
    use pdl_runtime::Packet;
    use std::time::Duration;
    use tokio::{sync::oneshot, time::timeout};

    #[tokio::test]
    async fn test_initialize_success() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx.send(Command::Initialize(reply_tx)).await.unwrap();

        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        // 1. Wait for HAL open() call and get callback
        let callback = match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Open(cb))) => cb,
            _ => panic!("Expected Open event"),
        };

        // 2. Simulate NfcEvent::OPEN_CPLT
        callback.sendEvent(NfcEvent::OPEN_CPLT, NfcStatus::OK).unwrap();

        // 3. Wait for CORE_RESET_CMD
        let reset_cmd_bytes =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (CORE_RESET_CMD) event"),
            };
        let _reset_cmd = nci::CoreResetCommand::decode(&reset_cmd_bytes).unwrap();

        // 4. Simulate CORE_RESET_RSP
        let reset_rsp = nci::CoreResetResponse {
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_rsp)).unwrap();

        // 5. Simulate CORE_RESET_NTF
        let reset_ntf = nci::CoreResetNotification {
            trigger: 0,
            config_status: 0,
            nci_version: 0x20,
            unparsed_info: vec![],
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(reset_ntf)).unwrap();

        // 6. Wait for CORE_INIT_CMD
        let init_cmd_bytes =
            match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
                Ok(Some(MockEvent::Write(bytes))) => bytes,
                _ => panic!("Expected Write (CORE_INIT_CMD) event"),
            };
        let _init_cmd = nci::CoreInitCommand::decode(&init_cmd_bytes).unwrap();

        // 7. Simulate CORE_INIT_RSP
        let init_rsp = nci::CoreInitResponse {
            max_logical_connections: 4,
            max_routing_table_size: 512,
            max_control_packet_payload_size: 255,
            max_data_packet_payload_size: 255,
            number_of_credits: 1,
            max_nfcv_rf_frame_size: 253,
            supported_rf_interfaces: vec![nci::RfInterface {
                interface: nci::RfInterfaceType::Frame,
                extensions: vec![],
            }],
            status: nci::Status::Ok,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
            ..Default::default()
        };
        callback.sendData(&to_bytes(init_rsp)).unwrap();

        // 8. Wait for coreInitialized() call
        match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::CoreInitialized)) => {}
            _ => panic!("Expected CoreInitialized event"),
        }

        // 9. Simulate NfcEvent::POST_INIT_CPLT
        callback.sendEvent(NfcEvent::POST_INIT_CPLT, NfcStatus::OK).unwrap();

        // 10. Wait for CORE_GET_CONFIG_COMMAND for LF_T3T_MAX.
        let get_config_command_bytes =
            match timeout(Duration::from_secs(5), event_rx.recv()).await.unwrap() {
                Some(MockEvent::Write(bytes)) => bytes,
                other => {
                    panic!("Expected Write (CORE_GET_CONFIG_CMD) event, got {:?}", other);
                }
            };
        let (get_config_command, _) =
            CoreGetConfigCommand::decode(&get_config_command_bytes).unwrap();
        assert_eq!(get_config_command.parameters, [ConfigParameterId::LfT3tMax]);

        // 11. Simulate CORE_GET_CONFIG_RESPONSE for LF_T3T_MAX.
        callback
            .sendData(&to_bytes(CoreGetConfigResponse {
                parameters: vec![ConfigParameter {
                    id: ConfigParameterId::LfT3tMax,
                    value: vec![4],
                }],
                pbf: PacketBoundaryFlag::CompleteOrFinal,
                status: Status::Ok,
            }))
            .unwrap();

        // 12. Verify Initialize reply is Ok(())
        tokio::time::timeout(Duration::from_secs(1), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap()
            .unwrap();

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_deinitialize_success() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let callback = initialize_actor(&fw_tx, &mock).await;

        // Set up new channel for the rest of the test
        let (event_tx, mut event_rx) = tokio::sync::mpsc::unbounded_channel();
        mock.state.lock().unwrap().event_tx = Some(event_tx);

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx.send(Command::Deinitialize(reply_tx)).await.unwrap();

        // Wait for Close event
        match tokio::time::timeout(Duration::from_secs(1), event_rx.recv()).await {
            Ok(Some(MockEvent::Close)) => {}
            _ => panic!("Expected Close event"),
        }

        // Simulate NfcEvent::CLOSE_CPLT
        callback.sendEvent(NfcEvent::CLOSE_CPLT, NfcStatus::OK).unwrap();

        // Verify reply is Ok(())
        tokio::time::timeout(Duration::from_secs(1), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap()
            .unwrap();

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_initialize_hal_open_fail() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        mock.state.lock().unwrap().open_fail = true;

        let actor_task = tokio::spawn(actor.run());

        let (reply_tx, reply_rx) = oneshot::channel();
        fw_tx.send(Command::Initialize(reply_tx)).await.unwrap();

        // Verify reply is Err(InitFailed)
        let result = tokio::time::timeout(Duration::from_secs(1), reply_rx)
            .await
            .expect("Timeout waiting for reply")
            .unwrap();
        assert!(matches!(result, Err(NfcError::InitFailed)));

        // Cleanup
        drop(fw_tx);
        let _ = actor_task.await;
    }

    #[tokio::test]
    async fn test_generic_error_notification_terminates_actor() {
        let (actor, mock, fw_tx, _event_rx) = setup_actor().await;
        let actor_task = tokio::spawn(actor.run());
        let callback = initialize_actor(&fw_tx, &mock).await;

        // Send CORE_GENERIC_ERROR_NTF
        let ntf = nci::CoreGenericErrorNotification {
            status: nci::Status::Failed,
            pbf: nci::PacketBoundaryFlag::CompleteOrFinal,
        };
        callback.sendData(&to_bytes(ntf)).unwrap();

        // Verify actor task terminates
        tokio::time::timeout(Duration::from_secs(1), actor_task)
            .await
            .expect("Actor task did not terminate")
            .unwrap();
    }
}
