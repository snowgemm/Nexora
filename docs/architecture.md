# Nexora Architecture

**Status:** proposed architecture, updated after Phase 1 source and platform review.  
**Last reviewed:** 2026-11-30.

## 1. Goals

1. Share portable business logic between desktop and Android without forcing both platforms into one UI framework.
2. Keep Java and Bedrock edition behavior behind separate provider boundaries.
3. Keep platform-specific installation and launch operations in platform adapters.
4. Make file management safe, observable and recoverable.
5. Avoid a mandatory hosted backend.

## 2. High-level components

```text
                 ┌───────────────────────────┐
                 │       Nexora UI           │
                 │                           │
                 │ Tauri desktop / Compose   │
                 └─────────────┬─────────────┘
                               │ typed commands
                 ┌─────────────▼─────────────┐
                 │      Application API      │
                 │ profiles / library / jobs │
                 └─────────────┬─────────────┘
                               │
          ┌────────────────────┼────────────────────┐
          │                    │                    │
┌─────────▼────────┐  ┌────────▼────────┐  ┌────────▼────────┐
│   Nexora Core    │  │  Java Provider  │  │ Bedrock Provider│
│ models, storage, │  │ versions,       │  │ detection,      │
│ archives, backup │  │ instances, mods │  │ packs, worlds   │
└─────────┬────────┘  └─────────────────┘  └────────┬────────┘
          │                                          │
  ┌───────▼────────┐                       ┌─────────▼────────┐
  │ SQLite + files │                       │ Platform adapters│
  └────────────────┘                       │ Windows / Android│
                                           └──────────────────┘
```

The diagram describes logical boundaries. It does not imply that every provider can launch every edition on every operating system.

## 3. Technology choices

### Shared core — Rust

Use Rust for portable logic that benefits from strong types and predictable file handling:

- domain models and validation;
- version/profile metadata;
- archive inspection and safe extraction;
- file hashing and integrity checks;
- backup manifests and restore planning;
- provider-independent library operations.

Keep Android framework integration in Kotlin. `crates/nexora-android-ffi` exposes Core version, portable path validation, backup creation, backup verification, restore preview, and filesystem restore. JNI arguments are app-private filesystem paths only; SAF URIs never cross the boundary. The adapter uses `jni` 0.22.4 `EnvUnowned` and `jni_mangle`, returns a bounded JSON success/error envelope for file operations, and maps path-validation failures to `IllegalArgumentException`. Keep the surface synchronous and narrow; Kotlin must invoke it from a blocking worker.

The first implemented crate is `crates/nexora-core`. It owns edition/platform/installation value types, portable archive-path validation, streaming SHA-256 utilities, and a synchronous ZIP inspection/extraction engine. ZIP extraction validates entry names, duplicate and overlapping entries, symlinks, supported compression methods, and declared expansion limits before writing into a temporary staging directory beside the destination. The initial ZIP reader rejects ZIP64 archives. It does not parse APKs, access Android storage, or perform platform installation. The Rust workspace uses Edition 2024 and declares Rust 1.89 as its minimum supported version.

### Desktop — Tauri 2

The Tauri 2 desktop app in `apps/desktop` is connected to the shared Rust Core for portable backup creation, manifest and SHA-256 verification, restore preview, and restore into a new directory. Native file/folder dialogs are provided by the Tauri dialog plugin. Filesystem-heavy work runs on Tauri's blocking worker pool. Java/Bedrock providers, authentication, game launch, and content operations are still unimplemented. The shell uses the system WebView rather than bundling a separate browser runtime.

Desktop-specific launch and OS integration belongs in platform adapters. Windows packaging targets the NSIS setup executable; Linux packaging targets DEB and AppImage. The Linux AppImage is built on Ubuntu 22.04 as a compatibility baseline. Code signing and updater metadata are not configured yet.

### Android — Kotlin and Jetpack Compose

Android uses a native app because package installation, document access, storage permissions, lifecycle and background work are Android-specific.

Use the Storage Access Framework for user-selected files and folders where possible. The `apps/android/app` Compose app opens folder/document pickers, persists user-granted permissions, and displays library/storage status. `NexoraOperations` stages SAF content into private cache, then calls Rust Core through JNI for create, verify, restore-plan, and restore operations. Completed backups are exported through `ACTION_CREATE_DOCUMENT`. Restore creates a new child folder in the chosen SAF tree, preflights the private workspace, and uses best-effort cleanup if a provider write fails. This provider operation is not atomic. The Rust JNI library is packaged for `arm64-v8a` and `x86_64`. Use Android's package installer for package installation; the operating system remains responsible for signature enforcement and user confirmation. The SAF integration contract is documented in [android-saf.md](android-saf.md).

### Persistence — SQLite

Store metadata, not copies of game data, in the database. Large game files, worlds, packs and backups remain in filesystem locations selected or granted by the user.

