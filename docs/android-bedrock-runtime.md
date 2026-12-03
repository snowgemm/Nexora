# Android Bedrock In-Process Runtime

**Status:** Milestone A GameActivity host prototype implemented and passed on the Android 35 x86_64 CI emulator on 2026-12-02 (native surface, input, pause/resume and shutdown). Physical ARM64 validation remains pending. Milestone B installed-source inspection is metadata-only and does not duplicate APK files; physical ARM64 runtime-path validation, entitlement policy and version-specific compatibility remain pending. Real Minecraft runtime hosting has not started.  
**Reviewed:** 2026-12-03.  
**Decision:** Bedrock Play must run inside a Nexora-owned Activity with isolated per-instance data. The standalone official Minecraft app remains installed as the game source and for legitimate platform ownership/entitlement; Nexora must not launch its separate Activity as a fallback. Keep Play disabled until the in-process runtime passes its compatibility and real-device gates.

## 1. User outcome

Nexora should behave as the launcher and the place where Bedrock is managed:

- Minecraft opens in a game Activity hosted by Nexora rather than switching to the separately installed Minecraft Activity.
- The user can keep multiple Minecraft versions as Nexora-managed instances.
- Every isolated instance gets its own worlds, behavior packs, resource packs, settings, screenshots and runtime metadata.
- The World Library reads the selected instance's own data directory. It does not ask the user to grant the same folder again through SAF.
- Import, export and backup are actions within Nexora. Exporting to another app or storage location remains an explicit user action.

This is not achieved by putting a launcher screen in front of the normal Minecraft intent. It requires Nexora to host the game runtime and provide the Android/Java/native interfaces expected by Bedrock.

## 2. Reference comparison

| Project | What it contributes | Relevance to this design |
|---|---|---|
| LeviLauncher Android | Imports official APK versions and runs them inside the launcher; version isolation, native library preparation, world/pack management and an app-owned GameActivity host | Primary runtime architecture reference. Its current Android guidance requires an official Google Play Minecraft installation to remain on the device. |
| LeviLaunchroidUnlocked | Earlier fork of the LeviLauncher approach | Useful historical comparison only. Prefer the maintained upstream project for current behavior and compatibility. |
| MB Loader | Separate profiles/data locations, in-game world viewing and export, add-on import, game-data backup/restore and options editing | Strong product/UX reference for a Bedrock content manager. Its public store listing is not a source-code license or enough evidence to copy its runtime. |
| Magic Loader | A YSS community client described as adding Java shader support to the installed Bedrock game | Shader integration reference only. It is not the core in-process runtime architecture, and its public download site is not a verified source repository for reuse. |
| Cinnabar | Independent Rust/Go Bedrock client, with experimental Android support and a different runtime implementation | Long-term alternative-client research. It is not a host for the official Bedrock APK and must not be presented as identical to official Bedrock. |
| Starling Rust Edition | Native Android port/reimplementation of Java Edition, Rust-based profiles and user-managed game files | Useful inspiration for profile UX, storage organization and touch controls. It targets Java Edition, not Bedrock. |

### Reference sources

