# Coursier compatibility continuation records

Product: https://github.com/CodexCoder21Organization/coursier/pull/12 at 4a86d9c89328cd1de50687ed1f108a214f4279c8.
Test-only first milestone: https://github.com/CodexCoder21Organization/coursier/commit/4c3d054cadc3befdaf89bbfc596c6f93a3628d2f.
Baseline: https://github.com/CodexCoder21Organization/coursier/commit/bc395dd77e2f25e52be9ba46536e2b5d2201553f.

Native command: `./mill --no-server 'cache.jvm[2.13.16].test.testOnly' 'coursier.paths.StructureLockCompatibilityTests'`; package command replaces the last selector with `coursier.paths.*`. All native build/test processes ran under the prescribed shared localjvm wrapper. Native Mill has no kompile remote runner. Java 21 compiled the repository's Java 8 target. No JVM flags, test limits, iterations or existing assertions changed.

The initial two cases fail on reviewed production and pass with unchanged main production. Expanded six cases cover both owner orders for absolute, dot-alias and relative folder spellings; all fail on reviewed production and pass first execution on unchanged main. The corrected commit passes all 25 package tests first execution (the existing 19 plus six compatibility cases), reverting only production fails all six again, restoring production passes all 25. See `attempt-counts.txt`: each XML identity occurs exactly once in its phase, without retry/rerun/flaky records. A passing helper that still reads the private file is not counted as a corrected review finding.

`legacy-source-provenance.txt` proves that only package relocation and imports differ in the older fixture. `helper-design-question.md` names the unresolved second finding and every unchanged assertion. No independent review is claimed.

`native-controls.py` and `apply-compatibility-fix.py` are the exact local control scripts, intended to be copied into a lane's records directory beside workspace/coursier. The complete-compatibility script stopped at generated trailing whitespace before running fixed tests; whitespace was corrected and the verify-fixed mode ran the first fixed package pass. Its exception is retained in compatibility-complete-driver.log. This is not a failed test attempt. The explicit XML controls, not a summary log, are the test-attempt source of truth.

Build-watchman 0.0.21 ran without a merge flag and exited GREEN (0) on the product head. Effective main rules returned [] and classic protection is absent (404); both visible checks were green.
