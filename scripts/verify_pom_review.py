#!/usr/bin/env python3
"""Offline acceptance for embedded POM review on already pinned real artifacts."""
import argparse
import json
from pathlib import Path

from verify_library_matrix import MANIFEST, artifact, digest, invoke


CASES = {
    "commons-fileupload:commons-fileupload:1.5": ("javax.servlet", "servlet-api", "2.4", "provided"),
    "org.apache.commons:commons-email:1.5": ("com.sun.mail", "javax.mail", "1.5.6", "(not declared or ambiguous)"),
    "org.apache.tiles:tiles-servlet:2.2.2": ("javax.servlet", "servlet-api", "2.5", "provided"),
    "org.apache.tiles:tiles-core:2.2.2": ("javax.servlet", "servlet-api", "2.5", "test"),
}


def require(condition, context):
    if not condition:
        raise ValueError("POM review mismatch: " + context)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", required=True, type=Path)
    parser.add_argument("--cli", required=True, type=Path)
    args = parser.parse_args()
    cache, cli = args.cache.resolve(strict=True), args.cli.resolve(strict=True)
    entries = {row["coordinate"]: row for row in json.loads(MANIFEST.read_text())["libraries"]}
    for coordinate, expected in CASES.items():
        entry = entries[coordinate]
        path = artifact(cache, entry)
        code, result = invoke(cli, "pom-review", path)
        descriptors = result.get("descriptors", [])
        require(code == 1 and result["needsReview"] is True and result["complete"] is True, coordinate)
        require(result["inputSha256"] == entry["sha256"], coordinate)
        refs = [row for descriptor in descriptors for row in descriptor["references"]]
        require(any(row["kind"] == "declared_dependency"
                   and tuple(row[k] for k in ("groupId", "artifactId", "declaredVersion", "declaredScope")) == expected
                   for row in refs), coordinate)
        require(any(blocker.startswith("Unmapped resource reference: META-INF/maven/")
                   and blocker.endswith("/pom.xml") for blocker in result["archiveBlockers"]), coordinate)
        if coordinate.startswith("commons-fileupload:"):
            for name in ("commons.osgi.import", "commons.osgi.dynamicImport"):
                require(any(row["kind"] == "legacy_metadata" and name in row["location"] for row in refs), name)
        if coordinate.startswith("org.apache.commons:commons-email:"):
            require(any(row["kind"] == "exclusion" and row["groupId"] == "javax.mail"
                       and row["artifactId"] == "mail" for row in refs), coordinate)
        require(digest(path) == entry["sha256"], coordinate)
        print(f"{coordinate}: matching declaration, preserved archive blocker and original digest")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
