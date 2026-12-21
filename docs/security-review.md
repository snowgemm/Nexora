# Security Review — Archive, Package and Authentication Flows

**Status:** static review of implemented surfaces. Findings are recorded with severity and follow-up; nothing is marked resolved without evidence. Physical-device and fuzzing evidence gaps are called out explicitly.  
**Reviewed:** 2026-12-21. Scope: `crates/nexora-core`, `crates/nexora-android-ffi`, Android package/updater/SAF code, desktop shell.

## 1. Method

Source review against the roadmap's security gates: archive extraction, APK inspection/install hand-off, update delivery, local registry persistence, and (not yet implemented) authentication. Test suites referenced below run in CI (`rust-ci`, `android-saf-ci`, `desktop-ci`).

## 2. Surface-by-surface assessment

### 2.1 ZIP inspection and extraction (nexora-core `archive.rs`)

Verified properties:

- Entry names are parsed through `SafeArchivePath`: absolute paths, `..` traversal, drive-letter and non-portable components are rejected before any write.
- Duplicate names, case-only collisions (Windows), file/child conflicts, overlapping entries and symlink entries are rejected; central-directory validation completes before extraction begins.
- Resource limits are explicit and enforced: compressed input, central-directory size, entry count, per-file expanded size, total expanded size. Defaults are documented in [core.md](core.md).
- Encrypted entries and ZIP64 are rejected rather than partially handled. Extraction writes into a staging directory beside the destination and promotes only on success; existing destinations are never merged.
- `unsafe_code = "forbid"` at workspace level; the extraction code contains no `unsafe`.

Residual risks:

- **R1 (low):** limits are caller-supplied; a caller that raises them inherits decompression-bomb exposure. Mitigation: platform adapters keep device-appropriate defaults; documented.
- **R2 (low):** the reader is a bounded first implementation (no ZIP64). Malformed archives that exploit parser bugs in the `zip` crate remain possible. Mitigation: dependency pinning (§4) plus planned fuzzing (§5 F-3).

### 2.2 Backup, verification and restore (`backup.rs`)

- Restore is limited to a new destination root; preview reports file conflicts and the UI requires explicit confirmation. Staging stays on the same filesystem; failure removes staging.
- SHA-256 verification detects corruption **relative to the in-archive manifest**. The manifest is not signed — integrity, not authenticity, is provided (documented in [core.md](core.md) and surfaced in UI copy). An attacker who can replace the archive can replace its manifest; users needing authenticity must verify the archive's own transport checksum (§2.5).
- No secrets are written into manifests; paths are portable-relative only.

### 2.3 SQLite registry and operations (`storage.rs`, desktop `registry.rs`)

- Application ID check rejects foreign databases; `user_version` migrations run in an exclusive transaction; newer unknown schemas are refused (no downgrade).
- `trusted_schema=off`, `foreign_keys=on`, 5 s busy timeout on every connection.
- All statement inputs use bound parameters; identifiers are static SQL. Text fields are length-validated against schema `CHECK` constraints. STRICT tables reject type drift.
- The desktop registry stores opaque `location_ref` values and never resolves them; profile deletion removes only the row. Commands run on the blocking worker behind a mutex; validation errors are plain strings without internal paths.
- Operation records have a transition state machine; terminal records cannot be restarted. Guidance against storing secrets in operation messages is documented (core.md) — enforced only by review, not by a runtime redactor (§5 F-4).

### 2.4 Android package inspection and install hand-off

- `ApkManifestParser` parses binary XML with bounded reads; `ApkSplitSetValidator` enforces base/feature/configuration roles, duplicate content and current-signer checks before an install session is created.
- Installation delegates to `PackageInstaller` with system confirmation. The app declares `REQUEST_INSTALL_PACKAGES` and checks `canRequestPackageInstalls()` per package, routing the user to the exact Android settings page when missing. Nexora never installs silently and never signs or modifies APKs.
- Signing-certificate fingerprints are reported as metadata; API 36+ verified-signing APIs are used where available, with explicit wording that older versions do not claim cryptographic verification.
- The installed-source inspector performs read-only, in-place inspection; unit tests assert no APK copy is created.

Residual risks:

- **R3 (medium, by design):** multi-select preflight "does not claim full installability" — Android remains the final authority. UI copy must keep that disclaimer visible (reviewed; present).

### 2.5 Update delivery (Android updater)

Strong controls already in place:

