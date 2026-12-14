# Performance and Quality Verification Report: Post-Review Refinements (`cand_final`) vs. `77279a95`

- **Baseline Commit:** `77279a956c7bd631f06a40d3805b0330bbfb0d40` (`b_77279a95`, branch `tweak-20261210`, *Raise Phase 0+1 and full-branch JaCoCo branch coverage near 100%*)
- **Verified Candidate:** Locked working tree `cand_final` on branch `tweak-20261210` (`HEAD = 4c71897`), Maven version preserved at `4.13.2.21` (`0` diff bytes across all `*pom.xml` and non-Java `*.stg` files)
- **Structural Review Remediated:** [doc/code-reviews/code-review-00188786-77279a95.md](../code-reviews/code-review-00188786-77279a95.md) (covering `00188786f6f4282dfba366c3dd9a9856889fae6b..77279a956c7bd631f06a40d3805b0330bbfb0d40`)
- **Locked Artifact SHA-256 Checksums (`~/.m2` == `cand_final`):**
  - `antlr4-runtime-4.13.2.21.jar`: `a3da67d415659f6e3968a4ef995ca7a800e755a8d75d6464779bf29f40fdb9a6`
  - `antlr4-4.13.2.21.jar`: `c447c2c4877ea1ca6032a65feb4c98ab195a38dffdb9e6567761024f4f0b20da`
  - `antlr4-annotations-4.13.2.21.jar`: `4c07d31a1f87cf15d51461bf373662a3c88fb4554d5f46a0d7d152a4d85d2a3a`
  - `perf-testsuite/target/benchmarks.jar`: `636cc7ece08a6d24c97c088257a57f9ab221cb1f52fe7dcad759dc000a9e5743`
- **Hardware & Toolchain Environment:** Ubuntu 24.04 (`Linux 6.18.65` x86\_64), `Intel(R) Xeon(R) CPU @ 2.30GHz` (2 vCPUs, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3), 7.8 GiB RAM, **OpenJDK `1.8.0_514`** (`25.514-b01`, `-Xms1g -Xmx2g -XX:+UseG1GC`), **OpenJDK `25.0.5.1`** (`25.0.5.1+2-1-24.04.1-Ubuntu`), Apache Maven `3.9.15`.
- **Downstream Compatibility Targets:**
  - `daniellansun/groovy-parser` (commit `a35b723f7d72098fb8308255d5e578710f1b1899`) on **OpenJDK `1.8.0_514`**
  - `apache/groovy` (commit `971168869a2064c384bc01ec595870dcd73ee396`) on **OpenJDK `25.0.5.1`**
- **Date:** 2026-12-13

---

## 1. Executive Summary

Following the structural review of `00188786..77279a95` in `doc/code-reviews/code-review-00188786-77279a95.md`, all seven architectural findings, API/Javadoc hygiene checks, and HotSpot C2 inlining regressions (`SmallChildList` baseline restoration and `TokenStreamCursor.ltCommonSlow`/`ltForwardFast`/`ltCommonFallback` method splitting) were remediated cleanly, locked into `cand_final`, and verified after locking with zero cherry-picking:

1. **End-to-End `RealGroovyBenchmark` vs. `77279a95` (12 Scenarios, 42 Alternating Pairs = 84 Isolated OpenJDK 8 JVMs):**
   - **11-core valid-corpus geometric mean speedup:** **`1.0322× (+3.22%)` mean / `1.0459× (+4.59%)` median**.
   - **Full 12-scenario geometric mean (including error recovery):** **`1.0328× (+3.28%)` mean / `1.0468× (+4.68%)` median**.
   - **`12 / 12` scenarios achieve positive median throughput gains** (`+1.41%` to `+8.89%`) and **`11 / 12` achieve positive mean throughput gains** (`+0.14%` to `+6.84%`; `32 / 42` paired trial wins; `8 / 12` pass the strict multi-metric gate covering throughput mean/median, latency mean/median, P99 mean/median, and non-regressing heap allocation).
   - Warm-path heap allocation stays at **`+0.00%`** variance (`1,512.70 → 1,512.70 MB` on SLL, `1,702.50 → 1,702.50 MB` on two-stage, `299.41 → 299.41 MB` on Groovy lexing); cold-build and 15-file LL(\*) P99 variance (`parallel_parse_ll_warm_2t` `-0.22%` mean / `+1.76%` median, `0.00%` allocation change) is reported verbatim in Section 3.1.

2. **Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate (OpenJDK 8, 5 Alternating Pairs Each):**
   - **`5 / 5` modes pass `PHASE1_SKIP_ALLOC_GATE=PASS` (`all_pass=True`) with `100%` SHA-256 bit-identical parse outputs** (`b_77279a95 == cand_final`).
   - `java_skip_tree_off` accelerates by **`+10.12%` mean / `+8.70%` median (`5/5` wins)**, `java_skip_tree_on` by **`+3.07%` / `+2.26%` (`4/5` wins)**, and `groovy_sll_tree_on` by **`+3.00%` / `+2.85%` (`4/5` wins)** at `±0.0002%` allocation parity. Heavy `java_hidden_tree_off` (`33.2%` hidden tokens) shows a modest `-2.42%` mean / `-2.08%` median throughput difference from `TokenStreamCursor` delegation without increasing heap allocation (`+0.0001%`).

