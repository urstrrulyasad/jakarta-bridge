#!/usr/bin/env python3
"""Optional offline comparison of Jakarta EE 10 and EE 11 API sets for seven Spring JARs."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

from verify_library_matrix import COORDINATE, MANIFEST, ROOT, artifact, digest, invoke

PLATFORMS = ROOT / "docs/compatibility/platform-matrix.json"
EE10 = "jakarta.platform:jakarta.jakartaee-api:10.0.0"
EE11 = "jakarta.platform:jakarta.jakartaee-api:11.0.0"
POM = "META-INF/maven/jakarta.platform/jakarta.jakartaee-api/pom.xml"
CASES = ("org.springframework:spring-webmvc:5.3.39",
         "org.springframework:spring-webmvc:3.2.18.RELEASE",
         "org.springframework:spring-context:5.3.39",
         "org.springframework:spring-context:3.2.18.RELEASE",
         "org.springframework:spring-orm:5.3.39",
         "org.springframework:spring-orm:3.2.18.RELEASE",
         "org.springframework:spring-tx:5.3.39")


def declared_components(aggregator):
    """Read the pinned EE11 aggregator's flattened direct compile dependency declarations."""
    with zipfile.ZipFile(aggregator) as jar:
        if any(name.endswith(".class") for name in jar.namelist()):
            raise ValueError("EE11 aggregator is not class-empty")
        if jar.namelist().count(POM) != 1 or jar.getinfo(POM).file_size > 1024 * 1024:
            raise ValueError("Missing or oversized EE11 embedded POM")
        data = jar.read(POM)
    if b"<!DOCTYPE" in data.upper() or b"<!ENTITY" in data.upper():
        raise ValueError("Unsafe aggregator POM")
    pom = ET.fromstring(data)
    if ":".join(pom.findtext("./{*}" + key, "") for key in (
            "groupId", "artifactId", "version")) != EE11:
        raise ValueError("Unexpected embedded platform coordinates")
    components = []
    families = set()
    for dependency in pom.findall("./{*}dependencies/{*}dependency"):
        if dependency.findtext("./{*}scope", "compile") != "compile":
            continue
        group, name, version = (dependency.findtext("./{*}" + key, "")
                                for key in ("groupId", "artifactId", "version"))
        if group == "jakarta.platform":
            # Platform aggregator coordinates are not class providers.
            continue
        coordinate = ":".join((group, name, version))
        if (not COORDINATE.fullmatch(coordinate)
                or dependency.findtext("./{*}type", "jar") != "jar"
                or dependency.findtext("./{*}classifier") is not None
                or dependency.findtext("./{*}optional", "false") != "false"
                or (group, name) in families):
            raise ValueError("Ambiguous or nonliteral EE11 component declaration")
        families.add((group, name))
        components.append(coordinate)
    if len(components) != 30:
        raise ValueError("Expected exactly 30 non-platform EE11 components")
    return components


def target_sets(cache, manifest):
    """Resolve and verify each pin; never combine the two API sets."""
    if manifest["schemaVersion"] != 1 or manifest["ee10"]["coordinate"] != EE10 \
            or manifest["ee11Aggregator"]["coordinate"] != EE11:
        raise ValueError("Unexpected platform matrix/coordinates")
    ten = artifact(cache, manifest["ee10"])
    aggregator = artifact(cache, manifest["ee11Aggregator"])
    components = manifest["ee11Components"]
    if [row["coordinate"] for row in components] != declared_components(aggregator):
        raise ValueError("EE11 component pins do not match embedded POM in declaration order")
    eleven = [artifact(cache, entry) for entry in components]
    if len(set(eleven)) != 30 or ten in eleven or aggregator in eleven:
        raise ValueError("Overlapping or duplicate platform API classpath")
    return {
        "ee10": [(manifest["ee10"], ten)],
        "ee11": list(zip(components, eleven)),
    }, (manifest["ee11Aggregator"], aggregator)


def verification(cli, output, paths):
    code, report = invoke(cli, "verify", output, *paths)
    findings = report["missing"]
    if (code not in (0, 1) or not isinstance(findings, list)
            or any(not isinstance(finding, str) for finding in findings)
            or report["linkagePassed"] is not (code == 0)
            or bool(findings) != (code == 1)):
        raise ValueError("Malformed or inconsistent linkage verification")
    return {"status": "linkage_pass" if code == 0 else "linkage_fail", "missing": sorted(findings)}


