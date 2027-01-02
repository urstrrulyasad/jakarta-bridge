# Offline real companion class-reference closure

This optional regression comparison complements, but does not modify, the
primary [real-library matrix](real-library-matrix.md), the
[platform API comparison](platform-matrix.json), or ordinary migration and
verification behavior. It demonstrates why the
[structural closure checker](../cli-structural-closure.md) is independent of
Jakarta member-linkage checks.

The scenarios use original third-party binary JARs and explicitly pinned
companion artifacts, inspect only class-file metadata and never execute a
library or its build. The old artifacts are historical test inputs,
**not recommended production dependencies** or a supported stack.

## Reproduce

1. Build the source candidate shaded CLI.
2. Populate a local Maven-layout cache with the two original library artifacts
   from [library-matrix.json](library-matrix.json) and the five companion
   artifacts pinned in [companion-closure.json](companion-closure.json).
   Obtain the exact coordinates from your trusted Maven repository. The
   manifest pins SHA-256 for each companion; the runner also validates the
   unchanged primary input pins.
3. Run with Python 3.11+ and Java 17 or 21 on PATH, using a new report path
   outside artifact repositories:

```sh
python3 scripts/verify_companion_closure.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report companion-report.json
```

The runner downloads nothing. It transforms each input exactly once;
rescans the migrated candidate; verifies both the same candidate and the
complete explicit companion set with Jakarta `verify` and structural
`closure`; then repeats those checks with exactly one named companion
omitted. The candidate SHA-256 is checked after each operation. The report
retains ordered archive IDs/digests/class counts, resolution counts, the
complete missing-type/owner and duplicate findings, and Jakarta-linkage
outcomes. It also records Java version and CLI SHA-256. It fails if any
pinned input changes, if the actual classpath/order or candidate changes, or
if any exact expected observation changes. Exit 0 means the expected
positive and negative controls matched, not that the omitted sets passed.

## Measured observations

| Migrated original | Full explicit companion set | Full closure | Omitted companion | Closure with omission | Jakarta verify with omission |
|---|---|---:|---|---|---|
| Commons Email 1.0 | Jakarta Mail 2.1.3, Jakarta Activation 2.1.3 | Pass (314 referenced types) | Jakarta Activation | Fail (4 missing types) | Fail (5 findings) |
| Commons FileUpload 1.1 | Jakarta Servlet 6.1.0, Portlet API 1.0, Commons IO 1.1 | Pass (261 referenced types) | Commons IO | Fail (3 missing types) | Pass |

Independent runs on JDK 17 and JDK 21 produced identical per-library
reports, candidate SHA-256 values and exact findings, with no discrepancies.
Both full sets pass the separate Jakarta static member-linkage check; neither
has duplicate definitions in the closure report. The exact missing types,
referring owners, archive indices and expected result counts are pinned in
the companion manifest rather than only expected success/failure flags.

For Commons Email, removing Activation leaves missing DataHandler,
DataSource, FileDataSource and URLDataSource. Some references come from the
migrated Email artifact and some from the Mail API companion. Closure
therefore checks structural dependencies within companions as well as the
top-level input. No mail transport provider or SMTP behavior is tested.

For FileUpload, the published [1.1 POM](https://repo.maven.apache.org/maven2/commons-fileupload/commons-fileupload/1.1/commons-fileupload-1.1.pom)
declares Commons IO 1.1 and provided Servlet/Portlet APIs. This comparison
uses the pinned Jakarta Servlet 6.1 API rather than the old Servlet 2.3 API,
and includes the exact historical Commons IO and Portlet companions.
The original SHA-256 pins for Commons IO and Portlet were computed after
checking the downloaded bytes against their Maven Central SHA-1 sidecars.
No legacy Servlet library is included; `javax.portlet` is deliberately outside
the current Jakarta namespace allowlist. Omitting Commons IO leaves three
missing non-Jakarta class names referenced by
`org/apache/commons/fileupload/disk/DiskFileItem`:

- `org/apache/commons/io/FileCleaner`
- `org/apache/commons/io/IOUtils`
- `org/apache/commons/io/output/DeferredFileOutputStream`

The Jakarta-only member verifier still passes this omitted case. The
structural checker correctly refuses it. A successful Jakarta member check
thus cannot substitute for checking the rest of the companion classpath.

## Limits

A full static closure pass refers only to the exact supplied class-bearing
JARs and the current JDK image; it is not transitive Maven resolution,
behavioral compatibility, runtime provider discovery or full application
dependency certification. Closure checks class presence and duplicates,
not all non-Jakarta member signatures, dynamic reflection, security or
application execution. No dependency set is automatically selected,
downloaded, downgraded or modified by the CLI, and no migration refusal or
primary matrix expectation is relaxed by this comparison.
