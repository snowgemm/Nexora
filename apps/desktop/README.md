# Nexora Desktop

This directory contains the initial Tauri 2 desktop shell. The current UI is a foundation/status screen; it does not yet manage installations, launch Minecraft, or invoke the shared Rust core.

## Local build

Requirements:

- Rust 1.100.1 (pinned by the repository).
- Node.js 24 and npm.
- Tauri v2 system prerequisites for the host OS.
- Tauri CLI 2.13.0.

Install the CLI:

    npm install --global @tauri-apps/cli@2.13.0

From src-tauri:

    tauri icon ../app-icon.svg
    cargo fmt --all -- --check
    cargo test --all-targets

Windows installer:

    tauri build --bundles nsis

Linux packages (Debian/Ubuntu host):

    tauri build --bundles deb,appimage

The GitHub Actions workflow performs the same builds and uploads their artifacts. The Windows setup EXE, Linux DEB and AppImage are unsigned CI outputs, not stable releases.
