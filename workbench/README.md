# JakartaBridge Workbench

Optional local inspection UI. The Java engine, plugins and CLI can still be used without Node.
This is a new implementation, not a recovery of a discarded workspace. No AI service,
API key or network resolver is used to inspect files.

## Start

With a full JDK 17 or 21, Maven 3.9.12 and Node 24.15+ (24.x), from the repository root:

    mvn -B -pl bridge-cli -am clean verify
    cd workbench
    npm ci
    npm run build
    npm test
    npm start

Open **http://127.0.0.1:3000** on this computer. Use a private terminal: it prints two
new random tokens, each valid until restart. Use the operator token to inspect a
file. The reader can view and export every report but cannot submit files. Do not
share credentials or forward the port. Sessions expire after one hour. Sign out and
close the terminal server with Ctrl+C when finished. Restart to invalidate both tokens.

1. Select a JAR up to 16 MiB or a UTF-8 pom.xml, build.gradle or build.gradle.kts up to 256 KiB.
2. Run inspection. JARs go to the built CLI's static scan in a private temporary directory.
   The server checks the digest against the submitted bytes. A missing Java CLI disables
   JAR scans, not manifest review. Never use the old published preview CLI in its place.
3. Review blockers and mappings. **A scan is not a linkage or runtime test.**
   Manifest results cover literal declarations only, not resolved dependencies. Build
   scripts are never run. Use the Java tools for verification and migration.
4. Export JSON, CSV, standalone HTML or SARIF 2.1.0. Reports can contain file and class
   names; handle them as private. Only use files you trust. Process limits are not
   an operating-system sandbox. This service is not for anonymous or multi-tenant use.

History is in-memory by default. On POSIX, use **npm start -- --persist** for a private
SQLite history under ~/.jakartabridge-workbench. Do not run multiple servers over the
same database. Metadata and reports, not original uploads or credentials, persist.
An interrupted job becomes failed on restart. A hash chain checks consistency; it is
not protection against a local administrator or truncation. The UI lists the latest
50 jobs. The service caps the history at 500 jobs. For a fresh history, stop it and
move the entire private directory to a secure backup location. Windows supports
session-only history. There is no unattended daemon or external bind mode.

## Verification

Run **npx playwright install chromium** once and **npm run test:browser** after the
steps above, or point CHROMIUM_PATH at a trusted installed Chromium executable.
The integrated test covers both roles, a real CLI JAR scan, Maven declarations,
mobile layout and downloads. A skipped scanner test means the Java build was missing.
See [the API](openapi.yaml). This development UI is not part of the published 0.1.0 artifacts.

### Review a local CLI plan

Run the built CLI with `plan first.jar second.jar --json > plan.json`.
Exit status 1 means review is needed; a valid plan can still be imported.
Sign in as operator and open **Review a CLI migration plan**. Select a UTF-8
schema v1 file up to 2 MiB. Row numbers follow CLI input order. Shared classes
count duplicate entries involving that input. The preview shows decisions and
counts only, without uploading the file or adding it to history. Clear the plan
or sign out to discard it. This is untrusted planning data, not verification:
no JAR is opened, migrated or executed by the preview.
