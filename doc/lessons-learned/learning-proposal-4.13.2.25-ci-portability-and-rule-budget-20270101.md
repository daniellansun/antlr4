# Learning Proposal: Cross-OS CI Determinism, 24 KB Rule De-Truncation & Coverage/Tool Guardrails (`4.13.2.25-SNAPSHOT`)

> **Status:** Approved and applied on branch `opt` (2027-01-01) following commits `d71ac40ca` (3-iteration Roofline optimization + 98.9% JaCoCo coverage wave) and `7e88404ef` (cross-OS CI failure triage & fix).

## 1. Evidence & Root-Cause Summary

Recent work spanning the 3-iteration Roofline optimization + 98.9% JaCoCo coverage campaign (`d71ac40ca`) and the subsequent GitHub Actions failure triage & fix (`7e88404ef`) uncovered **four high-leverage systemic lessons**:

1. **Silent `24,000`-byte per-file rule truncation (`agy-customizations` hard cap):**
   - Three workspace rule files had grown past the `24,000`-byte per-file limit (`.agents/rules/codegen-and-tool-invariants.md`: `32,730 B`; `.agents/rules/runtime-hotspot-invariants.md`: `31,772 B`; `.agents/rules/runtime-soundness-and-gc-invariants.md`: `31,602 B`).
   - Because over-cap rules are truncated at `24,000 B` on line boundaries, **recently appended test-hygiene, symlink-guard, VFS, and JMM rules at the tail of those files were silently dropped from agent context**—directly contributing to unguarded `Files.createSymbolicLink` calls and `System.nanoTime() < deadline` regressions reappearing in newly written `TestCov*` files.
2. **Direct-mapped `ColdEdgeSingleFlight` `1/64` slot-collision test flake (`job/164478126878`):**
   - [`runtime/Java/test/org/antlr/v4/runtime/atn/TestCovAtnDeepBranches2Iter5.java`](../../runtime/Java/test/org/antlr/v4/runtime/atn/TestCovAtnDeepBranches2Iter5.java) claimed two simultaneous `InFlight` handles (`symbol = 1` and `symbol = 2`) without releasing the first. Because `ColdEdgeSingleFlight` uses a 64-slot direct-mapped table keyed on `System.identityHashCode(dfa)`, a `1/64` hash collision returned `null` (intentional collision bypass) for the second handle and triggered an intermittent `NullPointerException` on CI that passed 20/20 local stress runs.
3. **Linux-authored `TestCov*` Windows portability blind spots (`6/6` Windows CI jobs in run `53115310359`):**
   - Hardcoding Unix `'/'` against `java.io.File.getPath()` in [`tool/test/org/antlr/v4/tool/TestCovToolCoreNioDepsAndReplayFinal.java`](../../tool/test/org/antlr/v4/tool/TestCovToolCoreNioDepsAndReplayFinal.java) (even when `Tool` uses a virtual `ToolFileSystem`, `BuildDependencyGenerator.getOutputFile(...)` returns a `java.io.File` whose `.getPath()` converts `'/'` to `'\'` on Windows, and `.replace('\\', '/')` would corrupt escaped spaces `"\ "`—compare against `new File(expected).getPath()`).
   - Passing `"/abs/a.g4"` to `NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), ...)` in [`tool/test/org/antlr/v4/tool/TestCovToolCoreToolAndPipelineTail.java`](../../tool/test/org/antlr/v4/tool/TestCovToolCoreToolAndPipelineTail.java)—on Windows `"/abs/a.g4"` is drive-relative (`isAbsolute() == false`) and normalizes to `"\abs\a.g4"`; test with a real OS-absolute path (`sandbox.resolve("a.g4").toAbsolutePath().toString()`).
   - Asserting exact `"panic detail line2"` on `ErrorManager.panic` with `gnu` single-line format in [`tool/test/org/antlr/v4/tool/TestCovToolCorePipelineAndNio.java`](../../tool/test/org/antlr/v4/tool/TestCovToolCorePipelineAndNio.java): ST4 `AutoIndentWriter` renders `\r\n` on Windows, and upstream `ErrorManager.panic` does `replace('\n', ' ')`, leaving `"\r "`—normalize `\r` in assertions while also asserting `!\n`.
   - Four new `TestCov*` tests across `tool/test` and `antlr4-maven-plugin/src/test` called `Files.createSymbolicLink(...)` without `catch (UnsupportedOperationException | IOException ignored)`.