The implemented slice uses rusqlite with bundled SQLite. Schema version 2 persists installation metadata, stable provider IDs, opaque location references, and long-running operation history. Version 1 records migrate as manually registered profiles with no assumed location. A location reference may be a platform path or provider URI; Core validates its size and control characters but never resolves or opens it. SQLite application_id prevents accidental reuse of another application's database; user_version tracks schema migrations; migrations run in exclusive transactions. Foreign-key enforcement is enabled and trusted_schema is disabled per connection. The database does not own game files or user content. Provider IDs are stable adapter identifiers (for example, `java.managed` or `android.package`), not authentication identities. Credentials, tokens, and secrets must not be stored in installation metadata.

The Rust core now also includes a versioned ZIP backup format with a JSON manifest, sorted relative paths, file sizes and SHA-256 digests. Backup creation rejects symlinks and special files, applies entry/file/total/archive limits, and validates the completed archive before publishing it. Verification checks the exact archive entry set and hashes. Restore preview reports existing-path collisions; the first restore implementation only promotes into a new destination directory, using a staging directory and refusing to merge or overwrite. The manifest is not signed, so its hashes detect corruption but do not authenticate the archive. The Kotlin SAF adapter stages selected content into private paths. JNI invokes the Core's path-based backup APIs using only those private paths; provider URIs stay in Kotlin. Kotlin runs each synchronous Core call on `Dispatchers.IO`, then checks the operation cancellation signal before the next step. SAF provider restore is a sequence of document creates and writes, with reverse-order best-effort cleanup—not an atomic transaction.

Operation history has typed kinds and statuses, bounded progress values, timestamps and structured failure fields. State transitions are enforced by the repository API and database constraints. Credentials and secrets must never be stored in operation messages or diagnostics. The Storage handle owns one connection and belongs on a storage worker, not the UI thread. The Android JNI crate cross-build, all six exported JNI symbols, and Android APK packaging are part of Android CI for ARM64 and x86_64. Host tests cover the FFI backup/verify/plan/restore round trip; physical-device and external provider execution remain pending.

## 4. Provider boundaries

The portable contracts live in `crates/nexora-core/src/provider.rs`:

- `ProviderDescriptor` declares one stable provider ID, one exact edition/platform target, supported provider operations, and runtime capabilities.
- `ProviderRegistry` indexes in-process descriptors by stable ID, rejects duplicate registration without replacing the original, and resolves an installation only when its provider ID, edition, and platform all match.
- `ProviderCapability` separates installation discovery, metadata inspection, content read/write, and backup/restore support.
- `RuntimeCapabilities` reports existing-runtime discovery, runtime provisioning, and a precise launch mode: unsupported, operating-system hand-off, or Nexora-managed process.
- `ProfileLifecycle` validates the transitions Discovered → Registered → Active → Registered → Archived → Registered. An active profile must be deactivated before it can be archived.

These are contracts and metadata, not completed platform implementations. The registry is not a dynamic plugin loader, does not execute providers, and currently has no built-in game provider registered. Adapters must register only capabilities that their implementation supports and has passed platform validation. Profile lifecycle is currently a pure in-memory state machine; persistence and enforcing one active profile across the whole library belong to the application/storage layer.

Planned adapter boundaries (identifiers are examples, not registered providers):

| Adapter | Target | Runtime hand-off |
| --- | --- | --- |
| `java.official.windows` | Java / Windows | Nexora-managed process |
| `bedrock.android.installed` | Bedrock / Android | Android native hand-off |
| `bedrock.windows.package` | Bedrock / Windows | Windows native hand-off |

### Java provider

Owns Java-specific concerns:

- game version metadata;
- Java runtime discovery and compatibility;
- instance isolation;
- loader metadata and installation;
- authenticated launch preparation;
- mod and resource-pack compatibility metadata.

Authentication must use supported Microsoft/Minecraft flows. Do not ask users to paste passwords into Nexora.

### Bedrock provider

Owns Bedrock-specific concerns:

- installed/source package discovery and compatibility reports;
- version and instance metadata;
- worlds and pack management;
- import/export, backup and migration;
- the platform-specific game runtime or launch hand-off.

Bedrock Windows and Android are separate adapters. Do not assume that an Android APK, a Windows package, and their content directories are interchangeable.

#### Android runtime host (planned)

The current Android implementation detects the official package and offers an external launch-intent hand-off. This remains a fallback, not the target architecture for the world-library experience.

The planned Android provider will host a versioned Bedrock runtime inside a Nexora-owned GameActivity-compatible Activity. It will snapshot the installed, licensed source APK/split set into Nexora-private storage, prepare native libraries and game assets, expose the required version-specific Java/JNI facade, and route the game-data path to a Nexora-owned instance root. Each instance will have isolated worlds, packs, settings and cache by default. The game will no longer need to run as the separately installed Minecraft Activity.

