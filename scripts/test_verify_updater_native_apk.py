"""Synthetic ABI and digest regression for the immutable Updater native library."""
import hashlib
import importlib.util
import io
from pathlib import Path
import struct
import unittest
import zipfile
from unittest.mock import patch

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
        self.data.extend(b"Java_dev_n2k02_updater_NativeMetadataScanner_nativeScan")
        self.pin = hashlib.sha256(self.data).hexdigest()

    def verify(self, abi="x86_64"):
        payload = io.BytesIO()
        with zipfile.ZipFile(payload, "w") as archive:
            archive.writestr(f"lib/{abi}/{verifier.UPDATER_LIBRARY}", self.data)
        with zipfile.ZipFile(payload) as archive:
            with patch.dict(verifier.UPDATER_DIGESTS, {"x86_64": self.pin}):
                verifier.verify_archive(archive, {"x86_64"}, verifier.UPDATER_LIBRARY)

    def test_valid(self):
        self.verify()

    def test_replaced_bytes(self):
        self.data[-1] ^= 1
        with self.assertRaisesRegex(AssertionError, "differs from reviewed AAR"):
            self.verify()

    def test_missing_export_even_with_matching_digest(self):
        self.data[-1] ^= 1
        self.pin = hashlib.sha256(self.data).hexdigest()
        with self.assertRaisesRegex(AssertionError, "missing updater metadata JNI export"):
            self.verify()

    def test_bad_alignment_even_with_matching_digest(self):
        struct.pack_into("<Q", self.data, 112, 4096)
        self.pin = hashlib.sha256(self.data).hexdigest()
        with self.assertRaisesRegex(AssertionError, "PT_LOAD alignment"):
            self.verify()

    def test_wrong_abi(self):
        with self.assertRaisesRegex(AssertionError, "unexpected ABI set"):
            self.verify("arm64-v8a")

if __name__ == "__main__":
    unittest.main()
