# Nexora Desktop

Nexora Desktop is a Tauri 2 application connected to the shared Rust Core for local backup operations.

## Current functionality

- Create a portable Nexora ZIP backup from a user-selected folder.
- Verify the backup manifest, file entries, sizes and SHA-256 digests.
- Preview restore into a new folder and explicitly confirm the operation.
- Run filesystem-intensive work on a blocking worker so the UI event loop remains responsive.
- Refuse existing restore destinations; no existing files are overwritten.
- Browse, create, edit and remove installation profiles in the local SQLite registry. The registry stores metadata only; profile locations are opaque references that are never opened, and deleting a profile deletes only its registry row.

Java/Bedrock installation discovery, account authentication, runtime management and game launch are not implemented yet. The desktop backup workflow is not a Minecraft launcher runtime.

## Local build

Requirements:

- Rust 1.100.1 (pinned by the repository).
- Node.js 24 and npm.
- Tauri v2 system prerequisites for the host OS. Linux runtime dialogs use XDG Desktop Portal and require a portal backend plus Zenity.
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
