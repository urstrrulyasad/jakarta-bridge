# Offline real-library matrix

The typed API matrix is complemented by a separate corpus of **unmodified,
published third-party binary JARs**. This corpus exercises archive scan,
blocked transformation behavior, transformed output rescans, and static Jakarta
linkage where a transformation is eligible. These are not behavioral tests and
should never be interpreted as an endorsement of old artifact versions.

## Run locally

1. Build the current shaded CLI with Maven (`mvn -pl bridge-cli -am package`).
2. Obtain the exact artifact coordinates listed in
   [library-matrix.json](library-matrix.json) from a trusted Maven repository.
   Store them under a Maven-layout directory, for example
   `~/.m2/repository`. The manifest pins a SHA-256 for each JAR; the runner will
   reject missing or mismatched inputs. No dependency downloads occur during the
   run.
3. Run using Python 3.11+ and Java 17 or 21:

```sh
python3 scripts/verify_library_matrix.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report library-report.json
```

Use a new report destination for each run. The runner uses isolated temporary
directories, never executes library classes, and checks input hashes before and
after inspection. It creates a detailed report containing migration mappings,
blockers, missing Jakarta linkage and any regression against the pinned expected
outcome. The target classpath is deliberately limited to the API versions listed
in the manifest, not complete transitive applications.

| Outcome | Meaning |
|---|---|
| blocked | Scan found an unsupported format or resource; transform must refuse it. |
| no_mapping | No selected legacy namespace reference detected; no compatibility claim. |
| linkage_fail | Transform and rescan succeeded, but static verification failed with the listed APIs. |
| linkage_pass | Transform, rescan and static verification succeeded with the listed APIs. |

A blocked or failed sample is useful regression coverage, not a compatible
library. A successful static link is not a certification of runtime semantics,
dependency support or security. Use a current supported library version and
application-level validation for production.

## Recorded baseline

Using JDK 21, the 0.2.0 source CLI and the API versions in the manifest,
53 artifact versions were inspected:

- 45 blocked before transformation (for example, unsupported archive
  layouts, legacy manifest/resource references, or ambiguous strings).
- 5 contained no selected legacy namespace mappings.
- 3 transformed, rescanned and passed static Jakarta linkage: commons-fileupload
  1.1, commons-email 1.0 and commons-chain 1.1. The harness requires these
  positives to fail verification when all target APIs are omitted.

Commons Chain needs the Faces API. With only that API removed, verification
still reports missing UIViewRoot, ExternalContext and FacesContext. The two
standard servlet include attribute names are no longer inferred to be classes.

These are 53 **artifact-version observations**, not 53 distinct supported
libraries. Pinned expected outcomes and changed-class counts guard against
mistaking blocked or unchanged inputs for successes.

### Versioned OSGi imports remain blocked

Four observed manifest-only blockers have versioned OSGi imports: Wicket
core/request/util 8.16.0 imports Servlet packages with `[3.1,4)`; CXF RS
client 3.6.4 imports Common Annotations with `[1.2,2)` and JAX-RS with
`[2.1,3)`. A namespace-only substitution leaves constraints that do not
describe the intended Jakarta package exports. Picking newer constraints
automatically would change the bundle contract.

The scanner reports exact recognized versioned imports as additional
manual-review diagnostics. It does not edit the manifest, drop versions or
directives, guess equivalent package versions, or permit raw transformation of
these archives. Unknown header syntax retains the generic manifest blocker.
The next safe step is a separately reviewed target-specific OSGi migration plan
that specifies package ranges using actual target-bundle exports and includes
a resolver test against the complete application bundle graph.
