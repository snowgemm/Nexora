#![deny(unsafe_code)]

//! Narrow JNI adapter for Nexora's Android app.
//!
//! Android framework APIs stay in Kotlin. This crate accepts private filesystem
//! paths, runs synchronous Core operations, and returns bounded JSON summaries.
//! Call every operation from a blocking worker, never from the Android UI thread.

use jni::EnvUnowned;
use jni::errors::{Result as JniResult, ThrowRuntimeExAndDefault};
use jni::objects::{JObject, JString};
use jni::strings::JNIString;
use nexora_core::{
    ArchiveEntryKind, ArchiveLimits, BackupLimits, RestoreEntryDisposition, create_backup,
    extract_zip, inspect_zip, plan_restore, restore_backup, verify_backup,
};
use serde_json::{Value, json};
use std::fs::File;
use std::path::Path;

const CORE_VERSION: &str = concat!("Nexora Core ", env!("CARGO_PKG_VERSION"));

/// Validate and normalize a portable archive path using the exact Rust Core rules.
pub fn validate_archive_path(input: &str) -> Result<String, nexora_core::ArchivePathError> {
    nexora_core::SafeArchivePath::parse(input).map(|path| path.as_str().to_owned())
}

fn success_response(data: Value) -> String {
    json!({"ok": true, "data": data}).to_string()
}

fn error_response(error: impl std::fmt::Display) -> String {
    json!({"ok": false, "error": error.to_string()}).to_string()
}

fn world_archive_limits() -> ArchiveLimits {
    ArchiveLimits {
        max_archive_bytes: 1024 * 1024 * 1024,
        max_central_directory_bytes: 64 * 1024 * 1024,
        max_entries: 50_000,
        max_entry_uncompressed_bytes: 1024 * 1024 * 1024,
        max_total_uncompressed_bytes: 3 * 1024 * 1024 * 1024,
    }
}

fn create_backup_response(source: &Path, destination: &Path) -> String {
    match create_backup(source, destination, &BackupLimits::default()) {
        Ok(report) => success_response(json!({
            "archiveSizeBytes": report.archive_size_bytes,
            "fileCount": report.file_count,
            "totalSizeBytes": report.total_size_bytes,
            "createdAtMs": report.created_at_ms
        })),
        Err(error) => error_response(error),
    }
}

fn verify_backup_response(archive: &Path) -> String {
    match verify_backup(archive, &BackupLimits::default()) {
        Ok(report) => success_response(json!({
            "archiveSizeBytes": report.archive_size_bytes,
            "fileCount": report.file_count,
            "totalSizeBytes": report.total_size_bytes,
            "createdAtMs": report.created_at_ms,
            "formatVersion": report.format_version
        })),
        Err(error) => error_response(error),
    }
}

fn inspect_world_archive_response(archive_path: &Path) -> String {
    let file = match File::open(archive_path) {
        Ok(file) => file,
        Err(error) => return error_response(error),
    };
    match inspect_zip(file, &world_archive_limits()) {
        Ok(report) => {
            let has_level_dat = report.entries.iter().any(|entry| {
                entry.kind == ArchiveEntryKind::File && entry.path.as_str() == "level.dat"
            });
            let has_database_files = report.entries.iter().any(|entry| {
                entry.kind == ArchiveEntryKind::File && entry.path.as_str().starts_with("db/")
            });
            success_response(json!({
                "archiveSizeBytes": report.archive_size_bytes,
                "fileCount": report.file_count,
                "directoryCount": report.directory_count,
                "totalSizeBytes": report.total_uncompressed_bytes,
                "hasLevelDat": has_level_dat,
                "hasDatabaseFiles": has_database_files
            }))
        }
        Err(error) => error_response(error),
    }
}

fn extract_world_archive_response(archive_path: &Path, destination: &Path) -> String {
    let file = match File::open(archive_path) {
        Ok(file) => file,
        Err(error) => return error_response(error),
    };
    match extract_zip(file, destination, &world_archive_limits()) {
        Ok(report) => success_response(json!({
            "fileCount": report.file_count,
            "directoryCount": report.directory_count,
            "totalSizeBytes": report.total_uncompressed_bytes,
            "destination": report.destination.to_string_lossy()
        })),
        Err(error) => error_response(error),
    }
}

