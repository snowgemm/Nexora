# Android Storage Access Framework Integration Contract

**Status:** initial Kotlin SAF library and Compose app integration are implemented. A small JNI bridge now reports the Rust Core version and validates archive paths. Provider-backed restore, instrumented tests, and physical-device execution are still pending.  
**Reviewed:** 2026-11-30.

This document defines the Android storage boundary for Nexora. `apps/android/app` is a minimal Compose application shell. `apps/android/saf` implements picker contracts, persisted URI grants, bounded tree/document staging into private cache, portable-name checks, and backup export. The app now connects folder selection and root listing to this library. It is not yet a Minecraft launcher or a claim that Bedrock world management is complete.

## Implementation snapshot

Implemented in `apps/android/saf`:

- `ACTION_OPEN_DOCUMENT_TREE` and `ACTION_OPEN_DOCUMENT` picker contracts, plus `ACTION_CREATE_DOCUMENT` for backup export.
- Persistable read/write grant handling with revocation checks.
- Bounded directory/document streaming into app-private cache workspaces.
- Entry, file-count, per-file, total-byte, depth, and free-space-reserve limits; cancellation checks; duplicate/case-collision and reserved-path rejection.
- JVM unit tests for portable paths, transfer budgets, progress, cancellation, and limit validation; Android SDK/Gradle CI builds and tests the library.

Implemented outside this library: Compose shell and JNI Core version/path-validation methods. Not implemented yet: JNI calls to Core backup/restore, SAF-provider restore, local DocumentsProvider instrumentation tests, process-death/low-storage device validation, and physical-device/provider matrix.

## 1. Decision

- Kotlin owns Android intents, content:// URIs, persisted URI grants, DocumentsContract, ContentResolver, lifecycle, and user-facing permission state.
- Rust Core continues to own portable archive validation, backup manifests, hashing, and restore validation.
- A SAF URI is an opaque provider handle. It is never converted into a filesystem path or passed to path-based Rust APIs as though it were one.
- Until a stream-native Core API exists, Kotlin stages content into Nexora's app-private cache using bounded streaming copies. The existing path-based Core APIs operate only on those private staging paths.
- Large I/O and Rust calls run on a background worker. Compose must not perform file traversal, copying, ZIP work, or hashing on the main thread.
- Do not request MANAGE_EXTERNAL_STORAGE for this workflow.

## 2. User-granted access

### Select a folder

Use Intent.ACTION_OPEN_DOCUMENT_TREE. On success:

1. Read the returned tree URI and the read/write grant flags from the result intent.
2. Call ContentResolver.takePersistableUriPermission(uri, grantedFlags) for the modes actually granted.
3. Store the URI and granted modes as a storage bookmark, not as a filesystem path.
4. Before each operation, verify that the grant still exists and that the provider can resolve the tree. If the document was moved, deleted, disconnected, or access was revoked, ask the user to select it again.

Use DocumentsContract.buildDocumentUriUsingTree and buildChildDocumentsUriUsingTree for descendant documents. Query provider metadata and capabilities; do not assume every provider supports write, delete, rename, or atomic replacement.

### Select a single file / export a backup

- Import a single archive with ACTION_OPEN_DOCUMENT.
- Export a new archive with ACTION_CREATE_DOCUMENT.
- Use ContentResolver.openInputStream / openOutputStream (or file descriptors when required by the provider).
- Treat provider errors, null streams, partial writes, and revoked grants as normal recoverable failures.

Persistable access is not permanent ownership: moving or deleting a document can invalidate a stored URI grant.

## 3. Android version constraints

SAF is user-mediated access, not a bypass for Android storage sandboxing.

On Android 11 (API 30) and later, ACTION_OPEN_DOCUMENT_TREE cannot grant access to:
- internal shared-storage root;
- reliable SD-card volume roots;
- the Download directory;
- Android/data/ and its descendants;
- Android/obb/ and its descendants.

Therefore Nexora must not promise direct access to Minecraft's app-private Bedrock data, worlds, or packs when Android denies access. Availability depends on Android version, device/provider behavior, and where the user-selected content actually resides. Provide supported import/export flows using files or folders the user can select; report inaccessible locations clearly.