- `UpdateEndpointPolicy`: HTTPS-only, host allowlist (`api.github.com`, `github.com`, GitHub asset hosts), no userinfo/fragments, port 443 only, redirects re-validated, and an exact `/snowgemm/Nexora/releases/download/<tag>/<file>` path match for assets.
- Release manifests pin filename, size and SHA-256 per ABI; download size is capped; the downloaded APK's digest must match the manifest; package identity and signing certificate are compared with the installed app before handing off to PackageInstaller.
- CI generates `SHA256SUMS` and validates manifest entries against computed digests before publishing; publish workflow re-verifies after download.

Residual risks:

- **R4 (low):** the update manifest itself travels over TLS without a separate signature; GitHub account compromise is the trust root. Accepted for now; a signed manifest (minisign-style) is a candidate improvement (§5 F-5).

### 2.6 Desktop shell (Tauri)

- CSP is restrictive (`default-src 'self'`, `script-src 'self'`, `connect-src 'self' ipc:`), no remote content is loaded, and the UI ships no third-party scripts (website is dependency-free too).
- File paths come from user dialogs; restore destinations must be new directories; folder names pass `SafeArchivePath` validation.
- No update feed or remote command surface exists yet; when one is added it must inherit §2.5's endpoint-policy pattern.

### 2.7 Authentication flows

**Not implemented.** No account tokens, passwords or recovery codes exist in the codebase today. Policy when implemented: platform/brokered auth (Microsoft device code / OAuth PKCE), secrets in OS credential storage only, never in SQLite, logs, operation messages or diagnostics exports; scopes minimized to what launch requires. This is recorded as a design constraint in [architecture.md](architecture.md) goals (no mandatory hosted backend).

## 3. Findings

| ID | Severity | Finding | Status |
|---|---|---|---|
| F-1 | Medium | No `Cargo.lock` committed for either Rust workspace; CI resolves fresh transitive dependency versions per run, weakening build reproducibility and response speed for supply-chain incidents. | Open — commit lockfiles once generated with the pinned toolchain |
| F-2 | Medium | Gradle dependency verification (checksums/signatures for resolved artifacts) is not enabled; only the Gradle Wrapper JAR is SHA-256-pinned in CI. | Open — candidate: `dependencyVerification` metadata |
| F-3 | Low | ZIP and binary-XML parsers are untested by fuzzers; coverage relies on unit tests. | Open — add fuzz targets for `inspect_zip` and `ApkManifestParser` |
| F-4 | Low | "No secrets in operation messages/diagnostics" is a review convention, not an enforced redactor. | Open — add a bounded redaction pass when diagnostics export lands |
| F-5 | Low | Update manifest is TLS-protected but unsigned (§2.5 R4). | Open |
| F-6 | Info | Physical-device validation for runtime, SAF grant recovery and PackageInstaller hand-off is still pending; emulator evidence does not close those gates. | Open — tracked in roadmap Phase 1/3/7 |

## 4. Supply-chain posture (current)

- Rust dependencies are exact-pinned (`=x.y.z`) in workspace manifests; `unsafe_code` forbidden in core, `deny` with reviewed `allow` islands in the JNI adapter.
- Gradle dependencies use fixed versions (Compose BOM `2026.06.00`, fixed AndroidX coordinates); Gradle Wrapper distribution URL is pinned with a SHA-256 checked in CI.
- GitHub Actions are pinned to full commit SHAs with version comments; workflow permissions are minimal (`contents: read` for CI, `actions: read` + `contents: write` only for publishing).
- Website has no dependencies; desktop frontend has no npm runtime dependencies.

## 5. Follow-ups (ordered)

1. **F-1:** generate and commit `Cargo.lock` for the root and desktop workspaces with Rust 1.100.1.
2. **F-2:** add Gradle `dependencyVerification` for release builds.
3. **F-3:** fuzz `inspect_zip` (structure-only corpus) and the binary manifest parser.
4. Redaction pass for diagnostics export (pairs with the Phase 7 diagnostics item).
5. Optional signed update manifest (F-5).
6. Re-run this review when authentication lands and before the first public stable release; record results here with dates.

## 6. Related documents

- [core.md](core.md) — archive/backup/storage guarantees and limits.
- [android-saf.md](android-saf.md) — SAF staging, grants and rollback.
- [android-distribution.md](android-distribution.md) — release verification pipeline.
- [entitlement-policy.md](entitlement-policy.md) — official-source boundary.
