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

The Android NDK target is not in the current CI matrix. The bundled SQLite dependency must be cross-built and exercised in the Android pipeline before Android compatibility is claimed.
