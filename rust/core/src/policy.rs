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

//! Framework-owned NFC policy cached by the Rust stack.

/// Java framework policy that should be applied when discovery/routing is enabled.
#[derive(Debug, Default)]
pub(crate) struct FrameworkPolicy {
    screen_state: Option<ScreenStatePolicy>,
    discovery_tech: Option<DiscoveryTechPolicy>,
    nfc_secure: bool,
}

#[derive(Debug)]
struct ScreenStatePolicy {
    screen_state_mask: i32,
    always_poll: bool,
}

#[derive(Debug)]
struct DiscoveryTechPolicy {
    poll_tech: i32,
    listen_tech: i32,
}

impl FrameworkPolicy {
    pub(crate) fn set_screen_state(&mut self, screen_state_mask: i32, always_poll: bool) {
        self.screen_state = Some(ScreenStatePolicy { screen_state_mask, always_poll });
    }

    pub(crate) fn set_discovery_tech(&mut self, poll_tech: i32, listen_tech: i32) {
        self.discovery_tech = Some(DiscoveryTechPolicy { poll_tech, listen_tech });
    }

    pub(crate) fn reset_discovery_tech(&mut self) {
        self.discovery_tech = None;
    }

    pub(crate) fn set_nfc_secure(&mut self, enable: bool) {
        self.nfc_secure = enable;
    }

    pub(crate) fn describe(&self) -> String {
        let screen_state = self
            .screen_state
            .as_ref()
            .map(|policy| {
                format!(
                    "screen_state_mask={} always_poll={}",
                    policy.screen_state_mask, policy.always_poll
                )
            })
            .unwrap_or_else(|| "unset".to_string());

        let discovery_tech = self
            .discovery_tech
            .as_ref()
            .map(|policy| {
                format!("poll_tech={} listen_tech={}", policy.poll_tech, policy.listen_tech)
            })
            .unwrap_or_else(|| "unset".to_string());

        format!(
            "screen_state=({}), discovery_tech=({}), nfc_secure={}",
            screen_state, discovery_tech, self.nfc_secure
        )
    }
}
