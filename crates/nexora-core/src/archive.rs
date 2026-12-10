use crate::archive_path::{ArchivePathError, SafeArchivePath};
use std::collections::{HashMap, HashSet};
use std::error::Error;
use std::fmt;
use std::fs::{self, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use tempfile::Builder;
use zip::{CompressionMethod, ZipArchive};

const EOCD_MIN_BYTES: usize = 22;
const MAX_EOCD_COMMENT_BYTES: usize = 65_535;
const ZIP64_SENTINEL_U16: u16 = u16::MAX;
const ZIP64_SENTINEL_U32: u32 = u32::MAX;
const EOCD_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x05, 0x06];
const ZIP64_LOCATOR_BYTES: usize = 20;
const ZIP64_LOCATOR_SIGNATURE: [u8; 4] = [0x50, 0x4b, 0x06, 0x07];

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct ArchiveLimits {
    pub max_archive_bytes: u64,
    pub max_central_directory_bytes: u64,
    pub max_entries: usize,
    pub max_entry_uncompressed_bytes: u64,
    pub max_total_uncompressed_bytes: u64,
}

impl Default for ArchiveLimits {
    fn default() -> Self {
        Self {
            max_archive_bytes: 1024 * 1024 * 1024,
            max_central_directory_bytes: 64 * 1024 * 1024,
            max_entries: 50_000,
            max_entry_uncompressed_bytes: 1024 * 1024 * 1024,
            max_total_uncompressed_bytes: 4 * 1024 * 1024 * 1024,
        }
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ArchiveEntryKind {
    File,
    Directory,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct ArchiveEntryInfo {
    pub path: SafeArchivePath,
    pub kind: ArchiveEntryKind,
    pub compressed_size: u64,
    pub uncompressed_size: u64,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct ArchiveInspection {
    pub archive_size_bytes: u64,
    pub entries: Vec<ArchiveEntryInfo>,
    pub file_count: usize,
    pub directory_count: usize,
    pub total_uncompressed_bytes: u64,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct ArchiveExtractionReport {
    pub destination: PathBuf,
    pub file_count: usize,
    pub directory_count: usize,
    pub total_uncompressed_bytes: u64,
}

#[derive(Debug)]
pub enum ArchiveError {
    Io(io::Error),
    Zip(zip::result::ZipError),
    MissingEndOfCentralDirectory,
    InvalidCentralDirectory,
    MultiDiskArchive,
    UnsupportedZip64,
    ArchiveSizeExceeded {
        actual: u64,
        limit: u64,
    },
    CentralDirectorySizeExceeded {
        actual: u64,
        limit: u64,
    },
    EntryCountExceeded {
        actual: usize,
        limit: usize,
    },
    EntrySizeExceeded {
        path: String,
        actual: u64,
        limit: u64,
    },
    TotalSizeExceeded {
        actual: u64,
        limit: u64,
    },
    UnsafeEntryPath {
        path: String,
        reason: ArchivePathError,
    },
    SymlinkEntry(String),
    EncryptedEntry(String),
    UnsupportedEntry(String),
    UnsupportedCompression {
        path: String,
        method: String,
    },
    NonEmptyDirectory(String),
    DuplicateArchiveNames,
    DuplicateEntry(String),
    OverlappingEntries,
    PathTypeConflict(String),
    SizeMismatch {
        path: String,
        expected: u64,
        actual: u64,
    },
    InvalidDestination,
    DestinationExists(PathBuf),
}

impl fmt::Display for ArchiveError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => write!(f, "archive filesystem operation failed: {error}"),
            Self::Zip(error) => write!(f, "invalid or unreadable ZIP archive: {error}"),
            Self::MissingEndOfCentralDirectory => {
                f.write_str("ZIP end-of-central-directory record is missing or malformed")
            }
            Self::InvalidCentralDirectory => {
                f.write_str("ZIP central-directory offsets or lengths are invalid")
            }
            Self::MultiDiskArchive => f.write_str("multi-disk ZIP archives are not supported"),
            Self::UnsupportedZip64 => {
                f.write_str("ZIP64 archives are not supported by this bounded initial reader")
            }
            Self::ArchiveSizeExceeded { actual, limit } => {
                write!(f, "archive is {actual} bytes; limit is {limit} bytes")
            }
            Self::CentralDirectorySizeExceeded { actual, limit } => {
                write!(
                    f,
                    "central directory is {actual} bytes; limit is {limit} bytes"
                )
            }
            Self::EntryCountExceeded { actual, limit } => {
                write!(f, "archive contains {actual} entries; limit is {limit}")
            }
            Self::EntrySizeExceeded {
                path,
                actual,
                limit,
            } => {
                write!(
                    f,
                    "entry '{path}' expands to {actual} bytes; per-entry limit is {limit}"
                )
            }
            Self::TotalSizeExceeded { actual, limit } => {
                write!(
                    f,
                    "archive expands to {actual} bytes; total limit is {limit}"
                )
            }
            Self::UnsafeEntryPath { path, reason } => {
                write!(f, "unsafe archive entry path '{path}': {reason}")
            }
            Self::SymlinkEntry(path) => {
                write!(f, "symbolic-link entries are not accepted: '{path}'")
            }
            Self::EncryptedEntry(path) => {
                write!(f, "encrypted ZIP entries are not supported: '{path}'")
            }
            Self::UnsupportedEntry(path) => write!(f, "unsupported ZIP entry type: '{path}'"),
            Self::UnsupportedCompression { path, method } => {
                write!(f, "unsupported compression method '{method}' for '{path}'")
            }
            Self::NonEmptyDirectory(path) => {
                write!(f, "directory entry unexpectedly contains data: '{path}'")
            }
            Self::DuplicateArchiveNames => {
                f.write_str("ZIP central directory contains duplicate entry names")
            }
            Self::DuplicateEntry(path) => write!(f, "duplicate archive path: '{path}'"),
            Self::OverlappingEntries => {
                f.write_str("ZIP entries overlap in their headers or compressed data")
            }
            Self::PathTypeConflict(path) => {
                write!(
                    f,
                    "archive path conflicts with a file/directory parent: '{path}'"
                )
            }
            Self::SizeMismatch {
                path,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "entry '{path}' declared {expected} bytes but produced {actual}"
                )
            }
            Self::InvalidDestination => {
                f.write_str("destination must have an existing parent directory and a file name")
            }
            Self::DestinationExists(path) => {
                write!(
                    f,
                    "destination already exists and will not be overwritten: {}",
                    path.display()
                )
            }
        }
    }
}

impl Error for ArchiveError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Io(error) => Some(error),
            Self::Zip(error) => Some(error),
            Self::UnsafeEntryPath { reason, .. } => Some(reason),
            _ => None,
        }
    }
}

