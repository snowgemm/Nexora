# Android security review — Play Protect investigation

**Reviewed:** 2026-12-08  
**Initial artifact examined:** Nexora Nightly ARM64, build 144  
**Initial source commit:** `04d6a3fe5c951d91d7fd1b79d974ef5ffc5f9d01`  
**Latest published artifact:** Nexora Nightly ARM64, build 150  
**Latest source commit:** `a2b946a40ab73f607fb626c3ff280c9ca39181d2`  
**Latest ARM64 APK SHA-256:** `df0ebdcb363b0adfb354dcb37c9a11669890b8921d8bffcb8921637b70bf6ea7`

## Observed Play Protect classification

The supplied device screenshot shows the Vietnamese **“Harmful app blocked”** dialog. Its wording corresponds to Google's documented **Riskware** warning string. This is not the “uncommon app” notice shown only because Google has not seen a developer's app before. The screenshot does not identify the exact behavior or component that caused the classification.

## Artifact checks

The published ARM64 APK was retrieved from the matching Android Actions artifact and independently hashed:

- Package: `com.snowgemm.nexora`
- Version: `0.1.0-nightly.144`
- Minimum SDK: 23; target SDK: 36
- APK SHA-256: `12565f62d3833def07762f72662076d5e6806c81b6adedf501e753f8debc4f32`
- One DEX file; three ARM64 shared libraries.
- Native ELF load segments use 16 KiB alignment.
- Nightly and Stable ARM64 artifacts from the same CI run use the same signing-certificate fingerprint.
- APK contains a standard APK Signature Scheme v2 signing block.

## Manifest and code observations

The decoded release manifest from the investigated build declares:

- `INTERNET`
- `REQUEST_INSTALL_PACKAGES`
- a package visibility query for `com.mojang.minecraftpe`

It does not declare broad storage access, contacts, SMS, call-log, location, Accessibility Service, notification-listener or Device Admin permissions. AndroidX contributes a protected exported ProfileInstaller receiver; the app's install-status receiver is not exported. The FileProvider previously used only for Nexora self-update hand-off was removed in the remediation commit.

Static inspection found:

- The Rust FFI library provides local archive validation, backup, verification and restore operations. Its embedded strings identify the Nexora archive/core modules; no application-level HTTP endpoint or telemetry SDK was found in that native library.
- The native runtime library in this artifact is a GameActivity feasibility host. Its source renders a local diagnostic surface and writes a session JSON file inside Nexora's app-private instance directory. It does not load Minecraft code from another APK.
- The APK-resident native-library loader probe is guarded by a Debug-only CMake condition and is not present in the inspected Release library.
- The release-check client is limited to GitHub's allowlisted HTTPS hosts, bounded metadata/redirect handling, release-manifest validation and canonical release-page validation. It no longer downloads or installs Nexora APKs. SHA-256 and file-size metadata remain available to identify the exact published asset. The separate Minecraft APK installer performs its own package and signer checks.
- The Minecraft package install planner accepts only `com.mojang.minecraftpe`, requires the same current signer as the installed package, and requests Android's user-confirmed install flow. The installer carries each staged APK's preflight SHA-256 into the install plan and hashes the exact bytes streamed into PackageInstaller before the session can be committed.
- No ads, analytics or third-party attribution SDK was identified in the app dependency declarations reviewed for this artifact.

These findings do not prove the application is free of vulnerabilities or that Google's classifier is wrong. They are a bounded static review of the inspected source and one built artifact; runtime behavior, dependency internals and Google's server-side classification remain outside this check.

## Remediation applied

The in-app Nexora updater previously downloaded its own APK and launched Android's package installer through a FileProvider. Google's `REQUEST_INSTALL_PACKAGES` policy explicitly prohibits using that permission for ordinary self-updates. The updater now:

1. checks the selected Stable/Nightly channel and release metadata;
2. validates the expected ABI asset metadata and canonical GitHub release URL;
3. opens the official GitHub release page in the user's browser;
4. leaves APK download and installation confirmation to the user and Android.

The FileProvider that existed only for Nexora self-update APK hand-off and its cache-path XML configuration are also removed. The Minecraft update flow remains separate and user-initiated. It is constrained to the official Minecraft Bedrock package and matching installed signer; Android still presents its own confirmation. The permission therefore remains in the manifest for this product capability, not for Nexora self-updates.

## Validation after remediation

Commit [`532dee6`](https://github.com/snowgemm/Nexora/commit/532dee60237b6d932ca0bbf20623daa5f29653f1) completed Android CI run #149 successfully. Commit [`a2b946a`](https://github.com/snowgemm/Nexora/commit/a2b946a40ab73f607fb626c3ff280c9ca39181d2) completed Android CI run #150 successfully: Rust JNI compilation, Android unit tests, lint, Android 35 instrumentation, 16 KB emulator instrumentation, signed Stable/Nightly APK assembly, and verification of all four ABI/channel APKs passed. Publisher run [#122](https://github.com/snowgemm/Nexora/actions/runs/47896523421) also succeeded and updated the rolling Nightly Release with build 150. The published ARM64 APK is 4,278,109 bytes and its SHA-256 matches both the CI manifest and GitHub Release asset digest.

## Remaining verification

- Inspect the newly built APK to verify that the updater no longer references Nexora self-installation or FileProvider-based APK hand-off.
- Retest the published Nightly build 150 APK with Google Play Protect on a physical device; the server-side Riskware classification cannot be inferred from static checks or CI success.
- Run the new installer content-transfer tests and the full Android CI after the staging-digest hardening change.
- If the same Riskware warning remains after policy and behavior review, submit the exact release APK and evidence through Google's Play Protect appeal process. Only Google can confirm or change its classification.

## Official references

- [Google Play Protect warning guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)
- [Google Play Protect warning strings](https://developers.google.com/android/play-protect/warning-strings)
- [Google Play policy for REQUEST_INSTALL_PACKAGES](https://support.google.com/googleplay/android-developer/answer/12085295)
- [Android dynamic code loading security guidance](https://developer.android.com/privacy-and-security/risks/dynamic-code-loading)
