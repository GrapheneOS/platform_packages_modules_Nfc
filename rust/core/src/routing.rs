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

//! NFC Listen-Mode Routing Manager.
//!
//! This module provides the logical state management for NFC listen-mode routing
//! (AID, Protocol, Technology, and System Code routes). It bridges the gap between
//! Android's JNI configuration rules and the raw NCI backend.
//!
//! Key responsibilities include:
//! * Caching routing rules requested by the framework.
//! * Applying fallback default configurations from `libnfc-nci.conf`.
//! * Enforcing security policies (e.g., Secure NFC power state masking).
//! * Serializing the logical rules into NCI 2.0 `ListenModeRoutingEntry` structures.

use crate::config::Config;
use crate::config::defaults::{ROUTE_DEVICE_HOST, ROUTE_ESE};
use crate::config::keys::{
    DEFAULT_ISODEP_ROUTE, DEFAULT_ROUTE, DEFAULT_SYS_CODE_PWR_STATE, DEFAULT_SYS_CODE_ROUTE,
};
use crate::packets::nci;
use std::collections::HashMap;

/// The AID matching information.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
#[allow(dead_code)]
pub enum AidInfo {
    Exact = 0x00,
    Prefix = 0x10,
    Subset = 0x20,
}

impl From<u8> for AidInfo {
    fn from(value: u8) -> Self {
        match value {
            0x10 => AidInfo::Prefix,
            0x20 => AidInfo::Subset,
            _ => AidInfo::Exact,
        }
    }
}

bitflags::bitflags! {
    /// The allowed power states for a route.
    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    pub struct PowerState: u8 {
        const SWITCH_ON         = 0x01;
        const SWITCH_OFF        = 0x02;
        const BATTERY_OFF       = 0x04;
        const SCREEN_ON_LOCK    = 0x08;
        const SCREEN_OFF_UNLOCK = 0x10;
        const SCREEN_OFF_LOCK   = 0x20;
    }
}

impl PowerState {
    /// Default power state bitmask(0x19) for System Code routing.
    /// Includes: Switched On | Screen On Lock | Screen Off Unlock.
    pub const DEFAULT_SYS_CODE_COMPOUND: Self = Self::from_bits_truncate(
        Self::SWITCH_ON.bits() | Self::SCREEN_ON_LOCK.bits() | Self::SCREEN_OFF_UNLOCK.bits(),
    );

    /// Default power state bitmask(0x3B) for AID routing.
    /// Includes: Switched On/Off | Screen On Lock | Screen Off Unlock/Lock.
    pub const DEFAULT_AID_COMPOUND: Self = Self::from_bits_truncate(
        Self::SWITCH_ON.bits()
            | Self::SWITCH_OFF.bits()
            | Self::SCREEN_ON_LOCK.bits()
            | Self::SCREEN_OFF_UNLOCK.bits()
            | Self::SCREEN_OFF_LOCK.bits(),
    );
}

/// Represents a logical routing destination.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Route {
    /// The Android Device Host (NFCEE ID 0x00)
    DeviceHost,
    /// An embedded Secure Element or UICC with a specific NFCEE ID
    SecureElement(u8),
}

impl From<u8> for Route {
    fn from(id: u8) -> Self {
        if id == ROUTE_DEVICE_HOST { Route::DeviceHost } else { Route::SecureElement(id) }
    }
}

impl From<Route> for u8 {
    fn from(route: Route) -> u8 {
        match route {
            Route::DeviceHost => ROUTE_DEVICE_HOST,
            Route::SecureElement(id) => id,
        }
    }
}

/// Represents a single logical AID routing entry as requested by the JNI/Framework
#[derive(Debug, Clone, PartialEq)]
pub struct AidEntry {
    /// The destination NFCEE ID (or 0x00 for Device Host).
    pub route: Route,
    /// The AID matching information (exact, prefix, subset).
    pub aid_info: AidInfo,
    /// The allowed power states for this route (e.g. Screen On/Locked).
    pub power_state: PowerState,
}

