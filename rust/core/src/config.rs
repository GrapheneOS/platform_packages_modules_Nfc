//! Config handling for the libnfc-nci.conf format
//!
//! As this needs to use legacy configs and for a time be compatible with the existing stack, we
//! cannot change it for the moment.
//!
//! * Comments start with '#'
//! * Lines which contain only whitespace are legal
//! * All other lines must be of the format
//!   `(optional-whitespace)key(o-w)=(o-w)value(o-w)`
//! * Keys are treated as strings, and are unquoted
//! * Values are one of:
//!   * A quoted string - the contents are *not* treated as escaped. May not be 0-length.
//!   * A braced sequence of hex bytes `{fe:ab:10}`. May not be 0-length.
//!   * An integer, with an optional 0x prefix for hexadecimal treament.
//! * Keys may not be defined multiple times in a config file.

use android_hardware_nfc::aidl::android::hardware::nfc::INfc::INfcAsync;
use binder_tokio::Tokio;
use bitflags::{Flags, bitflags};
use std::collections::HashMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::str::FromStr;
use thiserror::Error;

/// Configuration keys for `libnfc-nci.conf`
pub mod keys {
    /// Default route destination
    pub const DEFAULT_ROUTE: &str = "DEFAULT_ROUTE";
    /// Default ISO-DEP (ISO 14443-4) route destination
    pub const DEFAULT_ISODEP_ROUTE: &str = "DEFAULT_ISODEP_ROUTE";
    /// Default off-host route destination
    pub const DEFAULT_OFFHOST_ROUTE: &str = "DEFAULT_OFFHOST_ROUTE";
    /// Default NFC-F route destination
    pub const DEFAULT_NFCF_ROUTE: &str = "DEFAULT_NFCF_ROUTE";
    /// Default System Code route destination
    pub const DEFAULT_SYS_CODE_ROUTE: &str = "DEFAULT_SYS_CODE_ROUTE";
    /// Default System Code power state
    pub const DEFAULT_SYS_CODE_PWR_STATE: &str = "DEFAULT_SYS_CODE_PWR_STATE";
    /// UICC off-host route name
    pub const OFFHOST_ROUTE_UICC: &str = "OFFHOST_ROUTE_UICC";
    /// eSE off-host route name
    pub const OFFHOST_ROUTE_ESE: &str = "OFFHOST_ROUTE_ESE";
    /// AID matching mode
    pub const AID_MATCHING_MODE: &str = "AID_MATCHING_MODE";
    /// eUICC MEP mode
    pub const EUICC_MEP_MODE: &str = "EUICC_MEP_MODE";
    /// Forces host to only listen to the given technologies.
    pub const HOST_LISTEN_TECH_MASK: &str = "HOST_LISTEN_TECH_MASK";
}

/// Default fallback values for configuration keys
pub mod defaults {
    /// Route destination for the Device Host (Android AP)
    pub const ROUTE_DEVICE_HOST: u8 = 0x00;
    /// Typical Route destination for the embedded Secure Element (eSE)
    pub const ROUTE_ESE: u8 = 0xC0;
}

bitflags! {
    /// Type for the `HOST_LISTEN_TECH_MASK` config value.
    #[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
    pub struct NfaTechnologyMask: u32 {
        /// NFC Technology A.
        const A = 0x01;
        /// NFC Technology B.
        const B = 0x02;
        /// NFC Technology F, FeliCa.
        const F = 0x04;
        /// TECHNOLOGY_MASK_V in NCI2.0 and TECHNOLOGY_MASK_15693 proprietary in NCI1.0.
        const V = 0x08;
        /// Proprietary Technology.
        const B_PRIME = 0x10;
        /// Proprietary Technology.
        const KOVIO = 0x20;
        /// NFC Technology A active mode.
        const A_ACTIVE = 0x40;
        /// NFC Technology F active mode.
        const F_ACTIVE = 0x80;
    }
}

