# Offline real-library matrix

The typed API matrix is complemented by a separate corpus of **unmodified,
published third-party binary JARs**. This corpus exercises archive scan,
blocked transformation behavior, transformed output rescans, and static Jakarta
linkage where a transformation is eligible. These are not behavioral tests and
should never be interpreted as an endorsement of old artifact versions.

## Run locally

1. Build the current shaded CLI with Maven (`mvn -pl bridge-cli -am package`).
2. Obtain the exact artifact coordinates listed in
   [library-matrix.json](library-matrix.json) from a trusted Maven repository.
   Store them under a Maven-layout directory, for example
   `~/.m2/repository`. The manifest pins a SHA-256 for each JAR; the runner will
   reject missing or mismatched inputs. No dependency downloads occur during the
   run.
3. Run using Python 3.11+ and Java 17 or 21:

```sh
python3 scripts/verify_library_matrix.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report library-report.json
```

Use a new report destination for each run. The runner uses isolated temporary
directories, never executes library classes, and checks input hashes before and
after inspection. It creates a detailed report containing migration mappings,
blockers, missing Jakarta linkage and any regression against the pinned expected
outcome. The target classpath is deliberately limited to the API versions listed
in the manifest, not complete transitive applications.

| Outcome | Meaning |
|---|---|
| blocked | Scan found an unsupported format or resource; transform must refuse it. |
| no_mapping | No selected legacy namespace reference detected; no compatibility claim. |
| linkage_fail | Transform and rescan succeeded, but static verification failed with the listed APIs. |
| linkage_pass | Transform, rescan and static verification succeeded with the listed APIs. |

A blocked or failed sample is useful regression coverage, not a compatible
library. A successful static link is not a certification of runtime semantics,
dependency support or security. Use a current supported library version and
application-level validation for production.

## Recorded baseline

Using the 0.2.0 source CLI on JDK 17 and the API versions in the manifest,
53 artifact versions were inspected:

- 36 blocked before transformation (for example, unsupported archive
  layouts, legacy manifest/resource references, or ambiguous strings).
- 5 contained no selected legacy namespace mappings.
- 7 transformed and rescanned but failed static Jakarta linkage: Struts 1.2.9, ActiveMQ Broker
  5.18.6, Spring WebMVC
  5.3.39, Spring Context 5.3.39 / 3.2.18.RELEASE, Spring ORM
  3.2.18.RELEASE and Spring TX 5.3.39. See descriptor and diagnostic support below.
- 5 transformed, rescanned and passed static Jakarta linkage: commons-fileupload
  1.1, commons-email 1.0, commons-chain 1.1, Spring WebMVC 3.2.18.RELEASE
  and Spring ORM 5.3.39. The harness requires every
  transformed row to fail verification with nonempty findings when all target APIs
  are omitted.

Commons Chain needs the Faces API. With only that API removed, verification
still reports missing UIViewRoot, ExternalContext and FacesContext. The two
standard servlet include attribute names are no longer inferred to be classes.

The historical Servlet DTD proof allows a static Struts 1.2.9 transformation,
but the [historical DTD regression](historical-servlet-dtd.md) pins its 21 real
linkage failures and missing companion evidence.

These are 53 **artifact-version observations**, not 53 distinct supported
libraries. Pinned expected outcomes and changed-class counts guard against
mistaking blocked or unchanged inputs for successes.

### Versioned OSGi imports remain blocked

Four observed manifest-only blockers have versioned OSGi imports: Wicket
core/request/util 8.16.0 imports Servlet packages with `[3.1,4)`; CXF RS
client 3.6.4 imports Common Annotations with `[1.2,2)` and JAX-RS with
`[2.1,3)`. A namespace-only substitution leaves constraints that do not
describe the intended Jakarta package exports. Picking newer constraints
automatically would change the bundle contract.

The scanner reports exact recognized versioned imports as additional
manual-review diagnostics. It does not edit the manifest, drop versions or
directives, guess equivalent package versions, or permit raw transformation of
these archives. Unknown header syntax retains the generic manifest blocker.
For versioned imports, the next safe step is a separately reviewed target-specific OSGi migration plan
that specifies package ranges using actual target-bundle exports and includes
a resolver test against the complete application bundle graph.

### Bounded unversioned OSGi package-import migration