impl From<io::Error> for ArchiveError {
    fn from(error: io::Error) -> Self {
        Self::Io(error)
    }
}

impl From<zip::result::ZipError> for ArchiveError {
    fn from(error: zip::result::ZipError) -> Self {
        Self::Zip(error)
    }
}

/// Reads ZIP metadata and validates every entry without extracting file contents.
pub fn inspect_zip<R: Read + Seek>(
    reader: R,
    limits: &ArchiveLimits,
) -> Result<ArchiveInspection, ArchiveError> {
    let (_, inspection) = open_and_inspect(reader, limits)?;
    Ok(inspection)
}

/// Validates a ZIP archive, extracts it into a private staging directory, then
/// promotes the completed directory to the destination.
///
/// The destination parent must already exist. Existing destinations are never
/// intentionally replaced. The caller must prevent concurrent modification of
/// the destination parent while extraction is running.
pub fn extract_zip<R: Read + Seek>(
    reader: R,
    destination: impl AsRef<Path>,
    limits: &ArchiveLimits,
) -> Result<ArchiveExtractionReport, ArchiveError> {
    let (mut archive, inspection) = open_and_inspect(reader, limits)?;
    let destination = resolve_new_destination(destination.as_ref())?;
    let parent = destination
        .parent()
        .ok_or(ArchiveError::InvalidDestination)?;

    let staging = Builder::new()
        .prefix(".nexora-staging-")
        .tempdir_in(parent)?;

    restrict_staging_permissions(staging.path())?;
    let mut total_written = 0_u64;

    for (index, metadata) in inspection.entries.iter().enumerate() {
        let mut entry = archive.by_index(index)?;
        let output_path = metadata.path.join_under(staging.path());

        match metadata.kind {
            ArchiveEntryKind::Directory => {
                fs::create_dir_all(&output_path)?;
            }
            ArchiveEntryKind::File => {
                if let Some(output_parent) = output_path.parent() {
                    fs::create_dir_all(output_parent)?;
                }

                let mut output = OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(&output_path)?;

                let remaining_total = limits
                    .max_total_uncompressed_bytes
                    .saturating_sub(total_written);
                let read_limit = metadata
                    .uncompressed_size
                    .min(limits.max_entry_uncompressed_bytes)
                    .min(remaining_total);

                let mut limited = (&mut entry).take(read_limit.saturating_add(1));
                let actual_size = io::copy(&mut limited, &mut output)?;

                if actual_size != metadata.uncompressed_size {
                    return Err(ArchiveError::SizeMismatch {
                        path: metadata.path.as_str().to_owned(),
                        expected: metadata.uncompressed_size,
                        actual: actual_size,
                    });
                }

                output.flush()?;
                total_written = total_written.checked_add(actual_size).ok_or(
                    ArchiveError::TotalSizeExceeded {
                        actual: u64::MAX,
                        limit: limits.max_total_uncompressed_bytes,
                    },
                )?;
            }
        }
    }

    if total_written != inspection.total_uncompressed_bytes {
        return Err(ArchiveError::TotalSizeExceeded {
            actual: total_written,
            limit: inspection.total_uncompressed_bytes,
        });
    }

    prepare_staging_for_promotion(staging.path())?;
    ensure_destination_absent(&destination)?;
    let staging_path = staging.keep();

    if let Err(error) = fs::rename(&staging_path, &destination) {
        let _ = fs::remove_dir_all(&staging_path);
        return Err(ArchiveError::Io(error));
    }

    Ok(ArchiveExtractionReport {
        destination,
        file_count: inspection.file_count,
        directory_count: inspection.directory_count,
        total_uncompressed_bytes: total_written,
    })
}

