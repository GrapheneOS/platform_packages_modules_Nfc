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

//! Tag Operations, Endpoint Trait Abstraction, and Worker Engine.

mod t4t;

use crate::actor::WorkerCommand;
use crate::error::NfcError;
use crate::packets::nci::RfProtocolType;
use bytes::Bytes;
use tokio::sync::{mpsc, oneshot};

/// NDEF read/write access mode.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
#[repr(u8)]
pub enum NdefMode {
    /// Read-only access mode (1).
    #[default]
    ReadOnly = 1,
    /// Read-write access mode (2).
    ReadWrite = 2,
}

/// Information about an NDEF tag.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct NdefInfo {
    /// Maximum NDEF payload capacity in bytes.
    pub max_size: usize,
    /// NDEF read/write mode.
    pub mode: NdefMode,
}

/// Commands sent from JNI / Actor to the TagWorker.
#[allow(dead_code)]
pub(crate) enum TagCommand {
    /// Check NDEF availability on the active RF endpoint.
    CheckNdef(oneshot::Sender<Result<NdefInfo, NfcError>>),
    /// Read NDEF payload from the active RF endpoint.
    ReadNdef(oneshot::Sender<Result<Bytes, NfcError>>),
    /// Write NDEF payload to the active RF endpoint.
    WriteNdef { data: Bytes, reply: oneshot::Sender<Result<(), NfcError>> },
    /// Transceive raw bytes over the active RF endpoint.
    Transceive { data: Bytes, reply: oneshot::Sender<Result<Bytes, NfcError>> },
    /// Check if the active RF endpoint is still present in the field.
    PresenceCheck(oneshot::Sender<Result<bool, NfcError>>),
}

/// Trait implemented by concrete Tag protocol handlers (e.g. T4t, T2t).
pub(crate) trait Endpoint {
    /// Check NDEF availability and return NDEF info.
    async fn check_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<NdefInfo, NfcError>;

    /// Read NDEF payload from the tag.
    async fn read_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<Bytes, NfcError>;

    /// Write NDEF payload to the tag.
    async fn write_ndef(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
        data: Bytes,
    ) -> Result<(), NfcError>;

    /// Transceive raw data bytes to the tag.
    async fn transceive(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
        data: Bytes,
    ) -> Result<Bytes, NfcError>;

    /// Check if the tag is still present in the RF field.
    async fn presence_check(
        &mut self,
        worker_tx: &mpsc::Sender<WorkerCommand>,
    ) -> Result<bool, NfcError>;
}

/// Generic long-lived Tag session worker task.
#[allow(dead_code)]
pub(crate) struct TagWorker<T: Endpoint> {
    tag_cmd_rx: mpsc::Receiver<TagCommand>,
    worker_tx: mpsc::Sender<WorkerCommand>,
    endpoint: T,
}

impl<T: Endpoint> TagWorker<T> {
    /// Creates a new TagWorker with given channels and concrete Endpoint implementation.
    #[allow(dead_code)]
    pub(crate) fn new(
        tag_cmd_rx: mpsc::Receiver<TagCommand>,
        worker_tx: mpsc::Sender<WorkerCommand>,
        endpoint: T,
    ) -> Self {
        Self { tag_cmd_rx, worker_tx, endpoint }
    }

    /// Long-lived event loop executing tag-specific commands.
    #[allow(dead_code)]
    pub(crate) async fn run(&mut self) {
        while let Some(cmd) = self.tag_cmd_rx.recv().await {
            match cmd {
                TagCommand::CheckNdef(reply) => {
                    let result = self.endpoint.check_ndef(&self.worker_tx).await;
                    let _ = reply.send(result);
                }
                TagCommand::ReadNdef(reply) => {
                    let result = self.endpoint.read_ndef(&self.worker_tx).await;
                    let _ = reply.send(result);
                }
                TagCommand::WriteNdef { data, reply } => {
                    let result = self.endpoint.write_ndef(&self.worker_tx, data).await;
                    let _ = reply.send(result);
                }
                TagCommand::Transceive { data, reply } => {
                    let result = self.endpoint.transceive(&self.worker_tx, data).await;
                    let _ = reply.send(result);
                }
                TagCommand::PresenceCheck(reply) => {
                    let result = self.endpoint.presence_check(&self.worker_tx).await;
                    let _ = reply.send(result);
                }
            }
        }
    }
}

