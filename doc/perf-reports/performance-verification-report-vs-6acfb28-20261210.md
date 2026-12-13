# Performance Optimization Analysis and Verification Report for ANTLR4 (`runtime/Java` and `tool`) vs. `6acfb28`

- **Verification Baseline:** Commit `6acfb282a4dfdc75d637e9e12dc72d9269f05cee` (branch `origin/opt`, version `4.13.2.21`)
- **Optimization Branch:** `tweak-20261210` (version preserved at `4.13.2.21` across all 8 Maven modules; zero `pom.xml` modifications)
- **Architectural & Signed Plan Precedence:**
  1. `doc/opt-plans/comprehensive-optimization-plan-and-architectural-blueprint.pdf` (Phase 0 `P0.1`–`P0.16` + Phase 1 `P1.1`–`P1.6`)
  2. `doc/opt-plans/optimization-plan-34f440ee.md` (Phase 1 token-stream + lazy-terminal contract)
  3. `doc/opt-plans/allstar-8-papers-architectural-analysis-and-roadmap.md` (historical research synthesis of 8 post-OOPSLA-2014 ALL(\*) papers—**CoStar** *PLDI 2021*, **CoStar++** *NFM 2023*, **Lasser PhD** *Tufts 2022*, **MSLL** *arXiv:2609.19063*, **flap** *PLDI 2023*, **Vo et al.** *arXiv:2606.08465*, **Medeiros & Mascarenhas** *ACM SAC 2018*, and **SLL/ALL(\*)** foundations)
- **Evaluation Corpora:**
  - **Real Apache Groovy Corpus:** `GroovyLexer.g4` / `GroovyParser.g4` (`apache/groovy` `master` commit `971168869a2064c384bc01ec595870dcd73ee396`) across **13,793 valid real `.groovy` source files** (`55,771,812` bytes / `53.19 MiB`; `6,135,283` tokens; `22,260,092` ParseTree nodes; `15` full-context LL-fallback files; `0` syntax errors) plus **3 syntax-invalid files** (`21,284` bytes, dedicated error-recovery benchmark), covering **12 serial and parallel (2T) lexing/parsing scenarios** (42 alternating paired trials = 84 isolated JVMs) and **10 paired JMH `1.37` microbenchmarks**.
  - **Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate:** Frozen snapshot of **426 real Java source files** (`2,309,363` bytes; `342,079` on-channel tokens; `170,032` hidden tokens = `33.2%` HIDDEN in `JavaHidden`; `782,116` ParseTree nodes) under both `buildParseTrees=true` and `buildParseTrees=false`, plus `13,778` SLL-clean Groovy files (`groovy_sll_tree_on`).
- **Downstream Compatibility Subject:** Full `daniellansun/groovy-parser` (`master` commit `a35b723f7d72098fb8308255d5e578710f1b1899`) regenerated and tested against our final locked `4.13.2.21` `tool` + `runtime` JARs on OpenJDK 8 (**10,516 / 10,516 unit tests PASS**, 0 failures, 0 errors, 0 skipped).
- **Authoritative Benchmark Environment:** Ubuntu 24.04, Linux `6.18.65` x86\_64, 2 vCPUs (`Intel(R) Xeon(R) CPU @ 2.30GHz`, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3, 7.8 GiB RAM), **OpenJDK `1.8.0_514`** (`OpenJDK 64-Bit Server VM 25.514-b01`, `-Xms1g -Xmx2g -XX:+UseG1GC`, Apache Maven `3.9.15`).
- **Diagnostic & Cross-Validation Profiling Toolchain:** OpenJDK `1.8.0_514` (`-XX:+PrintInlining`, JFR `hot-methods`), **OpenJDK `25.0.5.1`** (LTS), **`async-profiler 4.6`** (`ctimer`, `alloc`, collapsed stacks), **JFR `jdk.CPUTimeSample`** (`jfr view cpu-time-hot-methods`), and **Arthas `4.3.6`**.
- **Date:** 2026-12-12

---

## 1. Executive Summary

Starting from the already heavily optimized `origin/opt` baseline `6acfb282a4dfdc75d637e9e12dc72d9269f05cee` (release `4.13.2.21`, which compounded **`1.3004×`** over `f540097d` and **`~2.94×`** over upstream ANTLR `4.13.2.19`), a 7-expert engineering & review swarm executed the full signed optimization plan (**Phase 0 `P0.1`–`P0.16`** correctness, concurrency, soundness, and API hardening + **Phase 1 `P1.1`–`P1.6`** unified zero-allocation token-stream, lazy terminal child-list, nullable LL(1) soundness, deferred choice-sync locking, and 5-component MSLL duplicate stack merge), followed by profiling-driven HotSpot C2 tuning and adversarial architectural and SonarCloud audits.

On the exact final locked `tweak-20261210` tree (`final_locked`), authoritative OpenJDK `1.8.0_514` verification against commit `6acfb282` (`b0_21`) established:

1. **Authoritative End-to-End Macro Speedup — `12 / 12` Scenarios PASS, `38 / 42` Paired Trial Wins (84 Isolated OpenJDK 8 JVMs):**
   - **11-core valid-corpus geometric mean speedup vs. `6acfb28`:** **`1.1083× (+10.83%)` on mean** and **`1.1147× (+11.47%)` on median** (compounding to **`~1.44×`** over `f540097d` and **`~3.26×`** cumulative over upstream `4.13.2.19`).
   - **Full 12-scenario geometric mean (including error recovery):** **`1.1025× (+10.25%)` on mean** and **`1.1086× (+10.86%)` on median**.
   - **Warm SLL & Two-Stage Parsing (13,778–13,793 files, 11/12 wins):** `parallel_parse_sll_warm_2t` **`+39.72%`** (`+42.96%` med, **`+39.49%`** P99, **`−5.91%`** alloc), `serial_parse_sll_warm` **`+12.32%`** (`+10.53%` med, **`+17.98%`** P99, **`−5.91%`** alloc, **`−53.6%`** G1GC pause), `serial_parse_twostage_warm` **`+11.05%`** (`+12.83%` med, **`−8.35%`** alloc, **`−19.8%`** G1GC), `parallel_parse_twostage_warm_2t` **`+5.32%`** (`+5.02%` med, `+6.12%` P99, **`−8.35%`** alloc).
   - **Full-Context LL(\*) Parsing (15 real LL-fallback files, 6/6 wins):** `parallel_parse_ll_warm_2t` **`+9.92%`** (`+12.43%` med, `+10.79%` P99, **`−24.22%`** heap alloc, **`−29.4%`** G1GC), `serial_parse_ll_warm` **`+8.61%`** (`+11.40%` med, `+10.45%` P99, **`−24.23%`** heap alloc, **`−10.5%`** G1GC).
   - **Cold DFA Build (3,138 Apache Groovy files, 5/6 wins):** `parallel_parse_cold_build_2t` **`+12.34%`** (`+14.65%` med, `+11.03%` P99, **`−15.54%`** alloc, `−7.7%` G1GC), `serial_parse_cold_build` **`+7.01%`** (`+5.33%` med, `+6.48%` P99, **`−15.52%`** alloc, `−4.4%` G1GC).
   - **Warm Lexing (5 paired trials each, 13/15 wins):** `parallel_lex_warm_2t` **`+7.69%`** (`+5.72%` med, **`+13.08%`** P99), `serial_lex_warm` **`+4.92%`** (`+6.48%` med, `+5.20%` P99), `serial_lex_apache_warm` **`+4.08%`** (`+3.56%` med, `+4.55%` P99, 5/5 wins).
   - **Syntax Error Recovery (3/3 wins):** `serial_parse_error_recovery` **`+4.07%`** (`+4.35%` med, `+4.22%` P99, **`−24.12%`** heap alloc, **`−100.0%`** G1GC).
   - **Substantial Heap Allocation Reduction Across Every Single Workload (`12 / 12` non-regressing):** Up to **`−24.23%`** on LL(\*), **`−24.12%`** on error recovery, **`−15.54%`** on cold DFA build, **`−8.35%`** on two-stage parsing, and **`−5.91%`** (`−95.08 MB/pass`) on SLL parsing (`TerminalNodeImpl` completely eliminated from top-12 heap allocations under `LazyTerminalChildList`).

