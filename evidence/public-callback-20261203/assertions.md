# Public callback ordering proof

The coordinating session decided to replace the helper's private-file BLOCKED verdict with a no-overlap verdict through the existing File/Path callback methods. This is an explicit change in proof, not a change to a pre-existing main-branch test. No production API, hook or coordination-file read is added. All twelve Scala case names stay unchanged.

## Each rewritten assertion

The old assertion in each row was `expect("BLOCKED", read(reader, output))`, a positive reply based on a private-file nonblocking request. The new assertion reads the test-owned event log after both callbacks complete and requires exactly `PARENT_ENTERED`, `CHILD_ABOUT_TO_CALL`, `PARENT_LEFT`, `CHILD_ENTERED`, `CHILD_LEFT` in that order. This catches any child entry between parent entry and exit. Eight handovers run on the same cache with the same child process; every handover must meet the assertion.

| Case | Before | After |
|---|---|---|
| File nested request keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path nested request keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| File dot alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path dot alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| File symbolic folder alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path symbolic folder alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| File relative folder alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path relative folder alias keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| File nested callback failure keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path nested callback failure keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| File to Path nested request keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |
| Path to File nested request keeps outer ownership | BLOCKED | Exact five-event order, all eight rounds |

## Shared assertions

- READY → READY, unchanged.
- Exact nested result `nested` → same, every round.
- Recovery after exact nested exception returns `recovered` → same, every round.
- Throw cases propagate the identical callbackFailure object → same identity check after order is checked.
- Non-throw cases reject every unexpected nested failure → same check after order is checked.
- AFTER yields ENTERED_AFTER_RELEASE → same reply from a further public acquisition, every round.
- Observer exits successfully within 20 seconds → unchanged.
- Child and reader stop within the original five-second cleanup bounds → unchanged.
- Added ABOUT_TO_CALL handshake and CALL_FINISHED completion acknowledgement.
- Added exact payload round-trip verification: 128 durable writes of 4096 bytes, then exact read-back, inside the owning callback. This is real protected file work, with no sleeps or CPU spinner. No elapsed-time or silence assertion supplies the verdict.

## Ownership and lifecycle invariants

| Resource | Creates / owns / closes | Terminal state | Visible contract / re-entry / exit |
|---|---|---|---|
| Cache callback ownership | Library; outer public call | Outermost callback completes | A nested public call may complete/fail without allowing another program inside; twelve public cases |
| Test event log | Test parent; both programs append using a separate log lock; each append closes its own handle | Both callbacks recorded and exact order checked | Test owns format; never reads or opens library coordination file |
| Payload | Parent callback; channel closed by try-with-resources | Exact read-back completes | Fixed genuine durable file work after child announcement |
| Observer process | Parent starts, joins, forcibly stops on failure | Exit 0 required | Existing 20-second join and five-second cleanup limits |
| Pipe reader executor | Parent creates and shuts down in finally | Terminated | Existing bounded reads and cleanup retained |

## Control definition

Reverted production is exactly CachePath.java from commit https://github.com/CodexCoder21Organization/coursier/commit/191e8d91a4bf8cd1943878fb39c74ca9b06c5b1c (pathname retention kept, nested ownership correction absent). Corrected production is exactly https://github.com/CodexCoder21Organization/coursier/commit/4a86d9c89328cd1de50687ed1f108a214f4279c8 . The same rewritten test is used in each phase. The previous continuation recorded one twelve-case reverted native run. The current continuation requires ten independent full paths-package executions with corrected production; no automatic retries. No ten-run reverted series is claimed.
