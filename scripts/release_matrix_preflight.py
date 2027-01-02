#!/usr/bin/env python3
"""Offline consistency review of all eight retained JDK/Spring build snapshots."""
import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

import release_preflight as candidate
import release_snapshot as snapshot
import verify_baseline as baseline

# Update alongside the deliberately fixed compatibility matrix in CI.
JDKS = (17, 21)
SPRINGS = ("3.5.16", "4.0.11", "4.1.4", "4.2.1")
CELLS = tuple((jdk, spring) for jdk in JDKS for spring in SPRINGS)
MAX_RESULT = 4 * 1024 * 1024
MAX_LOG = 64 * 1024 * 1024


def cell_name(jdk, spring):
    return f"jdk{jdk}-boot{spring}"


def sha(value):
    return isinstance(value, str) and snapshot.SHA256.fullmatch(value)


def read_json(path, limit):
    return json.loads(snapshot.bounded_bytes(path, limit))


def check_suite_rows(result, saved, jdk, spring):
    """Re-derive counts from the sanitized capture, not the overwritten live reports."""
    if not isinstance(saved, list) or not 1 <= len(saved) <= snapshot.MAX_SUITES:
        raise ValueError("Invalid sanitized suite list")
    records = {}
    total_cases = 0
    for row in saved:
        if (not isinstance(row, dict) or set(row) != {"path", "raw_sha256", "mtime_ns", "java_version",
                 "spring_boot_classpath_versions", "outcomes"} or not isinstance(row["path"], str)
                or row["path"] in records or not sha(row["raw_sha256"])
                or type(row["mtime_ns"]) is not int or row["mtime_ns"] < result["build_started_ns"]
                or row["mtime_ns"] > int(dt.datetime.fromisoformat(result["finished_at"]).timestamp() * 1e9) + 10**9
                or not snapshot.VERSION.fullmatch(row["java_version"])
                or baseline.java_major(row["java_version"]) != jdk):
            raise ValueError("Invalid, stale or duplicate sanitized suite")
        counts = snapshot.counts_from_outcomes(row["outcomes"])
        total_cases += counts["tests"]
        if total_cases > snapshot.MAX_CASES:
            raise ValueError("Sanitized testcase limit")
        records[row["path"]] = (row, counts)
    if set(result["modules"]) != set(baseline.MODULES):
        raise ValueError("Retained module set differs from reactor")
    totals = dict.fromkeys(snapshot.COUNTERS, 0)
    for module in baseline.MODULES:
        previous = result["modules"][module]
        counts = dict.fromkeys(snapshot.COUNTERS, 0)
        if not previous["reports"]:
            raise ValueError(f"{module}: missing captured suites")
        for report in previous["reports"]:
            path = Path(report["path"])
            if (len(path.parts) != 4 or path.parts[:3] != (module, "target", "surefire-reports")
                    or not path.name.startswith("TEST-") or not path.name.endswith(".xml")):
                raise ValueError("Unexpected captured report path")
            row, observed = records.pop(report["path"])
            expected_boot = {"spring-boot": spring, "spring-boot-autoconfigure": spring} \
                if module == "bridge-integration-tests" else None
            if (report["sha256"] != row["raw_sha256"] or report["java_version"] != row["java_version"]
                    or report["spring_boot_classpath_versions"] != expected_boot
                    or row["spring_boot_classpath_versions"] != expected_boot
                    or any(report[key] != observed[key] for key in snapshot.COUNTERS)):
                raise ValueError(f"{module}: captured report differs from sanitized evidence")
            for key in counts:
                counts[key] += observed[key]
        if counts["tests"] <= 0 or any(previous[key] != counts[key] for key in counts):
            raise ValueError(f"{module}: inconsistent retained module counts")
        for key in counts:
            totals[key] += counts[key]
    if records or result["totals"] != totals or any(totals[key] for key in ("failures", "errors", "skipped")):
        raise ValueError("Incomplete or inconsistent retained reactor results")
    return totals