fn plan_restore_response(archive: &Path, destination: &Path) -> String {
    match plan_restore(archive, destination, &BackupLimits::default()) {
        Ok(plan) => {
            let files_to_create = plan
                .files
                .iter()
                .filter(|file| file.disposition == RestoreEntryDisposition::WillCreate)
                .count();
            let conflict_count = plan.files.len().saturating_sub(files_to_create);
            success_response(json!({
                "canRestoreAtomically": plan.can_restore_atomically,
                "destinationRootExists": plan.destination_root_exists,
                "fileCount": plan.verification.file_count,
                "filesToCreate": files_to_create,
                "conflictCount": conflict_count,
                "totalSizeBytes": plan.verification.total_size_bytes,
                "createdAtMs": plan.verification.created_at_ms
            }))
        }
        Err(error) => error_response(error),
    }
}

fn restore_backup_response(archive: &Path, destination: &Path) -> String {
    match restore_backup(archive, destination, &BackupLimits::default()) {
        Ok(report) => success_response(json!({
            "fileCount": report.file_count,
            "totalSizeBytes": report.total_size_bytes,
            "createdAtMs": report.created_at_ms
        })),
        Err(error) => error_response(error),
    }
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeCoreVersion")]
pub fn native_core_version<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> { JString::from_str(env, CORE_VERSION) })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeValidateArchivePath")]
pub fn native_validate_archive_path<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    input: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let input = input.try_to_string(env)?;
            match validate_archive_path(&input) {
                Ok(path) => JString::from_str(env, path),
                Err(error) => {
                    let message = JNIString::new(error.to_string());
                    env.throw_new(
                        jni::jni_str!("java/lang/IllegalArgumentException"),
                        message.borrowed(),
                    )?;
                    Ok(JString::null())
                }
            }
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeCreateBackup")]
pub fn native_create_backup<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    source_directory: JString<'local>,
    archive_destination: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let source = source_directory.try_to_string(env)?;
            let destination = archive_destination.try_to_string(env)?;
            JString::from_str(
                env,
                create_backup_response(Path::new(&source), Path::new(&destination)),
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeVerifyBackup")]
pub fn native_verify_backup<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    archive_path: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let archive = archive_path.try_to_string(env)?;
            JString::from_str(env, verify_backup_response(Path::new(&archive)))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativePlanRestore")]
pub fn native_plan_restore<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    archive_path: JString<'local>,
    destination_directory: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let archive = archive_path.try_to_string(env)?;
            let destination = destination_directory.try_to_string(env)?;
            JString::from_str(
                env,
                plan_restore_response(Path::new(&archive), Path::new(&destination)),
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeRestoreBackup")]
pub fn native_restore_backup<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    archive_path: JString<'local>,
    destination_directory: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let archive = archive_path.try_to_string(env)?;
            let destination = destination_directory.try_to_string(env)?;
            JString::from_str(
                env,
                restore_backup_response(Path::new(&archive), Path::new(&destination)),
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeInspectWorldArchive")]
pub fn native_inspect_world_archive<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    archive_path: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let archive = archive_path.try_to_string(env)?;
            JString::from_str(env, inspect_world_archive_response(Path::new(&archive)))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeExtractWorldArchive")]
pub fn native_extract_world_archive<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    archive_path: JString<'local>,
    destination_directory: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let archive = archive_path.try_to_string(env)?;
            let destination = destination_directory.try_to_string(env)?;
            JString::from_str(
                env,
                extract_world_archive_response(Path::new(&archive), Path::new(&destination)),
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::{
        create_backup_response, inspect_world_archive_response, plan_restore_response,
        restore_backup_response, validate_archive_path, verify_backup_response,
    };
    use serde_json::Value;
    use std::fs;

    fn response_data(response: &str) -> Value {
        let value: Value = serde_json::from_str(response).unwrap();
        assert!(value["ok"].as_bool().unwrap(), "{response}");
        value["data"].clone()
    }

    #[test]
    fn delegates_portable_path_validation_to_core() {
        assert_eq!(
            validate_archive_path("worlds\\save\\level.dat").unwrap(),
            "worlds/save/level.dat"
        );
        assert!(validate_archive_path("../outside").is_err());
        assert!(validate_archive_path("C:\\outside\\file.dat").is_err());
        assert!(validate_archive_path("worlds/CON.txt").is_err());
    }

    #[test]
    fn executes_create_verify_plan_and_restore_through_the_adapter() {
        let temporary = tempfile::tempdir().unwrap();
        let source = temporary.path().join("source");
        fs::create_dir_all(source.join("worlds/primary")).unwrap();
        fs::write(source.join("worlds/primary/level.dat"), b"level-data").unwrap();
        fs::write(source.join("options.txt"), b"options").unwrap();

        let archive = temporary.path().join("backup.nexora.zip");
        let created = response_data(&create_backup_response(&source, &archive));
        assert_eq!(created["fileCount"], 2);
        assert_eq!(created["totalSizeBytes"], 17);

        let verified = response_data(&verify_backup_response(&archive));
        assert_eq!(verified["fileCount"], 2);
        assert_eq!(verified["formatVersion"], 1);

        let destination = temporary.path().join("restored");
        let plan = response_data(&plan_restore_response(&archive, &destination));
        assert!(plan["canRestoreAtomically"].as_bool().unwrap());
        assert_eq!(plan["conflictCount"], 0);

        let restored = response_data(&restore_backup_response(&archive, &destination));
        assert_eq!(restored["fileCount"], 2);
        assert_eq!(
            fs::read(destination.join("worlds/primary/level.dat")).unwrap(),
            b"level-data"
        );
    }

    #[test]
    fn refuses_existing_restore_destinations_without_overwriting() {
        let temporary = tempfile::tempdir().unwrap();
        let source = temporary.path().join("source");
        fs::create_dir_all(&source).unwrap();
        fs::write(source.join("world.dat"), b"new-data").unwrap();

        let archive = temporary.path().join("backup.nexora.zip");
        response_data(&create_backup_response(&source, &archive));

        let destination = temporary.path().join("existing");
        fs::create_dir_all(&destination).unwrap();
        fs::write(destination.join("world.dat"), b"keep-data").unwrap();

        let plan_response = plan_restore_response(&archive, &destination);
        let plan: Value = serde_json::from_str(&plan_response).unwrap();
        let data = plan["data"].clone();
        assert!(plan["ok"].as_bool().unwrap());
        assert!(!data["canRestoreAtomically"].as_bool().unwrap());
        assert!(data["destinationRootExists"].as_bool().unwrap());

        let restore_response = restore_backup_response(&archive, &destination);
        let restore: Value = serde_json::from_str(&restore_response).unwrap();
        assert!(!restore["ok"].as_bool().unwrap());
        assert_eq!(
            fs::read(destination.join("world.dat")).unwrap(),
            b"keep-data"
        );
    }

    #[test]
    fn rejects_non_zip_world_archives_during_preflight() {
        let temporary = tempfile::tempdir().unwrap();
        let invalid = temporary.path().join("not-a-world.mcworld");
        fs::write(&invalid, b"not a zip").unwrap();
        let response = inspect_world_archive_response(&invalid);
        let value: Value = serde_json::from_str(&response).unwrap();
        assert!(!value["ok"].as_bool().unwrap());
        assert!(
            value["error"]
                .as_str()
                .is_some_and(|message| message.contains("ZIP"))
        );
    }

    #[test]
    fn returns_structured_errors_for_invalid_backups() {
        let temporary = tempfile::tempdir().unwrap();
        let invalid = temporary.path().join("invalid.zip");
        fs::write(&invalid, b"not a zip").unwrap();
        let response = verify_backup_response(&invalid);
        let value: Value = serde_json::from_str(&response).unwrap();
        assert!(!value["ok"].as_bool().unwrap());
        assert!(value["error"].as_str().unwrap().contains("archive"));
    }
}
