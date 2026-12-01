# Nexora

**One launcher. Every world.**

[![Android CI](https://github.com/snowgemm/Nexora/actions/workflows/android-saf-ci.yml/badge.svg?branch=main)](https://github.com/snowgemm/Nexora/actions/workflows/android-saf-ci.yml)
[![Rust CI](https://github.com/snowgemm/Nexora/actions/workflows/rust-ci.yml/badge.svg?branch=main)](https://github.com/snowgemm/Nexora/actions/workflows/rust-ci.yml)
[![MIT License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Nexora is a planned cross-platform launcher and library manager for Minecraft Java Edition and Bedrock Edition. The project aims to provide a consistent experience across desktop and Android while respecting each edition's platform, installation, and licensing constraints.

> **Project status: foundation / pre-alpha.** The shared Rust core has typed installation models, SQLite metadata persistence, file hashing, bounded ZIP inspection/extraction, and a manifest-backed backup/verification/restore engine. The Android app now has a Compose shell, user-granted SAF folder access, and JNI calls into Rust Core for backup creation, archive verification, restore planning, and new-directory restore. The app can create and export a backup, verify a selected archive, and restore it into a new folder in a user-selected SAF destination. Provider restore uses best-effort cleanup rather than an atomic transaction; synchronous Rust calls cannot be interrupted mid-call. Emulator/physical-device and external DocumentsProvider validation remain open. The Android app now detects the official Minecraft Bedrock Android package by its exact package ID and reports package version metadata. It also scans a user-selected, Android-accessible Bedrock worlds folder using bounded metadata checks without opening or modifying world databases. It also includes APK and split-set preflight: binary-manifest parsing for base/feature/configuration roles, cross-file package/version/current-signer checks, duplicate split/content detection, ABI hints, APK SHA-256 and Android API 36+ verified-signing results. Older Android versions report certificate metadata without claiming cryptographic verification. Device fixtures, complete dependency/delivery-rule validation, PackageInstaller hand-off, game runtime and release builds remain open.

## Vision

- One library for Java and Bedrock installations.
- Desktop support first-class, with Windows as the initial desktop target.
- Android support designed around native Android storage and package-installation rules.
- A shared Rust core for portable domain logic and file operations.
- Edition-specific providers rather than pretending Java and Bedrock use the same runtime.
- Free-first and offline-friendly. Online services should be optional unless required by the game platform.

## Planned platform architecture

| Component | Technology | Responsibility |
| --- | --- | --- |
| Shared core | Rust | Domain models, version metadata, archive inspection, file operations, backup and restore |
| Desktop app | Tauri 2 | Desktop shell and UI; Rust commands call the shared core |
| Android app | Kotlin + Jetpack Compose | Native Android UI, SAF/storage integration, package installation hand-off |
| Local database | SQLite | Library metadata, profiles, settings and operation history |
| Java provider | Rust core + platform adapters | Java installations, game versions, loaders and instance metadata |
| Bedrock provider | Platform adapters | Detect and manage compatible existing Bedrock installations and user-owned content |

The Rust core should expose a small, stable API. Android-specific operations remain in Kotlin where Android framework APIs are required. Tauri is the desktop shell, not a requirement for the Android app.

### Direct downloads

After a successful Android or Desktop CI run on `main`, the release publisher attaches the original installers to two rolling GitHub Releases. Download the file for your platform directly; no Actions-artifact ZIP extraction is required:

- [Nexora Beta](https://github.com/snowgemm/Nexora/releases/tag/beta) — prerelease builds.
- [Nexora Stable](https://github.com/snowgemm/Nexora/releases/tag/stable) — stable channel.

The releases contain individual `.apk`, `.exe`, `.deb` and `.AppImage` files when available, plus detached GPG signatures, public verification material and SHA-256/build metadata. GitHub Actions still stores intermediate artifacts internally; end users should use the Releases links above.

### Desktop build artifacts

The Tauri 2 desktop app is connected to the shared Rust Core for local backup creation, archive verification, restore preview and restore into a new folder. It does not yet launch Minecraft or manage Java/Bedrock installations. Desktop CI produces separate Beta and Stable packages for Windows and Linux on native x64 and ARM64 runners: Windows NSIS setup EXEs, Linux DEB packages and portable AppImages. Each channel, OS and architecture is built separately. Android CI creates four signed APKs: Beta and Stable for `arm64-v8a` and `x86_64`. The release publisher attaches original installers directly to the Beta and Stable GitHub Releases. Stable keeps `com.snowgemm.nexora`; Beta uses `com.snowgemm.nexora.beta` so both channels can be installed side by side. See [docs/android-distribution.md](docs/android-distribution.md) and [docs/desktop-packaging.md](docs/desktop-packaging.md).

## Edition support goals

### Java Edition

- Detect and manage existing game installations and profiles.
- Support official version metadata and authenticated launch flows.
- Manage separate instances and Java runtime requirements.
- Add loader integration in stages: Fabric, Forge, NeoForge and Quilt.
- Manage compatible mods and resource packs without mixing files between instances.

### Bedrock Edition

- **Windows:** detect and integrate with a compatible, already-installed Minecraft for Windows package. Do not redistribute the game or bypass Microsoft Store, Xbox, or package entitlement checks.
- **Android:** detect compatible installations and manage user-provided, legally obtained installation packages where Android permits it.
- Manage worlds, resource packs, behavior packs and add-ons using documented formats and user-granted storage access.
- Inspect APK metadata, package identity, signing certificates, version, ABI and split-package structure before offering an installation hand-off.
- Never silently replace an installed package, bypass Android signature checks, or claim that an arbitrary APK is safe or compatible.

Nexora is not intended to create a Bedrock runtime from scratch. Managing an installation is different from supplying or emulating the game itself.

## Android package handling

The Android app may support user-selected APK and split-APK bundles as an installation workflow, subject to Android platform rules:

1. The user selects a local file through the system document picker.
2. Nexora inspects the package metadata and reports what it can verify.
3. For split packages, Nexora checks that the required parts are present and belong to the same package/version/signing identity.
4. Android's package installer performs the installation and presents any required system confirmation.
5. Nexora re-detects the installed package and reports whether it can manage that installation.

Nexora will not host, scrape, bundle, or redistribute third-party Minecraft APKs. A source website or video description is not proof of authenticity, safety, compatibility, or licensing.

## Repository layout (target)

The following is the intended layout. Directories will be added as their components are implemented.

```text
Nexora/
├── apps/
│   ├── desktop/          # Tauri 2 desktop shell and static UI
│   └── android/
│       ├── app/          # Compose application shell
│       └── saf/          # Storage Access Framework adapter
├── crates/
│   ├── nexora-core/      # Shared domain logic and public core API
│   ├── nexora-android-ffi/ # Narrow Rust-to-JVM JNI adapter
│   ├── nexora-java/      # Java Edition provider
│   └── nexora-bedrock/   # Bedrock metadata and content management
├── docs/
│   ├── architecture.md
│   ├── core.md
│   └── roadmap.md
├── Cargo.toml            # Rust workspace
├── README.md
└── LICENSE
```

The Tauri 2 desktop app under `apps/desktop` is connected to Rust Core backup and restore operations; Java/Bedrock launch providers and installation management remain unimplemented. Desktop CI builds separate Beta and Stable packages for Windows and Linux on native x64 and ARM64 runners. The Android `apps/android/app` Compose shell and `apps/android/saf` storage library now exist. The app does not install Minecraft. It can detect and open an already-installed Android Bedrock package after an explicit user action; desktop launch and Java runtime workflows remain unimplemented.

## Development principles

- **Verify before integrating:** inspect upstream documentation, source code, license, maintenance state and platform compatibility before adopting a dependency or implementation.
- **Keep providers separate:** Java and Bedrock have different packaging, launch and content models.
- **No credential shortcuts:** use supported authentication flows; never collect or store account passwords directly.
- **Least privilege:** request Android storage and package-install permissions only when a feature needs them.
- **Safe file operations:** validate archive paths, prevent path traversal, use temporary files and make destructive operations explicit.
- **No bundled game assets:** users supply and authenticate their own legally obtained game installations.
- **Test each platform:** a successful desktop build does not establish Android compatibility, or vice versa.

## Build and test — Rust core

The initial `nexora-core` Rust library is available. From the repository root:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
```

The library currently contains typed edition/platform/installation models, SQLite metadata persistence and operation history, portable archive-path validation, streaming SHA-256 helpers, bounded ZIP inspection/extraction, and manifest-backed backup, verification and new-directory restore. The initial ZIP reader accepts Stored and Deflate entries; ZIP64, encrypted entries, symbolic links and unsupported compression methods are rejected. These utilities do not inspect APK metadata or install/launch Minecraft. CI checks the Rust workspace on Ubuntu and Windows. The Android build packages the Rust JNI library for `arm64-v8a` and `x86_64`. The workspace declares Rust 1.89.0 as its MSRV and pins Rust 1.100.1 for local/Android builds in `rust-toolchain.toml`; Rust CI checks both versions on Ubuntu and Windows. With JDK 17, Android SDK 36, NDK 28.2.13676358, and `cargo-ndk` 4.1.2, run `bash scripts/build-android-native.sh`, then from `apps/android` run `./gradlew :saf:testDebugUnitTest :app:testBetaDebugUnitTest :app:testStableDebugUnitTest :saf:lintDebug :saf:lintRelease :app:lintBetaRelease :app:lintStableRelease :app:assembleBetaRelease :app:assembleStableRelease`. On Windows, use `gradlew.bat` with the same tasks.

## Licensing

Nexora-authored source code is licensed under MIT (see `LICENSE`). The Gradle Wrapper scripts and JAR are distributed under Apache-2.0; see `LICENSES/Apache-2.0.txt` and `THIRD_PARTY_NOTICES.md`.

## CI

GitHub Actions validates Rust formatting, Clippy and tests on Ubuntu and Windows; Desktop CI packages the Tauri shell as a Windows NSIS setup EXE, Linux DEB and AppImage. Android CI builds JNI libraries for `arm64-v8a` and `x86_64`, tests the Beta and Stable debug variants, lints both release variants, and assembles signed Beta and Stable releases. ABI splitting produces four independently downloadable APKs (`Nexora-Beta-arm64-v8a.apk`, `Nexora-Beta-x86_64.apk`, `Nexora-Stable-arm64-v8a.apk`, and `Nexora-Stable-x86_64.apk`). CI verifies each APK's ABI, package ID, version channel, signature and shared signing-certificate fingerprint, then uploads each APK and SHA-256 checksums as separate seven-day intermediate artifacts. A separate publisher workflow copies the original files to the rolling Beta and Stable GitHub Releases so users can download APK/EXE/DEB/AppImage files directly without extracting an Actions ZIP. Both workflows run on pushes to `main`, pull requests targeting `main`, and manual dispatch. Third-party Actions are pinned to full commit SHAs.

## Android app build

The Android app is a native Compose module. Rust is built separately as a JNI shared library and packaged from `apps/android/app/src/main/jniLibs`; generated `.so` files are intentionally ignored by Git. Use `scripts/build-android-native.sh` before the Gradle build. The script targets 64-bit ARM phones and x86-64 emulators. The app remains usable without the native library, but reports the Rust bridge as unavailable.

### Android APK and split-set preflight

Use the system document picker to select one APK or a group of base/split APKs. Nexora copies each selected file into bounded app-private staging, reads the binary Android manifest root attributes, asks PackageManager for package/version/SDK and signer metadata, scans ZIP entry names for native library ABIs without extracting them, and calculates each APK SHA-256 digest.

The preflight checks that the set has exactly one base APK, unique split names, one package identity, one version code and matching current signer-certificate fingerprints. It reports feature/configuration split roles where the manifest declares them, checks referenced configuration targets, detects duplicate file content and shows ABI matches for the current device. On Android API 36 and later it also uses `PackageManager.getVerifiedSigningInfo` with APK Signature Scheme v2 as the minimum accepted scheme. Earlier Android versions report certificate metadata only.

This is a consistency preflight, not an installability or safety verdict. It does not fully evaluate split dependencies, dynamic-feature delivery rules, provenance, licensing or malware. PackageInstaller remains the final platform authority, and this feature does not install or replace packages.

### Android Bedrock installation detection

Nexora queries only the known Minecraft Bedrock Android package ID, `com.mojang.minecraftpe`, through a narrow manifest `<queries>` declaration. It reports the installed package's version name and version code when visible. The detector does not enumerate installed applications, request `QUERY_ALL_PACKAGES`, access Minecraft's private app data, or launch the game automatically. A user-triggered **Open Minecraft** button uses Android's package launch intent only after the package is detected. A matching package ID is not proof of publisher identity, purchase entitlement, provenance or safety. Preview builds and alternate package IDs are not included in this initial detector. Android may return no launch intent for a package without a front-door activity; Nexora reports that case instead of guessing an activity component.

### Android Bedrock world discovery

Choose a folder that directly contains Bedrock world directories. Nexora checks at most 256 child folders for both `level.dat` and a `db/` directory, and reads an optional `levelname.txt` using a 4 KiB limit. It only lists metadata markers; it does not open LevelDB, copy, edit, import or delete worlds. Android 11+ blocks SAF access to `Android/data` and `Android/obb`, so the scan only covers folders the user can actually grant to Nexora.

### Android backup operations

- **Create:** copy the user-selected SAF tree into bounded private staging, create and verify the ZIP with Rust Core, then export the archive using `ACTION_CREATE_DOCUMENT`.
- **Verify:** import a user-selected archive into private staging and run Rust manifest, entry-set, size and SHA-256 verification.
- **Restore:** import and verify the archive, preview a new private destination, restore with Rust Core, then create a new child directory and files in the selected SAF tree. Existing documents are not merged or overwritten.

SAF multi-document restore is not atomic. On provider failure Nexora attempts to delete documents created by that operation and reports whether cleanup completed. Cancellation stops SAF streaming; a synchronous Rust call finishes before cancellation is observed at the next boundary. All archive work runs on `Dispatchers.IO`, not the Compose main thread.

## Roadmap

See [docs/roadmap.md](docs/roadmap.md) for staged milestones and acceptance criteria, [docs/architecture.md](docs/architecture.md) for technical boundaries, [docs/android-saf.md](docs/android-saf.md) for the SAF permission and staging contract, and [docs/android-distribution.md](docs/android-distribution.md) for Beta/Stable APK channels and ABI downloads.

## Licensing and trademarks

The Nexora source code in this repository is licensed under the MIT License; see [LICENSE](LICENSE). This license does not grant rights to Minecraft, Minecraft assets, Mojang or Microsoft trademarks, third-party launchers, mods, or other third-party material. Their respective terms continue to apply.

Nexora is an independent community project and is not affiliated with, endorsed by, or sponsored by Mojang Studios or Microsoft.
