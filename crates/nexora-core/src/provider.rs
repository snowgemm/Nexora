//! Provider declarations and profile lifecycle contracts.
//!
//! This module contains portable metadata only. It does not load dynamic plugins,
//! inspect platform files, authenticate accounts, or launch game processes.
//! Platform adapters own those operations and register only capabilities they
//! actually implement and have validated.

use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt;

use crate::model::{GameEdition, InstallationProviderId, InstallationRecord, Platform};

const MAX_PROVIDER_DISPLAY_NAME_CHARS: usize = 128;

/// Operations that a provider can perform for an edition/platform pair.
#[derive(Debug, Clone, Copy, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ProviderCapability {
    DiscoverInstallations,
    InspectMetadata,
    ReadContent,
    WriteContent,
    BackupRestore,
}

/// A validated, deterministic set of provider operations.
#[derive(Debug, Clone, Default, Eq, PartialEq)]
pub struct ProviderCapabilities(BTreeSet<ProviderCapability>);

impl ProviderCapabilities {
    /// Creates a capability set and rejects duplicate declarations.
    pub fn new(
        capabilities: impl IntoIterator<Item = ProviderCapability>,
    ) -> Result<Self, ProviderDescriptorError> {
        let mut values = BTreeSet::new();
        for capability in capabilities {
            if !values.insert(capability) {
                return Err(ProviderDescriptorError::DuplicateCapability(capability));
            }
        }
        Ok(Self(values))
    }

    #[must_use]
    pub fn supports(&self, capability: ProviderCapability) -> bool {
        self.0.contains(&capability)
    }

    pub fn iter(&self) -> impl Iterator<Item = ProviderCapability> + '_ {
        self.0.iter().copied()
    }

    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }
}

/// How a provider may start the installed game's runtime.
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum RuntimeLaunchMode {
    /// Launching is not implemented for this provider.
    Unsupported,
    /// Ask the operating system to open the installed game.
    NativeHandoff,
    /// Prepare and start a process managed by Nexora.
    ManagedProcess,
}

/// Runtime operations supported by a provider.
///
/// Runtime provisioning refers to a runtime component such as a Java runtime;
/// it does not grant permission to install or redistribute Minecraft itself.
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct RuntimeCapabilities {
    discover_existing: bool,
    provision: bool,
    launch_mode: RuntimeLaunchMode,
}

impl RuntimeCapabilities {
    #[must_use]
    pub const fn new(
        discover_existing: bool,
        provision: bool,
        launch_mode: RuntimeLaunchMode,
    ) -> Self {
        Self {
            discover_existing,
            provision,
            launch_mode,
        }
    }

    #[must_use]
    pub const fn unsupported() -> Self {
        Self::new(false, false, RuntimeLaunchMode::Unsupported)
    }

    #[must_use]
    pub const fn can_discover_existing(self) -> bool {
        self.discover_existing
    }

    #[must_use]
    pub const fn can_provision(self) -> bool {
        self.provision
    }

    #[must_use]
    pub const fn launch_mode(self) -> RuntimeLaunchMode {
        self.launch_mode
    }

    #[must_use]
    pub const fn can_launch(self) -> bool {
        !matches!(self.launch_mode, RuntimeLaunchMode::Unsupported)
    }
}

/// A provider's stable public declaration for one game edition and platform.
#[derive(Debug, Clone, Eq, PartialEq)]
pub struct ProviderDescriptor {
    id: InstallationProviderId,
    display_name: String,
    edition: GameEdition,
    platform: Platform,
    capabilities: ProviderCapabilities,
    runtime: RuntimeCapabilities,
}

impl ProviderDescriptor {
    pub fn new(
        id: InstallationProviderId,
        display_name: impl Into<String>,
        edition: GameEdition,
        platform: Platform,
        capabilities: ProviderCapabilities,
        runtime: RuntimeCapabilities,
    ) -> Result<Self, ProviderDescriptorError> {
        let display_name = display_name.into();
        if display_name.trim().is_empty() {
            return Err(ProviderDescriptorError::EmptyDisplayName);
        }
        if display_name.chars().count() > MAX_PROVIDER_DISPLAY_NAME_CHARS {
            return Err(ProviderDescriptorError::DisplayNameTooLong);
        }
        if display_name.chars().any(char::is_control) {
            return Err(ProviderDescriptorError::InvalidDisplayName);
        }

        Ok(Self {
            id,
            display_name,
            edition,
            platform,
            capabilities,
            runtime,
        })
    }