fn open_and_inspect<R: Read + Seek>(
    mut reader: R,
    limits: &ArchiveLimits,
) -> Result<(ZipArchive<R>, ArchiveInspection), ArchiveError> {
    let archive_size_bytes = reader.seek(SeekFrom::End(0))?;
    if archive_size_bytes > limits.max_archive_bytes {
        return Err(ArchiveError::ArchiveSizeExceeded {
            actual: archive_size_bytes,
            limit: limits.max_archive_bytes,
        });
    }

    preflight_central_directory(&mut reader, archive_size_bytes, limits)?;
    reader.seek(SeekFrom::Start(0))?;

    let mut archive = ZipArchive::new(reader)?;
    if archive.has_duplicate_names() {
        return Err(ArchiveError::DuplicateArchiveNames);
    }
    if archive.has_overlapping_entries()? {
        return Err(ArchiveError::OverlappingEntries);
    }

    let entry_count = archive.len();
    if entry_count > limits.max_entries {
        return Err(ArchiveError::EntryCountExceeded {
            actual: entry_count,
            limit: limits.max_entries,
        });
    }

    let mut entries = Vec::with_capacity(entry_count);
    let mut seen: HashMap<String, ArchiveEntryKind> = HashMap::with_capacity(entry_count);
    let mut ancestors_with_children: HashSet<String> = HashSet::new();
    let mut file_count = 0_usize;
    let mut directory_count = 0_usize;
    let mut total_uncompressed_bytes = 0_u64;

    for index in 0..entry_count {
        let entry = archive.by_index(index)?;
        let raw_name = entry.name()?.into_owned();

        if entry.encrypted() {
            return Err(ArchiveError::EncryptedEntry(raw_name));
        }
        if entry.is_symlink() {
            return Err(ArchiveError::SymlinkEntry(raw_name));
        }
        if entry.enclosed_name().is_none() {
            return Err(ArchiveError::UnsafeEntryPath {
                path: raw_name,
                reason: ArchivePathError::AbsolutePath,
            });
        }

        let path =
            SafeArchivePath::parse(&raw_name).map_err(|reason| ArchiveError::UnsafeEntryPath {
                path: raw_name.clone(),
                reason,
            })?;

        let kind = if entry.is_dir() {
            ArchiveEntryKind::Directory
        } else if entry.is_file() {
            ArchiveEntryKind::File
        } else {
            return Err(ArchiveError::UnsupportedEntry(raw_name));
        };

        match entry.compression() {
            CompressionMethod::Stored | CompressionMethod::Deflated => {}
            method => {
                return Err(ArchiveError::UnsupportedCompression {
                    path: raw_name,
                    method: format!("{method:?}"),
                });
            }
        }

        let compressed_size = entry.compressed_size();
        let uncompressed_size = entry.size();

        if kind == ArchiveEntryKind::Directory && (compressed_size != 0 || uncompressed_size != 0) {
            return Err(ArchiveError::NonEmptyDirectory(raw_name));
        }

        if kind == ArchiveEntryKind::File && uncompressed_size > limits.max_entry_uncompressed_bytes
        {
            return Err(ArchiveError::EntrySizeExceeded {
                path: raw_name,
                actual: uncompressed_size,
                limit: limits.max_entry_uncompressed_bytes,
            });
        }

        let new_total = total_uncompressed_bytes
            .checked_add(uncompressed_size)
            .ok_or(ArchiveError::TotalSizeExceeded {
                actual: u64::MAX,
                limit: limits.max_total_uncompressed_bytes,
            })?;
        if new_total > limits.max_total_uncompressed_bytes {
            return Err(ArchiveError::TotalSizeExceeded {
                actual: new_total,
                limit: limits.max_total_uncompressed_bytes,
            });
        }
        total_uncompressed_bytes = new_total;

        // Lowercase keys so case-only collisions are rejected on Windows too.
        let key = path.as_str().to_lowercase();
        if seen.contains_key(&key) {
            return Err(ArchiveError::DuplicateEntry(raw_name));
        }

        for (separator_index, _) in key.match_indices('/') {
            let parent_key = &key[..separator_index];
            if seen.get(parent_key) == Some(&ArchiveEntryKind::File) {
                return Err(ArchiveError::PathTypeConflict(raw_name));
            }
        }

        if kind == ArchiveEntryKind::File && ancestors_with_children.contains(&key) {
            return Err(ArchiveError::PathTypeConflict(raw_name));
        }

        for (separator_index, _) in key.match_indices('/') {
            ancestors_with_children.insert(key[..separator_index].to_owned());
        }
        seen.insert(key, kind);

        match kind {
            ArchiveEntryKind::File => file_count += 1,
            ArchiveEntryKind::Directory => directory_count += 1,
        }

        entries.push(ArchiveEntryInfo {
            path,
            kind,
            compressed_size,
            uncompressed_size,
        });
    }

    Ok((
        archive,
        ArchiveInspection {
            archive_size_bytes,
            entries,
            file_count,
            directory_count,
            total_uncompressed_bytes,
        },
    ))
}

