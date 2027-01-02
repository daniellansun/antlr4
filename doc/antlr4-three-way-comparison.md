# Comprehensive Three-Way Comparison of ANTLR 4 Distributions: `me.sunlan:4.13.2.24`, `com.tunnelvisionlabs:4.9.0`, and `org.antlr:4.13.2`

> **Scope & Provenance.** This report presents an evidence-based architectural, bytecode, API, tooling, and JDK 8 runtime performance comparison of three published Maven Central ANTLR 4 distributions (referred to below by their short coordinates **`me.sunlan`**, **`tvl`**, and **`org.antlr`**):
>
> 1. **`me.sunlan`** — `me.sunlan:antlr4:4.13.2.24` / `me.sunlan:antlr4-runtime:4.13.2.24` (actively maintained optimized Java fork; built 2026-12-22, tag `4.13.2.24` on this repository's `opt` branch)
> 2. **`tvl`** — `com.tunnelvisionlabs:antlr4:4.9.0` / `com.tunnelvisionlabs:antlr4-runtime:4.9.0` (Sam Harwell's historical optimized fork; built 2020-12-28)
> 3. **`org.antlr`** — `org.antlr:antlr4:4.13.2` / `org.antlr:antlr4-runtime:4.13.2` (official upstream ANTLR 4 reference distribution; built 2024-08-03)
>
> Every static, bytecode, object-layout (live JOL `0.17`), API, and benchmark figure in this document was directly measured against the exact Maven Central JARs, generated parsers compiled on OpenJDK 8, and the unmodified OpenJDK 8 standard-library source archive (`src.zip`, 17,690 `.java` files, 181.46 MiB). All memory, heap-allocation, and throughput figures consistently use IEC binary units (`KiB` = 2¹⁰ B, `MiB` = 2²⁰ B, `GiB` = 2³⁰ B).
>
> **Later trees.** All figures below measure the published **`4.13.2.24`** Maven Central modular artifacts. Branch `opt` currently builds **`4.13.2.25-SNAPSHOT`**, extending `4.13.2.24` with upstream Java parity & ATN scaling (native Unicode 16.0 `options { caseInsensitive = true; }`, automatic 31-bit `varint32` ATN auto-promotion beyond 16-bit v3 limits via `ADDED_VARINT32_ENCODING`, read-only upstream ATN v4 deserialization via `ATNDeserializer.deserialize(int[])` and `.interp` auto-detection, zero-`javac` `org.antlr.v4.gui.Interpreter`, opt-in `-split-parser`, build-generated `RuntimeMetaData.VERSION`, complete production Javadoc enforced under `-Werror` compiler and Javadoc checks, Maven Wrapper `./mvnw` pinned to `3.9.16`, `ToolPackagingIT`, `99.35%` project line / `97.75%` branch coverage across `2,392` unit & Failsafe tests [`920/920` portable `runtime/Java` tests across JDK 8–25], and `40,726` downstream Groovy tests passed with `0` failures), faster tooling & native-image readiness (compact binary `unicodedata.bin` shrinking the compressed `org/antlr/v4/unicode/*` payload by `87.7%`, precompiled ST4 templates, unified direct Java code emission via `DirectJavaCodeEmitter` + `St4JavaFragmentBridge`, direct `.g4` frontend `DirectG4Parser`/`DirectG4RuleParser`/`DirectG4ElementParser`/`DirectLeftRecursiveRuleAnalyzer` + `TargetProviderDiscovery` + `StGroupDebugState` + `ErrorFormatLoader` loading `0` ST4 and `0` ANTLR 3 parser classes on error-free direct-Java runs, zero-backtracking `ANTLRParser.g`, zero-reflection `ToolOptionDispatcher` + bundled GraalVM `native-image` metadata & `-Pnative-image` profile, a zero-overhead `ToolFileSystem` virtual filesystem SPI, and Maven pure Java 8 NIO `GrammarFileScanner` + first-class parameters + streaming `preserveUnchangedOutputs` + automatic `StaleOutputPruner`), and further runtime, grammar, CST/AST, incremental & recovery optimizations (`FlatLexerByteScanner`, `CodePointByteFrontierScanner`, `FlatLexerCharChunkScanner`/`FlatLexerCharChunkMultilineWalker`, reactive `CharStreams.fromByteBuffer` & `CodePointBuffer.Builder.appendUtf8`, unrolled-scalar `DESC_CTRL_RANGE` exclusion / `O(n)` CRLF multiline / line-free / non-ASCII flat-lexer engines with lazy `LineIndex`, ATN-verified `LexerKeywordTable`, zero-copy fixed literals in `CommonToken.getText()` + `TokenTextCache`, `FlatParserDfaTable` + single-pass SLL→LL bypass, `ContextFollowAnalyzer` + `MultiHopContextGuard`, cache-line-padded `ColdEdgeSingleFlight`, iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream` with configurable backpressure, per-ATN `ATN.setMaxDfaStates` / `ATN.setMaxDfaBytes` bounded DFA eviction, contextual soft keywords `TOKEN_REF<text='...'>`, parameterized rules `rule<T>` & `options { stdMacros = true; }`, `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable`, `.messages` error catalog compiler, `-diag-ambiguity` & `PL106`–`PL109` purity lints, broadened `-flat-cst` with `FlatCstPackedCursor` + lossless `FlatCstTriviaIndex`, incremental lossless `-green-cst` (`GreenCst`/`RedNode`/`RedCursor`), declarative typed AST projection `-gen-ast`/`-ast-spec`, `-bounded-ll2` with `BoundedLL2PrecedenceOptimizer`, and AOT v2 `-static-lexer-dfa`/`-static-parser-dfa`). See [Optimized Fork Technical Reference](optimized-fork.md) for the complete catalog, and the cross-JDK (`8 / 17 / 25`) vertical verification reports: [Roofline Performance, Coverage & Downstream Groovy Verification (2027-01-01)](perf-reports/performance-verification-report-4.13.2.25-3iter-roofline-cov-vs-acc5bf8e1-jdk8-17-25-20270101.md), [Cross-JDK Hot-Path & Tool Tuning (2026-12-31)](perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md), [CST, AST, Incremental & Recovery Evolution (2026-12-30)](perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), [Large-Scale ATN Varint32 & v4 Interop (2026-12-30)](perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [Structural Refactor & Codegen Unification (2026-12-27)](perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [Automatic Runtime & Codegen Optimizations (2026-12-26)](perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Direct Java Emitter & Runtime (2026-12-25)](perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [4.13.2.25-SNAPSHOT vs. `4.13.2.24` (2026-12-25)](perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [4.13.2.24 release notes](release-notes/4.13.2.24.md), and the [4.13.2.24 Cross-JDK Report](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md).

---

## 1. Executive Summary

Evaluating these three published Maven Central distributions reveals a decisive shift across a decade of ANTLR 4 engineering:

- **`org.antlr:4.13.2`** remains the **canonical multi-language ecosystem standard**. It ships 10 built-in language targets, Unicode 15.0 (`icu4j:72.1`), ATN Serialization v4, grammar and lexer-rule `caseInsensitive` options, JPMS `Automatic-Module-Name`, a compact `318.7 KiB` runtime JAR, and the largest upstream community. However, its Tool JAR requires **JDK 11+** (classfile major `55`) even though its runtime targets Java 8, its tool POM pulls a `13.72 MiB` (`14,048.9 KiB`) `icu4j` dependency at compile scope, its generated parsers emit verbose bytecode with many methods exceeding HotSpot C2's 325-byte `FreqInlineSize` threshold, and its runtime exhibits severe latency and high memory growth on unfactored heavy-ALL(\*) grammars as well as high allocation pressure on modern left-recursive grammars.
- **`com.tunnelvisionlabs:4.9.0` (`tvl:4.9.0`)** pioneered foundational ALL(\*) runtime optimizations—most notably tail-call elimination, exact `PredictionContext` reduction, compact `ATNConfig` (`24 B` vs. `32 B`) and `PredictionContext` (`24 B` vs. `32 B`) layouts, iterative `ParseTreeWalker`, and Java 6 compatibility. On heavy-ALL(\*) non-left-factored grammars (`Java8Parser.g4`), those algorithmic advantages still outperform `org.antlr:4.13.2` by **3.02× warm** (**7.36× cold**) with **71.8% less heap allocation** and **68.2% smaller retained DFA heap**. Crucially, however, our benchmarks confirm a striking split on modern left-recursive grammars (`JavaParser.g4`): **`tvl:4.9.0` delivers 16% lower throughput (`0.84×`) on lexing (equal allocation) and 22%–44% lower throughput (`0.56×–0.78×`, i.e., `1.27×–1.79×` longer wall time) on warm parsing while allocating +73% to +120% *more* heap** than `org.antlr:4.13.2` because of three concrete warm-path allocation bottlenecks verified in its source (`DFA.isEmpty()` constructing a fresh `TreeMap` under `synchronized (this)` on every precedence prediction, boxed `Integer` lookups in `ATN.LL1Table`, and per-DFA-walk `SimulatorState` allocation, compounded under default `PredictionMode.LL` by non-pooled full-context ATN simulation). Furthermore, the fork has been unmaintained since December 2020.
- **`me.sunlan:4.13.2.24`** inherits the entire `com.tunnelvisionlabs` lineage (**100% public-type compatibility** with `tvl:4.9.0`, zero removed public types), **eliminates every warm-path bottleneck of `tvl:4.9.0`**, **removes all shaded HPPC dependencies** (`0` third-party/shaded classes in `antlr4-runtime`), **upgrades Unicode property tables to Unicode 16.0** (`icu4j:77.1`, `<scope>provided</scope>`), **publishes upstream-aligned JPMS `Automatic-Module-Name` headers across all modules**, **closes almost all mechanical `org.antlr:4.13.2` API migration gaps** via an additive compatibility bridge (`1` absent top-level type, `LexerATNConfig`), and delivers a **100% universal `29 / 29` vs. `org.antlr:4.13.2` and `29 / 29` vs. `tvl:4.9.0` round sweep** across all 9 OpenJDK 8 scenarios (`2.39×` geometric-mean speedup / `−78.5%` heap allocation vs. `org.antlr:4.13.2`; `2.87×` / `−83.6%` vs. `tvl:4.9.0`), backed by **22** opt-in Java code-generation passes (`−71.7%` to `−93.3%` `.java` LOC, `−44.7%` / `−37.6%` parser bytecode), quiescence-gated `FlatLexerTable`, compact 8 B/token 256-slot `TokenList`, bounded `ShadowFullDFA` (driving `4.01×` default `LL` and `33.03×` warm / `14.23×` cold `Java8Spec`), monomorphic 32-byte inline & lazy `SmallChildList`, and hybrid depth-64 stack-safe `ParseTreeWalker.DEFAULT` (`1.68×` on exhaustive 100% tree walking).

### Headline Three-Way Scorecard

| Dimension | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.24` |
| :--- | :--- | :--- | :--- |
| **Maintenance Status** | Active upstream (2024-08-03) | Unmaintained (2020-12-28) | **Active** (2026-12-22) |
| **Min JVM: Tool / Runtime** | **Java 11** (`55`) / Java 8 (`52`) | **Java 6** (`50`) / **Java 6** (`50`) | **Java 8** (`52`) / **Java 8** (`52`) |
| **Runtime JAR / Tool Classpath** | **318.7 KiB** / 15.75 MiB | 418.2 KiB / **1.91 MiB** | 880.5 KiB (**0 shaded/external deps**) / 2.71 MiB (5 JARs) |
| **JPMS `Automatic-Module-Name`** | Runtime only (`org.antlr.antlr4.runtime`) | None | **All 7 JAR modules** (`org.antlr.antlr4.*`) + classified CLI `:complete` |
| **Built-In Language Targets** | **10** (Java, C++, C#, Go, JS, TS, Py3, PHP, Dart, Swift) | 1 (Java + reflective `Target`) | 1 (Java + JPMS **`TargetProvider` SPI** & reflective `Target`) |
| **Unicode / ATN Format** | Unicode 15.0 / **ATN v4** | Unicode 9.0 / ATN v3 (UUID) | **Unicode 16.0** (ICU 77.1 `provided`) / ATN v3 (UUID) |
| **`JavaParser` LOC / Bytecode / `>325 B`** | 10,268 / 36,992 B / 36 | 10,023 / 36,869 B / 36 | **2,873 (−72.0%) / 20,474 B (−44.7%) / 5 (−86.1%)** |
| **`Java8Parser` LOC / Bytecode / `>325 B`** | 20,073 / 66,344 B / 56 (2 ATN segs) | 19,595 / 66,197 B / 56 (2 segs) | **5,683 (−71.7%) / 41,373 B (−37.6%) / 19 (−66.1%), 0 segs** |
| **Full JDK 8 (17,689 files) Lexing (Warm)** | 3,940.9 ms (`1.00×`) / 2,017.0 MiB | 4,669.6 ms (`0.84×`) / 2,013.2 MiB | **2,015.4 ms (`1.96×`, 90.00 MiB/s) / 291.0 MiB (−85.6%)** |
| **Full JDK 8 (17,689 files) Parse (Warm, Tree ON)** | 9,602.2 ms (`1.00×`) / 4,912.9 MiB | 15,917.0 ms (`0.60×`) / 8,623.6 MiB | **6,738.3 ms (`1.43×`) / 2,652.0 MiB (−46.0%)** *(opt-in discard: `1.71×`)* |
| **Full JDK 8 Retained Live DFA Heap** | 213.71 MiB (`1.00×`) | 119.27 MiB (−44.2%) | **108.50 MiB (−49.2% vs. `org.antlr`, −9.0% vs. `tvl`)** |
| **Default `LL(*)` Warm Parse (`java/`, 1,869 files)** | 9,002.5 ms (`1.00×`) / 5,214.2 MiB | 16,093.7 ms (`0.56×`) / 10,028.6 MiB | **2,243.6 ms (`4.01×` pooled; `4.21×` `M1`) / 510.4 MiB (−90.2%)** |
| **Parse + 100% `ParseTreeWalker` (`java/`, Warm)** | 2,349.8 ms (`1.00×`) / 627.8 MiB | 3,523.3 ms (`0.67×`) / 1,084.7 MiB | **1,396.6 ms (`1.68×`, `2.52×` vs. `tvl`) / 372.1 MiB (−40.7%)** |
| **Cold-Start Parse (`java/`, 0 warmup)** | 5,872.8 ms (`1.00×`) / 1,742.5 MiB | 5,418.0 ms (`1.08×`) / 1,851.1 MiB | **3,151.3 ms (`1.86×`) / 429.4 MiB (−75.4%)** |
| **Heavy-LL JLS `Java8Spec` Warm / Cold** | 3,472.1 ms / 35,011.1 ms | 1,147.9 ms (`3.02×`) / 4,759.9 ms (`7.36×`) | **105.1 ms (`33.03×`, −99.5%) / 2,459.9 ms (`14.23×`, −98.4%)** |
| **9-Scenario Geometric Mean Speedup** | `1.00×` (baseline) | `0.83×` (`0.71×` on `Java8LR`) | **`2.39×` vs. `org.antlr` / `2.87×` vs. `tvl`** *(per-JVM: `2.37×` / `2.90×`)* |
| **9-Scenario Geometric Mean Heap Allocation** | `1.00×` (baseline) | `1.31×` (+31.2% overall; +59.0% on `Java8LR`) | **`0.215×` (−78.5% vs. `org.antlr`, −83.6% vs. `tvl`)** |
| **Paired Latin-Square Round Wins (`me.sunlan`)** | — | — | **29 / 29 vs. `org.antlr` · 29 / 29 vs. `tvl`** *(100% sweep)* |

> **Honest Trade-Off Callout.** `me.sunlan:4.13.2.24` closes the JPMS, Unicode, HPPC-dependency, cold-Tool-startup, exhaustive-walker, and mechanical-API gaps of earlier releases, yet it is still not superior on every non-performance axis: its runtime JAR is larger (`880.5 KiB` vs. `318.7 KiB` for `org.antlr:4.13.2` and `418.2 KiB` for `tvl:4.9.0`) due to its pure-Java runtime engines and tables; it bundles only `JavaTarget` (relying on the `TargetProvider` SPI or reflective loading for non-Java targets); it does not implement `org.antlr`'s grammar/lexer-rule `options { caseInsensitive = true; }` or ATN Serialization v4; it retains `tunnelvisionlabs`-lineage structural signatures (`ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, and 2-arg simulator constructors); and on `Java8Spec` (Scenario 9), bounded `ShadowFullDFA` retains `18.75 MiB` of DFA heap (`+2.65 MiB` above `tvl:4.9.0`'s `16.10 MiB`, while remaining `63.0%` smaller than `org.antlr:4.13.2`'s `50.61 MiB`) in exchange for `33.03×` warm throughput and `−99.5%` warm allocation.

---

## 2. Provenance, Packaging, Dependencies & Toolchain Compatibility

### 2.1 Artifact Inventory & Bytecode Metadata

All six primary modular JARs were resolved directly from Maven Central and verified by SHA-256 checksum, ZIP manifest inspection, and binary classfile header scanning:

| Artifact Coordinate | Build Date | JAR Size | `.class` Files (Shaded) | Classfile Major (Min JVM) | Manifest Metadata |
| :--- | :---: | ---: | :---: | :---: | :--- |
| `org.antlr:antlr4-runtime:4.13.2` | 2024-08-03 | 326,307 B (318.7 KiB) | 215 (0) | `52` (Java 8) | `Automatic-Module-Name: org.antlr.antlr4.runtime`; OSGi `Bundle-SymbolicName` |
| `org.antlr:antlr4:4.13.2` | 2024-08-03 | 1,350,599 B (1,318.9 KiB) | 434 (0) | **`55` (Java 11)** | `Main-Class: org.antlr.v4.Tool` |
| `com.tunnelvisionlabs:antlr4-runtime:4.9.0` | 2020-12-29 | 428,275 B (418.2 KiB) | 260 (0) | `50` (Java 6) | OSGi `Bundle-SymbolicName: com.tunnelvisionlabs.antlr4-runtime` |
| `com.tunnelvisionlabs:antlr4:4.9.0` | 2020-12-28 | 1,123,816 B (1,097.5 KiB) | 426 (0) | `50` (Java 6) | — |
| `me.sunlan:antlr4-runtime:4.13.2.24` | 2026-12-22 | 901,630 B (880.5 KiB) | 378 (**0**) | `52` (Java 8) | `Automatic-Module-Name: org.antlr.antlr4.runtime`; OSGi `Bundle-SymbolicName: me.sunlan.antlr4-runtime` |
| `me.sunlan:antlr4:4.13.2.24` | 2026-12-22 | 1,491,677 B (1,456.7 KiB) | 447 (**0**) | `52` (Java 8) | `Automatic-Module-Name: org.antlr.antlr4`; `Main-Class: org.antlr.v4.Tool` |

*(Verified SHA-256 digests—including `me.sunlan:antlr4-annotations:4.13.2.24`, `me.sunlan:antlr4-maven-plugin:4.13.2.24`, and the classified CLI shaded `antlr4-4.13.2.24-complete.jar`—are listed in the Appendix for exact artifact pinning.)*

### 2.2 Critical Toolchain & Packaging Findings

1. **`org.antlr:antlr4:4.13.2` Tool Cannot Execute on JDK 8.**
   Although `org.antlr:antlr4-runtime:4.13.2` compiles to classfile major `52` (Java 8), `org.antlr:antlr4:4.13.2` (the code-generation tool) is compiled to classfile major **`55` (Java 11)**. Invoking `org.antlr.v4.Tool` under OpenJDK 8 immediately fails with `java.lang.UnsupportedClassVersionError: org/antlr/v4/Tool : Unsupported major.minor version 55.0`. Teams locked to a pure JDK 8 build pipeline (e.g., legacy enterprise CI or JDK 8 compiler toolchains) cannot run `org.antlr:4.13.2` codegen without introducing a dual-JDK build or pre-generating sources on JDK 11+. Both `me.sunlan:4.13.2.24` (Java 8) and `tvl:4.9.0` (Java 6) run both Tool and Runtime natively on JDK 8.

2. **Compile-Scope `icu4j` Classpath Bloat in `org.antlr:antlr4:4.13.2` (`15.75 MiB` vs. `2.71 MiB` / `1.91 MiB`).**
   All three distributions generate `org.antlr.v4.unicode.UnicodeData.class` at ANTLR build time using ICU4J in `UnicodeDataTemplateController` (verified via bytecode scan to be the sole class referencing `com.ibm.icu` in all three tool JARs), so ICU4J is unnecessary when running the published tool. Both `tvl:4.9.0` (`icu4j:58.2`) and `me.sunlan:4.13.2.24` (`icu4j:77.1`, **Unicode 16.0**) declare `com.ibm.icu:icu4j` as `<scope>provided</scope>` in their tool POMs (using it only inside the `com.webguys:string-template-maven-plugin` build execution). In contrast, `org.antlr:antlr4:4.13.2` declares `com.ibm.icu:icu4j:72.1` at `<scope>compile</scope>`, pulling a **13.72 MiB (`14,048.9 KiB`)** JAR into every consumer's tool classpath:

   | Distribution | Runtime Classpath (Total) | Tool Classpath (Total) | Transitive Runtime Dependencies |
   | :--- | ---: | ---: | :--- |
   | `org.antlr:4.13.2` | **0.31 MiB** (1 JAR, `326,307 B`) | 15.75 MiB (6 JARs, `16,514,008 B`, incl. `icu4j-72.1.jar` 13.72 MiB) | None |
   | `com.tunnelvisionlabs:4.9.0` | 0.41 MiB (1 JAR, `428,275 B`) | **1.91 MiB** (6 JARs, `2,007,524 B`, incl. `antlr4-annotations`) | `antlr4-annotations:4.9.0` (`optional=true`) |
   | `me.sunlan:4.13.2.24` | 0.86 MiB (1 JAR, `901,630 B`) | 2.71 MiB (**5 JARs**, `2,844,381 B`, `0` ICU4J) | `antlr4-annotations:4.13.2.24` (`optional=true`) |

   *(Note: `me.sunlan:antlr4:4.13.2.24` also marks `antlr4-annotations:4.13.2.24` `<optional>true</optional>`, reducing its non-optional tool classpath to 5 JARs—`antlr4`, `antlr4-runtime`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`—while preventing JPMS split-package conflicts on `--module-path`.)*

3. **Zero Transitive Dependencies & Zero Shaded Third-Party Classes in `me.sunlan:4.13.2.24`.**
   Earlier `me.sunlan` releases (through `4.13.2.23`) shaded minimized `com.carrotsearch:hppc:0.9.1` (`80` classes) into `antlr4-runtime`. **`me.sunlan:antlr4-runtime:4.13.2.24` eliminates all HPPC and third-party shaded classes entirely** (`378` pure-Java classes, `0` `com/carrotsearch/**`, `0` `shaded/**`, `0` `fastutil/**`, `0` `com/ibm/icu/**` entries, enforced on every build by the pure-Ant `verify-runtime-jar` gate and `TestHppcApiBoundary`), replacing the residual internal HPPC sites with clean-room pure-Java open-addressed tables (`OpenTableBase`, `OpenLongHashSet`, `OpenLongObjectMap`, `LexerClosureBusyMap`).

4. **JPMS `Automatic-Module-Name`, Executable Uber-JARs, and Non-Java Targets.**
   - **`me.sunlan:4.13.2.24`** declares upstream-aligned JPMS `Automatic-Module-Name` manifest headers across **all 7 JAR-producing reactor modules** (`org.antlr.antlr4.runtime` matching upstream `org.antlr:antlr4-runtime`, `org.antlr.antlr4`, `org.antlr.antlr4.annotations`, `org.antlr.antlr4.maven.plugin`, plus the three testsuite/plugin modules) and keeps `antlr4-annotations` `<optional>true</optional>` so `--module-path` consumers suffer zero split-package errors on `org.antlr.v4.runtime.misc`. `org.antlr:4.13.2` declares `Automatic-Module-Name` only on `antlr4-runtime`; `tvl:4.9.0` declares none.
   - Standard Maven/Gradle consumers should depend on the modular `me.sunlan:antlr4`, `me.sunlan:antlr4-runtime`, and `me.sunlan:antlr4-maven-plugin` artifacts published to Maven Central. For standalone CLI usage, Maven Central also publishes the classified shaded executable `me.sunlan:antlr4:4.13.2.24:complete` (`2,853,678 B` = `2.72 MiB`, `1,088` classes, `Main-Class: org.antlr.v4.Tool`, `Automatic-Module-Name: org.antlr.antlr4.complete`, zero HPPC, zero ICU4J — matching upstream `org.antlr:antlr4:4.13.2:complete`).
   - `org.antlr:4.13.2` bundles **10** code-generation targets (`CSharp`, `Cpp`, `Dart`, `Go`, `Java`, `JavaScript`, `PHP`, `Python3`, `Swift`, `TypeScript`). Both `tvl:4.9.0` and `me.sunlan:4.13.2.24` bundle only `JavaTarget`, while `me.sunlan:4.13.2.24` adds a JPMS-safe `org.antlr.v4.codegen.TargetProvider` SPI (`ServiceLoader`, `@since 4.13.2.24`) ahead of legacy reflective `Class.forName("org.antlr.v4.codegen.target." + language + "Target")` loading in `CodeGenerator.loadLanguageTarget`.

---

## 3. Grammar Language, Tool Compiler & Code-Generation Comparison

### 3.1 Grammar & Compiler Feature Matrix

| Capability / Feature | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.24` |
| :--- | :---: | :---: | :---: |
| **ATN Serialization Version** | **v4** (int stream, 16-bit string-encoded on Java, no UUID) | v3 (16-bit char stream + UUID) | v3 (16-bit char stream + UUID, compatible with `tvl:4.9.0`) |
| **Unicode Property Database** | Unicode 15.0 (ICU 72.1, compile scope) | Unicode 9.0 (ICU 58.2, `provided`) | **Unicode 16.0** (ICU 77.1, `provided`; live-verified `Garay`, `Gurung_Khema`, `Sunuwar`, `Todhri`) |
| **Grammar & Lexer-Rule `options { caseInsensitive=true; }`** | **Yes** | No (emits Warning 83) | No (emits Warning 83) |
| **Rule `baseContext` & `@leftfactor`** | No | **Yes** | **Yes** |
| **Parser Block `options { sll=true; }` (SLL-only hint)** | No | **Yes** | **Yes** |
| **`options { accessLevel=...; }` Java Visibility Normalization** | No (ignored in `Java.stg`; raw model pass-through for non-Java targets) | No (ignored in `Java.stg`; raw model pass-through for non-Java targets) | **Yes** (`'public'`, `package`/`'package-private'`/`''`; invalid rejected with `error(35)`) |
| **`@version` / `@RuleVersion` + `RuntimeMetaData`** | `RuntimeMetaData` only | `@RuleVersion` only | **Both** (`@RuleVersion` + `RuntimeMetaData` `@since 4.13.2.24`) |
| **Runtime Lexer Bare `\r` Line-Ending Tracking** | No (`\n` only) | No (`\n` only) | **Yes** (`LexerATNSimulator` / `CodePointLexerRunner` / `FlatLexerTable`) |
| **Static Predicate Safety Warnings (206 & 207)** | No | No | **Yes** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, `RAW_JAVA_CONTEXT_IN_PREDICATE`) |
| **Parallel `threadSafe = true` Maven Plugin & SHA-256 Cache** | No (`threadSafe` unset; binary serialized status) | No | **Yes** (`threadSafe = true`, plain-UTF-8 SHA-256 `dependencies.properties` v2) |
| **`Target.supports*` Codegen Hooks** | 1 (`supportsOverloadedMethods`) | 1 (`supportsOverloadedMethods`) | **23** (`1` base + **`22`** opt-in Java passes, plus `getCompactLineWidth()` & `normalizeAccessLevel`) |
| **Exact Modified-UTF-8 ATN String Segmentation** | No (fixed 21,845-char split) | No (fixed 21,845-char split) | **Yes** (`supportsExactUtf8ATNSegments`, 4,096-char literal line wrap) |

### 3.2 Generated Source & HotSpot Bytecode Analysis

To measure code-generation quality identically across all three compilers, we fed two **unmodified, pure-`.g4` upstream Java 8 grammars** from `antlr/grammars-v4` (containing zero `superClass` hooks, zero target-language actions, and zero semantic predicates) into each distribution's `org.antlr.v4.Tool` (with `-package bench.java8lr` and `-package bench.java8spec`), then compiled all generated `.java` files with the exact same OpenJDK `1.8.0_514` `javac`:

1. **`Java8LR`** (`antlr/grammars-v4` @ `cbfe705dea`: `JavaLexer.g4` [211 lines] + `JavaParser.g4` [621 lines]) — idiomatic left-recursive Java 8 grammar using `-> channel(HIDDEN)` for whitespace/comments.
2. **`Java8Spec`** (`antlr/grammars-v4` @ `ba8d2be620`: `Java8Lexer.g4` [976 lines] + `Java8Parser.g4` [1,334 lines]) — direct transcription of the Java Language Specification SE 8 grammar using `-> skip`, well known for deep non-left-factored lookahead decisions that trigger heavy ALL(\*) LL fallback.

*(Because `org.antlr:4.13.2`'s Tool requires JDK 11+, its `.java` output was generated on OpenJDK 21 and then compiled on OpenJDK 8 `javac` alongside the other two distributions.)*

| Grammar / Class | Distribution | `.java` Lines (`wc -l`) | `.java` Size | Top-Level `.class` Size | Methods | Total Bytecode | Methods `>325 B` (`FreqInlineSize`) | Largest Method (Bytes) | ATN Split Segments |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | :--- | :---: |
| **`Java8LR` / `JavaLexer`** | `org.antlr:4.13.2` | 758 | 53,677 B | 23,176 B | 13 | 2,300 B | 3 | `makeRuleNames` (708 B) | 0 |
| | `tvl:4.9.0` | 498 | 33,140 B | 20,045 B | 12 | 2,231 B | 3 | `makeRuleNames` (708 B) | 0 |
| | **`me.sunlan:4.13.2.24`** | **62 (−91.8%)** | **31,170 B** | **18,943 B (−18.3%)** | **9** | **153 B (−93.3%)** | **0 (−100%)** | `<clinit>` (98 B) | **0** |
| **`Java8LR` / `JavaParser`** | `org.antlr:4.13.2` | 10,268 | 347,716 B | 121,282 B | 119 | 36,992 B | 36 | `expression` (3,770 B) | 0 |
| | `tvl:4.9.0` | 10,023 | 326,996 B | 119,040 B | 121 | 36,869 B | 36 | `expression` (3,702 B) | 0 |
| | **`me.sunlan:4.13.2.24`** | **2,873 (−72.0%)** | **269,321 B** | **92,841 B (−23.5%)** | **116** | **20,474 B (−44.7%)** | **5 (−86.1%)** | `expression` (2,299 B) | **0** |
| **`Java8Spec` / `Java8Lexer`** | `org.antlr:4.13.2` | 992 | 71,946 B | 30,647 B | 13 | 2,506 B | 3 | `makeRuleNames` (944 B) | 0 |
| | `tvl:4.9.0` | 678 | 47,030 B | 26,460 B | 12 | 2,435 B | 3 | `makeRuleNames` (944 B) | 0 |
| | **`me.sunlan:4.13.2.24`** | **66 (−93.3%)** | **44,087 B** | **24,902 B (−18.7%)** | **9** | **153 B (−93.9%)** | **0 (−100%)** | `<clinit>` (98 B) | **0** |
| **`Java8Spec` / `Java8Parser`** | `org.antlr:4.13.2` | 20,073 | 700,030 B | 240,816 B | 274 | 66,344 B | 56 | `makeRuleNames` (1,525 B) | 2 |
| | `tvl:4.9.0` | 19,595 | 661,955 B | 237,479 B | 276 | 66,197 B | 56 | `makeRuleNames` (1,525 B) | 2 |
| | **`me.sunlan:4.13.2.24`** | **5,683 (−71.7%)** | **552,963 B** | **192,714 B (−20.0%)** | **259** | **41,373 B (−37.6%)** | **19 (−66.1%)** | `methodInvocation` (852 B) | **0** |

**Complete Multi-File `.java` LOC and `.class` Size Accounting (Including Listeners & Inner `*Context` Classes):**
- **`Java8LR` (4 generated `.java` files):** Total `.java` LOC drops **74.7%** (`13,384` `org.antlr` / `13,090` `tvl` → **`3,382`** `me.sunlan:4.13.2.24`). Compiled `JavaParser` + inner `*Context` `.class` bytes drop **9.5%** (`310,541 B` / `308,385 B` → **`280,926 B`**); **all `.class` files combined** (lexer + parser + contexts + listeners) drop **7.3%** (`385,094 B` / `385,473 B` → **`356,912 B`**).
- **`Java8Spec` (4 generated `.java` files):** Total `.java` LOC drops **74.5%** (`26,305` `org.antlr` / `25,986` `tvl` → **`6,720`** `me.sunlan:4.13.2.24`). Compiled `Java8Parser` + inner `*Context` `.class` bytes drop **7.9%** (`644,954 B` / `641,728 B` → **`594,131 B`**); **all `.class` files combined** drop **5.5%** (`799,623 B` / `804,688 B` → **`755,533 B`**).

#### Why the 325-Byte Threshold Matters on HotSpot C2

HotSpot C2's default `-XX:FreqInlineSize=325` refuses to inline hot methods whose bytecode exceeds 325 bytes. `me.sunlan:4.13.2.24`'s **22** opt-in Java codegen passes (`supportsCompactRuleEntry`, `supportsFusedStateMatch`, `supportsCompactSingleTokenOpt`, `supportsCompactSingleTokenStarLoop`, `supportsCompactSyncLa`, `supportsVerifiedLL1Consume`, `supportsCompactBitmaskTests`, `supportsCompactAltBlocks`, `supportsCompactMetadataTables`, `supportsExactUtf8ATNSegments`, `supportsDirectPrecedenceCheck`, `supportsFastLeftRecursiveRule`, `supportsDirectPrecedenceSwitch`, `supportsCompactListenerAndVisitor`, `supportsCompactControlFlow`, etc.) move critical hot Java grammar rules across the C2 inlining cliff and cut `expression(int)` bytecode by **39.0%**:

| Hot `JavaParser` Rule Method | `org.antlr:4.13.2` | `tvl:4.9.0` | `me.sunlan:4.13.2.24` | C2 `FreqInlineSize` (`≤325 B`) Impact |
| :--- | ---: | ---: | ---: | :--- |
| `compilationUnit()` | 354 B | 354 B | **179 B (−49.4%)** | **Unlocked C2 inlining** |
| `classBodyDeclaration()` | 356 B | 356 B | **204 B (−42.7%)** | **Unlocked C2 inlining** |
| `annotation()` | 342 B | 342 B | **213 B (−37.7%)** | **Unlocked C2 inlining** |
| `creator()` | 359 B | 359 B | **241 B (−32.9%)** | **Unlocked C2 inlining** |
| `typeType()` | 546 B | 546 B | **268 B (−50.9%)** | **Unlocked C2 inlining** |
| `importDeclaration()` | 232 B | 232 B | **135 B (−41.8%)** | Deeper caller inlining budget |
| `parExpression()` | 124 B | 124 B | **91 B (−26.6%)** | Deeper caller inlining budget |
| `primary()` | 484 B | 484 B | **378 B (−21.9%)** | Reduced I-cache footprint |
| `statement()` | 1,818 B | 1,818 B | **1,230 B (−32.3%)** | Reduced I-cache & compile time |
| `expression(int)` | 3,770 B | 3,702 B | **2,299 B (−39.0%)** | −39% bytecode pressure in hottest rule (direct `_p > k`, `_setRecStop()`, direct prec switch) |

#### Side-by-Side Verbatim Generated Java Code (`importDeclaration()` in `JavaParser.java`)

Both `org.antlr:4.13.2` and `tvl:4.9.0` emit identical 47-line (`232 B` bytecode; `tvl:4.9.0` adds a leading `@RuleVersion(0)` line) rule bodies, whereas `me.sunlan:4.13.2.24` fuses state-set + match, optional single-token matches, verified LL(1) consumption, rule entry, error recovery, and `supportsCompactControlFlow` line packing (`getCompactLineWidth() = 220`) into a **13-line** (`135 B` bytecode, including inline `@RuleVersion(0)`) body (shown below with indentation normalized to 4 spaces):

```java
// org.antlr:4.13.2 & com.tunnelvisionlabs:4.9.0 (47 lines, 232 B bytecode)
public final ImportDeclarationContext importDeclaration() throws RecognitionException {
    ImportDeclarationContext _localctx = new ImportDeclarationContext(_ctx, getState());
    enterRule(_localctx, 4, RULE_importDeclaration);
    int _la;
    try {
        enterOuterAlt(_localctx, 1);
        {
        setState(237);
        match(IMPORT);
        setState(239);
        _errHandler.sync(this);
        _la = _input.LA(1);
        if (_la==STATIC) {
            {
            setState(238);
            match(STATIC);
            }
        }

        setState(241);
        qualifiedName();
        setState(244);
        _errHandler.sync(this);
        _la = _input.LA(1);
        if (_la==DOT) {
            {
            setState(242);
            match(DOT);
            setState(243);
            match(MUL);
            }
        }

        setState(246);
        match(SEMI);
        }
    }
    catch (RecognitionException re) {
        _localctx.exception = re;
        _errHandler.reportError(this, re);
        _errHandler.recover(this, re);
    }
    finally {
        exitRule();
    }
    return _localctx;
}

// me.sunlan:4.13.2.24 (13 lines, 135 B bytecode, −41.8%)
@RuleVersion(0) public final ImportDeclarationContext importDeclaration() throws RecognitionException {
    ImportDeclarationContext _localctx = _enter1(new ImportDeclarationContext(_ctx, getState()), 4, RULE_importDeclaration);
    int _la;
    try {
        _match(237, IMPORT);
        _matchOpt(239, 238, STATIC); setState(241); qualifiedName();
        _la = _syncLa(244);
        if (_la==DOT) {
            _consumeVerified(242, DOT);
            _match(243, MUL);
        }
        _match(246, SEMI);
    } catch (RecognitionException re) { _recover(_localctx, re); } finally { exitRule(); } return _localctx; }
```

Furthermore, on `Java8Parser.java`, `supportsExactUtf8ATNSegments` computes exact JVMS §4.4.7 Modified-UTF-8 byte lengths instead of conservatively dividing the 65,535-byte constant-pool limit by 3 (`21,845` chars), packing the entire ATN (`25,464` chars, `36,844 B` Modified UTF-8) into **one single `CONSTANT_Utf8` string literal (`0` split segments)** passed directly to `new ATNDeserializer().deserialize(_serializedATN)` with zero `<clinit>` `StringBuilder` assembly (whereas both `org.antlr:4.13.2` [`44,003 B`] and `tvl:4.9.0` [`36,844 B`] split it into 2 segments). Similarly, `supportsCompactMetadataTables` + `supportsCompactControlFlow` shrink `JavaLexer` and `Java8Lexer` source lines by **91.8%–93.3%** (`758 / 992 → 62 / 66`) and total bytecode by **93.3%–93.9%** (`2,300 B / 2,506 B → 153 B`).

### 3.3 Tool Code-Generation Speed (Isolated JVMs)

We timed cold `org.antlr.v4.Tool` invocations across 5 rotated isolated JVMs (`-Xmx1g`) on both grammars. Because `org.antlr:4.13.2` cannot run on JDK 8, we report both native JDK 8 (`tvl` vs. `me.sunlan`) and a symmetric 3-way same-JVM comparison on OpenJDK `21.0.13.0.3`:

| Grammar | Run Configuration | Median (ms) | Mean (ms) | Min–Max (ms) | CV | Notes |
| :--- | :--- | ---: | ---: | ---: | ---: | :--- |
| **`Java8LR`** (`JavaLexer` + `JavaParser`) | `org.antlr:4.13.2` (JDK 8) | *Unsupported* | *Unsupported* | — | — | `UnsupportedClassVersionError` (major 55) |
| | `tvl:4.9.0` (JDK 8) | 1,340.4 | 1,339.7 | 1,280.9–1,374.4 | 2.7% | `2/5` rounds vs. `me.sunlan` |
| | **`me.sunlan:4.13.2.24` (JDK 8)** | **1,307.2** | **1,317.9** | 1,257.5–1,376.6 | 3.8% | **Fastest JDK 8 median (−2.5%, `3/5` rounds) despite 22 opt passes** |
| | `org.antlr:4.13.2` (JDK 21) | 1,603.1 | 1,603.8 | 1,532.5–1,674.6 | 4.1% | `2/5` rounds vs. `me.sunlan` |
| | **`tvl:4.9.0` (JDK 21)** | **1,517.0** | **1,502.9** | 1,421.2–1,579.7 | 4.2% | Fastest JDK 21 `Java8LR` (`4/5` rounds vs. `me.sunlan`) |
| | `me.sunlan:4.13.2.24` (JDK 21) | 1,596.6 | 1,604.4 | 1,472.4–1,737.0 | 5.9% | Parity with `org.antlr` (−0.4%, `3/5` rounds); +5.3% vs. `tvl` |
| **`Java8Spec`** (`Java8Lexer` + `Java8Parser`) | `org.antlr:4.13.2` (JDK 8) | *Unsupported* | *Unsupported* | — | — | `UnsupportedClassVersionError` (major 55) |
| | `tvl:4.9.0` (JDK 8) | 2,008.5 | 1,996.3 | 1,803.6–2,167.2 | 6.7% | `1/5` rounds vs. `me.sunlan` |
| | **`me.sunlan:4.13.2.24` (JDK 8)** | **1,916.2** | **1,909.0** | 1,703.0–2,077.0 | 7.0% | **Fastest JDK 8 median (−4.6%, `4/5` rounds)** |
| | `org.antlr:4.13.2` (JDK 21) | 2,521.2 | 2,530.5 | 2,333.5–2,674.4 | 5.2% | 20,073 parser LOC emitted (`3/5` rounds vs. `me.sunlan`) |
| | `tvl:4.9.0` (JDK 21) | 2,610.7 | 3,016.8 | 2,340.8–4,645.7 | 31.2% | 19,595 parser LOC emitted (`1/5` rounds vs. `me.sunlan`) |
| | **`me.sunlan:4.13.2.24` (JDK 21)** | **2,355.5** | **2,455.4** | 2,201.4–2,736.4 | 9.3% | **Lowest median (−6.6% vs. `org.antlr`, −9.8% vs. `tvl`, `4/5` vs. `tvl`)** |

**Takeaway:** Unlike earlier `me.sunlan` releases (which incurred a ~0.26–0.41 s JDK 8 cold-Tool penalty relative to `tvl:4.9.0`), **`me.sunlan:4.13.2.24` eliminates the cold-Tool overhead** through zero non-GUI `invokedynamic` lambdas in `tool`, slice-writing `FastAutoIndentWriter`, `ATNSerializationCache`, `GrammarLexerAliasExtractor`, `OutputModelWalker` `ClassValue` caching, and emitting **71.7%–93.3% fewer generated source lines**. On native JDK 8, `me.sunlan:4.13.2.24` now runs **faster than `tvl:4.9.0`** on both `Java8LR` (`−2.5%`, `3/5` rounds) and `Java8Spec` (`−4.6%`, `4/5` rounds). On JDK 21, `me.sunlan:4.13.2.24` matches `org.antlr:4.13.2` on `Java8LR` (`−0.4%`, `3/5` rounds; `me.sunlan` trails `tvl` by `+5.3%`, i.e., `tvl` is `5.0%` faster) and posts the lowest median and mean on the larger `Java8Spec` grammar (`−6.6%` vs. `org.antlr`, `−9.8%` vs. `tvl`).

---

## 4. Runtime Architecture, Memory Layout & Root-Cause Diagnosis

### 4.1 64-Bit CompressedOops Object Layouts (Live JOL `0.17` on OpenJDK 8)

Inspecting the published runtime classes directly with **JOL `0.17`** on HotSpot 8 64-bit CompressedOops (12-byte object header, 4-byte OOP references, 8-byte object alignment) exposes deliberate architectural trade-offs across the three runtimes:

| Runtime Class | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.24` | Architectural Meaning |
| :--- | :---: | :---: | :---: | :--- |
| `ATNConfig` | 32 B (5 fields) | **24 B (3 fields)** | **24 B (3 fields)** | −25% per config during ATN simulation & DFA closure |
| `SingletonPredictionContext` | 32 B (4 fields) | **24 B (3 fields)** | **24 B (3 fields)** | Removes `org.antlr`'s global `AtomicInteger` `id` field (−25%) |
| `ArrayPredictionContext` | 32 B (4 fields) | **24 B (3 fields)** | **24 B (3 fields)** | −25% per merged multi-parent context node |
| `ATNConfigSet` | 40 B (9 fields) | 40 B (9 fields) | 48 B (11 fields) | Inlines `ArrayList` as flat `ATNConfig[] elements` + `int size` (eliminating 24 B `ArrayList` wrapper per `DFAState`, net −16 B) + `boolean contextJoined` |
| `DFAState` | 40 B (8 fields) | 40 B (7 fields) | **80 B (20 fields)** | Deliberate +40 B trade-off for nullable `fastEdges`, `asciiEdges`, `AsciiSelfLoopSnapshot`, `predTree`, `prePubFlags` |
| `CommonToken` | 48 B (9 fields) | 48 B (9 fields) | 48 B (9 fields) | Same size when materialized, but `me.sunlan` avoids materializing off-channel & unused tokens via 8 B/token packed SoA `TokenList` |
| `ParserRuleContext` | 40 B (6 fields) | 40 B (6 fields) | 40 B (6 fields) | Binary-compatible layout |
| `TerminalNodeImpl` | 24 B (2 fields) | 24 B (2 fields) | 24 B (2 fields) | Deferred in place inside `SmallChildList` until first accessed |
| `ParserRuleContext.children` backing | `ArrayList` (24 B + `Object[10]` 56 B = **80 B**) | `ArrayList` (**80 B**) | Unified monomorphic **`SmallChildList` (`32 B`, 5 fields)** | Holds up to **3 children inline** (~93.7% of rule nodes with zero `Object[]`) and performs in-place lazy `TerminalNodeImpl` materialization (superseding `4.13.2.22`'s separate `LazyTerminalChildList`) |
| `SimulatorState` | *N/A* | 32 B (4 fields) | 32 B (4 fields) | Allocated per DFA walk in `tvl:4.9.0`; bypassed in `me.sunlan`'s warm SLL & `ShadowFullDFA` loops |
| `ParserATNSimulator` | 56 B (10 fields) | 40 B (15 fields) | 48 B (19 fields) | One instance per parser; holds `ThreadScratchPool` session & `ShadowFullDFA` fast references |
| `LexerATNSimulator` | 48 B (9 fields) | 48 B (8 fields) | 64 B (13 fields) | One instance per lexer; tracks `FlatLexerState` / `CodePointLexerRunner` state |
| `TokenList` / `FlatLexerTable` / `FlatLexerState` | *N/A* | *N/A* | `80 B` / `88 B` / `32 B` | Per-stream 256-slot dual-mode token storage; per-mode immutable flat lexer matrix & stability state |

> **Why `me.sunlan`'s 80 B `DFAState` Still Yields 49.2% *Smaller* Total Retained Live DFA Heap.**
> At first glance, doubling `DFAState` from 40 B to 80 B looks memory-expensive. In practice, live heap measurements across the full 17,689-file JDK 8 corpus (Scenario 8) show the opposite: `me.sunlan:4.13.2.24` retains **`108.50 MiB`** of live DFA heap vs. **`213.71 MiB`** for `org.antlr:4.13.2` (**−49.2%**) and **`119.27 MiB`** for `tvl:4.9.0` (**−9.0%**). Three verified mechanisms explain this reduction:
> 1. **Vs. `org.antlr:4.13.2`:** `org.antlr` allocates dense `DFAState[atn.maxTokenType + 2]` arrays (`DFAState[113]` = **472 B** per state with outgoing edges on `Java8LR`'s 111 tokens, mostly `null`), 32 B `ATNConfig`/`PredictionContext` objects, and lacks tail-call elimination and exact `PredictionContext` reduction—whereas `me.sunlan` uses adaptive sparse edge maps (keeping `fastEdges == null` on sparse states and aliasing `ArrayEdgeMap.dfaTable()` zero-copy when `minEdgeIndex == -1`), tail-call elimination, exact `PredictionContext` reduction, and 24 B configs/contexts.
> 2. **Vs. both `org.antlr` and `tvl:4.9.0`:** `me.sunlan`'s read-only `ATNConfigSet` stores a trimmed direct `ATNConfig[] elements` array (eliminating the 24 B `ArrayList` wrapper + capacity slack per `DFAState`), `ATN.contextCache` uses grammar-adaptive cache-line-padded sharded `ConcurrentContextInterner` arrays (`4..128` shards, eliminating 32 B `ConcurrentHashMap.Node` / `HashMap.Node` entries per interned `PredictionContext`), and `ArrayEdgeMap` / `HashEdgeMap` drop `tvl:4.9.0`'s `AtomicReferenceArray` / `AtomicIntegerArray` wrapper objects.
> 3. **Avoided DFA states & lexer pruning:** Statically seeded `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`) resolve statically decided LL(1) and precedence-LL(1) transitions without constructing DFA states at all, while `ATNConfigSet.pruneShadowedLexerStops()` trims shadowed stop configs during lexer DFA construction.

### 4.2 Subsystem-by-Subsystem Architecture Matrix

| Subsystem | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.24` |
| :--- | :--- | :--- | :--- |
| **`CharStreams.fromString`** | Copies into `byte[]`/`char[]`/`int[]` | Copies into `byte[]`/`char[]`/`int[]` | **Zero-copy `CodePointStringCharStream`** for BMP `String`s (0 B copy; `fromStringJdk8Scan` on JDK 8, `fromStringCompact` on JDK 9+) |
| **`BufferedTokenStream`** | Eager `ArrayList<Token>` of 48 B `CommonToken`s | Eager `ArrayList<Token>` of 48 B `CommonToken`s | **Dual-mode 256-slot `TokenList`** aligned 1:1 with **256-slot compact 8 B/token** 1-`long` SoA pages (widening transparently to 16 B/token; zero delta array on pure-packed identity chunks) + split `TokenStreamCursor` / `CommonTokenStreamCursor` / `CodePointTokenBatcher` + opt-in `setDiscardOffChannelTokens(true)` |
| **Lexer DFA Execution** | `DFAState[] edges` array (`0..127`), char-by-char loop | `AbstractEdgeMap` virtual dispatch, char-by-char loop | **Quiescence-gated L1d-resident `FlatLexerTable`** (`88 B`, equivalence-class matrix + hoisted 3-way page loops + direct `CHUNK_EMIT_HIDDEN`) backed by `CodePointLexerRunner`, `asciiEdges`, `AsciiSelfLoopSnapshot` (64-bit bitmask bulk runs), and `LexerPredEdgeTable` |
| **LL(1) & Precedence Fast Path** | None in `adaptivePredict` (walks DFA `s0`) | `ConcurrentHashMap<Integer, Integer> LL1Table` (**autoboxing every non-precedence probe**) | **Volatile-snapshot dense unsigned-`byte[]` `ATN.Ll1Table` & `ATN.precedenceLL1`** (`PrecedenceLL1Analyzer`), zero boxing (`0xFE` internal precedence routing, `0xFF` static reject certificate) |
| **Warm Parser DFA Path** | Single `execATN` / `DFAState.edges` | Calls `DFA.isEmpty()` (`TreeMap` alloc + lock) + `new SimulatorState` | **Allocation-free `execDFASllWarm`** via `DFAState.getTarget(int)` (`34 B <= 35 B` `MaxInlineSize`, nullable `fastEdges` + 2-level `<= 35 B` sparse chain) |
| **ALL(\*) Cold & LL Engine** | Baseline OOPSLA 2014 ALL(\*); global `AtomicInteger` `PredictionContext.id` | Tail-call elimination (SLL/LL), `PredictionContext` reduction, `SimulatorState` | All `tvl:4.9.0` wins + **bounded `ShadowFullDFA`** (`ATN.shadowFullDfas`, capped at `512` states/decision, automatic on `PredictionMode.LL`, leaving public `DFA.s0full` untouched), **linear O(D) deep-nesting closure** (`ZeroTokenCycleAnalyzer` + `FreshReturnTracker`), transient full-context `ReachComputation`, zero-sort O(n) `ConflictDetector`, Loom-aware `ThreadScratchPool`, sharded `ConcurrentContextInterner`, `PredDecisionTree`, `PredicateAllowListMatcher`-gated `PurePredicateMemo` |
| **Parse Tree Children** | `ArrayList<ParseTree>` + eager `TerminalNodeImpl` | `ArrayList<ParseTree>` + eager `TerminalNodeImpl` | **Monomorphic 32-byte `SmallChildList`** (3 inline children + in-place lazy `TerminalNodeImpl` + outlined `SmallChildListOps`) |
| **`ParseTreeWalker.DEFAULT`** | Recursive (throws `StackOverflowError` on deep trees; separate `IterativeParseTreeWalker`) | Iterative (`ArrayDeque` + `IntegerStack`, stack-safe) | **Hybrid depth-64 recursive + iterative spill** (`ParseTreeWalker.DEFAULT`, fast on normal ASTs & stack-safe on deep trees) + `IterativeParseTreeWalker` (`@since 4.13.2.24`) |
| **Error Recovery & Telemetry** | `DefaultErrorStrategy`, `BailErrorStrategy` | `DefaultErrorStrategy`, `BailErrorStrategy` | + Opt-in **`ResilientErrorStrategy`** (anchor/delimiter-scoped recovery + continuation & missing-separator diagnostics), opt-in **`LexerDiagnostics`**, and zero-overhead pull-based **`ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()`** |
| **Specialized Modes** | `ParserInterpreter` | `ParserInterpreter` | + Opt-in **`MSLLParserInterpreter`** (Multi-Stack LL, `MsllEventArena` & `ConflictDeathTrace`) & **`PureSemanticSpec<V>`** (post-parse bottom-up semantic evaluation) |
| **Internal Primitive Collections** | Hand-rolled `Array2DHashSet` / boxed JDK maps | Boxed JDK `HashMap<Long, ATNConfig>` / `ConcurrentHashMap` | **100% pure-Java `OpenTableBase` open-addressed tables** (`ConfigMergeTable`, `ClearableIntObjectHashMap`, `ClosureVisitedSet`, `OpenAddressedHashSet`, `OpenLongHashSet`, `OpenLongObjectMap`, `LexerClosureBusyMap`) — **`0` HPPC / `0` shaded / `0` external deps** |

### 4.3 Root-Cause Source Diagnosis: Why `com.tunnelvisionlabs:4.9.0` Regresses on Warm `Java8LR` Yet Outperforms `org.antlr:4.13.2` on `Java8Spec`

One of the most important empirical findings of this study is `tvl:4.9.0`'s sharply split performance profile: it is **3.02× faster (warm) and 7.36× faster (cold)** than `org.antlr:4.13.2` on the non-left-factored JLS `Java8Parser.g4` (Scenario 9), yet delivers **16% lower throughput (`0.84×`, equal allocation) on lexing** and **22%–44% lower throughput (`0.56×–0.78×`, i.e., `1.27×–1.79×` longer wall time) with +73% to +120% higher heap allocation** on warm parsing of the modern left-recursive `JavaParser.g4` (Scenarios 2–6, 8).

Direct source inspection of `com.tunnelvisionlabs:antlr4-runtime:4.9.0-sources.jar` pinpoints **three exact warm-path allocation bottlenecks** that trigger millions of times on left-recursive grammars:

1. **Bottleneck 1 — `DFA.isEmpty()` Acquires `HashEdgeMap`'s Lock and Allocates a Fresh `TreeMap` on Every Precedence Prediction (`DFA.java:332–338`, `DFAState.java:205–207`):**
   ```java
   // com.tunnelvisionlabs:4.9.0 — DFA.java:332-338
   public boolean isEmpty() {
       if (isPrecedenceDfa()) {
           return s0.get().getEdgeMap().isEmpty() && s0full.get().getEdgeMap().isEmpty();
       }
       return s0.get() == null && s0full.get() == null;
   }
   // DFAState.java:205-207
   public Map<Integer, DFAState> getEdgeMap() {
       return edges.toMap(); // <-- synchronized(this) + fresh TreeMap for HashEdgeMap!
   }
   ```
   On every warm entry into a left-recursive precedence decision (such as Java's `expression()`, whose `[0..200]` `s0` stays a `HashEdgeMap`), `ParserATNSimulator.java:367` skips `LL1Table` and `ParserATNSimulator.java:393` unconditionally probes `dfa.isEmpty()`. That acquires `synchronized (this)` inside `HashEdgeMap.toMap()` (serializing concurrent readers) and allocates a fresh temporary `TreeMap` plus `TreeMap.Entry` nodes for every populated SLL precedence edge before Java's `&&` short-circuits `s0full`. Combined with Bottlenecks 2 and 3, this drives `tvl:4.9.0`'s **+75.5%** warm-SLL allocation excess on Scenario 8 (`8,623.61 MiB` vs. `4,912.89 MiB`). Under default `PredictionMode.LL` (Scenario 4, `10,028.64 MiB` vs. `5,214.17 MiB`, `+92.3%` on just 1/6th the corpus of Scenario 8), these warm-path bottlenecks compound with `tvl:4.9.0`'s non-pooled full-context `computeTargetState` allocations (`HashMap<Long, ATNConfig>` boxed `Long` keys, `ArrayList` copies, and throwaway `DFAState`/`SimulatorState` wrappers on every full-context step).

2. **Bottleneck 2 — Autoboxed `Integer` Keys on Every Non-Precedence `adaptivePredict` Probe (`ATN.java:92`, `ParserATNSimulator.java:369–375`):**
   ```java
   // com.tunnelvisionlabs:4.9.0 — ATN.java:92
   protected final ConcurrentMap<Integer, Integer> LL1Table = new ConcurrentHashMap<Integer, Integer>();
   // ParserATNSimulator.java:369-375
   if (ll_1 >= 0 && ll_1 <= Short.MAX_VALUE) {
       int key = (decision << 16) + ll_1; // >= 65,536 for decision >= 1 -> ALWAYS misses IntegerCache!
       Integer alt = atn.LL1Table.get(key); // <-- allocates a boxed Integer on every single probe!
       if (alt != null) { return alt; }
   }
   ```
   Because `Integer.valueOf()` only caches `[-128, 127]`, `(decision << 16) + ll_1` misses the cache for every decision `≥ 1`, allocating a 16-byte `Integer` plus a `ConcurrentHashMap` lookup on every warm non-precedence prediction (both LL(1) hits and multi-token `LL(k>1)` misses).

3. **Bottleneck 3 — Per-DFA-Walk `SimulatorState` Allocation & Unoptimized Lexer Edge Maps (`ParserATNSimulator.java:420–442`):**
   ```java
   // com.tunnelvisionlabs:4.9.0 — ParserATNSimulator.java:429-441
   DFAState state = dfa.getPrecedenceStartState(parser.getPrecedence(), false);
   if (state == null) { return null; }
   return new SimulatorState(outerContext, state, false, outerContext); // <-- 32 B alloc on precedence (L434) & non-precedence (L441) DFA walks
   ```
   Combined with virtual `AbstractEdgeMap` indirection during character-by-character lexing (explaining Scenario 1's `4,669.6 ms` vs. `org.antlr`'s `3,940.9 ms`), these warm-path bottlenecks outweigh `tvl:4.9.0`'s superior cold/LL algorithms whenever a grammar runs predominantly on warm SLL DFAs.

**How `me.sunlan:4.13.2.24` Resolves All Three Bottlenecks—and Pushes Further:**
`me.sunlan:4.13.2.24` replaces `DFA.isEmpty()` with an allocation-free `isEdgesEmpty()` check (`DFA.java:806`), supersedes `ATN.LL1Table` on the hot path with dense unsigned-`byte[]` `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`, zero boxing, while retaining the `protected LL1Table` view for subclass compatibility), executes warm SLL decisions via an allocation-free `execDFASllWarm` loop calling `DFAState.getTarget(int)` (`34 B`), caches bounded full-context LL transitions in `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, falling back to `ThreadScratchPool`-pooled transient full-context stepping without boxed `Long` keys or throwaway `DFAState` wrappers), accelerates lexing via quiescence-gated `FlatLexerTable` + `CodePointLexerRunner` + zero-copy `CodePointStringCharStream` + 8 B/token 256-slot `TokenList`, and replaces bimorphic child lists + fully iterative tree walking with monomorphic 32-byte `SmallChildList` + depth-64 hybrid `ParseTreeWalker.DEFAULT`. The result: **`me.sunlan:4.13.2.24` sweeps every single round (`29 / 29` vs. `org.antlr`, `29 / 29` vs. `tvl:4.9.0`), amplifying heavy-LL performance to `33.03×` warm / `14.23×` cold vs. `org.antlr` (`10.92×` / `1.93×` vs. `tvl:4.9.0`), accelerating default `LL` parsing to `4.01×` (`7.17×` vs. `tvl`), and leading every other warm `Java8LR` workload by `1.20×–1.96×` vs. `org.antlr` (`1.65×–2.52×` vs. `tvl:4.9.0`).**

---

## 5. Public API Compatibility, Encapsulation & Migration Guide

### 5.1 Public Type Inventory & Strict Superset Verification

Binary classfile scanning of all public top-level types (excluding inner classes and `package-info`) in the three runtime JARs yields:

| Metric | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.24` |
| :--- | ---: | ---: | ---: |
| **Public Top-Level Runtime Types** | 171 | 193 | **208** *(235 public/protected types incl. nested: 229 public + 6 protected)* |
| **Types Removed Relative to `tvl:4.9.0`** | — | — | **0 (100% strict superset)** |
| **Types Added Over `tvl:4.9.0`** | — | — | **+15** (`ATNStaticSummary`, `ConflictDeathTrace`, `DecisionDfaStats`, `DfaStats`, `IterativeParseTreeWalker`, `LexerDiagnostics`, `MSLLParserInterpreter`, `MSLLResult`, `Pair`, `PredDecisionTree`, `PredicateAllowListMatcher`, `PureSemanticSpec`, `ResilientErrorStrategy`, `RuntimeMetaData`, `Triple`) |
| **Types in `org.antlr:4.13.2` Absent from `me.sunlan`** | — | — | **1** (`org.antlr.v4.runtime.atn.LexerATNConfig` — down from 5 in `4.13.2.22`) |
| **HPPC / Shaded / Fastutil Types in JAR & Public/Protected APIs** | 0 | 0 | **0** (verified across all 378 runtime classes) |

### 5.2 Migration Friction Matrix

#### Migrating from `com.tunnelvisionlabs:4.9.0` → `me.sunlan:4.13.2.24` (Near Drop-In)

- **API surface:** Strict public-type superset (`0` removed public/protected types or fields; identical `ANTLRErrorListener<Symbol>`, `ParserErrorListener`, `CharStreams.fromFile`, `Tuple2`/`Tuple3`, `@RuleVersion`, `baseContext`, `@leftfactor`, and ATN v3 UUID format; the only removed method across all non-anonymous runtime classes is `FlexibleHashMap.main(String[])`, while hot-path `DFAState.getTarget(int)` / `setTarget(int, DFAState)` are `final`, `DFAState.getContextTarget`/`setContextTarget` drop `synchronized`, `ATNState.nextTokenWithinRule` is `volatile`, and `Array2DHashSet`/`FlexibleHashMap.initialBucketCapacity` are `final` matching `org.antlr:4.13.2`).
- **Only requirements:** (1) Runtime JVM must be **Java 8+** (vs. Java 6 for `tvl:4.9.0`); (2) update Maven `groupId` from `com.tunnelvisionlabs` to `me.sunlan`; (3) regenerate parsers with `me.sunlan:antlr4:4.13.2.24` to unlock all **22** Java codegen optimization passes.

#### Migrating Between `org.antlr:4.13.2` ↔ `me.sunlan:4.13.2.24` (Additive Bridge + Remaining Structural Differences)

**`me.sunlan:4.13.2.24`** adds an additive `@since 4.13.2.24` `org.antlr:4.13.2` compatibility bridge that eliminates most mechanical source edits while preserving 100% `com.tunnelvisionlabs:4.9.0` compatibility. Remaining differences are compile-time-checked and concentrated in the `tunnelvisionlabs` generic/type-system lineage:

| Area | `org.antlr:4.13.2` | `me.sunlan:4.13.2.24` Status | Migration Action (from `org.antlr:4.13.2`) |
| :--- | :--- | :--- | :--- |
| **`CharStreams` File & Stream APIs** | `fromPath(Path[, Charset])`; 3-arg `fromStream(is, charset, long)` | **Bridged (`@since 4.13.2.24`)** — both `fromPath` overloads and 3-arg `fromStream(is, charset, long)` exist alongside `fromFile` / 4-arg `fromStream` | **Drop-in** (zero changes needed) |
| **`Parser` & `Recognizer` Streams / Factory / `dumpDFA`** | `Parser.getTokenStream()` / `setTokenStream(...)` / `dumpDFA(PrintStream)`; `Recognizer.getTokenFactory()` / `setTokenFactory(...)` | **Bridged (`@since 4.13.2.24`)** — `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)` and `Recognizer.getTokenFactory()`/`setTokenFactory(TokenFactory)` exist; `TokenFactory` & `UnbufferedTokenStream` remain **non-generic** and `Recognizer` still lacks `setInputStream(IntStream)` | **Drop-in** for `getTokenStream`/`setTokenStream`/`dumpDFA(PrintStream)`/`getTokenFactory`/`setTokenFactory`; drop `<T>` type arguments on `TokenFactory` & `UnbufferedTokenStream` where explicitly typed |
| **Exceptions & Parse Trees** | `RecognitionException.getCtx()`; public `ParserRuleContext.EMPTY`; `ParseTree.setParent(RuleContext)`; `addChild(...)` returns child; `TerminalNodeImpl.getParent()` returns `ParseTree` | **Mostly Bridged (`@since 4.13.2.24`)** — `getCtx()`, public `ParserRuleContext.EMPTY` (plain mutable sentinel matching upstream), and default `ParseTree.setParent(RuleContext)` exist; `addChild(RuleContext)` / `addChild(TerminalNode)` still return `void` (`addChild(Token)` returns `TerminalNode`); `TerminalNodeImpl.getParent()` returns covariant `RuleNode` | **Drop-in** for `getCtx()`, `ParserRuleContext.EMPTY`, `setParent`, and `getParent()`; adjust chained `addChild(RuleContext/TerminalNode)` calls if used |
| **Utilities, Tuples & Walkers** | `RuntimeMetaData`, `Pair`, `Triple`, `IterativeParseTreeWalker`, `VocabularyImpl.getLiteralNames()`/`getSymbolicNames()`/`getDisplayNames()`, `IntervalSet.get(int)` | **Bridged (`@since 4.13.2.24`)** — all 6 are present (`Pair`/`Triple` also provide `from`/`toTuple2`/`toTuple3`; `ParseTreeWalker.DEFAULT` is hybrid depth-64 stack-safe; `IterativeParseTreeWalker` always walks iteratively) | **Drop-in** (zero changes needed; `TokenFactory.create` / `CommonToken` constructors still take `Tuple2`) |
| **Error Listeners** | Raw `ANTLRErrorListener`; `BaseErrorListener` works on both `Lexer` and `Parser`; `syntaxError(Recognizer<?,?>, Object, ...)`; `reportAttemptingFullContext` / `reportContextSensitivity` take `ATNConfigSet` | **Structural difference (TVL lineage)** — generic `ANTLRErrorListener<Symbol>` + `ParserErrorListener`; **`BaseErrorListener` is parser-only** (`implements ParserErrorListener`); `syntaxError` uses `<T extends Token>` on `ParserErrorListener`; `reportAttemptingFullContext` / `reportContextSensitivity` take `SimulatorState` (`reportAmbiguity` still takes `ATNConfigSet`); `ConsoleErrorListener` does not extend `BaseErrorListener` | For **parsers**, extend `BaseErrorListener` and update overridden signatures (`<T extends Token>`, `SimulatorState`). For **lexers**, implement `ANTLRErrorListener<Integer>` or `ANTLRErrorListener<Object>` (do not attach `BaseErrorListener` to a `Lexer`) |
| **Context List Getters** | Invariant `List<ExprContext> expr()` / `List<TerminalNode>` | **Structural difference (TVL lineage)** — covariant `List<? extends ExprContext> expr()` / `List<? extends TerminalNode>` | Change caller variable declarations to `List<? extends T>` (read-only loops unchanged) |
| **Simulators, `LexerATNConfig` & `Predicate`** | 4-arg `ParserATNSimulator(parser, atn, decisionToDFA, sharedContextCache)`; `LexerATNConfig`; `Predicate.test(T)` | **Structural difference (TVL lineage)** — 2-arg `ParserATNSimulator(parser, atn)` / `LexerATNSimulator(lexer, atn)` (DFAs live on `ATN`); unified `ATNConfig` (`LexerATNConfig` absent); `Predicate.eval(T)` | Update custom simulator constructors, `LexerATNConfig` references, and `Predicate.eval(T)` overrides where directly referenced |
| **Grammar & Ecosystem Features** | `options { caseInsensitive=true; }`; Unicode 15.0; 10 bundled targets; ATN v4 | **Unicode 16.0** & JPMS `Automatic-Module-Name` + `TargetProvider` SPI; no `caseInsensitive` option; Java-only bundled target; ATN v3; offers `baseContext`, `@leftfactor`, parser-block `sll=true`, `accessLevel`, Warnings 206/207, bare `\r`, `DfaStats`, `LexerDiagnostics` | Use case-insensitive character-set fragments instead of `caseInsensitive` when targeting `me.sunlan` |

---

## 6. Rigorous JDK 8 Performance Benchmark Evaluation

### 6.1 Testbed, Corpus & Equivalence Verification

- **Hardware & OS:** Dedicated Linux VM (`Linux 6.18.65 x86_64`, Ubuntu 24.04), `Intel(R) Xeon(R) CPU @ 2.30GHz`, 2 vCPUs (2 cores × 1 thread/core, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3), 7.8 GiB RAM.
- **Benchmark JVM (Identical for All 3 Distributions):** OpenJDK `1.8.0_514` (`OpenJDK 64-Bit Server VM, build 25.514-b01, mixed mode`), fixed flags `-Xms1g -Xmx2g -XX:+UseG1GC`.
- **Corpus:** Complete OpenJDK 8 standard-library source archive (`/usr/lib/jvm/java-8-openjdk-amd64/src.zip` from `openjdk-8-source`): **17,690 `.java` files, 190,277,111 B (181.46 MiB)** across `com/` (7,839 files, 64.49 MiB), `sun/` (4,856 files, 55.56 MiB), `javax/` (2,021 files, 24.88 MiB), `java/` (1,869 files, 29.76 MiB), `org/` (780 files, 3.81 MiB), and `jdk/` (325 files, 2.97 MiB).
  - **Exact Corpus Filtering:** Unmodified `Java8LR` parses **17,689 / 17,690 files (99.994%, 190,185,406 B = 181.37 MiB)** with **0 syntax errors and 0 LL fallbacks**. The single excluded file—`com/sun/xml/internal/rngom/parse/compact/CompactSyntax.java` (91,705 B)—uses a JLS §3.3 pre-lexical Unicode escape `'\u005cn'` inside a character literal that requires `javac`'s pre-lex translation phase before any pure `.g4` Java lexer. All three distributions parse the exact same 17,689 files.
- **Preloaded In-Memory Inputs:** All `.java` files are loaded into `String[]` in memory before measurement begins, eliminating disk I/O variance and measuring pure lexer/parser CPU, JIT, memory, and GC performance.
- **100% Bit-Identical Output Equivalence Proof (SHA-256):**
  Before timing, a dedicated verification harness hashed the complete token stream (`type:channel:start:stop`) and full serialized S-expression parse tree (`Trees.toStringTree`) across every parsed file:
  - **`Java8LR` on `jdk8-src/java` (1,869 files, 31,208,109 B, 3,024,645 tokens, 0 errors, 0 LL fallbacks):**
    - `org.antlr:4.13.2` == `tvl:4.9.0` == `me.sunlan:4.13.2.24`
    - Token-stream SHA-256: `6065590065f56c02699112c937b07fb16255c46a4e029904da67f629029fff0c`
    - Parse-tree SHA-256: `c8036bbf551fab809a04c6d75e99f5e7a6c03aa28b196c8f0cbb9b0f205b3117`
  - **`Java8Spec` on `jdk8-src/java/lang/reflect` (32 files, 317,892 B, 15,572 tokens, 0 errors; `8` LL fallbacks in `org.antlr`, `7` in `tvl` & `me.sunlan`):**
    - `org.antlr:4.13.2` == `tvl:4.9.0` == `me.sunlan:4.13.2.24`
    - Token-stream SHA-256: `959db709ca9fb0d813c26c95a76682003d7bf3ffa2d3e586ae24a0c46cb020a1`
    - Parse-tree SHA-256: `46b5d263af47a30eedbf3cdcb28535b978ac42e7fc7e40fab14c47a987066c8c`
  - During every timed pass, all three distributions additionally produced bit-identical anti-DCE structural sink checksums (`24,455,229` on S1, `27,952` on S2/S5, `5,847,720` on S3, `12,924` on S4/S7, `316,118,809` on S6, `141,240` on S8, `187` on S9).

### 6.2 Benchmarking Methodology

1. **Full JVM Process Isolation:** Every trial launches a fresh OpenJDK 8 JVM process so JIT profiles, classloading, G1GC heap regions, and static `DFA[]` caches cannot leak between distributions.
2. **Latin-Square Round Rotation:** Rounds rotate execution order (`[org.antlr, tvl, me.sunlan]`, `[tvl, me.sunlan, org.antlr]`, `[me.sunlan, org.antlr, tvl]`, …) across 3 rounds (5 rounds for Cold Start) to cancel thermal or cloud-host temporal drift.
3. **Comprehensive Telemetry per Pass:** Wall-clock pass latency (`System.nanoTime()`), per-pass throughput (`MiB/s`), per-file latency percentiles (`P50`, `P95`, `P99`), exact thread-level byte allocation (`com.sun.management.ThreadMXBean.getThreadAllocatedBytes`, divided by 2²⁰ for `MiB`), G1GC total pause time & collection count (`GarbageCollectorMXBean`), and live retained DFA heap delta (post-3×`System.gc()` heap after warmup minus baseline heap before parsing, in `MiB`).
4. **Apples-to-Apples Primary Comparison + Separate Opt-In Reporting:** Primary comparisons always hold token-channel semantics identical across all three distributions (`discardOffChannel=false`). `me.sunlan:4.13.2.24`'s opt-in `CommonTokenStream.setDiscardOffChannelTokens(true)` (which discards hidden-channel whitespace/comments during lexing when callers do not need comments/formatting) is reported separately as `sunlan_discard` and excluded from primary geometric means and round-win counts.

### 6.3 Master 9-Scenario Results Table (OpenJDK 8)

All primary figures report the pooled **median** across isolated-JVM measurement passes (`N = rounds × measure_passes`), alongside paired per-round win counts (`me.sunlan` JVM median vs. opponent JVM median). *(Note: `Throughput (MiB/s)` in Section 6.4 reports the pooled median of per-pass throughputs; on even-`N` scenarios such as S4, S8, and S9, averaging the two middle reciprocal throughputs can differ slightly from `corpus_MiB / median_s`.)*

| Scenario | Corpus (Files / Size) | `org.antlr:4.13.2` Med ms (Alloc MiB) | `tvl:4.9.0` Med ms (Alloc MiB) | `me.sunlan:4.13.2.24` Med ms (Alloc MiB) | `me.sunlan` vs. `org.antlr` (Speed / Alloc) | `me.sunlan` vs. `tvl` (Speed / Alloc) | `tvl` vs. `org.antlr` (Speed) | Round Wins (`me.sunlan` vs. `org.antlr` / `tvl`) |
| :--- | :--- | ---: | ---: | ---: | :---: | :---: | :---: | :---: |
| **S1: Serial Lexing (Warm)** | Full JDK 8 (17,689 / 181.37 MiB) | 3,940.9 ms (2,017.0 MiB) | 4,669.6 ms (2,013.2 MiB) | **2,015.4 ms (291.0 MiB)** | **1.96× / −85.6%** | **2.32× / −85.5%** | 0.84× | 3/3 · 3/3 |
| **S2: Two-Stage Parse, Tree ON (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 2,482.0 ms (1,208.4 MiB) | 3,771.7 ms (2,092.2 MiB) | **1,789.6 ms (636.7 MiB)** | **1.39× / −47.3%** | **2.11× / −69.6%** | 0.66× | 3/3 · 3/3 |
| **S3: Two-Stage Parse, Tree OFF (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 2,054.4 ms (736.3 MiB) | 3,474.9 ms (1,620.2 MiB) | **1,707.7 ms (465.2 MiB)** | **1.20× / −36.8%** | **2.03× / −71.3%** | 0.59× | 3/3 · 3/3 |
| **S4: Default `LL(*)` Parse, Tree ON (Warm)** | `java/` (1,869 / 29.76 MiB) | 9,002.5 ms (5,214.2 MiB) | 16,093.7 ms (10,028.6 MiB) | **2,243.6 ms (510.4 MiB)** | **4.01× / −90.2%** *(4.21× warmed `M1`)* | **7.17× / −94.9%** *(7.81× warmed `M1`)* | 0.56× | 3/3 · 3/3 |
| **S5: Parallel 2-Thread Parse, Tree ON (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 2,041.1 ms (1,208.4 MiB) | 2,601.6 ms (2,092.2 MiB) | **1,576.6 ms (636.7 MiB)** | **1.29× / −47.3%** | **1.65× / −69.6%** | 0.78× | 3/3 · 3/3 |
| **S6: Parse + 100% `ParseTreeWalker` (Warm)** | `java/` (1,869 / 29.76 MiB) | 2,349.8 ms (627.8 MiB) | 3,523.3 ms (1,084.7 MiB) | **1,396.6 ms (372.1 MiB)** | **1.68× / −40.7%** | **2.52× / −65.7%** | 0.67× | 3/3 · 3/3 |
| **S7: Cold-Start Parse (0 Warmup, 5 Rds)** | `java/` (1,869 / 29.76 MiB) | 5,872.8 ms (1,742.5 MiB) | 5,418.0 ms (1,851.1 MiB) | **3,151.3 ms (429.4 MiB)** | **1.86× / −75.4%** | **1.72× / −76.8%** | **1.08×** | 5/5 · 5/5 |
| **S8: Full JDK 8 Two-Stage Parse (Warm)** | Full JDK 8 (17,689 / 181.37 MiB) | 9,602.2 ms (4,912.9 MiB) | 15,917.0 ms (8,623.6 MiB) | **6,738.3 ms (2,652.0 MiB)** | **1.43× / −46.0%** | **2.36× / −69.2%** | 0.60× | 3/3 · 3/3 |
| **S9: `Java8Spec` Heavy-LL Parse (Warm)** | `java/lang/reflect` (32 / 0.30 MiB) | 3,472.1 ms (1,883.9 MiB) | 1,147.9 ms (530.9 MiB) | **105.1 ms (9.4 MiB)** | **33.03× / −99.5%** | **10.92× / −98.2%** | **3.02×** | 3/3 · 3/3 |
| **Geometric Mean (All 9 Scenarios)** | — | `1.00×` / `1.00×` | `0.83×` / `1.31×` | — | **`2.39×` / −78.5%** | **`2.87×` / −83.6%** | `0.83×` | **29/29 · 29/29** |
| **Geometric Mean (`Java8LR` S1–S8 Only)** | — | `1.00×` | `0.71×` | — | **`1.72×`** | **`2.43×`** | `0.71×` | **26/26 · 26/26** |

> **Estimator Sensitivity & Variance Disclosure.** Computing geometric means over **per-JVM medians** (one median per isolated JVM, `n = 3` or `5`) rather than pooled passes confirms tight agreement across the board: **`2.37×`** vs. `org.antlr:4.13.2` and **`2.90×`** vs. `tvl:4.9.0` across all 9 scenarios (`1.71×` / `2.43×` across `Java8LR` S1–S8). Wall-clock CVs remain low across S1–S4 and S7–S8 (`2.2%–10.1%`) and moderate on S6 (`4.7%–11.4%`), with two transparent high-CV cases: **S5** (2 worker threads sharing a 2-vCPU VM with G1GC and C2 compiler threads: `9.6%–19.3%` CV, `18.3%–19.3%` on `org.antlr`/`me.sunlan`, as pass `M0` finishes late JIT before settling at `M2`), and **S9** (`org.antlr` `16.2%`, `tvl` `9.7%`, and `me.sunlan` `49.6%` pooled CV across `[M0, M1]` because bounded `ShadowFullDFA` compresses the entire 32-file pass so aggressively that `M0` finishes tier-4 C2 compilation at `152.0 ms` and `M1` drops to **`53.7 ms`**). `me.sunlan` default per-round allocation medians and all S4/S8/S9 parser retained-DFA figures are deterministic (`< 0.01%` CV across rounds, with S9 `me.sunlan` allocation stepping deterministically from `13.06 MiB` on `M0` to `5.67 MiB` on `M1`), while `org.antlr`/`tvl` allocation CVs stay `<= 1.35%` across rounds and S1's small `0.20–0.41 MiB` lexer DFA varies by `<= 0.002 MiB` (`0.14%–0.58%` CV).

### 6.4 Deep-Dive Analysis by Workload Category

#### A. Lexing & Memory Bandwidth (Scenario 1: Full 17,689-File JDK 8, 24.46M Tokens)

| Distribution | Throughput (MiB/s) | Median ms (Mean / CV) | Per-File P50 / P95 / P99 (ms) | Heap Alloc (B/char) | Median G1GC Pause (Count) | Retained DFA Heap |
| :--- | ---: | ---: | :---: | ---: | ---: | ---: |
| `org.antlr:4.13.2` | 46.02 | 3,940.9 (4,054.9 / 6.4%) | 0.085 / 0.900 / 2.111 | 2,017.00 MiB (11.12) | 9.0 ms (3.0×) | 0.20 MiB |
| `tvl:4.9.0` | 38.84 | 4,669.6 (4,643.9 / 2.7%) | 0.100 / 1.066 / 2.452 | 2,013.22 MiB (11.10) | 8.0 ms (3.0×) | 0.20 MiB |
| **`me.sunlan:4.13.2.24`** | **90.00** | **2,015.4** (2,030.5 / **3.4%**) | **0.048 / 0.426 / 1.016** | **290.97 MiB (1.60)** | **0.0 ms (0.0×)** *(mean 1.2 ms)* | 0.41 MiB |
| `sunlan_discard` *(opt-in)* | **118.42** | **1,531.6** (1,529.8 / **2.6%**) | **0.033 / 0.332 / 0.808** | **162.45 MiB (0.90)** | **0.0 ms (0.0×)** *(mean 1.2 ms)* | 0.41 MiB |

- **`me.sunlan:4.13.2.24`** reaches **`90.00 MiB/s`** (**`1.96×`** vs. `org.antlr:4.13.2`, **`2.32×`** vs. `tvl:4.9.0`, rock-solid `3.4%` CV across all 9 passes) while slashing heap allocation by **85.6%** (`11.12 → 1.60 B/char`), halving P99 per-file tail latency (`2.111 → 1.016 ms`), and cutting median G1GC pause time to **`0.0 ms`** (`mean 1.2 ms` vs. `3` collections / `9.0 ms` median every pass for `org.antlr`). This leap over earlier `me.sunlan` releases is driven by **quiescence-gated `FlatLexerTable`** (hoisted L1d-resident transition loops + direct `CHUNK_EMIT_HIDDEN`) paired with **compact 8 B/token 256-slot `TokenList`** pages (zero `byte[256]` delta array on pure-packed identity chunks) and zero-copy `CodePointStringCharStream`.
- Enabling opt-in **`setDiscardOffChannelTokens(true)`** (`sunlan_discard`, skipping 8.48M hidden whitespace/comment tokens at the lexer frontier) pushes throughput to **`118.42 MiB/s` (`2.57×` vs. `org.antlr`, `3.05×` vs. `tvl`, `+31.6%` over default `me.sunlan`)** and drops allocation to **`162.45 MiB` (`0.90 B/char`, `−91.9%` vs. `org.antlr`)** at `2.6%` CV.

#### B. Full-Scale Production Parsing, Retained DFA Memory & Opt-In Off-Channel Discarding (Scenarios 2, 3, 5, 8)

On the flagship **Scenario 8 (Full 17,689-file JDK 8 `src.zip`, 181.37 MiB, Two-Stage `SLL→LL`, Tree ON)**:

| Distribution | Throughput (MiB/s) | Median ms (Mean / CV) | Per-File P50 / P95 / P99 (ms) | Heap Alloc (B/char) | Median G1GC Pause (Count) | Retained Live DFA Heap |
| :--- | ---: | ---: | :---: | ---: | ---: | ---: |
| `org.antlr:4.13.2` | 18.89 | 9,602.2 (9,608.0 / 3.2%) | 0.178 / 2.333 / 5.389 | 4,912.89 MiB (27.09) | 21.5 ms (4.0×) | 213.71 MiB |
| `tvl:4.9.0` | 11.43 | 15,917.0 (15,927.7 / 9.3%) | 0.265 / 3.941 / 9.639 | 8,623.61 MiB (47.55) | 37.5 ms (7.5×) | 119.27 MiB (−44.2%) |
| **`me.sunlan:4.13.2.24`** | **26.95** | **6,738.3** (6,719.8 / **5.9%**) | **0.120 / 1.611 / 3.748** | **2,652.00 MiB (14.62)** | **11.0 ms (2.5×)** | **108.50 MiB (−49.2%)** |
| `sunlan_discard` *(opt-in)* | **32.30** | **5,617.6** (5,649.4 / 9.9%) | **0.093 / 1.281 / 3.316** | **2,393.68 MiB (13.20)** | **12.5 ms (2.0×)** | 108.51 MiB |

- **Speed, Tail Latency & Retained DFA Heap:** `me.sunlan:4.13.2.24` parses the entire 17,689-file JDK 8 standard library in **6.74 s** (`26.95 MiB/s`, **`1.43×`** pooled / **`1.46×`** per-JVM vs. `org.antlr`, **`2.36×`** pooled / **`2.37×`** per-JVM vs. `tvl:4.9.0`), cutting P99 per-file tail latency by **30.5%** (`5.389 → 3.748 ms`), cutting allocation by **46.0%** vs. `org.antlr` (**69.2%** vs. `tvl`), halving median G1GC pause time (`21.5 → 11.0 ms`), and shrinking retained live DFA heap to **`108.50 MiB`** (**−49.2%** vs. `org.antlr`'s `213.71 MiB`, **−9.0%** vs. `tvl`'s `119.27 MiB`).
- **Opt-In `setDiscardOffChannelTokens(true)`:** On full JDK 8 parsing (Scenario 8), where 34.7% of all tokens (8,480,462 of 24,455,229) are hidden whitespace/comments, enabling `setDiscardOffChannelTokens(true)` lifts `me.sunlan:4.13.2.24` cleanly across every parse scenario:
  - **S8 (Full JDK 8):** **`32.30 MiB/s` (`5,617.6 ms`, `1.71×` vs. `org.antlr`, `2.83×` vs. `tvl`, `+20.0%` over default `me.sunlan`)** and **`2,393.68 MiB` (`−51.3%` vs. `org.antlr`, `−9.7%` vs. default `me.sunlan`)**.
  - **S2 (`java+javax`, Tree ON):** **`37.69 MiB/s` (`1,449.7 ms`, `1.71×` vs. `org.antlr`, `2.60×` vs. `tvl`, `+23.4%` over default `me.sunlan`)** and **`569.67 MiB` (`−52.9%` vs. `org.antlr`, `−10.5%` vs. default `me.sunlan`)**.
  - **S3 (`java+javax`, Tree OFF):** **`42.83 MiB/s` (`1,275.9 ms`, `1.61×` vs. `org.antlr`, `2.72×` vs. `tvl`, `+33.8%` over default `me.sunlan`)** and **`398.10 MiB` (`−45.9%` vs. `org.antlr`, `−14.4%` vs. default `me.sunlan`)**.
- **Tree-OFF Validation / Streaming (Scenario 3):** With `setBuildParseTree(false)` removing parse-tree construction overhead (isolating lexing + parser prediction), default `me.sunlan:4.13.2.24` sustains **`32.00 MiB/s`** (`1,707.7 ms`, **`1.20×`** vs. `org.antlr`, **`2.03×`** vs. `tvl:4.9.0`, `−36.8%` / `−71.3%` allocation), while `tvl:4.9.0`'s warm-path allocation bottlenecks stand out even more sharply (`+120.0%` more allocation than `org.antlr`).
- **Multi-Threaded Scaling (Scenario 5, 2 Threads on 2-vCPU VM):** `me.sunlan:4.13.2.24` maintains a clean `3/3` round sweep over both opponents (**`34.66 MiB/s`**, `1,576.6 ms`, **`1.29×`** pooled / `1.20×` per-JVM vs. `org.antlr` `2,041.1 ms`, **`1.65×`** vs. `tvl:4.9.0` `2,601.6 ms`, with `20.0 ms` median G1GC vs. `56.0` / `65.0 ms` and identical `47.3%` / `69.6%` allocation savings). On this 2-vCPU VM, pooled S2→S5 speedups are muted (`1.14×`–`1.45×`) because pass `M0` contends with late C2 compilation and G1GC background threads on the two vCPUs; by the final pass `M2`, `me.sunlan:4.13.2.24` settles to a `1,187.9 ms` median (`1.51×` over S2) vs. `1,518.3 ms` (`org.antlr`) and `2,244.8 ms` (`tvl`).

#### C. Default `PredictionMode.LL` Out-of-the-Box Experience (Scenario 4)

Most ANTLR 4 users never implement manual two-stage `SLL → BailErrorStrategy → LL` boilerplate; they run with ANTLR's default `PredictionMode.LL`. On `jdk8-src/java` (1,869 files, 29.76 MiB), **`me.sunlan:4.13.2.24`'s automatic bounded `ShadowFullDFA`** (`ATN.shadowFullDfas`, capped at `512` states/decision, leaving public `DFA.s0full` and `dumpDFA()` untouched) transforms default `LL` performance:

- **`org.antlr:4.13.2`:** `9,002.5 ms` (`3.31 MiB/s`, `M1` `8,594.8 ms`, CV `8.5%`), `5,214.17 MiB` (`175.19 B/char`), P99 `63.441 ms`, retained DFA `62.64 MiB`.
- **`tvl:4.9.0`:** `16,093.7 ms` (`1.85 MiB/s`, `0.56×`, `M1` `15,943.2 ms`, CV `3.8%`), `10,028.64 MiB` (`336.96 B/char`, **+92.3%**), P99 `117.689 ms`, retained DFA `38.06 MiB`.
- **`me.sunlan:4.13.2.24`:** **`2,243.6 ms` (`13.27 MiB/s`, `4.01×` pooled / `4.20×` per-JVM / `4.21×` warmed `M1` [`2,040.7 ms`] vs. `org.antlr`; `7.17×` pooled / `7.38×` per-JVM / `7.81×` `M1` vs. `tvl:4.9.0`, CV `7.0%`)**, **`510.45 MiB` (`17.15 B/char`, −90.2% vs. `org.antlr`, −94.9% vs. `tvl:4.9.0`)**, P99 **`15.068 ms` (−76.2%)**, retained DFA **`37.72 MiB` (−39.8% vs. `org.antlr`, still smaller than `tvl:4.9.0`'s `38.06 MiB`)**.

Out of the box—without writing a single line of two-stage boilerplate—`me.sunlan:4.13.2.24` runs **`4.01×–4.21×` faster** than `org.antlr:4.13.2` while allocating **`10.21×` less heap** (`19.65×` less than `tvl:4.9.0`) and stabilizing cleanly across `M0 → M1` (`2,332.6 → 2,040.7 ms`).

#### D. Exhaustive 100% `ParseTreeWalker` Stress Test (Scenario 6)

Scenario 6 intentionally stress-tests `me.sunlan:4.13.2.24`'s lazy `TerminalNodeImpl` materialization by immediately walking 100% of every parse tree via `ParseTreeWalker.DEFAULT.walk(...)` and reading every `TerminalNode`'s token type and every `ParserRuleContext`'s rule index (`sink = 316,118,809` identical across all three):

- **`org.antlr:4.13.2` (recursive walker, eager `TerminalNodeImpl`):** `2,349.8 ms` (`12.67 MiB/s`, CV `4.7%`), `627.83 MiB` (`21.09 B/char`), median GC `26.0 ms`, P99 `14.735 ms`.
- **`tvl:4.9.0` (fully iterative walker, eager `TerminalNodeImpl`):** `3,523.3 ms` (`8.45 MiB/s`, `0.67×`, CV `11.4%`), `1,084.75 MiB` (`36.45 B/char`), median GC `53.0 ms`, P99 `22.488 ms`.
- **`me.sunlan:4.13.2.24` (hybrid depth-64 walker, monomorphic 32 B `SmallChildList`):** **`1,396.6 ms` (`21.31 MiB/s`, `1.68×` pooled / `1.67×` per-JVM vs. `org.antlr`, `2.52×` vs. `tvl:4.9.0`, `3/3` · `3/3` wins, CV `11.1%`)**, **`372.12 MiB` (`12.50 B/char`, −40.7% vs. `org.antlr`, −65.7% vs. `tvl:4.9.0`)**, median GC **`6.0 ms`**, P99 **`8.291 ms` (−43.7%)**.

**Architectural Breakthrough:** In earlier `me.sunlan` releases, exhaustive tree walking was the sole narrow-margin scenario (`1.10×` and `2/3` wins vs. `org.antlr` in `4.13.2.22`) because walking every terminal forced bimorphic `SmallChildList`/`LazyTerminalChildList` dispatch while `ParseTreeWalker.DEFAULT` pushed every node onto a heap `ArrayDeque` + `IntegerStack`. **`me.sunlan:4.13.2.24` resolves both overheads simultaneously:** `ParseTreeWalker.DEFAULT` now recurses cleanly on the JVM call stack up to depth `64` (`MAX_RECURSION_DEPTH`) before spilling to `walkIterative` (`RuleNode[]` + `int[]` stacks) for deep-tree stack safety, while unified monomorphic **32-byte `SmallChildList`** eliminates bimorphic child-list dispatch completely—turning Scenario 6 into a decisive **`1.68×`** (`3/3` sweep) lead over `org.antlr:4.13.2` and **`2.52×`** over `tvl:4.9.0` with **40.7%** lower heap allocation and zero stack-overflow risk.

#### E. Cold-Start Performance (Scenario 7: 0 Warmup, 5 Isolated JVMs)

For CLI tools, build-step linters, serverless functions, and test suites that start a fresh JVM with an empty DFA cache:

- **`org.antlr:4.13.2`:** `5,872.8 ms` (`5.07 MiB/s`, CV `3.9%`), `1,742.53 MiB` (`58.55 B/char`), G1GC `438.0 ms` (`10.0×`), P99 `53.879 ms`.
- **`tvl:4.9.0`:** `5,418.0 ms` (`5.49 MiB/s`, **`1.08×` vs. `org.antlr`**, `5/5` rounds, CV `2.2%`), `1,851.12 MiB` (`62.20 B/char`, `+6.2%`), G1GC `309.0 ms` (`8.0×`), P99 `49.448 ms`.
- **`me.sunlan:4.13.2.24`:** **`3,151.3 ms` (`9.45 MiB/s`, `1.86×` vs. `org.antlr`, `1.72×` vs. `tvl:4.9.0`, `5/5` · `5/5` wins, CV `3.6%`)**, **`429.38 MiB` (`14.43 B/char`, −75.4% vs. `org.antlr`, −76.8% vs. `tvl:4.9.0`)**, G1GC **`105.0 ms` (`4.0×`)**, P99 **`27.520 ms` (−48.9%)**.

Notably, Scenario 7 is one of only two scenarios where `tvl:4.9.0` edges out `org.antlr:4.13.2` (`1.08×`), because its faster cold ATN closure and tail-call elimination outweigh its warm-path allocation bottlenecks when DFAs are initially empty. `me.sunlan:4.13.2.24` cuts cold-start time nearly in half (**`1.86×`**), cuts cold G1GC pause time by **4.17×** (`438.0 → 105.0 ms`), and cuts cold heap allocation by **4.06×** (`−75.4%`) because its compact bytecode JIT-compiles faster, its dense `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`) tables are statically seeded via `ATNStaticSummary`, and its ATN/DFA construction runs entirely over pure-Java `OpenTableBase` sparse-cleared tables.

#### F. Heavy-ALL(\*) Non-Left-Factored Grammar Stress Test (Scenario 9: JLS SE 8 `Java8Parser.g4`)

Parsing `jdk8-src/java/lang/reflect` (32 files, 317,892 B, 15,572 tokens) with the unmodified official JLS SE 8 specification grammar (`Java8Lexer.g4` + `Java8Parser.g4`) forces repeated deep SLL→LL ambiguity resolution (`8` LL fallbacks in `org.antlr:4.13.2`; `7` in `tvl:4.9.0` and `me.sunlan:4.13.2.24`, producing bit-identical parse trees):

| Phase | Distribution | Median ms (Min–Max) | Speedup vs. `org.antlr` | Speedup vs. `tvl` | Heap Alloc (B/char) | Median G1GC Pause | Retained DFA Heap |
| :--- | :--- | ---: | :---: | :---: | ---: | ---: | ---: |
| **Warm Parse (6 passes, 3 JVMs)** | `org.antlr:4.13.2` | 3,472.1 (2,942.5–4,502.4) | `1.00×` | — | 1,883.94 MiB (6,214.2) | 149.0 ms (3.0×) | 50.61 MiB |
| | `tvl:4.9.0` | 1,147.9 (1,026.1–1,359.8) | **3.02×** | `1.00×` | 530.89 MiB (1,751.2, −71.8%) | 1.5 ms (0.5×) | **16.10 MiB (−68.2%)** |
| | **`me.sunlan:4.13.2.24`** | **105.1** (52.7–183.8) | **33.03×** | **10.92×** | **9.37 MiB (30.9, −99.5%)** | **0.0 ms (0.0×)** | 18.75 MiB (−63.0%) |
| **Cold Warmup Pass (3 isolated JVMs)** | `org.antlr:4.13.2` | 35,011.1 (33,441.9–36,579.4) | `1.00×` | — | 11,126.79 MiB | 10,134.0 ms (91.0×) | 50.61 MiB |
| | `tvl:4.9.0` | 4,759.9 (4,652.4–5,402.3) | **7.36×** | `1.00×` | 1,302.74 MiB (−88.3%) | 207.0 ms (9.0×) | **16.10 MiB (−68.2%)** |
| | **`me.sunlan:4.13.2.24`** | **2,459.9** (2,096.5–2,521.7) | **14.23×** | **1.93×** | **180.33 MiB (−98.4%)** | **108.0 ms (3.0×)** | 18.75 MiB (−63.0%) |

On this classic ALL(\*) stress grammar, **`me.sunlan:4.13.2.24`'s bounded `ShadowFullDFA`** delivers a generational leap:
- `org.antlr:4.13.2` spends **35.01 s** (`10.13 s` in G1GC alone, `91` collections) and allocates **11,126.8 MiB (10.87 GiB)** of heap just to warm up on 32 files, then still requires **3.47 s** and **1,883.9 MiB (1.84 GiB)** per warm pass (P99 file latency: `1,160.597 ms`).
- `tvl:4.9.0` demonstrates the enduring value of Harwell's core ALL(\*) algorithms: **7.36× faster cold** (`4.76 s`), **3.02× faster warm** (`1.15 s`), and **68.2% smaller DFA heap** (`16.10 MiB`).
- **`me.sunlan:4.13.2.24`** caches the 7 heavy full-context LL fallbacks inside bounded `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, adding just `+2.65 MiB` of retained DFA heap over `tvl:4.9.0` while remaining **63.0% smaller** than `org.antlr:4.13.2`'s `50.61 MiB`): **14.23× faster cold** (`2.46 s`, **−98.4% cold allocation** — **61.7× less heap allocation** than `org.antlr`, **7.2× less** than `tvl`), **33.03× faster warm** (`105.1 ms` pooled / `102.8 ms` per-JVM, dropping further to **`53.7 ms`** on fully C2-compiled pass `M1` — **`55.5×`** vs. `org.antlr`'s `M1` `2,979.5 ms`), **−99.5% warm allocation** (`9.37 MiB` vs. `1,883.94 MiB` — **201.1× less heap allocation** than `org.antlr`, **56.7× less** than `tvl`), **`0.0 ms` G1GC pause** (`0` collections), and P99 file latency cut from `1,160.597 ms` to **`24.820 ms` (−97.9%)**.

---

## 7. Decision Framework & Engineering Recommendations

Choosing the right ANTLR 4 distribution depends on your project's target languages, JVM baseline, grammar features, and performance envelope:

### Choose `me.sunlan:4.13.2.24` when:
- **You target Java (JDK 8+) and performance, latency, memory footprint, or Unicode 16.0 coverage matters** — compilers (such as Apache Groovy's Parrot parser), SQL/DSL engines, static analyzers, IDE language servers, high-throughput log/query parsers, or CLI tools sensitive to cold start (`29/29` universal sweep against both `org.antlr:4.13.2` and `tvl:4.9.0`, `2.39×` / `2.87×` geometric-mean speedup, `−78.5%` / `−83.6%` heap allocation).
- **You run on a pure JDK 8 build toolchain** and cannot adopt `org.antlr:4.13.2`'s JDK 11+ tool requirement—or you want a lean `2.71 MiB` zero-ICU tool classpath, `threadSafe = true` Maven incremental builds, and JPMS `Automatic-Module-Name` headers across all modules.
- **You are currently on `com.tunnelvisionlabs:4.9.0` (on Java 8+).** `me.sunlan:4.13.2.24` is an **actively maintained, 100% public-type-compatible successor** that wins `29/29` runtime benchmark rounds (`2.87×` pooled / `2.90×` per-JVM geomean speedup, `−83.6%` heap allocation) and even runs faster on cold JDK 8 Tool invocations, trading only a larger runtime JAR (`880.5 KiB` vs. `418.2 KiB`).
- **You want production hardening** without sacrificing standard ANTLR 4 semantics: zero external or shaded runtime dependencies, hybrid depth-64 stack-safe `ParseTreeWalker.DEFAULT` + `IterativeParseTreeWalker`, pull-based `ATN.getDfaStats()`, `LexerDiagnostics`, static predicate safety warnings (Warnings 206 & 207), bare `\r` lexer line-ending tracking, `@leftfactor` / `baseContext` / `accessLevel`, opt-in `setDiscardOffChannelTokens(true)`, `ResilientErrorStrategy`, or `MSLLParserInterpreter`.

### Choose `org.antlr:4.13.2` when:
- **You need multi-language code generation out of the box** (C++, C#, Go, Python 3, TypeScript, JavaScript, Dart, PHP, Swift) from a single `.g4` grammar.
- **You rely on upstream-only features:** grammar and lexer-rule `options { caseInsensitive = true; }` or ATN Serialization v4 binary interoperability with third-party tools.
- **Minimal runtime JAR size (`318.7 KiB` vs. `880.5 KiB`) or zero structural API differences** (`BaseErrorListener` on lexers, invariant `List<T>` getters, generic `TokenFactory<Symbol>`, 4-arg `ParserATNSimulator`) with existing upstream tutorials and third-party plugins outweighs a `1.20×–33.03×` throughput and `36.8%–99.5%` allocation advantage.

### Choose `com.tunnelvisionlabs:4.9.0` only when:
- **You are strictly constrained to Java 6 or Java 7** (classfile major `50`). In Java 8+ environments, `me.sunlan:4.13.2.24` supersedes `tvl:4.9.0` on maintainability (6 years unmaintained), across all 9 runtime lexing/parsing benchmarks (`29/29`), on cold JDK 8 Tool speed, on Unicode (`16.0` vs. `9.0`), on JPMS metadata, and on overall heap allocation.

---

## Appendix: Reproducibility & Artifact Manifest

### Locked Artifact SHA-256 Checksums

| Artifact | Size | SHA-256 |
| :--- | ---: | :--- |
| `org.antlr:antlr4-runtime:4.13.2` | 326,307 B | `dd3e8a13a2d669bf84fb8d834de35ce4875f27157698d206241ec8488aadcaf7` |
| `org.antlr:antlr4:4.13.2` | 1,350,599 B | `e6f0b10d2ad206f338afe16867fc47148b6729d6e3a260ea28379b91f03a3657` |
| `com.tunnelvisionlabs:antlr4-runtime:4.9.0` | 428,275 B | `e4193ba8034cedf920905bdb318b8a5097d767f999f87ba97a4298de69f3ffab` |
| `com.tunnelvisionlabs:antlr4:4.9.0` | 1,123,816 B | `c4634458bc4a9d5751979e93314df4991abf5fa061057c9263256e9503e1cc3b` |
| `me.sunlan:antlr4-runtime:4.13.2.24` | 901,630 B | `4bc5446be394440f0987479f39a245d7d209be36f7c0f6e35b3680882384bb74` |
| `me.sunlan:antlr4:4.13.2.24` | 1,491,677 B | `4fdddb199abbe8277dc428b740b91716cd750ef39510ed8c99a6f5feabb72d1d` |
| `me.sunlan:antlr4-annotations:4.13.2.24` | 10,858 B | `8a99de876f83c7c454ff922b561b75310517eb5291711d4fe8328b1292a19e89` |
| `me.sunlan:antlr4-maven-plugin:4.13.2.24` | 41,589 B | `025d1d52493e266bf8d351491dd3940773bd1a7aa510ff394d4c97203ffb2814` |
| `antlr4-4.13.2.24-complete.jar` *(classified CLI shaded)* | 2,853,678 B | `02fde669581713bc668f68a82b65b3a71a10bd077ccbb009d8ec6977a9dddfcb` |

### Exact Benchmark Inputs & Configuration

- **Primary Grammar (`Java8LR`):** [`antlr/grammars-v4` @ `cbfe705dea`](https://github.com/antlr/grammars-v4/tree/cbfe705dea/java/java) (`java/java/JavaLexer.g4`, `java/java/JavaParser.g4`), unmodified.
- **Secondary Grammar (`Java8Spec`):** [`antlr/grammars-v4` @ `ba8d2be620`](https://github.com/antlr/grammars-v4/tree/ba8d2be620/java/java8) (`java/java8/Java8Lexer.g4`, `java/java8/Java8Parser.g4`), unmodified.
- **Java 8 Source Corpus:** Ubuntu 24.04 package `openjdk-8-source` (`/usr/lib/jvm/java-8-openjdk-amd64/src.zip`, 17,690 `.java` files, 181.46 MiB; 17,689 files parsed after excluding `CompactSyntax.java` for JLS §3.3 pre-lex `\u005cn`).
- **Runtime JVM:** OpenJDK `1.8.0_514` (`build 25.514-b01`), flags `-Xms1g -Xmx2g -XX:+UseG1GC`.
- **Tool Benchmark JVMs:** OpenJDK `1.8.0_514` (`tvl:4.9.0`, `me.sunlan:4.13.2.24`) and OpenJDK `21.0.13.0.3` (`org.antlr:4.13.2`, `tvl:4.9.0`, `me.sunlan:4.13.2.24`), flag `-Xmx1g`, 5 rotated isolated JVMs per grammar.
