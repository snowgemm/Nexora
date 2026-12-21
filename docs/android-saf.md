# Android Storage Access Framework Integration Contract

**Status:** the Compose app, Kotlin SAF staging/export, JNI backup APIs, and provider-backed new-directory restore path are implemented. Rust JNI handles create, verify, preview, and filesystem restore. Kotlin handles SAF staging and writes a new SAF folder with best-effort rollback. A focused local DocumentsProvider test covers cleanup of an unstarted export document; broader provider and physical-device validation remain pending.
**Reviewed:** 2026-11-30.

This document defines the Android storage boundary for Nexora. `apps/android/app` is the Compose application shell. `apps/android/saf` implements picker contracts, persisted URI grants, bounded tree/document staging into private cache, portable-name checks, backup export, and provider-backed restore into a new child directory. `NexoraOperations` connects those operations to the Rust backup engine through private filesystem paths. This is not yet a Minecraft launcher or a claim that Bedrock app-private world access is complete.

## Implementation snapshot

Implemented in `apps/android/saf`:

- `ACTION_OPEN_DOCUMENT_TREE` and `ACTION_OPEN_DOCUMENT` picker contracts, plus `ACTION_CREATE_DOCUMENT` for backup export.
- Persistable read/write grant handling with revocation checks.
- Bounded directory/document streaming into app-private cache workspaces.
- SAF restore export into a newly-created child directory, with preflight validation and best-effort deletion of documents created by a failed operation.
- Entry, file-count, per-file, total-byte, depth, and free-space-reserve limits; cancellation checks; duplicate/case-collision and reserved-path rejection.
- JVM unit tests for portable paths, transfer budgets, progress, cancellation, and limit validation; Android SDK/Gradle CI builds and tests the library.
- Android emulator instrumentation that uses a local DocumentsProvider to verify deletion of an empty output document created by the picker.

Implemented outside this library: Compose backup/verify/restore controls, `NexoraOperations`, JNI Core create/verify/plan/restore methods, and a Bedrock world metadata scanner that uses this library's tree listing boundary. Not implemented yet: broader DocumentsProvider instrumentation for revoked/moved grants and partial writes, process-death/low-storage device validation, and physical-device/provider matrix.

## 1. Decision

- Kotlin owns Android intents, content:// URIs, persisted URI grants, DocumentsContract, ContentResolver, lifecycle, and user-facing permission state.
- Rust Core continues to own portable archive validation, backup manifests, hashing, and restore validation.
- A SAF URI is an opaque provider handle. It is never converted into a filesystem path or passed to path-based Rust APIs as though it were one.
- Until a stream-native Core API exists, Kotlin stages content into Nexora's app-private cache using bounded streaming copies. The existing path-based Core APIs operate only on those private staging paths.
- Large I/O and Rust calls run on a background worker. Compose must not perform file traversal, copying, ZIP work, or hashing on the main thread.
- Keep SAF as the default storage path. Do not request `MANAGE_EXTERNAL_STORAGE` merely to simplify this SAF backup workflow.
- A future optional All files access mode may be considered only if Nexora's shipped, user-facing file-management functionality genuinely requires broad shared-storage management and the distribution policy permits it. Explain the exact scope and limitations before sending the user to Special app access; never auto-enable it or block the app when declined.
- `MANAGE_EXTERNAL_STORAGE` does not grant access to other apps' private `Android/data` directories or private internal data. Do not claim it unlocks Minecraft's private app data. Validate access against Android version and OEM behavior.

## 2. User-granted access

### Optional All files access (not part of the current implementation)

If a future Nexora release adds a genuine file-manager workflow that cannot be delivered effectively through SAF/MediaStore, evaluate `MANAGE_EXTERNAL_STORAGE` separately. It is a special app access, not a normal runtime permission dialog: explain why broad access is needed, open the system All files access settings page only after the user chooses it, and check `Environment.isExternalStorageManager()` on return. Keep the app fully usable with SAF if the user declines. Distribution through Google Play requires a qualifying core use case and policy declaration/review; approval is not guaranteed. The permission covers shared storage, not other apps' private data directories.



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
- If generation or staging fails before the export gateway opens the selected output, attempt to delete the empty document created by ACTION_CREATE_DOCUMENT. Once writing starts, report whether provider cleanup succeeded.

Persistable access is not permanent ownership: moving or deleting a document can invalidate a stored URI grant.

## 3. Android version constraints

SAF is user-mediated access, not a bypass for Android storage sandboxing.

On Android 11 (API 30) and later, ACTION_OPEN_DOCUMENT_TREE cannot grant access to:
- internal shared-storage root;
- reliable SD-card volume roots;
- the Download directory;
- Android/data/ and its descendants;
- Android/obb/ and its descendants.

