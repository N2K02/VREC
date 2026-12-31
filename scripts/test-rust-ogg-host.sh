#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CRATE="$ROOT/native/ogg-integrity"
TOOLCHAIN="$(sed -n 's/^channel = "\(.*\)"$/\1/p' "$CRATE/rust-toolchain.toml")"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
export CARGO_TARGET_DIR="$WORK/cargo"
cd "$CRATE"
rustup run "$TOOLCHAIN" cargo test --locked --offline
rustup run "$TOOLCHAIN" cargo build --locked --offline --release --bin verify
cd "$ROOT"
mkdir -p "$WORK/classes"
# The cloud host may expose the JDK compiler module through java but no
# standalone javac command. The exact production fallback is still compiled.
if command -v javac >/dev/null; then javac_cmd=(javac); else javac_cmd=(java -m jdk.compiler/com.sun.tools.javac.Main); fi
"${javac_cmd[@]}" -d "$WORK/classes" app/src/main/java/com/vrec/app/recording/OggIntegrity.java "$CRATE/tests/OggBenchmark.java"
python3 "$CRATE/tests/test_elf_guard.py"
python3 "$CRATE/tests/parity.py" --rust "$WORK/cargo/release/verify" --classes "$WORK/classes"
