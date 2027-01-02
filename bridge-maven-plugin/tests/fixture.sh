#!/usr/bin/env bash
# Offline acceptance test for installed JakartaBridge Maven plugin.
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
if [ -n "$(find repo ! -type f ! -type d -print -quit)" ] || [ -e repo/example/bridge-fixture ]; then
    echo 'Copied repository contains links/special files or reserved fixture coordinates'; exit 1
fi
unset MAVEN_ARGS
mkdir private-tmp
export MAVEN_OPTS="${MAVEN_OPTS:-} -Djava.io.tmpdir=$WORK/private-tmp"
mkdir -p src/javax/servlet src/jakarta/servlet src/example legacy-api modern-api legacy output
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
jar --create --file wrapper.jar -C output .
printf 'not an archive' >broken.jar
# Generated synthetic artifacts installed only into the private copy.
install_fixture() {
    local artifact="$1" input="$2" dependencies="${3:-}" location="repo/example/bridge-fixture/$1/1"
    mkdir -p "$location"
    cp "$input" "$location/$artifact-1.jar"
    cat >"$location/$artifact-1.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
 <modelVersion>4.0.0</modelVersion><groupId>example.bridge-fixture</groupId>
 <artifactId>$artifact</artifactId><version>1</version>$dependencies
</project>
POM
}
install_fixture legacy legacy.jar
# A real alternative version available to Maven mediation.
mkdir repo/example/bridge-fixture/legacy/2
cp wrapper.jar repo/example/bridge-fixture/legacy/2/legacy-2.jar
sed 's/<version>1<\//<version>2<\//' repo/example/bridge-fixture/legacy/1/legacy-1.pom >repo/example/bridge-fixture/legacy/2/legacy-2.pom
install_fixture legacy-copy legacy.jar
install_fixture modern modern.jar
install_fixture broken broken.jar
install_fixture wrapper wrapper.jar '<dependencies><dependency><groupId>example.bridge-fixture</groupId><artifactId>legacy</artifactId><version>1</version></dependency></dependencies>'
cat >pom.xml <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
 <modelVersion>4.0.0</modelVersion><groupId>example.bridge-fixture</groupId>
 <artifactId>consumer</artifactId><version>1</version>
 <dependencies>
  <dependency><groupId>example.bridge-fixture</groupId><artifactId>wrapper</artifactId><version>1</version></dependency>
  <dependency><groupId>example.bridge-fixture</groupId><artifactId>legacy-copy</artifactId><version>1</version><scope>test</scope></dependency>
 </dependencies>
 <profiles>
  <profile><id>provided-api</id><dependencies>
    <dependency><groupId>example.bridge-fixture</groupId><artifactId>modern</artifactId><version>1</version><scope>provided</scope></dependency>
  </dependencies></profile>
  <profile><id>test-api</id><dependencies>
    <dependency><groupId>example.bridge-fixture</groupId><artifactId>modern</artifactId><version>1</version><scope>test</scope></dependency>
  </dependencies></profile>
  <profile><id>mediated</id><dependencies>
    <dependency><groupId>example.bridge-fixture</groupId><artifactId>legacy</artifactId><version>2</version></dependency>
  </dependencies></profile>
  <profile><id>duplicate</id><dependencies>
    <dependency><groupId>example.bridge-fixture</groupId><artifactId>legacy-copy</artifactId><version>1</version><scope>compile</scope></dependency>
  </dependencies></profile>
  <profile><id>broken</id><dependencies>
    <dependency><groupId>example.bridge-fixture</groupId><artifactId>broken</artifactId><version>1</version></dependency>
  </dependencies></profile>
 </profiles>
 <build><plugins><plugin>
  <groupId>io.github.urstrrulyasad.jakartabridge</groupId>
  <artifactId>bridge-maven-plugin</artifactId><version>$VERSION</version>
  <executions><execution><phase>validate</phase><goals><goal>scan</goal></goals></execution></executions>
 </plugin></plugins></build>
