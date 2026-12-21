//! SQLite-backed installation registry commands for the desktop shell.
//!
//! The registry stores local profile metadata only. Saving, editing or
//! removing a profile never reads, writes or deletes game files; the opaque
//! `location` reference is passed through without being resolved.

use nexora_core::{
    GameEdition, InstallationId, InstallationLocation, InstallationProviderBinding,
    InstallationProviderId, InstallationReadiness, InstallationRecord, Platform, Storage,
};
use serde::{Deserialize, Serialize};
use std::sync::{Arc, Mutex};
use tauri::State;

/// File name of the registry database inside the application data directory.
pub(crate) const REGISTRY_FILE_NAME: &str = "nexora-registry.sqlite3";

/// Shared registry handle. The SQLite connection stays behind a mutex and all
/// command bodies run on the blocking worker pool, never on the UI thread.
pub(crate) struct RegistryState {
    pub(crate) storage: Arc<Mutex<Storage>>,
}

/// Serializable profile shape exchanged with the frontend.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProfileDto {
    pub id: String,
    pub edition: String,
    pub platform: String,
    pub display_name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub version: Option<String>,
    pub readiness: String,
    #[serde(default)]
    pub provider_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub location: Option<String>,
}

fn edition_to_str(edition: GameEdition) -> &'static str {
    match edition {
        GameEdition::Java => "java",
        GameEdition::Bedrock => "bedrock",
    }
}

fn edition_from_str(value: &str) -> Result<GameEdition, String> {
    match value {
        "java" => Ok(GameEdition::Java),
        "bedrock" => Ok(GameEdition::Bedrock),
        other => Err(format!("Unknown game edition '{other}'.")),
    }
}

fn platform_to_str(platform: Platform) -> &'static str {
    match platform {
        Platform::Android => "android",
        Platform::Windows => "windows",
        Platform::Linux => "linux",
        Platform::MacOs => "macos",
    }
}

fn platform_from_str(value: &str) -> Result<Platform, String> {
    match value {
        "android" => Ok(Platform::Android),
        "windows" => Ok(Platform::Windows),
        "linux" => Ok(Platform::Linux),
        "macos" => Ok(Platform::MacOs),
        other => Err(format!("Unknown platform '{other}'.")),
    }
}

fn readiness_to_str(readiness: InstallationReadiness) -> &'static str {
    match readiness {
        InstallationReadiness::Ready => "ready",
        InstallationReadiness::NeedsStoragePermission => "needs_storage_permission",
        InstallationReadiness::MetadataIncomplete => "metadata_incomplete",
        InstallationReadiness::Unsupported => "unsupported",
    }
}

fn readiness_from_str(value: &str) -> Result<InstallationReadiness, String> {
    match value {
        "ready" => Ok(InstallationReadiness::Ready),
        "needs_storage_permission" => Ok(InstallationReadiness::NeedsStoragePermission),
        "metadata_incomplete" => Ok(InstallationReadiness::MetadataIncomplete),
        "unsupported" => Ok(InstallationReadiness::Unsupported),
        other => Err(format!("Unknown readiness state '{other}'.")),
    }
}

fn trimmed(value: Option<&str>) -> Option<&str> {
    value.map(str::trim).filter(|value| !value.is_empty())
}

pub(crate) fn record_to_dto(record: &InstallationRecord) -> ProfileDto {
    ProfileDto {
        id: record.id.as_str().to_owned(),
        edition: edition_to_str(record.edition).to_owned(),
        platform: platform_to_str(record.platform).to_owned(),
        display_name: record.display_name.clone(),
        version: record.version.clone(),
        readiness: readiness_to_str(record.readiness).to_owned(),
        provider_id: record.provider.id.as_str().to_owned(),
        location: record
            .provider
            .location
            .as_ref()
            .map(|location| location.as_str().to_owned()),
    }
}

pub(crate) fn dto_to_record(dto: &ProfileDto) -> Result<InstallationRecord, String> {
    let id = InstallationId::new(dto.id.trim())
        .map_err(|error| format!("Invalid profile ID: {error}"))?;
    let edition = edition_from_str(&dto.edition)?;
    let platform = platform_from_str(&dto.platform)?;
    let readiness = readiness_from_str(&dto.readiness)?;

    let provider_id = match trimmed(Some(dto.provider_id.as_str())) {
        Some(value) => InstallationProviderId::new(value)
            .map_err(|error| format!("Invalid provider ID: {error}"))?,
        None => InstallationProviderId::manual(),
    };
    let location = trimmed(dto.location.as_deref())
        .map(InstallationLocation::new)
        .transpose()
        .map_err(|error| format!("Invalid profile location: {error}"))?;

    InstallationRecord::with_provider(
        id,
        edition,
        platform,
        dto.display_name.trim(),
        trimmed(dto.version.as_deref()).map(ToOwned::to_owned),
        readiness,
        InstallationProviderBinding::new(provider_id, location),
    )
    .map_err(|error| format!("Invalid profile: {error}"))
}

