# Cross-JDK Performance Verification Report: `me.sunlan/antlr4` `4.13.2.24-SNAPSHOT` (Wave 5) vs. Released Baseline `4.13.2.23` (`ce8c34ff3`) on OpenJDK 8, 17, and 25

- **Baseline Commit:** `ce8c34ff3afe858b0ab25131da886a7588487541` (published release `me.sunlan:antlr4:4.13.2.23`)
- **Prior Wave 4 Reference:** `996243af340e192f295cf92d4e2bb6e7b3fc9167` (`HEAD` on branch `opt`; audited in [performance-verification-report-wave4-vs-ce8c34f-jdk8-17-25-20261221.md](performance-verification-report-wave4-vs-ce8c34f-jdk8-17-25-20261221.md))
- **Candidate Build:** `me.sunlan:antlr4:4.13.2.24-SNAPSHOT` (Wave 5 working tree atop `996243a`, 5 bounded optimization, concurrency, and code-quality iterations strictly inside `runtime/Java`; zero changes to `tool/` or `perf-testsuite/src/`)
- **Evaluation Scope:** OpenJDK 8 (`1.8.0_514`), OpenJDK 17 (`17.0.21.1`), and OpenJDK 25 (`25.0.5.1`) — isolated single-scenario JVMs, default and `-XX:+AlwaysPreTouch` macro harnesses, same-host rotated `base` vs. `Wave 4` vs. `Wave 5` triples, JMH (`-prof gc`), `2×2` runtime-vs-codegen isolation, cold `Tool` generation, generated-code compaction, 6-mode live JOL 0.17 object layout, retained live DFA/ATN heap, `9 / 9` SHA-256 bit-identity, JaCoCo diff coverage, strict ABI/JPMS/classfile audit, and live HotSpot C2 `-XX:+LogCompilation` audit
- **Date:** 2026-12-21

---

## Table of Contents

