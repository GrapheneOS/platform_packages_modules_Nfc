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
use crate::config::defaults::*;
use crate::config::keys::*;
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
    pub const DEFAULT_SYS_CODE_COMPOUND: Self =
        Self::union(Self::SWITCH_ON, Self::union(Self::SCREEN_ON_LOCK, Self::SCREEN_OFF_UNLOCK));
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
}

#[allow(dead_code)]
impl RoutingManager {
    /// Creates a new `RoutingManager` using values parsed from `Config`.
    pub fn new(config: &Config) -> Self {
        // Read JNI fallback defaults from the parsed libnfc-nci.conf.
        let default_route = Route::from(config.get_u8(NAME_DEFAULT_ROUTE, ROUTE_DEVICE_HOST));
        let default_iso_dep_route =
            Route::from(config.get_u8(NAME_DEFAULT_ISODEP_ROUTE, ROUTE_DEVICE_HOST));
        let default_sys_code_route =
            Route::from(config.get_u8(NAME_DEFAULT_SYS_CODE_ROUTE, ROUTE_ESE));
        let default_sys_code_pwr_state =
            PowerState::from_bits_truncate(config.get_u8(
                NAME_DEFAULT_SYS_CODE_PWR_STATE,
                PowerState::DEFAULT_SYS_CODE_COMPOUND.bits(),
            ));

        Self {
            routing_table: RoutingTable::default(),
            default_route,
            default_iso_dep_route,
            default_sys_code_route,
            secure_nfc_enabled: false,
            default_sys_code_pwr_state,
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
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::Config;

    #[test]
    fn test_add_remove_aid_routing() {
        let mut config = Config::default();
        config.insert_unsigned(NAME_DEFAULT_ROUTE, 0x00);
        config.insert_unsigned(NAME_DEFAULT_ISODEP_ROUTE, 0x00);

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
}
