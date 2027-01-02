# Usage and migration checklist

## Before starting
1. Upgrade the application to the selected Spring Boot BOM in an isolated branch.
2. Run Maven's dependency tree (`mvn dependency:tree`) and identify unmaintained libraries, not the JDK.
3. Prefer an official vendor Jakarta-compatible version. Only transform when you have permission to do so.
4. Build/install JakartaBridge from source using the instructions in README.

## Example: legacy servlet helper
A typical old utility has this method:

```java
public String query(javax.servlet.ServletRequest request) {
    return request.getParameter("q");
}
```

After scanning a JAR containing it, the mapping report includes `javax/servlet/ServletRequest -> jakarta/servlet/ServletRequest`. The bytecode method descriptor and interface invocation owner are rewritten to the Jakarta namespace. A Spring Boot application can then invoke the method using a Jakarta ServletRequest, provided the replacement method exists in its target servlet API. No recompilation of the utility source is needed for this simple case.

The integration fixture in bridge-integration-tests also exercises a legacy `@javax.annotation.PostConstruct` method after transformation. The Spring application context invokes the resulting Jakarta annotation. `javax.sql.DataSource` stays unchanged.

## Parameter reference
| Interface | Operation | Required arguments | Outputs |
| --- | --- | --- | --- |
| Java | migrate | Input, output, list of target JARs | Validated new JAR, report, findings, hash; no output on a failed check |
| Java | scan | Path to input JAR | Report: input hash, classes, candidate count, mappings, blockers |
| Java | transform | Input and new output Path | New JAR and Report; exception on blocker |
| Java | verify | Migrated JAR and list of target JAR paths | Findings with missing or unmigrated types/members |
| Maven | scan | Project with resolved dependencies | Maven log, optional new JSON file via jakartaBridge.scanReport; filter via jakartaBridge.scanScope; strict failures retain report |
| Maven | transform | jakartaBridge.input, jakartaBridge.output | New JAR, logged hashes |
| Maven | verify | jakartaBridge.input; project dependencies | Failed Maven goal if missing/ambiguous Jakarta linkage |
| CLI | scan/transform/verify | Positional arguments | Text report and status code |
| CLI | [pom-review](cli-pom-review.md) | Original JAR | Read-only embedded POM declaration review and preserved scan blockers |

## Troubleshooting
- **Artifact not found:** Check the verified public Maven repository declaration in README or execute `mvn clean install` in its own repository first. The artifact is not hosted on Maven Central.
- **Output already exists:** choose a new output. The transformer deliberately never replaces existing files.
- **Signed JAR:** obtain a vendor-supported Jakarta release or approval and source for a legitimate rebuilt/re-signed artifact. Do not strip signature files to bypass this safeguard.
- **Unmapped resource:** inspect the relevant XML/properties/metadata with a proper source migration workflow. The tool will not globally replace strings or XML schemas.
- **Unsupported modular/multi-release/nested archive:** use a specialized migration tool or migrate the component from source. Do not modify archive metadata to evade the check.
- **Missing class/method:** verify using the actual target platform API JARs, not legacy javax artifacts. A removed API needs source-level redesign or a compatible version.
- **Duplicate class:** remove conflicting dependencies before verifying.
- **No mapping candidates:** the jar may already be Jakarta-compatible, may use preserved Java SE APIs, or may encode references dynamically. A clean scan is not a proof of compatibility.
- **NoClassDefFoundError/NoSuchMethodError after migration:** inspect the complete dependency tree; linkage checking intentionally focuses on Jakarta classes/members and cannot prove every linkage path, access rule or runtime behavior.

## Version strategy
Test the exact Spring Boot version used by your application. The Spring integration dependency is test-only; the core library is deliberately framework-independent. Run:
```bash
mvn clean verify -Dspring-boot.version=4.2.1
mvn clean verify -Dspring-boot.version=3.5.16
```
Update the version matrix when new stable releases are available. Do not use automatically selected snapshots in production.

