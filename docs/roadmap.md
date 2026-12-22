# Nexora Roadmap

**Public status dashboard:** [Nexora Roadmap & Project Status](../website/roadmap.html). This page is the reader-friendly overview; this document remains the detailed engineering checklist.

This roadmap is staged to reduce platform risk. Items are goals until implemented and tested.

## Phase 0 — Repository foundation

- [x] Establish project identity and MIT license for Nexora-authored code.
- [x] Add a Gradle Wrapper with a pinned distribution URL and verified SHA-256 checksum.
- [x] Document platform scope and edition boundaries.
- [x] Add cross-platform ignore rules.
- [x] Record architecture decisions and open research questions.
- [x] Add a source/platform research record.

**Exit criteria:** repository policy and architecture are clear; no unsupported feature is presented as implemented.

## Phase 1 — Technical validation

### Completed source and documentation review

- [x] Inspect public LF Launcher source, its license, current public repository structure, and documented platform scope.
- [x] Inspect LeviLauncher Android and Windows repositories separately, including their licenses and platform requirements.
- [x] Review official Android PackageInstaller, PackageManager signing metadata, SAF, and scoped-storage documentation.
- [x] Record source-reuse and licensing constraints.
- [x] Define a source-neutral, inspection-first Android package workflow that does not bypass game licensing.

### Device/build proof still required

- [x] Resolve which published Android source, if any, corresponds to the LF Launcher APK advertised on lflauncher.org. Resolved as a negative result with evidence: no published Android source exists (see [phase-1-findings.md §6](research/phase-1-findings.md)).
- [x] Build a small Rust workspace and verify target builds for Windows and Android host integration. Windows packages and Android host integration (cross-compiled JNI in the APK) are verified by CI.
- [x] Prove Android APK metadata inspection using harmless test APKs. Validated on CI emulators (Android 35 4 KB/16 KB and Android 10 API 29): installed base-APK metadata, SHA-256 and certificate cross-checks against PackageManager, corrupt-file rejection, and synthetic base/feature/configuration fixtures.
- [x] Prove split-package inspection and PackageInstaller hand-off with a harmless test app. Installed split set cross-checked against PackageManager and the install preflight validator; a signed self-APK is streamed into a real PackageInstaller session that reaches user-action confirmation and is then abandoned.
- [ ] Test SAF permissions and storage behavior on Android 11+ devices.
- [ ] Verify Bedrock content directory access and world/pack import/export without broad storage access.
- [ ] Verify licensed Bedrock detection and in-process launch inside Nexora's own Activity on a real Android device; never use the standalone Minecraft launch Activity as fallback.
- [ ] Verify Microsoft Store/GDK/UWP Bedrock detection and activation on Windows.

**Exit criteria:** each platform has a tested feasibility report; no provider is designed around assumptions.

## Phase 2 — Core foundation

### Implemented initial slice

- [x] Create the Rust workspace and `nexora-core` library crate.
- [x] Add typed game edition, platform, installation readiness, installation IDs, stable provider IDs and opaque location references.
- [x] Add lexical archive-path validation that rejects absolute paths and traversal components.
- [x] Add streaming SHA-256 calculation and strict hexadecimal digest parsing.
- [x] Add unit tests for the implemented utilities.
- [x] Add Ubuntu and Windows CI for formatting, Clippy and tests.

### Remaining

- [x] Add provider descriptors, an in-process registry with duplicate/target checks, runtime capability declarations, and a validated profile lifecycle state machine; platform adapters and profile persistence remain open.
- [x] Add SQLite schema v2 and a lossless v1 migration for provider IDs and opaque installation location references.
- [x] Implement ZIP inspection and staged extraction with path, duplicate, overlap, symlink, compression and resource-limit validation.
- [x] Add bounded operation progress, cancellation state, structured errors and guarded state transitions.
- [x] Add versioned ZIP backup manifests, SHA-256 verification, restore preview and safe new-directory restore.
- [x] Add file-backed SQLite persistence, operation lifecycle, backup, verification and restore tests; broader platform integration tests remain open.

