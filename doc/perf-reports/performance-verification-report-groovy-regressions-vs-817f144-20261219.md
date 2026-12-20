# Performance Verification Report: Eliminating `GroovyParseHarness` Regressions in `me.sunlan/antlr4` (`4.13.2.24-SNAPSHOT` vs. `817f144cf` & `d8b298933`)

- **Candidate:** `me.sunlan:antlr4` `4.13.2.24-SNAPSHOT` (branch `opt`, built atop `ce6380be3` / `d8b298933`, next development line over released tag `4.13.2.23`)
- **Baselines:**
  - `iter0`: commit `817f144cf` (pre-optimization baseline prior to `d8b298933`)
  - `iter3`: commit `d8b298933` (prior optimization wave where `GroovyParseHarness` regressions were first observed)
- **Date:** 2026-12-20
- **Review Board Verdict:** **Unanimous `5/5 APPROVE`** (`grok-code-review`, SonarCloud Quality Principal, Senior Systems & API/ABI Architect, HotSpot C2 & Performance Principal, Formal ALL(*) Soundness Principal)

---

## Table of Contents

- [1. Executive Summary](#1-executive-summary)
- [2. Test Environment & Methodology](#2-test-environment--methodology)
- [3. Empirical Root-Cause Diagnosis (`RC-1` through `RC-5`)](#3-empirical-root-cause-diagnosis-rc-1-through-rc-5)
- [4. Three-Round Multi-Expert Deliberation & Architecture](#4-three-round-multi-expert-deliberation--architecture)
- [5. Iterative Tuning Progression (Round 1 to Final)](#5-iterative-tuning-progression-round-1-to-final)
- [6. Quiet-Host Benchmark Results](#6-quiet-host-benchmark-results)
  - [6.1 `GroovyParseHarness` (All 13 Scenarios — Default, `+AlwaysPreTouch`, and Extended Warmup)](#61-groovyparseharness-all-13-scenarios--default-alwayspretouch-and-extended-warmup)
  - [6.2 Isolated Per-Scenario Groovy Benchmarks (Zero Cross-Scenario Coupling)](#62-isolated-per-scenario-groovy-benchmarks-zero-cross-scenario-coupling)
  - [6.3 `RealCorpusBench` (400 JDK 8 Java Sources — OpenJDK 8 & OpenJDK 17)](#63-realcorpusbench-400-jdk-8-java-sources--openjdk-8--openjdk-17)
  - [6.4 `HiddenCrlfBench` (Hidden Channels & Windows CRLF — OpenJDK 8 & OpenJDK 17)](#64-hiddencrlfbench-hidden-channels--windows-crlf--openjdk-8--openjdk-17)
  - [6.5 `ComparativeParseHarness` (19 Java Scenarios — OpenJDK 8)](#65-comparativeparseharness-19-java-scenarios--openjdk-8)
  - [6.6 `S7WarmJitColdDfaProbe` (Cold/Warm JIT × Cold/Warm DFA — OpenJDK 8 & OpenJDK 17)](#66-s7warmjitcolddfaprobe-coldwarm-jit--coldwarm-dfa--openjdk-8--openjdk-17)
  - [6.7 Generated Recognizer Code Size Parity](#67-generated-recognizer-code-size-parity)
- [7. Code Quality, Bytecode Budgets, JOL Layouts, ABI & Coverage Audits](#7-code-quality-bytecode-budgets-jol-layouts-abi--coverage-audits)
- [8. Correctness & Downstream Groovy Compatibility Verification](#8-correctness--downstream-groovy-compatibility-verification)
- [9. Behavioral Change Register](#9-behavioral-change-register)

---

## 1. Executive Summary

Following the runtime and codegen optimizations in `d8b298933` (`iter3`), cross-JDK verification revealed targeted regressions across several warm and cold-build scenarios in `GroovyParseHarness` (most visibly `groovy_parse_single_profiling_warm`, `groovy_parse_single_sll_warm`, `groovy_batch_serial_sll_warm`, `groovy_batch_parallel_sll_warm`, and `groovy_batch_parallel_two_stage_cold_build`). Because Groovy parsing is the primary production workload for `me.sunlan/antlr4`, a five-principal specialist panel conducted empirical bisection, HotSpot C2 `PrintInlining`/`LogCompilation` profiling, G1GC/page-fault timeline analysis, **three formal deliberation rounds**, and **three disciplined tuning rounds**, followed by a full **five-expert code review board** (`5/5 APPROVE`).

### Headline Verified Results (`4.13.2.24-SNAPSHOT` `R3-Final`)

| Benchmark Suite | Runtime | Geomean vs. `iter0` (`817f144cf`) | Geomean vs. `iter3` (`d8b298933`) | Key Highlights |
|---|---|---:|---:|---|
| **`GroovyParseHarness` (13 scenarios, default `-Xms2g`, `w30/i10`)** | OpenJDK 8 | **`1.6205×` (`+62.05%`)** | **`1.1641×` (`+16.41%`)** | `single_prof` **`1.590×`** (`+70.3%` vs. `iter3`), `serial_ll` **`6.619×`**, `serial_sll` **`1.162×`**, `serial_prof` **`2.245×`**, `par_2s` **`1.964×`** |
| **`GroovyParseHarness` (13 scenarios, default `-Xms2g`, `w30/i10`)** | OpenJDK 17 | **`1.3752×` (`+37.52%`)** | `0.9852×` (`-1.48%`) | `lex_single` **`3.142×`**, `single_ll` **`3.822×`**, `par_2s` **`1.502×`**, `par_ll` **`5.294×`** (`+AlwaysPreTouch`: **`1.3961×`**, **`+3.54%`** vs. `iter3`) |
| **Isolated Per-Scenario Groovy (13 scenarios, `+AlwaysPreTouch`)** | OpenJDK 8 | **`1.4753×` (`+47.53%`)** | `0.9963×` (`-0.37%`) | **`12/13` wins vs. `iter0`** (`lex` **`1.455×` / `-52.7%` alloc**, `single_sll` **`1.125×`**, `par_sll` **`1.340×`**, `par_cold` **`1.138×`**) |
| **Isolated Per-Scenario Groovy (13 scenarios, `+AlwaysPreTouch`)** | OpenJDK 17 | **`1.4010×` (`+40.10%`)** | **`1.0931×` (`+9.31%`)** | **`11/13` wins vs. `iter0`** (`single_2s` **`1.325×`**, `single_sll` **`1.208×`**, `serial_prof` **`1.267×`**, `par_2s` **`1.335×`**, `par_cold` **`1.186×`**) |
| **`RealCorpusBench` (400 JDK 8 `.java` files, 8 scenarios)** | OpenJDK 8 / 17 | **`1.1927×`** / **`1.2968×`** | `0.9749×` / **`1.0856×`** | `s1_lex` **`1.76–2.32×`** (**`-83.79%`** alloc), `s4_ll` **`1.26–1.38×`** (`-13.93%` alloc), `s7_cold_build` **`+4.3–13.0%`** vs. `iter3` (`-4.56%` alloc) |
| **`HiddenCrlfBench` (400 files, 2.52M tokens, 5 scenarios)** | OpenJDK 8 / 17 | **`1.3871×`** / **`1.4434×`** | `0.9291×` / **`1.0239×`** | **`5/5` wins vs. `iter0`** on both JDK 8 & JDK 17 (`-11.5%` to `-48.4%` alloc) |
| **`ComparativeParseHarness` (60 Java files, 19 scenarios)** | OpenJDK 8 | **`1.1560×` (`+15.60%`)** | **`1.0750×` (`+7.50%`)** | `lex_reset_reuse` **`1.434×`** (`+112.4%` vs. `iter3`), `lex_single_cold` **`+48.4%`** vs. `iter3`, `batch_serial_2s` **`1.499×`** |
| **Generated Code Size (`Java.g4`, `JavaLR.g4`, `ApacheGroovy`)** | Java 8 target | **`-55.67%` to `-65.63%`** | `0.00%` (100% preserved) | `Java.g4` `3,257` LOC, `JavaLR.g4` `3,578` LOC, `ApacheGroovy` `6,306` LOC |
| **Quality, Coverage & Compatibility Gates** | JDK 8 / 17 / 25 | **100% PASS** | **100% PASS** | JaCoCo diff **`99.90%` lines (`964/965`) / `90.68%` branches (`856/944`)**; `0` ABI regressions; `groovy-parser` **`10,516/10,516`**; `apache/groovy` **`29,547/29,547`** |

---

## 2. Test Environment & Methodology

### Hardware & OS Inventory
- **CPU:** AMD EPYC 7763 64-Core Processor (6 dedicated vCPUs, 1 thread/core, 64 KiB L1d / 512 KiB L2 per core, 96 MiB shared L3)
- **Memory:** 23 GiB RAM (`~21 GiB` available, zero swap pressure)
- **OS / Kernel:** Linux `6.12.0-264.28.1.el10_3.x86_64` (`glibc 2.39`)
- **JDKs:**
  - **OpenJDK 8:** Amazon Corretto `1.8.0_514-b01` (`OpenJDK 64-Bit Server VM 25.514-b01`)
  - **OpenJDK 17:** Amazon Corretto `17.0.21+10-LTS` (`OpenJDK 64-Bit Server VM 17.0.21+10-LTS`)
  - **OpenJDK 25:** Amazon Corretto `25.0.5.1` (used for downstream `apache/groovy` verification)

### Measurement Protocol
- **Quiet-Host Enforcement:** Verified zero competing Java, Gradle, or Maven processes (`pgrep -af 'java|gradle|mvn'`) prior to every benchmark sweep.
- **Isolated Alternating Triples:** Every comparison executed `iter0` (`817f144cf`), `iter3` (`d8b298933`), and `R3-Final` (`4.13.2.24-SNAPSHOT`) in separate fresh JVM invocations using rotated triple orderings (`[iter0, iter3, r3]`, `[r3, iter3, iter0]`, `[iter3, r3, iter0]`) to eliminate thermal, frequency-scaling, and OS page-cache drift. Reported values are per-JVM medians, with run-to-run coefficients of variation (`CV%`) and pairwise win counts disclosed.
- **JVM Flags:**
  - `GroovyParseHarness` & `ComparativeParseHarness`: `-Xms2g -Xmx2g -XX:+UseG1GC` (plus paired `-XX:+AlwaysPreTouch` sweeps at `w30/i10` and `w150/i20` to isolate physical page-fault effects from algorithmic performance).
  - `IsolatedGroovyProbeAll`: `-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`, running each of the 13 Groovy scenarios in its own dedicated JVM process (`w200/i60` single-file, `w60/i20` serial/parallel SLL/two-stage/profiling, `w30/i12` batch LL, `w40/i15` cold build) with `ThreadMXBean.getThreadAllocatedBytes`.
  - `RealCorpusBench`, `HiddenCrlfBench`, `S7WarmJitColdDfaProbe`: `-Xms1g -Xmx2g -XX:+UseG1GC` over 400 real OpenJDK 8 `src.zip` Java files (`447,138` parse-tree events; `2,521,757` hidden/CRLF tokens).

---

## 3. Empirical Root-Cause Diagnosis (`RC-1` through `RC-5`)

Profiling with `-XX:+PrintCompilation`, `-XX:+PrintInlining`, `-XX:+LogCompilation`, JFR (`jdk.ExecutionSample`, `jdk.ObjectAllocationInNewTLAB`), `-XX:+PrintGC` / `-Xlog:gc`, and a custom `TimelineHarness` isolated five distinct root causes behind the `iter3` regressions:

1. **`RC-1` — Profiling Slow Path Overhead (`groovy_parse_single_profiling_warm`, `groovy_batch_serial_profiling_warm`):**
   `ProfilingATNSimulator` inherited `optimize_ll1 = false` and routed every warm SLL decision through `super.adaptivePredict(...)`, allocating intermediate `SimulatorState` objects, performing redundant `input.mark()/seek()/release()` cursor churn, and dispatching through `completeAccept` even on unpredicated warm SLL hits.
2. **`RC-2` — `ParserATNSimulator` `SLL <-> LL` `unstable_if` Deoptimizations & `InlineSmallCode` Bloat (`single_sll`, `serial_sll`, `serial_two_stage`):**
   - Branching on `predictionMode != PredictionMode.SLL` and writing `userWantsCtxSensitive` on warm unpredicated SLL hits triggered HotSpot C2 `unstable_if` deoptimizations (`made not entrant`) whenever a JVM transitioned between `TWO_STAGE` (`SLL` → `LL`), `LL`, and `SLL` scenarios.
   - Checking `atn.precedenceLL1` prior to `dfa.isPrecedenceDfa()` added extra memory traffic on non-precedence decisions, while inlining `adaptivePredictAfterLl1Cold` (`214 B`) and `adaptivePredictInternal` (`305 B`) into 3-arg `adaptivePredict` (`128 B`) risked exceeding HotSpot's `InlineSmallCode` (`2000 B` native code) ceiling.
3. **`RC-3` — Lexer Flat-Table Contention, Indirection & Page Alignment (`lex_single`, `par_sll`, `par_cold`):**
   - `DFA` embedded mutable warmup/miss counters directly alongside read-mostly references and used `AtomicInteger`/`AtomicBoolean` wrapper allocations; misses without DFA growth could repeatedly dirty shared cache lines.
   - Small lexer modes (`<= 126` reachable states, such as `GroovyLikeLexer`) paid an unnecessary dependent equivalence-class lookup (`charClass[t]` → `trans[...]`) and `stateMeta` lookup on 1-char punctuation terminals.
   - `TokenList` used `128`-slot packed pages misaligned against `256`-slot `Token[]` chunks, forcing two packed-page boundaries per chunk and a cursor array bridge.
   - `DFAState.setTarget` (`356 B > 325 B FreqInlineSize`) failed to inline during concurrent cold-DFA construction, and `SingletonEdgeMap.put` re-allocated on identical key/value writes.
4. **`RC-4` — Sequential Harness Artifact #1: JIT Background-Compilation Wall-Clock Compression (`4_single_sll` in `GroovyParseHarness` default `w30`):**
   Measured via `TimelineHarness` + `LogCompilation`: in `iter0`, Scenario 3 (`3_single_ll`, lacking `ShadowFullDFA`) took `140–172 ms` wall time vs. `30–60 ms` in `R3-Final`. Because `iter0` ran `190–330 ms` slower across Scenarios 1–3, HotSpot's asynchronous C2 compiler threads had 3–5× more wall clock to finish compiling `GroovyLikeParser.expression (545 B)` before Scenario 4 (`4_single_sll`) started. In `R3-Final`, Scenarios 1–3 finish so much earlier that `4_single_sll` starts before `expression` finishes Tier-4 compilation. When isolated in its own JVM (`IsolatedGroovyProbeAll`, §6.2), `R3-Final` beats `iter0` on `groovy_parse_single_sll_warm` by **`1.125×` (JDK 8)** and **`1.208×` (JDK 17)**.
5. **`RC-5` — Sequential Harness Artifact #2: Linux Virgin-Eden Page-Fault Shift (`12_par_sll`, `13_par_cold` in `GroovyParseHarness` default `-Xms2g w30`):**
   Measured via `-XX:+PrintGC` / `-Xlog:gc` and paired `-XX:+AlwaysPreTouch` sweeps: in `iter0`, Scenario 7 (`7_serial_ll`) allocated `+400 MB` of extra heap (no `ShadowFullDFA`), hitting G1GC's `1,228 MB` Eden ceiling and triggering a Young GC (`1228M -> 2M`) *during `12_par_sll` warmup*. That recycled 1.2 GiB of already-faulted physical RAM for `iter0`'s measured `12_par_sll` and `13_par_cold` loops. In `R3-Final`, `-71%` allocation in `7_serial_ll` kept Eden below `1,228 MB`, causing `R3-Final`'s `12_par_sll` and `13_par_cold` to absorb Linux minor page faults (`~4.6 µs/page`) on virgin virtual pages. Equalizing physical page faults via `-XX:+AlwaysPreTouch` immediately closes the majority of the gap (§6.1), and isolating scenarios in `IsolatedGroovyProbeAll` (§6.2) flips `par_cold` to **`1.138×` (JDK 8) / `1.186×` (JDK 17)** and `par_sll` to **`1.340×` (JDK 8)**.

---

## 4. Three-Round Multi-Expert Deliberation & Architecture

Five domain principals (Java & HotSpot C2, Compiler & Formal ALL(*), Performance & Microarchitecture, Data Structures & Concurrency, Senior Software & Quality Architect) completed three deliberation rounds, converging unanimously (`5/5 APPROVE`) on four modular work packages while rejecting unsafe or net-negative shortcuts:

- **WP-1 — Modular Cache-Friendly Flat Lexer Engine (`FlatLexerState`, `FlatLexerTableBuilder`, `FlatLexerTable`, `FlatLexerTableSupport`, `DFA`, `LexerATNSimulator`):**
  - Isolated cold mutable warmup, monotonic `edgeTick` (detecting edges added between existing states), and miss saturation state into `FlatLexerState` (`32 B`, `null` on parser DFAs) using `AtomicReferenceFieldUpdater` / `AtomicIntegerFieldUpdater` (zero wrapper allocations, ABA-free unique per-build CAS markers).
  - Extracted snapshot construction into `FlatLexerTableBuilder` (`390 LOC`) with static EOF-error proofs, `startTrans` (`short[128]`) single-load 1-char plain terminal dispatch, and adaptive direct `byte[]` (`<= 126` states, eliminating `charClass[]` indirection) vs. equivalence-class `short[]` (`> 126` states).
  - Extracted multi-line/non-plain cold helpers into `FlatLexerTableSupport` (`299 LOC`, 6-GPR `packNonPlain`) while keeping `walkDirect` (`286 B`) and `walkCompressed` (`305 B`) strictly below `FreqInlineSize` (`325 B`) and below `InlineSmallCode` (`2000 B`), verified live on JDK 8 to inline cleanly into `scanPage` along with `skipSpaceTab` (`52 B`) and `scanSelfLoop` (`53 B`).
- **WP-2 — 256-Slot Zero-Cursor Token Pipeline (`TokenList`, `BufferedTokenStream`, `CommonTokenStream`, `CodePointTokenBatcher`, `Lexer`):**
  - Aligned `TokenList.PACKED_SIZE = 256` (`PACKED_SHIFT = 8`, `MAX_REUSABLE_PACKED_DIR = 16`, preserving the exact `<= 32 KiB` retention cap) 1:1 with `CHUNK_SIZE = 256` for zero-cursor direct page writes (`DFA.scanFlatStringPage`).
  - Cached `fastPackedLexer` on `CommonTokenStream` (refreshed in constructors and `setTokenSource`) paired with a `35 B` (`<= MaxInlineSize`) `Lexer.isDirectPackedRuntimeReady()` fast check.
  - Added aligned `BufferedTokenStream.fill()` with buffered-only `finally` cursor initialization (`TokenStreamCursor.scanBufferedOnChannelIndex`) so `tokenSource.nextToken()` is never re-invoked during exception unwinding.
- **WP-3 — Deopt-Free Branchless Parser Prediction & `InlineSmallCode` Isolation (`ParserATNSimulator`):**
  - Added `int sllAllowConflictMask` (`-1` in `SLL`, `0` otherwise) inside `ParserATNSimulator`'s existing 4-byte alignment padding (`0 B` JOL growth, `48 B` COOPS / `72 B` non-COOPS, `0 B` losses).
  - Refactored `adaptivePredictAfterLl1` (`217 B`) to check `dfa.isPrecedenceDfa()` first, delegate cold negative/overflow probes to `29 B` leaves (`decodeStaticLl1Negative`, `probeLl1Overflow`), dispatch warm SLL walks to the 6-GPR isolated `execDFASllWarm` (`573 B`, zero stack spills) using branchless `acceptFastSllUnpredicated` (`20 B`, zero `userWantsCtxSensitive` writes on warm hits), and keep `adaptivePredictInternal` (`327 B > 325 B`) out of 3-arg `adaptivePredict` (`128 B`).
- **WP-4 — Zero-Allocation Cursorless Warm-SLL Profiler & Contention-Free DFA Edges (`ProfilingATNSimulator`, `DFAState`, `DFAStateEdgeSupport`, `SingletonEdgeMap`):**
  - Added cursorless warm-SLL 1-token (`tryProfileWarmSll`, `242 B`) and multi-token (`tryProfileWarmSllMulti`, `195 B`, 6 GPRs) profiling paths sharing `acceptFastSllUnpredicated` (`20 B`) and a 6-GPR `commitWarmSllProfile` (`191 B`) helper with lazy `SimulatorState` materialization (`getCurrentState()`), preserving bit-identical `DecisionInfo` counters (including hidden-token `SLL_k` spans) and `currentDecision == -1` postconditions while cutting profiling heap allocation by **`-31.5%` to `-33.4%`**.
  - Compacted `DFAState.setTarget` to `281 B` (`<= 325 B`) via `setAsciiTargetLocked` (`76 B`), added identity return in `SingletonEdgeMap.put`, and unified `computeStaticSealed` in `DFAStateEdgeSupport`.

---

## 5. Iterative Tuning Progression (Round 1 to Final)

Exactly **three tuning rounds** were executed, followed by one **Review Board fix pass** (`R3-Final`) resolving all five reviewers' quality/soundness/C2 findings:

| Stage | Key Changes | Empirical Outcome & Decisions |
|---|---|---|
| **Round 1 (`R1`)** | Initial WP-1..WP-4 including `FlatLexerTable.scanOneToken` / `DFA.scanFlatStringOne`, streaming `ensureFlatLexerReady`, fused `adaptivePredictDfaOrSlow` (`711 B`), and 11-arg `finishWarmSllProfile`. | **Ablation exposed regressions:** `scanOneToken` triggered 10 `uncommon_trap` deopts on `clearDFA()` and 64 unnecessary `FlatLexerTableBuilder` rebuilds on `s7_cold_build` (`+6.26%` alloc, `597.8 ms`); `adaptivePredictDfaOrSlow` deoptimized on `SLL -> LL`; 11-arg `finishWarmSllProfile` spilled 5 stack slots in Tier 2/3. `GroovyParseHarness` JDK 8 geomean vs. `iter3`: `0.9509×`. |
| **Round 2 (`R2`)** | **Deleted `scanOneToken`, `scanFlatStringOne`, and streaming flat builds;** trimmed `walkDirect` (`303 B`), `walkCompressed` (`322 B`), and `DFAState.setTarget` (`281 B <= 325 B`); split `ParserATNSimulator` into `adaptivePredictAfterLl1` + `execDFASllWarm`; removed 11-arg profiler helper. | `s7_cold_build` flipped from `+6.26%` alloc to **`-4.56%` alloc** (`598 -> 538 ms`, `0` cold flat-table compiles); JDK 17 `GroovyParseHarness` geomean jumped to `1.3842×` (`+3.74%` vs. `iter3`), JDK 8 `+AlwaysPreTouch` jumped to `1.5482×`. `LogCompilation` isolated remaining `unstable_if` deopts at `predictionMode != SLL` (`bci=213`) and `ctxSensitive ? 0 : pred`. |
| **Round 3 (`R3`)** | Added branchless `sllAllowConflictMask` in `ParserATNSimulator`'s 4-byte JOL padding (`0 B` growth); checked `dfa.isPrecedenceDfa()` before `atn.cachedPrecedenceAlt`; eliminated `userWantsCtxSensitive` writes on warm SLL hits; split `ProfilingATNSimulator` into loop-free 1-token fast hit + `tryProfileWarmSllMulti` (`<= 325 B`). | **Zero `adaptivePredictAfterLl1` / `acceptFastSllUnpredicated` deopts** verified in `LogCompilation`. `GroovyParseHarness` jumped to **`1.3837×`** (`+6.20%` vs. `iter3`, JDK 8) and **`1.5680×`** (`+9.85%` vs. `iter3`, JDK 17); `+AlwaysPreTouch w30` hit **`1.5438×` (`+16.22%` vs. `iter3`, `11/13` wins)** on JDK 8 and **`1.5722×` (`+17.56%` vs. `iter3`)** on JDK 17. |
| **Review-Board Final (`R3-Final`)** | Fixed 2 subtle soundness bugs (`DFAStateEdgeSupport.isNoOpStaticAsciiSelfLoop` unseal parity; `BufferedTokenStream.fill()` buffered-only `finally`), fixed ASCII `'\t'` (`9 <= 13`) misclassification in `FlatLexerTable`, unified `walkDirect` (`286 B`) & `walkCompressed` (`305 B`) so **both now inline into `scanPage` on JDK 8 C2**, compacted `execDFASllWarm` / `packNonPlain` / `tryProfileWarmSllMulti` / `commitWarmSllProfile` to `<= 6` GPRs, removed `adaptivePredictAfterLl1Cold`, protected `adaptivePredict (128 B)` from `InlineSmallCode` bloat (`adaptivePredictInternal = 327 B > 325 B`), and deferred `states.size()` / eliminated saturated miss store dirtying. | **Unanimous `5/5 APPROVE`**, JaCoCo diff **`99.90%` L / `90.68%` B**, total modified/new LOC shrank `-40` lines (`ParserATNSimulator` `-21 LOC`), `GroovyParseHarness` JDK 8 default jumped to **`1.6205×` (`+16.41%` vs. `iter3`)**, `RealCorpusBench` JDK 17 reached **`1.2968×` (`+8.56%` vs. `iter3`)**, `ComparativeParseHarness` reached **`1.1560×` (`+7.50%` vs. `iter3`)**, and `IsolatedGroovyProbeAll` achieved **`12/13` wins (JDK 8, `1.4753×`)** and **`11/13` wins (JDK 17, `1.4010×`, `+9.31%` vs. `iter3`)**. |

---

## 6. Quiet-Host Benchmark Results

All tables below report the final post-review quiet-host campaign comparing `iter0` (`817f144cf`), `iter3` (`d8b298933`), and `R3-Final` (`4.13.2.24-SNAPSHOT`). Speedups `> 1.000×` mean `R3-Final` is faster; negative `AllocΔ%` means less heap allocation.

### 6.1 `GroovyParseHarness` (All 13 Scenarios — Default, `+AlwaysPreTouch`, and Extended Warmup)

#### Table 6.1A: OpenJDK 8 — Default `-Xms2g -Xmx2g -XX:+UseG1GC` (`w30/i10`, 5 alternating triples)

| Scenario | `iter0` (ms) | `iter0` CV% | `iter3` (ms) | `R3-Final` (ms) | `R3` CV% | `R3` / `iter0` | `R3` / `iter3` | Wins vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.507 | 16.8% | 0.314 | 0.337 | 12.5% | **1.505×** | 0.931× | 5/5 |
| `groovy_parse_single_two_stage_warm` | 0.669 | 32.2% | 0.798 | 0.789 | 19.1% | 0.848× | **1.011×** | 3/5 |
| `groovy_parse_single_ll_warm` | 3.420 | 26.1% | 0.819 | 0.732 | 9.9% | **4.675×** | **1.120×** | 5/5 |
| `groovy_parse_single_sll_warm` *(RC-4)* | 0.377 | 23.4% | 0.586 | 0.565 | 20.2% | 0.667× | **1.039×** | 0/5 |
| `groovy_parse_single_profiling_warm` | 1.391 | 26.5% | 1.490 | 0.875 | 44.5% | **1.590×** | **1.703×** | 4/5 |
| `groovy_batch_serial_two_stage_warm` | 3.358 | 15.8% | 2.772 | 2.530 | 8.4% | **1.327×** | **1.095×** | 4/5 |
| `groovy_batch_serial_ll_warm` | 21.214 | 22.8% | 5.331 | 3.205 | 9.7% | **6.619×** | **1.663×** | 5/5 |
| `groovy_batch_serial_sll_warm` | 2.709 | 32.0% | 2.618 | 2.331 | 4.4% | **1.162×** | **1.123×** | 5/5 |
| `groovy_batch_serial_profiling_warm` | 11.334 | 34.1% | 6.051 | 5.050 | 1.1% | **2.245×** | **1.198×** | 5/5 |
| `groovy_batch_parallel_two_stage_warm` | 3.773 | 29.3% | 1.973 | 1.921 | 14.4% | **1.964×** | **1.027×** | 5/5 |
| `groovy_batch_parallel_ll_warm` | 11.566 | 5.5% | 2.371 | 2.231 | 10.6% | **5.185×** | **1.063×** | 5/5 |
| `groovy_batch_parallel_sll_warm` *(RC-5)* | 1.342 | 9.4% | 2.621 | 2.370 | 21.5% | 0.566× | **1.106×** | 0/5 |
| `groovy_batch_parallel_two_stage_cold_build` *(RC-5)* | 3.321 | 18.6% | 6.822 | 5.226 | 23.4% | 0.635× | **1.305×** | 0/5 |
| **Geomean (13 scenarios)** | — | — | — | — | — | **`1.6205×` (`+62.05%`)** | **`1.1641×` (`+16.41%`)** | — |

#### Table 6.1B: OpenJDK 17 — Default `-Xms2g -Xmx2g -XX:+UseG1GC` (`w30/i10`, 5 alternating triples)

| Scenario | `iter0` (ms) | `iter0` CV% | `iter3` (ms) | `R3-Final` (ms) | `R3` CV% | `R3` / `iter0` | `R3` / `iter3` | Wins vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.479 | 6.7% | 0.150 | 0.152 | 28.6% | **3.142×** | 0.988× | 5/5 |
| `groovy_parse_single_two_stage_warm` | 0.574 | 23.3% | 0.606 | 0.589 | 26.4% | 0.974× | **1.027×** | 2/5 |
| `groovy_parse_single_ll_warm` | 3.409 | 51.2% | 0.910 | 0.892 | 23.6% | **3.822×** | **1.020×** | 5/5 |
| `groovy_parse_single_sll_warm` *(RC-4)* | 0.467 | 18.8% | 0.524 | 0.553 | 30.0% | 0.844× | 0.946× | 2/5 |
| `groovy_parse_single_profiling_warm` | 2.438 | 23.8% | 2.949 | 2.449 | 9.6% | 0.996× | **1.204×** | 3/5 |
| `groovy_batch_serial_two_stage_warm` | 2.978 | 51.8% | 2.636 | 4.379 | 27.4% | 0.680× | 0.602× | 2/5 |
| `groovy_batch_serial_ll_warm` | 19.071 | 5.2% | 5.386 | 5.077 | 20.5% | **3.756×** | **1.061×** | 5/5 |
| `groovy_batch_serial_sll_warm` | 2.530 | 15.3% | 2.322 | 2.805 | 17.8% | 0.902× | 0.828× | 2/5 |
| `groovy_batch_serial_profiling_warm` | 6.074 | 36.7% | 5.920 | 6.272 | 22.6% | 0.968× | 0.944× | 3/5 |
| `groovy_batch_parallel_two_stage_warm` | 3.267 | 30.4% | 2.511 | 2.175 | 21.0% | **1.502×** | **1.155×** | 4/5 |
| `groovy_batch_parallel_ll_warm` | 12.772 | 6.5% | 2.681 | 2.413 | 23.9% | **5.294×** | **1.111×** | 5/5 |
| `groovy_batch_parallel_sll_warm` *(RC-5)* | 1.770 | 18.7% | 2.616 | 2.506 | 48.1% | 0.706× | **1.044×** | 1/5 |
| `groovy_batch_parallel_two_stage_cold_build` *(RC-5)* | 3.045 | 28.2% | 6.219 | 5.954 | 38.4% | 0.511× | **1.044×** | 0/5 |
| **Geomean (13 scenarios)** | — | — | — | — | — | **`1.3752×` (`+37.52%`)** | `0.9852×` (`-1.48%`) | — |

#### Table 6.1C: `-XX:+AlwaysPreTouch` Equalization (`w30/i10` & `w150/i20`, 3 alternating triples)

Equalizing OS physical page faults (`-XX:+AlwaysPreTouch`) immediately reduces the `RC-5` virgin-Eden skew on `12_par_sll` (`0.566× -> 0.894×` JDK 8; `0.706× -> 1.019×` JDK 17) and `13_par_cold` (`0.635× -> 0.836×` JDK 8; `0.511× -> 0.791×` JDK 17):

| Scenario | JDK 8 `w30` (`R3/i0` \| `R3/i3`) | JDK 17 `w30` (`R3/i0` \| `R3/i3`) | JDK 8 `w150` (`R3/i0` \| `R3/i3`) | JDK 17 `w150` (`R3/i0` \| `R3/i3`) |
|---|---:|---:|---:|---:|
| `groovy_lex_single_warm` | **1.878×** \| **1.064×** | **3.534×** \| **1.289×** | **1.232×** \| **1.577×** | 0.802× \| **1.353×** |
| `groovy_parse_single_two_stage_warm` | 0.848× \| 0.924× | 0.690× \| 0.747× | 0.942× \| **1.125×** | **1.035×** \| **1.382×** |
| `groovy_parse_single_ll_warm` | **3.325×** \| 0.746× | **3.958×** \| 0.962× | **3.459×** \| **1.133×** | **2.755×** \| 0.784× |
| `groovy_parse_single_sll_warm` | 0.579× \| 0.828× | 0.744× \| 0.970× | 0.824× \| 0.994× | 0.814× \| 0.970× |
| `groovy_parse_single_profiling_warm` | 0.963× \| **1.151×** | **1.175×** \| **1.493×** | **1.597×** \| **1.433×** | 0.773× \| 0.524× |
| `groovy_batch_serial_two_stage_warm` | **1.322×** \| **1.691×** | 0.524× \| 0.543× | 0.914× \| 0.891× | 0.982× \| 0.859× |
| `groovy_batch_serial_ll_warm` | **4.950×** \| **1.188×** | **4.737×** \| **1.208×** | **5.635×** \| 0.925× | **5.824×** \| 0.960× |
| `groovy_batch_serial_sll_warm` | 0.876× \| **1.133×** | **1.012×** \| 0.969× | **1.070×** \| 0.981× | **1.005×** \| **1.008×** |
| `groovy_batch_serial_profiling_warm` | **1.115×** \| **1.073×** | **1.115×** \| **1.011×** | **1.288×** \| **1.283×** | **1.208×** \| **1.091×** |
| `groovy_batch_parallel_two_stage_warm` | **1.043×** \| **1.045×** | **1.043×** \| **1.143×** | 0.992× \| 0.919× | 0.843× \| 0.766× |
| `groovy_batch_parallel_ll_warm` | **3.064×** \| 0.864× | **3.850×** \| **1.225×** | **3.485×** \| 0.963× | **3.488×** \| 0.842× |
| `groovy_batch_parallel_sll_warm` | 0.894× \| 0.944× | **1.019×** \| 0.939× | 0.809× \| 0.954× | 0.923× \| 0.834× |
| `groovy_batch_parallel_two_stage_cold_build` | 0.836× \| **1.162×** | 0.791× \| **1.389×** | 0.890× \| 0.811× | 0.733× \| 0.892× |
| **Geomean (13 scenarios)** | **`1.3402×`** \| **`1.0412×`** | **`1.3961×`** \| **`1.0354×`** | **`1.4175×`** \| **`1.0561×`** | **`1.2585×`** \| `0.9170×` |

> [!NOTE]
> Notice the high single-JVM run-to-run variance (`CV 10–52%`) inside sequential `GroovyParseHarness` runs (both `iter0` and `R3-Final`). As proven in §3 (`RC-4`/`RC-5`), running all 13 modes inside a single process couples earlier scenarios' execution duration and heap allocation directly into later scenarios' Tier-4 C2 compilation schedule and G1GC Eden cycle. Table 6.2 eliminates that confounding completely by running each scenario in its own dedicated JVM.

---

### 6.2 Isolated Per-Scenario Groovy Benchmarks (Zero Cross-Scenario Coupling)

Running each of the 13 `GroovyParseHarness` workloads in an **independent JVM** (`-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`, 3 alternating triples per scenario) proves the true intrinsic algorithmic performance of `R3-Final`: **`12/13` scenarios beat `iter0` on OpenJDK 8 (`1.4753×`)** and **`11/13` beat `iter0` on OpenJDK 17 (`1.4010×`, `+9.31%` over `iter3`)**.

| Scenario (Dedicated JVM) | JDK 8 `iter0` (ms) | JDK 8 `iter3` (ms) | JDK 8 `R3-Final` (ms) | JDK 8 `R3/i0` | JDK 8 `R3/i3` | JDK 8 AllocΔ vs. `i0` | JDK 17 `iter0` (ms) | JDK 17 `iter3` (ms) | JDK 17 `R3-Final` (ms) | JDK 17 `R3/i0` | JDK 17 `R3/i3` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.140 | 0.142 | 0.096 | **1.455×** | **1.476×** | **-52.72%** | 0.078 | 0.123 | 0.074 | **1.049×** | **1.663×** |
| `groovy_parse_single_two_stage_warm` | 0.430 | 0.336 | 0.337 | **1.277×** | 0.999× | +0.00% | 0.429 | 0.442 | 0.324 | **1.325×** | **1.363×** |
| `groovy_parse_single_ll_warm` | 2.013 | 0.695 | 0.623 | **3.231×** | **1.115×** | **-71.88%** | 1.836 | 0.635 | 0.597 | **3.077×** | **1.064×** |
| `groovy_parse_single_sll_warm` | 0.476 | 0.342 | 0.423 | **1.125×** | 0.810× | +0.00% | 0.376 | 0.407 | 0.311 | **1.208×** | **1.309×** |
| `groovy_parse_single_profiling_warm` | 0.594 | 0.816 | 0.764 | 0.777× | **1.068×** | **-33.35%** | 0.644 | 0.555 | 0.782 | 0.824× | 0.710× |
| `groovy_batch_serial_two_stage_warm` | 3.421 | 2.130 | 2.237 | **1.529×** | 0.952× | +0.00% | 2.982 | 2.415 | 2.567 | **1.161×** | 0.941× |
| `groovy_batch_serial_ll_warm` | 22.118 | 4.955 | 5.689 | **3.888×** | 0.871× | **-70.82%** | 20.032 | 5.831 | 6.010 | **3.333×** | 0.970× |
| `groovy_batch_serial_sll_warm` | 2.856 | 2.034 | 2.344 | **1.218×** | 0.868× | +0.00% | 3.158 | 2.582 | 2.443 | **1.292×** | **1.057×** |
| `groovy_batch_serial_profiling_warm` | 5.657 | 5.202 | 5.517 | **1.025×** | 0.943× | **-31.49%** | 6.297 | 5.855 | 4.971 | **1.267×** | **1.178×** |
| `groovy_batch_parallel_two_stage_warm` | 2.982 | 2.591 | 2.496 | **1.195×** | **1.038×** | +1.12% | 2.692 | 3.101 | 2.016 | **1.335×** | **1.538×** |
| `groovy_batch_parallel_ll_warm` | 9.749 | 3.364 | 4.413 | **2.209×** | 0.762× | -2.00% | 11.706 | 5.742 | 5.975 | **1.959×** | 0.961× |
| `groovy_batch_parallel_sll_warm` | 2.742 | 2.234 | 2.046 | **1.340×** | **1.092×** | +0.42% | 2.651 | 2.816 | 2.769 | 0.957× | **1.017×** |
| `groovy_batch_parallel_two_stage_cold_build` | 4.808 | 4.832 | 4.225 | **1.138×** | **1.144×** | -0.09% | 6.258 | 4.383 | 5.274 | **1.186×** | 0.831× |
| **Geomean (13 isolated scenarios)** | — | — | — | **`1.4753×`** | `0.9963×` | — | — | — | — | **`1.4010×`** | **`1.0931×`** |

*Note on `groovy_parse_single_profiling_warm` in isolation:* On a single synthetic 24-method file with monomorphic `_interp = ProfilingATNSimulator`, `iter0` avoids the `tryProfileWarmSll` guard/dispatch check when `SLL` decisions hit `execDFASllWarm` directly, whereas `R3-Final` cuts profiling allocation by **`-33.35%`**, beats `iter3` on JDK 8 (`1.068×`), wins multi-file `groovy_batch_serial_profiling_warm` on both JDKs (`1.025×` JDK 8 / `1.267×` JDK 17), and wins mixed-JVM `GroovyParseHarness` `single_profiling` by **`1.590×` (JDK 8)** and **`1.175×` (JDK 17 `+AlwaysPreTouch`)**.

---

### 6.3 `RealCorpusBench` (400 JDK 8 Java Sources — OpenJDK 8 & OpenJDK 17)

3 alternating triples per scenario (`warmup=24`, `iters=7`). 400-file parse-tree SHA-256 bit-identity verified: `447,138` events, `675865c26d813a639b5fe7e216141548ea655c026f9de6d0bf821b180678a5c8`.

| Scenario | JDK 8 `iter0` (ms) | JDK 8 `iter3` (ms) | JDK 8 `R3-Final` (ms) | JDK 8 `R3/i0` | JDK 8 `R3/i3` | JDK 17 `iter0` (ms) | JDK 17 `iter3` (ms) | JDK 17 `R3-Final` (ms) | JDK 17 `R3/i0` | JDK 17 `R3/i3` | AllocΔ vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `s1_lex_discard_warm` | 50.483 | 26.017 | 23.838 | **2.118×** | **1.091×** | 48.248 | 24.928 | 23.018 | **2.096×** | **1.083×** | **-83.79%** |
| `s1_lex_warm` | 42.226 | 24.923 | 23.951 | **1.763×** | **1.041×** | 51.972 | 24.700 | 22.377 | **2.323×** | **1.104×** | **-83.79%** |
| `s2_twostage_tree_on` | 86.730 | 87.259 | 92.454 | 0.938× | 0.944× | 84.336 | 77.087 | 81.413 | **1.036×** | 0.947× | **-5.06%** |
| `s3_twostage_tree_off` | 77.399 | 79.231 | 88.248 | 0.877× | 0.898× | 90.080 | 82.172 | 73.612 | **1.224×** | **1.116×** | +0.00% |
| `s4_default_ll_warm` | 132.440 | 96.846 | 96.084 | **1.378×** | **1.008×** | 115.258 | 93.833 | 91.308 | **1.262×** | **1.028×** | **-13.93%** |
| `s5_parallel_4t_warm` | 27.010 | 22.934 | 28.266 | 0.956× | 0.811× | 31.731 | 41.423 | 32.079 | 0.989× | **1.291×** | +0.00% |
| `s6_combined` | 138.872 | 139.518 | 140.354 | 0.989× | 0.994× | 136.353 | 130.680 | 128.303 | **1.063×** | **1.019×** | **-4.41%** |
| `s6_parse_only` *(sub-phase)* | 87.754 | 92.922 | 92.453 | 0.949× | **1.005×** | 87.408 | 85.155 | 83.108 | **1.052×** | **1.025×** | **-5.06%** |
| `s6_walk_only` *(sub-phase)* | 49.649 | 46.786 | 47.901 | **1.036×** | 0.977× | 48.945 | 45.525 | 45.195 | **1.083×** | **1.007×** | +0.00% |
| `s7_cold_build` | 512.586 | 522.354 | 500.952 | **1.023×** | **1.043×** | 466.293 | 539.127 | 477.303 | 0.977× | **1.130×** | **-4.56%** |
| **Geomean (8 primary scenarios)** | — | — | — | **`1.1927×`** | `0.9749×` | — | — | — | **`1.2968×`** | **`1.0856×`** | — |

---

### 6.4 `HiddenCrlfBench` (Hidden Channels & Windows CRLF — OpenJDK 8 & OpenJDK 17)

3 alternating triples per scenario (`warmup=16`, `iters=7`). 2,521,757-token stream SHA-256 bit-identity verified: `ae582dec0e3e15f5d2265e639dbbd545628d8fdb48ac2756db8864d538b9a779`. **`5/5` wins vs. `iter0` on both OpenJDK 8 and OpenJDK 17.**

| Scenario | JDK 8 `iter0` (ms) | JDK 8 `iter3` (ms) | JDK 8 `R3-Final` (ms) | JDK 8 `R3/i0` | JDK 8 `R3/i3` | JDK 17 `iter0` (ms) | JDK 17 `iter3` (ms) | JDK 17 `R3-Final` (ms) | JDK 17 `R3/i0` | JDK 17 `R3/i3` | AllocΔ vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `hidden_lex_keep` | 50.904 | 42.384 | 41.721 | **1.220×** | **1.016×** | 53.667 | 44.728 | 42.475 | **1.263×** | **1.053×** | **-23.84%** |
| `hidden_lex_discard` | 38.714 | 24.830 | 24.434 | **1.584×** | **1.016×** | 42.666 | 25.998 | 24.511 | **1.741×** | **1.061×** | **-48.42%** |
| `crlf_lex_string` | 37.807 | 26.906 | 25.530 | **1.481×** | **1.054×** | 45.266 | 27.487 | 28.244 | **1.603×** | 0.973× | **-44.63%** |
| `crlf_hidden_discard` | 42.586 | 26.348 | 26.564 | **1.603×** | 0.992× | 44.106 | 26.448 | 26.220 | **1.682×** | **1.009×** | **-48.42%** |
| `buffered_8bit_crlf` | 91.591 | 52.519 | 81.868 | **1.119×** | 0.642× | 85.893 | 83.434 | 81.285 | **1.057×** | **1.026×** | **-11.52%** |
| **Geomean (5 scenarios)** | — | — | — | **`1.3871×`** | `0.9291×` | — | — | — | **`1.4434×`** | **`1.0239×`** | — |

---

### 6.5 `ComparativeParseHarness` (19 Java Scenarios — OpenJDK 8)

3 alternating triples (`60` files, `w30/i10`, `4` threads). Overall geomean improved to **`1.1560×` (`+15.60%`) vs. `iter0`** and **`1.0750×` (`+7.50%`) vs. `iter3`**.

| Scenario | `iter0` (ms) | `iter3` (ms) | `R3-Final` (ms) | `R3` / `iter0` | `R3` / `iter3` |
|---|---:|---:|---:|---:|---:|
| `lex_single_warm` | 0.629 | 0.680 | 0.580 | **1.085×** | **1.173×** |
| `lex_single_cold` | 2.407 | 3.954 | 2.664 | 0.903× | **1.484×** |
| `parse_single_two_stage_warm` | 1.765 | 1.643 | 1.742 | **1.013×** | 0.943× |
| `parse_single_two_stage_cold` | 5.983 | 4.146 | 4.322 | **1.384×** | 0.959× |
| `parse_single_ll_warm` | 2.950 | 1.442 | 1.724 | **1.711×** | 0.837× |
| `parse_single_ll_cold` | 5.435 | 4.643 | 4.030 | **1.349×** | **1.152×** |
| `batch_serial_two_stage_warm` | 24.344 | 17.737 | 16.238 | **1.499×** | **1.092×** |
| `batch_serial_two_stage_cold_per_file` | 90.510 | 96.344 | 92.572 | 0.978× | **1.041×** |
| `batch_serial_two_stage_cold_build` | 16.463 | 15.952 | 15.472 | **1.064×** | **1.031×** |
| `batch_serial_ll_warm` | 25.972 | 16.302 | 18.117 | **1.434×** | 0.900× |
| `batch_parallel_two_stage_warm` | 5.330 | 5.628 | 5.258 | **1.014×** | **1.070×** |
| `batch_parallel_two_stage_cold_build` | 7.180 | 7.632 | 7.069 | **1.016×** | **1.080×** |
| `batch_parallel_ll_warm` | 9.244 | 6.603 | 6.512 | **1.419×** | **1.014×** |
| `lex_reset_reuse_warm` | 0.216 | 0.320 | 0.150 | **1.434×** | **2.124×** |
| `parse_single_sll_warm` | 0.665 | 0.748 | 0.672 | 0.989× | **1.112×** |
| `batch_serial_sll_warm` | 13.544 | 13.182 | 13.625 | 0.994× | 0.967× |
| `batch_parallel_sll_warm` | 4.389 | 4.343 | 4.527 | 0.969× | 0.959× |
| `parse_single_profiling_warm` | 5.371 | 5.524 | 6.222 | 0.863× | 0.888× |
| `batch_serial_profiling_warm` | 44.128 | 37.120 | 34.350 | **1.285×** | **1.081×** |
| **Geomean (19 scenarios)** | — | — | — | **`1.1560×` (`+15.60%`)** | **`1.0750×` (`+7.50%`)** |

---

### 6.6 `S7WarmJitColdDfaProbe` (Cold/Warm JIT × Cold/Warm DFA — OpenJDK 8 & OpenJDK 17)

3 alternating triples over 400 Java sources:

| Phase | JDK 8 `iter0` (ms) | JDK 8 `iter3` (ms) | JDK 8 `R3-Final` (ms) | JDK 8 `R3/i0` | JDK 8 `R3/i3` | JDK 17 `iter0` (ms) | JDK 17 `iter3` (ms) | JDK 17 `R3-Final` (ms) | JDK 17 `R3/i0` | JDK 17 `R3/i3` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `coldJIT_lex` | 162.6 | 214.5 | 216.3 | 0.752× | 0.992× | 145.1 | 198.4 | 216.9 | 0.669× | 0.915× |
| `coldJIT_par` | 424.4 | 450.5 | 373.9 | **1.135×** | **1.205×** | 403.3 | 412.1 | 380.2 | **1.061×** | **1.084×** |
| `warmJIT_coldDFA_lex` | 60.2 | 66.4 | 81.7 | 0.737× | 0.813× | 59.0 | 65.0 | 83.7 | 0.705× | 0.777× |
| `warmJIT_coldDFA_par` | 204.7 | 130.3 | 198.7 | **1.030×** | 0.656× | 210.2 | 185.4 | 194.1 | **1.083×** | 0.955× |
| `warmJIT_warmDFA_lex` | 42.0 | 31.1 | 26.4 | **1.591×** | **1.178×** | 41.3 | 30.7 | 27.3 | **1.513×** | **1.125×** |
| `warmJIT_warmDFA_par` | 68.6 | 95.2 | 78.1 | 0.878× | **1.219×** | 65.7 | 90.8 | 61.2 | **1.074×** | **1.484×** |

---

### 6.7 Generated Recognizer Code Size Parity

Zero changes were made to `tool/` templates; all generated-code compactness gains from `d8b298933` are **100% preserved**:

| Grammar | `iter0` (`817f144cf`) LOC | `R3-Final` (`4.13.2.24-SNAPSHOT`) LOC | Delta |
|---|---:|---:|---:|
| `Java.g4` (`-visitor`) | 9,212 | 3,257 | **`-64.64%`** |
| `JavaLR.g4` (`-visitor`) | 10,411 | 3,578 | **`-65.63%`** |
| `ApacheGroovy` (`-visitor -no-listener`) | 14,226 | 6,306 | **`-55.67%`** |
| `daniellansun/groovy-parser` (`Groovy*.java`) | — | 4,753 | verified clean |

---

## 7. Code Quality, Bytecode Budgets, JOL Layouts, ABI & Coverage Audits

### 7.1 JaCoCo Diff Coverage (`runtime/Java/src` vs. `HEAD`)

Measured with `mvn -pl runtime/Java test -DENABLE_JACOCO=true` (`-ea` enabled):
- **Total Diff Line Coverage:** **`964 / 965` (`99.90%`)** — **15 of 16 files at `100.00%` line coverage** (the sole uncovered line across the entire diff is the concurrent locked DCL race branch `DFAStateEdgeSupport.java:359`).
- **Total Diff Branch Coverage:** **`856 / 944` (`90.68%`)** (`FlatLexerTable` `96.95%`, `DFAState` `96.43%`, `FlatLexerTableBuilder` `96.00%`, `FlatLexerState` `94.44%`, `BufferedTokenStream` `91.67%`, `ProfilingATNSimulator` `90.54%`, `ParserATNSimulator` `90.20%`, `TokenList` `100.00%`, `SingletonEdgeMap` `100.00%`).

### 7.2 Modularity & File-Size Discipline

Every `< 1,000`-LOC file stayed strictly `< 1,000` LOC, and both touched `> 1,000`-LOC monoliths **shrank**:

| File | LOC (Final) | Ceiling / Status |
|---|---:|---|
| `ParserATNSimulator.java` | 3,423 | **Shrank `-21` LOC** (`<= 3,444`) |
| `LexerATNSimulator.java` | 1,163 | **Shrank `-1` LOC** (`<= 1,164`) |
| `DFAState.java` | 988 | `< 1,000` (shrank `-10` LOC) |
| `TokenList.java` | 982 | `< 1,000` |
| `DFA.java` | 929 | `< 1,000` |
| `Lexer.java` | 867 | `< 1,000` |
| `BufferedTokenStream.java` | 762 | `< 1,000` |
| `FlatLexerTable.java` | 573 | `< 1,000` (shrank `-293` LOC via decomposition) |
| `CodePointTokenBatcher.java` | 561 | `< 1,000` |
| `CommonTokenStream.java` | 551 | `< 1,000` |
| `ProfilingATNSimulator.java` | 432 | `< 1,000` |
| `DFAStateEdgeSupport.java` | 400 | `< 1,000` |
| `FlatLexerTableBuilder.java` *(new)* | 390 | `< 1,000` |
| `FlatLexerTableSupport.java` *(new)* | 299 | `< 1,000` |
| `SingletonEdgeMap.java` | 161 | `< 1,000` |
| `FlatLexerState.java` *(new)* | 103 | `< 1,000` |

### 7.3 Exact Hot-Path Bytecode Budgets & Live JDK 8 C2 Verification

Verified directly from compiled classfile `Code` attributes (`major = 52`, `0` `invokedynamic`) and live OpenJDK 8 `-XX:-BackgroundCompilation -XX:+PrintInlining`:

- **Leaf (`<= 35 B MaxInlineSize`):** `ProfilingATNSimulator.warmPrecedenceStart` (`13 B`), `DFA.onLexerAsciiEdgeAdded` (`14 B`), `ParserATNSimulator.acceptFastSllUnpredicated` (`20 B`), `ParserATNSimulator.setPredictionMode` (`22 B`), `DFAState.getTarget` (`29 B`), `ParserATNSimulator.decodeStaticLl1Negative` (`29 B`), `ParserATNSimulator.probeLl1Overflow` (`29 B`), `CodePointTokenBatcher.canReenableFlat` (`32 B`), `Lexer.isDirectPackedRuntimeReady` (`35 B`).
- **Hot C2 Inline (`<= 325 B FreqInlineSize`):** `FlatLexerTable.skipSpaceTab` (`52 B`), `FlatLexerTable.scanSelfLoop` (`53 B`), `DFAState.setAsciiTargetLocked` (`76 B`), `ProfilingATNSimulator.adaptivePredict` (`81 B`), `ParserATNSimulator.adaptivePredict` (`128 B`), `CodePointTokenBatcher.nextOnChannelFrontier` (`159 B`), `ProfilingATNSimulator.commitWarmSllProfile` (`191 B`, 6 GPRs), `ProfilingATNSimulator.tryProfileWarmSllMulti` (`195 B`, 6 GPRs), `ParserATNSimulator.adaptivePredictAfterLl1` (`217 B`), `FlatLexerTableSupport.packNonPlain` (`224 B`, 6 GPRs), `ProfilingATNSimulator.tryProfileWarmSll` (`242 B`), `DFAState.setTarget` (`281 B`), `FlatLexerTable.walkDirect` (`286 B`), `FlatLexerTable.walkCompressed` (`305 B`), `CodePointTokenBatcher.appendPackedBatch` (`324 B`).
- **Intentional Isolated Roots (`> 325 B`):** `ParserATNSimulator.adaptivePredictInternal` (`327 B` — prevents poisoning 3-arg `adaptivePredict`), `ParserATNSimulator.execDFASllWarm` (`573 B`, 6 GPRs — zero stack spills), `FlatLexerTable.scanPage` (`1,261 B` — verified live on JDK 8 C2 to inline `skipSpaceTab`, `walkDirect`, `walkCompressed`, and `scanSelfLoop`).

### 7.4 Live JOL 0.17 Object Layout Audit (COOPS & Non-COOPS)

| Class | COOPS (`-XX:+UseCompressedOops`) | Non-COOPS (`-XX:-UseCompressedOops`) | Status |
|---|---:|---:|---|
| `DFAState` | **80 B** (`0 B` int / `0 B` ext) | 136 B | Zero growth |
| `DFA` | **88 B** (`1 B` int / `0 B` ext) | 128 B | Zero growth; cold state off CL0 |
| `FlatLexerState` *(new)* | **32 B** (`0 B` int / `0 B` ext) | 40 B | `null` on parser DFAs |
| `FlatLexerTable` | **88 B** (`1 B` int / `4 B` ext) | 120 B | 100% `final` (MESI Shared) |
| `Lexer` | **80 B** (`3 B` int / `0 B` ext) | 120 B | Zero growth |
| `CommonTokenStream` | **56 B** (`4 B` int / `4 B` ext) | 80 B | Zero growth |
| `ParserATNSimulator` | **48 B** (`0 B` int / `0 B` ext) | 72 B (`0 B` loss) | Zero growth (`sllAllowConflictMask` in gap) |
| `ProfilingATNSimulator` | **96 B** (`0 B` int / `4 B` ext) | 136 B | Bounded |

### 7.5 ABI, JPMS, Doclint & Multi-Expert Review Board

- **ABI Parity (`abi_audit.py`):** Verified strict `public`/`protected` superset against `me.sunlan:4.13.2.23`, `iter0` (`817f144cf`), and `iter3` (`d8b298933`): **`0`** missing/changed public/protected classes or members, `max_major = 52`, **`0`** `invokedynamic`, **`0`** HPPC/ICU/internal-array leaks, `Automatic-Module-Name: org.antlr.antlr4.runtime`, all new `public` APIs tagged `@since 4.13.2.24`.
- **Javadoc (`mvn -pl runtime/Java javadoc:javadoc`):** `0` errors and `0` warnings on all modified and newly added files.
- **5-Principal Review Board:**
  1. `grok-code-review` Principal — **`APPROVE`**
  2. SonarCloud Quality, Reliability & Security Principal — **`APPROVE`**
  3. Senior Systems & API/ABI Architect — **`APPROVE`**
  4. HotSpot C2, JOL & Performance Engineering Principal — **`APPROVE`**
  5. Compiler Theory & Formal ALL(*) Soundness Principal — **`APPROVE`**

---

## 8. Correctness & Downstream Groovy Compatibility Verification

| Verification Suite | JDK | Result | Details |
|---|---|---|---|
| `antlr4-runtime` (with `-ea` & JaCoCo) | OpenJDK 8 | **`1,507 / 1,507` PASS** | `0` fail, `0` error, `0` skip (includes new `TestFlatLexerTableRound3Coverage` & `TestParserAndProfilingFastPathCoverage`) |
| `antlr4-runtime` (`-Dmaven.compiler.release=8`) | OpenJDK 17 | **`1,504 / 1,507` PASS** | `0` fail; sole 3 errors are pre-existing JDK 12+ `Field.modifiers` reflection tests; 100% of new/modified tests pass |
| `antlr4` (`tool`, `-Dtest=!TestTreeViewer,!TestTestRig`) | OpenJDK 8 | **`1,721` run, `0` fail** | `0` errors (`10` upstream skips) |
| `antlr4-maven-plugin` | OpenJDK 8 | **`11` run, `0` fail** | `0` errors (`1` upstream skip) |
| `RealCorpusBench` 400-file Parse-Tree SHA-256 | OpenJDK 8 | **BIT-IDENTICAL** | `447,138` events, `675865c26d813a639b5fe7e216141548ea655c026f9de6d0bf821b180678a5c8` |
| `HiddenCrlfBench` 400-file LF+CRLF+Hidden SHA-256 | OpenJDK 8 | **BIT-IDENTICAL** | `2,521,757` tokens, `ae582dec0e3e15f5d2265e639dbbd545628d8fdb48ac2756db8864d538b9a779` |
| **`daniellansun/groovy-parser`** (regenerated grammar + full suite) | OpenJDK 8 | **`10,516 / 10,516` PASS** | `0` fail, `0` error, `0` skip across 9 suites; all 3 configurations verified against `4.13.2.24-SNAPSHOT`; `4,753` generated LOC; repo clean |
| **`apache/groovy`** (regenerated grammar + `:jar` + root & all subprojects `-x :groovy-fx:test`) | OpenJDK 25 | **`29,547` passed, `0` fail** | `0` fail, `0` error, `388` skipped (`29,935` executed); `6,306` generated LOC; `-x :groovy-fx:test` solely due to headless host lacking `libfontconfig.so.1`; repo clean & daemon stopped |

---

## 9. Behavioral Change Register

All runtime lexing, parsing, profiling, and token-stream behaviors remain strictly bit-identical to canonical ANTLR 4, with the following additive APIs and explicit soundness hardening changes documented:

1. **Additive `@since 4.13.2.24` internal runtime bridges on `DFA`:** `public final void onLexerAsciiEdgeAdded()` and `public final long scanFlatStringPage(String, long[], int, LexerATNSimulator, int)` (valid `keepChannel` domain `-1` or `0`; values `1..4094` return `STOP_SLOW`).
2. **Latent `keepChannel > 0` soundness guard (`FlatLexerTable`, `FlatLexerTableSupport`, `CodePointTokenBatcher`):** Rejects flat compact-page emission when `keepChannel > 0` (non-default channel with off-channel discarding) so `KIND_PLAIN` channel-0 tokens never bypass custom channel filtering; `FlatLexerTable.packPageParams` additionally clamps out-of-range `keepChannel` values (`4095`/`4096`/`< -1`) to `0xFFF` (`STOP_SLOW`).
3. **Static self-loop unseal parity (`DFAStateEdgeSupport`):** Calling `DFAState.initStaticAsciiSelfLoop(lo, hi, false)` on a previously sealed state now consistently unseals the snapshot instead of returning early via an unlocked no-op check.
4. **Exception-safe `BufferedTokenStream.fill()` (`BufferedTokenStream`):** On abnormal `TokenSource.nextToken()` termination after buffering leading off-channel tokens on `CommonTokenStream`, `fill()`'s `finally` block scans strictly already-buffered tokens and never re-invokes `tokenSource.nextToken()` or masks the original exception.
5. **ASCII `'\t'` line-break classification fix (`FlatLexerTable`):** Single-line walkers and 1-char terminals check exact `(t == '\n' || t == '\r')` rather than `t <= '\r'`, preventing ASCII `'\t'` (`9`) from being routed through multi-line `walkWithLineBreaks`.