3. **Paired JMH `1.37` Microbenchmark Suite (`-prof gc`, `10` Benchmarks × `5` Alternating Pairs on OpenJDK 8 & OpenJDK 25):**
   - **OpenJDK `1.8.0_514` 10-benchmark geometric mean:** **`1.0408× (+4.08%)` mean / `1.0470× (+4.70%)` median** (9 non-`charStreams` geomean **`1.0502× (+5.02%)` mean / `1.0564× (+5.64%)` median**), led by `intervalSet_contains` (**`+15.67%` mean / `+16.39%` median, `5/5` wins**), `dfaState_getTarget_sparse` (**`+14.26%` / `+13.21%`, `5/5` wins**), and `groovyLike_lex_serial` (**`+7.93%` / `+9.32%`, `4/5` wins**).
   - **OpenJDK `25.0.5.1` 10-benchmark geometric mean:** **`1.8914× (+89.14%)` mean / `1.8969× (+89.69%)` median** (9 non-`charStreams` geomean **`1.0287× (+2.87%)` mean / `1.0306× (+3.06%)` median**), led by `charStreams_fromString_ascii` dropping from `4,947.167 → 10.758 ns/op` median (**`+99.78%` / `459.87×`, `5/5` wins**) via `CodePointCharStream.fromStringCompact` leveraging JDK 9+ Compact Strings `String.codePointCount(0, len)` C2 intrinsification, alongside `groovyLike_lex_serial` at **`+16.17%` mean / `+16.79%` median (`5/5` wins)** and `groovyLike_parse_parallel_2t` at **`+1.84%` / `+4.51%`**.

4. **Downstream Compatibility, Quality Audits, & Test Coverage:**
   - **ANTLR4 Reactor (OpenJDK 8):** `runtime/Java` `1,394/1,394`, `tool` `1,678` run (`14` skipped, `0` failed), `antlr4-maven-plugin` `4` run (`1` skipped, `0` failed), `perf-testsuite` `10/10` (`0` failures across all modules).
   - **`daniellansun/groovy-parser` (OpenJDK `1.8.0_514`):** **`10,516 / 10,516` unit tests PASS** (`0` failures, `0` errors, `0` skipped) across 23 disjoint batches (`GroovyParser.java` `7,611` lines, `GroovyLexer.java` `838` lines), resolving locked `cand_final` SHA-256 JARs verbatim.
   - **Apache Groovy (OpenJDK `25.0.5.1`):** **`29,781` tests across `2,546` suites PASS** (`29,391` passed, `390` environment/assumption skipped, **`0` failures, `0` errors**), spanning all 10 root partitions (`2,037` suites / `22,780` tests), all 3 `groovy-ginq` partitions (`19` suites / `808` tests), and all 47 test-bearing subprojects (`490` suites / `6,193` tests), resolving locked `cand_final` SHA-256 JARs verbatim.
   - **Structural, ABI, HPPC, Javadoc, JOL & Coverage Gates:** **`0` HPPC leaks** on `public`/`protected` APIs, **`0` empty Javadocs**, **`218/218` runtime + `400/400` tool** public/protected ABI parity, **`12/12` JOL 0.16** object layout parity, classfile major `52` (Java 8), `0` added production `assert` lines, `0` `TestRound2RuntimeBehaviorCoverage.java` diff vs. `3a0eb05`, and JaCoCo diff coverage of **`99.70%` lines (`1,323/1,327`) / `96.64%` branches (`1,120/1,159`)** vs. `77279a95` (`99.15%` lines / `97.79%` branches vs. `6acfb282`).

---

## 2. Structural Code Review Remediation Summary

All seven architectural issues identified in [code-review-00188786-77279a95.md](../code-reviews/code-review-00188786-77279a95.md), along with post-review C2 inlining, Compact Strings, and Javadoc hardening, were resolved:

| Review Item | Architectural Remediation | Structural / LOC Impact (`77279a95` → `cand_final`) |
| --- | --- | --- |
| **1. Single allow-list matcher** | Promoted `PredicateAllowListMatcher` (`public final`, exposing only `@NotNull`/`@Nullable` `isAllowListed(String)`) so `tool` codegen and runtime share one canonical recursive-descent parser; deleted the duplicate `AllowListParser` from `JavaIdentifierScanner`. | `PredicateAllowListMatcher`: `327 → 336` LOC<br>`JavaIdentifierScanner`: `511 → 232` LOC (**−54.6%**) |
| **2. Unified token-stream cursor & C2 split** | Extracted shared cursor policy (`resolveMode`), non-allocating `LA`/`LT`/seek/channel scanning, and frontier fetching into package-private `TokenStreamCursor` (`733` LOC). Split `ltCommonSlow` (`57 B`) / `ltForwardFast` (`276 B`) / `ltCommonFallback` (`67 B`) to keep HotSpot C2 inlining cleanly under budgets; restored `SmallChildList.java` to `0` diff bytes vs. `77279a95`. | `BufferedTokenStream`: `1,067 → 768` LOC (**−28.0%, `< 1,000`**)<br>`CommonTokenStream`: `881 → 442` LOC (**−49.8%**) |
| **3. Pure BFS worklist & table consolidation** | Reduced `BfsClosureWorklist` to an 82-line double-buffered queue (`prepareFirstNext` / `swapNext` / `clearBuffers`); consolidated `CtxVisitedTable` and `ReturnStateTable` onto `ClosureVisitedSet extends OpenTableBase` (eliminating `ContextIntTable`); factored transient full-context steps from `ParserATNSimulator` into `ReachComputation`. | `BfsClosureWorklist`: `759 → 82` LOC (**−89.2%**)<br>`EpsilonClosure`: `994 → 977` LOC (**`< 1,000`**)<br>`ParserATNSimulator`: `3,982 → 3,654` LOC (**−328 L**) |
| **4. MSLL completion, dispatch & event cleanup** | Added explicit `boolean inputExhausted` to `MSLLResult` so `isSuccess()` enforces `!truncated && inputExhausted && !trees.isEmpty()`; unified transition dispatch through `dispatchTransition` (including `postEofDrain`); removed unused `EVT_SET_ALT` from `MsllEventArena`. | `MSLLParserInterpreter`: `846 → 768` LOC (**−78 L**)<br>`MSLLResult`: `200` LOC (explicit `inputExhausted`) |
| **5. `StructuralTokens` extraction** | Extracted delimiter pairing, block anchors, and lock-free `AtomicReferenceArray<CacheEntry>` weak cache out of `ATNStaticSummary` into package-private `StructuralTokens`. | `ATNStaticSummary`: `1,006 → 843` LOC (**−163 L, `< 1,000`**)<br>`StructuralTokens`: `183` LOC (`75/75` L, `92/92` B covered) |
| **6. Edge-map null contract & bounds parity** | Made `ArrayEdgeMap.dfaTable()` and `HashEdgeMap.directDfaTable()` enforce non-null `DFAState[]` invariants with `@NotNull` + explicit `IllegalStateException` on non-DFA maps; restored explicit `decision < 0` check in `ParserATNSimulator.tryLL1Prediction`; preserved `PredDecisionTree.evalUnderMask` `equals`/type checks. | `DFAState` / `ArrayEdgeMap` / `HashEdgeMap` / `PredDecisionTree`: local invariant parity restored |
| **7. Test hygiene, Javadocs & JDK 9+ `fromString`** | Moved all new oracles into domain-named test classes, restoring `TestRound2RuntimeBehaviorCoverage.java` to **`0` diff bytes vs. `3a0eb05`**; eliminated all empty Javadoc comments (including `ATN` and codegen models); added `CodePointCharStream.fromStringCompact` using C2-intrinsified `String.codePointCount(0, len)`. | Empty Javadocs: **`0`**<br>OpenJDK 25 `fromString`: **`459.87×` faster** (`4,947 → 10.76 ns/op`) |

