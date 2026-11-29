# Nexora Architecture

**Status:** proposed architecture, not implemented.  
**Last reviewed:** 2026-11-29.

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
                 │  Tauri desktop / Android  │
                 │       Compose             │
                 └─────────────┬─────────────┘
                               │ typed commands
                 ┌─────────────▼─────────────┐
                 │       Application API     │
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

Keep Android framework integration in Kotlin. Avoid introducing JNI or UniFFI until a real shared API needs to cross the language boundary. At that point, compare maintenance cost, build complexity and API ergonomics before choosing a bridge.

### Desktop — Tauri 2

Tauri 2 is the planned desktop shell. The desktop app should call a narrow Rust application API and should not duplicate domain logic in JavaScript/TypeScript. Desktop-specific launch and OS integration belongs in adapters.

Initial desktop target: Windows. Linux and macOS should be added only after their Minecraft edition and packaging constraints are verified.

### Android — Kotlin and Jetpack Compose

Android uses a native app because package installation, document access, storage permissions, lifecycle and background work are Android-specific.

Use the Storage Access Framework for user-selected files and folders where possible. Use Android's package installer for package installation; the operating system remains responsible for signature enforcement and user confirmation.

### Persistence — SQLite

Store metadata, not copies of game data, in the database. Large game files, worlds, packs and backups remain in filesystem locations selected or granted by the user.

Database records should include schema versions and migrations. File operations should be recoverable if the app closes midway.

## 4. Provider boundaries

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

- installed package discovery;
- package metadata and compatibility reports;
- worlds and pack metadata;
- import/export and backup;
- platform-specific hand-off to an installed game.

Bedrock Windows and Android are separate adapters. Do not assume that an Android APK, a Windows package, and their content directories are interchangeable.

The provider must distinguish at least these states:

- not detected;
- detected and readable;
- detected but storage access is unavailable;
- package metadata is incomplete;
- unsupported or incompatible version;
- ready for supported management actions.

## 5. Android external package workflow

The user chooses a local package through Android's document picker. Nexora may inspect metadata before invoking Android's installer.

Validation should report, where available:

- package name and version;
- signing certificate identity;
- supported ABI and minimum platform requirements;
- APK versus split-APK structure;
- consistency of package name, version and signing identity across splits;
- file hashes for integrity reporting.

A matching signature does not prove that a package is trustworthy, and a hash is meaningful only when compared with a trusted reference. Nexora must not describe a package as safe solely because parsing succeeded.

Installation is delegated to Android's supported package-installation APIs. Nexora must not bypass signature checks, downgrade protections, package ownership or user consent. It must not provide or host copyrighted game packages.

## 6. File safety requirements

- Normalize and validate archive entry paths before extraction.
- Reject absolute paths, parent-directory traversal and unexpected links.
- Enforce configurable limits for archive entry count and expanded size.
- Extract into a temporary directory, then promote only after validation.
- Never overwrite an existing world, profile or pack without an explicit user action.
- Use atomic writes where supported.
- Keep backup manifests with file sizes and hashes.
- Verify a backup before reporting it as restorable.
- Treat imported metadata and filenames as untrusted input.

## 7. Offline-first boundaries

Core library browsing, local metadata, pack management and backup should work offline. Network access is needed only for optional metadata/catalog downloads, updates, or platform authentication. The app should explain which action requires connectivity and should not silently depend on a hosted Nexora service.

## 8. Open technical questions

These must be answered with official platform documentation and reproducible tests before implementation is considered complete:

1. Which supported Windows APIs and launch hand-offs are available for installed Minecraft for Windows packages?
2. Which Android Bedrock storage locations are accessible on current Android versions without relying on deprecated broad-storage access?
3. Which APK and split-package formats will the first release accept?
4. Which Java authentication and launch libraries have compatible licenses and active maintenance?
5. What stable Rust-to-Kotlin boundary, if any, is justified by the first shared feature?

## 9. Reference projects

LF Launcher and LeviLauncher are research references, not dependencies or sources to copy blindly. Before reusing any code, assets or design, record the exact upstream repository, revision, license, attribution requirements and security implications. Prefer learning from public architecture and documented behavior while implementing Nexora's own code and interface.
