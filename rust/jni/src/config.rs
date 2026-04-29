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

use std::collections::HashMap;
use std::io;
use std::str::FromStr;
use thiserror::Error;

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
#[derive(Debug)]
pub struct Config {
    configs: HashMap<String, Value>,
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
    /// Fetches a config value if present
    pub fn get(&self, key: &str) -> Option<&Value> {
        self.configs.get(key)
    }
}

#[cfg(test)]
mod test {
    use super::{Config, Error, Value};
    use std::io::BufReader;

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
}