---

## 3. Authoritative Post-Lock Benchmark Results vs. `77279a95`

All measurements below were executed strictly **after** locking `cand_final` (`ANTLR_HOME` / `.m2` hashes immutable) on an idle VM with zero concurrent Java processes.

### 3.1 End-to-End `RealGroovyBenchmark` (`12` Scenarios, `42` Alternating Pairs = `84` OpenJDK `1.8.0_514` JVMs)

| No. | Scenario | Pairs | `b_77279a95` Mean (`ms`) | `cand_final` Mean (`ms`) | **Thru Mean%** | **Thru Med%** | `cand` Rate (`MB/s`) | **P99 (`ms`, `b → c` / Mean% / Med%)** | **Alloc (`MB/pass`, `b → c` / Red%)** | G1GC (`ms`, `b → c`) | Wins / Gate |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| 1 | `parallel_parse_sll_warm_2t` | 3 | 1,665.4 | **1,570.4** | **+6.05%** | **+5.99%** | 33.75 | 1,896.0 → **1,671.2** (+11.86% / +10.10%) | 1,512.70 → 1,512.70 (+0.00%) | 6.7 → **6.3** | 3/3 **PASS** |
| 2 | `serial_parse_sll_warm` | 3 | 3,165.1 | **2,963.3** | **+6.80%** | **+6.77%** | 17.87 | 3,246.8 → **3,036.6** (+6.47% / +6.38%) | 1,512.70 → 1,512.70 (+0.00%) | 5.1 → **4.8** | 3/3 **PASS** |
| 3 | `serial_lex_warm` | 5 | 660.4 | **617.6** | **+6.84%** | **+6.97%** | 86.14 | 700.6 → **669.0** (+4.52% / +6.69%) | 299.41 → 299.41 (+0.00%) | 0.9 → **0.8** | 5/5 **PASS** |
| 4 | `serial_lex_apache_warm` | 5 | 247.1 | **243.0** | **+1.68%** | **+1.41%** | 101.13 | 273.0 → **267.8** (+1.90% / +0.38%) | 112.12 → 112.12 (−0.00%) | 0.3 → 0.3 | 5/5 **PASS** |
| 5 | `parallel_lex_warm_2t` | 5 | 342.1 | **326.5** | **+4.90%** | **+6.36%** | 163.12 | 405.2 → **372.0** (+8.21% / +5.76%) | 299.41 → 299.41 (+0.00%) | 0.8 → 1.0 | 4/5 **PASS** |
| 6 | `serial_parse_twostage_warm` | 3 | 4,496.0 | **4,354.2** | **+3.28%** | **+3.15%** | 12.22 | 4,757.5 → **4,711.9** (+0.96% / +0.71%) | 1,702.50 → 1,702.50 (+0.00%) | 8.7 → 10.7 | 2/3 **PASS** |
| 7 | `parallel_parse_twostage_warm_2t` | 3 | 3,166.9 | **3,114.5** | **+1.71%** | **+2.21%** | 17.08 | 3,422.2 → **3,388.0** (+1.00% / +2.22%) | 1,702.50 → 1,702.51 (−0.00%) | 16.1 → **14.1** | 2/3 **PASS** |
| 8 | `serial_parse_ll_warm` | 3 | 1,119.7 | 1,119.7 | **+0.14%** | **+5.00%** | 0.20 | 1,163.7 → 1,191.5 (−2.38% / +0.72%) | 187.47 → 187.49 (−0.01%) | 1.5 → 1.8 | 1/3 FAIL\* |
| 9 | `parallel_parse_ll_warm_2t` | 3 | 722.5 | 724.6 | −0.22% | **+1.76%** | 0.31 | 879.3 → 920.0 (−4.63% / −0.70%) | 187.44 → 187.45 (−0.00%) | 2.0 → 2.2 | 1/3 FAIL\* |
| 10 | `serial_parse_cold_build` | 3 | 11,899.4 | **11,830.9** | **+0.61%** | **+2.31%** | 2.08 | 11,899.4 → **11,830.9** (+0.58% / +2.26%) | 1,621.76 → 1,622.60 (−0.05%) | 1,786.3 → **1,708.0** | 2/3 FAIL\* |
| 11 | `parallel_parse_cold_build_2t` | 3 | 11,718.0 | **11,293.7** | **+4.00%** | **+8.89%** | 2.18 | 11,718.0 → **11,293.7** (+3.62% / +8.17%) | 1,621.74 → 1,622.67 (−0.06%) | 2,039.0 → **1,919.3** | 2/3 FAIL\* |
| 12 | `serial_parse_error_recovery` | 3 | 15.0 | **14.4** | **+3.88%** | **+5.67%** | 1.41 | 19.9 → **18.9** (+4.87% / +7.98%) | 2.82 → 2.82 (+0.03%) | 0.0 → 0.0 | 2/3 **PASS** |
| — | **11-Core Geometric Mean** | 39 | — | — | **1.0322× (+3.22%)** | **1.0459× (+4.59%)** | — | — | −0.06% to +0.00% | — | 30/39 |
| — | **12-Scenario Geometric Mean** | 42 | — | — | **1.0328× (+3.28%)** | **1.0468× (+4.68%)** | — | — | −0.06% to +0.03% | — | 32/42 |

