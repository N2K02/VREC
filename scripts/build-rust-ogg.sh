#!/usr/bin/env bash
# Compile only the app's Rust cdylib, using a pinned Android NDK linker.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CRATE="$ROOT/native/ogg-integrity"
SDK="$1"; OUTPUT="$2"; TARGET_DIR="$3"; shift 3
NDK_VERSION="$(cat "$CRATE/android-ndk.version")"
NDK="$SDK/ndk/$NDK_VERSION"
TOOLCHAIN="$(sed -n 's/^channel = "\(.*\)"$/\1/p' "$CRATE/rust-toolchain.toml")"
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) echo "Rust Android build requires Linux/macOS or an equivalent Linux CI workspace" >&2; exit 1 ;;
esac
BIN="$NDK/toolchains/llvm/prebuilt/$host/bin"
test -d "$BIN" || { echo "Install Android NDK $NDK_VERSION using sdkmanager." >&2; exit 1; }
command -v rustup >/dev/null || { echo "Install Rust via rustup (toolchain $TOOLCHAIN)." >&2; exit 1; }
mkdir -p "$OUTPUT" "$TARGET_DIR"
export CARGO_TARGET_DIR="$TARGET_DIR"
# Ignore inherited custom flags: preserve deterministic 16 KiB-compatible ELF
# alignment on all supported targets, independent of signing/ZIP packaging.
unset CARGO_ENCODED_RUSTFLAGS
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cd "$CRATE"
for abi in "$@"; do
  case "$abi" in
    arm64-v8a) target=aarch64-linux-android; clang=aarch64-linux-android26-clang ;;
    armeabi-v7a) target=armv7-linux-androideabi; clang=armv7a-linux-androideabi26-clang ;;
    x86_64) target=x86_64-linux-android; clang=x86_64-linux-android26-clang ;;
    *) echo "Unexpected Rust Android ABI $abi" >&2; exit 1 ;;
  esac
  linker_var="CARGO_TARGET_$(printf '%s' "$target" | tr 'a-z-' 'A-Z_')_LINKER"
  test -x "$BIN/$clang"
  mkdir -p "$OUTPUT/$abi"
  env "$linker_var=$BIN/$clang" rustup run "$TOOLCHAIN" cargo build --locked --offline --release --lib --target "$target"
  install -m 644 "$TARGET_DIR/$target/release/libvrec_ogg_integrity.so" "$OUTPUT/$abi/libvrec_ogg_integrity.so"
  "$BIN/llvm-nm" -D "$OUTPUT/$abi/libvrec_ogg_integrity.so" | grep 'Java_com_vrec_app_recording_NativeOggVerifier_verifyFd$'
  "$BIN/llvm-nm" -D "$OUTPUT/$abi/libvrec_ogg_integrity.so" | grep 'Java_com_vrec_app_transcript_NativeInsightRanker_rankNative
done

  "$BIN/llvm-nm" -D "$OUTPUT/$abi/libvrec_ogg_integrity.so" | grep 'Java_com_vrec_app_transcript_NativePcmProcessing_resampleNative
done

  "$BIN/llvm-nm" -D "$OUTPUT/$abi/libvrec_ogg_integrity.so" | grep 'Java_com_vrec_app_transcript_NativePcmProcessing_peakNative
done

done
