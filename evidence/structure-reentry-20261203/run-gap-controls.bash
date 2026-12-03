#!/bin/bash
set -u
cd /tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/sweep/ws/q013-3/workspace/coursier
control_head=$(git rev-parse HEAD)
trap 'git restore --source "$control_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java' EXIT
git show 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c:modules/paths/src/main/java/coursier/paths/CachePath.java > modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash reverted-red coursier.paths.StructureLockReentryTests
red_status=$?
if test "$red_status" -eq 0; then echo 'PROBLEM: production-only reverted control passed'; exit 1; fi
git restore --source "$control_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash gaps-green coursier.paths.StructureLockReentryTests || exit $?
../../run-test.bash package-green 'coursier.paths.*'

neighbor_status=$?
if test "$neighbor_status" -ne 0; then exit "$neighbor_status"; fi
git show 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c:modules/paths/src/main/java/coursier/paths/CachePath.java > modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash contention-red coursier.paths.StructureLockContentionTests
contention_red_status=$?
if test "$contention_red_status" -eq 0; then echo 'PROBLEM: contention control passed on old production'; exit 1; fi
git restore --source "$control_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash contention-green coursier.paths.StructureLockContentionTests || exit $?
../../run-test.bash expanded-package-green 'coursier.paths.*'