def compare(cli, entry, jar, profiles):
    """Transform once; both outcomes use exactly the same verified output bytes."""
    code, scan = invoke(cli, "scan", jar)
    if (code != 0 or scan["eligible"] is not True or scan["inputSha256"] != entry["sha256"]
            or not scan["mappings"] or scan["blockers"]
            or scan["changedClasses"] != entry["changedClasses"]):
        raise ValueError(f"{entry['coordinate']}: unexpected primary transformation eligibility")
    with tempfile.TemporaryDirectory(prefix="jb-platform-") as temp:
        output = Path(temp) / "migrated.jar"
        code, transform = invoke(cli, "transform", jar, output)
        output_digest = digest(output) if output.is_file() else None
        if (code != 0 or transform["inputSha256"] != entry["sha256"]
                or not output_digest or transform["outputSha256"] != output_digest):
            raise ValueError("Transformation failed")
        code, after = invoke(cli, "scan", output)
        if (code != 0 or after["eligible"] is not True or after["inputSha256"] != output_digest
                or after["mappings"] or after["blockers"]):
            raise ValueError("Output rescan failed")
        negative = verification(cli, output, [])
        if negative["status"] != "linkage_fail":
            raise ValueError("Missing-target control did not fail")
        results = {}
        for name, targets in profiles.items():
            results[name] = verification(cli, output, [path for _, path in targets])
            if digest(output) != output_digest:
                raise ValueError("Verification mutated candidate")
    if digest(jar) != entry["sha256"]:
        raise ValueError("Input library changed")
    return {"coordinate": entry["coordinate"], "inputSha256": entry["sha256"],
            "outputSha256": output_digest, "changedClasses": scan["changedClasses"],
            "classes": scan["classes"], "mappings": scan["mappings"],
            "missingTargetRefused": True, "missingTargetFindings": negative["missing"],
            "profiles": results}


def discrepancies(case, row):
    issues = []
    for name in ("ee10", "ee11"):
        result = row["profiles"][name]
        expected = case[name]
        if result["status"] != expected["status"]:
            issues.append(f"{row['coordinate']}/{name}: expected {expected['status']}; observed {result['status']}")
        if sorted(expected["missing"]) != result["missing"]:
            issues.append(f"{row['coordinate']}/{name}: exact linkage findings changed")
    if sorted(case["missingTargetFindings"]) != row["missingTargetFindings"]:
        issues.append(f"{row['coordinate']}: exact missing-target control findings changed")
    return issues


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", required=True, type=Path, help="Trusted Maven-layout local JAR cache")
    parser.add_argument("--cli", required=True, type=Path, help="Trusted locally built shaded CLI")
    parser.add_argument("--report", required=True, type=Path, help="New JSON output outside the cache")
    args = parser.parse_args(argv)
    cache = args.cache.resolve(strict=True)
    cli = args.cli.resolve(strict=True)
    if (args.report.exists() or args.report.is_symlink()
            or args.report.resolve().is_relative_to(cache)
            or args.report.resolve().is_relative_to(ROOT / "maven-repository")):
        parser.error("report must be new and outside artifact repositories")
    manifest = json.loads(PLATFORMS.read_text(encoding="utf-8"))
    primary = json.loads(MANIFEST.read_text(encoding="utf-8"))
    cases = manifest["cases"]
    if [case["coordinate"] for case in cases] != list(CASES):
        raise ValueError("Expected exactly the seven pinned Spring comparison cases")
    profiles, aggregator = target_sets(cache, manifest)
    libraries = {entry["coordinate"]: entry for entry in primary["libraries"]}
    entries = [(libraries[coordinate], artifact(cache, libraries[coordinate])) for coordinate in CASES]
    cli_hash = digest(cli)
    version = subprocess.run(["java", "-version"], capture_output=True, text=True, timeout=30, check=True)
    java = version.stderr.strip()
    if not re.search(r'version "(?:17|21)(?:\.|")', java):
        raise ValueError("Comparison requires Java 17 or 21 on PATH")
    rows, issues = [], []
    for case, (entry, path) in zip(cases, entries):
        row = compare(cli, entry, path, profiles)
        rows.append(row)
        issues.extend(discrepancies(case, row))
    verified = [*entries, aggregator, *profiles["ee10"], *profiles["ee11"]]
    if digest(cli) != cli_hash or any(digest(path) != entry["sha256"] for entry, path in verified):
        raise ValueError("Pinned input or CLI changed during comparison")
    with args.report.open("x", encoding="utf-8") as output:
        json.dump({"schemaVersion": 1, "javaVersion": java, "cliSha256": cli_hash,
                   "ee11AggregatorMetadataOnly": aggregator[0],
                   "targetApis": {name: [entry for entry, _ in values] for name, values in profiles.items()},
                   "libraries": rows, "discrepancies": issues}, output, indent=2)
        output.write("\n")
    print(json.dumps({row["coordinate"]: {name: result["status"] for name, result in row["profiles"].items()}
                      for row in rows}))
    for issue in issues:
        print(issue)
    return int(bool(issues))


if __name__ == "__main__":
    raise SystemExit(main())
