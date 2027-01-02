# Experimental classpath-only projection regression

The original **Commons FileUpload 1.5** and **Commons Email 1.5** archives
remain blocked in the primary matrix due to their authentic embedded Maven
descriptors for legacy dependencies. Their exact unversioned OSGi package
imports are now recognized by the bounded manifest migration rule; arbitrary
manifest or publication metadata still cannot be modified or discarded.

The developer-only regression tests a narrower hypothesis: if distribution
metadata is excluded **only in an ephemeral diagnostic projection of these
two exact, SHA-256-pinned fixtures**, are their classes and unchanged
classpath resources structurally convertible against explicitly chosen APIs?

The test runs the ordinary CLI on each original and requires the exact
remaining POM blocker, exact recognized manifest mappings (four for Email,
two for FileUpload), and transformation refusal without an output. Only the pinned test
fixtures are projected, with all excluded manifest and Maven descriptor
digests recorded in the report; original metadata remains unchanged in the
source archive. All class entries, LICENSE and NOTICE and Email MIME data
are accounted for. A replacement manifest identifies the temporary input as
a local diagnostic with the source checksum. The ordinary CLI then transforms,
rescans, verifies and checks structural closure. Both the temporary projection
and transformed diagnostic are deleted at scope exit; no artifact is supplied
for distribution. The report does not change primary compatibility results.

Use a trusted locally built CLI and a populated Maven-layout cache containing
the original fixture and target API pins from [library-matrix.json](library-matrix.json).
Additional static closure inputs:

- javax.portlet:portlet-api:1.0 (unchanged legacy Portlet API; also pinned in
  companion-closure.json)
- commons-io:commons-io:2.11.0 (the FileUpload 1.5 POM's compile dependency;
  SHA-256 pinned in the regression)

```sh
python3 -B scripts/verify_classpath_projection.py --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar --report classpath-projection.json
```

Run separately on JDK 17 and 21 with a new report path. Full static structural
closure expects zero missing/duplicate types, including 325 reference types
for Email (Mail and Activation APIs) and 486 for FileUpload (Servlet, Portlet
and Commons IO). This is not runtime/provider behavior, OSGi resolution,
dependency publication or deployment qualification; the original artifact's
coordinates, descriptors and bundle semantics are **not** certified. Never
use this diagnostic as a production migration workaround. No third-party
application classes are executed, no artifact is installed or published, and
the original bytes remain unchanged.
