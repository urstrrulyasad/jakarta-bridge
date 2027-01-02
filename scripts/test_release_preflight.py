import json
import unittest
import zipfile

import release_preflight as gate
import test_verify_baseline as fixtures
import verify_baseline as baseline


class CandidateTest(unittest.TestCase):
    def setUp(self):
        fixture = fixtures.ReportsTest()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        root = self.root = fixture.root
        self.source = {"commit": "a" * 40, "dirty": False}
        parent = f"<groupId>{gate.GROUP}</groupId><artifactId>jakarta-bridge</artifactId><version>0.1.1</version>"
        modules = "".join(f"<module>{name}</module>" for name in baseline.MODULES)
        (root / "pom.xml").write_text(
            f"<project>{parent}<modules>{modules}</modules><properties>"
            "<spring-boot.version>4.2.1</spring-boot.version></properties></project>")
        for module in baseline.MODULES:
            (root / module / "pom.xml").write_text(
                f"<project><parent>{parent}</parent><artifactId>{module}</artifactId></project>")
            if module == "bridge-integration-tests":
                continue
            for suffix in (("", "-all") if module == "bridge-cli" else ("",)):
                path = root / module / "target" / f"{module}-0.1.1{suffix}.jar"
                with zipfile.ZipFile(path, "w") as jar:
                    for name in ([module, "bridge-core"] if suffix else [module]):
                        jar.writestr(f"META-INF/maven/{gate.GROUP}/{name}/pom.properties",
                                     f"groupId={gate.GROUP}\nversion=0.1.1\nartifactId={name}\n")
        totals, reports, problems = baseline.collect_reports(root, fixture.start, 21, "4.2.1")
        hashes = baseline.artifact_hashes(root, "0.1.1", fixture.start)
        (root / "SHA256SUMS").write_text(baseline.manifest(hashes))
        (root / "maven.log").write_text("fixture")
        result = dict(kind="jakartabridge.maven-verify", status="PASSED", exit_code=0,
                      source=self.source, problems=problems, project_version="0.1.1",
                      build_started_ns=fixture.start, jdk_requested=21, spring_boot_version="4.2.1",
                      totals=totals, modules=reports, artifacts=hashes,
                      log={"sha256": baseline.digest(root / "maven.log")})
        (root / "result.json").write_text(json.dumps(result))

    def verify(self):
        gate.check(self.root, self.root, "0.1.1", self.source)

    def test_coherent_candidate(self):
        self.verify()

    def test_preview(self):
        pom = self.root / "pom.xml"
        pom.write_text(pom.read_text().replace("0.1.1", "0.1.0"))
        with self.assertRaisesRegex(ValueError, "published preview"):
            self.verify()

    def test_wrong_commit(self):
        self.source["commit"] = "b" * 40
        with self.assertRaisesRegex(ValueError, "clean Git"):
            self.verify()

    def test_missing_plugin_evidence(self):
        (self.root / "bridge-maven-plugin/target/surefire-reports/TEST-Sample.xml").unlink()
        with self.assertRaisesRegex(ValueError, "no fresh"):
            self.verify()

    def test_manifest_substitution(self):
        (self.root / "SHA256SUMS").write_text("old")
        with self.assertRaisesRegex(ValueError, "SHA256SUMS"):
            self.verify()

    def test_changed_jar(self):
        (self.root / "bridge-core/target/bridge-core-0.1.1.jar").write_bytes(b"old")
        with self.assertRaisesRegex(ValueError, "Artifact"):
            self.verify()

    def test_renamed_jar(self):
        with self.assertRaisesRegex(ValueError, "embedded"):
            gate.check_jar(self.root / "bridge-core/target/bridge-core-0.1.1.jar", "0.1.2")
