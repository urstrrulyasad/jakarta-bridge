# JakartaBridge
**A free, open-source build-time compatibility toolkit for legacy Java EE dependencies.**

Upgrading Spring Boot should not mean waiting indefinitely for an abandoned utility JAR. JakartaBridge finds migration candidates, produces a separate Jakarta-compatible binary where possible, and checks Jakarta class and member references against the APIs in your target environment.

> **Preview (0.1.0):** Namespace migration is not a universal compatibility fix. A regular dependency cannot alter the Maven compiler's classpath, change the JVM's type identity rules, or restore removed APIs. Always verify the transformed binary and run your application's regression tests. Do not deploy an unreviewed artifact to production.

## What you get
- **One library dependency** (`bridge-core`): scan, transform, SHA-256 checksums, static Jakarta linkage validation.
- **Optional Maven plugin**: scan your resolved direct/transitive dependencies, explicitly transform a chosen JAR, verify against the project's dependency classpath.
- **Optional CLI**: one executable JAR for the same operations without integrating Java code.
- Conservative handling of annotations, descriptors, signatures, bytecode instructions, method handles, service descriptors and exact reflective class-name strings through ASM.
- No execution or extraction of input JARs, no writes to the original artifact or automatic changes to your dependency graph.

## Source candidate 0.2.0 (unpublished): verified migration

The published **0.1.0** binaries do **not** include the following commands.
Build this checkout locally first. Use a dedicated Maven local repository to
keep development artifacts separate from the published preview.

    mvn -Dmaven.repo.local="$PWD/.local-m2" clean install
    java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar migrate legacy.jar migrated.jar target-api.jar --json

The CLI also accepts a trailing --json for scan, transform, verify, closure and compare-targets.
Reports use schemaVersion 1. A scan or raw transformation is not a linkage
check: linkagePassed is null until verification runs. Exit 0 indicates
success, 1 a blocked scan or missing linkage during verification, and 2
invalid usage or an operation that could not complete. The verified
migration command checks the candidate before creating the requested output.
It refuses to replace a file. Keep the original dependency available for
rollback. Use the target application's Jakarta API JARs, not legacy API
implementations. Review reports before sharing: they may include type names.

For a flat classpath, use [`migrate-members` or `verify-members`](docs/cli-selected-members.md)
to check direct public declarations on selected companions. The former
requires a passing check **before** publishing a new JAR; the latter is read-only.
Neither proves full JVM linkage or checks owners absent from the supplied classpath.

For a Maven consumer whose dependencies include the target APIs, run this
from its project directory using the same absolute local repository path:

    mvn -Dmaven.repo.local=/absolute/path/to/.local-m2 \
      io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:migrate \
      -DjakartaBridge.input=legacy.jar -DjakartaBridge.output=migrated.jar

The plugin uses compile and runtime dependencies (including provided APIs)
rather than test-only libraries. It never modifies the consumer POM.
For Gradle, see the [included build and offline example](bridge-gradle-plugin/README.md).

### Plan and recover a migration

    java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar plan app.jar utils.jar --json

Pass an ordered list of 1–256 already-resolved JARs. The read-only plan maps
each one-based input position to its SHA-256, classes, mappings, blockers and
a proposed action. `MIGRATE` is a candidate for transformation, `REVIEW`
indicates a blocker, and `NO_MAPPING` means no allowlisted migration was
found, **not** proof of compatibility. The report also identifies duplicate
class entries and their owning input positions. Resolve duplicates before
using individual recommendations. Exit 1 indicates a duplicate or blocker;
invalid inputs and inventory limit errors exit 2. No JARs are changed.
The plan covers ordinary class entries only; it does not resolve dependencies,
model classloader order or check for vulnerabilities. Inventory limits are
200,000 class entries and 32 MiB of estimated class, mapping and blocker text.

Record both digests from a successful migration and retain the original.
[Recover the original](docs/rollback.md) into a new file without replacing
the migrated output. For evidence from a local build, use the
[verification script](docs/verification.md).

