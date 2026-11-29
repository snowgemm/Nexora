use std::error::Error;
use std::fmt;
use std::path::{Path, PathBuf};

const MAX_PATH_BYTES: usize = 4_096;
const MAX_SEGMENT_BYTES: usize = 255;

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct SafeArchivePath(String);

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ArchivePathError {
    Empty,
    ContainsNullByte,
    AbsolutePath,
    EmptySegment,
    CurrentDirectorySegment,
    ParentDirectoryTraversal,
    InvalidCharacter,
    TrailingDotOrSpace,
    ReservedDeviceName,
    SegmentTooLong,
    PathTooLong,
}

impl fmt::Display for ArchivePathError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let message = match self {
            Self::Empty => "archive path is empty",
            Self::ContainsNullByte => "archive path contains a null byte",
            Self::AbsolutePath => "absolute archive paths are not allowed",
            Self::EmptySegment => "archive path contains an empty segment",
            Self::CurrentDirectorySegment => "current-directory segments are not allowed",
            Self::ParentDirectoryTraversal => "parent-directory traversal is not allowed",
            Self::InvalidCharacter => {
                "archive path contains a character not supported on all target platforms"
            }
            Self::TrailingDotOrSpace => "path segments cannot end in a dot or space",
            Self::ReservedDeviceName => "archive path contains a reserved Windows device name",
            Self::SegmentTooLong => "archive path segment exceeds 255 bytes",
            Self::PathTooLong => "archive path exceeds 4096 bytes",
        };
        f.write_str(message)
    }
}

impl Error for ArchivePathError {}

impl SafeArchivePath {
    /// Validates a relative, portable path and normalizes separators to '/'.
    /// A single trailing slash is accepted for directory entries.
    pub fn parse(input: &str) -> Result<Self, ArchivePathError> {
        if input.is_empty() {
            return Err(ArchivePathError::Empty);
        }
        if input.bytes().any(|byte| byte == 0) {
            return Err(ArchivePathError::ContainsNullByte);
        }

        let normalized = input.replace('\\', "/");
        let bytes = normalized.as_bytes();
        let drive_path = bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':';
        if normalized.starts_with('/') || drive_path {
            return Err(ArchivePathError::AbsolutePath);
        }

        let path = normalized.strip_suffix('/').unwrap_or(&normalized);
        if path.is_empty() {
            return Err(ArchivePathError::AbsolutePath);
        }
        if path.len() > MAX_PATH_BYTES {
            return Err(ArchivePathError::PathTooLong);
        }

        for segment in path.split('/') {
            if segment.is_empty() {
                return Err(ArchivePathError::EmptySegment);
            }
            if segment == "." {
                return Err(ArchivePathError::CurrentDirectorySegment);
            }
            if segment == ".." {
                return Err(ArchivePathError::ParentDirectoryTraversal);
            }
            if segment.len() > MAX_SEGMENT_BYTES {
                return Err(ArchivePathError::SegmentTooLong);
            }
            if segment.ends_with('.') || segment.ends_with(' ') {
                return Err(ArchivePathError::TrailingDotOrSpace);
            }
            if segment.chars().any(|character| {
                character.is_control()
                    || matches!(character, '<' | '>' | ':' | '"' | '|' | '?' | '*')
            }) {
                return Err(ArchivePathError::InvalidCharacter);
            }
            if is_reserved_device_name(segment) {
                return Err(ArchivePathError::ReservedDeviceName);
            }
        }

        Ok(Self(path.to_owned()))
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }

    pub(crate) fn join_under(&self, root: &Path) -> PathBuf {
        self.0
            .split('/')
            .fold(root.to_path_buf(), |path, segment| path.join(segment))
    }
}

impl fmt::Display for SafeArchivePath {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

fn is_reserved_device_name(segment: &str) -> bool {
    let stem = segment
        .split('.')
        .next()
        .unwrap_or(segment)
        .trim_end_matches([' ', '.'])
        .to_ascii_uppercase();

    matches!(
        stem.as_str(),
        "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$"
    ) || ["COM", "LPT"].iter().any(|prefix| {
        stem.strip_prefix(*prefix).is_some_and(|suffix| {
            matches!(suffix, "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9")
                || matches!(suffix, "¹" | "²" | "³")
        })
    })
}

#[cfg(test)]
mod tests {
    use super::{ArchivePathError, SafeArchivePath};

    #[test]
    fn normalizes_relative_paths() {
        let path = SafeArchivePath::parse("worlds\\save\\level.dat").unwrap();
        assert_eq!(path.as_str(), "worlds/save/level.dat");
    }

    #[test]
    fn allows_one_trailing_directory_separator() {
        let path = SafeArchivePath::parse("resource_packs/").unwrap();
        assert_eq!(path.as_str(), "resource_packs");
    }

    #[test]
    fn rejects_absolute_paths_and_parent_traversal() {
        assert_eq!(
            SafeArchivePath::parse("/etc/passwd"),
            Err(ArchivePathError::AbsolutePath)
        );
        assert_eq!(
            SafeArchivePath::parse("C:\\Windows\\system.ini"),
            Err(ArchivePathError::AbsolutePath)
        );
        assert_eq!(
            SafeArchivePath::parse("../outside"),
            Err(ArchivePathError::ParentDirectoryTraversal)
        );
        assert_eq!(
            SafeArchivePath::parse("worlds/../../outside"),
            Err(ArchivePathError::ParentDirectoryTraversal)
        );
        assert_eq!(
            SafeArchivePath::parse("./level.dat"),
            Err(ArchivePathError::CurrentDirectorySegment)
        );
    }

    #[test]
    fn rejects_windows_invalid_and_reserved_names() {
        assert_eq!(
            SafeArchivePath::parse("mods/file?.zip"),
            Err(ArchivePathError::InvalidCharacter)
        );
        assert_eq!(
            SafeArchivePath::parse("worlds/save."),
            Err(ArchivePathError::TrailingDotOrSpace)
        );
        assert_eq!(
            SafeArchivePath::parse("CON.txt"),
            Err(ArchivePathError::ReservedDeviceName)
        );
        assert_eq!(
            SafeArchivePath::parse("packs/Lpt9"),
            Err(ArchivePathError::ReservedDeviceName)
        );
        assert_eq!(
            SafeArchivePath::parse("packs/COM¹.log"),
            Err(ArchivePathError::ReservedDeviceName)
        );
    }

    #[test]
    fn rejects_empty_segments_and_null_bytes() {
        assert_eq!(
            SafeArchivePath::parse("worlds//level.dat"),
            Err(ArchivePathError::EmptySegment)
        );
        assert_eq!(
            SafeArchivePath::parse("world\0/level.dat"),
            Err(ArchivePathError::ContainsNullByte)
        );
    }

    #[test]
    fn rejects_long_segments_and_paths() {
        assert_eq!(
            SafeArchivePath::parse(&format!("{}.dat", "a".repeat(256))),
            Err(ArchivePathError::SegmentTooLong)
        );
        assert_eq!(
            SafeArchivePath::parse(&"a/".repeat(2_100)),
            Err(ArchivePathError::PathTooLong)
        );
    }
}