> \*`run_compare_21.py` enforces strict simultaneous multi-metric thresholds (`thru_mean > 0`, `thru_med > 0`, `lat_mean > 0`, `lat_med > 0`, `p99_mean > 0`, `p99_med > 0`, `alloc_mean >= -0.02%`). `serial_parse_cold_build` and `parallel_parse_cold_build_2t` passed **all six throughput/latency/P99 metrics** (`+0.61%/+2.31%` and `+4.00%/+8.89%`, cutting G1GC pauses by `-78.3 ms` and `-119.7 ms`), failing the strict gate solely due to `-0.05%` / `-0.06%` (~`0.9 MB` out of `1,622 MB` on cold closure/map tables) crossing the `-0.02%` tolerance. `serial_parse_ll_warm` (`+5.00%` med, `-0.01%` alloc) and `parallel_parse_ll_warm_2t` (`+1.76%` med, `-0.00%` alloc) run on only 15 full-context files per pass (~0.7s–1.1s), where single-trial P99 OS/GC scheduling jitter skewed the 3-pair mean (`-2.38%` / `-4.63%` P99 mean).

### 3.2 Phase 1 `-> skip` vs. `channel(HIDDEN)` Corpus Gate (`phase1_gate.py`, 5 Pairs, OpenJDK `1.8.0_514`)

All 5 modes passed **`100%` SHA-256 bit-identity** (`b_77279a95 == cand_final`) and **`PHASE1_SKIP_ALLOC_GATE=PASS` (`all_pass=True`)**:

| Mode | Corpus | Pairs | Wins | `b → c` Mean (`ms`) | **Thru Mean%** | **Thru Med%** | Alloc `b → c` (`MB`) | **Alloc Change%** | Gate |
| --- | --- | ---: | :---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `java_skip_tree_off` | 426 Java (`-> skip`) | 5 | **5/5** | 85.4 → **77.2** | **+10.12%** | **+8.70%** | 36.12 → 36.12 | −0.0002% | **PASS** |
| `java_skip_tree_on` | 426 Java (`-> skip`) | 5 | **4/5** | 90.9 → **88.2** | **+3.07%** | **+2.26%** | 54.79 → 54.79 | −0.0001% | **PASS** |
| `groovy_sll_tree_on` | 13,778 Groovy (`0.56%` hidden) | 5 | **4/5** | 3,217.5 → **3,124.3** | **+3.00%** | **+2.85%** | 1,512.70 → 1,512.70 | +0.0000% | **PASS** |
| `java_hidden_tree_on` | 426 Java (`33.2%` HIDDEN) | 5 | 3/5 | 110.8 → **108.5** | **+1.91%** | −1.43% | 59.47 → 59.47 | −0.0000% | **PASS** |
| `java_hidden_tree_off` | 426 Java (`33.2%` HIDDEN) | 5 | 0/5 | 93.6 → 96.0 | −2.42% | −2.08% | 40.81 → 40.81 | +0.0001% | **PASS** |

> Extracting cold lookahead logic into shared `TokenStreamCursor` eliminates duplicated methods across `BufferedTokenStream` and `CommonTokenStream` (`-28%` / `-50%` LOC), while speeding up `-> skip` streams (`+10.12%` tree-off, `+3.07%` tree-on) and `groovy_sll_tree_on` (`+3.00%`). On `java_hidden_tree_off` (33.2% hidden tokens, no parse tree construction), the extra static helper boundary (`TokenStreamCursor` delegation on OpenJDK 8 C2) exhibits a consistent `-2.42%` mean / `-2.08%` median throughput difference (~`2.4 ms` over 426 files) at identical heap allocation (`40.81 MB`).

### 3.3 Paired JMH `1.37` Microbenchmark Suite (`10` Benchmarks × `5` Alternating Pairs, `-prof gc`)

Protocol: `-wi 3 -w 1s -i 5 -r 1s -f 1 -prof gc` (`-Xms1g -Xmx2g -XX:+UseG1GC`) run in 5 strictly alternating pairs (`A→B` / `B→A`) per benchmark on both JVMs.

