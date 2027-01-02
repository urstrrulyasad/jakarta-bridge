"""Create an offline CycloneDX inventory of the verified shaded CLI, not the build host."""
import argparse
import hashlib
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

import release_preflight as preflight
import verify_baseline as baseline

# Updating ASM requires deliberate review of the release artifacts and their class set.
ASM_VERSION = "9.11.1"
PINS = {
    "asm": "ae4e6e10d59d0a1500317764b21881ad883f8550e33c66e6142f7032c6fb566c",
    "asm-commons": "6a5095ec53726156a78b2cd2efd45bc4e877754eca7c234f61224a53d6bfa661",
    "asm-tree": "2b15c3c1b288a9fad3bb2cd6d988ba9521554914ed1f2a2029141fa3f483154a",
}
LIMIT = 16 * 1024 * 1024


def inventory(path, expected, *, asm=False):
    """Bound reads of trusted build outputs. Never load a class or extract a JAR."""
    if path.is_symlink() or not path.is_file() or path.stat().st_size > LIMIT:
        raise ValueError(f"Invalid JAR: {path.name}")
    if baseline.digest(path) != expected:
        raise ValueError(f"Digest mismatch: {path.name}")
    result, seen, remaining = {}, set(), LIMIT
    with zipfile.ZipFile(path) as archive:
        if len(archive.infolist()) > 4096:
            raise ValueError("Too many entries")
        for entry in archive.infolist():
            name = entry.filename
            if name in seen or entry.file_size > remaining:
                raise ValueError("Duplicate or oversized entry")
            seen.add(name)
            if entry.is_dir():
                if entry.file_size:
                    raise ValueError("Non-empty directory")
                continue
            remaining -= entry.file_size
            if name == "META-INF/MANIFEST.MF" or (asm and name == "module-info.class"):
                continue
            result[name] = hashlib.sha256(archive.read(entry)).hexdigest()
    if baseline.digest(path) != expected:
        raise ValueError(f"JAR changed during inventory: {path.name}")
    if not any(name.endswith(".class") for name in result):
        raise ValueError(f"No classes: {path.name}")
    return result


def verify_contents(shaded, inputs):
    combined = {}
    for entries in inputs:
        if combined.keys() & entries.keys():
            raise ValueError("Ambiguous input entry ownership")
        combined.update(entries)
    if shaded != combined:
        raise ValueError("Shaded JAR contains unexpected, missing or modified entries")


def component(group, name, version, digest, classifier=""):
    purl = f"pkg:maven/{group}/{name}@{version}" + classifier
    return {"type": "application" if classifier else "library",
            "group": group, "name": name, "version": version,
            "purl": purl, "bom-ref": purl,
            "hashes": [{"alg": "SHA-256", "content": digest}]}


def build(root, cache, version, evidence, source):
    record = evidence / "result.json"
    before = record.read_bytes()
    preflight.check(root, evidence, version, source)
    if record.read_bytes() != before:
        raise ValueError("Build evidence changed during preflight")
    verified = json.loads(before.decode("utf-8"))["artifacts"]
    if ET.parse(root / "pom.xml").findtext("./{*}properties/{*}asm.version") != ASM_VERSION:
        raise ValueError("Review ASM version and digests")
    cache = cache.resolve(strict=True)
    components, contents = [], []
    for name in ("bridge-core", "bridge-cli"):
        path = root / name / "target" / f"{name}-{version}.jar"
        expected = verified[path.relative_to(root).as_posix()]
        contents.append(inventory(path, expected))
        components.append(component(preflight.GROUP, name, version, expected))
    for name, digest in sorted(PINS.items()):
        path = cache / "org/ow2/asm" / name / ASM_VERSION / f"{name}-{ASM_VERSION}.jar"
        path.resolve(strict=True).relative_to(cache)
        contents.append(inventory(path, digest, asm=True))
        components.append(component("org.ow2.asm", name, ASM_VERSION, digest))
    shaded = root / "bridge-cli/target" / f"bridge-cli-{version}-all.jar"
    digest = verified[shaded.relative_to(root).as_posix()]
    verify_contents(inventory(shaded, digest), contents)
    app = component(preflight.GROUP, "bridge-cli", version, digest, "?classifier=all")
    return {"bomFormat": "CycloneDX", "specVersion": "1.6", "version": 1,
            "metadata": {"component": app, "properties": [
                {"name": "jakartabridge:source-commit", "value": source["commit"]}]},
            "components": components}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        root = baseline.ROOT
        output = args.output.resolve()
        if output == root or root in output.parents:
            raise ValueError("Write the SBOM outside the checkout")
        document = build(root, args.cache, args.version, args.evidence, baseline.source())
        with args.output.open("x", encoding="utf-8", newline="\n") as target:
            target.write(json.dumps(document, indent=2, sort_keys=True) + "\n")
    except (OSError, TypeError, ValueError, KeyError, ET.ParseError, RuntimeError, zipfile.BadZipFile) as error:
        print(f"BLOCKED: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
