import hashlib
from pathlib import Path
import tempfile
import unittest
import warnings
from zipfile import ZipFile

import cli_sbom as sbom


class CliInventoryTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.path = Path(self.work.name) / "fixture.jar"
        with ZipFile(self.path, "w") as archive:
            archive.writestr("sample/Client.class", b"fixture")
            archive.writestr("module-info.class", b"descriptor")
            archive.writestr("META-INF/NOTICE", b"copyright")
            archive.writestr("META-INF/MANIFEST.MF", b"manifest")

    def digest(self):
        return hashlib.sha256(self.path.read_bytes()).hexdigest()

    def test_only_pinned_asm_excludes_module_descriptor(self):
        asm = sbom.inventory(self.path, self.digest(), asm=True)
        self.assertEqual(set(asm), {"sample/Client.class", "META-INF/NOTICE"})
        self.assertIn("module-info.class", sbom.inventory(self.path, self.digest()))

    def test_modified_jar_and_duplicate_name_are_refused(self):
        digest = self.digest()
        with warnings.catch_warnings(), ZipFile(self.path, "a") as archive:
            warnings.simplefilter("ignore", UserWarning)
            archive.writestr("sample/Client.class", b"different")
        with self.assertRaisesRegex(ValueError, "Digest mismatch"):
            sbom.inventory(self.path, digest)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            sbom.inventory(self.path, self.digest())

    def test_complete_disjoint_inventory_required(self):
        entries = {"A.class": "a", "B.class": "b"}
        sbom.verify_contents(entries, [{"A.class": "a"}, {"B.class": "b"}])
        for incorrect in ({"A.class": "a"}, {**entries, "B.class": "changed"},
                          {**entries, "hidden.class": "c"}, {**entries, "config": "extra"}):
            with self.assertRaises(ValueError):
                sbom.verify_contents(incorrect, [entries])
        with self.assertRaisesRegex(ValueError, "Ambiguous"):
            sbom.verify_contents(entries, [entries, entries])

    def test_shaded_component_distinct_from_thin_cli(self):
        args = ("example", "cli", "1.0.0", "0" * 64)
        self.assertNotEqual(sbom.component(*args)["bom-ref"],
                            sbom.component(*args, "?classifier=all")["bom-ref"])
