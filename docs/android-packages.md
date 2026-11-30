# Android APK Inspection Contract

**Status:** initial single-APK inspection is implemented. Split-set validation, harmless-fixture device testing, and package-install hand-off are not implemented.

## Scope

The user selects one APK through the Android system document picker. Nexora:

1. Copies the document into a private cache workspace with a 1 GiB input cap and streaming cancellation checks.
2. Uses Android `PackageManager.getPackageArchiveInfo` to parse package name, label, version code/name, and SDK metadata.
3. Enumerates ZIP central-directory entry names to identify native `lib/<abi>/*.so` entries. It does not extract archive contents.
4. Compares the ABIs found in this APK with `Build.SUPPORTED_ABIS` on the current device.
5. Calculates the APK file's SHA-256 digest and reads signer-certificate fingerprints from PackageManager metadata.
6. On Android API 36+, calls `PackageManager.getVerifiedSigningInfo` with APK Signature Scheme v2 as the minimum accepted scheme. On earlier Android versions, it explicitly reports that cryptographic verification is unavailable through this path.

All file work runs on `Dispatchers.IO`. The staged file is removed in a `finally` block.

## Interpretation and limits

- A package parser result is metadata, not a safety assessment.
- A signer-certificate fingerprint identifies certificate bytes; by itself it does not establish publisher identity, source authenticity, licensing, or trust.
- Android API 36+ verification reports whether the platform verification API accepted the file at the requested minimum signing scheme. It is not a malware scan.
- On Android versions below API 36, the inspector displays signer-certificate metadata only. It does not label that metadata as a successful signature verification.
- Native ABI detection covers the selected APK only. A device mismatch can mean that a separate ABI split is required; it is not conclusive for a split package.
- This implementation inspects one APK at a time. It does not validate package/version/signature consistency across a base APK and split APKs.
- No package is installed, replaced, launched, or redistributed by the inspector.

## Resource limits

- Single input file: at most 1 GiB.
- ZIP central-directory entries inspected: at most 100,000.
- Archive files are not extracted.
- Hashing and ZIP enumeration check the Android cancellation signal.
- The inspector stores the temporary document only under the app's private cache directory and deletes it after the operation.

## Follow-up validation

- Add harmless APK fixtures with distinct package metadata, signing schemes, and ABI directories.
- Run on Android 10/11+ and API 36+ devices/emulators.
- Implement multi-document selection and cross-file validation for base/split packages.
- Only after split validation is tested should a separate installation flow be designed around Android PackageInstaller and its required system confirmation.