4. **Unauthenticated CI triage workflow & new Tool/Runtime architectural invariants:**
   - When `gh` CLI is unavailable (`403` on `/logs`), querying **all** matrix jobs (`/actions/runs/<RUN_ID>/jobs?per_page=50`), mapping check-run annotation line numbers + step durations against local `mvn verify` logs, and giving the user **direct clickable job URLs** for each distinct failure class (e.g., 1 Linux + 1 Windows job) avoids blind guessing and catches simultaneous multi-OS failures in one pass.
   - New production subsystems added in `d71ac40ca` (`FlatLexerCharChunkScanner` JDK `>= 11` Compact-Strings gate, `DirectG4*` / `DirectLeftRecursiveRuleAnalyzer` zero-ANTLR3 fast paths with fallback, `TargetProviderDiscovery` fail-closed classpath fast path, `ErrorFormatLoader` lazy `antlr.stg`, and Loom virtual-thread pool isolation in `SmallChildListWalker`/`FlatLexerCharChunkScanner`) were codified into their scoped production rules.

---

## 2. Implemented Changes

### Scoped Rule De-Truncation & New Invariants (Every Rule Strictly `< 24,000 B`)
- **Created** [`.agents/rules/test-portability-and-determinism-invariants.md`](../../.agents/rules/test-portability-and-determinism-invariants.md) — consolidates all cross-OS (Linux/Windows), cross-JDK (8–25), JaCoCo, 2-vCPU concurrency, `ColdEdgeSingleFlight` 1/64 slot-collision, headless Swing EDT, symlink-guard, ST4 CRLF, and `TestCov*` hygiene rules.
- **Created** [`.agents/rules/runtime-flat-aot-and-cst-invariants.md`](../../.agents/rules/runtime-flat-aot-and-cst-invariants.md) — scoped flat-lexer, AOT static-DFA, line-free batching, `FlatCst`/`GreenCst`/incremental parity, and resilient error-recovery invariants.
- **Created** [`.agents/rules/runtime-jmm-and-concurrency-invariants.md`](../../.agents/rules/runtime-jmm-and-concurrency-invariants.md) — scoped JMM publication, concurrency ordering, Project Loom virtual-thread pool isolation, `AtnOptRegistry`, `ColdEdgeSingleFlight`, `DfaEvictor`, and empirically disproven micro-opts.
- **Created** [`.agents/rules/tool-vfs-and-maven-plugin-invariants.md`](../../.agents/rules/tool-vfs-and-maven-plugin-invariants.md) — scoped Tool VFS (`Nio*`/`Memory*`/`Overlay*`), `ContentPreservingOutputWriter`, `StaleOutputPruner`, and Maven plugin production invariants.
- **Split & updated** [`.agents/rules/runtime-soundness-and-gc-invariants.md`](../../.agents/rules/runtime-soundness-and-gc-invariants.md), [`.agents/rules/runtime-hotspot-invariants.md`](../../.agents/rules/runtime-hotspot-invariants.md) (adding `FlatLexerCharChunkScanner` JDK `>= 11` gate), and [`.agents/rules/codegen-and-tool-invariants.md`](../../.agents/rules/codegen-and-tool-invariants.md) (adding `DirectG4*`/`DirectLeftRecursiveRuleAnalyzer`/`TargetProviderDiscovery`/`ErrorFormatLoader` guardrails).
- **Updated** [`AGENTS.md`](../../AGENTS.md) — registered all 4 new scoped rule files and added the `< 24,000 B` per-file rule cap directive.

### Updated Skills
- **Updated** [`.agents/skills/diagnose-ci-test-failure/SKILL.md`](../../.agents/skills/diagnose-ci-test-failure/SKILL.md) — added full-matrix `/actions/runs/<RUN_ID>/jobs` scanning, annotation line-number/duration module localization, direct clickable job URLs on `403` log prompts, and `ColdEdgeSingleFlight` 1/64 collision + Windows path/CRLF/symlink checks in the Step 4 sibling sweep.
- **Updated** [`.agents/skills/multi-iteration-jacoco-coverage/SKILL.md`](../../.agents/skills/multi-iteration-jacoco-coverage/SKILL.md) — added mandatory Windows + concurrency static audit gate for all newly authored/edited `TestCov*` files prior to handoff.
