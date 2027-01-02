#!/usr/bin/env python3
"""Offline scan/transform/linkage regression checks on pinned real library JARs."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "docs/compatibility/library-matrix.json"
COORDINATE = re.compile(r"[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def artifact(cache, entry):
    coordinate = entry["coordinate"]
    if not COORDINATE.fullmatch(coordinate):
        raise ValueError(f"Invalid coordinate: {coordinate}")
    group, name, version = coordinate.split(":")
    relative = Path(*group.split("."), name, version, f"{name}-{version}.jar")
    path = (cache / relative).resolve(strict=True)
    if not path.is_relative_to(cache) or digest(path) != entry["sha256"]:
        raise ValueError(f"Checksum or path mismatch: {coordinate}")
    return path


def invoke(cli, command, *args):
    result = subprocess.run(
        ["java", "-Xmx512m", "-jar", str(cli), command, *map(str, args), "--json"],
        capture_output=True, text=True, timeout=90, check=False,
    )
    if result.returncode not in (0, 1, 2):
        raise ValueError(f"{command} error ({result.returncode}): {result.stderr[:500]}")
    report = json.loads(result.stdout)
    if report.get("schemaVersion") != 1 or report.get("command") != command:
        raise ValueError(f"Unexpected {command} result")
    return result.returncode, report


def check(cli, entry, jar, targets):
    code, scan = invoke(cli, "scan", jar)
    if scan["inputSha256"] != entry["sha256"] or (code == 0) != scan["eligible"]:
        raise ValueError("Invalid scan result")
    record = {"coordinate": entry["coordinate"], "classes": scan["classes"],
              "changedClasses": scan["changedClasses"], "mappings": scan["mappings"],
              "blockers": scan["blockers"]}
    with tempfile.TemporaryDirectory(prefix="jb-library-") as temp:
        output = Path(temp) / "migrated.jar"
        if not scan["eligible"]:
            code, report = invoke(cli, "transform", jar, output)
            if (code != 2 or report.get("error") != "transformation_blocked"
                    or report.get("eligible") is not False or output.exists()):
                raise ValueError("Blocked library was transformed")
            record["status"] = "blocked"
        elif not scan["mappings"]:
            record["status"] = "no_mapping"
        else:
            code, transform = invoke(cli, "transform", jar, output)
            if code != 0 or digest(output) != transform["outputSha256"]:
                raise ValueError("Transformation failed")
            record["outputSha256"] = transform["outputSha256"]
            code, after = invoke(cli, "scan", output)
            if code != 0 or after["mappings"]:
                raise ValueError("Output still contains mapped references")
            negative_code, negative = invoke(cli, "verify", output)
            if (negative_code != 1 or negative.get("linkagePassed") is not False
                    or not negative.get("missing")):
                raise ValueError("Missing-target control did not fail with findings")
            record["missingTargetRefused"] = True
            code, verify = invoke(cli, "verify", output, *targets)
            if (code == 0) != verify["linkagePassed"]:
                raise ValueError("Inconsistent linkage result")
            record["status"] = "linkage_pass" if code == 0 else "linkage_fail"
            record["missing"] = verify["missing"]
    if digest(jar) != entry["sha256"]:
        raise ValueError("Input modified")
    return record


def check_entry(cli, item, targets):
    try:
        return check(cli, item[0], item[1], targets)
    except Exception as exc:
        raise ValueError(f"{item[0]['coordinate']}: {exc}") from exc


def profile_targets(manifest, profile, cache):
    """Replace exactly one pinned API version, never add a second API for that family."""
    replacement = profile["replacement"]
    old = replacement["from"]
    new = replacement["to"]
    old_parts = old.split(":")
    new_parts = new["coordinate"].split(":")
    if (not COORDINATE.fullmatch(old) or not COORDINATE.fullmatch(new["coordinate"])
            or old_parts[:2] != new_parts[:2] or old == new["coordinate"]):
        raise ValueError("Profile replacement must change only the API version")
    primary = manifest["targetApis"]
    family = old_parts[:2]
    if sum(entry["coordinate"].split(":")[:2] == family for entry in primary) != 1:
        raise ValueError("Profile API family must occur exactly once in primary targets")
    if not any(entry["coordinate"] == old for entry in primary):
        raise ValueError("Profile source coordinate is not a pinned primary API")
    selected = [new if entry["coordinate"] == old else entry for entry in primary]
    return [artifact(cache, entry) for entry in selected], [entry["coordinate"] for entry in selected]


def check_profiles(cli, manifest, cache, entries, primary_results):
    """Supplementary cases cannot alter primary records, counts, or failure expectations."""
    libraries = {entry["coordinate"]: (entry, jar) for entry, jar in entries}
    primary = {row["coordinate"]: row for row in primary_results}
    reports, discrepancies, names = [], [], set()
    for profile in manifest.get("targetProfiles", []):
        name = profile["name"]
        if not name or name in names:
            raise ValueError("Profile name must be nonempty and unique")
        names.add(name)
        targets, coordinates = profile_targets(manifest, profile, cache)
        rows, seen = [], set()
        for case in profile["cases"]:
            coordinate = case["coordinate"]
            if coordinate in seen:
                raise ValueError("Duplicate profile case: " + coordinate)
            seen.add(coordinate)
            entry, jar = libraries[coordinate]
            original = primary[coordinate]
            if (original["status"] != case["primaryExpected"]
                    or sorted(original.get("missing", [])) != sorted(case["primaryMissing"])):
                discrepancies.append(f"{name}/{coordinate}: primary linkage findings changed")
            result = check_entry(cli, (entry, jar), targets)
            if result["status"] != case["expected"]:
                discrepancies.append(f"{name}/{coordinate}: {case['expected']} != {result['status']}")
            if result["changedClasses"] != entry["changedClasses"]:
                discrepancies.append(f"{name}/{coordinate}: changedClasses count differs")
            if (not original.get("outputSha256")
                    or result.get("outputSha256") != original["outputSha256"]):
                discrepancies.append(f"{name}/{coordinate}: migrated archive digest differs")
            if case["expected"] == "linkage_pass" and (
                    result.get("missing") != [] or result.get("missingTargetRefused") is not True):
                discrepancies.append(f"{name}/{coordinate}: positive linkage controls missing")
            rows.append(result)
        reports.append({"name": name, "targetApis": coordinates, "libraries": rows})
    return reports, discrepancies


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", required=True, type=Path, help="Maven-layout local JAR directory")
    parser.add_argument("--cli", required=True, type=Path, help="Locally built shaded bridge CLI")
    parser.add_argument("--report", required=True, type=Path, help="New JSON report path")
    args = parser.parse_args()
    cache = args.cache.resolve(strict=True)
    cli = args.cli.resolve(strict=True)
    manifest = json.loads(MANIFEST.read_text())
    targets = [artifact(cache, entry) for entry in manifest["targetApis"]]
    entries = [(entry, artifact(cache, entry)) for entry in manifest["libraries"]]
    with ThreadPoolExecutor(max_workers=2) as pool:
        result = list(pool.map(lambda item: check_entry(cli, item, targets), entries))
    discrepancies = []
    for (entry, _), record in zip(entries, result):
        if entry.get("expected") != record["status"]:
            discrepancies.append(f"{entry['coordinate']}: {entry.get('expected')} != {record['status']}")
        if entry.get("changedClasses") != record["changedClasses"]:
            discrepancies.append(f"{entry['coordinate']}: changedClasses count differs")
    profiles, profile_discrepancies = check_profiles(cli, manifest, cache, entries, result)
    discrepancies.extend(profile_discrepancies)
    summary = {status: sum(row["status"] == status for row in result)
               for status in ("blocked", "no_mapping", "linkage_pass", "linkage_fail")}
    with args.report.open("x", encoding="utf-8") as report:
        json.dump({"schemaVersion": 1, "summary": summary, "libraries": result,
                   "profiles": profiles, "discrepancies": discrepancies}, report, indent=2)
        report.write("\n")
    print(json.dumps(summary))
    for profile in profiles:
        print(json.dumps({"profile": profile["name"],
                          "results": {row["coordinate"]: row["status"] for row in profile["libraries"]}}))
    for issue in discrepancies:
        print(issue)
    return int(bool(discrepancies))


if __name__ == "__main__":
    raise SystemExit(main())
