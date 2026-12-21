//! Portable ZIP backup creation, verification, preview and safe restore.

use crate::archive::{ArchiveEntryKind, ArchiveError, ArchiveLimits, inspect_zip};
use crate::archive_path::{ArchivePathError, SafeArchivePath};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::error::Error;
use std::fmt;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tempfile::Builder;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const MANIFEST_PATH: &str = "__nexora__/manifest.json";
const FORMAT_NAME: &str = "nexora-backup";
const FORMAT_VERSION: u32 = 1;
const MAX_FILES_HARD_LIMIT: usize = 50_000;
const MAX_FILE_BYTES_HARD_LIMIT: u64 = 1024 * 1024 * 1024;
const MAX_TOTAL_BYTES_HARD_LIMIT: u64 = 3 * 1024 * 1024 * 1024;
const MAX_MANIFEST_BYTES_HARD_LIMIT: u64 = 16 * 1024 * 1024;
const MAX_ARCHIVE_BYTES_HARD_LIMIT: u64 = 3 * 1024 * 1024 * 1024;

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct BackupLimits {
    pub max_files: usize,
    pub max_file_bytes: u64,
    pub max_total_bytes: u64,
    pub max_manifest_bytes: u64,
    pub max_archive_bytes: u64,
}

impl Default for BackupLimits {
    fn default() -> Self {
        Self {
            max_files: MAX_FILES_HARD_LIMIT,
            max_file_bytes: MAX_FILE_BYTES_HARD_LIMIT,
            max_total_bytes: MAX_TOTAL_BYTES_HARD_LIMIT,
            max_manifest_bytes: MAX_MANIFEST_BYTES_HARD_LIMIT,
            max_archive_bytes: MAX_ARCHIVE_BYTES_HARD_LIMIT,
        }
    }
}

impl BackupLimits {
    fn validate(&self) -> Result<(), BackupError> {
        if self.max_files == 0
            || self.max_files > MAX_FILES_HARD_LIMIT
            || self.max_file_bytes == 0
            || self.max_file_bytes > MAX_FILE_BYTES_HARD_LIMIT
            || self.max_total_bytes == 0
            || self.max_total_bytes > MAX_TOTAL_BYTES_HARD_LIMIT
            || self.max_manifest_bytes == 0
            || self.max_manifest_bytes > MAX_MANIFEST_BYTES_HARD_LIMIT
            || self.max_archive_bytes == 0
            || self.max_archive_bytes > MAX_ARCHIVE_BYTES_HARD_LIMIT
        {
            return Err(BackupError::InvalidLimits);
        }
        Ok(())
    }

    fn archive_limits(&self) -> ArchiveLimits {
        ArchiveLimits {
            max_archive_bytes: self.max_archive_bytes,
            max_central_directory_bytes: 64 * 1024 * 1024,
            max_entries: self.max_files.saturating_add(1),
            max_entry_uncompressed_bytes: self.max_file_bytes.max(self.max_manifest_bytes),
            max_total_uncompressed_bytes: self
                .max_total_bytes
                .saturating_add(self.max_manifest_bytes),
        }
    }
}

#[derive(Debug)]
pub enum BackupError {
    Io(io::Error),
    Archive(ArchiveError),
    Zip(zip::result::ZipError),
    Json(serde_json::Error),
    SourceNotDirectory,
    SourceSymlink(String),
    UnsupportedSourceEntry(String),
    NonUtf8Path,
    NonPortablePath(String),
    UnsafePath {
        path: String,
        reason: ArchivePathError,
    },
    ReservedPath(String),
    InvalidLimits,
    TooManyFiles {
        actual: usize,
        limit: usize,
    },
    FileTooLarge {
        path: String,
        actual: u64,
        limit: u64,
    },
    TotalTooLarge {
        actual: u64,
        limit: u64,
    },
    ManifestTooLarge {
        actual: u64,
        limit: u64,
    },
    ArchiveTooLarge {
        actual: u64,
        limit: u64,
    },
    MissingManifest,
    InvalidManifest(&'static str),
    UnsupportedFormatVersion(u32),
    ArchiveEntryMismatch(String),
    SizeMismatch {
        path: String,
        expected: u64,
        actual: u64,
    },
    DigestMismatch(String),
    SourceChanged(String),
    BackupDestinationExists(PathBuf),
    RestoreDestinationExists(PathBuf),
    InvalidDestination,
    DestinationParentNotDirectory,
    ClockBeforeUnixEpoch,
    TimestampOutOfRange,
}

impl fmt::Display for BackupError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => write!(f, "backup filesystem operation failed: {error}"),
            Self::Archive(error) => write!(f, "backup archive failed validation: {error}"),
            Self::Zip(error) => write!(f, "backup ZIP operation failed: {error}"),
            Self::Json(error) => write!(f, "backup manifest JSON is invalid: {error}"),
            Self::SourceNotDirectory => f.write_str("backup source must be an existing directory"),
            Self::SourceSymlink(path) => {
                write!(f, "symbolic links are not included in backups: '{path}'")
            }
            Self::UnsupportedSourceEntry(path) => {
                write!(f, "unsupported filesystem entry in backup source: '{path}'")
            }
            Self::NonUtf8Path => {
                f.write_str("backup paths must be representable as portable UTF-8")
            }
            Self::NonPortablePath(path) => {
                write!(f, "backup path is not in canonical portable form: '{path}'")
            }
            Self::UnsafePath { path, reason } => {
                write!(f, "unsafe backup path '{path}': {reason}")
            }
            Self::ReservedPath(path) => {
                write!(
                    f,
                    "backup path uses Nexora's reserved metadata namespace: '{path}'"
                )
            }
            Self::InvalidLimits => {
                f.write_str("backup limits are zero or exceed supported ceilings")
            }
            Self::TooManyFiles { actual, limit } => {
                write!(f, "backup has {actual} files; limit is {limit}")
            }
            Self::FileTooLarge {
                path,
                actual,
                limit,
            } => {
                write!(f, "file '{path}' is {actual} bytes; limit is {limit} bytes")
            }
            Self::TotalTooLarge { actual, limit } => {
                write!(
                    f,
                    "backup source totals {actual} bytes; limit is {limit} bytes"
                )
            }
            Self::ManifestTooLarge { actual, limit } => {
                write!(
                    f,
                    "backup manifest is {actual} bytes; limit is {limit} bytes"
                )
            }
            Self::ArchiveTooLarge { actual, limit } => {
                write!(
                    f,
                    "backup archive is {actual} bytes; limit is {limit} bytes"
                )
            }
            Self::MissingManifest => f.write_str("Nexora backup manifest is missing"),
            Self::InvalidManifest(reason) => {
                write!(f, "Nexora backup manifest is invalid: {reason}")
            }
            Self::UnsupportedFormatVersion(version) => {
                write!(f, "backup format version {version} is not supported")
            }
            Self::ArchiveEntryMismatch(path) => {
                write!(f, "ZIP entries do not match the backup manifest: '{path}'")
            }
            Self::SizeMismatch {
                path,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "file '{path}' contains {actual} bytes; manifest declares {expected}"
                )
            }
            Self::DigestMismatch(path) => {
                write!(f, "SHA-256 verification failed for '{path}'")
            }
            Self::SourceChanged(path) => {
                write!(
                    f,
                    "source file changed while it was being backed up: '{path}'"
                )
            }
            Self::BackupDestinationExists(path) => {
                write!(f, "backup output already exists: {}", path.display())
            }
            Self::RestoreDestinationExists(path) => {
                write!(f, "restore destination already exists: {}", path.display())
            }
            Self::InvalidDestination => {
                f.write_str("destination must have a file or directory name and an existing parent")
            }
            Self::DestinationParentNotDirectory => {
                f.write_str("destination parent must be a real directory")
            }
            Self::ClockBeforeUnixEpoch => {
                f.write_str("system clock is earlier than the Unix epoch")
            }
            Self::TimestampOutOfRange => {
                f.write_str("current timestamp exceeds the supported signed 64-bit range")
            }
        }
    }
}

