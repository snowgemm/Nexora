//! Portable building blocks shared by Nexora platform adapters.
//!
//! Android framework APIs, APK parsing, game authentication, and game launching
//! intentionally live outside this crate.

pub mod archive_path;
pub mod digest;
pub mod model;

pub use archive_path::{ArchivePathError, SafeArchivePath};
pub use digest::{DigestParseError, Sha256Digest};
pub use model::{
    GameEdition, InstallationId, InstallationReadiness, InstallationRecord, ModelError, Platform,
};
