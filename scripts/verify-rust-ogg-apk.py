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
# Reviewed immutable shared Updater build 53106478806, tested with
# signed R8 4 KiB/16 KiB consumers and published AAR c34ddeea1260.
UPDATER_DIGESTS = {
    "arm64-v8a": "1d186f5c8c5bcfbe2f978e203cf7de9a79b46637584b852a0cec051b64dd1adb",
    "armeabi-v7a": "630b96f21e295049703350203ad672958ab892f895ed57e5b9dc2ad3aab6d09e",
    "x86_64": "b74f70c170c8296e88c8d61fafcf01484f23d4f60637a049650b6a0999c5e284",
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
