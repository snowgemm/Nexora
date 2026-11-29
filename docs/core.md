# Nexora Core — File Operations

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
