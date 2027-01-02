from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from verify_library_matrix import artifact, check, check_profiles, digest, profile_targets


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

    def test_transformed_rows_need_one_strict_missing_target_control(self):
        targets = [self.cache / "target.jar"]
        self.scan.update(eligible=True, blockers=[])
        for target_pass in [True, False]:
            for negative_findings in [["Missing Jakarta class"], []]:
                calls = []
                def invoke(cli, command, *args):
                    if command == "scan":
                        return 0, self.scan if args[0] == self.jar else {"mappings": []}
                    if command == "transform":
                        output = args[1]
                        output.write_bytes(b"migrated")
                        return 0, {"outputSha256": digest(output)}
                    calls.append(args[1:])
                    if len(args) == 1:
                        return 1, {"linkagePassed": False, "missing": negative_findings}
                    return (0 if target_pass else 1), {
                        "linkagePassed": target_pass,
                        "missing": [] if target_pass else ["Missing callback"]
                    }
                with patch("verify_library_matrix.invoke", side_effect=invoke):
                    if negative_findings:
                        record = check(self.jar, self.entry, self.jar, targets)
                        self.assertEqual("linkage_pass" if target_pass else "linkage_fail", record["status"])
                        self.assertTrue(record["missingTargetRefused"])
                        self.assertEqual([(), tuple(targets)], calls)
                    else:
                        with self.assertRaisesRegex(ValueError, "did not fail with findings"):
                            check(self.jar, self.entry, self.jar, targets)
                        self.assertEqual([()], calls)

    def profile_fixture(self):
        replacement = self.cache / "example/test/2/test-2.jar"
        replacement.parent.mkdir(parents=True)
        replacement.write_bytes(b"replacement")
        new = {"coordinate": "example:test:2", "sha256": digest(replacement)}
        library = dict(self.entry, expected="linkage_fail", changedClasses=1)
        profile = {
            "name": "alternate",
            "replacement": {"from": self.entry["coordinate"], "to": new},
            "cases": [{
                "coordinate": library["coordinate"], "primaryExpected": "linkage_fail",
                "primaryMissing": ["missing callback"], "expected": "linkage_pass"
            }]
        }
        manifest = {"targetApis": [self.entry], "libraries": [library], "targetProfiles": [profile]}
        return manifest, profile, library, replacement

    def test_profile_replaces_exactly_one_primary_api_without_mutating_it(self):
        manifest, profile, _, replacement = self.profile_fixture()
        paths, coordinates = profile_targets(manifest, profile, self.cache)
        self.assertEqual([replacement], paths)
        self.assertEqual(["example:test:2"], coordinates)
        self.assertEqual([self.entry], manifest["targetApis"])
        manifest["targetApis"].append(profile["replacement"]["to"])
        with self.assertRaisesRegex(ValueError, "exactly once"):
            profile_targets(manifest, profile, self.cache)

    def test_profile_pass_cannot_erase_primary_failure(self):
        manifest, _, library, replacement = self.profile_fixture()
        primary = {"coordinate": library["coordinate"], "status": "linkage_fail",
                   "changedClasses": 1, "missing": ["missing callback"], "outputSha256": "same"}
        alternate = {"coordinate": library["coordinate"], "status": "linkage_pass",
                     "changedClasses": 1, "missing": [], "missingTargetRefused": True, "outputSha256": "same"}
        with patch("verify_library_matrix.check_entry", return_value=alternate) as run:
            reports, discrepancies = check_profiles(
                self.jar, manifest, self.cache, [(library, self.jar)], [primary])
        run.assert_called_once_with(self.jar, (library, self.jar), [replacement])
        self.assertEqual([], discrepancies)
        self.assertEqual("linkage_pass", reports[0]["libraries"][0]["status"])
        self.assertEqual("linkage_fail", primary["status"])
        self.assertEqual(["missing callback"], primary["missing"])

    def test_profile_requires_expected_primary_failure_and_positive_missing_target_control(self):
        manifest, _, library, _ = self.profile_fixture()
        wrong_primary = {"coordinate": library["coordinate"], "status": "linkage_pass",
                         "changedClasses": 1, "missing": [], "outputSha256": "same"}
        missing_control = {"coordinate": library["coordinate"], "status": "linkage_pass",
                           "changedClasses": 1, "missing": [], "outputSha256": "same"}
        with patch("verify_library_matrix.check_entry", return_value=missing_control):
            _, discrepancies = check_profiles(self.jar, manifest, self.cache,
                                               [(library, self.jar)], [wrong_primary])
        self.assertEqual(2, len(discrepancies))
        self.assertTrue(any("primary linkage findings changed" in issue for issue in discrepancies))
        self.assertTrue(any("positive linkage controls missing" in issue for issue in discrepancies))

    def test_profile_rejects_a_different_migrated_artifact(self):
        manifest, _, library, _ = self.profile_fixture()
        primary = {"coordinate": library["coordinate"], "status": "linkage_fail",
                   "changedClasses": 1, "missing": ["missing callback"], "outputSha256": "first"}
        alternate = {"coordinate": library["coordinate"], "status": "linkage_pass",
                     "changedClasses": 1, "missing": [], "missingTargetRefused": True,
                     "outputSha256": "different"}
        with patch("verify_library_matrix.check_entry", return_value=alternate):
            _, discrepancies = check_profiles(self.jar, manifest, self.cache,
                                               [(library, self.jar)], [primary])
        self.assertEqual(1, len(discrepancies))
        self.assertIn("migrated archive digest differs", discrepancies[0])

    def test_profile_rejects_unrelated_or_unpinned_replacements(self):
        manifest, profile, _, _ = self.profile_fixture()
        profile["replacement"]["to"]["coordinate"] = "other:test:2"
        with self.assertRaisesRegex(ValueError, "only the API version"):
            profile_targets(manifest, profile, self.cache)
        profile["replacement"]["to"]["coordinate"] = "example:test:2"
        profile["replacement"]["to"]["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "Checksum"):
            profile_targets(manifest, profile, self.cache)

    def test_no_mapping_not_linkage_pass(self):
        self.scan.update(eligible=True, changedClasses=0, mappings=[], blockers=[])
        with patch("verify_library_matrix.invoke", return_value=(0, self.scan)) as invoke:
            self.assertEqual("no_mapping", check(self.jar, self.entry, self.jar, [])["status"])
            self.assertEqual(1, invoke.call_count)


if __name__ == "__main__":
    unittest.main()
