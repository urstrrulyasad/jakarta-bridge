#!/usr/bin/env python3
"""Experimental offline classpath-only regression on two pinned source JARs.

This is not a migration mode. No derived archive is returned or published.
"""
import argparse
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZipInfo

from verify_library_matrix import artifact, digest, invoke, MANIFEST, ROOT

MAIL = "jakarta.mail:jakarta.mail-api:2.1.3"
ACTIVATION = "jakarta.activation:jakarta.activation-api:2.1.3"
SERVLET = "jakarta.servlet:jakarta.servlet-api:6.1.0"
PORTLET = "javax.portlet:portlet-api:1.0"
IO = "commons-io:commons-io:2.11.0"
EXTRA = {
    PORTLET: "250fd7bfac5f70f799cef286432dffef4dbb612959f8a244940a80bbc0defde6",
    IO: "961b2f6d87dbacc5d54abf45ab7a6e2495f89b75598962d8c723cea9bc210908",
}
CASES = {
    "org.apache.commons:commons-email:1.5": {
        "sha256": "ee8479906abb2c355a46a0a9845cfa1803bcc3c520a34baea4a6cf4e1f0f0cc1",
        "companions": (MAIL, ACTIVATION), "classes": 21, "types": 325,
        "manifestImports": ("javax.activation", "javax.mail", "javax.mail.internet", "javax.mail.util"),
        "resources": {"META-INF/LICENSE.txt", "META-INF/NOTICE.txt", "META-INF/mime.types"},
    },
    "commons-fileupload:commons-fileupload:1.5": {
        "sha256": "51f7b3dcb4e50c7662994da2f47231519ff99707a5c7fb7b05f4c4d3a1728c14",
        "companions": (SERVLET, PORTLET, IO), "classes": 56, "types": 486,
        "manifestImports": ("javax.servlet", "javax.servlet.http"),
        "resources": {"META-INF/LICENSE.txt", "META-INF/NOTICE.txt"},
    },
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def metadata(coordinate):
    group, name, _ = coordinate.split(":")
    root = f"META-INF/maven/{group}/{name}"
    return {"META-INF/MANIFEST.MF", root + "/pom.xml", root + "/pom.properties"}


def create_projection(coordinate, jar, output):
    # Never generalize this function to unpinned sources: the exact source
    # digest bounds the ZIP layout, unsigned metadata and resource semantics.
    case = CASES[coordinate]
    source_hash = digest(jar)
    if source_hash != case["sha256"]:
        raise ValueError("Unrecognized source digest")
    detached, retained, classes = {}, {}, {}
    with ZipFile(jar) as original, ZipFile(output, "x") as projection:
        entries = original.namelist()
        if len(entries) != len(set(entries)):
            raise ValueError("Duplicate source entries")
        for info in original.infolist():
            name = info.filename
            if info.is_dir():
                continue
            data = original.read(info)
            if name in metadata(coordinate):
                detached[name] = sha(data)
            elif name in case["resources"]:
                retained[name] = sha(data)
                projection.writestr(ZipInfo(name, (2000, 1, 1, 0, 0, 0)), data)
            elif name.endswith(".class") and not name.startswith("META-INF/") and name != "module-info.class":
                classes[name] = sha(data)
                projection.writestr(ZipInfo(name, (2000, 1, 1, 0, 0, 0)), data)
            else:
                raise ValueError("Unexpected source entry")
        if (set(detached) != metadata(coordinate) or set(retained) != case["resources"]
                or len(classes) != case["classes"]):
            raise ValueError("Incomplete projection")
        projection.writestr(ZipInfo("META-INF/MANIFEST.MF", (2000, 1, 1, 0, 0, 0)),
                            "Manifest-Version: 1.0\r\nBridge-Artifact-Type: local-classpath-diagnostic\r\n"
                            f"Bridge-Original-SHA256: {source_hash[:48]}\r\n {source_hash[48:]}\r\n\r\n")
    return detached, retained, classes


def projection_integrity(output, retained, classes, manifest_hash=None):
    with ZipFile(output) as archive:
        names = [i.filename for i in archive.infolist() if not i.is_dir()]
        expected = set(retained) | set(classes) | {"META-INF/MANIFEST.MF"}
        if len(names) != len(expected) or set(names) != expected:
            raise ValueError("Unexpected projected entries")
        if manifest_hash is not None and sha(archive.read("META-INF/MANIFEST.MF")) != manifest_hash:
            raise ValueError("Projected metadata changed")
        for name, checksum in retained.items():
            if sha(archive.read(name)) != checksum:
                raise ValueError("Projected resource changed")


def regression(cache, cli, pins, coordinate):
    case = CASES[coordinate]
    source = pins[coordinate]
    if source["expected"] != "blocked" or source["sha256"] != case["sha256"]:
        raise ValueError("Primary expectation changed")
    jar = artifact(cache, source)
    targets = [artifact(cache, pins[c]) for c in case["companions"]]
    with TemporaryDirectory(prefix="jb-classpath-projection-") as directory:
        temp = Path(directory)
        blocked = temp / "must-not-exist.jar"
        code, scan = invoke(cli, "scan", jar)
        if (code != 1 or scan["eligible"] is not False or scan["inputSha256"] != source["sha256"]
                or scan["changedClasses"] != source["changedClasses"]):
            raise ValueError("Primary scan must remain blocked")
        expected_blockers = {"Unmapped resource reference: " + n for n in metadata(coordinate) if n.endswith("/pom.xml")}
        expected_imports = {
            "OSGi unversioned import: " + name + " -> jakarta." + name[len("javax."):]
            for name in case["manifestImports"]
        }
        actual_imports = {mapping for mapping in scan["mappings"] if mapping.startswith("OSGi unversioned import: ")}
        if set(scan["blockers"]) != expected_blockers or actual_imports != expected_imports:
            raise ValueError("Primary blocker or manifest mapping set changed")
        code, refusal = invoke(cli, "transform", jar, blocked)
        if (code != 2 or refusal.get("error") != "transformation_blocked" or blocked.exists()
                or refusal.get("inputSha256") != source["sha256"] or refusal.get("eligible") is not False
                or set(refusal.get("blockers", [])) != expected_blockers):
            raise ValueError("Primary migration unexpectedly permitted")
        if digest(jar) != source["sha256"]:
            raise ValueError("Primary source changed on refusal")
        projected, output = temp / "diagnostic.jar", temp / "diagnostic-migrated.jar"
        detached, retained, classes = create_projection(coordinate, jar, projected)
        projection_integrity(projected, retained, classes)
        with ZipFile(projected) as archive:
            manifest_hash = sha(archive.read("META-INF/MANIFEST.MF"))
            if any(sha(archive.read(name)) != checksum for name, checksum in classes.items()):
                raise ValueError("Projected source classes changed")
        code, migrated = invoke(cli, "transform", projected, output)
        if code != 0 or migrated["outputSha256"] != digest(output):
            raise ValueError("Projection transform failed")
        projection_integrity(output, retained, classes, manifest_hash)
        code, after = invoke(cli, "scan", output)
        if code != 0 or after["mappings"] or after["blockers"] or after["classes"] != case["classes"]:
            raise ValueError("Projection scan incomplete")
        code, verify = invoke(cli, "verify", output, *targets)
        if code != 0 or verify["linkagePassed"] is not True or verify["missing"]:
            raise ValueError("Projection linkage failed")
        code, closure = invoke(cli, "closure", output, *targets)
        expected_digests = [digest(output), *(pins[c]["sha256"] for c in case["companions"])]
        if (code != 0 or closure["closurePassed"] is not True or closure["missing"] or closure["duplicates"]
                or closure["referenceTypes"] != case["types"]
                or [item["sha256"] for item in closure["inputs"]] != expected_digests):
            raise ValueError("Projection closure failed")
        result = {"coordinate": coordinate, "sourceSha256": source["sha256"], "primaryStatus": "blocked",
                  "diagnosticOnly": True, "primaryBlockers": sorted(expected_blockers), "primaryManifestMappings": sorted(actual_imports),
                  "detachedMetadataSha256": detached, "preservedResourceSha256": retained,
                  "sourceClassSha256": classes, "projectionManifestSha256": manifest_hash, "projectionSha256": digest(projected),
                  "migratedProjectionSha256": digest(output), "closure": closure}
    if digest(jar) != source["sha256"] or any(digest(p) != pins[c]["sha256"] for p, c in zip(targets, case["companions"])):
        raise ValueError("Source or companion changed")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--cli", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    cache, cli = args.cache.resolve(strict=True), args.cli.resolve(strict=True)
    if (args.report.exists() or args.report.is_symlink()
            or args.report.resolve().is_relative_to(cache)
            or args.report.resolve().is_relative_to(ROOT / "maven-repository")):
        parser.error("Report must be new and outside artifact repositories")
    report = args.report
    manifest = json.loads(MANIFEST.read_text())
    pins = {e["coordinate"]: e for e in manifest["targetApis"] + manifest["libraries"]}
    pins.update({c: {"coordinate": c, "sha256": h} for c, h in EXTRA.items()})
    cli_hash = digest(cli)
    rows = [regression(cache, cli, pins, coordinate) for coordinate in CASES]
    if digest(cli) != cli_hash:
        raise ValueError("CLI modified during run")
    with report.open("x", encoding="utf-8") as stream:
        json.dump({"schemaVersion": 1, "diagnosticOnly": True, "cliSha256": cli_hash, "cases": rows},
                  stream, indent=2)
        stream.write("\n")
    print("Two classpath-only diagnostic regressions passed; both original archives remain blocked.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
