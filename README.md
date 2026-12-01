# Nexora

**One launcher. Every world.**

[Android CI](https://github.com/snowgemm/Nexora/actions/workflows/android-saf-ci.yml) · [Rust CI](https://github.com/snowgemm/Nexora/actions/workflows/rust-ci.yml) · [MIT License](LICENSE)

Nexora is a planned cross-platform launcher and library manager for Minecraft Java Edition and Bedrock Edition. It aims to provide a consistent experience across desktop and Android while respecting each edition's platform, installation and licensing constraints.

> **Project status: foundation / pre-alpha.** The shared Rust core currently provides typed installation models, SQLite metadata persistence, file hashing, bounded ZIP inspection and a manifest-backed backup/verification/restore engine. The Android app has a Compose shell, SAF storage access, Bedrock package detection, bounded world-folder scanning, APK/split-set preflight and an in-app APK updater. Java/Bedrock installation providers, Java runtime management, game launch and the full desktop launcher remain under development. Device and DocumentsProvider validation remain open.

## Release channels

- [Nexora Nightly](https://github.com/snowgemm/Nexora/releases/tag/nightly) — rolling prerelease packages from successful builds on main.
- [Nexora Stable](https://github.com/snowgemm/Nexora/releases/tag/stable) — rolling stable packages published only from version tags such as v0.2.0.

The publisher waits for Android and Desktop CI to succeed for the same commit before attaching original APK, EXE, DEB and AppImage files to a GitHub Release. Update manifests, checksums and package-signing material are published alongside the installers. End users do not need to extract Actions artifacts.

Android includes a Receive Nightly Updates control in Settings in both flavors. It defaults off in Stable and on in Nightly, with the preference retained across updates. Both flavors share the same application ID and release signing certificate. Moving to an older Stable build from Nightly requires a newer Stable release because Android does not permit version downgrades. The updater validates the channel manifest, APK size, SHA-256 digest, package identity and installed signing certificate before handing installation to Android for user confirmation.

## Architecture

| Component | Technology | Responsibility |
| --- | --- | --- |
| Shared core | Rust | Domain models, archive inspection, backup and restore |
| Desktop app | Tauri 2 | Desktop shell; Rust commands call the shared core |
| Android app | Kotlin + Jetpack Compose | Native UI, SAF integration and package installer hand-off |
| Local database | SQLite | Library metadata, profiles, settings and operation history |
| Java provider | Rust + platform adapters | Java installations, versions, loaders and instances |
| Bedrock provider | Platform adapters | Compatible installations and user-owned content |

The Rust core exposes portable domain logic. Android framework operations remain in Kotlin. Java and Bedrock use separate provider boundaries because their installation and launch models differ.

## Current implementation

The Android app can detect and open an already-installed Bedrock package after an explicit user action, scan a user-selected worlds folder, inspect APK and split-set metadata, and create, verify or restore Nexora backup archives. It does not install Minecraft or access Minecraft private app data.

The Tauri desktop app is connected to the shared Rust Core for local backup creation, archive verification, restore preview and restore into a new folder. It does not yet launch Minecraft or manage Java/Bedrock installations.

## Development

From the repository root:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
```

Build Android JNI libraries with scripts/build-android-native.sh. Then, from apps/android:

```bash
./gradlew :saf:testDebugUnitTest :app:testNightlyDebugUnitTest :app:testStableDebugUnitTest :saf:lintDebug :saf:lintRelease :app:lintNightlyRelease :app:lintStableRelease :app:assembleNightlyRelease :app:assembleStableRelease
```

Desktop CI builds Windows NSIS EXEs and Linux DEB/AppImage packages for x64 and ARM64. Windows installers are Authenticode-signed; Linux packages receive detached GPG signatures. Android CI verifies four signed APKs and generates channel update manifests. Nightly follows main; Stable follows version tags. The release publisher requires successful Android and Desktop builds for the same commit.

## Update implementation boundaries

The Android updater includes channel selection, startup and manual checks, an animated update dialog, Markdown release notes, download progress, SHA-256 validation, APK identity and signer checks, and Android Package Installer hand-off. Desktop in-app updates are not enabled yet because Tauri requires its own updater signing key pair; the Authenticode and GPG keys are not substitutes.

## Licensing

Nexora-authored code is licensed under MIT. This license does not grant rights to Minecraft, Mojang or Microsoft trademarks, game assets, mods or other third-party material. Nexora is an independent community project and is not affiliated with Mojang Studios or Microsoft.