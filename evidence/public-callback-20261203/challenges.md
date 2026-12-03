# Tool observations

- The shared GitHub REST budget returned HTTP 403, "API rate limit exceeded for user ID 216437543" at 2026-12-03 02:14:23 UTC while reading effective main rules. GraphQL PR reads and git fetch/ls-remote remain available. Read rules again after budget reset; do not infer required checks from the visible rollup.
- The previous result.md path supplied in the continuation did not exist. State was recovered from the handoff service and the product/evidence branches.
- report-challenge skill was read. Its CLI automatically merges a PR; common.md explicitly forbids every merge/enqueue, so that CLI is not used. These observations are preserved on the evidence branch instead.
- Native Mill repository, no kompile remote runner exists. All local build/test JVMs use the prescribed localjvm wrapper; initial run queued for a shared JVM slot.
