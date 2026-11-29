use std::error::Error;
use std::fmt;

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct SafeArchivePath(String);

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ArchivePathError {
    Empty,
    ContainsNullByte,
    AbsolutePath,
    EmptySegment,
    ParentDirectoryTraversal,
    ColonInSegment,
}

impl fmt::Display for ArchivePathError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{self:?}")
    }
}

impl Error for ArchivePathError {}

impl SafeArchivePath {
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
        for segment in path.split('/') {
            match segment {
                "" => return Err(ArchivePathError::EmptySegment),
                ".." => return Err(ArchivePathError::ParentDirectoryTraversal),
                _ if segment.contains(':') => return Err(ArchivePathError::ColonInSegment),
                _ => {}
            }
        }
        Ok(Self(path.to_owned()))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

#[cfg(test)]
mod tests {
    use super::{ArchivePathError, SafeArchivePath};

    #[test]
    fn rejects_parent_traversal() {
        assert_eq!(
            SafeArchivePath::parse("../outside"),
            Err(ArchivePathError::ParentDirectoryTraversal)
        );
    }

    #[test]
    fn normalizes_backslash_separators() {
        let path = SafeArchivePath::parse("worlds\\save\\level.dat").unwrap();
        assert_eq!(path.as_str(), "worlds/save/level.dat");
    }
}