def check_timestamps(result):
    started = dt.datetime.fromisoformat(result["started_at"])
    finished = dt.datetime.fromisoformat(result["finished_at"])
    capture = result["build_started_ns"]
    if (started.tzinfo is None or finished.tzinfo is None or finished < started
            or type(capture) is not int or capture <= 0
            or not started.timestamp() - 1 <= capture / 1e9 <= finished.timestamp() + 1):
        raise ValueError("Invalid retained build timestamps")


def check_tree(root, expected):
    if root.is_symlink() or not root.is_dir():
        raise ValueError("Missing retained snapshot directory")
    actual = set()
    seen = 0
    for path in root.rglob("*"):
        seen += 1
        if seen > 64 or path.is_symlink() or (not path.is_dir() and not path.is_file()):
            raise ValueError("Unexpected or linked retained snapshot entry")
        if path.is_file():
            actual.add(path.relative_to(root).as_posix())
    if actual != expected:
        raise ValueError("Retained snapshot file set differs")


def check_cell(evidence, version, source, jdk, spring, default_spring):
    """Check one cell without executing Maven, tests, JARs or external dependencies."""
    result = read_json(evidence / "result.json", MAX_RESULT)
    if (not isinstance(result, dict) or result.get("schema_version") != 1 or result.get("kind") != "jakartabridge.maven-verify"
            or result.get("status") != "PASSED" or result.get("exit_code") != 0
            or result.get("problems") != [] or result.get("project_version") != version
            or result.get("source") != source or result["source"].get("dirty") is not False):
        raise ValueError("Require a passing retained baseline for the same clean commit/version")
    if (result["jdk_requested"] != jdk or baseline.java_major(result["maven_java_version"]) != jdk
            or result["spring_boot_version"] != spring):
        raise ValueError("Wrong retained JDK/Spring cell")
    version_number = result["maven_version"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version_number) or tuple(map(int, version_number.split("."))) < (3, 9, 12):
        raise ValueError("Unsupported retained Maven version")
    requested = result["spring_boot_requested"]
    command = result["command"]
    if (not isinstance(command, list) or not all(isinstance(arg, str) for arg in command)
            or command[-2:] != ["clean", "verify"] or "--offline" not in command
            or not set(("-DskipTests=false", "-Dmaven.test.skip=false", "-DskipITs=false")).issubset(command)
            or requested not in (spring, "pom-default")
            or (requested == "pom-default" and spring != default_spring)
            or [arg for arg in command if arg.startswith("-Dspring-boot.version=")] !=
               ([] if requested == "pom-default" else ["-Dspring-boot.version=" + spring])):
        raise ValueError("Require an offline clean verify for the specified Boot target")
    check_timestamps(result)

    log = evidence / "maven.log"
    if hashlib.sha256(snapshot.bounded_bytes(log, MAX_LOG)).hexdigest() != result["log"]["sha256"]:
        raise ValueError("Retained Maven log checksum mismatch")
    capture = result.get("snapshot")
    if (not isinstance(capture, dict) or capture.get("schema_version") != 1
            or not sha(capture.get("suite_sha256"))):
        raise ValueError("Missing retained snapshot metadata; use --retain-evidence")
    saved = evidence / "snapshot"
    if saved.is_symlink() or not saved.is_dir():
        raise ValueError("Missing or linked retained snapshot")
    suites_data = snapshot.bounded_bytes(saved / "suites.json", snapshot.MAX_SUITE_JSON)
    if hashlib.sha256(suites_data).hexdigest() != capture["suite_sha256"]:
        raise ValueError("Sanitized suite checksum mismatch")
    totals = check_suite_rows(result, json.loads(suites_data), jdk, spring)

    hashes = result["artifacts"]
    expected = {
        f"{module}/target/{module}-{version}{suffix}.jar"
        for module, suffix in (("bridge-core", ""), ("bridge-cli", ""),
                               ("bridge-cli", "-all"), ("bridge-maven-plugin", ""))
    }
    if set(hashes) != expected or not all(sha(value) for value in hashes.values()):
        raise ValueError("Unexpected retained artifact set")
    check_tree(saved, expected | {"suites.json"})
    stats = [(saved / path).stat() for path in hashes]
    sizes = [item.st_size for item in stats]
    if any(item.st_mtime_ns > int(dt.datetime.fromisoformat(result["finished_at"]).timestamp() * 1e9) + 10**9
           for item in stats):
        raise ValueError("Candidate timestamp after retained build")
    if max(sizes) > snapshot.MAX_JAR or sum(sizes) > snapshot.MAX_JARS_BYTES:
        raise ValueError("Retained artifact size limit")
    observed = baseline.artifact_hashes(saved, version, result["build_started_ns"])
    if observed != hashes or snapshot.bounded_bytes(evidence / "SHA256SUMS", 16384).decode("utf-8") != baseline.manifest(hashes):
        raise ValueError("Retained candidate checksum mismatch")
    for path in hashes:
        candidate.check_jar(saved / path, version)
    return {"jdk": jdk, "spring": spring, "totals": totals, "artifacts": hashes,
            "suite_sha256": capture["suite_sha256"]}


