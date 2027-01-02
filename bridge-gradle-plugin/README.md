# JakartaBridge Gradle plugin

Optional build-time integration for Gradle 8.14+ on a Java 17 or newer
runtime. The plugin is not published. First populate your own Maven repository
from the JakartaBridge source root (with a Java 17+ JDK):

```sh
mvn -B install
```

Include the plugin build in your application's `settings.gradle`:

```groovy
pluginManagement {
    includeBuild('/path/to/jakarta-bridge/bridge-gradle-plugin')
    repositories {
        mavenLocal()
        mavenCentral()
    }
}
```

Then configure explicit inputs in the application's `build.gradle`:

```groovy
plugins {
    id 'java'
    id 'io.github.urstrrulyasad.jakartabridge'
}

jakartaBridge {
    // Defaults to the Java plugin's resolved runtimeClasspath.
    // Override e.g. scanClasspath.setFrom(configurations.compileClasspath)
    failOnBlockers.set(false) // Set true to fail on any unsupported archive.
    inputJar.set(layout.projectDirectory.file('libs/old-library.jar'))
    outputJar.set(layout.buildDirectory.file('jakarta/new-library.jar'))
    targetClasspath.from(configurations.compileClasspath)
}
```

Run these tasks separately:

```sh
gradle jakartaBridgeScan
gradle jakartaBridgeMigrate
gradle jakartaBridgeVerify
```

Scan reports each local resolved JAR, digest, mappings and blockers. Scan is
advisory by default and does not alter resolution; non-JAR artifacts are
excluded. Migration is explicit, one authorized input JAR at a time, and
refuses any existing output. The task calls the same core transform and static
Jakarta linkage gate as the CLI. Verification reads that output against the
specified target-library JARs. Neither task runs customer code. Select target
libraries appropriate to the application's Jakarta API versions; no dependency
replacement or runtime compatibility is inferred. Signed, nested and unsupported
archives remain blocked by the core. Gradle configuration may resolve dependencies
normally; supply Gradle's `--offline` option to prohibit dependency downloads.

The tasks do not support Gradle configuration-cache reuse. These explicit tasks are not wired into `build`, `check` or publishing. They
do not alter Gradle's cache artifacts or automatically choose a migrated
library instead of the original. Static verification is not a behavioral or
security certification. Only transform files you are authorized to modify.

## Development verification

```sh
gradle build
BRIDGE_REPOSITORY="$HOME/.m2/repository" bash tests/fixture.sh
```

The fixture synthesizes local stubs and a legacy JAR (whose static initializer
would throw if loaded), applies the actual Gradle plugin, scans, migrates,
verifies, refuses a missing-target class and refuses output overwrite. Set
`GRADLE` to the desired Gradle executable when it isn't on PATH. The fixture
runs offline and needs the core and its dependencies already in the specified
Maven repository.

## Optional dependency scan report

After installing the **matching source build** of bridge-core, add the
following to the consumer's build.gradle. Use a fresh destination in an
existing private directory on a filesystem with hard-link support.

~~~groovy
jakartaBridge {
    scanReport.set(layout.projectDirectory.file('bridge-scan.json'))
    failOnLegacy.set(true)
}
~~~

Run **jakartaBridgeScan**. Without scanReport the scan is log-only. If a
report is requested, a completed UTF-8 JSON report is published without
replacement before any strict-mode failure. Choose a new filename for each
run. An existing file or link is never replaced.

The report uses the same version 1 schema, actions, exact-content duplicate
markers and detail limits as the [Maven scan](../README.md#dependency-report-source-build).
Gradle's FileCollection includes local files without Maven coordinates.
The scope is scanClasspath. The coordinate jar:001:utils.jar identifies the
first JAR in resolved iteration order by ordinal and basename; it does not
claim an artifact identity. Compare digests across runs. At most 256 JARs
are scanned; non-JAR files are counted separately. Report fields can contain
sensitive file and class names. No local parent directories are added.

- failOnLegacy (default false) rejects MIGRATE and REVIEW.
- failOnBlockers (default false) rejects REVIEW only.
- Missing, symlinked or unreadable JARs produce INCOMPLETE and fail even
  in advisory mode. If Gradle dependency resolution itself fails, the task
  cannot inventory the file set. No complete report should be expected.

The scan neither transforms archives nor verifies runtime compatibility.

## Optional structural class-reference closure

See [the explicit Gradle closure task](closure.md) for independent structural
class presence checks, production companion selection, hypothetical replacement
and an offline acceptance fixture. The existing migration and Jakarta linkage
tasks are unchanged.

## Select an exact resolved dependency

See [resolved module input](resolved-input.md) for an optional exact
production GAV plus reviewed SHA-256 input, without hardcoding a Gradle cache
path. For offline consumer plugin resolution, configure the same complete local
cache in `pluginManagement.repositories` as shown in that guide.