fn preflight_central_directory<R: Read + Seek>(
    reader: &mut R,
    archive_size_bytes: u64,
    limits: &ArchiveLimits,
) -> Result<(), ArchiveError> {
    let maximum_tail = EOCD_MIN_BYTES + MAX_EOCD_COMMENT_BYTES + ZIP64_LOCATOR_BYTES;
    let tail_len = archive_size_bytes.min(maximum_tail as u64) as usize;
    if tail_len < EOCD_MIN_BYTES {
        return Err(ArchiveError::MissingEndOfCentralDirectory);
    }

    reader.seek(SeekFrom::End(-(tail_len as i64)))?;
    let mut tail = vec![0_u8; tail_len];
    reader.read_exact(&mut tail)?;

    let eocd_index = (0..=tail.len() - EOCD_MIN_BYTES)
        .rev()
        .find(|index| {
            tail[*index..*index + 4] == EOCD_SIGNATURE
                && read_u16(&tail, *index + 20).is_some_and(|comment_len| {
                    *index + EOCD_MIN_BYTES + comment_len as usize == tail.len()
                })
        })
        .ok_or(ArchiveError::MissingEndOfCentralDirectory)?;

    if eocd_index >= ZIP64_LOCATOR_BYTES
        && tail[eocd_index - ZIP64_LOCATOR_BYTES..eocd_index - ZIP64_LOCATOR_BYTES + 4]
            == ZIP64_LOCATOR_SIGNATURE
    {
        return Err(ArchiveError::UnsupportedZip64);
    }

    let disk_number =
        read_u16(&tail, eocd_index + 4).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;
    let central_directory_disk =
        read_u16(&tail, eocd_index + 6).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;
    let entries_on_disk =
        read_u16(&tail, eocd_index + 8).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;
    let total_entries =
        read_u16(&tail, eocd_index + 10).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;
    let central_directory_bytes =
        read_u32(&tail, eocd_index + 12).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;
    let central_directory_offset =
        read_u32(&tail, eocd_index + 16).ok_or(ArchiveError::MissingEndOfCentralDirectory)?;

    if disk_number != 0 || central_directory_disk != 0 || entries_on_disk != total_entries {
        return Err(ArchiveError::MultiDiskArchive);
    }

    if total_entries == ZIP64_SENTINEL_U16
        || central_directory_bytes == ZIP64_SENTINEL_U32
        || central_directory_offset == ZIP64_SENTINEL_U32
    {
        return Err(ArchiveError::UnsupportedZip64);
    }

    let total_entries = usize::from(total_entries);
    if total_entries > limits.max_entries {
        return Err(ArchiveError::EntryCountExceeded {
            actual: total_entries,
            limit: limits.max_entries,
        });
    }

    let central_directory_bytes = u64::from(central_directory_bytes);
    if central_directory_bytes > limits.max_central_directory_bytes {
        return Err(ArchiveError::CentralDirectorySizeExceeded {
            actual: central_directory_bytes,
            limit: limits.max_central_directory_bytes,
        });
    }

    let central_directory_end = u64::from(central_directory_offset)
        .checked_add(central_directory_bytes)
        .ok_or(ArchiveError::InvalidCentralDirectory)?;
    let end_of_directory_record = archive_size_bytes - tail_len as u64 + eocd_index as u64;
    if central_directory_end > end_of_directory_record {
        return Err(ArchiveError::InvalidCentralDirectory);
    }

    Ok(())
}

