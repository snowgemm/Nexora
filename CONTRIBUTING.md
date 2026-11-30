# Contributing

Nexora is pre-alpha. APIs, file formats and UI flows may change while platform boundaries are being validated.

## Development requirements

- Rust 1.100.1 for local and Android builds (selected by `rust-toolchain.toml`).
- Rust 1.89.0 minimum supported Rust version (MSRV), declared in `Cargo.toml` and tested in Rust CI.
- JDK 17.
- Android SDK Platform 36 and Build Tools 36.0.0.
- Android NDK 28.2.13676358.
- `cargo-ndk` 4.1.2 for Android native builds.
- Gradle 9.6.0 through the committed Gradle Wrapper.

## Rust checks

Run from the repository root:

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
```

## Android checks

Build the JNI libraries first:

```bash
cargo install cargo-ndk --version 4.1.2 --locked
rustup target add --toolchain 1.100.1 aarch64-linux-android x86_64-linux-android
bash scripts/build-android-native.sh
```

Then run from `apps/android`:

```bash
./gradlew \
  :saf:testDebugUnitTest \
  :app:testDebugUnitTest \
  :saf:lintDebug \
  :saf:lintRelease \
  :app:lintDebug \
  :app:lintRelease \
  :app:assembleDebug \
  :app:assembleRelease
```

On Windows, use `gradlew.bat` with the same tasks.

## Repository rules

- Keep platform-specific behavior in the appropriate adapter; do not pass SAF `content://` URIs into path-based Rust APIs.
- Do not commit generated JNI libraries, APKs, signing keys, local SDK paths, Minecraft game binaries or bundled game assets.
- Keep Android storage grants scoped to the operation's actual read/write needs.
- Add tests for parsing, path validation, resource limits, permission handling and error paths.
- Update architecture/contract/roadmap documentation when implementation status changes.
- Pin GitHub Actions to full commit SHAs and keep workflow permissions at the least privilege needed.
- Do not describe CI compilation as proof of successful execution on a physical Android device.
