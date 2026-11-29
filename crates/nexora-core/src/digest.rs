use sha2::{Digest, Sha256};
use std::fmt;
use std::io::{self, Read};
use std::str::FromStr;

const DIGEST_BYTES: usize = 32;
const HEX_LENGTH: usize = DIGEST_BYTES * 2;
const HEX: &[u8; 16] = b"0123456789abcdef";

#[derive(Clone, Copy, Eq, Hash, PartialEq)]
pub struct Sha256Digest([u8; DIGEST_BYTES]);

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum DigestParseError {
    InvalidLength,
    InvalidHex,
}

impl fmt::Display for DigestParseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidLength => {
                f.write_str("SHA-256 must contain exactly 64 hexadecimal characters")
            }
            Self::InvalidHex => f.write_str("SHA-256 contains a non-hexadecimal character"),
        }
    }
}

impl std::error::Error for DigestParseError {}

impl Sha256Digest {
    #[must_use]
    pub fn hash_bytes(bytes: &[u8]) -> Self {
        let digest = Sha256::digest(bytes);
        let mut output = [0_u8; DIGEST_BYTES];
        output.copy_from_slice(&digest);
        Self(output)
    }

    /// Hashes a stream using a fixed-size buffer.
    pub fn hash_reader<R: Read>(mut reader: R) -> io::Result<Self> {
        let mut hasher = Sha256::new();
        let mut buffer = [0_u8; 64 * 1024];

        loop {
            let bytes_read = reader.read(&mut buffer)?;
            if bytes_read == 0 {
                break;
            }
            hasher.update(&buffer[..bytes_read]);
        }

        let digest = hasher.finalize();
        let mut output = [0_u8; DIGEST_BYTES];
        output.copy_from_slice(&digest);
        Ok(Self(output))
    }

    pub fn from_hex(value: &str) -> Result<Self, DigestParseError> {
        if value.len() != HEX_LENGTH {
            return Err(DigestParseError::InvalidLength);
        }

        let mut output = [0_u8; DIGEST_BYTES];
        for (index, pair) in value.as_bytes().as_chunks::<2>().0.iter().enumerate() {
            let high = decode_hex(pair[0]).ok_or(DigestParseError::InvalidHex)?;
            let low = decode_hex(pair[1]).ok_or(DigestParseError::InvalidHex)?;
            output[index] = (high << 4) | low;
        }
        Ok(Self(output))
    }

    #[must_use]
    pub const fn as_bytes(&self) -> &[u8; DIGEST_BYTES] {
        &self.0
    }

    #[must_use]
    pub fn to_hex(self) -> String {
        let mut output = String::with_capacity(HEX_LENGTH);
        for byte in self.0 {
            output.push(char::from(HEX[(byte >> 4) as usize]));
            output.push(char::from(HEX[(byte & 0x0f) as usize]));
        }
        output
    }
}

impl FromStr for Sha256Digest {
    type Err = DigestParseError;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        Self::from_hex(value)
    }
}

impl fmt::Display for Sha256Digest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.to_hex())
    }
}

impl fmt::Debug for Sha256Digest {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("Sha256Digest").field(&self.to_hex()).finish()
    }
}

fn decode_hex(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => Some(value - b'0'),
        b'a'..=b'f' => Some(value - b'a' + 10),
        b'A'..=b'F' => Some(value - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::{DigestParseError, Sha256Digest};
    use std::io::Cursor;

    const ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    #[test]
    fn matches_sha256_test_vector() {
        assert_eq!(Sha256Digest::hash_bytes(b"abc").to_string(), ABC);
    }

    #[test]
    fn hashes_readers_incrementally() {
        assert_eq!(
            Sha256Digest::hash_reader(Cursor::new(b"abc"))
                .unwrap()
                .to_string(),
            ABC
        );
    }

    #[test]
    fn parses_hex_case_insensitively() {
        let lower = Sha256Digest::from_hex(ABC).unwrap();
        let upper = Sha256Digest::from_hex(&ABC.to_ascii_uppercase()).unwrap();
        assert_eq!(lower, upper);
        assert_eq!(lower.to_hex(), ABC);
    }

    #[test]
    fn rejects_invalid_digest_strings() {
        assert_eq!(
            Sha256Digest::from_hex("abc"),
            Err(DigestParseError::InvalidLength)
        );
        let invalid = format!("{}g", &ABC[..63]);
        assert_eq!(
            Sha256Digest::from_hex(&invalid),
            Err(DigestParseError::InvalidHex)
        );
    }
}
