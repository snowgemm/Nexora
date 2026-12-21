# Official-Source and Entitlement Policy

**Status:** policy definition. This document defines what Nexora treats as an official game source, what it will and will not claim about entitlement, and how those rules are verified. It satisfies the roadmap items "Define and verify the official-source/entitlement policy" and the entitlement half of the runtime gates in [android-bedrock-runtime.md](android-bedrock-runtime.md).

**Last reviewed:** 2026-12-21.

## 1. Definitions

- **Official source** — a Minecraft installation obtained through the platform's own distribution channel: Google Play (`com.mojang.minecraftpe` on Android), Microsoft Store/GDK (Windows). On Android the installed base/split APK set resolved through `PackageManager` is the source; Nexora references it in place.
- **Entitlement** — the game's own decision that the current user may play, performed by the game's unmodified licensing/authentication code against the platform's services.
- **Provenance** — metadata Android or Windows records about how a package arrived (installing package, install time, signer certificate). Provenance is descriptive history, not ownership evidence.
- **Source integrity** — evidence that the bits Nexora resolves are the platform-installed, platform-signed package (path sanity, size, package ID, signer certificate digest recorded by the platform).

## 2. What Nexora verifies, and what it does not

| Question | Nexora's answer |
|---|---|
| Is this the package the platform installed? | Verified: package ID, platform-recorded signer digest, installed paths resolved fresh at launch. |
| Who installed it and when? | Recorded as provenance only (e.g. `com.android.vending`), never shown as "licensed" or "purchased". |
| Did the user buy Minecraft? | **Not verified by Nexora.** Only Minecraft's own checks against Microsoft/Google services establish that, and Nexora does not replace, skip or shortcut them. |
| Are the bits unmodified relative to the store? | Best-effort: platform signature verification by Android at install time; Nexora compares recorded signer metadata across re-resolutions and treats changes as a source change requiring re-inspection. |
| Is a modified/replicated APK acceptable? | No. Sources outside the platform distribution channels are out of scope for entitlement claims and must be labeled unsupported. |

**Invariant:** package name, installer metadata, certificate hashes, file sizes and any Nexora-held record are *never* sufficient to render a "verified purchase", "license verified" or equivalent claim. If a UI string cannot be true when the user never bought the game, it must not ship.

## 3. Rules

1. **Never fake entitlement.** No constant-success `checkLicense()`, no no-op `buyGame()`, no replacement of the game's authentication flow, no disabled license checks, no patched entitlement code paths (see the LeviLauncher audit in [android-bedrock-runtime.md](android-bedrock-runtime.md) §4.1.1 for a pattern that must not be copied).
2. **Never modify the official source.** The installed package stays byte-identical; Nexora writes only inside its own instance roots.
3. **Never redistribute game files.** No APKs, native libraries, textures, sounds or assets in Nexora releases, updates, CI artifacts or website.
4. **Reference in place.** Launch resolves the installed package fresh every time; system paths are not persisted as durable metadata.
5. **Hosted runtime passes through.** When Nexora hosts the game in its own Activity, the original game code performs its normal ownership/authentication path. A hosted session counts as successful only when the game reaches its own ready state without modified license behavior.
6. **Separate provenance from claims.** Provenance appears in diagnostics/details views with the label "installer recorded by Android (provenance only)".
7. **Fail visibly.** If the game's own entitlement path fails (no license, network refusal, region rules), Nexora reports the game's outcome and offers no workaround that bypasses it.
8. **Windows parity.** Microsoft Store/GDK detection and activation follow the same rule: presence and activation data are source detection, never purchase proof.

## 4. Verification plan

| Rule | Verification | Status |
|---|---|---|
| 1–2, 5 | Code review gate: no license-method overrides; runtime host contains no entitlement patches. Enforced by review checklist in this document and by the Milestone C gate requiring an unmodified entitlement path on a licensed build. | Defined; runtime gate pending physical ARM64 device |
| 3 | CI/release review: artifact contents contain no Mojang/Microsoft game files; updater only serves GitHub release assets ([UpdateEndpointPolicy](../apps/android/app/src/main/java/com/snowgemm/nexora/updates/UpdateEndpointPolicy.kt)) | Active in CI review |
| 4 | Unit tests assert installed-source inspection creates no APK copies (Milestone B tests) | Active |
| 6 | UI string audit: no "verified/licensed/purchased" wording attached to installer metadata | Active (reviewed with this document) |
| 7 | Manual test matrix: unlicensed/removed-license device states must show the game's own failure | Pending device testing |
| 8 | Windows provider tests when Windows discovery lands | Pending Phase 4 completion |

## 5. UI copy rules

Allowed: "Installed from Google Play (recorded by Android)", "Official package com.mojang.minecraftpe", "Signer certificate matches the previous inspection".

Forbidden: "License verified", "Purchase confirmed", "Ownership proven", "Fully licensed" — unless a future mechanism actually performs an entitlement check through the platform's official API, which does not currently exist in Nexora.

## 6. Review cadence

- Re-review whenever a new launch path, provider or hosted-runtime milestone is added.
- Re-review whenever Minecraft or the platform changes installer/signature/entitlement behavior.
- Findings are recorded in this file with dates; open gaps stay visible rather than being ticked away.

## 7. References

- [Android Bedrock in-process runtime](android-bedrock-runtime.md) — §4.1.1 entitlement boundary from the source audit.
- [Research: phase 1 findings](research/phase-1-findings.md) — source-neutral, inspection-first Android package workflow.
- [Android distribution](android-distribution.md) — update manifest, SHA-256 and signer checks for Nexora's own updater.
- Android [PackageManager.getInstallSourceInfo](https://developer.android.com/reference/android/content/pm/PackageManager#getInstallSourceInfo(java.lang.String)) — installer provenance API.