#[derive(Error, Debug)]
/// Config parsing errors
pub enum Error {
    /// A configuration line had an =, but nothing on the lhs
    #[error("Empty string is not a valid key")]
    NoKey,
    /// A value (the rhs of an assignment) didn't parse or was forbidden
    #[error("Value doesn't parse or is forbidden")]
    BadValue,
    /// A configuration line had multiple '='
    #[error("Multiple '=' separators in the line")]
    MultiSep,
    /// A key was defined multiple times in the same config
    #[error("Duplicate key found: {0}")]
    DuplicateKey(String),
    /// IO error while reading the config
    #[error(transparent)]
    Io(#[from] io::Error),
}

/// Configured value for a config key
#[derive(Eq, PartialEq, Debug, Clone)]
pub enum Value {
    /// String config value
    String(String),
    /// Byte array config value
    Bytes(Vec<u8>),
    /// Unsigned integer config value
    Unsigned(usize),
}

/// Parse an unsigned integer, using hex if prefixed with 0x
fn parse_usize(s: &str) -> Result<usize, Error> {
    (if let Some(s) = s.strip_prefix("0x") { usize::from_str_radix(s, 16) } else { s.parse() })
        .map_err(|_| Error::BadValue)
}

impl FromStr for Value {
    type Err = Error;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        if s.starts_with('"') {
            let inner = s
                .strip_prefix('"')
                .ok_or(Error::BadValue)?
                .strip_suffix('"')
                .ok_or(Error::BadValue)?;
            // 0-length strings are disallowed
            if inner.is_empty() {
                return Err(Error::BadValue);
            }
            Ok(Value::String(inner.to_owned()))
        } else if s.starts_with('{') {
            let inner = s
                .strip_prefix('{')
                .ok_or(Error::BadValue)?
                .strip_suffix('}')
                .ok_or(Error::BadValue)?;
            let bytes = inner
                .split(':')
                .map(|chunk| u8::from_str_radix(chunk, 16).map_err(|_| Error::BadValue))
                .collect::<Result<Vec<u8>, Error>>()?;
            // 0-length arrays are disallowed
            if bytes.is_empty() {
                return Err(Error::BadValue);
            }
            Ok(Value::Bytes(bytes))
        } else {
            Ok(Value::Unsigned(parse_usize(s)?))
        }
    }
}

/// Parsed NFC Configuration Information
#[derive(Debug, Default, Clone)]
pub struct Config {
    configs: HashMap<String, Value>,
}

const SEARCH_PATHS: &[&str] = &[
    "/product/etc/",
    "/odm/etc/",
    "/vendor/etc/",
    "/system_ext/etc/",
    "/etc/",
    "/apex/com.android.nfcservices/etc/",
];

const PATH_NCI_UPDATE_CONF: &str = "/data/vendor/nfc/libnfc-nci-update.conf";

fn search_config_path(file_name: &str, search_paths: &[&str]) -> Option<PathBuf> {
    if file_name.is_empty() {
        return None;
    }
    for path in search_paths {
        let mut full_path = PathBuf::from(path);
        full_path.push(file_name);
        if full_path.is_file() {
            return Some(full_path);
        }
    }
    None
}

fn find_config_path(
    get_prop: impl Fn(&str) -> Option<String>,
    search_paths: &[&str],
) -> Option<PathBuf> {
    if let Some(prop_file_name) = get_prop("persist.nfc_cfg.config_file_name") {
        if let Some(path) = search_config_path(&prop_file_name, search_paths) {
            return Some(path);
        }
    }

    if let Some(sku) = get_prop("ro.boot.product.hardware.sku") {
        let sku_file_name = format!("libnfc-nci-{}.conf", sku);
        if let Some(path) = search_config_path(&sku_file_name, search_paths) {
            return Some(path);
        }
    }

    search_config_path("libnfc-nci.conf", search_paths)
}

impl Config {
    /// Parse configuration from bespoke nfc-nci.conf compatible format
    pub fn parse_lines(input: impl io::BufRead) -> Result<Self, Error> {
        let mut configs = HashMap::new();
        for line in input.lines() {
            let line = line?;
            let line = line.trim();
            // Skip comments and empty lines
            if line.starts_with('#') || line.is_empty() {
                continue;
            }
            let mut pieces = line.split('=');
            let Some(key_chunk) = pieces.next() else {
                return Err(Error::NoKey);
            };
            let key = key_chunk.trim();
            let Some(val_chunk) = pieces.next() else {
                return Err(Error::BadValue);
            };
            if pieces.next().is_some() {
                return Err(Error::MultiSep);
            }
            if configs.insert(key.to_string(), Value::from_str(val_chunk.trim())?).is_some() {
                return Err(Error::DuplicateKey(key.to_string()));
            }
        }

        Ok(Self { configs })
    }

