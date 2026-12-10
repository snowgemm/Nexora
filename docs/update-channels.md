# Update channels

Nexora has two release channels:

- **Nightly** follows successful builds from `main` and may contain regressions.
- **Stable** is published only from version tags named `vX.Y.Z`.

The Android app includes a Settings control named **Nhận cập nhật Nightly** in both flavors. It is off by default in Stable and on by default in Nightly. The preference is saved across updates, so users can choose either update stream. Both Android flavors use the same application ID and release signing certificate, so a channel change can be installed in place without uninstalling. If the latest Stable version is older than the installed Nightly build, Android cannot downgrade; the app explains that a newer Stable release is required.

The Android updater checks the selected Stable/Nightly channel when the app opens and when the user requests a manual check. It selects the APK matching the device ABI, validates the release manifest and HTTPS URL, downloads into app-private cache storage, enforces the declared size, verifies SHA-256, checks package/version identity and compares the APK signer with the installed app. The verified APK is streamed into Android PackageInstaller; the user must confirm installation in Android. Nexora never silently installs packages.

Release notes support Markdown headings, unordered and ordered lists, checkboxes, bold, italic, inline code, fenced code blocks and HTTPS links.

Desktop packages are distributed as direct installers. In-app desktop updates are not enabled yet: Tauri requires a dedicated updater signing key pair and signed updater artifacts. The existing Windows Authenticode certificate and Linux GPG key do not replace this key. The updater private key must be stored as a GitHub Actions secret and must never be committed.
