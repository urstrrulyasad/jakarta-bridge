# Java API compatibility matrix

The integration suite compiles six independent fixture classes against named,
test-scope legacy API artifacts and migrates their bytecode. The matching Jakarta
API JAR is located from the Maven test classpath, not inferred from the namespace
or replaced by ASM-generated stubs.

| API family | Legacy API version | Jakarta API version | Fixture behavior |
|---|---|---|---|
| Servlet | 4.0.1 | 6.1.0 (Spring Boot BOM) | Request parameter method |
| Common annotations | 1.3.2 | 3.0.0 (Spring Boot BOM) | Lifecycle annotation |
| Persistence | 2.2 | 3.1.0 | EntityManager.flush |
| Validation | 2.0.1.Final | 3.0.2 | Validator.validate |
| Transactions | 1.3 | 2.0.1 | UserTransaction.getStatus and checked exception |
| Dependency injection | 1 | 2.0.1 | Generic Provider.get |

Every fixture must produce one changed class, preserve the input digest, have no
remaining mapped references after migration, fail static linkage verification
against its legacy-only API and pass against its Jakarta API. Each fixture also
checks preservation of JDBC, XA and annotation processing descriptors. No
transformed fixture is loaded or executed by the static
`ApiCompatibilityMatrixTest`.

The separate `ApiRuntimeMatrixTest` migrates the same six repository-owned
classes together and executes those exact fixtures in a test-only loader.
It resolves Java platform types and delegates Jakarta API names to the
test classpath without falling back to the original fixtures or legacy API
JARs. Local test doubles exercise request arguments, a single flush, validation
groups and bean forwarding, transaction status and checked-exception identity,
and injected object identity. The lifecycle test discovers the Jakarta
annotation and invokes its method directly, not through a container.
No external application archive is accepted or executed by this test.

Run both matrices from the project root:

```shell
mvn -ntp -pl bridge-integration-tests -am \
    -Dtest=ApiCompatibilityMatrixTest,ApiRuntimeMatrixTest -Dsurefire.failIfNoSpecifiedTests=false test
```

After populating the Maven cache, repeat with `-o` for offline verification.
The ordinary reactor `mvn clean verify` includes these tests.

These matrices cover only these six specific typed scenarios. They do not certify
every class or method of those specifications, provider behavior, implementation
libraries, changed semantics, or compatibility of arbitrary customer JARs.
The separate Spring Boot integration tests exercise selected actual startup and
callback behavior.