## 4. Initial file workflows

### Backup from a selected SAF tree

1. Validate the stored tree grant and enumerate descendants through DocumentsContract.
2. Accept regular readable files only. Reject unsupported virtual documents and entries whose names cannot be represented as safe portable relative paths.
3. Validate each relative path with the Core archive-path rules before staging.
4. Stream each file into an app-private staging tree with a fixed-size buffer. Enforce file-count, per-file, total-byte, and available-storage limits while copying.
5. Run the existing create_backup(stagingDirectory, privateArchivePath, limits) API.
6. Stream the finished archive to the user-selected output URI. Do not report success until the provider output stream closes successfully.

### Restore into a selected SAF tree

1. Read the selected backup URI into a bounded app-private temporary archive.
2. Run verify_backup and plan_restore before changing provider content.
3. Require an explicit user-selected destination and a collision policy. Initial safe default: refuse existing target names; do not merge or overwrite silently.
4. Restore through the existing Core API into a new app-private staging directory.
5. Create destination directories and files through DocumentsContract and stream staged file bytes to provider output streams.
6. Track created document IDs. If a later write fails, attempt best-effort cleanup of files created by this operation and report any cleanup failures.

SAF providers do not promise filesystem rename semantics or a transaction spanning multiple documents. Unlike the current filesystem restore API, a provider-backed multi-file restore cannot be described as atomic. UI and operation history must communicate partial failure accurately.

## 5. Resource and security rules

- Never load a whole world, pack, or archive into memory. Use bounded streaming buffers.
- Apply Core limits before and during staging; also enforce a device free-space reserve.
- Treat display names, MIME types, sizes, document IDs, and provider responses as untrusted metadata.
- Normalize and validate relative paths; reject traversal, absolute paths, duplicate/case-colliding names, reserved Nexora metadata paths, and unsupported entries.
- Never follow symbolic links from a filesystem staging source.
- Use app-private cache for temporary staging; clean it after success, cancellation, and recoverable failure. Keep crash leftovers identifiable and bounded for later cleanup.
- Do not log full URI strings, document names containing private data, or absolute paths.
- Do not delete or overwrite source documents as part of backup.
- Check provider flags before write/delete operations. A read grant is not a write grant.
- Cancellation must close active streams and stop before creating additional destination files.

## 6. Kotlin/Core boundary

The Android implementation keeps SAF orchestration in Kotlin and calls a narrow Rust JNI library. The current bridge is deliberately limited to Core version and archive-path validation; it does not yet cross the boundary with streams, file handles, or backup job objects. Kotlin stages selected content in app-private paths. Add further JNI methods only when their ownership, cancellation, error, and threading contracts are explicit. A stream-native API or UniFFI may be evaluated later if it reduces staging costs without complicating provider ownership.

## 7. Required validation before shipping

- Unit-test path validation, duplicate handling, bounded stream limits, progress, cancellation, and limit validation. Add tests for cleanup and partial writes as the provider restore path is introduced.
- Instrumented tests with a local DocumentsProvider for read-only, write-only, revoked, moved, deleted, virtual-document, create, partial-write, and cleanup cases.
- Test on Android 10 and Android 11+ to verify the documented tree restrictions.
- Test low-storage conditions and process death during staging and restore.
- Verify that failed provider restores never overwrite pre-existing user documents.
- Test on real devices and at least one non-local provider; provider behavior must not be inferred from the emulator alone.
- Verify Bedrock world import/export only for locations and routes that are actually user-accessible on the tested Android versions.

## References

- Android Developers, https://developer.android.com/training/data-storage/shared/documents-files
- Android Developers, https://developer.android.com/reference/android/content/Intent
- Android Developers, https://developer.android.google.cn/guide/topics/providers/document-provider

## Exit criteria

This contract is complete when the Android application shell is created and the Kotlin SAF adapter, Rust staging calls, provider-backed restore, failure handling, and device test matrix above are implemented and verified. The current library is an initial implementation slice; full SAF integration remains pending.
