# Android distribution

Nexora Android CI builds Nightly and Stable, each split into one APK per supported CPU ABI.

| Channel | Application ID | Version | Purpose |
| --- | --- | --- | --- |
| Nightly | com.snowgemm.nexora | 0.1.0-nightly.<run> | Rolling builds from main |
| Stable | com.snowgemm.nexora | Version from tag | Normal release channel |

Both variants use the same application ID and private Android signing key. They update the same installed app and cannot coexist side by side. Keep the signing key and passwords private and backed up; replacing the key prevents in-place updates for builds signed by the old certificate.

## Release downloads

The rolling GitHub Releases contain these direct APK files:

- Nexora-Nightly-arm64-v8a.apk
- Nexora-Nightly-x86_64.apk
- Nexora-Stable-arm64-v8a.apk
- Nexora-Stable-x86_64.apk

Nightly follows successful main builds. Stable is published from version tags such as v0.2.0. The releases also include per-channel update manifests and SHA-256 checksums. Choose the APK matching the device ABI. Most modern Android phones use arm64-v8a; x86_64 is primarily for compatible devices and emulators.

Android Stable exposes the Receive Nightly Updates switch in the Settings section. The updater checks the selected channel on startup and on manual request, selects the device ABI, validates the release manifest and download URL, limits package size, verifies SHA-256 and checks the APK package identity and signer against the installed app. Android Package Installer performs final installation and requires user confirmation. Nexora does not silently install packages.

## Build locally

From apps/android, after building JNI libraries from the repository root:

```bash
./gradlew :app:assembleNightlyRelease :app:assembleStableRelease
```

Gradle creates Nightly and Stable variants under app/build/outputs/apk/<flavor>/release/, with separate APKs for the configured ABIs.

## Verification enforced by CI

CI verifies exactly four APKs, each with one expected JNI ABI; both flavors use the same application ID and signing certificate; and version names match their channel. Update manifests bind each ABI APK filename, size and SHA-256 digest to its GitHub Release download URL.