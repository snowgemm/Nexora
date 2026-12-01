# Android Storage Provider Architecture

**Status:** SAF remains the default provider. An optional Shizuku UserService prototype performs a read-only check against two fixed Minecraft world-folder locations. Actual access is device-dependent and physical-device validation remains pending. Shared-storage All files access remains deferred.  
**Reviewed:** 2026-12-01.

## 1. Verified Android boundaries

### Storage Access Framework

Nexora uses `ACTION_OPEN_DOCUMENT_TREE` and persistable URI grants for user-selected folders. The grant covers only the chosen tree.

On Android 11 (API 30) and later, the system picker cannot grant a tree grant for `Android/data` or `Android/obb` and their descendants. This is an Android platform restriction, not a missing runtime permission in Nexora.

### All files access

`MANAGE_EXTERNAL_STORAGE` is special app access. The user must enable it in Android Settings, and Nexora must check `Environment.isExternalStorageManager()` after returning.

It grants broad access to shared storage, but **does not grant access to another app's app-specific directories under `Android/data`**. It therefore does not solve the Minecraft private-world-directory case. Do not add this permission solely to make `Android/data` appear in the folder picker.

Google Play treats All files access as high-risk/sensitive. An app must show that SAF or other narrower APIs are insufficient for its core functionality and submit the required declaration. Eligibility and approval are not guaranteed.

## 2. Provider matrix

| Provider | Status | Intended scope | Important limits |
|---|---|---|---|
| SAF | Implemented | User-selected documents and directory trees | Cannot select `Android/data` or `Android/obb` on Android 11+ |
| Shared storage (`MANAGE_EXTERNAL_STORAGE`) | Deferred | Broad shared-storage file management, if justified | Does not grant other apps' app-specific directories |
| Shizuku | Read-only diagnostic prototype | Checks whether the current Shizuku/Sui identity can list two fixed Bedrock world-folder locations | Does not copy or modify files; shell/ADB permissions vary by Android version and device; root and shell are different trust levels |
| Nexora private storage | Implemented | Nexora's own staging, cache and app data | Not a provider for Minecraft's private app data |

A provider must report capabilities per operation. Do not infer that a provider which can list a directory can also create, overwrite, delete, or atomically rename files.

## 3. Shizuku integration gate

The current prototype is intentionally read-only. It uses the published Shizuku API 13.1.5 and a UserService/AIDL contract; it does not use the deprecated `newProcess()` API. The service probes only two fixed locations beneath the primary external-storage root:

- `Android/data/com.mojang.minecraftpe/files/games/com.mojang/minecraftWorlds`
- `games/com.mojang/minecraftWorlds`

It reports whether each directory exists, can be read/listed, and contains direct child folders matching the `level.dat` + `db/` markers. It does not return world names or file contents and does not mutate data. These checks are diagnostic only; they do not prove that a world is intact or loadable, and they do not grant Nexora a persistent provider-backed file handle.

The official Shizuku API can expose a UserService running with a shell (UID 2000) or root (UID 0) identity. These are different security contexts. The Shizuku project explicitly warns that ADB permissions are limited and vary by Android version, and recommends checking the server UID and required permissions before operations.

Before Nexora adds a Shizuku provider:

1. Keep it optional. Nexora must remain usable without Shizuku, root, or wireless debugging.
2. Track Binder received/dead state and request Shizuku's own permission through its documented listener API.
3. Distinguish shell from root. Never label a shell-backed session as root.
4. Probe each capability on the current device; do not claim access based only on Shizuku being installed or permission being granted.
5. Scope every operation to an explicit user-selected or clearly identified Minecraft location. Never scan unrelated application data.
6. Do not silently fall back to a more privileged identity. Explain the requested operation and show its exact scope before consent.
7. Add Android-version and OEM-device tests before enabling any file operation in a release.
8. Validate the read-only probe on physical Android 11–16 devices, including non-root Shizuku shell and Sui/root, before designing copy/import/export on top of it.

The Shizuku API does not itself guarantee access to a path. A successful permission dialog is not proof that a requested file can be read or written.

## 4. Minecraft world workflow

- If a world is available in a folder the user can grant through SAF, Nexora may scan, import, export, and back it up within the permissions actually granted.
- If Minecraft stores a world in its app-specific storage and Android denies Nexora access, Nexora must not display a false `Connected` state or imply that All files access fixes it.
- Use Minecraft's own world-export feature when available to produce a `.mcworld` archive. The user can then select that archive through `ACTION_OPEN_DOCUMENT` and import it into a destination folder that both apps can use.
- A world imported into an accessible folder is not guaranteed to appear in Minecraft if Minecraft is configured to use a different storage location.

## 5. Implementation rules

- SAF stays the default and least-privilege provider.
- Never request broad storage access at first launch without a clear, policy-eligible feature and an explanation.
- Keep URI grants opaque; never convert a `content://` URI to a guessed filesystem path.
- Expose permission states as `not requested`, `granted`, `revoked`, or `unavailable`; expose operation capabilities separately.
- Show a recoverable error and retain an existing valid grant when a replacement folder fails validation.
- Do not claim that MANAGE_EXTERNAL_STORAGE or Shizuku universally unlocks `Android/data`.
- The current Shizuku dependency adds only a user-triggered, read-only diagnostic. Do not add copy/write/delete operations until physical-device capability tests and security review are complete.
- Never infer read/write support from a successful directory-listing probe.

## References

- Android Developers, Storage Access Framework: https://developer.android.com/training/data-storage/shared/documents-files
- Android Developers, Manage all files: https://developer.android.com/training/data-storage/manage-all-files
- Android Developers, Android 11 storage updates: https://developer.android.com/about/versions/11/privacy/storage
- Google Play, Use of All files access: https://support.google.com/googleplay/android-developer/answer/10467955
- Shizuku API developer guide: https://github.com/RikkaApps/Shizuku-API
- Shizuku API 13.1.5: https://central.sonatype.com/artifact/dev.rikka.shizuku/api/13.1.5
- Shizuku provider 13.1.5: https://central.sonatype.com/artifact/dev.rikka.shizuku/provider/13.1.5