Only an exact, unversioned package path in the main `Import-Package` header
of an unsigned OSGi manifest version 2 is eligible for rewriting, and only
when the same package is independently evidenced by a migrated structural
bytecode type reference from that archive. Reflective strings alone are
not evidence. Mixed `javax.annotation` imports, wildcard or multi-path
clauses, legacy imports with any directive or attribute (including a
version range), ambiguous duplicates before or after rename, unknown
parameters, other legacy headers such as `uses` and dynamic imports, named
sections, signatures/digests, oversized or malformed manifest lines and
unsupported encodings remain blocked. Nonlegacy import clauses with
unambiguous existing version constraints are preserved exactly as values.
No target version is invented, and no OSGi resolver or runtime behavior is
certified.

The physical UTF-8 manifest is parsed with continuation joins and checked
against Java's manifest parser. The output is re-folded only within the
one ASCII import header, with all unrelated main-header and separator bytes
unchanged; parsed attributes are compared before and after with exactly
the intended import name replacements. No original archive bytes are
changed and no embedded Maven POM is rewritten, stripped or exempted.

Actual pinned Commons FileUpload 1.5, Commons Email 1.5 and Tiles Servlet
2.2.2 CLI scans recognize 2, 4 and 2 import mappings respectively and now
each retain exactly the authentic embedded POM blocker (previously three
blockers). Their changed-class counts remain 5, 16 and 26, their source
digests are unchanged, and raw archive transformation still refuses all
three without producing output. A separate static comparison of the three
actual implementation-produced candidate manifest byte streams confirmed
all non-import bytes were identical to the originals. A synthetic OSGi
JAR compiled against Servlet 4.0.1 with typed ServletRequest and
HttpServletRequest method calls migrated via the actual CLI, retained its
export version, rescanned without mappings and passed static verification
against the pinned Servlet 6.1.0 API; omitting that target failed linkage.
The two existing experimental classpath
projection checks retain their exact byte accounting, linkage and
structural closure criteria; their primary refusal assertions now pin the
remaining POM blocker and the precise manifest mappings. This is not a
full migration of any of these three original archives.


### Classic JSP tag-library descriptors

