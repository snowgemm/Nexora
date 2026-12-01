# Desktop packaging

## Distribution channels

Nexora Desktop builds Nightly and Stable packages:

| Channel | Product | Application identifier | Version |
| --- | --- | --- | --- |
| Nightly | Nexora Nightly | com.snowgemm.nexora | 0.1.0-nightly.<run> |
| Stable | Nexora | com.snowgemm.nexora | Version from tag |

Both channels share the same application identifier and cannot be installed side by side. Nightly follows main; Stable is published only from vX.Y.Z tags.

## Supported build matrix

| OS | Architecture | Nightly | Stable |
| --- | --- | --- | --- |
| Windows | x64 | NSIS setup EXE | NSIS setup EXE |
| Windows | ARM64 | NSIS setup EXE | NSIS setup EXE |
| Linux | x64 | DEB and AppImage | DEB and AppImage |
| Linux | ARM64 | DEB and AppImage | DEB and AppImage |

Native GitHub-hosted runners build each architecture. Linux outputs are copied immediately after each channel build so the Stable build cannot overwrite Nightly outputs. Each channel, OS and architecture is uploaded as a separate artifact.

## Signing

Windows NSIS installers use the configured PKCS#12 Authenticode certificate and are verified with SignTool. The current certificate is self-signed, so Windows may still show a trust or SmartScreen warning on other machines. Linux DEB and AppImage packages receive detached GPG signatures; the public verification key is included in Releases.

The Windows signing secret must contain the Base64-encoded bytes of the PFX file with its matching password. The workflow rejects invalid or non-PKCS#12 data instead of publishing unsigned EXEs.

## Updater boundary

Desktop currently distributes direct installers only. Tauri's in-app updater requires its own dedicated public/private signing key pair and signed updater artifacts. The Windows Authenticode certificate and Linux GPG key cannot replace it. Auto-update remains disabled until the private updater key is stored as a GitHub Actions secret and the public key is embedded in Tauri configuration.

The desktop app remains a pre-alpha shell connected to Rust Core backup and restore operations. It does not yet launch or manage Minecraft installations.