/// The logical representation of all currently configured listen-mode routes.
#[derive(Default, Debug, Clone)]
pub struct RoutingTable {
    /// Maps an AID (as a byte vector) to its JNI routing configuration.
    aid_routes: HashMap<Vec<u8>, AidEntry>,
    // Note: In future phases, we will add System Code and Protocol routes here.
}

/// Manages listen-mode routing rules for technology, protocol, system code, and AIDs.
#[allow(dead_code)]
pub struct RoutingManager {
    /// Current logical routing rules.
    routing_table: RoutingTable,
    /// Default destination for routing (e.g. DH or NFCEE ID).
    default_route: Route,
    /// Default destination for ISO-DEP protocol.
    default_iso_dep_route: Route,
    /// Default destination for FeliCa System Code.
    default_sys_code_route: Route,
    /// Secure NFC mode policy flag.
    secure_nfc_enabled: bool,
    /// Power state used for system code routing.
    default_sys_code_pwr_state: PowerState,
    /// Dynamic override for ISO-DEP protocol route (set by Java layer).
    dynamic_iso_dep_route: Option<Route>,
    /// Dynamic override for Technology A and B routes (set by Java layer).
    dynamic_tech_ab_route: Option<Route>,
    /// Dynamic override for Technology F (FeliCa) route (set by Java layer).
    dynamic_tech_f_route: Option<Route>,
    /// Dynamic override for System Code route (set by Java layer).
    dynamic_sys_code_route: Option<Route>,
}

#[allow(dead_code)]
impl RoutingManager {
    /// Creates a new `RoutingManager` using values parsed from `Config`.
    pub fn new(config: &Config) -> Self {
        // Read JNI fallback defaults from the parsed libnfc-nci.conf.
        let default_route = Route::from(config.get_u8(DEFAULT_ROUTE).unwrap_or(ROUTE_DEVICE_HOST));
        let default_iso_dep_route =
            Route::from(config.get_u8(DEFAULT_ISODEP_ROUTE).unwrap_or(ROUTE_DEVICE_HOST));
        let default_sys_code_route =
            Route::from(config.get_u8(DEFAULT_SYS_CODE_ROUTE).unwrap_or(ROUTE_ESE));
        let default_sys_code_pwr_state = config
            .get_bitflags(DEFAULT_SYS_CODE_PWR_STATE)
            .unwrap_or(PowerState::DEFAULT_SYS_CODE_COMPOUND);

        Self {
            routing_table: RoutingTable::default(),
            default_route,
            default_iso_dep_route,
            default_sys_code_route,
            secure_nfc_enabled: false,
            default_sys_code_pwr_state,
            dynamic_iso_dep_route: None,
            dynamic_tech_ab_route: None,
            dynamic_tech_f_route: None,
            dynamic_sys_code_route: None,
        }
    }

    /// Sets the Secure NFC policy flag.
    pub fn set_nfc_secure(&mut self, enable: bool) {
        self.secure_nfc_enabled = enable;
    }

    /// Adds or updates an AID routing entry.
    pub fn add_aid_routing(
        &mut self,
        aid: Vec<u8>,
        route: Route,
        aid_info: AidInfo,
        power_state: PowerState,
    ) {
        self.routing_table.aid_routes.insert(aid, AidEntry { route, aid_info, power_state });
    }

    /// Removes an AID routing entry if it exists.
    pub fn remove_aid_routing(&mut self, aid: &[u8]) {
        self.routing_table.aid_routes.remove(aid);
    }

    /// Clears all AID routing rules.
    pub fn clear_aid_routing(&mut self) {
        self.routing_table.aid_routes.clear();
    }

    /// Dynamically sets the ISO-DEP protocol route.
    pub fn set_iso_dep_protocol_route(&mut self, route: u8) {
        self.dynamic_iso_dep_route = Some(Route::from(route));
    }

    /// Dynamically sets the Technology A, B, and F routes.
    pub fn set_technology_abf_route(&mut self, route: u8, felica_route: u8) {
        self.dynamic_tech_ab_route = Some(Route::from(route));
        self.dynamic_tech_f_route = Some(Route::from(felica_route));
    }

