# Opt-in checks for members in selected companion JARs

The default `verify` and `migrate` continue to check Jakarta linkage only.
Even structural class closure cannot prove that all methods and fields exist.
For additional evidence after migration, supply a single migrated consumer
and the companion/API JARs expected in its flat classpath:

```sh
java -jar bridge-cli-0.2.0-all.jar verify-members migrated-app.jar companion.jar jakarta-api.jar --json
```

This performs the ordinary Jakarta verification and additionally checks direct
method calls, field accesses and method/field handles in the consumer whenever
their non-platform, non-Jakarta owner is present in a supplied companion.
A matching public declaration on the owner, with the exact name and descriptor
and compatible static/instance and class/interface kind, is the supported
evidence. No class is loaded or executed.

If an owner does not directly declare the member, the check refuses it as
unresolved (constructors cannot be inherited and are reported missing).
Inherited declarations can legitimately resolve at runtime but are not proven by
this intentionally narrow check. Non-public access, final-field writes,
ambiguous class definitions, and unsupported archive layouts are not accepted.
Multi-release companions require separate review and are rejected by this
additional mode. Diagnostics name the referenced owner, member name,
descriptor and consuming class.

The JSON and text reports count distinct selected member references and
non-platform, non-Jakarta references outside the supplied owner set. Duplicate
calls of the same kind from the same class are counted once. A zero-match
inspection is unknown, not a pass.

Exit 0 with `selectedMemberCheckPassed: true` means the ordinary Jakarta and
selected direct declaration checks passed. Exit 1 means a mismatch or
unproven declaration was found. Exit 2 means inspection could not complete.
Neither mode mutates any archive. This is **not complete JVM linkage**:
owners absent from the supplied companions are outside the additional check,
as are platform owners, dynamic dispatch, inherited members, module access,
and reflective or semantic behavior. Use structural closure separately for
absent companion classes and run application integration tests, including
the exact reviewed classpath and dependency versions, before deployment.

## Gate a migration before creating the output

Instead of publishing an ordinary migration and checking it afterwards, use:

```sh
java -jar bridge-cli-0.2.0-all.jar migrate-members legacy.jar new.jar companion.jar jakarta-api.jar --json
```

This opt-in command transforms a private copy and runs both checks above on
the candidate. It never changes the input or companion JARs. Exit 0 publishes
a new file. Exit 1 refuses publication for failed or unknown checks (including
zero matching references). Exit 2 indicates bad arguments, blocked transformation
or an operational error. An existing destination is never replaced. Ordinary
`migrate` and `verify-members` are unchanged.

The completed check reports the input SHA-256, ordered `classpathSha256` values
and reference counts. Only a successful publication includes `outputSha256`.
Retain the report and verify the exact dependency bytes again before deployment.
The same scope restrictions as `verify-members` apply: absent owners are not
checked and passing does not demonstrate application compatibility.

Use stable regular files (not symbolic links) and a trusted output directory
supporting hard links. Supply 1–256 distinct classpath JARs, at most 128 MiB
each and 256 MiB combined; do not include the input itself. Copies are staged
under the output parent, rechecked against the originals before publication
and cleaned up afterwards. Allow space for these copies and the transformed
JAR. This is not a lock on external writers or a guarantee against later changes.

## Explicit deployment Java inspection

To inspect a flat migrated consumer against versioned companion JARs, use the
read-only command on the **matching** Java 17 or 21 runtime:

```sh
/path/to/jdk-21/bin/java -jar bridge-cli-0.2.0-all.jar verify-target-members migrated-app.jar 21 companion.jar jakarta-api.jar --json
```

JSON includes `targetJava`; a mismatched running JVM, invalid MR layout,
noncanonical layers, JDK settings that override the requested view, or
layer-only classes (except module-info) refuse inspection. Physical companion
archives are checked under ordinary bounded ZIP validation limits; original
digests must still match at the end. Selected class versions and declarations
are checked using the JDK's effective view. This does not authorize application
deployment, resolve modules, or prove signature authenticity or full linkage.
Normal `verify-members` and `migrate-members` still refuse multi-release
companions. The input consumer itself must satisfy ordinary scan/layout checks;
nothing is rewritten or published by this command.

### Gate migration on the effective companion classpath

For the same explicit runtime view with a **flat, transform-eligible**
consumer, use the separate opt-in gate:

```sh
/path/to/jdk-21/bin/java -jar bridge-cli-0.2.0-all.jar migrate-target-members legacy.jar new.jar 21 companion.jar jakarta-api.jar --json
```

The input and all companions are copied to bounded staging, their digests
pinned, and a transformed candidate checked with the explicit runtime
member verifier. Original and staged bytes are checked again before an atomic
create-if-absent publication. A rejected or unknown check (exit 1) or an
operational/transform failure (exit 2) never authorizes publication; the
existing destination is never overwritten. Completed check receipts use the
`migrate-members` schema with the new command and numeric `targetJava`.
Only a passing publication (exit 0) includes `outputSha256`.

The same filesystem requirements, archive limits, non-symlink input rule,
selected companion scope and runtime restrictions apply. Do not supply
a multi-release consumer or assume a passing static result proves runtime
compatibility. Neither companions nor input are rewritten. The non-explicit
`migrate-members` command retains its flat-only companion restriction.
