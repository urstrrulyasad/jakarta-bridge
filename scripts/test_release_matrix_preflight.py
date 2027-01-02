"""Retained matrix consistency, privacy and refusal tests without executing JARs."""
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

import release_matrix_preflight as matrix
import release_preflight as candidate
import release_snapshot as snapshot
import verify_baseline as baseline


class MatrixTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.home = Path(self.tmp.name)
        self.root = self.home / "checkout"
        self.root.mkdir()
        self.evidence = self.home / "matrix"
        self.evidence.mkdir()
        self.source = {"commit": "a" * 40, "dirty": False}
        self.version = "0.2.0"
        self.started = 1_700_000_000_000_000_000
        self.stamp = self.started + 100_000_000
        self.parent = (f"<groupId>{candidate.GROUP}</groupId><artifactId>jakarta-bridge</artifactId>"
                       f"<version>{self.version}</version>")
        modules = "".join(f"<module>{name}</module>" for name in baseline.MODULES)
        (self.root / "pom.xml").write_text(f"<project>{self.parent}<modules>{modules}</modules>"
            "<properties><spring-boot.version>4.2.1</spring-boot.version></properties></project>")
        for module in baseline.MODULES:
            (self.root / module / "target/surefire-reports").mkdir(parents=True)
            (self.root / module / "pom.xml").write_text(
                f"<project><parent>{self.parent}</parent><artifactId>{module}</artifactId></project>")
        for jdk, spring in matrix.CELLS:
            self.make_cell(jdk, spring)

    def new_jar(self, module, suffix, jdk):
        path = self.root / module / "target" / f"{module}-{self.version}{suffix}.jar"
        with zipfile.ZipFile(path, "w") as jar:
            for name in ([module, "bridge-core"] if suffix else [module]):
                info = zipfile.ZipInfo(f"META-INF/maven/{candidate.GROUP}/{name}/pom.properties")
                jar.writestr(info, f"artifactId={name}\ngroupId={candidate.GROUP}\nversion={self.version}\n")
            if module == "bridge-core":
                # A genuine cross-JDK byte difference must be recorded, not hidden.
                jar.writestr(zipfile.ZipInfo("variant.txt"), str(jdk))
        os.utime(path, ns=(self.stamp, self.stamp))

    def make_cell(self, jdk, spring):
        for module in baseline.MODULES:
            report = self.root / module / "target/surefire-reports/TEST-Sample.xml"
            suite = ET.Element("testsuite", tests="1", failures="0", errors="0", skipped="0",
                               name="SECRET_SUITE_NAME")
            properties = ET.SubElement(suite, "properties")
            ET.SubElement(properties, "property", name="java.version", value=f"{jdk}.0.1")
            ET.SubElement(properties, "property", name="SECRET_ENVIRONMENT", value="must-not-retain")
            if module == "bridge-integration-tests":
                ET.SubElement(properties, "property", name="surefire.test.class.path", value=os.pathsep.join(
                    [f"/SECRET_PATH/spring-boot-{spring}.jar", f"/SECRET_PATH/spring-boot-autoconfigure-{spring}.jar"]))
            case = ET.SubElement(suite, "testcase", name="SECRET_CASE", classname="SECRET_CLASS")
            ET.SubElement(case, "system-out").text = "SECRET_OUTPUT"
            ET.ElementTree(suite).write(report)
            os.utime(report, ns=(self.stamp, self.stamp))
            if module != "bridge-integration-tests":
                for suffix in (("", "-all") if module == "bridge-cli" else ("",)):
                    self.new_jar(module, suffix, jdk)
        retained = []
        totals, modules, problems = baseline.collect_reports(
            self.root, self.started, jdk, spring, retained)
        self.assertFalse(problems)
        hashes = baseline.artifact_hashes(self.root, self.version, self.started)
        cell = self.evidence / matrix.cell_name(jdk, spring)
        cell.mkdir()
        (cell / "maven.log").write_text("fixture log")
        (cell / "SHA256SUMS").write_text(baseline.manifest(hashes))
        result = dict(schema_version=1, kind="jakartabridge.maven-verify", status="PASSED", exit_code=0,
                      source=self.source, problems=problems, project_version=self.version,
                      build_started_ns=self.started, jdk_requested=jdk, spring_boot_version=spring,
                      spring_boot_requested=spring, maven_java_version=f"{jdk}.0.1", maven_version="3.9.12",
                      started_at=dt.datetime.fromtimestamp(self.started/1e9 - 1, dt.timezone.utc).isoformat(),
                      finished_at=dt.datetime.fromtimestamp(self.started/1e9 + 1, dt.timezone.utc).isoformat(),
                      command=["mvn", "--offline", "-Dspring-boot.version="+spring, "-DskipTests=false",
                               "-Dmaven.test.skip=false", "-DskipITs=false", "clean", "verify"],
                      totals=totals, modules=modules, artifacts=hashes,
                      log={"sha256": baseline.digest(cell / "maven.log")},
                      snapshot=snapshot.retain_snapshot(self.root, cell, hashes, retained, self.started))
        (cell / "result.json").write_text(json.dumps(result))

    def check(self):
        return matrix.check_matrix(self.root, self.evidence, self.version, self.source)

    def first_cell(self):
        return self.evidence / matrix.cell_name(*matrix.CELLS[0])

    def update(self, function):
        path = self.first_cell() / "result.json"
        result = json.loads(path.read_text())
        function(result)
        path.write_text(json.dumps(result))

    def mutate_suite(self, function):
        path = self.first_cell() / "snapshot/suites.json"
        rows = json.loads(path.read_text())
        function(rows)
        path.write_text(json.dumps(rows))
        self.update(lambda result: result["snapshot"].update(suite_sha256=baseline.digest(path)))

    def test_all_cells_and_real_byte_groups_after_live_reports_overwritten(self):
        result = self.check()
        self.assertEqual(8, len(result["cells"]))
        groups = result["artifact_digest_groups"]
        core = groups[f"bridge-core/target/bridge-core-{self.version}.jar"]
        self.assertEqual([4,4], sorted(len(group["cells"]) for group in core))
        cli = groups[f"bridge-cli/target/bridge-cli-{self.version}-all.jar"]
        self.assertEqual(8, len(cli[0]["cells"]))
        # Live checkout products are disposable; old cells remain recheckable.
        for module in baseline.MODULES:
            (self.root / module / "target/surefire-reports/TEST-Sample.xml").unlink()
        self.assertEqual(result, self.check())

    def test_minimal_capture_excludes_secrets_and_test_names(self):
        path = self.first_cell() / "snapshot/suites.json"
        content = path.read_text()
        self.assertNotIn("SECRET", content)
        self.assertNotIn("must-not-retain", content)
        if os.name == "posix":
            self.assertEqual(0, path.stat().st_mode & 0o077)

    def test_capture_report_and_artifact_bounds(self):
        with patch.object(baseline, "MAX_REPORT", 1):
            _, _, problems = baseline.collect_reports(self.root, self.started, 21, "4.2.1", [])
        self.assertTrue(problems)
        self.assertTrue(any("limit" in problem for problem in problems))
        retained = []
        _, _, problems = baseline.collect_reports(self.root, self.started, 21, "4.2.1", retained)
        self.assertFalse(problems)
        outside = self.home / "bounded"
        outside.mkdir()
        hashes = baseline.artifact_hashes(self.root, self.version, self.started)
        with patch.object(snapshot, "MAX_JAR", 1):
            with self.assertRaisesRegex(ValueError, "oversized"):
                snapshot.retain_snapshot(self.root, outside, hashes, retained, self.started)

    def test_cli_writes_new_private_report(self):
        report = self.home / "matrix-report.json"
        with patch.object(baseline, "ROOT", self.root), patch.object(baseline, "source", return_value=self.source):
            self.assertEqual(0, matrix.main(["--version", self.version, "--evidence-root",
                                             str(self.evidence), "--report", str(report)]))
            self.assertEqual(1, matrix.main(["--version", self.version, "--evidence-root",
                                             str(self.evidence), "--report", str(report)]))
        self.assertEqual(8, len(json.loads(report.read_text())["cells"]))

    def test_missing_and_mixed_cell_fail(self):
        self.first_cell().rename(self.evidence / "wrong-cell")
        with self.assertRaisesRegex(ValueError, "Matrix cell set"):
            self.check()

    def test_dirty_source_refused(self):
        self.source["dirty"] = True
        with self.assertRaisesRegex(ValueError, "clean Git"):
            self.check()

    def test_mixed_commit_refused(self):
        self.update(lambda result: result["source"].update(commit="b"*40))
        with self.assertRaisesRegex(ValueError, "same clean commit"):
            self.check()

    def test_wrong_jdk_and_spring_refused(self):
        self.update(lambda result: result.update(spring_boot_version="4.2.1"))
        with self.assertRaisesRegex(ValueError, "Wrong retained JDK/Spring"):
            self.check()

    def test_nonoffline_evidence_refused(self):
        self.update(lambda result: result["command"].remove("--offline"))
        with self.assertRaisesRegex(ValueError, "offline clean verify"):
            self.check()

    def test_unretained_baseline_refused(self):
        self.update(lambda result: result.pop("snapshot"))
        with self.assertRaisesRegex(ValueError, "snapshot"):
            self.check()

    def test_stale_suite_even_with_updated_checksum_refused(self):
        self.mutate_suite(lambda rows: rows[0].update(mtime_ns=self.started-1))
        with self.assertRaisesRegex(ValueError, "stale"):
            self.check()

    def test_incorrect_counts_even_with_updated_checksum_refused(self):
        self.mutate_suite(lambda rows: rows[0]["outcomes"].append("passed"))
        with self.assertRaisesRegex(ValueError, "differs"):
            self.check()

    def test_tampered_suite_hash_refused(self):
        path = self.first_cell() / "snapshot/suites.json"
        path.write_text(path.read_text() + " ")
        with self.assertRaisesRegex(ValueError, "suite checksum"):
            self.check()

    def test_missing_artifact_refused(self):
        (self.first_cell() / "snapshot/bridge-core/target" / f"bridge-core-{self.version}.jar").unlink()
        with self.assertRaisesRegex(ValueError, "snapshot file set"):
            self.check()

    def test_changed_artifact_refused(self):
        path = self.first_cell() / "snapshot/bridge-core/target" / f"bridge-core-{self.version}.jar"
        path.write_bytes(b"changed")
        os.utime(path, ns=(self.stamp, self.stamp))
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            self.check()

    def test_log_and_extra_snapshot_refused(self):
        (self.first_cell() / "maven.log").write_text("changed")
        with self.assertRaisesRegex(ValueError, "log checksum"):
            self.check()
        (self.first_cell() / "maven.log").write_text("fixture log")
        (self.first_cell() / "snapshot/unexpected.txt").write_text("unexpected")
        with self.assertRaisesRegex(ValueError, "snapshot file set"):
            self.check()


if __name__ == "__main__":
    unittest.main()
