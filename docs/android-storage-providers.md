# Android Storage Provider Architecture

**Status:** SAF remains the only implemented user-selected storage provider. Shared-storage All files access remains deferred. Shizuku is not integrated and is not used to cross another application's app-specific storage boundary.  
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
| Shizuku | Research only; not integrated | No Minecraft storage access | Nexora does not use shell/root identity to cross another application's protected app-specific storage boundary |
| Nexora private storage | Implemented | Nexora's own staging, cache and app data | Not a provider for Minecraft's private app data |

A provider must report capabilities per operation. Do not infer that a provider which can list a directory can also create, overwrite, delete, or atomically rename files.

## 3. Shizuku boundary

Shizuku was researched but is not integrated into Nexora's Storage subsystem. Nexora will not use shell or root identity to read or modify another application's protected app-specific storage, including Minecraft's `Android/data` directory. Android's app sandbox is a privacy boundary, not a missing SAF permission.

Nexora's supported world workflow remains:
- Use SAF for locations the system picker allows the user to select.
- When Minecraft stores a world in its app-specific storage, use Minecraft's own world-export function when available to create a `.mcworld` archive.
- Import that archive into a destination folder accessible through SAF.

Any future Shizuku use must be evaluated separately and limited to legitimate device-level operations that do not cross another application's protected app-data boundary. It must remain optional and require explicit user consent.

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
- Do not integrate Shizuku or shell/root execution as a way to cross another application's app-specific storage boundary.
- Never infer broader file access from a permission dialog or a successful capability check.

## References

- Android Developers, Storage Access Framework: https://developer.android.com/training/data-storage/shared/documents-files
- Android Developers, Manage all files: https://developer.android.com/training/data-storage/manage-all-files
- Android Developers, Android 11 storage updates: https://developer.android.com/about/versions/11/privacy/storage
- Google Play, Use of All files access: https://support.google.com/googleplay/android-developer/answer/10467955
