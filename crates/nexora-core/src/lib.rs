//! Portable building blocks shared by Nexora platform adapters.
//!
//! Android framework APIs, APK parsing, game authentication, and game launching
//! intentionally live outside this crate.

pub mod archive;
pub mod archive_path;
pub mod digest;
pub mod model;
pub mod storage;

pub use archive::{
    ArchiveEntryInfo, ArchiveEntryKind, ArchiveError, ArchiveExtractionReport, ArchiveInspection,
    ArchiveLimits, extract_zip, inspect_zip,
};
pub use archive_path::{ArchivePathError, SafeArchivePath};
pub use digest::{DigestParseError, Sha256Digest};
pub use model::{
    GameEdition, InstallationId, InstallationReadiness, InstallationRecord, ModelError, Platform,
};
pub use storage::{
    OperationId, OperationIdError, OperationKind, OperationRecord, OperationStatus, Storage,
    StorageError,
};