Therefore Nexora must not promise direct access to Minecraft's app-private Bedrock data, worlds, or packs when Android denies access. The world scanner works only for a folder that the system picker allows the user to grant, such as an accessible external worlds directory; it does not attempt to bypass Android/data restrictions. Availability depends on Android version, device/provider behavior, and where the user-selected content actually resides. Provide supported import/export flows using files or folders the user can select; report inaccessible locations clearly.

### Bedrock world metadata discovery

The Android app layer uses a separate, read-only persisted SAF tree grant for a folder that directly contains world folders. It bounds the root listing to 5,000 entries, scans at most 256 child directories, and limits each world-folder listing to 2,048 entries. A folder is shown as a world candidate only when it contains a regular `level.dat` file and a `db/` directory. Nexora may read `levelname.txt` up to 4 KiB for a display name and notes optional `world_icon.jpeg`, `behavior_packs/`, and `resource_packs/` markers.

The scanner does not open the LevelDB files, parse or modify `level.dat`, copy worlds, or inspect pack contents. A candidate is a folder-structure match, not a guarantee that the world is valid, intact, compatible, or loadable. The feature covers only the folder the user can grant through the system picker; Android 11+ blocks SAF access to `Android/data` and `Android/obb` and their descendants.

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
2. Run `plan_restore` before creating any provider documents; this verifies the manifest, archive entry set, file sizes, and SHA-256 digests while producing the restore preview.
3. Require an explicit user-selected destination tree. The first implementation always creates a new child folder with a generated name; it never merges into existing user content.
4. Restore through the Rust Core API into a new app-private staging directory. Core re-checks entry paths, file sizes, manifest membership, and SHA-256 digests.
5. Preflight the staging tree for symlinks, special files, non-portable names, case collisions, file/entry/depth limits, and total bytes before writing to SAF.
6. Query the destination's `FLAG_DIR_SUPPORTS_CREATE` capability, create the new folder and descendants through `DocumentsContract.createDocument`, and stream each regular file to its provider output stream.
7. Track every created document URI. If a later write fails or streaming is cancelled, attempt reverse-order deletion of all created documents and report whether cleanup completed.

SAF providers do not promise filesystem rename semantics or a transaction spanning multiple documents. Unlike Rust's filesystem restore API, provider-backed restore is not atomic. The UI reports that a new folder is being written and surfaces partial-cleanup failures; it never claims that a provider rollback is guaranteed.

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
- Cancellation must close active streams and stop before creating additional destination files. Synchronous Rust operations finish their current call before Kotlin observes cancellation and proceeds to cleanup.

## 6. Kotlin/Core boundary

The Android implementation keeps SAF orchestration in Kotlin and passes only app-private filesystem paths to the JNI adapter. The JNI surface exports `nativeCreateBackup`, `nativeVerifyBackup`, `nativePlanRestore`, and `nativeRestoreBackup`, plus Core version and portable path validation. Results use a small JSON envelope with a success flag and either typed summary fields or an error message; no `content://` URI crosses JNI.

The JNI calls are synchronous and must run on `Dispatchers.IO`. SAF transfer stages receive an Android `CancellationSignal`; cancellation can stop streaming and provider writes, but it cannot interrupt a Rust call already executing. Kotlin checks cancellation immediately after each native call and cleans private workspaces. A future native cancellation API may be considered only if long-running Core operations need cooperative interruption.

## 7. Required validation before shipping

- Unit-test path validation, duplicate handling, bounded stream limits, progress, cancellation, workspace preflight, and limit validation. Provider cleanup and partial-write behavior still need instrumentation tests.
- Instrumented tests with a local DocumentsProvider for read-only, write-only, revoked, moved, deleted, virtual-document, create, and partial-write cases. A focused test already covers cleanup of an unstarted export document.
- Test on Android 10 and Android 11+ to verify the documented tree restrictions.
- Test low-storage conditions and process death during staging and restore.
- Verify that failed provider restores never overwrite pre-existing user documents.
- Test on real devices and at least one non-local provider; provider behavior must not be inferred from the emulator alone.
- Verify Bedrock world discovery, import and export only for locations and routes that are actually user-accessible on the tested Android versions; the metadata scanner is implemented, but provider and device validation remains open.

## References

- Android Developers, https://developer.android.com/training/data-storage/shared/documents-files
- Android Developers, https://developer.android.com/reference/android/content/Intent
- Microsoft Learn, https://learn.microsoft.com/en-us/minecraft/creator/documents/createaworldtemplate?view=minecraft-bedrock-stable

## Exit criteria

This contract is complete when the Compose app, Kotlin SAF adapter, Rust backup calls, provider-backed restore, failure handling, local DocumentsProvider tests, and device/provider matrix above are implemented and verified. The code integration is in place; provider and device validation remains pending.
