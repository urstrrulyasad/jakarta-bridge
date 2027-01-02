import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from verify_library_matrix import digest
from verify_companion_closure import COMPANIONS, companion_sets, closure, compare, differences, verify


class CompanionClosureTest(unittest.TestCase):
    def setUp(self):
        self.tmp = TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.cache = Path(self.tmp.name).resolve()

    def pinned(self, coordinate, content):
        group, name, version = coordinate.split(":")
        path = self.cache.joinpath(*group.split("."), name, version, f"{name}-{version}.jar")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return {"coordinate": coordinate, "sha256": digest(path)}, path

    def test_companion_pin_and_exact_omission(self):
        source, jar = self.pinned("example:input:1", b"source")
        a, ap = self.pinned("example:api:1", b"api")
        b, bp = self.pinned("example:companion:1", b"companion")
        case = {"companions": [a, b], "omitCoordinate": b["coordinate"]}
        self.assertEqual({"full": [(a, ap), (b, bp)], "omitted": [(a, ap)]},
                         companion_sets(self.cache, case, source, jar))
        for invalid in [
            dict(case, omitCoordinate="example:other:1"),
            dict(case, companions=[a, a], omitCoordinate=a["coordinate"]),
            dict(case, companions=[a, source], omitCoordinate=source["coordinate"]),
            dict(case, companions=[a, dict(b, sha256="0"*64)]),
        ]:
            with self.assertRaises(ValueError):
                companion_sets(self.cache, invalid, source, jar)
        copy, _ = self.pinned("example:copy:1", b"source")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            companion_sets(self.cache, dict(case, companions=[a, copy], omitCoordinate=copy["coordinate"]),
                           source, jar)

    def test_closure_requires_exact_archive_order_and_independent_status(self):
        good = {"closurePassed": False, "linkagePassed": None, "javaFeature": 17,
                "inputs": [{"index":1, "classes":1, "sha256":"a"*64},
                           {"index":2, "classes":2, "sha256":"b"*64}],
                "referenceTypes": 2, "resolvedByArchives": 1, "resolvedByJdk": 0,
                "missing":[{"type":"example/Missing","referencedBy":[{"archive":1,"owner":"example/Client"}]}],
                "duplicates":[]}
        with patch("verify_companion_closure.invoke", return_value=(1, good)):
            self.assertFalse(closure(self.cache, self.cache, [], ["a"*64,"b"*64], 17)["closurePassed"])
        variants = [
            (2, good), (0, good), (1, dict(good, linkagePassed=True)),
            (1, dict(good, javaFeature=21)), (1, dict(good, inputs=good["inputs"][::-1])),
            (1, dict(good, resolvedByArchives=2)), (1, dict(good, missing=[])),
        ]
        for value in variants:
            with patch("verify_companion_closure.invoke", return_value=value):
                with self.assertRaises(ValueError):
                    closure(self.cache, self.cache, [], ["a"*64,"b"*64], 17)

    def test_compare_once_and_retains_verify_pass_when_closure_fails(self):
        source, jar = self.pinned("example:input:1", b"source")
        source["changedClasses"] = 1
        a, ap = self.pinned("example:api:1", b"api")
        b, bp = self.pinned("example:companion:1", b"companion")
        profiles = {"full":[(a, ap),(b,bp)], "omitted":[(a,ap)]}
        calls, output_hash = [], None
        missing = [{"type":"example/Missing","referencedBy":[{"archive":1,"owner":"example/Client"}]}]

        def invoke(cli, command, *args):
            nonlocal output_hash
            calls.append((command, *args))
            if command == "scan":
                if args[0] == jar:
                    return 0, {"eligible":True,"inputSha256":source["sha256"],"blockers":[],
                               "mappings":["mapping"],"changedClasses":1}
                return 0, {"eligible":True,"inputSha256":digest(args[0]),"blockers":[],"mappings":[]}
            if command == "transform":
                args[1].write_bytes(b"candidate")
                output_hash = digest(args[1])
                return 0, {"inputSha256":source["sha256"],"outputSha256":output_hash}
            self.assertEqual(output_hash, digest(args[0]))
            if command == "verify":
                return 0, {"linkagePassed":True,"missing":[]}
            full = len(args) == 3
            return (0 if full else 1), {"closurePassed":full,"linkagePassed":None,"javaFeature":17,
                "inputs":[{"index":i,"sha256":digest(path),"classes":1} for i,path in enumerate(args,1)],
                "referenceTypes":1,"resolvedByArchives":int(full),"resolvedByJdk":0,
                "missing":[] if full else missing,"duplicates":[]}

        with patch("verify_companion_closure.invoke", side_effect=invoke):
            row = compare(jar, source, jar, profiles, 17)
        self.assertEqual(["scan","transform","scan","verify","closure","verify","closure"], [call[0] for call in calls])
        self.assertEqual(1, len({call[1] for call in calls[3:]}))
        self.assertTrue(row["profiles"]["full"]["closure"]["closurePassed"])
        self.assertTrue(row["profiles"]["omitted"]["verify"]["linkagePassed"])
        self.assertFalse(row["profiles"]["omitted"]["closure"]["closurePassed"])
        self.assertEqual(missing, row["profiles"]["omitted"]["closure"]["missing"])
        expected = {"outputSha256":row["outputSha256"], "expected":json.loads(json.dumps(row["profiles"]))}
        self.assertEqual([], differences(expected, row))
        expected["expected"]["omitted"]["closure"]["missing"][0]["referencedBy"][0]["owner"] = "example/Other"
        self.assertEqual(1, len(differences(expected,row)))

    def test_verify_rejects_operation_error_and_empty_failure(self):
        for value in [(2,{"linkagePassed":False,"missing":["error"]}),(1,{"linkagePassed":False,"missing":[]})]:
            with patch("verify_companion_closure.invoke",return_value=value):
                with self.assertRaises(ValueError):
                    verify(self.cache,self.cache,[])

    def test_checked_in_expectations_do_not_hide_omission_failure(self):
        data = json.loads(COMPANIONS.read_text(encoding="utf-8"))
        self.assertEqual(2,len(data["cases"]))
        for case in data["cases"]:
            self.assertTrue(case["expected"]["full"]["closure"]["closurePassed"])
            self.assertFalse(case["expected"]["omitted"]["closure"]["closurePassed"])
            self.assertTrue(case["expected"]["omitted"]["closure"]["missing"])
            self.assertEqual([],case["expected"]["full"]["closure"]["missing"])
            self.assertEqual([],case["expected"]["full"]["closure"]["duplicates"])


if __name__ == "__main__":
    unittest.main()
