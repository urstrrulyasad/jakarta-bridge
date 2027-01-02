"""Bounded, private local snapshot of derived Surefire evidence and candidate JARs."""
import hashlib
import json
import os
from pathlib import Path
import re

MAX_REPORT = 8 * 1024 * 1024
MAX_RAW_REPORTS = 64 * 1024 * 1024
MAX_SUITES = 512
MAX_CASES = 50_000
MAX_SUITE_JSON = 4 * 1024 * 1024
MAX_JAR = 128 * 1024 * 1024
MAX_JARS_BYTES = 256 * 1024 * 1024
COUNTERS = ("tests", "failures", "errors", "skipped")
STATUS = {"passed": None, "failure": "failures", "error": "errors", "skipped": "skipped"}
VERSION = re.compile(r"[0-9][0-9A-Za-z_.+-]{0,79}")
SHA256 = re.compile(r"[0-9a-f]{64}")


def counts_from_outcomes(outcomes):
    if not isinstance(outcomes, list) or len(outcomes) > MAX_CASES:
        raise ValueError("Invalid retained testcase outcomes")
    counts = dict.fromkeys(COUNTERS, 0)
    counts["tests"] = len(outcomes)
    for outcome in outcomes:
        if not isinstance(outcome, str) or outcome not in STATUS:
            raise ValueError("Unknown retained testcase outcome")
        key = STATUS[outcome]
        if key:
            counts[key] += 1
    return counts


def capture_suite(row, timestamp, cases):
    """Only capture observations needed to recheck counters/versions."""
    if len(cases) > MAX_CASES or not VERSION.fullmatch(row["java_version"]):
        raise ValueError("Retained testcase or JVM version limit")
    outcomes = []
    for case in cases:
        flags = [flag for flag in ("failure", "error", "skipped") if case.find(flag) is not None]
        if len(flags) > 1:
            raise ValueError("Ambiguous testcase outcome")
        outcomes.append(flags[0] if flags else "passed")
    if counts_from_outcomes(outcomes) != {key: row[key] for key in COUNTERS}:
        raise ValueError("Retained testcase counters differ")
    return {"path": row["path"], "raw_sha256": row["sha256"], "mtime_ns": timestamp,
            "java_version": row["java_version"],
            "spring_boot_classpath_versions": row["spring_boot_classpath_versions"],
            "outcomes": outcomes}


def bounded_bytes(path, limit):
    if path.is_symlink() or not path.is_file() or path.stat().st_size > limit:
        raise ValueError(f"Missing, linked or oversized evidence: {path.name}")
    with path.open("rb") as stream:
        data = stream.read(limit + 1)
    if len(data) > limit:
        raise ValueError(f"Evidence byte limit: {path.name}")
    return data


def private_write(path, data):
    # Evidence directory is private; explicit mode also avoids a permissive
    # umask creating visible files on POSIX.
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as stream:
        stream.write(data)


def retain_snapshot(root, evidence, hashes, suites, started_ns):
    if (not suites or len(suites) > MAX_SUITES
            or sum(len(suite["outcomes"]) for suite in suites) > MAX_CASES):
        raise ValueError("Retained suite/testcase count limit")
    data = (json.dumps(suites, indent=2, sort_keys=True) + "\n").encode("utf-8")
    if len(data) > MAX_SUITE_JSON:
        raise ValueError("Sanitized suite evidence byte limit")
    snapshot = evidence / "snapshot"
    snapshot.mkdir(mode=0o700)
    private_write(snapshot / "suites.json", data)

    total = 0
    for relative, expected in hashes.items():
        source = root / relative
        if not source.resolve().is_relative_to(root.resolve()):
            raise ValueError("Candidate path outside checkout")
        timestamp = source.stat().st_mtime_ns
        content = bounded_bytes(source, MAX_JAR)
        total += len(content)
        if (total > MAX_JARS_BYTES or timestamp < started_ns
                or source.stat().st_mtime_ns != timestamp or hashlib.sha256(content).hexdigest() != expected):
            raise ValueError("Candidate changed during retained evidence capture")
        target = snapshot / relative
        target.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        private_write(target, content)
        os.utime(target, ns=(timestamp, timestamp))
    return {"schema_version": 1, "suite_sha256": hashlib.sha256(data).hexdigest()}
