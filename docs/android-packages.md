# Android APK and Split-Set Preflight Contract

**Status:** single-APK inspection, multi-APK consistency preflight, Android PackageInstaller hand-off and narrow Bedrock package detection are implemented. Device/emulator fixture validation remains pending.

## Installed Bedrock package detection

The Android app checks only the official Minecraft Bedrock package ID `com.mojang.minecraftpe`. The application manifest declares that one package inside `<queries>`, as required for targeted package visibility on Android 11+; it does not request `QUERY_ALL_PACKAGES`. The detector reports package name, version name and version code. A matching package ID does not establish publisher identity, Google Play purchase entitlement, install provenance, integrity or safety. It does not read the game's private files or launch the app automatically. When the detected package exposes a front-door activity, the UI offers an explicit **Open Minecraft** action using `PackageManager.getLaunchIntentForPackage`; the activity starts only after the user taps that button. If Android returns no launch intent or blocks the start, Nexora shows an error rather than guessing an activity component. Preview and alternate package IDs are not currently detected.

## Scope

The user selects one or more APK documents through Android's system document picker. Nexora supports up to 20 files, with a 1 GiB cap per APK and a 3 GiB total staging cap. Each selected document is copied to app-private staging and deleted in a `finally` block.

For each APK, Nexora:

1. Reads the binary `AndroidManifest.xml` root attributes using a bounded parser. The parser identifies package name, split name, `configForSplit` target and `isFeatureSplit` marker. It does not resolve resource references or extract APK contents.
2. Uses `PackageManager.getPackageArchiveInfo` for package identity, version code/name, label and SDK metadata.
3. Checks that the manifest package name agrees with PackageManager metadata.
4. Enumerates ZIP central-directory names to identify native `lib/<abi>/*.so` entries, without extracting them.
5. Calculates the APK SHA-256 digest.
6. Reads signer certificate fingerprints. For a single signer, the current certificate is the last entry in Android's signing-certificate history; for multiple signers, the complete current signer set is compared.
7. On API 36+, calls `PackageManager.getVerifiedSigningInfo` with APK Signature Scheme v2 as the minimum accepted scheme. On earlier Android versions, it reports certificate metadata only.

The set preflight checks:

- Exactly one APK with no manifest split name (the base).
- Unique non-null split names.
- Matching package name, version code and current signer set across files.
- No duplicate APK content.
- Configuration split targets that reference either `base` or a split in the selected set.
- Native ABIs present in the selected APKs and whether any match the current device.

## Interpretation and limits

- A green result means the selected files passed these consistency checks; it is not a guarantee of installability.
- Feature/configuration roles are shown only when their manifest marker is present. Unknown split roles are surfaced as warnings rather than guessed from filenames.
- The preflight does not fully evaluate split dependency graphs, required split types, delivery conditions, dynamic-feature rules or device feature requirements.
- A signer fingerprint identifies certificate bytes, not publisher identity, provenance, licensing or trust.
- Android API 36+ platform verification is not a malware scan. Older Android versions show metadata only.
- ## Android PackageInstaller hand-off

This is a system-package update path for an existing official Minecraft installation. It is separate from the in-process runtime path. The in-process runtime should reference an already-installed Minecraft package in place through Android's package APIs and keep only mutable instance game data under Nexora storage; it must not duplicate the entire APK set or install a second Android package. An optional imported-version workflow, if implemented later, must be explicit and show the additional storage requirement.

After preflight succeeds, Nexora requires the package ID to be exactly `com.mojang.minecraftpe`; other APKs remain inspection-only. It then streams the exact private staged files into one `PackageInstaller.Session` in full-install mode. The base APK is written first; additional feature/configuration APKs receive generated session entry names, so untrusted manifest split names are never treated as filesystem paths. The session is associated with the single package name and aggregate byte size already checked by preflight. Nexora rechecks staged file lengths while copying and abandons an uncommitted session on cancellation or failure.

On Android 8.0 and later, Nexora checks `PackageManager.canRequestPackageInstalls()`. When the source is not approved, the UI offers the app-specific `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` page. This permission is optional and can be revoked. The installer session is committed with an explicit mutable status callback on Android 12+ so PackageInstaller can deliver its confirmation intent and final status. The callback launches Android's own confirmation UI for `STATUS_PENDING_USER_ACTION`; final success, cancellation and failure are returned to Nexora's UI.

The installation hand-off is intentionally limited to the official Minecraft Bedrock Android package. Nexora does not provide generic installation for arbitrary APKs. It does not use root, Shizuku, device-owner privileges, shell package-manager commands or privileged install flags. It does not auto-approve the Android dialog, suppress system policy, or claim that preflight guarantees safety/installability. Android PackageInstaller remains the final platform authority. A green preflight is only a consistency result, never a malware or provenance verdict.

## Resource limits

- At most 20 selected APKs.
- At most 1 GiB per APK and 3 GiB total staged data.
- Binary manifest at most 4 MiB per APK.
- At most 100,000 ZIP central-directory entries per APK for ABI inspection.
- APK contents are not extracted.
- Copying, manifest parsing, ZIP enumeration and hashing run on `Dispatchers.IO` and check the cancellation signal.
- Temporary APK copies are stored only under app-private cache and deleted after success, failure or cancellation.

## Follow-up validation

- Test harmless signed APK fixtures containing base, feature and configuration splits on Android 10/11+ and API 36+ emulators/devices.
- Validate preflight behavior with harmless test APK fixtures on Android 10/11+ and API 36+ devices/emulators.
- Validate PackageInstaller success, user cancellation, signature conflict, incompatible ABI and insufficient-storage outcomes with the licensed Minecraft Bedrock package on a test device/emulator.
- Validate the install-source settings round trip and callback recovery after the Nexora activity is recreated.
- Add full split dependency and required-type validation only after its manifest semantics are covered by fixtures.
- Add device-level end-to-end regression tests for successful Minecraft updates, user cancellation, signer mismatch and recovery after activity recreation.

## Official Android references

- [PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller): split package sessions require one base APK, unique split names, and consistent package name, version code and signing certificates.
- [SigningInfo](https://developer.android.com/reference/android/content/pm/SigningInfo): current signer information and signing certificate rotation history.
- [Intent](https://developer.android.com/reference/android/content/Intent#EXTRA_ALLOW_MULTIPLE): multi-document selection through `EXTRA_ALLOW_MULTIPLE` and `ClipData`.
- [PackageManager](https://developer.android.com/reference/android/content/pm/PackageManager#getPackageArchiveInfo(java.lang.String,int)): parsing metadata from a selected APK archive.
- [Android package visibility](https://developer.android.com/training/package-visibility/declaring): targeted `<queries>` declarations for packages that the app needs to inspect.
- [PackageManager.getLaunchIntentForPackage](https://developer.android.com/reference/android/content/pm/PackageManager#getLaunchIntentForPackage(java.lang.String)): resolves a package's front-door activity and returns `null` when no launchable activity is available.
- [Minecraft on Google Play](https://play.google.com/store/apps/details?id=com.mojang.minecraftpe): current Android package identifier used by the initial Bedrock detector.
