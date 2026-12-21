# RenderDragon Shader Compatibility Manager — Design

**Status:** design only. Nothing in this document is implemented, and no Nexora build currently provides shader-runtime support for Bedrock. Importing or activating a shader resource pack must never be reported by itself as evidence that shaders render.

**Derived from:** [launcher-benchmark.md](research/launcher-benchmark.md) recommendation 4 and [android-bedrock-runtime.md](android-bedrock-runtime.md) section 6 (native mods and shader loaders are out of scope until the base runtime is stable).

## 1. Problem statement

Vanilla Bedrock (RenderDragon) does not consume Java-style shader packs. Community launchers such as MB Loader advertise RenderDragon shader support, but their research record shows why that is hard to do honestly:

- Shader support is coupled to **exact game-build and loader-version combinations**, not to "Minecraft Bedrock" in general.
- The launcher must supply its own compatible runtime/patch path; a shader pack that imports cleanly can still do nothing at runtime.
- The current Play Store app's source is not public; an older GPL-3.0 fork is not a verified current source and must not be copied into Nexora.

Nexora therefore treats shader support as a **verified capability matrix problem**, not a pack-file management problem.

## 2. Goals

1. Detect the exact game build, renderer path and device graphics capability of a Nexora-managed instance.
2. Expose only **verified** loader/runtime modes per game build, backed by recorded test evidence.
3. Manage shader packs as importable content with honest metadata (import state ≠ runtime state).
4. Provide an explicit per-instance **global activation** workflow with pre-flight checks, performance warnings and one-step rollback.
5. Never modify the installed official APK, never touch files outside the instance root, and never claim support that has not been demonstrated on a real device.

## 3. Non-goals

- No Java-shader-on-official-Bedrock promise (see launcher-benchmark recommendation 7).
- No patched game APK distributed by Nexora, and no modification of the installed Play Store package.
- No "it imported successfully" green badge anywhere in the UI.
- No Windows Bedrock/GDK coverage in the first iteration; that needs a separate provider.

## 4. Components

### 4.1 Build and renderer detection

Per instance, collect and store:

| Field | Source | Notes |
|---|---|---|
| Game build label | Instance registry / installed-source inspection | Exact version string, e.g. `1.21.51.02`; never a vague "1.21.x" |
| Package identity + signer | Existing `BedrockInstalledSourceInspector` | Provenance only, not entitlement |
| Renderer path | Runtime host probe | `vanilla-renderdragon`, `vibrant-visuals`, `nexora-hosted-loader:<loader-id>`, `unknown` |
| Device GPU/Vulkan facts | Android `Vulkan`/`GLES` queries at runtime host startup | Driver version, Vulkan feature level, memory class |
| Host runtime version | Nexora runtime host semver | Loader capability is tied to host API version too |

Detection runs inside the Nexora-owned runtime host (Milestone C+). Before that milestone the manager shows detection as **unavailable**, not as "unsupported".

### 4.2 Verified loader capability matrix

A single source of truth, versioned in the repository (`crates/nexora-core` data + tests):

```text
matrix_entry {
  loader_id            // "vanilla" | "vibrant-visuals" | "nexora-hosted-loader:<id>"
  game_build_range     // explicit inclusive range of exact build labels, never "all"
  host_api_range       // Nexora runtime host API versions this entry applies to
  status               // verified | known-broken | untested
  evidence[]           // { device_model, android_api, date, test_run_id, notes }
  performance_tier     // low | medium | high  (expected cost guidance)
}
```

Rules:

- `verified` requires at least one evidence record produced by an instrumented run on a physical device or a clearly labeled CI emulator run. CI x86_64 emulator evidence never upgrades a mobile GPU claim to `verified` for ARM64 devices; it is stored with `device_class: emulator-x86_64`.
- The UI exposes only `verified` entries as selectable modes. `known-broken` entries are shown with the reason. `untested` entries are hidden behind an explicit "show untested combinations" disclosure and can never be activated without that disclosure.
- Matrix updates are code-reviewed changes with tests; the app never "learns" a verified state from a single user session.

### 4.3 Shader pack metadata

Shader packs are imported as **resource packs with an extra classification step**:

1. Import through the existing SAF/archive validation path (bounded, path-safe, SHA-256 inventory).
2. Parse `manifest.json`/`pack_manifest.json` bounds: format version, pack UUID, `min_engine_version`, declared module list, icon.
3. Classify:
   - `importable` — valid resource-pack structure;
   - `runtime-unverified` — imported successfully, but no matrix entry links this pack class to a verified loader mode for the instance's build;
   - `runtime-blocked` — manifest declares an engine range that excludes the instance build.
4. Store classification, source URI, import time and digest in the instance's pack index. Recompute classification when the instance build or matrix changes.

The pack index records **import state only**. Runtime state is a separate field (section 4.4).

### 4.4 Global activation workflow

Activation is a per-instance, transactional change to that instance's global resource configuration:

