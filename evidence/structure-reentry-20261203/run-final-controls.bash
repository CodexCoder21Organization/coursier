#!/bin/bash
set -eu
cd /tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/sweep/ws/q013-3/workspace/coursier
control_head=$(git rev-parse HEAD)
trap 'git restore --source "$control_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java' EXIT
git show 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c:modules/paths/src/main/java/coursier/paths/CachePath.java > modules/paths/src/main/java/coursier/paths/CachePath.java
set +e
../../run-test.bash reverted-red-complete coursier.paths.StructureLockReentryTests
red_status=$?
set -e
if test "$red_status" -eq 0; then echo 'PROBLEM: production-only reverted control passed'; exit 1; fi
python3 - <<'PY'
import xml.etree.ElementTree as E
r=E.parse('../../records/reverted-red-complete.xml').getroot()
assert r.attrib['tests']=='12' and r.attrib['failures']=='12', r.attrib
for case in r.findall('.//testcase'):
 assert case.find('failure').attrib['message']=='Expected BLOCKED, got ENTERED_WHILE_OUTER_ACTIVE', case.attrib
PY
git restore --source "$control_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash final-package-green 'coursier.paths.*'
python3 - <<'PY'
import xml.etree.ElementTree as E
r=E.parse('../../records/final-package-green.xml').getroot()
assert r.attrib['tests']=='19' and r.attrib['failures']=='0' and r.attrib['errors']=='0' and r.attrib['skipped']=='0', r.attrib
PY
jdk8_home=$(python3 - <<'PY'
import json
s=json.load(open('out/paths/javacSystemJvm.json'))['value']
print(s.split(':',3)[3])
PY
)
"$jdk8_home/bin/java" -version > ../../records/jdk8-version.txt 2>&1
mkdir -p ../../records/jdk8-reverted-src/coursier/paths ../../records/jdk8-reverted-classes
git show 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c:modules/paths/src/main/java/coursier/paths/CachePath.java > ../../records/jdk8-reverted-src/coursier/paths/CachePath.java
"$jdk8_home/bin/javac" -cp out/paths/compile.dest/classes -d ../../records/jdk8-reverted-classes ../../records/jdk8-reverted-src/coursier/paths/CachePath.java > ../../records/jdk8-reverted-compile.log 2>&1
probe_classpath=out/paths/compile.dest/classes:out/cache/jvm/2.13.16/test/compile.dest/classes
for api in file path; do
 for mode in same dot; do
  set +e
  timeout 30 "$jdk8_home/bin/java" -cp "../../records/jdk8-reverted-classes:$probe_classpath" coursier.paths.StructureLockReentryProbe "$api" "$mode" > "../../records/jdk8-red-$api-$mode.log" 2>&1
  result=$?
  set -e
  printf '%s\n' "$result" > "../../records/jdk8-red-$api-$mode.exit"
  if test "$result" -eq 0; then echo 'PROBLEM: Java 8 reverted control passed'; exit 1; fi
  if ! grep -Fq 'Expected BLOCKED, got ENTERED_WHILE_OUTER_ACTIVE' "../../records/jdk8-red-$api-$mode.log"; then echo 'PROBLEM: Java 8 control failed for another reason'; exit 1; fi
 done
 for mode in same dot symlink relative throw mixed; do
  timeout 30 "$jdk8_home/bin/java" -cp "$probe_classpath" coursier.paths.StructureLockReentryProbe "$api" "$mode" > "../../records/jdk8-green-$api-$mode.log" 2>&1
  printf '0\n' > "../../records/jdk8-green-$api-$mode.exit"
 done
done
timeout 30 "$jdk8_home/bin/java" -cp "$probe_classpath" coursier.paths.StructureLockContentionProbe > ../../records/jdk8-contention-green.log 2>&1
printf '0\n' > ../../records/jdk8-contention-green.exit
printf 'All final controls completed\n'
