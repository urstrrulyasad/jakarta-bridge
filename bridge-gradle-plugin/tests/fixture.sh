#!/usr/bin/env bash
# Runs actual Gradle plugin tasks against a generated local dependency.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${BRIDGE_REPOSITORY:?Set BRIDGE_REPOSITORY to the Maven repository populated by mvn install}"
export BRIDGE_REPOSITORY="$(cd "$BRIDGE_REPOSITORY" && pwd)"
export BRIDGE_PLUGIN_DIR="$ROOT"
GRADLE="${GRADLE:-gradle}"
WORK="$(mktemp -d)"
cleanup() {
    status=$?
    if [ "$status" -ne 0 ]; then
        for log in "$WORK"/*.log; do
            if [ -f "$log" ]; then printf '\n--- %s ---\n' "$(basename "$log")"; tail -60 "$log"; fi
        done
    fi
    rm -rf "$WORK"
    exit "$status"
}
trap cleanup EXIT
cd "$WORK"
mkdir -p src/javax/servlet src/jakarta/servlet src/example legacy-api modern-api legacy
cat >src/javax/servlet/ServletRequest.java <<'JAVA'
package javax.servlet;
public interface ServletRequest { String getParameter(String name); }
JAVA
cat >src/jakarta/servlet/ServletRequest.java <<'JAVA'
package jakarta.servlet;
public interface ServletRequest { String getParameter(String name); }
JAVA
cat >src/example/UsesServlet.java <<'JAVA'
package example;
import javax.servlet.ServletRequest;
public final class UsesServlet {
    static { if (System.currentTimeMillis() > 0) throw new AssertionError("must not load customer class"); }
    public static String read(ServletRequest request) { return request.getParameter("name"); }
}
JAVA
javac --release 17 -d legacy-api src/javax/servlet/ServletRequest.java
javac --release 17 -d modern-api src/jakarta/servlet/ServletRequest.java
javac --release 17 -cp legacy-api -d legacy src/example/UsesServlet.java
jar --create --file modern.jar -C modern-api .
jar --create --file legacy.jar -C legacy .
cat >settings.gradle <<'GRADLE'
pluginManagement {
    includeBuild(System.getenv('BRIDGE_PLUGIN_DIR'))
    repositories {
        maven { url = uri(System.getenv('BRIDGE_REPOSITORY')) }
        mavenLocal()
    }
}
rootProject.name = 'bridge-acceptance'
GRADLE
cat >build.gradle <<'GRADLE'
plugins {
    id 'java'
    id 'io.github.urstrrulyasad.jakartabridge'
}
dependencies { implementation files('legacy.jar') }
jakartaBridge {
    inputJar.set(layout.projectDirectory.file('legacy.jar'))
    outputJar.set(layout.buildDirectory.file('jakarta/migrated.jar'))
    if (!providers.gradleProperty('missingTarget').isPresent()) {
        targetClasspath.from(files('modern.jar'))
    }
}
GRADLE
run() { "$GRADLE" --offline --no-daemon --console=plain -PbridgeRepository="$BRIDGE_REPOSITORY" "$@"; }
before="$(sha256sum legacy.jar)"
run jakartaBridgeScan >scan.log
grep -q 'javax/servlet/ServletRequest -> jakarta/servlet/ServletRequest' scan.log
if run jakartaBridgeMigrate -PmissingTarget >missing.log 2>&1; then
    cat missing.log; echo 'Migration without target API unexpectedly succeeded'; exit 1
fi
grep -q 'Static Jakarta linkage check failed' missing.log
test ! -e build/jakarta/migrated.jar
run jakartaBridgeMigrate
run jakartaBridgeVerify
output="$(sha256sum build/jakarta/migrated.jar)"
if run jakartaBridgeMigrate >repeat.log 2>&1; then
    cat repeat.log; echo 'Existing output was overwritten'; exit 1
fi
grep -q 'Output already exists' repeat.log
test "$before" = "$(sha256sum legacy.jar)"
test "$output" = "$(sha256sum build/jakarta/migrated.jar)"
if run jakartaBridgeVerify -PmissingTarget >verify.log 2>&1; then
    cat verify.log; echo 'Verification without target API unexpectedly succeeded'; exit 1
fi
grep -q 'static linkage checks failed' verify.log
echo 'Gradle dependency scan, migration, missing API refusal, verification, and original/destination preservation passed.'