</project>
POM
# Explicit goal avoids prefix/plugin metadata lookups in offline mode.
GOAL="io.github.urstrrulyasad.jakartabridge:bridge-maven-plugin:$VERSION"
run() { "$MAVEN" --offline -B -ntp -Dstyle.color=never -Dmaven.repo.local="$WORK/repo" "$@"; }
fail() {
    local log="$1" diagnostic="$2"; shift 2
    if run "$@" >"$log" 2>&1; then echo "Unexpected success: $*"; exit 1; fi
    grep -Fq "$diagnostic" "$log"
}
before="$(sha256sum legacy.jar)"
pom_before="$(sha256sum pom.xml)"
cache_before="$(sha256sum repo/example/bridge-fixture/legacy/1/legacy-1.jar)"
run -Pprovided-api validate -DjakartaBridge.scanReport=all.json >all.log
python3 - <<'PY'
import json
from pathlib import Path
data=json.loads(Path("all.json").read_text())
assert len(data["artifacts"]) == 4, data
assert data["summary"]["migrate"] == 2, data
PY
grep -Fq '"coordinate":"example.bridge-fixture:legacy:jar::1"' all.json
grep -Fq '"action":"MIGRATE"' all.json
grep -Fq '"sameContentAs":"example.bridge-fixture:legacy-copy:jar::1"' all.json
if grep -Fq "$WORK" all.json; then echo 'Report includes local path'; exit 1; fi
scan_hash="$(sha256sum all.json)"
fail exists.log 'scanReport must be a new file' validate -DjakartaBridge.scanReport=all.json
test "$scan_hash" = "$(sha256sum all.json)"
run -Pprovided-api validate -DjakartaBridge.scanScope=production -DjakartaBridge.scanReport=production.json >production.log
grep -Fq '"coordinate":"example.bridge-fixture:modern:jar::1"' production.json
if grep -Fq 'legacy-copy' production.json; then echo 'Production scan included test dependency'; exit 1; fi
run -Pprovided-api validate -DjakartaBridge.scanScope=runtime -DjakartaBridge.scanReport=runtime.json >runtime.log
if grep -Eq 'legacy-copy|modern:jar' runtime.json; then echo 'Runtime scan included test/provided dependency'; exit 1; fi
fail strict.log 'Legacy or unsupported dependencies require review' validate -DjakartaBridge.scanReport=strict.json -DjakartaBridge.failOnLegacy=true
grep -Fq '"migrate":2' strict.json
fail incomplete.log 'Legacy or unsupported dependencies require review' -Pbroken validate -DjakartaBridge.scanReport=broken.json -DjakartaBridge.failOnLegacy=true
grep -Fq '"action":"INCOMPLETE"' broken.json
fail missing.log 'Static Jakarta linkage check failed' "${GOAL}:migrate" -DjakartaBridge.input=legacy.jar -DjakartaBridge.output=output/migrated.jar
test ! -e output/migrated.jar
fail test-only.log 'Static Jakarta linkage check failed' -Ptest-api validate "${GOAL}:migrate" -DjakartaBridge.input=legacy.jar -DjakartaBridge.output=output/migrated.jar
test ! -e output/migrated.jar
run -Pprovided-api "${GOAL}:migrate" -DjakartaBridge.input=legacy.jar -DjakartaBridge.output=output/migrated.jar >migrate.log
run -Pprovided-api "${GOAL}:verify" -DjakartaBridge.input=output/migrated.jar >verify.log
output="$(sha256sum output/migrated.jar)"
fail repeated.log 'Output already exists' -Pprovided-api "${GOAL}:migrate" -DjakartaBridge.input=legacy.jar -DjakartaBridge.output=output/migrated.jar
fail verify-missing.log 'Static Jakarta linkage check failed' "${GOAL}:verify" -DjakartaBridge.input=output/migrated.jar
fail verify-test-only.log 'Static Jakarta linkage check failed' -Ptest-api validate "${GOAL}:verify" -DjakartaBridge.input=output/migrated.jar
# Select the exact transitive artifact by its scan coordinate and reviewed digest.
pin="$(sha256sum legacy.jar | cut -d' ' -f1)"
selected=(-DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy:jar::1 "-DjakartaBridge.inputSha256=$pin")
select_goal=("${GOAL}:migrate" -DjakartaBridge.output=output/selected.jar)
fail selected-pin.log 'reviewed jakartaBridge.inputSha256 required' -Pprovided-api "${select_goal[@]}" -DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy:jar::1
fail selected-hash.log 'Resolved input SHA-256 differs' -Pprovided-api "${select_goal[@]}" -DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy:jar::1 "-DjakartaBridge.inputSha256=$(printf '0%.0s' {1..64})"
fail selected-version.log 'Input coordinate is not one resolved production JAR' -Pprovided-api "${select_goal[@]}" -DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy:jar::2 "-DjakartaBridge.inputSha256=$pin"
fail selected-mediated.log 'Input coordinate is not one resolved production JAR' -Pprovided-api,mediated "${select_goal[@]}" "${selected[@]}"
fail selected-classifier.log 'Input coordinate is not one resolved production JAR' -Pprovided-api "${select_goal[@]}" -DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy:jar:extra:1 "-DjakartaBridge.inputSha256=$pin"
fail selected-test.log 'Input coordinate is not one resolved production JAR' -Pprovided-api validate "${select_goal[@]}" -DjakartaBridge.inputCoordinate=example.bridge-fixture:legacy-copy:jar::1 "-DjakartaBridge.inputSha256=$pin"
fail selected-both.log 'Choose jakartaBridge.input or jakartaBridge.inputCoordinate' -Pprovided-api "${select_goal[@]}" "${selected[@]}" -DjakartaBridge.input=legacy.jar
fail selected-duplicate.log 'Original resolved input remains on production target classpath' -Pprovided-api,duplicate "${select_goal[@]}" "${selected[@]}"
fail selected-test-api.log 'Static Jakarta linkage check failed' -Ptest-api validate "${select_goal[@]}" "${selected[@]}"
test ! -e output/selected.jar
run -Pprovided-api "${select_goal[@]}" "${selected[@]}" >selected.log
grep -Fq "Resolved input example.bridge-fixture:legacy:jar::1 SHA-256 $pin (compile; dependency graph unchanged)" selected.log
test "$(sha256sum output/selected.jar | cut -d' ' -f1)" = "$(sha256sum output/migrated.jar | cut -d' ' -f1)"
selected_hash="$(sha256sum output/selected.jar)"
fail selected-overwrite.log 'Output already exists' -Pprovided-api "${select_goal[@]}" "${selected[@]}"
test "$selected_hash" = "$(sha256sum output/selected.jar)"
if find private-tmp -type d -name 'jb-maven-resolved-*' | grep -q .; then
    echo 'Resolved input snapshot not cleaned up'; exit 1
fi
test "$before" = "$(sha256sum legacy.jar)"
test "$pom_before" = "$(sha256sum pom.xml)"
test "$cache_before" = "$(sha256sum repo/example/bridge-fixture/legacy/1/legacy-1.jar)"
test "$output" = "$(sha256sum output/migrated.jar)"
echo 'Maven lifecycle scan, transitive dependency inventory, scope filtering, migration, verification and refusal cases passed.'
