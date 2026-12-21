# Troubleshooting and Recovery

User-facing guidance for common failures and how to recover without losing data.  
**Last reviewed:** 2026-12-21.

## 1. Where your data lives

| Data | Location | Survives app uninstall? |
|---|---|---|
| Nexora Android instance data (worlds, packs, settings) | Nexora's private app storage | **No.** Export/backup before uninstalling |
| Desktop registry (profile metadata) | App data folder, `nexora-registry.sqlite3` | Yes (per-OS app data) |
| Backup archives (`.zip`) | Location you chose when creating them | Yes |
| Imported worlds/packs you exported | Location you chose | Yes |
| The standalone Minecraft app and its worlds | Minecraft's own storage | Unaffected by Nexora actions |

**Golden rules:** Nexora never overwrites an existing folder during restore, never deletes the standalone Minecraft app's data, and never modifies installed game packages. If a Nexora operation reports failure, your originals are still intact unless the message explicitly says a write to a *new* location failed partway.

## 2. Backups and restore (desktop and Android)

**"Backup failed: source changed / file unavailable"**  
The source folder was modified while the backup ran (a game or sync client wrote to it). Close the game, wait for sync to finish, and retry. The partial archive is discarded; no output file is kept.

**"Backup failed: limit exceeded"**  
The source is larger than the configured ceilings (files, per-file size or total size). The error names the limit. Split the backup by folder, or raise the limit in a future version — do not assume the archive is complete.

**"Backup failed: symbolic link / unsupported entry"**  
Links and special files are rejected by design. Back up the real files instead of a linked tree.

**Verification fails with a digest mismatch**  
The archive does not match its own manifest: it is corrupted, truncated, or not a Nexora backup. Do not restore it. Re-create the backup from the original source. (Verification proves internal consistency, not who created the archive — see [security-review.md](security-review.md) §2.2.)

**Restore preview says "conflict" or "destination already exists"**  
Restore never merges into existing data. Choose a different folder name, or move/rename the existing folder yourself first, then preview again.

**Restore failed partway (Android SAF)**  
Nexora created only a new child folder and attempts reverse-order cleanup of documents it wrote. The error states whether rollback was complete. Delete the partial folder in your file manager if it remains, then retry to a fresh name. Your source archive is untouched.

## 3. Storage access (Android)

**The worlds folder shows "Disconnected"**  
Persisted SAF grants can be revoked by Android (or by a file-manager "release permissions" action). Reconnect the folder: Library → worlds card → connect, and re-select the same tree. Nexora shows `granted` / `revoked` states explicitly; it never reports "Connected" for a grant it cannot use.

**I cannot select `Android/data` or `Android/obb` in the folder picker**  
This is an Android 11+ platform restriction — the picker refuses those trees for every app. It is not a Nexora bug and no permission fixes it. See [android-saf.md](android-saf.md). For Minecraft worlds stored there, use Minecraft's own world export to a `.mcworld` file and import that file.

**"Allow Nexora to install apps from this source"**  
Split-APK installation needs the per-app "Install unknown apps" toggle for Nexora. The prompt takes you to the exact Android settings page; enable it for Nexora only, then retry the install. The final confirmation always remains Android's dialog.

**Inspection says signer/version metadata is "reported, not verified"**  
On Android versions below the verified-signing API, Nexora reports certificate fingerprints without claiming cryptographic verification. That wording is intentional — see [android-packages.md](android-packages.md).

## 4. Updates (Android)

**Update download fails with "not on the trusted HTTPS allowlist"**  
The updater only accepts GitHub release endpoints. If a network proxy rewrites URLs, the update is refused on purpose. Download the APK manually from the official GitHub release page and verify it against the published `SHA256SUMS`.

**"SHA-256 does not match the manifest"**  
Do **not** install the file. Re-download once; if it fails again, report it with the channel (Nightly/Stable), file name and release tag. The update was tampered with or truncated.

**Wrong APK for the device**  
Choose the ABI that matches your device (`arm64-v8a` for almost all modern phones; `x86_64` for emulators/selected devices). Installing a foreign ABI fails at the package stage.

## 5. Desktop library and registry

**"Cannot open the local profile registry"**  
The file in the app data folder is not a Nexora database (or a newer schema than this build understands). Nexora refuses to downgrade or overwrite it. Move the file aside (keep it — do not delete) and restart; a fresh registry is created. If you need the old profiles, use the newer app version that owns that schema.

**"Profile not saved" with a validation message**  
IDs use letters, digits, `.` `_` `-` `:` (max 128 bytes); display names must be non-empty; edition/platform/readiness come from the dropdowns. Fix the named field. IDs are immutable — create a new profile instead of renaming.

**Profile deletion**  
Deleting removes only the registry row. Game files, worlds and saves are never touched. The button requires a second "Confirm delete" click.

**Restore destination errors**  
The destination parent must be a real directory (not a symlink, not a file). Pick a different parent folder.

## 6. Crashes and bad behavior

**Android app crash**  
Reopen the app. If a specific action always crashes, capture: app version + channel, device model + Android version, the exact screen/action, and (if available) `adb logcat` output around the crash. Do **not** attach world files, account data or your `nexora-registry.sqlite3` to a public report.

**Bedrock runtime prototype (debug build) fails**  
The Runtime Lab build contains no Minecraft code; a failure there is a host-prototype issue, not a game issue. Report the session log written under the instance's `logs/` directory.

**Desktop app will not start after an update**  
Check the terminal output when launched from a shell (or the CI artifact's `BUILD-INFO` commit when running a packaged build). Registry errors are described in §5; all other startup errors abort with an explicit message rather than running half-configured.

## 7. Getting help

Include, for any report:

1. Nexora version, channel (Nightly/Stable) and platform (Android/desktop, ABI or OS).
2. What you did, what you expected, what happened instead (exact error text).
3. Whether originals are intact (they should be — say so if not).
4. Screenshots of the error card, not screenshots containing world data or personal paths you do not want public.

Redact absolute paths and any content you consider private. Nexora diagnostics are local and offline; nothing is uploaded automatically.

## 8. Related documents

- [core.md](core.md) — backup/restore guarantees and limits.
- [android-saf.md](android-saf.md) — grant lifecycle and Android 11+ restrictions.
- [android-distribution.md](android-distribution.md) — update verification details.
- [security-review.md](security-review.md) — why each control exists.
