#!/usr/bin/env bash
# Offline acceptance for explicit Gradle structural closure.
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
mkdir -p src/javax/servlet src/jakarta/servlet src/legacy src/modern src/vendor legacy-api modern-api legacy modern support
cat >src/javax/servlet/ServletRequest.java <<'JAVA'
package javax.servlet;
public interface ServletRequest {}
JAVA
cat >src/jakarta/servlet/ServletRequest.java <<'JAVA'
package jakarta.servlet;
public interface ServletRequest {}
JAVA
cat >src/legacy/Client.java <<'JAVA'
package example;
public final class Client {
    static { if (System.nanoTime() != 0) throw new AssertionError("must not execute library class"); }
    public javax.servlet.ServletRequest request;
}
JAVA
sed 's/javax.servlet/jakarta.servlet/' src/legacy/Client.java >src/modern/Client.java
cat >src/vendor/Support.java <<'JAVA'
package vendor;
public final class Support {
    public jakarta.servlet.ServletRequest request;
}
JAVA
javac --release 17 -d legacy-api src/javax/servlet/ServletRequest.java
javac --release 17 -d modern-api src/jakarta/servlet/ServletRequest.java
javac --release 17 -cp legacy-api -d legacy src/legacy/Client.java
javac --release 17 -cp modern-api -d modern src/modern/Client.java
javac --release 17 -cp modern-api -d support src/vendor/Support.java
jar --create --file original.jar -C legacy .
jar --create --file migrated.jar -C modern .
jar --create --file modern-api.jar -C modern-api .
jar --create --file support.jar -C support .
cp original.jar alias.jar
cp migrated.jar byte-copy.jar
printf 'not a JAR' > nonjar.txt
cat >settings.gradle <<'GRADLE'
pluginManagement {
    includeBuild(System.getenv('BRIDGE_PLUGIN_DIR'))
    repositories {
        maven { url = uri(System.getenv('BRIDGE_REPOSITORY')) }
        mavenLocal()
    }
}
rootProject.name = 'bridge-closure-acceptance'
GRADLE
cat >build.gradle <<'GRADLE'
plugins {
    id 'java'
    id 'io.github.urstrrulyasad.jakartabridge'
}
dependencies {
    if (providers.gradleProperty('providedApi').isPresent()) compileOnly files('modern-api.jar')
    if (providers.gradleProperty('testApi').isPresent()) testImplementation files('modern-api.jar')
    if (providers.gradleProperty('runtimeSupport').isPresent()) runtimeOnly files('support.jar')
    if (providers.gradleProperty('withOriginal').isPresent()) implementation files('original.jar')
    if (providers.gradleProperty('withAlias').isPresent()) runtimeOnly files('alias.jar')
    if (providers.gradleProperty('inputOnClasspath').isPresent()) implementation files('migrated.jar')
    if (providers.gradleProperty('byteCopy').isPresent()) implementation files('byte-copy.jar')
    if (providers.gradleProperty('nonJar').isPresent()) implementation files('nonjar.txt')
}
jakartaBridge {
    closureInputJar.set(layout.projectDirectory.file('migrated.jar'))
    if (providers.gradleProperty('explicitCompanions').isPresent()) {
        closureClasspath.setFrom(files('modern-api.jar','support.jar'))
    }
    if (providers.gradleProperty('replace').isPresent()) {
        closureReplacesJar.set(layout.projectDirectory.file('original.jar'))
    }
    if (providers.gradleProperty('originalDigest').isPresent()) {
        closureReplacedSha256.set(providers.gradleProperty('originalDigest'))
    }
}
GRADLE
run() { "$GRADLE" --offline --no-daemon --console=plain --max-workers=2 -PbridgeRepository="$BRIDGE_REPOSITORY" "$@"; }
fail() {
    local log="$1" diagnostic="$2"; shift 2
    if run "$@" >"$log" 2>&1; then echo "Unexpected success: $*"; exit 1; fi
    grep -Fq "$diagnostic" "$log"
}
GOAL=jakartaBridgeClosure
DIGEST="$(sha256sum original.jar | cut -d' ' -f1)"
before="$(sha256sum migrated.jar original.jar modern-api.jar support.jar alias.jar byte-copy.jar build.gradle settings.gradle)"
fail missing.log 'Missing structural class: jakarta/servlet/ServletRequest' "$GOAL"
grep -Fq 'Structural closure failed' missing.log
fail test-api.log 'Missing structural class: jakarta/servlet/ServletRequest' -PtestApi "$GOAL"
run -PprovidedApi -PruntimeSupport "$GOAL" >provided.log
grep -Fq 'Structural closure passed (not migration approval)' provided.log
grep -Fq 'Archive #2 modern-api.jar' provided.log
grep -Fq 'Archive #3 support.jar' provided.log
fail original.log 'Duplicate structural class: example/Client' -PprovidedApi -PwithOriginal "$GOAL"
fail bad-hash.log 'Replacement must identify the exact original SHA-256' -PprovidedApi -PwithOriginal -Preplace -PoriginalDigest="$(printf '0%.0s' {1..64})" "$GOAL"
fail missing-hash.log 'Specify both closureReplacesJar' -PprovidedApi -PwithOriginal -Preplace "$GOAL"
fail no-original.log 'closureReplacesJar is not exactly one resolved companion JAR' -PprovidedApi -Preplace -PoriginalDigest="$DIGEST" "$GOAL"
run -PprovidedApi -PruntimeSupport -PwithOriginal -Preplace -PoriginalDigest="$DIGEST" "$GOAL" >replacement.log
grep -Fq 'Hypothetical replacement (graph unchanged): original.jar' replacement.log
grep -Fq 'Archive #3 support.jar' replacement.log
grep -Fq 'Structural closure passed (not migration approval)' replacement.log
fail alias.log 'Replaced dependency bytes remain in the inspected classpath' -PprovidedApi -PwithOriginal -PwithAlias -Preplace -PoriginalDigest="$DIGEST" "$GOAL"
fail same-input.log 'Duplicate closure input archive' -PprovidedApi -PinputOnClasspath "$GOAL"
fail byte-copy.log 'Duplicate closure input archive' -PprovidedApi -PbyteCopy "$GOAL"
fail nonjar.log 'Expected local regular JAR: nonjar.txt' -PprovidedApi -PnonJar "$GOAL"
run -PtestApi -PwithOriginal -PexplicitCompanions "$GOAL" >explicit.log
grep -Fq 'Structural closure passed (not migration approval)' explicit.log
test "$before" = "$(sha256sum migrated.jar original.jar modern-api.jar support.jar alias.jar byte-copy.jar build.gradle settings.gradle)"
run build --dry-run >build.log
if grep -Fq ':jakartaBridgeClosure ' build.log; then echo 'Closure was bound to build'; exit 1; fi
echo 'Gradle structural closure, production/test-only isolation, explicit classpath/replacement, duplicate refusal and byte preservation passed.'
