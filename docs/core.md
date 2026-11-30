# Nexora Core — Persistence and File Operations

**Status:** initial Rust library implementation. Platform integrations remain separate and are not implied by these utilities.

## ZIP API

- `inspect_zip(reader, limits)` reads archive metadata and validates the complete entry table without extracting file contents.
- `extract_zip(reader, destination, limits)` validates the archive, writes files into a temporary staging directory in the destination's parent, then promotes the finished directory.
- `ArchiveLimits` controls compressed archive size, central-directory size, entry count, per-file expanded size and total expanded size.

The initial ZIP reader accepts only Stored and Deflate compression. ZIP64, encrypted entries, symbolic links, unsupported entry types, duplicate names, case-only path collisions, overlapping entries, absolute paths, traversal, and file/directory parent conflicts are rejected.

The default ceilings are 1 GiB compressed input, 64 MiB central directory, 50,000 entries, 1 GiB per file, and 4 GiB expanded total. Callers should lower these limits based on the target device and available storage.

## Extraction guarantees and limits

Files are created with create-new semantics inside a staging directory. If validation, decompression or writing fails, the staging directory is removed when its guard is dropped. Existing destinations are rejected rather than overwritten. The staging directory is created in the destination's parent to keep the final rename on the same filesystem.

The caller must prevent concurrent modifications to the destination parent during extraction. This first implementation does not preserve archive permissions, timestamps, ownership, symlinks or special files. It is a synchronous API: Android and desktop async applications should run archive work on a blocking worker thread rather than on the UI/event executor.

ZIP metadata inspection does not prove the authenticity, safety or licensing of archive contents. SHA-256 identifies bytes but is only an authenticity check when compared against an independently trusted digest.

## Build checks

From the repository root:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
```

GitHub Actions runs these checks on Ubuntu and Windows.

## SQLite storage API

The Rust core now provides a local SQLite storage layer through rusqlite 0.43.0 with bundled SQLite. Schema version 1 is stored in the crate migrations directory.

The database stores installation metadata and operation history only. It does not copy, move, inspect, or delete Minecraft installations, worlds, resource packs, APKs, or other user files. Removing an installation row removes only its metadata record.

### Schema and safety

- The SQLite application ID identifies Nexora-owned databases; unrelated databases are rejected.
- The schema version uses SQLite user_version. Migrations run in an exclusive transaction.
- Unknown future schema versions are rejected instead of downgraded.
- Foreign-key enforcement is enabled on each connection, trusted_schema is disabled, and a bounded busy timeout is configured.
- Installation records use checked edition, platform and readiness values. Updates preserve their original creation timestamp.
- Operation records store typed task kinds, statuses, bounded progress, optional messages, structured failure details and Unix-epoch millisecond timestamps.
- Allowed transitions are queued to running, running to succeeded/failed/cancelled, and queued to cancelled. Terminal records cannot be restarted.
- Operation history reads are capped at 500 records per call.

Do not store authentication tokens, passwords, recovery codes or other secrets in operation messages or error text. Callers should avoid placing sensitive absolute paths in diagnostics.

### API and platform boundaries

Storage::open and Storage::in_memory initialize the database and apply migrations. Installation metadata is managed with save/get/list/remove methods. Operation history is managed with create/start/progress/complete/fail/cancel and get/list methods.

Storage owns one rusqlite connection and is not Sync. Platform applications should keep it on a storage worker instead of blocking the UI or async executor.

The `nexora-android-ffi` crate is the Android-facing Rust adapter. It links `nexora-core` and exports `nativeCoreVersion`, `nativeValidateArchivePath`, `nativeCreateBackup`, `nativeVerifyBackup`, `nativePlanRestore`, and `nativeRestoreBackup`. File operations receive only private filesystem paths and return a JSON success/error envelope. Android CI cross-compiles the Rust workspace for `arm64-v8a` and `x86_64`, then checks that all six JNI symbols are included in the APK. Host tests exercise the adapter's create/verify/plan/restore path. Physical-device execution is still pending; a successful build does not prove runtime behavior on a phone.


## Backup & Restore Engine

The initial backup format is a Deflate-compressed ZIP archive containing user files and a Nexora JSON manifest at __nexora__/manifest.json. The manifest has a format version, creation timestamp, total byte count, and a sorted list of portable relative file paths, sizes, and SHA-256 digests.

### Public API

- create_backup(source_directory, archive_destination, limits) scans a user-selected directory, writes the archive to a temporary file beside the destination, validates the completed ZIP, then persists it without replacing an existing output.
- verify_backup(archive_path, limits) validates ZIP structure, the exact file set declared by the manifest, each expanded size, and every file's SHA-256 digest.
- plan_restore(archive_path, destination, limits) verifies the backup and previews whether each file would be created or collide with an existing file, directory, or symlink.
- restore_backup(archive_path, destination, limits) verifies the backup, restores files into a temporary staging directory beside the destination, re-hashes each restored file, then promotes the completed directory.

BackupLimits defaults to at most 50,000 files, 1 GiB per file, 3 GiB total source data, a 16 MiB manifest, and a 3 GiB ZIP archive. Limits can be lowered for devices with constrained storage or memory.

### Safety boundaries

- The source must be a real directory and must remain unchanged while the synchronous backup runs. Symlinks and special filesystem entries are rejected. Hidden files are included; there is no implicit exclusion list.
- Paths must be portable UTF-8 relative paths. Absolute paths, traversal, non-portable components, and the reserved __nexora__ metadata namespace are rejected.
- Empty directories are not represented; required parent directories are reconstructed from file paths.
- Restore is intentionally limited to a new destination directory. Existing destination roots are not merged or overwritten. The preview reports file-level collisions to help the caller choose a clean destination.
- A restore staging directory is created beside the destination so the final directory promotion stays on the same filesystem. The caller must prevent concurrent modifications to the destination parent.
- This version does not preserve symlinks, permissions, ownership, empty directories, or modification times. It does not encrypt or digitally sign backups.
- SHA-256 verification detects accidental corruption relative to the embedded manifest. Because the manifest is stored inside the same archive and is not signed, it does not establish who created the backup or prove its authenticity.
- These APIs use filesystem paths and are synchronous. The `apps/android/saf` Kotlin adapter stages selected tree/document contents into app-private cache paths and exports finished backups through `ACTION_CREATE_DOCUMENT`. `NexoraOperations` calls Core through JNI for create, verify, preview, and restore; no SAF URI is converted into a local path. Restore first creates a new private staging directory, then writes a new child folder in the selected SAF tree. Provider writes are not atomic; Kotlin attempts reverse-order cleanup of documents it created and surfaces incomplete rollback. Cancellation stops SAF streams; synchronous JNI calls finish before the cancellation signal is checked again. Run large backup and restore jobs on a blocking worker, not the UI thread.

A backup of a Minecraft directory is only a file-level snapshot. Platform adapters must obtain user-granted access, choose a compatible source location, and ensure the game is not modifying the source during the operation.