    /// Loads the configuration following the procedure in libnfc-nci
    pub async fn load(hal: &dyn INfcAsync<Tokio>) -> Self {
        #[cfg(target_os = "android")]
        let get_prop =
            |name: &str| rustutils::android::system_properties::read(name).ok().flatten();
        #[cfg(not(target_os = "android"))]
        let get_prop = |_name: &str| None;

        let mut config = Self::load_with_props(get_prop, SEARCH_PATHS, PATH_NCI_UPDATE_CONF);
        config.apply_vendor_config(hal).await;
        config
    }

    async fn apply_vendor_config(&mut self, hal: &dyn INfcAsync<Tokio>) {
        use android_hardware_nfc::aidl::android::hardware::nfc::PresenceCheckAlgorithm::PresenceCheckAlgorithm;

        if let Ok(vendor_config) = hal.getConfig().await {
            let nfa_prop_cfg = vec![
                vendor_config.nfaProprietaryCfg.protocol18092Active as u8,
                vendor_config.nfaProprietaryCfg.protocolBPrime as u8,
                vendor_config.nfaProprietaryCfg.protocolDual as u8,
                vendor_config.nfaProprietaryCfg.protocol15693 as u8,
                vendor_config.nfaProprietaryCfg.protocolKovio as u8,
                vendor_config.nfaProprietaryCfg.protocolMifare as u8,
                vendor_config.nfaProprietaryCfg.discoveryPollKovio as u8,
                vendor_config.nfaProprietaryCfg.discoveryPollBPrime as u8,
                vendor_config.nfaProprietaryCfg.discoveryListenBPrime as u8,
            ];
            self.insert_bytes("NFA_PROPRIETARY_CFG", nfa_prop_cfg);

            self.insert_unsigned(
                "NFA_POLL_BAIL_OUT_MODE",
                if vendor_config.nfaPollBailOutMode { 1 } else { 0 },
            );

            if !vendor_config.offHostRouteUicc.is_empty() {
                self.insert_bytes("OFFHOST_ROUTE_UICC", vendor_config.offHostRouteUicc.clone());
            }

            if !vendor_config.offHostRouteEse.is_empty() {
                self.insert_bytes("OFFHOST_ROUTE_ESE", vendor_config.offHostRouteEse.clone());
            }

            self.insert_unsigned(
                "DEFAULT_OFFHOST_ROUTE",
                // mimic the C++ treatment of negative values, even though we don't expect them to occur
                vendor_config.defaultOffHostRoute as u8 as usize,
            );

            self.insert_unsigned("DEFAULT_ROUTE", vendor_config.defaultRoute as u8 as usize);

            self.insert_unsigned(
                "DEFAULT_NFCF_ROUTE",
                vendor_config.defaultOffHostRouteFelica as u8 as usize,
            );

            self.insert_unsigned(
                "DEFAULT_ISODEP_ROUTE",
                vendor_config.defaultIsoDepRoute as u8 as usize,
            );

            self.insert_unsigned(
                "DEFAULT_SYS_CODE_ROUTE",
                vendor_config.defaultSystemCodeRoute as u8 as usize,
            );

            self.insert_unsigned(
                "DEFAULT_SYS_CODE_PWR_STATE",
                vendor_config.defaultSystemCodePowerState as u8 as usize,
            );

            self.insert_unsigned(
                "OFF_HOST_SIM_PIPE_ID",
                vendor_config.offHostSIMPipeId as u8 as usize,
            );

            self.insert_unsigned(
                "OFF_HOST_ESE_PIPE_ID",
                vendor_config.offHostESEPipeId as u8 as usize,
            );

            self.insert_unsigned(
                "T4T_NFCEE_ENABLE",
                if vendor_config.t4tNfceeEnable { 1 } else { 0 },
            );

            if !vendor_config.offHostSimPipeIds.is_empty() {
                self.insert_bytes("OFF_HOST_SIM_PIPE_IDS", vendor_config.offHostSimPipeIds.clone());
            }

            self.insert_unsigned(
                "ISO_DEP_MAX_TRANSCEIVE",
                vendor_config.maxIsoDepTransceiveLength as usize,
            );

            if !vendor_config.hostAllowlist.is_empty() {
                self.insert_bytes("DEVICE_HOST_ALLOW_LIST", vendor_config.hostAllowlist.clone());
            }

            if vendor_config.presenceCheckAlgorithm == PresenceCheckAlgorithm::ISO_DEP_NAK {
                self.insert_unsigned(
                    "PRESENCE_CHECK_ALGORITHM",
                    0x00, // NFA_RW_PRES_CHK_ISO_DEP_NAK
                );
            } else {
                self.insert_unsigned(
                    "PRESENCE_CHECK_ALGORITHM",
                    vendor_config.presenceCheckAlgorithm.0 as usize,
                );
            }
        }
    }
    fn load_with_props(
        get_prop: impl Fn(&str) -> Option<String>,
        search_paths: &[&str],
        update_conf_path: &str,
    ) -> Self {
        let mut config = Self::default();
        if let Some(config_path) = find_config_path(get_prop, search_paths) {
            if let Ok(file) = fs::File::open(config_path) {
                if let Ok(c) = Config::parse_lines(io::BufReader::new(file)) {
                    config = c;
                }
            }
        }

        if Path::new(update_conf_path).is_file() {
            if let Ok(file) = fs::File::open(update_conf_path) {
                if let Ok(update_config) = Config::parse_lines(io::BufReader::new(file)) {
                    config.extend(update_config);
                }
            }
        }

        config
    }