```text
1. Preflight
   a. Resolve instance build → matrix lookup for the selected loader mode.
   b. Block unless status == verified (or the user explicitly disclosed "untested").
   c. Validate pack classification (importable) and engine range against the build.
   d. Check free space for the configuration snapshot.
2. Snapshot
   a. Write the current global-resource configuration and pack activation list to
      <instance>/shader-state/rollback/<timestamp>.json (bounded, SHA-256 recorded).
3. Apply
   a. Write the new activation list into the instance's own game-data area.
   b. Record an activation journal entry: { pack id, digest, loader id, build, time }.
4. Launch
   a. The runtime host confirms at runtime that the loader mode is active
      (loader handshake, not a guess) before the UI shows "Shader runtime active".
5. Confirm or roll back
   a. On first successful session: mark the journal entry confirmed.
   b. On failed start or user cancel: apply the newest rollback snapshot and mark
      the entry rolled_back.
```

State machine for a pack within one instance:

```text
imported → activated-pending → runtime-confirmed
                 │                    │
                 └→ rolled-back ←─────┘ (or failed-start auto-rollback)
```

There is no `runtime-confirmed` transition without a loader handshake from the running host.

### 4.5 Performance warnings

- **Pre-launch:** every activation shows the matrix `performance_tier` plus a device-tier estimate (GPU class, RAM class). Low-tier devices get an explicit confirmation step.
- **In-session (optional, later):** frame-time sampling in the runtime host, surfaced as a post-session note ("shader session averaged 41 fps vs 58 fps baseline"). Sampling is opt-in and stored per instance.
- The UI copy always distinguishes "verified to run" from "verified to run at acceptable performance"; the matrix may mark a mode `verified` with `performance_tier: low` and the warning must still be shown.

### 4.6 Rollback

- One-step **Disable shaders** action restores the newest rollback snapshot, removes the activation journal's pending entries and re-verifies the resulting configuration against the pack index.
- **Crash-loop guard:** if N (default 3) sessions with the same activation fail during loader handshake or exit before the confirmed marker, Nexora auto-restores the last snapshot, starts the instance in safe mode, and reports which activation was disabled.
- Rollback never deletes imported packs and never writes outside the instance root.

## 5. Reporting and UX rules (normative)

1. Pack list shows `Imported` until a loader handshake confirms runtime activity.
2. `Activated (pending confirmation)` is an allowed intermediate label; `Shaders active` is not.
3. Unsupported combinations show the matrix reason and link to the compatibility notes; they do not offer an activate button.
4. Every runtime claim carries evidence metadata (build, loader, device class, date) viewable in a details sheet.
5. The words "verified", "supported" and "compatible" are reserved for matrix entries with `status: verified`.

## 6. Boundaries and safety

- All writes stay inside the selected instance root; the installed `com.mojang.minecraftpe` package is read-only.
- Pack import reuses `SafeArchivePath`, `ArchiveLimits` and staged extraction; ZIP64/symlink/overlap rejection applies unchanged.
- Rollback snapshots are bounded (config-sized) and hashed; a corrupt snapshot fails closed (no activation change) rather than restoring garbage.
- No network component: matrix ships with the app; packs come from user-selected files only.

## 7. Verification plan

| Layer | Test | Gate |
|---|---|---|
| Matrix | Unit tests: range matching, status gating, evidence requirements, no `verified` without evidence | CI |
| Pack metadata | Unit tests with fixture manifests: valid, missing, hostile (huge/binary), engine-range conflicts | CI |
| Activation | Unit tests: snapshot/apply/rollback state machine, crash-loop counter, fail-closed snapshot corruption | CI |
| Archive safety | Reuse existing archive/backup test suites for import path | CI |
| Runtime handshake | Instrumented test in the runtime host with a fake loader reporting handshake success/failure | CI emulator, then physical ARM64 |
| End-to-end | One exact game build + one verified pack on a physical ARM64 device, including rollback after induced failed start | Physical device (release gate) |

## 8. Open questions

1. Which single loader approach (if any) can be verified without distributing a patched runtime? Options and their license implications are tracked in [launcher-benchmark.md](research/launcher-benchmark.md); GPL-3.0 fork code is excluded from the MIT codebase absent a relicensing decision.
2. Should `vibrant-visuals` (official renderer path) be modeled as a loader entry or as a separate renderer capability? It affects how the matrix columns are drawn.
3. How should matrix entries degrade when a Play Store update changes the build label but not the renderer? Automatic re-verification prompts are needed.
4. Frame-time baseline collection: in-session sampling vs static device-tier tables.

## 9. References

- [Research: launcher benchmark](research/launcher-benchmark.md) — MB Loader, Magic Loader, Cinnabar shader observations and license boundaries.
- [Android Bedrock in-process runtime](android-bedrock-runtime.md) — where shader loaders sit in the milestone plan (Milestone E only).
- [Android SAF boundaries](android-saf.md) — import path constraints.