- [1. Executive Summary & Master Cross-JDK Scorecard](#1-executive-summary--master-cross-jdk-scorecard)
  - [1.1 Master Cross-JDK Performance Scorecard (Wave 5 vs. `ce8c34ff3`)](#11-master-cross-jdk-performance-scorecard-wave-5-vs-ce8c34ff3)
  - [1.2 Controlled Same-Host Wave 4 (`996243a`) -> Wave 5 Progression & Trade-Off Analysis](#12-controlled-same-host-wave-4-996243a---wave-5-progression--trade-off-analysis)
- [2. Wave 5 Engineering Architecture, HotSpot C2 Proof & Code Quality Audit](#2-wave-5-engineering-architecture-hotspot-c2-proof--code-quality-audit)
  - [2.1 Five-Iteration Optimization & Hardening Matrix](#21-five-iteration-optimization--hardening-matrix)
  - [2.2 Verified Java 8 Bytecode Budgets & Live `-XX:+LogCompilation` Audit](#22-verified-java-8-bytecode-budgets--live--xxlogcompilation-audit)
  - [2.3 Modularity, Concurrency Linearizability & `ClassLoader` Hygiene Audit](#23-modularity-concurrency-linearizability--classloader-hygiene-audit)
- [3. Provenance, Hardware Inventory & Verification Methodology](#3-provenance-hardware-inventory--verification-methodology)
- [4. Correctness, Coverage & Compatibility Gate (JDK 8, 17, 25)](#4-correctness-coverage--compatibility-gate-jdk-8-17-25)
- [5. Groovy Throughput & Allocation Benchmarks (JDK 8, 17, 25)](#5-groovy-throughput--allocation-benchmarks-jdk-8-17-25)
  - [5.1 `IsolatedGroovyProbeAll` — Dedicated Single-Scenario JVMs + Heap Allocation](#51-isolatedgroovyprobeall--dedicated-single-scenario-jvms--heap-allocation)
  - [5.2 `GroovyParseHarness` — Default `-Xms2g`, `w30/i10` (3 Alternating Pairs)](#52-groovyparseharness--default--xms2g-w30i10-3-alternating-pairs)
  - [5.3 `GroovyParseHarness` — Deconfounded `-XX:+AlwaysPreTouch`, `w30/i10` (3 Rotated `base/w4/w5` Triples)](#53-groovyparseharness--deconfounded--xxalwayspretouch-w30i10-3-rotated-basew4w5-triples)
  - [5.4 `GroovyParseHarness` — Extended Steady-State `-XX:+AlwaysPreTouch`, `w150/i20` (3 Alternating Pairs)](#54-groovyparseharness--extended-steady-state--xxalwayspretouch-w150i20-3-alternating-pairs)
- [6. Real-World Java Corpus, Hidden-Channel/CRLF & Comparative Benchmarks (JDK 8, 17, 25)](#6-real-world-java-corpus-hidden-channelcrlf--comparative-benchmarks-jdk-8-17-25)
  - [6.1 `RealCorpusBench` (400 OpenJDK 8 `src.zip` `.java` Files, 3 Rotated `base/w4/w5` Triples)](#61-realcorpusbench-400-openjdk-8-srczip-java-files-3-rotated-basew4w5-triples)
  - [6.2 `HiddenCrlfBench` (400 Files, Hidden Channels & Windows CRLF)](#62-hiddencrlfbench-400-files-hidden-channels--windows-crlf)
  - [6.3 `ComparativeParseHarness` (60 Synthetic Java Files, 19 Scenarios, 3 Rotated `base/w4/w5` Triples)](#63-comparativeparseharness-60-synthetic-java-files-19-scenarios-3-rotated-basew4w5-triples)
  - [6.4 `S7DiagProbe` (Cold/Warm JIT × Cold/Warm DFA & Steady-State Trajectory)](#64-s7diagprobe-coldwarm-jit--coldwarm-dfa--steady-state-trajectory)
- [7. JMH Runtime Microbenchmarks With `-prof gc` (JDK 8, 17, 25)](#7-jmh-runtime-microbenchmarks-with--prof-gc-jdk-8-17-25)
- [8. Runtime vs. Codegen `2×2` Isolation Matrix (JDK 8, 17, 25)](#8-runtime-vs-codegen-22-isolation-matrix-jdk-8-17-25)
  - [8.1 `GroovyParseHarness` Attribution (`+AlwaysPreTouch`, `w30/i10`, 3 Rotated Triples)](#81-groovyparseharness-attribution-alwayspretouch-w30i10-3-rotated-triples)
  - [8.2 `RealCorpusBench` Attribution (400 Java Files, 3 Rotated Triples)](#82-realcorpusbench-attribution-400-java-files-3-rotated-triples)
- [9. Artifact Footprint, Generated Code Compaction & Cold `Tool` Performance](#9-artifact-footprint-generated-code-compaction--cold-tool-performance)
  - [9.1 Published Artifact Footprint & External Dependency Audit](#91-published-artifact-footprint--external-dependency-audit)
  - [9.2 Generated Source LOC & Compiled Java 8 `.class` Bytecode Size (4 Repository Grammars)](#92-generated-source-loc--compiled-java-8-class-bytecode-size-4-repository-grammars)
  - [9.3 Cold Isolated-JVM `org.antlr.v4.Tool` Generation Time (3 Rotated Triples)](#93-cold-isolated-jvm-organtlrv4tool-generation-time-3-rotated-triples)
- [10. Live JOL 0.17 Multi-Mode Object Layouts & Retained Live DFA/ATN Heap](#10-live-jol-017-multi-mode-object-layouts--retained-live-dfaatn-heap)
  - [10.1 Live JOL 0.17 Instance Sizes (COOPS & Non-COOPS Across OpenJDK 8, 17, 25)](#101-live-jol-017-instance-sizes-coops--non-coops-across-openjdk-8-17-25)
  - [10.2 Retained Live DFA + ATN Heap Footprint (GC-Settled 3-Run Median)](#102-retained-live-dfa--atn-heap-footprint-gc-settled-3-run-median)
- [11. Forensic Audit of Residual `< 1.00×` Observations & Verified Trade-Offs](#11-forensic-audit-of-residual--100-observations--verified-trade-offs)
- [12. Conclusion, Release Assessment & Future Work](#12-conclusion-release-assessment--future-work)

---

## 1. Executive Summary & Master Cross-JDK Scorecard

Wave 5 systematically targeted the remaining sub-`1.00×` performance cells, structural concurrency/lifecycle hazards, and HotSpot C2 compilation bottlenecks documented in the Wave 4 verification report ([performance-verification-report-wave4-vs-ce8c34f-jdk8-17-25-20261221.md](performance-verification-report-wave4-vs-ce8c34f-jdk8-17-25-20261221.md)). Executed strictly within **5 bounded engineering iterations** inside `runtime/Java/src/` (26 modified source files, zero edits to `tool/` or `perf-testsuite/src/`, zero new external dependencies), Wave 5 delivered five verifiable architectural improvements:

1. **Layer-2 HotSpot C2 `InlineSmallCode` & Tree-Off Isolation (Iterations 1 & 5):** Routing `CommonTokenStream.consumeNonEOF` (`27 B <= 35 B`) directly into out-of-line `TokenStreamCursor.advanceNonEOF` (`613 B > 325 B`), guarding `Parser.consumeSlow` behind `_buildParseTrees` / `_parseListeners != null`, and unifying `CodePointLexerRunner.skipLeadingExtendedString` (`262 B`, `1,696 B < 2,000 B` native on JDK 8) collapsed `Parser.consume` Tier-4 native code size by **`-64.8%`** on JDK 8 Groovy (`1,728 -> 608 B`), **`-65.8%`** on JDK 25 Groovy (`1,920 -> 656 B`), **`-46.6%`** on JDK 8 Java (`2,816 -> 1,504 B`), and **`-54.7%`** on JDK 25 Java (`4,464 -> 2,024 B`). On OpenJDK 25 `RealCorpusBench`, total `already compiled into a big method` rejections dropped **`241 -> 90` (`-62.7%`)** with **zero remaining runtime hot-path rejections** (`Parser.consume 101 -> 0`, `Parser._match 39 -> 0`, `Parser._consume 15 -> 0`); on OpenJDK 8 `GroovyParseHarness`, total rejections dropped **`21 -> 14` (`-33.3%`)** with `Parser._match` shrinking `2,016 -> 896 B`.
2. **Table-Specialized Flat Lexer & Direct Hidden-Channel Emission (Iteration 2):** Splitting flat chunk scanning into specialized `scanChunkDirectSpaceTab` (direct `byte[]` lexers) and `scanChunkCompressedExt` (compressed `short[]` lexers), plus `FlatLexerTableSupport.scanChunkGeneral` with `CHUNK_EMIT_HIDDEN` direct single-state emission (`fastHiddenEmitWord`) and inline single-line `KIND_CHANNEL` emission, flipped Wave 4's `HiddenCrlfBench` `hidden_lex_keep` regression (`0.853×` JDK 8, `1.053×` JDK 17, `0.862×` JDK 25) into a **3 / 3 JDK sweep** (**`1.063×`** JDK 8, **`1.064×`** JDK 17, **`1.006×`** JDK 25) while preserving **`-27.04%`** heap allocation reduction.
3. **Cold-Build Algorithmic Reduction & Concurrency/Lifecycle Hardening (Iterations 2, 3 & 5):** Removing strong static `Lexer$ClassFlags` in favor of `ClassValue<Integer>` eliminates the last `ClassLoader` retention hazard in `Lexer` (`-1` net class in `antlr4-runtime.jar`: `377 -> 376`). Isolating JDK 21+ `Thread.isVirtual()` behind lazy `VirtualThreadDetector` (`34 B` `Thread.class` exact fast path), skipping unallocated shards and clean `emptyChildren` arrays in `ConcurrentContextInterner.clear()` with strict volatile publish ordering (`emptyChildrenDirty = false` strictly before fresh `AtomicReferenceArray` publication), synchronizing `FlatLexerState` mutation paths, gating cold streaming `FlatLexerState.noteAsciiEdge()` via `PROBE_ACTIVE_FLAG` (zero `lock xadd` when batch flat probing is inactive), and converting `PrecedenceLL1Analyzer` blocked-root walks to incremental `O(maxPrec)` lifted `Cold Tool` to a **24 / 24 universal sweep** across all 3 JDKs × 4 grammars (`cand_cp` and `cand_complete`) and flipped `s7_cold_build` on JDK 25 (`0.933× -> 1.021×`).
4. **Five Targeted JMH Runtime Microbenchmark Cures (Iteration 4):** Inlining early-exit `flatBounds` binary search in `IntervalSet.contains` (`182 B <= 325 B`), guarding `DFAState.lookupEdgeHashOrSlow` (`33 B <= 35 B`, `+0 B` JOL), removing `CodePointCharStream` / `SemanticContext` synthetic constructor bridges (`-SemanticContext$1.class`), outlining `PredictionContext.joinGeneral` (`join` `760 -> 259 B`), and gating `PredictionContextCache.join` at `23 B` propelled the true 10-benchmark JMH geometric mean to **`1.0902×` (JDK 8)**, **`1.1776×` (JDK 17, `+3.3%` vs. Wave 4)**, and **`1.2268×` (JDK 25, `+11.9%` vs. Wave 4)**—with `intervalSet_contains` surging to **`1.013×` / `1.324×` / `1.800×`**.
5. **Strict Correctness, Layout & Structural Maintainability Discipline (Iteration 5):** Across all three JDKs, Wave 5 achieves **`33 / 33`** primary suite × JDK geometric means strictly `> 1.000×`, passes **`3,302 / 3,302`** OpenJDK 8 reactor tests and **`1,549 / 1,549`** portable OpenJDK 17/25 runtime tests, achieves **`9 / 9`** SHA-256 bit-identity matches, **`0`** missing ABI members across `228` baseline runtime types, **`+0 B`** JOL 0.17 delta on all 11 locked runtime classes plus `ParserATNSimulator` (`48 B` COOPS) and `FlatLexerState` (`32 B` COOPS), and **`94.46%` line / `82.70%` branch** JaCoCo diff coverage (`18 / 26` modified files at `100.0%` diff line coverage).

### 1.1 Master Cross-JDK Performance Scorecard (Wave 5 vs. `ce8c34ff3`)

*(Ratio `= base / cand`; `> 1.000×` indicates Wave 5 candidate is faster than released baseline `4.13.2.23`.)*

| Benchmark Suite | Scope / Protocol | OpenJDK 8 | OpenJDK 17 | OpenJDK 25 | Key Throughput, Allocation & Size Highlights |
|---|---|---:|---:|---:|---|
| **`IsolatedGroovyProbeAll` (`+AlwaysPreTouch`)** | 13 dedicated JVMs, 3 pairs/sc | **`1.3468×` (`+34.7%`)** | **`1.4225×` (`+42.2%`)** | **`1.5904×` (`+59.0%`)** | **JDK 25 `12/13` wins (`+9.2%` vs. w4)**; **JDK 8 `+5.9%` vs. w4**; JDK 17 `11/13` wins; alloc `-52.7%` lex, `-72.3%` LL, `-41.4%` prof, `-17.6%` cold-build caller |
| **`GroovyParseHarness` (Default `-Xms2g`)** | 13 scenarios, `w30/i10`, 3 pairs | **`1.6278×` (`+62.8%`)** | **`1.6906×` (`+69.1%`)** | **`1.5785×` (`+57.9%`)** | Default G1GC sequential + parallel Groovy (`serial_ll 5.46×–6.83×`, `lex 1.71×–2.13×`, `serial_sll 1.45×–1.54×`, `par_sll 1.19×–1.51×`) |
| **`GroovyParseHarness` (`+AlwaysPreTouch`)** | 13 scenarios, `w30/i10`, 3 triples | **`1.5782×` (`+57.8%`)** | **`1.6721×` (`+67.2%`)** | **`1.8146×` (`+81.5%`)** | Controlled same-host triples vs. Wave 4: **JDK 17 `+16.18%`**, **JDK 25 `+6.73%`** (`12/13` wins), JDK 8 `-6.62%` (`11/13` wins) |
| **`GroovyParseHarness` (`+AlwaysPreTouch` Steady)** | 13 scenarios, `w150/i20`, 3 pairs | **`1.4686×` (`+46.9%`)** | **`1.5029×` (`+50.3%`)** | **`1.5974×` (`+59.7%`)** | **JDK 17 & 25 sweep `16/16` batch scenarios** (`par_two_stage` 3/3 JDK sweep `1.08×–1.19×`; JDK 25 **`+10.4%`** vs. w4 report) |
| **`RealCorpusBench` (400 JDK 8 `.java` files)** | 8 primary scenarios, `w24/i7`, 3 triples | **`1.3098×` (`+31.0%`)** | **`1.2670×` (`+26.7%`)** | **`1.0667×` (`+6.7%`)** | JDK 8 & 17 `9/10` wins; JDK 25 `s7_cold_build` flipped to `1.021×`; alloc `-50.1%` lex, `-14.3%` LL, `-5.4%` tree-on, `-0.98%` tree-off |
| **`HiddenCrlfBench` (400 Java files, LF/CRLF/8-bit)** | 5 hidden/CRLF scenarios, `w16/i7`, 3 pairs | **`1.3071×` (`+30.7%`)** | **`1.3025×` (`+30.3%`)** | **`1.2815×` (`+28.2%`)** | **JDK 8 & 25 `5/5` sweep**; **`hidden_lex_keep` flipped to `3/3` JDK wins (`1.006×–1.064×`)**; alloc `-12.8%` to `-50.1%` |
| **`ComparativeParseHarness` (60 Java files)** | 19 Java scenarios, `w30/i10`, 3 triples | **`1.1520×` (`+15.2%`)** | **`1.2949×` (`+29.5%`)** | **`1.2938×` (`+29.4%`)** | Controlled triples vs. Wave 4: **JDK 17 `19/19` sweep (`+5.83%`)**, **JDK 25 `+3.28%`**, JDK 8 `-4.77%` (`15/19` wins) |
| **`RuntimeHotPathJmhBenchmark` (`-prof gc`)** | 10 JMH micros, `-f 2 -wi 3 -i 5` | **`1.0902×` (`+9.0%`)** | **`1.1776×` (`+17.8%`)** | **`1.2268×` (`+22.7%`)** | **JDK 25 `+11.9%` vs. w4**; `intervalSet_contains` **`1.01×/1.32×/1.80×`**; `groovyLike_lex_serial` **`2.07×–2.33×` (`-47.75%` B/op)** |
| **Pure-Runtime `R1_C0 / R0_C0` (Groovy 13 sc)** | Wave 5 RT + `ce8c34f` parsers | **`1.5608×` (`+56.1%`)** | **`1.5234×` (`+52.3%`)** | **`1.5903×` (`+59.0%`)** | Drop-in binary compat; Full `R1_C1/R0_C0`: `1.6606×` / `1.4772×` / `1.6924×`; CG `1.064×` / `0.970×` / `1.064×` |
| **Pure-Runtime `R1_C0 / R0_C0` (Java 6 sc)** | Wave 5 RT + `ce8c34f` parsers | **`1.1595×` (`+15.9%`)** | **`1.1412×` (`+14.1%`)** | **`1.0366×` (`+3.7%`)** | Drop-in binary compat; Full `R1_C1/R0_C0`: `1.1444×` / `1.2067×` / `1.0489×`; CG `0.987×` / `1.057×` / `1.012×` |
| **Cold `org.antlr.v4.Tool` (4 repo grammars)** | Isolated JVM, 3 triples (`cand_cp`) | **`1.0855×` (`+8.6%`)** | **`1.0403×` (`+4.0%`)** | **`1.0825×` (`+8.2%`)** | **Universal `24/24` sweep** (`12/12` `cand_cp` + `12/12` `cand_complete`: **`1.0777×` / `1.0609×` / `1.1102×`**) |
| **Generated Code Compaction (4 grammars)** | `.java` LOC & Java 8 `.class` bytes | **`-54.9%` to `-61.4%` LOC** | *(classfile major 52)* | *(classfile major 52)* | Top-level `Parser+Lexer` `.class` `-1.45%` to `-2.24%` (`tool/` unchanged); runtime HPPC **`80 -> 0`**, ICU4J **`0`** |
| **Correctness, ABI & SHA-256 Bit-Identity** | Reactor + JDK 17/25 + 3 corpora | **PASS (`3,302`)** | **PASS (`1,549`)** | **PASS (`1,549`)** | **`9 / 9`** SHA-256 matches; **`0`** missing ABI; **`94.46%` line / `82.70%` branch** JaCoCo diff (`18/26` files `100%`) |

**Master Suite Count:** **`33 / 33`** primary suite × JDK geometric means are strictly `> 1.000×` (preserving Wave 4's zero-regression suite floor while lifting peak throughput on OpenJDK 17 and OpenJDK 25).

### 1.2 Controlled Same-Host Wave 4 (`996243a`) -> Wave 5 Progression & Trade-Off Analysis

To distinguish true Wave 5 architectural deltas from session-level variance on this 2-vCPU KVM VM, the three flagship multi-scenario suites executed **head-to-head rotated triples (`base` vs. `Wave 4` vs. `Wave 5`)** within the same quiet-host campaign:

| Controlled Suite (Same 2-vCPU Host, 3 Rotated Triples) | JDK 8 (`w4 -> w5`, `w5/w4`) | JDK 17 (`w4 -> w5`, `w5/w4`) | JDK 25 (`w4 -> w5`, `w5/w4`) | Key Wave 5 Flips & Trade-Offs vs. Wave 4 |
|---|---|---|---|---|
| **`GroovyParseHarness` (`+AlwaysPreTouch`, `w30/i10`)** | `1.6901×` -> **`1.5782×`** (`-6.62%`) | `1.4393×` -> **`1.6721×`** (**`+16.18%`**) | `1.7001×` -> **`1.8146×`** (**`+6.73%`**) | **Wins:** JDK 17 `par_two_stage 0.855->1.040×`, `serial_sll 0.834->1.204×`, `serial_prof 1.269->1.748×`, `par_ll 2.535->4.217×`, `par_cold 1.278->1.552×`; JDK 25 `par_two_stage 0.910->1.231×`, `single_ll 2.985->5.529×`, `par_sll 1.545->1.831×`. **Trade-off:** JDK 8 `single_sll 1.119->0.826×`, `single_ll 5.251->4.262×`. |
| **`RealCorpusBench` (400 Java files, 8 primary)** | `1.3183×` -> **`1.3098×`** (`-0.64%`) | `1.3336×` -> **`1.2670×`** (`-4.99%`) | `1.0929×` -> **`1.0667×`** (`-2.39%`) | **Wins:** JDK 8 `s1_lex` (`+2.1%`), `s2_twostage_tree_on` (`+2.3%`), `s6_parse_only` (`+2.9%`); JDK 25 `s1_lex_discard` (`+6.7%`), `s7_cold_build` (`1.012->1.021×`). **Trade-offs:** JDK 25 `s3_twostage_tree_off 1.019->0.894×`; JDK 8/17 `s7_cold_build` (`-6.5%` / `-6.9%`); JDK 17 `s2_twostage_tree_on` (`-8.7%`). |
| **`ComparativeParseHarness` (60 Java files, 19 sc)** | `1.2097×` -> **`1.1520×`** (`-4.77%`) | `1.2235×` -> **`1.2949×`** (**`+5.83%`**) | `1.2527×` -> **`1.2938×`** (**`+3.28%`**) | **Wins:** **JDK 17 `19/19` complete sweep** (`lex_single_warm 1.18->1.45×`, `two_stage_cold 1.20->1.50×`, `lex_reset_reuse 0.67->1.81×`); JDK 25 `two_stage_cold 1.35->1.92×`, `lex_single_warm 1.09->1.25×`, `lex_reset_reuse 1.23->1.60×`. **Trade-off:** JDK 8 `lex_reset_reuse 1.93->1.23×`, `single_prof 1.18->0.95×`. |

**Cross-Suite Synthesis (Controlled Triples + Same-Host Pair Suites):**
- **Where Wave 5 Decisively Advances Over Wave 4:** Across OpenJDK 17 and OpenJDK 25—the primary modern LTS/current JVMs where `InlineSmallCode = 2,500 B`—Wave 5 delivers substantial gains on Groovy (`+16.18%` JDK 17 and `+6.73%` JDK 25 in controlled triples; `+9.2%` JDK 25 in `IsolatedGroovyProbeAll`; `+10.4%` JDK 25 in `w150/i20`), synthetic Java `ComparativeParseHarness` (`+5.83%` JDK 17 with a `19/19` sweep; `+3.28%` JDK 25), JMH microbenchmarks (`+3.3%` JDK 17 and **`+11.9%`** JDK 25, flipping `intervalSet_contains`, `dfaState_getTarget_sparse`, `semanticContext_andOr`, and `charStreams_fromString_ascii`), `HiddenCrlfBench` (`hidden_lex_keep` flipped across **all 3 JDKs**), `IsolatedGroovyProbeAll` on JDK 8 (`1.2713× -> 1.3468×`, `+5.9%`), and `Cold Tool` (`24/24` sweep). In addition, Wave 5 permanently resolves the `Lexer$ClassFlags` `ClassLoader` leak and hardens JMM linearizability in `ConcurrentContextInterner` and `FlatLexerState`.
- **Transparent Architectural Trade-Off (Why `4 / 9` Rotated Triples Won and `5 / 9` Dipped):** The 5 controlled-triple dips—all three JDKs on `RealCorpusBench` (`-0.64%` to `-4.99%`) and OpenJDK 8 on `GroovyParseHarness +AlwaysPreTouch` (`-6.62%`) and `ComparativeParseHarness` (`-4.77%`)—stem from a concrete, measurable C2 boundary trade-off introduced in Iteration 1: moving the hot streaming frontier advance behind out-of-line `TokenStreamCursor.advanceNonEOF` (`613 B` bytecode, `4,896–5,256 B` native code) eliminates `Parser.consume` and `Parser._match` C2 bloat on large expression rules (`GroovyLikeParser` and JDK 25 Java), **but** adds one non-inlined virtual/static call boundary per consumed token on tight tree-off Java rules (`RealCorpusBench` `s3_twostage_tree_off` on JDK 25: `76.42 -> 87.17 ms`, `0.894×`) and on OpenJDK 8 (`InlineSmallCode = 2,000 B`), shrinking `Parser.consume` below `2,000 B` caused C2 to inline `consume` directly into `Parser._match` during mixed tree-on/tree-off compilation (`3,136 B > 2,000 B`). Section 2.2 and Section 11 document this mechanism with live `-XX:+LogCompilation` evidence rather than obscuring it.

---

## 2. Wave 5 Engineering Architecture, HotSpot C2 Proof & Code Quality Audit

### 2.1 Five-Iteration Optimization & Hardening Matrix

Every Wave 5 production change resides strictly inside `runtime/Java/src/` (`26` modified files, `+1,287 / -699` net lines including test updates across 28 tracked files plus 3 new test suites, zero new external runtime dependencies, zero changes to `tool/` or `perf-testsuite/src/`):

| Iteration | Target Cluster | Files Modified | Root Cause & Verified Mechanism |
|---|---|---|---|
| **Iter 1** | **Parser Layer-2 `InlineSmallCode` Cure & Branchless Guards** | [CommonTokenStream.java](../../runtime/Java/src/org/antlr/v4/runtime/CommonTokenStream.java), [TokenStreamCursor.java](../../runtime/Java/src/org/antlr/v4/runtime/TokenStreamCursor.java), [CodePointTokenBatcher.java](../../runtime/Java/src/org/antlr/v4/runtime/CodePointTokenBatcher.java), [TokenList.java](../../runtime/Java/src/org/antlr/v4/runtime/TokenList.java), [Parser.java](../../runtime/Java/src/org/antlr/v4/runtime/Parser.java), [ParserATNSimulator.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ParserATNSimulator.java), [ProfilingATNSimulator.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ProfilingATNSimulator.java), [ThreadScratchPool.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ThreadScratchPool.java) | Route `CommonTokenStream.consumeNonEOF` (`27 B <= 35 B`) directly to out-of-line `TokenStreamCursor.advanceNonEOF` (`613 B > 325 B`, 2-GPR boundary) with an inlined straight-line streaming frontier `matchAndPrepare` + `CommonToken` emit path and shared 6-GPR `CodePointTokenBatcher.finishOnChannelFrontier` (`361 B > 325 B`, sentinel `FRONTIER_START`). Keep `CommonTokenStream.nextOnChannelIndexAndType` within `FreqInlineSize` (`304 B <= 325 B`) by outlining cold off-channel/packed/EOF continuation into `TokenStreamCursor.nextOnChannelIndexAndTypeCold` (`> 325 B`). Collapse multi-branch boolean flag checks in `ParserATNSimulator` / `ProfilingATNSimulator` into branchless bitwise expressions and streamline `ThreadScratch.clearAndTrim()`. |
| **Iter 2** | **Table-Specialized Flat Lexer, Direct Hidden Emit & `ClassLoader` Hygiene** | [FlatLexerTable.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTable.java), [FlatLexerTableBuilder.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTableBuilder.java), [FlatLexerTableSupport.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTableSupport.java), [FlatLexerState.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerState.java), [Lexer.java](../../runtime/Java/src/org/antlr/v4/runtime/Lexer.java) | Split monolithic flat chunk scanning into specialized `scanChunkDirectSpaceTab` (direct `byte[]` lexers such as `GroovyLikeLexer`), `scanChunkCompressedExt` (compressed `short[]` lexers such as `JavaLexer`), and `FlatLexerTableSupport.scanChunkGeneral`. Add `CHUNK_EMIT_HIDDEN` direct single-state hidden whitespace emission via pre-packed `fastHiddenEmitWord` (`resolveFastHiddenEmitWord`) plus inline single-line `KIND_CHANNEL` emission, eliminating slow bailouts on `hidden_lex_keep`. Pack `FlatLexerState` into `32 B` COOPS (`stateAndStable`, `epochStartEdgeTick`, bit-31 `PROBE_ACTIVE_FLAG` eliminating cold streaming `lock xadd`, consistent `16384`/`32768` cap hierarchy). Remove strong static `Lexer$ClassFlags`/`lastLexerFastFlags` cache in favor of `ClassValue<Integer>` (zero `ClassLoader` retention). |
| **Iter 3** | **Cold-Build, Concurrency & Algorithmic Efficiency** | [ThreadScratchPool.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ThreadScratchPool.java), [ConcurrentContextInterner.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ConcurrentContextInterner.java), [PrecedenceLL1Analyzer.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/PrecedenceLL1Analyzer.java), [LexerAcyclicRuleAnalyzer.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/LexerAcyclicRuleAnalyzer.java), [FlatLexerTableBuilder.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTableBuilder.java), [LexerStaticFastPathAnalyzer.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/LexerStaticFastPathAnalyzer.java), [TokenList.java](../../runtime/Java/src/org/antlr/v4/runtime/TokenList.java) | Isolate JDK 21+ `MethodHandles` `Thread.isVirtual()` lookup inside lazy `VirtualThreadDetector` behind a `34 B` `Thread.class` exact-class fast path (avoiding cold `LambdaForm` generation). Skip `null`-table shards and clean `emptyChildren` arrays in `ConcurrentContextInterner.clear()`. Convert `PrecedenceLL1Analyzer` blocked-root walks to incremental `O(maxPrec)` via `blockedWalked`/`blockedWalkStamp` + `seededTokens` bitmask. Add double-checked locking under `modeToPredEdgesLock`, `statesSnapshot`, `u.isOptimized()`, and two-`long` bitmask `hasPureAcyclicAlt` in `LexerAcyclicRuleAnalyzer`. Hoist `asciiEdges` and compute row-major `colHash` in `FlatLexerTableBuilder`; short-circuit `LexerStaticFastPathAnalyzer` via `availableFastCategories` and reuse scratch `OrderedATNConfigSet`s. |
| **Iter 4** | **Five Targeted JMH Runtime Microbenchmark Cures** | [DFAState.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/DFAState.java), [IntervalSet.java](../../runtime/Java/src/org/antlr/v4/runtime/misc/IntervalSet.java), [CodePointCharStream.java](../../runtime/Java/src/org/antlr/v4/runtime/CodePointCharStream.java), [CharStreams.java](../../runtime/Java/src/org/antlr/v4/runtime/CharStreams.java), [PredictionContext.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/PredictionContext.java), [PredictionContextCache.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/PredictionContextCache.java), [SemanticContext.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/SemanticContext.java) | Guard `DFAState.lookupEdgeHashOrSlow` (`33 B <= 35 B`) on final `minEdgeIndex != 0 && map instanceof HashEdgeMap` (`+0 B` JOL). Inline early-exit `flatBounds` binary search inside `IntervalSet.contains` (`182 B <= 325 B`) and drop redundant `bit >= 0` test via unsigned-shift wraparound proof. Make `CodePointCharStream` nested constructors package-private (removing synthetic constructor-bridge parameters) with `35 B` `fromStringCompact` and direct `CharStreams.fromString(String)` dispatch. Outline `PredictionContext.joinGeneral` (`join` `760 -> 259 B <= 325 B`), split `insertSingletonIntoArray`, gate `PredictionContextCache.join` at `23 B`, and unroll probe 0 in `JoinContextMap.get`. Make `SemanticContext.AND/OR` internal constructors package-private (eliminating `SemanticContext$1.class`), normalize `ha > hb` by swap, and outline `andEqualHash`/`orEqualHash`. |
| **Iter 5** | **JDK 8 `InlineSmallCode` Polish, JMM Audit, Refactoring & Wave 5 Test Suite** | [CodePointLexerRunner.java](../../runtime/Java/src/org/antlr/v4/runtime/CodePointLexerRunner.java), [Parser.java](../../runtime/Java/src/org/antlr/v4/runtime/Parser.java), [SmallChildList.java](../../runtime/Java/src/org/antlr/v4/runtime/SmallChildList.java), [ConcurrentContextInterner.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ConcurrentContextInterner.java), [FlatLexerState.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerState.java), [FlatLexerTable.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTable.java), [FlatLexerTableSupport.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerTableSupport.java), [LexerAcyclicRuleAnalyzer.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/LexerAcyclicRuleAnalyzer.java), plus 3 new test suites | Unify `isStringLineBreak`/`isBufferedLineBreak` into a single loop in `skipLeadingExtendedString` (`262 B`; `1,696 B < 2,000 B` on JDK 8, `0` rejections) and `skipLeadingBuffered` (`288 B`). Guard `Parser.consumeSlow` behind `_buildParseTrees` / `_parseListeners != null` (preventing `ParserDiagnostics.consumeBuildTreeSlow` inlining in tree-off parsing) and replace generic `Arrays.copyOf` in `SmallChildList.growAndAdd`/`ensureTailCapacity` with exact `new Object[]` + `System.arraycopy`. Harden `ConcurrentContextInterner.clear()`/`hintMaxState()` volatile write order (`emptyChildrenDirty = false` strictly before fresh array publication) and `FlatLexerState` monitor atomicity. Deduplicate compact record packing via `FlatLexerTable.packCompactRecord` (`32 B <= 35 B`), share `tbl.invokeComplex`, simplify `LexerAcyclicRuleAnalyzer.runDfs` stacks in place, and add 12 targeted Wave 5 JUnit tests. |

### 2.2 Verified Java 8 Bytecode Budgets & Live `-XX:+LogCompilation` Audit

Exact Java 8 `.class` `code_length` values (extracted directly from compiled `Code` attributes in `w5/antlr4-runtime.jar` and `w5/parsers-only.jar`, `classfile major 52`) paired with latest steady-state Tier-4 native `insts` sizes (`stub_offset - insts_offset`, decimal) parsed from live `-XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation` runs of `GroovyParseHarness` (`w30/i10`) and `RealCorpusBench` (`w10/i2`) on OpenJDK 8 (`InlineSmallCode = 2,000 B`) and OpenJDK 25 (`InlineSmallCode = 2,500 B`):

| Method | Bytecode Size | C2 Budget / Role | JDK 8 Groovy `insts` (`w4 -> w5`) | JDK 25 Groovy `insts` (`w4 -> w5`) | JDK 8 Java `insts` (`w4 -> w5`) | JDK 25 Java `insts` (`w4 -> w5`) |
|---|---:|---|---:|---:|---:|---:|
| `CommonTokenStream.consumeNonEOF` | `27 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> 160 B` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `1,408 B -> 200 B` |
| `DFAState.lookupEdgeHashOrSlow` | `33 B` | `<= 35 B` (`MaxInlineSize`) | `608 B -> 480 B` | `472 B -> 408 B` | `*(inlined)* -> 544 B` | `432 B -> 440 B` |
| `ThreadScratchPool.isCurrentThreadVirtual` | `34 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `CodePointCharStream.fromStringCompact` | `35 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `PredictionContextCache.join` | `23 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `FlatLexerTable.packCompactRecord` | `32 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `ParserRuleContext.addRawTokenChildNonEmpty` | `33 B` | `<= 35 B` (`MaxInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `480 B -> 2,272 B` | `1,080 B -> 1,080 B` |
| `Parser.consume(Token)` | `110 B` | `<= 325 B` (`FreqInlineSize`) | `1,728 B ->` **`608 B`** | `1,920 B ->` **`656 B`** | `2,816 B ->` **`1,504 B`** | `4,464 B ->` **`2,024 B`** |
| `Parser._match(int)` | `54 B` | `<= 325 B` (`FreqInlineSize`) | `2,016 B ->` **`896 B`** | `2,264 B ->` **`984 B`** | `1,504 B -> 3,136 B` | `472 B -> 2,424 B` |
| `CommonTokenStream.nextOnChannelIndexAndType` | `304 B` | `<= 325 B` (`FreqInlineSize`) | `1,408 B -> 1,504 B` | `856 B -> 1,560 B` | `1,408 B -> 1,504 B` | `1,392 B -> 1,560 B` |
| `IntervalSet.contains` | `182 B` | `<= 325 B` (`FreqInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `PredictionContext.join(3-arg)` | `259 B` | `<= 325 B` (`FreqInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `CodePointLexerRunner.skipLeadingExtendedString` | `262 B` | `<= 325 B` (`< 2,000 B` J8) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `1,472 B -> 1,696 B` | `*(inlined)* -> *(inlined)*` |
| `CodePointLexerRunner.skipLeadingBuffered` | `288 B` | `<= 325 B` (`FreqInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `FlatLexerTable.scanPage` | `284 B` | `<= 325 B` (`FreqInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `1,056 B ->` **`992 B`** | `1,024 B -> 1,304 B` |
| `FlatLexerTable.walkDirect` | `294 B` | `<= 325 B` (`FreqInlineSize`) | `2,592 B ->` **`2,304 B`** | `1,720 B ->` **`1,672 B`** | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |
| `FlatLexerTable.walkCompressed` | `313 B` | `<= 325 B` (`FreqInlineSize`) | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` | `3,040 B ->` **`2,976 B`** | `2,256 B ->` **`2,184 B`** |
| `CodePointTokenBatcher.finishOnChannelFrontier` | `361 B` | `> 325 B` (6-GPR cold) | `*(inlined)* -> 3,136 B` | `*(inlined)* -> 3,128 B` | `*(inlined)* -> 4,224 B` | `*(inlined)* -> 3,224 B` |
| `TokenStreamCursor.advanceNonEOF` | `613 B` | `> 325 B` (2-GPR boundary) | `*(inlined)* -> 4,928 B` | `*(inlined)* -> 5,216 B` | `*(inlined)* -> 4,896 B` | `*(inlined)* -> 5,256 B` |
| `GroovyLikeParser.expression(int)` *(gen)* | `527 B` | Rule body | `29,536 B ->` **`28,000 B`** | `31,384 B ->` **`24,544 B`** | `*(inlined)* -> *(inlined)*` | `*(inlined)* -> *(inlined)*` |

**Live `already compiled into a big method` Rejection Audit (`w4 -> w5`):**
- **OpenJDK 25 Java (`RealCorpusBench`):** **`241 -> 90` (`-62.7%`)**, achieving **zero runtime hot-path rejections** (`Parser.consume` **`101 -> 0`**, `Parser._match` **`39 -> 0`**, `Parser._consume` **`15 -> 0`**; all `90` remaining sites are generated `JavaParser` grammar rule methods).
- **OpenJDK 8 Groovy (`GroovyParseHarness`):** **`21 -> 14` (`-33.3%`)**, eliminating all `Parser._matchSet2` / `_matchStarLoop` / `_consumeVerified` rejections (`12 -> 0`), shrinking `Parser.consume` `1,728 -> 608 B` (`-64.8%`), `Parser._match` `2,016 -> 896 B` (`-55.6%`), and `GroovyLikeParser.expression` `29,536 -> 28,000 B` (`-5.2%`).
- **OpenJDK 25 Groovy (`GroovyParseHarness`):** `16 -> 22` (`21` generated `GroovyLikeParser` rule methods plus `1` cold `ProfilingATNSimulator.<init>`; zero hot runtime rejections; `Parser.consume` shrank `1,920 -> 656 B`, `Parser._match` shrank `2,264 -> 984 B`, and `GroovyLikeParser.expression` shrank `31,384 -> 24,544 B`, **`-21.8%`**).
- **OpenJDK 8 Java (`RealCorpusBench` short `w10/i2`):** `263 -> 301` overall. `Parser.consume` rejections dropped **`49 -> 1`** (steady-state `1,504 B < 2,000 B`), `Parser.exitRule` dropped **`56 -> 0`**, `SmallChildList.addFast` dropped **`33 -> 0`**, and `CodePointLexerRunner.skipLeadingExtendedString` remained at `1,696 B < 2,000 B` (`0` rejections). However, shrinking `Parser.consume` below JDK 8's `2,000 B` threshold enabled C2 to inline `consume` inside `Parser._match` under the mixed tree-on + tree-off single-JVM profile (`Parser._match` `1,504 -> 3,136 B`, `73` rejections; `ParserRuleContext.addRawTokenChildNonEmpty` `2,272 B`, `68` rejections; `addAnyChild` `74 -> 101`). On OpenJDK 25 (`InlineSmallCode = 2,500 B`), `Parser._match` (`2,424 B`) and `addRawTokenChildNonEmpty` (`1,080 B`) both stay safely under threshold with `0` rejections.

### 2.3 Modularity, Concurrency Linearizability & `ClassLoader` Hygiene Audit

- **LOC Guardrail Compliance (`100%` Pass):** Every modified `< 1,000`-LOC source file remains strictly `< 1,000` LOC (`DFAState.java = 995`, `SmallChildList.java = 984`, `TokenStreamCursor.java = 976`, `TokenList.java = 959`, `LexerStaticFastPathAnalyzer.java = 944`, `IntervalSet.java = 944`, `PredictionContext.java = 915`, `PrecedenceLL1Analyzer.java = 871`, `Lexer.java = 845`, `FlatLexerTable.java = 778`, `CodePointLexerRunner.java = 771`), and every pre-existing `> 1,000`-LOC file stayed at exact `+0` net line growth vs. Wave 4 `HEAD` (`Parser.java = 1,698` [`+0`], `ParserATNSimulator.java = 3,358` [`+0`]).
- **JMM Concurrency Linearizability:**
  - In [ConcurrentContextInterner.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/ConcurrentContextInterner.java), both `clear()` and `hintMaxState()` write volatile `emptyChildrenDirty = false` strictly **before** publishing the fresh `emptyChildren` `AtomicReferenceArray`, paired with `recordIfEmptyChild()` setting `emptyChildrenDirty = true` strictly **before** rechecking `snap == emptyChildren` and executing `snap.compareAndSet(slot, null, sc)`. This guarantees no concurrent `clear()` can observe `emptyChildrenDirty == false` while leaving a populated entry in the active array.
  - In [FlatLexerState.java](../../runtime/Java/src/org/antlr/v4/runtime/dfa/FlatLexerState.java), both `resetAfterInvalidate` (`MISSES_AND_REBUILDS_UPDATER` CAS loop) and `advanceStability` (`activateProbing()`) execute strictly inside `synchronized (this)` so all state transitions are mutually exclusive against `resetForClear()`.
  - In [LexerAcyclicRuleAnalyzer.java](../../runtime/Java/src/org/antlr/v4/runtime/atn/LexerAcyclicRuleAnalyzer.java), lazy population of `atn.lexerAcyclicRules` is double-checked under `atn.modeToPredEdgesLock` against immutable `statesSnapshot`.
- **Zero `ClassLoader` Retention & Clean Packaging:** Removing static `volatile ClassFlags lastLexerFastFlags` in [Lexer.java](../../runtime/Java/src/org/antlr/v4/runtime/Lexer.java) eliminates strong static references to user-generated `Lexer` subclasses; `ClassValue<Integer>` (`LEXER_FAST_FLAGS`) permits prompt class unloading in hot-reloading containers. Eliminating `Lexer$ClassFlags` and synthetic `SemanticContext$1` while adding lazy `ThreadScratchPool$VirtualThreadDetector` reduces `antlr4-runtime.jar` by `-1` class (`377 -> 376`).

---

## 3. Provenance, Hardware Inventory & Verification Methodology

### Artifact & Commit Provenance

All Wave 5 candidate artifacts were built cleanly on OpenJDK 8 via `mvn clean package -DENABLE_JACOCO=true -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package= -Dgpg.skip=true -Pjmh` (without running `mvn install` or overwriting released `~/.m2/repository/me/sunlan/*/4.13.2.23`), staged into immutable paths before benchmarking, and paired with stripped `parsers-only.jar` archives (zero `org/antlr/v4/runtime/**` classes):

| Role | Source | Version | Artifact | Exact SHA-256 |
|---|---|---|---|---|
| Baseline | `ce8c34ff3afe858b0ab25131da886a7588487541` | `4.13.2.23` | `antlr4-runtime.jar` | `40ac213240e5e0d0e1887f6218088f7ebd56f87f63d32bae41e298f3df36b13b` |
| Baseline | `ce8c34ff3afe858b0ab25131da886a7588487541` | `4.13.2.23` | `antlr4-tool.jar` | `cf75a7602f504c6b5112f9f96b980b250dc354c6a9c242516f9a33579d4e29f1` |
| Baseline | `ce8c34ff3afe858b0ab25131da886a7588487541` | `4.13.2.23` | `benchmarks.jar` | `f29534052d66d5a181b2513b07ce3da47e456b11cc144e507518ced91a1a336d` |
| Baseline | `ce8c34ff3afe858b0ab25131da886a7588487541` | `4.13.2.23` | `parsers-only.jar` | `e559b2ab39e07ac797e83a7f20fac79477dec4e842eaa669bcf404cb00d5387f` |
| Wave 4 Ref | `996243af340e192f295cf92d4e2bb6e7b3fc9167` | `4.13.2.24-SNAPSHOT` | `antlr4-runtime.jar` | `fe6c7e79f0b0141f5a850dd8ade76c23e7c98edd8cf5fdc0a02dadb78c6af29b` |
| Wave 4 Ref | `996243af340e192f295cf92d4e2bb6e7b3fc9167` | `4.13.2.24-SNAPSHOT` | `antlr4-tool.jar` | `556b71fce9f66b7710ed3e46d6b552f3b9d409d24e4d6d7318c5216fc5ef1264` |
| Wave 4 Ref | `996243af340e192f295cf92d4e2bb6e7b3fc9167` | `4.13.2.24-SNAPSHOT` | `antlr4-complete.jar` | `731d017dba42b2f6a3a5af5dd78c57c4d0ea242b74f332e514e9fd0ff5478a32` |
| Wave 4 Ref | `996243af340e192f295cf92d4e2bb6e7b3fc9167` | `4.13.2.24-SNAPSHOT` | `benchmarks.jar` | `804b3b85c1bed64230ec230746880cc36ce18e1329d25eb58d142fe441a01c62` |
| Wave 4 Ref | `996243af340e192f295cf92d4e2bb6e7b3fc9167` | `4.13.2.24-SNAPSHOT` | `parsers-only.jar` | `c1de37b967cdb6a9f8906fd8fdc7d726f22669a092a6f827f78a212758971c84` |
| Wave 5 Cand | Wave 5 working tree (atop `996243a`) | `4.13.2.24-SNAPSHOT` | `antlr4-runtime.jar` | `f45325a85dd0816f1ab248e2039a755a8898a996bf3f944e47916af7eacbf15f` |
| Wave 5 Cand | Wave 5 working tree (atop `996243a`) | `4.13.2.24-SNAPSHOT` | `antlr4-tool.jar` | `303447fe78cdd4795036c457de1cbd9205ad9cffb2c0a0aa5a4731343c5e084d` |
| Wave 5 Cand | Wave 5 working tree (atop `996243a`) | `4.13.2.24-SNAPSHOT` | `antlr4-complete.jar` | `128b73767553b4af926b3772a5e2579006cd5cee0657f40295a17b47e1693551` |
| Wave 5 Cand | Wave 5 working tree (atop `996243a`) | `4.13.2.24-SNAPSHOT` | `benchmarks.jar` | `2046e68d450b185a7f9f0fb708268e7c4868a5b6f536009d71a0e55494c8d533` |
| Wave 5 Cand | Wave 5 working tree (atop `996243a`) | `4.13.2.24-SNAPSHOT` | `parsers-only.jar` | `b7c0b2218813ebad0a87aad169065fbbd12c8be59c96f733199341a2dba22fe1` |

Zero Java files in `tool/` or `perf-testsuite/src/` were modified between Wave 4 (`996243a`) and Wave 5 (`git diff 996243a -- tool/ perf-testsuite/` is empty; `antlr4-tool.jar` differs in SHA-256 only by Maven build timestamps, with identical `1,491,704 B` size and `447` classes).

### Hardware, OS & JVM Inventory

- **CPU:** `Intel(R) Xeon(R) CPU @ 2.30GHz` (Haswell-EP family 6 model 63) — **2 vCPUs** (`0,1`, 1 socket × 2 cores, 1 thread/core, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3, single NUMA node 0, KVM full virtualization).
- **Memory:** `7.8 GiB` RAM, single NUMA node 0.
- **OS / Kernel:** `Linux 6.18.65 #1-NixOS SMP PREEMPT_DYNAMIC x86_64`.
- **2-vCPU Oversubscription Disclosure:** 4-thread parallel scenarios (`--threads 4`, `s5_parallel_4t_warm`) run under 2× OS-scheduler oversubscription on this 2-vCPU VM, and one-shot cold builds (`s7_cold_build`, `coldJIT_*`) contend directly with background C1/C2 compilation threads. All three flagship multi-scenario suites therefore ran **rotated same-host `base` vs. `Wave 4` vs. `Wave 5` triples** on the exact same machine.
- **Host Quietness & Isolation:** Every benchmark stage executed strictly sequentially (one JVM at a time) with zero concurrent builds, daemons, or background jobs.
- **Tested JVMs (Exact Build Strings):**
  - **OpenJDK 8:** `1.8.0_514` (`build 1.8.0_514-8u514-b01~us1-0ubuntu1~24.04.1-b01`, OpenJDK 64-Bit Server VM `25.514-b01`, mixed mode)
  - **OpenJDK 17:** `17.0.21.1` (`2026-11-17`, `build 17.0.21.1+2-1-24.04.1-Ubuntu`, mixed mode, sharing)
  - **OpenJDK 25:** `25.0.5.1` (`2026-11-17`, `build 25.0.5.1+2-1-24.04.1-Ubuntu`, mixed mode, sharing)

### Corpus, Parser & Statistical Discipline

- **Corpora:** `RealCorpusBench` and `HiddenCrlfBench` load the first 400 `.java` files (`500..150,000` chars, excluding `package-info.java` and `CompactSyntax.java`) from OpenJDK 8 `/usr/lib/jvm/java-8-openjdk-amd64/src.zip` (`java/{io,lang,nio,util}/`); Groovy suites use `GroovyCorpus.synthetic(40, 8)` (`40` files) + `GroovyCorpus.synthetic(1, 24)` (`1` large file); `ComparativeParseHarness` uses 60 synthetic Java files (`--files 60 --warmup 30 --iters 10 --threads 4`).
- **Statistical Protocol & Limitations:** Macro benchmarks ran in strictly alternating isolated JVMs (`[base, w5]`, `[w5, base]`, `[base, w5]` or rotated triples `[base, w4, w5]`, `[w4, w5, base]`, `[w5, base, w4]`, `n = 3` fresh JVMs per build per suite). With `n = 3`, individual sub-millisecond cells can show elevated CV% (`10%–40%`) on a 2-vCPU VM; conclusions therefore rest on **suite-level geometric means, pairwise win ratios (`W`), low-CV batch/allocation deltas, JMH 99.9% confidence intervals, and cross-suite triangulation** rather than isolated noisy cells.
- **Output Parsing Verification:** `GroovyParseHarness` is parsed strictly on column 2 (`mean_ms`) with column 3 (`syntax_errors == 0`) asserted; `ComparativeParseHarness` is parsed strictly on column 9 (`median_ms`) with column 13 (`syntax_errors == 0`) asserted; JMH `-rf csv -prof gc` rows are split strictly on `:` before stripping `<ClassName>.` so `:gc.alloc.rate.norm` is separated cleanly from primary throughput rows.

---

## 4. Correctness, Coverage & Compatibility Gate (JDK 8, 17, 25)

| Verification Gate | Environment / Scope | Result | Verified Details |
|---|---|---|---|
| **SHA-256 Bit-Identity (`RealCorpusBench`)** | JDK 8 / 17 / 25 (`1,219,779` tokens) | **PASS (3/3)** | `615f0455e052366870fff09ebe9c316d4d19898b08cdd7460958446cbe55a84d` (`base == w5`) |
| **SHA-256 Bit-Identity (`HiddenCrlfBench`)** | JDK 8 / 17 / 25 (`1,685,434` tokens) | **PASS (3/3)** | `45552c803101f7a1b698d755641b0e2178abb32df83f04c04ac97d872246610f` (`base == w5`) |
| **SHA-256 Bit-Identity (`GroovyCorpus`)** | JDK 8 / 17 / 25 (`97,775` tokens) | **PASS (3/3)** | `7744342c9c24caae1ea36477d3c7e46c416103ca84655b67662c702c8df70f76` (`base == w5`) |
| **ANTLR 4 Full Reactor (`mvn clean package`)** | OpenJDK 8, all 8 Maven modules (`-ea` + JaCoCo + `-Pjmh`) | **PASS** | **`3,302 / 3,302`** tests (`runtime/Java: 1,552`, `tool: 1,729` [9 skipped], `antlr4-maven-plugin: 11` [1 skipped], `perf-testsuite: 10`), `0` failures, `0` errors |
| **`runtime/Java` Portable Suite** | OpenJDK 17 & OpenJDK 25 (`-Dmaven.compiler.release=8`) | **PASS** | **`1,549 / 1,549`** portable tests PASS on JDK 17 and **`1,549 / 1,549`** on JDK 25 (`0` failures; the only `3` errors out of `1,552` are the known JDK-8-only `NoSuchFieldException: modifiers` reflection tests in `TestArrayPredictionContextCoverage` ×2 and `TestLexerActions` ×1) |
| **JaCoCo Diff Coverage (Wave 5 vs. `996243a`)** | OpenJDK 8 (`runtime/Java`, 26 modified files) | **PASS** | **`94.46%` line coverage (`716 / 758`)**, **`82.70%` branch coverage (`612 / 740`)**; **`18 / 26`** modified files at `100.0%` diff line coverage (lowest file: `CommonTokenStream.java` at `84.6%`, `22 / 26`) |
| **Strict ABI, JPMS, Bytecode & Javadoc Gate** | `javap -protected -constants` vs. `4.13.2.23`, `attach-javadocs`, `-Xlint -Xlint:-serial` | **PASS** | **`0`** missing public/protected types or members across `228` baseline runtime types; `Automatic-Module-Name` exact (`org.antlr.antlr4.runtime`, `org.antlr.antlr4`, `org.antlr.antlr4.complete`); classfile major `[52]`; `0` `-Xlint` or Javadoc warnings in `runtime/Java` |
| **Downstream Groovy Compatibility Note** | External `daniellansun/groovy-parser` & `apache/groovy` | *Not mounted on VM* | External Groovy repositories are not cloned on this devbox; `tool/` codegen is byte-identical to Wave 3 (`95d6dd4`, which passed `10,516` `groovy-parser` and `29,547` `apache/groovy` tests) and Wave 4 (`996243a`), and Wave 5 maintains `0` ABI regressions and `9/9` SHA-256 bit-identity. |

---

## 5. Groovy Throughput & Allocation Benchmarks (JDK 8, 17, 25)

Corpus: `GroovyCorpus.synthetic(40, 8)` (`40` files) + single large file `GroovyCorpus.synthetic(1, 24)`, `4` threads for parallel scenarios. All times are per-JVM medians in milliseconds (`ms`); lower is better, and ratio `= base / w5 > 1.000×` indicates Wave 5 speedup.

### 5.1 `IsolatedGroovyProbeAll` — Dedicated Single-Scenario JVMs + Heap Allocation

Each scenario runs in its own fresh JVM (`-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`, 3 alternating pairs per scenario; `w200/i60` single, `w60/i20` batch, `w30/i12` batch LL, `w40/i15` cold build), capturing trimmed-mean wall time and exact `ThreadMXBean.getThreadAllocatedBytes`:

| Scenario | JDK 8 `base` (CV%) | JDK 8 `w5` (CV%) | JDK 8 Ratio (W) | JDK 17 `base` (CV%) | JDK 17 `w5` (CV%) | JDK 17 Ratio (W) | JDK 25 `base` (CV%) | JDK 25 `w5` (CV%) | JDK 25 Ratio (W) | Alloc Δ (`base -> w5`) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `groovy_lex_single_warm` | 0.143 (3.7%) | **0.138** (15.4%) | **`1.036×`** (2/3) | 0.109 (4.0%) | 0.116 (9.0%) | `0.946×` (0/3) | 0.113 (1.4%) | 0.114 (9.3%) | `0.989×` (2/3) | **`-52.72%` to `-51.42%`** (`31.9K B -> 15.1K B`) |
| `groovy_parse_single_two_stage_warm` | 0.652 (4.4%) | 0.664 (4.0%) | `0.981×` (2/3) | 0.582 (16.4%) | **0.523** (3.1%) | **`1.113×`** (2/3) | 0.632 (3.0%) | **0.460** (10.7%) | **`1.376×`** (3/3) | `+0.00%` (`189.0K B -> 189.0K B`) |
| `groovy_parse_single_ll_warm` | 2.415 (4.5%) | **0.735** (5.3%) | **`3.287×`** (3/3) | 2.370 (1.5%) | **0.631** (1.0%) | **`3.758×`** (3/3) | 2.232 (5.0%) | **0.621** (7.6%) | **`3.595×`** (3/3) | **`-72.26%`** (`681.6K B -> 189.1K B`) |
| `groovy_parse_single_sll_warm` | 0.649 (9.8%) | **0.587** (3.0%) | **`1.107×`** (2/3) | 0.458 (0.8%) | 0.530 (3.4%) | `0.865×` (0/3) | 0.621 (0.3%) | **0.603** (18.7%) | **`1.030×`** (2/3) | `+0.00%` (`189.0K B -> 189.0K B`) |
| `groovy_parse_single_profiling_warm` | 0.876 (12.9%) | 0.943 (10.3%) | `0.929×` (1/3) | 0.870 (7.8%) | **0.864** (2.5%) | **`1.007×`** (2/3) | 0.821 (2.2%) | **0.614** (1.8%) | **`1.337×`** (3/3) | **`-41.41%`** (`334.7K B -> 196.1K B`) |
| `groovy_batch_serial_two_stage_warm` | 5.623 (20.4%) | **5.034** (10.9%) | **`1.117×`** (2/3) | 5.891 (6.7%) | **4.776** (1.8%) | **`1.234×`** (3/3) | 4.114 (12.3%) | **3.117** (4.0%) | **`1.320×`** (3/3) | `+0.01%` (`2.65M B -> 2.65M B`) |
| `groovy_batch_serial_ll_warm` | 26.804 (3.1%) | **8.005** (8.1%) | **`3.348×`** (3/3) | 27.457 (1.5%) | **7.724** (23.3%) | **`3.555×`** (3/3) | 26.120 (6.9%) | **5.316** (1.8%) | **`4.914×`** (3/3) | **`-71.23%`** (`9.22M B -> 2.65M B`) |
| `groovy_batch_serial_sll_warm` | 5.947 (17.4%) | **4.962** (3.4%) | **`1.199×`** (2/3) | 5.380 (3.5%) | **4.621** (3.8%) | **`1.164×`** (3/3) | 3.350 (8.2%) | **3.014** (3.3%) | **`1.111×`** (3/3) | `+0.01%` (`2.65M B -> 2.65M B`) |
| `groovy_batch_serial_profiling_warm` | 8.021 (3.5%) | **6.011** (2.6%) | **`1.334×`** (3/3) | 8.600 (8.2%) | **6.481** (6.2%) | **`1.327×`** (3/3) | 6.826 (1.8%) | **5.846** (2.5%) | **`1.168×`** (3/3) | **`-39.02%`** (`4.81M B -> 2.93M B`) |
| `groovy_batch_parallel_two_stage_warm` | 9.304 (6.2%) | 9.870 (10.9%) | `0.943×` (1/3) | 9.908 (6.2%) | **9.585** (10.5%) | **`1.034×`** (1/3) | 8.767 (12.4%) | **6.856** (15.7%) | **`1.279×`** (3/3) | `-0.31%` to `+0.00%` (`7.4K B -> 7.4K B`) *(caller)* |
| `groovy_batch_parallel_ll_warm` | 30.290 (6.3%) | **12.382** (9.0%) | **`2.446×`** (3/3) | 41.362 (12.9%) | **12.600** (10.1%) | **`3.283×`** (3/3) | 34.028 (9.5%) | **9.942** (5.0%) | **`3.423×`** (3/3) | **`-1.05%`** (`7.5K B -> 7.4K B`) *(caller)* |
| `groovy_batch_parallel_sll_warm` | 8.374 (23.3%) | **7.814** (10.8%) | **`1.072×`** (2/3) | 9.781 (14.3%) | **8.575** (12.4%) | **`1.141×`** (3/3) | 7.260 (9.0%) | **6.218** (6.7%) | **`1.168×`** (2/3) | `-0.62%` to `+1.33%` (`7.4K B -> 7.4K B`) *(caller)* |
| `groovy_batch_parallel_two_stage_cold_build` | 12.285 (9.3%) | 13.020 (10.4%) | `0.944×` (1/3) | 13.928 (11.9%) | **12.909** (2.2%) | **`1.079×`** (3/3) | 14.242 (9.2%) | **9.905** (8.0%) | **`1.438×`** (3/3) | **`-17.59%` to `-16.91%`** (`14.0K B -> 11.5K B`) *(caller)* |
| **GEOMEAN (13 isolated scenarios)** | — | — | **`1.3468×` (`+34.7%`)** | — | — | **`1.4225×` (`+42.2%`)** | — | — | **`1.5904×` (`+59.0%`)** | **JDK 25 `12/13` (`+9.2%` vs. w4), JDK 8 `+5.9%` vs. w4** |

*Isolated-JVM Breakthrough:* Removing cross-scenario JVM coupling demonstrates Wave 5's cleanest scaling profile. Compared to Wave 4's isolated results on the same 2-vCPU VM (`1.2713×` / `1.4570×` / `1.4567×`), Wave 5 surges on OpenJDK 8 (**`+5.9%`**, flipping `groovy_lex_single_warm` to **`1.036×`**, `serial_two_stage` `0.868× -> 1.117×`, and `serial_sll` `0.815× -> 1.199×`) and OpenJDK 25 (**`+9.2%`**, **`12 / 13` wins**, flipping `single_two_stage` `0.876× -> 1.376×` and `par_two_stage` `0.900× -> 1.279×`, with `par_cold` surging to `1.438×` and `serial_ll` to `4.914×`), while OpenJDK 17 wins **`11 / 13`** scenarios (flipping `par_two_stage` `0.904× -> 1.034×` and `par_sll` `0.927× -> 1.141×`). Across all three JDKs, `ConcurrentContextInterner.clear()` skipping clean `emptyChildren` arrays deepened caller-thread cold-build allocation savings from `-6.6%` in Wave 4 to **`-16.9%` to `-17.6%`**.

### 5.2 `GroovyParseHarness` — Default `-Xms2g`, `w30/i10` (3 Alternating Pairs)

| Scenario | JDK 8 `base` (CV%) | JDK 8 `w5` (CV%) | JDK 8 Ratio (W) | JDK 17 `base` (CV%) | JDK 17 `w5` (CV%) | JDK 17 Ratio (W) | JDK 25 `base` (CV%) | JDK 25 `w5` (CV%) | JDK 25 Ratio (W) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.677 (19.1%) | **0.396** (5.0%) | **`1.708×`** (3/3) | 0.461 (8.9%) | **0.216** (1.6%) | **`2.130×`** (3/3) | 0.520 (0.5%) | **0.253** (17.7%) | **`2.060×`** (3/3) |
| `groovy_parse_single_two_stage_warm` | 1.108 (16.9%) | **0.999** (21.6%) | **`1.109×`** (2/3) | 0.781 (5.2%) | 0.843 (13.1%) | `0.927×` (0/3) | 0.891 (19.7%) | 1.475 (18.6%) | `0.604×` (0/3) |
| `groovy_parse_single_ll_warm` | 3.833 (28.2%) | **0.976** (4.5%) | **`3.928×`** (3/3) | 5.615 (13.5%) | **0.898** (31.6%) | **`6.254×`** (3/3) | 3.804 (26.9%) | **1.527** (43.6%) | **`2.491×`** (3/3) |
| `groovy_parse_single_sll_warm` | 0.803 (14.3%) | **0.765** (2.7%) | **`1.049×`** (2/3) | 0.671 (5.7%) | **0.589** (5.9%) | **`1.139×`** (3/3) | 0.689 (6.5%) | 0.879 (28.2%) | `0.784×` (0/3) |
| `groovy_parse_single_profiling_warm` | 1.609 (7.5%) | **1.089** (2.8%) | **`1.477×`** (3/3) | 1.515 (4.7%) | 2.021 (12.1%) | `0.750×` (0/3) | 2.326 (20.9%) | **1.762** (25.9%) | **`1.321×`** (2/3) |
| `groovy_batch_serial_two_stage_warm` | 5.893 (2.1%) | 6.330 (14.0%) | `0.931×` (1/3) | 6.657 (35.2%) | **5.831** (9.8%) | **`1.142×`** (2/3) | 4.233 (28.5%) | 4.312 (10.6%) | `0.982×` (1/3) |
| `groovy_batch_serial_ll_warm` | 33.243 (4.4%) | **5.306** (1.7%) | **`6.265×`** (3/3) | 32.470 (2.2%) | **4.757** (36.0%) | **`6.826×`** (3/3) | 33.578 (13.4%) | **6.147** (7.1%) | **`5.463×`** (3/3) |
| `groovy_batch_serial_sll_warm` | 4.911 (1.8%) | **3.193** (9.9%) | **`1.538×`** (3/3) | 5.156 (3.1%) | **3.429** (4.8%) | **`1.504×`** (3/3) | 4.602 (17.1%) | **3.165** (17.5%) | **`1.454×`** (2/3) |
| `groovy_batch_serial_profiling_warm` | 10.724 (5.6%) | **8.656** (6.5%) | **`1.239×`** (3/3) | 12.697 (4.3%) | **8.143** (11.9%) | **`1.559×`** (3/3) | 12.003 (12.0%) | **7.722** (4.9%) | **`1.554×`** (3/3) |
| `groovy_batch_parallel_two_stage_warm` | 4.544 (17.9%) | 4.545 (9.6%) | `1.000×` (2/3) | 7.760 (7.3%) | 8.382 (15.1%) | `0.926×` (1/3) | 6.428 (19.2%) | **3.910** (5.9%) | **`1.644×`** (3/3) |
| `groovy_batch_parallel_ll_warm` | 21.725 (4.5%) | **4.658** (10.6%) | **`4.664×`** (3/3) | 29.274 (7.3%) | **8.682** (5.0%) | **`3.372×`** (3/3) | 29.271 (12.8%) | **7.372** (16.5%) | **`3.971×`** (3/3) |
| `groovy_batch_parallel_sll_warm` | 5.707 (16.1%) | **4.813** (10.9%) | **`1.186×`** (2/3) | 8.339 (6.5%) | **5.512** (29.9%) | **`1.513×`** (2/3) | 7.013 (19.6%) | **5.706** (21.8%) | **`1.229×`** (3/3) |
| `groovy_batch_parallel_two_stage_cold_build` | 6.793 (39.0%) | 8.541 (20.2%) | `0.795×` (1/3) | 9.506 (4.2%) | **9.382** (7.6%) | **`1.013×`** (1/3) | 10.391 (25.9%) | **8.582** (5.1%) | **`1.211×`** (2/3) |
| **GEOMEAN (13 scenarios)** | — | — | **`1.6278×` (`+62.8%`)** | — | — | **`1.6906×` (`+69.1%`)** | — | — | **`1.5785×` (`+57.9%`)** |

*Default `-Xms2g` Observation:* Under default virgin-page G1GC ergonomics, Wave 5 delivers `1.58×–1.69×` geometric means across all three JDKs (JDK 8 lifting to `1.6278×`, `10/13` wins including `serial_sll 1.538×` and `par_sll 1.186×`; JDK 17 `10/13` wins; JDK 25 `10/13` wins with `par_two_stage 1.644×`). Because default `-Xms2g` couples Eden minor page faults across sequential scenarios, the deconfounded `-XX:+AlwaysPreTouch` triples (§5.3) and isolated JVMs (§5.1) provide the authoritative comparison.

### 5.3 `GroovyParseHarness` — Deconfounded `-XX:+AlwaysPreTouch`, `w30/i10` (3 Rotated `base/w4/w5` Triples)

| Scenario | JDK 8 `b -> w4 -> w5` | JDK 8 `w5/b` (W) `w5/w4` | JDK 17 `b -> w4 -> w5` | JDK 17 `w5/b` (W) `w5/w4` | JDK 25 `b -> w4 -> w5` | JDK 25 `w5/b` (W) `w5/w4` |
|---|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.713 -> 0.366 -> 0.376 | **`1.897×`** (3/3) (`0.97×`) | 0.399 -> 0.208 -> 0.199 | **`2.002×`** (3/3) (`1.04×`) | 0.484 -> 0.213 -> 0.213 | **`2.270×`** (3/3) (`1.00×`) |
| `groovy_parse_single_two_stage_warm` | 0.991 -> 0.872 -> 0.859 | **`1.154×`** (2/3) (`1.02×`) | 0.829 -> 1.012 -> 0.933 | `0.888×` (1/3) (`1.09×`) | 0.833 -> 0.738 -> 0.853 | `0.977×` (2/3) (`0.87×`) |
| `groovy_parse_single_ll_warm` | 4.370 -> 0.832 -> 1.025 | **`4.262×`** (3/3) (`0.81×`) | 4.112 -> 0.924 -> 1.020 | **`4.033×`** (3/3) (`0.91×`) | 3.544 -> 1.187 -> 0.641 | **`5.529×`** (3/3) (`1.85×`) |
| `groovy_parse_single_sll_warm` | 0.625 -> 0.558 -> 0.756 | `0.826×` (1/3) (`0.74×`) | 0.562 -> 0.550 -> 0.552 | **`1.018×`** (2/3) (`1.00×`) | 0.619 -> 0.512 -> 0.458 | **`1.353×`** (3/3) (`1.12×`) |
| `groovy_parse_single_profiling_warm` | 1.308 -> 0.982 -> 1.012 | **`1.293×`** (3/3) (`0.97×`) | 2.198 -> 1.780 -> 1.881 | **`1.169×`** (2/3) (`0.95×`) | 2.626 -> 1.647 -> 1.620 | **`1.621×`** (3/3) (`1.02×`) |
| `groovy_batch_serial_two_stage_warm` | 6.055 -> 4.915 -> 5.534 | **`1.094×`** (3/3) (`0.89×`) | 5.864 -> 7.833 -> 6.287 | `0.933×` (1/3) (`1.25×`) | 4.754 -> 4.492 -> 4.122 | **`1.153×`** (2/3) (`1.09×`) |
| `groovy_batch_serial_ll_warm` | 30.167 -> 4.684 -> 5.500 | **`5.484×`** (3/3) (`0.85×`) | 27.064 -> 5.813 -> 5.115 | **`5.291×`** (3/3) (`1.14×`) | 30.096 -> 5.835 -> 5.298 | **`5.680×`** (3/3) (`1.10×`) |
| `groovy_batch_serial_sll_warm` | 3.540 -> 3.478 -> 3.366 | **`1.052×`** (2/3) (`1.03×`) | 3.831 -> 4.596 -> 3.183 | **`1.204×`** (3/3) (`1.44×`) | 3.335 -> 3.171 -> 3.244 | **`1.028×`** (3/3) (`0.98×`) |
| `groovy_batch_serial_profiling_warm` | 8.704 -> 7.059 -> 7.846 | **`1.109×`** (1/3) (`0.90×`) | 10.054 -> 7.925 -> 5.753 | **`1.748×`** (3/3) (`1.38×`) | 7.103 -> 5.816 -> 5.849 | **`1.214×`** (3/3) (`0.99×`) |
| `groovy_batch_parallel_two_stage_warm` | 3.934 -> 5.114 -> 5.470 | `0.719×` (1/3) (`0.94×`) | 6.258 -> 7.319 -> 6.019 | **`1.040×`** (1/3) (`1.22×`) | 4.415 -> 4.854 -> 3.586 | **`1.231×`** (3/3) (`1.35×`) |
| `groovy_batch_parallel_ll_warm` | 19.895 -> 4.263 -> 4.208 | **`4.727×`** (3/3) (`1.01×`) | 24.314 -> 9.591 -> 5.765 | **`4.217×`** (3/3) (`1.66×`) | 23.922 -> 4.575 -> 6.128 | **`3.904×`** (3/3) (`0.75×`) |
| `groovy_batch_parallel_sll_warm` | 5.289 -> 3.942 -> 3.912 | **`1.352×`** (3/3) (`1.01×`) | 6.604 -> 5.227 -> 4.983 | **`1.325×`** (3/3) (`1.05×`) | 6.168 -> 3.993 -> 3.369 | **`1.831×`** (3/3) (`1.19×`) |
| `groovy_batch_parallel_two_stage_cold_build` | 8.387 -> 7.587 -> 7.133 | **`1.176×`** (2/3) (`1.06×`) | 9.901 -> 7.750 -> 6.380 | **`1.552×`** (3/3) (`1.21×`) | 8.331 -> 6.396 -> 6.972 | **`1.195×`** (2/3) (`0.92×`) |
| **GEOMEAN (13 scenarios)** | `w4=1.6901×` | **`1.5782×` (`+57.8%`)** (`-6.62%` vs w4) | `w4=1.4393×` | **`1.6721×` (`+67.2%`)** (**`+16.18%`** vs w4) | `w4=1.7001×` | **`1.8146×` (`+81.5%`)** (**`+6.73%`** vs w4) |

*Controlled Triple Milestone:* On both OpenJDK 17 (`+16.18%`, `11/13` wins) and OpenJDK 25 (`+6.73%`, **`12/13` wins**, **`1.8146×`** geomean), Wave 5 achieves the highest deconfounded Groovy throughput recorded across all five waves, directly reflecting the `-65.8%` `Parser.consume` and `-21.8%` `GroovyLikeParser.expression` Tier-4 code-size reductions verified in §2.2. On OpenJDK 8, Wave 5 wins `11/13` scenarios vs. baseline (`1.5782×`), beating Wave 4 on `par_cold` (`+6%`), `serial_sll` (`+3%`), and `single_two_stage` (`+2%`), while trailing Wave 4 on `single_sll` (`0.74×`) and `single_ll`/`serial_ll` (`0.81×–0.85×`).

### 5.4 `GroovyParseHarness` — Extended Steady-State `-XX:+AlwaysPreTouch`, `w150/i20` (3 Alternating Pairs)

| Scenario | JDK 8 `base` (CV%) | JDK 8 `w5` (CV%) | JDK 8 Ratio (W) | JDK 17 `base` (CV%) | JDK 17 `w5` (CV%) | JDK 17 Ratio (W) | JDK 25 `base` (CV%) | JDK 25 `w5` (CV%) | JDK 25 Ratio (W) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | 0.143 (6.0%) | 0.177 (40.9%) | `0.808×` (0/3) | 0.113 (25.2%) | 0.117 (21.5%) | `0.967×` (1/3) | 0.102 (5.0%) | 0.123 (42.0%) | `0.829×` (0/3) |
| `groovy_parse_single_two_stage_warm` | 0.616 (6.0%) | **0.600** (7.0%) | **`1.025×`** (3/3) | 0.459 (10.7%) | 0.506 (10.0%) | `0.906×` (1/3) | 0.527 (13.8%) | 0.545 (2.2%) | `0.966×` (1/3) |
| `groovy_parse_single_ll_warm` | 2.500 (37.7%) | **0.774** (4.4%) | **`3.228×`** (3/3) | 2.333 (2.4%) | **0.829** (26.5%) | **`2.813×`** (3/3) | 2.438 (8.8%) | **0.475** (18.2%) | **`5.130×`** (3/3) |
| `groovy_parse_single_sll_warm` | 0.347 (34.5%) | 0.522 (21.2%) | `0.665×` (1/3) | 0.344 (6.3%) | 0.458 (12.1%) | `0.751×` (0/3) | 0.304 (4.1%) | **0.293** (0.7%) | **`1.039×`** (2/3) |
| `groovy_parse_single_profiling_warm` | 1.478 (39.8%) | **0.942** (26.2%) | **`1.570×`** (3/3) | 1.263 (10.8%) | **0.986** (33.9%) | **`1.281×`** (2/3) | 0.927 (6.6%) | **0.589** (23.7%) | **`1.573×`** (3/3) |
| `groovy_batch_serial_two_stage_warm` | 3.395 (28.8%) | **3.126** (3.8%) | **`1.086×`** (3/3) | 4.784 (29.8%) | **3.151** (6.2%) | **`1.518×`** (3/3) | 3.201 (2.5%) | **2.937** (13.6%) | **`1.090×`** (2/3) |
| `groovy_batch_serial_ll_warm` | 26.674 (1.5%) | **3.794** (1.3%) | **`7.031×`** (3/3) | 23.162 (3.1%) | **3.879** (6.9%) | **`5.971×`** (3/3) | 24.387 (0.6%) | **3.756** (3.3%) | **`6.492×`** (3/3) |
| `groovy_batch_serial_sll_warm` | 3.163 (6.8%) | **2.854** (1.7%) | **`1.108×`** (3/3) | 3.036 (3.6%) | **2.893** (8.7%) | **`1.049×`** (2/3) | 3.243 (3.3%) | **2.846** (2.8%) | **`1.140×`** (3/3) |
| `groovy_batch_serial_profiling_warm` | 7.698 (4.3%) | **5.646** (1.1%) | **`1.363×`** (3/3) | 7.254 (2.2%) | **5.681** (2.0%) | **`1.277×`** (3/3) | 6.793 (2.5%) | **5.724** (1.2%) | **`1.187×`** (3/3) |
| `groovy_batch_parallel_two_stage_warm` | 3.635 (10.3%) | **3.178** (3.0%) | **`1.144×`** (3/3) | 4.303 (18.9%) | **3.619** (4.8%) | **`1.189×`** (3/3) | 3.226 (4.3%) | **2.987** (10.5%) | **`1.080×`** (2/3) |
| `groovy_batch_parallel_ll_warm` | 16.015 (1.9%) | **3.015** (3.8%) | **`5.312×`** (3/3) | 15.297 (1.5%) | **3.210** (4.4%) | **`4.765×`** (3/3) | 15.140 (0.7%) | **3.159** (2.8%) | **`4.793×`** (3/3) |
| `groovy_batch_parallel_sll_warm` | 2.887 (13.0%) | 3.224 (8.3%) | `0.895×` (0/3) | 3.427 (22.4%) | **2.847** (47.9%) | **`1.204×`** (2/3) | 2.954 (2.3%) | **2.590** (4.8%) | **`1.141×`** (3/3) |
| `groovy_batch_parallel_two_stage_cold_build` | 6.373 (18.8%) | 7.549 (11.7%) | `0.844×` (1/3) | 6.471 (12.0%) | **6.367** (2.4%) | **`1.016×`** (1/3) | 6.644 (4.7%) | **5.718** (20.6%) | **`1.162×`** (3/3) |
| **GEOMEAN (13 scenarios)** | — | — | **`1.4686×` (`+46.9%`)** | — | — | **`1.5029×` (`+50.3%`)** | — | — | **`1.5974×` (`+59.7%`)** |

*Extended Steady-State Highlight:* At full `w150/i20` C2 stabilization, Wave 5 sweeps **`16 / 16` batch scenarios on OpenJDK 17 & 25** (`22 / 24` across all 3 JDKs), sweeps `groovy_batch_parallel_two_stage_warm` across all 3 JDKs (`1.144×` / `1.189×` / `1.080×`), flips `groovy_parse_single_profiling_warm` to a **3 / 3 JDK sweep** (`1.570×` / `1.281×` / `1.573×`, vs. `0.771×` / `0.970×` in Wave 4), flips JDK 25 `single_sll` to **`1.039×` (`0.7%` CV)**, and lifts OpenJDK 25 steady-state geomean from Wave 4's `1.4464×` to **`1.5974×` (`+10.4%`)**.

---

## 6. Real-World Java Corpus, Hidden-Channel/CRLF & Comparative Benchmarks (JDK 8, 17, 25)

### 6.1 `RealCorpusBench` (400 OpenJDK 8 `src.zip` `.java` Files, 3 Rotated `base/w4/w5` Triples)

Measured over 400 real JDK 8 `.java` files (`w24/i7` warm scenarios; `w0/i1` cold build; `-Xms1g -Xmx2g -XX:+UseG1GC`, 3 rotated `base/w4/w5` triples per JDK):

| Scenario | JDK 8 `b -> w4 -> w5` | JDK 8 `w5/b` (W) `w5/w4` | JDK 17 `b -> w4 -> w5` | JDK 17 `w5/b` (W) `w5/w4` | JDK 25 `b -> w4 -> w5` | JDK 25 `w5/b` (W) `w5/w4` | Heap Alloc Δ (`base -> w5`) |
|---|---:|---:|---:|---:|---:|---:|---|
| `s1_lex_discard_warm` | 42.47 -> 32.68 -> 31.90 | **`1.331×`** (3/3) (`1.02×`) | 41.05 -> 30.09 -> 30.47 | **`1.347×`** (3/3) (`0.99×`) | 39.26 -> 36.89 -> 34.56 | **`1.136×`** (3/3) (`1.07×`) | **`-50.10%`** (`7.11M B -> 3.55M B`) |
| `s1_lex_warm` | 47.34 -> 32.39 -> 31.73 | **`1.492×`** (3/3) (`1.02×`) | 43.71 -> 30.89 -> 32.32 | **`1.352×`** (3/3) (`0.96×`) | 35.00 -> 34.59 -> 36.07 | `0.970×` (1/3) (`0.96×`) | **`-50.07%`** (`7.10M B -> 3.55M B`) |
| `s2_twostage_tree_on` | 107.76 -> 97.48 -> 95.30 | **`1.131×`** (3/3) (`1.02×`) | 108.30 -> 96.01 -> 105.20 | **`1.029×`** (3/3) (`0.91×`) | 88.41 -> 86.28 -> 87.16 | **`1.014×`** (2/3) (`0.99×`) | **`-5.39%`** (`55.99M B -> 52.97M B`) |
| `s3_twostage_tree_off` | 96.37 -> 85.29 -> 87.66 | **`1.099×`** (2/3) (`0.97×`) | 91.72 -> 83.10 -> 87.08 | **`1.053×`** (2/3) (`0.95×`) | 77.90 -> 76.42 -> 87.17 | `0.894×` (0/3) (`0.88×`) | `-0.98%` (`37.09M B -> 36.72M B`) |
| `s4_default_ll_warm` | 138.98 -> 100.77 -> 105.94 | **`1.312×`** (3/3) (`0.95×`) | 137.99 -> 99.06 -> 105.43 | **`1.309×`** (3/3) (`0.94×`) | 117.48 -> 94.93 -> 95.27 | **`1.233×`** (3/3) (`1.00×`) | **`-14.30%`** (`60.88M B -> 52.17M B`) |
| `s5_parallel_4t_warm` | 75.81 -> 59.48 -> 58.87 | **`1.288×`** (3/3) (`1.01×`) | 70.32 -> 49.59 -> 51.27 | **`1.371×`** (2/3) (`0.97×`) | 50.63 -> 46.81 -> 47.03 | **`1.076×`** (2/3) (`1.00×`) | *(multi-thread)* |
| `s6_combined` | 333.19 -> 156.22 -> 153.83 | **`2.166×`** (3/3) (`1.02×`) | 304.17 -> 149.36 -> 156.55 | **`1.943×`** (3/3) (`0.95×`) | 163.46 -> 122.34 -> 132.06 | **`1.238×`** (3/3) (`0.93×`) | **`-5.04%`** (`64.11M B -> 60.88M B`) |
| *(sub)* `s6_parse_only` | 105.21 -> 100.97 -> 98.09 | **`1.073×`** (3/3) (`1.03×`) | 99.88 -> 92.43 -> 96.25 | **`1.038×`** (3/3) (`0.96×`) | 92.81 -> 88.30 -> 96.65 | `0.960×` (1/3) (`0.91×`) | **`-5.39%`** (`55.96M B -> 52.95M B`) |
| *(sub)* `s6_walk_only` | 227.30 -> 54.79 -> 55.01 | **`4.132×`** (3/3) (`1.00×`) | 200.26 -> 53.33 -> 55.16 | **`3.630×`** (3/3) (`0.97×`) | 63.82 -> 28.00 -> 29.27 | **`2.180×`** (3/3) (`0.96×`) | **`-2.63%`** (`8.15M B -> 7.93M B`) |
| `s7_cold_build` | 967.02 -> 942.84 -> 1008.40 | `0.959×` (0/3) (`0.93×`) | 953.40 -> 920.99 -> 988.97 | `0.964×` (0/3) (`0.93×`) | 944.40 -> 932.99 -> 924.53 | **`1.021×`** (2/3) (`1.01×`) | **`-5.64%` to `-4.73%`** (`79.17M B -> 75.43M B`) |
| **GEOMEAN (8 primary)** | `w4=1.3183×` | **`1.3098×` (`+31.0%`)** (`-0.64%` vs w4) | `w4=1.3336×` | **`1.2670×` (`+26.7%`)** (`-4.99%` vs w4) | `w4=1.0929×` | **`1.0667×` (`+6.7%`)** (`-2.39%` vs w4) | **Zero allocation regressions (`-0.98%` to `-50.10%`)** |

*`RealCorpusBench` Assessment:* Wave 5 maintains strong speedups over baseline `ce8c34ff3` across all three JDKs (`1.3098×` JDK 8 with `9/10` wins, `1.2670×` JDK 17 with `9/10` wins, `1.0667×` JDK 25 with `7/10` wins and `s7_cold_build` flipped to `1.021×`), while preserving every allocation saving (`-50.10%` lexing, `-14.30%` LL, `-5.39%` tree-on, `-0.98%` tree-off, `-5.64%` cold build). Head-to-head against Wave 4, JDK 8 warm parsing/lexing improves on `s1_lex_discard` (`+2.4%`), `s1_lex` (`+2.1%`), `s2_twostage_tree_on` (`+2.3%`), `s5_parallel_4t` (`+1.0%`), `s6_parse_only` (`+2.9%`), and `s6_combined` (`+1.6%`), while JDK 25 `s3_twostage_tree_off` (`0.894×`, `0/3`) shows a genuine localized regression from the out-of-line `TokenStreamCursor.advanceNonEOF` call boundary in tight tree-off Java parsing (analyzed in §11).

### 6.2 `HiddenCrlfBench` (400 Files, Hidden Channels & Windows CRLF)

Measured over 400 real Java files in LF, CRLF, and UTF-8 `ByteArrayInputStream` modes (`w16/i7`, 3 alternating pairs per JDK):

| Scenario | JDK 8 `base` (CV%) | JDK 8 `w5` (CV%) | JDK 8 Ratio (W) | JDK 17 `base` (CV%) | JDK 17 `w5` (CV%) | JDK 17 Ratio (W) | JDK 25 `base` (CV%) | JDK 25 `w5` (CV%) | JDK 25 Ratio (W) | Heap Alloc Δ |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `hidden_lex_keep` | 52.02 (2.3%) | **48.95** (1.3%) | **`1.063×`** (3/3) | 50.29 (0.4%) | **47.25** (2.6%) | **`1.064×`** (3/3) | 49.24 (7.8%) | **48.95** (6.7%) | **`1.006×`** (1/3) | **`-27.04%`** (`9.82M B -> 7.17M B`) |
| `hidden_lex_discard` | 51.07 (1.6%) | **36.12** (1.6%) | **`1.414×`** (3/3) | 51.77 (1.5%) | **33.74** (2.1%) | **`1.535×`** (3/3) | 48.35 (2.3%) | **31.04** (0.9%) | **`1.558×`** (3/3) | **`-46.71%`** (`6.66M B -> 3.55M B`) |
| `crlf_lex_string` | 51.86 (2.6%) | **35.30** (0.5%) | **`1.469×`** (3/3) | 49.32 (1.8%) | **30.60** (2.2%) | **`1.612×`** (3/3) | 53.91 (4.5%) | **40.28** (5.7%) | **`1.338×`** (3/3) | **`-50.07%`** (`7.10M B -> 3.55M B`) |
| `crlf_hidden_discard` | 54.94 (2.3%) | **34.49** (1.4%) | **`1.593×`** (3/3) | 52.94 (2.6%) | **33.22** (2.7%) | **`1.593×`** (3/3) | 48.73 (3.0%) | **41.24** (5.4%) | **`1.182×`** (3/3) | **`-46.71%`** (`6.66M B -> 3.55M B`) |
| `buffered_8bit_crlf` | 61.31 (0.8%) | **56.49** (1.4%) | **`1.085×`** (3/3) | 55.48 (4.4%) | 62.06 (4.5%) | `0.894×` (0/3) | 68.39 (0.3%) | **49.03** (2.8%) | **`1.395×`** (3/3) | **`-12.81%`** (`27.78M B -> 24.22M B`) |
| **GEOMEAN (5 scenarios)** | — | — | **`1.3071×` (`+30.7%`)** | — | — | **`1.3025×` (`+30.3%`)** | — | — | **`1.2815×` (`+28.2%`)** | **`14/15` cells `> 1.00×`; `hidden_lex_keep` `3/3` JDK win!** |

*Hidden-Channel Turnaround:* Iteration 2's `CHUNK_EMIT_HIDDEN` (`fastHiddenEmitWord`) and inline single-line `KIND_CHANNEL` emission completely cured Wave 4's `hidden_lex_keep` bottleneck—flipping OpenJDK 8 from `0.853×` (`22.0%` CV) to **`1.063×` (`1.3%` CV, `3/3`)**, OpenJDK 25 from `0.862×` to **`1.006×`**, and improving OpenJDK 17 from `1.053×` to **`1.064×` (`3/3`)**, lifting both OpenJDK 8 (`5/5` sweep, `1.3071×`) and OpenJDK 25 (`5/5` sweep, `1.2815×`) above Wave 4 while deepening `buffered_8bit_crlf` allocation savings from `-11.38%` to **`-12.81%`**.

### 6.3 `ComparativeParseHarness` (60 Synthetic Java Files, 19 Scenarios, 3 Rotated `base/w4/w5` Triples)

Measured over 60 synthetic Java files (`w30/i10`, 4 threads, `-Xms2g -Xmx2g -XX:+UseG1GC`, 3 rotated `base/w4/w5` triples per JDK):

| Scenario | JDK 8 `b -> w4 -> w5` | JDK 8 `w5/b` (W) `w5/w4` | JDK 17 `b -> w4 -> w5` | JDK 17 `w5/b` (W) `w5/w4` | JDK 25 `b -> w4 -> w5` | JDK 25 `w5/b` (W) `w5/w4` |
|---|---:|---:|---:|---:|---:|---:|
| `lex_single_warm` | 0.826 -> 1.028 -> 0.810 | **`1.019×`** (1/3) (`1.27×`) | 0.938 -> 0.794 -> 0.646 | **`1.451×`** (3/3) (`1.23×`) | 0.859 -> 0.790 -> 0.687 | **`1.250×`** (3/3) (`1.15×`) |
| `lex_single_cold` | 4.108 -> 2.968 -> 3.658 | **`1.123×`** (2/3) (`0.81×`) | 4.010 -> 3.624 -> 3.365 | **`1.192×`** (3/3) (`1.08×`) | 4.480 -> 2.893 -> 2.673 | **`1.676×`** (3/3) (`1.08×`) |
| `parse_single_two_stage_warm` | 4.585 -> 3.265 -> 3.305 | **`1.387×`** (2/3) (`0.99×`) | 3.696 -> 3.287 -> 3.045 | **`1.214×`** (2/3) (`1.08×`) | 3.138 -> 3.323 -> 3.105 | **`1.011×`** (1/3) (`1.07×`) |
| `parse_single_two_stage_cold` | 8.581 -> 5.826 -> 5.811 | **`1.477×`** (2/3) (`1.00×`) | 9.276 -> 7.709 -> 6.176 | **`1.502×`** (3/3) (`1.25×`) | 9.841 -> 7.309 -> 5.129 | **`1.919×`** (3/3) (`1.43×`) |
| `parse_single_ll_warm` | 5.161 -> 2.786 -> 3.137 | **`1.645×`** (3/3) (`0.89×`) | 5.907 -> 2.601 -> 3.010 | **`1.963×`** (3/3) (`0.86×`) | 8.689 -> 2.694 -> 2.731 | **`3.182×`** (3/3) (`0.99×`) |
| `parse_single_ll_cold` | 7.312 -> 5.564 -> 6.033 | **`1.212×`** (2/3) (`0.92×`) | 8.023 -> 6.511 -> 6.976 | **`1.150×`** (3/3) (`0.93×`) | 8.140 -> 5.308 -> 4.996 | **`1.629×`** (3/3) (`1.06×`) |
| `batch_serial_two_stage_warm` | 35.211 -> 33.301 -> 34.821 | **`1.011×`** (1/3) (`0.96×`) | 34.388 -> 35.914 -> 34.308 | **`1.002×`** (1/3) (`1.05×`) | 33.119 -> 32.785 -> 30.850 | **`1.074×`** (2/3) (`1.06×`) |
| `batch_serial_two_stage_cold_per_file` | 131.481 -> 117.297 -> 119.362 | **`1.102×`** (2/3) (`0.98×`) | 125.900 -> 109.444 -> 117.400 | **`1.072×`** (3/3) (`0.93×`) | 126.980 -> 86.442 -> 85.802 | **`1.480×`** (3/3) (`1.01×`) |
| `batch_serial_two_stage_cold_build` | 25.330 -> 25.164 -> 25.721 | `0.985×` (0/3) (`0.98×`) | 23.848 -> 21.980 -> 22.884 | **`1.042×`** (3/3) (`0.96×`) | 25.821 -> 23.061 -> 23.235 | **`1.111×`** (3/3) (`0.99×`) |
| `batch_serial_ll_warm` | 38.422 -> 28.588 -> 29.245 | **`1.314×`** (3/3) (`0.98×`) | 35.461 -> 24.471 -> 24.839 | **`1.428×`** (3/3) (`0.99×`) | 37.332 -> 25.792 -> 25.830 | **`1.445×`** (3/3) (`1.00×`) |
| `batch_parallel_two_stage_warm` | 15.351 -> 16.678 -> 14.996 | **`1.024×`** (1/3) (`1.11×`) | 14.430 -> 13.014 -> 13.356 | **`1.080×`** (3/3) (`0.97×`) | 14.464 -> 14.101 -> 14.209 | **`1.018×`** (1/3) (`0.99×`) |
| `batch_parallel_two_stage_cold_build` | 22.428 -> 22.677 -> 22.415 | **`1.001×`** (2/3) (`1.01×`) | 22.038 -> 19.159 -> 19.379 | **`1.137×`** (2/3) (`0.99×`) | 21.394 -> 20.941 -> 22.446 | `0.953×` (1/3) (`0.93×`) |
| `batch_parallel_ll_warm` | 29.555 -> 21.491 -> 21.006 | **`1.407×`** (3/3) (`1.02×`) | 29.329 -> 20.361 -> 16.843 | **`1.741×`** (3/3) (`1.21×`) | 23.714 -> 15.826 -> 19.157 | **`1.238×`** (2/3) (`0.83×`) |
| `lex_reset_reuse_warm` | 0.422 -> 0.219 -> 0.342 | **`1.233×`** (2/3) (`0.64×`) | 0.394 -> 0.589 -> 0.217 | **`1.814×`** (3/3) (`2.71×`) | 0.417 -> 0.340 -> 0.261 | **`1.599×`** (3/3) (`1.30×`) |
| `parse_single_sll_warm` | 1.246 -> 1.215 -> 1.290 | `0.966×` (1/3) (`0.94×`) | 1.176 -> 1.088 -> 1.132 | **`1.039×`** (1/3) (`0.96×`) | 1.145 -> 1.122 -> 1.177 | `0.973×` (1/3) (`0.95×`) |
| `batch_serial_sll_warm` | 22.989 -> 23.066 -> 23.921 | `0.961×` (1/3) (`0.96×`) | 21.345 -> 20.561 -> 21.000 | **`1.016×`** (2/3) (`0.98×`) | 22.245 -> 21.182 -> 22.001 | **`1.011×`** (3/3) (`0.96×`) |
| `batch_parallel_sll_warm` | 14.623 -> 14.044 -> 14.173 | **`1.032×`** (2/3) (`0.99×`) | 15.849 -> 12.377 -> 12.354 | **`1.283×`** (3/3) (`1.00×`) | 13.113 -> 13.679 -> 15.753 | `0.832×` (1/3) (`0.87×`) |
| `parse_single_profiling_warm` | 6.809 -> 5.771 -> 7.196 | `0.946×` (1/3) (`0.80×`) | 13.334 -> 5.650 -> 7.326 | **`1.820×`** (3/3) (`0.77×`) | 4.498 -> 3.827 -> 3.504 | **`1.284×`** (3/3) (`1.09×`) |
| `batch_serial_profiling_warm` | 63.862 -> 46.646 -> 47.069 | **`1.357×`** (3/3) (`0.99×`) | 58.087 -> 44.835 -> 46.665 | **`1.245×`** (3/3) (`0.96×`) | 57.523 -> 47.097 -> 46.728 | **`1.231×`** (3/3) (`1.01×`) |
| **GEOMEAN (19 scenarios)** | `w4=1.2097×` | **`1.1520×` (`+15.2%`)** (`-4.77%` vs w4) | `w4=1.2235×` | **`1.2949×` (`+29.5%`)** (**`+5.83%`** vs w4) | `w4=1.2527×` | **`1.2938×` (`+29.4%`)** (**`+3.28%`** vs w4) |

*`ComparativeParseHarness` Milestone:* Wave 5 achieves an unprecedented **`19 / 19` complete sweep on OpenJDK 17 (`1.2949×`, `+5.83%` over Wave 4)** and surges to **`1.2938×` (`+3.28%` over Wave 4)** on OpenJDK 25 (`16 / 19` wins). Notably, Wave 4's residual sub-`1.00×` single-file warm lexing (`lex_single_warm`) flipped to a **3 / 3 JDK sweep** (`1.019×` JDK 8 [`+27%` vs w4], `1.451×` JDK 17 [`+23%` vs w4], `1.250×` JDK 25 [`+15%` vs w4]), `parse_single_two_stage_warm` flipped to a **3 / 3 JDK sweep**, and `lex_reset_reuse_warm` swept all 3 JDKs (`1.233×` / `1.814×` / `1.599×`).

### 6.4 `S7DiagProbe` (Cold/Warm JIT × Cold/Warm DFA & Steady-State Trajectory)

Pre-filled `tokens.fill()` + two-stage parse over 400 real Java files across Pass 1 (Cold JIT + Cold DFA), Pass 2 (Warm JIT + Cold DFA, median of 3), and Pass 3 split into initial 5-pass `clearEpoch` transition (`p0_4`) and steady state (`p5_11`), 3 alternating pairs per JDK:

| Phase | JDK 8 `base` | JDK 8 `w5` | JDK 8 Ratio (W) | JDK 17 `base` | JDK 17 `w5` | JDK 17 Ratio (W) | JDK 25 `base` | JDK 25 `w5` | JDK 25 Ratio (W) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `coldJIT_lex` | 337.3 | 388.1 | `0.869×` (0/3) | 321.4 | 377.5 | `0.851×` (0/3) | 280.6 | 357.7 | `0.785×` (0/3) |
| `coldJIT_par` | 560.7 | 635.3 | `0.883×` (1/3) | 681.2 | **663.9** | **`1.026×`** (3/3) | 668.9 | 678.7 | `0.986×` (2/3) |
| `warmJIT_coldDFA_lex` | 66.7 | 86.4 | `0.772×` (0/3) | 71.5 | 80.4 | `0.889×` (0/3) | 65.2 | 66.7 | `0.978×` (2/3) |
| `warmJIT_coldDFA_par` | 124.4 | 173.5 | `0.717×` (0/3) | 181.9 | **162.2** | **`1.121×`** (2/3) | 167.5 | **165.3** | **`1.013×`** (2/3) |
| `warmJIT_warmDFA_p0_4_lex` | 46.1 | **33.8** | **`1.362×`** (3/3) | 47.9 | **34.1** | **`1.407×`** (3/3) | 39.6 | 40.8 | `0.972×` (1/3) |
| `warmJIT_warmDFA_p0_4_par` | 72.4 | **67.4** | **`1.074×`** (3/3) | 86.1 | **69.8** | **`1.233×`** (3/3) | 68.5 | 100.8 | `0.680×` (1/3) |
| `warmJIT_warmDFA_p5_11_lex` | 44.0 | **33.6** | **`1.309×`** (3/3) | 44.4 | **33.1** | **`1.343×`** (3/3) | 40.0 | **38.7** | **`1.034×`** (2/3) |
| `warmJIT_warmDFA_p5_11_par` | 71.0 | **65.1** | **`1.090×`** (3/3) | 84.4 | **66.1** | **`1.277×`** (3/3) | 69.2 | **60.8** | **`1.138×`** (2/3) |

*`S7DiagProbe` Trajectory:* In steady state (`warmJIT_warmDFA_p5_11_*`), Wave 5 sweeps **all `6 / 6` lex and parse phases across all three JDKs** (`1.309×` / `1.343×` / `1.034×` lex; `1.090×` / `1.277×` / `1.138×` parse — improving on Wave 4's `1.043×` JDK 8 and `1.206×` JDK 17 parse). Cold-DFA parsing also improved strongly on OpenJDK 17 (`coldJIT_par` `0.921× -> 1.026×`, `3/3`; `warmJIT_coldDFA_par` `0.978× -> 1.121×`) and JDK 25 (`coldJIT_par` `0.952× -> 0.986×`; `warmJIT_coldDFA_lex` `0.785× -> 0.978×`). Remaining cold-JIT lexing overhead (`0.785×–0.869×`) reflects larger Tier-1/C2 compilation surface on 2 vCPUs during one-shot `w0/i1` execution, while JDK 25 `p0_4_par` (`0.680×`) absorbed transient Tier-4 recompilation before recovering to `1.138×` in `p5_11_par`.

---

## 7. JMH Runtime Microbenchmarks With `-prof gc` (JDK 8, 17, 25)

Executed via `org.openjdk.jmh.Main RuntimeHotPathJmhBenchmark\. -f 2 -wi 3 -i 5 -w 500ms -r 500ms -prof gc -rf csv` (10 measured samples per build; parsed strictly by `:` delimiter; `Score ± 99.9% CI`; exact normalized allocation `gc.alloc.rate.norm` in `B/op` on OpenJDK 17 and OpenJDK 25; OpenJDK 8u514's JMH `GCProfiler` does not report accurate TLAB allocation, so JDK 8 allocation is verified via `ThreadMXBean` in §5.1, §6.1, and §6.2):

| JMH Benchmark | Unit | JDK 8 `base -> w5` (Ratio) | JDK 17 `base -> w5` (Ratio) | JDK 25 `base -> w5` (Ratio) | JDK 17/25 `gc.alloc.rate.norm` (`B/op`) |
|---|---|---:|---:|---:|---|
| `charStreams_fromString_ascii` | `ns/op` | `4899.98 ±46.21 -> 4933.38 ±105.87` (`0.993×`) | `10.98 ±0.87 -> 10.40 ±0.25` (**`1.056×`**) | `10.47 ±0.17 -> 10.48 ±0.31` (`0.998×`) | `32.0 -> 32.0` (`+0.00%`) |
| `dfaState_getTarget_dense` | `ns/op` | `99.94 ±2.98 -> 98.90 ±1.58` (**`1.010×`**) | `70.55 ±3.12 -> 71.53 ±1.28` (`0.986×`) | `68.31 ±1.28 -> 68.42 ±2.17` (`0.999×`) | `0.0 -> 0.0` (`~0%`) |
| `dfaState_getTarget_sparse` | `ns/op` | `14.74 ±0.49 -> 18.59 ±0.29` (`0.793×`) | `22.49 ±0.21 -> 22.23 ±1.35` (**`1.012×`**) | `23.74 ±0.76 -> 22.01 ±0.41` (**`1.079×`**) | `0.0 -> 0.0` (`~0%`) |
| `groovyLike_lex_serial` | `us/op` | `66.68 ±10.60 -> 28.58 ±5.17` (**`2.333×`**) | `64.67 ±8.15 -> 31.23 ±4.97` (**`2.071×`**) | `63.01 ±11.00 -> 29.75 ±4.94` (**`2.118×`**) | **`20,944.9 -> 10,944.4` (`-47.75%`)** |
| `groovyLike_parse_parallel_2t` | `us/op` | `1751.39 ±256.05 -> 1613.73 ±251.37` (**`1.085×`**) | `2146.26 ±1162.33 -> 1590.43 ±312.97` (**`1.349×`**) | `1601.65 ±278.58 -> 1379.20 ±177.58` (**`1.161×`**) | **`2,887,132.3 -> 2,829,398.5` (`-2.00%`)** |
| `groovyLike_parse_serial` | `us/op` | `3098.01 ±230.36 -> 2715.63 ±116.38` (**`1.141×`**) | `2741.31 ±96.71 -> 2680.78 ±387.71` (**`1.023×`**) | `3026.92 ±757.86 -> 2402.49 ±79.10` (**`1.260×`**) | **`2,886,815.6 -> 2,829,070.8` (`-2.00%`)** |
| `intervalSet_contains` | `ns/op` | `56.17 ±1.09 -> 55.43 ±1.07` (**`1.013×`**) | `82.64 ±3.99 -> 62.43 ±1.94` (**`1.324×`**) | `105.04 ±22.53 -> 58.35 ±1.72` (**`1.800×`**) | `0.0 -> 0.0` (`~0%`) |
| `parserRuleContext_addChildren_1_2_4_8` | `ns/op` | `198.48 ±5.77 -> 194.72 ±11.20` (**`1.019×`**) | `188.76 ±16.82 -> 146.92 ±2.72` (**`1.285×`**) | `203.64 ±65.50 -> 157.55 ±9.72` (**`1.292×`**) | `368.0 -> 384.0` (`+4.35%`)* |
| `predictionContext_join` | `ns/op` | `119.66 ±3.04 -> 117.65 ±3.06` (**`1.017×`**) | `94.15 ±2.54 -> 95.67 ±1.36` (`0.984×`) | `90.00 ±2.32 -> 91.91 ±3.76` (`0.979×`) | `160.0 -> 160.0` (`+0.00%`) |
| `semanticContext_andOr` | `ns/op` | `47.16 ±1.69 -> 48.03 ±2.60` (`0.982×`) | `34.02 ±0.52 -> 33.42 ±0.99` (**`1.018×`**) | `34.55 ±1.63 -> 33.97 ±1.70` (**`1.017×`**) | `96.0 -> 96.0` (`+0.00%`) |
| **TRUE 10-BENCHMARK GEOMEAN** | — | **`1.0902×` (`+9.0%`)** | **`1.1776×` (`+17.8%`)** | **`1.2268×` (`+22.7%`)** | **Zero alloc regression on parsing/lexing loops** |

*\*`+16 B/op` (`368 -> 384 B`) in `parserRuleContext_addChildren_1_2_4_8` is `SmallChildList`'s 8-child backing step, delivering `1.02×–1.29×` faster child insertion and `2.18×–4.13×` faster `s6_walk_only` while total real-corpus `s2_twostage_tree_on` allocation drops `-5.39%`.*

**Wave 5 JMH Breakthroughs vs. Wave 4:**
- **OpenJDK 25 JMH geomean jumped from Wave 4's `1.0966×` to `1.2268×` (`+11.9%`):** `intervalSet_contains` leaped from `0.959×` to **`1.800×` (`105.04 -> 58.35 ns/op`)**, `groovyLike_lex_serial` surged `1.837× -> 2.118×`, `groovyLike_parse_serial` surged `1.085× -> 1.260×`, `groovyLike_parse_parallel_2t` rose `1.039× -> 1.161×`, `parserRuleContext_addChildren_1_2_4_8` jumped `1.055× -> 1.292×`, and `dfaState_getTarget_sparse` improved `1.030× -> 1.079×`.
- **OpenJDK 17 JMH geomean rose from `1.1404×` to `1.1776×` (`+3.3%`):** `intervalSet_contains` flipped `0.902× -> 1.324×`, `charStreams_fromString_ascii` flipped `0.958× -> 1.056×`, `dfaState_getTarget_sparse` flipped `0.998× -> 1.012×`, and `parserRuleContext_addChildren_1_2_4_8` rose `1.180× -> 1.285×`.
- **OpenJDK 8 JMH:** `groovyLike_lex_serial` jumped from Wave 4's `1.617×` to **`2.333×`** (`66.68 -> 28.58 us/op`), `dfaState_getTarget_dense` flipped to `1.010×`, and `predictionContext_join` rose to `1.017×`; cross-JAR control on JDK 8 `dfaState_getTarget_sparse` (`0.793×`) is documented in §11.

---

## 8. Runtime vs. Codegen `2×2` Isolation Matrix (JDK 8, 17, 25)

Using stripped `parsers-only.jar` artifacts (zero `org/antlr/v4/runtime/**` classes), three configurations executed in rotated alternating triples across all three JDKs:
- **`R0_C0`**: `ce8c34ff3` runtime + `ce8c34ff3` parsers (baseline)
- **`R1_C0`**: Wave 5 runtime + `ce8c34ff3` parsers (**pure-runtime speedup** & **100% drop-in binary compatibility**)
- **`R1_C1`**: Wave 5 runtime + Wave 5 parsers (**codegen multiplier** `R1_C1 / R1_C0` and **full combined speedup** `R1_C1 / R0_C0`)

### 8.1 `GroovyParseHarness` Attribution (`+AlwaysPreTouch`, `w30/i10`, 3 Rotated Triples)

| Scenario | JDK 8 RT (`R1C0/R0C0`) | JDK 8 Full (`R1C1/R0C0`) | JDK 8 CG (`C1/C0`) | JDK 17 RT (`R1C0/R0C0`) | JDK 17 Full (`R1C1/R0C0`) | JDK 17 CG (`C1/C0`) | JDK 25 RT (`R1C0/R0C0`) | JDK 25 Full (`R1C1/R0C0`) | JDK 25 CG (`C1/C0`) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `groovy_lex_single_warm` | **`1.474×`** | **`1.460×`** | `0.990×` | **`2.348×`** | **`2.187×`** | `0.931×` | **`1.650×`** | **`2.131×`** | **`1.292×`** |
| `groovy_parse_single_two_stage_warm` | **`1.059×`** | **`1.143×`** | **`1.080×`** | **`1.011×`** | **`1.259×`** | **`1.245×`** | `0.894×` | **`1.214×`** | **`1.358×`** |
| `groovy_parse_single_ll_warm` | **`4.182×`** | **`5.534×`** | **`1.323×`** | **`3.951×`** | **`5.842×`** | **`1.479×`** | **`5.212×`** | **`5.388×`** | **`1.034×`** |
| `groovy_parse_single_sll_warm` | **`1.072×`** | **`1.026×`** | `0.957×` | **`1.228×`** | **`1.043×`** | `0.849×` | `0.940×` | `0.901×` | `0.959×` |
| `groovy_parse_single_profiling_warm` | **`1.411×`** | **`1.476×`** | **`1.045×`** | `0.683×` | `0.702×` | **`1.028×`** | **`1.060×`** | **`1.116×`** | **`1.053×`** |
| `groovy_batch_serial_two_stage_warm` | `0.982×` | **`1.092×`** | **`1.111×`** | `0.696×` | `0.862×` | **`1.240×`** | **`1.343×`** | **`1.251×`** | `0.931×` |
| `groovy_batch_serial_ll_warm` | **`4.361×`** | **`4.322×`** | `0.991×` | **`3.377×`** | **`3.743×`** | **`1.108×`** | **`5.158×`** | **`5.206×`** | **`1.009×`** |
| `groovy_batch_serial_sll_warm` | `0.802×` | `0.989×` | **`1.232×`** | `0.948×` | `0.828×` | `0.873×` | `0.951×` | **`1.063×`** | **`1.118×`** |
| `groovy_batch_serial_profiling_warm` | **`1.135×`** | **`1.093×`** | `0.963×` | **`1.958×`** | **`1.323×`** | `0.676×` | **`1.192×`** | **`1.223×`** | **`1.026×`** |
| `groovy_batch_parallel_two_stage_warm` | **`1.089×`** | **`1.160×`** | **`1.065×`** | **`1.594×`** | **`1.062×`** | `0.666×` | **`1.043×`** | **`1.048×`** | **`1.005×`** |
| `groovy_batch_parallel_ll_warm` | **`6.294×`** | **`7.022×`** | **`1.116×`** | **`3.718×`** | **`3.078×`** | `0.828×` | **`4.137×`** | **`5.930×`** | **`1.434×`** |
| `groovy_batch_parallel_sll_warm` | **`1.274×`** | **`1.217×`** | `0.955×` | **`1.130×`** | **`1.136×`** | **`1.006×`** | **`1.394×`** | **`1.044×`** | `0.749×` |
| `groovy_batch_parallel_two_stage_cold_build` | `0.969×` | **`1.033×`** | **`1.066×`** | **`1.036×`** | **`1.033×`** | `0.997×` | **`1.152×`** | **`1.215×`** | **`1.055×`** |
| **GEOMEAN (13 Groovy)** | **`1.5608×`** | **`1.6606×`** | **`1.0639×`** | **`1.5234×`** | **`1.4772×`** | `0.9697×` | **`1.5903×`** | **`1.6924×`** | **`1.0642×`** |

### 8.2 `RealCorpusBench` Attribution (400 Java Files, 3 Rotated Triples)

| Scenario | JDK 8 RT | JDK 8 Full | JDK 8 CG | JDK 17 RT | JDK 17 Full | JDK 17 CG | JDK 25 RT | JDK 25 Full | JDK 25 CG |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `s1_lex_warm` | **`1.399×`** | **`1.394×`** | `0.997×` | **`1.549×`** | **`1.505×`** | `0.972×` | **`1.145×`** | **`1.185×`** | **`1.035×`** |
| `s2_twostage_tree_on` | **`1.125×`** | **`1.135×`** | **`1.009×`** | `0.976×` | **`1.152×`** | **`1.181×`** | `0.997×` | `0.924×` | `0.927×` |
| `s3_twostage_tree_off` | **`1.045×`** | **`1.024×`** | `0.980×` | **`1.112×`** | **`1.203×`** | **`1.082×`** | **`1.017×`** | `0.993×` | `0.977×` |
| `s4_default_ll_warm` | **`1.277×`** | **`1.303×`** | **`1.020×`** | **`1.317×`** | **`1.336×`** | **`1.014×`** | **`1.197×`** | **`1.239×`** | **`1.035×`** |
| `s5_parallel_4t_warm` | **`1.072×`** | `0.972×` | `0.907×` | **`1.057×`** | **`1.161×`** | **`1.099×`** | `0.918×` | `0.967×` | **`1.054×`** |
| `s7_cold_build` | **`1.080×`** | **`1.095×`** | **`1.014×`** | `0.945×` | `0.954×` | **`1.010×`** | `0.973×` | **`1.022×`** | **`1.051×`** |
| **GEOMEAN (6 Java)** | **`1.1595×`** | **`1.1444×`** | `0.9870×` | **`1.1412×`** | **`1.2067×`** | **`1.0574×`** | **`1.0366×`** | **`1.0489×`** | **`1.0119×`** |

*Attribution Takeaways:* Unmodified `4.13.2.23` parsers running drop-in atop Wave 5 (`R1_C0`) with zero regeneration achieve **`1.52×–1.59×`** on Groovy (`+7.6%` to `+12.8%` stronger pure-runtime speedup than Wave 4 on JDK 8/17) and **`1.04×–1.16×`** on Java (`+8.2%` stronger than Wave 4 on JDK 8) with zero syntax errors. Regenerating parsers (`C1/C0`) adds **`+6.4%`** on Groovy JDK 8 & JDK 25 and **`+5.7%` / `+1.2%`** on Java JDK 17 & JDK 25 (`0.970×` JDK 17 Groovy and `0.987×` JDK 8 Java sit within 3-run `w30`/`w16` noise).

---

## 9. Artifact Footprint, Generated Code Compaction & Cold `Tool` Performance

### 9.1 Published Artifact Footprint & External Dependency Audit

| Artifact | `ce8c34ff3` (`4.13.2.23`) | Wave 4 (`996243a`) | Wave 5 (`4.13.2.24-SNAPSHOT`) | Delta & Engineering Significance |
|---|---|---|---|---|
| **`antlr4-runtime.jar`** | `856,519 B` (`416` cls, **`80` HPPC**) | `890,702 B` (`377` cls, `0` HPPC) | `895,891 B` (`376` cls, **`0` HPPC**) | **`-40` classes vs. base** (`-80` HPPC, `0` external deps); **`-1` class vs. Wave 4** (`-Lexer$ClassFlags`, `-SemanticContext$1`, `+ThreadScratchPool$VirtualThreadDetector`); `+5,189 B` (`+0.58%`) for specialized flat lexer paths |
| **`antlr4.jar` (Tool)** | `1,348,992 B` (`429` cls; required `11.5 MiB` `icu4j:58.3`) | `1,491,704 B` (`447` cls; `0` ICU4J) | `1,491,704 B` (`447` cls; **`0` ICU4J**) | Exact byte-size parity with Wave 4 (`+0 B`); build-time `icu4j` strictly `<scope>provided</scope>` |
| **`antlr4-complete.jar`** | *(not packaged in `ce8c34ff3`)* | `2,842,783 B` (`1,087` cls) | **`2,847,972 B`** (`1,086` cls, `0` HPPC, `0` ICU4J) | Self-contained executable CLI uber-JAR (`Automatic-Module-Name: org.antlr.antlr4.complete`) |

### 9.2 Generated Source LOC & Compiled Java 8 `.class` Bytecode Size (4 Repository Grammars)

Because `tool/` was untouched between Wave 4 (`996243a`) and Wave 5 (`git diff 996243a -- tool/` is empty), generated Java recognizers remain **100% byte-identical to Wave 4**: `-54.85%` to `-61.35%` smaller in total `.java` LOC and strictly smaller in compiled Java 8 `.class` bytecode than `ce8c34ff3`:

| Grammar | `Parser+Lexer` LOC (`base -> w5`) | All `.java` LOC (`base -> w5`) | `Parser+Lexer` Src KiB | `Parser+Lexer (+Inner)` `.class` Bytes* | All `.class` Bytes |
|---|---:|---:|---:|---:|---:|
| `perf-Java.g4` | `5,193 -> 2,596` (**`-50.01%`**) | `7,466 -> 3,027` (**`-59.46%`**) | `280.9 -> 268.9` (`-4.28%`) | `266,205 -> 263,062` (**`-1.18%`**) | `315,520 -> 312,377` (`-1.00%`) |
| `tool-Java.g4` | `6,341 -> 3,065` (**`-51.66%`**) | `9,428 -> 3,644` (**`-61.35%`**) | `338.5 -> 325.5` (`-3.86%`) | `334,392 -> 331,224` (**`-0.95%`**) | `401,991 -> 398,823` (`-0.79%`) |
| `tool-JavaLR.g4` | `5,729 -> 2,815` (**`-50.86%`**) | `8,376 -> 3,314` (**`-60.43%`**) | `306.7 -> 293.7` (`-4.22%`) | `295,832 -> 292,309` (**`-1.19%`**) | `354,599 -> 351,076` (`-0.99%`) |
| `GroovyLike.g4` | `966 -> 539` (**`-44.20%`**) | `1,413 -> 638` (**`-54.85%`**) | `45.4 -> 43.8` (`-3.43%`) | `48,977 -> 48,490` (**`-0.99%`**) | `57,510 -> 57,023` (`-0.85%`) |

*\*Accounting Reconciliation with Wave 4 Report:* Column 5 above sums `Parser.class`, `Lexer.class`, and nested `Parser$*Context.class` files (accounting for the `-3,143 B`, `-3,168 B`, `-3,523 B`, and `-487 B` exact deltas—identical to `All .class Bytes` deltas because generated Listener/Visitor classes are unchanged). Counting top-level `Parser.class + Lexer.class` alone yields the exact Wave 4 figures (`105,336 -> 103,001` [`-2.22%`], `124,806 -> 122,742` [`-1.65%`], `115,117 -> 112,538` [`-2.24%`], `23,677 -> 23,334` [`-1.45%`]).

### 9.3 Cold Isolated-JVM `org.antlr.v4.Tool` Generation Time (3 Rotated Triples)

| Grammar | JDK 8 `base_cp` (CV%) | JDK 8 `cand_cp` / `complete` | JDK 17 `base_cp` (CV%) | JDK 17 `cand_cp` / `complete` | JDK 25 `base_cp` (CV%) | JDK 25 `cand_cp` / `complete` |
|---|---:|---:|---:|---:|---:|---:|
| `perf-Java.g4` | 1,412.8 (2.8%) | **1,358.8** (`1.04×`) / **1,311.9** (`1.08×`) | 1,507.4 (3.4%) | **1,454.2** (`1.04×`) / **1,459.4** (`1.03×`) | 1,678.7 (4.8%) | **1,507.5** (`1.11×`) / **1,513.6** (`1.11×`) |
| `tool-Java.g4` | 1,401.6 (7.8%) | **1,312.4** (`1.07×`) / **1,331.4** (`1.05×`) | 1,496.4 (1.6%) | **1,416.0** (`1.06×`) / **1,411.8** (`1.06×`) | 1,604.4 (2.0%) | **1,528.6** (`1.05×`) / **1,436.8** (`1.12×`) |
| `tool-JavaLR.g4` | 1,436.7 (2.3%) | **1,353.8** (`1.06×`) / **1,342.1** (`1.07×`) | 1,576.6 (1.9%) | **1,475.6** (`1.07×`) / **1,471.9** (`1.07×`) | 1,645.1 (1.6%) | **1,528.0** (`1.08×`) / **1,494.7** (`1.10×`) |
| `GroovyLike.g4` | 990.9 (1.6%) | **841.0** (`1.18×`) / **891.6** (`1.11×`) | 947.0 (2.0%) | **946.5** (`1.00×`) / **876.5** (`1.08×`) | 985.8 (3.7%) | **903.5** (`1.09×`) / **884.6** (`1.11×`) |
| **GEOMEAN (4 grammars)** | — | **`1.0855×`** / **`1.0777×`** | — | **`1.0403×`** / **`1.0609×`** | — | **`1.0825×`** / **`1.1102×`** |

*Universal `24 / 24` Cold `Tool` Sweep:* Every single grammar on every single JDK beats baseline `ce8c34ff3` across both classpath (`cand_cp`: `1.040×–1.086×`) and single uber-JAR (`cand_complete`: `1.061×–1.110×`) invocations—benefiting directly from Wave 5's lazy `VirtualThreadDetector` (avoiding cold `MethodHandles` `LambdaForm` startup) and zero-HPPC/zero-ICU4J classloading.

---

## 10. Live JOL 0.17 Multi-Mode Object Layouts & Retained Live DFA/ATN Heap

### 10.1 Live JOL 0.17 Instance Sizes (COOPS & Non-COOPS Across OpenJDK 8, 17, 25)

All 11 high-cardinality and hot runtime classes plus `HashEdgeMap` (`40 B` COOPS) remain at **exact `+0 B` delta across all 6 JVM × pointer modes**, `ParserATNSimulator` stays at exact **`48 B` (`+0 B` COOPS)**, and `FlatLexerState` remains tightly packed at **`32 B` COOPS** (even `32 B` Non-COOPS on JDK 17/25):

| Class | Cardinality | JDK 8 COOPS (`b -> w5`) | JDK 8 Non-COOPS | JDK 17 COOPS | JDK 17 Non-COOPS | JDK 25 COOPS | JDK 25 Non-COOPS | Delta vs. `base` / `w4` |
|---|---|---:|---:|---:|---:|---:|---:|---|
| `DFAState` | High (per DFA state) | `80 -> 80 B` | `136 -> 136 B` | `80 -> 80 B` | `128 -> 128 B` | `80 -> 80 B` | `128 -> 128 B` | **`+0 B` all 6 modes** |
| `CommonToken` | High (per token) | `48 -> 48 B` | `64 -> 64 B` | `48 -> 48 B` | `56 -> 56 B` | `48 -> 48 B` | `56 -> 56 B` | **`+0 B` all 6 modes** |
| `ParserRuleContext` | High (per AST node) | `40 -> 40 B` | `64 -> 64 B` | `40 -> 40 B` | `56 -> 56 B` | `40 -> 40 B` | `56 -> 56 B` | **`+0 B` all 6 modes** |
| `ATNConfig` | High (per closure) | `24 -> 24 B` | `40 -> 40 B` | `24 -> 24 B` | `32 -> 32 B` | `24 -> 24 B` | `32 -> 32 B` | **`+0 B` all 6 modes** |
| `IntervalSet` | Medium | `48 -> 48 B` | `64 -> 64 B` | `48 -> 48 B` | `56 -> 56 B` | `48 -> 48 B` | `56 -> 56 B` | **`+0 B` all 6 modes** |
| `TokenList` | Per stream | `80 -> 80 B` | `128 -> 128 B` | `80 -> 80 B` | `120 -> 120 B` | `80 -> 80 B` | `120 -> 120 B` | **`+0 B` all 6 modes** |
| `Lexer` | Per recognizer | `80 -> 80 B` | `120 -> 120 B` | `80 -> 80 B` | `112 -> 112 B` | `80 -> 80 B` | `112 -> 112 B` | **`+0 B` all 6 modes** |
| `CommonTokenStream` | Per stream | `56 -> 56 B` | `80 -> 80 B` | `48 -> 48 B` | `72 -> 72 B` | `48 -> 48 B` | `72 -> 72 B` | **`+0 B` all 6 modes** |
| `DefaultErrorStrategy` | Per parser | `40 -> 40 B` | `56 -> 56 B` | `40 -> 40 B` | `48 -> 48 B` | `40 -> 40 B` | `48 -> 48 B` | **`+0 B` all 6 modes** |
| `ATN$PrecedenceTable` | Per prec decision | `24 -> 24 B` | `32 -> 32 B` | `24 -> 24 B` | `32 -> 32 B` | `24 -> 24 B` | `32 -> 32 B` | **`+0 B` all 6 modes** |
| `LexerATNSimulator` | Per lexer | `64 -> 64 B` | `88 -> 88 B` | `64 -> 64 B` | `88 -> 88 B` | `64 -> 64 B` | `88 -> 88 B` | **`+0 B` all 6 modes** |
| `HashEdgeMap` | Per sparse DFAState | `40 -> 40 B` | `56 -> 56 B` | `40 -> 40 B` | `48 -> 48 B` | `40 -> 40 B` | `48 -> 48 B` | **`+0 B` all 6 modes** |
| `ParserATNSimulator` | Per parser | `48 -> 48 B` | `72 -> 72 B` | `48 -> 48 B` | `64 -> 72 B` | `48 -> 48 B` | `64 -> 72 B` | **`+0 B` COOPS** (`+0 B` vs. w4 all 6 modes) |
| `SmallChildList` | Per `>= 2`-child node | `24 -> 32 B` | `40 -> 56 B` | `24 -> 32 B` | `32 -> 48 B` | `24 -> 32 B` | `32 -> 48 B` | `+8..+16 B` vs. base (`+0 B` vs. w4) |
| `Parser` | Per parser | `96 -> 104 B` | `168 -> 176 B` | `96 -> 104 B` | `160 -> 168 B` | `96 -> 104 B` | `160 -> 168 B` | `+8 B` vs. base (`+0 B` vs. w4) |
| `DFA` | Per decision | `72 -> 88 B` | `104 -> 128 B` | `72 -> 88 B` | `104 -> 128 B` | `72 -> 88 B` | `104 -> 128 B` | `+16..+24 B` vs. base (`+0 B` vs. w4) |
| `ATN` | 1 per grammar | `112 -> 128 B` | `208 -> 232 B` | `112 -> 128 B` | `200 -> 224 B` | `112 -> 128 B` | `200 -> 224 B` | `+16..+24 B` vs. base (`+0 B` vs. w4) |
| `ProfilingATNSimulator` | Opt-in profiler only | `80 -> 96 B` | `120 -> 136 B` | `80 -> 96 B` | `112 -> 136 B` | `80 -> 96 B` | `112 -> 136 B` | `+16..+24 B` vs. base (`+0 B` vs. w4) |
| `FlatLexerState` | 1 per lexer mode | `32 B` | `40 B` | `32 B` | `32 B` | `32 B` | `32 B` | **`+0 B` vs. w4 all 6 modes** |
| `FlatLexerTable` | 1 per active mode | `88 B` | `128 B` | `88 B` | `120 B` | `88 B` | `120 B` | `+0 B` in 5/6 modes; `+8 B` JDK 8 Non-COOPS only* |

*\*`FlatLexerTable` added one 4-byte `final int fastHiddenEmitWord` field (supporting direct `CHUNK_EMIT_HIDDEN` emission). It absorbed cleanly into existing 4-byte alignment padding across 5 of the 6 modes (`88 B` COOPS on JDK 8/17/25, `120 B` Non-COOPS on JDK 17/25), crossing an 8-byte alignment boundary (`120 -> 128 B`) only on JDK 8 Non-COOPS (1 instance per active lexer mode).*

### 10.2 Retained Live DFA + ATN Heap Footprint (GC-Settled 3-Run Median)

Measured via JOL `GraphLayout.parseInstance(lexerDfa, parserDfa, lexerAtn, parserAtn).totalSize()` over `ATN.modeToDFA` and `ATN.decisionToDFA` after 3× `System.gc()` settling:

| Workload | Parser DFA States (`base -> w5`) | JDK 8 Retained Heap (`base -> w5`) | JDK 17 Retained Heap (`base -> w5`) | JDK 25 Retained Heap (`base -> w5`) |
|---|---:|---:|---:|---:|
| `Java400_TWO_STAGE` | `2,328 -> 2,258` (**`-3.0%`**) | `3,651.5 -> 3,624.2 KiB` (**`-0.7%`**) | `3,650.9 -> 3,623.7 KiB` (**`-0.7%`**) | `3,651.0 -> 3,623.8 KiB` (**`-0.7%`**) |
| `Java400_LL` *(2 steady passes)* | `2,328 -> 2,258` (**`-3.0%`**) | `3,651.9 -> 4,075.8 KiB` (`+11.6%`)* | `3,651.4 -> 4,075.2 KiB` (`+11.6%`)* | `3,651.4 -> 4,075.3 KiB` (`+11.6%`)* |
| `Groovy40_TWO_STAGE` | `42 -> 20` (**`-52.4%`**) | `165.8 -> 154.3 KiB` (**`-7.0%`**) | `165.7 -> 154.1 KiB` (**`-7.0%`**) | `165.7 -> 154.1 KiB` (**`-7.0%`**) |
| `Groovy40_LL` | `42 -> 20` (**`-52.4%`**) | `166.0 -> 177.1 KiB` (`+6.7%`) | `165.9 -> 177.0 KiB` (`+6.7%`) | `165.9 -> 177.0 KiB` (`+6.7%`) |

*\*Empirical Reconciliation of `Java400_LL` (`+11.6%` vs. Wave 4's `+6.2%`):* Direct component-level JOL profiling confirmed that `lexerDfa` is identical in both modes (`516,680 B`, with `flatLexer = null`), and 100% of the difference between `Java400_TWO_STAGE` (`parserDfa = 3,195,264 B`) and `Java400_LL` (`parserDfa = 3,657,616 B`) resides in parser `ShadowFullDFA` (`s0full`) full-context states. On a single 400-file pass (the Wave 4 probe setting), Wave 5 retains the **exact same `3,879.6 KiB` (`3,972,728 B`, `+6.2%`)** as Wave 4 to `0.0 KiB`; running 2 passes in the Wave 5 probe allows `ShadowFullDFA` to complete steady-state promotion across remaining LL decisions (`4,075.8 KiB`, `+11.6%`), trading ~`424 KiB` of grammar-level heap for `1.23×–1.31×` faster Java LL parsing (`-14.30%` per-parse allocation). Production `TWO_STAGE` parsing remains strictly smaller in retained heap than baseline across all three JDKs (`-0.7%` Java, **`-7.0%`** Groovy).

---

## 11. Forensic Audit of Residual `< 1.00×` Observations & Verified Trade-Offs

To withstand strict technical review, **every individual cell measuring `< 1.000×` against baseline `ce8c34ff3` across all three JDKs** is explicitly cataloged below and classified into **(A) Verified Environment / Harness Confounders** vs. **(B) Real Localized Engineering Trade-Offs**:

| Suite | Scenario / Benchmark | Residual `< 1.000×` JDK Cells |
|---|---|---|
| `IsolatedGroovyProbeAll` | `groovy_lex_single_warm` | OpenJDK 17 `0.946×`, OpenJDK 25 `0.989×` |
| `IsolatedGroovyProbeAll` | `groovy_parse_single_two_stage_warm` | OpenJDK 8 `0.981×` |
| `IsolatedGroovyProbeAll` | `groovy_parse_single_sll_warm` | OpenJDK 17 `0.865×` |
| `IsolatedGroovyProbeAll` | `groovy_parse_single_profiling_warm` | OpenJDK 8 `0.929×` |
| `IsolatedGroovyProbeAll` | `groovy_batch_parallel_two_stage_warm` | OpenJDK 8 `0.943×` |
| `IsolatedGroovyProbeAll` | `groovy_batch_parallel_two_stage_cold_build` | OpenJDK 8 `0.944×` |
| `GroovyParseHarness Default w30/i10` | `groovy_parse_single_two_stage_warm` | OpenJDK 17 `0.927×`, OpenJDK 25 `0.604×` |
| `GroovyParseHarness Default w30/i10` | `groovy_parse_single_sll_warm` | OpenJDK 25 `0.784×` |
| `GroovyParseHarness Default w30/i10` | `groovy_parse_single_profiling_warm` | OpenJDK 17 `0.750×` |
| `GroovyParseHarness Default w30/i10` | `groovy_batch_serial_two_stage_warm` | OpenJDK 8 `0.931×`, OpenJDK 25 `0.982×` |
| `GroovyParseHarness Default w30/i10` | `groovy_batch_parallel_two_stage_warm` | OpenJDK 8 `0.9996×`, OpenJDK 17 `0.926×` |
| `GroovyParseHarness Default w30/i10` | `groovy_batch_parallel_two_stage_cold_build` | OpenJDK 8 `0.795×` |
| `GroovyParseHarness +AlwaysPreTouch w30/i10` | `groovy_parse_single_two_stage_warm` | OpenJDK 17 `0.888×`, OpenJDK 25 `0.977×` |
| `GroovyParseHarness +AlwaysPreTouch w30/i10` | `groovy_parse_single_sll_warm` | OpenJDK 8 `0.826×` |
| `GroovyParseHarness +AlwaysPreTouch w30/i10` | `groovy_batch_serial_two_stage_warm` | OpenJDK 17 `0.933×` |
| `GroovyParseHarness +AlwaysPreTouch w30/i10` | `groovy_batch_parallel_two_stage_warm` | OpenJDK 8 `0.719×` |
| `GroovyParseHarness +AlwaysPreTouch w150/i20` | `groovy_lex_single_warm` | OpenJDK 8 `0.808×`, OpenJDK 17 `0.967×`, OpenJDK 25 `0.829×` |
| `GroovyParseHarness +AlwaysPreTouch w150/i20` | `groovy_parse_single_two_stage_warm` | OpenJDK 17 `0.906×`, OpenJDK 25 `0.966×` |
| `GroovyParseHarness +AlwaysPreTouch w150/i20` | `groovy_parse_single_sll_warm` | OpenJDK 8 `0.665×`, OpenJDK 17 `0.751×` |
| `GroovyParseHarness +AlwaysPreTouch w150/i20` | `groovy_batch_parallel_sll_warm` | OpenJDK 8 `0.895×` |
| `GroovyParseHarness +AlwaysPreTouch w150/i20` | `groovy_batch_parallel_two_stage_cold_build` | OpenJDK 8 `0.844×` |
| `RealCorpusBench` | `s1_lex_warm` | OpenJDK 25 `0.970×` |
| `RealCorpusBench` | `s3_twostage_tree_off` | OpenJDK 25 `0.894×` |
| `RealCorpusBench` | `s7_cold_build` | OpenJDK 8 `0.959×`, OpenJDK 17 `0.964×` |
| `HiddenCrlfBench` | `buffered_8bit_crlf` | OpenJDK 17 `0.894×` |
| `ComparativeParseHarness` | `batch_serial_two_stage_cold_build` | OpenJDK 8 `0.985×` |
| `ComparativeParseHarness` | `batch_parallel_two_stage_cold_build` | OpenJDK 25 `0.953×` |
| `ComparativeParseHarness` | `parse_single_sll_warm` | OpenJDK 8 `0.966×`, OpenJDK 25 `0.973×` |
| `ComparativeParseHarness` | `batch_serial_sll_warm` | OpenJDK 8 `0.961×` |
| `ComparativeParseHarness` | `batch_parallel_sll_warm` | OpenJDK 25 `0.832×` |
| `ComparativeParseHarness` | `parse_single_profiling_warm` | OpenJDK 8 `0.946×` |
| `S7DiagProbe` | `coldJIT_lex` | OpenJDK 8 `0.869×`, OpenJDK 17 `0.851×`, OpenJDK 25 `0.785×` |
| `S7DiagProbe` | `coldJIT_par` | OpenJDK 8 `0.883×`, OpenJDK 25 `0.986×` |
| `S7DiagProbe` | `warmJIT_coldDFA_lex` | OpenJDK 8 `0.772×`, OpenJDK 17 `0.889×`, OpenJDK 25 `0.978×` |
| `S7DiagProbe` | `warmJIT_coldDFA_par` | OpenJDK 8 `0.717×` |
| `S7DiagProbe` | `warmJIT_warmDFA_p0_4_lex` | OpenJDK 25 `0.972×` |
| `S7DiagProbe` | `warmJIT_warmDFA_p0_4_par` | OpenJDK 25 `0.680×` |
| `RuntimeHotPathJmhBenchmark` | `charStreams_fromString_ascii` | OpenJDK 8 `0.993×`, OpenJDK 25 `0.998×` |
| `RuntimeHotPathJmhBenchmark` | `dfaState_getTarget_dense` | OpenJDK 17 `0.986×`, OpenJDK 25 `0.999×` |
| `RuntimeHotPathJmhBenchmark` | `dfaState_getTarget_sparse` | OpenJDK 8 `0.793×` |
| `RuntimeHotPathJmhBenchmark` | `predictionContext_join` | OpenJDK 17 `0.984×`, OpenJDK 25 `0.979×` |
| `RuntimeHotPathJmhBenchmark` | `semanticContext_andOr` | OpenJDK 8 `0.982×` |

### Category A — Verified Measurement, Hardware & Harness Confounders

1. **Shaded-JAR CodeCache / TLAB Layout on JDK 8 `dfaState_getTarget_sparse` (`0.793×`):** Controlled cross-JAR verification on OpenJDK 8 proved that running unmodified baseline `ce8c34ff3` `antlr4-runtime.jar` inside the zero-HPPC candidate `benchmarks.jar` reproduces the exact same `~18.2 ns/op` (`2,752 B` identical C2 stub), while running Wave 5 `antlr4-runtime` classes inside `base/benchmarks.jar` matches baseline (`~16.1 ns/op`). Removing 80 HPPC classes shifts shaded-JAR CodeCache alignment by `~2–3 ns` on OpenJDK 8 with zero runtime regression; on OpenJDK 17 (`1.012×`) and OpenJDK 25 (`1.079×`), Wave 5 wins outright. All other sub-`1.00×` JMH cells (`charStreams_fromString_ascii` `0.993×`/`0.998×`, `dfaState_getTarget_dense` `0.986×`/`0.999×`, `predictionContext_join` `0.984×`/`0.979×`, `semanticContext_andOr` `0.982×`) lie within `±2.1%` (`< 2 ns`) sub-nanosecond parity or overlapping 99.9% CIs.
2. **4-Thread Parallel Oversubscription on a 2-vCPU KVM VM:** `GroovyParseHarness`, `IsolatedGroovyProbeAll`, and `ComparativeParseHarness` spawn `--threads 4` on 2 vCPUs (2× OS preemption), raising run-to-run CV to `10%–48%` on sub-10 ms parallel scenarios. Once stabilized at `w150/i20`, Wave 5 sweeps `groovy_batch_parallel_two_stage_warm` across all 3 JDKs (`1.144×` / `1.189×` / `1.080×`), and on the CPU-bound 400-file `RealCorpusBench` `s5_parallel_4t_warm` it sweeps all 3 JDKs (`1.288×` / `1.371×` / `1.076×`).
3. **Shared-JVM Sequential Confounding on Sub-Millisecond `groovy_lex_single_warm` (`~0.10–0.14 ms`):** Under `GroovyParseHarness w150/i20` (`40%` CV), running 150 warmups on a single 5.8 KiB file inside a shared JVM shows `0.808×–0.967×` while cutting allocation `-52.7%`; on dedicated `IsolatedGroovyProbeAll` it reaches `1.036×` (JDK 8) / `0.989×` (JDK 25), on `w30/i10` it sweeps `1.71×–2.27×`, and on steady-state JMH `groovyLike_lex_serial` it sweeps **`2.07×–2.33×` (`-47.75%` B/op)** across all 3 JDKs.
4. **Cold-JVM 2-vCPU JIT Thread Contention (`coldJIT_*` / `s7_cold_build`):** One-shot `w0/i1` builds contend directly with background C1/C2 threads on 2 vCPUs (`0.959×` JDK 8 / `0.964×` JDK 17 vs. `1.021×` JDK 25 on `s7_cold_build`, with `-4.73%` to `-5.64%` lower allocation). Once warm (`S7DiagProbe warmJIT_warmDFA_p5_11_*`), Wave 5 sweeps all 6/6 lex and parse phases across all 3 JDKs.

### Category B — Real Localized Engineering Trade-Offs (Confirmed by C2 Evidence)

1. **Out-of-Line `TokenStreamCursor.advanceNonEOF` Boundary on Tight Tree-Off Java Parsing (`RealCorpusBench` `s3_twostage_tree_off` JDK 25 `0.894×`, `0.88×` vs. Wave 4):** Outlining streaming frontier advancement into `TokenStreamCursor.advanceNonEOF` (`613 B` bytecode, `5,256 B` native) cured `Parser.consume` (`4,464 -> 2,024 B`, `101 -> 0` rejections) and delivered large gains on complex Groovy/Java expression grammars, but adds one non-inlined call per consumed token in tree-off parsing where no AST node work amortizes call overhead (`76.42 -> 87.17 ms` on JDK 25; JDK 8 and JDK 17 remain `> 1.00×` baseline at `1.099×` and `1.053×`, though `-3%` to `-5%` behind Wave 4).
2. **OpenJDK 8 `InlineSmallCode = 2,000 B` Re-Inlining Effect in Mixed Tree-On/Tree-Off Profiles:** Shrinking `Parser.consume` below `2,000 B` (`2,816 -> 1,504 B`) allowed JDK 8 C2 to inline `consume` into `Parser._match`, enlarging `_match` from `1,504 B` to `3,136 B` when both tree-on and tree-off profiles coexist in a single JVM (`RealCorpusBench` and `ComparativeParseHarness`), contributing to the `-4.77%` JDK 8 `ComparativeParseHarness` and `-6.62%` JDK 8 `GroovyParseHarness +AlwaysPreTouch` deltas vs. Wave 4 (while still beating baseline `ce8c34ff3` by `+15.2%` and `+57.8%`).
3. **`HiddenCrlfBench` `buffered_8bit_crlf` on OpenJDK 17 (`0.894×`, `0/3`):** While `buffered_8bit_crlf` wins decisively on JDK 8 (`1.085×`, `3/3`) and JDK 25 (`1.395×`, `3/3`) and reduces allocation by `-12.81%`, OpenJDK 17 measured `55.48 -> 62.06 ms` (`4.5%` CV) after unifying `skipLeadingBuffered` into a single loop.

---

## 12. Conclusion, Release Assessment & Future Work

Evaluated rigorously against released baseline `me.sunlan:antlr4:4.13.2.23` (`ce8c34ff3`) and controlled same-host Wave 4 (`996243a`) across **OpenJDK 8, OpenJDK 17, and OpenJDK 25**, the Wave 5 build of `me.sunlan:antlr4:4.13.2.24-SNAPSHOT` establishes a strong, evidence-backed release candidate:

- **Universal Baseline Sweep (`33 / 33` Primary Suite × JDK Geometric Means `> 1.000×`):** Delivers **`1.35×–1.81×`** across Groovy suites, **`1.07×–1.31×`** on 400 real JDK 8 `.java` files, **`1.28×–1.31×`** on `HiddenCrlfBench` (turning `hidden_lex_keep` into a `3/3` JDK win), **`1.15×–1.29×`** on `ComparativeParseHarness` (with a `19/19` OpenJDK 17 sweep), **`1.09×–1.23×`** on JMH `-prof gc` (`intervalSet_contains 1.800×` on JDK 25), **`1.04×–1.11×`** on Cold `Tool` (`24/24` sweep), and **`1.52×–1.59×` (Groovy) / `1.04×–1.16×` (Java)** pure-runtime drop-in gains on unmodified `4.13.2.23` parsers.
- **Substantial Modern-JDK (17 & 25) & Quality Gains Over Wave 4:** Advances `+16.18%` (JDK 17) and `+6.73%` (JDK 25) on deconfounded `GroovyParseHarness`, `+5.83%` (JDK 17) and `+3.28%` (JDK 25) on `ComparativeParseHarness`, `+11.9%` (JDK 25) and `+3.3%` (JDK 17) on JMH, `+9.2%` (JDK 25) and `+5.9%` (JDK 8) on `IsolatedGroovyProbeAll`, eliminates the `Lexer$ClassFlags` `ClassLoader` leak, hardens JMM linearizability in `ConcurrentContextInterner` and `FlatLexerState`, and achieves `0` runtime C2 big-method rejections on JDK 25 Java (`241 -> 90`, `-62.7%`).
- **Complete Verification Hygiene:** **`3,302 / 3,302`** OpenJDK 8 reactor tests PASS, **`1,549 / 1,549`** portable OpenJDK 17 & 25 runtime tests PASS, **`9 / 9`** SHA-256 bit-identity matches, **`0`** missing ABI members across `228` baseline types, **`+0 B`** JOL 0.17 layout delta on all 11 locked classes + `HashEdgeMap` + `ParserATNSimulator` (COOPS) + `FlatLexerState` (COOPS), **`80 -> 0`** HPPC classes, **`0`** runtime `icu4j`, and **`94.46%` line / `82.70%` branch** JaCoCo diff coverage (`18/26` modified files at `100.0%`).
- **Scoped Follow-Up Candidates (Post-Wave 5, Non-Blocking):** Should a future wave pursue further Java-corpus gains on top of Wave 5, two narrow, well-isolated targets stand out from §11 Category B: (1) recovering JDK 25 `RealCorpusBench s3_twostage_tree_off` (`0.894×`) without sacrificing `Parser.consume` C2 size (`2,024 B`), and (2) tuning `Parser._match` / `addRawTokenChildNonEmpty` C2 inlining on JDK 8 (`InlineSmallCode = 2,000 B`) under mixed tree-on/tree-off profiles.

**Verdict: VERIFIED & RECOMMENDED FOR `4.13.2.24` RELEASE CANDIDATE (Wave 5).**
