"""Pure stdlib tests for the report gate."""
import tempfile
from pathlib import Path
import os
import unittest
import xml.etree.ElementTree as ET

from verify_baseline import collect_reports, java_major, MODULES


class ReportsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.start = 1_700_000_000_000_000_000
        for module in MODULES:
            self.write(module)

    def write(self, module, outcome=None, java="21.0.4", stale=False, bad_count=False, boot="4.2.1"):
        folder = self.root / module / "target/surefire-reports"
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / "TEST-Sample.xml"
        suite = ET.Element("testsuite", tests="2" if bad_count else "1",
                           failures="1" if outcome == "failure" else "0",
                           errors="1" if outcome == "error" else "0",
                           skipped="1" if outcome == "skipped" else "0")
        props = ET.SubElement(suite, "properties")
        ET.SubElement(props, "property", name="java.version", value=java)
        if module == "bridge-integration-tests":
            ET.SubElement(props, "property", name="surefire.test.class.path",
                          value=os.pathsep.join([str(folder / f"spring-boot-{boot}.jar"),
                                               str(folder / f"spring-boot-autoconfigure-{boot}.jar")]))
        case = ET.SubElement(suite, "testcase")
        if outcome:
            ET.SubElement(case, outcome)
        ET.ElementTree(suite).write(path)
        stamp = self.start - 1_000_000_000 if stale else self.start + 1_000_000_000
        os.utime(path, ns=(stamp, stamp))
        return path

    def problems(self):
        return collect_reports(self.root, self.start, 21, "4.2.1")[2]

    def test_fresh_reports(self):
        totals, modules, problems = collect_reports(self.root, self.start, 21, "4.2.1")
        self.assertEqual(problems, [])
        self.assertEqual(totals["tests"], len(MODULES))
        self.assertEqual(len(modules[MODULES[0]]["reports"][0]["sha256"]), 64)

    def test_no_test_evidence(self):
        self.write(MODULES[0]).unlink()
        self.assertTrue(self.problems())

    def test_stale_evidence(self):
        self.write(MODULES[0], stale=True)
        self.assertTrue(any("stale" in s for s in self.problems()))

    def test_wrong_test_jvm(self):
        self.write(MODULES[0], java="17.0.13")
        self.assertTrue(any("JVM" in s for s in self.problems()))

    def test_count_disagreement(self):
        self.write(MODULES[0], bad_count=True)
        self.assertTrue(any("Inconsistent" in s for s in self.problems()))

    def test_failures_errors_skips(self):
        for outcome in ("failure", "error", "skipped"):
            with self.subTest(outcome=outcome):
                self.write(MODULES[0], outcome=outcome)
                self.assertTrue(any("zero failures" in s for s in self.problems()))

    def test_wrong_spring_version(self):
        self.write("bridge-integration-tests", boot="3.5.16")
        self.assertTrue(any("classpath" in s for s in self.problems()))

    def test_java_major(self):
        self.assertEqual(java_major("17.0.15"), 17)
        self.assertEqual(java_major("21.0.13.1"), 21)
        self.assertEqual(java_major("1.8.0_111"), 8)
        with self.assertRaises(ValueError):
            java_major("unknown")


if __name__ == "__main__":
    unittest.main()