fn read_u16(bytes: &[u8], offset: usize) -> Option<u16> {
    let value = bytes.get(offset..offset.checked_add(2)?)?;
    Some(u16::from_le_bytes([value[0], value[1]]))
}

fn read_u32(bytes: &[u8], offset: usize) -> Option<u32> {
    let value = bytes.get(offset..offset.checked_add(4)?)?;
    Some(u32::from_le_bytes([value[0], value[1], value[2], value[3]]))
}

fn resolve_new_destination(destination: &Path) -> Result<PathBuf, ArchiveError> {
    let file_name = destination
        .file_name()
        .filter(|name| !name.is_empty())
        .ok_or(ArchiveError::InvalidDestination)?;

    let parent = destination.parent().unwrap_or(Path::new("."));
    let parent = if parent.as_os_str().is_empty() {
        Path::new(".")
    } else {
        parent
    };
    let canonical_parent = fs::canonicalize(parent)?;
    if !canonical_parent.is_dir() {
        return Err(ArchiveError::InvalidDestination);
    }

    let resolved = canonical_parent.join(file_name);
    ensure_destination_absent(&resolved)?;
    Ok(resolved)
}

fn ensure_destination_absent(destination: &Path) -> Result<(), ArchiveError> {
    match fs::symlink_metadata(destination) {
        Ok(_) => Err(ArchiveError::DestinationExists(destination.to_path_buf())),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(ArchiveError::Io(error)),
    }
}

#[cfg(unix)]
fn restrict_staging_permissions(path: &Path) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(path, fs::Permissions::from_mode(0o700))
}

#[cfg(not(unix))]
fn restrict_staging_permissions(_path: &Path) -> io::Result<()> {
    Ok(())
}

#[cfg(unix)]
fn prepare_staging_for_promotion(path: &Path) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(path, fs::Permissions::from_mode(0o755))
}