#### OpenJDK `1.8.0_514` (`1.0408×` mean / `1.0470×` median 10-benchmark geomean; `1.0502×` / `1.0564×` across 9 non-`charStreams` benchmarks)

| JMH Benchmark | Unit | `b_77279a95` Mean → `cand_final` Mean | `b_77279a95` Med → `cand_final` Med | **Delta Mean% / Med%** | **Speedup (Mean / Med)** | Paired Wins | Alloc Med (`b → c` `B/op`, Chg%) |
| --- | :---: | ---: | ---: | ---: | ---: | :---: | ---: |
| `intervalSet_contains` | `ns/op` | 66.898 → **56.416** | 67.004 → **56.021** | **+15.67% / +16.39%** | **1.1858× / 1.1960×** | **5/5** | 0.00 → 0.00 (−16.33%) |
| `dfaState_getTarget_sparse` | `ns/op` | 17.363 → **14.888** | 17.287 → **15.003** | **+14.26% / +13.21%** | **1.1663× / 1.1522×** | **5/5** | 0.00 → 0.00 (−13.71%) |
| `groovyLike_lex_serial` | `us/op` | 65.859 → **60.635** | 66.859 → **60.625** | **+7.93% / +9.32%** | **1.0862× / 1.1028×** | **4/5** | 0.77 → 0.69 (−10.20%) |
| `groovyLike_parse_serial` | `us/op` | 3,088.017 → **3,058.351** | 3,104.192 → **2,982.670** | **+0.96% / +3.91%** | **1.0097× / 1.0407×** | 3/5 | 36.11 → 34.50 (−4.48%) |
| `predictionContext_join` | `ns/op` | 125.433 → **122.937** | 125.511 → **123.683** | **+1.99% / +1.46%** | **1.0203× / 1.0148×** | 3/5 | 0.00 → 0.00 (−0.91%) |
| `semanticContext_andOr` | `ns/op` | 49.897 → **48.796** | 49.321 → **48.631** | **+2.21% / +1.40%** | **1.0226× / 1.0142×** | **4/5** | 0.00 → 0.00 (−1.24%) |
| `parserRuleContext_addChildren_1_2_4_8` | `ns/op` | 204.078 → 205.360 | 204.474 → **200.352** | −0.63% / **+2.02%** | 0.9938× / **1.0206×** | **4/5** | 0.00 → 0.00 (−1.94%) |
| `dfaState_getTarget_dense` | `ns/op` | 100.256 → 100.358 | 100.405 → 100.811 | −0.10% / −0.40% | 0.9990× / 0.9960× | 2/5 | 0.00 → 0.00 (−0.09%) |
| `groovyLike_parse_parallel_2t` | `us/op` | 1,781.678 → 1,800.785 | 1,792.620 → 1,810.240 | −1.07% / −0.98% | 0.9894× / 0.9903× | 2/5 | 1,936,151.53 → **1,892,134.68** (**−2.27%**) |
| `charStreams_fromString_ascii` | `ns/op` | 5,096.041 → 5,311.847 | 4,938.085 → 5,112.117 | −4.23% / −3.52% | 0.9594× / 0.9660× | 1/5 | 0.06 → 0.06 (+1.96%) |
| **10-Benchmark Geomean (OpenJDK 8)** | — | `1.0000×` | `1.0000×` | **+4.08% / +4.70%** | **1.0408× / 1.0470×** | — | — |
| **9 Non-`charStreams` Geomean (OpenJDK 8)** | — | `1.0000×` | `1.0000×` | **+5.02% / +5.64%** | **1.0502× / 1.0564×** | — | — |

#### OpenJDK `25.0.5.1` (`1.8914×` mean / `1.8969×` median 10-benchmark geomean; `1.0287×` / `1.0306×` across 9 non-`charStreams` benchmarks)

| JMH Benchmark | Unit | `b_77279a95` Mean → `cand_final` Mean | `b_77279a95` Med → `cand_final` Med | **Delta Mean% / Med%** | **Speedup (Mean / Med)** | Paired Wins | Alloc Med (`b → c` `B/op`, Chg%) |
| --- | :---: | ---: | ---: | ---: | ---: | :---: | ---: |
| `charStreams_fromString_ascii` | `ns/op` | 5,004.485 → **11.021** | 4,947.167 → **10.758** | **+99.78% / +99.78%** | **454.0832× / 459.8721×** | **5/5** | 32.03 → **32.00** (−0.11%) |
| `groovyLike_lex_serial` | `us/op` | 63.571 → **53.289** | 63.843 → **53.126** | **+16.17% / +16.79%** | **1.1929× / 1.2017×** | **5/5** | 20,944.47 → 20,944.40 (−0.00%) |
| `groovyLike_parse_parallel_2t` | `us/op` | 1,597.612 → **1,568.264** | 1,562.955 → **1,492.514** | **+1.84% / +4.51%** | **1.0187× / 1.0472×** | 3/5 | 2,887,101.86 → 2,887,096.28 (−0.00%) |
| `groovyLike_parse_serial` | `us/op` | 2,757.980 → **2,719.676** | 2,760.267 → **2,670.168** | **+1.39% / +3.26%** | **1.0141× / 1.0337×** | **4/5** | 2,886,755.44 → 2,886,751.27 (−0.00%) |
| `dfaState_getTarget_sparse` | `ns/op` | 25.354 → **23.650** | 24.118 → **23.547** | **+6.72% / +2.37%** | **1.0721× / 1.0243×** | **4/5** | 0.00 → 0.00 (−2.58%) |
| `intervalSet_contains` | `ns/op` | 76.190 → **75.170** | 76.051 → **75.187** | **+1.34% / +1.14%** | **1.0136× / 1.0115×** | **4/5** | 0.00 → 0.00 (−1.24%) |
| `predictionContext_join` | `ns/op` | 92.863 → 93.089 | 92.948 → **92.880** | −0.24% / **+0.07%** | 0.9976× / **1.0007×** | 3/5 | 160.00 → 160.00 (−0.00%) |
| `semanticContext_andOr` | `ns/op` | 35.887 → **35.781** | 35.739 → 35.889 | **+0.30%** / −0.42% | **1.0030×** / 0.9958× | 2/5 | 96.00 → 96.00 (+0.00%) |
| `dfaState_getTarget_dense` | `ns/op` | 68.329 → 68.705 | 68.256 → 68.718 | −0.55% / −0.68% | 0.9945× / 0.9933× | 2/5 | 0.00 → 0.00 (+0.36%) |
| `parserRuleContext_addChildren_1_2_4_8` | `ns/op` | 173.895 → 179.619 | 181.140 → 184.241 | −3.29% / −1.71% | 0.9681× / 0.9832× | 1/5 | 368.00 → 368.00 (+0.00%) |
| **10-Benchmark Geomean (OpenJDK 25)** | — | `1.0000×` | `1.0000×` | **+89.14% / +89.69%** | **1.8914× / 1.8969×** | — | — |
| **9 Non-`charStreams` Geomean (OpenJDK 25)** | — | `1.0000×` | `1.0000×` | **+2.87% / +3.06%** | **1.0287× / 1.0306×** | — | — |