- [LeviLauncher Android repository](https://github.com/LiteLDev/LeviLauncher-Android) — Apache-2.0 for LeviLauncher-authored code; inspect third-party submodules and bundled artifacts separately.
- [LeviLauncher Android guide](https://docs.levimc.org/LeviLauncher/android/) — official Google Play game prerequisite, version import, launch and isolation.
- [LeviLauncher version management](https://levimc.org/LeviLauncher/guide/version-management?platform=android) and [isolation model](https://levimc.org/LeviLauncher/concepts/isolation).
- [MB Loader on Google Play](https://play.google.com/store/apps/details?id=io.github.bambosan.mbloader) — feature reference only.
- [Magic Loader project description](https://loadermagic.com/terms/) — community client description; no source reuse decision.
- [Cinnabar Android notes](https://github.com/cinnabar-mc/cinnabar/blob/dev/docs/android.md).
- [Starling Android project](https://github.com/starling-client/starling).

### 2.1 Hosted-package proof of concept: KafkaLauncher

A second reference was audited on 2026-12-02: [KafkaLauncher](https://github.com/EnderNebula/KafkaLauncher), an Apache-2.0 proof of concept. Its README and source describe a different path from LeviLauncher's Java facade:

- It declares a host-owned Activity using Minecraft's original class name and uses a custom Android `AppComponentFactory` to instantiate the real Activity class through the installed Minecraft package's class loader.
- It obtains the package context with `CONTEXT_INCLUDE_CODE | CONTEXT_IGNORE_SECURITY`, then adapts the hosted Activity's class-loader, assets, resources and base context.
- It provides a same-name native-library forwarder that finds and forwards to Minecraft's native Activity entrypoint after the actual game library is loaded.
- Its published scope is narrow: Minecraft Bedrock `1.21.51.02`, `arm64-v8a`, Android 12+ assumptions. It is a proof of concept, not a general runtime adapter.

**Decision for Nexora:** retain this as a research candidate, not a production dependency or code-copy target. The approach may reduce Java-facade reimplementation, but it executes code from another installed package inside Nexora's process and relies on sensitive class-loader/context behavior. Android explicitly warns that `CONTEXT_IGNORE_SECURITY` and `CONTEXT_INCLUDE_CODE` require extreme care; a package name by itself is not an identity check. Any future prototype must first pin and verify the expected signing identity, establish the supported installed game version and ABI, and demonstrate that the original official entitlement/licensing path still works. Installer package metadata is not proof of purchase.

The Kafka native forwarder is also not interchangeable with Nexora's current GameActivity placeholder. Its forwarding target and lifecycle contract must be verified against the exact Android Activity/native entrypoint used by the installed Minecraft build. Do not merge its ELF lookup, inline hooks, chat probes, storage symlink behavior or all-files permission assumptions into Nexora.

Primary references:
- [KafkaLauncher README](https://github.com/EnderNebula/KafkaLauncher)
- [Kafka AppComponentFactory](https://github.com/EnderNebula/KafkaLauncher/blob/main/app/src/main/java/com/aruked/kafkalauncher/KafkaAppComponentFactory.java)
- [Kafka hosted Application/context adapter](https://github.com/EnderNebula/KafkaLauncher/blob/main/app/src/main/java/com/aruked/kafkalauncher/KafkaApplication.java)
- [Kafka native entrypoint forwarder](https://github.com/EnderNebula/KafkaLauncher/blob/main/app/src/main/cpp/minecraftpe_forwarder.c)
- [Android Context API](https://developer.android.com/reference/android/content/Context)
- [Android AppComponentFactory API](https://developer.android.com/reference/android/app/AppComponentFactory)
- [Android security risks of createPackageContext](https://developer.android.com/privacy-and-security/risks/create-package-context)
- [Android PackageManager.getInstallSourceInfo](https://developer.android.com/reference/android/content/pm/PackageManager#getInstallSourceInfo(java.lang.String)) — installer provenance only, not proof of game ownership.

### 2.2 Read-only runtime baseline preflight

Nexora now performs a bounded, read-only preflight after source inspection:

- Android API 28 or later and the device-reported `arm64-v8a` ABI.
- The current kernel page size is queried with Android's `Os.sysconf(OsConstants._SC_PAGESIZE)`; the result is informational and is never inferred from the emulator or APK ABI.
- Minecraft version labels at or above the upstream baseline `1.21.80`; the parser also accepts newer two-part labels such as `26.10`.
- The installed source must expose `libminecraftpe.so` either in Android's native-library directory or under `lib/arm64-v8a/` in a base/split APK. Nexora validates the ELF64, little-endian, AArch64 header.
- Nexora inventories `.so` names from the `lib/arm64-v8a/` ZIP entries in the installed base and split APKs. A bounded ZIP metadata reader also cross-checks each native library's central-directory record against its Local File Header and computes the raw data offset without extracting the entry. Stored `.so` entries are classified as 16 KiB aligned, unaligned or unknown; compressed entries are not incorrectly treated as direct-mmap alignment failures.
- When Android exposes regular native-library files through `nativeLibraryDir`, a bounded read-only ELF64 parser audits every listed `.so` file it can access. The same parser can inspect uncompressed (`STORED`) APK library entries directly through a bounded file-region reader, without extracting them. It validates program-header bounds, inventories `DT_NEEDED`/`DT_SONAME`, checks all `PT_LOAD` alignments and applies Android's 16 KiB `GNU_RELRO` end-address rule. Compressed APK entries remain inventory-only. The preflight traverses a static, transitive `DT_NEEDED` graph across libraries whose ELF metadata is available, including exact `DT_SONAME` aliases; traversal is iterative and bounded to 1,024 libraries and 8,192 dependency edges. It separately reports package entries without ELF metadata, ambiguous aliases, cycles, external dependencies and incomplete scans.
- APK-only entries retain their ZIP entry names, source APK, uncompressed sizes, compression method and Local File Header data offsets. STORED entries with valid bounds are parsed in place for ELF metadata; no ZIP entry or APK is extracted/copied. Compressed entries are not decompressed into temporary files. ZIP64 and multi-disk archives are reported as unsupported/unknown by this bounded data-offset reader rather than guessed. Dependencies not listed in the Minecraft package may be Android or vendor libraries; Nexora does not yet resolve the runtime linker's namespaces or claim that they are missing.
- Android CI verifies every signed Nightly/Stable ABI APK and both Runtime Lab debug APKs with `zipalign -c -P 16 -v 4`. It also boots Google's Android 16 KB x86_64 emulator image, verifies `adb shell getconf PAGE_SIZE == 16384`, and reruns the GameActivity host instrumentation suite there. The x86_64 image emulates 16 KB application memory-alignment behavior; it is not a physical ARM64 16 KB kernel test and does not validate the installed Minecraft APKs or a Bedrock runtime.

The preflight never loads game code. Its inventory is bounded to 512 unique APK library names and 512 files exposed by `nativeLibraryDir`; ZIP inspection stops at 100,000 entries per APK, ELF program headers/dynamic strings have explicit count and size limits, and dependency traversal is capped at 1,024 libraries and 8,192 edges. It reports only **candidate for compatibility testing**, never runtime readiness. The static graph is partial whenever an APK entry is compressed, unreadable, invalid or outside the scan limit. A dependency not found in the Minecraft package may be an Android public or device-vendor library; that status is not a claim that the library is missing or loadable. Android's Bionic linker applies API-level and dynamic-linker namespace rules, so package-name matching cannot prove namespace visibility, symbol compatibility or successful runtime resolution. The preflight also does not prove resource/split access, package identity, purchase/entitlement, Java/JNI compatibility, or real-device launch behavior. The source preflight does not validate every ZIP data offset in the installed Minecraft APKs or every linker edge case. Nexora's own packaged APKs have a separate CI ZIP-alignment check. Android API/ABI/version thresholds are an upstream reference baseline from [LeviLauncher Android requirements](https://levimc.org/LeviLauncher/guide/requirements-installation?platform=android), not a Nexora support guarantee. The Play button remains disabled.

For Android's complete 16 KB compatibility requirements, see the [official Android page-size guidance](https://developer.android.com/guide/practices/page-sizes).

## 3. Runtime architecture

Planned logical layout:

- Nexora UI: Instances, World Library, Packs and Backups.
- Bedrock Instance Registry: source metadata, version, ABI, signer compatibility and isolated data root.
- Bedrock Runtime Host: GameActivity-compatible host Activity, version-specific Java facade/JNI contract, native dependency loader, native library cache, AssetManager for base and split APKs, input/keyboard/window/audio/lifecycle bridges, and per-instance path resolver.

A planned instance layout (IDs are generated UUIDs; paths are never derived directly from untrusted display names):

- Installed game source: resolved on demand through Android PackageManager (base APK, public split APKs and native library directory); do not persist system APK paths because they can change after game updates.
- files/bedrock/cache/<package-version>/<abi>/ — only specific runtime libraries that prove necessary, never a duplicate of the full APK set.
- files/bedrock/instances/<instance-id>/instance.json
- files/bedrock/instances/<instance-id>/game-data/minecraftWorlds/
- files/bedrock/instances/<instance-id>/game-data/resource_packs/
- files/bedrock/instances/<instance-id>/game-data/behavior_packs/
- files/bedrock/instances/<instance-id>/game-data/skin_packs/
- files/bedrock/instances/<instance-id>/game-data/screenshots/
- files/bedrock/instances/<instance-id>/cache/ and logs/

The exact on-disk layout is an implementation choice. The contract is that Android owns the installed game APKs, Nexora resolves their paths afresh at launch, mutable instance data is isolated, and only narrowly required runtime cache files are copied. No full APK snapshot is created for the already-installed game.

## 4. Import and launch flow

### 4.1 Reference the installed game in place

The default path for a user who already has official Minecraft installed is **Use installed Minecraft**. Nexora must not copy the complete base/split APK set into its own storage or download another game package just to launch it.

1. Confirm that `com.mojang.minecraftpe` is installed in the current Android profile.
2. Resolve the current `PackageInfo` and `ApplicationInfo` through `PackageManager`: version, update time, current signer metadata, `sourceDir`, `splitPublicSourceDirs` (with the platform-provided split paths as a compatibility fallback), and `nativeLibraryDir`. Record Android's installing-package metadata for diagnostics, but label it only as provenance.
3. Validate that the base APK and every reported split APK exists, is readable, has a non-zero size, and matches the split-name list. Validate the ABI against the game build and device.
4. Use the installed package context and Android-provided APK paths as the resource source. The runtime adapter should construct its resource view from the original base/split APKs rather than duplicate them.
5. Prefer the installed `nativeLibraryDir` for required game libraries. If a specific required library is not available there, extract only that verified ABI-specific library into a versioned Nexora cache. Do not extract or copy the entire APK set.
6. Resolve the package paths again before every launch. Android may replace the installation paths after a Play Store update; stale `/data/app/` paths must not be persisted as durable instance metadata.
7. Keep source inspection separate from entitlement. Package name, installer metadata, certificate metadata and hashes do not prove purchase or license status, and Nexora must not bypass Minecraft's normal checks.

### 4.1.1 Entitlement boundary from the reference audit

A source audit of LeviLauncher Android on 2026-12-03 found that its `PlayStoreValidator.isLicenseVerified()` method equates the recorded installer with `com.android.vending`, while its facade's `MainActivity.checkLicense()` returns a constant and `buyGame()` is empty. This does not establish how every supported Minecraft build reaches its final entitlement decision, but it is not a license implementation Nexora can safely copy. See the pinned [PlayStoreValidator source](https://github.com/LiteLDev/LeviLauncher-Android/blob/9f69371cea4beb6124c66b1ca4abe12310291300/app/src/main/java/org/levimc/launcher/util/PlayStoreValidator.java) and [Minecraft Activity facade](https://github.com/LiteLDev/LeviLauncher-Android/blob/9f69371cea4beb6124c66b1ca4abe12310291300/minecraft/src/main/java/com/mojang/minecraftpe/MainActivity.java).

Nexora may display `com.android.vending` as the installer recorded by Android, but must never expose that value as `licenseVerified`, purchase confirmation or a substitute for Minecraft's own checks. A hosted adapter is acceptable only after a licensed Google Play installation completes the normal ownership/authentication path without constant-success or no-op license methods. If that cannot be demonstrated, keep real Play disabled.

A separate **Import another official APK version** workflow may be added later for users who explicitly choose a different version. That is a distinct, opt-in operation; show the complete estimated storage cost before staging it. It must not be a prerequisite for launching the already-installed game.

Do not host, redistribute, patch, crack or bundle Minecraft APKs, libraries or assets in Nexora releases. Do not read Minecraft's private app-data directory. Do not bypass Play Store or Minecraft entitlement checks.

### 4.2 Prepare a runtime instance

1. Resolve the installed Minecraft package afresh and match it to the instance compatibility profile.
2. Ensure any narrow native-library cache corresponds to the installed package version, signer, ABI and runtime-loader version.
3. Resolve the instance's data, cache, screenshot, log and content paths.
4. Create or migrate the instance folders using bounded, transactional filesystem operations.
5. Build an explicit runtime launch request; do not pass arbitrary untrusted paths through Intent extras.
6. Start the Nexora-owned game host Activity. Never call `getLaunchIntentForPackage("com.mojang.minecraftpe")` for the Play action; that would switch to the external Minecraft app.
7. Load dependencies in a verified order, construct game resources from the original installed base/split APK paths, initialize the version-specific Java/JNI facade, then enter Bedrock's native entry point.
8. Report launch milestones and structured failures to Nexora. Never report “Ready” until the native game surface is running.

### 4.3 Why the launcher owns the Activity

The runtime is not just a call to PackageManager.getLaunchIntentForPackage. LeviLauncher uses a launcher-owned MinecraftActivity, a GameActivity-based Minecraft Java facade, a native library preparation/loading pipeline, and an AssetManager assembled from the imported base/split APKs. Bedrock calls back into Java and JNI during startup and normal operation. Nexora will need equivalent, version-aware contracts before it can host the game reliably.

## 5. World storage and migration

### New worlds

The hosted runtime must route Bedrock's game-data lookups to the selected Nexora instance. The World Library can then scan minecraftWorlds directly within that same app-owned storage area and manage packs/backups without asking the user to select a folder on every launch.

World storage belongs in durable app data, not cacheDir. Cache is disposable. Each instance must have a separate root by default; sharing data should be a deliberate, visible setting, not an accidental default.

### Existing worlds from the standalone Minecraft app

They do **not** become visible automatically. Android's app sandbox prevents Nexora from reading another application's private app-data directory. Android 11+ also restricts SAF access to other apps' app-specific storage. No broad-storage permission or Shizuku prompt should be presented as a universal fix.

Supported migration:

1. Open the original Minecraft app.
2. Use its own world export function to produce a .mcworld archive, or choose an already accessible world archive.
3. Open/import that archive into Nexora.
4. Nexora validates the archive and copies the world into the selected instance's own minecraftWorlds directory.
5. The user launches that instance and verifies the world before deleting any old copy.

Nexora must never delete or modify the standalone Minecraft world's source during migration. Keep the original app available as a fallback until migration has been checked.

### Uninstall and backup behavior

App-private instance data is removed when Nexora is uninstalled. Nexora must explain this and provide export/backup before destructive actions. A backup stored only in the same app-private directory is not a sufficient uninstall backup; the user should be able to export it to a user-selected destination.

## 6. Runtime boundaries and non-goals

- Only one Bedrock runtime instance should be active in the Nexora process at a time. Switching version means normal shutdown followed by a clean runtime restart; never load two different libminecraftpe.so builds into the same process and hope their global native state is isolated.
- Instance isolation applies to mutable game data and configuration. It does not create separate Android UIDs or Android application packages.
- Android app package identity remains com.snowgemm.nexora; the in-process game is not independently installed in the Android app drawer.
- A Play action must never fall back to the official Minecraft launcher Activity. If runtime preparation fails, Nexora returns to its own UI with a diagnostic and leaves Minecraft installed and unchanged.
- The standalone Google Play Minecraft app remains a distinct installation and data sandbox.
- The runtime host must not fake ownership, modify the official source APK, disable license checks, or replace Android package verification.
- Native mods and shader loaders are out of scope for the first runtime milestone. Add them only after base game launch, lifecycle, storage and backup are stable.
- Windows Bedrock (GDK/UWP) needs a separate provider and is not covered by this Android runtime.

## 7. Device and version strategy

- Start with ARM64 only. LeviLauncher Android documents ARM64 as its supported runtime architecture; Nexora's x86_64 APK can still run Nexora management features but must not claim it can launch an ARM64-only Bedrock build.
- Use Android 9/API 28+ as the initial runtime support target, subject to a fresh dependency and device test. Do not raise the whole Nexora app's minSdk solely for the runtime; gate the capability separately if feasible.
- Keep the launcher APK flavors/ABIs separate from the game package ABI. A compatible launcher binary does not guarantee a compatible game binary.
- Verify every imported native library for ABI, dependencies, ELF load alignment and the device's memory-page requirements. Build Nexora-owned native code with 16 KiB page-size compatibility where required; do not assume a prebuilt game library is compatible just because it is arm64.
- Test at least one physical ARM64 device and an API 28 emulator/device before widening the support matrix.
- Keep a version adapter matrix. A successful launch of one Bedrock version does not certify every later version.

## 8. Source reuse and licensing

LeviLauncher Android declares Apache-2.0. That permits reuse of code covered by that license if the required license/copyright and change notices are preserved. It does **not** automatically license:

- Minecraft APKs, native libraries, textures, sounds, resource packs or other Mojang/Microsoft content;
- bundled third-party libraries and Git submodules;
- opaque prebuilt native binaries such as LeviLauncher's libgxcore.so;
- any code whose origin and licensing have not been established file by file.

The reviewed LeviLauncher build uses separate Minecraft Java facade sources, a GameActivity dependency, native CMake targets, external Git submodules, and prebuilt native libraries. Do not copy the entire project or its binaries into Nexora. First audit the facade source, each submodule, each dependency and each prebuilt artifact. Prefer implementing a narrow Nexora-owned adapter against documented Android/GameActivity APIs; retain Apache notices for any code actually reused.

## 9. Implementation plan and acceptance gates

### Milestone A — Runtime feasibility harness

- [x] Add a Nexora-owned GameActivity host Activity and a small native software-rendered placeholder; it contains no Minecraft code, APKs or assets.
- [x] Add an Activity-scoped AppCompat DayNight no-action-bar theme without changing Nexora's Compose theme.
- [x] Create isolated, durable per-instance directories for game data, worlds, behavior/resource/skin packs, cache and logs; test UUID validation and path isolation.
- [x] Route native runtime-session diagnostics to the selected instance's private logs.
- [x] Expose the prototype through a debug-only Home card; release builds do not expose the action.
- [x] Build with AndroidX GameActivity 4.4.2, Prefab static glue and a 16 KiB-compatible linker page-size setting.
- [x] Run the host on the Android 35 x86_64 CI emulator and verify the native surface, touch/key counters, pause/resume and clean shutdown.
- [x] Add an instrumented host test that verifies the native surface, session JSON, per-instance paths, touch/key input, pause/resume and shutdown.
- [ ] Run the host on a physical ARM64 device; validate touch/key counters, pause/resume, landscape rotation, process recreation and clean shutdown.

The automated host test checks native surface creation, input delivery, lifecycle transitions and instance-scoped session logging on an Android x86_64 emulator. Physical ARM64 validation remains a separate gate. The software renderer is a test screen only and is not a renderer for Minecraft.

**Gate:** the automated emulator test passes and the same surface/input/lifecycle path is verified on a physical ARM64 device. No real Minecraft Play action is exposed before the ARM64 device gate and the version-specific Java/JNI compatibility gate pass.

### Milestone B — Installed source inspection and compatibility

- [x] Inspect the installed base/split APK set through PackageManager without copying or downloading the game payload.
- [x] Add a read-only candidate preflight for Android API, ARM64 ABI, Minecraft version format and the ARM64 ELF header of `libminecraftpe.so`; no extraction, code loading or Play enablement.
- [x] Validate package identity, current signer metadata, unique split names, readable source paths and APK sizes; unit tests assert that no APK snapshot directory is created.
- [ ] Validate the installed package context, resource/split access and required native-library paths on physical ARM64 hardware.
- [ ] Define and test the official-source/entitlement policy. Package metadata and signer hashes alone are not purchase verification.
- [ ] Validate a current ARM64 Minecraft build's required native libraries, ELF dependencies, JNI facade and asset/split layout.

**Gate:** Nexora must resolve the installed package in place without creating a duplicate APK payload; the preflight may identify a compatibility-test candidate only. Entitlement and real runtime compatibility remain separate gates.

### Milestone C — Real Bedrock host

- Implement the smallest version-specific Java/JNI facade required for one supported Bedrock build.
- Implement native dependency loading without shipping opaque, unlicensed prebuilt binaries.
- Assemble game resources from the original installed base/split APK paths through the package resource context.
- Start the native runtime inside Nexora's own Activity.
- Add launch trace, crash recovery, clean shutdown and device capability gating.

**Gate:** licensed Play Store source launches on a physical ARM64 device, renders the game, accepts input, pauses/resumes and exits cleanly.

### Milestone D — Instance-owned content

- Add persistent instance metadata and isolated game-data roots.
- Route the runtime's game-data APIs to per-instance Nexora storage.
- Connect world/pack managers directly to that root.
- Add safe .mcworld migration from the standalone app, backups, export and restore.
- Prove two instances do not see or overwrite each other's worlds/settings.

**Gate:** create a world inside Nexora, close/reopen Nexora, find it in the library, export/restore it, and prove another instance remains isolated.

### Milestone E — Additional compatibility

- Extend the version adapter matrix.
- Add runtime/renderer diagnostics and performance measurement.
- Only then consider native mods, shader loaders and additional profiles.

No milestone is complete based on a successful Gradle build alone; runtime gates require emulator/device evidence.

## 10. Official platform references

- [Android app-specific storage](https://developer.android.com/training/data-storage/app-specific): app-owned internal and external data directories.
- [Android 11 storage updates](https://developer.android.com/about/versions/11/privacy/storage): scoped storage and access limits.
- [Android GameActivity](https://developer.android.com/games/agdk/game-activity): native game Activity lifecycle/input integration.
- [Android ApplicationInfo](https://developer.android.com/reference/android/content/pm/ApplicationInfo): base and split APK source metadata.
- [Android PackageManager](https://developer.android.com/reference/android/content/pm/PackageManager): package/source metadata and signer inspection.
- [AOSP: Native library namespaces](https://source.android.com/docs/core/permissions/namespaces_libraries): device-vendor libraries are exposed to apps only under Android's public-library policy.
- [AOSP: Linker namespaces](https://source.android.com/docs/core/architecture/vndk/linker-namespace): dependency visibility and lookup depend on the device's generated namespace configuration.
- [Bionic: Android linker changes for NDK developers](https://android.googlesource.com/platform/bionic/+/refs/heads/main/android-changes-for-ndk-developers.md): `DT_NEEDED`, SONAME and private native-library compatibility rules.
- [AOSP: Get the page size](https://source.android.com/docs/core/architecture/16kb-page-size/getting-page-size): use `Os.sysconf(OsConstants._SC_PAGE_SIZE)` or `getpagesize()` to query the current kernel page size.
