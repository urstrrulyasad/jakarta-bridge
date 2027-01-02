from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from verify_library_matrix import artifact, check, digest


class LibraryMatrixTest(unittest.TestCase):
    def setUp(self):
        self.directory = TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.cache = Path(self.directory.name).resolve()
        self.jar = self.cache / "example/test/1/test-1.jar"
        self.jar.parent.mkdir(parents=True)
        self.jar.write_bytes(b"fixture")
        self.entry = {"coordinate": "example:test:1", "sha256": digest(self.jar)}
        self.scan = {"inputSha256": self.entry["sha256"], "eligible": False,
                     "classes": 1, "changedClasses": 1, "mappings": ["type"], "blockers": ["block"]}

    def test_manifest_digest_mismatch_fails(self):
        self.assertEqual(self.jar, artifact(self.cache, self.entry))
        self.jar.write_bytes(b"tampered")
        with self.assertRaisesRegex(ValueError, "Checksum"):
            artifact(self.cache, self.entry)

    def test_blocked_requires_explicit_refusal(self):
        with patch("verify_library_matrix.invoke", side_effect=[
                (1, self.scan), (2, {"error": "transformation_blocked", "eligible": False})]):
            self.assertEqual("blocked", check(self.jar, self.entry, self.jar, [])["status"])
        with patch("verify_library_matrix.invoke", side_effect=[
                (1, self.scan), (2, {"error": "operation_failed"})]):
            with self.assertRaisesRegex(ValueError, "Blocked library"):
                check(self.jar, self.entry, self.jar, [])

    def test_no_mapping_not_linkage_pass(self):
        self.scan.update(eligible=True, changedClasses=0, mappings=[], blockers=[])
        with patch("verify_library_matrix.invoke", return_value=(0, self.scan)) as invoke:
            self.assertEqual("no_mapping", check(self.jar, self.entry, self.jar, [])["status"])
            self.assertEqual(1, invoke.call_count)


if __name__ == "__main__":
    unittest.main()
