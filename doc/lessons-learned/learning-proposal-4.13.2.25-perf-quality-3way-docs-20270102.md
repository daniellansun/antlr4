# Learning Proposal — ANTLR `4.13.2.25-SNAPSHOT` Perf, Code-Quality, Three-Way Comparison & Living-Docs Wave (`cc49302b0..1735c20bc`)

- **Date:** `2027-01-02`
- **Source Commit:** `1735c20bc` (vs. immutable baseline `cc49302b0778c8b55e9ba41b10de7724c3a697f6`)
- **Related Reports:**
  - [performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md](../perf-reports/performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md)
  - [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md)

## 1. Executive Summary
During the 3-iteration performance & world-class code-quality campaign (`cc49302b0` → `1735c20bc`), cross-JDK (`8/17/25`) verification, `4.13.2.25` release-candidate three-way horizontal comparison, and 4-domain forensic audit of all 40 non-archived living Markdown documents, several high-value, non-obvious engineering invariants and empirical falsifications surfaced across the Runtime, Tool/Codegen, Maven plugin, and Living Documentation layers.

All lessons were integrated as surgical, zero-duplication updates to **6 existing scoped `.agents/rules/*.md` files** (keeping every rule file strictly `< 22 KB`, well below the `24,000 B` hard cap, without touching `runtime-hotspot-invariants.md` or `AGENTS.md`).

---

## 2. Classification & File Budget Impact

| # | Target File | Type | Rationale |
| :---: | :--- | :---: | :--- |
| 1 | [runtime-jmm-and-concurrency-invariants.md](../../.agents/rules/runtime-jmm-and-concurrency-invariants.md) | Update Rule | Record `DfaEvictor` dynamic `volatile int[]` growth + 5 newly empirically disproven runtime micro-optimizations (`ATN-P1`, `ATN-P2b`, `RS-2a/2b`, `RS-5`, `RS-1 v1/1c` & `RS-3c`) so future waves never retry them. |
| 2 | [runtime-flat-aot-and-cst-invariants.md](../../.agents/rules/runtime-flat-aot-and-cst-invariants.md) | Update Rule | Codify buffer-relative 64-bit SWAR `CodePointUtf8ChunkDecoder` / lazy `directScratch` / RFC 3629 `probeLeadingType` (`324 B`), `CommonTokenStream`/`FlatCstPackedCursor` single-bind page handoff, `FlatCstTriviaBridge` `ClassValue` purity cache (`126 B`/`347 B`), `GreenCstBuilder` `leftRecCount` pre-allocation, and `< 1,000` LOC `LexerATNSimulator` / `ATNConfigSetColdSupport` decomposition. |
| 3 | [codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md) | Update Rule | Codify `ParserATNFactory` calling `ATNOptimizer.markPrecedenceDecisions(atn)` (unblocking 5 analyzers), `Target.supportsCompactRuleDispatch()` (`@since 4.13.2.25`), `PrecompiledSTGroup` `32 MiB` cumulative OOM cap + post-pool `sharedSourceMap` deferral, and `CodeGenerator.loadLanguageTarget` uninitialized `Class.forName(..., false, cl)` security check. |
| 4 | [tool-startup-unicode-and-aot-invariants.md](../../.agents/rules/tool-startup-unicode-and-aot-invariants.md) | Update Rule | Codify `DirectUtf8FileWriter` (`32 KiB`/`8 KiB` byte buffer + `64 KiB` chunked SIMD UTF-8 + split-surrogate parity), Cold Tool `$SwitchMap$` elimination (`357` classes), `ErrorFormatLoader` `1 MiB` fallback cap + listener binding, `TokenVocabParser` Windows `'/'`, and GUI `S2095` FD hygiene. |
| 5 | [tool-vfs-and-maven-plugin-invariants.md](../../.agents/rules/tool-vfs-and-maven-plugin-invariants.md) | Update Rule | Codify preserving `primary.addSuppressed(closeEx)` when refactoring `S1181` in `Antlr4Mojo$CustomTool.getOutputFileWriter` (caught by `Antlr4MojoTest`) and `64 KiB` `.java` initial buffer sizing in `ContentPreservingOutputWriter`. |
| 6 | [living-docs-and-archives.md](../../.agents/rules/living-docs-and-archives.md) | Update Rule | Codify pre-release `4.13.2.N` three-way comparison provenance vs. published Quick Start separation, plus forensic audit traps (dynamic `int[]` vs. fixed `int[256]`, writer byte-buffer vs. bulk-chunk size, per-grammar `.class` qualifiers, and `3-JDK geomean` labels on mixed-sign paired ratios). |

---

## 3. Codified Invariants

