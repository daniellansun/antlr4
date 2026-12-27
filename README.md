# ANTLR 4 (Optimized Fork)

[![Java 8+](https://img.shields.io/badge/Java-8%2B-4c7e9f.svg)](https://openjdk.org/)
[![Maven Central](https://img.shields.io/maven-central/v/me.sunlan/antlr4.svg)](https://central.sonatype.com/artifact/me.sunlan/antlr4)
[![License: BSD-3-Clause](https://img.shields.io/badge/License-BSD--3--Clause-blue.svg)](LICENSE.txt)
[![Build & Test](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml/badge.svg?branch=opt)](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml?query=branch%3Aopt)
[![Codecov](https://codecov.io/gh/daniellansun/antlr4/branch/opt/graph/badge.svg)](https://codecov.io/gh/daniellansun/antlr4)

**ANTLR** (ANother Tool for Language Recognition) is a powerful parser generator for reading, processing, executing, or translating structured text or binary files. From a grammar, ANTLR generates a lexer and parser that build parse trees along with listener and visitor interfaces for walking them.

---

## About This Fork

This repository (`daniellansun/antlr4`, default branch `opt`, Maven group `me.sunlan`) is an actively maintained continuation and extension of the **optimized fork of ANTLR 4** originally created by Sam Harwell at Tunnel Vision Laboratories, LLC. Publishing **Java 8+** bytecode (classfile major `52`, verified on OpenJDK 8, OpenJDK 17, and OpenJDK 25), it is engineered for high-throughput, low-allocation, production-scale JVM recognizers—most notably Apache Groovy's Parrot parser.

### Why This Fork? (Three-Way Comparison vs. `org.antlr:4.13.2` & `com.tunnelvisionlabs:4.9.0`)

The scorecard below measures the published **`me.sunlan:4.13.2.24`** release (latest tag; branch `opt` is `4.13.2.25-SNAPSHOT`). Across 9 isolated-JVM, Latin-square OpenJDK 8 benchmarks parsing the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, 181.37 MiB) with identical unmodified upstream Java 8 grammars (`Java8LR` and JLS SE 8 `Java8Spec`, verified 100% SHA-256 bit-identical on token streams and parse trees), `me.sunlan:4.13.2.24` sweeps every single paired round against both `org.antlr:4.13.2` (official upstream) and `com.tunnelvisionlabs:4.9.0` (`tvl`, the original optimized fork):

| Dimension | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` (`tvl`) | **`me.sunlan:4.13.2.24`** |
| --- | --- | --- | --- |
| **9-Scenario Geomean Speed / Heap Alloc** | `1.00×` / `1.00×` (baseline) | `0.83×` / `1.31×` (+31.2%) | **`2.39×` / −78.5%** vs. `org.antlr` · **`2.87×` / −83.6%** vs. `tvl` (**`29/29` & `29/29` round sweep**; per-JVM `2.37×` / `2.90×`) |
| **Full JDK 8 Lexing (17,689 files, Warm)** | `3,940.9 ms` (`46.02 MiB/s`) / `2,017.0 MiB` | `4,669.6 ms` (`0.84×`) / `2,013.2 MiB` | **`2,015.4 ms` (`1.96×`, `90.00 MiB/s`) / `291.0 MiB` (−85.6%)**, `0.0 ms` median GC *(opt-in discard: `2.57×`, `118.42 MiB/s`)* |
| **Full JDK 8 Two-Stage Parse (17,689 files, Warm)** | `9,602.2 ms` / `4,912.9 MiB` · DFA `213.71 MiB` | `15,917.0 ms` (`0.60×`) / `8,623.6 MiB` · DFA `119.27 MiB` | **`6,738.3 ms` (`1.43×`) / `2,652.0 MiB` (−46.0%) · DFA `108.50 MiB` (−49.2%)** *(opt-in discard: `1.71×`, `32.30 MiB/s`)* |
| **Default `PredictionMode.LL` (`java/`, Warm)** | `9,002.5 ms` / `5,214.2 MiB` | `16,093.7 ms` (`0.56×`) / `10,028.6 MiB` | **`2,243.6 ms` (`4.01×` pooled / `4.21×` `M1` vs. `org.antlr`, `7.17×` vs. `tvl`) / `510.4 MiB` (−90.2%)** |
| **Parse + 100% `ParseTreeWalker` (`java/`, Warm)** | `2,349.8 ms` / `627.8 MiB` (recursive walker) | `3,523.3 ms` (`0.67×`) / `1,084.7 MiB` (iterative) | **`1,396.6 ms` (`1.68×`, `2.52×` vs. `tvl`) / `372.1 MiB` (−40.7%)**, hybrid depth-64 stack-safe |
| **Cold-Start Parse (`java/`, 0 Warmup)** | `5,872.8 ms` / `1,742.5 MiB` | `5,418.0 ms` (`1.08×`) / `1,851.1 MiB` | **`3,151.3 ms` (`1.86×`) / `429.4 MiB` (−75.4%)** |
| **Heavy-LL JLS `Java8Spec` (Warm / Cold)** | `3,472.1 ms` / `35,011.1 ms` | `1,147.9 ms` (`3.02×`) / `4,759.9 ms` (`7.36×`) | **`105.1 ms` (`33.03×`, −99.5% alloc) / `2,459.9 ms` (`14.23×`, −98.4% alloc)** |
| **Generated `JavaParser` LOC / Bytecode / `> 325 B`** | `10,268` / `36,992 B` / `36` methods | `10,023` / `36,869 B` / `36` methods | **`2,873` (−72.0%) / `20,474 B` (−44.7%) / `5` (−86.1%)** (`Java8Parser`: **−71.7% LOC / −37.6% bc**, `56 → 19`, `0` ATN split segments) |
| **Min JVM (Tool / Runtime) & Tool Classpath** | **Java 11** (`55`) / Java 8 (`52`) · `15.75 MiB` (compile-scope `icu4j:72.1`) | Java 6 (`50`) / Java 6 (`50`) · `1.91 MiB` (unmaintained since 2020) | **Java 8 (`52`) / Java 8 (`52`) · `2.71 MiB`** (5 JARs, `icu4j:77.1` `provided`; runtime `880.5 KiB`, `901,630 B`, `378` classes, **`0` HPPC/shaded deps**) |
| **Targets, Unicode, ATN & Ecosystem** | **10 bundled targets**, Unicode 15.0, ATN v4, `caseInsensitive`, Runtime JPMS, `:complete` JAR | 1 bundled target (Java + reflective `Target`), Unicode 9.0, ATN v3, `:complete` JAR | 1 bundled target (Java + JPMS **`TargetProvider` SPI**), **Unicode 16.0**, ATN v3, **JPMS on all 7 JAR modules** + local/CLI zero-ICU `:complete` JAR |

> **Full Evidence, Trade-Offs & `4.13.2.25-SNAPSHOT` Progress:** See [doc/antlr4-three-way-comparison.md](doc/antlr4-three-way-comparison.md) for the complete `4.13.2.24` three-way evaluation (including honest trade-offs on tag `4.13.2.24` such as runtime JAR size, Java-only bundled codegen, no `caseInsensitive` option on `4.13.2.24`, and ATN v3). Release history is in [doc/release-notes/](doc/release-notes/) (latest: [4.13.2.24](doc/release-notes/4.13.2.24.md)). For vertical cross-JDK (`8 / 17 / 25`) verification of `4.13.2.24` against `4.13.2.23` (`33 / 33` primary suite × JDK geometric-mean sweep), see [Wave 6 (`4.13.2.24` vs. `4.13.2.23`)](doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md).
>
> **New on `opt` (`4.13.2.25-SNAPSHOT`, atop tag `4.13.2.24`):**
> * **Upstream Java parity & CLI ergonomics:** Native Unicode 16.0 **`options { caseInsensitive = true; }`** (grammar-level, lexer-rule-level, and `-DcaseInsensitive=...`), zero-`javac` **`org.antlr.v4.gui.Interpreter`**, single-pass **`-split-parser`** (`<P>.java`, `<P>Contexts.java`, `<P>DFA.java`), compact binary **`unicodedata.bin`** (`2.51×–5.78×` faster cold lookup, `−87.6%` Unicode payload; `−33.9%` tool JAR pre-Swarm/Frontier, `−16.8%` net on `HEAD`), build-generated compile-time constant **`RuntimeMetaData.VERSION`**, zero-field `SemanticContext.NONE`, and `ParserRuleContext.addChild(TerminalNode)` parent linking.
> * **Swarm & 20/20 Frontier Automatic Optimization Wave (verified on OpenJDK 8 / 17 / 25):** Binary `PrecompiledSTGroup` + `FastObjectModelAdaptor` (`1.24×–1.31×` faster cold `Tool` vs. `4.13.2.24`) plus `DirectJavaCodeEmitter` (`+1.45×–1.60×` further modular-CP cold `Tool` speedup in the Swarm wave), `FlatLexerByteScanner` (`1.63×–1.81×` 8-bit CRLF lexing, `−43.7%` alloc), `SmallChildListWalker` (`1.18×–2.25×` `IterativeParseTreeWalker`), ATN-verified keyword factoring (`LexerKeywordTable`, `−41.6%` Java lexer DFA heap, `298 → 62` states), zero-copy fixed literals in `CommonToken.getText()` (`−33.5%` to `−35.1%` text alloc) + opt-in `TokenTextCache` (`−82.4%` to `−83.3%` alloc), `FlatParserDfaTable`, `LexerModeMinterms`, `FlatLexerHopcroftMinimizer`, `ContextFollowAnalyzer`, `PredicateCseSupport`, `ColdEdgeSingleFlight`, opt-in bounded DFA eviction (`ATN.setMaxDfaStates` / `DfaEvictionPolicy`), `Parser.parseTwoStage`, `SlidingWindowTokenStream`, `-perf-lint` (`GrammarPerfLinter`), `HugeRuleOutliner`, `CompactSwitchOptimizer`, `BoundedLL2Optimizer`, `LexerQuantifierSimplifier`, and opt-in **`-flat-cst`** 4-column SoA CST (`1.131× / 1.142× / 1.029×` parse-only, `−74.6%` parse alloc, `−57.1%` CST heap, `4.44× / 4.11× / 2.98×` cursor walk, `1.54× / 1.50× / 1.25×` parse+walk). See [4.13.2.25-SNAPSHOT vs. `4.13.2.24` (2026-12-25)](doc/perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [Swarm DirectJava & Runtime Wave (2026-12-25)](doc/perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), and [4.13.2.25-SNAPSHOT Frontier Wave (2026-12-26)](doc/perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md).

---

## Key Capabilities Beyond Reference ANTLR 4

### Grammar & Runtime Features

* **Native case-insensitive lexing (`@since 4.13.2.25`):** Grammar-level and lexer-rule-level `options { caseInsensitive = true; }` (plus CLI `-DcaseInsensitive=...`) powered by Unicode 16.0 `CaseInsensitiveRangeFolder` with Warnings `185` and `187` (rejected on pure `parser grammar`; see [doc/case-insensitive-lexing.md](doc/case-insensitive-lexing.md)).
* **Shared rule contexts (`baseContext`):** Multiple parser rules can share a single `ParserRuleContext` class via `options { baseContext=otherRule; }` without duplicating visitor or listener code.
* **Parse-tree-preserving left factoring (`@leftfactor`):** Opt-in `@leftfactor{ruleName}` factors a single common leading rule reference across alternatives while preserving valid-input parse-tree shapes (note: ANTLR 4 eliminates *direct* left recursion automatically; mutual/indirect left recursion remains rejected with `error(119)`).
* **Rule versioning (`@version` / `@RuleVersion`):** Compile-time (`RuleDependencyProcessor`) and runtime (`RuleDependencyChecker`) validation for listeners, visitors, and IDE integrations via `@RuleDependency` / `@RuleDependencies`.
* **Compile-time nullability validation (`me.sunlan:antlr4-annotations`):** `@NotNull` / `@Nullable` annotations validated during `javac` compilation by `NullUsageProcessor`.
* **Bare carriage-return (`\r`) line endings:** Standalone `\r` characters (including `\r` at EOF and `\r\r`) increment line numbers consistently while keeping `\r\n` as a single line break.
* **Pull-based DFA telemetry, bounded eviction & cold diagnostics:** Zero-parse-thread-overhead `ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()` (`@since 4.13.2.24`) returning immutable `DfaStats` / `DecisionDfaStats` snapshots; opt-in bounded DFA eviction via `ATN.setMaxDfaStates(int[, DfaEvictionPolicy])` (`@since 4.13.2.25`); `Parser.parseTwoStage(Supplier)` (`@since 4.13.2.25`); opt-in cold `LexerDiagnostics` (`@since 4.13.2.24`); and continuation/missing-separator diagnostics on `ResilientErrorStrategy`.
* **Additive `org.antlr:4.13.2` API bridge (`@since 4.13.2.24` / `4.13.2.25`):** Adds `RuntimeMetaData` (`VERSION` auto-generated from `${project.version}` as a compile-time constant since `4.13.2.25`), `CharStreams.fromPath(Path[, Charset])`, `CharStreams.fromStream(InputStream, Charset, long)`, `IterativeParseTreeWalker`, `Parser.getTokenStream()`/`setTokenStream(...)`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `ParserRuleContext.EMPTY` (plus fork helper `materializeAll()` and `addChild(TerminalNode)` parent linking since `4.13.2.25`), `VocabularyImpl.getLiteralNames()`/`getSymbolicNames()`/`getDisplayNames()`, `IntervalSet.get(int)`, `ParseTree.setParent(RuleContext)`, `Recognizer.getTokenFactory()`/`setTokenFactory(...)`, `Pair`, `Triple`, and zero-`javac` CLI `org.antlr.v4.gui.Interpreter` (`@since 4.13.2.25`) while preserving 100% `com.tunnelvisionlabs:4.9.0` compatibility.
* **Opt-in interactive debugging, flat CST, resilient recovery, and pure post-parse evaluation:**
  * `org.antlr.v4.gui.Interpreter` (`@since 4.13.2.25`) & `MSLLParserInterpreter` / `TestRig <CombinedGrammar.g4> <rule> -msll` — zero-`javac` single-stack and copy-free arena-backed multi-stack grammar interpreters with `ConflictDeathTrace` diagnostics.
  * Opt-in `-flat-cst` 4-column SoA CST (`FlatCst`, `FlatCstBuilder`, `FlatCstCursor`, `FlatNodeView`, `@since 4.13.2.25`) — data-oriented concrete syntax tree for statically verified pure grammars (`−74.6%` parse alloc, `−57.1%` CST heap, `2.98×–4.44×` cursor walk).
  * `ResilientErrorStrategy` (backed by `StructuralTokens`) — opt-in cascade-reducing recovery with opener-stack delimiter scoping, continuation-token diagnostics, and ATN-inferred missing-separator detection, leaving `DefaultErrorStrategy` unchanged as the default.
  * `PureSemanticSpec<V>` — opt-in bottom-up post-parse semantic evaluation for `ParserInterpreter.parseAndEvaluate` and `MSLLParserInterpreter.parseAndEvaluate`.

### Runtime Performance & Memory Architecture

* **Zero-copy strings, register-resident lexing, keyword factoring & flat byte/string DFA:** `CharStreams.fromString` wraps BMP strings in zero-copy `CodePointStringCharStream` (`fromStringCompact` on JDK 9+ Compact Strings JVMs; `fromStringJdk8Latin1Fast` SIMD Latin-1 + `fromStringJdk8Scan` on JDK 8), paired with `CodePointLexerRunner`, `CodePointFrontierScanner`, unified CRLF/CR-aware `scanLeadingMask` / `skipLeadingMask`, atomic `DFAState.AsciiSelfLoopSnapshot` tight loops (skipping volatile loads on `FLAG_STATIC_ACYCLIC` states), lock-free `LexerPredEdgeTable` caching, quiescence-gated **`FlatLexerTable`** + **`FlatLexerByteScanner`** (8-bit `byte[]` flat lexing, `1.63×–1.81×` CRLF, `−43.7%` alloc) + runtime Hopcroft minimization (`FlatLexerHopcroftMinimizer`, `> 128` non-terminals), ATN-verified keyword factoring (`LexerKeywordAnalyzer` / `LexerKeywordTable` / `DFAState.FLAG_KEYWORD_CHECK`, `−41.6%` Java lexer DFA heap), and lazy Unicode minterm partitioning (`LexerModeMinterms` / `LexerMintermEdgeCache`).
* **Compact chunked token streams & zero-copy token text:** Dual-mode **256-slot** `TokenList` aligned 1:1 with lazily allocated **256-slot** packed SoA metadata pages (compact **8 B/token** 1-`long` pages widening transparently to 16 B/token), split `TokenStreamCursor` + `CommonTokenStreamCursor` + `CodePointTokenBatcher`, `4,096`-token aligned `BufferedTokenStream.fill()` blocks, opt-in `CommonTokenStream.setDiscardOffChannelTokens(true)`, fixed-GC-pin `UnbufferedTokenStream` + opt-in **`SlidingWindowTokenStream`** (`@since 4.13.2.25`), and ATN-proved zero-copy fixed literals in `CommonToken.getText()` (`FixedLiteralAnalyzer`, `44 B` C2-inlined fast path) + opt-in **`TokenTextCache`** (`@since 4.13.2.25`).
* **Low-overhead monomorphic inline & lazy parse trees:** Monomorphic **32-byte `SmallChildList`** holds up to **3 children inline** (`INITIAL_TAIL_CAPACITY = 6`, 40-byte tail array holding up to 8 children), performs in-place lazy `TerminalNodeImpl` materialization via nullable `owner`, and outlines cold tail/insert growth to `SmallChildListOps`; paired with depth-64 hybrid recursive/iterative `ParseTreeWalker.DEFAULT`, `SmallChildListWalker`, and `IterativeParseTreeWalker` (`@since 4.13.2.24`), plus opt-in `-flat-cst` (`FlatCst`).
* **Lock-free prediction, shadow/flat parser DFA & verified closure engines:** Lazy `AtnOptRegistry` on `ATN`, volatile-snapshot `ATN.Ll1Table` (`MAX_LL1_DENSE_ALT = 0xFC`, internal `0xFD` `ContextFollowAnalyzer` 1-hop context-aware LL(1), internal `0xFE` precedence routing) and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`), cursorless warm SLL prediction (`execDFASllWarm`), quiescence-gated COW **`FlatParserDfaTable`**, bounded **`ShadowFullDFA`** (`ATN.shadowFullDfas`, capped at `512` states/decision, paired with `ParserATNSimulator.completeAccept` short-circuiting and `DFAState.FLAG_LOCAL_EXACT_CONFLICT`), SLL-only `ColdEdgeSingleFlight` (`8 µs` read-only spin, `>= 64`-config gate), nullable `DFAState.fastEdges` (`34 B` `getTarget(int)`), tail-call elimination, 24-byte `ATNConfig` subclass factoring, unified `EpsilonClosure` / `BfsClosureWorklist` / `ReachComputation` / 3-pass O(n) zero-sort `ConflictDetector`, linear O(D) deep-nesting closure scaling (`ZeroTokenCycleAnalyzer`, `FreshReturnTracker`, O(D) bottom-up `computeStartState`), Loom-aware `ThreadScratchPool`, linearizable `MOVED`-sentinel `ConcurrentContextInterner`, monomorphic `PredictionContextCache`, and 100% pure-Java `OpenTableBase` primitive tables (**zero** HPPC or shaded third-party classes in source or runtime JAR).

### Static Analysis & Java Code Generation

* **HotSpot C2-tuned Java code generation (`JavaOutputModelOptimizer` + companions):** **`27` opt-in `Target.supports*` switches** on `4.13.2.25-SNAPSHOT` (`22` on tag `4.13.2.24`; all defaulting to `false` on `Target`) emit compact `<= 35 B` `Parser` hooks (`_enter`, `_enter1`, `_enterRecAlt`, `_syncPredict`, `_consumeVerified`, `_syncLa`, `_laAt`, `_inMask`, `_matchOpt`, `_matchStarPredict`, `_setRecStop`, `_canDirectPrecSwitch`), deferred labeled-alternative context allocation, compact metadata tables, exact 65,535-byte Modified-UTF-8 ATN segments, flat `switch` (`tableswitch`) `action()`/`sempred()` dispatch (`JavaFlatDispatchOptimizer`), direct inline precedence checks, fast left-recursive rules, direct precedence operator switches, compact listener/visitor/control-flow formatting (`getCompactLineWidth() = 220`), plus `@since 4.13.2.25`: single-pass **`-split-parser`** (`supportsSplitParser`), **`HugeRuleOutliner`** (`supportsHugeRuleOutlining`, `8,000 B` `DontCompileHugeMethods` cliff guarding), **`CompactSwitchOptimizer`** (`supportsCompactSwitchLowering`), opt-in **`BoundedLL2Optimizer`** (`supportsBoundedLL2Dispatch`, `false` by default in `JavaTarget`), and opt-in **`-flat-cst`** (`supportsFlatCst`)—cutting generated Java `.java` LOC by **−71.7% to −93.3%** and parser bytecode by **−37.6% to −44.7%** vs. `org.antlr:4.13.2`.
* **Fast cold Tool startup, direct emission & binary resources:** Binary **`PrecompiledSTGroup`** (`ST4B` v1 `.stg.bin` templates loaded with `0` ST4 parser classes) + `FastObjectModelAdaptor` + compact binary **`unicodedata.bin`** + `FrontCodedAsciiTable` (`2.51×–5.78×` faster cold Unicode lookup, `−87.6%` compressed Unicode payload, `−16.8%` net tool JAR vs. `4.13.2.24` after Swarm/Frontier additions, and **`1.24×–1.31×`** faster cold `Tool` vs. `4.13.2.24`), compounded by **`DirectJavaCodeEmitter`** (**`+1.45×–1.60×`** additional modular-CP cold `Tool` speedup in the Swarm wave across OpenJDK 8, 17, and 25), zero non-GUI `CONSTANT_InvokeDynamic` lambdas in `tool` / `ATNSerializer`, slice-writing `FastAutoIndentWriter`, `ATNSerializationCache`, lazy `LoggerHolder`, and JPMS-safe `TargetProvider` SPI (`JavaTargetProvider`).
* **ALL(\*)-sound lookahead, predicate CSE & static `-perf-lint`:** EBNF exit LL(1) recovery, exact unpredicated shadowing, post-diagnostic `LexerQuantifierSimplifier`, intra-rule `PredicatePurityAnalyzer` **Warning `206`**, Java-only **Warning `207`**, `caseInsensitive` Warnings `185` & `187`, opt-in **`-perf-lint`** (`GrammarPerfLinter` + `RuleBytecodeEstimator` + minterm-DFA `LexerRuleShadowingAnalyzer`, emitting `PL101`–`PL105`, `PL201`–`PL204`, and `PL301`–`PL304` advisories without failing `-Werror`), and shared runtime+tool symbolic `PredicateAllowListMatcher` + `PredicateCseSupport` + mixed-precedence `PredDecisionTree` + `SemanticContext` lattice absorption.

For the full technical deep dive, see [doc/optimized-fork.md](doc/optimized-fork.md) and the [Three-Way Distribution Comparison (`me.sunlan:4.13.2.24` vs. `com.tunnelvisionlabs:4.9.0` vs. `org.antlr:4.13.2`)](doc/antlr4-three-way-comparison.md). Vertical release notes, architectural blueprints, archived research papers, code reviews, performance reports, and engineering retrospectives live under [doc/release-notes/](doc/release-notes/), [doc/opt-plans/](doc/opt-plans/), [doc/papers/](doc/papers/), [doc/code-reviews/](doc/code-reviews/), [doc/perf-reports/](doc/perf-reports/), and [doc/lessons-learned/](doc/lessons-learned/).

---

## Maven Artifacts and Quick Start

> **Migration guide:**
> * **From `com.tunnelvisionlabs:4.9.0` (on Java 8+):** Near drop-in upgrade. `me.sunlan:4.13.2.24` is a **100% strict public-type superset** (`193 → 208` public top-level runtime types on `4.13.2.24`, `219` on `4.13.2.25-SNAPSHOT`, `0` removed; `0` missing ABI members). Switch `groupId` to `me.sunlan` and regenerate parsers to unlock all Java codegen passes (`22` on tag `4.13.2.24`; `27` opt-in `Target.supports*` flags on `4.13.2.25-SNAPSHOT`).
> * **From `org.antlr:4.13.2`:** `me.sunlan:4.13.2.24` bridges almost all mechanical API differences (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—leaving `LexerATNConfig` as the sole absent top-level upstream type; full catalog in [doc/optimized-fork.md](doc/optimized-fork.md#api-compatibility-and-subclass-contracts)), and `4.13.2.25-SNAPSHOT` adds native `options { caseInsensitive = true; }` and `org.antlr.v4.gui.Interpreter`. Remaining compile-time-checked structural differences are inherited from the `tunnelvisionlabs` lineage: generic `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`, ATN v3, and Java-only bundled codegen (plus no `caseInsensitive` on tag `4.13.2.24`). See the complete [Migration Friction Matrix](doc/antlr4-three-way-comparison.md#52-migration-friction-matrix).

Published modular releases are available on Maven Central under group ID `me.sunlan` (Java 8+ bytecode; latest tag **`4.13.2.24`**; branch `opt` is **`4.13.2.25-SNAPSHOT`**):

| Artifact | Purpose |
| --- | --- |
| `me.sunlan:antlr4-runtime` | Pure-Java, zero-dependency runtime library (`880.5 KiB` / `901,630 B` / `378` classes on `4.13.2.24`; `1,143.4 KiB` / `1,170,887 B` / `465` classes on `4.13.2.25-SNAPSHOT`; `0` HPPC/shaded classes; `Automatic-Module-Name: org.antlr.antlr4.runtime`). |
| `me.sunlan:antlr4` | ANTLR 4 tool (grammar compiler, `TestRig`, `Interpreter` `@since 4.13.2.25`, Unicode 16.0 via build-time `icu4j:77.1`, and `JavaTarget` code generator; `1,456.7 KiB` on `4.13.2.24`, `1,212.2 KiB` / `1,241,281 B` on `4.13.2.25-SNAPSHOT` with binary `unicodedata.bin`; `Automatic-Module-Name: org.antlr.antlr4`). Maven Central publishes modular JARs only; local builds also assemble the standalone zero-ICU CLI shaded artifact `antlr4-<version>-complete.jar` (`2.74 MiB` / `2,874,296 B` on `4.13.2.25-SNAPSHOT`, `Automatic-Module-Name: org.antlr.antlr4.complete`). |
| `me.sunlan:antlr4-maven-plugin` | Parallel-safe (`threadSafe = true`) Maven plugin with SHA-256 plain-UTF-8 `dependencies.properties` v2 incremental cache and `splitParser` (`@since 4.13.2.25`) (`Automatic-Module-Name: org.antlr.antlr4.maven.plugin`). |
| `me.sunlan:antlr4-annotations` | `@NotNull` / `@Nullable` annotations and `NullUsageProcessor` compile-time validator (`<optional>true</optional>`, `Automatic-Module-Name: org.antlr.antlr4.annotations`). |

Check the Maven Central badge above or [GitHub Releases](https://github.com/daniellansun/antlr4/releases) for the latest version.

### Maven

```xml
<properties>
    <antlr4.version>4.13.2.24</antlr4.version>
</properties>

<dependencies>
    <dependency>
        <groupId>me.sunlan</groupId>
        <artifactId>antlr4-runtime</artifactId>
        <version>${antlr4.version}</version>
    </dependency>
</dependencies>

<build>
    <plugins>
        <plugin>
            <groupId>me.sunlan</groupId>
            <artifactId>antlr4-maven-plugin</artifactId>
            <version>${antlr4.version}</version>
            <executions>
                <execution>
                    <goals>
                        <goal>antlr4</goal>
                    </goals>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

### Gradle

```groovy
plugins {
    id 'java'
    id 'antlr'
}

repositories {
    mavenCentral()
}

dependencies {
    antlr "me.sunlan:antlr4:4.13.2.24"
    implementation "me.sunlan:antlr4-runtime:4.13.2.24"
}

// Recommended: prevent Gradle's `antlr` plugin from adding the tool JAR to your compile/runtime classpath
configurations.matching { it.name in ['api', 'implementation'] }.configureEach {
    extendsFrom = extendsFrom.findAll { it.name != 'antlr' }
}
```

### Quick Interactive Grammar Testing (`TestRig -msll`)

Test a combined `.g4` grammar directly (or a standalone lexer `.g4` grammar with start rule `tokens`)—without running `antlr4` codegen or `javac`—using the opt-in MSLL interpreter mode (with `me.sunlan:antlr4:4.13.2.24` and its Maven dependencies on your classpath; see [doc/getting-started.md](doc/getting-started.md) and [doc/interpreters.md](doc/interpreters.md#msllparserinterpreter-and-testrig--msll)):

```bash
java -cp "$ANTLR4_CP" \
  org.antlr.v4.gui.TestRig MyGrammar.g4 startRule -msll -tree -diagnostics input.txt
```

---

## Repository Modules

This repository ships the optimized **Java** runtime and code-generation target (see [doc/targets.md](doc/targets.md) for separate external C# and TypeScript repositories and pluggable target support):

* `runtime/Java` (`me.sunlan:antlr4-runtime`) — Pure-Java optimized Java 8 runtime (`0` HPPC or external runtime dependencies).
* `runtime/JavaAnnotations` (`me.sunlan:antlr4-annotations`) — Nullability annotations and `NullUsageProcessor`
* `tool` (`me.sunlan:antlr4`) — Grammar analysis pipeline, `TestRig`, and Java target code generator
* `antlr4-maven-plugin` (`me.sunlan:antlr4-maven-plugin`) — Maven build plugin
* `antlr4-testgen-maven-plugin` — Internal plugin generating Java runtime JUnit tests from `.stg` templates
* `runtime-testsuite` — Language-agnostic `.stg` runtime test templates and `TestGenerator`
* `perf-testsuite` — Serial/parallel Groovy & Java correctness checks and JMH `1.37` microbenchmarks (`-Pjmh`)

---

## Building and Testing from Source

**Prerequisites:** **JDK 8** and Maven 3.9 or newer (`maven-surefire-plugin` 3.7.0 refuses Maven 3.8 and older; CI uses Maven 3.9.16) to build and run this repository's Maven reactor (`BaseTest` compiles generated test recognizers with `-source 1.6 -target 1.6`, which JDK 12+ rejects; published JARs run on **Java 8+**, verified on OpenJDK 8, OpenJDK 17, and OpenJDK 25). Setting `MAVEN_OPTS="-Xmx1g"` is recommended. During `verify`/`install`, `runtime/Java`'s `verify-runtime-jar` gate (pure Ant) requires `Automatic-Module-Name: org.antlr.antlr4.runtime` and fails if the runtime JAR contains any `com/carrotsearch/**`, `org/antlr/v4/runtime/shaded/**`, or `it/unimi/dsi/fastutil/**` entry.

### Install to Local Maven Repository

Unsigned local installs must pass `-Dgpg.skip=true` (the root POM binds `maven-gpg-plugin` to `verify` for Maven Central releases). When building a version that does not yet exist in `~/.m2/repository/me/sunlan/`, bootstrap the parent POM and internal plugins first:

```bash
export MAVEN_OPTS="-Xmx1g"
mvn install -N -Dgpg.skip=true
mvn clean install -pl runtime-testsuite,antlr4-testgen-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl runtime/JavaAnnotations,runtime/Java,tool,antlr4-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl perf-testsuite -DskipTests -Dgpg.skip=true
```

Once a version's internal plugins are installed locally, a single reactor build works directly:

```bash
mvn clean install -DskipTests -Dgpg.skip=true
```

### Run Unit Tests & Benchmarks

Run the convenience script `./test.sh`, or match CI (`.github/workflows/build-test.yml`) with headless mode, `-ea` assertions, and JaCoCo coverage:

```bash
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test \
  -DENABLE_JACOCO=true \
  -Dantlr.testinprocess=true \
  -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=
```

After installing artifacts locally (bootstrap above), build and run the JMH `1.37` microbenchmark suite (`RuntimeHotPathJmhBenchmark`, runnable on OpenJDK 8, 17, or 25):

```bash
mvn -pl perf-testsuite -am package -DskipTests -Pjmh
java -Xms1g -Xmx2g -XX:+UseG1GC -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark -prof gc
```

---

## Documentation and Resources

* **Optimized Fork Reference & Reports**
  * [Three-Way Distribution Comparison (`me.sunlan:4.13.2.24` vs. `com.tunnelvisionlabs:4.9.0` vs. `org.antlr:4.13.2`)](doc/antlr4-three-way-comparison.md)
  * [Optimized fork technical reference](doc/optimized-fork.md)
  * [Release notes (GitHub)](https://github.com/daniellansun/antlr4/releases) & [local release notes](doc/release-notes/) (latest tag: [4.13.2.24](doc/release-notes/4.13.2.24.md))
  * [Optimization plans and architectural blueprint](doc/opt-plans/)
  * [Reference ALL(\*) research papers](doc/papers/)
  * [Structural code reviews](doc/code-reviews/), [Lessons learned](doc/lessons-learned/), & [Performance verification reports](doc/perf-reports/) (latest cross-JDK reports: [`4.13.2.25-SNAPSHOT` Frontier Wave (JDK 8/17/25)](doc/perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Swarm DirectJava & Runtime Wave (JDK 8/17/25)](doc/perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [`4.13.2.25-SNAPSHOT` vs. `4.13.2.24` (JDK 8/17/25)](doc/perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), and [`4.13.2.24` Wave 6 vs. `4.13.2.23` (JDK 8/17/25)](doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md))
* **ANTLR 4 User & Contributor Guides**
  * [Documentation index](doc/index.md)
  * [Getting started with ANTLR 4](doc/getting-started.md)
  * [Java target & Maven/Gradle guide](doc/java-target.md) & [IDEs and build systems](doc/IDEs.md)
  * [Parser and lexer interpreters (including MSLL)](doc/interpreters.md)
  * [Runtime libraries and targets](doc/targets.md) & [Creating a language target](doc/creating-a-language-target.md)
  * [FAQ](doc/faq/index.md) & [ANTLR 3 to 4 migration guide](doc/faq/general.md#what-is-the-difference-between-antlr-3-and-4)
  * [Building ANTLR](doc/building-antlr.md), [Project testing](doc/antlr-project-testing.md), and [Releasing ANTLR](doc/releasing-antlr.md)
* **External Ecosystem**
  * [Official ANTLR website](https://www.antlr.org/)
  * [Fork Runtime Javadoc (`me.sunlan:antlr4-runtime` on javadoc.io)](https://javadoc.io/doc/me.sunlan/antlr4-runtime) & [Reference Upstream (`org.antlr`) Java API documentation](https://www.antlr.org/api/Java/index.html) *(note: upstream signatures differ from `me.sunlan`; see [Migration Friction Matrix](doc/antlr4-three-way-comparison.md#52-migration-friction-matrix))*
  * [Reference (upstream) ANTLR 4 repository](https://github.com/antlr/antlr4)
  * [Grammar collection (`antlr/grammars-v4`)](https://github.com/antlr/grammars-v4)
  * [ANTLR 3](https://www.antlr3.org/)

## The Definitive ANTLR 4 Reference

For a thorough introduction to building parsers, listeners, visitors, and language tools with ANTLR 4, see [*The Definitive ANTLR 4 Reference*](https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/) by Terence Parr, along with its [companion book source code](https://pragprog.com/titles/tpantlr2/source_code).

## Authors, Maintainers, and Major Contributors

* [Terence Parr](https://www.cs.usfca.edu/~parrt/) — ANTLR project lead (University of San Francisco)
* [Sam Harwell](https://tunnelvisionlabs.com/) — ANTLR 4 tool co-author and creator of the optimized fork (along with the optimized Java, C#, and TypeScript targets)
* [Daniel Sun](https://sunlan.me) — Maintainer and lead developer of the `me.sunlan` optimized fork continuation (`daniellansun/antlr4`)
* Burt Harris — Co-author of the optimized TypeScript target
* [Ben Hamilton](https://github.com/bhamiltoncx) — Full Unicode support

## License

ANTLR 4 is licensed under the BSD-3-Clause license. See [LICENSE.txt](LICENSE.txt) for details.
