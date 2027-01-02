# Opt-in Gradle structural class-reference closure

The source candidate provides the explicit `jakartaBridgeClosure` task. It
checks the selected input and all companion JARs for missing structural
class references and duplicate definitions using the same bounded core
checker as the [CLI](../docs/cli-structural-closure.md). It is independent
of the existing scan, migrate and verify tasks. It is not bound to
`build` or `check`, creates no output JAR, and does not execute library
classes or alter dependency resolution.

After installing the matching source core into a local Maven cache and
including the Gradle plugin build (see [README](README.md)), configure:

```groovy
jakartaBridge {
    closureInputJar.set(layout.projectDirectory.file('libs/migrated.jar'))
}
```

For a Java project, the default `closureClasspath` is the union of
`compileClasspath` and `runtimeClasspath`, including compile-only
(provided) and runtime-only dependencies, **not** test configurations.
Projects without the Java plugin have no default companions. To inspect
a deliberately supplied production companion classpath in place of the
default, use `setFrom`:

```groovy
jakartaBridge {
    closureInputJar.set(layout.projectDirectory.file('libs/migrated.jar'))
    closureClasspath.setFrom(files('libs/companion-a.jar', 'libs/target-api.jar'))
}
```

Run against a complete trusted cache:

```sh
gradle --offline jakartaBridgeClosure
```

Gradle configuration resolution may fetch dependencies without `--offline`.
Use only authorized local, packaged, class-bearing flat JARs. Exploded project
outputs, linked files and non-JAR classpath entries are refused rather than
silently dropped. Explicit classpaths are the caller's responsibility: do
not add test-only files and mistake the result for production evidence.
Archive #1 is the explicit candidate, while companions are ordered
lexically by path, not assumed JVM precedence. Gradle's file collection
represents unique file paths; this task does not deduplicate equal bytes
at different paths or silently remove the explicit input if it is also on
the companion classpath. Such duplicate input archives are refused.

## Explicit hypothetical replacement

When inspecting a migrated candidate in a project still resolving its
original dependency, both JARs may contain duplicate classes. If the
original is intentionally replaced for this hypothetical view, identify
its **exact local resolved JAR** and SHA-256 from your trusted migration
record (not a guessed artifact name or broad configuration exclusion):

```groovy
jakartaBridge {
    closureInputJar.set(layout.projectDirectory.file('libs/migrated.jar'))
    closureReplacesJar.set(layout.projectDirectory.file('libs/original.jar'))
    closureReplacedSha256.set('ORIGINAL_64_HEX_SHA256')
}
```

Both replacement options are required together. The original must be exactly
one resolved companion file and match the recorded SHA-256 before and after
inspection; the candidate must be different bytes. Another resolved alias
or byte-identical copy of that original is refused. No other companions
are removed, and the dependency graph, configuration, cache and project files
are never modified. This is only a hypothetical structural classpath view,
not proof the selected JAR is the correct migrated replacement.

The task reports archive IDs, digests, class counts, missing type references
with owner archive IDs, and duplicate definitions (including JDK shadows).
It fails on missing/ambiguous types and unsupported or oversized archives.
A structural pass does not verify member linkage, callback implementation,
migration eligibility, runtime behavior or security. Run the existing
Jakarta linkage and application-level tests separately.

## Offline acceptance fixture

Use a trusted local Gradle 8.14+ distribution and a Maven cache populated by
the current source build:

```sh
BRIDGE_REPOSITORY="$PWD/.local-m2" bash bridge-gradle-plugin/tests/closure-fixture.sh
```

Set `GRADLE` to an absolute executable path if needed. The fixture generates
local synthetic JARs, consumes the actual included Gradle plugin build,
resolves no remote dependencies, and checks production/test-only scope,
missing/provided/runtime companions, exact replacement, duplicate archive
refusal, explicit companion overrides, no lifecycle binding and input/project
byte preservation. It never executes the synthetic classes and publishes nothing.
