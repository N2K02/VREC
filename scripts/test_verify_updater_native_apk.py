"""Synthetic regressions for manual updater retirement and retained native ABI checks."""
import importlib.util
import io
from pathlib import Path
import struct
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("verifier", Path(__file__).with_name("verify-rust-ogg-apk.py"))
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class UpdaterNativeGuard(unittest.TestCase):
    def setUp(self):
        self.data = bytearray(120)
        self.data[:6] = b"\x7fELF\x02\x01"
        struct.pack_into("<H", self.data, 18, 62)
        struct.pack_into("<Q", self.data, 32, 64)
        struct.pack_into("<HH", self.data, 54, 56, 1)
        struct.pack_into("<I", self.data, 64, 1)
        struct.pack_into("<Q", self.data, 112, 16384)

    def verify(self, abi="x86_64", retired=False):
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, "w") as archive:
            archive.writestr(f"lib/{abi}/{verifier.CORE_LIBRARY}", self.data)
            if retired:
                archive.writestr(f"lib/{abi}/{verifier.UPDATER_LIBRARY}",
                                 self.data + b"Java_dev_n2k02_updater_NativeMetadataScanner_nativeScan")
        with zipfile.ZipFile(payload) as archive:
            verifier.require_manual_updater(archive)
            verifier.verify_archive(archive, {"x86_64"}, verifier.CORE_LIBRARY)

    def test_valid(self):
        self.verify()

    def test_reject_retired_library_even_with_former_export(self):
        with self.assertRaisesRegex(AssertionError, "Retired updater metadata JNI present"):
            self.verify(retired=True)

    def test_bad_alignment(self):
        struct.pack_into("<Q", self.data, 112, 4096)
        with self.assertRaisesRegex(AssertionError, "PT_LOAD alignment"):
            self.verify()

    def test_wrong_abi(self):
        with self.assertRaisesRegex(AssertionError, "unexpected ABI set"):
            self.verify("arm64-v8a")

    def test_wrong_machine(self):
        struct.pack_into("<H", self.data, 18, 183)
        with self.assertRaisesRegex(AssertionError, "wrong architecture"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
