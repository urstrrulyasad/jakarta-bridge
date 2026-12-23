# Test evidence — 23 December 2026

## Executed compatibility matrix
All runs: OpenJDK 21.0.13.1, Maven 3.9.12, Linux. The environment lacked the full JDK release catalog (`ct.sym`), so the local build used `-Dmaven.compiler.release= -Dmaven.compiler.source=17 -Dmaven.compiler.target=17`. Standard CI uses a complete JDK and `--release 17`; Java 17 runtime validation is configured but was not executed in this local environment.

| Boot version | Core tests | Integration tests | Result |
| --- | ---: | ---: | --- |
| 3.5.16 | 16 | 1 | PASS |
| 4.0.11 | 16 | 1 | PASS |
| 4.1.4 | 16 | 1 | PASS |
| 4.2.1 | 16 | 1 | PASS |

68 total test executions (17 tests repeated across four framework versions), zero failures, zero errors, zero skipped. The integration test starts a real Spring Boot application context using a transformed synthetic legacy bean and verifies Jakarta lifecycle annotations, servlet API invocation and preservation of Java SE DataSource. It does not claim every Spring Boot feature or vendor library is compatible.

## Core test coverage
- Namespace allowlist and Java SE/JSR-305 preservation
- Deterministic transformation, reflection strings and unchanged original checksum
- Missing Jakarta classes and methods; duplicate dependency class rejection
- Single-call migration publishes only after static verification
- Service descriptor migration
- Path traversal and unsafe entry names
- Signed archives and manifest digests
- Duplicate ZIP entries and corrupt CRC
- Legacy XML schema blockers
- Compression bomb rejection
- Unsupported layouts and malformed classes
- Ambiguous strings and unsupported resources
- No overwrite of originals/existing files/symlinks
- Output entry collisions
- API namespace definition protection
- No execution of input static initializers

## Manual smoke tests (executed)
- CLI scan, transform and verify on a synthetic legacy bean JAR: PASS.
- Maven plugin scan, transform and verify on the same fixture/project classpath: PASS.
- CLI and Maven plugin produced the same migrated JAR checksum: `656705aba134a522e384ba0c48dabf98b1736c67978c607191d8477a7f4e048f`.

## Software composition check (executed)
OSV querybatch (Maven ecosystem) for org.ow2.asm:asm, asm-commons, asm-tree, all version 9.11.1. Returned three empty advisory result objects, meaning no matching advisories were reported by OSV when queried. This covers the core production dependency chain at the time of testing, not every test/build dependency or the security status of arbitrary transformed artifacts. No independent penetration test or full third-party security audit has been performed. Dependency review and Dependabot are configured for ongoing checks.

## Reproduction
```bash
for version in 3.5.16 4.0.11 4.1.4 4.2.1; do
  mvn -B -ntp clean verify -Dspring-boot.version="$version" || exit 1
done
```
Read SECURITY.md before analyzing untrusted archives or promoting a transformed artifact.

## Single-dependency consumer (executed)
A separate Maven consumer project using only `bridge-core:0.1.0`, a fresh local artifact cache with no installed JakartaBridge coordinates, and the packaged Maven-layout directory was built successfully. Maven resolved the parent POM, core artifact and all three transitive ASM artifacts. The consumer called the public scan API against the synthetic JAR and confirmed the expected two namespace mappings. This validates Maven-layout packaging independently of the reactor; remote public hosting was subsequently verified after publication.

## Public repository smoke test (executed after publication)
The public GitHub-hosted Maven artifact was downloaded and compared byte-for-byte with the locally tested JAR. SHA-256: `388bcb7c73daa4f68c972616fa233c0b6b4533ee6f33c6b92d8805c27113d41b`. A separate Maven consumer using the public raw repository URL and an artifact cache without installed JakartaBridge coordinates resolved the artifact and parent POM, built successfully, and ran the public scan API.
