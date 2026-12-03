# Continuation findings
Started 2026-12-03 00:14 UTC; 80-minute checkpoint at 01:34, hard stop 01:44 UTC.
OBSERVED: Read common.md in full, review.md and review-findings.md, reproduction source and four failure logs. Work targets https://github.com/CodexCoder21Organization/coursier/pull/12 at 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c. Plan is tracked in q013-2/PLAN.md.

## Continuation 2026-12-03 00:17 UTC
Plan:
- [x] Read common rules, review and four reproductions; claim and verify the focused pull request.
- [ ] Write ownership table and four public-entry regressions; record failure and push tests first.
- [ ] Correct canonical coordination ownership and nesting; record green and actual-fix-reverted red.
- [ ] Cover symbolic/relative aliases and callback failures; run named neighbors and inspect XML.
- [ ] Push final branch, update description, observe checks with build-watchman, refresh handoff and result.
OBSERVED: Existing live claim belongs to fable-b015-hfsweep; renewed it. Continuation explicitly focuses on https://github.com/CodexCoder21Organization/coursier/pull/12; the broad historical handoff contains dozens of other efforts which will be preserved, not represented as freshly verified.
OBSERVED: Focused pull request is OPEN at 191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c, same requested head; last commit 2026-12-02 21:43 UTC from earlier sweep. No conflicting branch activity. Main remains bc395dd77e2f25e52be9ba46536e2b5d2201553f. Required-rules REST read returned 403 rate limit; GraphQL read succeeded and visible kotlin.build (remote) is SUCCESS.
OBSERVED: README and DEVELOP read; no AGENTS.md found so far; native Mill project, no kompile remote runner. Earlier review documented its remote-option rejection. Reviewer reproduction and four full logs read.
INFER: The mechanism to fix is closing a second descriptor for the held OS coordination file, which releases the process lock on Linux. Canonical per-file state with nesting prevents that second open.

Ownership table (before code):
| Resource | Creates / owns / closes | Terminal state | Caller contract / hostile check |
|---|---|---|---|
| Canonical coordination entry | First request registers; all same-file requests share; final request removes | Zero references | Dot, relative, symlink and mixed File/Path names identify one file |
| Open channel and OS lock | Outermost same-thread request opens and acquires; only its finally releases/closes once | Outer callback exits or acquisition fails | Nested requests never open or close a second channel; second process must still see ownership |
| Nested request count | In-memory entry increments/decrements under canonical monitor | Zero nested calls | Nested callback failure propagates without shortening outer ownership |
| Failed acquisition | Acquiring invocation closes only its own channel | Failed call exits | Existing owner remains intact; distinct roots independent |
| Persistent coordination pathname | Library creates once; no deletion on normal release | Remains for next program | Process exit releases OS ownership; next program acquires same file |

OBSERVED 00:26 UTC: Four new native regressions all fail at Expected BLOCKED, got ENTERED_WHILE_OUTER_ACTIVE on unchanged reviewed production. XML has four distinct testcase records, one execution each, four failures and zero skips/errors; no retry elements. Full traces: records/red.log and records/red.xml. An independent JVM makes a nonblocking request to the real OS coordination file after the nested public call finishes; if available, it invokes the public API and reports its callback entry. This gives a positive OS verdict instead of silence, and uses no private production call or reflection.
