# Ten native package executions

Command each time: `localjvm ./mill --no-server 'cache.jvm[2.13.16].test.testOnly' 'coursier.paths.*'`, with JAVA_HOME=/opt/java (Temurin 21.0.13.1), repository Java 8 target. Each run fetches/rebases first and verifies CachePath.java still equals the specified product head. No automatic retries.

All ten XML files contain 25 unique identities, exactly one record per identity, zero failure/error/skipped records and zero retry/rerun/flaky records: 250 first-attempt passes. Every case passes ten of ten.

| Native XML | Cases | First-attempt passes | Failures/errors/skips |
|---|---:|---:|---|
| green-01.xml | 25 | 25 | 0/0/0 |
| green-02.xml | 25 | 25 | 0/0/0 |
| green-03.xml | 25 | 25 | 0/0/0 |
| green-04.xml | 25 | 25 | 0/0/0 |
| green-05.xml | 25 | 25 | 0/0/0 |
| green-06.xml | 25 | 25 | 0/0/0 |
| green-07.xml | 25 | 25 | 0/0/0 |
| green-08.xml | 25 | 25 | 0/0/0 |
| green-09.xml | 25 | 25 | 0/0/0 |
| green-10.xml | 25 | 25 | 0/0/0 |

| Suite | Case | Passing native attempts |
|---|---|---:|
| coursier.paths.StructureLockCompatibilityTests | Current caller waits for the older relocated callback | 10/10 |
| coursier.paths.StructureLockCompatibilityTests | Current dot-alias caller waits for the older relocated callback | 10/10 |
| coursier.paths.StructureLockCompatibilityTests | Current relative caller waits for the older relocated callback | 10/10 |
| coursier.paths.StructureLockCompatibilityTests | Older relocated caller waits for the current callback | 10/10 |
| coursier.paths.StructureLockCompatibilityTests | Older relocated dot-alias caller waits for the current callback | 10/10 |
| coursier.paths.StructureLockCompatibilityTests | Older relocated relative caller waits for the current callback | 10/10 |
| coursier.paths.StructureLockContentionTests | Concurrent mixed callers preserve ownership across independent roots | 10/10 |
| coursier.paths.StructureLockReentryTests | File dot alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | File nested callback failure keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | File nested request keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | File relative folder alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | File symbolic folder alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | File to Path nested request keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path dot alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path nested callback failure keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path nested request keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path relative folder alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path symbolic folder alias keeps outer ownership | 10/10 |
| coursier.paths.StructureLockReentryTests | Path to File nested request keeps outer ownership | 10/10 |
| coursier.paths.StructureLockTests | File callers keep one owner across queued and late arrivals | 10/10 |
| coursier.paths.StructureLockTests | Path callers keep one owner across queued and late arrivals | 10/10 |
| coursier.paths.UtilTests | createDirectories fine with sym links | 10/10 |
| coursier.paths.UtilTests | property expansion.optional value | 10/10 |
| coursier.paths.UtilTests | property expansion.simple | 10/10 |
| coursier.paths.UtilTests | property expansion.substitution | 10/10 |

Prior `red-01.xml` uses the identical helper and reverted nested correction, and records 12/12 failures on callback order. `provenance.json` compares both production inputs against git commits and the helper against that recorded input. Only one reverted execution is claimed, followed by the ten corrected full-package executions requested by the continuation. No additional nine-run red series or independent code review is claimed.
