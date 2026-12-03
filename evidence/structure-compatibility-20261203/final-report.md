2026-12-03 02:05 UTC — BLOCKED. I continued the shared-cache handoff to correct its two review findings.

The compatibility correction is pushed to [the open PR](https://github.com/CodexCoder21Organization/coursier/pull/12). It preserves the original folder monitor while current copies retain canonical ownership. Nested calls reuse the outer handle before waiting on an alias monitor. All 25 package tests passed on the first corrected run; reverting production failed all six new cases again, and restored code passed 25/25. Both visible checks are green.

The private-file helper remains unchanged. The common rules forbid weakening its positive verdict: should its replacement use a timed public-callback observation, or wait for a genuine public nonblocking design? That decision is the next step. No assertions were removed or rewritten.

[Result and records](/tmp/claude-501/-code/b01594d9-0e6b-4995-81b0-c26025e4dfa1/scratchpad/sweep/out/q013/result.md). [Handoff](https://www.handoff.wasmserver.com/handoffs/hf-2026-10-02-make-kompile-s-shared-caches-safe-for-concurrent-runs-reproduce-the-hang-stale-lock-replay-and-single-flight-defects-and-fix-them-upstream-so-no-campaign-needs-an-external-build-lock).

No delegated work or background jobs remain. The helper decision is the only hold in this continuation; no landing action was authorized. No new owner direction arrived. The two useful lessons are to verify older copies with unchanged source and to distinguish a positive blocked verdict from a timed absence of callback entry.
