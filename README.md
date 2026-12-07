# Nexora

**One launcher. Every world.**

[Website](https://snowgemm.github.io/Nexora/) · [Android CI](https://github.com/snowgemm/Nexora/actions/workflows/android-saf-ci.yml) · [Rust CI](https://github.com/snowgemm/Nexora/actions/workflows/rust-ci.yml) · [MIT License](LICENSE)

Nexora is a planned cross-platform launcher and library manager for Minecraft Java Edition and Bedrock Edition. It aims to provide a consistent experience across desktop and Android while respecting each edition's platform, installation and licensing constraints.

> **Project status: foundation / pre-alpha.** The shared Rust core currently provides typed installation models, SQLite metadata persistence, file hashing, bounded ZIP inspection and a manifest-backed backup/verification/restore engine. The Android app has a Compose shell, SAF storage access, Bedrock package detection, bounded world-folder scanning, world search/sort, APK/split-set preflight and an in-app update checker with a manual GitHub Releases hand-off. Java/Bedrock installation providers, Java runtime management, the in-process Bedrock runtime and the full desktop launcher remain under development. Device and DocumentsProvider validation remain open.

## Release channels

- [Nexora Nightly](https://github.com/snowgemm/Nexora/releases/tag/nightly) — rolling prerelease packages from successful builds on main.
- [Nexora Stable](https://github.com/snowgemm/Nexora/releases/tag/stable) — rolling non-prerelease packages, updated after a successful Android CI build from a semantic-version tag such as `v0.1.0`. The version tag records the source commit; downloadable APKs and the update manifest are attached to the rolling `stable` release.

The Android publisher waits only for the matching Android CI run. It attaches the original ARM64 and x86_64 APKs, channel update manifest and SHA-256 checksums to the corresponding rolling GitHub Release. End users do not need to extract Actions artifacts. Desktop packaging is paused from automatic push builds and remains manually runnable for a later development phase.

Android includes a Receive Nightly Updates control in Settings in both flavors. It defaults off in Stable and on in Nightly, with the preference retained across updates. Both flavors share the same application ID and release signing certificate. Moving to an older Stable build from Nightly requires a newer Stable release because Android does not permit version downgrades. The update checker validates the channel manifest, APK asset metadata, declared SHA-256 value, package identity metadata and canonical release page, then opens GitHub Releases. Users download the APK and confirm the update with Android's system installer; Nexora does not install its own updates.

## Website and research

- [Download Nexora](https://snowgemm.github.io/Nexora/) — Android Stable and Nightly APKs, resolved from GitHub Releases.
- [Launcher comparison and source-reuse decisions](docs/research/launcher-benchmark.md).
- [Android design system](docs/design-system.md).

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

The Android app can detect and inspect an already-installed Bedrock package without copying its APKs, scan a user-selected worlds folder, search and sort discovered worlds, import and export validated .mcworld archives, inspect APK and split-set metadata, and create, verify or restore Nexora backup archives. It does not install Minecraft or access Minecraft private app data.

The Android shell has Home, Library, Tools and Settings navigation with custom vector icons and restrained selection motion. The visual system uses warm light surfaces, deep navy dark surfaces, amber/teal accents and no gradients.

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

Android CI builds and verifies Nightly and Stable APKs for ARM64 and x86_64, checks Rust JNI exports, runs unit tests and lint, verifies APK signatures and generates channel update manifests. Nightly follows main; Stable follows version tags. Desktop CI is available through manual workflow dispatch only while Android is the active target.

## Android storage boundaries

Nexora uses Android's Storage Access Framework (SAF). Select the accessible folder that directly contains your Bedrock world folders (commonly named minecraftWorlds). Android 11 and later restricts SAF access to Android/data and Android/obb; Nexora does not bypass those platform restrictions. Worlds stored only in Minecraft's private app storage must be exported from Minecraft before Nexora can manage them. See the [Android storage access restrictions](https://developer.android.com/training/data-storage/shared/documents-files#access-restrictions).

The Android build supports arm64-v8a and x86_64 APKs, with Android 6.0 (API 23) as the minimum version. Bedrock world import/export runs locally and leaves the original world untouched during export.

## Update implementation boundaries

The Android updater includes channel selection, startup and manual checks, an animated update dialog, Markdown release notes, release-manifest validation and a canonical GitHub Releases hand-off. Nexora does not download or install its own APK. Android's system package installer handles the user-initiated update after the user downloads the release asset. Desktop in-app updates are not enabled yet because Tauri requires its own updater signing key pair; the Authenticode and GPG keys are not substitutes.

## Licensing

Nexora-authored code is licensed under MIT. This license does not grant rights to Minecraft, Mojang or Microsoft trademarks, game assets, mods or other third-party material. Nexora is an independent community project and is not affiliated with Mojang Studios or Microsoft.
