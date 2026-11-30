# Desktop packaging

## Current scope

The Tauri 2 desktop app is connected to the shared Rust Core for local backup workflows. Users can create a portable ZIP archive, verify its manifest and SHA-256 file digests, preview a restore, and restore into a new destination folder. Java/Bedrock installation discovery, authentication, runtime management, content providers and Minecraft launch are not implemented.

Filesystem work runs on Tauri's blocking worker pool. Restore requires a successful preview and a destination that does not already exist; the core rechecks the destination before writing.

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
- Linux build: WebKitGTK 4.1, GTK, OpenSSL, AppIndicator, librsvg, xdo and build tools. At runtime, file dialogs use XDG Desktop Portal; provide a desktop portal backend and Zenity.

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

The Linux CI job retries up to two additional times only when Tauri reports a
checksum mismatch while downloading its pinned GStreamer asset. SHA-256
verification remains enabled on every attempt; unrelated build failures stop
immediately.

## Signing and release status

- Android debug APK: signed with the local debug signing configuration and suitable for testing.
- Android release APK: generated unsigned. It must be signed with a protected release key before distribution.
- Windows NSIS and Linux packages: currently unsigned CI artifacts.
- No stable release, release signing, updater manifest, or code-signing secret is configured.
