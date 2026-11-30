# Android APK and Split-Set Preflight Contract

**Status:** single-APK inspection, initial multi-APK consistency preflight and narrow Android Bedrock package detection are implemented. Device/emulator fixture validation and PackageInstaller hand-off remain pending.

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
- No package is installed, replaced, launched or redistributed by this feature. Android PackageInstaller remains the final platform authority and requires its normal system confirmation where applicable.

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
- Compare candidate sets against Android PackageInstaller outcomes using harmless test applications.
- Add full split dependency and required-type validation only after its manifest semantics are covered by fixtures.
- Design a separate PackageInstaller flow with explicit user confirmation after the preflight is validated.

## Official Android references

- [PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller): split package sessions require one base APK, unique split names, and consistent package name, version code and signing certificates.
- [SigningInfo](https://developer.android.com/reference/android/content/pm/SigningInfo): current signer information and signing certificate rotation history.
- [Intent](https://developer.android.com/reference/android/content/Intent#EXTRA_ALLOW_MULTIPLE): multi-document selection through `EXTRA_ALLOW_MULTIPLE` and `ClipData`.
- [PackageManager](https://developer.android.com/reference/android/content/pm/PackageManager#getPackageArchiveInfo(java.lang.String,int)): parsing metadata from a selected APK archive.
- [Android package visibility](https://developer.android.com/training/package-visibility/declaring): targeted `<queries>` declarations for packages that the app needs to inspect.
- [PackageManager.getLaunchIntentForPackage](https://developer.android.com/reference/android/content/pm/PackageManager#getLaunchIntentForPackage(java.lang.String)): resolves a package's front-door activity and returns `null` when no launchable activity is available.
- [Minecraft on Google Play](https://play.google.com/store/apps/details?id=com.mojang.minecraftpe): current Android package identifier used by the initial Bedrock detector.
