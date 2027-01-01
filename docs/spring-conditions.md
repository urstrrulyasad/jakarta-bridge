# Spring Boot auto-configuration conditions

[Spring Boot uses generated metadata to filter auto-configurations early](https://docs.spring.io/spring-boot/reference/features/developing-auto-configuration.html).
Changing a starter's annotation without changing this index can leave a
Jakarta-compatible bean undiscovered. In the synthetic integration fixture,
Boot skips the starter with its original index even when the bytecode has
already been migrated. It finds the bean after both are migrated.

## What this source build supports

Only the exact resource META-INF/spring-autoconfigure-metadata.properties
is eligible for this rule. In plain, processor-style records such as:

    example.Starter=
    example.Starter.ConditionalOnClass=javax.servlet.ServletRequest,javax.sql.DataSource

the matching class must be in the same archive. The resulting condition is:

    example.Starter.ConditionalOnClass=jakarta.servlet.ServletRequest,javax.sql.DataSource

The existing namespace allowlist applies to each complete binary name.
The scanner reports resource mappings separately from bytecode changes:
a resource mapping can be present even when changedClasses is zero.
Order, CRLF/LF line endings, unmapped names and unrelated entries are
preserved. The scanner and transformer do not load the starter or run Spring.

## Manual review cases

- The resource limit is 1 MiB. Escaped or continued properties are not
  accepted, even when an escape might hide a namespace. For a legacy
  rewrite, use plain key=value records (8,192 distinct keys maximum;
  lines at most 16,384 bytes). Empty lines and ordinary comment lines
  are preserved. Condition lists have at most 256 plain, comma-separated
  ASCII binary names without surrounding whitespace.
- Duplicate keys, duplicate resulting names, malformed names, missing
  owner classes and legacy text remaining in other metadata fields
  are blocked. The bridge does not infer what a custom property means.
- This does not convert old spring.factories registration to Boot's
  AutoConfiguration.imports, generate registration entries or migrate
  arbitrary properties/XML. Those files retain the existing resource checks.
- Static linkage still requires Jakarta types referenced by the transformed
  classes to resolve on the supplied target classpath, including exact class
  names in annotations. The index itself is not proof a class is present.
  Check optional-dependency behavior separately with the actual application.
  Prefer rebuilding the starter with its matching annotation processor when
  its source is available.

SpringConditionsTest deliberately hides javax.servlet from an isolated test
loader. It runs a known fixture through actual Boot auto-configuration discovery
with three variants: original, migrated class with stale metadata, and fully
migrated fixture. This is a regression test for that condition, not a blanket
claim of starter or framework compatibility.