    #[must_use]
    pub fn id(&self) -> &InstallationProviderId {
        &self.id
    }

    #[must_use]
    pub fn display_name(&self) -> &str {
        &self.display_name
    }

    #[must_use]
    pub const fn edition(&self) -> GameEdition {
        self.edition
    }

    #[must_use]
    pub const fn platform(&self) -> Platform {
        self.platform
    }

    #[must_use]
    pub fn capabilities(&self) -> &ProviderCapabilities {
        &self.capabilities
    }

    #[must_use]
    pub const fn runtime(&self) -> RuntimeCapabilities {
        self.runtime
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ProviderDescriptorError {
    EmptyDisplayName,
    DisplayNameTooLong,
    InvalidDisplayName,
    DuplicateCapability(ProviderCapability),
}

impl fmt::Display for ProviderDescriptorError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::EmptyDisplayName => f.write_str("provider display name cannot be empty"),
            Self::DisplayNameTooLong => write!(
                f,
                "provider display name cannot exceed {MAX_PROVIDER_DISPLAY_NAME_CHARS} characters"
            ),
            Self::InvalidDisplayName => {
                f.write_str("provider display name cannot contain control characters")
            }
            Self::DuplicateCapability(capability) => {
                write!(
                    f,
                    "provider capability '{capability:?}' was declared more than once"
                )
            }
        }
    }
}

impl Error for ProviderDescriptorError {}

/// In-process catalog of provider declarations.
///
/// This is not a dynamic plugin loader. A platform adapter must exist in code
/// before its descriptor is registered.
#[derive(Debug, Default)]
pub struct ProviderRegistry {
    providers: BTreeMap<String, ProviderDescriptor>,
}

impl ProviderRegistry {
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// Registers a provider without replacing an existing provider with the same ID.
    pub fn register(
        &mut self,
        descriptor: ProviderDescriptor,
    ) -> Result<(), ProviderRegistryError> {
        let id = descriptor.id().as_str().to_owned();
        match self.providers.entry(id) {
            std::collections::btree_map::Entry::Vacant(entry) => {
                entry.insert(descriptor);
                Ok(())
            }
            std::collections::btree_map::Entry::Occupied(entry) => {
                let duplicate_id = entry.key().clone();
                Err(ProviderRegistryError::DuplicateProviderId(duplicate_id))
            }
        }
    }

    #[must_use]
    pub fn get(&self, id: &InstallationProviderId) -> Option<&ProviderDescriptor> {
        self.providers.get(id.as_str())
    }

    /// Resolves an installation only when its provider, edition and platform match.
    #[must_use]
    pub fn provider_for_installation(
        &self,
        installation: &InstallationRecord,
    ) -> Option<&ProviderDescriptor> {
        self.get(&installation.provider.id).filter(|provider| {
            provider.edition() == installation.edition
                && provider.platform() == installation.platform
        })
    }

    /// Returns providers for one exact edition/platform target in stable ID order.
    #[must_use]
    pub fn for_target(&self, edition: GameEdition, platform: Platform) -> Vec<&ProviderDescriptor> {
        self.providers
            .values()
            .filter(|provider| provider.edition() == edition && provider.platform() == platform)
            .collect()
    }

    pub fn iter(&self) -> impl Iterator<Item = &ProviderDescriptor> {
        self.providers.values()
    }

    #[must_use]
    pub fn len(&self) -> usize {
        self.providers.len()
    }

    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.providers.is_empty()
    }
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub enum ProviderRegistryError {
    DuplicateProviderId(String),
}

impl fmt::Display for ProviderRegistryError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::DuplicateProviderId(id) => {
                write!(f, "provider ID '{id}' is already registered")
            }
        }
    }
}

impl Error for ProviderRegistryError {}

/// User-facing lifecycle of a saved launcher profile.
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ProfileLifecycleState {
    /// Discovered or entered, but not yet saved to the user's library.
    Discovered,
    /// Saved and available in the library, but not currently selected.
    Registered,
    /// The profile is the one currently selected for launcher operations.
    Active,
    /// Hidden from the normal library without deleting its installation.
    Archived,
}

/// Explicit actions allowed to change a profile's lifecycle.
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum ProfileLifecycleAction {
    Register,
    Activate,
    Deactivate,
    Archive,
    Restore,
}

/// Small state machine; persistence and cross-profile exclusivity belong to the
/// application/storage layer that owns the complete profile collection.
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct ProfileLifecycle {
    state: ProfileLifecycleState,
}

