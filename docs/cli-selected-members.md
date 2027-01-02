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