**Exit criteria:** core operations are testable without launching Minecraft, and destructive file operations are recoverable.

## Phase 3 — Android Bedrock management

### Architecture baseline

- [x] Define the SAF permission, URI, staging, provider-failure, and Android-version boundary in [docs/android-saf.md](android-saf.md).
- [x] Add the initial `apps/android/saf` Kotlin library with tree/file picker contracts, persisted URI grants, bounded tree/document staging, portable path validation, backup export, unit tests, and Android Gradle CI.
- [x] Add a local DocumentsProvider test harness and an instrumented check that picker-created empty export documents can be deleted.
- [x] Expand provider tests for read/write, revoked/moved grants, partial writes, cancellation, process death, and Android 10/11+ behavior. All covered by instrumented tests running on Android 10 (API 29), Android 35 4 KB and Android 36 16 KB emulator legs in Android CI.
- [x] Add a narrow JNI bridge for Core version, archive-path validation, backup creation, verification, restore preview and restore; Android CI checks all exported symbols for both ABIs.
- [x] Connect private SAF staging paths to Rust backup/verify/restore APIs on a blocking worker and expose progress/error/cancellation status in Compose.
- [x] Execute the JNI methods on an Android emulator/device; compile, host tests and APK packaging are not runtime proof. `NexoraNativeInstrumentedTest` exercises core version, path validation and full backup/verify/plan/restore through JNI; Android App and JNI CI passed on the emulator (run 50437984209).

### Implementation

- [x] Build the first Compose application shell with a library landing screen, storage status, and Core bridge status.
- [x] Implement the first user-granted file/folder access layer and connect it to the Compose screen; real provider and device validation remains open.
- [x] Detect the official Android Bedrock package ID through narrow package visibility and report version metadata; device/profile validation remains open.
- [x] Add a user-triggered Android launch-intent hand-off for the detected package; real-device launch validation remains open.
- [x] Add single-APK metadata inspection for package identity, version/SDK, native ABI entries, APK SHA-256 and signing-certificate fingerprints; use Android API 36+ verified-signing API where available.
- [x] Validate the inspector against harmless APK fixtures on Android devices and emulators; older Android versions intentionally report certificate metadata without a cryptographic-verification claim. Emulator validation covers Android 10+ where the verified-signing API exists; the no-claim path remains documented for older versions.
- [x] Add multi-select APK preflight with binary-manifest split role parsing and package/version/current-signer/duplicate-content checks; it does not claim full installability.
- [x] Validate base/feature/configuration fixtures and split dependency rules on Android devices/emulators; compare results with PackageInstaller using harmless test apps. Synthetic split fixtures parse on-device and the installed split set agrees with PackageManager's `splitSourceDirs`/`splitNames` view.
- [x] Delegate validated APK and split-set installation to Android PackageInstaller with app-specific install-source permission handling and system confirmation.
- [x] Validate the PackageInstaller hand-off against harmless test apps on supported Android devices/emulators. The instrumented test commits a real session with this app's own signed APK, observes `STATUS_PENDING_USER_ACTION`, and abandons the session without installing.
- [x] Add metadata-only discovery for user-selected Bedrock world folders; it identifies level.dat + db/ and reads optional levelname.txt with a 4 KiB bound.
- [x] Import/export Bedrock worlds as validated .mcworld archives through SAF; supported pack formats remain open.
- [x] Add case-insensitive Bedrock world search and A–Z / Z–A sorting with unit tests.
- [x] Design RenderDragon Shader Compatibility Manager: version/renderer detection, verified loader capability matrix, shader-pack metadata and global activation workflow, performance warnings, and rollback. Importing a pack alone must not be reported as shader-runtime support. Recorded in [renderdragon-shader-manager.md](renderdragon-shader-manager.md).
- [x] Design native Bedrock mod support (LeviLamina-style `.so` modules): ABI/game-version/dependency validation, explicit trust and consent, per-instance isolation, safe disable/rollback, and crash diagnostics. Keep behavior/resource packs as a separate content type. Recorded in [bedrock-native-mods.md](bedrock-native-mods.md).
- [x] Implement provider-backed restore into a new SAF child folder with preflight validation and best-effort rollback for partial failures; external provider validation remains open.

