# Desktop packaging

## Current scope

The desktop app is an initial Tauri 2 shell used to verify Windows and Linux builds. The UI is static and does not yet connect to the shared Rust application API, Java/Bedrock providers, authentication, installation discovery, or Minecraft launch.

## Build outputs

| Runner | Artifact | Format |
| --- | --- | --- |
| Windows x64 | Nexora setup | NSIS installer .exe |
| Ubuntu 22.04 x64 | Nexora package | Debian .deb |
| Ubuntu 22.04 x64 | Nexora portable package | .AppImage |

The workflow also uploads SHA-256 checksum files. Build artifacts are unsigned CI outputs, not stable releases.

## Requirements

- Rust 1.100.1 (pinned by the repository).
- Node.js 24 and npm.
- Tauri CLI 2.13.0.
- Windows: Microsoft C++ Build Tools and WebView2.
- Linux: WebKitGTK 4.1, GTK, OpenSSL, AppIndicator, librsvg, xdo and build tools.

The Linux package job uses Ubuntu 22.04 as the baseline. Build AppImages on the oldest intended supported system with WebKitGTK 4.1; a newer build host can raise the glibc compatibility floor.

## Local commands

From `apps/desktop/src-tauri`:

    npm install --global @tauri-apps/cli@2.13.0
    tauri icon ../app-icon.svg
    cargo fmt --all -- --check
    cargo test --all-targets

Windows:

    tauri build --bundles nsis

Linux (Debian/Ubuntu with the Tauri system dependencies installed):

    tauri build --bundles deb,appimage

## Signing and release status

- Android debug APK: signed with the local debug signing configuration and suitable for testing.
- Android release APK: generated unsigned. It must be signed with a protected release key before distribution.
- Windows NSIS and Linux packages: currently unsigned CI artifacts.
- No stable release, release signing, updater manifest, or code-signing secret is configured.