    /// Merges another Config into this one, overwriting existing keys.
    /// Keys from `other` that do not exist in this config are ignored.
    pub fn extend(&mut self, other: Config) {
        for (key, value) in other.configs {
            if let Some(existing_value) = self.configs.get_mut(&key) {
                *existing_value = value;
            }
        }
    }

    /// Fetches a config value if present
    pub fn get(&self, key: &str) -> Option<&Value> {
        self.configs.get(key)
    }

    /// Fetches a config value as u32, or `None` if it is not present or the wrong type.
    pub fn get_u32(&self, key: &str) -> Option<u32> {
        self.get(key).and_then(|v| match v {
            Value::Unsigned(u) => Some(*u as u32),
            _ => None,
        })
    }

    /// Fetches a config value as u8.
    ///
    /// Return `None` if it is not present, the wrong type or to large.
    pub fn get_u8(&self, key: &str) -> Option<u8> {
        self.get(key).and_then(|v| match v {
            Value::Unsigned(u) => (*u).try_into().ok(),
            _ => None,
        })
    }

    /// Fetches an unsigned config value, then converts it to the given bitflags type.
    ///
    /// Returns `None` if the value is not present, the wrong type, or too big.
    pub fn get_bitflags<T: Flags<Bits = B>, B: TryFrom<usize>>(&self, key: &str) -> Option<T> {
        let Value::Unsigned(value) = self.get(key)? else {
            return None;
        };
        let bits = (*value).try_into().ok()?;
        Some(T::from_bits_retain(bits))
    }

    /// Fetches a config value as bytes
    pub fn get_bytes(&self, key: &str) -> Option<&[u8]> {
        self.get(key).and_then(|v| match v {
            Value::Bytes(b) => Some(b.as_slice()),
            _ => None,
        })
    }

    /// Returns true if the key exists
    pub fn contains_key(&self, key: &str) -> bool {
        self.configs.contains_key(key)
    }

    /// Returns true if the key exists and is non-zero (for unsigned)
    pub fn is_set(&self, key: &str) -> bool {
        self.get(key)
            .map(|v| match v {
                Value::Unsigned(u) => *u != 0,
                _ => true,
            })
            .unwrap_or(false)
    }

    /// Insert a string value
    pub fn insert_string<S: Into<String>>(&mut self, key: S, val: String) {
        self.configs.insert(key.into(), Value::String(val));
    }

    /// Insert a bytes value
    pub fn insert_bytes<S: Into<String>>(&mut self, key: S, val: Vec<u8>) {
        self.configs.insert(key.into(), Value::Bytes(val));
    }

