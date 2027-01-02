#!/usr/bin/env bash
# Actual offline Gradle consumer with local Maven module versions and classifiers.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${BRIDGE_REPOSITORY:?Set to a trusted Maven repository with the current installed core}"
export BRIDGE_REPOSITORY="$(cd "$BRIDGE_REPOSITORY" && pwd)"
export BRIDGE_PLUGIN_DIR="$ROOT"
GRADLE="${GRADLE:-gradle}"
WORK="$(mktemp -d)"
# Reuse only this fixture's private daemon between invocations.
# An explicitly provided home must be dedicated to this fixture; its daemon
# will be stopped at cleanup. Default is a new temporary home.
export GRADLE_USER_HOME="${BRIDGE_FIXTURE_GRADLE_HOME:-$WORK/gradle-home}"
cleanup() {
    status=$?
    "$GRADLE" --stop >/dev/null 2>&1 || true
    if [ "$status" -ne 0 ]; then
        for log in "$WORK"/*.log; do
            if [ -f "$log" ]; then printf '\n--- %s ---\n' "$(basename "$log")"; tail -50 "$log"; fi
        done
    fi
    rm -rf "$WORK"
    exit "$status"
}
trap cleanup EXIT
cd "$WORK"
mkdir -p private-tmp
printf 'org.gradle.jvmargs=-Xmx512m -Djava.io.tmpdir=%s\n' "$WORK/private-tmp" > gradle.properties
mkdir -p src/javax/servlet src/jakarta/servlet src/example legacy-api modern-api old1 old2 wrapper
cat >src/javax/servlet/ServletRequest.java <<'JAVA'
package javax.servlet;
public interface ServletRequest { String getParameter(String name); }
JAVA
cat >src/jakarta/servlet/ServletRequest.java <<'JAVA'
package jakarta.servlet;
public interface ServletRequest { String getParameter(String name); }
JAVA
cat >src/example/Legacy.java <<'JAVA'
package example;
public final class Legacy {
    static { if (System.nanoTime() != 0) throw new AssertionError("must not execute library"); }
    public String read(javax.servlet.ServletRequest request) { return request.getParameter("one"); }
}
JAVA
cat >src/example/Wrapper.java <<'JAVA'
package example;
public final class Wrapper {}
JAVA
javac --release 17 -d legacy-api src/javax/servlet/ServletRequest.java
javac --release 17 -d modern-api src/jakarta/servlet/ServletRequest.java
javac --release 17 -cp legacy-api -d old1 src/example/Legacy.java
sed 's/"one"/"two"/' src/example/Legacy.java > src/example/Legacy2.tmp
mv src/example/Legacy2.tmp src/example/Legacy.java
javac --release 17 -cp legacy-api -d old2 src/example/Legacy.java
javac --release 17 -d wrapper src/example/Wrapper.java
jar --create --file legacy1.jar -C old1 .
jar --create --file legacy2.jar -C old2 .
jar --create --file modern.jar -C modern-api .
jar --create --file wrapper.jar -C wrapper .
cp legacy1.jar old-copy.jar
install_module() {
    local artifact="$1" version="$2" input="$3" deps="${4:-}"
    local location="repo/example/resolved/$artifact/$version"
    mkdir -p "$location"
    cp "$input" "$location/$artifact-$version.jar"
    cat >"$location/$artifact-$version.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
 <modelVersion>4.0.0</modelVersion><groupId>example.resolved</groupId>
 <artifactId>$artifact</artifactId><version>$version</version>$deps
</project>
POM
}
install_module legacy 1.0 legacy1.jar
install_module legacy 2.0 legacy2.jar
install_module wrapper 1.0 wrapper.jar '<dependencies><dependency><groupId>example.resolved</groupId><artifactId>legacy</artifactId><version>1.0</version></dependency></dependencies>'
cp legacy2.jar repo/example/resolved/legacy/1.0/legacy-1.0-extra.jar
cat >settings.gradle <<'GRADLE'
pluginManagement {
    includeBuild(System.getenv('BRIDGE_PLUGIN_DIR'))
    repositories {
        // The consumer plugin classpath also resolves the included build's
        // implementation dependencies; use the same explicit local cache.
        maven { url = uri(providers.gradleProperty('bridgeRepository').get()) }
    }
}
rootProject.name = 'resolved-input-acceptance'
GRADLE
cat >build.gradle <<'GRADLE'
plugins {
    id 'java'
    id 'io.github.urstrrulyasad.jakartabridge'
}
repositories { maven { url = uri('repo') } }
dependencies {
    if (providers.gradleProperty('testOnly').isPresent()) {
        testImplementation 'example.resolved:legacy:1.0'
    } else if (providers.gradleProperty('compileOnlyInput').isPresent()) {
        compileOnly 'example.resolved:legacy:1.0'
    } else {
        implementation 'example.resolved:wrapper:1.0'
    }
    if (providers.gradleProperty('unresolvableRuntime').isPresent()) runtimeOnly 'example.resolved:missing-runtime:1.0'
    if (providers.gradleProperty('unresolvableProduction').isPresent()) implementation 'example.resolved:missing-production:1.0'
    if (providers.gradleProperty('upgrade').isPresent()) implementation 'example.resolved:legacy:2.0'
    if (providers.gradleProperty('ambiguous').isPresent()) implementation 'example.resolved:legacy:1.0:extra'
}
jakartaBridge {
    if (!providers.gradleProperty('fileMode').isPresent()) {
        inputModuleCoordinate.set('example.resolved:legacy:1.0')
        inputModuleSha256.set(providers.gradleProperty('moduleDigest'))
        if (providers.gradleProperty('configuration').isPresent()) {
            inputConfiguration.set(providers.gradleProperty('configuration'))
        }
    }
    if (providers.gradleProperty('fileMode').isPresent() || providers.gradleProperty('bothModes').isPresent()) {
        inputJar.set(layout.projectDirectory.file('legacy1.jar'))
    }
    outputJar.set(layout.buildDirectory.file(providers.gradleProperty('out').orElse('migrated.jar')))
    if (!providers.gradleProperty('missingTarget').isPresent()) targetClasspath.from(files('modern.jar'))
    if (providers.gradleProperty('targetHasOriginal').isPresent()) targetClasspath.from(configurations.runtimeClasspath)
    if (providers.gradleProperty('targetCopy').isPresent()) targetClasspath.from(files('old-copy.jar'))
}
GRADLE
run() { "$GRADLE" --offline --daemon --console=plain --warning-mode all --max-workers=2 -PbridgeRepository="$BRIDGE_REPOSITORY" "$@"; }
fail() {
    local log="$1" diagnostic="$2"; shift 2
    if run "$@" >"$log" 2>&1; then echo "Unexpected success: $*"; exit 1; fi
    grep -Fq "$diagnostic" "$log"
    test ! -e build/migrated.jar
}
GOAL=jakartaBridgeMigrate
SUM="$(sha256sum legacy1.jar | cut -d' ' -f1)"
PIN="-PmoduleDigest=$SUM"
before="$(sha256sum legacy1.jar legacy2.jar old-copy.jar modern.jar build.gradle settings.gradle gradle.properties; find repo -type f -print0 | sort -z | xargs -0 sha256sum)"
fail upgrade.log 'Expected exactly one resolved artifact for example.resolved:legacy:1.0' "$PIN" -Pupgrade "$GOAL"
fail wrong-digest.log 'Resolved input SHA-256 differs' -PmoduleDigest="$(printf '0%.0s' {1..64})" "$GOAL"
fail absent-pin.log 'reviewed inputModuleSha256 required' "$GOAL"
fail both.log 'Choose inputJar or inputModuleCoordinate, not both' "$PIN" -PbothModes "$GOAL"
fail ambiguous.log 'Expected exactly one resolved artifact for example.resolved:legacy:1.0' "$PIN" -Pambiguous "$GOAL"
grep -Fq 'found 2' ambiguous.log
fail test-only.log 'Expected exactly one resolved artifact' "$PIN" -PtestOnly "$GOAL"
fail test-config.log 'inputConfiguration must be compileClasspath or runtimeClasspath' "$PIN" -PtestOnly -Pconfiguration=testRuntimeClasspath "$GOAL"
fail target-original.log 'Target classpath contains original resolved input' "$PIN" -PtargetHasOriginal "$GOAL"
fail target-copy.log 'Target classpath contains original resolved input' "$PIN" -PtargetCopy "$GOAL"
fail missing-api.log 'Static Jakarta linkage check failed' "$PIN" -PmissingTarget "$GOAL"
run "$PIN" "$GOAL" >migration.log 2>&1
grep -Fq "Resolved input example.resolved:legacy:1.0 SHA-256 $SUM (runtimeClasspath)" migration.log
test -f build/migrated.jar
output="$(sha256sum build/migrated.jar)"
run "$PIN" jakartaBridgeVerify >verify.log 2>&1
grep -Fq 'Static Jakarta checks passed' verify.log
if run "$PIN" "$GOAL" >repeat.log 2>&1; then echo 'Overwrote migrated candidate'; exit 1; fi
grep -Fq 'Output already exists' repeat.log
test "$output" = "$(sha256sum build/migrated.jar)"
run "$PIN" -PcompileOnlyInput -PunresolvableRuntime -Pconfiguration=compileClasspath -Pout=compile.jar "$GOAL" >compile.log 2>&1
grep -Fq "Resolved input example.resolved:legacy:1.0 SHA-256 $SUM (compileClasspath)" compile.log
run -PfileMode -PunresolvableProduction -Pout=explicit.jar "$GOAL" >file.log 2>&1
test "$(sha256sum build/compile.jar | cut -d' ' -f1)" = "$(sha256sum build/explicit.jar | cut -d' ' -f1)"
test "$(sha256sum build/migrated.jar | cut -d' ' -f1)" = "$(sha256sum build/explicit.jar | cut -d' ' -f1)"
test "$before" = "$(sha256sum legacy1.jar legacy2.jar old-copy.jar modern.jar build.gradle settings.gradle gradle.properties; find repo -type f -print0 | sort -z | xargs -0 sha256sum)"
if find private-tmp -maxdepth 1 -type d -name 'jb-gradle-resolved-*' | grep -q .; then
    echo 'Resolved input snapshot was not cleaned up'; exit 1
fi
if grep -Fq 'Task.project at execution time' ./*.log; then
    echo 'Deprecated task-time Project access'; exit 1
fi
echo 'Gradle exact transitive module selection, version/hash/ambiguity/scope refusal, target isolation, migration and original preservation passed.'