def check_matrix(root, evidence_root, version, source):
    if (not source.get("commit") or not re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", source["commit"])
            or source.get("dirty") is not False):
        raise ValueError("Require the same clean Git checkout as the retained matrix")
    default_spring = candidate.coordinates(root, version)
    expected = {cell_name(*cell) for cell in CELLS}
    if evidence_root.is_symlink() or not evidence_root.is_dir():
        raise ValueError("Missing matrix evidence directory")
    actual = set()
    for path in evidence_root.iterdir():
        actual.add(path.name)
        if len(actual) > len(expected):
            raise ValueError("Unexpected matrix evidence entries")
    if actual != expected:
        raise ValueError("Matrix cell set differs; missing: " + ", ".join(sorted(expected-actual))
                         + "; unexpected: " + ", ".join(sorted(actual-expected)))
    rows = []
    for jdk, spring in CELLS:
        name = cell_name(jdk, spring)
        cell = evidence_root / name
        if cell.is_symlink() or not cell.is_dir():
            raise ValueError(f"{name}: missing or linked evidence")
        try:
            rows.append(check_cell(cell, version, source, jdk, spring, default_spring))
        except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as error:
            raise ValueError(f"{name}: {error}") from error
    # Keep genuine byte differences visible; different host JDKs need not
    # produce identical JARs, and a matrix passing tests is not reproducibility certification.
    groups = {}
    for path in rows[0]["artifacts"]:
        by_digest = {}
        for row in rows:
            by_digest.setdefault(row["artifacts"][path], []).append(cell_name(row["jdk"], row["spring"]))
        groups[path] = [{"sha256": value, "cells": cells} for value, cells in by_digest.items()]
    return {"schema_version": 1, "source": source, "project_version": version, "cells": rows,
            "artifact_digest_groups": groups}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--evidence-root", required=True, type=Path)
    parser.add_argument("--report", required=True, type=Path, help="new private matrix summary outside checkout/evidence")
    args = parser.parse_args(argv)
    try:
        if (args.report.exists() or args.report.is_symlink()
                or args.report.resolve().is_relative_to(baseline.ROOT)
                or args.report.resolve().is_relative_to(args.evidence_root.resolve())):
            raise ValueError("Report must be new and outside checkout/evidence")
        source = baseline.source()
        report = check_matrix(baseline.ROOT, args.evidence_root, args.version, source)
        if baseline.source() != source:
            raise ValueError("Checkout changed during matrix review")
        snapshot.private_write(args.report, (json.dumps(report, indent=2, sort_keys=True) + "\n").encode("utf-8"))
    except (OSError, ValueError, TypeError, KeyError, ET.ParseError, zipfile.BadZipFile) as error:
        print(f"BLOCKED: {error}", file=sys.stderr)
        return 1
    print("Verified eight retained Maven matrix cells; not publication approval or bit-reproducibility certification")
    return 0


if __name__ == "__main__":
    sys.exit(main())
