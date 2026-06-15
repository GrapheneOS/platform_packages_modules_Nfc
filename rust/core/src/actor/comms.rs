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

//! Utilities for sending and receiving NCI packets

use crate::actor::Actor;
use crate::error::StackError;
use crate::message::NfcEventMsg;
use crate::packets::nci::{
    self, ConfigParameter, ConfigParameterId, CoreGetConfigCommand, CoreGetConfigResponse,
    PacketBoundaryFlag,
};
use android_hardware_nfc::aidl::android::hardware::nfc::{
    NfcEvent::NfcEvent, NfcStatus::NfcStatus,
};
use pdl_runtime::{EncodeError, Packet};
use std::fmt::Debug;
use std::time::Duration;

const NCI_RESPONSE_TIMEOUT: Duration = Duration::from_secs(2);

impl Actor {
    /// Send a NCI control packet
    pub(crate) async fn send_control<
        T: Debug + TryInto<nci::ControlPacket, Error = EncodeError>,
    >(
        &mut self,
        control_packet: T,
    ) -> Result<(), StackError> {
        log::trace!("Sending {control_packet:?}");
        let wrapped: nci::ControlPacket = control_packet.try_into()?;
        let bytes = wrapped.encode_to_bytes()?;
        let written = self.base.hal.write(&bytes).await?;
        if written as usize != bytes.len() {
            return Err(StackError::PartialWrite);
        }
        Ok(())
    }

    /// Send an NCI data packet
    pub(crate) async fn send_data(
        &mut self,
        data_packet: &nci::DataPacket,
    ) -> Result<(), StackError> {
        log::trace!(
            "Sending DataPacket conn_id={:?} pbf={:?} len={}",
            data_packet.conn_id(),
            data_packet.pbf,
            data_packet.payload.len()
        );
        let bytes = data_packet.encode_to_bytes()?;
        let written = self.base.hal.write(&bytes).await?;
        if written as usize != bytes.len() {
            return Err(StackError::PartialWrite);
        }
        Ok(())
    }

    /// Wait for an expected NFC event, verifying its status. Other events or messages will be
    /// handled as though through `handle_async_message`.
    pub(crate) async fn recv_ok_hal_event(
        &mut self,
        expected_event: NfcEvent,
        timeout_duration: Duration,
    ) -> Result<(), StackError> {
        let status = self.recv_hal_event(expected_event, timeout_duration).await?;
        (status == NfcStatus::OK).then_some(()).ok_or_else(|| {
            log::error!("{expected_event:?} returned status {status:?}");
            StackError::Hal(status)
        })
    }

    /// Wait for an expected HAL event. Other events or messages will be handled as though through
    /// `handle_async_message`. Returns the status of the event if successful.
    pub(crate) async fn recv_hal_event(
        &mut self,
        expected_event: NfcEvent,
        timeout_duration: Duration,
    ) -> Result<NfcStatus, StackError> {
        tokio::time::timeout(timeout_duration, async {
            loop {
                let msg = self.base.hw_rx.recv().await.ok_or(StackError::ChannelClosed)?;
                match &msg {
                    NfcEventMsg::Event(event, status) if *event == expected_event => {
                        return Ok(*status);
                    }
                    _ => {
                        self.handle_async_message(msg).await?;
                    }
                }
            }
        })
        .await?
    }

    /// Wait for the expected type of control packet to arrive. Other events or messages will be
    /// handled as though through `handle_async_message`.
    pub(crate) async fn recv_control_packet<T>(&mut self) -> Result<T, StackError>
    where
        T: TryFrom<nci::ControlPacket>,
    {
        tokio::time::timeout(NCI_RESPONSE_TIMEOUT, async {
            loop {
                let msg = self.base.hw_rx.recv().await.ok_or(StackError::ChannelClosed)?;
                match msg {
                    NfcEventMsg::ControlPacket(packet) => {
                        if let Ok(expected) = T::try_from(packet.clone()) {
                            return Ok(expected);
                        }
                        self.handle_async_control(packet).await?;
                    }
                    other => {
                        self.handle_async_message(other).await?;
                    }
                }
            }
        })
        .await?
    }

