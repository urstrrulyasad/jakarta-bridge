"""Offline consistency check for the final Maven build. Never runs Maven or JARs."""
import argparse
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

import verify_baseline as baseline

GROUP = "io.github.urstrrulyasad.jakartabridge"


def coordinates(root, expected):
    pom = ET.parse(root / "pom.xml")
    version = pom.findtext("./{*}version")
    if version == "0.1.0":
        raise ValueError("0.1.0 is the published preview. Assign new release coordinates before rebuilding.")
    if version != expected or not re.fullmatch(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}", expected):
        raise ValueError(f"Expected stable version {expected}, found {version} in pom.xml")
    if tuple(map(int, version.split("."))) <= (0, 1, 0):
        raise ValueError("Version must be newer than 0.1.0")
    if set(x.text for x in pom.findall("./{*}modules/{*}module")) != set(baseline.MODULES):
        raise ValueError("Unexpected reactor modules; review the release artifact list")
    parent = {"groupId": GROUP, "artifactId": "jakarta-bridge", "version": version}
    for key, value in parent.items():
        if pom.findtext("./{*}" + key) != value:
            raise ValueError(f"Unexpected root {key}")
    for module in baseline.MODULES:
        child = ET.parse(root / module / "pom.xml")
        for key, value in parent.items():
            if child.findtext("./{*}parent/{*}" + key) != value:
                raise ValueError(f"{module}: parent {key} must be {value}")
            effective = module if key == "artifactId" else value
            default = None if key == "artifactId" else value
            if child.findtext("./{*}" + key, default) != effective:
                raise ValueError(f"{module}: expected {key}={effective}")
    return pom.findtext("./{*}properties/{*}spring-boot.version")


def check_jar(path, version):
    module = path.parent.parent.name
    required = [module]
    if path.name == f"bridge-cli-{version}-all.jar":
        required.append("bridge-core")
    with zipfile.ZipFile(path) as jar:
        for artifact in required:
            name = f"META-INF/maven/{GROUP}/{artifact}/pom.properties"
            if jar.namelist().count(name) != 1 or jar.getinfo(name).file_size > 4096:
                raise ValueError(f"{path}: missing or ambiguous {artifact} metadata")
            lines = jar.read(name).decode("utf-8").splitlines()
            if sorted(lines) != [f"artifactId={artifact}", f"groupId={GROUP}", f"version={version}"]:
                raise ValueError(f"{path}: embedded {artifact} coordinates differ from POM")


def check(root, evidence, version, source):
    spring = coordinates(root, version)
    result = json.loads((evidence / "result.json").read_text(encoding="utf-8"))
    if (not isinstance(result, dict) or result.get("kind") != "jakartabridge.maven-verify"
            or result.get("status") != "PASSED" or result.get("exit_code") != 0
            or result.get("problems") != [] or result.get("project_version") != version):
        raise ValueError("Run a successful verify_baseline.py for this version")
    if not source["commit"] or source["dirty"] is not False or source != result["source"]:
        raise ValueError("Require baseline and checkout at the same clean Git commit")
    started, jdk = result["build_started_ns"], result["jdk_requested"]
    if not isinstance(started, int) or started <= 0 or jdk not in (17, 21) or not spring or spring != result["spring_boot_version"]:
        raise ValueError("Rebuild with a supported JDK and the POM default Spring Boot")
    if baseline.digest(evidence / "maven.log") != result["log"]["sha256"]:
        raise ValueError("Maven log checksum mismatch")
    totals, modules, problems = baseline.collect_reports(root, started, jdk, spring)
    if problems:
        raise ValueError("; ".join(problems))
    if totals != result["totals"] or modules != result["modules"]:
        raise ValueError("Surefire evidence changed; rerun the baseline")
    hashes = baseline.artifact_hashes(root, version, started)
    if hashes != result["artifacts"] or baseline.manifest(hashes) != (evidence / "SHA256SUMS").read_text(encoding="utf-8"):
        raise ValueError("Artifact or SHA256SUMS mismatch; rebuild before staging")
    for path in hashes:
        check_jar(root / path, version)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--evidence", required=True, type=Path)
    args = parser.parse_args()
    try:
        check(baseline.ROOT, args.evidence, args.version, baseline.source())
    except (OSError, ValueError, TypeError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
        print(f"BLOCKED: {error}", file=sys.stderr)
        return 1
    print(f"Verified local Maven candidate {args.version}; not publication approval")
    return 0


if __name__ == "__main__":
    sys.exit(main())
