#!/usr/bin/env python3
"""Run a local Maven verification baseline and retain machine-readable evidence."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from release_snapshot import capture_suite, retain_snapshot, MAX_REPORT, MAX_RAW_REPORTS, MAX_SUITES, MAX_CASES


ROOT = Path(__file__).resolve().parents[1]
MODULES = ("bridge-core", "bridge-cli", "bridge-maven-plugin", "bridge-integration-tests")
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")


def now():
    return dt.datetime.now(dt.timezone.utc).isoformat()


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def artifact_hashes(root, version, started_ns):
    if not version or not re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z._-]*", version):
        raise ValueError("Expected literal project version in pom.xml")
    hashes = {}
    for module, suffix in (("bridge-core", ""), ("bridge-cli", ""),
                           ("bridge-cli", "-all"), ("bridge-maven-plugin", "")):
        path = root / module / "target" / f"{module}-{version}{suffix}.jar"
        if not path.is_file() or path.is_symlink() or path.stat().st_mtime_ns < started_ns:
            raise ValueError(f"Missing or stale build artifact: {path}")
        hashes[path.relative_to(root).as_posix()] = digest(path)
    return hashes


def manifest(hashes):
    return "".join(f"{hashes[path]}  {path}\n" for path in sorted(hashes))


def java_major(version):
    match = re.match(r"^(?:1\.)?(\d+)(?:\D|$)", version)
    if not match:
        raise ValueError("Unrecognized Java version")
    return int(match.group(1))


def spring_from_classpath(suite, expected):
    """Observe the Spring Boot and autoconfigure artifacts in the test JVM classpath."""
    prop = suite.find("./properties/property[@name='surefire.test.class.path']")
    if prop is None:
        raise ValueError("Integration test classpath missing")
    jars = [Path(value).name for value in prop.attrib["value"].split(os.pathsep)]
    found = {}
    for artifact in ("spring-boot", "spring-boot-autoconfigure"):
        pattern = re.compile(re.escape(artifact) + r"-(\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?)\.jar")
        versions = [match.group(1) for jar in jars if (match := pattern.fullmatch(jar))]
        if versions != [expected]:
            raise ValueError(f"Integration test classpath does not uniquely contain {artifact} {expected}")
        found[artifact] = versions[0]
    return found


def collect_reports(root, started_ns, major, spring, retained=None):
    """Require fresh, coherent reports from every expected module."""
    totals = dict(tests=0, failures=0, errors=0, skipped=0)
    modules, problems = {}, []
    report_bytes = 0
    retained_cases = 0
    for module in MODULES:
        module_totals = {name: 0 for name in totals}
        reports = []
        for path in sorted((root / module / "target/surefire-reports").glob("TEST-*.xml")):
            try:
                timestamp = path.stat().st_mtime_ns
                if timestamp < started_ns:
                    raise ValueError("stale report")
                raw = None
                if retained is None:
                    suite = ET.parse(path).getroot()
                else:
                    if (path.is_symlink() or not path.is_file() or path.stat().st_size > MAX_REPORT
                            or len(retained) >= MAX_SUITES):
                        raise ValueError("Retained report limit or nonregular source")
                    with path.open("rb") as stream:
                        raw = stream.read(MAX_REPORT + 1)
                    report_bytes += len(raw)
                    if len(raw) > MAX_REPORT or report_bytes > MAX_RAW_REPORTS:
                        raise ValueError("Retained report byte limit")
                    if path.stat().st_mtime_ns != timestamp:
                        raise ValueError("Report changed during capture")
                    suite = ET.fromstring(raw)
                if suite.tag != "testsuite":
                    raise ValueError("Unexpected test report format")
                counts = {name: int(suite.attrib[name]) for name in totals}
                if any(value < 0 for value in counts.values()):
                    raise ValueError("Negative test count")
                cases = suite.findall("testcase")
                actual = dict(tests=len(cases),
                              failures=sum(c.find("failure") is not None for c in cases),
                              errors=sum(c.find("error") is not None for c in cases),
                              skipped=sum(c.find("skipped") is not None for c in cases))
                if actual != counts:
                    raise ValueError("Inconsistent Surefire counters")
                runtime = suite.find("./properties/property[@name='java.version']")
                if runtime is None or java_major(runtime.attrib["value"]) != major:
                    raise ValueError("Unexpected or absent test JVM version")
                observed = spring_from_classpath(suite, spring) if module == "bridge-integration-tests" else None
                row = {"path": path.relative_to(root).as_posix(),
                       "sha256": digest(path) if raw is None else hashlib.sha256(raw).hexdigest(),
                       "java_version": runtime.attrib["value"], **counts,
                       "spring_boot_classpath_versions": observed}
                if retained is not None:
                    retained_cases += len(cases)
                    if retained_cases > MAX_CASES:
                        raise ValueError("Retained testcase count limit")
                    retained.append(capture_suite(row, timestamp, cases))
                for name in totals:
                    module_totals[name] += counts[name]
                reports.append(row)
            except (ET.ParseError, OSError, ValueError, KeyError) as error:
                problems.append(f"{module}/{path.name}: {error}")
        if not reports or module_totals["tests"] <= module_totals["skipped"]:
            problems.append(f"{module}: no fresh executed tests")
        for name in totals:
            totals[name] += module_totals[name]
        modules[module] = {"reports": reports, **module_totals}
    if totals["failures"] or totals["errors"] or totals["skipped"]:
        problems.append("Baseline requires zero failures, errors, and skipped tests")
    return totals, modules, problems


def source():
    """Git information is optional; never invent a commit for a source archive."""
    try:
        revision = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT,
                                  check=True, capture_output=True, text=True).stdout.strip()
        status = subprocess.run(["git", "status", "--porcelain"], cwd=ROOT,
                                check=True, capture_output=True, text=True).stdout
        return {"commit": revision, "dirty": bool(status.strip())}
    except (OSError, subprocess.SubprocessError):
        return {"commit": None, "dirty": None}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdk", required=True, choices=(17, 21), type=int,
                        help="required Maven and Surefire JVM major")
    parser.add_argument("--java-home", type=Path, help="explicit JDK home (otherwise inherit environment)")
    parser.add_argument("--maven", default="mvn", help="Maven executable path or name")
    parser.add_argument("--settings", type=Path, help="explicit Maven settings file")
    parser.add_argument("--local-repository", type=Path, help="explicit Maven local repository")
    parser.add_argument("--spring", help="Spring Boot release version; otherwise use root POM default")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--retain-evidence", action="store_true",
                        help="retain private sanitized suite evidence and exact build JARs for offline matrix review")
    parser.add_argument("--output", required=True, type=Path, help="new evidence directory outside the checkout")
    args = parser.parse_args(argv)
    output = args.output.resolve()
    if output == ROOT or ROOT in output.parents:
        parser.error("output must be outside the checkout; Maven clean must not erase evidence")
    if args.spring and not re.fullmatch(r"\d+\.\d+\.\d+", args.spring):
        parser.error("spring must be a numeric release version")
    env = os.environ.copy()
    # Avoid implicit Maven CLI options that could select or skip tests.
    env.pop("MAVEN_ARGS", None)
    if args.java_home:
        home = args.java_home.resolve()
        executable = home / "bin" / ("java.exe" if os.name == "nt" else "java")
        if not executable.is_file():
            parser.error("invalid java-home")
        env["JAVA_HOME"] = str(home)
        env["PATH"] = str(executable.parent) + os.pathsep + env.get("PATH", "")
    try:
        output.mkdir(mode=0o700, parents=True, exist_ok=False)
    except OSError as error:
        parser.error(f"cannot reserve new evidence directory: {error}")

    metadata = {
        "schema_version": 1, "kind": "jakartabridge.maven-verify",
        "started_at": now(), "jdk_requested": args.jdk,
        "spring_boot_requested": args.spring or "pom-default",
        "spring_boot_version": None, "source": source(), "command": None,
        "maven_version": None, "maven_java_version": None, "exit_code": None,
        "status": "FAILED", "totals": None, "modules": {}, "problems": [],
    }
    log_path = output / "maven.log"
    try:
        with log_path.open("wb") as log:
            pom = ET.parse(ROOT / "pom.xml")
            boot = args.spring or pom.findtext(
                "./{*}properties/{*}spring-boot.version")
            if not boot or not re.fullmatch(r"\d+\.\d+\.\d+", boot):
                raise ValueError("Could not establish Spring Boot release version")
            metadata["spring_boot_version"] = boot
            maven = shutil.which(args.maven, path=env.get("PATH"))
            if maven is None:
                raise ValueError("Maven executable not found")
            version = subprocess.run([maven, "--version"], cwd=ROOT, env=env,
                                     stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            log.write(version.stdout)
            log.flush()
            plain = ANSI.sub("", version.stdout.decode("utf-8", errors="replace"))
            maven_version = re.search(r"Apache Maven (\d+\.\d+\.\d+[^\s]*)", plain)
            runtime = re.search(r"Java version:\s*([^,\s]+)", plain)
            if runtime:
                metadata["maven_java_version"] = runtime.group(1)
            if maven_version:
                metadata["maven_version"] = maven_version.group(1)
            if version.returncode or not maven_version or not runtime:
                raise ValueError("Could not establish Maven and Java versions")
            version_number = maven_version.group(1)
            if not re.fullmatch(r"\d+\.\d+\.\d+", version_number) or tuple(map(int, version_number.split("."))) < (3, 9, 12):
                raise ValueError("Maven 3.9.12 or newer stable release required")
            if java_major(runtime.group(1)) != args.jdk:
                raise ValueError("Maven is running a different JVM than requested")
            command = [maven, "-B", "-ntp", "-Dstyle.color=never"]
            if args.settings:
                command.extend(("-s", str(args.settings.resolve())))
            if args.local_repository:
                command.append("-Dmaven.repo.local=" + str(args.local_repository.resolve()))
            if args.offline:
                command.append("--offline")
            if args.spring:
                command.append("-Dspring-boot.version=" + args.spring)
            command.extend(("-DskipTests=false", "-Dmaven.test.skip=false", "-DskipITs=false",
                            "clean", "verify"))
            metadata["command"] = command
            # Only report build evidence produced during this invocation.
            build_started_ns = time.time_ns()
            metadata["exit_code"] = subprocess.run(command, cwd=ROOT, env=env,
                                                   stdout=log, stderr=subprocess.STDOUT).returncode
        retained = [] if args.retain_evidence else None
        totals, modules, problems = collect_reports(ROOT, build_started_ns, args.jdk,
                                                    metadata["spring_boot_version"], retained)
        metadata.update(totals=totals, modules=modules, problems=problems)
        if metadata["exit_code"] != 0:
            metadata["problems"].append("Maven clean verify failed")
        if not metadata["problems"]:
            version = pom.findtext("./{*}version")
            hashes = artifact_hashes(ROOT, version, build_started_ns)
            metadata.update(project_version=version, artifacts=hashes, build_started_ns=build_started_ns)
            (output / "SHA256SUMS").write_text(manifest(hashes), encoding="utf-8")
            if retained is not None:
                metadata["snapshot"] = retain_snapshot(ROOT, output, hashes, retained, build_started_ns)
                if source() != metadata["source"]:
                    raise ValueError("Source identity changed during retained baseline")
            metadata["status"] = "PASSED"
    except (OSError, ValueError, subprocess.SubprocessError, ET.ParseError) as error:
        metadata["problems"].append(str(error))
    except KeyboardInterrupt:
        metadata["problems"].append("Verification interrupted")
    finally:
        metadata["finished_at"] = now()
        metadata["log"] = {"path": log_path.name,
                           "sha256": digest(log_path) if log_path.is_file() else None}
        with (output / "result.json").open("x", encoding="utf-8") as report:
            json.dump(metadata, report, indent=2, sort_keys=True)
            report.write("\n")
    print(f"{metadata['status']}: {output / 'result.json'}")
    return 0 if metadata["status"] == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())
