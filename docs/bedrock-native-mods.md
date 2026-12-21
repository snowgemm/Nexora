# Native Bedrock Mod Support (`.so` modules) — Design

**Status:** design only. Not implemented. Per [android-bedrock-runtime.md](android-bedrock-runtime.md) section 6, native mods are out of scope until base game launch, lifecycle, storage and backup are stable (Milestone E). Nothing in this document may be enabled in a release build before the gates in section 8 pass.

**Derived from:** [launcher-benchmark.md](research/launcher-benchmark.md) recommendation 6 and the LeviLauncher/LeviLamina native-mod research notes.

## 1. Problem statement

LeviLauncher Android documents native Android mods loaded as `.so` libraries and links to LeviLamina's Android native-mod development guide. Native modules are arbitrary code running inside Nexora's process, with access to everything the game process can reach. A launcher that loads "whatever `.so` the user picked" without a trust and compatibility model creates crash, integrity and privacy risk for every instance.

Nexora's design therefore optimizes, in order, for: **(1) never silently running code, (2) never running mismatched code, (3) always being able to disable what was enabled, (4) explaining failures.**

## 2. Goals

1. Validate native mod packages against ABI, game build, host API version and declared dependencies before anything is loaded.
2. Require explicit, per-activation user trust and consent with visible capability declarations.
3. Isolate mods per instance: enable/disable state, files and crash history never leak across instances.
4. Provide safe disable, automatic rollback on crash loops, and bounded crash diagnostics.
5. Keep behavior packs and resource packs as separate content types with their own validation; a native mod never presents itself as a pack.

## 3. Non-goals

- No mod marketplace, auto-update or remote delivery in the first iteration; users import files they already have.
- No loading of native mods into the standalone official Minecraft app; mods exist only inside the Nexora-owned runtime host.
- No circumvention of game licensing, entitlement or platform verification (see [entitlement policy](entitlement-policy.md)).
- No support for x86_64 game runtimes; the runtime strategy is ARM64-first.

## 4. Package format

A mod is a directory or ZIP archive (imported through the existing bounded archive path) containing:

```text
<nexora-mod.json>            required, UTF-8, ≤ 64 KiB
lib/<abi>/<entry>.so         exactly one ABI directory matching the instance runtime
icon.png                     optional, ≤ 512 KiB
CHANGELOG.md, LICENSE*       optional but recommended
```

`nexora-mod.json` fields:

| Field | Required | Rules |
|---|---|---|
| `schema_version` | yes | integer; unknown versions rejected |
| `id` | yes | `[a-z0-9][a-z0-9._-]{0,63}` — same grammar as provider IDs |
| `name`, `version` | yes | bounded strings; version is `major.minor.patch` |
| `author`, `license`, `homepage` | no | displayed in the consent sheet |
| `entry` | yes | relative path inside `lib/arm64-v8a/`, path-validated |
| `game_version_range` | yes | explicit inclusive range of exact game build labels |
| `host_api_version` | yes | must match the Nexora mod-host API major version |
| `dependencies` | no | list of `{ id, version_range }`; other mod IDs only |
| `capabilities` | yes | declared set: `read_instance_data`, `write_instance_data`, `network`, `native_hooks` |
| `files` | yes | SHA-256 + size for every file in the package |
| `signature` | no | detached signature over the canonical manifest + file table |

Trust tiers derived from this metadata:

- **unverified** — no signature; importable, loadable only after a per-activation consent dialog.
- **integrity-signed** — signature verifies against a key the user has pinned; proves file integrity and pin continuity, not publisher identity.
- **pinned-publisher** — signature verifies against a key pinned in Nexora's publisher list (or user-pinned); still requires consent for new capability sets.

A valid signature never removes the consent step for a new capability set or a new game build.

## 5. Validation pipeline (pre-load, every launch)

Ordered checks; first failure stops with a structured reason shown in the UI:

1. **Manifest parse** — bounded JSON, schema version known, all strings within limits.
2. **File inventory** — every declared file exists with matching size/SHA-256; undeclared files rejected; ZIP import reuses `SafeArchivePath`/`ArchiveLimits` rules (no traversal, no duplicates, no symlinks).
3. **ABI/ELF checks** — entry `.so` must be ELF64 little-endian AArch64; reuse the existing `Elf64NativeLibraryInspector` pipeline: `PT_LOAD` 16 KiB alignment and GNU RELRO rules, `DT_SONAME`/`DT_NEEDED` inventory, bounded transitive dependency graph.
4. **Dependency resolution** — all `DT_NEEDED` entries must resolve to (a) the instance's game libraries, (b) the Nexora mod host, or (c) Android public/vendor libraries visible per linker namespace rules. Unknown external dependencies are reported as `unresolved-external` and block loading (fail closed) — the static graph is not proof of runtime resolution, so anything it cannot prove is not loaded.
5. **Game build match** — instance build label must fall inside `game_version_range`; mismatch is a hard block with a "built for X, instance runs Y" message.
6. **Host API match** — `host_api_version` major must equal the runtime host's; minors are backward-compatible per the host API policy.
7. **Dependency graph** — mod-to-mod dependencies resolved by ID and version range, topologically ordered, cycles and duplicate IDs rejected.
8. **Capability review** — the requested capability set is compared with the last granted set for this instance; any increase re-triggers consent.

