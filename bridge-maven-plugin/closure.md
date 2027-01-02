# Opt-in Maven structural closure

The source candidate exposes an explicit `closure` goal. It checks that all
structural class references in the supplied JAR and resolved production
companion JARs have unique definitions in the inspected archives or the
running JDK image. It is **not** the Jakarta member-linkage verifier, a
migration gate, application reachability analysis, or runtime certification.
See [structural closure scope and limits](../docs/cli-structural-closure.md).
It never transforms, executes or repacks a JAR.

From an already resolved Maven consumer project, using a locally installed
matching source candidate (0.2.0):

```sh
mvn -o -Dmaven.repo.local=/path/to/cache \
  io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:closure \
  -DjakartaBridge.input=/path/to/migrated.jar
```

Use `-o` and a complete trusted local cache for offline inspection. The goal
itself downloads nothing, but Maven normal dependency resolution can access
configured repositories without `-o`. The complete resolved compile, runtime,
provided and system dependency JARs are included. Test-scoped dependencies are
excluded even if another goal has resolved them. Metadata-only non-classpath
dependencies are omitted; unpackaged/unavailable or unsupported classpath
entries fail the goal rather than silently reducing coverage. The supplied
input is archive #1; companion archive IDs follow lexical resolved coordinate
order, not JVM classloader precedence. When the input is already the exact
same resolved file, it is inspected once. A separate byte-identical copy or
multiple aliases of the input are not silently deduplicated.

## Explicit hypothetical replacement

If the original library is still in the resolved Maven graph, inspecting the
migrated candidate **alongside** it may expose duplicate definitions or legacy
references. Do not remove it automatically. To inspect a hypothetical
replacement view, supply the **exact** original resolved coordinate
`groupId:artifactId:type:classifier:version` (empty classifier is an empty
field) and its trusted original SHA-256. Use the digest from your reviewed
migration record, not a guessed version or an arbitrary exclusion.

```sh
mvn -o -Dmaven.repo.local=/path/to/cache \
  io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:closure \
  -DjakartaBridge.input=/path/to/migrated.jar \
  -DjakartaBridge.replaces=example:legacy-library:jar::1.0 \
  -DjakartaBridge.replacedSha256=ORIGINAL_64_HEX_SHA256
```

Both replacement parameters are required together. Only one exact resolved
production JAR is omitted for this check; its bytes must match the original
digest before and after inspection, and the explicit candidate must be
different bytes. The goal refuses another resolved alias or byte-identical
copy of that original remaining in the inspected classpath. It retains all
other resolved dependencies, including existing transitive dependencies
of the original. It does not modify the POM, dependency graph, local
repository or Maven resolution; the hypothetical view does not prove the
candidate is a correct replacement. The caller is responsible for reviewing
migration provenance and actual consumer dependency changes.

The goal logs archive identifiers, coordinates, digests, counts, missing
classes and referring owner/archive IDs, and duplicate definitions including
JDK shadows. Maven fails for missing or duplicate definitions, malformed or
unsupported archives, invalid replacement requests, and limits. A structural
pass is only class-reference presence evidence, never approval to migrate or
deploy. Run the existing `verify`/integration, runtime and security tests
separately. This goal is not bound to a lifecycle by default and is unavailable
in the published 0.1.0 preview.

## Reproduce with generated fixtures

Build the current source plugin into a dedicated populated Maven cache with
JDK 17 or 21 and Maven 3.9.12+, then run:

```sh
mvn -B -ntp -Dmaven.repo.local="$PWD/.local-m2" -pl bridge-maven-plugin -am clean install
BRIDGE_REPOSITORY="$PWD/.local-m2" bash bridge-maven-plugin/tests/closure-fixture.sh
```

The fixture copies a trusted quiescent local repository, refuses symbolic
links, special files and reserved fixture coordinates, generates synthetic
classes without loading them and runs the packaged Maven goal offline.
It checks provided and test-only APIs, absent APIs, a transitive companion,
duplicate classes/archives, exact replacement and alias refusal, and original
bytes/POM preservation. It discards the private copy and publishes nothing.
