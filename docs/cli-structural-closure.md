# Offline structural class-reference closure

Source-build CLI command:

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar closure \
  migrated.jar companion-a.jar companion-b.jar target-api.jar --json
```

Supply the exact local classpath JARs yourself. The first input and **all**
supplied companions are inspected transitively in the following limited
sense: every structural class reference found in every supplied class must
have a unique definition in the supplied archives or in the current JDK
image. A missing type in a companion is still reported. This deliberately
checks references in optional or unreachable code as well as reachable code;
it is not application entry-point reachability analysis.

The checker reads class bytecode, using ASM's structural traversal for such
references as superclasses, interfaces, descriptors, generic signatures,
annotations, type instructions, class literals, method handles, bootstrap
arguments and stack-map type references. It checks class **presence**, not
member resolution, callback implementation, access flags, module exports,
opens, service discovery, runtime linking, or JVM verifier correctness.
Arbitrary strings, dynamic/reflection-computed names, native dependencies,
resource references and build metadata are not interpreted. For those and
application behavior, additional testing remains necessary. Only resolved
current-JDK boot-layer modules at the `jrt:` location are considered:
an exact class file must exist in the JDK image and have a matching name
and supported bytecode header. No package-prefix shortcut or application
classloader lookup is used. An installed but unresolved module is not
assumed available, and an image-class match does not prove JPMS
accessibility. A user archive also cannot satisfy an otherwise unavailable
reserved `java.*` definition.

## Output and exit status

With `--json`, schema version 1 reports:

- `inputs`: ordered 1-based archive identifiers, SHA-256 digests and class
  counts, with no local paths.
- `javaFeature`: the running JDK feature used to check bytecode versions.
- `referenceTypes`: distinct inspected structural class names (self-references
  of the declaring class are excluded).
- `resolvedByArchives`, `resolvedByJdk`: counts of uniquely available
  referenced types. Missing and ambiguous types are not counted as resolved.
- `missing`: complete missing structural class names and referencing owners
  with their archive identifiers.
- `duplicates`: class definitions found in multiple supplied archives or
  also present in the JDK image, including duplicates not referenced by
  another class.
- `closurePassed`: true only if no inspected types are missing and no
  duplicate class definitions exist.
- `linkagePassed`: always null; this command is not the Jakarta linkage check.

| Exit | Meaning |
|---|---|
| 0 | All inspected structural class references have unique definitions. |
| 1 | Missing or ambiguous structural class definitions. |
| 2 | Bad usage, malformed/unsupported input, archive integrity failure, or exceeded limit. |

Omit `--json` for a terminal report with the same findings. Exit status 0
does not indicate that a migrated application runs, that all reflected types
exist, that methods link, or that the supplied dependencies form a supported
platform. Run `verify` with the intended Jakarta API classpath separately.

## Scope and safety

The initial closure checker accepts only explicit, class-bearing flat JARs
with supported class-file versions. Modular JAR root `module-info.class`
is treated as classpath metadata rather than a type provider; module graphs
and accessibility are outside this command's scope. Signed, multi-release,
known nested archive layouts, indexed, BOOT-INF/WEB-INF and unsupported class placements are refused
rather than guessed or flattened. Manifest Class-Path entries are **not
followed**. The caller must provide every intended companion explicitly.

The command is read-only and resolves no remote dependencies, creates no
output archive, executes no third-party bytecode and validates archive paths,
CRC, compressed/expanded sizes and class-entry names. It detects ordinary
input changes with digest checks before/after inspection. Limits include
256 archives, 256 MiB compressed aggregate, 512 MiB expanded aggregate,
existing per-archive limits (128 MiB, 20,000 entries, 16 MiB per entry),
50,000 class definitions, 50,000 distinct reference types, 250,000 reference
edges and a bounded finding report. A limit violation fails the command;
it does not return a partial passing report.

The existing scan, transform, migrate and verify behaviors are unchanged.
This command is available only in the source-built CLI, not the published
0.1.0 preview.

## Optional ActiveMQ factory descriptor presence check

Use **`closure-factories`** when you want to require the implementations
advertised by the narrowly recognized ActiveMQ FactoryFinder property
files as well as structural bytecode references:

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar closure-factories \
  activemq-client.jar activemq-broker.jar companion.jar target-api.jar --json
```

This is a separate, opt-in mode. Ordinary `closure` and its JSON fields,
counts, and exit codes remain bytecode-only and unchanged. The factory
mode reuses the strict literal `class=org.apache.activemq...` descriptor
recognition already used by the migration scanner; no arbitrary resources,
Java ServiceLoader files, unknown FactoryFinder paths, inferred properties,
escaping, or dynamic names are interpreted. A malformed recognized file
refuses the operation. A valid recognized descriptor contributes a separate
metadata reference even when the implementation class is never mentioned
in bytecode.

The report retains the ordinary structural evidence and adds:

- `structuralPassed`: the ordinary closure outcome.
- `factoryReferences`: one record per recognized descriptor, with its
  one-based input `archive`, exact archive-relative `descriptor`, internal
  `implementation` class name, `providerArchives` containing the actual
  class definition, and `status` of `present`, `missing` or `ambiguous`.
- `factoryPassed`: true only if every inspected factory name has a unique
  definition among explicitly supplied archives (true when none are
  recognized).
- `closurePassed`: combined structural and factory presence outcome.

This mode deliberately requires every advertised recognized factory
implementation, including optional plugins that may never be selected by
your application. A failure does not claim a plugin is mandatory at runtime.
Supplying a matching class proves class-file presence only, not that the
class is concrete, implements the required factory interface, has the
appropriate constructor, is chosen by a resource lookup or will run.
Classpath resource order and unrecognized factory mechanisms are outside
the scope. Factory entries and their report text have the same bounded
report/edge limits. No input classes are executed and no dependency is
resolved automatically.

### Pinned ActiveMQ example

The original ActiveMQ Client and Broker 5.18.6 archives advertise 30
recognized factory descriptors. With both originals and the primary
Jakarta API fixture set supplied, 29 descriptor entries resolve to actual
class definitions. The broker's optional `broker/xbean` entry declares
`org.apache.activemq.xbean.XBeanBrokerFactory`, which is not present in
the selected archives. It is not in the ordinary structural missing list,
so this separate metadata check exposes additional evidence without
changing bytecode-only findings. The Zeroconf factory class itself is
present; this does not certify its transitive implementation dependencies.

Run the offline regression with the existing exact
[library matrix pins](compatibility/library-matrix.json):

```sh
python3 -B scripts/verify_factory_closure.py \
  --cache ~/.m2/repository \
  --cli bridge-cli/target/bridge-cli-0.2.0-all.jar \
  --report factory-closure-report.json
```

The regression requires both modes to report identical structural inputs,
counts, missing types and duplicates, plus the exact original archive
and xbean descriptor attribution in factory mode. This remains a
diagnostic on original artifacts, not an ActiveMQ migration or runtime
compatibility certificate.

## Measured example

Running the source-built command on the original Spring Web 5.3.39 JAR
alone (no companions) using JDK 21 produced 1,833 distinct reference types:
832 supplied by the archive, 293 resolved from the current JDK image and
708 missing, with no duplicate definitions. The exit was 1. In particular,
the missing `org/springframework/remoting/RemoteLookupFailureException`
was attributed to both HessianClientInterceptor and JaxWsPortClientInterceptor.
This identifies an actual missing companion class independently of the
Jakarta-only member verifier. It is not approval to transform this artifact,
nor a claim that supplying only that companion will make the application run.