    /// Insert an unsigned value
    pub fn insert_unsigned<S: Into<String>>(&mut self, key: S, val: usize) {
        self.configs.insert(key.into(), Value::Unsigned(val));
    }
}

#[cfg(test)]
mod test {
    use super::*;
    use bitflags::bitflags;
    use std::fs;
    use std::io::BufReader;
    use tempfile::tempdir;

    #[test]
    fn comprehensive_smoke() {
        let sample = r#"
# Comment

UNSIGNED_BASIC=0
STRING_BASIC="basic"
UNSIGNED_HEX=0x10
ARRAY_BASIC={fF:Fe}
"#;
        let input = BufReader::new(sample.as_bytes());
        let config = Config::parse_lines(input).expect("Config should parse");
        assert_eq!(config.get("UNSIGNED_BASIC"), Some(&Value::Unsigned(0)));
        assert_eq!(config.get("STRING_BASIC"), Some(&Value::String("basic".to_string())));
        assert_eq!(config.get("UNSIGNED_HEX"), Some(&Value::Unsigned(0x10)));
        assert_eq!(config.get("ARRAY_BASIC"), Some(&Value::Bytes(vec![0xff, 0xfe])));
    }

    #[test]
    fn whitespace_handling() {
        let sample = "  KEY  =  0x01  \n  OTHER_KEY  =  \"val\"  ";
        let input = BufReader::new(sample.as_bytes());
        let config = Config::parse_lines(input).expect("Config should parse");
        assert_eq!(config.get("KEY"), Some(&Value::Unsigned(1)));
        assert_eq!(config.get("OTHER_KEY"), Some(&Value::String("val".to_string())));
    }

    #[test]
    fn duplicate_key() {
        let sample = "KEY=1\nKEY=2";
        let input = BufReader::new(sample.as_bytes());
        let result = Config::parse_lines(input);
        match result {
            Err(Error::DuplicateKey(k)) => assert_eq!(k, "KEY"),
            _ => panic!("Expected DuplicateKey error, got {:?}", result),
        }
    }

    #[test]
    fn multi_sep() {
        let sample = "KEY=1=2";
        let input = BufReader::new(sample.as_bytes());
        let result = Config::parse_lines(input);
        assert!(matches!(result, Err(Error::MultiSep)));
    }

    #[test]
    fn bad_values() {
        let cases = vec![
            "KEY=not_a_number",
            "KEY=\"missing_end_quote",
            "KEY={invalid_hex}",
            "KEY={01:02:not_hex}",
            "KEY=\"\"", // Empty string disallowed
            "KEY={}",   // Empty array disallowed
            "KEY=0xG1", // Bad hex
            "KEY=",     // Missing value
        ];
        for case in cases {
            let input = BufReader::new(case.as_bytes());
            let result = Config::parse_lines(input);
            assert!(
                matches!(result, Err(Error::BadValue)),
                "Case '{}' should have failed with BadValue, got {:?}",
                case,
                result
            );
        }
    }

    #[test]
    fn empty_lines_and_comments() {
        let sample = "\n\n# Comment\n  # Indented comment\n\nKEY=1\n\n";
        let input = BufReader::new(sample.as_bytes());
        let config = Config::parse_lines(input).expect("Config should parse");
        assert_eq!(config.get("KEY"), Some(&Value::Unsigned(1)));
    }

    #[test]
    fn large_unsigned() {
        let sample = format!("MAX_USIZE={}", usize::MAX);
        let input = BufReader::new(sample.as_bytes());
        let config = Config::parse_lines(input);
        if usize::BITS == 64 {
            let config = config.expect("Should parse large hex");
            assert_eq!(config.get("MAX_USIZE"), Some(&Value::Unsigned(usize::MAX)));
        }
    }

    #[test]
    fn numeric() {
        let config =
            Config::parse_lines("BIG=1234\nSMALL=42\n".as_bytes()).expect("Config should parse");

        assert_eq!(config.get_u32("BIG"), Some(1234));
        assert_eq!(config.get_u32("SMALL"), Some(42));

        assert_eq!(config.get_u8("BIG"), None);
        assert_eq!(config.get_u8("SMALL"), Some(42));
    }

