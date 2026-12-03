#!/bin/bash
set -u
cd /tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/sweep/ws/q013-3/workspace/coursier
export JAVA_HOME=/opt/java
export PATH=/opt/java/bin:$PATH
run_label=$1
shift
if test "$run_label" = package-green; then
 set -- coursier.paths.StructureLockReentryTests coursier.paths.StructureLockTests coursier.paths.UtilTests
fi
./mill --no-server 'cache.jvm[2.13.16].test.testOnly' "$@" > "../../records/$run_label.log" 2>&1
run_result=$?
printf '%s\n' "$run_result" > "../../records/$run_label.exit"
if test -f out/cache/jvm/2.13.16/test/testOnly.dest/test-report.xml; then
 cp out/cache/jvm/2.13.16/test/testOnly.dest/test-report.xml "../../records/$run_label.xml"
fi
exit "$run_result"