## Production promotion
Capture original/transformed SHA-256 and source coordinates; retain license and provenance; review the transformed POM and SBOM; perform dependency vulnerability scanning, static analysis, application regression and integration tests; deploy to controlled environments; retain an approved rollback artifact. Transformation does not remediate pre-existing CVEs or authorize redistribution.

## Inventory a Boot JAR or WAR (source builds only)

Run the source-built CLI with `bundle application.war --json` or call
`BundleInventory.inspect(path)`. The report identifies direct, lowercase
.jar files in BOOT-INF/lib/, WEB-INF/lib/ and WEB-INF/lib-provided/ by entry
name and SHA-256, and lists mapping candidates and blockers for each.
The `duplicateClasses` array reports each ordinary .class entry name
found in more than one direct library and the sorted `owners` list of
library entry paths. Entry names are advisory (invalid/mismatched
class files still produce scan blockers); this is not a classloader
analysis. Multi-release paths and module-info.class are excluded, as
are application classes and deeper nested libraries. Duplicate rows and
owner paths are sorted lexically, not by classpath precedence. Library rows
retain the outer archive entry order.
It never loads, extracts, repacks or transforms the application. Treat entry
names and findings as sensitive when sharing a report.

The command always requires manual review (exit 1 on an inventory, 2 for
bad input or no supported library). It reads nested local ZIP records, not
their central directory, and does not establish archive validity, signature
validity, runtime linkage or classpath order. It does not scan application
classes, custom paths or deeper levels. Obtain the original standalone
libraries and use plan and migrate on those before rebuilding from source.
The outer archive retains standard scan limits; up to 256 inner libraries
share a separate 128 MiB expanded budget, 20,000 entries and 4 Mi characters
of findings and class/owner associations (including unique classes), with
the existing 16 MiB per-entry limit. Exceeding a limit refuses the entire
inventory, never a partial duplicate list.

## Servlet attribute strings

Bytecode may contain inlined Servlet API request/context attribute names. The
tool maps exact shared Servlet 4.0 / Jakarta Servlet 6.1 constants defined by
`RequestDispatcher`, `AsyncContext` and `ServletContext` (for example
`javax.servlet.include.path_info`) to their Jakarta spelling. Static linkage
does not look for a class with one of these exact attribute-string names.
Similar-looking strings, slash-form class names, class descriptors and typed
bytecode references remain subject to normal migration and linkage checks.
This limited allowlist is not a general property-name or string replacement.

## Inspect the effective view of a multi-release JAR (source builds only)

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar mr-inventory library.jar 17 --json
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar mr-inventory library.jar 21
```

Use the actual deployment feature version (17 or 21). The inventory uses the
JDK's explicit `JarFile` versioned view to select the highest eligible
version of a logical class, including version-only classes; without a
Multi-Release manifest, version paths are not selected. Conflicting JDK
multi-release settings are refused. The result identifies each selected
ordinary class (including module-info.class), logical entry and physical
source path, version (0 for the base), and raw class-header major/minor.
Nonconforming version paths actually selected by the JDK (such as a
version-8 entry) are reported as blockers rather than silently ignored.
Headers that exceed the requested Java version or require unsupported
preview bytecode are reported as blockers. Effective namespace mappings
and other scan blockers are advisory. Selection does not reproduce every
classloader, including custom loaders, nor does it check JVM linkage;
run verification under the actual deployment JDK against explicit target
libraries. The report excludes inactive variants, so it is not a complete
audit of the original JAR.

The command never loads, extracts, repacks, changes or signs the archive.
It always returns 1 for completed manual-review inventory, 2 for bad input
or conflicting settings or limits; it never grants migration approval.
The original signed, modular, multi-release and unsupported archive
migration gates remain unchanged. Standard 128 MiB, 16 MiB per entry,
20,000-entry archive limits and a separate 4 Mi-character report budget
apply. Entry names and findings may be sensitive.
