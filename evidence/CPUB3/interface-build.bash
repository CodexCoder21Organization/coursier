#!/bin/bash
set -euo pipefail
LANE_ROOT=$(cd "$(dirname "$0")/.." && pwd)
export PATH=/home/leslie/bin:$PATH
export COURSIER_MIRRORS="$LANE_ROOT/artifacts/empty-mirrors"
cd "$LANE_ROOT/workspace/CoursierInterface"
git fetch origin
test "$(git rev-parse HEAD)" = d9800bd9fe099d63313acfad2a0102aeb49037cd
test -z "$(git status --porcelain)"
export COURSIER_INTERFACE_JAVA8_HOME=$(cs java-home --jvm adoptium:8)
timeout 900 cs launch sbt:1.11.4 -- \
 'set ThisBuild / version := "2.1.32"' \
 "set interface / resolvers += \"cpub3-release\" at \"file://$LANE_ROOT/artifacts/repository\"" \
 'set interface / libraryDependencies := (interface / libraryDependencies).value.map { d => if (d.organization == "io.get-coursier") d.withRevision("2.1.32").withName(d.name + "_2.13").cross(CrossVersion.disabled) else d }' \
 'set interface / pomPostProcess := { (node: scala.xml.Node) => node }' \
 'interface/packageBin' 'interface/makePom'