impl Default for ProfileLifecycle {
    fn default() -> Self {
        Self::new()
    }
}

impl ProfileLifecycle {
    #[must_use]
    pub const fn new() -> Self {
        Self {
            state: ProfileLifecycleState::Discovered,
        }
    }

    #[must_use]
    pub const fn state(self) -> ProfileLifecycleState {
        self.state
    }

    /// Applies one valid transition; an invalid action leaves the state unchanged.
    pub fn transition(
        &mut self,
        action: ProfileLifecycleAction,
    ) -> Result<ProfileLifecycleState, ProfileLifecycleError> {
        use ProfileLifecycleAction as Action;
        use ProfileLifecycleState as State;

        let next = match (self.state, action) {
            (State::Discovered, Action::Register) => State::Registered,
            (State::Registered, Action::Activate) => State::Active,
            (State::Active, Action::Deactivate) => State::Registered,
            (State::Registered, Action::Archive) => State::Archived,
            (State::Archived, Action::Restore) => State::Registered,
            (state, action) => return Err(ProfileLifecycleError { state, action }),
        };

        self.state = next;
        Ok(next)
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub struct ProfileLifecycleError {
    pub state: ProfileLifecycleState,
    pub action: ProfileLifecycleAction,
}

impl fmt::Display for ProfileLifecycleError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "cannot apply profile action '{:?}' while its state is '{:?}'",
            self.action, self.state
        )
    }
}

impl Error for ProfileLifecycleError {}

#[cfg(test)]
mod tests {
    use super::{
        ProfileLifecycle, ProfileLifecycleAction, ProfileLifecycleState, ProviderCapabilities,
        ProviderCapability, ProviderDescriptor, ProviderDescriptorError, ProviderRegistry,
        ProviderRegistryError, RuntimeCapabilities, RuntimeLaunchMode,
    };
    use crate::model::{
        GameEdition, InstallationId, InstallationProviderId, InstallationReadiness,
        InstallationRecord, Platform,
    };

    fn descriptor(
        id: &str,
        name: &str,
        edition: GameEdition,
        platform: Platform,
        launch_mode: RuntimeLaunchMode,
    ) -> ProviderDescriptor {
        ProviderDescriptor::new(
            InstallationProviderId::new(id).unwrap(),
            name,
            edition,
            platform,
            ProviderCapabilities::new([
                ProviderCapability::DiscoverInstallations,
                ProviderCapability::InspectMetadata,
            ])
            .unwrap(),
            RuntimeCapabilities::new(true, false, launch_mode),
        )
        .unwrap()
    }

    #[test]
    fn provider_capabilities_are_unique_and_queryable() {
        let capabilities = ProviderCapabilities::new([
            ProviderCapability::DiscoverInstallations,
            ProviderCapability::ReadContent,
        ])
        .unwrap();
        assert!(capabilities.supports(ProviderCapability::DiscoverInstallations));
        assert!(!capabilities.supports(ProviderCapability::WriteContent));
        assert_eq!(capabilities.iter().count(), 2);

        assert_eq!(
            ProviderCapabilities::new([
                ProviderCapability::InspectMetadata,
                ProviderCapability::InspectMetadata,
            ]),
            Err(ProviderDescriptorError::DuplicateCapability(
                ProviderCapability::InspectMetadata
            ))
        );
    }

    #[test]
    fn provider_descriptors_reject_invalid_display_names() {
        let id = InstallationProviderId::new("java.official.windows").unwrap();
        let capabilities = ProviderCapabilities::default();
        assert_eq!(
            ProviderDescriptor::new(
                id.clone(),
                "  ",
                GameEdition::Java,
                Platform::Windows,
                capabilities.clone(),
                RuntimeCapabilities::unsupported(),
            ),
            Err(ProviderDescriptorError::EmptyDisplayName)
        );
        assert_eq!(
            ProviderDescriptor::new(
                id,
                "Invalid\nName",
                GameEdition::Java,
                Platform::Windows,
                capabilities,
                RuntimeCapabilities::unsupported(),
            ),
            Err(ProviderDescriptorError::InvalidDisplayName)
        );
    }