    #[test]
    fn parse_bitflags() {
        bitflags! {
            #[derive(Clone, Copy, Debug, Eq, PartialEq)]
            struct TestFlags: u8 {
                const FOO = 0x01;
                const BAR = 0x02;
            }
        }

        let config = Config::parse_lines(
            "FOO=0x01\nBAR=2\nBOTH=3\nEXTRA=6\nBIG=0x101\nWRONG_TYPE=\"string\"\n".as_bytes(),
        )
        .expect("Config should parse");

        assert_eq!(config.get_bitflags("FOO"), Some(TestFlags::FOO));
        assert_eq!(config.get_bitflags("BAR"), Some(TestFlags::BAR));
        assert_eq!(config.get_bitflags("BOTH"), Some(TestFlags::FOO | TestFlags::BAR));
        assert_eq!(
            config.get_bitflags("EXTRA"),
            Some(TestFlags::BAR | TestFlags::from_bits_retain(4))
        );
        assert_eq!(config.get_bitflags::<TestFlags, _>("BIG"), None);
        assert_eq!(config.get_bitflags::<TestFlags, _>("WRONG_TYPE"), None);
        assert_eq!(config.get_bitflags::<TestFlags, _>("ANOTHER"), None);
    }

    #[test]
    fn contains() {
        let config =
            Config::parse_lines("FOO=1\nBAR=\"s\"\n".as_bytes()).expect("Config should parse");
        assert!(config.contains_key("FOO"));
        assert!(config.contains_key("BAR"));
        assert!(!config.contains_key("BAZ"));
    }

    #[test]
    fn boolean() {
        let config = Config::parse_lines("ZERO=0\nONE=1\nTWO=2\nS=\"s\"\n".as_bytes())
            .expect("Config should parse");
        assert!(!config.is_set("ZERO"));
        assert!(config.is_set("ONE"));
        assert!(config.is_set("TWO"));
        assert!(config.is_set("S"));
        assert!(!config.is_set("OTHER"));
    }

    #[test]
    fn test_search_config_path() {
        let dir = tempdir().unwrap();
        let file_path = dir.path().join("test.conf");
        fs::write(&file_path, "KEY=1").unwrap();

        let search_paths = vec![dir.path().to_str().unwrap()];
        assert_eq!(search_config_path("test.conf", &search_paths), Some(file_path));
        assert_eq!(search_config_path("non_existent.conf", &search_paths), None);
    }

    #[test]
    fn test_find_config_path() {
        let dir = tempdir().unwrap();
        let default_path = dir.path().join("libnfc-nci.conf");
        let sku_path = dir.path().join("libnfc-nci-SKU1.conf");
        let prop_path = dir.path().join("custom.conf");

        fs::write(&default_path, "DEFAULT=1").unwrap();
        fs::write(&sku_path, "SKU=1").unwrap();
        fs::write(&prop_path, "PROP=1").unwrap();

        let search_paths = vec![dir.path().to_str().unwrap()];

        // 1. Property priority
        let get_prop = |name: &str| match name {
            "persist.nfc_cfg.config_file_name" => Some("custom.conf".to_string()),
            "ro.boot.product.hardware.sku" => Some("SKU1".to_string()),
            _ => None,
        };
        assert_eq!(find_config_path(get_prop, &search_paths), Some(prop_path.clone()));

        // 2. SKU priority (when prop is missing)
        let get_prop = |name: &str| match name {
            "persist.nfc_cfg.config_file_name" => None,
            "ro.boot.product.hardware.sku" => Some("SKU1".to_string()),
            _ => None,
        };
        assert_eq!(find_config_path(get_prop, &search_paths), Some(sku_path.clone()));

        // 3. Default (when both are missing)
        let get_prop = |_name: &str| None;
        assert_eq!(find_config_path(get_prop, &search_paths), Some(default_path.clone()));

        // 4. Default (when SKU doesn't match any file)
        let get_prop = |name: &str| match name {
            "persist.nfc_cfg.config_file_name" => None,
            "ro.boot.product.hardware.sku" => Some("SKU2".to_string()),
            _ => None,
        };
        assert_eq!(find_config_path(get_prop, &search_paths), Some(default_path.clone()));
    }

