#!/usr/bin/env python3
"""Offline, pinned historical Servlet DTD grammar and Struts linkage regression."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from verify_library_matrix import artifact, digest, invoke, check, MANIFEST, ROOT

GRAMMAR = "0f9b2a025cb77105c5bc705c7052356770b74845b72e0bec7f0a1ed60a753354"
SOURCE = "struts:struts:1.2.9"
CORE = "org.apache.struts:struts-core:1.3.10"
SERVLET6 = "jakarta.servlet:jakarta.servlet-api:6.0.0"
SERVLET61 = "jakarta.servlet:jakarta.servlet-api:6.1.0"
SOURCE_DTD = "org/apache/struts/resources/web-app_2_3.dtd"
REFERENCE_DTD = "jakarta/servlet/resources/web-app_2_3.dtd"
EXPECTED_SOURCE_DTD = "b09515df4c1ee73b5419fe7233f5983513b79c8944d4ec0f46c668d930cf7abf"
EXPECTED_MISSING = "ed335b9b1fcbbb5fb11405d37324f9688f087eb43146a8055c6f0291e52cd10d"
EXPECTED_DIRECT_MISSING = "4eee29ec620acfb2b6211ce2e504aa014e2163ddfc8ba1582e4383821eed0804"
EXPECTED_REFERENCE_DTD = "683af95b1d22a0042ecef50592291fe14093346740ea70be04623be7010d485e"

def sha(data):
    return hashlib.sha256(data).hexdigest()

def finding_digest(values):
    return sha("\n".join(sorted(values)).encode("utf-8"))

def read_entry(jar, name):
    with ZipFile(jar) as archive:
        return archive.read(name)

def canonical_reference(data):
    # Independent check of pinned fixtures only. No XML/DTD parser, evaluation,
    # entity expansion or resolution. In this exact grammar the active
    # declaration stream contains no quoted literals or entity constructs.
    comments = re.findall(rb"<!--(.*?)-->", data, re.S)
    if not comments or any(b"--" in c or c.endswith(b"-") for c in comments):
        raise ValueError("Malformed fixture comments")
    active = re.sub(rb"<!--.*?-->", b"", data, flags=re.S)
    if (any(c in active for c in (b'"', b"'", b"%", b"&", b"<!ENTITY", b"[", b"]"))
            or len(re.findall(rb"<!ELEMENT\b", active)) != 77
            or len(re.findall(rb"<!ATTLIST\b", active)) != 77):
        raise ValueError("Unrecognized fixture grammar")
    return sha(b" ".join(re.split(rb"[ \t\r\n]+", active.strip(b" \t\r\n"))))

def fixture_cases(original):
    return {
        "unknown-comment-token": original.replace(b"javax.jms.Queue", b"javax.jms.QueueFactory", 1),
        "active-change": original.replace(b"<!ELEMENT web-app (icon?", b"<!ELEMENT web-app (icon*", 1),
        "split-token": original.replace(b"<!ELEMENT web-app", b"<!ELEMENT web<!-- split -->-app", 1),
        "external-entity": original + b'\n<!ENTITY x SYSTEM "file:///no-access">',
        "external-parameter": original + b'\n<!ENTITY % x SYSTEM "file:///no-access">%x;',
        "bad-comment": original.replace(b"<!--", b"<!-- invalid -- comment ", 1),
        "quoted-active": original.replace(b"id ID #IMPLIED", b'id CDATA "javax.jms.Queue"', 1),
        "extra-declaration": original + b"\n<!ELEMENT extra EMPTY>",
        "non-ascii": b"\xff" + original,
        "wrong-path": original,
    }

def regression(cache, cli, manifest):
    pins = {e["coordinate"]: e for e in manifest["targetApis"] + manifest["libraries"]}
    for profile in manifest.get("targetProfiles", []):
        replacement = profile["replacement"]["to"]
        pins[replacement["coordinate"]] = replacement
    source, core = (artifact(cache, pins[c]) for c in (SOURCE, CORE))
    references = [artifact(cache, pins[c]) for c in (SERVLET6, SERVLET61)]
    targets = [artifact(cache, e) for e in manifest["targetApis"]]
    original = read_entry(source, SOURCE_DTD)
    if sha(original) != EXPECTED_SOURCE_DTD or read_entry(core, SOURCE_DTD) != original:
        raise ValueError("Source historical DTD mismatch")
    reference_data = [read_entry(jar, REFERENCE_DTD) for jar in references]
    if any(sha(data) != EXPECTED_REFERENCE_DTD for data in reference_data):
        raise ValueError("Approved Servlet fixture DTD mismatch")
    if any(canonical_reference(data) != GRAMMAR for data in [original, *reference_data]):
        raise ValueError("Approved declaration grammar mismatch")
    with TemporaryDirectory(prefix="jb-historical-dtd-") as directory:
        temp = Path(directory)
        cases = {"historical-source": original, "servlet6-reference": reference_data[0],
                 "servlet61-reference": reference_data[1], **fixture_cases(original)}
        positive = {"historical-source", "servlet6-reference", "servlet61-reference"}
        for case, data in cases.items():
            jar, output = temp / (case + ".jar"), temp / (case + "-out.jar")
            name = SOURCE_DTD if case != "wrong-path" else "META-INF/other.dtd"
            with ZipFile(jar, "x") as archive:
                archive.writestr(name, data)
            before = digest(jar)
            code, scan = invoke(cli, "scan", jar)
            if case in positive:
                if code != 0 or not scan["eligible"] or scan["mappings"]:
                    raise ValueError("Recognized history refused")
                code, report = invoke(cli, "transform", jar, output)
                if code != 0 or digest(output) != report["outputSha256"] or read_entry(output, name) != data:
                    raise ValueError("Historical DTD changed")
            else:
                if code != 1 or scan["eligible"]:
                    raise ValueError("Unsafe or unrecognized grammar approved: " + case)
                code, report = invoke(cli, "transform", jar, output)
                if code != 2 or report.get("error") != "transformation_blocked" or output.exists():
                    raise ValueError("Unsafe grammar transformed")
            if digest(jar) != before:
                raise ValueError("Fixture modified")

        primary = check(cli, pins[SOURCE], source, targets)
        if (primary["status"] != "linkage_fail" or primary["changedClasses"] != 200
                or not primary["missingTargetRefused"] or len(primary["missing"]) != 21
                or finding_digest(primary["missing"]) != EXPECTED_MISSING):
            raise ValueError("Struts primary linkage evidence changed")
        required = {
            "Missing Jakarta class: jakarta/servlet/jsp/jspException",
            "Missing Jakarta method: jakarta/servlet/ServletRequest.getRealPath(Ljava/lang/String;)Ljava/lang/String;",
            "Missing Jakarta method: jakarta/servlet/http/HttpServletRequest.isRequestedSessionIdFromUrl()Z",
            "Unresolved Jakarta callback: org/apache/struts/upload/MultipartRequestWrapper -> jakarta/servlet/ServletRequest.getContentLengthLong()J",
        }
        if not required.issubset(primary["missing"]):
            raise ValueError("Expected genuine linkage failures disappeared")
        candidate = temp / "struts-candidate.jar"
        code, report = invoke(cli, "transform", source, candidate)
        if code != 0 or read_entry(candidate, SOURCE_DTD) != original:
            raise ValueError("Real Struts DTD changed")
        refused = temp / "must-not-publish.jar"
        code, report = invoke(cli, "migrate", source, refused, *targets)
        if (code != 2 or report.get("error") != "linkage_failed" or refused.exists()
                or sorted(report["missing"]) != sorted(primary["missing"])):
            raise ValueError("Verified migration failed to refuse genuine linkage")
        code, closure = invoke(cli, "closure", candidate, *targets)
        if code != 1 or closure["closurePassed"] or len(closure["missing"]) != 100 or closure["duplicates"]:
            raise ValueError("Struts primary structural closure evidence changed")
        directly_missing = [x["type"] for x in closure["missing"]
                            if any(o["archive"] == 1 for o in x["referencedBy"])]
        if len(directly_missing) != 73 or finding_digest(directly_missing) != EXPECTED_DIRECT_MISSING:
            raise ValueError("Unexpected Struts companion reference set")
        core_record = check(cli, pins[CORE], core, targets)
        expected_core = {"Unmapped resource reference: META-INF/maven/org.apache.struts/struts-core/pom.xml",
                         "Unmapped resource reference: org/apache/struts/validator/validator-rules-compressed.xml",
                         "Unmapped resource reference: org/apache/struts/validator/validator-rules.xml"}
        if core_record["status"] != "blocked" or set(core_record["blockers"]) != expected_core:
            raise ValueError("Struts Core blocker set changed")

    for coordinate, jar in zip((SOURCE, CORE, SERVLET6, SERVLET61), (source, core, *references)):
        if digest(jar) != pins[coordinate]["sha256"]:
            raise ValueError("Pinned source changed")
    return {"schemaVersion": 1, "grammarSha256": GRAMMAR, "historicalDtdSha256": sha(original),
            "fixtureCases": list(cases), "primary": primary, "directlyMissingCompanions": directly_missing,
            "closure": closure, "strutsCore": core_record}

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
    cli_sha = digest(cli)
    result = regression(cache, cli, json.loads(MANIFEST.read_text()))
    if digest(cli) != cli_sha:
        raise ValueError("CLI changed")
    with args.report.open("x", encoding="utf-8") as stream:
        json.dump({"cliSha256": cli_sha, **result}, stream, indent=2)
        stream.write("\n")
    print("Historical grammar byte-preservation checks passed; Struts remains incompatible with the pinned target.")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
