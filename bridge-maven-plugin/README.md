# Maven plugin source-candidate acceptance

Build the current source checkout into a dedicated Maven local repository
using JDK 17 or 21 and Maven 3.9.12 or newer. For example, from the source root:

```sh
mvn -B -ntp -Dmaven.repo.local="$PWD/.local-m2" -pl bridge-maven-plugin -am clean install
BRIDGE_REPOSITORY="$PWD/.local-m2" bash bridge-maven-plugin/tests/fixture.sh
```

The fixture uses the matching installed source version, not the published
0.1.0 preview. Set `MAVEN` to an absolute executable path if it is not on
PATH. Python 3, Bash, javac, jar and sha256sum are required. It copies the
supplied local repository to a temporary directory and runs entirely offline;
the initial Maven build must populate dependencies in the local cache first.
Supply only a trusted, quiescent repository with no symbolic links, special
files or existing example.bridge-fixture coordinates.
The copy and generated synthetic artifacts are discarded after the run.

The consumer uses the actual packaged plugin. A scan bound to Maven's
`validate` lifecycle checks resolved direct and transitive dependencies,
duplicate content, production/runtime exclusions and strict scan failure
with a diagnostic report. Explicit migrate and verify goals use the
compile/runtime dependency set including provided APIs; test-only APIs do
not establish production linkage. The fixture exercises both successful
operations and missing API refusal, non-overwriting output and report
behavior, malformed dependencies and original dependency/POM preservation.

Inputs are synthetic, generated in the fixture and never executed. The
legacy class's static initializer throws if loaded. These tests are
local plugin acceptance checks, not general runtime compatibility or
security certification. The fixture publishes nothing.

## Optional structural class-reference closure

See [the explicit closure goal and replacement fixture](closure.md) for a
read-only check of a candidate plus resolved production dependency JARs.
This is independent of the Jakarta member-linkage verifier.

## Optional exact resolved dependency migration

See [the coordinate-and-digest input mode](resolved-input.md) for reviewed
direct or transitive Maven artifacts. The existing explicit file input remains
supported.
