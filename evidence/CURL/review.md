# Review record

OBSERVED — Read Code Review Red Flags, Testing, Engineering Philosophy and State Management in full from the fresh DocumentationRepository clone. Read the whole fork README and DEVELOP; no root AGENTS.md. Read the whole touched production file CacheUrl.scala and both new test files; the two-line production diff was checked against that whole-file reading.

## Test-comprehensiveness pass

OBSERVED — The test exercises FileCache.file, the consumer-facing API. No invocation of CacheUrl's private handler lookup, reflection, mocks, or mutable global URL registration. The fixture implements Java's real extension contract and delegates connections to the JDK's real file handler. Returned artifact bytes, including zero/negative byte values, are compared in full. The accepting custom factory serves different bytes from a different file, so accidentally using discovery cannot pass its test. The declining case is the deterministic null boundary; the absent-factory case covers unchanged discovery. Paths include a space, exercised as encoded URI paths.

OBSERVED — Every invocation creates independent source/cache paths and owns its executor; a finally block stops/joins the executor and removes the directory even on assertion failure. Real files are required because FileCache's public contract returns java.io.File and the handler opens real file connections. There is no configurable in-memory filesystem in this public API. Checksums are explicitly disabled to isolate one artifact, not to change a pre-existing assertion. No external endpoint or existing cache is used. The discovered fixture is immutable and does not retain test paths or streams across calls; reusing its protocol key across cases cannot supply another case's bytes.

INFERRED — These checks meet Testing's Test the Public API Only, Tests Must Be Hermetically Sealed, Side-Effect Isolation, and Bug Fix Testing Workflow, and Code Review Red Flags' Public API, Hermetic Sealing, Dearth of Test Coverage and Weakening an Existing Test principles. No existing test or assertion was edited. Factory exceptions and JVM built-in schemes retain their existing code; this change does not broaden exception handling. The discovery-site Option conversion has no distinct returned-null behavior at new URL(..., handler.orNull), but ensures a declined handler is represented consistently as absence. The reproduced user-visible defect is the custom-factory conversion suppressing the next handler source.

## Adversarial code-review pass

OBSERVED — Both createURLStreamHandler return values in CacheUrl are converted with Option; there is no third site. Non-null handlers still yield Some(handler), null yields None, and orElse remains lazy. The change neither calls a factory twice nor changes discovery/classloader ordering, cache keys, exception paths, redirect behavior, connection ownership or public signatures. No new lock, retry, timeout, resource allocation, process, persisted state, or internal visibility is added. This is the Java factory contract's normal decline result, not a recovery path for an unexplained failure (Code Review Red Flags: Fallbacks Inside an Implementation; Philosophy: Fix the Root Cause).

OBSERVED — Selection invariant table:

| Input | Handler selected | Test |
|---|---|---|
| Custom factory returns null; discovered handler exists | Discovered real file adapter | declining custom factory uses discovered handler |
| Custom factory returns a handler; discovered handler also exists | Custom handler and its different file bytes | accepting custom factory wins over discovered handler |
| No custom factory; discovered handler exists | Discovered real file adapter | discovered handler works without custom factory |

OBSERVED — This diff does not alter lifecycle, restart or concurrency ownership. The test's file sources are created/owned/removed by the test; FileCache owns connection closure; its returned file is read before executor/temp-directory cleanup. The static discovered-handler map and arbitrary URL/protocol cardinality are pre-existing variable-size state. These tests establish handler selection, not a memory/descriptor soak bound or classloader isolation across different implementations of the same protocol. No new scale guarantee is claimed; unrelated cache-capacity changes are outside this narrow lane's stated bar and have not been made.

INFERRED — No publicly visible behavior bug was found in the two-line fix during this separate pass. README needs no update: the change restores the established Java factory decline behavior, introduces no API/option and changes no build/run procedure. No scratch notes, logs, binaries or build outputs belong to the product PR; those are isolated on the explicitly requested evidence branch (Code Review Red Flags: Work-in-Progress Support Files).
