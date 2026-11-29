The owner asked: "Use codex 6.1-sol to drive url://handoff/handoffs/hf-2026-10-02-make-kompile-s-shared-caches-safe-for-concurrent-runs-reproduce-the-hang-stale-lock-replay-and-single-flight-defects-and-fix-them-upstream-so-no-campaign-needs-an-external-build-lock to completion - Use codex/gpt to fully investigate the issues ... and drive fixes to completion." This small upstream repair addresses a regression found while reviewing https://github.com/CodexCoder21Organization/build-kotlin-jvm/pull/98: the published 2.1.31 cache fails to download an artifact through a discovered protocol handler when a custom factory declines that protocol, while 2.1.30 succeeds.

Java's URLStreamHandlerFactory contract uses null to mean the factory does not handle a protocol. CacheUrl wraps that result in Some(null), so its orElse never consults discovered handlers and URL construction fails with MalformedURLException: unknown protocol. Convert factory results with Option at both sites in CacheUrl. Non-null custom handlers keep precedence, and discovery without a custom factory remains unchanged.

The new FileCache.file tests use a discovered adapter backed by real local file connections and compare complete artifact bytes. They cover a declining factory, an accepting factory serving different bytes, and no custom factory. No mocks, reflection, global URL registration or existing-test edits.

Validation on Scala 2.13.16 / Mill 0.12.15 with COURSIER_MIRRORS pointing at an empty file:

- Test-only commit: 2 pass / 1 fail; the declining case reports unknown protocol at assert(result.isRight). Pushed before the implementation change: https://github.com/CodexCoder21Organization/coursier/commit/3de10b21f1865a76fac76b87eef1c5336e4a2909.
- Both Option changes: 3/3 pass. Reverting only the production fix: the same declining case fails again, both controls pass.
- Final named regression and neighboring FileCache/redirect tests: 76/76 pass, first attempt, no retries or skipped tests. No full local suite was run under this lane's targeted-test constraint.
- scalafmt 3.9.6 check and git diff --check pass. Separate test-comprehensiveness and adversarial review passes read the whole touched files and Code Review Red Flags, Testing, Engineering Philosophy and State Management in full.

Published-JAR audit: all 181 class names compared using hashes, sizes and javap -c -p -s. 132 classes are byte-identical; 49 differ, including five additions. Of those 49, 34 have identical javap signatures/instructions and 15 differ. Per-class attribution links the known fork commits. The old CacheUrl Option state has no identified source commit; no second unexplained instruction change was found in this cache JAR. This does not establish the exact source commit of 2.1.30 or audit other release modules.

Full first-attempt XML, logs, per-class bytecode/source comparisons and review record: https://github.com/CodexCoder21Organization/coursier/tree/wip/CURL-evidence-20261128/evidence/CURL. Comparison report: https://github.com/CodexCoder21Organization/coursier/blob/wip/CURL-evidence-20261128/evidence/CURL/jar-comparison.md.

The live main rules endpoint returns []: no required check is configured in this fork. CI run links will be recorded without waiting for completion, as requested. Leave this PR open; no merge, queue entry or artifact publication is authorized by this lane. A new fork release follows the orchestrator's merge.
