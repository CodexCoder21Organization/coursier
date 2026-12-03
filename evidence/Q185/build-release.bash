#!/usr/bin/env bash
set -euo pipefail
lane=$(cd "$(dirname "$0")" && pwd)
export PATH="$lane/bin:$PATH"
export COURSIER_MIRRORS="$lane/artifacts/empty-mirrors"
cd "$lane/coursier"
git fetch origin
git rebase origin/main
test "$(git rev-parse HEAD)" = 059fd20275532d149374283a173bec0593021e10
test "$(git rev-parse 'v2.1.33^{}')" = 059fd20275532d149374283a173bec0593021e10
test -z "$(git status --porcelain)"
timeout 1200 ./mill --no-server --disable-prompt --color false -j1 __.publishM2Local --m2RepoPath "$lane/artifacts/repository"
cd "$lane/CoursierInterface"
git fetch origin
test "$(git rev-parse HEAD)" = d9800bd9fe099d63313acfad2a0102aeb49037cd
test -z "$(git status --porcelain)"
export COURSIER_INTERFACE_JAVA8_HOME=$(cs java-home --jvm adoptium:8)
timeout 900 cs launch sbt:1.11.4 -- \
 'set ThisBuild / version := "2.1.33"' \
 "set interface / resolvers += \"q185-release\" at \"file://$lane/artifacts/repository\"" \
 'set interface / libraryDependencies := (interface / libraryDependencies).value.map { d => if (d.organization == "io.get-coursier") d.withRevision("2.1.33").withName(d.name + "_2.13").cross(CrossVersion.disabled) else d }' \
 'set interface / pomPostProcess := { (node: scala.xml.Node) => node }' \
 'interface/packageBin' 'interface/makePom'
