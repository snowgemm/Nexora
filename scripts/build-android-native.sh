#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "cargo-ndk is required. Install it with: cargo install cargo-ndk --version 4.1.2 --locked" >&2
  exit 1
fi

if ! command -v cargo >/dev/null 2>&1; then
  echo "Rust/Cargo is required." >&2
  exit 1
fi

cargo ndk \
  --platform 23 \
  -t arm64-v8a \
  -t x86_64 \
  -o apps/android/app/src/main/jniLibs \
  build --release --package nexora-android-ffi
