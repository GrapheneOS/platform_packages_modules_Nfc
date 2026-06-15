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

//! NFC Actor implementation.

use crate::connection::ConnectionEvent;
use crate::error::{NfcError, StackError};
use crate::framework;
use crate::message::NfcEventMsg;
use crate::packets::nci;
use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use android_hardware_nfc::aidl::android::hardware::nfc::NfcEvent::NfcEvent;
use android_hardware_nfc::aidl::android::hardware::nfc::NfcStatus::NfcStatus;
use android_hardware_nfc::binder::Strong;
use binder_tokio::Tokio;
use tokio::sync::{mpsc, oneshot};

mod active;
mod base;
mod comms;
mod lifecycle;

/// Commands that can be sent to the NFC Actor.
#[allow(dead_code)]
pub(crate) enum Command {
    /// Initialize the NFC NCI stack and HAL.
    Initialize(oneshot::Sender<Result<(), NfcError>>),
    /// Deinitialize the NFC NCI stack and HAL.
    Deinitialize(oneshot::Sender<Result<(), NfcError>>),
    /// Get the active NCI protocol version reported by the NFCC.
    GetNciVersion(oneshot::Sender<Result<u8, NfcError>>),
    /// Get the maximum index of `LF_T3T_IDENTIFIERS` supported by the NFCC.
    GetLfT3tMax(oneshot::Sender<Result<u8, NfcError>>),
    /// Get the maximum listen-mode routing table size reported by the NFCC.
    GetMaxRoutingTableSize(oneshot::Sender<Result<u16, NfcError>>),
    /// Get the maximum AID routing table size available after reserved routing entries.
    GetAidTableSize(oneshot::Sender<Result<u16, NfcError>>),
    /// Cache the current Java framework screen-state policy.
    SetScreenState {
        /// Framework screen-state bit mask.
        screen_state_mask: i32,
        /// Whether polling should remain enabled regardless of screen state.
        always_poll: bool,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Cache the current Java framework discovery technology policy.
    SetDiscoveryTech {
        /// Poll technology bit mask selected by the framework.
        poll_tech: i32,
        /// Listen technology bit mask selected by the framework.
        listen_tech: i32,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Reset the cached Java framework discovery technology policy.
    ResetDiscoveryTech(oneshot::Sender<Result<(), NfcError>>),
    /// Cache whether NFC secure mode is enabled in framework policy.
    SetNfcSecure {
        /// Whether NFC secure mode is enabled.
        enable: bool,
        /// Reply channel used to return whether the policy was accepted.
        reply: oneshot::Sender<Result<bool, NfcError>>,
    },
    /// Enable minimal RF discovery using the current framework policy inputs.
    EnableDiscovery {
        /// Framework polling technology bit mask.
        tech_mask: i32,
        /// Whether low-power polling is enabled by framework policy.
        enable_low_power_polling: bool,
        /// Whether reader mode is enabled by framework policy.
        enable_reader_mode: bool,
        /// Whether host routing is enabled by framework policy.
        enable_host_routing: bool,
        /// Whether this request is restarting existing discovery.
        restart: bool,
        /// Reply channel used to complete the framework request.
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Connect to the active RF endpoint.
    Connect {
        /// Target handle.
        handle: i32,
        /// Reply channel.
        reply: oneshot::Sender<Result<i32, NfcError>>,
    },
    /// Disconnect from the active RF endpoint.
    Disconnect {
        /// Reply channel.
        reply: oneshot::Sender<Result<bool, NfcError>>,
    },
    /// Transceive data over the active RF endpoint.
    Transceive {
        /// Outbound data payload.
        data: bytes::Bytes,
        /// Reply channel.
        reply: oneshot::Sender<Result<bytes::Bytes, NfcError>>,
    },
    /// Read NDEF message from the active RF endpoint.
    ReadNdef {
        /// Target handle.
        handle: i32,
        /// Reply channel.
        reply: oneshot::Sender<Result<bytes::Bytes, NfcError>>,
    },
    /// Check NDEF message availability on the active RF endpoint.
    CheckNdef {
        /// Target handle.
        handle: i32,
        /// Reply channel.
        reply: oneshot::Sender<Result<crate::ndef::t4t::NdefInfo, NfcError>>,
    },
    /// Add an AID routing entry.
    AddAidRouting {
        aid: Vec<u8>,
        route: u8,
        aid_info: u8,
        power_state: u8,
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Remove an AID routing entry.
    RemoveAidRouting { aid: Vec<u8>, reply: oneshot::Sender<Result<(), NfcError>> },
    /// Clear all AID routing rules.
    ClearAidRouting(oneshot::Sender<Result<(), NfcError>>),
    /// Commit current routing table to the NFCC.
    CommitRouting(oneshot::Sender<Result<(), NfcError>>),
    /// Set ISO-DEP Protocol route.
    SetIsoDepProtocolRoute { route: u8, reply: oneshot::Sender<Result<(), NfcError>> },
    /// Set Technology AB and F routes.
    SetTechnologyAbfRoute {
        route: u8,
        felica_route: u8,
        reply: oneshot::Sender<Result<(), NfcError>>,
    },
    /// Set System Code route.
    SetSystemCodeRoute { route: u8, reply: oneshot::Sender<Result<(), NfcError>> },
}

impl Command {
    fn fail(self, err: NfcError) {
        use Command::*;
        match self {
            Initialize(reply)
            | Deinitialize(reply)
            | SetScreenState { reply, .. }
            | SetDiscoveryTech { reply, .. }
            | ResetDiscoveryTech(reply)
            | AddAidRouting { reply, .. }
            | RemoveAidRouting { reply, .. }
            | ClearAidRouting(reply)
            | SetIsoDepProtocolRoute { reply, .. }
            | SetTechnologyAbfRoute { reply, .. }
            | SetSystemCodeRoute { reply, .. }
            | CommitRouting(reply) => {
                let _ = reply.send(Err(err));
            }
            EnableDiscovery { reply, .. } => {
                let _ = reply.send(Err(err));
            }
            GetNciVersion(reply) => {
                let _ = reply.send(Err(err));
            }
            GetLfT3tMax(reply) => {
                let _ = reply.send(Err(err));
            }
            GetMaxRoutingTableSize(reply) | GetAidTableSize(reply) => {
                let _ = reply.send(Err(err));
            }
            SetNfcSecure { reply, .. } => {
                let _ = reply.send(Err(err));
            }
            Connect { reply, .. } => {
                let _ = reply.send(Err(err));
            }
            Disconnect { reply } => {
                let _ = reply.send(Err(err));
            }
            Transceive { reply, .. } => {
                let _ = reply.send(Err(err));
            }
            ReadNdef { reply, .. } => {
                let _ = reply.send(Err(err));
            }
            CheckNdef { reply, .. } => {
                let _ = reply.send(Err(err));
            }
        }
    }
}

/// The core async actor responsible for handling NCI state and commands.
pub(crate) struct Actor {
    /// Uninitialized state - has communication channels for the world and HAL, but nothing else
    base: base::Base,
    /// Active state - the NFC interface is initialized and available for use if Some
    pub(crate) active: Option<active::Active>,
}

impl Actor {
    /// Creates a new Actor.
    pub fn new(
        hal: Strong<dyn INfcAsync<Tokio>>,
        fw_rx: mpsc::Receiver<Command>,
        event_tx: mpsc::UnboundedSender<framework::Event>,
        config: crate::config::Config,
    ) -> Self {
        let (hw_tx, hw_rx) = mpsc::channel(32);
        let callback = crate::hal::callback::create_callback(hw_tx);
        Self { base: base::Base { fw_rx, hal, hw_rx, event_tx, callback, config }, active: None }
    }

    /// Runs the actor loop.
    pub async fn run(mut self) {
        loop {
            let res = tokio::select! {
                cmd = self.base.fw_rx.recv() => match cmd {
                    Some(cmd) => self.handle_command(cmd).await,
                    None => Err(StackError::ChannelClosed),
                },
                msg = self.base.hw_rx.recv() => match msg {
                    Some(msg) => self.handle_async_message(msg).await,
                    None => Err(StackError::ChannelClosed),
                },
            };
            if let Err(e) = res {
                log::error!("Event loop terminating error: {e}");
                return;
            }
        }
    }

    async fn handle_command(&mut self, cmd: Command) -> Result<(), StackError> {
        let Some(cmd) = self.handle_active_command(cmd).await? else {
            return Ok(());
        };
        match cmd {
            Command::Initialize(reply) => self.handle_initialize(reply).await,
            unhandled => {
                unhandled.fail(NfcError::NotInitialized);
                Ok(())
            }
        }
    }

    pub(crate) async fn handle_async_message(
        &mut self,
        msg: NfcEventMsg,
    ) -> Result<(), StackError> {
        log::trace!("Received async HAL message: {msg:?}");
        match msg {
            NfcEventMsg::Event(event, status) => self.handle_async_event(event, status).await,
            NfcEventMsg::DataPacket(packet) => {
                if let Some(active) = self.active.as_mut() {
                    let events = active.handle_data(&packet);
                    self.handle_connection_events(events)?;
                }
                Ok(())
            }
            NfcEventMsg::ControlPacket(packet) => self.handle_async_control(packet).await,
        }
    }

    /// Handles NFC events received that were not explicitly waited for
    async fn handle_async_event(
        &mut self,
        event: NfcEvent,
        status: NfcStatus,
    ) -> Result<(), StackError> {
        match event {
            NfcEvent::ERROR => {
                log::error!("HAL reported error status {:?}", status);
                Err(StackError::Hal(status))
            }
            NfcEvent::OPEN_CPLT | NfcEvent::CLOSE_CPLT | NfcEvent::POST_INIT_CPLT => {
                log::warn!("Unexpected HAL lifecycle event {:?}", event);
                Err(StackError::ProtocolError)
            }
            _ => {
                log::debug!("Ignoring unhandled HAL event {:?}", event);
                Ok(())
            }
        }
    }

    /// Handles NCI messages received that were not explicitly waited for
    async fn handle_async_control(&mut self, packet: nci::ControlPacket) -> Result<(), StackError> {
        // M2 hack - this section will not be here eventually
        use nci::ControlPacketChild::*;
        use nci::RfPacketChild::*;
        use nci::RfResponsePacketChild::*;

        if let RfPacket(rf_packet) = packet.specialize()? {
            match rf_packet.specialize()? {
                RfIntfActivatedNotification(ntf) => {
                    self.handle_rf_intf_activated_notification(ntf).await?;
                    return Ok(());
                }
                RfResponsePacket(resp_packet) => {
                    if let RfDeactivateResponse(_) = resp_packet.specialize()? {
                        return Ok(());
                    }
                }
                _ => {}
            }
        }

        if let Some(active) = self.active.as_mut() {
            match active.handle_async_control_packet(&packet)? {
                active::ControlOutcome::Handled { connection_events } => {
                    self.handle_connection_events(connection_events)?;
                    return Ok(());
                }
                active::ControlOutcome::NotHandled => {}
            }
        }

        self.base.handle_async_control_packet(packet)
    }

    fn handle_connection_events(&mut self, events: Vec<ConnectionEvent>) -> Result<(), StackError> {
        for event in events {
            self.handle_connection_event(event)?;
        }
        Ok(())
    }

    fn handle_connection_event(&mut self, event: ConnectionEvent) -> Result<(), StackError> {
        match event {
            ConnectionEvent::StaticRfData { payload } => {
                log::debug!("Static RF DATA available: payload_len={}", payload.len());
                self.base.send_fw_event(framework::Event::StaticRfData { payload });
            }
            ConnectionEvent::StaticRfFragmentBuffered { fragment_len, buffered_len } => {
                log::debug!(
                    "Buffered static RF DATA fragment: fragment_len={} buffered_len={}",
                    fragment_len,
                    buffered_len
                );
            }
            ConnectionEvent::CreditsUpdated { conn_id, added_credits, total_credits } => {
                log::debug!(
                    "Connection credits updated: conn_id=0x{:02x} added={} total={:?}",
                    conn_id,
                    added_credits,
                    total_credits
                );
            }
            ConnectionEvent::UnsupportedDynamicData { conn_id, payload_len } => {
                log::debug!(
                    "Ignoring DATA for unsupported dynamic conn_id=0x{:02x}, payload_len={}",
                    conn_id,
                    payload_len
                );
            }
            ConnectionEvent::UnexpectedStaticRfData { payload_len } => {
                log::warn!(
                    "Ignoring static RF DATA while no RF endpoint is active: payload_len={}",
                    payload_len
                );
            }
            ConnectionEvent::InterfaceError { conn_id, status } => {
                log::warn!(
                    "Connection interface error: conn_id=0x{:02x} status={:?}",
                    conn_id,
                    status
                );
            }
        }
        Ok(())
    }
}
