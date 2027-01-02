#!/usr/bin/env python3
"""Optional offline structural-closure comparisons of real migrated companion sets."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

from verify_library_matrix import MANIFEST, ROOT, artifact, digest, invoke

COMPANIONS = ROOT / "docs/compatibility/companion-closure.json"
LIBRARIES = (
    "commons-email:commons-email:1.0",
    "commons-fileupload:commons-fileupload:1.1",
)


def companion_sets(cache, case, source, source_path):
    """Select one explicit ordered classpath and remove exactly the named companion."""
    pins = case["companions"]
    coordinates = [pin["coordinate"] for pin in pins]
    families = [coordinate.rsplit(":", 1)[0] for coordinate in coordinates]
    if (not 2 <= len(pins) <= 255 or len(set(families)) != len(pins)
            or source["coordinate"].rsplit(":", 1)[0] in families
            or coordinates.count(case["omitCoordinate"]) != 1):
        raise ValueError("Companion set must be unique and omit exactly one named dependency")
    selected = [(pin, artifact(cache, pin)) for pin in pins]
    hashes = [pin["sha256"] for pin, _ in selected]
    paths = [path for _, path in selected]
    if (len(set(paths)) != len(paths) or source_path in paths
            or len(set(hashes)) != len(hashes) or source["sha256"] in hashes):
        raise ValueError("Companion paths or bytes duplicate another input")
    omitted = [(pin, path) for pin, path in selected if pin["coordinate"] != case["omitCoordinate"]]
    return {"full": selected, "omitted": omitted}


def verify(cli, migrated, targets):
    code, report = invoke(cli, "verify", migrated, *targets)
    missing = report["missing"]
    if (code not in (0, 1) or report["linkagePassed"] is not (code == 0)
            or not isinstance(missing, list) or bool(missing) != (code == 1)
            or not all(isinstance(finding, str) for finding in missing)):
        raise ValueError("Unexpected Jakarta linkage result")
    return {"linkagePassed": report["linkagePassed"], "missing": missing}


def closure(cli, migrated, targets, hashes, feature):
    code, report = invoke(cli, "closure", migrated, *targets)
    if (code not in (0, 1) or report["closurePassed"] is not (code == 0)
            or report["linkagePassed"] is not None or report["javaFeature"] != feature
            or not isinstance(report["missing"], list) or not isinstance(report["duplicates"], list)
            or bool(report["missing"] or report["duplicates"]) != (code == 1)):
        raise ValueError("Unexpected structural closure result")
    inputs = report["inputs"]
    if (not isinstance(inputs, list) or len(inputs) != len(hashes)
            or any(row["index"] != i or row["sha256"] != expected
                   or type(row["classes"]) is not int or row["classes"] <= 0
                   for i, (row, expected) in enumerate(zip(inputs, hashes), 1))):
        raise ValueError("Closure reported incorrect archive identity/order")
    keys = ("referenceTypes", "resolvedByArchives", "resolvedByJdk")
    if any(type(report[key]) is not int or report[key] < 0 for key in keys):
        raise ValueError("Invalid closure counts")
    resolved = report["resolvedByArchives"] + report["resolvedByJdk"] + len(report["missing"])
    if resolved > report["referenceTypes"] or (not report["duplicates"] and resolved != report["referenceTypes"]):
        raise ValueError("Inconsistent closure counts")
    # No local paths, and Java feature is recorded separately. Preserve every finding.
    return {key: report[key] for key in (
        "closurePassed", "inputs", *keys, "missing", "duplicates")}


def compare(cli, source, source_path, profiles, feature):
    """Transform one input once and compare exact full/omitted static classpaths."""
    code, scan = invoke(cli, "scan", source_path)
    if (code != 0 or scan["eligible"] is not True or scan["inputSha256"] != source["sha256"]
            or scan["blockers"] or not scan["mappings"] or scan["changedClasses"] != source["changedClasses"]):
        raise ValueError("Unexpected scan result for pinned source")
    with tempfile.TemporaryDirectory(prefix="jb-companion-closure-") as temp:
        migrated = Path(temp) / "candidate.jar"
        code, transformed = invoke(cli, "transform", source_path, migrated)
        output_hash = digest(migrated) if migrated.is_file() else None
        if (code != 0 or transformed["inputSha256"] != source["sha256"]
                or not output_hash or transformed["outputSha256"] != output_hash):
            raise ValueError("Transformation failed")
        code, rescanned = invoke(cli, "scan", migrated)
        if (code != 0 or rescanned["inputSha256"] != output_hash or rescanned["eligible"] is not True
                or rescanned["mappings"] or rescanned["blockers"]):
            raise ValueError("Candidate rescan failed")
        results = {}
        for name, companions in profiles.items():
            targets = [path for _, path in companions]
            hashes = [output_hash, *(pin["sha256"] for pin, _ in companions)]
            linkage = verify(cli, migrated, targets)
            if digest(migrated) != output_hash:
                raise ValueError("Linkage verifier changed candidate")
            structural = closure(cli, migrated, targets, hashes, feature)
            if digest(migrated) != output_hash:
                raise ValueError("Closure checker changed candidate")
            results[name] = {"verify": linkage, "closure": structural}
    if digest(source_path) != source["sha256"]:
        raise ValueError("Source artifact changed")
    return {"coordinate": source["coordinate"], "inputSha256": source["sha256"],
            "outputSha256": output_hash, "changedClasses": scan["changedClasses"],
            "mappings": scan["mappings"], "profiles": results}


def differences(case, row):
    issues = []
    if row["outputSha256"] != case["outputSha256"]:
        issues.append(f"{row['coordinate']}: transformed SHA-256 changed")
    for name in ("full", "omitted"):
        for kind in ("verify", "closure"):
            if row["profiles"][name][kind] != case["expected"][name][kind]:
                issues.append(f"{row['coordinate']}/{name}: exact {kind} observation changed")
    return issues


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", required=True, type=Path, help="Trusted Maven-layout local JAR cache")
    parser.add_argument("--cli", required=True, type=Path, help="Trusted locally built shaded CLI")
    parser.add_argument("--report", required=True, type=Path, help="New JSON output outside artifact repositories")
    args = parser.parse_args(argv)
    cache = args.cache.resolve(strict=True)
    cli = args.cli.resolve(strict=True)
    if (args.report.exists() or args.report.is_symlink()
            or args.report.resolve().is_relative_to(cache)
            or args.report.resolve().is_relative_to(ROOT / "maven-repository")):
        parser.error("report must be new and outside artifact repositories")
    manifest = json.loads(COMPANIONS.read_text(encoding="utf-8"))
    primary = json.loads(MANIFEST.read_text(encoding="utf-8"))
    cases = manifest["cases"]
    if manifest["schemaVersion"] != 1 or [case["coordinate"] for case in cases] != list(LIBRARIES):
        raise ValueError("Expected exactly the two pinned real companion scenarios")
    libraries = {entry["coordinate"]: entry for entry in primary["libraries"]}
    known_targets = {entry["coordinate"]: entry["sha256"] for entry in primary["targetApis"]}
    selections = []
    verified = []
    for case in cases:
        source = libraries[case["coordinate"]]
        if source["expected"] != "linkage_pass":
            raise ValueError("Comparison source is not a successful pinned Jakarta-linkage case")
        source_path = artifact(cache, source)
        profiles = companion_sets(cache, case, source, source_path)
        for pin, path in profiles["full"]:
            if pin["coordinate"] in known_targets and pin["sha256"] != known_targets[pin["coordinate"]]:
                raise ValueError("Companion pin contradicts existing primary API pin")
            verified.append((pin, path))
        verified.append((source, source_path))
        selections.append((case, source, source_path, profiles))
    cli_hash = digest(cli)
    version = subprocess.run(["java", "-version"], capture_output=True, text=True, timeout=30, check=True)
    java = version.stderr.strip()
    match = re.search(r'version "(17|21)(?:\.|")', java)
    if not match:
        raise ValueError("Comparison requires JDK 17 or 21 on PATH")
    rows, issues = [], []
    for case, source, source_path, profiles in selections:
        row = compare(cli, source, source_path, profiles, int(match.group(1)))
        row["companions"] = case["companions"]
        row["omittedCoordinate"] = case["omitCoordinate"]
        rows.append(row)
        issues.extend(differences(case, row))
    if digest(cli) != cli_hash or any(digest(path) != pin["sha256"] for pin, path in verified):
        raise ValueError("Pinned artifact or CLI changed during comparison")
    with args.report.open("x", encoding="utf-8") as output:
        json.dump({"schemaVersion": 1, "javaVersion": java, "cliSha256": cli_hash,
                   "libraries": rows, "discrepancies": issues}, output, indent=2)
        output.write("\n")
    print(json.dumps({row["coordinate"]: {name: {
        "closurePassed": profile["closure"]["closurePassed"], "linkagePassed": profile["verify"]["linkagePassed"]}
        for name, profile in row["profiles"].items()} for row in rows}))
    for issue in issues:
        print(issue)
    return int(bool(issues))


if __name__ == "__main__":
    raise SystemExit(main())