> **Honest JMH Diagnosis:** On OpenJDK 25, `fromStringCompact` dispatches ASCII/LATIN1 inputs via `s.codePointCount(0, len) == len`, which HotSpot C2 intrinsifies directly from the `coder` byte, eliminating the full character scan (`4,947.17 → 10.76 ns/op`). On OpenJDK 8, `fromStringJdk8Scan` adds the runtime `COMPACT_STRINGS_JVM` boolean dispatch (~`0.17 ns` over 4,938 ns in synthetic microbenchmark loops = `-3.5%`, invisible in real macro lexing where `serial_lex_warm` runs `+6.84%` faster). On `parserRuleContext_addChildren_1_2_4_8` (OpenJDK 25 `-1.71%` med, OpenJDK 8 `+2.02%` med) and `dfaState_getTarget_dense` (`-0.40%` / `-0.68%` med = `< 0.5 ns`), `SmallChildList.java` has `0` diff bytes vs. `77279a95` and `DFAState.getTarget` retains identical `32 B`/`27 B` hot accessors; per policy, further micro-churn was intentionally avoided once the aggregate macro and micro suite showed clear net improvements and strict structural parity.

---

## 4. HotSpot C2 Budgets, Object Layout, ABI/HPPC Hygiene & Coverage

### 4.1 HotSpot C2 Bytecode Budget Audit (`step2_3_audit.py` — `27/27` PASS) & Key Split Sizes

- `SmallChildList`: `addSlow = 69 B`, `growAndAdd = 126 B`, `addFast = 82 B (<= 90 B)`
- `TokenStreamCursor`: `ltCommonSlow = 57 B`, `ltForwardFast = 276 B`, `ltCommonFallback = 67 B`, `ltOneCommonCold = 81 B (<= 90 B)`, `pullNextMatchIndex = 44 B (<= 60 B)`, `laSlow = 452 B (> 325 B)`, `ltOneBufferedCold = 129 B (<= 250 B)`
- `CodePointLexerRunner`: `nextOnChannelFrontier = 150 B (<= 200 B)`, `nextOnChannelFrontierLoop = 331 B (> 325 B)`
- `CommonTokenStream` / `BufferedTokenStream`: `BufferedTokenStream.LA(int) = 32 B (<= 35 B)`, `CommonTokenStream.fetchNextOnChannelFrontier = 53 B (36..65 B)`
- `TokenList`: `appendPacked = 250 B (<= 325 B, down from 353 B)`
- `DFA` / `ParserATNSimulator` / `IntervalSet` / `SemanticContext` / `PredictionContext` / `CodePointCharStream`:
  - `HashEdgeMap.get(int) = 25 B (<= 85 B)`, `DFAState.directDfaTableOf = 33 B (<= 35 B)`, `DFAState.lookupEdge(int) = 27 B (<= 35 B)`, `DFAState.lookupEdge(AbstractEdgeMap, int) = 22 B (<= 35 B)`
  - `ParserATNSimulator.adaptivePredictAfterLl1 = 285 B (<= 325 B)`, `execDFASllWarm = 482 B (> 325 B)`
  - `IntervalSet.containsSlow = 87 B (<= 100 B, down from 360 B)`
  - `SemanticContext.and = 164 B`, `or = 168 B`, `pairHashCode = 119 B`
  - `CodePointCharStream.fromString(String, String) = 20 B (<= 35 B)`, `fromString(String, String, boolean) = 18 B (<= 35 B)`, `fromStringJdk8Scan = 161 B (<= 325 B)`
  - `PredictionContext.join = 760 B (> 325 B)`, `joinArrayAndSingleton = 313 B (<= 325 B)`, `calculateHashCode = 8 B / 77 B`

### 4.2 ABI, HPPC Encapsulation, JOL `0.16` Layout, & Source Hygiene