/// Creates the appropriate type of TagWorker, spawns a task to run it,
/// and returns the command channel.
pub(crate) fn spawn_tag_worker(
    protocol: RfProtocolType,
    worker_tx: mpsc::Sender<WorkerCommand>,
) -> Option<mpsc::Sender<TagCommand>> {
    let (tx, rx) = mpsc::channel(8);
    match protocol {
        RfProtocolType::IsoDep => {
            let mut worker = TagWorker::new(rx, worker_tx, t4t::T4t::new());
            tokio::spawn(async move {
                worker.run().await;
            });
            Some(tx)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct MockEndpoint {
        check_called: bool,
        read_called: bool,
        write_called: bool,
        transceive_called: bool,
        presence_called: bool,
    }

    impl MockEndpoint {
        fn new() -> Self {
            Self {
                check_called: false,
                read_called: false,
                write_called: false,
                transceive_called: false,
                presence_called: false,
            }
        }
    }

    impl Endpoint for MockEndpoint {
        async fn check_ndef(
            &mut self,
            _worker_tx: &mpsc::Sender<WorkerCommand>,
        ) -> Result<NdefInfo, NfcError> {
            self.check_called = true;
            Ok(NdefInfo { max_size: 1024, mode: NdefMode::ReadOnly })
        }

        async fn read_ndef(
            &mut self,
            _worker_tx: &mpsc::Sender<WorkerCommand>,
        ) -> Result<Bytes, NfcError> {
            self.read_called = true;
            Ok(Bytes::from_static(&[0x12, 0x34]))
        }

        async fn write_ndef(
            &mut self,
            _worker_tx: &mpsc::Sender<WorkerCommand>,
            _data: Bytes,
        ) -> Result<(), NfcError> {
            self.write_called = true;
            Ok(())
        }

        async fn transceive(
            &mut self,
            _worker_tx: &mpsc::Sender<WorkerCommand>,
            data: Bytes,
        ) -> Result<Bytes, NfcError> {
            self.transceive_called = true;
            Ok(data)
        }

        async fn presence_check(
            &mut self,
            _worker_tx: &mpsc::Sender<WorkerCommand>,
        ) -> Result<bool, NfcError> {
            self.presence_called = true;
            Ok(true)
        }
    }

    #[tokio::test]
    async fn test_tag_worker_dispatch_loop() {
        let (tag_cmd_tx, tag_cmd_rx) = mpsc::channel(8);
        let (worker_tx, _worker_rx) = mpsc::channel(8);
        let endpoint = MockEndpoint::new();
        let mut worker = TagWorker::new(tag_cmd_rx, worker_tx, endpoint);

        let handle = tokio::spawn(async move {
            worker.run().await;
            worker.endpoint
        });

        // 1. Test CheckNdef Command
        let (check_tx, check_rx) = oneshot::channel();
        tag_cmd_tx.send(TagCommand::CheckNdef(check_tx)).await.unwrap();
        let info = check_rx.await.unwrap().unwrap();
        assert_eq!(info, NdefInfo { max_size: 1024, mode: NdefMode::ReadOnly });

        // 2. Test ReadNdef Command
        let (read_tx, read_rx) = oneshot::channel();
        tag_cmd_tx.send(TagCommand::ReadNdef(read_tx)).await.unwrap();
        let data = read_rx.await.unwrap().unwrap();
        assert_eq!(data, Bytes::from_static(&[0x12, 0x34]));

        // 3. Test WriteNdef Command
        let (write_tx, write_rx) = oneshot::channel();
        tag_cmd_tx
            .send(TagCommand::WriteNdef {
                data: Bytes::from_static(&[0x56, 0x78]),
                reply: write_tx,
            })
            .await
            .unwrap();
        write_rx.await.unwrap().unwrap();

        // 4. Test Transceive Command
        let (trans_tx, trans_rx) = oneshot::channel();
        let payload = Bytes::from_static(&[0x01, 0x02]);
        tag_cmd_tx
            .send(TagCommand::Transceive { data: payload.clone(), reply: trans_tx })
            .await
            .unwrap();
        let resp = trans_rx.await.unwrap().unwrap();
        assert_eq!(resp, payload);

        // 5. Test PresenceCheck Command
        let (presence_tx, presence_rx) = oneshot::channel();
        tag_cmd_tx.send(TagCommand::PresenceCheck(presence_tx)).await.unwrap();
        assert!(presence_rx.await.unwrap().unwrap());

        drop(tag_cmd_tx);
        let endpoint = handle.await.unwrap();
        assert!(endpoint.check_called);
        assert!(endpoint.read_called);
        assert!(endpoint.write_called);
        assert!(endpoint.transceive_called);
        assert!(endpoint.presence_called);
    }
}
