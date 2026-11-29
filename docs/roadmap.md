# Nexora Roadmap

This roadmap is staged to reduce platform risk. Items are goals until implemented and tested.

## Phase 0 — Repository foundation

- [x] Establish project identity and MIT license for Nexora-authored code.
- [x] Document platform scope and edition boundaries.
- [x] Add cross-platform ignore rules.
- [x] Record architecture decisions and open research questions.
- [ ] Add automated documentation and formatting checks.

**Exit criteria:** repository policy and architecture are clear; no unsupported feature is presented as implemented.

## Phase 1 — Technical validation

- [ ] Inspect LF Launcher and LeviLauncher source repositories, exact licenses, active maintenance and platform constraints.
- [ ] Review official Tauri 2, Rust, Android package-installation, Storage Access Framework and SQLite documentation.
- [ ] Build a small Rust workspace and test targets for Windows and Android host integration.
- [ ] Prove Android APK metadata inspection without installing or modifying a package.
- [ ] Prove Android split-package validation and installer hand-off with a harmless test package.
- [ ] Verify Bedrock Windows detection and supported launch hand-off on a licensed test installation.
- [ ] Record findings, limitations and dependency decisions in docs.

**Exit criteria:** each platform has a tested feasibility report; no provider is designed around assumptions.

## Phase 2 — Core foundation

- [ ] Define typed models for installations, profiles, providers and operations.
- [ ] Add SQLite schema and versioned migrations.
- [ ] Add safe archive inspection and extraction.
- [ ] Add operation progress, cancellation and structured errors.
- [ ] Add backup manifests, verification and restore planning.
- [ ] Add unit and integration tests.

**Exit criteria:** core operations are testable without launching Minecraft.

## Phase 3 — Android Bedrock management

- [ ] Build the Compose application shell and library screen.
- [ ] Implement user-granted file/folder access.
- [ ] Detect installed Bedrock package metadata where Android permits.
- [ ] Inspect user-selected APK and split-APK files.
- [ ] Delegate installation to Android's package installer with system confirmation.
- [ ] Import/export worlds and supported pack formats.
- [ ] Add backup and restore with conflict handling.

**Exit criteria:** tested on supported Android versions and devices; package installation remains OS-controlled.

## Phase 4 — Desktop foundation and Bedrock integration

- [ ] Build the Tauri 2 desktop shell.
- [ ] Integrate the shared Rust application API.
- [ ] Implement Windows installation discovery.
- [ ] Verify the supported launch hand-off for Minecraft for Windows.
- [ ] Add library, worlds and pack management where filesystem permissions allow.

**Exit criteria:** Windows behavior is demonstrated on a licensed installation; unsupported OSes are clearly marked.

## Phase 5 — Java Edition

- [ ] Implement official version metadata and instance model.
- [ ] Implement supported authentication flow.
- [ ] Add runtime discovery and launch preparation.
- [ ] Add loader integrations incrementally.
- [ ] Add per-instance mods and resource-pack management.
- [ ] Add platform-specific integration tests.

**Exit criteria:** a clean install and launch workflow is reproducible without bundling game files.

## Phase 6 — Quality and release readiness

- [ ] Accessibility and keyboard/controller navigation review.
- [ ] Performance and storage-use profiling.
- [ ] Security review of archive, package and authentication flows.
- [ ] License and attribution audit for dependencies and bundled assets.
- [ ] Automated CI for formatting, linting and tests.
- [ ] Reproducible release builds and checksums.
- [ ] User-facing troubleshooting and recovery documentation.

**Exit criteria:** release artifacts are tested, documented and traceable to source commits.