**Exit criteria:** tested on supported Android versions and devices; package installation remains OS-controlled.

## Phase 4 — Desktop foundation and Bedrock integration

- [x] Add the Tauri 2 desktop shell and connect backup/restore commands to the shared Rust Core.
- [x] Connect the SQLite Installation Registry to desktop profile listing and editing.
- [x] Implement Windows installation discovery. Path-based Microsoft Store discovery (retail + Preview package families, content-root flags) in `nexora_core::windows_install`, exposed as a desktop command with an Editions-view scan; unit-tested (6/6). Physical Windows validation stays with the launch hand-off item below.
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

- [x] Accessibility and keyboard/controller navigation review. Findings and applied fixes in [accessibility-review.md](accessibility-review.md).
- [x] Performance and storage-use profiling. Rust backup/verify/restore/SHA-256 and SAF import/export harnesses publish throughput and archive-ratio measurements as CI annotations; baseline recorded in [performance.md](performance.md).
- [x] Security review of archive, package and authentication flows. Recorded in [security-review.md](security-review.md) with findings F-1 to F-6.
- [x] License and attribution audit for dependencies and bundled assets. Recorded in [license-audit.md](license-audit.md).
- [x] Automated CI for Rust formatting/Clippy/tests and Android APK builds; desktop packaging is manual-only while Android is the active target.
- [x] Reproducible release builds and checksums. The Reproducible Build Checks workflow proves bit-for-bit identical release artifacts across two clean builds with path remapping, deterministic `git archive` output and deterministic `SHA256SUMS` generation; both Cargo.lock files are committed (see [release-process.md](release-process.md) §5).
- [x] User-facing troubleshooting and recovery documentation. Recorded in [troubleshooting.md](troubleshooting.md).

**Exit criteria:** release artifacts are tested, documented and traceable to source commits.


## Phase 7 — Android launcher productization and public website