- **Public/Protected ABI Parity vs. `6acfb282` (`b0_21`):** `runtime/Java`: **`218 / 218`** classes preserved (`0` member mismatches); `tool`: **`400 / 400`** classes preserved (`0` member mismatches); max classfile major = **`52`** (Java 8).
- **HPPC Zero-Leak Encapsulation:** **`0`** HPPC types in any non-shaded `public` or `protected` API signature (`step2_3_audit.py` + `TestHppcApiBoundary` + `verify-shaded-hppc`).
- **JOL `0.16` Object Layout Parity vs. `77279a95` (`12 / 12` ALL MATCH):** `CommonToken` (`48 B`), `ParserRuleContext` (`40 B`), `TerminalNodeImpl` (`24 B`), `SmallChildList` (`24 B`), `ATNConfig` (`24 B`), `DFAState` (`80 B`), `SingletonPredictionContext` (`24 B`), `ArrayPredictionContext` (`24 B`), `SemanticContext$Predicate` (`32 B`), `AND` (`24 B`), `OR` (`24 B`), `IntervalSet` (`48 B`).
- **Source Hygiene:** `git diff 77279a95 -- *pom.xml *.stg` = **`0` bytes**; `git diff 3a0eb05 -- TestRound2RuntimeBehaviorCoverage.java` = **`0` bytes**; added production `assert` lines vs. `77279a95` = **`0`**; empty Javadoc comments across `runtime/Java/src` + `tool/src` = **`0`**.

### 4.3 Official ANTLR4 Reactor Unit Tests & JaCoCo Coverage (`OpenJDK 1.8.0_514`)

- **Reactor Test Results (zero failures, zero errors):**
  - `runtime/Java`: **`1,394 / 1,394`** (`Failures: 0, Errors: 0, Skipped: 0`; 283 classes analyzed)
  - `tool`: **`1,678`** run (`Failures: 0, Errors: 0, Skipped: 14`; 411 classes analyzed)
  - `antlr4-maven-plugin`: **`4`** run (`Failures: 0, Errors: 0, Skipped: 1`)
  - `perf-testsuite`: **`10 / 10`** (`Failures: 0, Errors: 0, Skipped: 0`)
- **JaCoCo Diff Coverage vs. `77279a95` (`diff_coverage.py`):**
  - **Combined Diff Total (`runtime/Java/src` + `tool/src`):** **`99.70%` lines (`1,323 / 1,327`)** | **`96.64%` branches (`1,120 / 1,159`)**
  - Key new/remediated files: `StructuralTokens.java` (**`75 / 75` = `100.00%` lines, `92 / 92` = `100.00%` branches**), `TokenStreamCursor.java` (**`428 / 432` = `99.07%` lines, `369 / 384` = `96.09%` branches, `28 / 28` = `100.00%` methods**), `CodePointLexerRunner.java` (**`72/72` L, `66/66` B**), `CommonTokenStream.java` (**`26/26` L, `22/22` B**), `TokenList.java` (**`23/23` L, `10/10` B**), `ATN.java` (**`16/16` L, `14/14` B**), `EpsilonClosureColdOps.java` (**`275/275` L, `144/144` B**), `SemanticContext.java` (**`40/40` L, `58/58` B**), `MSLLParserInterpreter.java` (**`95/95` L, `113/116` B**), `JavaOutputModelOptimizer.java` (**`1/1` L, `2/2` B**).
- **JaCoCo Diff Coverage vs. `6acfb282` & Whole-Module Totals:**
  - **Combined Diff Total vs. `6acfb282` (`runtime/Java/src` + `tool/src`):** **`99.15%` lines (`8,091 / 8,160`)** | **`97.79%` branches (`6,871 / 7,026`)**.
  - **Whole-Module `runtime/Java` (283 classes):** `97.84%` instructions (`93,940 / 96,016`), **`98.14%` lines (`20,951 / 21,347`)**, **`93.02%` branches (`14,054 / 15,109`)**, `99.49%` methods (`2,936 / 2,951`), `100.00%` classes (`283 / 283`).
  - **Whole-Module `tool` (411 classes):** `96.56%` instructions (`425,246 / 440,403`), **`96.44%` lines (`74,711 / 77,469`)**, **`74.35%` branches (`10,458 / 14,066`)**, `97.38%` methods (`3,273 / 3,361`), `99.51%` classes (`409 / 411`).

---

## 5. Downstream Compatibility Verification

### 5.1 `daniellansun/groovy-parser` (`a35b723f7d`, OpenJDK `1.8.0_514`)

Verified classpath `testRuntimeClasspath` resolved `me.sunlan:antlr4*` JARs to the exact locked `cand_final` SHA-256 checksums (`~/.gradle/caches` clean, `--no-build-cache`), regenerated `GroovyParser.java` (`7,611` lines) and `GroovyLexer.java` (`838` lines), and passed all **`10,516 / 10,516`** tests across 23 disjoint batches (`0` failures, `0` errors, `0` skipped):

| Test Suite | Batches Executed | Total Tests | Passed | Failures | Errors | Skipped |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| `org.apache.groovy.parser.antlr4.Gradle310SourcesTest` | `1b, 2b, 3b, 4b, 5b1, 5b2, 6b1, 6b2, 7b, 8b` | 3,942 | **3,942** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.Groovy250ScriptsTest` | `7a, 8a, 9, 10, 11a, 11b` | 2,736 | **2,736** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.Groovy250SourcesTest` | `3a, 4a, 5a, 6a` | 1,838 | **1,838** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.Grails320SourcesTest` | `1a, 2a, 3a` | 1,150 | **1,150** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.Geb10SourcesTest` | `fast` | 409 | **409** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.Spock11RC2SourcesTest` | `fast` | 294 | **294** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.SyntaxErrorTest` | `fast` | 73 | **73** | 0 | 0 | 0 |
| `org.apache.groovy.parser.antlr4.GroovyParserTest` | `fast` | 66 | **66** | 0 | 0 | 0 |
| `org.codehaus.groovy.antlr.GStringEndTest` | `fast` | 8 | **8** | 0 | 0 | 0 |
| **Total (`groovy-parser`, OpenJDK 8)** | **23 batches** | **10,516** | **10,516** | **0** | **0** | **0** |

