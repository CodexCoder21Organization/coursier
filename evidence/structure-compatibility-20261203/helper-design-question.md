# Remaining public-callback test decision

The unchanged helper's CHECK command is processed synchronously by a second program. It opens the library's private coordination pathname and calls FileChannel.tryLock. A non-null lock proves that another program can own it while the outer callback is still active; a null result provides an immediate positive BLOCKED reply. The helper then invokes the public callback after outer release and requires ENTERED_AFTER_RELEASE. That private pathname access is the remaining blocking review finding.

The public CachePath File and Path methods offer a blocking acquisition followed by one callback. They expose no nonblocking attempt, no queued/blocked callback and no injectable acquisition dependency. Both methods delegate to the same implementation in this pull request. A child can signal ATTEMPTING immediately before calling the public method, but that signal does not say the method has executed, queued or acquired anything. A finite no-output observation can therefore pass because the child is paused between that signal and its call. Increasing the observation cannot remove that distinction.

Options for the coordinating session:
1. Explicitly accept a public-callback test with an ATTEMPTING signal, a finite no-entry observation while the outer callback is held, and a required callback entry after release. Preserve all twelve cases and all nested result/failure checks. This replaces an immediate positive blocked verdict with a timed negative observation; do not describe it as the same deterministic proof.
2. Design a genuine public nonblocking operation or a real dependency boundary that callers can use, with its contract and independent tests, then use it to retain a positive verdict. The current brief forbids inventing a public entry point just for tests, and common.md reserves real design choices for the coordinating session, so this has not been added.

No helper assertion was rewritten, removed, weakened or disabled. Source remains exactly as at the reviewed head. The no-weakening rule is the supplied common.md rule, not a skill-imposed permission requirement. Relevant guidance: TESTING.md Test the Public API Only and Never Calibrate a Reproducer to a Machine; CODE_REVIEW.md Tests Must Only Exercise the Public API, Weakening an Existing Test; PHILOSOPHY.md Never Hide a Failure and Reproduce a Bug Before You Fix It. Those documents were read in full. No independent review is claimed.

Existing shared assertions, before → after this continuation (all unchanged):
- Observer READY reply → same READY reply.
- Nested callback returns exactly nested → same exact result.
- After the exact nested failure, another nested callback returns recovered → same exact result.
- CHECK yields BLOCKED while the outer callback remains active → unchanged private-file verdict, still unresolved.
- Throw cases propagate the identical callbackFailure object → same identity check.
- Other cases report any nested failure as an assertion failure → same check.
- AFTER yields ENTERED_AFTER_RELEASE → same exact reply.
- Observer exits successfully within 20 seconds → same exit/bound.
- Child and reader stop within their existing 5-second cleanup bounds → same cleanup checks.

All twelve unchanged cases: File/Path × same directory, dot alias, symbolic alias, relative alias, nested callback failure, mixed File/Path nesting. No case is claimed corrected merely because it remains green.