- [x] Research MB Loader, Cinnabar, LeviLauncher Android, Zalith Launcher 2, Starling and RustLauncherMC; record feature and license boundaries.
- [x] Add a responsive, dependency-free Android download website with Stable/Nightly asset discovery.
- [x] Add a GitHub Pages deployment workflow with pinned actions and least-privilege permissions.
- [x] Enable GitHub Pages and verify the public download site deployment.
- [x] Audit LeviLauncher-Android Apache-2.0 source modules; reviewed archive extraction, filesystem assumptions and package manager coupling. No unsafe module was copied.
- [x] Add accessible world-library search/sort.
- [x] Add a dismissible first-run setup guide for Bedrock detection, worlds-folder SAF access and first backup setup; allow reopening it from Settings.
- [ ] Validate first-run SAF picker flows and persisted-grant recovery on Android devices.
- [x] Research LeviLauncher Android's in-process APK runtime, MB Loader's profiles/world manager, Magic Loader's shader layer, Cinnabar's independent Bedrock client, and Starling's Java Edition Rust client; record the runtime decision in [android-bedrock-runtime.md](android-bedrock-runtime.md).
- [x] Add a debug-only Nexora-owned GameActivity host prototype, native surface renderer, input buffer processing, lifecycle handling, and native session marker written into per-instance storage.
- [x] Inspect installed Bedrock base/split APK paths, signer metadata, file sizes and Android's recorded installer in place; treat installer metadata as provenance only and never as purchase/license verification.
- [x] Add read-only Android API/ARM64/version/native-ELF preflight; query kernel page size, inventory all ARM64 `.so` entries from base/split APKs without extraction, inspect ELF metadata from `nativeLibraryDir` and bounded STORED APK entries in place, check `DT_NEEDED`/SONAME, traverse the bounded static transitive dependency graph, and audit 16 KiB `PT_LOAD` alignment/GNU RELRO. Compressed APK entries remain inventory-only for ELF parsing; dependencies outside the package are not assumed missing or loadable. Report compatibility-test candidates only, never Play readiness.
- [x] Add CI verification of 16 KiB ZIP alignment for signed Nightly/Stable APKs and Runtime Lab debug APKs; run `zipalign -c -P 16 -v 4` against every ABI output.
- [x] Boot an Android 16 KB x86_64 emulator in CI, assert `getconf PAGE_SIZE == 16384`, and run the GameActivity host instrumentation suite on it. This complements, but does not replace, physical ARM64 testing.
- [x] Inspect installed Minecraft ARM64 native-library ZIP Local File Headers and classify stored `.so` data offsets as 16 KiB aligned, unaligned or unknown without extracting APK entries. ZIP64/multi-disk archives remain explicitly unsupported/unknown.
- [x] Parse ELF64 metadata (`DT_NEEDED`, SONAME, `PT_LOAD`, GNU_RELRO) directly from bounded STORED APK library regions without extracting files; keep compressed entries inventory-only and reject ELF offsets outside their ZIP entry bounds.
- [x] Define and verify the official-source/entitlement policy; package metadata and signer hashes alone are not purchase verification. Recorded in [entitlement-policy.md](entitlement-policy.md); device-side verification stays under the runtime gates.
- [x] Add an Activity-scoped AppCompat theme for the host without changing the main app theme.
- [x] Pass the GameActivity host instrumentation test on the Android 35 x86_64 CI emulator; native surface, touch/key input, pause/resume and shutdown are verified.
- [x] Add an instrumented GameActivity host test for native surface/session output, per-instance routing, touch/key input, pause/resume and shutdown.
- [ ] Run and validate the host on a physical ARM64 device; CI emulator runs cover x86_64 only.
- [x] Resolve the official installed Minecraft package as an in-place source; inspection creates no APK copy or extra download.
- [ ] Prototype and compare a version-specific hosted-Minecraft Activity/class-loader bridge against a Nexora-owned GameActivity facade on one officially installed ARM64 build; verify package identity, original entitlement behavior, native entrypoint compatibility and zero full-APK duplication.
- [ ] Implement a versioned Bedrock Java/JNI facade and native dependency loader for one supported ARM64 game version; preserve official-source and entitlement checks.
- [ ] Route the hosted runtime's game-data APIs to per-instance Nexora storage and connect the World/Pack/Backup managers directly to those roots.
- [ ] Validate a licensed Minecraft build on a physical ARM64 Android device, including start, render, input, pause/resume, clean shutdown, world create/reopen/export and instance isolation.
- [x] Explain the Android 11+ SAF restriction for `Android/data` and `Android/obb` directly in the Bedrock worlds UI.
- [x] Document storage-provider boundaries for SAF, optional shared-storage access, and Shizuku.
- [x] Evaluate optional Shizuku only for legitimate device-level operations that do not access another application's protected app-specific data; not part of the Storage provider design. Conclusion and gates in [android-shizuku-evaluation.md](android-shizuku-evaluation.md).
- [x] Add a clear storage-access explanation and settings status. Keep SAF as the default; evaluate optional `MANAGE_EXTERNAL_STORAGE` only if broad file-management is essential, policy-eligible and technically justified. Never make it mandatory or imply it unlocks `Android/data` or another app's private data.
- [ ] Expand DocumentsProvider coverage and run the SAF workflows on physical devices/providers.
- [x] Add optional offline diagnostics and crash-report export.
- [x] Establish vector icons, design tokens, motion guidelines and optional sound policy.

**Exit criteria:** website deployment is live; Android workflows are validated on real devices; copied code has traceable provenance and required notices.
