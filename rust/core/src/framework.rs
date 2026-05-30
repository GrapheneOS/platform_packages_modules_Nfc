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

//! Support for relaying events to the framework

use crate::packets::nci::RfFieldStatus;
use tokio::sync::mpsc;

/// Callbacks implemented by JNI to notify Java framework of events.
#[cfg_attr(test, mockall::automock)]
pub trait Callbacks {
    /// Notifies JNI that RF field has changed.
    fn notify_rf_field_activated(&self);
    /// Notifies JNI that RF field has deactivated.
    fn notify_rf_field_deactivated(&self);
}

/// Events sent from Stack Actor to Framework Notifier.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Event {
    /// RF Field change notification.
    RfFieldChanged {
        /// Current field status.
        status: RfFieldStatus,
    },
}

/// Relays events from Stack Actor to Java Framework.
pub(crate) struct Notifier<C: Callbacks> {
    callbacks: C,
    event_rx: mpsc::UnboundedReceiver<Event>,
}

impl<C: Callbacks> Notifier<C> {
    pub fn new(callbacks: C, event_rx: mpsc::UnboundedReceiver<Event>) -> Self {
        Self { callbacks, event_rx }
    }

    /// Runs the notifier loop, processing events until the channel is closed.
    ///
    /// Note: To terminate the loop during shutdown, the sender side must be dropped.
    pub fn run(mut self) {
        while let Some(event) = self.event_rx.blocking_recv() {
            self.handle_event(event);
        }
    }

    fn handle_event(&mut self, event: Event) {
        match event {
            Event::RfFieldChanged { status } => match status {
                RfFieldStatus::FieldDetected => self.callbacks.notify_rf_field_activated(),
                RfFieldStatus::NoFieldDetected => self.callbacks.notify_rf_field_deactivated(),
            },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn test_rf_field_changed() {
        let mut mock = MockCallbacks::new();
        mock.expect_notify_rf_field_activated().times(1).return_const(());
        mock.expect_notify_rf_field_deactivated().times(1).return_const(());

        let (event_tx, event_rx) = mpsc::unbounded_channel();
        let notifier = Notifier::new(mock, event_rx);

        let handle = tokio::task::spawn_blocking(move || notifier.run());

        event_tx
            .send(Event::RfFieldChanged { status: RfFieldStatus::FieldDetected })
            .expect("Failed to send FieldDetected");
        event_tx
            .send(Event::RfFieldChanged { status: RfFieldStatus::NoFieldDetected })
            .expect("Failed to send NoFieldDetected");

        drop(event_tx); // Stop notifier
        handle.await.expect("Notifier task panicked");
    }
}
