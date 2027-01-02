# Rust recording integrity

VREC's shell recorder still captures authenticated Opus frames, and Android's
MediaMuxer/MediaExtractor still writes and reads the Ogg file. The new
dependency-free Rust validator scans the staged Ogg file before metadata is
published or the shell original can be removed. It verifies page CRCs,
consecutive page sequence numbers, one logical stream, packet continuation
and the exact number of complete audio packets supplied to the muxer. A
valid-looking prefix is no longer enough. Android's writer can finish
without setting an EOS bit, so the expected packet count and complete final
page are essential. A present EOS must be final. This is a check for the
single Opus stream VREC generates, not a general demuxer for arbitrary audio.

No cryptographic protection is replaced: the authenticated transfer, verified
completion digest, fsync, metadata publication, readable Opus sample check and
confirmed shell cleanup remain. An integrity or I/O failure keeps the shell
original. The Java fallback runs the same validation only if Rust linkage
is unavailable. Invalid native results never fall through to a weaker check.

One JNI call receives an isolated, read-only file descriptor and packet
count. The Rust scanner uses one bounded page buffer and one 64 KiB buffered
reader, handles short reads, and returns no audio bytes or identifying data to
Kotlin. It uses the standard library's checked file-descriptor ownership and
I/O rather than hand-written syscalls. The native library is stripped, built
with release LTO and panic abort; the APK retains existing ARM64/ARMv7 ABI
support and the emulator build adds x86_64. PT_LOAD alignment is checked for
16 KiB memory pages, and CI reports the raw/compressed Rust bytes in the APK.

## Build and verify

- Install the Rust version in `native/ogg-integrity/rust-toolchain.toml` via
  rustup, and install its `armv7-linux-androideabi`, `aarch64-linux-android`
  and (for emulator tests) `x86_64-linux-android` targets.
- Install Android NDK version `native/ogg-integrity/android-ndk.version` from
  the official SDK Manager. The existing Gradle build compiles the library
  and packages it automatically. The native build script uses a Linux/macOS
  workspace; official CI is Linux.
- `bash scripts/test-rust-ogg-host.sh` executes Rust unit tests, independent
  CRC reference tests, malformed-file fixtures, fallback parity, ELF guard
  regression tests and a synthetic large-file CPU/RSS/wall-time benchmark.
  Host benchmark numbers compare the same **new** validation in Rust and Java;
  they aren't a speedup over the old first-sample-only validation, Android
  battery measures or proof of a lower in-app PSS.
- The existing minified release emulator test verifies that a real synthetic
  recovered call passed Rust before saving and preserves active/idle Quit
  checks. Startup/PSS evidence uses the same emulator twice: exact trusted
  PR-base source with the existing emulator-ABI switch, then candidate source.
  The public ARM-only APK is separately signed and checked; it is not
  represented as installed on the x86_64 emulator.

## Bounded extractive call ranking
The existing Rust library also ranks up to three already-scored sentence IDs. Android/JVM code keeps exact Unicode normalization, sentence boundaries and Java Math score arithmetic; only bounded sorted integer word IDs and numeric scores enter one JNI batch. Rust returns chronological indices into existing quoted text, never generates text. Longer/out-of-contract inputs or missing native symbol use the Kotlin equivalent. No transcript bytes, identifiers, recordings, or new network service are sent. The minimal JNI binding is pinned to jni-sys 0.4.1 with Cargo.lock; setup fetches reviewed locked dependencies, all actual native builds remain offline. Host CI checks real JNI synthetic parity, malformed and bound inputs; release emulator checks actual native use in the R8 transcript page. Existing Ogg validation and ABI filters remain unchanged.