impl Error for BackupError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Io(error) => Some(error),
            Self::Archive(error) => Some(error),
            Self::Zip(error) => Some(error),
            Self::Json(error) => Some(error),
            Self::UnsafePath { reason, .. } => Some(reason),
            _ => None,
        }
    }
}

impl From<io::Error> for BackupError {
    fn from(error: io::Error) -> Self {
        Self::Io(error)
    }
}

impl From<ArchiveError> for BackupError {
    fn from(error: ArchiveError) -> Self {
        Self::Archive(error)
    }
}

impl From<zip::result::ZipError> for BackupError {
    fn from(error: zip::result::ZipError) -> Self {
        Self::Zip(error)
    }
}

impl From<serde_json::Error> for BackupError {
    fn from(error: serde_json::Error) -> Self {
        Self::Json(error)
    }
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct BackupFileInfo {
    pub path: SafeArchivePath,
    pub size_bytes: u64,
    pub sha256: String,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct BackupCreationReport {
    pub archive_path: PathBuf,
    pub archive_size_bytes: u64,
    pub file_count: usize,
    pub total_size_bytes: u64,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct BackupVerificationReport {
    pub archive_size_bytes: u64,
    pub file_count: usize,
    pub total_size_bytes: u64,
    pub created_at_ms: i64,
    pub format_version: u32,
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum RestoreEntryDisposition {
    WillCreate,
    AlreadyExists,
    TargetIsDirectory,
    TargetIsSymlink,
    ParentIsFile,
    ParentIsSymlink,
    RootIsNotDirectory,
    RootIsSymlink,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct RestoreFilePlan {
    pub path: SafeArchivePath,
    pub size_bytes: u64,
    pub disposition: RestoreEntryDisposition,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct RestorePlan {
    pub destination: PathBuf,
    pub verification: BackupVerificationReport,
    pub destination_root_exists: bool,
    pub can_restore_atomically: bool,
    pub files: Vec<RestoreFilePlan>,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct RestoreReport {
    pub destination: PathBuf,
    pub file_count: usize,
    pub total_size_bytes: u64,
    pub created_at_ms: i64,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BackupManifest {
    format: String,
    format_version: u32,
    created_at_ms: i64,
    total_size_bytes: u64,
    files: Vec<ManifestFile>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ManifestFile {
    path: String,
    size_bytes: u64,
    sha256: String,
}

#[derive(Debug)]
struct SourceFile {
    path: SafeArchivePath,
    source_path: PathBuf,
    size_bytes: u64,
}

#[derive(Debug)]
struct ValidatedBackup {
    manifest: BackupManifest,
    files: Vec<BackupFileInfo>,
    report: BackupVerificationReport,
}

struct HashingReader<R> {
    inner: R,
    hasher: Sha256,
    bytes_read: u64,
}

impl<R> HashingReader<R> {
    fn new(inner: R) -> Self {
        Self {
            inner,
            hasher: Sha256::new(),
            bytes_read: 0,
        }
    }

    fn finish(self) -> (String, u64) {
        let digest = self.hasher.finalize();
        let mut output = String::with_capacity(64);
        const HEX: &[u8; 16] = b"0123456789abcdef";
        for byte in digest.iter().copied() {
            output.push(char::from(HEX[(byte >> 4) as usize]));
            output.push(char::from(HEX[(byte & 0x0f) as usize]));
        }
        (output, self.bytes_read)
    }
}

impl<R: Read> Read for HashingReader<R> {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        let bytes_read = self.inner.read(buffer)?;
        if bytes_read > 0 {
            self.hasher.update(&buffer[..bytes_read]);
            self.bytes_read = self.bytes_read.saturating_add(bytes_read as u64);
        }
        Ok(bytes_read)
    }
}

/// Creates a ZIP backup with an embedded manifest and per-file SHA-256 hashes.
///
/// The source directory must remain unchanged while this synchronous operation
/// runs. Symlinks and special filesystem entries are rejected. The destination
/// must not exist, and its parent directory must already exist.
pub fn create_backup(
    source_directory: impl AsRef<Path>,
    archive_destination: impl AsRef<Path>,
    limits: &BackupLimits,
) -> Result<BackupCreationReport, BackupError> {
    limits.validate()?;
    let source_metadata = fs::symlink_metadata(source_directory.as_ref())?;
    if source_metadata.file_type().is_symlink() || !source_metadata.is_dir() {
        return Err(BackupError::SourceNotDirectory);
    }

    let source_root = fs::canonicalize(source_directory.as_ref())?;
    let destination = canonical_destination(archive_destination.as_ref())?;
    if destination.starts_with(&source_root) {
        return Err(BackupError::InvalidDestination);
    }
    if path_exists(&destination)? {
        return Err(BackupError::BackupDestinationExists(destination));
    }

    let files = scan_source(&source_root, limits)?;
    let total_size_bytes = files.iter().try_fold(0_u64, |total, file| {
        total
            .checked_add(file.size_bytes)
            .ok_or(BackupError::TotalTooLarge {
                actual: u64::MAX,
                limit: limits.max_total_bytes,
            })
    })?;
    let created_at_ms = unix_time_ms()?;
    let parent = destination
        .parent()
        .ok_or(BackupError::InvalidDestination)?;
    let mut temporary = Builder::new()
        .prefix(".nexora-backup-")
        .tempfile_in(parent)?;
    let mut writer = ZipWriter::new(temporary.as_file_mut());
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    let mut manifest_files = Vec::with_capacity(files.len());

    for source in &files {
        let current_metadata = fs::symlink_metadata(&source.source_path)?;
        if current_metadata.file_type().is_symlink() || !current_metadata.is_file() {
            return Err(BackupError::SourceChanged(source.path.as_str().to_owned()));
        }
        if current_metadata.len() != source.size_bytes {
            return Err(BackupError::SourceChanged(source.path.as_str().to_owned()));
        }

        let file = File::open(&source.source_path)?;
        let opened_metadata = file.metadata()?;
        if !opened_metadata.is_file() || opened_metadata.len() != source.size_bytes {
            return Err(BackupError::SourceChanged(source.path.as_str().to_owned()));
        }

        writer.start_file(source.path.as_str(), options)?;
        let bounded = file.take(source.size_bytes.saturating_add(1));
        let mut hashing_reader = HashingReader::new(bounded);
        io::copy(&mut hashing_reader, &mut writer)?;
        let (sha256, actual_size) = hashing_reader.finish();
        if actual_size != source.size_bytes {
            return Err(BackupError::SourceChanged(source.path.as_str().to_owned()));
        }
        manifest_files.push(ManifestFile {
            path: source.path.as_str().to_owned(),
            size_bytes: actual_size,
            sha256,
        });
    }

    let manifest = BackupManifest {
        format: FORMAT_NAME.to_owned(),
        format_version: FORMAT_VERSION,
        created_at_ms,
        total_size_bytes,
        files: manifest_files,
    };
    let manifest_bytes = serde_json::to_vec(&manifest)?;
    let manifest_size = manifest_bytes.len() as u64;
    if manifest_size > limits.max_manifest_bytes {
        return Err(BackupError::ManifestTooLarge {
            actual: manifest_size,
            limit: limits.max_manifest_bytes,
        });
    }

    writer.start_file(MANIFEST_PATH, options)?;
    writer.write_all(&manifest_bytes)?;
    let _ = writer.finish()?;
    temporary.as_file().sync_all()?;

    let archive_size_bytes = temporary.as_file().metadata()?.len();
    if archive_size_bytes > limits.max_archive_bytes {
        return Err(BackupError::ArchiveTooLarge {
            actual: archive_size_bytes,
            limit: limits.max_archive_bytes,
        });
    }

    // Re-open and run the same bounded ZIP validation used by restore.
    inspect_zip(File::open(temporary.path())?, &limits.archive_limits())?;
    let _persisted_file = temporary
        .persist_noclobber(&destination)
        .map_err(|error| BackupError::Io(error.error))?;

    Ok(BackupCreationReport {
        archive_path: destination,
        archive_size_bytes,
        file_count: files.len(),
        total_size_bytes,
        created_at_ms,
    })
}

/// Verifies the manifest, exact ZIP entry set, file sizes and SHA-256 digests.
pub fn verify_backup(
    archive_path: impl AsRef<Path>,
    limits: &BackupLimits,
) -> Result<BackupVerificationReport, BackupError> {
    Ok(validate_backup(archive_path.as_ref(), limits)?.report)
}

/// Produces a restore preview without creating or changing any destination files.
///
/// Restoring into an existing directory is intentionally not supported by the
/// initial atomic restore API. This preview still reports file-level collisions
/// so the caller can choose a new, empty destination.
pub fn plan_restore(
    archive_path: impl AsRef<Path>,
    destination: impl AsRef<Path>,
    limits: &BackupLimits,
) -> Result<RestorePlan, BackupError> {
    let validated = validate_backup(archive_path.as_ref(), limits)?;
    let destination = canonical_destination(destination.as_ref())?;
    let root_metadata = symlink_metadata_optional(&destination)?;
    let destination_root_exists = root_metadata.is_some();

    let files = validated
        .files
        .iter()
        .map(|file| {
            let disposition =
                inspect_restore_entry(&destination, &file.path, root_metadata.as_ref())?;
            Ok(RestoreFilePlan {
                path: file.path.clone(),
                size_bytes: file.size_bytes,
                disposition,
            })
        })
        .collect::<Result<Vec<_>, BackupError>>()?;

    Ok(RestorePlan {
        destination,
        verification: validated.report,
        destination_root_exists,
        can_restore_atomically: !destination_root_exists,
        files,
    })
}

/// Restores a verified backup into a new directory using a private staging folder.
///
/// Existing destination paths are never overwritten. The final directory is
/// promoted only after every file has been written and re-hashed successfully.
/// The destination parent must not be modified concurrently by another process.
pub fn restore_backup(
    archive_path: impl AsRef<Path>,
    destination: impl AsRef<Path>,
    limits: &BackupLimits,
) -> Result<RestoreReport, BackupError> {
    limits.validate()?;
    let destination = canonical_destination(destination.as_ref())?;
    if path_exists(&destination)? {
        return Err(BackupError::RestoreDestinationExists(destination));
    }

    let validated = validate_backup(archive_path.as_ref(), limits)?;
    let parent = destination
        .parent()
        .ok_or(BackupError::InvalidDestination)?;
    let staging = Builder::new()
        .prefix(".nexora-restore-")
        .tempdir_in(parent)?;
    let mut archive = ZipArchive::new(File::open(archive_path.as_ref())?)?;

    let mut restored_total = 0_u64;
    for file in &validated.files {
        let output_path = file.path.join_under(staging.path());
        if let Some(output_parent) = output_path.parent() {
            fs::create_dir_all(output_parent)?;
        }

        let mut output = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&output_path)?;
        let mut entry = archive.by_name(file.path.as_str())?;
        let bounded = (&mut entry).take(file.size_bytes.saturating_add(1));
        let mut hashing_reader = HashingReader::new(bounded);
        io::copy(&mut hashing_reader, &mut output)?;
        output.flush()?;
        output.sync_all()?;

        let (actual_digest, actual_size) = hashing_reader.finish();
        if actual_size != file.size_bytes {
            return Err(BackupError::SizeMismatch {
                path: file.path.as_str().to_owned(),
                expected: file.size_bytes,
                actual: actual_size,
            });
        }
        if actual_digest != file.sha256 {
            return Err(BackupError::DigestMismatch(file.path.as_str().to_owned()));
        }
        restored_total =
            restored_total
                .checked_add(actual_size)
                .ok_or(BackupError::TotalTooLarge {
                    actual: u64::MAX,
                    limit: validated.manifest.total_size_bytes,
                })?;
    }

    if restored_total != validated.manifest.total_size_bytes {
        return Err(BackupError::TotalTooLarge {
            actual: restored_total,
            limit: validated.manifest.total_size_bytes,
        });
    }
    if path_exists(&destination)? {
        return Err(BackupError::RestoreDestinationExists(destination));
    }

    let staging_path = staging.keep();
    if let Err(error) = fs::rename(&staging_path, &destination) {
        let _ = fs::remove_dir_all(&staging_path);
        return Err(BackupError::Io(error));
    }

    Ok(RestoreReport {
        destination,
        file_count: validated.files.len(),
        total_size_bytes: restored_total,
        created_at_ms: validated.manifest.created_at_ms,
    })
}

fn validate_backup(
    archive_path: &Path,
    limits: &BackupLimits,
) -> Result<ValidatedBackup, BackupError> {
    limits.validate()?;
    let inspection = inspect_zip(File::open(archive_path)?, &limits.archive_limits())?;

    let manifest_info = inspection
        .entries
        .iter()
        .find(|entry| entry.path.as_str() == MANIFEST_PATH)
        .ok_or(BackupError::MissingManifest)?;
    if manifest_info.kind != ArchiveEntryKind::File {
        return Err(BackupError::InvalidManifest("manifest entry is not a file"));
    }
    if manifest_info.uncompressed_size > limits.max_manifest_bytes {
        return Err(BackupError::ManifestTooLarge {
            actual: manifest_info.uncompressed_size,
            limit: limits.max_manifest_bytes,
        });
    }

    let mut archive = ZipArchive::new(File::open(archive_path)?)?;
    let manifest_bytes = {
        let mut manifest_entry = archive.by_name(MANIFEST_PATH)?;
        let mut manifest_bytes = Vec::with_capacity(manifest_info.uncompressed_size as usize);
        let bounded_manifest =
            (&mut manifest_entry).take(limits.max_manifest_bytes.saturating_add(1));
        let mut bounded_reader = bounded_manifest;
        bounded_reader.read_to_end(&mut manifest_bytes)?;
        manifest_bytes
    };
    if manifest_bytes.len() as u64 != manifest_info.uncompressed_size {
        return Err(BackupError::SizeMismatch {
            path: MANIFEST_PATH.to_owned(),
            expected: manifest_info.uncompressed_size,
            actual: manifest_bytes.len() as u64,
        });
    }

    let manifest: BackupManifest = serde_json::from_slice(&manifest_bytes)?;
    if manifest.format != FORMAT_NAME {
        return Err(BackupError::InvalidManifest(
            "unrecognized format identifier",
        ));
    }
    if manifest.format_version != FORMAT_VERSION {
        return Err(BackupError::UnsupportedFormatVersion(
            manifest.format_version,
        ));
    }
    if manifest.created_at_ms < 0 {
        return Err(BackupError::InvalidManifest(
            "creation timestamp is negative",
        ));
    }
    if manifest.files.len() > limits.max_files {
        return Err(BackupError::TooManyFiles {
            actual: manifest.files.len(),
            limit: limits.max_files,
        });
    }

    let mut files = Vec::with_capacity(manifest.files.len());
    let mut expected_paths = HashMap::with_capacity(manifest.files.len());
    let mut previous_path: Option<String> = None;
    let mut total_size_bytes = 0_u64;

    for record in &manifest.files {
        let path =
            SafeArchivePath::parse(&record.path).map_err(|reason| BackupError::UnsafePath {
                path: record.path.clone(),
                reason,
            })?;
        if path.as_str() != record.path {
            return Err(BackupError::InvalidManifest(
                "file paths are not normalized",
            ));
        }
        ensure_payload_path_is_not_reserved(path.as_str())?;
        if let Some(previous) = previous_path.as_deref()
            && previous >= path.as_str()
        {
            return Err(BackupError::InvalidManifest(
                "file entries must be unique and sorted by path",
            ));
        }
        previous_path = Some(path.as_str().to_owned());

        if record.size_bytes > limits.max_file_bytes {
            return Err(BackupError::FileTooLarge {
                path: record.path.clone(),
                actual: record.size_bytes,
                limit: limits.max_file_bytes,
            });
        }
        crate::digest::Sha256Digest::from_hex(&record.sha256)
            .map_err(|_| BackupError::InvalidManifest("file digest is not valid SHA-256"))?;
        if record.sha256.bytes().any(|byte| byte.is_ascii_uppercase()) {
            return Err(BackupError::InvalidManifest(
                "file digests must use lowercase hex",
            ));
        }
        total_size_bytes =
            total_size_bytes
                .checked_add(record.size_bytes)
                .ok_or(BackupError::TotalTooLarge {
                    actual: u64::MAX,
                    limit: limits.max_total_bytes,
                })?;
        if total_size_bytes > limits.max_total_bytes {
            return Err(BackupError::TotalTooLarge {
                actual: total_size_bytes,
                limit: limits.max_total_bytes,
            });
        }

        if expected_paths
            .insert(path.as_str().to_owned(), record)
            .is_some()
        {
            return Err(BackupError::InvalidManifest("duplicate file path"));
        }
        files.push(BackupFileInfo {
            path,
            size_bytes: record.size_bytes,
            sha256: record.sha256.clone(),
        });
    }

    if total_size_bytes != manifest.total_size_bytes {
        return Err(BackupError::InvalidManifest(
            "declared total size does not match file entries",
        ));
    }

    if inspection.entries.len() != files.len().saturating_add(1) {
        return Err(BackupError::ArchiveEntryMismatch(
            "entry count differs from manifest".to_owned(),
        ));
    }
    for entry in &inspection.entries {
        if entry.path.as_str() == MANIFEST_PATH {
            continue;
        }
        let Some(expected) = expected_paths.get(entry.path.as_str()) else {
            return Err(BackupError::ArchiveEntryMismatch(
                entry.path.as_str().to_owned(),
            ));
        };
        if entry.kind != ArchiveEntryKind::File || entry.uncompressed_size != expected.size_bytes {
            return Err(BackupError::ArchiveEntryMismatch(
                entry.path.as_str().to_owned(),
            ));
        }
    }

    for file in &files {
        let mut entry = archive.by_name(file.path.as_str())?;
        let bounded = (&mut entry).take(file.size_bytes.saturating_add(1));
        let mut hashing_reader = HashingReader::new(bounded);
        io::copy(&mut hashing_reader, &mut io::sink())?;
        let (actual_digest, actual_size) = hashing_reader.finish();
        if actual_size != file.size_bytes {
            return Err(BackupError::SizeMismatch {
                path: file.path.as_str().to_owned(),
                expected: file.size_bytes,
                actual: actual_size,
            });
        }
        if actual_digest != file.sha256 {
            return Err(BackupError::DigestMismatch(file.path.as_str().to_owned()));
        }
    }

    let archive_size_bytes = inspection.archive_size_bytes;
    if archive_size_bytes > limits.max_archive_bytes {
        return Err(BackupError::ArchiveTooLarge {
            actual: archive_size_bytes,
            limit: limits.max_archive_bytes,
        });
    }

    Ok(ValidatedBackup {
        report: BackupVerificationReport {
            archive_size_bytes,
            file_count: files.len(),
            total_size_bytes,
            created_at_ms: manifest.created_at_ms,
            format_version: manifest.format_version,
        },
        manifest,
        files,
    })
}

fn scan_source(root: &Path, limits: &BackupLimits) -> Result<Vec<SourceFile>, BackupError> {
    let mut files = Vec::new();
    let mut total_size_bytes = 0_u64;
    walk_source(root, root, limits, &mut files, &mut total_size_bytes)?;
    files.sort_by(|left, right| left.path.as_str().cmp(right.path.as_str()));
    Ok(files)
}

fn walk_source(
    root: &Path,
    current: &Path,
    limits: &BackupLimits,
    files: &mut Vec<SourceFile>,
    total_size_bytes: &mut u64,
) -> Result<(), BackupError> {
    let mut entries = fs::read_dir(current)?.collect::<Result<Vec<_>, _>>()?;
    entries.sort_by_key(|entry| entry.file_name());

    for entry in entries {
        let source_path = entry.path();
        let metadata = fs::symlink_metadata(&source_path)?;
        let relative_path = source_path
            .strip_prefix(root)
            .map_err(|_| BackupError::NonUtf8Path)?;
        if metadata.file_type().is_symlink() {
            return Err(BackupError::SourceSymlink(
                relative_path.to_string_lossy().into_owned(),
            ));
        }

        if metadata.is_dir() {
            walk_source(root, &source_path, limits, files, total_size_bytes)?;
            continue;
        }
        if !metadata.is_file() {
            return Err(BackupError::UnsupportedSourceEntry(
                relative_path.to_string_lossy().into_owned(),
            ));
        }

        let path = portable_relative_path(relative_path)?;
        ensure_payload_path_is_not_reserved(path.as_str())?;
        if files.len() >= limits.max_files {
            return Err(BackupError::TooManyFiles {
                actual: files.len().saturating_add(1),
                limit: limits.max_files,
            });
        }
        if metadata.len() > limits.max_file_bytes {
            return Err(BackupError::FileTooLarge {
                path: path.as_str().to_owned(),
                actual: metadata.len(),
                limit: limits.max_file_bytes,
            });
        }
        *total_size_bytes =
            total_size_bytes
                .checked_add(metadata.len())
                .ok_or(BackupError::TotalTooLarge {
                    actual: u64::MAX,
                    limit: limits.max_total_bytes,
                })?;
        if *total_size_bytes > limits.max_total_bytes {
            return Err(BackupError::TotalTooLarge {
                actual: *total_size_bytes,
                limit: limits.max_total_bytes,
            });
        }

        files.push(SourceFile {
            path,
            source_path,
            size_bytes: metadata.len(),
        });
    }
    Ok(())
}

fn portable_relative_path(path: &Path) -> Result<SafeArchivePath, BackupError> {
    let mut segments = Vec::new();
    for component in path.components() {
        match component {
            Component::Normal(value) => {
                let value = value.to_str().ok_or(BackupError::NonUtf8Path)?;
                segments.push(value);
            }
            _ => return Err(BackupError::NonUtf8Path),
        }
    }
    let raw_path = segments.join("/");
    let path = SafeArchivePath::parse(&raw_path).map_err(|reason| BackupError::UnsafePath {
        path: raw_path.clone(),
        reason,
    })?;
    if path.as_str() != raw_path {
        return Err(BackupError::NonPortablePath(raw_path));
    }
    Ok(path)
}

fn ensure_payload_path_is_not_reserved(path: &str) -> Result<(), BackupError> {
    if path == "__nexora__" || path.starts_with("__nexora__/") {
        return Err(BackupError::ReservedPath(path.to_owned()));
    }
    Ok(())
}

fn canonical_destination(path: &Path) -> Result<PathBuf, BackupError> {
    let file_name = path.file_name().ok_or(BackupError::InvalidDestination)?;
    if file_name.is_empty()
        || file_name == std::ffi::OsStr::new(".")
        || file_name == std::ffi::OsStr::new("..")
    {
        return Err(BackupError::InvalidDestination);
    }
    let parent = path
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    let canonical_parent = fs::canonicalize(parent)?;
    let parent_metadata = fs::symlink_metadata(&canonical_parent)?;
    if parent_metadata.file_type().is_symlink() || !parent_metadata.is_dir() {
        return Err(BackupError::DestinationParentNotDirectory);
    }
    Ok(canonical_parent.join(file_name))
}

fn path_exists(path: &Path) -> Result<bool, BackupError> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(error) => Err(BackupError::Io(error)),
    }
}

fn symlink_metadata_optional(path: &Path) -> Result<Option<fs::Metadata>, BackupError> {
    match fs::symlink_metadata(path) {
        Ok(metadata) => Ok(Some(metadata)),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(BackupError::Io(error)),
    }
}

fn inspect_restore_entry(
    destination: &Path,
    relative_path: &SafeArchivePath,
    root_metadata: Option<&fs::Metadata>,
) -> Result<RestoreEntryDisposition, BackupError> {
    let Some(root_metadata) = root_metadata else {
        return Ok(RestoreEntryDisposition::WillCreate);
    };
    if root_metadata.file_type().is_symlink() {
        return Ok(RestoreEntryDisposition::RootIsSymlink);
    }
    if !root_metadata.is_dir() {
        return Ok(RestoreEntryDisposition::RootIsNotDirectory);
    }

    let segments: Vec<&str> = relative_path.as_str().split('/').collect();
    let mut current = destination.to_path_buf();
    for (index, segment) in segments.iter().enumerate() {
        current.push(segment);
        let Some(metadata) = symlink_metadata_optional(&current)? else {
            return Ok(RestoreEntryDisposition::WillCreate);
        };
        let is_final = index + 1 == segments.len();
        if metadata.file_type().is_symlink() {
            return Ok(if is_final {
                RestoreEntryDisposition::TargetIsSymlink
            } else {
                RestoreEntryDisposition::ParentIsSymlink
            });
        }
        if !is_final && !metadata.is_dir() {
            return Ok(RestoreEntryDisposition::ParentIsFile);
        }
        if is_final {
            return Ok(if metadata.is_dir() {
                RestoreEntryDisposition::TargetIsDirectory
            } else if metadata.is_file() {
                RestoreEntryDisposition::AlreadyExists
            } else {
                RestoreEntryDisposition::TargetIsSymlink
            });
        }
    }
    Ok(RestoreEntryDisposition::WillCreate)
}

fn unix_time_ms() -> Result<i64, BackupError> {
    let elapsed = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| BackupError::ClockBeforeUnixEpoch)?;
    i64::try_from(elapsed.as_millis()).map_err(|_| BackupError::TimestampOutOfRange)
}

#[cfg(test)]
mod tests {
    use super::{
        ArchiveError, BackupError, BackupLimits, BackupManifest, FORMAT_NAME, FORMAT_VERSION,
        MANIFEST_PATH, ManifestFile, RestoreEntryDisposition, create_backup, plan_restore,
        restore_backup, verify_backup,
    };
    use std::fs;
    use std::io::Write;
    use std::path::Path;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    fn write_raw_backup(path: &Path, manifest: &BackupManifest, payload: &[(&str, &[u8])]) {
        let file = fs::File::create(path).unwrap();
        let mut writer = ZipWriter::new(file);
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        for (name, bytes) in payload {
            writer.start_file(*name, options).unwrap();
            writer.write_all(bytes).unwrap();
        }
        writer.start_file(MANIFEST_PATH, options).unwrap();
        writer
            .write_all(&serde_json::to_vec(manifest).unwrap())
            .unwrap();
        writer.finish().unwrap();
    }

    fn manifest_for(path: &str, bytes: &[u8]) -> BackupManifest {
        let digest = crate::digest::Sha256Digest::hash_bytes(bytes).to_hex();
        BackupManifest {
            format: FORMAT_NAME.to_owned(),
            format_version: FORMAT_VERSION,
            created_at_ms: 1_700_000_000_000,
            total_size_bytes: bytes.len() as u64,
            files: vec![ManifestFile {
                path: path.to_owned(),
                size_bytes: bytes.len() as u64,
                sha256: digest,
            }],
        }
    }

    #[test]
    fn creates_and_verifies_a_backup_with_nested_and_hidden_files() {
        let source = tempfile::tempdir().unwrap();
        fs::create_dir_all(source.path().join("worlds/primary")).unwrap();
        fs::write(
            source.path().join("worlds/primary/level.dat"),
            b"level-data",
        )
        .unwrap();
        fs::write(source.path().join(".settings"), b"hidden").unwrap();
        fs::write(source.path().join("empty.dat"), b"").unwrap();

        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("world-backup.nexora.zip");
        let created = create_backup(source.path(), &archive, &BackupLimits::default()).unwrap();
        let verified = verify_backup(&archive, &BackupLimits::default()).unwrap();

        assert_eq!(created.file_count, 3);
        assert_eq!(created.total_size_bytes, 16);
        assert_eq!(verified.file_count, 3);
        assert_eq!(verified.total_size_bytes, 16);
        assert_eq!(verified.created_at_ms, created.created_at_ms);
    }

    #[test]
    fn restores_verified_files_to_a_new_directory() {
        let source = tempfile::tempdir().unwrap();
        fs::create_dir_all(source.path().join("worlds/primary")).unwrap();
        fs::write(
            source.path().join("worlds/primary/level.dat"),
            b"level-data",
        )
        .unwrap();
        fs::write(source.path().join("options.txt"), b"options").unwrap();

        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("world-backup.zip");
        create_backup(source.path(), &archive, &BackupLimits::default()).unwrap();

        let destination = output.path().join("restored-world");
        let plan = plan_restore(&archive, &destination, &BackupLimits::default()).unwrap();
        assert!(plan.can_restore_atomically);
        assert!(
            plan.files
                .iter()
                .all(|file| { file.disposition == RestoreEntryDisposition::WillCreate })
        );

        let restored = restore_backup(&archive, &destination, &BackupLimits::default()).unwrap();
        assert_eq!(restored.file_count, 2);
        assert_eq!(
            fs::read(destination.join("worlds/primary/level.dat")).unwrap(),
            b"level-data"
        );
        assert_eq!(
            fs::read(destination.join("options.txt")).unwrap(),
            b"options"
        );
    }

    #[test]
    fn restore_preview_reports_existing_file_and_parent_conflicts() {
        let source = tempfile::tempdir().unwrap();
        fs::create_dir_all(source.path().join("worlds")).unwrap();
        fs::write(source.path().join("worlds/level.dat"), b"new-level").unwrap();
        fs::write(source.path().join("config.txt"), b"new-config").unwrap();

        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("preview.zip");
        create_backup(source.path(), &archive, &BackupLimits::default()).unwrap();

        let destination = output.path().join("existing");
        fs::create_dir_all(&destination).unwrap();
        fs::write(destination.join("worlds"), b"not-a-directory").unwrap();
        fs::write(destination.join("config.txt"), b"existing-config").unwrap();

        let plan = plan_restore(&archive, &destination, &BackupLimits::default()).unwrap();
        assert!(!plan.can_restore_atomically);
        assert_eq!(
            plan.files
                .iter()
                .find(|file| file.path.as_str() == "config.txt")
                .unwrap()
                .disposition,
            RestoreEntryDisposition::AlreadyExists
        );
        assert_eq!(
            plan.files
                .iter()
                .find(|file| file.path.as_str() == "worlds/level.dat")
                .unwrap()
                .disposition,
            RestoreEntryDisposition::ParentIsFile
        );
    }

    #[test]
    fn refuses_to_overwrite_an_existing_restore_destination() {
        let source = tempfile::tempdir().unwrap();
        fs::write(source.path().join("save.dat"), b"world").unwrap();
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("backup.zip");
        create_backup(source.path(), &archive, &BackupLimits::default()).unwrap();

        let destination = output.path().join("existing");
        fs::create_dir(&destination).unwrap();
        fs::write(destination.join("keep.txt"), b"keep").unwrap();

        assert!(matches!(
            restore_backup(&archive, &destination, &BackupLimits::default()),
            Err(BackupError::RestoreDestinationExists(_))
        ));
        assert_eq!(fs::read(destination.join("keep.txt")).unwrap(), b"keep");
    }

    #[test]
    fn detects_payload_digest_mismatch_even_when_zip_is_well_formed() {
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("corrupt-but-valid.zip");
        let manifest = manifest_for("save.dat", b"original");
        write_raw_backup(&archive, &manifest, &[("save.dat", b"modified")]);

        assert!(matches!(
            verify_backup(&archive, &BackupLimits::default()),
            Err(BackupError::DigestMismatch(path)) if path == "save.dat"
        ));
    }

    #[test]
    fn rejects_unsupported_manifest_versions() {
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("future.zip");
        let mut manifest = manifest_for("save.dat", b"data");
        manifest.format_version = FORMAT_VERSION + 1;
        write_raw_backup(&archive, &manifest, &[("save.dat", b"data")]);

        assert!(matches!(
            verify_backup(&archive, &BackupLimits::default()),
            Err(BackupError::UnsupportedFormatVersion(_))
        ));
    }

    #[test]
    fn rejects_reserved_metadata_paths_in_source() {
        let source = tempfile::tempdir().unwrap();
        fs::create_dir(source.path().join("__nexora__")).unwrap();
        fs::write(source.path().join("__nexora__/manifest.json"), b"collision").unwrap();
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("backup.zip");

        assert!(matches!(
            create_backup(source.path(), &archive, &BackupLimits::default()),
            Err(BackupError::ReservedPath(_))
        ));
        assert!(!archive.exists());
    }

    #[test]
    fn enforces_per_file_size_limit_before_writing_archive() {
        let source = tempfile::tempdir().unwrap();
        fs::write(source.path().join("large.dat"), b"123456").unwrap();
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("limited.zip");
        let limits = BackupLimits {
            max_file_bytes: 5,
            ..BackupLimits::default()
        };

        assert!(matches!(
            create_backup(source.path(), &archive, &limits),
            Err(BackupError::FileTooLarge { .. })
        ));
        assert!(!archive.exists());
    }

    #[test]
    fn rejects_unsafe_manifest_paths() {
        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("bad-path.zip");
        let mut manifest = manifest_for("save.dat", b"data");
        manifest.files[0].path = "../outside".to_owned();
        write_raw_backup(&archive, &manifest, &[("save.dat", b"data")]);

        assert!(matches!(
            verify_backup(&archive, &BackupLimits::default()),
            Err(BackupError::UnsafePath { .. })
        ));
    }

    #[cfg(unix)]
    #[test]
    fn rejects_symlinks_in_backup_source() {
        use std::os::unix::fs::symlink;

        let source = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();
        fs::write(outside.path().join("private.dat"), b"outside").unwrap();
        symlink(
            outside.path().join("private.dat"),
            source.path().join("linked.dat"),
        )
        .unwrap();

        let output = tempfile::tempdir().unwrap();
        let archive = output.path().join("symlink.zip");
        assert!(matches!(
            create_backup(source.path(), &archive, &BackupLimits::default()),
            Err(BackupError::SourceSymlink(_))
        ));
        assert!(!archive.exists());
    }

    #[test]
    fn backup_output_cannot_be_created_inside_its_source_tree() {
        let source = tempfile::tempdir().unwrap();
        fs::write(source.path().join("save.dat"), b"world").unwrap();
        let archive = source.path().join("backup.zip");

        assert!(matches!(
            create_backup(source.path(), &archive, &BackupLimits::default()),
            Err(BackupError::InvalidDestination)
        ));
    }

    #[test]
    fn rejects_zip64_archives_across_verify_plan_and_restore() {
        let temp = tempfile::tempdir().unwrap();
        let mut locator_bytes = Vec::with_capacity(42);
        locator_bytes.extend_from_slice(&[0x50, 0x4b, 0x06, 0x07]);
        locator_bytes.extend_from_slice(&[0_u8; 16]);
        locator_bytes.extend_from_slice(&[0x50, 0x4b, 0x05, 0x06]);
        locator_bytes.extend_from_slice(&[0_u8; 18]);
        let mut sentinel_bytes = Vec::with_capacity(22);
        sentinel_bytes.extend_from_slice(&[0x50, 0x4b, 0x05, 0x06]);
        sentinel_bytes.extend_from_slice(&[0_u8; 12]);
        sentinel_bytes.extend_from_slice(&u32::MAX.to_le_bytes());
        sentinel_bytes.extend_from_slice(&0_u16.to_le_bytes());

        for (name, bytes) in [
            ("zip64-locator.zip", locator_bytes),
            ("zip64-sentinel.zip", sentinel_bytes),
        ] {
            let archive = temp.path().join(name);
            fs::write(&archive, &bytes).unwrap();
            let destination = temp.path().join(format!("restored-{name}"));
            assert!(matches!(
                verify_backup(&archive, &BackupLimits::default()),
                Err(BackupError::Archive(ArchiveError::UnsupportedZip64))
            ));
            assert!(matches!(
                plan_restore(&archive, &destination, &BackupLimits::default()),
                Err(BackupError::Archive(ArchiveError::UnsupportedZip64))
            ));
            assert!(matches!(
                restore_backup(&archive, &destination, &BackupLimits::default()),
                Err(BackupError::Archive(ArchiveError::UnsupportedZip64))
            ));
            assert!(!destination.exists());
        }
    }
}