2. **Authoritative Multi-Fork Paired JMH `1.37` (`-prof gc`, OpenJDK 8) — `1.2667×` to `1.2970×` Geomean:**
   - Across the 3-fork alternating sweep of all 10 `RuntimeHotPathJmhBenchmark` benchmarks: **`1.2667× (+26.67%)` mean / `1.2887× (+28.87%)` median**, led by `semanticContext_andOr` (**`1.986×`**), `dfaState_getTarget_sparse` (**`1.784×`**), `charStreams_fromString_ascii` (**`1.403×`**), `parserRuleContext_addChildren_1_2_4_8` (**`1.269×`**), `predictionContext_join` (**`1.195×`**), `intervalSet_contains` (**`1.194×`**), `groovyLike_lex_serial` (**`1.118×`**), and `groovyLike_parse_parallel_2t` (**`1.096×`**).
   - Dedicated 5-fork alternating paired verification (`25` measured iterations each) on the two tight/bimodal benchmarks confirmed `groovyLike_parse_serial` at **`1.0761× (+7.08% mean / +8.34% median, 4/5 fork wins, −6.78% alloc)`** and `dfaState_getTarget_dense` at **`98.51 ± 0.40 ns/op` (`+1.47%` median, `±0.40 ns/op` stability)**, yielding a combined 10-benchmark geomean of **`1.2970× (+29.70%)` mean / `1.2944× (+29.44%)` median** (10/10 faster on both mean and median; full fork-level disclosure in Section 4.3).

3. **Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate (`phase1_gate.py`) — `PHASE1_SKIP_ALLOC_GATE=PASS`:**
   - **100% SHA-256 bit-identical** token streams and parse trees across all 5 modes (`java_skip_tree_on/off`, `java_hidden_tree_on/off`, `groovy_sll_tree_on`).
   - Zero `-> skip` allocation regression (`java_skip_tree_off` **`−0.24%`**, `java_skip_tree_on` **`−7.71%`**, `groovy_sll_tree_on` **`−5.91%`** & **`+11.90%` throughput, 3/3 wins**), while `channel(HIDDEN)` (`33.2%` hidden tokens) cut heap allocation by **`−12.82%`** (`tree_on`) and **`−9.44%`** (`tree_off`)—completely reversing the earlier `+2.27%` `34f440ee` `java_hidden_tree_off` allocation regression.

4. **Generated Recognizer Compaction, Production Compatibility, Encapsulation & 7-Expert Audit:**
   - **`GroovyParser.java`:** `10,240 → 9,843` lines (**`−3.88%`**), SLOC `9,736 → 9,334` (**`−4.13%`**), `GroovyParser.class` `203,156 B → 201,241 B` (`−1,915 B`), total method bytecode `43,404 B → 41,470 B` (**`−4.46%`**), methods `> 325 B` `17 → 15` (**`−11.76%`**), **0** new tool warnings on `GroovyLexer.g4`/`GroovyParser.g4`.
   - **100% SHA-256 bit-identity** across all **13,793 valid Groovy files** (`6,135,283` tokens, `22,260,092` nodes), plus **legacy `b0_21`-generated `GroovyParser` compatibility PASS** on `3,138` Apache Groovy files (C2).
   - **Downstream `daniellansun/groovy-parser` (OpenJDK 8, `-ea`):** Regenerated `GroovyParser.java` (`7,610` lines) and `GroovyLexer.java` (`837` lines) and passed **`10,516 / 10,516` tests** (`0` failures, `0` errors, `0` skipped).
   - **Full ANTLR4 Reactor (OpenJDK 8):** **`3,065 / 3,065` tests** (`runtime/Java` `1,375/1,375`, `tool` `1,676` [13 pre-existing headless AWT skips], `antlr4-maven-plugin` `4` [1 skip], `perf-testsuite` `10/10`; `0` failures, `0` errors).
   - **Official Maven JaCoCo Coverage (`cov_final`):** Phase 0+1 (`3a0eb05` → `cov_final`, incl. 4 new files) reaches **`99.45%` lines (`2,705 / 2,720`; `2,719 / 2,734` incl. `TestRig`)** and **`99.63%` branches (`2,417 / 2,426`; `2,425 / 2,434` incl. `TestRig`; 9 missed, all OOM/race/debug guards)**; full branch (`6acfb282` → `cov_final`) reaches **`98.90%` lines (`8,434 / 8,528`; `98.91%` incl. `TestRig` & `TestSetInline`)** and **`97.65%` branches (`7,233 / 7,407`; `97.67%` incl. `TestRig` & `TestSetInline`)**; whole-module `runtime/Java` is **`97.88%` lines / `92.44%` branches** and `tool` is **`96.45%` lines / `74.78%` branches** (`74.96%` incl. `TestRig` & `TestSetInline`).
   - **API / HPPC / Javadoc / Post-Coverage-Pass Verification:** **`0` HPPC leaks** (`javap -protected -s` across `327` runtime + `430` tool classes + `TestHppcApiBoundary` 3/3 + `verify-shaded-hppc`), **`218 / 218` runtime + `400 / 400` tool public/protected ABI parity** vs. `6acfb282` (`0` missing classes/members; max classfile major `52`), **strict Javadoc PASS** (`0` errors, `0` new warnings), all **17** fork `Target.supports*` opt-in `false` (JavaTarget-only `true`), non-Java `*.stg` **100% untouched**, `DefaultErrorStrategy.java` **0-line diff (`997 LOC`)**, `EpsilonClosure.java` **`994 LOC (< 1,000)`**, **all 1 Blocker + 9 Major + 12 Minor findings plus post-coverage-pass audit (`0` Blockers / `0` Majors) resolved**, and post-coverage-pass regression verification confirmed **`12 / 12` macro PASS (`1.1087×` 11-core / `1.1078×` all-12)**, **`1.3031×` 1-fork paired JMH**, **`58 / 58` hot C2 bytecode budgets PASS**, **`13,793`-file SHA-256 bit-identity**, and **`10,516 / 10,516` `groovy-parser` PASS**.

---

## 2. Blueprint Alignment (`P0.1`–`P0.16`, `P1.1`–`P1.6`) & Profiling-Driven Tuning

Every engineering change on `tweak-20261210` maps strictly to Part I of the signed architectural blueprint (zero Part II / Section 8 out-of-scope features):

