#!/bin/bash
set -eu
cd /tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/sweep/ws/q013-3/workspace/coursier
git fetch origin
git rebase origin/main
probe_head=$(git rev-parse HEAD)
trap 'git restore --source "$probe_head" -- modules/paths/src/main/java/coursier/paths/CachePath.java' EXIT
git show origin/main:modules/paths/src/main/java/coursier/paths/CachePath.java > modules/paths/src/main/java/coursier/paths/CachePath.java
../../run-test.bash main-red coursier.paths.StructureLockReentryTests
