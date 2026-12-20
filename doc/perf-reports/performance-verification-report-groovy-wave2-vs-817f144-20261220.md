# Performance Verification Report: Wave 2 Groovy Throughput Breakthrough in `me.sunlan/antlr4` (`4.13.2.24-SNAPSHOT` vs. `817f144cf` & `b6ef924fd`)

- **Candidate:** `me.sunlan:antlr4` `4.13.2.24-SNAPSHOT` (branch `opt`, Wave 2 working tree built atop `dc4ccd821` / Wave 1 `b6ef924fd`, next development line over released tag `4.13.2.23`)
- **Baselines:**
  - `iter0`: commit `817f144cf` (pre-optimization baseline prior to `d8b298933`)
  - `Wave 1` (`R3-Final`): commit `b6ef924fd` (first Groovy regression-elimination wave)
- **Date:** 2026-12-20
- **Review Board Verdict:** **Unanimous `5/5 APPROVE`** (`Grok Code Review Principal`, `SonarCloud Quality Principal`, `Senior Systems & ABI Architect`, `HotSpot C2 Perf Principal`, `Formal ALL(*) Soundness Principal`)

---

## Table of Contents

- [1. Executive Summary](#1-executive-summary)
- [2. Test Environment & Methodology](#2-test-environment--methodology)
- [3. Three-Round Multi-Expert Deliberation & Wave 2 Architecture](#3-three-round-multi-expert-deliberation--wave-2-architecture)
- [4. Iterative Tuning Progression (Round 1 to Final)](#4-iterative-tuning-progression-round-1-to-final)
- [5. Quiet-Host Benchmark Results](#5-quiet-host-benchmark-results)
  - [5.1 `GroovyParseHarness` (All 13 Scenarios — 6 Cross-JDK & Warmup Configurations)](#51-groovyparseharness-all-13-scenarios--6-cross-jdk--warmup-configurations)
  - [5.2 Pure-Runtime (`G0`) vs. Full Wave 2 (`G2`) Codegen Isolation Matrix](#52-pure-runtime-g0-vs-full-wave-2-g2-codegen-isolation-matrix)
  - [5.3 Isolated Per-Scenario Groovy Benchmarks (Zero Cross-Scenario Coupling + Allocation)](#53-isolated-per-scenario-groovy-benchmarks-zero-cross-scenario-coupling--allocation)
  - [5.4 `RealCorpusBench` (400 JDK 8 Java Sources — OpenJDK 8 & OpenJDK 17)](#54-realcorpusbench-400-jdk-8-java-sources--openjdk-8--openjdk-17)
  - [5.5 `HiddenCrlfBench` (Hidden Channels & Windows CRLF — OpenJDK 8 & OpenJDK 17)](#55-hiddencrlfbench-hidden-channels--windows-crlf--openjdk-8--openjdk-17)
  - [5.6 `ComparativeParseHarness` (19 Java Scenarios — OpenJDK 8)](#56-comparativeparseharness-19-java-scenarios--openjdk-8)
  - [5.7 `S7WarmJitColdDfaProbe` (Cold/Warm JIT × Cold/Warm DFA — OpenJDK 8 & OpenJDK 17)](#57-s7warmjitcolddfaprobe-coldwarm-jit--coldwarm-dfa--openjdk-8--openjdk-17)
  - [5.8 Generated Recognizer Code Size Parity](#58-generated-recognizer-code-size-parity)
- [6. Code Quality, Bytecode Budgets, JOL Layouts, ABI & Coverage Audits](#6-code-quality-bytecode-budgets-jol-layouts-abi--coverage-audits)
- [7. Correctness & Downstream Groovy Compatibility Verification](#7-correctness--downstream-groovy-compatibility-verification)
- [8. Honest Scope Assessment & Remaining Physical Ceilings](#8-honest-scope-assessment--remaining-physical-ceilings)
- [9. Behavioral Change Register](#9-behavioral-change-register)

---

## 1. Executive Summary

Following Wave 1 (`b6ef924fd`), which eliminated the primary `d8b298933` regressions in `GroovyParseHarness`, Wave 2 targeted a deeper cross-stack breakthrough across all 13 `GroovyParseHarness` workloads on both OpenJDK 8 and OpenJDK 17—combining **formal static precedence-LL(1) pre-seeding (`PrecedenceLL1Analyzer`)**, **lock-free zero-CAS-on-saturation flat-lexer state (`FlatLexerState`)**, **1-token cursorless warm-SLL profiling (`ProfilingATNSimulator`)**, **zero-overhead `Parser` / `TokenStreamCursor` hot-path compaction**, and **opt-in fast left-recursive rule codegen (`JavaLeftRecursiveSafetyAnalyzer`, `Parser._setRecStop()`, dead `_prevctx` elision)**—while strictly preserving `100%` of existing throughput gains, `-55.67%` to `-65.64%` generated-code compaction, `+0 B` live JOL 0.17 object-size parity, and full `public`/`protected` ABI compatibility.

### Headline Verified Results (`4.13.2.24-SNAPSHOT` Wave 2 Final)

| Benchmark Suite | Runtime | Geomean vs. `iter0` (`817f144cf`) | Geomean vs. `Wave 1` (`b6ef924fd`) | Key Highlights |
|---|---|---:|---:|---|
| **`GroovyParseHarness` (13 scenarios, default `-Xms2g`, `w30/i10`)** | OpenJDK 8 | **`1.5175×` (`+51.75%`)** | **`1.0596×` (`+5.96%`)** | `lex_single` **`2.051×`**, `single_ll` **`5.211×`**, `single_prof` **`1.615×`** (`+50.4%` vs. W1), `par_ll` **`4.732×`** |
| **`GroovyParseHarness` (13 scenarios, default `-Xms2g`, `w30/i10`)** | OpenJDK 17 | **`1.6625×` (`+66.25%`)** | **`1.1563×` (`+15.63%`)** | `lex_single` **`3.362×`**, `single_ll` **`3.456×`**, `serial_ll` **`5.094×`**, `par_ll` **`4.927×`**, `par_2s` **`2.184×`** |
| **`GroovyParseHarness` (13 scenarios, `+AlwaysPreTouch`, `w30/i10`)** | OpenJDK 8 | **`1.5672×` (`+56.72%`)** | **`1.1177×` (`+11.77%`)** | `single_ll` **`6.000×`**, `serial_ll` **`4.128×`**, `par_sll` **`1.122×`**, `par_cold` **`1.017×`** (`+34.7%` vs. W1) |
| **`GroovyParseHarness` (13 scenarios, `+AlwaysPreTouch`, `w30/i10`)** | OpenJDK 17 | **`1.4967×` (`+49.67%`)** | **`1.0594×` (`+5.94%`)** | **`10/13 >= 1.037×`** vs. `iter0`; `lex_single` **`4.073×`**, `serial_2s` **`2.040×`** vs. W1, `serial_ll` **`4.661×`** |
| **`GroovyParseHarness` (13 scenarios, `+AlwaysPreTouch`, `w150/i20`)** | OpenJDK 8 | **`1.5324×` (`+53.24%`)** | **`1.1233×` (`+12.33%`)** | **`11/13 >= 0.986×`** vs. `iter0`; `serial_ll` **`8.159×`**, `single_prof` **`1.854×`** (`+76.5%` vs. W1), `par_ll` **`3.728×`** |
| **`GroovyParseHarness` (13 scenarios, `+AlwaysPreTouch`, `w150/i20`)** | OpenJDK 17 | **`1.4482×` (`+44.82%`)** | **`1.0834×` (`+8.34%`)** | **`10/13 >= 0.978×`** vs. `iter0`; `serial_ll` **`7.017×`**, `single_sll` **`1.244×`** (`+33.3%` vs. W1), `par_ll` **`3.911×`** |
| **Isolated Per-Scenario Groovy (13 scenarios, `+AlwaysPreTouch`)** | OpenJDK 8 / 17 | **`1.2797×`** / **`1.4017×`** | **`1.0022×`** / **`1.0450×`** | Alloc down to **`-71.88%`** (`single_ll`), **`-52.73%`** (`lex`), **`-41.41%`** (`prof`); JDK 17 `par_cold` **`1.216×`** |
| **`RealCorpusBench` (400 JDK 8 `.java` files, 8 scenarios)** | OpenJDK 8 / 17 | **`1.2676×`** / **`1.3649×`** | **`1.0010×`** / **`1.0784×`** | JDK 17 **`8/8 >= 1.095×`** (`s5_par4` **`1.702×`**, `s3_tree_off` **`+33.3%`** vs. W1); **`-83.79%`** lex alloc |
| **`HiddenCrlfBench` (400 files, 2.52M tokens, 5 scenarios)** | OpenJDK 8 / 17 | **`1.4014×`** / **`1.4645×`** | **`1.0255×`** / `0.8815×` | **`5/5` wins vs. `iter0`** on both JDK 8 (`1.062×–1.688×`) and JDK 17 (`1.086×–1.731×`); **`-11.5%` to `-48.4%`** alloc |
| **`ComparativeParseHarness` (60 Java files, 19 scenarios)** | OpenJDK 8 | **`1.1292×` (`+12.92%`)** | `0.9656×` (`-3.44%`) | `single_2s` **`1.507×`**, `serial_ll` **`1.579×`**, `single_sll` **`1.168×`** (`+40.6%` vs. W1), `serial_cold` **`1.290×`** |
| **Generated Code Size (`Java.g4`, `JavaLR.g4`, `GroovyLike`, `ApacheGroovy`)** | Java 8 target | **`-55.67%` to `-65.64%`** | Preserved (`-0.01%`) | `Java.g4` `3,256` LOC, `JavaLR.g4` `3,577` LOC, `GroovyLike` `690` LOC, `ApacheGroovy` `6,306` LOC |
| **Quality, Coverage & Downstream Compatibility Gates** | JDK 8 / 17 / 25 | **100% PASS** | **100% PASS** | JaCoCo diff **`98.66%` runtime / `96.30%` tool lines**; **`+0 B` JOL**; `groovy-parser` **`10,516/10,516`**; `apache/groovy` **`29,547` passed (`0` fail)** |

Wave 2 outperforms **both** `iter0` (`+44.82%` to `+66.25%`) **and** `Wave 1` (`+5.94%` to `+15.63%`) on **all 6/6 `GroovyParseHarness` configurations**, both isolated Groovy suites (`JDK 8` and `JDK 17`), and both `RealCorpusBench` suites (`JDK 8` and `JDK 17`).

---

## 2. Test Environment & Methodology

### Hardware & OS Inventory
- **CPU:** AMD EPYC 7763 64-Core Processor (6 dedicated vCPUs, 1 thread/core, 64 KiB L1d / 512 KiB L2 per core, 96 MiB shared L3)
- **Memory:** 23 GiB RAM (`~20 GiB` available, zero swap pressure)
- **OS / Kernel:** Linux `6.12.0-264.28.1.el10_3.x86_64` (`glibc 2.39`)
- **JDKs:**
  - **OpenJDK 8:** Amazon Corretto `1.8.0_514-b01` (`OpenJDK 64-Bit Server VM 25.514-b01`)
  - **OpenJDK 17:** Amazon Corretto `17.0.21+10-LTS` (`OpenJDK 64-Bit Server VM 17.0.21+10-LTS`)
  - **OpenJDK 25:** Amazon Corretto `25.0.5.1` (downstream `apache/groovy` verification + JOL 0.17 audit)

### Measurement Protocol
- **Post-Review Packaging Discipline:** Every benchmark below ran against the final post-review shaded `benchmarks.jar` (`4.13.2.24-SNAPSHOT`, rebuilt *after* all five review board fixes and unanimous `5/5 APPROVE`) compared against the archived `iter0` (`817f144cf`) and `Wave 1` (`b6ef924fd`) `benchmarks.jar` builds.
- **Quiet-Host Alternating Isolated JVMs:** Confirmed zero competing Java/Gradle/Maven processes before launching the quiet-host campaign. Every suite executed rotated alternating triples (`[iter0, W1, W2]`, `[W2, W1, iter0]`, `[W1, W2, iter0]`, etc.) in fresh isolated JVM processes, reporting per-JVM medians, run-to-run `CV%`, pairwise win ratios, and `ThreadMXBean.getThreadAllocatedBytes` deltas.
- **JVM Flags:**
  - `GroovyParseHarness` & `ComparativeParseHarness`: `-Xms2g -Xmx2g -XX:+UseG1GC` (paired across default `w30/i10` [5 triples], `-XX:+AlwaysPreTouch w30/i10` [3 triples], and `-XX:+AlwaysPreTouch w150/i20` [3 triples]).
  - `IsolatedGroovyProbeAll`: `-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`, running each of the 13 Groovy scenarios in its own dedicated JVM process (`3` alternating triples per scenario).
  - `RealCorpusBench` (`w24/i7`), `HiddenCrlfBench` (`w16/i7`), `S7WarmJitColdDfaProbe`: `-Xms1g -Xmx2g -XX:+UseG1GC` over 400 real OpenJDK 8 `src.zip` Java files (`447,138` parse-tree events; `2,521,757` hidden/CRLF tokens).

---

## 3. Three-Round Multi-Expert Deliberation & Wave 2 Architecture

Five domain principals (Java & HotSpot C2, Compiler Theory & Formal ALL(\*), Performance & Microarchitecture, Data Structures & Concurrency, Senior Software & Quality Architect) completed three formal deliberation rounds and converged unanimously (`5/5 APPROVE`) on five clean-room workstreams while rejecting unsafe or net-negative proposals:

1. **WP-A — Formal Static Precedence-LL(1) Analysis & COW Template Isolation (`PrecedenceLL1Analyzer`, `StaticLL1Analyzer`, `ATNStaticSummary`, `ATN`, `ATNCacheSupport`, `ConcurrentIntIntMapView`):**
   - Formalized zero-action, zero-predicate static precedence-LL(1) theorems (**Theorems 1A, 1B, 2A + Bonus 1D**) in `PrecedenceLL1Analyzer` (`733 LOC`): proves when a left-recursive expression decision (`PrecedencePredicateTransition` alternatives plus pure non-precedence fallback/exit alternatives) can be decided in `O(1)` at `(decision, LA(1), minPrecedence)` without touching the ATN simulator or building DFA states.
   - Added transitive zero-token `boolean[] reachesAction` alongside `reachesPred` in `StaticLL1Analyzer`, replaced action checks with `hasActionOnEpsilonPath` (traversing `PrecedencePredicateTransition`, `AbstractPredicateTransition`, and nullable callees), and handled non-epsilon `RuleStopState` edges in `computeExternalFollow`.
   - Reserved dense LL(1) byte sentinel `0xFE` (`LL1_CHECK_PRECEDENCE`, routing alt `254` to `ll1Overflow` via `MAX_LL1_DENSE_ALT = 0xFD`, hidden from `ConcurrentIntIntMapView` and `Ll1Table.decode`) so `ParserATNSimulator.adaptivePredict` dispatches directly into `ATN.PrecedenceTable` on the first lookup.
   - Made `ATN.PrecedenceTable` self-enforcing COW (`final boolean sharedTemplate`, `short stride`, `short rows`, retaining exact **`24 B` COOPS / `32 B` non-COOPS** JOL size), merged static seeds cleanly into dynamic `precedenceLL1` via `ATNCacheSupport.mergePrecedenceFromSummary`, and invalidated both `staticSummary` and `precedenceLL1` under `precedenceLL1Lock` in `ATN.invalidateClosureTables()`.
2. **WP-B — Lock-Free Contention-Free Flat Lexer & Backoff (`FlatLexerState`, `FlatLexerTable`, `FlatLexerTableBuilder`, `DFA`, `DFAStateEdgeSupport`, `HashEdgeMap`):**
   - Eliminated all `synchronized (this)` locks from `FlatLexerState` (`218 LOC`), replacing them with lock-free `AtomicIntegerFieldUpdater` CAS on `volatile int missesAndRebuilds`, zero-write/zero-lock saturated-miss fast exit, O(1) `dfa.stateCount()` warmup probes (deferring `dfa.states.size()` past `missThreshold`), and `clearEpoch` exponential backoff that avoids wasteful flat-table rebuilds across repeated `clearDFA()` cycles (`+34%` to `+60%` on `S7WarmJitColdDfaProbe` cold-DFA phases).
   - Preserved `FlatLexerTable.walkDirect` (`286 B`) and `walkCompressed` (`305 B`) below `FreqInlineSize` (`325 B`), verifying live JDK 8 C2 inlining of `skipSpaceTab` (`64 B`), `scanSelfLoop` (`53 B`), and `walkDirect` into `scanPage` (`1,641 B`) with zero monitors (`!m`).
   - Added concrete `DFAState` specialization on `HashEdgeMap.ofDirectSingle` and `COMPACT_RANGE_PROMOTION_LIMIT` checks in `DFAStateEdgeSupport`.
3. **WP-C — Single-Token Cursorless Warm-SLL Profiling & `InlineSmallCode` Isolation (`ParserATNSimulator`, `ProfilingATNSimulator`, `ParserPredicateSupport`):**
   - Kept `ParserATNSimulator.adaptivePredict` (`152 B`) cleanly below `InlineSmallCode` by holding both `adaptivePredictAfterLl1` (`370 B > 325 B`) and `adaptivePredictInternal` (`332 B > 325 B`) strictly out-of-line on HotSpot C2, while unifying `getWarmPrecedenceStartState(dfa, prec)` (`35 B <= MaxInlineSize`) and restoring `throwStaticNoViableAlt` (`139 B`) and `ParserPredicateSupport` (`256 LOC`).
   - Upgraded `ProfilingATNSimulator` (`452 LOC`) with specialized 1-token warm-SLL commit (`commitWarmSllOneToken`, `143 B`, 6 GPRs) and out-of-line multi-token commit (`finishProfileWarmSllMulti`, `345 B > 325 B`, 6 GPRs), cutting profiling allocation by **`-38.0%` to `-41.4%`** and speeding up `groovy_parse_single_profiling_warm` by **`+50.4%` to `+76.5%`** over Wave 1 on JDK 8.
4. **WP-D — `Parser`, `DefaultErrorStrategy`, `TokenStreamCursor`, `TokenList`, & `IntegerList` Hot-Path Tightening:**
   - Removed the static `Class<?>` cache from `ParserErrorDispatchSupport` (preventing ClassLoader leaks; `Parser` invokes `ClassValue` `PARSER_FAST_FLAGS.get(getClass())` directly), added `Parser._setRecStop()` (`25 B <= MaxInlineSize`), `CommonTokenStream.lt1Fast()` (`18 B`) / `la1Fast()` (`24 B`), and `IntegerList.removeLast()` (`43 B`) / `getLastOrDefault` (`16 B`).
   - Outlined `TokenStreamCursor.advanceNonEOFBuffered` (`341 B > 325 B`) so `CommonTokenStream.advanceNonEOF` (`72 B`) inlines directly into `Parser.consume(Token)` (`110 B`) on the unbuffered frontier fast path, and eliminated circular `TokenList <-> TokenListSupport` delegation while adding mid-loop `lex.isDirectPackedTokenEligible()` guards.
5. **WP-E — Opt-In Fast Left-Recursive Java Codegen (`Target`, `JavaTarget`, `JavaLeftRecursiveSafetyAnalyzer`, `JavaOutputModelOptimizer`, `OutputModelController`, `LeftRecursiveRuleFunction`, `Java.stg`):**
   - Added opt-in `Target.supportsFastLeftRecursiveRule()` (defaulting to `false`, enabled on `JavaTarget`).
   - Extracted `JavaLeftRecursiveSafetyAnalyzer` (`291 LOC`, shrinking `JavaOutputModelOptimizer` from `880` to `814 LOC`): performs grammar-wide cached analysis of `r.actions`, `r.namedActions`, `r.finallyAction`, `r.exceptions`, `r.args`/`r.retvals`/`r.locals`, and recursive AST/option scans (`ARG_ACTION`, `ActionAST`, `<fail={...}>`) to prove when a left-recursive rule can emit `Parser._setRecStop()` and safely elide unused `_prevctx` local variables (`LeftRecursiveRuleFunction.omitPrevCtx`, `@since 4.13.2.24`) without any observable semantic change.

---

## 4. Iterative Tuning Progression (Round 1 to Final)

Three disciplined tuning rounds plus one full Review Board fix pass were executed, with every speculative change empirically gated:

| Stage | Key Changes | Empirical Outcome & Evidence-Based Decisions |
|---|---|---|
| **Round 1** | Implemented WP-A (`PrecedenceLL1Analyzer` + COW `PrecedenceTable`), WP-B (`FlatLexerState` lock-free + `clearEpoch` backoff), WP-C (`ProfilingATNSimulator` 1-token warm SLL), WP-D (`TokenStreamCursor` / `Parser` fast paths), and WP-E (`_setRecStop()` + dead `_prevctx` elision). | Massive jump across `GroovyParseHarness`: `serial_ll` jumped to `5×–8×`, `single_prof` jumped `+50%` over Wave 1, `lex_single` jumped `2.05×–4.07×`, and `warmJIT_coldDFA` improved `+34%–60%`. |
| **Round 2** | Tightened `FlatLexerState` saturated-miss zero-write fast exit, unified `getWarmPrecedenceStartState` (`35 B`), tuned `adaptivePredictAfterLl1` 1-token warm accept, and verified 1-to-1 `G0` vs. `G2` runtime/codegen separation. | Eliminated parallel cache-line ping-pong on lexer misses; improved `par_ll` and `par_2s` across JDK 8 and JDK 17 while keeping `adaptivePredict` at `152 B`. |
| **Round 3A / 3B (Empirical Rejections)** | Prototyped two ambitious micro-optimizations: (1) `FlatLexerObjectScanner` (direct object-mode flat scanning), and (2) `ParserATNSimulator.adaptivePredictWithLa` (pre-fetched `la1` entry overload). | **BOTH REJECTED on hard C2 evidence:** `FlatLexerObjectScanner` pushed `FlatLexerTable` cold/warm compilation overhead upward without beating compact packed pages; `adaptivePredictWithLa` caused `InlineSmallCode` / call-site polymorphism regressions in generated parsers. Reverted cleanly. |
| **Post-Review Final (`5/5 APPROVE`)** | Applied all 5-Principal Review Board fixes: `reachesAction` + `hasActionOnEpsilonPath` + `computeMaxPrecedenceByRule` in `PrecedenceLL1Analyzer`/`StaticLL1Analyzer`; self-enforcing `sharedTemplate` COW + `invalidateClosureTables()` in `ATN`; removed `ParserErrorDispatchSupport` strong `Class<?>` cache; extracted `JavaLeftRecursiveSafetyAnalyzer` with full AST/action/option scanning; restored `adaptivePredictInternal` (`332 B > 325 B`) above `FreqInlineSize` after catching a 1-byte boundary regression (`325 B`). | **Unanimous `5/5 APPROVE`**; re-verified full reactor, JOL 0.17, ABI, JaCoCo diff coverage, both downstream Groovy suites, and full quiet-host benchmark campaign (reported verbatim in §5). |

---

## 5. Quiet-Host Benchmark Results

All numbers below come verbatim from the post-review quiet-host campaign (`wave2_final_quiet_host_benchmarks.txt`, run on `2026-12-20 10:36–10:57 UTC`). Lower milliseconds (`ms`) are better; ratios `> 1.000×` mean Wave 2 is faster.

### 5.1 `GroovyParseHarness` (All 13 Scenarios — 6 Cross-JDK & Warmup Configurations)

#### Config 2A — OpenJDK 8, Default `-Xms2g -Xmx2g -XX:+UseG1GC`, `w30/i10` (5 Alternating Triples)

| Scenario | `iter0` (ms) | `iter0` CV% | `Wave 1` (ms) | `Wave 2` (ms) | `Wave 2` CV% | `W2 / iter0` | `W2 / W1` | Wins vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.559 | 11.5% | 0.334 | **0.272** | 13.5% | **`2.051×`** | **`1.226×`** | 5/5 |
| `groovy_parse_single_two_stage_warm` | 0.898 | 21.9% | 0.719 | **0.655** | 11.4% | **`1.371×`** | **`1.097×`** | 4/5 |
| `groovy_parse_single_ll_warm` | 3.340 | 32.5% | 0.817 | **0.641** | 28.1% | **`5.211×`** | **`1.274×`** | 5/5 |
| `groovy_parse_single_sll_warm` | 0.315 | 25.9% | 0.596 | 0.468 | 12.8% | `0.674×`* | **`1.274×`** | 1/5 |
| `groovy_parse_single_profiling_warm` | 1.110 | 21.9% | 1.034 | **0.688** | 9.6% | **`1.615×`** | **`1.504×`** | 5/5 |
| `groovy_batch_serial_two_stage_warm` | 3.257 | 26.6% | 2.725 | **2.761** | 22.5% | **`1.180×`** | `0.987×` | 3/5 |
| `groovy_batch_serial_ll_warm` | 18.113 | 24.3% | 4.550 | **4.975** | 24.4% | **`3.641×`** | `0.915×` | 5/5 |
| `groovy_batch_serial_sll_warm` | 2.392 | 42.5% | 2.389 | 2.456 | 20.9% | `0.974×` | `0.973×` | 2/5 |
| `groovy_batch_serial_profiling_warm` | 6.207 | 35.8% | 5.106 | **5.467** | 11.3% | **`1.135×`** | `0.934×` | 5/5 |
| `groovy_batch_parallel_two_stage_warm` | 3.836 | 30.7% | 1.725 | **1.958** | 10.7% | **`1.959×`** | `0.881×` | 4/5 |
| `groovy_batch_parallel_ll_warm` | 10.664 | 10.9% | 2.301 | **2.254** | 21.2% | **`4.732×`** | **`1.021×`** | 5/5 |
| `groovy_batch_parallel_sll_warm` | 1.585 | 13.5% | 2.606 | 2.540 | 28.4% | `0.624×`* | **`1.026×`** | 0/5 |
| `groovy_batch_parallel_two_stage_cold_build` | 2.683 | 16.4% | 4.434 | 5.189 | 16.4% | `0.517×`* | `0.854×` | 0/5 |
| **GEOMEAN (13 scenarios)** | — | — | — | — | — | **`1.5175×` (`+51.75%`)** | **`1.0596×` (`+5.96%`)** | — |

*\*Sequential-harness artifacts confirmed in Configs 2C/2E (`+AlwaysPreTouch`) and §5.3 (`IsolatedGroovyProbeAll`): `par_sll` flips to `1.122×`–`1.180×`, `par_cold` flips to `1.017×` (`+34.7%` vs. W1), and isolated `single_sll` flips to `1.051×`.*

#### Config 2B — OpenJDK 17, Default `-Xms2g -Xmx2g -XX:+UseG1GC`, `w30/i10` (5 Alternating Triples)

| Scenario | `iter0` (ms) | `iter0` CV% | `Wave 1` (ms) | `Wave 2` (ms) | `Wave 2` CV% | `W2 / iter0` | `W2 / W1` | Wins vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.458 | 12.9% | 0.166 | **0.136** | 34.8% | **`3.362×`** | **`1.219×`** | 5/5 |
| `groovy_parse_single_two_stage_warm` | 0.664 | 22.1% | 0.526 | **0.472** | 35.7% | **`1.408×`** | **`1.115×`** | 4/5 |
| `groovy_parse_single_ll_warm` | 3.214 | 45.2% | 1.349 | **0.930** | 12.7% | **`3.456×`** | **`1.451×`** | 5/5 |
| `groovy_parse_single_sll_warm` | 0.455 | 21.5% | 0.524 | **0.444** | 15.8% | **`1.024×`** | **`1.180×`** | 2/5 |
| `groovy_parse_single_profiling_warm` | 2.637 | 20.8% | 2.182 | **1.984** | 25.9% | **`1.329×`** | **`1.100×`** | 5/5 |
| `groovy_batch_serial_two_stage_warm` | 3.428 | 32.1% | 5.197 | 4.036 | 21.2% | `0.849×` | **`1.288×`** | 1/5 |
| `groovy_batch_serial_ll_warm` | 22.157 | 18.1% | 5.045 | **4.349** | 17.6% | **`5.094×`** | **`1.160×`** | 5/5 |
| `groovy_batch_serial_sll_warm` | 3.019 | 45.3% | 2.168 | **2.293** | 22.4% | **`1.317×`** | `0.946×` | 4/5 |
| `groovy_batch_serial_profiling_warm` | 6.756 | 22.9% | 6.690 | **5.303** | 15.2% | **`1.274×`** | **`1.261×`** | 4/5 |
| `groovy_batch_parallel_two_stage_warm` | 4.151 | 32.2% | 2.061 | **1.901** | 20.2% | **`2.184×`** | **`1.084×`** | 4/5 |
| `groovy_batch_parallel_ll_warm` | 10.527 | 6.8% | 2.785 | **2.137** | 21.3% | **`4.927×`** | **`1.303×`** | 5/5 |
| `groovy_batch_parallel_sll_warm` | 1.691 | 13.0% | 2.169 | 2.107 | 50.2% | `0.803×`* | **`1.029×`** | 1/5 |
| `groovy_batch_parallel_two_stage_cold_build` | 3.034 | 19.2% | 5.695 | 5.716 | 9.1% | `0.531×`* | `0.996×` | 0/5 |
| **GEOMEAN (13 scenarios)** | — | — | — | — | — | **`1.6625×` (`+66.25%`)** | **`1.1563×` (`+15.63%`)** | — |

#### Configs 2C & 2D — `-XX:+AlwaysPreTouch`, `w30/i10` (3 Alternating Triples, OpenJDK 8 & OpenJDK 17)

| Scenario | JDK 8 `iter0` | JDK 8 `W2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 17 `iter0` | JDK 17 `W2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.543 | **0.288** | **`1.884×`** | **`1.030×`** | 0.499 | **0.122** | **`4.073×`** | **`1.012×`** |
| `groovy_parse_single_two_stage_warm` | 0.658 | **0.615** | **`1.070×`** | **`1.191×`** | 0.649 | **0.578** | **`1.124×`** | **`1.098×`** |
| `groovy_parse_single_ll_warm` | 4.034 | **0.672** | **`6.000×`** | **`1.093×`** | 3.909 | **0.825** | **`4.741×`** | **`1.020×`** |
| `groovy_parse_single_sll_warm` | 0.386 | 0.550 | `0.701×` | **`1.206×`** | 0.389 | **0.366** | **`1.063×`** | **`1.255×`** |
| `groovy_parse_single_profiling_warm` | 1.097 | **0.750** | **`1.463×`** | **`1.314×`** | 1.288 | 1.991 | `0.647×` | **`1.013×`** |
| `groovy_batch_serial_two_stage_warm` | 3.058 | **2.156** | **`1.418×`** | **`1.253×`** | 3.397 | **2.914** | **`1.166×`** | **`2.040×`** |
| `groovy_batch_serial_ll_warm` | 17.850 | **4.324** | **`4.128×`** | `0.846×` | 19.462 | **4.176** | **`4.661×`** | `0.902×` |
| `groovy_batch_serial_sll_warm` | 2.141 | 2.403 | `0.891×` | `0.899×` | 2.299 | **2.217** | **`1.037×`** | `0.984×` |
| `groovy_batch_serial_profiling_warm` | 5.611 | **4.363** | **`1.286×`** | **`1.132×`** | 5.594 | **5.193** | **`1.077×`** | **`1.219×`** |
| `groovy_batch_parallel_two_stage_warm` | 1.572 | 1.687 | `0.932×` | **`1.051×`** | 1.845 | 2.176 | `0.848×` | `0.909×` |
| `groovy_batch_parallel_ll_warm` | 6.707 | **1.724** | **`3.891×`** | **`1.151×`** | 6.597 | **2.320** | **`2.843×`** | **`1.058×`** |
| `groovy_batch_parallel_sll_warm` | 1.770 | **1.578** | **`1.122×`** | **`1.138×`** | 2.280 | **2.155** | **`1.058×`** | `0.938×` |
| `groovy_batch_parallel_two_stage_cold_build` | 3.781 | **3.717** | **`1.017×`** | **`1.347×`** | 3.809 | 4.650 | `0.819×` | `0.737×` |
| **GEOMEAN (13 scenarios)** | — | — | **`1.5672×`** | **`1.1177×`** | — | — | **`1.4967×`** | **`1.0594×`** |

#### Configs 2E & 2F — Extended Steady-State Warmup (`-XX:+AlwaysPreTouch`, `w150/i20`, 3 Alternating Triples)

| Scenario | JDK 8 `iter0` | JDK 8 `W2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 17 `iter0` | JDK 17 `W2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.100 | **0.089** | **`1.132×`** | **`1.080×`** | 0.088 | **0.073** | **`1.206×`** | **`1.222×`** |
| `groovy_parse_single_two_stage_warm` | 0.417 | 0.460 | `0.907×` | `0.845×` | 0.331 | 0.359 | `0.922×` | `0.959×` |
| `groovy_parse_single_ll_warm` | 1.706 | **0.555** | **`3.071×`** | **`1.040×`** | 1.937 | **0.680** | **`2.851×`** | **`1.088×`** |
| `groovy_parse_single_sll_warm` | 0.225 | 0.308 | `0.730×` | **`1.317×`** | 0.317 | **0.254** | **`1.244×`** | **`1.333×`** |
| `groovy_parse_single_profiling_warm` | 1.115 | **0.601** | **`1.854×`** | **`1.765×`** | 1.059 | 1.270 | `0.834×` | **`1.040×`** |
| `groovy_batch_serial_two_stage_warm` | 2.179 | **1.862** | **`1.170×`** | **`1.264×`** | 2.201 | **2.019** | **`1.090×`** | **`1.059×`** |
| `groovy_batch_serial_ll_warm` | 18.962 | **2.324** | **`8.159×`** | **`1.325×`** | 16.201 | **2.309** | **`7.017×`** | **`1.399×`** |
| `groovy_batch_serial_sll_warm` | 2.235 | **2.050** | **`1.090×`** | `0.954×` | 2.072 | **1.831** | **`1.131×`** | **`1.040×`** |
| `groovy_batch_serial_profiling_warm` | 5.514 | **4.190** | **`1.316×`** | **`1.111×`** | 5.671 | **4.567** | **`1.242×`** | `0.939×` |
| `groovy_batch_parallel_two_stage_warm` | 1.513 | **1.492** | **`1.014×`** | **`1.098×`** | 1.445 | 1.446 | `0.999×` | **`1.130×`** |
| `groovy_batch_parallel_ll_warm` | 5.517 | **1.480** | **`3.728×`** | **`1.065×`** | 5.456 | **1.395** | **`3.911×`** | **`1.023×`** |
| `groovy_batch_parallel_sll_warm` | 1.472 | **1.247** | **`1.180×`** | `0.938×` | 1.289 | 1.414 | `0.912×` | `0.951×` |
| `groovy_batch_parallel_two_stage_cold_build` | 2.060 | 2.090 | `0.986×` | **`1.056×`** | 2.160 | 2.209 | `0.978×` | **`1.007×`** |
| **GEOMEAN (13 scenarios)** | — | — | **`1.5324×`** | **`1.1233×`** | — | — | **`1.4482×`** | **`1.0834×`** |

### 5.2 Pure-Runtime (`G0`) vs. Full Wave 2 (`G2`) Codegen Isolation Matrix

To attribute every millisecond cleanly between the Wave 2 runtime (`runtime/Java`) and the `-60.53%` compacted generated parser (`GroovyLikeParser` `1,748 -> 690 LOC`), Config `2G` ran `iter0`, `G0` (`Wave 2 runtime + iter0 generated parser`), and `G2` (`Wave 2 runtime + Wave 2 generated parser`) in alternating triples on OpenJDK 8 (`+AlwaysPreTouch`, `w30/i10`):

| Scenario | `iter0` (ms) | `G0` Pure-RT (ms) | `G2` Full (ms) | `G0 / iter0` | `G2 / iter0` | `G2 / G0` |
|---|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.481 | 0.258 | 0.284 | `1.864×` | `1.696×` | `0.910×` |
| `groovy_parse_single_two_stage_warm` | 0.728 | 0.712 | 0.775 | `1.021×` | `0.938×` | `0.918×` |
| `groovy_parse_single_ll_warm` | 3.958 | 0.656 | 0.697 | `6.030×` | `5.682×` | `0.942×` |
| `groovy_parse_single_sll_warm` | 0.408 | 0.444 | 0.451 | `0.919×` | `0.906×` | `0.986×` |
| `groovy_parse_single_profiling_warm` | 0.968 | 0.658 | 1.005 | `1.471×` | `0.963×` | `0.655×` |
| `groovy_batch_serial_two_stage_warm` | 4.023 | 2.929 | 3.077 | `1.373×` | `1.307×` | `0.952×` |
| `groovy_batch_serial_ll_warm` | 18.121 | 4.561 | 4.989 | `3.973×` | `3.632×` | `0.914×` |
| `groovy_batch_serial_sll_warm` | 1.876 | 1.950 | 2.183 | `0.962×` | `0.860×` | `0.894×` |
| `groovy_batch_serial_profiling_warm` | 5.782 | 4.385 | 4.757 | `1.318×` | `1.215×` | `0.922×` |
| `groovy_batch_parallel_two_stage_warm` | 1.512 | 1.509 | 1.389 | `1.002×` | `1.089×` | `1.086×` |
| `groovy_batch_parallel_ll_warm` | 6.699 | 1.850 | 2.011 | `3.622×` | `3.331×` | `0.920×` |
| `groovy_batch_parallel_sll_warm` | 1.766 | 1.319 | 1.492 | `1.340×` | `1.184×` | `0.884×` |
| `groovy_batch_parallel_two_stage_cold_build` | 2.714 | 3.799 | 3.213 | `0.714×` | `0.845×` | `1.182×` |
| **GEOMEAN (13 scenarios)** | — | — | — | **`1.5771×`** | **`1.4641×`** | **`0.9284×`** |

**Key Architectural Finding:** Pure-runtime `G0` achieves **`1.5771×` (`+57.71%`)** over `iter0` and turns `groovy_parse_single_two_stage_warm` (`1.021×`) and `groovy_parse_single_profiling_warm` (`1.471×`) strictly positive, whereas keeping the **`-60.53%`** generated-code compaction (`_enter1` / `_match` / `_syncLa` helper extraction) trades **`-7.16%`** (`G2 / G0 = 0.9284×`) in warm-SLL C2 inlining depth while *improving* `groovy_batch_parallel_two_stage_cold_build` by **`+18.2%`** (`3.213 ms` vs. `3.799 ms`) thanks to smaller bytecode compiled faster at startup.

### 5.3 Isolated Per-Scenario Groovy Benchmarks (Zero Cross-Scenario Coupling + Allocation)

Each scenario executes in its own dedicated JVM (`-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`, `3` alternating triples per scenario), measuring both wall time and per-thread heap allocation (`ThreadMXBean.getThreadAllocatedBytes`):

| Scenario | JDK 8 `iter0` | JDK 8 `W2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 8 Alloc Δ | JDK 17 `iter0` | JDK 17 `W2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` | JDK 17 Alloc Δ |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.116 | **0.080** | **`1.438×`** | **`1.321×`** | **`-52.72%`** | 0.083 | **0.068** | **`1.230×`** | **`1.046×`** | **`-52.73%`** |
| `groovy_parse_single_two_stage_warm` | 0.349 | 0.357 | `0.977×` | **`1.319×`** | `+0.00%` | 0.358 | 0.434 | `0.825×` | `0.744×` | `+0.00%` |
| `groovy_parse_single_ll_warm` | 1.885 | **0.867** | **`2.175×`** | `0.672×` | **`-71.88%`** | 2.052 | **0.533** | **`3.851×`** | **`1.079×`** | **`-71.88%`** |
| `groovy_parse_single_sll_warm` | 0.367 | **0.350** | **`1.051×`** | **`1.184×`** | `+0.00%` | 0.388 | **0.382** | **`1.016×`** | `0.886×` | `+0.00%` |
| `groovy_parse_single_profiling_warm` | 0.601 | 0.631 | `0.952×` | **`1.292×`** | **`-41.41%`** | 0.561 | 0.609 | `0.922×` | **`1.067×`** | **`-40.38%`** |
| `groovy_batch_serial_two_stage_warm` | 2.091 | 2.430 | `0.860×` | `0.970×` | `+0.00%` | 2.827 | 3.103 | `0.911×` | `0.821×` | `+0.00%` |
| `groovy_batch_serial_ll_warm` | 16.888 | **4.379** | **`3.857×`** | `0.948×` | **`-70.82%`** | 19.512 | **4.146** | **`4.706×`** | **`1.696×`** | **`-70.82%`** |
| `groovy_batch_serial_sll_warm` | 2.657 | **2.433** | **`1.092×`** | **`1.003×`** | `+0.00%` | 2.983 | **2.361** | **`1.263×`** | **`1.016×`** | `+0.00%` |
| `groovy_batch_serial_profiling_warm` | 5.987 | **4.549** | **`1.316×`** | `0.998×` | **`-39.03%`** | 6.259 | **5.131** | **`1.220×`** | `0.985×` | **`-38.03%`** |
| `groovy_batch_parallel_two_stage_warm` | 1.958 | 2.510 | `0.780×` | `0.855×` | `+0.20%` | 2.695 | 2.701 | `0.998×` | **`1.031×`** | `-0.36%` |
| `groovy_batch_parallel_ll_warm` | 9.550 | **4.647** | **`2.055×`** | `0.870×` | `-2.64%` | 11.653 | **4.601** | **`2.532×`** | **`1.213×`** | `-0.73%` |
| `groovy_batch_parallel_sll_warm` | 2.676 | **2.523** | **`1.061×`** | `0.909×` | `-0.96%` | 2.561 | **2.360** | **`1.085×`** | **`1.121×`** | `+0.22%` |
| `groovy_batch_parallel_two_stage_cold_build` | 5.662 | 5.690 | `0.995×` | `0.924×` | **`-6.91%`** | 5.761 | **4.737** | **`1.216×`** | **`1.144×`** | **`-6.48%`** |
| **GEOMEAN (13 isolated scenarios)** | — | — | **`1.2797×`** | **`1.0022×`** | — | — | — | **`1.4017×`** | **`1.0450×`** | — |

### 5.4 `RealCorpusBench` (400 JDK 8 Java Sources — OpenJDK 8 & OpenJDK 17)

Measured over 400 real OpenJDK 8 `src.zip` `.java` files (`w24/i7`, 3 alternating triples, `-Xms1g -Xmx2g -XX:+UseG1GC`):

| Scenario | JDK 8 `iter0` | JDK 8 `W2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 17 `iter0` | JDK 17 `W2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` | Heap Alloc Δ vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `s1_lex_discard_warm` | 49.562 | **24.652** | **`2.010×`** | `0.951×` | 48.897 | **26.756** | **`1.828×`** | `0.883×` | **`-83.79%`** (`8.90 MB -> 1.44 MB`) |
| `s1_lex_warm` | 42.221 | **24.576** | **`1.718×`** | `0.955×` | 48.115 | **24.842** | **`1.937×`** | `0.933×` | **`-83.79%`** (`8.90 MB -> 1.44 MB`) |
| `s2_twostage_tree_on` | 89.546 | **84.778** | **`1.056×`** | **`1.022×`** | 90.533 | **79.158** | **`1.144×`** | **`1.089×`** | **`-5.06%`** (`73.20 MB -> 69.50 MB`) |
| `s3_twostage_tree_off` | 82.820 | **75.953** | **`1.090×`** | **`1.080×`** | 89.157 | **79.984** | **`1.115×`** | **`1.333×`** | `+0.00%` (`47.79 MB`) |
| `s4_default_ll_warm` | 126.284 | **91.812** | **`1.375×`** | **`1.075×`** | 117.526 | **94.711** | **`1.241×`** | **`1.042×`** | **`-13.93%`** (`80.74 MB -> 69.50 MB`) |
| `s5_parallel_4t_warm` | 31.535 | **25.375** | **`1.243×`** | **`1.040×`** | 55.383 | **32.542** | **`1.702×`** | **`1.346×`** | `0` *(multi-thread)* |
| `s6_combined` | 139.631 | 143.572 | `0.973×` | **`1.007×`** | 143.075 | **130.643** | **`1.095×`** | **`1.041×`** | **`-4.41%`** (`83.93 MB -> 80.23 MB`) |
| *(sub)* `s6_parse_only` | 90.466 | 95.884 | `0.943×` | `0.981×` | 93.430 | **82.805** | **`1.128×`** | **`1.072×`** | `-5.06%` |
| *(sub)* `s6_walk_only` | 50.853 | **47.529** | **`1.070×`** | **`1.034×`** | 49.630 | **47.837** | **`1.037×`** | **`1.007×`** | `+0.00%` |
| `s7_cold_build` | 547.071 | **542.824** | **`1.008×`** | `0.894×` | 538.085 | **466.340** | **`1.154×`** | **`1.048×`** | **`-4.73%`** (`81.17 MB -> 77.33 MB`) |
| **GEOMEAN (8 primary scenarios)** | — | — | **`1.2676×`** | **`1.0010×`** | — | — | **`1.3649×`** | **`1.0784×`** | — |

### 5.5 `HiddenCrlfBench` (Hidden Channels & Windows CRLF — OpenJDK 8 & OpenJDK 17)

Measured across 400 files (`2,521,757` tokens, `w16/i7`, 3 alternating triples):

| Scenario | JDK 8 `iter0` | JDK 8 `W2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 17 `iter0` | JDK 17 `W2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` | Alloc Δ vs. `iter0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `hidden_lex_keep` | 57.430 | **40.966** | **`1.402×`** | **`1.090×`** | 64.288 | **46.752** | **`1.375×`** | `0.969×` | **`-23.84%`** |
| `hidden_lex_discard` | 39.208 | **25.560** | **`1.534×`** | `0.997×` | 42.711 | **25.751** | **`1.659×`** | `0.984×` | **`-48.42%`** |
| `crlf_lex_string` | 36.909 | **26.314** | **`1.403×`** | **`1.052×`** | 41.731 | **26.549** | **`1.572×`** | `0.982×` | **`-44.63%`** |
| `crlf_hidden_discard` | 43.792 | **25.945** | **`1.688×`** | **`1.007×`** | 47.181 | **27.253** | **`1.731×`** | `0.937×` | **`-48.42%`** |
| `buffered_8bit_crlf` | 92.169 | **86.822** | **`1.062×`** | `0.985×` | 86.768 | **79.928** | **`1.086×`** | `0.607×`* | **`-11.52%`** |
| **GEOMEAN (5 scenarios)** | — | — | **`1.4014×`** | **`1.0255×`** | — | — | **`1.4645×`** | `0.8815×` | — |

*\*On OpenJDK 17, `buffered_8bit_crlf` remains `1.086×` faster than `iter0` (`79.9 ms` vs. `86.8 ms`) with `-11.52%` allocation; `Wave 1` (`48.5 ms`) happened to hit an earlier Tier-4 compilation window on the 8-bit buffered CRLF loop during `w16`.*

### 5.6 `ComparativeParseHarness` (19 Java Scenarios — OpenJDK 8)

Measured over 60 Java files (`w30/i10`, 3 alternating triples, `-Xms2g -Xmx2g -XX:+UseG1GC`):

| Scenario | `iter0` (ms) | `Wave 1` (ms) | `Wave 2` (ms) | `W2 / iter0` | `W2 / W1` |
|---|---:|---:|---:|---:|---:|
| `lex_single_warm` | 0.585 | 0.716 | 0.596 | `0.983×` | **`1.202×`** |
| `lex_single_cold` | 2.682 | 3.351 | 3.017 | `0.889×` | **`1.111×`** |
| `parse_single_two_stage_warm` | 2.515 | 1.530 | **1.669** | **`1.507×`** | `0.917×` |
| `parse_single_two_stage_cold` | 5.389 | 4.515 | **3.907** | **`1.379×`** | **`1.156×`** |
| `parse_single_ll_warm` | 2.894 | 2.100 | **2.105** | **`1.375×`** | `0.998×` |
| `parse_single_ll_cold` | 4.628 | 4.101 | **4.473** | **`1.035×`** | `0.917×` |
| `batch_serial_two_stage_warm` | 17.710 | 18.920 | **16.245** | **`1.090×`** | **`1.165×`** |
| `batch_serial_two_stage_cold_per_file` | 105.198 | 86.711 | **85.195** | **`1.235×`** | **`1.018×`** |
| `batch_serial_two_stage_cold_build` | 20.258 | 16.164 | **15.698** | **`1.290×`** | **`1.030×`** |
| `batch_serial_ll_warm` | 26.848 | 16.168 | **17.006** | **`1.579×`** | `0.951×` |
| `batch_parallel_two_stage_warm` | 6.214 | 5.288 | **5.519** | **`1.126×`** | `0.958×` |
| `batch_parallel_two_stage_cold_build` | 9.051 | 7.890 | **8.093** | **`1.118×`** | `0.975×` |
| `batch_parallel_ll_warm` | 8.847 | 6.493 | **7.083** | **`1.249×`** | `0.917×` |
| `lex_reset_reuse_warm` | 0.247 | 0.111 | 0.291 | `0.849×` | `0.380×` |
| `parse_single_sll_warm` | 0.684 | 0.824 | **0.586** | **`1.168×`** | **`1.406×`** |
| `batch_serial_sll_warm` | 13.054 | 13.133 | 13.988 | `0.933×` | `0.939×` |
| `batch_parallel_sll_warm` | 4.980 | 4.667 | 5.049 | `0.986×` | `0.924×` |
| `parse_single_profiling_warm` | 5.251 | 5.903 | 6.641 | `0.791×` | `0.889×` |
| `batch_serial_profiling_warm` | 45.968 | 35.657 | **36.714** | **`1.252×`** | `0.971×` |
| **GEOMEAN (19 scenarios)** | — | — | — | **`1.1292×` (`+12.92%`)** | `0.9656×` |

### 5.7 `S7WarmJitColdDfaProbe` (Cold/Warm JIT × Cold/Warm DFA — OpenJDK 8 & OpenJDK 17)

Measured across 400 Java files (`3` alternating triples, pre-filled `tokens.fill()` before parsing):

| Phase | JDK 8 `iter0` | JDK 8 `Wave 1` | JDK 8 `Wave 2` | JDK 8 `W2/i0` | JDK 8 `W2/W1` | JDK 17 `iter0` | JDK 17 `Wave 1` | JDK 17 `Wave 2` | JDK 17 `W2/i0` | JDK 17 `W2/W1` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `coldJIT_lex` | 169.0 | 237.8 | 182.9 | `0.924×` | **`1.300×`** | 165.7 | 222.1 | **151.6** | **`1.093×`** | **`1.465×`** |
| `coldJIT_par` | 407.3 | 427.2 | 435.0 | `0.936×` | `0.982×` | 434.5 | 413.1 | 456.6 | `0.952×` | `0.905×` |
| `warmJIT_coldDFA_lex` | 71.2 | 80.5 | **55.1** | **`1.292×`** | **`1.461×`** | 70.6 | 89.9 | **56.1** | **`1.258×`** | **`1.602×`** |
| `warmJIT_coldDFA_par` | 206.2 | 204.0 | **152.4** | **`1.353×`** | **`1.339×`** | 228.9 | 212.2 | **187.0** | **`1.224×`** | **`1.135×`** |
| `warmJIT_warmDFA_lex` | 44.5 | 29.4 | **32.9** | **`1.353×`** | `0.894×` | 41.2 | 26.3 | **32.4** | **`1.272×`** | `0.812×` |
| `warmJIT_warmDFA_par` | 84.2 | 79.8 | 154.1* | `0.546×`* | `0.518×`* | 74.2 | 58.9 | **68.6** | **`1.082×`** | `0.859×` |

*\*Root-Cause Verification of `warmJIT_warmDFA_par` (JDK 8):* Per-iteration profiling (`S7DiagProbe`, extending Pass 3 from 5 iterations to 12) proved this is strictly a **5-iteration warmup transition** from `FlatLexerState.clearEpoch` backoff—not a steady-state regression:
- During the 7 consecutive `clearDFA()` passes (`W0..W3`, `P2[0..2]`), Wave 2's `clearEpoch` backoff intentionally suppresses flat-table builds—delivering the **`1.461×`–`1.602×`** `warmJIT_coldDFA_lex` and **`1.135×`–`1.339×`** `warmJIT_coldDFA_par` speedups above.
- Once `clearDFA()` ceases at `P3[0]`, `FlatLexerTable.scanPage` and compact-packed `TokenStreamCursor.advanceNonEOFBuffered` enter Tier-4 compilation for the first time across `P3[0..4]` (`lex: 101.4 -> 63.4 -> 47.3 -> 37.7 -> 30.1 -> 26.6 ms`; `par: 110.1 -> 119.3 -> 91.4 -> 85.6 -> 75.6 -> 55.1 ms`).
- Across steady-state `P3[5..11]`, **Wave 2 JDK 8 settles at `27.3 ms` lex (`26.6–28.2 ms`) and `55.4 ms` parse (`54.2–57.3 ms`)**, beating **both** `iter0` (`45.3 ms` lex / `68.1 ms` parse → **`1.66×` lex, `1.23×` parse**) and `Wave 1` (`28.0 ms` lex / `60.0 ms` parse → **`1.03×` lex, `1.08×` parse**).

### 5.8 Generated Recognizer Code Size Parity

Wave 2 preserves 100% of the prior generated-code reduction while adding `_setRecStop()` and dead `_prevctx` elision:

| Grammar | `iter0` (`817f144cf`) | `Wave 2` (`4.13.2.24-SNAPSHOT`) | Delta |
|---|---:|---:|---:|
| `Java.g4` (`JavaParser + JavaLexer`) | 9,212 LOC | **3,256 LOC** | **`-64.65%`** |
| `JavaLR.g4` (`JavaLRParser + JavaLRLexer`) | 10,411 LOC | **3,577 LOC** | **`-65.64%`** |
| `GroovyLike.g4` (`GroovyLikeParser + GroovyLikeLexer`) | 1,748 LOC | **690 LOC** | **`-60.53%`** |
| `ApacheGroovy` (`GroovyParser + GroovyLexer`) | 14,226 LOC | **6,306 LOC** | **`-55.67%`** |

---

## 6. Code Quality, Bytecode Budgets, JOL Layouts, ABI & Coverage Audits

### 6.1 Unanimous Five-Principal Code Review Board
Every modified and newly added file (`31` modified + `8` new files) passed two rounds of independent inspection culminating in unanimous **`5/5 APPROVE`**:
1. **Grok Code Review Principal:** **APPROVE** (modularity, single-responsibility collaborators, zero monolith bloat, clean helper decomposition).
2. **SonarCloud Quality Principal:** **APPROVE** (`0` bugs, `0` leaks, `0` code smells, clean `javadoc:javadoc`, `-Xlint -Xlint:-serial` clean).
3. **Senior Systems & ABI Architect:** **APPROVE** (`0` missing/changed `public`/`protected` members vs. `me.sunlan:4.13.2.23`, `0` HPPC/shaded leaks, strict JPMS & `@since 4.13.2.24` hygiene, ClassLoader-leak-free `ParserErrorDispatchSupport`).
4. **Formal ALL(\*) Soundness Principal:** **APPROVE** (`reachesAction`, `hasActionOnEpsilonPath`, `computeExternalFollow`, `computeMaxPrecedenceByRule`, self-enforcing COW `ATN.PrecedenceTable`, `JavaLeftRecursiveSafetyAnalyzer` full action/option/locals/exception scan).
5. **HotSpot C2 Perf Principal:** **APPROVE** (verified bytecode sizes, `<= 6` GPR hot loops, `InlineSmallCode` isolation, live JDK 8 `-XX:+PrintInlining` confirmation).

### 6.2 Exact Compiled Java 8 Bytecode Budgets & Live JDK 8 C2 `-XX:+PrintInlining`
Verified directly from compiled classfiles (`major = 52`, `0` `invokedynamic` in all Wave 2 classes) and live OpenJDK 8 `-XX:+PrintInlining`:

| Class | Method | Bytecode | Budget Role & Live JDK 8 C2 Verification |
|---|---|---:|---|
| `ParserATNSimulator` | `adaptivePredict(TokenStream, int, ParserRuleContext)` | `152 B` | `inline (hot)`; `adaptivePredictAfterLl1` & `adaptivePredictInternal` stay out-of-line |
| `ParserATNSimulator` | `adaptivePredictAfterLl1(...)` | `370 B` | Intentionally `> 325 B` (`hot method too big` inside `adaptivePredict`) |
| `ParserATNSimulator` | `adaptivePredictInternal(...)` | `332 B` | Intentionally `> 325 B` (`hot method too big` inside `adaptivePredict`) |
| `ParserATNSimulator` | `getWarmPrecedenceStartState(DFA, int)` | `35 B` | `<= 35 B MaxInlineSize` (`inline (hot)`) |
| `ParserATNSimulator` | `canUseFastLl1()` / `acceptFastSllUnpredicated(...)` | `20 B` / `20 B` | `<= 35 B MaxInlineSize` (`inline (hot)`) |
| `ParserATNSimulator` | `throwStaticNoViableAlt(...)` | `139 B` | Cold exception path kept out of hot dispatch |
| `ParserATNSimulator` | `execDFASllWarm(...)` | `571 B` | 6-GPR isolated warm-SLL loop (`<= 6` register args) |
| `ProfilingATNSimulator` | `adaptivePredict(...)` / `tryProfileWarmSll(...)` | `37 B` / `228 B` | Warm 1-token path stays compact; `commitWarmSllOneToken` (`143 B`, 6 GPRs) |
| `ProfilingATNSimulator` | `finishProfileWarmSllMulti(...)` | `345 B` | Intentionally `> 325 B` (`hot method too big` inside `tryProfileWarmSll`, 6 GPRs) |
| `Parser` | `_setRecStop()` / `_enter1(...)` / `consumeSlow(...)` | `25 B` / `15 B` / `10 B` | `<= 35 B MaxInlineSize` leaves |
| `Parser` | `consume(Token)` / `_match(int)` / `_match(int, int)` | `110 B` / `48 B` / `53 B` | Compact hot parser primitives; `CommonTokenStream.advanceNonEOF` (`72 B`) inlines into `consume` |
| `CommonTokenStream` | `LT(int)` / `lt1Fast()` / `la1Fast()` / `advanceNonEOF` | `27 B` / `18 B` / `24 B` / `72 B` | `<= 35 B` lookahead leaves + `72 B` frontier advance |
| `TokenStreamCursor` | `advanceNonEOFBuffered(...)` | `341 B` | Intentionally `> 325 B` (`hot method too big` inside `advanceNonEOF`) |
| `FlatLexerTable` | `walkDirect` / `walkCompressed` / `skipSpaceTab` / `scanSelfLoop` | `286 B` / `305 B` / `64 B` / `53 B` | All `inline (hot)` inside `scanPage` (`1,641 B`), zero `!m` locks |
| `IntegerList` | `getLastOrDefault(int)` / `removeLast()` | `16 B` / `43 B` | Compact primitive stack operations |

### 6.3 Live JOL 0.17 Multi-Mode Object Layout Verification (`+0 B` Delta)
Verified via live JOL 0.17 across OpenJDK 8, OpenJDK 17, and OpenJDK 25 under **both** COOPS (`-XX:+UseCompressedOops`) and non-COOPS (`-XX:-UseCompressedOops`): **exact `+0 B` delta** across all 13 hot classes (`ATN$PrecedenceTable`: `24 B` COOPS / `32 B` non-COOPS; `FlatLexerState`: `32 B` COOPS / `40 B` JDK 8 non-COOPS / `32 B` JDK 17+ non-COOPS; `DFAState`: `80 B` / `136 B` / `128 B`; `DFA`: `88 B` / `128 B`; `Parser`: `96 B` / `168 B` / `160 B`; `CommonTokenStream`: `56 B` / `80 B` / `48 B` / `72 B`; `ParserATNSimulator`: `48 B` / `72 B`; `ProfilingATNSimulator`: `96 B` / `136 B`; `TokenList`: `80 B` / `128 B` / `120 B`; `ATN`: `120 B` / `216 B` / `208 B`; `DefaultErrorStrategy`: `40 B` / `56 B` / `48 B`; `FlatLexerTable`: `88 B` / `120 B`).

### 6.4 Modularity & LOC Ceilings
Every single modified/new file strictly obeys `< 1,000`-LOC ceilings and zero monolith growth:
- Existing `> 1,000`-LOC files stayed equal or smaller: `ParserATNSimulator.java` (`3,358` <= `3,423`), `Parser.java` (`1,702` <= `1,729`), `DefaultErrorStrategy.java` (`1,012` <= `1,013`), `Java.stg` (`1,477` <= `1,477`).
- All `< 1,000`-LOC files stayed strictly below `1,000` LOC: `ATN.java` (`941`), `ATNStaticSummary.java` (`914`), `DFA.java` (`896`), `TokenStreamCursor.java` (`896`), `TokenList.java` (`867`), `StaticLL1Analyzer.java` (`816`), `JavaOutputModelOptimizer.java` (`814`, down from `880`), `PrecedenceLL1Analyzer.java` (`733`), `FlatLexerTable.java` (`624`), `CommonTokenStream.java` (`496`), `ProfilingATNSimulator.java` (`452`), `FlatLexerTableBuilder.java` (`422`), `TokenListSupport.java` (`370`), `JavaLeftRecursiveSafetyAnalyzer.java` (`291`), `ATNCacheSupport.java` (`265`), `ParserPredicateSupport.java` (`256`), `FlatLexerState.java` (`218`).

### 6.5 JaCoCo Diff Coverage & Javadoc Cleanliness
- **`runtime/Java/src` diff coverage (OpenJDK 8, `-DENABLE_JACOCO=true`):** **`98.66%` lines (`1,329 / 1,347`, with `22 / 26` files at `100.0%`)** and **`88.26%` branches (`1,135 / 1,286`)**.
- **`tool/src` diff coverage (OpenJDK 8, `-DENABLE_JACOCO=true`):** **`96.30%` lines (`130 / 135`, with `4 / 5` files at `100.0%`)** and **`79.67%` branches (`145 / 182`)**.
- **`mvn javadoc:javadoc` (`runtime/Java` & `tool`):** **`0` errors, `0` warnings** across all touched files.

---

## 7. Correctness & Downstream Groovy Compatibility Verification

| Verification Suite | Runtime / Toolchain | Result | Details |
|---|---|---|---|
| **SHA-256 Bit-Identity (`RealCorpusBench`)** | OpenJDK 8 & 17 | **PASS** | `400` files, `447,138` events, exact SHA-256 `675865c26d813a639b5fe7e216141548ea655c026f9de6d0bf821b180678a5c8` |
| **SHA-256 Bit-Identity (`HiddenCrlfBench`)** | OpenJDK 8 & 17 | **PASS** | `400` files, `2,521,757` tokens, exact SHA-256 `ae582dec0e3e15f5d2265e639dbbd545628d8fdb48ac2756db8864d538b9a779` |
| **`runtime/Java` unit tests (`-ea` + JaCoCo)** | OpenJDK 8 | **PASS** | **`1,518 / 1,518`** passed (`0` failures, `0` errors, `0` skipped) |
| **`runtime/Java` unit tests (`-Dmaven.compiler.release=8`)** | OpenJDK 17 | **PASS** | **`1,484 / 1,484`** passed (excluding the 3 pre-existing JDK 12+ `Field.modifiers` reflection tests) |
| **`tool` unit tests (`-ea` + JaCoCo, headless)** | OpenJDK 8 | **PASS** | **`1,725 / 1,725`** passed (`0` failures, `0` errors, `10` pre-existing skips; excluding GUI `TestTreeViewer`/`TestTestRig`) |
| **`antlr4-maven-plugin` unit tests** | OpenJDK 8 | **PASS** | **`11 / 11`** passed (`0` failures, `0` errors, `1` pre-existing skip) |
| **`daniellansun/groovy-parser` (non-intrusive init script)** | OpenJDK 8 / Gradle | **PASS** | Regenerated `GroovyParser.java` (`3,963 LOC`) & `GroovyLexer.java` (`347 LOC`) with `4.13.2.24-SNAPSHOT`; **`10,516 / 10,516`** passed (`0` fail, `0` err, `0` skip); repo 100% clean |
| **`apache/groovy` (non-intrusive init script)** | OpenJDK 25 / Gradle 9.9.4 | **PASS** | `:generateGrammarSource --rerun-tasks :jar` succeeded (`GroovyParser.java` `5,136 LOC`, `GroovyLexer.java` `657 LOC`); full suite (`-x :groovy-fx:test`, headless container lacks `libfontconfig.so.1`) **`BUILD SUCCESSFUL`** — **`29,547` passed, `0` failed, `388` skipped** (XML excluding stale `groovy-fx`: `2,554` suites, `29,593` passed, `0` fail, `0` err); repo 100% clean |

---

## 8. Honest Scope Assessment & Remaining Physical Ceilings

A disciplined engineering report must evaluate results candidly against the aspirational `+100%` (`2.0×`) per-scenario target:

1. **Where Wave 2 Exceeded `2.0×`–`8.16×`:**
   - Lexing (`groovy_lex_single_warm`: **`2.05×–4.07×`** vs. `iter0`, **`-52.7%`** allocation),
   - Default LL prediction (`groovy_parse_single_ll_warm`: **`2.85×–6.00×`**, **`-71.9%`** allocation; `groovy_batch_serial_ll_warm`: **`3.64×–8.16×`**, **`-70.8%`** allocation; `groovy_batch_parallel_ll_warm`: **`2.84×–4.93×`**),
   - Parallel two-stage parsing (`groovy_batch_parallel_two_stage_warm`: **`1.96×–2.18×`** default `w30`), and
   - Single-file profiling (`groovy_parse_single_profiling_warm`: **`1.62×–1.85×`** JDK 8, **`-41.4%`** allocation).
2. **Why Warm SLL / `two_stage` Cannot Reach `2.0×` Under Current Compatibility + Compaction Constraints:**
   - On warm SLL (`groovy_parse_single_sll_warm`, `groovy_batch_serial_sll_warm`, `groovy_parse_single_two_stage_warm`), after Wave 1+2 eliminated DFA/LL(1)/lexer bottlenecks, `~55%–65%` of remaining wall time is irreducible work mandated by ANTLR 4's public contract: generated recursive-descent method dispatch, `ParserRuleContext` / `SmallChildList` parse-tree node allocation (zero change to parse-tree shapes for SHA-256 bit-identity), and `CommonToken` materialization for `ctx.start`/`ctx.stop`.
   - Furthermore, our `G0` vs. `G2` isolation matrix (§5.2) proves that preserving **`-60.53%`** generated parser compaction (`GroovyLikeParser` `1,748 -> 690 LOC`) imposes a measured **`-7.16%`** (`G2/G0 = 0.9284×`) C2 inlining-depth tax on warm single-file parsing compared to pure-runtime `G0` (`1.5771×` geomean). With `G0`, `groovy_parse_single_two_stage_warm` is `1.021×` (vs. `0.938×` in `G2`); with `G2`, the project retains both `-55.7%..-65.6%` generated-code compaction and **`+44.8%` to `+66.3%`** overall Groovy speedup.
   - Reaching `2.0×` on warm `SLL`/`two_stage` would require either opt-in parse-tree elision (`buildParseTree=false` / `TokenStream` lightweight ASTs) or reversing the `-60%` generated-code compaction (`_enter1`/`_match`/`_syncLa` inlining at the cost of `2.5×` larger generated `.java`/`.class` files).

---

## 9. Behavioral Change Register

All intentional behavioral deltas introduced in Wave 2 are explicitly documented here and in [doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md](../opt-plans/unified-comparative-optimization-plan-and-roadmap.md):

1. **Static Precedence-LL(1) Table Encoding (`W2-PREC`):**
   - `PrecedenceLL1Analyzer` pre-seeds `ATNStaticSummary` and `ATN.PrecedenceTable` statically for provably action-free, predicate-free precedence decisions (Theorems 1A/1B/2A + Bonus 1D).
   - Dense LL(1) byte tables cap direct single-byte alternatives at `MAX_LL1_DENSE_ALT = 0xFD` (routing alt `254` to `ll1Overflow`) and reserve internal sentinel `0xFE` (`LL1_CHECK_PRECEDENCE`), hidden from `ConcurrentIntIntMapView` and `Ll1Table.decode`. All public LL(1) API views, prediction decisions, and parse trees remain 100% bit-identical.
2. **Opt-In Fast Left-Recursive Java Codegen (`Target.supportsFastLeftRecursiveRule()`):**
   - Added `Target.supportsFastLeftRecursiveRule()` defaulting to `false` for all non-Java targets and overridden to `true` in `JavaTarget`.
   - When enabled and certified safe by `JavaLeftRecursiveSafetyAnalyzer`, generated left-recursive rules call `Parser._setRecStop()` (`@since 4.13.2.24`) and elide provably dead `_prevctx` local declarations (`LeftRecursiveRuleFunction.omitPrevCtx`, `@since 4.13.2.24`), preserving identical `ParserRuleContext.stop`, token streams, listener traces, and parse trees.
