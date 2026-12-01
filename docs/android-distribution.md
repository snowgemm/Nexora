# Android distribution channels

Nexora Android CI produces two install channels. Each channel is split into one APK per supported CPU ABI.

| Channel | Application ID | Version name | Use |
| --- | --- | --- | --- |
| Stable | `com.snowgemm.nexora` | `0.1.0` | Normal release installs and updates |
| Beta | `com.snowgemm.nexora.beta` | `0.1.0-beta` | Preview testing; installs alongside Stable |

Both channels use the same private Android signing key. Keep that key and its passwords private and back them up securely. Replacing the key would prevent normal in-place updates for already-installed builds signed with the old certificate.

## APK downloads

Each workflow run uploads these files as separate GitHub Actions artifacts:

- `Nexora-Beta-arm64-v8a.apk`
- `Nexora-Beta-x86_64.apk`
- `Nexora-Stable-arm64-v8a.apk`
- `Nexora-Stable-x86_64.apk`
- `SHA256SUMS`

Choose exactly one APK for the device architecture. Most modern Android phones use `arm64-v8a`; `x86_64` is intended primarily for compatible x86-64 devices and emulators. An APK contains only its selected ABI's Nexora JNI library. There is no universal APK in this split distribution.

GitHub Actions artifacts currently have a seven-day retention period. These CI artifacts are not permanent GitHub Releases.

## Build locally

From `apps/android`, after building the JNI libraries from the repository root:

```bash
./gradlew :app:assembleBetaRelease :app:assembleStableRelease
```

Gradle creates the Beta and Stable variants under `app/build/outputs/apk/<flavor>/release/`, with separate APKs for the configured ABIs.

## Verification enforced by CI

CI checks that there are exactly four APKs, each contains exactly one of the expected JNI ABIs, package IDs and version suffixes match their channel, Android APK signature verification passes, and all four builds use the same signing-certificate SHA-256 fingerprint. The checksum file is generated from the final, renamed APK files.
