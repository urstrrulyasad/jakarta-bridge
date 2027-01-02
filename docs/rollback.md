# Recover the original archive

Migration does not alter the original JAR. Keep the original in trusted storage
and record both SHA-256 values when a verified migration succeeds.

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar migrate legacy.jar migrated.jar jakarta-api.jar --json
```

Store the successful report (which contains `inputSha256`, `outputSha256`
and `linkagePassed: true`) in your existing artifact or change-control
records. Review and test the generated artifact before deploying it.

To recover an exact copy for a new destination:

```sh
java -jar bridge-cli/target/bridge-cli-0.2.0-all.jar rollback legacy.jar migrated.jar restored.jar INPUT_SHA256 OUTPUT_SHA256 --json
```

Replace the two digest placeholders with the exact recorded 64-character hex
values from that migration report. Supply the original and migrated files from
trusted storage. The command verifies both digests, copies the original into
a bounded temporary file, verifies the copied bytes, and publishes only to a
new destination. Both inputs and existing files remain untouched. A mismatch,
missing archive or unavailable destination is an error. A successful JSON
result contains `restoredSha256`, equal to the recorded input digest.

Java API:

```java
var bridge = new JakartaBridge();
var migration = bridge.migrate(original, migrated, targetClasspath);
var result = bridge.rollback(original, migrated, restored, migration);
```

For an earlier migration without its in-memory result, the overload accepting
the two recorded digest strings provides the same byte identity checks. A
record is not a signature or independent proof of provenance. Do not generate
fresh digest values from untrusted files to bypass a mismatch. This command
cannot reconstruct a missing original (namespace transformation is not
reversible in general), resolve dependencies, overwrite deployed artifacts,
modify Maven/Gradle configuration or certify runtime behavior. Deployment
rollback requires your usual approved release/change-management procedure.
