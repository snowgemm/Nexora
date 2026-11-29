# Nexora

**One launcher. Every world.**

Nexora is a planned cross-platform launcher and library manager for Minecraft Java Edition and Bedrock Edition. The project aims to provide a consistent experience across desktop and Android while respecting each edition's platform, installation, and licensing constraints.

> **Project status: foundation / pre-alpha.** The shared Rust core now has typed installation models, SQLite metadata persistence, operation history, file hashing, bounded ZIP inspection/extraction, and a manifest-backed backup/verification/restore engine with tests and CI. The repository also contains an initial Kotlin SAF library for bounded, user-granted tree/file staging and backup export. There is still no production launcher UI, Compose app, Rust/JNI bridge, provider-backed restore, Android APK inspector, game installer, game runtime, or release. Device/provider integrations remain unverified.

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
│   ├── desktop/          # Tauri 2 desktop application
│   └── android/          # Kotlin / Jetpack Compose application
├── crates/
│   ├── nexora-core/      # Shared domain logic and public core API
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

The desktop and full Android application directories are still planned. The initial `apps/android/saf` Android library exists; it is a storage adapter, not an installable Nexora app.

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

The library currently contains typed edition/platform/installation models, SQLite metadata persistence and operation history, portable archive-path validation, streaming SHA-256 helpers, bounded ZIP inspection/extraction, and manifest-backed backup, verification and new-directory restore. The initial ZIP reader accepts Stored and Deflate entries; ZIP64, encrypted entries, symbolic links and unsupported compression methods are rejected. These utilities do not inspect APK metadata or install/launch Minecraft. CI checks the Rust workspace on Ubuntu and Windows. The Kotlin SAF library has a separate Android SDK/Gradle workflow; from `apps/android`, run `gradle :saf:testDebugUnitTest :saf:assembleDebug` with JDK 17 and Android SDK 36.

## Roadmap

See [docs/roadmap.md](docs/roadmap.md) for staged milestones and acceptance criteria, [docs/architecture.md](docs/architecture.md) for technical boundaries, and [docs/android-saf.md](docs/android-saf.md) for the SAF permission and staging contract.

## Licensing and trademarks

The Nexora source code in this repository is licensed under the MIT License; see [LICENSE](LICENSE). This license does not grant rights to Minecraft, Minecraft assets, Mojang or Microsoft trademarks, third-party launchers, mods, or other third-party material. Their respective terms continue to apply.

Nexora is an independent community project and is not affiliated with, endorsed by, or sponsored by Mojang Studios or Microsoft.
