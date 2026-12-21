# License and Attribution Audit

**Status:** audit of dependencies and bundled assets as of the review date. Nexora-authored code is MIT ([LICENSE](../LICENSE)). This document records what is distributed, what is merely referenced, and which obligations apply.  
**Reviewed:** 2026-12-21.

## 1. Policy

- **Allowed in distributed artifacts:** MIT, Apache-2.0, BSD-2/3-Clause, ISC, Unicode-3.0, and the SQLite public-domain blessing — i.e. permissive licenses compatible with the MIT codebase.
- **Case-by-case (written approval required):** weak copyleft (MPL-2.0, LGPL) — only with a review of how the code is linked/combined and a plan for offering corresponding source.
- **Excluded without an explicit relicensing/permission decision:** GPL-3.0, AGPL, SSPL, PolyForm Noncommercial, Creative Commons NonCommercial, and any "no commercial use" terms.
- **Apache-2.0 obligation:** retain license texts and give attribution for reused/distributed Apache-2.0 works; keep changes marked where required.
- **Minecraft/Microsoft content is never licensed to us** and is never bundled: no game APKs, native libraries, textures, sounds, assets or fonts from any Minecraft distribution.

## 2. Distributed third-party files (in this repository)

| Artifact | Origin | License | Control |
|---|---|---|---|
| `apps/android/gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` | Gradle 9.6.0 | Apache-2.0 | Recorded in [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md); SHA-256 of the JAR pinned and verified in CI |
| Gradle distribution `gradle-9.6.0-bin.zip` | services.gradle.org | Apache-2.0 | Downloaded at build time; **not** shipped in the repository or releases |

No other binaries (`.jar`, `.so`, `.aar`) are committed. The website and desktop UI bundle no fonts — `Inter` appears only as the first name in a system font stack; all glyphs come from the OS.

## 3. Direct dependencies

### 3.1 Rust workspace (root)

| Crate | Pinned | License |
|---|---|---|
| `jni` | `=0.22.4` | MIT / Apache-2.0 |
| `rusqlite` (bundled SQLite) | `=0.43.0` | MIT; SQLite amalgamation is public domain |
| `serde` + derive | `=1.0.229` | MIT / Apache-2.0 |
| `serde_json` | `=1.0.154` | MIT / Apache-2.0 |
| `sha2` | `=0.11.1` | MIT / Apache-2.0 |
| `tempfile` | `=3.27.0` | MIT / Apache-2.0 |
| `zip` (deflate only) | `=9.9.0` | MIT |

### 3.2 Desktop workspace (`apps/desktop/src-tauri`)

| Crate | Pinned | License |
|---|---|---|
| `tauri` | `=2.13.0` | MIT / Apache-2.0 |
| `tauri-plugin-dialog` | `=2.8.4` | MIT / Apache-2.0 |
| `tauri-build` | `=2.8.0` | MIT / Apache-2.0 |
| `nexora-core` | path dependency | MIT (Nexora) |

### 3.3 Android (Gradle)

| Artifact | Pinned | License |
|---|---|---|
| Android Gradle Plugin | `9.5.3` | Apache-2.0 |
| Kotlin + Compose compiler plugin | `2.2.10` | Apache-2.0 |
| `androidx.compose:compose-bom` | `2026.06.00` | Apache-2.0 (Compose, Foundation, Material3, UI) |
| `androidx.activity:activity-compose` / `activity` | `1.12.4` | Apache-2.0 |
| `androidx.core:core` | `1.17.0` | Apache-2.0 |
| `androidx.games:games-activity` | `4.4.2` | Apache-2.0 |
| `androidx.appcompat:appcompat` | `1.8.0` | Apache-2.0 |
| `junit:junit` | `4.13.2` | EPL-1.0 |
| `androidx.test:*` (core, runner, ext-junit) | `1.7.0` / `1.3.0` | Apache-2.0 |

Transitive Gradle dependencies (kotlinx-coroutines, etc.) resolve at build time; see finding L-2.

## 4. Reference-only projects (no code copied)

Recorded in [research/launcher-benchmark.md](research/launcher-benchmark.md) and [android-bedrock-runtime.md](android-bedrock-runtime.md):

| Project | License posture | Rule |
|---|---|---|
| LeviLauncher Android | Apache-2.0 for its own code | Eligible for audited reuse **with** notices; every module/submodule/prebuilt binary must be audited file-by-file first. Nothing copied to date. |
| MB Loader (current) / older fork | Current source not public; older fork GPL-3.0 | **No copying.** Concepts only. GPL-3.0 code must not enter this MIT tree. |
| Zalith Launcher 2 | GPL-3.0 | No direct copy. |
| Cinnabar | PolyForm Noncommercial 1.0.0 | No copy or bundle without written permission. |
| Magic Loader | No verified source repository | Reference description only. |
| Starling | MIT (original work) | Reference only; retain upstream notices if any code is ever ported. |
| KafkaLauncher | Apache-2.0 | Research candidate only; no code merged. |
| LF Launcher (`Danchoimod/LF-Launcher-PC`) | As declared upstream | Reference for desktop architecture; no code copied. |

## 5. Attribution obligations checklist

- [x] Gradle wrapper files attributed in `THIRD_PARTY_NOTICES.md` with license text in `LICENSES/Apache-2.0.txt`.
- [x] Repository `LICENSE` (MIT) covers Nexora-authored code.
- [ ] Before the first public **Stable** release: extend `THIRD_PARTY_NOTICES.md` with an attribution list for Apache-2.0 libraries distributed inside the APK (AndroidX, Compose, games-activity, Kotlin stdlib, coroutines) and inside desktop packages (Tauri and its tree).
- [ ] Before the first public **Stable** release: generate a machine-readable dependency license report for both workspaces and archive it with the release.
- [ ] Any future LeviLauncher-derived code: add its NOTICE/copyright entries at the moment of the copy, not later.

## 6. How to re-run this audit

```bash
# Rust (from repository root, with network):
cargo install cargo-deny
cargo deny check licenses bans sources

# Android (from apps/android):
./gradlew :app:dependencies --configuration stableReleaseRuntimeClasspath
# then verify each resolved coordinate's POM <licenses> against section 1 policy.

# Bundled files:
sha256sum apps/android/gradle/wrapper/gradle-wrapper.jar   # must match CI pin
find . -name '*.jar' -o -name '*.so' -o -name '*.aar'      # review every hit
```

Record results with a date in this file; a new dependency added without a policy-conforming license entry is a review failure.

## 7. Findings

| ID | Finding | Status |
|---|---|---|
| L-1 | Third-party attribution for distributed AndroidX/Compose/Tauri libraries is not yet listed in `THIRD_PARTY_NOTICES.md`. | Open — required before first public Stable |
| L-2 | No `Cargo.lock` / Gradle verification metadata, so transitive licenses are not pinned to a reviewed set (see [security-review.md](security-review.md) F-1/F-2). | Open |
| L-3 | No automated license checker in CI (`cargo-deny`/Gradle license plugin). | Open — candidate for Phase 6 hardening |