    #[test]
    fn test_load_with_props() {
        let dir = tempdir().unwrap();
        let config_path = dir.path().join("libnfc-nci.conf");
        let update_path = dir.path().join("update.conf");

        fs::write(&config_path, "KEY1=1\nKEY2=2").unwrap();
        fs::write(&update_path, "KEY2=20\nKEY3=30").unwrap();

        let search_paths = vec![dir.path().to_str().unwrap()];
        let get_prop = |_name: &str| None;

        let config =
            Config::load_with_props(get_prop, &search_paths, update_path.to_str().unwrap());

        assert_eq!(config.get("KEY1"), Some(&Value::Unsigned(1)));
        assert_eq!(config.get("KEY2"), Some(&Value::Unsigned(20))); // Overwritten by update
        assert_eq!(config.get("KEY3"), None); // Ignored because it wasn't in the base config
    }

    #[test]
    fn test_extend() {
        let mut c1 = Config::default();
        c1.insert_unsigned("A", 1);
        c1.insert_unsigned("B", 2);

        let mut c2 = Config::default();
        c2.insert_unsigned("B", 3);
        c2.insert_unsigned("C", 4);

        c1.extend(c2);

        assert_eq!(c1.get("A"), Some(&Value::Unsigned(1)));
        assert_eq!(c1.get("B"), Some(&Value::Unsigned(3)));
        assert_eq!(c1.get("C"), None);
    }

    #[test]
    fn test_insert_helpers() {
        let mut config = Config::default();
        config.insert_string("STRING_KEY", "val".to_string());
        config.insert_bytes("BYTES_KEY", vec![0xaa, 0xbb]);
        config.insert_unsigned("UNSIGNED_KEY", 42);

        assert_eq!(config.get("STRING_KEY"), Some(&Value::String("val".to_string())));
        assert_eq!(config.get("BYTES_KEY"), Some(&Value::Bytes(vec![0xaa, 0xbb])));
        assert_eq!(config.get("UNSIGNED_KEY"), Some(&Value::Unsigned(42)));
    }

    #[tokio::test]
    async fn test_config_load_with_mock_hal() {
        let (_mock, mock_async) = crate::test_utils::setup_hal();
        let config = Config::load(&*mock_async).await;
        assert_eq!(config.get("DEFAULT_OFFHOST_ROUTE"), Some(&Value::Unsigned(2)));
        assert_eq!(config.get("DEFAULT_ROUTE"), Some(&Value::Unsigned(1)));
        assert_eq!(config.get("NFA_POLL_BAIL_OUT_MODE"), Some(&Value::Unsigned(1)));
        assert_eq!(config.get("OFFHOST_ROUTE_UICC"), Some(&Value::Bytes(vec![0x01, 0x02])));
        assert_eq!(config.get("OFFHOST_ROUTE_ESE"), Some(&Value::Bytes(vec![0x03, 0x04])));
        assert_eq!(config.get("DEFAULT_NFCF_ROUTE"), Some(&Value::Unsigned(3)));
        assert_eq!(config.get("DEFAULT_ISODEP_ROUTE"), Some(&Value::Unsigned(4)));
        assert_eq!(config.get("DEFAULT_SYS_CODE_ROUTE"), Some(&Value::Unsigned(5)));
        assert_eq!(config.get("DEFAULT_SYS_CODE_PWR_STATE"), Some(&Value::Unsigned(6)));
        assert_eq!(config.get("OFF_HOST_SIM_PIPE_ID"), Some(&Value::Unsigned(7)));
        assert_eq!(config.get("OFF_HOST_ESE_PIPE_ID"), Some(&Value::Unsigned(8)));
        assert_eq!(config.get("T4T_NFCEE_ENABLE"), Some(&Value::Unsigned(1)));
        assert_eq!(config.get("OFF_HOST_SIM_PIPE_IDS"), Some(&Value::Bytes(vec![0x05, 0x06])));
        assert_eq!(config.get("ISO_DEP_MAX_TRANSCEIVE"), Some(&Value::Unsigned(500)));
        assert_eq!(config.get("DEVICE_HOST_ALLOW_LIST"), Some(&Value::Bytes(vec![0x07, 0x08])));
        assert_eq!(config.get("PRESENCE_CHECK_ALGORITHM"), Some(&Value::Unsigned(0x00)));
    }
}
