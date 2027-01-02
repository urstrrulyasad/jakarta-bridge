# Migrate one reviewed resolved Maven module

The existing `jakartaBridge.input` path mode is unchanged. For a dependency
selected by the application's actual Maven dependency graph, use the optional
coordinate-and-digest mode of the same explicit `migrate` goal. First run
`scan` and review the exact archive coordinate and SHA-256 in its report.
For example, from a trusted consumer project with the intended Jakarta target
API already present in compile/runtime/provided dependencies:

```sh
mvn -o io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:scan \
  -DjakartaBridge.scanScope=production \
  -DjakartaBridge.scanReport=production.json

mkdir -p target
mvn -o io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:0.2.0:migrate \
  -DjakartaBridge.inputCoordinate=example:legacy-helper:jar::1.0 \
  -DjakartaBridge.inputSha256=REPLACE_WITH_REVIEWED_64_HEX_SHA256 \
  -DjakartaBridge.output=target/migrated.jar
```

The five coordinate fields are group, artifact, type, classifier (empty when
absent), and exact resolved version. A dependency declared transitively is
eligible, but a version that lost Maven mediation is not. Test-only dependencies
cannot supply the input or Jakarta API target. System-path dependencies cannot
be selected as external module inputs. The goal excludes exactly the selected
artifact from the static target check, and refuses a same-file or same-byte
copy that remains under another production coordinate. It bounds the input and
archive count/size, verifies a private snapshot against the reviewed digest,
then uses the core's migration and Jakarta linkage checks. No existing output
is replaced. The output parent must already exist.

Use a trusted local repository and project; `-o` prevents Maven downloading
dependencies. The plugin itself makes no repository writes, POM edits,
dependency substitutions, application class loading or execution. Keep the
original artifact for rollback. Static linkage is not proof of runtime or
behavioral compatibility; structural closure and application tests are still
needed. The acceptance fixture uses the actual installed source candidate and
synthetic locally packaged dependencies to verify success and refusal cases.