## Optional local workbench

[Open the workbench guide](workbench/README.md) for browser-based JAR scans, static Maven and Gradle declaration review, and offline report exports. This is a development feature, not part of the published 0.1.0 artifacts.

## Compatibility
Java 17 is the target bytecode baseline. The project uses ASM 9.11.1 for class-file transformation; it has no Spring runtime dependency. The CI matrix tests Java 17 and 21 with the following Spring Boot patch releases:
| Spring Boot | Target |
| --- | --- |
| 3.5.16 | Jakarta EE 10-era APIs; last OSS patch in the 3.5 line |
| 4.0.11 | Jakarta EE 11-era APIs |
| 4.1.4 | Modern Jakarta APIs |
| 4.2.1 | Current stable release at the time of this preview (December 2026) |

See [test evidence](docs/test-results.md) for **actually executed** tests; a CI target is not a claim of full framework compatibility. API changes beyond namespace renames remain the responsibility of the application team.

## Quick start — use the free public Maven repository
Requirements: JDK 17+ (full JDK) and Maven 3.9.12+ for building the project. Release 0.1.0 is provided at no cost from this repository's Maven-layout artifact directory. It is **not published to Maven Central**.

Add the repository once in your project or organization's artifact manager:
```xml
<repositories>
    <repository>
        <id>jakarta-bridge-releases</id>
        <url>https://raw.githubusercontent.com/urstrrulyasad/jakarta-bridge/main/maven-repository</url>
        <releases><enabled>true</enabled><checksumPolicy>fail</checksumPolicy></releases>
        <snapshots><enabled>false</enabled></snapshots>
    </repository>
</repositories>
```
Use the fixed version shown below. For controlled deployments, mirror approved artifacts in your own repository and verify the [SHA-256 checksums](maven-repository/io/github/urstrrulyasad/jakartabridge/bridge-core/0.1.0/bridge-core-0.1.0.jar.sha256). No authentication is required for this public repository.

### Alternative — build from source
```bash
git clone https://github.com/urstrrulyasad/jakarta-bridge.git
cd jakarta-bridge
mvn clean install
```
This installs the unpublished **0.2.0** source candidate, not the released 0.1.0 preview. The source is public and free under the [Apache 2.0 license](LICENSE). The build installs artifacts in your local Maven repository. No additional repository declaration is required for a local source install.

### Option A — single Maven dependency (Java API)
For the published preview, add the public repository and the dependency below. To use locally built candidate features (including the migration example), change the version to 0.2.0 after installing this source checkout.

```xml
<dependency>
    <groupId>io.github.urstrrulyasad.jakartabridge</groupId>
    <artifactId>bridge-core</artifactId>
    <version>0.1.0</version>
</dependency>
```

```java
import io.github.urstrrulyasad.jakartabridge.JakartaBridge;
import java.nio.file.Path;
import java.util.List;

var bridge = new JakartaBridge();
var input = Path.of("legacy-utils.jar");
var output = Path.of("legacy-utils-jakarta.jar");

// Optional preflight:
var report = bridge.scan(input);
System.out.println(report.mappings());
if (!report.eligible()) {
    throw new IllegalStateException("Manual review required: " + report.blockers());
}

// Transform and validate in one call; publish only if validation passes.
var result = bridge.migrate(input, output,
    List.of(Path.of("jakarta.servlet-api.jar"),
            Path.of("jakarta.annotation-api.jar")));
System.out.println(result.outputSha256());
```
Use real paths to the API JARs from your target application's exact dependency set. Do this in build tooling, not during HTTP request processing or application startup. Replace the legacy dependency with the reviewed, transformed artifact as described below.

### Option B — Maven build plugin
Use 0.1.0 for the published preview, or change the POM and fully qualified goals to 0.2.0 after installing the source candidate.
For applications that need to inspect their dependency graph or transform an artifact before packaging, use the optional plugin rather than a runtime library. If using the public repository, add the same repository URL/id under `<pluginRepositories><pluginRepository>...</pluginRepository></pluginRepositories>` for Maven plugin resolution.

