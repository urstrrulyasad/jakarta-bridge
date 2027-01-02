# Compare independent local target classpaths

The source-build CLI can compare the **same already transformed JAR**
against two explicitly supplied local API classpaths. This is a static,
read-only comparison; it does not select a preferred platform, transform the
input, execute classes, fetch dependencies, or downgrade a target.

Build the source checkout, then run:

```bash
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar compare-targets \
  migrated.jar \
  --left servlet-api-6.1.0.jar annotation-api-3.0.0.jar \
  --right servlet-api-6.0.0.jar annotation-api-3.0.0.jar \
  --json
```

The example shows the syntax, not a complete target application classpath.
Supply **all** local API JARs your application needs on each side. Both
`--left` and `--right` must contain at least one JAR, in the shown order.
Each target can have up to 256 JARs and 256 MiB total, subject to the ordinary
individual archive limits. Repeated archives and the migrated input itself
are not allowed within either target. The same JAR can appear in both
targets if it is a shared dependency. A single target is never combined
with the other target.

Omit `--json` for a readable terminal report. JSON schema version 1 includes:

- `inputSha256`: hash of the transformed input.
- `left` and `right`: independent `linkagePassed`, complete `missing`
  findings, and ordered `classpathSha256` arrays corresponding to the
  supplied JAR positions. Local paths are not included.
- `onlyLeft` / `onlyRight`: findings unique to that side, not recommendations.
- `common`: findings present in both sides.
- `linkagePassed`: true **only when both** sides pass.

The CLI uses the same conservative static linkage verifier as `verify`.
It checks the input and API archive hashes around the comparison and refuses
to report a result if bytes changed. Do not modify these files during the
check. Archive format errors and other processing errors are not converted
into a successful result.

| Exit | Meaning |
|---|---|
| 0 | Both targets passed static linkage. |
| 1 | One or both targets failed linkage, including archive blockers or unmigrated references. |
| 2 | Invalid command, invalid input/classpath, or processing error. |

Even when one side passes, the comparison exits 1 if the other side fails.
It never hides the failed side or produces a replacement artifact. Use the
reported findings to choose a supported target application classpath and
run application integration, runtime and security testing separately.
The published 0.1.0 preview does not include this source-build command.

## Verified comparison example

Using the real transformed Spring WebMVC 5.3.39 artifact from the repository's
pinned compatibility corpus, the Servlet 6.1 primary API classpath and the
same classpath with only Servlet replaced by 6.0 yielded:

- Input SHA-256:
  `6c830f3e87e0df7fe51ac7dff4097c3e06f9d397b97ea4c9e2632ccd3d1f1406`
- Left (Servlet 6.1): fails static linkage.
- Right (Servlet 6.0): passes static linkage.
- Only left: unresolved
  `DefaultServerRequest$CheckNotModifiedResponse -> jakarta/servlet/http/HttpServletResponse.sendRedirect(Ljava/lang/String;IZ)V`
  callback.
- Only right and common: empty.
- Process exit: **1**.

This comparison isolates a genuine API-version constraint. It is not a
recommendation to downgrade or a certificate that the migrated Spring
application runs successfully.
