# Reproducible local verification baseline

JakartaBridge supports Java 17 and 21 for the Maven build. The baseline runs the
same Maven reactor lifecycle as CI, including the Spring Boot integration test.
It is a **developer check**, not release approval, runtime certification,
dependency vulnerability assessment or proof of compatibility with arbitrary
customer JARs. The Gradle plugin has its own build and fixture.

Install Python 3.9+, Maven 3.9.12+, Git (optional provenance), and the chosen JDK.
From the repository root, run:

```sh
python3 scripts/verify_baseline.py --jdk 17 --java-home /path/to/jdk17 --output ../jb-baseline17
python3 scripts/verify_baseline.py --jdk 21 --java-home /path/to/jdk21 --output ../jb-baseline21
```

PowerShell:

```powershell
py -3 scripts/verify_baseline.py --jdk 17 --java-home C:\Java\jdk17 --output ..\jb-baseline17
py -3 scripts/verify_baseline.py --jdk 21 --java-home C:\Java\jdk21 --output ..\jb-baseline21
```

These are sequential builds of the same checkout. Do not run Maven concurrently
in that checkout: both invocations clean its target directories. An explicit
`--java-home` is recommended; otherwise the running Maven JVM is checked against
`--jdk`. Specify a local Maven executable via `--maven` if necessary. The script
accepts only explicit settings, local-repository, offline and Spring Boot
release options, not arbitrary Maven flags. For example:

```sh
python3 scripts/verify_baseline.py --jdk 21 --spring 3.5.16 --offline --output ../jb-boot35
```

`--spring` overrides the root POM's pinned version, permitting repeatable local
checks of the supported versions from CI. `--settings` and `--local-repository`
accept paths for a developer's normal Maven setup. `--offline` requires all
dependencies to be cached already. Use a trusted, unchanged checkout and your
normal trusted Maven configuration; no wrapper can certify an untrusted
Maven executable, configuration or test implementation.

## Evidence and exit status

The output directory must be new and outside the checkout so Maven clean cannot
erase it. The script writes:

- `maven.log`: observed Maven version, compilation and test output, and build
  result. Retain locally; Maven may log local paths or other environment details.
- `result.json`: requested and observed JDK version, Maven and Spring Boot
  versions (including the Spring Boot artifact versions observed in the integration test classpath), Git commit/dirty flag (if available), invocation, timestamps,
  actual return code, test counts by module and SHA-256 of the log and each
  counted Surefire report.

Return code **0** means Maven completed `clean verify` successfully **and** the
fresh, parsed Surefire reports from `bridge-core`, `bridge-cli`, `bridge-maven-plugin` and
`bridge-integration-tests` contained executed tests on the expected JVM, with
zero test failures, errors, and skips. The integration test classpath must contain exactly one Spring Boot and autoconfigure artifact each with the selected release version. Return code **1** records a failed or
interrupted run (including a JVM mismatch, missing/stale reports, inconsistent
counts or nonzero Maven status). Invalid arguments or a reused output directory
are refused before starting. No previous run's counts can be accepted as a
passing baseline. The JSON includes numeric totals only when reports could
be assessed; missing evidence is never counted as passing.

The wrapper does not copy Surefire XML with its environment properties; JSON
contains report paths relative to the checkout and digests recorded at the time.
If raw reports are needed, archive them securely before another clean build.
Neither the script nor the fixture sends results anywhere.

Exercise report-gate behavior independently without dependencies:

```sh
python3 -B -m unittest discover -s scripts
```

## Offline Maven candidate preflight

**0.1.0 belongs to the published preview.** Never replace those artifacts.
A maintainer must first choose an unused stable numeric version newer than
0.1.0, update the reactor and commit the changes. An ordinary developer
baseline may still pass on 0.1.0; candidate preflight deliberately cannot.

After the full compatibility matrix, run one final baseline in a clean Git
checkout using the default Spring Boot version. Use a fresh evidence directory
and a populated Maven cache. Replace VERSION with the intended version:

```sh
python3 -B scripts/verify_baseline.py --jdk 17 --offline --output ../jb-final
python3 -B scripts/release_preflight.py --version VERSION --evidence ../jb-final
```

Run preflight **before another build overwrites target directories**. A successful
baseline records fresh core, CLI, CLI-all and Maven plugin JAR digests in
result.json and SHA256SUMS (paths relative to the checkout). Preflight compares
the clean commit, reactor coordinates, log, live Surefire reports, embedded
Maven coordinates and both checksum records. Exit 1 blocks staging. Rebuild
instead of editing evidence. No JAR is executed by preflight.

This is a consistency check for trusted local builds, not an authenticated
attestation. It does not check registry availability, the entire JDK/Spring
matrix, Gradle, signatures or production readiness, and publishes nothing.

## Generated migration performance baseline

Use the trusted development checkout and its own shaded CLI after a successful
clean verify. Run each size on JDK 17 and JDK 21, on an otherwise idle machine:

    java -Xmx256m -cp bridge-cli/target/bridge-cli-0.2.0-all.jar scripts/BridgeBenchmark.java 10
    java -Xmx256m -cp bridge-cli/target/bridge-cli-0.2.0-all.jar scripts/BridgeBenchmark.java 100
    java -Xmx256m -cp bridge-cli/target/bridge-cli-0.2.0-all.jar scripts/BridgeBenchmark.java 1000

Each run creates flat JARs with one servlet field per class and a synthetic
target API. No application classes are loaded. After three warmups, 20
iterations measure scan and full migration (including a second scan, static
linkage, temporary I/O and publication to a private temporary directory).
Times are nearest-rank median and p95 in microseconds, excluding JVM startup,
fixture generation, assertions and cleanup. Require exit 0: input preservation,
the exact change count, repeatable output bytes within this run, successful
static linkage, and rejection without a target are mandatory.

Keep the JSON with the CLI digest, source commit, JVM build, host and storage
details for comparisons on equivalent machines. The heap limit is not measured
peak usage. Results are not cold CLI latency, a production workload or a
hardware-independent performance threshold.

## Offline shaded CLI software bill of materials

Run after the local preflight above, before cleaning the build. Use the
Maven cache used for the build, the actual source version in place of VERSION,
and a new output file outside the checkout:

    python3 -B scripts/cli_sbom.py --version VERSION --evidence ../jb-final --cache ~/.m2/repository --output ../bridge-cli.cdx.json

This emits a CycloneDX 1.6 JSON inventory of the executable CLI, identified
by its Maven classifier, source commit and SHA-256. It lists the thin CLI,
core and three ASM inputs with their digests. It checks every non-directory
entry against the exact union of the inputs, except for manifests rewritten
by shading and the pinned ASM module descriptors omitted by the shader.
Unattributed, modified, missing and duplicate payload entries block output.
An ASM upgrade requires independently reviewing the pinned versions and hashes.

This is a local consistency check on trusted build artifacts. It does not
authenticate the publisher, scan for vulnerabilities or cover the build
toolchain, JDK, plugins, optional workbench, or user-supplied archives.
Do not ship an SBOM generated from another commit or JDK build.