    #[test]
    fn registry_rejects_duplicate_ids_without_replacing_existing_provider() {
        let mut registry = ProviderRegistry::new();
        registry
            .register(descriptor(
                "java.official.windows",
                "Official Java",
                GameEdition::Java,
                Platform::Windows,
                RuntimeLaunchMode::ManagedProcess,
            ))
            .unwrap();

        let duplicate = descriptor(
            "java.official.windows",
            "Untrusted replacement",
            GameEdition::Java,
            Platform::Windows,
            RuntimeLaunchMode::Unsupported,
        );
        assert_eq!(
            registry.register(duplicate),
            Err(ProviderRegistryError::DuplicateProviderId(
                "java.official.windows".to_owned()
            ))
        );
        assert_eq!(
            registry
                .get(&InstallationProviderId::new("java.official.windows").unwrap())
                .unwrap()
                .display_name(),
            "Official Java"
        );
        assert_eq!(registry.len(), 1);
    }

    #[test]
    fn registry_filters_exact_edition_and_platform() {
        let mut registry = ProviderRegistry::new();
        registry
            .register(descriptor(
                "bedrock.android.installed",
                "Bedrock Android",
                GameEdition::Bedrock,
                Platform::Android,
                RuntimeLaunchMode::NativeHandoff,
            ))
            .unwrap();
        registry
            .register(descriptor(
                "java.windows.official",
                "Java Windows",
                GameEdition::Java,
                Platform::Windows,
                RuntimeLaunchMode::ManagedProcess,
            ))
            .unwrap();

        assert_eq!(
            registry
                .for_target(GameEdition::Bedrock, Platform::Android)
                .len(),
            1
        );
        assert!(
            registry
                .for_target(GameEdition::Java, Platform::MacOs)
                .is_empty()
        );
    }

    #[test]
    fn registry_resolves_only_matching_installation_bindings() {
        let mut registry = ProviderRegistry::new();
        registry
            .register(descriptor(
                "bedrock.android.installed",
                "Bedrock Android",
                GameEdition::Bedrock,
                Platform::Android,
                RuntimeLaunchMode::NativeHandoff,
            ))
            .unwrap();

        let matching = InstallationRecord::with_provider(
            InstallationId::new("bedrock.android.primary").unwrap(),
            GameEdition::Bedrock,
            Platform::Android,
            "Bedrock",
            None,
            InstallationReadiness::Ready,
            crate::model::InstallationProviderBinding::new(
                InstallationProviderId::new("bedrock.android.installed").unwrap(),
                None,
            ),
        )
        .unwrap();
        assert!(registry.provider_for_installation(&matching).is_some());

        let wrong_platform = InstallationRecord::with_provider(
            InstallationId::new("bedrock.android.other").unwrap(),
            GameEdition::Bedrock,
            Platform::Windows,
            "Bedrock elsewhere",
            None,
            InstallationReadiness::Ready,
            matching.provider.clone(),
        )
        .unwrap();
        assert!(
            registry
                .provider_for_installation(&wrong_platform)
                .is_none()
        );
    }

    #[test]
    fn runtime_capabilities_do_not_assume_every_provider_can_launch() {
        let installed_bedrock =
            RuntimeCapabilities::new(true, false, RuntimeLaunchMode::NativeHandoff);
        assert!(installed_bedrock.can_discover_existing());
        assert!(!installed_bedrock.can_provision());
        assert!(installed_bedrock.can_launch());
        assert_eq!(
            RuntimeCapabilities::unsupported().launch_mode(),
            RuntimeLaunchMode::Unsupported
        );
        assert!(!RuntimeCapabilities::unsupported().can_launch());
    }

    #[test]
    fn profile_lifecycle_enforces_valid_transitions() {
        let mut profile = ProfileLifecycle::new();
        assert_eq!(profile.state(), ProfileLifecycleState::Discovered);

        assert_eq!(
            profile
                .transition(ProfileLifecycleAction::Register)
                .unwrap(),
            ProfileLifecycleState::Registered
        );
        assert_eq!(
            profile
                .transition(ProfileLifecycleAction::Activate)
                .unwrap(),
            ProfileLifecycleState::Active
        );
        assert!(profile.transition(ProfileLifecycleAction::Archive).is_err());
        assert_eq!(profile.state(), ProfileLifecycleState::Active);

        assert_eq!(
            profile
                .transition(ProfileLifecycleAction::Deactivate)
                .unwrap(),
            ProfileLifecycleState::Registered
        );
        assert_eq!(
            profile.transition(ProfileLifecycleAction::Archive).unwrap(),
            ProfileLifecycleState::Archived
        );
        assert_eq!(
            profile.transition(ProfileLifecycleAction::Restore).unwrap(),
            ProfileLifecycleState::Registered
        );
    }
}
