"""Synthetic program-header tests for the APK packaging/16 KiB CI guard."""
import importlib.util
import io
import zipfile
import pathlib
import struct
import unittest

root = pathlib.Path(__file__).resolve().parents[3]
spec = importlib.util.spec_from_file_location("elf_guard", root / "scripts/verify-rust-ogg-apk.py")
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)


def fixture(abi, alignment=16384, offset=0, vaddr=0, type_=1):
    c, machine = guard.ABI[abi]
    data = bytearray(b"\x7fELF" + bytes([c, 1]) + bytes(122))
    struct.pack_into("<H", data, 18, machine)
    if c == 2:
        struct.pack_into("<Q", data, 32, 64)
        struct.pack_into("<HH", data, 54, 56, 1)
        struct.pack_into("<IIQQQQQQ", data, 64, type_, 0, offset, vaddr, 0, 0, 0, alignment)
    else:
        struct.pack_into("<I", data, 28, 52)
        struct.pack_into("<HH", data, 42, 32, 1)
        struct.pack_into("<IIIIIIII", data, 52, type_, offset, vaddr, 0, 0, 0, 0, alignment)
    return data


class ElfGuardTest(unittest.TestCase):
    def test_accept_aligned_existing_abis(self):
        for abi in guard.ABI:
            guard.verify_elf(fixture(abi), abi)

    def test_core_abi_coverage_fails_closed(self):
        expected = {"arm64-v8a", "armeabi-v7a"}
        for abis in (expected, expected - {"arm64-v8a"}, expected | {"x86_64"}):
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as apk:
                for abi in abis:
                    apk.writestr(f"lib/{abi}/{guard.CORE_LIBRARY}", fixture(abi))
            with zipfile.ZipFile(buf) as apk:
                if abis == expected:
                    self.assertGreater(guard.verify_archive(apk, expected, guard.CORE_LIBRARY), 0)
                else:
                    with self.assertRaises(AssertionError):
                        guard.verify_archive(apk, expected, guard.CORE_LIBRARY)

    def test_inventory_and_pcm_exports_are_required_on_every_packaged_abi(self):
        expected = {"arm64-v8a", "armeabi-v7a"}
        symbols = [
            b"Java_com_vrec_app_recording_NativeRecordingInventory_summarizeNative",
            b"Java_com_vrec_app_recording_NativeRecordingInventory_retentionNative",
            b"Java_com_vrec_app_transcript_NativePcmProcessing_resampleNative",
            b"Java_com_vrec_app_transcript_NativePcmProcessing_peakNative",
        ]
        for include_both in (True, False):
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as apk:
                for abi in expected:
                    names = symbols if include_both or abi == "arm64-v8a" else symbols[:1]
                    apk.writestr(f"lib/{abi}/{guard.LIBRARY}", fixture(abi) + b"\0".join(names))
            with zipfile.ZipFile(buf) as apk:
                if include_both:
                    self.assertGreater(guard.verify_archive(apk, expected, guard.LIBRARY), 0)
                else:
                    with self.assertRaisesRegex(AssertionError, "missing app-owned Rust JNI export"):
                        guard.verify_archive(apk, expected, guard.LIBRARY)

    def test_reject_mismatched_or_unaligned_native_file(self):
        for abi in guard.ABI:
            for data in (fixture(abi, alignment=4096), fixture(abi, offset=1),
                         fixture(abi, type_=4), fixture(abi)[:62]):
                with self.assertRaises((AssertionError, struct.error)):
                    guard.verify_elf(data, abi)
        with self.assertRaises(AssertionError):
            guard.verify_elf(fixture("x86_64"), "arm64-v8a")


if __name__ == "__main__":
    unittest.main()