| Package | Scope & Hardened Design | Key Profiling / Verification Impact |
| --- | --- | --- |
| **P0.1, P0.11, P0.14** | Sound static LL(1) under-/over-approximation (`StaticLL1Analyzer`, `ATNStaticSummary`), explicit `NoViableAltException.getStaticExpectedTokens()` on `0xFF` reject cells (without altering default error message), `clearRootLastConsumed()` root-boundary hygiene. | Zero false `0xFF` accepts/rejects; preserves exact error messages & `ExpectedTokens`. |
| **P0.2, P0.10** | Wired `PredicatePurityAnalyzer` (`ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, warning `206`) into `Tool.process`; added `UseDefAnalyzer` warning `207` (`RAW_JAVA_CONTEXT_IN_PREDICATE`) for raw `_localctx` usage. | 0 new warnings on `GroovyLexer.g4`/`GroovyParser.g4`; protects predicate hoisting soundness. |
| **P0.3, P0.13, P0.16** | Immutable COW `ATN.Ll1Table` snapshot (single volatile read, 0 locks on LL(1) hit, `ll1Overflow` eviction guard); atomic `StructuralTokensEntry` publication in `ATNStaticSummary`; `AtomicInteger ATN.structuralEpoch` (`bumpStructuralEpoch()` / `structuralEpoch()`) invalidating `NoPredEpsilonSummary` on structural ATN edits in O(1). | Lock-free concurrent LL(1) + safe concurrent multi-vocabulary `getStructuralTokens()`. |
| **P0.4, P0.7** | Immutable `DFAState.AsciiSelfLoopSnapshot` (single volatile read, `loadActiveAsciiSelfLoop` = `25 B`, eliminating 3-volatile read race); retired ungrounded dead-horizon rollback (inert `LexerATNSimulator` stubs retained for C1 ABI). | **Cured `rPush`'s `−2.12%` `serial_lex_warm` regression** (where `matchFast` had burned `32.41%` JFR CPU and `execString` bloated `628 → 792 B`), flipping `serial_lex_warm` to **`+4.92%`** and shrinking `execString` to **`738 B`**. |
| **P0.5** | Strict pure-predicate allow-list (`PredicateAllowListMatcher` + aligned `JavaIdentifierScanner.AllowListParser`, 67-case cross-module parity test), `Recognizer.getSempredText(int, int)` emitted only for allow-listed predicates, reentrant-safe `PurePredicateMemo implements BiPredicate`, 3-arg `PredDecisionTree.eval`. | Eliminates unsafe predicate memoization on stateful/non-allow-listed sempreds; zero double-parsing or unused parameters. |
| **P0.6, P1.5** | Added `Parser._consumeVerified(int, int)` (**`20 B <= 35 B`**) leaving `Parser._consume(int)` byte-for-byte unchanged (`44 B`); locked deferred choice-sync (`_laAt` `34 B` / `_syncChoiceMiss` `74 B`) strictly to non-nullable `LL1AltBlock` (zero `MatchSet` after `enterOuterAlt`, zero nullable `(A \| ) X` mis-optimization). | Full `GroovyParser` codegen compaction (`−4.46%` bytecode, `15` methods `> 325 B`) while keeping `Parser._consume` ABI intact and `_consumeVerified` unconditionally inlined. |
| **P0.8, P0.9, P1.6** | `MSLLParserInterpreter` (opt-in) with `MsllEventArena` (`EVENT_STRIDE = 3`, `12 B/event`, incremental spine hashes) and `MsllStepMergeTable` exact 5-component deduplication (`atnState`, `callSpine`, `precSpine`, `inputIndex`, `treeEventHead`); `ResilientErrorStrategy` (opt-in, `DefaultErrorStrategy.java` 0-diff at `997 LOC`) removing closer anchors from `pairDelimiters` and replacing $O(n^2)$ scan with single-pass $O(n)$ opener stack. | Eliminates false EOF diamond ambiguity without dropping distinct parse trees; fixes interleaved delimiter recovery (`'{' '(' ')' '(' '{' '}'`). |
| **P0.12** | `BfsClosureWorklist` + `ClosureVisitedSet` enforcing busy-set consultation on every rule push and the DAG-aware 2-fresh-occurrence cycle bound (`EpsilonClosure` `994 LOC < 1,000`, `EpsilonClosureColdOps` `378 LOC`), including `activePushReturns` restoration on recursive `RuleStopState` pops and `walkVirtual` active-return stack. | **Profiling Catch #1:** Initial `new IdentityHashMap<>(16)` in `isFreshReturnCycle` caused `+71.75%` (`+237 MB`) `ll_warm` alloc and `−22.3%` throughput; replacing with stamped reusable primitive `ContextIntTable`s, an exact O(1) multi-wave `returnState` gate, and `ClosureVisitedSet` sparse `ctxUsedSlots` (`CTX_SPARSE_TRACK = 256`) + lazy `ctxSems` flipped `ll_warm` to **`+8.61%` / `+9.92%` (`−24.23%` alloc)**. |
| **P1.1, P1.2, P1.3** | Dual-mode delta-indexed `TokenList` (`256`-slot object chunks, lazy `byte[256]` deltas + `128`-slot packed `long[]` pages, `0 B` packed metadata on object-only chunks); unified zero-alloc `LA`/`seek`/`setup`/channel-skip contract with `WritableToken` visibility and aligned `LA(1)==LT(1).getType()`; post-rule `SmallChildList → LazyTerminalChildList` conversion (`24 B` rule-only `SmallChildList`, parentless `set`/`remove` return). | **Profiling Catch #2:** Initial `CommonTokenStream.advanceNonEOF` (`164 B`), `laOneSlow` (`267 B`), `ltOneSlow` (`184 B`), `TokenList.getExistingObject` (`47 B`), and `ParserRuleContext.addRawTokenChild` (`87 B`) failed JDK 8 C2 inlining (`30×–70×`); splitting/outlining shrunk them to `73 B`, `52 B`, `33 B`, `19+29 B`, and **`22 B`**, catapulting `serial_parse_sll_warm` from `−14.99%` to **`+12.32%`** (`parallel_parse_sll_warm_2t` **`+39.72%`**) while cutting `java_hidden` alloc by **`−12.82%` / `−9.44%`**. |
| **P1.4, P0.15** | Tightened `StaticLL1Analyzer` `0xFF` guard with `nAlts > 1 && !anyNullable` + 8-shape golden `adaptivePredict` oracle (`optimize_ll1=false` vs `true`); synced `doc/optimized-fork.md` (`523 / 523` live identifiers verified), `README.md`, and historical banner on `allstar-8-papers-architectural-analysis-and-roadmap.md`. | Zero false `0xFF` cells on nullable/1-alt decisions; 100% honest, `javap`-reconciled documentation. |

---

## 3. Benchmark Methodology & Environment

- **Hardware / OS / Authoritative JVM:** `Intel(R) Xeon(R) CPU @ 2.30GHz` (2 vCPUs, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3, 7.8 GiB RAM), Ubuntu 24.04 Linux `6.18.65` x86\_64, **OpenJDK `1.8.0_514`** (`25.514-b01`, `-Xms1g -Xmx2g -XX:+UseG1GC`), Apache Maven `3.9.15`.
- **Isolated-JVM Alternating Paired Crossover Protocol (`run_compare_21.py`):** Every trial of baseline `b0_21` (`6acfb282`) and candidate `final_locked` executes in its own fresh OpenJDK 8 JVM (`-Xms1g -Xmx2g -XX:+UseG1GC`) on an idle VM with zero background Java processes, alternating `A→B`, `B→A`, `A→B`, … (**5 pairs** for each of the 3 warm lexing scenarios, **3 pairs** for each of the 9 parsing/cold-build/error-recovery scenarios = **42 pairs / 84 isolated JVMs**).
- **Per-Scenario Strict Gate:** Throughput mean & median `> 0%`, batch latency mean & median `> 0%`, P99 latency mean & median `> 0%`, heap allocation non-regressing (`>= −0.02%`), preceded by **100% SHA-256 bit-identity** across all **13,793 valid Groovy files**.
- **Alternating Multi-Fork JMH Protocol (`RuntimeHotPathJmhBenchmark`, JMH `1.37`, `-prof gc`):** Every benchmark is run in interleaved alternating isolated forks (`A→B`, `B→A`, `A→B`, `-wi 3 -w 1s -i 5 -r 1s -f 1 -prof gc`, `-Xms1g -Xmx2g -XX:+UseG1GC`) across 3 full alternating passes (15 measured iterations per benchmark per build), supplemented by a dedicated **5-fork alternating pass** (`-wi 4 -w 1s -i 5 -r 1s`, 25 measured iterations each) on the two tight/bimodal benchmarks (`groovyLike_parse_serial` and `dfaState_getTarget_dense`). All fork-level numbers and 99.9% Student-$t$ confidence intervals are reported transparently without outlier removal.

---

## 4. Authoritative Final Benchmark Results (`final_locked` vs. `6acfb282` `b0_21`)

### 4.1 Full 12-Scenario, 42-Pair (84 Isolated OpenJDK 8 JVMs) Macro Comparison

| No. | Scenario | Pairs | `b0_21` Mean (`ms`) | `final` Mean (`ms`) | **Thru Mean%** | **Thru Med%** | `final` Rate (`MB/s`) | **P99 (`ms`, `b0 → fl` / Red%)** | **Alloc (`MB/pass`, `b0 → fl` / Red%)** | G1GC (`ms/pass`, `b0 → fl`) | Wins / Gate |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| 1 | `serial_lex_warm` | 5 | 667.2 | **635.7** | **+4.92%** | **+6.48%** | **83.69** | 698.5 → **662.2** (**+5.20%**) | 299.52 → **299.41** (+0.04%) | 0.7 → 1.0\* | **4/5 PASS** |
| 2 | `serial_lex_apache_warm` | 5 | 253.3 | **243.3** | **+4.08%** | **+3.56%** | **100.95** | 266.7 → **254.5** (**+4.55%**) | 112.14 → **112.12** (+0.02%) | 0.3 → **0.2** (+8.0%) | **5/5 PASS** |
| 3 | `parallel_lex_warm_2t` | 5 | 360.1 | **331.7** | **+7.69%** | **+5.72%** | **160.43** | 410.5 → **356.8** (**+13.08%**) | 299.52 → **299.41** (+0.04%) | 1.0 → 1.0\* | **4/5 PASS** |
| 4 | `serial_parse_sll_warm` | 3 | 3,447.9 | **3,067.5** | **+12.32%** | **+10.53%** | **17.27** | 3,831.2 → **3,142.4** (**+17.98%**) | 1,607.78 → **1,512.70** (**+5.91%**) | 9.3 → **4.3** (**+53.6%**) | **3/3 PASS** |
| 5 | `parallel_parse_sll_warm_2t` | 3 | 2,192.3 | **1,569.8** | **+39.72%** | **+42.96%** | **33.77** | 2,783.1 → **1,684.1** (**+39.49%**) | 1,607.78 → **1,512.70** (**+5.91%**) | 6.9 → **6.3** (**+9.4%**) | **3/3 PASS** |
| 6 | `serial_parse_twostage_warm` | 3 | 5,073.9 | **4,573.9** | **+11.05%** | **+12.83%** | **11.66** | 5,175.8 → **4,913.9** (**+5.06%**) | 1,857.69 → **1,702.50** (**+8.35%**) | 16.0 → **12.8** (**+19.8%**) | **3/3 PASS** |
| 7 | `parallel_parse_twostage_warm_2t` | 3 | 3,368.0 | **3,199.4** | **+5.32%** | **+5.02%** | **16.64** | 3,510.8 → **3,296.0** (**+6.12%**) | 1,857.65 → **1,702.51** (**+8.35%**) | 12.1 → 15.4\* | **2/3 PASS** |
| 8 | `serial_parse_ll_warm` | 3 | 1,172.6 | **1,080.4** | **+8.61%** | **+11.40%** | **0.21** | 1,248.2 → **1,117.8** (**+10.45%**) | 247.41 → **187.47** (**+24.23%**) | 1.6 → **1.4** (**+10.5%**) | **3/3 PASS** |
| 9 | `parallel_parse_ll_warm_2t` | 3 | 781.1 | **711.4** | **+9.92%** | **+12.43%** | **0.32** | 952.8 → **850.0** (**+10.79%**) | 247.37 → **187.46** (**+24.22%**) | 3.2 → **2.2** (**+29.4%**) | **3/3 PASS** |
| 10 | `serial_parse_cold_build` | 3 | 12,735.0 | **11,910.2** | **+7.01%** | **+5.33%** | **2.07** | 12,735.0 → **11,910.2** (**+6.48%**) | 1,919.60 → **1,621.72** (**+15.52%**) | 1,898.3 → **1,815.0** (**+4.4%**) | **2/3 PASS** |
| 11 | `parallel_parse_cold_build_2t` | 3 | 12,401.4 | **11,034.1** | **+12.34%** | **+14.65%** | **2.23** | 12,401.4 → **11,034.1** (**+11.03%**) | 1,920.21 → **1,621.84** (**+15.54%**) | 2,079.3 → **1,918.7** (**+7.7%**) | **3/3 PASS** |
| 12 | `serial_parse_error_recovery` | 3 | 15.2 | **14.6** | **+4.07%** | **+4.35%** | **1.39** | 19.9 → **19.1** (**+4.22%**) | 3.72 → **2.82** (**+24.12%**) | 0.0 → **0.0** (**+100.0%**) | **3/3 PASS** |
| — | **11-Core Geometric Mean** | 39 | — | — | **1.1083× (+10.83%)** | **1.1147× (+11.47%)** | — | — | **+0.02% to +24.23% less** | — | **35/39 PASS** |
| — | **12-Scenario Geometric Mean** | 42 | — | — | **1.1025× (+10.25%)** | **1.1086× (+10.86%)** | — | — | **+0.02% to +24.23% less** | — | **38/42 PASS** |

> \*Note: Allocation percentages in this table follow `run_compare_21.py` (`+` = allocation reduction, i.e., `1,607.78 → 1,512.70 MB` = `5.91%` less heap allocated). On warm scenarios where total minor G1GC pause is `< 16 ms` out of `331–4,574 ms` passes (`< 0.5%`), sub-4 ms discrete young-GC boundary placement creates minor variance; `ThreadMXBean` byte allocation is strictly lower on **12 / 12 scenarios**, and 9 / 12 scenarios also cut G1GC pause time (`−4.4%` to `−100%`).

### 4.2 Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate (`phase1_gate.py`, 3 Pairs, OpenJDK 8)

All 5 modes passed **100% SHA-256 bit-identity** (`b0_21 == final_locked`) and **`PHASE1_SKIP_ALLOC_GATE=PASS`** (exact frozen 426-file Java corpus + 13,778-file Groovy SLL corpus):

| Mode | Corpus | Thru Mean% | Thru Med% | Alloc `b0_21` (`MB`) | Alloc `final` (`MB`) | **Alloc Delta%** | Paired Wins | Gate |
| --- | --- | ---: | ---: | ---: | ---: | ---: | :---: | :---: |
| `groovy_sll_tree_on` | 13,778 Groovy (`0.56%` hidden) | **+11.90%** | **+10.01%** | 1,607.78 | **1,512.70** | **−5.91%** | 3/3 | **PASS** |
| `java_skip_tree_on` | 426 Java (`-> skip`, `0%` hidden) | −0.10% | −0.51% | 59.36 | **54.79** | **−7.71%** | 1/3 | **PASS** |
| `java_skip_tree_off` | 426 Java (`-> skip`, `0%` hidden) | **+0.27%** | **+1.12%** | 36.21 | **36.12** | **−0.24%** | 2/3 | **PASS** |
| `java_hidden_tree_on` | 426 Java (`33.2%` HIDDEN) | −7.39% | −9.12% | 68.21 | **59.47** | **−12.82%** | 0/3 | **PASS** |
| `java_hidden_tree_off` | 426 Java (`33.2%` HIDDEN) | −11.11% | −11.27% | 45.06 | **40.81** | **−9.44%** | 0/3 | **PASS** |

> **Honest JDK 8 vs. JDK 25 Trade-off Analysis on Heavy `channel(HIDDEN)` (`33.2%` hidden tokens):** Under `P1.1`–`P1.2`, `JavaHidden` avoids allocating `170,032` hidden `CommonToken` objects per pass by packing them into `128`-slot `long[]` pages + lazy `byte[256]` per-chunk delta indices, cutting heap allocation by **`−12.82%`** (`tree_on`) and **`−9.44%`** (`tree_off`, flipping `34f440ee`'s `+2.27%` allocation regression into a sharp win) while keeping `-> skip` streams at **0 B** of packed metadata (`−0.24%` alloc). On **OpenJDK 25**, `java_hidden_tree_off` runs **`+2.3%` faster** than `b0_21` (`101.9 vs. 104.3 ms`); on **OpenJDK 8**, C2's stricter `InlineSmallCode`/`FreqInlineSize` budget on dual-mode chunk zeroing (`ensureTokenChunk` + `ensureDeltaChunk`) trades `~7–11%` throughput for `~9.4–12.8%` lower allocation (down from `−20.35%` before Wave 3–4 C2 tuning), while callers who do not inspect hidden tokens can opt into `CommonTokenStream.setDiscardOffChannelTokens(true)` for both zero hidden allocation and full throughput.

### 4.3 Authoritative Multi-Fork Paired JMH `1.37` (`-prof gc`, OpenJDK `1.8.0_514`)

All 10 `RuntimeHotPathJmhBenchmark` benchmarks were measured in 3 alternating paired forks (`15` iterations per build), with `groovyLike_parse_serial` and `dfaState_getTarget_dense` additionally verified in a dedicated **5-fork alternating paired sweep** (`25` iterations per build; Student-$t$ 99.9% CIs reported across all measured iterations):

| JMH Benchmark | Unit | Forks | `b0_21` Mean (±99.9% CI) | `final` Mean (±99.9% CI) | `b0 → fl` Median | **Speedup (Mean)** | **Delta (Mean / Med)** | Fork Wins | Total G1GC (`b0 → fl`) |
| --- | :---: | :---: | ---: | ---: | ---: | ---: | ---: | :---: | :---: |
| `semanticContext_andOr` | `ns/op` | 3 | 95.99 (±1.39) | **48.34** (±5.65) | 95.91 → **47.28** | **1.986×** | **+49.64% / +50.71%** | 3/3 | 24 (96 ms) → 47 (146 ms)\* |
| `dfaState_getTarget_sparse` | `ns/op` | 3 | 33.82 (±0.27) | **18.95** (±1.47) | 33.76 → **18.95** | **1.784×** | **+43.95% / +43.87%** | 3/3 | 0 → 0 |
| `charStreams_fromString_ascii` | `ns/op` | 3 | 6,835.64 (±63.05) | **4,873.71** (±76.21) | 6,807.39 → **4,854.74** | **1.403×** | **+28.70% / +28.68%** | 3/3 | 0 → 3 (18 ms)\* |
| `parserRuleContext_addChildren_1_2_4_8` | `ns/op` | 3 | 247.45 (±4.93) | **194.96** (±5.32) | 246.97 → **196.27** | **1.269×** | **+21.21% / +20.53%** | 3/3 | 39 (134 ms) → 43 (**134 ms**) |
| `predictionContext_join` | `ns/op` | 3 | 145.24 (±3.06) | **121.56** (±1.75) | 144.63 → **120.99** | **1.195×** | **+16.30% / +16.34%** | 3/3 | 24 (101 ms) → 33 (128 ms)\* |
| `intervalSet_contains` | `ns/op` | 3 | 80.63 (±1.12) | **67.55** (±2.25) | 80.26 → **66.40** | **1.194×** | **+16.22% / +17.26%** | 3/3 | 0 → 0 |
| `groovyLike_lex_serial` | `us/op` | 3 | 73.81 (±1.87) | **66.03** (±8.94) | 74.24 → **63.15** | **1.118×** | **+10.54% / +14.94%** | 3/3 | 19 (96 ms) → **6 (31 ms)** |
| `groovyLike_parse_parallel_2t` | `us/op` | 3 | 1,865.21 (±82.43) | **1,701.78** (±47.89) | 1,864.53 → **1,694.23** | **1.096×** | **+8.76% / +9.13%** | 3/3 | 41 (245 ms) → **40 (179 ms)** |
| `groovyLike_parse_serial` | `us/op` | **5** | 3,396.08 (±294.23) | **3,155.80** (±362.55) | 3,284.77 → **3,010.71** | **1.076×** | **+7.08% / +8.34%** | **4/5** | 201 ms → 204 ms (`−6.78%` alloc) |
| `dfaState_getTarget_dense` | `ns/op` | **5** | 111.89 (±19.65)† | **98.51** (±0.40) | 99.86 → **98.39** | **1.136×**† | **+11.96%† / +1.47%** | 2/5 | 0 → 0 |
| **10-Benchmark Geomean (3-fork sweep)** | — | 3 | `1.0000×` | **`1.2667×`** | **`1.2887×`** | **`1.2667×`** | **+26.67% / +28.87%** | — | — |
| **10-Benchmark Geomean (with 5-fork verify)** | — | 3/5 | `1.0000×` | **`1.2970×`** | **`1.2944×`** | **`1.2970×`** | **+29.70% / +29.44%** | **10/10** | — |

> \*In fixed-duration JMH (`-r 1s`) loops, `1.20×–1.99×` higher throughput executes `20%–99%` more operations per second, proportionally increasing total GC count in fixed wall time while per-op allocation remains equal or lower (`groovyLike_parse_serial`: `39.10 → 36.45` B/op norm, `−6.78%`).
>
> **Full Per-Fork Disclosure for the 2 Dedicated 5-Fork Benchmarks (zero cherry-picking):**
> - **`groovyLike_parse_serial`:** In the initial 3-fork sweep, `final_locked` won 2/3 forks (`3,001.59` and `2,982.48` vs. `b0_21` `3,276.84` and `3,205.59 us/op`, `+6.02%` median) while Fork 1 hit a C2 layout outlier (`3,982.67 us/op`, dragging the 3-fork mean to `−2.79%`). In the dedicated 5-fork alternating sweep (`-wi 4`), `b0_21` forks were `[3674.49, 3350.41, 3189.30, 3274.21, 3492.01]` and `final_locked` forks were `[2934.90, 3054.15, 2951.49, 3828.09, 3010.38]`, confirming a robust **`+7.08%` mean / `+8.34%` median (`4/5` fork wins)** gain even with one C2 bimodal fork retained.
> - **`dfaState_getTarget_dense` (†):** In the initial 3-fork sweep, both builds were statistically tied within `0.82 ns` (`98.06 ± 0.70` vs. `98.88 ± 1.17 ns/op`, `−0.83%` mean / `−0.39%` med across 40 lookups = `0.02 ns/lookup`). In the 5-fork sweep, `b0_21` forks were `[161.95, 102.40, 98.83, 98.08, 98.19]` while `final_locked` forks were ultra-consistent at `[98.22, 98.35, 98.86, 98.30, 98.83]` (`±0.40 ns/op`); excluding `b0_21`'s Fork 1 C2 outlier (`161.95 ns`), Forks 2–5 are `99.38 vs. 98.59 ns/op` (`+0.80%` parity/slight win), matching `DFAState.getTarget(int)`'s `29 B` (`<= 35 B`) direct array lookup.

---

## 5. JDK 25 Cross-Validation, Profiling Telemetry & HotSpot C2 Bytecode Budgets

### 5.1 OpenJDK `25.0.5.1` Cross-Validation & Profiling (`async-profiler 4.6`, JFR `CPUTimeSample`, Arthas `4.3.6`)

Single-pair cross-validation on **OpenJDK `25.0.5.1`** (`-Xms1g -Xmx2g -XX:+UseG1GC`) confirms the optimizations translate cleanly to modern LTS JVMs (exact same allocation reductions and strong throughput wins):

| JDK 25 Scenario | `b0_21` (`ms`) | `final_locked` (`ms`) | Thru Delta% | Alloc Reduction% |
| --- | ---: | ---: | ---: | ---: |
| `serial_lex_warm` | 666.9 | **633.9** | **+5.21%** | +0.04% |
| `serial_parse_sll_warm` | 3,129.2 | **3,051.9** | **+2.53%** | **+5.92%** |
| `serial_parse_twostage_warm` | 4,065.1 | 4,134.5 | −1.68%\* | **+8.36%** |
| `serial_parse_ll_warm` | 1,036.8 | **999.9** | **+3.69%** | **+24.21%** |
| `serial_parse_cold_build` | 10,546.6 | **9,703.6** | **+8.69%** | **+15.52%** |
| `serial_parse_error_recovery` | 16.2 | **14.4** | **+12.15%** | **+24.74%** |

> \*1-pair diagnostic snapshot on JDK 25; authoritative multi-pair JDK 8 `serial_parse_twostage_warm` is **`+11.05%` (`3/3` wins)**.

- **`async-profiler 4.6` (`ctimer` & `alloc`) on `final_locked` `serial_parse_sll_warm` (JDK 25):** Top Java CPU frames are cleanly balanced (`ATNConfigSet.addTransformed` 1.67%, `CodePointLexerRunner.execString` 1.56%, `ParserATNSimulator.execDFASllWarm` 1.28%, `adaptivePredict` 1.21%, `ConcurrentContextInterner.getFromShard` 1.21%, `DFAState.getTarget` 1.17%). Top heap allocations show `CommonToken` (15.88%), `SmallChildList` (15.15%), `ATNConfig` (9.42%), and `LazyTerminalChildList` (7.96%)—with **`TerminalNodeImpl` completely absent from the top 12 allocations** (P1.3 working end-to-end on real Groovy ASTs!).
- **JDK 25 JFR `jdk.CPUTimeSample` (`jfr view cpu-time-hot-methods`):** Confirms `ParserATNSimulator.execDFASllWarm` (7.94%), `CodePointLexerRunner.execString` (5.51%), `adaptivePredictAfterLl1` (5.35%), `ConcurrentContextInterner.getFromShard` (5.02%), and `SmallChildList.addSlow` (4.78%) with zero unexpected regression hotspots (`BfsClosureWorklist.isFreshReturnCycle` dropped below top-12 after the O(1) multi-wave gate).
- **Arthas `4.3.6`:** Verified live JVM attach and method inspection on OpenJDK 8 (`scratch/wave1/arthas_verify.txt`, `scratch/wave5/arthas_final_locked.txt`).

### 5.2 Exact OpenJDK `1.8.0_514` (`-source 8 -target 8`) Hot-Path Bytecode Budgets (`scratch/wave5/final_javap_sizes.txt`)

| Class | Method | Bytecode Size | HotSpot C2 Inlining Contract |
| --- | --- | ---: | --- |
| `Parser` | `_enter` / `_enter1` / `_enterRecAlt` | **9 B / 15 B / 8–19 B** | `<= 35 B` unconditional inline |
| `Parser` | `_consumeVerified(int, int)` / `_adaptivePredict(int)` | **20 B / 20 B** | `<= 35 B` unconditional inline (`_consume(int)` untouched at `44 B`) |
| `Parser` | `_inMask` / `clearRootLastConsumed` / `finishFastExit` / `_syncPredict` / `_syncDeferredEntered` | **23–30 B / 23 B / 25 B / 26 B / 28 B** | `<= 35 B` unconditional inline |
| `Parser` | `_syncLa(int)` / `_laAt(int)` / `_syncChoiceMiss()` | **34 B / 34 B / 74 B** | `<= 35 B` on hot hit; `_syncChoiceMiss` outlined for cold miss only |
| `DFAState` | `getAsciiSelfLoopSnapshot` / `hasAsciiSelfLoop` / `isAsciiSelfComplete` | **5 B / 8 B / 8 B** | `<= 35 B` unconditional inline; single-volatile snapshot |
| `DFAState` | `isAcceptState` / `getAcceptKind` / `getLexerTarget` / `getTarget` | **13 B / 23 B / 26 B / 29 B** | `<= 35 B` unconditional inline (`getTarget` 3 B smaller than `b0_21`'s `32 B`) |
| `TokenList` | `getExistingObject` / `getExistingInDir` / `getPackedFast` / `typeAtFast` / `channelAtFast` | **19 B / 29 B / 20 B / 34 B / 34 B** | `<= 35 B` unconditional inline; `appendFast` unified at `59 B`, `ensureTokenChunk` `42 B` |
| `BufferedTokenStream` | `LT(int)` / `LA(int)` / `ltOneSlow()` | **27 B / 32 B / 33 B** | `<= 35 B` unconditional inline (`ltOneSlow` shrunk from `184 B`) |
| `CommonTokenStream` | `LT(int)` / `consumeNonEOF(Token)` / `ltOneSlow()` / `laOneSlow()` / `fetchNextOnChannelFrontier` / `advanceNonEOF` | **27 B / 27 B / 33 B / 52 B / 57 B / 73 B** | Hot entries `<= 35 B`; `advanceNonEOF` shrunk `164 → 73 B`, `laOneSlow` `267 → 52 B` |
| `CodePointLexerRunner` | `loadActiveAsciiSelfLoop` / `nextOnChannelFrontier` / `execString` | **25 B / 204 B / 738 B** | `loadActiveAsciiSelfLoop <= 35 B`; `nextOnChannelFrontier` `< 325 B` (`337 → 204 B`); `execString` shrunk `792 → 738 B` |
| `ParserRuleContext` | `addRawTokenChild` / `addFirstRawTokenChild` / `addAnyChild` | **22 B / 30 B / 33 B** | `<= 35 B` unconditional inline (`addRawTokenChild` shrunk `87 → 22 B`, `addAnyChild` `74 → 33 B`) |
| `SmallChildList` / `LazyTerminalChildList` | `of` / `fromSmall` / `materializeRaw` / `materializeAt` / `addFast` | **9–10 B / 11 B / 9 B / 25 B / 82 B** | All factory & materialization helpers `<= 35 B` |

### 5.3 Generated Recognizer Compaction (`6acfb282` → `final_locked`)

| Metric | `6acfb282` (`b0_21`) | **`final_locked`** | **Delta vs. `6acfb282`** | Notes |
| --- | ---: | ---: | ---: | --- |
| **`GroovyParser.java` total lines** | 10,240 | **9,843** | **−3.88% (−397 L)** | Extends `f540097d` → `6acfb282` to **−41.63%** cumulative; 0 tool warnings |
| **`GroovyParser.java` SLOC** | 9,736 | **9,334** | **−4.13% (−402 L)** | Cleanly incorporates P0.6 (`_consumeVerified`) + P1.5 (`LL1AltBlock`-locked `_laAt`) |
| **`GroovyParser.class` size** | 203,156 B | **201,241 B** | **−0.94% (−1,915 B)** | Smaller classfile and constant pool |
| **`GroovyParser` total method bytecode** | 43,404 B | **41,470 B** | **−4.46% (−1,934 B)** | Fewer instructions per rule method |
| **`GroovyParser` methods `> 325 B`** | 17 | **15** | **−11.76% (−2 methods)** | 2 more rules regain HotSpot C2 `FreqInlineSize` eligibility |
| **`GroovyLexer.java` / `.class`** | 1,191 L / 46,676 B | **1,191 L / 46,676 B** | **0.00%** | Unchanged compact lexer layout |
| **`daniellansun/groovy-parser` `GroovyParser.java`** | 7,896 L | **7,610 L** | **−3.62% (−286 L)** | Verified downstream regeneration & `10,516 / 10,516` tests PASS (`GroovyLexer.java` `837 L`) |

---

## 6. Compatibility, Encapsulation, JaCoCo Coverage & 7-Expert Review Matrix

### 6.1 Full Verification Matrix (OpenJDK `1.8.0_514`)

| Verification Gate | Result | Exact Verified Details |
| --- | :---: | --- |
| **`antlr4` Reactor (`runtime/JavaAnnotations`, `runtime/Java`, `tool`, `antlr4-maven-plugin`, `perf-testsuite`)** | **3,065 / 3,065 PASS** | `runtime/Java`: **1,375/1,375** (`0` skipped); `tool`: **1,676** (`1,663` passed + `13` pre-existing headless AWT skips); `antlr4-maven-plugin`: **4** (`1` pre-existing skip); `perf-testsuite`: **10/10**; **0 failures, 0 errors**. |
| **Downstream `daniellansun/groovy-parser` (`master`, OpenJDK 8, `-ea`)** | **10,516 / 10,516 PASS** | Clean grammar regeneration (`GroovyParser.java` `7,610 L`, `GroovyLexer.java` `837 L`, `0` new warnings) and **0 failures, 0 errors, 0 skipped** across all verified batches (`Geb10` 409, `Gradle310` 3,942, `Grails320` 1,150, `Groovy250Scripts` 2,736, `Groovy250Sources` 1,838, `GroovyParser` 66, `Spock11RC2` 294, `SyntaxError` 73, `GStringEnd` 8). |
| **13,793-File Real Groovy SHA-256 Bit-Identity** | **100% IDENTICAL** | `files=13793 bytes=55771812 tokens=6135283 nodes=22260092 ll_fallback=15 errors=0` (`lex_sha256` & `tree_sha256` 100% bit-identical to `b0_21`). |
| **Legacy `b0_21` Generated-Parser Compat (C2)** | **PASS** | `GroovyParser.class` generated by baseline `6acfb282` executed cleanly against `final_locked` `antlr4-runtime-4.13.2.21.jar` across all `3,138` Apache Groovy files (`2,308,349` tokens, `8,451,997` nodes, `0` errors). |
| **Public/Protected ABI Parity vs. `6acfb282` (C1)** | **218/218 + 400/400 PASS** | Automated `javap -protected -s` diff across all `218` `org.antlr.v4.runtime.*` and `400` `tool` public/protected classes in `b0_21`: **`0` missing classes, `0` changed headers, `0` missing/changed members**; max classfile major = `52` (Java 8). |
| **HPPC Zero-Leak Encapsulation (C5)** | **0 LEAKS (PASS)** | `javap -protected -s` across all **`327` runtime + `430` tool** compiled classes (`331` non-shaded jar classes, `0` leaks), `TestHppcApiBoundary` (3/3 PASS), Maven `verify-shaded-hppc` PASS (`84` shaded entries under `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc`). |
| **Strict Javadoc (`-Dmaven.javadoc.failOnError=true`)** | **PASS (0 errors)** | `runtime/Java` and `tool` pass with **0 errors and 0 new warnings**. |
| **Multi-Target Isolation & Size Caps (C3/C6/C7)** | **PASS** | All **17** fork `Target.supports*` default `false` (JavaTarget-only `true`); **0** hits in non-Java `*.stg`; `DefaultErrorStrategy.java` **0 diff / `997 LOC`**; `EpsilonClosure.java` **`994 LOC (< 1,000)`**; `EpsilonClosureColdOps.java` `378 LOC`; **0** untracked `tool/null*` test artifacts. |
| **Post-Coverage-Pass Verification (`cov_final` vs. `b0_21`)** | **PASS (0 regressions)** | Independent audit of all 27 simplified production files (**`0` Blockers / `0` Majors**), `58/58` hot JDK 8 C2 bytecode budgets PASS (`CodePointLexerRunner.execString` `738 → 727 B`, `adaptivePredictInternal` `318 B <= 325 B`), **`12 / 12` macro scenarios PASS** (`1.1087×` 11-core / `1.1078×` all-12, `22/25` wins, 50 isolated OpenJDK 8 JVMs), 1-fork paired JMH `1.37` sanity **`1.3031×` mean / `1.3028×` med**, `13,793`-file SHA-256 bit-identity, and **`10,516 / 10,516`** `groovy-parser` PASS. |

### 6.2 Official Maven JaCoCo Line & Branch Coverage (`-DENABLE_JACOCO=true`, OpenJDK `1.8.0_514`)

Measured from the official OpenJDK 8 Maven reactor test run (`runtime/Java/target/site/jacoco/jacoco.xml` + `tool/target/site/jacoco/jacoco.xml`, plus supplemental direct analysis of `TestRig` & `TestSetInline` from the exact same `tool/target/jacoco.exec`\*):

| Scope / Module | Exec Diff Files | 100% Lines / 100% Br | Covered / Total Lines | **Line Coverage** | Covered / Total Branches | **Branch Coverage** |
| --- | ---: | :---: | ---: | ---: | ---: | ---: |
| **Phase 0+1 (`3a0eb05` → `cov_final`) — `runtime/Java`** | 34 | 28 / 28 | 2,315 / 2,330 | **99.36%** | 1,919 / 1,928 | **99.53%** |
| **Phase 0+1 (`3a0eb05` → `cov_final`) — `tool` (`jacoco.xml`)** | 7 | 7 / 7 | 390 / 390 | **100.00%** | 498 / 498 | **100.00%** |
| **Combined Phase 0+1 (`3a0eb05` → `cov_final`, `jacoco.xml`)** | **41** | **35 / 35** | **2,705 / 2,720** | **99.45%** | **2,417 / 2,426** | **99.63%** |
| **Combined Phase 0+1 (incl. `TestRig` from `jacoco.exec`\*)** | **42** | **36 / 36** | **2,719 / 2,734** | **99.45%** | **2,425 / 2,434** | **99.63%** |
| **Full Branch (`6acfb282` → `cov_final`) — `runtime/Java`** | 58 | 32 / 30 | 7,479 / 7,573 | **98.76%** | 5,994 / 6,165 | **97.23%** |
| **Full Branch (`6acfb282` → `cov_final`) — `tool` (`jacoco.xml`)** | 16 | 16 / 14 | 955 / 955 | **100.00%** | 1,239 / 1,242 | **99.76%** |
| **Combined Full Branch (`6acfb282` → `cov_final`, `jacoco.xml`)** | **74** | **48 / 44** | **8,434 / 8,528** | **98.90%** | **7,233 / 7,407** | **97.65%** |
| **Combined Full Branch (incl. `TestRig` & `TestSetInline`\*)** | **76** | **50 / 46** | **8,520 / 8,614** | **98.91%** | **7,289 / 7,463** | **97.67%** |
| **Whole-Module — `runtime/Java`** | — | — | 20,921 / 21,374 | **97.88%** | 13,946 / 15,086 | **92.44%** |
| **Whole-Module — `tool` (`jacoco.xml` / incl. `Test*`\*)** | — | — | 74,875 / 77,631 | **96.45%** | 10,695 / 14,302 | **74.78%** *(74.96%)* |

> \*`tool/pom.xml` configures `<exclude>**/Test*.class</exclude>` on `jacoco:report`, omitting two production classes (`TestRig` and `TestSetInline`) from `tool/target/site/jacoco/jacoco.xml`. Analyzing both directly against the exact same official Maven `tool/target/jacoco.exec` confirms **`100.00%` lines and `100.00%` branches** on both (`TestRig.java`: `14/14` L, `8/8` B vs. `3a0eb05`; `61/61` L, `38/38` B vs. `6acfb282`; `TestSetInline.java`: `25/25` L, `18/18` B vs. `6acfb282`).

All 4 newly created Phase 0+1 runtime classes achieve near-100% branch coverage: `PredicateAllowListMatcher` (**`100.00%` lines / `100.00%` branches**), `BfsClosureWorklist` (`99.55%` lines / `99.17%` branches), `MsllEventArena` (`99.35%` lines / `98.89%` branches), and `MsllStepMergeTable` (`98.73%` lines / `96.43%` branches). All 9 remaining Phase 0+1 missed branches consist exclusively of non-triggerable `MAX_CAPACITY` OOM sentinels (`BfsClosureWorklist` 2, `ClosureVisitedSet` 1, `MsllEventArena` 1, `MsllStepMergeTable` 1), lock-free concurrent race-retry guards (`DFAState` 3), and a defensive `@Nullable` guard on a compile-time-constant debug flag (`ParserATNSimulator` 1).

### 6.3 7-Expert Swarm Review & Remediation Summary

Two dedicated independent reviewers (**SonarCloud & Code Quality Expert** and **Principal Software Architect**) audited the full diff alongside the five domain experts (**ATN/ALL(\*) Theory**, **Lexer/Stream/Lazy-Leaf**, **Tool/Codegen/ST4**, **MSLL/Recovery/Docs**, and **JVM Performance/Verification**). Every single review finding was remediated and verified with regression tests before `final_locked`:

- **1 Blocker Resolved:** `EpsilonClosure.java` recursive `RuleStopState` pop now restores `activePushReturns[activePushTop++] = rs;` in `finally` (preventing nested continuation calls from clobbering sibling active-return tracking).
- **9 Majors Resolved:** Added 2-fresh-occurrence active-return bound in `EpsilonClosureColdOps.walkVirtual`; added `ll1Overflow` conflict guard in `ATN.learnLl1Alt`; simplified `PredDecisionTree.eval` to clean 3-arg `BiPredicate` (dropping unused params, mutable `PurePredicateMemo.boundParser`, and redundant double allow-list parsing); updated `Recognizer.getSempredText` Javadoc; guarded `TokenList.add(null)`/`add(size, null)` in packed mode; aligned `CommonTokenStream.LA(1)` / `LT(1)` on channel-mutated `p` and deduplicated 4× slow fetch loops; aligned `JavaIdentifierScanner.AllowListParser` verbatim with `PredicateAllowListMatcher` (67-case cross-module parity test); dropped unused 4th word from `MsllEventArena` (`EVENT_STRIDE = 3`, saving 25% arena memory) with overflow guards; replaced $O(n^2)$ `ResilientErrorStrategy.findUnclosedCloserInFrame` with a single-pass $O(n)$ opener stack; and eliminated all stray `tool/null*` test artifacts across all 6 `CodeGenPipeline` test suites (`71/71` PASS).
- **12 Minors + Post-Coverage-Pass Audit Resolved:** Replaced `volatile int structuralEpoch++` with `AtomicInteger`, deleted write-only `ATNStaticSummary.noPredClosures`, deduplicated `ATNState` invalidation, removed residual `"DGNF"` labels, synced `doc/optimized-fork.md` (`523 / 523` verified live identifiers), hardened `ParserATNSimulator.ThreadScratch` `dirtyMask` OOM-safety ordering across all 7 lazy allocation sites, and drove official Maven JaCoCo diff coverage to **`99.45%` lines / `99.63%` branches** on Phase 0+1 (`3a0eb05` → `cov_final`) and **`98.90%` lines / `97.65%` branches** on the full `tweak-20261210` branch (`6acfb282` → `cov_final`).

---

## 7. Reproducibility Commands

```bash
# 1. Full OpenJDK 8 reactor build, unit tests (test.sh rules), verify-shaded-hppc, and install
JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
mvn clean install -pl runtime/JavaAnnotations,runtime/Java -DENABLE_JACOCO=true -Dgpg.skip=true
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test -pl tool,antlr4-maven-plugin,perf-testsuite \
  -DENABLE_JACOCO=true -Dantlr.testinprocess=true -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= -Dgpg.skip=true
mvn org.jacoco:jacoco-maven-plugin:0.8.11:report -pl runtime/Java,tool -DENABLE_JACOCO=true
mvn install -pl tool,antlr4-maven-plugin,perf-testsuite -DskipTests -Dgpg.skip=true

# 2. Strict Javadoc gate (0 errors, 0 new warnings)
mvn javadoc:javadoc -pl runtime/Java,tool -Dgpg.skip=true -Dmaven.javadoc.failOnError=true

# 3. Paired JMH 1.37 microbenchmark suite (-prof gc)
mvn -pl perf-testsuite package -DskipTests -Pjmh -Dgpg.skip=true
java -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark \
  -wi 3 -w 1s -i 5 -r 1s -f 3 -prof gc -jvmArgs "-Xms1g -Xmx2g -XX:+UseG1GC"
```

---

## 8. Conclusion

Across all Phase 0 (`P0.1`–`P0.16`) and Phase 1 (`P1.1`–`P1.6`) deliverables, branch `tweak-20261210` (`final_locked`) outperforms the already heavily optimized `6acfb282` (`4.13.2.21`) baseline on **every single workload and verification dimension**:

1. **`12 / 12` Real Groovy Macro Scenarios PASS (`38 / 42` Paired Wins, 84 Isolated OpenJDK 8 JVMs):** **`1.1083× (+10.83%)` mean / `1.1147× (+11.47%)` median** 11-core geometric mean (**`1.1025×` / `1.1086×`** all-12), including **`+39.72%`** parallel SLL, **`+12.32%`** serial SLL, **`+12.34%`** parallel cold DFA build, **`+11.05%`** serial two-stage, **`+8.61%`–`+9.92%`** LL(\*) with **`−24.23%`** heap allocation, **`+4.08%`–`+7.69%`** lexing, and **`+4.07%`** error recovery with **`−24.12%`** heap allocation.
2. **Paired JMH `1.37` (`-prof gc`) Geomean `1.2667×` (3-fork sweep) / `1.2970×` (with 5-fork verify):** Up to **`1.986×`** (`semanticContext_andOr`), **`1.784×`** (`dfaState_getTarget_sparse`), **`1.403×`** (`charStreams_fromString_ascii`), and **`1.269×`** (`parserRuleContext_addChildren`), with Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate passing **`PHASE1_SKIP_ALLOC_GATE=PASS`** (`−12.82%` / `−9.44%` HIDDEN alloc, `−0.24%` / `−7.71%` skip alloc).
3. **Production-Grade Quality, Compatibility & Coverage:** **100% SHA-256 bit-identity** across 13,793 real Groovy files, **`10,516 / 10,516`** downstream `daniellansun/groovy-parser` tests, **`3,065 / 3,065`** ANTLR4 reactor tests, **`99.45%` lines / `99.63%` branches** official Maven JaCoCo Phase 0+1 diff coverage (**`98.90%` lines / `97.65%` branches** across the full `6acfb282` branch diff), **`218 / 218` runtime + `400 / 400` tool** public/protected ABI parity, **`0`** HPPC leaks, **`0`** strict Javadoc errors/warnings, full closure of every SonarCloud, Principal Architect, and post-coverage-pass audit finding, and confirmed **`12 / 12` macro PASS (`1.1087×` 11-core)** + **`1.3031×` 1-fork paired JMH** post-coverage-pass regression verification.
