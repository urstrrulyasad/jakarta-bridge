# Select one exact resolved Gradle dependency for migration

The source Gradle plugin can migrate an explicit `inputJar` as before.
Alternatively, select a **single artifact from the application's already
resolved production dependency graph** without looking up a cache path
manually. Review the exact artifact's GAV and SHA-256 using trusted dependency
resolution/provenance records first. Do not use a filename guess or request
a different version automatically.

Include the source plugin build as described in [README](README.md), install
the matching bridge-core into a trusted local Maven repository and configure:

```groovy
dependencies {
    implementation 'example:old-library:1.0'
}
jakartaBridge {
    // These two replace inputJar; do not configure both modes.
    inputModuleCoordinate.set('example:old-library:1.0')
    inputModuleSha256.set('REVIEWED_ORIGINAL_64_HEX_SHA256')
    inputConfiguration.set('runtimeClasspath') // default; or compileClasspath
    outputJar.set(layout.buildDirectory.file('jakarta/migrated.jar'))
    targetClasspath.setFrom(files('libs/jakarta-api.jar'))
}
```

```sh
gradle --offline -PbridgeRepository=/absolute/path/to/source-build-cache jakartaBridgeMigrate
gradle --offline -PbridgeRepository=/absolute/path/to/source-build-cache jakartaBridgeVerify
```

The exact resolved external module identifier, not the requested selector or
filename, must match. This supports direct/transitive resolved modules and
compile-only inputs via `compileClasspath`; no test configurations,
project substitution or local file artifacts are inferred. A version changed
by conflict resolution, missing artifact or multiple artifacts for the GAV
(such as default and classifier JARs) fail rather than selecting one by
accident. Use the original explicit file mode for a separately reviewed
classifier, project output or local JAR.

Gradle resolution uses the application's normal configuration and may contact
repositories without `--offline`. With `-PbridgeRepository=...`, the
included plugin build can resolve its bridge-core and build dependencies from
that explicit Maven-layout cache. Populate it with the matching source build
and required dependencies before running offline; the existing repository
resolution behavior of the included project is unchanged. The consumer's own
`pluginManagement.repositories` also needs access to that cache for the
included plugin's implementation dependencies. For a completely local
consumer use:

```groovy
pluginManagement {
    includeBuild('/path/to/jakarta-bridge/bridge-gradle-plugin')
    repositories {
        maven { url = uri(providers.gradleProperty('bridgeRepository').get()) }
    }
}
```

This does not replace the consumer application's dependency repositories.

The task checks the exact input hash using a bounded private snapshot of the
resolved JAR and migrates those reviewed bytes. It never overwrites or
modifies the original resolved dependency, changes the dependency graph,
or chooses a migrated replacement automatically. In resolved-module mode
the explicit target classpath must not contain the original resolved JAR or
a byte-identical copy. It has the existing archive limits and a 256 MiB
aggregate limit; supply only the intended target libraries. The core still
requires its normal migration and static member-linkage checks and a new
output file. Neither the input snapshot nor the produced candidate is
executed. A static migration is not runtime/security certification.

## Offline fixture

With a trusted Gradle 8.14+ executable, JDK 17 or 21 and a Maven cache
populated by `mvn -pl bridge-core -am clean install` in the matching source
checkout:

```sh
BRIDGE_REPOSITORY="$PWD/.local-m2" bash bridge-gradle-plugin/tests/resolved-input-fixture.sh
```

Set `GRADLE` to the absolute executable when it is not on PATH. The fixture
uses a private Gradle home/daemon (or an explicitly supplied dedicated
`BRIDGE_FIXTURE_GRADLE_HOME`, whose daemon is stopped on exit) and a generated local Maven-layout consumer
repository; no remote resolution occurs. It verifies actual transitive
artifact selection, version conflict, ambiguous classifier, hash/scope
refusal, original-in-target refusal, missing API refusal, compile-only and
explicit-file mode success, verify, private source cleanup and output preservation. All generated
classes are inspected but never executed. Nothing is published.
