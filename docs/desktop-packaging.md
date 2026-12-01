# Desktop packaging

## Distribution channels

Nexora Desktop is built as two separately installable channels:

| Channel | Product name | Application identifier | Version |
| --- | --- | --- | --- |
| Beta | Nexora Beta | `com.snowgemm.nexora.beta` | `0.1.0-beta.1` |
| Stable | Nexora | `com.snowgemm.nexora` | `0.1.0` |

Beta and Stable use different application identifiers, so both can be installed side by side. Beta is a prerelease build for testing; Stable is the normal release channel. Both are currently unsigned CI packages. Windows code signing and Linux package signing are not configured.

## Supported build matrix

| OS | Architecture | Beta artifacts | Stable artifacts |
| --- | --- | --- | --- |
| Windows | x64 | NSIS setup `.exe` | NSIS setup `.exe` |
| Windows | ARM64 | NSIS setup `.exe` | NSIS setup `.exe` |
| Linux | x64 | `.deb` and `.AppImage` | `.deb` and `.AppImage` |
| Linux | ARM64 | `.deb` and `.AppImage` | `.deb` and `.AppImage` |

Each OS/architecture/channel is uploaded as a separate GitHub Actions artifact. Every build includes SHA-256 checksums and build metadata. The artifacts are temporary CI downloads retained for 14 days; they are not GitHub Releases.

## Build implementation

The workflow uses native GitHub-hosted runners for each architecture:

- Windows x64: `windows-latest`
- Windows ARM64: `windows-11-arm`
- Linux x64: `ubuntu-22.04`
- Linux ARM64: `ubuntu-22.04-arm`

The ARM64 hosted runners are available for public repositories. Native builds avoid claiming that an x64 package is an ARM64 build. Linux packages use Ubuntu 22.04 as the baseline to keep the glibc compatibility floor conservative.

Tauri's `--config` merge feature supplies the Beta product name, version and application identifier without changing the Stable configuration. See the [Tauri configuration documentation](https://v2.tauri.app/develop/configuration-files/).

## Requirements

- Rust 1.100.1 (pinned by the repository).
- Node.js 24 and npm.
- Tauri CLI 2.13.0.
- Windows: Microsoft C++ Build Tools and WebView2.
- Linux: WebKitGTK 4.1, GTK, OpenSSL, AppIndicator, librsvg, xdo and build tools. At runtime, file dialogs use XDG Desktop Portal; provide a desktop portal backend and Zenity.

## Local commands

From `apps/desktop/src-tauri`:

    npm install --global @tauri-apps/cli@2.13.0
    tauri icon ../app-icon.svg
    cargo fmt --all -- --check
    cargo test --all-targets

Stable Windows:

    tauri build --bundles nsis

Beta Windows:

    tauri build --bundles nsis --config '{"productName":"Nexora Beta","version":"0.1.0-beta.1","identifier":"com.snowgemm.nexora.beta"}'

Stable Linux:

    tauri build --bundles deb,appimage

Beta Linux:

    tauri build --bundles deb,appimage --config '{"productName":"Nexora Beta","version":"0.1.0-beta.1","identifier":"com.snowgemm.nexora.beta"}'

The Linux CI job retries only Tauri's pinned GStreamer asset checksum mismatch. SHA-256 verification remains enabled on every attempt; unrelated failures stop immediately.

## Release status

- Windows NSIS and Linux DEB/AppImage packages are generated independently for Beta and Stable.
- x64 and ARM64 packages are built on native runners and uploaded separately.
- CI artifacts are unsigned. Windows Authenticode signing, Linux repository/package signing, updater metadata and public Stable/Beta GitHub Releases are not configured.
- The desktop app is still a pre-alpha shell and does not yet launch or manage Minecraft installations.
