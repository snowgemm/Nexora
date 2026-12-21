use nexora_core::{
    BackupLimits, RestoreEntryDisposition, SafeArchivePath, create_backup as core_create_backup,
    plan_restore as core_plan_restore, restore_backup as core_restore_backup,
    verify_backup as core_verify_backup,
};
use serde::Serialize;
use std::{
    fs,
    path::{Path, PathBuf},
};
use tauri::{AppHandle, Manager};
use tauri_plugin_dialog::{DialogExt, FilePath};

mod registry;

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct BackupSummary {
    archive_path: String,
    archive_size_bytes: u64,
    file_count: usize,
    total_size_bytes: u64,
    created_at_ms: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct VerificationSummary {
    archive_size_bytes: u64,
    file_count: usize,
    total_size_bytes: u64,
    created_at_ms: i64,
    format_version: u32,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct RestorePreview {
    destination_path: String,
    destination_root_exists: bool,
    can_restore: bool,
    file_count: usize,
    files_to_create: usize,
    conflict_count: usize,
    total_size_bytes: u64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct RestoreSummary {
    destination_path: String,
    file_count: usize,
    total_size_bytes: u64,
    created_at_ms: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct StoreInstallSummary {
    package_family: String,
    edition: String,
    content_root: String,
    has_worlds: bool,
    has_resource_packs: bool,
    has_behavior_packs: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct WindowsDiscovery {
    on_windows: bool,
    local_app_data_found: bool,
    installs: Vec<StoreInstallSummary>,
}

fn selected_path(selected: Option<FilePath>) -> Result<Option<String>, String> {
    selected
        .map(|file_path| {
            file_path
                .into_path()
                .map(|path| path.to_string_lossy().into_owned())
                .map_err(|error| {
                    format!("The selected location is not a local filesystem path: {error}")
                })
        })
        .transpose()
}

fn restore_folder_name(value: &str) -> Result<String, String> {
    let safe = SafeArchivePath::parse(value)
        .map_err(|error| format!("Invalid restore folder name: {error}"))?;
    if safe.as_str().contains('/') {
        return Err("The restore folder name must be a single folder name.".to_owned());
    }
    Ok(safe.as_str().to_owned())
}

fn restore_destination(parent: &str, folder_name: &str) -> Result<PathBuf, String> {
    let folder_name = restore_folder_name(folder_name)?;
    let parent = Path::new(parent);
    let metadata = fs::symlink_metadata(parent)
        .map_err(|error| format!("Cannot access the selected parent folder: {error}"))?;
    if metadata.file_type().is_symlink() || !metadata.is_dir() {
        return Err("The restore destination parent must be a real directory.".to_owned());
    }
    let parent = fs::canonicalize(parent)
        .map_err(|error| format!("Cannot resolve the selected parent folder: {error}"))?;
    Ok(parent.join(folder_name))
}

fn inspect_restore(archive_path: &Path, destination: &Path) -> Result<RestorePreview, String> {
    let plan = core_plan_restore(archive_path, destination, &BackupLimits::default())
        .map_err(|error| error.to_string())?;
    let files_to_create = plan
        .files
        .iter()
        .filter(|file| file.disposition == RestoreEntryDisposition::WillCreate)
        .count();
    let conflict_count = plan.files.len().saturating_sub(files_to_create);

    Ok(RestorePreview {
        destination_path: plan.destination.to_string_lossy().into_owned(),
        destination_root_exists: plan.destination_root_exists,
        can_restore: plan.can_restore_atomically && conflict_count == 0,
        file_count: plan.verification.file_count,
        files_to_create,
        conflict_count,
        total_size_bytes: plan.verification.total_size_bytes,
    })
}

/// Discover Microsoft Store Minecraft packages under the user's
/// `%LOCALAPPDATA%` directory. Path-based only: it reports package directory
/// presence and never reads game data or makes a licensing claim. The
/// supported launch hand-off is validated separately on a real Windows machine.
#[tauri::command]
fn discover_windows_minecraft() -> Result<WindowsDiscovery, String> {
    let local_app_data = std::env::var_os("LOCALAPPDATA").map(PathBuf::from);
    let local_app_data_found = local_app_data.as_ref().is_some_and(|path| path.is_dir());
    let installs = match (&local_app_data, local_app_data_found) {
        (Some(path), true) => nexora_core::windows_install::discover_store_minecraft(path),
        _ => Vec::new(),
    };
    Ok(WindowsDiscovery {
        on_windows: cfg!(windows),
        local_app_data_found,
        installs: installs
            .into_iter()
            .map(|install| StoreInstallSummary {
                package_family: install.package_family,
                edition: install.edition.as_str().to_owned(),
                content_root: install.content_root.to_string_lossy().into_owned(),
                has_worlds: install.has_worlds,
                has_resource_packs: install.has_resource_packs,
                has_behavior_packs: install.has_behavior_packs,
            })
            .collect(),
    })
}

#[tauri::command]
async fn pick_backup_source(app: AppHandle) -> Result<Option<String>, String> {
    let selected = app
        .dialog()
        .file()
        .set_title("Choose the folder to back up")
        .blocking_pick_folder();
    selected_path(selected)
}

#[tauri::command]
async fn pick_backup_archive(app: AppHandle) -> Result<Option<String>, String> {
    let selected = app
        .dialog()
        .file()
        .set_title("Choose a Nexora backup archive")
        .add_filter("Nexora backup", &["zip"])
        .blocking_pick_file();
    selected_path(selected)
}

#[tauri::command]
async fn pick_backup_destination(app: AppHandle) -> Result<Option<String>, String> {
    let selected = app
        .dialog()
        .file()
        .set_title("Save Nexora backup")
        .set_file_name("nexora-backup.zip")
        .add_filter("Nexora backup", &["zip"])
        .blocking_save_file();
    selected_path(selected)
}

#[tauri::command]
async fn pick_restore_parent(app: AppHandle) -> Result<Option<String>, String> {
    let selected = app
        .dialog()
        .file()
        .set_title("Choose where to create the restored folder")
        .blocking_pick_folder();
    selected_path(selected)
}

#[tauri::command(rename_all = "camelCase")]
async fn create_backup(
    source_directory: String,
    archive_destination: String,
) -> Result<BackupSummary, String> {
    let source = PathBuf::from(source_directory);
    let destination = PathBuf::from(archive_destination);

    tauri::async_runtime::spawn_blocking(move || {
        let report = core_create_backup(&source, &destination, &BackupLimits::default())
            .map_err(|error| error.to_string())?;
        Ok(BackupSummary {
            archive_path: report.archive_path.to_string_lossy().into_owned(),
            archive_size_bytes: report.archive_size_bytes,
            file_count: report.file_count,
            total_size_bytes: report.total_size_bytes,
            created_at_ms: report.created_at_ms,
        })
    })
    .await
    .map_err(|error| format!("Backup worker failed: {error}"))?
}

#[tauri::command(rename_all = "camelCase")]
async fn verify_backup(archive_path: String) -> Result<VerificationSummary, String> {
    let archive = PathBuf::from(archive_path);

    tauri::async_runtime::spawn_blocking(move || {
        let report = core_verify_backup(&archive, &BackupLimits::default())
            .map_err(|error| error.to_string())?;
        Ok(VerificationSummary {
            archive_size_bytes: report.archive_size_bytes,
            file_count: report.file_count,
            total_size_bytes: report.total_size_bytes,
            created_at_ms: report.created_at_ms,
            format_version: report.format_version,
        })
    })
    .await
    .map_err(|error| format!("Verification worker failed: {error}"))?
}

#[tauri::command(rename_all = "camelCase")]
async fn plan_restore(
    archive_path: String,
    destination_parent: String,
    destination_name: String,
) -> Result<RestorePreview, String> {
    let archive = PathBuf::from(archive_path);
    let destination = restore_destination(&destination_parent, &destination_name)?;

    tauri::async_runtime::spawn_blocking(move || inspect_restore(&archive, &destination))
        .await
        .map_err(|error| format!("Restore preview worker failed: {error}"))?
}

#[tauri::command(rename_all = "camelCase")]
async fn restore_backup(
    archive_path: String,
    destination_parent: String,
    destination_name: String,
) -> Result<RestoreSummary, String> {
    let archive = PathBuf::from(archive_path);
    let destination = restore_destination(&destination_parent, &destination_name)?;

    tauri::async_runtime::spawn_blocking(move || {
        let preview = inspect_restore(&archive, &destination)?;
        if !preview.can_restore {
            return Err(
                "Restore was stopped because the destination is not a new, conflict-free folder."
                    .to_owned(),
            );
        }

        let report = core_restore_backup(&archive, &destination, &BackupLimits::default())
            .map_err(|error| error.to_string())?;
        Ok(RestoreSummary {
            destination_path: report.destination.to_string_lossy().into_owned(),
            file_count: report.file_count,
            total_size_bytes: report.total_size_bytes,
            created_at_ms: report.created_at_ms,
        })
    })
    .await
    .map_err(|error| format!("Restore worker failed: {error}"))?
}

pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            pick_backup_source,
            pick_backup_archive,
            pick_backup_destination,
            pick_restore_parent,
            create_backup,
            verify_backup,
            plan_restore,
            restore_backup,
            registry::list_profiles,
            registry::save_profile,
            registry::remove_profile,
            discover_windows_minecraft
        ])
        .setup(|app| {
            let data_dir = app.path().app_data_dir().map_err(|error| {
                format!("Cannot resolve the application data directory: {error}")
            })?;
            app.manage(registry::open_registry(&data_dir)?);
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("failed to start Nexora Desktop");
}

#[cfg(test)]
mod tests {
    use super::restore_folder_name;

    #[test]
    fn restore_folder_names_are_single_portable_segments() {
        assert_eq!(
            restore_folder_name("Nexora Restore").unwrap(),
            "Nexora Restore"
        );
        assert!(restore_folder_name("../outside").is_err());
        assert!(restore_folder_name("folder/child").is_err());
        assert!(restore_folder_name("C:\\outside").is_err());
        assert!(restore_folder_name("CON").is_err());
    }
}
