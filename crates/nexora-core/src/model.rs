use std::error::Error;
use std::fmt;

#[derive(Debug, Clone, Copy, Eq, Hash, PartialEq)]
pub enum GameEdition {
    Java,
    Bedrock,
}

#[derive(Debug, Clone, Copy, Eq, Hash, PartialEq)]
pub enum Platform {
    Android,
    Windows,
    Linux,
    MacOs,
}

#[derive(Debug, Clone, Copy, Eq, Hash, PartialEq)]
pub enum InstallationReadiness {
    Ready,
    NeedsStoragePermission,
    MetadataIncomplete,
    Unsupported,
}

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct InstallationId(String);

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ModelError {
    EmptyInstallationId,
    InvalidInstallationId,
    InstallationIdTooLong,
    EmptyDisplayName,
}

impl fmt::Display for ModelError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let message = match self {
            Self::EmptyInstallationId => "installation ID cannot be empty",
            Self::InvalidInstallationId => "installation ID contains unsupported characters",
            Self::InstallationIdTooLong => "installation ID cannot exceed 128 bytes",
            Self::EmptyDisplayName => "installation display name cannot be empty",
        };
        f.write_str(message)
    }
}

impl Error for ModelError {}

impl InstallationId {
    pub fn new(value: impl Into<String>) -> Result<Self, ModelError> {
        let value = value.into();
        if value.is_empty() {
            return Err(ModelError::EmptyInstallationId);
        }
        if value.len() > 128 {
            return Err(ModelError::InstallationIdTooLong);
        }
        if !value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-' | b':'))
        {
            return Err(ModelError::InvalidInstallationId);
        }
        Ok(Self(value))
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for InstallationId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct InstallationRecord {
    pub id: InstallationId,
    pub edition: GameEdition,
    pub platform: Platform,
    pub display_name: String,
    pub version: Option<String>,
    pub readiness: InstallationReadiness,
}

impl InstallationRecord {
    pub fn new(
        id: InstallationId,
        edition: GameEdition,
        platform: Platform,
        display_name: impl Into<String>,
        version: Option<String>,
        readiness: InstallationReadiness,
    ) -> Result<Self, ModelError> {
        let display_name = display_name.into();
        if display_name.trim().is_empty() {
            return Err(ModelError::EmptyDisplayName);
        }
        Ok(Self {
            id,
            edition,
            platform,
            display_name,
            version,
            readiness,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{
        GameEdition, InstallationId, InstallationReadiness, InstallationRecord, ModelError,
        Platform,
    };

    #[test]
    fn accepts_stable_installation_ids() {
        assert_eq!(
            InstallationId::new("bedrock.android.primary-1")
                .unwrap()
                .as_str(),
            "bedrock.android.primary-1"
        );
    }

    #[test]
    fn rejects_invalid_installation_ids() {
        assert_eq!(
            InstallationId::new(""),
            Err(ModelError::EmptyInstallationId)
        );
        assert_eq!(
            InstallationId::new("../outside"),
            Err(ModelError::InvalidInstallationId)
        );
        assert_eq!(
            InstallationId::new("a".repeat(129)),
            Err(ModelError::InstallationIdTooLong)
        );
    }

    #[test]
    fn builds_installation_records() {
        let record = InstallationRecord::new(
            InstallationId::new("java.windows.main").unwrap(),
            GameEdition::Java,
            Platform::Windows,
            "Main Java profile",
            Some("1.21.11".to_owned()),
            InstallationReadiness::Ready,
        )
        .unwrap();
        assert_eq!(record.edition, GameEdition::Java);
        assert_eq!(record.platform, Platform::Windows);
        assert_eq!(record.version.as_deref(), Some("1.21.11"));
    }

    #[test]
    fn rejects_blank_display_names() {
        let result = InstallationRecord::new(
            InstallationId::new("bedrock.android.main").unwrap(),
            GameEdition::Bedrock,
            Platform::Android,
            "   ",
            None,
            InstallationReadiness::NeedsStoragePermission,
        );
        assert_eq!(result, Err(ModelError::EmptyDisplayName));
    }
}