Validation results are cached per (package digest, instance build, host version) and re-run whenever any input changes.

## 6. Loading and isolation

- **Location:** `<instance>/mods/` with activation state in `<instance>/mods/state.json`. Nothing is shared between instances by default; a "copy mod setup to another instance" action is explicit and re-validates on the target.
- **Host:** mods are loaded by the Nexora-owned mod host inside the Nexora runtime host, one runtime instance at a time (existing constraint from android-bedrock-runtime section 6). Mods link against the versioned **Nexora Mod Host API v1** (registration, callbacks, instance path provider, logging). Direct symbol interposition of `libminecraftpe.so` is not part of API v1; the `native_hooks` capability exists so that a future hook-based API can be gated separately and disclosed loudly.
- **Order:** game libraries → mod host → mods in topological order → game entry point. Any load failure aborts the session before the game starts, with the failing mod named.
- **Files:** each mod receives its own writable directory `<instance>/mods/<id>/data/`; cross-mod access is host-mediated only when capability `write_instance_data` is granted.
- **Never** extracts or loads anything from the installed official APK beyond what the existing runtime already loads.

## 7. Disable, rollback and crash diagnostics

### 7.1 Activation journal and safe disable

- Every enable writes a journal entry `{ mod id, digest, build, host version, time }` before the next launch.
- **Disable** flips `state.json` only; files stay on disk (re-enable is cheap and does not re-import).
- **Crash-loop guard:** if the same mod appears in the journal of 3 consecutive failed launches (failure before the game-ready marker), Nexora auto-disables that mod, starts in safe mode (all mods off if the loop persists), and shows "Mod X was disabled after repeated crashes" with a details sheet.
- Uninstalling a mod deletes only its instance-local files; the journal keeps a tombstone entry for diagnostics.

### 7.2 Crash diagnostics

- The runtime host installs a minimal signal handler that writes a **bounded** crash record to `<instance>/logs/mod-crash-<ts>.txt`: signal, faulting address class, loaded-mod list with digests and load order, game build, host version, and the last 64 log lines. No world data, no account data, no full memory dumps.
- Native backtraces are symbolized against the mod's own stripped symbols only when the package shipped them; otherwise addresses are reported unresolved rather than guessed.
- An **offline diagnostics export** (see roadmap Phase 7) can attach these records as a user-triggered file export; nothing is uploaded automatically.

### 7.3 UI states per mod

`validated → consent-pending → enabled → active (runtime confirmed) → disabled | blocked(reason) | crash-loop-disabled`

`active` requires the runtime host's post-load confirmation, mirroring the shader manager's handshake rule.

## 8. Verification plan and gates

| Gate | Evidence required |
|---|---|
| Manifest/file validation | Unit tests: valid, oversized, hostile paths, checksum mismatch, undeclared file, unknown schema |
| ELF/ABI/dependency checks | Unit tests using harmless fixture `.so` files: wrong ABI, broken `DT_NEEDED`, unaligned `PT_LOAD`, cycle in mod graph |
| Consent and state machine | Unit tests for capability escalation, enable/disable/journal transitions, crash-loop counter |
| Loader on emulator | Instrumented test loads a harmless fixture mod in the runtime host on the CI x86_64 emulator (x86_64 fixture only; never claims ARM64 game support) |
| Loader on device | Physical ARM64 device: fixture mod loads, runs, disables cleanly; induced crash trips the loop guard |
| Real mod | One real-world mod with known license, validated end-to-end on a pinned game build — only after Milestone C/D gates |

No checklist item in this section may be satisfied by a Gradle build alone.

## 9. Content-type separation

- The library UI lists **Mods (native)**, **Behavior packs** and **Resource packs** as three distinct types with different icons, validation pipelines and consent models.
- A ZIP containing `.so` files is rejected by the behavior/resource pack importers; a ZIP without `nexora-mod.json` is rejected by the mod importer. Neither importer can be tricked into accepting the other's content.
- Packs never gain network or native capabilities; the capability model exists only for mods.

## 10. Licensing and provenance

- Nexora does not host, redistribute or auto-download mods. The user supplies files; Nexora records provenance (import source URI, digest, time) in the instance journal.
- The consent sheet shows the package's declared license and author; missing license metadata is displayed as "unspecified", not hidden.
- Any LeviLamina/LeviLauncher-derived loader code requires the file-by-file audit and notice retention described in [android-bedrock-runtime.md](android-bedrock-runtime.md) section 8 before it can be considered. Apache-2.0 obligations apply to reused code; Minecraft's own assets are never bundled.

## 11. Open questions

1. Does API v1 need a narrow hooking primitive for real-world mods, or can host callbacks cover the first supported mod set?
2. Publisher key pinning: built-in list vs user-managed trust store vs both?
3. Should unresolved-external dependencies ever be soft-warned instead of fail-closed for a "developer mode" that is off by default?
4. How much of the LeviLamina Android manifest format should Nexora accept natively versus requiring an adapter?

## 12. References

- [Research: launcher benchmark](research/launcher-benchmark.md) — LeviLauncher native-mod boundary, LeviLamina Android guide linkage, license audit status.
- [Android Bedrock in-process runtime](android-bedrock-runtime.md) — runtime host, preflight ELF tooling, milestone gates.
- [Entitlement policy](entitlement-policy.md) — official-source and entitlement boundary.
