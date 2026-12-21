# Phase 1 — Technical validation findings

**Reviewed:** 2026-11-29  
**Status:** Source/documentation review completed; device-level feasibility tests remain open.

## Executive summary

The research supports keeping Nexora as a native Android application plus a Tauri desktop application, with a small Rust core for portable logic. Java and Bedrock must remain separate providers.

The main Bedrock finding is important: LeviLauncher Android's APK import feature does **not** remove its Google Play requirement. Nexora can be designed to inspect and handle user-selected APK packages without hard-coding Google Play as the only file source, but that does not grant a game license or guarantee that the game will accept the installation. Nexora must not bypass game entitlement checks, Android package-signature enforcement, or user confirmation.

No code has been copied from either reference project.

## 1. Reference project review

### LF Launcher

**Public source inspected:** [Danchoimod/LF-Launcher-PC](https://github.com/Danchoimod/LF-Launcher-PC)

- Repository metadata identifies this repository as TypeScript and licenses it under GPL-3.0.
- Its source structure uses Tauri 2, React, TypeScript, and a Rust backend. The Cargo manifest targets Rust 2021 and includes Tauri 2, Tokio, Serde, HTTP, archive, and Windows API dependencies.
- The README describes a Windows-first desktop launcher, Java versions/loaders, profile management, authentication, and Bedrock support. The Rust manifest's Windows-specific dependencies reinforce that this source tree is desktop/Windows-oriented.
- The visible repository history contained two commits, dated 2026-05-11 and 2026-05-12. This is not enough evidence to describe the public source as a mature, actively maintained cross-platform implementation.
- The LF Launcher website [lflauncher.org](https://lflauncher.org/en/download) advertises Windows x86-64 and Android ARM64/ARMv7 downloads. However, I could not verify that the Android APK advertised there is built from a corresponding published Android source tree. The public repository inspected above is named LF-Launcher-PC; its relationship to the separate lflauncher.org downloads must be confirmed before relying on its Android implementation. → **Resolved 2026-12-21: no published Android source corresponds to the advertised APK — see section 6.**

**What Nexora should learn:** Tauri/Rust command boundaries, profile-oriented UI, version metadata, asynchronous download jobs, and a modular desktop backend.

**What Nexora should not assume:** the inspected LF source proves that one Rust/Tauri codebase already supports Bedrock Android. It does not. Its GPL-3.0 license also means code reuse would impose copyleft obligations on a combined derivative work; Nexora will retain its own MIT license by implementing original code and borrowing only general architectural ideas.

### LeviLauncher Android

**Official source:** [LiteLDev/LeviLauncher-Android](https://github.com/LiteLDev/LeviLauncher-Android)  
**Official requirements:** [LeviLauncher Android requirements](https://levimc.org/LeviLauncher/guide/requirements-installation?platform=android)

Verified repository facts:

- The Android repository is Apache-2.0 licensed.
- GitHub identifies Java as its primary language. The Gradle build also applies the Kotlin Android plugin, targets Java 21, and includes native C++ through CMake.
- The inspected build configuration sets minimum SDK 28, target SDK 35, and an ARM64-only native ABI filter.
- The project README requires Minecraft Bedrock 1.21.80 or later, purchased and installed from Google Play on the device.
- Its documented features include importing official Minecraft APKs as isolated in-launcher versions, multi-version isolation, native .so mods, Xbox account switching, and world/resource-pack management.
- The repository build configuration keeps the Play Store check enabled for published builds. A local debug-only setting exists for development/testing; it is not evidence that public releases support unlicensed or Play-Store-free execution.

**What Nexora should learn:** installation/version isolation as a first-class concept, separation of Android UI from native launch integration, explicit package checks, world/pack workflows, and recovery-oriented management.

**What Nexora should not assume:** importing an APK means the launcher can replace the official base game or bypass the game's ownership checks. LeviLauncher explicitly does not do that.

### LeviLauncher Windows

**Official source:** [LiteLDev/LeviLauncher](https://github.com/LiteLDev/LeviLauncher)

This is a separate desktop project from LeviLauncher Android. Its source is Go-based and its README describes Windows GDK/UWP management, with prerequisites such as Microsoft Gaming Services, GameInput, and WebView2. The Windows project is GPL-3.0-only, while the Android repository is Apache-2.0. Do not treat the two projects as a single codebase or assume their licenses are interchangeable.

## 2. Android platform capabilities and constraints

### User-selected files

Android's [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) provides system pickers for opening a document (ACTION_OPEN_DOCUMENT) and granting access to a directory (ACTION_OPEN_DOCUMENT_TREE). The app receives access to the selected URI; it should keep a persistable grant only when it genuinely needs later access.

Android's [storage overview](https://developer.android.com/training/data-storage/index.html) describes scoped storage and app-specific storage. Nexora must not assume it can freely read another app's private data directory or every path under shared storage.

**Decision:** use SAF for user-selected APKs, worlds, packs, and backup locations. Do not request MANAGE_EXTERNAL_STORAGE for the initial product.

### APK and split-package installation

Android's [PackageInstaller API](https://developer.android.com/reference/android/content/pm/PackageInstaller) supports a single APK or multiple split APKs via an installation session. Committing a session can require user interaction.

Android's [PackageManager.canRequestPackageInstalls](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls()) checks whether the user has allowed this app to request installs from this source. When not allowed, Nexora must explain the system setting and let Android handle the installation flow.

Android's [SigningInfo API](https://developer.android.com/reference/android/content/pm/SigningInfo) exposes package signing certificates and signing-certificate history. A signer fingerprint is useful for comparison with a trusted reference; the presence of a signature alone does not establish that an APK is safe, official, licensed, or compatible.

**Decision:** support inspection of user-selected standalone APK files first. Add split APK sets only after the accepted container formats and signing/version consistency rules are tested. Treat XAPK as a separate container format that needs an explicit parser; do not assume Android can install it directly. Defer legacy OBB handling until storage compatibility is proven on supported Android versions.

### Android package workflow for Nexora

1. The user explicitly selects a local package through the system picker.
2. Nexora reads the package as untrusted input and extracts metadata: package ID, version, min/target SDK, ABI/native libraries, and signing information.
3. Nexora reports what it could and could not verify. It must not mark a file as trusted merely because its name contains "official" or because it parses successfully.
4. If the package is a supported, consistent install set, Nexora passes it to Android's package installer. Android retains control of signature enforcement, install permission, downgrade/conflict checks, and user confirmation.
5. Nexora re-detects the installed package and separately reports whether supported content-management or launch integration is available.
6. If Minecraft or the platform refuses launch because ownership or compatibility requirements are not met, Nexora reports that outcome. It must not patch the game, falsify an entitlement result, or bypass a store/license check.

This creates a **source-neutral import workflow**, not a promise that every APK from a website, video, file-sharing service, or modified package will run. Nexora will not host or redistribute Minecraft APKs.

## 3. Architecture decisions

| Area | Decision | Reason |
|---|---|---|
| Desktop UI | Tauri 2; Windows first | Keeps desktop UI separate from the Rust application layer. |
| Android UI | Kotlin + Jetpack Compose | Android package, storage, lifecycle, and system-installer APIs belong in a native Android app. |
| Shared logic | Small Rust core | Share deterministic models, validation, hashing, safe archive operations, and backup manifests. |
| Android system integration | Kotlin adapter | Use Android PackageManager, PackageInstaller, SAF, and lifecycle APIs directly. |
| Java | Separate provider | Java runtime, loaders, authentication, and instances differ from Bedrock. |
| Bedrock | Separate platform adapters | Android package installs and Windows GDK/UWP activation are different systems. |
| Persistence | SQLite for metadata; user-selected files for game data | Avoid copying large game assets into the database or depending on a cloud backend. |
| APK import | User-selected, inspection-first | Keep package handling transparent and OS-controlled. |
| Licensing | User supplies a legitimate game installation | Nexora does not bundle or bypass Minecraft licensing or distribution controls. |

### Rust boundary

Do not route Android framework operations through Rust. Kotlin should own package discovery, signer inspection via Android APIs, install-session creation, SAF access, and app lifecycle. Rust should own only portable functionality that is demonstrably shared, such as archive path validation, checksum calculation, backup manifests, and edition-independent domain models.

Do not add JNI/UniFFI pre-emptively. First define the Kotlin/Rust boundary and prove a small round-trip on a real Android build. If the FFI cost is larger than the amount of shared logic, keep that logic in Kotlin instead of forcing Rust everywhere.

### First implementation slice

The first working slice should be a local library/diagnostics feature, not a game installer:

- create the Rust workspace and typed core models;
- create a native Android shell;
- select a test APK using SAF;
- parse metadata and report ABI/version/signing information;
- add tests with harmless fixture packages;
- do not install or launch Minecraft during this first validation slice.

This proves the most important cross-language boundary without requiring private game data, game files, or a license-dependent launch.

## 4. License and reuse policy

- Nexora's MIT license applies only to code Nexora owns and can license.
- Do not copy LF Launcher code into Nexora unless the project intentionally accepts GPL-3.0 obligations and updates its licensing strategy.
- LeviLauncher Android's Apache-2.0 code may be reusable subject to the license's conditions, attribution, notices, and any third-party component licenses. No source code is being copied in this phase.
- Keep a dependency and attribution inventory before adding any reference project's code or assets.
- Minecraft, Mojang, Microsoft, and community content retain their own copyrights and terms.

## 5. Remaining validation work

The source/documentation review is not a substitute for device testing. The following remain open:

1. Verify package metadata and signature inspection using locally built, harmless test APKs on Android 9+ and newer versions.
2. Verify single-APK and split-session installation with a test app, including user cancellation and install conflicts.
3. Test SAF access and persisted URI grants on Android 11+; record what happens with Android/data and Android/obb paths on real devices.
4. Verify Bedrock content directory access and world/pack import/export without requesting broad storage access.
5. Verify licensed Minecraft Bedrock detection/launch hand-off on a real Android device.
6. Verify Microsoft Store/GDK/UWP Bedrock detection and activation on Windows.
7. ~~Identify the exact public Android source, if any, corresponding to the LF Launcher APK advertised on lflauncher.org.~~ Resolved 2026-12-21: none exists publicly — see section 6.

Until these tests pass, platform support must remain labeled as planned or unverified.

## 6. Resolution: LF Launcher Android source (2026-12-21)

**Result: negative — no published Android source can be tied to the lflauncher.org APK as of this date.** Evidence:

- The website source itself (`Danchoimod/lflauncher_website`, Next.js, last push 2026-05-03) renders the Android download button (`v1.0.0-stable`, ARM64/v7a) with **no `href` or click handler** — the live download page links to no repository, release, or file.
- The project's mirrored site repository (`Danchoimod/LastFomLauncher`, README for `lflauncher.vercel.app`) advertised the Android APK as built from `github.com/Danchoimod/LF-Launcher` — GPL-3.0, Kotlin + Jetpack Compose, MVVM, derived from the "Origin Client" project — with releases named `LF-Launcher-v<version>.apk`.
- Both `Danchoimod/LF-Launcher` and `Danchoimod/LastFomLauncher` now return HTTP 404 through the GitHub API, and `git ls-remote` reports "Repository not found". The old `Danchoimod/lflauncher-pc` name is likewise gone; it was renamed to the surviving [`Danchoimod/LF-Launcher-PC`](https://github.com/Danchoimod/LF-Launcher-PC) (Windows, GPL-3.0, already inspected in section 1).
- The `Danchoimod` account still exists (34 public repositories). GitHub repository searches by name and by the site's own description found **no surviving fork** of the deleted Android tree. The account's `LeviLaunchroid` repository is only a fork of LiteLDev/LeviLauncher-Android — a different project under Apache-2.0.

**Consequences:**

- Treat the lflauncher.org Android APK as an **unverifiable binary distribution with no corresponding published source**. Its provenance, behavior, and licensing cannot be confirmed from GitHub today.
- Do not infer anything about the Android APK from `LF-Launcher-PC`; the surviving PC tree is Windows-only (section 1) and the Android repository that shared its branding is gone.
- The historical GPL-3.0/Origin-Client derivation claim applies only to the deleted tree; it is not a license obligation on Nexora, but it is also not usable as reuse material because the source no longer exists.
- Re-run this check (GitHub repository search + website source inspection) if the project republishes an Android repository.
