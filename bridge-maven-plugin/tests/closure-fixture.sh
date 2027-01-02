#!/usr/bin/env bash
# Offline acceptance test for the installed opt-in structural closure goal.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
: "${BRIDGE_REPOSITORY:?Set BRIDGE_REPOSITORY to a local Maven repository populated by mvn install}"
BRIDGE_REPOSITORY="$(cd "$BRIDGE_REPOSITORY" && pwd)"
MAVEN="${MAVEN:-mvn}"
VERSION="$(python3 - "$ROOT/pom.xml" <<'PY'
import sys
import xml.etree.ElementTree as ET
print(ET.parse(sys.argv[1]).findtext("./{*}version"))
PY
)"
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
# Isolate synthetic coordinates and Maven metadata from the supplied cache.
# Do not follow links or copy special files from a user supplied cache.
# The cache must be a trusted, quiescent repository, not a live concurrent build.
if [ -n "$(find "$BRIDGE_REPOSITORY" ! -type f ! -type d -print -quit)" ]; then
    echo 'Local Maven repository contains symlinks or special files'; exit 1
fi
mkdir repo
cp -a "$BRIDGE_REPOSITORY/." repo/
if [ -n "$(find repo ! -type f ! -type d -print -quit)" ] || [ -e repo/example/closure-fixture ]; then
    echo 'Copied repository contains links/special files or reserved fixture coordinates'; exit 1
fi
unset MAVEN_ARGS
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

install_fixture() {
    local artifact="$1" input="$2" dependencies="${3:-}" location="repo/example/closure-fixture/$1/1"
    mkdir -p "$location"
    cp "$input" "$location/$artifact-1.jar"
    cat >"$location/$artifact-1.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
 <modelVersion>4.0.0</modelVersion><groupId>example.closure-fixture</groupId>
 <artifactId>$artifact</artifactId><version>1</version>$dependencies
</project>
POM
}
install_fixture api modern-api.jar
install_fixture support support.jar
install_fixture original original.jar '<dependencies><dependency><groupId>example.closure-fixture</groupId><artifactId>support</artifactId><version>1</version><scope>runtime</scope></dependency></dependencies>'
install_fixture copy original.jar
cat >pom.xml <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
 <modelVersion>4.0.0</modelVersion><groupId>example.closure-fixture</groupId>
 <artifactId>consumer</artifactId><version>1</version>
 <profiles>
  <profile><id>provided-api</id><dependencies>
    <dependency><groupId>example.closure-fixture</groupId><artifactId>api</artifactId><version>1</version><scope>provided</scope></dependency>
  </dependencies></profile>
  <profile><id>test-api</id><dependencies>
    <dependency><groupId>example.closure-fixture</groupId><artifactId>api</artifactId><version>1</version><scope>test</scope></dependency>
  </dependencies></profile>
  <profile><id>original</id><dependencies>
    <dependency><groupId>example.closure-fixture</groupId><artifactId>original</artifactId><version>1</version></dependency>
  </dependencies></profile>
  <profile><id>test-original</id><dependencies>
    <dependency><groupId>example.closure-fixture</groupId><artifactId>original</artifactId><version>1</version><scope>test</scope></dependency>
  </dependencies></profile>
  <profile><id>copy</id><dependencies>
    <dependency><groupId>example.closure-fixture</groupId><artifactId>copy</artifactId><version>1</version></dependency>
  </dependencies></profile>
 </profiles>
 <build><plugins><plugin>
  <groupId>io.github.urstrrulyasad.jakartabridge</groupId>
  <artifactId>bridge-maven-plugin</artifactId><version>$VERSION</version>
  <executions><execution><phase>validate</phase><goals><goal>scan</goal></goals></execution></executions>
 </plugin></plugins></build>
</project>
POM
GOAL="io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:$VERSION:closure"
run() { "$MAVEN" --offline -B -ntp -Dstyle.color=never -Dmaven.repo.local="$WORK/repo" "$@"; }
fail() {
    local log="$1" diagnostic="$2"; shift 2
    if run "$@" >"$log" 2>&1; then echo "Unexpected success: $*"; exit 1; fi
    grep -Fq "$diagnostic" "$log"
}
INPUT=-DjakartaBridge.input=migrated.jar
REPLACES=-DjakartaBridge.replaces=example.closure-fixture:original:jar::1
DIGEST="$(sha256sum original.jar | cut -d' ' -f1)"
ORIGINAL="-DjakartaBridge.replacedSha256=$DIGEST"
before="$(sha256sum migrated.jar original.jar modern-api.jar support.jar pom.xml repo/example/closure-fixture/original/1/original-1.jar)"
fail missing.log 'Missing structural class: jakarta/servlet/ServletRequest' "$GOAL" "$INPUT"
grep -Fq 'Structural closure failed' missing.log
fail test-api.log 'Missing structural class: jakarta/servlet/ServletRequest' -Ptest-api validate "$GOAL" "$INPUT"
run -Pprovided-api "$GOAL" "$INPUT" >provided.log
grep -Fq 'Structural closure passed (not migration approval)' provided.log
grep -Fq 'Archive #2 example.closure-fixture:api:jar::1' provided.log
fail original.log 'Duplicate structural class: example/Client' -Pprovided-api,original "$GOAL" "$INPUT"
fail bad-hash.log 'Replacement must identify the exact original SHA-256' -Pprovided-api,original "$GOAL" "$INPUT" "$REPLACES" -DjakartaBridge.replacedSha256="$(printf '0%.0s' {1..64})"
fail missing-hash.log 'Specify both jakartaBridge.replaces and jakartaBridge.replacedSha256' -Pprovided-api,original "$GOAL" "$INPUT" "$REPLACES"
fail test-replacement.log 'Replacement coordinate is not one resolved production JAR' -Pprovided-api,test-original validate "$GOAL" "$INPUT" "$REPLACES" "$ORIGINAL"
run -Pprovided-api,original "$GOAL" "$INPUT" "$REPLACES" "$ORIGINAL" >replacement.log
grep -Fq 'Hypothetical replacement (graph unchanged): example.closure-fixture:original:jar::1' replacement.log
grep -Fq 'Archive #3 example.closure-fixture:support:jar::1' replacement.log
grep -Fq 'Structural closure passed (not migration approval)' replacement.log
fail alias-copy.log 'Replaced dependency bytes remain in the inspected classpath' -Pprovided-api,original,copy "$GOAL" "$INPUT" "$REPLACES" "$ORIGINAL"
fail byte-copy.log 'Duplicate closure input archive' -Pprovided-api "$GOAL" -DjakartaBridge.input=modern-api.jar
run -Pprovided-api "$GOAL" -DjakartaBridge.input=repo/example/closure-fixture/api/1/api-1.jar >same-input.log
grep -Fq 'Archive #1 explicit input (resolved as example.closure-fixture:api:jar::1)' same-input.log
if grep -Fq 'Archive #2' same-input.log; then echo 'Explicit input was counted twice'; exit 1; fi
test "$before" = "$(sha256sum migrated.jar original.jar modern-api.jar support.jar pom.xml repo/example/closure-fixture/original/1/original-1.jar)"
echo 'Maven structural closure, production/test-only isolation, explicit replacement, duplicate archive refusal, transitive companion and byte preservation passed.'
