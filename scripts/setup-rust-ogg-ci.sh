#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CRATE="$ROOT/native/ogg-integrity"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set Android SDK path}}"
NDK_VERSION="$(cat "$CRATE/android-ndk.version")"
TOOLCHAIN="$(sed -n 's/^channel = "\(.*\)"$/\1/p' "$CRATE/rust-toolchain.toml")"
rustup toolchain install "$TOOLCHAIN" --profile minimal --target armv7-linux-androideabi,aarch64-linux-android,x86_64-linux-android
# Fetch only Cargo.lock-pinned minimal JNI bindings; actual builds remain offline.
rustup run "$TOOLCHAIN" cargo fetch --locked --manifest-path "$CRATE/Cargo.toml"
if [ ! -d "$SDK/ndk/$NDK_VERSION/toolchains/llvm/prebuilt" ]; then
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null || true
  "$SDK/cmdline-tools/latest/bin/sdkmanager" "ndk;$NDK_VERSION"
fi