```xml
<build>
    <plugins>
        <plugin>
            <groupId>io.github.urstrrulyasad.jakartabridge</groupId>
            <artifactId>bridge-maven-plugin</artifactId>
            <version>0.1.0</version>
        </plugin>
    </plugins>
</build>
```

```bash
mvn jakarta-bridge:scan
mvn jakarta-bridge:scan -DjakartaBridge.failOnLegacy=true
mvn jakarta-bridge:transform -DjakartaBridge.input=legacy-utils.jar -DjakartaBridge.output=legacy-utils-jakarta.jar
mvn jakarta-bridge:verify -DjakartaBridge.input=legacy-utils-jakarta.jar
```

If prefix resolution is unavailable, use the fully-qualified goal:
```bash
mvn io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.1.0:scan
```

Scan reports blocked/legacy dependencies and never alters local Maven cache contents. Strict scan fails the build if a legacy reference, blocker, or incomplete scan is encountered; it can also flag modern signed or modular JARs as unsupported. Transform requires explicit input and a new output path; the parent output directory must already exist. Verify checks Jakarta class/member existence against the resolved dependency JARs. It does not automatically replace any dependency.

#### Dependency report (source build)

For the same report format on a Gradle classpath, see the [Gradle scan guide](bridge-gradle-plugin/README.md#optional-dependency-scan-report).

Install this branch into an isolated local Maven repository first; the previously published 0.1.0 binary does not include these options. In the consumer module use the same repository, a fresh output name and an existing, trusted report directory:

```bash
mvn io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:scan \
  -DjakartaBridge.scanScope=production \
  -DjakartaBridge.scanReport=dependencies.json \
  -DjakartaBridge.failOnLegacy=true
```

- `all` (default) includes test dependencies. `production` excludes tests but includes provided and system dependencies. `runtime` selects only compile and runtime scopes. These are filters **after** Maven resolves its test graph, not switches to prevent dependency downloads. Use Maven offline mode only with a complete cache.
- Without `scanReport`, the scan is log-only. A requested UTF-8 JSON file is written before a strict scan fails, using a temporary file and a no-replace hard link in the same directory. Unsupported filesystems or an existing destination fail the goal. Use a unique path per module and run; never write into the dependency cache.
- The version 1 report sorts resolved JARs by `groupId:artifactId:type:classifier:version` and scope. A missing classifier is the empty field. Each record has an action: `NO_MAPPING`, `MIGRATE` (candidate only), `REVIEW` (blocked), or `INCOMPLETE` (missing, symlinked, unpackaged reactor output, unreadable or invalid JAR). Strict mode fails on any of the last three. Package reactor modules first. Non-JARs and scope exclusions are counted separately.
- Successful reads include the SHA-256, class counts and the first 100 mappings and blockers each, with full counts and individual detail text limited to 1,024 UTF-16 units plus an ellipsis. `sameContentAs` points to the first coordinate with identical bytes, not necessarily a dependency conflict. No local file paths or exception messages are added to the report; dependency names and archive metadata may still be sensitive. This is neither duplicate-class analysis nor a compatibility certificate.

### Option C — executable CLI
Download [the executable CLI JAR](https://github.com/urstrrulyasad/jakarta-bridge/blob/main/maven-repository/io/github/urstrrulyasad/jakartabridge/bridge-cli/0.1.0/bridge-cli-0.1.0-all.jar) or build from source; the commands below use the source build location.
```bash
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar scan legacy-utils.jar
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar transform legacy-utils.jar legacy-utils-jakarta.jar
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar verify legacy-utils-jakarta.jar jakarta.servlet-api.jar jakarta.annotation-api.jar
```
Exit code 0: operation succeeded (not production certification); 1: scan/linkage blocker; 2: usage or processing error.

Inspect missing and duplicate structural class references across an explicit local
classpath with the source-build [closure command](docs/cli-structural-closure.md).
This is independent of Jakarta member linkage verification and runtime testing.

Compare the same transformed artifact against two independent local API
classpaths using the source-build [compare-targets command](docs/cli-target-comparison.md).
It reports each target's findings and their differences without changing any
files or automatically selecting a passing target.

## Use the transformed JAR in your application
Do not overwrite the original coordinate in your local Maven cache. This example installs a reviewed synthetic artifact under a new internal coordinate; for real vendor JARs, review redistribution and modification rights first.

```bash
mvn install:install-file -Dfile=legacy-utils-jakarta.jar \
  -DgroupId=com.example.migrated -DartifactId=legacy-utils-jakarta \
  -Dversion=1.0.0-jakarta -Dpackaging=jar -DgeneratePom=true
```
Replace the original dependency with:
```xml
<dependency>
    <groupId>com.example.migrated</groupId>
    <artifactId>legacy-utils-jakarta</artifactId>
    <version>1.0.0-jakarta</version>
</dependency>
```
The generated POM does not preserve transitive dependency metadata. In an enterprise release, supply a reviewed POM with migrated dependencies and exclude the original JAR from every transitive path. Use Boot's supported Jakarta API versions. Run a clean compile, full test suite, startup smoke test and security review before deployment.

## Migration scope
- Migrates selected Java EE packages such as servlet, persistence, validation, transaction, CDI, JAX-RS, JAXB, JSON-P, mail and selected lifecycle annotations.
- Source builds migrate Jakarta Authorization (`javax.security.jacc`) and Authentication (`javax.security.auth.message`) without changing Java SE types such as `javax.security.auth.Subject`. Supply the corresponding Jakarta APIs on the verification classpath.
- Preserves Java SE namespaces including `javax.sql`, `javax.crypto`, `javax.net.ssl`, `javax.naming`, `javax.xml.parsers`, `javax.transaction.xa`, and annotation processing. Third-party JSR-305 annotations are not renamed.
- Does not restore removed classes or methods, adapt Hibernate 5 to Hibernate 6/7, fix old Spring extension contracts, rewrite arbitrary XML schemas, or migrate source code. Dynamic reflective names, native code, serialized data, custom attributes and changed semantics may need manual work.
- Source-build integration tests include a [typed API compatibility matrix](docs/api-compatibility-matrix.md) with real legacy and Jakarta API artifacts.
- Source builds support [plain Spring Boot ConditionalOnClass metadata](docs/spring-conditions.md) for classes in the same archive. This does not convert starter registration formats.
- Signed, modular, multi-release, nested or malformed input archives and ambiguous legacy resource references are blocked for manual review.

## Architecture
```mermaid
flowchart LR
    A[Legacy JAR] --> B[Bounded archive scanner]
    B --> C[Allowlisted ASM transformation]
    C --> D[New JAR + SHA-256]
    B --> E[Blockers and mappings]
    D --> F[Static Jakarta linkage check]
    G[Target API JARs] --> F
    F --> H[Application regression tests]
```

## Documentation
- [Migration walkthrough and troubleshooting](docs/usage.md)
- [Verify framework callbacks and diagnose missing implementations](docs/callback-compatibility.md)
- [Security model and responsible disclosure](SECURITY.md)
- [Test evidence and limits](docs/test-results.md)
- [Contributing](CONTRIBUTING.md)
- [License](LICENSE)

## Prior art and dependencies
JakartaBridge uses [ASM](https://asm.ow2.io/) (BSD-3-Clause); see [third-party notices](NOTICE). Existing projects such as [Eclipse Transformer](https://github.com/eclipse-transformer/transformer), [OpenRewrite](https://github.com/openrewrite/rewrite-migrate-java) and the [Tomcat migration tool](https://github.com/apache/tomcat-jakartaee-migration) offer broader binary/source migration capabilities. JakartaBridge focuses on explicit, conservative JAR transformation and a static Jakarta linkage preflight. Contributions and compatibility test cases are welcome.
