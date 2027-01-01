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
fresh, parsed Surefire reports from `bridge-core`, `bridge-cli` and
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
python3 -m unittest discover -s scripts -p test_verify_baseline.py
```
