#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../workspace/coursier"
git fetch origin
git merge-base --is-ancestor origin/main HEAD
python3 ../../records/run-controls.py red
python3 ../../records/run-controls.py main
cp ../../records/CachePath-corrected.java modules/paths/src/main/java/coursier/paths/CachePath.java
git diff --check
git add modules/cache/jvm/src/test/java/coursier/paths/StructureLockReentryProbe.java
git commit -m 'Verify nested structure ownership through public callback order'
git fetch origin
git rebase origin/main
python3 ../../records/run-controls.py green
python3 ../../records/run-controls.py package