    /// Dynamically sets the System Code route.
    pub fn set_system_code_route(&mut self, route: u8) {
        self.dynamic_sys_code_route = Some(Route::from(route));
    }

    /// Compiles the logical routing table into a vector of NCI listen-mode routing entries.
    pub fn compile_routing_table(&self) -> Vec<nci::ListenModeRoutingEntry> {
        let mut entries = Vec::new();

        // 1. Add dynamically registered AID routes
        let mut empty_aid_entry = None;
        for (aid, entry) in &self.routing_table.aid_routes {
            if aid.is_empty() {
                empty_aid_entry = Some(entry.clone());
                continue; // Process empty AID after all other AID routes
            }

            let match_shorter_aids = if entry.aid_info == AidInfo::Prefix {
                nci::FeatureFlag::Enabled
            } else {
                nci::FeatureFlag::Disabled
            };

            let match_longer_aids = if entry.aid_info == AidInfo::Subset {
                nci::FeatureFlag::Enabled
            } else {
                nci::FeatureFlag::Disabled
            };

            // Secure NFC masking
            let power_state = if self.secure_nfc_enabled {
                entry.power_state & PowerState::SWITCH_ON
            } else {
                entry.power_state
            };

            let mut value = vec![entry.route.into(), power_state.bits()];
            value.extend_from_slice(aid);

            entries.push(nci::ListenModeRoutingEntry {
                r#type: nci::ListenModeRoutingEntryType::AidBasedRouting,
                match_longer_aids,
                match_shorter_aids,
                routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
                value,
            });
        }

        let get_power_state = |route: Route, secure_nfc_enabled: bool| -> u8 {
            if route == Route::DeviceHost {
                // Device Host does not support Screen Off power states
                if secure_nfc_enabled {
                    PowerState::SWITCH_ON.bits()
                } else {
                    (PowerState::SWITCH_ON | PowerState::SCREEN_ON_LOCK).bits()
                }
            } else {
                if secure_nfc_enabled {
                    PowerState::SWITCH_ON.bits()
                } else {
                    PowerState::DEFAULT_SYS_CODE_COMPOUND.bits()
                }
            }
        };

        // 2. Add Empty AID Route (must be the last AID route)
        if let Some(entry) = empty_aid_entry {
            let power_state = if self.secure_nfc_enabled {
                entry.power_state & PowerState::SWITCH_ON
            } else {
                entry.power_state
            };
            entries.push(nci::ListenModeRoutingEntry {
                r#type: nci::ListenModeRoutingEntryType::AidBasedRouting,
                match_longer_aids: nci::FeatureFlag::Enabled, // Empty AID must have match longer enabled to catch all
                match_shorter_aids: nci::FeatureFlag::Disabled,
                routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
                value: vec![entry.route.into(), power_state.bits()],
            });
        } else {
            let power_state = get_power_state(self.default_route, self.secure_nfc_enabled);
            entries.push(nci::ListenModeRoutingEntry {
                r#type: nci::ListenModeRoutingEntryType::AidBasedRouting,
                match_longer_aids: nci::FeatureFlag::Enabled, // Empty AID must have match longer enabled to catch all
                match_shorter_aids: nci::FeatureFlag::Disabled,
                routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
                value: vec![self.default_route.into(), power_state],
            });
        }

        // 3. Add System Code route
        // Note: The fields dynamic_sys_code_route and dynamic_iso_dep_route must be defined
        // in RoutingManager for this to compile.
        let sys_code_route = self.dynamic_sys_code_route.unwrap_or(self.default_sys_code_route);
        if sys_code_route != Route::DeviceHost {
            // TODO: System Code routing requires specific 2-byte System Code payloads
            // (e.g. from `NFA_EeAddSystemCodeRouting`). Until this is implemented,
            // we omit emitting the route to prevent NCI Semantic Errors.
            log::warn!(
                "System Code routing is not fully implemented; skipping route: {:?}",
                sys_code_route
            );
        }

        // The legacy C++ stack implicitly generates 0x3B for Protocol and Technology routes.
        let proto_tech_power_state = if self.secure_nfc_enabled {
            PowerState::SWITCH_ON.bits()
        } else {
            PowerState::DEFAULT_AID_COMPOUND.bits()
        };

        // 4. Add ISO-DEP protocol route
        let iso_dep_route = self.dynamic_iso_dep_route.unwrap_or(self.default_iso_dep_route);
        entries.push(nci::ListenModeRoutingEntry {
            r#type: nci::ListenModeRoutingEntryType::ProtocolBasedRouting,
            match_longer_aids: nci::FeatureFlag::Disabled,
            match_shorter_aids: nci::FeatureFlag::Disabled,
            routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
            value: vec![
                iso_dep_route.into(),
                proto_tech_power_state,
                u8::from(nci::RfProtocolType::IsoDep),
            ],
        });

        // 5. Add Tech routing
        let tech_ab = self.dynamic_tech_ab_route.unwrap_or(self.default_route);
        for tech_id in [0x00, 0x01] {
            // 0x00: NFC-A, 0x01: NFC-B
            entries.push(nci::ListenModeRoutingEntry {
                r#type: nci::ListenModeRoutingEntryType::TechnologyBasedRouting,
                match_longer_aids: nci::FeatureFlag::Disabled,
                match_shorter_aids: nci::FeatureFlag::Disabled,
                routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
                value: vec![tech_ab.into(), proto_tech_power_state, tech_id],
            });
        }

        /* Temporarily disable Tech F routing until EE_DISCOVER is implemented.
        if let Some(tech_f) = self.dynamic_tech_f_route {
            let tech_f_power_state = get_power_state(tech_f, self.secure_nfc_enabled);
            entries.push(nci::ListenModeRoutingEntry {
                r#type: nci::ListenModeRoutingEntryType::TechnologyBasedRouting,
                match_longer_aids: nci::FeatureFlag::Disabled,
                match_shorter_aids: nci::FeatureFlag::Disabled,
                routing_blocked_for_unsupported_power_modes: nci::FeatureFlag::Disabled,
                value: vec![tech_f.into(), tech_f_power_state, 0x02], // 0x02: NFC-F
            });
        }
        */

        entries
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Config;

    #[test]
    fn test_add_remove_aid_routing() {
        let mut config = Config::default();
        config.insert_unsigned(DEFAULT_ROUTE, 0x00);
        config.insert_unsigned(DEFAULT_ISODEP_ROUTE, 0x00);

        let mut routing_manager = RoutingManager::new(&config);

        // Add AID routing
        routing_manager.add_aid_routing(
            vec![0xA0, 0x00, 0x00, 0x00, 0x03],
            Route::SecureElement(0x02),
            AidInfo::Prefix,
            PowerState::SWITCH_ON,
        );
        let aid_routes = &routing_manager.routing_table.aid_routes;
        assert_eq!(aid_routes.len(), 1);
        assert_eq!(
            aid_routes.get(&[0xA0, 0x00, 0x00, 0x00, 0x03][..]).unwrap().route,
            Route::SecureElement(0x02)
        );

        // Remove AID routing
        routing_manager.remove_aid_routing(&[0xA0, 0x00, 0x00, 0x00, 0x03]);
        assert_eq!(routing_manager.routing_table.aid_routes.len(), 0);
    }

    #[test]
    fn test_compile_routing_table_with_aids() {
        let mut config = Config::default();
        config.insert_unsigned(DEFAULT_ROUTE, 0x01);
        config.insert_unsigned(DEFAULT_ISODEP_ROUTE, 0x02);

        let mut routing_manager = RoutingManager::new(&config);
        routing_manager.set_nfc_secure(true);

        // Add a specific AID route
        routing_manager.add_aid_routing(
            vec![0xA0, 0x00],
            Route::SecureElement(0x03),
            AidInfo::Exact,
            PowerState::DEFAULT_SYS_CODE_COMPOUND, // 0x19
        );
        let entries = routing_manager.compile_routing_table();

        // We expect exactly 5 entries compiled in this order:
        // 1. Specific AID entry
        // 2. Default Catch-All AID entry
        // 3. ISO-DEP entry
        // 4. Technology A entry
        // 5. Technology B entry
        assert_eq!(entries.len(), 5);

        // 1. Specific AID Entry: power state masked down to SWITCH_ON (because secure_nfc_enabled = true)
        assert_eq!(entries[0].r#type, nci::ListenModeRoutingEntryType::AidBasedRouting);
        assert_eq!(entries[0].value, vec![0x03, PowerState::SWITCH_ON.bits(), 0xA0, 0x00]);

        // 2. Default Catch-All AID Entry: Empty AID, power state SWITCH_ON
        assert_eq!(entries[1].r#type, nci::ListenModeRoutingEntryType::AidBasedRouting);
        assert_eq!(entries[1].value, vec![0x01, PowerState::SWITCH_ON.bits()]);

        // 3. ISO-DEP Entry
        assert_eq!(entries[2].r#type, nci::ListenModeRoutingEntryType::ProtocolBasedRouting);
        assert_eq!(
            entries[2].value,
            vec![0x02, PowerState::SWITCH_ON.bits(), nci::RfProtocolType::IsoDep.into()]
        );

        // 4. Tech-A Entry
        assert_eq!(entries[3].r#type, nci::ListenModeRoutingEntryType::TechnologyBasedRouting);
        assert_eq!(entries[3].value, vec![0x01, PowerState::SWITCH_ON.bits(), 0x00]); // 0x00 is Tech-A

        // 5. Tech-B Entry
        assert_eq!(entries[4].r#type, nci::ListenModeRoutingEntryType::TechnologyBasedRouting);
        assert_eq!(entries[4].value, vec![0x01, PowerState::SWITCH_ON.bits(), 0x01]); // 0x01 is Tech-B
    }

    #[test]
    fn test_secure_nfc_power_state_masking() {
        let mut config = Config::default();
        config.insert_unsigned(DEFAULT_ROUTE, 0x00);
        config.insert_unsigned(DEFAULT_ISODEP_ROUTE, 0x02);

        let mut routing_manager = RoutingManager::new(&config);

        // secure_nfc_enabled is false by default.
        // Let's verify the power states when it's false.
        let entries_insecure = routing_manager.compile_routing_table();

        // 4 entries: Catch-All AID, ISO-DEP, Tech-A, Tech-B
        assert_eq!(entries_insecure.len(), 4);

        // 1. Catch-All AID Entry: power state should be (SWITCH_ON | SCREEN_ON_LOCK) since route is DeviceHost (0x00)
        assert_eq!(entries_insecure[0].r#type, nci::ListenModeRoutingEntryType::AidBasedRouting);
        assert_eq!(
            entries_insecure[0].value,
            vec![0x00, (PowerState::SWITCH_ON | PowerState::SCREEN_ON_LOCK).bits()]
        );

        // 2. ISO-DEP Entry: power state should be DEFAULT_AID_COMPOUND since secure_nfc_enabled is false
        assert_eq!(
            entries_insecure[1].r#type,
            nci::ListenModeRoutingEntryType::ProtocolBasedRouting
        );
        assert_eq!(
            entries_insecure[1].value,
            vec![0x02, PowerState::DEFAULT_AID_COMPOUND.bits(), nci::RfProtocolType::IsoDep.into()]
        );

        // Now turn ON secure NFC
        routing_manager.set_nfc_secure(true);
        let entries_secure = routing_manager.compile_routing_table();

        // 4 entries: Catch-All AID, ISO-DEP, Tech-A, Tech-B
        assert_eq!(entries_secure.len(), 4);

        // 1. Catch-All AID Entry: power state should be just SWITCH_ON
        assert_eq!(entries_secure[0].value, vec![0x00, PowerState::SWITCH_ON.bits()]);

        // 2. ISO-DEP Entry: power state should be just SWITCH_ON
        assert_eq!(
            entries_secure[1].value,
            vec![0x02, PowerState::SWITCH_ON.bits(), nci::RfProtocolType::IsoDep.into()]
        );
    }
}
