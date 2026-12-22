# Release Process, Reproducibility and Checksums

**Status:** documents the current pipeline end to end: what is pinned, what is produced, how artifacts are checksummed/signed, and what "reproducible" does and does not cover today.  
**Last reviewed:** 2026-12-21.

## 1. Channels and triggers

| Channel | Trigger | Artifacts |
|---|---|---|
| Android Nightly | push to `main` → Android CI → publish workflow | `Nexora-Nightly-{arm64-v8a,x86_64}.apk`, update manifest, `SHA256SUMS` |
| Android Stable | push of tag `vX.Y.Z` → same pipeline | `Nexora-Stable-*.apk`, manifest, `SHA256SUMS` |
| Desktop Nightly/Stable | manual `workflow_dispatch` of Desktop Packages CI | Windows NSIS installers, Linux DEB/AppImage (per ABI), `SHA256SUMS-<OS>-<ARCH>.txt`, `BUILD-INFO-<OS>-<ARCH>.txt` |
| Website | GitHub Pages workflow | static site, no build-time dependencies |

Release notes embed the source commit; desktop `BUILD-INFO` files record `OS`, `ARCH`, `COMMIT`.

## 2. What is pinned

- **Rust toolchain:** `rust-toolchain.toml` → 1.100.1, minimal profile with clippy/rustfmt; CI installs the same version explicitly.
- **Exact crate versions:** every direct dependency uses `=x.y.z` in the workspace manifests.
- **Gradle Wrapper:** distribution URL pinned; the wrapper JAR's SHA-256 is asserted in CI before any build.
- **AGP/Kotlin:** `com.android.* 9.5.3`, Kotlin Compose plugin `2.2.10`, `compileSdk/targetSdk 36`, `ndkVersion 28.2.13676358`, CMake `3.22.1`.
- **AndroidX/Compose coordinates:** fixed versions (Compose via BOM `2026.06.00`).
- **GitHub Actions:** every action pinned to a full commit SHA with a version comment.
- **Native build script:** `scripts/build-android-native.sh` requires `cargo-ndk` `4.1.2` (`--locked` install hint in the script).
- **Tauri CLI (desktop CI):** `@tauri-apps/cli@2.13.0`.

## 3. Checksums and signatures

| Artifact class | Integrity control |
|---|---|
| Android APKs | CI computes SHA-256 at build time; the update manifest pins filename + size + digest per ABI; publish workflow re-verifies after download and writes `SHA256SUMS`; the in-app updater verifies digest **and** signing certificate before hand-off |
| Desktop packages | CI writes `SHA256SUMS-<OS>-<ARCH>.txt` covering Nightly/Stable outputs and uploads it beside the packages |
| Local/test builds | `scripts/release-checksums.sh generate <dir>` / `verify <dir>` reproduces the same procedure |
| Gradle wrapper | SHA-256 asserted on every CI run |
| Windows installers | Authenticode-signed (SHA-256, RFC 3161 timestamp) and verified with `signtool` in CI |
| Linux packages | GPG detach-signed with the published Nexora key; `.asc` uploaded next to the packages |

### User verification

```bash
# Android or desktop downloads
sha256sum --check SHA256SUMS            # or: scripts/release-checksums.sh verify <dir>
gpg --verify Nexora-....deb.asc Nexora-....deb   # Linux packages
```

Cross-check the APK digest against the update manifest (`Nexora-*-Update.json`) — the in-app updater performs the same comparison plus a signer check.

## 4. Traceability

- Every published Android release records the exact build commit in release notes; publish refuses stale or mismatched workflow runs (`head_sha` must equal the target ref).
- Desktop artifacts carry `BUILD-INFO` with the commit.
- Tags: `nightly` (rolling, moves with `main`), `stable` (immutable `vX.Y.Z` semantics; moving them is a deliberate API call in the publish workflow).
- Workflow permissions are least-privilege; publishing is the only workflow with `contents: write`.

## 5. Reproducibility status (honest scope)

**Covered today:**

- Deterministic inputs: pinned toolchains, exact direct-dependency versions, pinned wrapper/actions/SDK/NDK versions.
- Full input→output traceability (commit recorded with every artifact set).
- Post-hoc integrity: complete checksum sets on both platforms, plus signatures for Windows/Linux/APKs.
- **Bit-for-bit experiment (recorded):** the `Reproducible Build Checks` workflow
  (`.github/workflows/reproducible-ci.yml`) builds `nexora-core` release artifacts
  twice from clean target dirs with `--remap-path-prefix` for both the source tree
  and each target dir, then compares content hashes. Result on the validated run:
  **58/58 release artifacts identical**, `git archive` byte-identical across runs,
  and `scripts/release-checksums.sh` generation deterministic and verifying. The
  workflow re-runs this experiment on every change to `crates/**`, the checksum
  script or itself. Builds use `--locked`, so the committed `Cargo.lock` files
  (root workspace and `apps/desktop/src-tauri`, seeded by the `Cargo Lockfile`
  workflow) are the resolution input contract.
- **Committed dependency locks:** both `Cargo.lock` files are checked in; CI
  fails if resolution would change them (closes security-review F-1's
  reproducibility half).

**Not covered today (open gaps):**

1. **No Gradle dependency verification metadata** (checksums for resolved Maven artifacts) — security-review F-2.
2. **Independent-rebuilder identity is not claimed.** The bit-for-bit result above covers *same CI environment, two clean builds*. APK signing (v2/v3 signing block), Authenticode timestamps, GPG signatures, bundler timestamps and toolchain micro-versions still mean two *independent* rebuilders will not hash identically. The guarantee offered is: *same inputs, verified outputs, traceable origin, and identical bytes for CI-produced Rust artifacts*.
3. Desktop CI runs on manual dispatch only; Nightly Android builds are the automated path.

**Follow-up order:** enable Gradle `dependencyVerification` → evaluate `SOURCE_DATE_EPOCH`/reproducible-archive flags for DEB/AppImage.

## 6. Cutting a release (checklist)

1. CI green on the exact commit (Rust, Android, Desktop as applicable).
2. Generate/verify checksums (`SHA256SUMS` present for every artifact set).
3. Signatures present where required (APK signer matches previous channel; Windows Authenticode; Linux GPG).
4. Release notes contain the source commit and link the matching tag.
5. Update manifest entries re-verified after upload (publish workflow enforces this).
6. Website download links resolve to the release assets and match the manifest digests.
7. Record any deviation in this document with a date.

## 7. Related documents

- [android-distribution.md](android-distribution.md) — Android channels and in-app updater verification.
- [security-review.md](security-review.md) — supply-chain findings F-1/F-2.
- [license-audit.md](license-audit.md) — dependency license obligations.
