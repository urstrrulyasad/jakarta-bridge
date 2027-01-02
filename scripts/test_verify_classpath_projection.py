from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from verify_classpath_projection import CASES, create_projection, metadata, projection_integrity, sha, main
from verify_library_matrix import digest


class ProjectionTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.coordinate = next(iter(CASES))
        self.jar = self.root / "fixture.jar"
        self.projected = self.root / "projection.jar"

    def fake_source(self, extra=None):
        # Non-executable synthetic bytes. Mock only exact test pin.
        entries = {name: b"metadata" for name in metadata(self.coordinate)}
        entries.update({name: b"resource" for name in CASES[self.coordinate]["resources"]})
        entries["sample/Only.class"] = b"fixture"
        if extra:
            entries[extra] = b"unexpected"
        with ZipFile(self.jar, "x") as archive:
            for name, data in entries.items():
                archive.writestr(name, data)
        return {**CASES[self.coordinate], "sha256": digest(self.jar), "classes": 1}

    def test_rejects_unpinned_source(self):
        self.fake_source()
        with self.assertRaisesRegex(ValueError, "digest"):
            create_projection(self.coordinate, self.jar, self.projected)
        self.assertFalse(self.projected.exists())

    def test_projection_accounts_for_all_metadata_and_resources(self):
        with patch.dict(CASES, {self.coordinate: self.fake_source()}):
            removed, retained, classes = create_projection(self.coordinate, self.jar, self.projected)
        self.assertEqual(set(removed), metadata(self.coordinate))
        self.assertEqual(set(removed.values()), {sha(b"metadata")})
        self.assertEqual(set(retained), CASES[self.coordinate]["resources"])
        self.assertEqual(classes, {"sample/Only.class": sha(b"fixture")})
        projection_integrity(self.projected, retained, classes)
        second = self.root / "second.jar"
        with patch.dict(CASES, {self.coordinate: {**CASES[self.coordinate], "sha256": digest(self.jar), "classes": 1}}):
            create_projection(self.coordinate, self.jar, second)
        self.assertEqual(self.projected.read_bytes(), second.read_bytes())
        with ZipFile(self.projected) as archive:
            self.assertFalse(any(n.endswith("/pom.xml") for n in archive.namelist()))
            self.assertIn(b"local-classpath-diagnostic", archive.read("META-INF/MANIFEST.MF"))
        with ZipFile(self.projected, "a") as archive:
            archive.writestr("unrecognized", b"data")
        with self.assertRaisesRegex(ValueError, "Unexpected projected"):
            projection_integrity(self.projected, retained, classes)

    def test_report_destination_rejected_before_running_cli(self):
        cache = self.root / "cache"
        cache.mkdir()
        cli = self.root / "cli.jar"
        cli.write_bytes(b"fixture")
        existing = self.root / "existing.json"
        existing.write_text("unchanged")
        dangling = self.root / "dangling.json"
        dangling.symlink_to(self.root / "missing.json")
        for dest in (existing, dangling, cache / "new.json"):
            with self.subTest(dest=dest), patch("sys.argv", ["regression", "--cache", str(cache),
                    "--cli", str(cli), "--report", str(dest)]), patch("verify_classpath_projection.regression") as run:
                with self.assertRaises(SystemExit):
                    main()
                run.assert_not_called()
        self.assertEqual(existing.read_text(), "unchanged")

    def test_unexpected_archive_metadata_refused_even_with_test_pin(self):
        for idx, name in enumerate(("META-INF/EXAMPLE.SF", "module-info.class",
                                    "META-INF/versions/9/sample/Only.class",
                                    "META-INF/other.pom")):
            with self.subTest(name=name):
                self.jar = self.root / f"bad{idx}.jar"
                self.projected = self.root / f"bad-projection{idx}.jar"
                with patch.dict(CASES, {self.coordinate: self.fake_source(name)}):
                    with self.assertRaisesRegex(ValueError, "Unexpected source entry"):
                        create_projection(self.coordinate, self.jar, self.projected)


if __name__ == "__main__":
    unittest.main()
