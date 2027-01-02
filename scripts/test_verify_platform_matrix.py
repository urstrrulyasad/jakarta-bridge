import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile

from verify_library_matrix import digest
from verify_platform_matrix import (EE10, EE11, POM, PLATFORMS, CASES, compare,
                                    declared_components, discrepancies, target_sets, verification)


class PlatformMatrixTest(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.cache = Path(self.tmp.name).resolve()

    def path(self, coordinate):
        group, name, version = coordinate.split(":")
        result = self.cache.joinpath(*group.split("."), name, version, f"{name}-{version}.jar")
        result.parent.mkdir(parents=True, exist_ok=True)
        return result

    def pin(self, coordinate):
        return {"coordinate": coordinate, "sha256": digest(self.path(coordinate))}

    def make_aggregator(self, components, appendix=""):
        declarations = "".join(
            f"<dependency><groupId>{g}</groupId><artifactId>{a}</artifactId><version>{v}</version>"
            "<scope>compile</scope></dependency>" for g, a, v in (c.split(":") for c in components))
        pom = ("<project xmlns='http://maven.apache.org/POM/4.0.0'>"
               "<groupId>jakarta.platform</groupId><artifactId>jakarta.jakartaee-api</artifactId>"
               "<version>11.0.0</version><dependencies>" + declarations + appendix + "</dependencies></project>")
        with zipfile.ZipFile(self.path(EE11), "w") as archive:
            archive.writestr(POM, pom)

    def fixture(self):
        components = [f"example:component-{n}:1" for n in range(30)]
        self.make_aggregator(["jakarta.platform:jakarta.jakartaee-web-api:11.0.0", *components],
                             "<dependency><groupId>example</groupId><artifactId>test-only</artifactId>"
                             "<version>1</version><scope>test</scope></dependency>")
        for coordinate in [EE10, *components]:
            self.path(coordinate).write_bytes(coordinate.encode())
        return {"schemaVersion": 1, "ee10": self.pin(EE10), "ee11Aggregator": self.pin(EE11),
                "ee11Components": [self.pin(c) for c in components]}

    def test_exact_nonplatform_compile_components(self):
        manifest = self.fixture()
        targets, aggregator = target_sets(self.cache, manifest)
        self.assertEqual(1, len(targets["ee10"]))
        self.assertEqual(30, len(targets["ee11"]))
        self.assertEqual(self.path(EE11), aggregator[1])
        self.assertNotIn(aggregator, targets["ee11"])
        self.assertNotIn(targets["ee10"][0], targets["ee11"])

    def test_reject_missing_reordered_duplicate_and_corrupted_pins(self):
        manifest = self.fixture()
        original = manifest["ee11Components"].copy()
        for altered in [original[:-1], original[::-1], original[:-1] + [original[0]]]:
            manifest["ee11Components"] = altered
            with self.assertRaisesRegex(ValueError, "do not match"):
                target_sets(self.cache, manifest)
        manifest["ee11Components"] = original
        self.path(original[0]["coordinate"]).write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "Checksum"):
            target_sets(self.cache, manifest)

    def test_empty_aggregator_and_duplicate_declarations_required(self):
        manifest = self.fixture()
        with zipfile.ZipFile(self.path(EE11), "a") as archive:
            archive.writestr("class/Name.class", b"class")
        with self.assertRaisesRegex(ValueError, "not class-empty"):
            declared_components(self.path(EE11))
        components = [n["coordinate"] for n in manifest["ee11Components"]]
        self.make_aggregator(components[:-1] + [components[0]])
        with self.assertRaisesRegex(ValueError, "Ambiguous"):
            declared_components(self.path(EE11))

    def test_checked_in_manifest_has_full_component_pin_set(self):
        data = json.loads(PLATFORMS.read_text(encoding="utf-8"))
        self.assertEqual(EE10, data["ee10"]["coordinate"])
        self.assertEqual(EE11, data["ee11Aggregator"]["coordinate"])
        self.assertEqual(30, len(data["ee11Components"]))
        self.assertEqual(30, len({item["coordinate"] for item in data["ee11Components"]}))
        for entry in [data["ee10"], data["ee11Aggregator"], *data["ee11Components"]]:
            self.assertRegex(entry["sha256"], "^[a-f0-9]{64}$")

    def test_all_seven_spring_cases_have_exact_outcome_and_negative_pins(self):
        manifest = json.loads(PLATFORMS.read_text(encoding="utf-8"))
        expected = (
            "org.springframework:spring-webmvc:5.3.39",
            "org.springframework:spring-webmvc:3.2.18.RELEASE",
            "org.springframework:spring-context:5.3.39",
            "org.springframework:spring-context:3.2.18.RELEASE",
            "org.springframework:spring-orm:5.3.39",
            "org.springframework:spring-orm:3.2.18.RELEASE",
            "org.springframework:spring-tx:5.3.39",
        )
        self.assertEqual(expected, CASES)
        self.assertEqual(list(expected), [case["coordinate"] for case in manifest["cases"]])
        for case in manifest["cases"]:
            self.assertTrue(case["missingTargetFindings"], case["coordinate"])
            for profile in ("ee10", "ee11"):
                result = case[profile]
                self.assertIn(result["status"], ("linkage_pass", "linkage_fail"))
                self.assertEqual(result["status"] == "linkage_fail", bool(result["missing"]))

    def test_verification_does_not_accept_ambiguous_or_empty_failure(self):
        for bad in [(2, {"linkagePassed": False, "missing": ["error"]}),
                    (1, {"linkagePassed": True, "missing": ["error"]}),
                    (1, {"linkagePassed": False, "missing": []}),
                    (0, {"linkagePassed": True, "missing": ["unexpected"]})]:
            with patch("verify_platform_matrix.invoke", return_value=bad):
                with self.assertRaisesRegex(ValueError, "inconsistent"):
                    verification(self.cache, self.cache, [])

    def test_same_output_used_for_both_profiles_and_negative_control(self):
        jar = self.path("example:legacy:1")
        jar.write_bytes(b"legacy")
        entry = dict(self.pin("example:legacy:1"), changedClasses=1)
        api10 = self.path("example:target10:1")
        api11 = self.path("example:target11:1")
        profiles = {"ee10": [(None, api10)], "ee11": [(None, api11)]}
        calls = []
        output_digest = None

        def invoke(cli, command, *args):
            nonlocal output_digest
            if command == "scan":
                if args[0] == jar:
                    return 0, {"inputSha256": entry["sha256"], "eligible": True,
                               "classes": 2, "changedClasses": 1, "mappings": ["mapping"], "blockers": []}
                return 0, {"inputSha256": digest(args[0]), "eligible": True, "mappings": [], "blockers": []}
            if command == "transform":
                args[1].write_bytes(b"transformed")
                output_digest = digest(args[1])
                return 0, {"inputSha256": entry["sha256"], "outputSha256": output_digest}
            calls.append(args)
            self.assertEqual(output_digest, digest(args[0]))
            if args[1:] == (api10,):
                return 0, {"linkagePassed": True, "missing": []}
            return 1, {"linkagePassed": False, "missing": ["Missing callback"]}

        with patch("verify_platform_matrix.invoke", side_effect=invoke):
            row = compare(jar, entry, jar, profiles)
        self.assertEqual(3, len(calls))
        self.assertEqual(1, len({args[0] for args in calls}))
        self.assertEqual([(), (api10,), (api11,)], [args[1:] for args in calls])
        self.assertEqual("linkage_pass", row["profiles"]["ee10"]["status"])
        self.assertEqual("linkage_fail", row["profiles"]["ee11"]["status"])
        self.assertTrue(row["missingTargetRefused"])
        self.assertEqual(["Missing callback"], row["profiles"]["ee11"]["missing"])
        self.assertEqual(output_digest, row["outputSha256"])
        expected = {"ee10": {"status": "linkage_pass", "missing": []},
                    "ee11": {"status": "linkage_fail", "missing": ["Missing callback"]},
                    "missingTargetFindings": ["Missing callback"]}
        self.assertEqual([], discrepancies(expected, row))
        expected["ee11"]["missing"] = ["Different callback"]
        self.assertEqual(1, len(discrepancies(expected, row)))
        expected["missingTargetFindings"] = ["Unexpected no-target finding"]
        self.assertEqual(2, len(discrepancies(expected, row)))

    def test_negative_control_must_fail(self):
        jar = self.path("example:legacy:1")
        jar.write_bytes(b"legacy")
        entry = dict(self.pin("example:legacy:1"), changedClasses=1)
        def invoke(cli, command, *args):
            if command == "scan":
                if args[0] == jar:
                    return 0, {"inputSha256": entry["sha256"], "eligible": True,
                               "classes": 1, "changedClasses": 1, "mappings": ["mapping"], "blockers": []}
                return 0, {"inputSha256": digest(args[0]), "eligible": True, "mappings": [], "blockers": []}
            if command == "transform":
                args[1].write_bytes(b"transformed")
                return 0, {"inputSha256": entry["sha256"], "outputSha256": digest(args[1])}
            return 0, {"linkagePassed": True, "missing": []}
        with patch("verify_platform_matrix.invoke", side_effect=invoke):
            with self.assertRaisesRegex(ValueError, "Missing-target control"):
                compare(jar, entry, jar, {})


if __name__ == "__main__":
    unittest.main()
