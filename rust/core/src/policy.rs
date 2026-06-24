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
pub(crate) struct DiscoveryTechPolicy {
    pub(crate) poll_tech: i32,
    pub(crate) listen_tech: i32,
}

impl FrameworkPolicy {
    pub(crate) fn set_screen_state(&mut self, screen_state_mask: i32, always_poll: bool) {
        self.screen_state = Some(ScreenStatePolicy { screen_state_mask, always_poll });
    }

    pub(crate) fn set_discovery_tech(&mut self, poll_tech: i32, listen_tech: i32) {
        self.discovery_tech = Some(DiscoveryTechPolicy { poll_tech, listen_tech });
    }

    pub(crate) fn discovery_tech(&self) -> Option<&DiscoveryTechPolicy> {
        self.discovery_tech.as_ref()
    }

    pub(crate) fn reset_discovery_tech(&mut self) {
        self.discovery_tech = None;
    }

    pub(crate) fn set_nfc_secure(&mut self, enable: bool) {
        self.nfc_secure = enable;
    }

    pub(crate) fn describe(&self) -> String {
        let screen_state = match &self.screen_state {
            Some(p) => {
                format!("screen_state_mask={} always_poll={}", p.screen_state_mask, p.always_poll)
            }
            None => "unset".to_string(),
        };

        let discovery_tech = match &self.discovery_tech {
            Some(p) => format!("poll_tech={} listen_tech={}", p.poll_tech, p.listen_tech),
            None => "unset".to_string(),
        };

        format!(
            "screen_state=({}), discovery_tech=({}), nfc_secure={}",
            screen_state, discovery_tech, self.nfc_secure
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_default_policy() {
        let policy = FrameworkPolicy::default();
        assert!(policy.screen_state.is_none());
        assert!(policy.discovery_tech.is_none());
        assert!(!policy.nfc_secure);
        assert_eq!(
            policy.describe(),
            "screen_state=(unset), discovery_tech=(unset), nfc_secure=false"
        );
    }

    #[test]
    fn test_set_screen_state() {
        let mut policy = FrameworkPolicy::default();
        policy.set_screen_state(3, /* always_poll= */ true);
        assert!(policy.screen_state.is_some());
        assert_eq!(
            policy.describe(),
            "screen_state=(screen_state_mask=3 always_poll=true), discovery_tech=(unset), nfc_secure=false"
        );
    }

    #[test]
    fn test_set_discovery_tech() {
        let mut policy = FrameworkPolicy::default();
        policy.set_discovery_tech(/* poll_tech= */ 1, /* listen_tech= */ 2);
        assert!(policy.discovery_tech.is_some());
        assert_eq!(
            policy.describe(),
            "screen_state=(unset), discovery_tech=(poll_tech=1 listen_tech=2), nfc_secure=false"
        );
    }

    #[test]
    fn test_reset_discovery_tech() {
        let mut policy = FrameworkPolicy::default();
        policy.set_discovery_tech(1, 2);
        policy.reset_discovery_tech();
        assert!(policy.discovery_tech.is_none());
    }

    #[test]
    fn test_set_nfc_secure() {
        let mut policy = FrameworkPolicy::default();
        policy.set_nfc_secure(true);
        assert!(policy.nfc_secure);
        assert_eq!(
            policy.describe(),
            "screen_state=(unset), discovery_tech=(unset), nfc_secure=true"
        );
    }
}
