# Review embedded Maven POM blockers

Use `plan` or `scan` first. If an archive blocker identifies
`META-INF/maven/.../pom.xml`, inspect the exact original archive:

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar pom-review input.jar
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar pom-review input.jar --json
```

The report retains the archive's SHA-256 and existing scan blockers. It
identifies legacy-looking or unresolved declarations by indexed element path:
project and profile dependencies, dependency-management declarations, plugin
dependencies, and exclusions. Literal legacy coordinates include the declared
version and scope, not an effective value. Missing or ambiguous fields and
expressions are explicitly marked; nothing is interpolated.
Known legacy Servlet and Mail coordinates receive a target-family review
suggestion, never a generated replacement version. For Mail, the API and
implementation must be considered together. Exclusions are a separate
graph-review concern. Other legacy-looking metadata (such as OSGi settings)
is located without exporting the property value or raw XML.

This is a deliberately bounded parser for standard Maven POM descriptor entry
paths. It does not load parent POMs, run builds, resolve dependencies, evaluate
profiles, process external XML entities/DTDs/schema URLs, or modify any archive.
An ordinary successful inspection exits **1** because review remains required,
even when no embedded POM is present. An unsupported/malformed descriptor or
operation failure exits **2**. The JSON field `complete` means the matching POM
entries were parsed, not that the effective dependency graph is understood or
that migration is approved. Descriptor diagnostics and archive limits can
prevent a full inspection.

After reviewing the declaration, use a supported newer library version or
prepare a separately reviewed source build against the intended Jakarta API
and provider versions. Run the resulting artifact through the existing
`scan`, `verify`, structural `closure`, and application tests. The original
embedded POM remains untouched; no existing transformation blocker is waived.

## Pinned real-library acceptance

With the trusted local Maven-layout cache from
[the real-library matrix](compatibility/real-library-matrix.md), run:

```sh
python3 scripts/verify_pom_review.py --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar
```

The script verifies all four exact pinned input hashes before read-only CLI
inspection: Commons FileUpload 1.5 (provided Servlet API 2.4 and legacy OSGi
settings), Commons Email 1.5 (declared Mail 1.5.6 and a Mail exclusion), Tiles
Servlet 2.2.2 (provided Servlet API 2.5) and Tiles Core 2.2.2 (test-only
Servlet API 2.5). It requires the original POM blocker and digest to remain.
A test dependency is not evidence of production linkage.