#[cfg(not(unix))]
fn prepare_staging_for_promotion(_path: &Path) -> io::Result<()> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{ArchiveEntryKind, ArchiveError, ArchiveLimits, extract_zip, inspect_zip};
    use std::fs;
    use std::io::{Cursor, Write};
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    fn make_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let cursor = Cursor::new(Vec::new());
        let mut writer = ZipWriter::new(cursor);
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

        for (name, content) in entries {
            writer.start_file(*name, options).unwrap();
            writer.write_all(content).unwrap();
        }

        writer.finish().unwrap().into_inner()
    }

    #[test]
    fn inspects_entry_metadata_and_sizes() {
        let bytes = make_zip(&[("world/level.dat", b"level"), ("world/db/chunk", b"chunk")]);
        let report = inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()).unwrap();

        assert_eq!(report.file_count, 2);
        assert_eq!(report.directory_count, 0);
        assert_eq!(report.total_uncompressed_bytes, 10);
        assert_eq!(report.entries[0].kind, ArchiveEntryKind::File);
    }

    #[test]
    fn extracts_to_a_new_directory() {
        let bytes = make_zip(&[("world/level.dat", b"level-data")]);
        let parent = tempdir().unwrap();
        let destination = parent.path().join("restored-world");

        let report =
            extract_zip(Cursor::new(bytes), &destination, &ArchiveLimits::default()).unwrap();

        assert_eq!(
            fs::canonicalize(&report.destination).unwrap(),
            fs::canonicalize(&destination).unwrap()
        );
        assert_eq!(
            fs::read(destination.join("world/level.dat")).unwrap(),
            b"level-data"
        );
        assert_eq!(report.total_uncompressed_bytes, 10);
    }

    #[test]
    fn rejects_parent_traversal_before_creating_output() {
        let bytes = make_zip(&[("../outside.txt", b"nope")]);
        let parent = tempdir().unwrap();
        let destination = parent.path().join("output");

        let result = extract_zip(Cursor::new(bytes), &destination, &ArchiveLimits::default());

        assert!(matches!(result, Err(ArchiveError::UnsafeEntryPath { .. })));
        assert!(!destination.exists());
        assert!(!parent.path().join("outside.txt").exists());
    }

    #[test]
    fn rejects_file_and_child_path_conflicts() {
        let bytes = make_zip(&[("packs", b"file"), ("packs/addon.mcpack", b"data")]);
        let result = inspect_zip(Cursor::new(bytes), &ArchiveLimits::default());
        assert!(matches!(result, Err(ArchiveError::PathTypeConflict(_))));
    }

    #[test]
    fn rejects_case_only_path_collisions() {
        let bytes = make_zip(&[
            ("World/Level.dat", b"first"),
            ("world/level.dat", b"second"),
        ]);
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::DuplicateEntry(_))
        ));
    }

    #[test]
    fn enforces_entry_and_total_expansion_limits() {
        let bytes = make_zip(&[("large.txt", b"123456")]);
        let per_entry_limit = ArchiveLimits {
            max_entry_uncompressed_bytes: 5,
            ..ArchiveLimits::default()
        };
        assert!(matches!(
            inspect_zip(Cursor::new(bytes.clone()), &per_entry_limit),
            Err(ArchiveError::EntrySizeExceeded { .. })
        ));

        let total_limit = ArchiveLimits {
            max_entry_uncompressed_bytes: 10,
            max_total_uncompressed_bytes: 5,
            ..ArchiveLimits::default()
        };
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &total_limit),
            Err(ArchiveError::TotalSizeExceeded { .. })
        ));
    }

    #[test]
    fn rejects_archives_over_the_compressed_size_limit() {
        let bytes = make_zip(&[("entry.txt", b"content")]);
        let limits = ArchiveLimits {
            max_archive_bytes: 1,
            ..ArchiveLimits::default()
        };

        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &limits),
            Err(ArchiveError::ArchiveSizeExceeded { .. })
        ));
    }

    #[test]
    fn rejects_archives_with_too_many_entries_before_zip_indexing() {
        let bytes = make_zip(&[("one.txt", b"1"), ("two.txt", b"2")]);
        let limits = ArchiveLimits {
            max_entries: 1,
            ..ArchiveLimits::default()
        };

        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &limits),
            Err(ArchiveError::EntryCountExceeded { .. })
        ));
    }

    #[test]
    fn enforces_central_directory_size_limit_before_zip_indexing() {
        let bytes = make_zip(&[("entry.txt", b"content")]);
        let limits = ArchiveLimits {
            max_central_directory_bytes: 1,
            ..ArchiveLimits::default()
        };

        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &limits),
            Err(ArchiveError::CentralDirectorySizeExceeded { .. })
        ));
    }

    #[test]
    fn refuses_to_overwrite_an_existing_destination() {
        let bytes = make_zip(&[("new.txt", b"new")]);
        let parent = tempdir().unwrap();
        let destination = parent.path().join("existing");
        fs::create_dir(&destination).unwrap();
        fs::write(destination.join("keep.txt"), b"keep").unwrap();

        let result = extract_zip(Cursor::new(bytes), &destination, &ArchiveLimits::default());

        assert!(matches!(result, Err(ArchiveError::DestinationExists(_))));
        assert_eq!(fs::read(destination.join("keep.txt")).unwrap(), b"keep");
    }

    #[test]
    fn rejects_symbolic_link_entries() {
        let cursor = Cursor::new(Vec::new());
        let mut writer = ZipWriter::new(cursor);
        writer
            .add_symlink("link", "../outside", SimpleFileOptions::default())
            .unwrap();
        let bytes = writer.finish().unwrap().into_inner();

        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::SymlinkEntry(_))
        ));
    }

    #[test]
    fn rejects_overlapping_entries() {
        let cursor = Cursor::new(Vec::new());
        let mut writer = ZipWriter::new(cursor);
        writer
            .start_file("base.txt", SimpleFileOptions::default())
            .unwrap();
        writer.write_all(b"overlap").unwrap();
        writer.shallow_copy_file("base.txt", "copy.txt").unwrap();
        let bytes = writer.finish().unwrap().into_inner();

        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::OverlappingEntries)
        ));
    }

    fn make_raw_eocd(
        entries_on_disk: u16,
        total_entries: u16,
        central_directory_bytes: u32,
        central_directory_offset: u32,
        comment_len: u16,
    ) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(22 + usize::from(comment_len));
        bytes.extend_from_slice(&[0x50, 0x4b, 0x05, 0x06]);
        bytes.extend_from_slice(&0_u16.to_le_bytes());
        bytes.extend_from_slice(&0_u16.to_le_bytes());
        bytes.extend_from_slice(&entries_on_disk.to_le_bytes());
        bytes.extend_from_slice(&total_entries.to_le_bytes());
        bytes.extend_from_slice(&central_directory_bytes.to_le_bytes());
        bytes.extend_from_slice(&central_directory_offset.to_le_bytes());
        bytes.extend_from_slice(&comment_len.to_le_bytes());
        bytes.resize(22 + usize::from(comment_len), 0_u8);
        bytes
    }

    #[test]
    fn rejects_zip64_locator_signature() {
        let mut bytes = Vec::with_capacity(42);
        bytes.extend_from_slice(&[0x50, 0x4b, 0x06, 0x07]);
        bytes.extend_from_slice(&[0_u8; 16]);
        bytes.extend_from_slice(&make_raw_eocd(0, 0, 0, 0, 0));
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::UnsupportedZip64)
        ));
    }

    #[test]
    fn rejects_zip64_locator_with_max_eocd_comment() {
        let mut bytes = Vec::with_capacity(64 + 20 + 22 + usize::from(u16::MAX));
        bytes.extend_from_slice(&[0_u8; 64]);
        bytes.extend_from_slice(&[0x50, 0x4b, 0x06, 0x07]);
        bytes.extend_from_slice(&[0_u8; 16]);
        bytes.extend_from_slice(&make_raw_eocd(0, 0, 0, 0, u16::MAX));
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::UnsupportedZip64)
        ));
    }

    #[test]
    fn rejects_zip64_total_entries_sentinel() {
        let bytes = make_raw_eocd(u16::MAX, u16::MAX, 0, 0, 0);
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::UnsupportedZip64)
        ));
    }

    #[test]
    fn rejects_zip64_central_directory_size_sentinel() {
        let bytes = make_raw_eocd(0, 0, u32::MAX, 0, 0);
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::UnsupportedZip64)
        ));
    }

    #[test]
    fn rejects_zip64_central_directory_offset_sentinel() {
        let bytes = make_raw_eocd(0, 0, 0, u32::MAX, 0);
        assert!(matches!(
            inspect_zip(Cursor::new(bytes), &ArchiveLimits::default()),
            Err(ArchiveError::UnsupportedZip64)
        ));
    }
}