This is a substantial runtime integration, not a getLaunchIntentForPackage change. It is not implemented yet. See [Android Bedrock In-Process Runtime](android-bedrock-runtime.md) for the design, source-reuse boundaries, device matrix and acceptance gates. The standalone Google Play app remains installed as the legitimate game source; Android sandbox restrictions mean its old private worlds still require a user-mediated export/import.

The provider must distinguish at least these states:

- not detected;
- detected and readable;
- detected but storage access is unavailable;
- package metadata is incomplete;
- unsupported or incompatible version;
- ready for supported management actions.

## 5. Evidence-based decisions from Phase 1

### Android package import is source-neutral, not entitlement-neutral

Nexora should not hard-code Google Play as the only file picker or APK source. Users may select a local package for inspection, and Nexora may prepare a supported package set for Android's installer. However:

- Nexora will not host or redistribute Minecraft APKs.
- APK parsing, filenames, download origins, and signer metadata alone do not prove safety or ownership.
- Package signatures must be inspected and compared only against a trusted reference when that reference has been validated.
- Android's PackageInstaller retains control over installation, signature enforcement, permission, and confirmation.
- Nexora will not bypass Minecraft or platform entitlement checks. A package that installs may still fail to launch if its license or platform requirements are not satisfied.

### Android storage access is user-granted

Use the Storage Access Framework for user-selected APKs, worlds, packs, and backup destinations. Do not assume that Nexora can enumerate or modify the private data directory of Minecraft or another app. On Android 11+, SAF tree selection is restricted for Android/data and Android/obb, among other locations; do not promise direct access to those paths. Avoid MANAGE_EXTERNAL_STORAGE in the initial version. See [the SAF integration contract](android-saf.md) for staging, partial-failure, and validation requirements.

### Platform integration remains native

Kotlin owns Android PackageManager/PackageInstaller, SigningInfo, SAF, permissions, and lifecycle. Windows-specific Bedrock package discovery and activation belong in a Windows adapter. The shared Rust core should not attempt to replace those system APIs.

### Reference projects are not dependencies

LF Launcher and LeviLauncher are architectural references. Their source code, assets, and third-party dependencies are not included in Nexora. License details and evidence are recorded in [Phase 1 findings](research/phase-1-findings.md).

## 6. Android package and runtime workflows

Package inspection, Android system installation, and in-app runtime import are three different operations:

1. **Inspection:** the user selects an APK/split set; Nexora parses metadata without executing it and reports what is and is not verified.
2. **System update:** the existing implementation can hand a preflighted, same-signer Minecraft Bedrock update to Android PackageInstaller. Android retains signature enforcement and user confirmation.
3. **In-app runtime import (planned):** Nexora snapshots the official installed base/split APKs into its own private source store and launches the selected version inside a Nexora-owned runtime Activity. The imported version is not installed as another Android application package.

Do not treat a successful PackageInstaller hand-off as proof that in-app runtime hosting exists. Do not distribute Minecraft game APKs, native libraries or assets. The runtime import must keep the official source/entitlement policy intact and use the platform package metadata only as one part of a tested trust decision.

XAPK needs a separate parser and compatibility review. Legacy OBB access is deferred until storage compatibility is proven.

## 7. File safety requirements

- Normalize and validate archive entry paths before extraction.
- Reject absolute paths, parent-directory traversal, and unexpected links.
- Enforce configurable limits for archive entry count and expanded size.
- Extract into a temporary directory, then promote only after validation.
- Never overwrite an existing world, profile or pack without an explicit user action.
- Use atomic writes where supported.
- Keep backup manifests with file sizes and hashes.
- Verify a backup before reporting it as restorable.
- Treat imported metadata and filenames as untrusted input.

## 8. Offline-first boundaries

Core library browsing, local metadata, pack management and backup should work offline. Network access is needed only for optional metadata/catalog downloads, updates, or platform authentication. The app should explain which action requires connectivity and should not silently depend on a hosted Nexora service.

## 9. Open technical questions

These must be answered with official platform documentation and reproducible tests before implementation is considered complete:

1. Which supported Windows APIs and launch hand-offs are available for installed Minecraft for Windows packages?
2. Which Android Bedrock storage locations are accessible on current Android versions without relying on deprecated broad-storage access?
3. Which split-APK formats will the first release accept, and how will the signing identity be compared against a trusted reference?
4. Which Java authentication and launch libraries have compatible licenses and active maintenance?
5. What stable Rust-to-Kotlin boundary, if any, is justified by the first shared feature?
6. Which exact Android source repository corresponds to the LF Launcher APK advertised on lflauncher.org?

For repository-by-repository evidence and the detailed validation list, see [docs/research/phase-1-findings.md](research/phase-1-findings.md).
