use std::error::Error;
use std::fmt;

const MAX_INSTALLATION_ID_BYTES: usize = 128;
const MAX_PROVIDER_ID_BYTES: usize = 64;
const MAX_INSTALLATION_LOCATION_BYTES: usize = 4_096;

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

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum InstallationReadiness {
    Ready,
    NeedsStoragePermission,
    MetadataIncomplete,
    Unsupported,
}

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct InstallationId(String);

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct InstallationProviderId(String);

/// An opaque, platform-owned path or URI reference.
///
/// The Core validates its size and characters but never resolves, opens, or
/// modifies the referenced location. Platform adapters own those operations.
#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct InstallationLocation(String);

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct InstallationProviderBinding {
    pub id: InstallationProviderId,
    pub location: Option<InstallationLocation>,
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ModelError {
    EmptyInstallationId,
    InvalidInstallationId,
    InstallationIdTooLong,
    EmptyProviderId,
    InvalidProviderId,
    ProviderIdTooLong,
    EmptyInstallationLocation,
    InvalidInstallationLocation,
    InstallationLocationTooLong,
    EmptyDisplayName,
}

impl fmt::Display for ModelError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let message = match self {
            Self::EmptyInstallationId => "installation ID cannot be empty",
            Self::InvalidInstallationId => "installation ID contains unsupported characters",
            Self::InstallationIdTooLong => "installation ID cannot exceed 128 bytes",
            Self::EmptyProviderId => "installation provider ID cannot be empty",
            Self::InvalidProviderId => {
                "provider ID must use lowercase ASCII letters, digits, '.', '_' or '-'"
            }
            Self::ProviderIdTooLong => "installation provider ID cannot exceed 64 bytes",
            Self::EmptyInstallationLocation => "installation location cannot be empty",
            Self::InvalidInstallationLocation => {
                "installation location contains a control character"
            }
            Self::InstallationLocationTooLong => "installation location cannot exceed 4096 bytes",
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
        if value.len() > MAX_INSTALLATION_ID_BYTES {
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

impl InstallationProviderId {
    /// Builds a stable, lowercase provider identifier such as `java.official`.
    pub fn new(value: impl Into<String>) -> Result<Self, ModelError> {
        let value = value.into();
        if value.is_empty() {
            return Err(ModelError::EmptyProviderId);
        }
        if value.len() > MAX_PROVIDER_ID_BYTES {
            return Err(ModelError::ProviderIdTooLong);
        }

        let mut bytes = value.bytes();
        let Some(first) = bytes.next() else {
            return Err(ModelError::EmptyProviderId);
        };
        if !first.is_ascii_lowercase() && !first.is_ascii_digit() {
            return Err(ModelError::InvalidProviderId);
        }
        if !bytes.all(|byte| {
            byte.is_ascii_lowercase() || byte.is_ascii_digit() || matches!(byte, b'.' | b'_' | b'-')
        }) {
            return Err(ModelError::InvalidProviderId);
        }

        Ok(Self(value))
    }

    /// Provider used when an installation was registered without discovery metadata.
    #[must_use]
    pub fn manual() -> Self {
        Self("manual".to_owned())
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for InstallationProviderId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

impl InstallationProviderBinding {
    #[must_use]
    pub fn new(id: InstallationProviderId, location: Option<InstallationLocation>) -> Self {
        Self { id, location }
    }

    /// Binding used by profiles registered without a discovery provider.
    #[must_use]
    pub fn manual() -> Self {
        Self::new(InstallationProviderId::manual(), None)
    }
}

impl InstallationLocation {
    /// Stores an opaque local path or provider URI without resolving it.
    pub fn new(value: impl Into<String>) -> Result<Self, ModelError> {
        let value = value.into();
        if value.trim().is_empty() {
            return Err(ModelError::EmptyInstallationLocation);
        }
        if value.len() > MAX_INSTALLATION_LOCATION_BYTES {
            return Err(ModelError::InstallationLocationTooLong);
        }
        if value.chars().any(char::is_control) {
            return Err(ModelError::InvalidInstallationLocation);
        }
        Ok(Self(value))
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for InstallationLocation {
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
    pub provider: InstallationProviderBinding,
}

impl InstallationRecord {
    /// Creates a manually registered record without assuming its location is verified.
    pub fn new(
        id: InstallationId,
        edition: GameEdition,
        platform: Platform,
        display_name: impl Into<String>,
        version: Option<String>,
        readiness: InstallationReadiness,
    ) -> Result<Self, ModelError> {
        Self::with_provider(
            id,
            edition,
            platform,
            display_name,
            version,
            readiness,
            InstallationProviderBinding::manual(),
        )
    }

    /// Creates a record associated with a platform/provider adapter.
    pub fn with_provider(
        id: InstallationId,
        edition: GameEdition,
        platform: Platform,
        display_name: impl Into<String>,
        version: Option<String>,
        readiness: InstallationReadiness,
        provider: InstallationProviderBinding,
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
            provider,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{
        GameEdition, InstallationId, InstallationLocation, InstallationProviderBinding,
        InstallationProviderId, InstallationReadiness, InstallationRecord, ModelError, Platform,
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
    fn validates_provider_ids() {
        assert_eq!(
            InstallationProviderId::new("java.official")
                .unwrap()
                .as_str(),
            "java.official"
        );
        assert_eq!(
            InstallationProviderId::new("manual").unwrap(),
            InstallationProviderId::manual()
        );
        assert_eq!(
            InstallationProviderId::new(""),
            Err(ModelError::EmptyProviderId)
        );
        assert_eq!(
            InstallationProviderId::new("Java.Official"),
            Err(ModelError::InvalidProviderId)
        );
        assert_eq!(
            InstallationProviderId::new("../provider"),
            Err(ModelError::InvalidProviderId)
        );
        assert_eq!(
            InstallationProviderId::new("p".repeat(65)),
            Err(ModelError::ProviderIdTooLong)
        );
    }

    #[test]
    fn validates_opaque_installation_locations() {
        let path = InstallationLocation::new("C:\\Games\\Minecraft").unwrap();
        let uri = InstallationLocation::new(
            "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fdata",
        )
        .unwrap();
        assert_eq!(path.as_str(), "C:\\Games\\Minecraft");
        assert!(uri.as_str().starts_with("content://"));
        assert_eq!(
            InstallationLocation::new("  "),
            Err(ModelError::EmptyInstallationLocation)
        );
        assert_eq!(
            InstallationLocation::new("C:\\Games\\Minecraft\n"),
            Err(ModelError::InvalidInstallationLocation)
        );
        assert_eq!(
            InstallationLocation::new("x".repeat(4097)),
            Err(ModelError::InstallationLocationTooLong)
        );
    }

    #[test]
    fn builds_manual_installation_records() {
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
        assert_eq!(record.provider, InstallationProviderBinding::manual());
    }

    #[test]
    fn builds_provider_backed_installation_records() {
        let record = InstallationRecord::with_provider(
            InstallationId::new("bedrock.android.primary").unwrap(),
            GameEdition::Bedrock,
            Platform::Android,
            "Bedrock Android",
            Some("1.21.100".to_owned()),
            InstallationReadiness::NeedsStoragePermission,
            InstallationProviderBinding::new(
                InstallationProviderId::new("android.package").unwrap(),
                Some(InstallationLocation::new("package:com.mojang.minecraftpe").unwrap()),
            ),
        )
        .unwrap();
        assert_eq!(record.provider.id.as_str(), "android.package");
        assert_eq!(
            record
                .provider
                .location
                .as_ref()
                .map(InstallationLocation::as_str),
            Some("package:com.mojang.minecraftpe")
        );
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
