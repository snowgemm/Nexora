//! Portable building blocks shared by Nexora platform adapters.
//!
//! Android framework APIs, APK parsing, game authentication, and game launching
//! intentionally live outside this crate.

pub mod archive;
pub mod archive_path;
pub mod backup;
pub mod digest;
pub mod model;
pub mod provider;
pub mod storage;
pub mod windows_install;

pub use archive::{
    ArchiveEntryInfo, ArchiveEntryKind, ArchiveError, ArchiveExtractionReport, ArchiveInspection,
    ArchiveLimits, extract_zip, inspect_zip,
};
pub use archive_path::{ArchivePathError, SafeArchivePath};
pub use backup::{
    BackupCreationReport, BackupError, BackupFileInfo, BackupLimits, BackupVerificationReport,
    RestoreEntryDisposition, RestoreFilePlan, RestorePlan, RestoreReport, create_backup,
    plan_restore, restore_backup, verify_backup,
};
pub use digest::{DigestParseError, Sha256Digest};
pub use model::{
    GameEdition, InstallationId, InstallationLocation, InstallationProviderBinding,
    InstallationProviderId, InstallationReadiness, InstallationRecord, ModelError, Platform,
};
pub use provider::{
    ProfileLifecycle, ProfileLifecycleAction, ProfileLifecycleError, ProfileLifecycleState,
    ProviderCapabilities, ProviderCapability, ProviderDescriptor, ProviderDescriptorError,
    ProviderRegistry, ProviderRegistryError, RuntimeCapabilities, RuntimeLaunchMode,
};
pub use storage::{
    OperationId, OperationIdError, OperationKind, OperationRecord, OperationStatus, Storage,
    StorageError,
};
pub use windows_install::{
    PREVIEW_PACKAGE_FAMILY, RETAIL_PACKAGE_FAMILY, StoreEdition, StoreMinecraftInstall,
    discover_store_minecraft,
};
