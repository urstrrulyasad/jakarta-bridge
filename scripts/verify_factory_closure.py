#!/usr/bin/env python3
"""Offline pinned ActiveMQ FactoryFinder class-presence regression."""
import argparse
import json
from pathlib import Path
from verify_library_matrix import artifact, digest, invoke, MANIFEST, ROOT

CLIENT = "org.apache.activemq:activemq-client:5.18.6"
BROKER = "org.apache.activemq:activemq-broker:5.18.6"
MISSING_FACTORY = {
    "archive": 2,
    "descriptor": "META-INF/services/org/apache/activemq/broker/xbean",
    "implementation": "org/apache/activemq/xbean/XBeanBrokerFactory",
    "providerArchives": [],
    "status": "missing",
}

def regression(cache, cli):
    manifest = json.loads(MANIFEST.read_text())
    pins = {entry["coordinate"]: entry for entry in manifest["libraries"]}
    selected = [pins[CLIENT], pins[BROKER], *manifest["targetApis"]]
    paths = [artifact(cache, entry) for entry in selected]
    _, structural = invoke(cli, "closure", *paths)
    code, result = invoke(cli, "closure-factories", *paths)
    if "factoryReferences" in structural or result["structuralPassed"] != structural["closurePassed"]:
        raise ValueError("Ordinary structural closure contract changed")
    for field in ("inputs", "referenceTypes", "resolvedByArchives", "resolvedByJdk", "missing", "duplicates"):
        if result[field] != structural[field]:
            raise ValueError("Structural evidence changed: " + field)
    factories = result["factoryReferences"]
    unavailable = [entry for entry in factories if entry["status"] != "present"]
    if (code != 1 or result["factoryPassed"] is not False or result["closurePassed"] is not False
            or len(factories) != 30 or unavailable != [MISSING_FACTORY]
            or any(len(ref["providerArchives"]) != 1 for ref in factories if ref["status"] == "present")
            or any(row["type"] == MISSING_FACTORY["implementation"] for row in structural["missing"])):
        raise ValueError("Expected metadata-only factory gap changed")
    for path, entry in zip(paths, selected):
        if digest(path) != entry["sha256"]:
            raise ValueError("Selected input changed")
    return {"schemaVersion": 1, "ordinary": structural, "withFactories": result}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--cli", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    cache, cli = args.cache.resolve(strict=True), args.cli.resolve(strict=True)
    if (args.report.exists() or args.report.is_symlink() or args.report.resolve().is_relative_to(cache)
            or args.report.resolve().is_relative_to(ROOT / "maven-repository")):
        parser.error("Report must be new and outside artifact repositories")
    before = digest(cli)
    result = regression(cache, cli)
    if digest(cli) != before:
        raise ValueError("CLI changed")
    with args.report.open("x", encoding="utf-8") as stream:
        json.dump({"cliSha256": before, **result}, stream, indent=2)
        stream.write("\n")
    print("29 of 30 recognized factory declarations have supplied class definitions; optional XBean provider absent.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