The source bridge supports a bounded subset of namespace-qualified JSP 2.0
descriptors under `META-INF/`: classic tag, attribute, variable and function
declarations with the exact standard schema header and local tag/function
classes. It updates only the schema namespace, schema location and descriptor
version to the published [Jakarta Server Pages 3.0 schema](https://jakarta.ee/xml/ns/jakartaee/web-jsptaglibrary_3_0.xsd);
all other bytes are retained. Unknown elements, extension elements, foreign
namespaces, missing local classes, unexpected attributes, malformed XML,
DTDs, encoded or plain unsupported legacy references, and oversized descriptors
remain blocked. XML input is parsed without external resources.

A separate narrow XSD documentation transformation updates an exact quoted
`javax.servlet.ServletOutputStream` in an XML Schema documentation CDATA
section, not in schema rules, appinfo, attributes, or other arbitrary text.
Other legacy references still block transformation.

The two original Spring WebMVC 5.3.39 descriptors were checked against the
official Jakarta JSP 3.0 XSD with locally loaded schema dependencies and no
network resolution. Both Spring WebMVC versions now transform and rescan
successfully using the real library matrix. The matrix pins
Jakarta Tags 3.0.2 and JSON Binding 3.0.1 alongside the servlet APIs. The six
exact configuration keys shared by JSTL 1.2 and Jakarta Tags Config are
mapped as string constants, not inferred to be class names. Other possible
type references, including descriptors, are still checked.

Spring WebMVC 3.2.18.RELEASE passes static linkage with these targets; this
does **not** imply a working Spring application or a supported release.
Spring WebMVC 5.3.39 still lacks the Servlet 6.1 three-argument sendRedirect
callback on its CheckNotModifiedResponse class. The verifier refuses this
migration; the bridge does not synthesize behavior. Struts 1.2.9 remains
blocked before transformation.

### Supplemental Servlet 6.0 comparison

The primary 53-artifact corpus is unchanged and still uses Servlet 6.1.0.
The separately reported `servlet-6.0` target profile replaces only the
Servlet API artifact with the pinned Servlet 6.0.0 JAR, keeping all other
target coordinates identical. Download this additional artifact listed under
`targetProfiles` into the same Maven-layout cache before running the matrix.
The standard command runs the primary corpus first and then the supplemental
case. The JSON report's `profiles` array contains the actual alternate target
coordinates and its separate library result; primary summary counts do not
include these additional observations.

| Spring WebMVC 5.3.39 target | Static linkage |
|---|---|
| Servlet 6.1.0, primary | Fails: missing implementation of the abstract `sendRedirect(String, int, boolean)` callback |
| Servlet 6.0.0, supplemental | Passes; that abstract callback is absent from the API |

The runner checks both archive SHA-256 values are identical, checks the
expected primary failure including the exact unresolved callback, and checks
the supplemental positive fails when the target APIs are omitted. Substituting
an unrelated API, including both versions of the Servlet API, changing the
replacement JAR bytes, or changing the primary result is not accepted as a
successful profile check.

This isolates one API-version difference; it is **not** a certified Jakarta EE
platform dependency set or a recommendation to downgrade an application.
Neither the CLI nor core verifier chooses an alternate API, changes callback
semantics or ignores a missing method. An application must supply its own
supported target classpath and perform integration, runtime and security tests.

### Direct quoted logging type names

A narrowly supported bytecode pattern updates a single-quoted exact legacy
binary type name within an LDC message passed immediately to a one-argument,
void Commons Logging `Log.trace/debug/info/warn/error/fatal(Object)` call.
The same class must independently contain the exact standalone reflective
name or class literal, so the namespace remapper and static verifier continue
to check the real type. Other occurrences of the string, unquoted names,
unknown token formats, non-logging consumers, intervening instructions or
control flow, and unproven type names remain conservatively blocked. Java SE
names and the surrounding diagnostic text are unchanged.

In both real Spring Context 5.3.39 and 3.2.18.RELEASE JARs this addresses the
two quoted component-scan logging references, while leaving the independent
ManagedBean and Named reflective type checks intact. Both artifacts now
transform and rescan (31 changed classes each). Neither passes static linkage
against the primary target APIs. In particular, Jakarta Annotations 3.0
does not include ManagedBean, and the target matrix does not currently include
EJB, XML Web Services, or all relevant Concurrency/JMS APIs. The older
Bean Validation callback implementations also fail against the pinned
Validation 3.0 API. These findings remain visible.

An isolated comparison substituting the official Annotations 2.1.1 artifact
(SHA-256 `5f65fdaf424eee2b55e1d882ba9bb376be93fb09b37b808be6e22e8851c909fe`)
removes only the ManagedBean finding for both artifacts, not the other
linkage failures. This is not a passing profile or a recommendation to
downgrade. No primary target coordinate is changed.

### ManagedTask execution property keys

The bridge recognizes three exact string constants from
`javax.enterprise.concurrent.ManagedTask` and
`jakarta.enterprise.concurrent.ManagedTask`:

- `javax.enterprise.concurrent.IDENTITY_NAME` → `jakarta.enterprise.concurrent.IDENTITY_NAME`
- `javax.enterprise.concurrent.LONGRUNNING_HINT` → `jakarta.enterprise.concurrent.LONGRUNNING_HINT`
- `javax.enterprise.concurrent.TRANSACTION` → `jakarta.enterprise.concurrent.TRANSACTION`

These exact binary-looking strings are property keys, not missing class names.
Their spelling was checked statically with `javap -constants` against
`javax.enterprise.concurrent:javax.enterprise.concurrent-api:1.1`
(SHA-256 `53a3bf519994f2e0380f81b840f4f7fd256ac63607bc29a1c9c7395df8fb55b4`)
and `jakarta.enterprise.concurrent:jakarta.enterprise.concurrent-api:3.0.3`
(SHA-256 `cdf2fd118b756144686e48f732ec634c05bc6a374fb60d30d12e1123e9fde5f1`).
The other ManagedTask values `SUSPEND` and
`USE_TRANSACTION_OF_EXECUTION_THREAD` have unchanged, unqualified spellings.

Only these exact string values are treated as properties. Prefix/suffix/case
variants, internal names, array names, bytecode type descriptors and actual
Concurrency API class references still undergo ordinary linkage checks.
No target dependency is added to the primary matrix.

Re-running the actual Spring Context 5.3.39 artifact through the matrix entry
point removed precisely the two false missing-class findings for IDENTITY_NAME
and LONGRUNNING_HINT (23 → 21 findings). The transformed JAR still has 31
changed classes, still fails verification without target APIs, and still
fails the primary target linkage check, including genuine missing
Concurrency classes and unresolved Bean Validation callbacks. Thus the
matrix's expected outcome and its summary counts remain unchanged.

### Optional platform API comparison (separate from the primary corpus)

The standalone [platform-matrix.json](platform-matrix.json) manifest pins two
independently selected API sets:

- EE 10: the actual Jakarta EE 10.0.0 aggregate API JAR, which contains
  API classes.
- EE 11: the 30 direct, non-platform compile-scope component JARs declared
  in the published Jakarta EE 11.0.0 aggregate's embedded POM, in declaration
  order. The EE 11 aggregate itself is a class-empty metadata JAR; it is pinned
  and inspected, **not** passed to the linkage verifier as an API. Platform
  meta-dependencies are not class providers. No transitive dependency
  resolution or runtime implementation is attempted.

Populate the local Maven-layout cache with these exact coordinates and the seven
existing Spring JARs from the primary manifest using your trusted artifact
repository. Build the source candidate CLI first. With JDK 21 or 17 and
Python 3.11+, run the optional comparison completely offline:

```sh
python3 scripts/verify_platform_matrix.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report platform-comparison.json
```

The runner validates all SHA-256 pins, confirms the EE 11 component list
matches the pinned embedded POM, requires a new report destination outside
artifact repositories, and transforms each Spring input only once. It checks
that the migrated archive rescans successfully, fails verification with no
target APIs, and retains the exact same SHA-256 when checked against each
isolated target classpath. The report records the CLI digest, Java version,
both pinned classpaths, all actual missing linkage findings, and any
deviation from the recorded expectations. Exit code 0 means the observations
matched the recorded comparison, **not** that every library passed.
No API set is selected automatically during normal migration. The primary
matrix, its default targets, expected results and counts remain unchanged.
The comparison downloads nothing, never executes third-party classes, and
does not publish or mutate any input artifacts.

These are static API-set observations, not full Jakarta EE runtime,
dependency-support, framework or application compatibility certification.
A passing EE 10 comparison is not a recommendation to downgrade or deploy
an old Spring release; genuine missing classes, methods and callbacks under
either target remain reported, never patched or suppressed.

Recorded JDK 21 comparison with these exact pins:

| Original Spring artifact | EE 10 static result | EE 11 static result |
|---|---|---|
| WebMVC 5.3.39 | Pass (0 findings) | Fail (5 findings) |
| WebMVC 3.2.18.RELEASE | Pass (0 findings) | Fail (3 findings) |
| Context 5.3.39 | Fail (2 findings) | Fail (7 findings) |
| Context 3.2.18.RELEASE | Fail (7 findings) | Fail (12 findings) |
| ORM 5.3.39 | Pass (0 findings) | Fail (4 findings) |
| ORM 3.2.18.RELEASE | Fail (4 findings) | Fail (8 findings) |
| TX 5.3.39 | Pass (0 findings) | Pass (0 findings) |

Both WebMVC builds lack the obsolete JSP VariableResolver API and references
to JAXB types on the selected EE 11 classpath; 5.3.39 additionally lacks the
Servlet 6.1 sendRedirect callback implementation. Both Context builds still
lack Bean Validation method implementations on EE 10, and EE 11 also
reports the absent ManagedBean and XML Web Services classes. Neither issue
is repaired by changing the API set. No JAXB or XML Web Services artifacts
are silently appended to the EE 11 module set. Your application may supply
other explicitly selected dependencies; this comparison does not decide
whether they are appropriate.

The manifest guards the exact sorted missing-finding lists, even for the
no-target negative controls, rather than only counts. A finding changing
to a different error fails the regression comparison. All eight platform
outcomes and the four original output hashes were independently reproduced on JDK 21;
the four additional ORM platform outcomes, their negative controls and both
output hashes were then measured on JDK 21 and pinned under the same rules.
The two additional TX 5.3.39 platform results and its missing-target control
were subsequently measured with the same pinned API sets and are now included.

### Bracketed exception diagnostic names and query timeout

A bracketed exact legacy binary type name in an LDC is supported only in a
bounded, directly verified exception-message construction. The literal is the
last append(String) argument of a fresh StringBuilder, following only a
limited straight-line chain of ordinary append calls. Its result is immediately
fed to a fresh standard exception constructor and thrown. The same class
must independently contain the exact standalone reflective name or class
literal. The rule does not match whole messages, runtime string consumers,
stored or reused builders, intervening calls or branches, non-terminal appends,
custom exceptions, unproven type names, or other uses of the same string.
It does not synthesize a method or remove a linkage check.

For Spring ORM 5.3.39 and 3.2.18.RELEASE, static disassembly confirms this
pattern around the EntityManagerFactory exception diagnostic. The actual
query timeout value in both JARs is passed to Query.setHint(String,Object).
The exact standard query hint `javax.persistence.query.timeout` is mapped to
`jakarta.persistence.query.timeout` as a string key rather than being
interpreted as a missing class. Its legacy spelling is documented in
[Oracle's JPA QueryHints API reference](https://docs.oracle.com/en/middleware/fusion-middleware/toplink/14.1.2/java-reference/org/eclipse/persistence/config/QueryHints.html);
the new spelling and namespace change are specified in
[Jakarta Persistence 3.1](https://jakarta.ee/specifications/persistence/3.1/jakarta-persistence-spec-3.1.html).
Near misses, prefixes/suffixes, internal names, arrays and JVM descriptors
remain subject to ordinary linkage checks.

Both real ORM artifacts now transform and rescan successfully. ORM 5.3.39
passes static linkage with the pinned primary APIs and the EE 10 set;
ORM 3.2.18.RELEASE fails on four genuine PersistenceUnitInfo callbacks with
those API sets. Under EE 11 the newer PersistenceUnitInfo qualifier/scope
callbacks create four additional findings for each artifact. Both negative
controls still fail; no target API or callback is fabricated or suppressed.

### Minimal Connector resource-adapter descriptors

The source bridge also supports the exact namespace-qualified Connector 1.5
header and a narrow common descriptor shape consisting of vendor, EIS type,
adapter version, local concrete resource-adapter class and String configuration
properties with corresponding local public setters. The original adapter
must directly implement ResourceAdapter and expose a public no-argument
constructor. Only the root namespace, schema location and version change to
[Jakarta Connectors 2.0](https://jakarta.ee/xml/ns/jakartaee/connector_2_0.xsd).
The target root explicitly sets `metadata-complete="true"`: the official
Connector 2.0 schema requires pre-1.6 resource-adapter descriptors to be treated
as metadata-complete, so the version change must preserve this behavior.
The body is retained byte-for-byte. DTDs, foreign namespaces, additional
elements or attributes, outbound/inbound/security declarations, missing
classes/setters and unsupported legacy references remain blocked. The secure
XML parser never fetches external resources.

The bracketed exception diagnostic rule also accepts an independently
remapped CHECKCAST or INSTANCEOF instruction as proof of the exact referenced
type, only for the already proven fresh-builder/terminal-standard-exception
pattern. This allows the direct TransactionManager diagnostic in the two
real Spring TX JARs to be mapped, while the ordinary type and member checks
remain active. Custom TransactionSystemException usage in Spring TX
3.2.18.RELEASE remains blocked. Both Spring Web versions' custom exception
diagnostics remain blocked.

Spring TX 5.3.39 now transforms and rescans (65 changed classes). Its actual
transformed `ra.xml` validates against the official Connector 2.0 XSD and
local schema dependencies, with no network resolution and unchanged body.
The same migrated JAR fails the primary linkage check (51 findings for
missing EJB and Connector API classes/interfaces) and passes zero-finding
static linkage with both pinned EE 10 and EE 11 API sets. The
missing-target negative control fails. No primary target dependency is
changed, no genuine linkage check is suppressed, and no runtime behavior
or application support is certified.

### Minimal Servlet web-fragment descriptors

The source bridge supports exact namespace-qualified Servlet 3.0 and 4.0
descriptor headers at `META-INF/web-fragment.xml` with explicit
`metadata-complete="true"`, a single fragment name, and optionally an
empty distributable element. It updates the root namespace, schema location
and descriptor version to the official
[Jakarta Servlet 5.0 web-fragment schema](https://jakarta.ee/xml/ns/jakartaee/web-fragment_5_0.xsd).
The explicit metadata-complete policy, original UTF-8 or ISO-8859-1 encoding
and all bytes outside the root opening tag (including any XML prolog
comments) are preserved. No ordering,
servlet, listener, security, or other unproved descriptor contents are
converted or removed.

The exact resource path also fails closed for oversized, malformed,
unparseable, unknown-namespace or unsupported-encoding documents, including
those that hide legacy references using XML character references. Valid
modern XML with no decoded legacy references is left unchanged; this is
not full validation of arbitrary modern descriptor schemas. The same
hardened parser prohibits DTDs, external entities and schema retrieval.

Both original Spring Web 5.3.39 and 3.2.18.RELEASE fragment bytes validated
offline against the Servlet 3.0 XSD supplied in the Apache
`org.apache.tomcat:tomcat-servlet-api:7.0.109` artifact
(SHA-256 `786543ffbba965bf60d4a3aadf185f2b357371935c7e042a567c0901bfd53b63`).
The implementation's actual rewritten descriptor bytes for both inputs
validated against the official Jakarta Servlet 5.0 XSD with local schema
dependencies and no network resolution. The original body and
ISO-8859-1 declaration were byte-identical.

The same narrow named/distributable subset is supported for Servlet 4.0,
using its matching Java EE namespace and schema location. The original
fragments from Apache Tomcat `tomcat-websocket`, `tomcat-jasper-el` and
`tomcat-jasper` 9.0.98 validated against the Servlet 4.0 XSD shipped in
`org.apache.tomcat:tomcat-servlet-api:9.0.98` (SHA-256
`18085e7d8ad007c28bc50018437828fb6b88f65fabd774a1e4e6e8fbd2b7d757`).
All three implementation-produced replacement fragments validated against
the Jakarta Servlet 5.0 XSD offline, preserving original license/prolog
comments, encoding declaration and all body bytes. The transformation
support does not authorize these modular archives or bypass any remaining
manifest, class, or metadata blockers.

The actual source CLI scans now recognize both web-fragment migrations
while retaining the unrelated ambiguous JaxWsPortClientInterceptor custom
exception blocker. Spring Web 5.3.39 still has 187 changed classes and
3.2.18.RELEASE has 148; raw archive transformation still refuses both
inputs and produces no output. Thus primary and supplemental matrix
outcomes remain unchanged. The descriptor-level evidence is not a runtime
or full-archive compatibility claim.

### Standard Bean Validation message bundle keys

The source bridge recognizes the exact shared default message keys of the 22
standard constraint annotations in Bean Validation 2.0.1.Final and Jakarta
Validation 3.0.2. Their actual annotation-default values were checked
statically in `javax.validation:validation-api:2.0.1.Final`
(SHA-256 `9873b46df1833c9ee8f5bc1ff6853375115dadd8897bcb5a0dffb5848835ee6c`)
and `jakarta.validation:jakarta.validation-api:3.0.2`
(SHA-256 `291c25e6910cc6a7ebd96d4c6baebf6d7c37676c5482c2d96146e901b62c1fc9`).

Within recognized `ValidationMessages.properties` and locale variants,
only exact physical ASCII keys with an explicit separator are rewritten
from the legacy to the Jakarta namespace. The rest of each resource,
including translated text, escapes, expression interpolation, whitespace,
line endings and comments, is byte-identical. Java Properties semantics
are compared before and after under ISO-8859-1 and, when valid, UTF-8
decoding. Duplicate/colliding keys, ambiguous continuations, escaped
legacy keys, unknown legacy references and unsupported syntax stay
blocked. Unrelated property file names are not given an exemption.

Only the exact standard **braced** message template string, for example
`{javax.validation.constraints.NotNull.message}`, receives special string
mapping. An ordinary bare dotted bytecode string still receives normal
reflective-type verification; unknown and malformed templates remain
unsupported. Neither a JVM type descriptor nor actual validation API
class linkage is exempted.

In Hibernate Validator 6.2.5.Final, the implementation rewrote 504 exact
standard keys across 24 actual localized bundles (an unrelated English
bundle remained byte-identical). Static extraction and semantic comparison
verified unchanged decoded values, unchanged property counts and identical
bytes outside the approved keys. The real source CLI scan now reports
23 instead of 47 blockers, with only the 24 message-bundle resource
blockers removed. It still reports 405 changed classes and refuses raw
archive transformation due to the remaining genuine OSGi manifest, schema,
Maven metadata and ambiguous-string blockers. The original JAR hash is
unchanged. No primary or supplemental compatibility outcome is altered,
and this does not certify provider behavior or runtime compatibility.

### Exact portable Persistence property names

The bridge now recognizes 36 exact standard configuration properties and
hints shared by [Jakarta Persistence 3.1](https://jakarta.ee/specifications/persistence/3.1/jakarta-persistence-spec-3.1)
and [Jakarta Persistence 3.2](https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2).
The 3.1 introduction documents the standard property namespace rename in
Persistence 3.0. The supported names cover portable JDBC and data source
settings, cache and graph hints, lock settings, schema generation, and
validation settings. It rewrites only an exact string value, not its
surrounding text, arbitrary provider-specific prefixes, class names or
type descriptors. Actual class, method, field and callback linkage remains
checked. Unknown properties or prefixes stay subject to the normal
conservative string checks; the embedded original Maven POM is not rewritten
or exempted.

In the pinned Hibernate Core 5.6.15.Final artifact, the real source-build CLI
now records 33 additional distinct standard property migrations in addition
to the existing query-timeout hint. Seven false ambiguous-string class
blockers are removed (47 to 40) and changed-class count increases
from 701 to 709. Its status remains blocked: genuine ambiguous strings,
including the provider's historical spellings
`javax.persistence.create-database-schemas` and
`javax.persistence.schema-generation-connection`, generated logging text,
and unrelated metadata are not automatically rewritten. The source CLI
still refuses raw JAR transformation, creates no output, and leaves the
original digest unchanged. Other pinned corpus JARs do not contain the
additional exact property names as class constants.

A synthetic caller compiled against `javax.persistence:javax.persistence-api:2.2`
exercised four representative keys in field constants and calls to
EntityManager.setProperty and Query.setHint, alongside real JPA type and
member references. The actual source CLI transformed it, rescanned
without residual mappings, and passed linkage against the pinned
Persistence 3.1.0 target. Verification without that target failed with
missing Jakarta class findings, as expected. This checks static
migration and linkage, not provider or database runtime behavior.


### ActiveMQ FactoryFinder properties

The flat Java ServiceLoader descriptor grammar does not apply to ActiveMQ
FactoryFinder paths under `META-INF/services/org/apache/activemq/`. The scanner
recognizes only bounded literal factory keys under the observed broker, groups,
transport, transport/discoveryagent, transport/logwriters and wireformat
families. The contents must be a single literal
`class=org.apache.activemq.…` property, optional ASCII comments/blank lines, and
no escapes, continuations, duplicate/unknown properties or mapped legacy
references. Those bytes are preserved exactly. Other service paths still use
the existing strict Java service rules; unsupported FactoryFinder descriptors
are blockers. FactoryFinder's optional implementation availability and
runtime behavior are not certified by this check.

The real pinned ActiveMQ broker 5.18.6 now transforms 78 classes, rescans
without legacy mappings and fails static linkage with 35 missing Jakarta JMS
class/interface findings against the unchanged primary API set, which does
not include JMS. ActiveMQ client 5.18.6 remains blocked by its versioned
OSGi JMS import and manifest references; pool 5.18.6 retains additional
transaction and embedded POM blockers. None of these are runtime approvals.

A separate JDK 17 static comparison reused the exact same primary APIs and
added the independently pinned
`jakarta.jms:jakarta.jms-api:3.1.0` from
[platform-matrix.json](platform-matrix.json). All 35 missing findings disappeared,
with the same transformed archive SHA-256 and the no-target negative control
still failing. This does not change the default matrix or establish closure
over the broker's companion libraries.

### Exact TLS request attribute names

The [Jakarta Servlet 6.1 specification, section 3.11](https://jakarta.ee/specifications/servlet/6.1/jakarta-servlet-spec-6.1)
defines the TLS session identifier and the request attribute providing the
client certificate chain. The source namespace spelling of the certificate
attribute is also identified in the [Servlet 4.0 API](https://jakarta.ee/specifications/servlet/4.0/apidocs/javax/servlet/servletrequest);
the [Tomcat migration diff](https://lists.apache.org/thread/5k3rqt1wzdmro75bc3sophs9mm8gyw57)
confirms the legacy and migrated spellings of both attributes. Exact string
keys `javax.servlet.request.X509Certificate` and
`javax.servlet.request.ssl_session_id` map to the corresponding Jakarta
strings and are not treated as binary type names. Prefixes, suffixes, slash
forms and real JVM type descriptors receive no new exemption.

Static review of the pinned Spring Web 5.3.39 archive identified both
keys as direct inputs to HttpServletRequest.getAttribute in the reactive
ServletServerHttpRequest class. The artifact remains blocked before transformation by an
independent custom-exception diagnostic; no primary outcome is promoted.
The removed Servlet `HttpServletResponseWrapper.setStatus(int,String)`
method also remains a compatibility issue, not an attribute name.