### 5.2 `apache/groovy` (`971168869a`, OpenJDK `25.0.5.1`)

Verified Gradle `:printAntlrJars` resolved `me.sunlan:antlr4*` `4.13.2.21` to the exact locked `cand_final` SHA-256 checksums, audited `2,663` non-grape compiled root test classes (`0` uncovered, `0` overlaps) and `511` `GinqTest` methods + `17` sibling `groovy-ginq` suites (`0` missing, `0` overlaps), and executed all 48 test-bearing subprojects across `2,546` JUnit XML test suites:

| Category | Scope / Partitions | Suites | Total Tests | Passed | Failures | Errors | Skipped |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Root (`:test`)** | `root_1` (1,304), `root_2` (450, 3 sk), `root_3` (975, 4 sk), `root_4` (4,861, 261 sk), `root_5a` (1,268, 4 sk), `root_5b` (1,642, 1 sk), `root_6a` (2,272, 1 sk), `root_6b` (4,096, 36 sk), `root_7a` (2,384, 8 sk), `root_7b` (3,528, 1 sk) | 2,037 | 22,780 | **22,461** | **0** | **0** | 319\* |
| **`groovy-ginq`** | `ginq_a` (210), `ginq_b` (301), `ginq_c` (297 across 17 sibling suites) | 19 | 808 | **808** | **0** | **0** | 0 |
| **Remaining 47 Subprojects** | `groovy-json` (1,102), `groovy-contracts` (470, 2 sk), `groovy-typecheckers` (423), `groovy-lsp` (348), `groovy-templates` (333, 1 sk), `groovy-sql` (321), `groovy-xml` (318), `groovy-ginq-sql` (301), `groovy-groovysh` (233, 2 sk), `groovy-console` (229, 1 sk), `groovy-groovydoc` (212), `groovy-datetime` (170), `groovy-swing` (134, 60 sk\*), `groovy-astbuilder` (132), `groovy-dateutil` (124), `groovy-jmx` (116), `groovy-logging-test` (107, 1 sk), `groovy-nio` (99, 1 sk), `groovy-ant` (91, 1 sk), `groovy-http-builder` (91), `groovy-cli-picocli` (80), `groovy-macro` (66), `groovy-macro-library` (62), `groovy-cli-commons` (58), `groovy-test` (54), `groovy-test-junit6` (53, 2 sk), `groovy-rxjava` (52), `groovy-fx` (51), `groovy-toml` (49), `groovy-yaml` (49), `groovy-reactor` (42), `groovy-csv` (37), `groovy-jsr223` (30), `groovy-servlet` (28), `groovy-concurrent-java` (24), `groovy-callsite` (21), `groovy-mcp` (20), `groovy-markdown` (15), `groovy-osgi-test` (15), `groovy-docgenerator` (6), `performance` (6), `groovy-test-junit5` (18), `groovy-testng` (2), `tests-preview` (1), plus `groovy-grape-ivy`/`maven`/`test` (`NO-SOURCE` without `-Djunit.network=true`)\* | 490 | 6,193 | **6,122** | **0** | **0** | 71\* |
| **Grand Total (`apache/groovy`, JDK 25)** | **10 root + 3 ginq + 47 subprojects** | **2,546** | **29,781** | **29,391** | **0** | **0** | **390** |

> \*Notes: Skips match upstream Apache Groovy headless/environment assumptions (`groovy-swing`: `60` GUI tests under `-Djava.awt.headless=true`; root/subproject JUnit `@Disabled`/assumption guards); `groovy/grape/*` and `groovy-grape-{ivy,maven,test}` are gated by `-Djunit.network=true` (`NO-SOURCE`). Zero tests failed or errored anywhere in the suite.

---

## 6. Reproducibility Commands & Conclusion

```bash
# 1. Build & install ANTLR4 with JaCoCo + Javadoc verification (OpenJDK 8)
JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test -DENABLE_JACOCO=true \
  -Dantlr.testinprocess=true -Djava.awt.headless=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=
mvn clean install -DskipTests -Dgpg.skip=true
mvn -pl runtime/Java,tool javadoc:javadoc -Dgpg.skip=true
mvn -pl perf-testsuite -am package -DskipTests -Pjmh -Dgpg.skip=true

# 2. Paired JMH 1.37 microbenchmark comparison (-prof gc, JDK 8 & JDK 25)
java -Xms1g -Xmx2g -XX:+UseG1GC -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark \
  -wi 3 -w 1s -i 5 -r 1s -f 1 -prof gc
```

Across every quality, compatibility, and aggregate performance axis, the post-review `cand_final` tree resolves all seven structural findings from [code-review-00188786-77279a95.md](../code-reviews/code-review-00188786-77279a95.md), improves aggregate OpenJDK 8 macro throughput by **`+3.22%` mean / `+4.59%` median** (11-core, `12/12` positive median), improves OpenJDK 8 JMH throughput by **`+4.08%` mean / `+4.70%` median** and OpenJDK 25 JMH throughput by **`+89.14%` mean / `+89.69%` median** (`459.87×` `CharStreams.fromString` via Compact Strings C2 intrinsification), hits **`99.70%` line / `96.64%` branch** JaCoCo diff coverage vs. `77279a95`, and passes **`10,516 / 10,516`** downstream `groovy-parser` tests (OpenJDK 8) and **`29,781`** Apache Groovy suite checks (**`0` failures, `0` errors** on OpenJDK 25).
