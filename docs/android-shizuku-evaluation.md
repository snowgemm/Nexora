# Optional Shizuku Evaluation

**Status:** evaluation complete; conclusion — **no Shizuku integration now**. Shizuku remains outside the Storage provider design and outside Nexora's launch, install and content pipelines.  
**Scope of this evaluation:** legitimate device-level operations that do **not** access another application's protected app-specific data.  
**Reviewed:** 2026-12-21. Background: [android-storage-providers.md](android-storage-providers.md) §3.

## 1. What Shizuku is

Shizuku exposes Android's privileged ADB/shell APIs to ordinary apps through a user-started privileged service (ADB wireless debugging or a root daemon). Technically it can do far more than SAF — including reading any app's `Android/data` directory, silent package installs, and appops changes. That power is exactly why Nexora scopes this evaluation narrowly.

## 2. Operations considered

| Candidate operation | Why it was considered | Verdict |
|---|---|---|
| Read Minecraft's `Android/data` worlds directly | Avoids the `.mcworld` export step | **Rejected.** Another app's protected app-specific storage is out of scope regardless of the mechanism; the sandbox is a privacy boundary (see storage-providers §3). |
| Broad shared-storage file management | SAF picker friction on some devices | **Not needed.** SAF covers every user-selected location Nexora supports; `MANAGE_EXTERNAL_STORAGE` is evaluated separately and also does not unlock other apps' private data. |
| Silent/confirmed package installs without the system dialog | Fewer taps for split-APK installs | **Rejected.** Roadmap requires package installation to remain OS-controlled; the PackageInstaller hand-off with system confirmation is the supported path. |
| Persist/repair SAF grants after revocation | Recover from revoked grants | **Not needed.** Persistable grants are restored by re-picking the folder; automating grant repair would undermine the explicit user choice. |
| Query package/installer metadata | Provenance display | **Not needed.** `PackageManager` already exposes install source and signer metadata in-app. |
| Managing Nexora's own external files (`getExternalFilesDir`) | Some devices restrict SAF there | **Not needed.** App-specific external storage is directly accessible without any provider or Shizuku. |
| Backup/restore of Nexora's own settings | Local recovery | **Not needed.** App-private storage plus the existing export flow suffice; no privileged access required. |

## 3. Conclusion

No operation on Nexora's current or planned Android roadmap requires Shizuku. Every legitimate need is met by SAF, app-specific storage, `PackageManager`, or the OS-controlled PackageInstaller flow. Integrating Shizuku today would add a privileged third-party dependency, a Play-policy risk and a user-trust burden for zero functional gain.

Therefore:

1. Shizuku is **not** part of the Storage provider architecture and will not appear in provider capability matrices as a storage backend.
2. Shizuku will not be requested, prompted, or linked from setup/onboarding flows.
3. Any future proposal must pass all of the following gates before re-evaluation:
   - the operation benefits Nexora's own data or genuinely device-level management only;
   - it never reads or modifies another application's protected app-specific storage;
   - it never bypasses OS confirmation for installs, permissions or entitlement;
   - it is strictly optional, degrades gracefully when absent, and is disclosed with explicit consent;
   - it is compatible with Google Play policy for the distributed build (or confined to non-Play distributions with clear labeling).
4. Re-evaluation is recorded as a dated update to this document; silence does not equal approval.

## 4. References

- [Android Storage Provider Architecture](android-storage-providers.md) — provider matrix and SAF/All-files boundaries.
- [Android Bedrock in-process runtime](android-bedrock-runtime.md) §5 — supported world migration without privileged access.
- Shizuku project: https://github.com/RikkaApps/Shizuku (referenced for API understanding only; no integration planned).