fn lock_storage(
    storage: &Arc<Mutex<Storage>>,
) -> Result<std::sync::MutexGuard<'_, Storage>, String> {
    storage.lock().map_err(|_| {
        "The local registry is locked by a failed operation. Restart Nexora.".to_owned()
    })
}

/// Opens the local registry database and shares it with the command handlers.
pub(crate) fn open_registry(data_dir: &std::path::Path) -> Result<RegistryState, String> {
    std::fs::create_dir_all(data_dir)
        .map_err(|error| format!("Cannot create the application data directory: {error}"))?;
    let storage = Storage::open(data_dir.join(REGISTRY_FILE_NAME))
        .map_err(|error| format!("Cannot open the local profile registry: {error}"))?;
    Ok(RegistryState {
        storage: Arc::new(Mutex::new(storage)),
    })
}

#[tauri::command]
pub(crate) async fn list_profiles(
    state: State<'_, RegistryState>,
) -> Result<Vec<ProfileDto>, String> {
    let storage = state.storage.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let guard = lock_storage(&storage)?;
        let records = guard
            .list_installations()
            .map_err(|error| error.to_string())?;
        Ok(records.iter().map(record_to_dto).collect())
    })
    .await
    .map_err(|error| format!("Profile list worker failed: {error}"))?
}

#[tauri::command]
pub(crate) async fn save_profile(
    state: State<'_, RegistryState>,
    profile: ProfileDto,
) -> Result<ProfileDto, String> {
    let record = dto_to_record(&profile)?;
    let storage = state.storage.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = lock_storage(&storage)?;
        guard
            .save_installation(&record)
            .map_err(|error| error.to_string())?;
        Ok(record_to_dto(&record))
    })
    .await
    .map_err(|error| format!("Profile save worker failed: {error}"))?
}

#[tauri::command]
pub(crate) async fn remove_profile(
    state: State<'_, RegistryState>,
    id: String,
) -> Result<bool, String> {
    let installation_id =
        InstallationId::new(id.trim()).map_err(|error| format!("Invalid profile ID: {error}"))?;
    let storage = state.storage.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = lock_storage(&storage)?;
        guard
            .remove_installation(&installation_id)
            .map_err(|error| error.to_string())
    })
    .await
    .map_err(|error| format!("Profile delete worker failed: {error}"))?
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_dto() -> ProfileDto {
        ProfileDto {
            id: "bedrock.windows.main".to_owned(),
            edition: "bedrock".to_owned(),
            platform: "windows".to_owned(),
            display_name: "Main Bedrock profile".to_owned(),
            version: Some("1.21.50".to_owned()),
            readiness: "ready".to_owned(),
            provider_id: "windows.store".to_owned(),
            location: Some("ms-windows-store://pdp/?ProductId=9NBLGGH42SLH".to_owned()),
        }
    }

    #[test]
    fn converts_dto_to_record_and_back() {
        let record = dto_to_record(&sample_dto()).unwrap();
        assert_eq!(record.edition, GameEdition::Bedrock);
        assert_eq!(record.platform, Platform::Windows);
        assert_eq!(record.readiness, InstallationReadiness::Ready);
        assert_eq!(record.provider.id.as_str(), "windows.store");
        assert_eq!(record_to_dto(&record), sample_dto());
    }

    #[test]
    fn blank_version_and_provider_fall_back() {
        let mut dto = sample_dto();
        dto.version = Some("   ".to_owned());
        dto.provider_id = String::new();
        dto.location = Some("  ".to_owned());

        let record = dto_to_record(&dto).unwrap();
        assert_eq!(record.version, None);
        assert_eq!(record.provider.id, InstallationProviderId::manual());
        assert_eq!(record.provider.location, None);
    }

    #[test]
    fn rejects_unknown_enum_values() {
        let mut dto = sample_dto();
        dto.edition = "bedrock2".to_owned();
        assert!(dto_to_record(&dto).is_err());

        let mut dto = sample_dto();
        dto.platform = "ios".to_owned();
        assert!(dto_to_record(&dto).is_err());

        let mut dto = sample_dto();
        dto.readiness = "maybe".to_owned();
        assert!(dto_to_record(&dto).is_err());
    }

    #[test]
    fn rejects_invalid_ids_and_blank_names() {
        let mut dto = sample_dto();
        dto.id = "../outside".to_owned();
        assert!(dto_to_record(&dto).is_err());

        let mut dto = sample_dto();
        dto.display_name = "   ".to_owned();
        assert!(dto_to_record(&dto).is_err());

        let mut dto = sample_dto();
        dto.provider_id = "Bad Provider".to_owned();
        assert!(dto_to_record(&dto).is_err());
    }

    #[test]
    fn registry_round_trips_through_sqlite() {
        let mut storage = Storage::in_memory().unwrap();
        let record = dto_to_record(&sample_dto()).unwrap();
        storage.save_installation(&record).unwrap();

        let listed = storage.list_installations().unwrap();
        assert_eq!(listed.len(), 1);
        assert_eq!(record_to_dto(&listed[0]), sample_dto());

        let removed = storage
            .remove_installation(&InstallationId::new(sample_dto().id).unwrap())
            .unwrap();
        assert!(removed);
        assert!(storage.list_installations().unwrap().is_empty());
    }
}
