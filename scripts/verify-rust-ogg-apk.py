"""Fail closed if a shipped Rust ABI is missing, wrong or not 16 KiB compatible."""
import argparse
import hashlib
import pathlib
import struct
import zipfile

ABI = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62)}
LIBRARY = "libvrec_ogg_integrity.so"
CORE_LIBRARY = "libn2k02_network_jni.so"
UPDATER_LIBRARY = "libn2k02_updater_metadata.so"
# Reviewed immutable shared Updater build 53158240376, tested with
# signed R8 4 KiB/16 KiB consumers. Digests are from the exact post-package
# reviewed AAR 11a68d0c2f74 (artifact 18412783461), not raw Cargo output.
UPDATER_DIGESTS = {
    "arm64-v8a": "c36f6c7b27c771ecf52e4418f913fa42b726d9462ab12c4d60e8b520d5273ae4",
    "armeabi-v7a": "da8e8b097656ed2711d6db0cdd0df410c850d4890fb869cf7359e7ee9b2b6ccf",
    "x86_64": "10cdb3996e607055c446813022ac005771dfc52da4fa0f96d7038fc9de67e851",
}


def verify_elf(data, abi):
    elf_class, machine = ABI[abi]
    assert data[:4] == b"\x7fELF" and data[4:6] == bytes([elf_class, 1]), f"{abi}: invalid ELF class/endian"
    assert struct.unpack_from("<H", data, 18)[0] == machine, f"{abi}: wrong architecture"
    if elf_class == 2:
        phoff = struct.unpack_from("<Q", data, 32)[0]
        entry_size, count = struct.unpack_from("<HH", data, 54)
        min_size, fmt = 56, "<IIQQQQQQ"
    else:
        phoff = struct.unpack_from("<I", data, 28)[0]
        entry_size, count = struct.unpack_from("<HH", data, 42)
        min_size, fmt = 32, "<IIIIIIII"
    assert entry_size >= min_size and count > 0 and phoff + entry_size * count <= len(data), f"{abi}: invalid program headers"
    found = False
    for i in range(count):
        entry = struct.unpack_from(fmt, data, phoff + i * entry_size)
        if entry[0] != 1:  # PT_LOAD
            continue
        found = True
        offset, vaddr, alignment = (entry[2], entry[3], entry[7]) if elf_class == 2 else (entry[1], entry[2], entry[7])
        # Existing legacy compressed jniLibs packaging extracts .so files on
        # install, so segment alignment is what matters (not ZIP alignment).
        assert alignment >= 16384 and alignment & (alignment - 1) == 0, f"{abi}: PT_LOAD alignment {alignment}"
        assert (vaddr - offset) % 16384 == 0, f"{abi}: PT_LOAD offset congruence"
    assert found, f"{abi}: missing loadable segment"


def verify_archive(apk, expected, library):
    entries = [i for i in apk.infolist() if i.filename.startswith("lib/") and i.filename.endswith("/" + library)]
    assert len(entries) == len(expected), f"{library}: missing or duplicate libraries"
    assert {i.filename for i in entries} == {f"lib/{abi}/{library}" for abi in expected}, f"{library}: unexpected ABI set"
    for i in entries:
        abi = i.filename.split("/")[1]
        data = apk.read(i)
        verify_elf(data, abi)
        if library == LIBRARY:
            for symbol in (
                b"Java_com_vrec_app_recording_NativeRecordingInventory_summarizeNative",
                b"Java_com_vrec_app_recording_NativeRecordingInventory_retentionNative",
                b"Java_com_vrec_app_transcript_NativePcmProcessing_resampleNative",
                b"Java_com_vrec_app_transcript_NativePcmProcessing_peakNative",
            ):
                assert symbol in data, f"{abi}: missing app-owned Rust JNI export"
        if library == UPDATER_LIBRARY:
            assert hashlib.sha256(data).hexdigest() == UPDATER_DIGESTS[abi], f"{abi}: updater JNI differs from reviewed AAR"
            assert b"Java_dev_n2k02_updater_NativeMetadataScanner_nativeScan" in data, f"{abi}: missing updater metadata JNI export"
        print(f"{abi}: {library} ELF 16 KiB alignment verified; native bytes={i.file_size}, compressed={i.compress_size}")
    return sum(i.compress_size for i in entries)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("apk", type=pathlib.Path)
    p.add_argument("--emulator", action="store_true")
    args = p.parse_args()
    expected = {"arm64-v8a", "armeabi-v7a"} | ({"x86_64"} if args.emulator else set())
    with zipfile.ZipFile(args.apk) as apk:
        ogg = verify_archive(apk, expected, LIBRARY)
        core = verify_archive(apk, expected, CORE_LIBRARY)
        updater = verify_archive(apk, expected, UPDATER_LIBRARY)
        print(f"APK bytes={args.apk.stat().st_size}, Rust library compressed bytes={ogg}, NetworkCore compressed bytes={core}, Updater compressed bytes={updater}")


if __name__ == "__main__":
    main()