    pub(crate) async fn check_core_response<T: Debug + TryFrom<nci::ControlPacket>>(
        &mut self,
    ) -> Result<T, StackError>
    where
        for<'a> &'a T: TryInto<nci::CoreResponsePacket, Error = EncodeError>,
    {
        let rsp = self.recv_control_packet::<T>().await?;
        let gen_rsp: nci::CoreResponsePacket = (&rsp).try_into()?;
        let status = gen_rsp.status();
        if status != nci::Status::Ok {
            log::error!("Unsuccessful response: {rsp:?}");
            return Err(StackError::NciResponseError(status));
        }
        log::trace!("Verified {rsp:?}");
        Ok(rsp)
    }

    pub(crate) async fn check_rf_response<T: Debug + TryFrom<nci::ControlPacket>>(
        &mut self,
    ) -> Result<T, StackError>
    where
        for<'a> &'a T: TryInto<nci::RfResponsePacket, Error = EncodeError>,
    {
        let rsp = self.recv_control_packet::<T>().await?;
        let gen_rsp: nci::RfResponsePacket = (&rsp).try_into()?;
        let status = gen_rsp.status();
        if status != nci::Status::Ok {
            log::error!("Unsuccessful response: {rsp:?}");
            return Err(StackError::NciResponseError(status));
        }
        log::trace!("Verified {rsp:?}");
        Ok(rsp)
    }

    /// Sends a `CoreGetConfigCommand` and then waits for the corresponding `CoreGetConfigResponse`.
    pub async fn get_config(
        &mut self,
        param_ids: &[ConfigParameterId],
    ) -> Result<Vec<ConfigParameter>, StackError> {
        self.send_control(CoreGetConfigCommand {
            parameters: param_ids.to_owned(),
            pbf: PacketBoundaryFlag::CompleteOrFinal,
        })
        .await?;
        let response = self.recv_control_packet::<CoreGetConfigResponse>().await?;
        Ok(response.parameters)
    }

    pub(crate) async fn send_apdu(
        &mut self,
        apdu: impl pdl_runtime::Packet,
    ) -> Result<bytes::Bytes, crate::ndef::t4t::NdefError> {
        let apdu_bytes =
            apdu.encode_to_bytes().map_err(|_| crate::ndef::t4t::NdefError::TransmissionError)?;
        while self
            .active
            .as_ref()
            .ok_or(crate::ndef::t4t::NdefError::NoActiveConnection)?
            .connections
            .static_rf_credits()
            == 0
        {
            log::debug!("Waiting for CORE_CONN_CREDITS_NTF...");
            match tokio::time::timeout(std::time::Duration::from_secs(1), self.base.hw_rx.recv())
                .await
            {
                Ok(Some(msg)) => {
                    if self.handle_async_message(msg).await.is_err() {
                        return Err(crate::ndef::t4t::NdefError::TransmissionError);
                    }
                }
                _ => return Err(crate::ndef::t4t::NdefError::Timeout),
            }
        }

        let packets = self
            .active
            .as_mut()
            .ok_or(crate::ndef::t4t::NdefError::NoActiveConnection)?
            .connections
            .prepare_static_rf_data_packets(apdu_bytes)
            .map_err(|_| crate::ndef::t4t::NdefError::TransmissionError)?;
        for packet in packets {
            if self.send_data(&packet).await.is_err() {
                return Err(crate::ndef::t4t::NdefError::TransmissionError);
            }
        }
        let resp = self
            .recv_data_packet(std::time::Duration::from_secs(2))
            .await
            .map_err(|_| crate::ndef::t4t::NdefError::Timeout)?;
        if resp.len() < 2 {
            return Err(crate::ndef::t4t::NdefError::InvalidResponse);
        }
        let sw1 = resp[resp.len() - 2];
        let sw2 = resp[resp.len() - 1];
        if sw1 != 0x90 || sw2 != 0x00 {
            return Err(crate::ndef::t4t::NdefError::ApduFailed(sw1, sw2));
        }
        Ok(resp.slice(0..resp.len() - 2))
    }
}
