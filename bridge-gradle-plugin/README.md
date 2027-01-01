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
