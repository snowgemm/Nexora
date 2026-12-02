# Android Bedrock In-Process Runtime

**Status:** Milestone A GameActivity host prototype implemented and passed on the Android 35 x86_64 CI emulator on 2026-12-02 (native surface, input, pause/resume and shutdown). Physical ARM64 validation remains pending. Milestone B local installed-source snapshot capture is implemented; entitlement policy and version-specific compatibility remain pending. Real Minecraft runtime hosting has not started.  
**Reviewed:** 2026-12-02.  
**Decision:** make an app-owned Bedrock runtime the long-term Android launch path, with isolated per-instance data. Keep the existing external-app launch as a compatibility fallback until the internal runtime passes real-device tests.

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

## 3. Runtime architecture

Planned logical layout:

- Nexora UI: Instances, World Library, Packs and Backups.
- Bedrock Instance Registry: source metadata, version, ABI, signer compatibility and isolated data root.
- Bedrock Runtime Host: GameActivity-compatible host Activity, version-specific Java facade/JNI contract, native dependency loader, native library cache, AssetManager for base and split APKs, input/keyboard/window/audio/lifecycle bridges, and per-instance path resolver.

A planned instance layout (IDs are generated UUIDs; paths are never derived directly from untrusted display names):

- files/bedrock/sources/<source-id>/base.apk and splits/
- files/bedrock/sources/<source-id>/source-manifest.json
- files/bedrock/instances/<instance-id>/instance.json
- files/bedrock/instances/<instance-id>/game-data/minecraftWorlds/
- files/bedrock/instances/<instance-id>/game-data/resource_packs/
- files/bedrock/instances/<instance-id>/game-data/behavior_packs/
- files/bedrock/instances/<instance-id>/game-data/skin_packs/
- files/bedrock/instances/<instance-id>/game-data/screenshots/
- files/bedrock/instances/<instance-id>/cache/ and logs/

The exact on-disk layout is an implementation choice. The contract is that source APK snapshots, mutable game data, cache and logs are separate, and each instance path is resolved from validated metadata.

## 4. Import and launch flow

### 4.1 Establish a trusted game source

Nexora includes an explicit local source-capture action for the installed package. It reads installed package metadata through `PackageManager`, captures the base APK and split APK paths/names reported by Android, and copies those files into `files/bedrock/sources/<source-id>/`. The copy is staged and published only after byte counts, SHA-256 hashes, current signer metadata, version metadata and the post-copy installed-package identity remain consistent. A JSON manifest records each APK file and its hash. Existing content-addressed snapshots are reused only after rechecking their manifest and file hashes.

This is strictly a **local file snapshot**, not a trusted entitlement decision. Package name, installer metadata, certificate metadata and hashes do not prove purchase or license status. The source snapshot is not marked launch-ready and does not bypass Minecraft's normal licensing checks. User-visible capture copies installed game APK files into Nexora's private storage and can consume several gigabytes; the user must explicitly start it.

The initial supported path should be **Import installed Minecraft**:

1. Confirm that the official com.mojang.minecraftpe package is installed.
2. Read package version, install-source metadata, signer information, base APK path and split APK paths through Android's PackageManager.
3. Apply an explicit, tested official-source/entitlement policy. A package name, installer string or certificate fingerprint on its own must not be described as proof of purchase or safety.
4. Copy the base and split APKs to a Nexora-private, immutable source snapshot. Keep the original Google Play application intact.
5. Record source version, ABI, signer set, file sizes and SHA-256 hashes in a manifest.
6. Reject incomplete split sets, unsupported ABIs and inconsistent signatures before exposing the source as launchable.

Do not host, redistribute, patch, crack or bundle Minecraft APKs, libraries or assets in Nexora releases. Manual APK/APKS import is a later option only after source provenance, split validation and the license policy have been designed. Do not bypass Play Store or Minecraft entitlement checks.

### 4.2 Prepare a runtime instance

1. Resolve the instance's source snapshot and compatibility profile.
2. Ensure the native library cache corresponds to the exact source manifest, ABI and runtime-loader version.
3. Resolve the instance's data, cache, screenshot, log and content paths.
4. Create or migrate the instance folders using bounded, transactional filesystem operations.
5. Build an explicit runtime launch request; do not pass arbitrary untrusted paths through Intent extras.
6. Start the Nexora-owned game host Activity.
7. Load dependencies in a verified order, construct game resources from the source APKs, initialize the version-specific Java/JNI facade, then enter Bedrock's native entry point.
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

**Gate:** the automated emulator test passes and the same surface/input/lifecycle path is verified on a physical ARM64 device. No real Minecraft Play action is exposed before the ARM64 device gate passes.

### Milestone B — Official source snapshot and compatibility

- [x] Read installed package identity/version, base/split APK paths and names, update timestamp and current signer metadata through PackageManager.
- [x] Copy installed base + split APKs into an content-addressed, app-private snapshot with a SHA-256 manifest and atomic staging.
- [x] Validate one base APK, unique split names and paths, readable files, bounded size, and unchanged installed-package identity before publishing.
- [ ] Define and test the official-source/entitlement policy. Package metadata and signer hashes alone are not purchase verification.
- [ ] Validate game ABI, split delivery dependencies and native library compatibility for a supported runtime version.
- [ ] Add a deterministic native library extraction/cache manifest.
- [ ] Refuse unsupported or incomplete versions with a clear reason.

**Gate:** the local snapshot can be reproduced from the installed package and rechecked by manifest and file hashes without modifying the installed package; entitlement and runtime compatibility remain separate gates.

### Milestone C — Real Bedrock host

- Implement the smallest version-specific Java/JNI facade required for one supported Bedrock build.
- Implement native dependency loading without shipping opaque, unlicensed prebuilt binaries.
- Assemble game resources from base/split APKs.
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