### 3.1 Runtime Concurrency & Empirically Disproven Micro-Optimizations ([runtime-jmm-and-concurrency-invariants.md](../../.agents/rules/runtime-jmm-and-concurrency-invariants.md))
- **`DfaEvictor` dynamic `volatile int[]` growth:** Grow `lastTouchGen` and `modeLastTouchGen` via copy-on-write `volatile int[]` whenever a decision or mode index exceeds current array length.
- **Disproven `(g)` (`ATN-P1`):** Replacing `Parser._syncPredict`'s direct single `_adaptivePredict` call with `_syncPredict -> syncPredictSlow -> _syncProbeAndLl1` or exposing `_predictAfterLl1` poisoned `_syncPredict` past HotSpot C2 `InlineSmallCode` (`0.415×–0.80×` Groovy regressions) and leaked ABI surface.
- **Disproven `(h)` (`ATN-P2b`):** Lowering `FlatParserDfaBuilder.MIN_FLAT_STATES` below `16` (`8`/`4`) regressed `5/5–6/6` `RealCorpus400` scenarios (`0.77×–0.97×`); keep `MIN_FLAT_STATES = 16` and inline `FlatParserDfaTable.lookupCompiled` (`34 B`) & `warmMultiHit` (`22 B`).
- **Disproven `(i)` (`RS-2a`/`RS-2b`):** `SmallChildListOps.tryClearOwner` burned `31.68%` of `walk_default` CPU (`0.72×` `s6_walk_only`); `ParseTreeWalker.enterRuleDirect` and `39 B > 35 B` `SmallChildListWalker.isStandardFast` regressed JDK 17/25 and `WALK_ITERATIVE` (`0.951×–0.992×`).
- **Disproven `(j)` (`RS-5`):** `CodePointFrontierScanner.scanSelfLoopMultiline*` fired on every Java `WS` `'\n'` (`13.9%` parse CPU, `0.77×` `s3_tree_off`) and risked $O(L^2)$ DoS on non-ASCII/EOF/overlong comments.
- **Disproven `(k)` (`RS-1` v1/`RS-1c` & `RS-3c`):** Single wide `long[]` tables, `matchEntryString`, or inline `len == 4/5` branches in `LexerKeywordTable.verifyHit*` tripped JDK 8 `InlineSmallCode` (`0.83×–0.90×` JDK 17 `s1`), and extracting `widenAsciiToInt` regressed mixed UTF-8 (`0.69×–0.96×`). Preserve split dynamic power-of-two `int[] sigs` + `int[] metaAndType`.

### 3.2 Reactive UTF-8 SWAR, Compact Page Handoffs & CST Paths ([runtime-flat-aot-and-cst-invariants.md](../../.agents/rules/runtime-flat-aot-and-cst-invariants.md))
- Split `CodePointUtf8ChunkDecoder.findFirstNonAscii` monomorphically across heap `byte[]` (`87 B`) and non-heap `ByteBuffer` (`124 B`, zero-`ByteBuffer.wrap` 64-bit SWAR on JDK 8+ direct buffers), keep `CodePointBuffer.Builder.directScratch` lazy, and preserve RFC 3629-exact `LOOKAHEAD_WINDOW = 64` `probeLeadingType` (`324 B <= 325 B`) with OOM atomicity.
- Keep `CommonTokenStream.nextOnChannelIndexAndType` (`193 B`) + inline packed `nextOnChannelPackedIndexAndType` (`164 B`), `FlatCstPackedCursor.bindCompactPage` (`63 B`), `FlatCstTriviaBridge.readTokenMeta4` (`126 B` / cold `347 B`) with `ClassValue` purity caching, `GreenCstBuilder` `leftRecCount` pre-allocation (`recordLeftRec` `48 B`) + `SoftReference` scratch reuse, `< 1,000` LOC `LexerATNSimulator` (`911` LOC via `LexerSimulatorHooks`), and `ATNConfigSetColdSupport`.

### 3.3 Tool, Codegen, Security & Maven Plugin Invariants
- **[codegen-and-tool-invariants.md](../../.agents/rules/codegen-and-tool-invariants.md):** Invoke `ATNOptimizer.markPrecedenceDecisions(atn)` inside `ParserATNFactory`; keep opt-in `Target.supportsCompactRuleDispatch()` (`@since 4.13.2.25`) `0`-byte identical across ST4/DirectJava/`-split-parser`; enforce `PrecompiledSTGroup` `32 MiB` cumulative cap + deferred `sharedSourceMap` post-pool validation + atomic publication; validate target names and check uninitialized `Class.forName(className, false, cl)` + `Target.class.isAssignableFrom(c)` before `<clinit>` in `CodeGenerator.loadLanguageTarget`.
- **[tool-startup-unicode-and-aot-invariants.md](../../.agents/rules/tool-startup-unicode-and-aot-invariants.md):** Route host-disk Tool writes through `DirectUtf8FileWriter` (`32 KiB`/`8 KiB` byte buffer + `64 KiB` chunked SIMD `getBytes`), reuse `int[]` in `InterpreterDataGenerator`, hoist `JavaTarget` in `SerializedATN`, skip redundant `rule.ast.dupTree()` in `SemanticPipeline`, avoid `$SwitchMap$` on Cold Tool (`357` classes), cap `ErrorFormatLoader` fallback at `1 MiB` with listener, normalize `'/'` in `TokenVocabParser`, and close GUI output streams in `try-with-resources`.
- **[tool-vfs-and-maven-plugin-invariants.md](../../.agents/rules/tool-vfs-and-maven-plugin-invariants.md):** Preserve `primary.addSuppressed(closeEx)` when refactoring `S1181` in `Antlr4Mojo$CustomTool.getOutputFileWriter` and size `ContentPreservingOutputWriter` to `64 KiB` for `.java` outputs.

### 3.4 Living Documentation & Provenance ([living-docs-and-archives.md](../../.agents/rules/living-docs-and-archives.md))
- Disclose pre-tag `4.13.2.N-SNAPSHOT` release-candidate provenance when refreshing `doc/antlr4-three-way-comparison.md` ahead of a release while keeping `README.md` Maven Central Quick Start on the latest published release.
- Never misstate dynamic power-of-two array capacities (`int[]`) as fixed literals (`int[256]`), never conflate a writer's byte-buffer size (`32 KiB`/`8 KiB`) with bulk-chunk size (`64 KiB`), always qualify per-grammar `.class` deltas (`perf-Java.g4`), and always label `3-JDK geomean` on paired ratios straddling `1.0×`.
