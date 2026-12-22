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

The scorecard below is the published `me.sunlan:4.13.2.22` measurement. The latest tag is **`4.13.2.23`**. This `opt` branch builds **`4.13.2.24-SNAPSHOT`**. Across 9 isolated-JVM, Latin-square OpenJDK 8 benchmarks parsing the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, 181.37 MiB) with identical unmodified upstream Java 8 grammars (`Java8LR` and JLS SE 8 `Java8Spec`, verified 100% SHA-256 bit-identical on token streams and parse trees), `me.sunlan:4.13.2.22` outperforms both `org.antlr:4.13.2` (official upstream) and `com.tunnelvisionlabs:4.9.0` (`tvl`, the original optimized fork):

| Dimension | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` (`tvl`) | **`me.sunlan:4.13.2.22`** |
| --- | --- | --- | --- |
| **9-Scenario Geomean Speed / Heap Alloc** | `1.00×` / `1.00×` (baseline) | `0.91×` / `1.31×` (+31.2%) | **`1.97×` / −70.1%** vs. `org.antlr` · **`2.17×` / −77.2%** vs. `tvl` (`28/29` & `29/29` round wins; per-JVM `1.92×` / `2.09×`) |
| **Full JDK 8 Lexing (17,689 files, Warm)** | `3,779.9 ms` (`47.98 MiB/s`) / `2,015.5 MiB` | `4,645.2 ms` (`0.81×`) / `2,012.8 MiB` | **`2,536.6 ms` (`1.49×`, `71.50 MiB/s`) / `443.3 MiB` (−78.0%)**, `0.0 ms` median GC |
| **Full JDK 8 Two-Stage Parse (17,689 files, Warm)** | `10,778.6 ms` / `4,912.2 MiB` · DFA `213.56 MiB` | `17,913.1 ms` (`0.60×`) / `8,622.9 MiB` · DFA `119.13 MiB` | **`6,826.4 ms` (`1.58×`) / `2,691.3 MiB` (−45.2%) · DFA `108.51 MiB` (−49.2%)** *(opt-in `discardOffChannel`: `1.75×`)* |
| **Default `PredictionMode.LL` (`java/`, Warm)** | `10,935.6 ms` / `5,214.1 MiB` | `16,795.8 ms` (`0.65×`) / `10,030.9 MiB` | **`4,709.5 ms` (`2.32×` pooled / `1.78×` steady-state pass vs. `org.antlr`, `3.57×` vs. `tvl`) / `843.3 MiB` (−83.8%)** |
| **Parse + 100% `ParseTreeWalker` (`java/`, Warm)** | `2,261.7 ms` / `627.7 MiB` (recursive walker) | `3,319.2 ms` (`0.68×`) / `1,084.7 MiB` (iterative) | **`2,047.1 ms` (`1.10×`, `1.62×` vs. `tvl`) / `377.2 MiB` (−39.9%)**, stack-safe iterative |
| **Cold-Start Parse (`java/`, 0 Warmup)** | `5,988.1 ms` / `1,740.3 MiB` | `5,575.4 ms` (`1.07×`) / `1,847.6 MiB` | **`3,037.9 ms` (`1.97×`) / `430.3 MiB` (−75.3%)** |
| **Heavy-LL JLS `Java8Spec` (Warm / Cold)** | `5,075.9 ms` / `50,352.7 ms` | `1,347.5 ms` (`3.77×`) / `6,506.0 ms` (`7.74×`) | **`611.0 ms` (`8.31×`, −96.2% alloc) / `3,735.7 ms` (`13.48×`, −98.1% alloc)** |
| **Generated `JavaParser` Bytecode / `> 325 B` Methods** | `36,992 B` / `36` methods | `36,869 B` / `36` methods | **`20,749 B` (−43.9%) / `5` methods (−86.1%)** (`Java8Parser`: **−36.8%**, `56 → 21`, `0` ATN split segments) |
| **Min JVM (Tool / Runtime) & Tool Classpath** | **Java 11** (`55`) / Java 8 (`52`) · `15.75 MiB` (compile-scope `icu4j:72.1`) | Java 6 (`50`) / Java 6 (`50`) · `1.91 MiB` (unmaintained since 2020) | **Java 8 (`52`) / Java 8 (`52`) · `2.54 MiB`** (`icu4j:58.3` `provided`; runtime `827.8 KiB` with `0` HPPC API leaks) |
| **Targets, Unicode, ATN & Ecosystem** | **10 bundled targets**, Unicode 15.0, ATN v4, `caseInsensitive`, JPMS `Automatic-Module-Name`, `:complete` JAR | 1 bundled target (Java + pluggable `Target`), Unicode 9.0, ATN v3, `:complete` JAR | 1 bundled target (Java + pluggable `Target`), Unicode 9.0, ATN v3, modular JARs only |

That last cell describes **`4.13.2.22`**. Release **`4.13.2.23`** adds JPMS `Automatic-Module-Name` on all seven published JARs and removes the quadratic deep-nesting closure (`GROOVY-12898`). It still shades minimized HPPC inside the runtime JAR, and its tool `complete` classifier is built only under the inactive `sonatype-oss-release` profile. **`4.13.2.24-SNAPSHOT`** keeps the JPMS names, eliminates all HPPC classes from `antlr4-runtime` (`880.5 KiB`, `901,667 B`, `378` classes, `0` external dependencies), attaches the zero-ICU executable `antlr4-<version>-complete.jar` (`2.72 MiB`, `2,853,749 B`) on every tool `package`, generates **Unicode 16.0** property tables from `icu4j:77.1` (`<scope>provided</scope>`), expands opt-in Java codegen to **22** passes (`−54.9%` to `−61.4%` generated `.java` LOC vs. `4.13.2.23`), adds the additive `org.antlr:4.13.2` API bridge and pull-based DFA telemetry (`ATN.getDfaStats()`), and beats `4.13.2.23` across **`33 / 33`** primary suite × JDK geometric means on OpenJDK 8, 17, and 25 (`1.43×–1.83×` Groovy, `1.11×–1.38×` `RealCorpusBench` Java corpus, `1.15×–1.19×` JMH, `1.06×–1.14×` geomean across the `24/24` cold Tool sweep).

> **Full Evidence & Trade-Offs:** See [doc/antlr4-three-way-comparison.md](doc/antlr4-three-way-comparison.md) for the `4.13.2.22` three-way scorecard. Release history is in [doc/release-notes/](doc/release-notes/) (latest: [4.13.2.23](doc/release-notes/4.13.2.23.md)). The cross-JDK (`8 / 17 / 25`) Wave 6 verification report for `4.13.2.24-SNAPSHOT` against `4.13.2.23` is [doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md](doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md).

---

## Key Capabilities Beyond Reference ANTLR 4

### Grammar & Runtime Features

* **Shared rule contexts (`baseContext`):** Multiple parser rules can share a single `ParserRuleContext` class via `options { baseContext=otherRule; }` without duplicating visitor or listener code.
* **Parse-tree-preserving left factoring (`@leftfactor`):** Opt-in `@leftfactor{ruleName}` factors a single common leading rule reference across alternatives while preserving valid-input parse-tree shapes (note: ANTLR 4 eliminates *direct* left recursion automatically; mutual/indirect left recursion remains rejected with `error(119)`).
* **Rule versioning (`@version` / `@RuleVersion`):** Compile-time (`RuleDependencyProcessor`) and runtime (`RuleDependencyChecker`) validation for listeners, visitors, and IDE integrations via `@RuleDependency` / `@RuleDependencies`.
* **Compile-time nullability validation (`me.sunlan:antlr4-annotations`):** `@NotNull` / `@Nullable` annotations validated during `javac` compilation by `NullUsageProcessor`.
* **Bare carriage-return (`\r`) line endings:** Standalone `\r` characters (including `\r` at EOF and `\r\r`) increment line numbers consistently while keeping `\r\n` as a single line break.
* **Pull-based DFA telemetry & cold diagnostics (`@since 4.13.2.24`):** Zero-parse-thread-overhead `ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()` returning immutable `DfaStats` and per-decision `DecisionDfaStats` snapshots; plus opt-in cold `LexerDiagnostics` (`formatLexerError`, `escapeCodePoint`, `escapeText`, `getSourceLine`, `formatSourceCaret`) and continuation/missing-separator diagnostics on `ResilientErrorStrategy`.
* **Additive `org.antlr:4.13.2` API bridge (`@since 4.13.2.24`):** Adds `RuntimeMetaData`, `CharStreams.fromPath(Path[, Charset])`, `CharStreams.fromStream(InputStream, Charset, long)`, `IterativeParseTreeWalker`, `Parser.getTokenStream()`/`setTokenStream(...)`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `ParserRuleContext.EMPTY`/`materializeAll()`, `VocabularyImpl.getLiteralNames()`/`getSymbolicNames()`/`getDisplayNames()`, `IntervalSet.get(int)`, `ParseTree.setParent(RuleContext)`, `Recognizer.getTokenFactory()`/`setTokenFactory(...)`, `Pair`, and `Triple` while preserving 100% `com.tunnelvisionlabs:4.9.0` compatibility.
* **Opt-in interactive debugging, resilient recovery, and pure post-parse evaluation:**
  * `MSLLParserInterpreter` & `TestRig <CombinedGrammar.g4> <rule> -msll` — copy-free arena-backed multi-stack interpreter for exploring ambiguities and `ConflictDeathTrace` diagnostics directly on combined `.g4` grammars without running `javac`.
  * `ResilientErrorStrategy` (backed by `StructuralTokens`) — opt-in cascade-reducing recovery with opener-stack delimiter scoping, continuation-token diagnostics, and ATN-inferred missing-separator detection, leaving `DefaultErrorStrategy` unchanged as the default.
  * `PureSemanticSpec<V>` — opt-in bottom-up post-parse semantic evaluation for `ParserInterpreter.parseAndEvaluate` and `MSLLParserInterpreter.parseAndEvaluate`.

### Runtime Performance & Memory Architecture

* **Zero-copy strings, register-resident lexing & quiescence-gated flat DFA:** `CharStreams.fromString` wraps BMP strings in zero-copy `CodePointStringCharStream` (`fromStringCompact` on JDK 9+ Compact Strings JVMs; reverse 8-char 2-accumulator `fromStringJdk8Scan` on JDK 8), paired with `CodePointLexerRunner`, unified CRLF-aware `scanLeadingMask` / `skipLeadingMask`, atomic `DFAState.AsciiSelfLoopSnapshot` tight loops (skipping volatile loads on `FLAG_STATIC_ACYCLIC` states proved by `LexerStaticFastPathAnalyzer` + `LexerAcyclicRuleAnalyzer`), in-place `-> skip` fusion, lock-free `LexerPredEdgeTable` caching for predicated ASCII transitions, and (`4.13.2.24-SNAPSHOT`) quiescence-gated, deeply immutable **`FlatLexerTable`** (`88 B` COOPS / `120 B` Non-COOPS via packed `byte tableFlags` + `byte classShift` + branchless `short fastModes`, hoisted 3-way page dispatch, and direct `CHUNK_EMIT_HIDDEN` emission) managed by `FlatLexerState` and compiled by `FlatLexerTableBuilder` with direct `ClassValue` subclass gating (zero `ClassLoader` retention).
* **Compact chunked token streams:** Dual-mode **256-slot** `TokenList` aligned 1:1 with lazily allocated **256-slot** packed Structure-of-Arrays (SoA) metadata pages (compact **8 B/token** 1-`long` pages widening transparently to 16 B/token, zero delta arrays on pure-packed identity chunks, bounded `MAX_REUSABLE_PACKED_DIR = 16` page reuse, zero packed metadata on `-> skip` streams, cold helpers in `TokenListSupport`), split `TokenStreamCursor` + `CommonTokenStreamCursor` + `CodePointTokenBatcher`, `4,096`-token aligned `BufferedTokenStream.fill()` blocks, and opt-in `CommonTokenStream.setDiscardOffChannelTokens(true)`.
* **Low-overhead monomorphic inline & lazy parse trees:** On `4.13.2.24-SNAPSHOT`, monomorphic **32-byte `SmallChildList`** (superseding `4.13.2.23`'s separate 24 B `SmallChildList` + 32 B `LazyTerminalChildList`) holds up to **3 children inline** with zero backing array allocation, performs in-place lazy `TerminalNodeImpl` materialization via nullable `owner`, and outlines cold tail/insert growth to `SmallChildListOps`; paired with depth-64 hybrid recursive/iterative `ParseTreeWalker.DEFAULT` (`IterativeParseTreeWalker` `@since 4.13.2.24`).
* **Lock-free prediction, shadow full-context DFA & verified closure engines:** Volatile-snapshot `ATN.Ll1Table` (`MAX_LL1_DENSE_ALT = 0xFD`, internal `0xFE` precedence routing) and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`), cursorless warm SLL prediction (`execDFASllWarm`), bounded **`ShadowFullDFA`** (`ATN.shadowFullDfas`, capped at `512` states/decision, automatic on `PredictionMode.LL` in `4.13.2.24-SNAPSHOT`, leaving public `DFA.s0full` and `dumpDFA()` untouched) alongside opt-in unbounded `enable_global_context_dfa`, nullable `DFAState.fastEdges` with `34 B` `getTarget(int)` and 2-level `<= 35 B` sparse chain, tail-call elimination, 24-byte `ATNConfig` subclass factoring, unified `EpsilonClosure` / `BfsClosureWorklist` / `ReachComputation` / 3-pass O(n) zero-sort `ConflictDetector`, linear O(D) deep-nesting closure scaling (`ZeroTokenCycleAnalyzer`, wave-bounded `FreshReturnTracker`, and O(D) bottom-up `computeStartState`), Loom-aware `ThreadScratchPool` (`VirtualThreadDetector` + `SoftReference`-backed `ThreadLocal<Object[]>`), grammar-adaptive `ConcurrentContextInterner` (`4..128` cache-line-padded shards), and monomorphic `PredictionContextCache` (power-of-2 stride-4 `JoinContextMap`). Release `4.13.2.23` still shades minimized HPPC inside the runtime JAR; `4.13.2.24-SNAPSHOT` has zero `com.carrotsearch` classes in source or JAR.

### Static Analysis & Java Code Generation

* **HotSpot C2-tuned Java code generation (`JavaOutputModelOptimizer` + companions):** **`22` opt-in `Target.supports*` switches** on `4.13.2.24-SNAPSHOT` (`17` on tag `4.13.2.23`; all defaulting to `false`, enabled exclusively in `JavaTarget`) emit compact `<= 35 B` `Parser` hooks (`_enter`, `_enter1`, `_syncPredict`, `_consumeVerified`, `_syncLa`, `_laAt`, `_inMask`, `_matchOpt`, `_matchStarPredict`, `_setRecStop`, `_canDirectPrecSwitch`), deferred labeled-alternative context allocation, compact metadata tables, exact 65,535-byte Modified-UTF-8 ATN segments, flat `switch` (`tableswitch`) `action()`/`sempred()` dispatch (`JavaFlatDispatchOptimizer`), and—new in `4.13.2.24-SNAPSHOT`—direct inline precedence checks (`supportsDirectPrecedenceCheck`), fast left-recursive rules (`supportsFastLeftRecursiveRule` via `JavaLeftRecursiveSafetyAnalyzer`), direct precedence operator switches (`supportsDirectPrecedenceSwitch` via `JavaPrecedenceSwitchOptimizer`), and compact listener/visitor/control-flow formatting (`supportsCompactListenerAndVisitor`, `supportsCompactControlFlow` with `getCompactLineWidth() = 220` via `JavaCompactLayoutOptimizer` + `InlineOpGroup`), cutting generated `.java` LOC a further **`−54.9%` to `−61.4%`** beyond `4.13.2.23`.
* **Fast cold Tool startup & modular target SPI (`4.13.2.24-SNAPSHOT`):** Zero non-GUI `CONSTANT_InvokeDynamic` lambdas in `tool` / `ATNSerializer`, slice-writing `FastAutoIndentWriter`, `ATNSerializationCache`, `GrammarLexerAliasExtractor`, `OutputModelWalker` `ClassValue` caching, and JPMS-safe `TargetProvider` SPI (`JavaTargetProvider`)—achieving a universal `24 / 24` (`1.06×–1.14×` geomean) cold Tool speedup across OpenJDK 8, 17, and 25.
* **ALL(\*)-sound lookahead & predicate diagnostics:** EBNF exit LL(1) recovery and exact unpredicated shadowing in `AnalysisPipeline`, intra-rule `PredicatePurityAnalyzer` **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), Java-only **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`), and a single shared runtime+tool `PredicateAllowListMatcher` gating safe cross-stage predicate memoization (`PurePredicateMemo`) and cached-state `PredDecisionTree` evaluation.

For the full technical deep dive, see [doc/optimized-fork.md](doc/optimized-fork.md) and the [Three-Way Distribution Comparison (`me.sunlan` vs. `com.tunnelvisionlabs` vs. `org.antlr`)](doc/antlr4-three-way-comparison.md). Vertical release notes, architectural blueprints, archived research papers, code reviews, and empirical benchmark reports live under [doc/release-notes/](doc/release-notes/), [doc/opt-plans/](doc/opt-plans/), [doc/papers/](doc/papers/), [doc/code-reviews/](doc/code-reviews/), and [doc/perf-reports/](doc/perf-reports/).

---

## Maven Artifacts and Quick Start

> **Migration guide:**
> * **From `com.tunnelvisionlabs:4.9.0` (on Java 8+):** Near drop-in upgrade. The `4.13.2.22` audit counted a **100% strict public-type superset** (`193 → 201` public runtime types, `0` removed), preserved through `4.13.2.23` and `4.13.2.24-SNAPSHOT` (which also maintains `0` missing ABI members across all `228` `me.sunlan:4.13.2.23` runtime types). Switch `groupId` to `me.sunlan` and regenerate parsers to unlock the Java codegen passes (`17` on `4.13.2.23`, `22` on `4.13.2.24-SNAPSHOT`).
> * **From `org.antlr:4.13.2`:** On tag `4.13.2.23`, expect compile-time-checked API differences inherited from the `tunnelvisionlabs` lineage where referenced—such as generic `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, `Parser.getInputStream()` / `setInputStream(TokenStream)`, non-generic `TokenFactory`, `RecognitionException.getContext()`, `CharStreams.fromFile` / `fromFileName` instead of `fromPath`, and no `IterativeParseTreeWalker`, `caseInsensitive` option, or bundled non-Java targets. **`4.13.2.24-SNAPSHOT`** closes most mechanical API gaps via an additive compatibility bridge (`CharStreams.fromPath`, `Parser.getTokenStream()`/`setTokenStream`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`; full catalog in [doc/optimized-fork.md](doc/optimized-fork.md#api-compatibility-and-subclass-contracts)), while keeping `ANTLRErrorListener<Symbol>`, covariant getters, non-generic `TokenFactory`, ATN v3, and Java-only bundled codegen. See the complete [Migration Friction Matrix](doc/antlr4-three-way-comparison.md#52-migration-friction-matrix) for the `4.13.2.22` audit.

Published releases are available on Maven Central under group ID `me.sunlan` (Java 8+ bytecode; latest tag **`4.13.2.23`**; this branch is **`4.13.2.24-SNAPSHOT`**):

| Artifact | Purpose |
| --- | --- |
| `me.sunlan:antlr4-runtime` | Self-contained runtime library. `4.13.2.23` shades minimized HPPC with no transitive HPPC dependency and no HPPC types on `public` or `protected` APIs. `4.13.2.24-SNAPSHOT` publishes no HPPC classes (`880.5 KiB`, `901,667 B`, `378` classes). |
| `me.sunlan:antlr4` | ANTLR 4 tool (grammar compiler, `TestRig`, and Java code generator). `4.13.2.24-SNAPSHOT` also attaches zero-ICU executable classifier `complete` (`2.72 MiB`, `2,853,749 B`, `Automatic-Module-Name: org.antlr.antlr4.complete`). |
| `me.sunlan:antlr4-maven-plugin` | Maven plugin for compiling `.g4` grammars during builds (`threadSafe = true` with SHA-256 incremental cache on `4.13.2.24-SNAPSHOT`) |
| `me.sunlan:antlr4-annotations` | `@NotNull` / `@Nullable` annotations and `NullUsageProcessor` compile-time validator |

Check the Maven Central badge above or [GitHub Releases](https://github.com/daniellansun/antlr4/releases) for the latest version.

### Maven

```xml
<properties>
    <antlr4.version>4.13.2.23</antlr4.version>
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
    antlr "me.sunlan:antlr4:4.13.2.23"
    implementation "me.sunlan:antlr4-runtime:4.13.2.23"
}

// Recommended: prevent Gradle's `antlr` plugin from adding the tool JAR to your compile/runtime classpath
configurations.matching { it.name in ['api', 'implementation'] }.configureEach {
    extendsFrom = extendsFrom.findAll { it.name != 'antlr' }
}
```

### Quick Interactive Grammar Testing (`TestRig -msll`)

Test a combined `.g4` grammar directly (or a standalone lexer `.g4` grammar with start rule `tokens`)—without running `antlr4` codegen or `javac`—using the opt-in MSLL interpreter mode (with `me.sunlan:antlr4:4.13.2.23` and its Maven dependencies on your classpath; see [doc/getting-started.md](doc/getting-started.md) and [doc/interpreters.md](doc/interpreters.md#msllparserinterpreter-and-testrig--msll)):

```bash
java -cp "$ANTLR4_CP" \
  org.antlr.v4.gui.TestRig MyGrammar.g4 startRule -msll -tree -diagnostics input.txt
```

---

## Repository Modules

This repository ships the optimized **Java** runtime and code-generation target (see [doc/targets.md](doc/targets.md) for separate external C# and TypeScript repositories and pluggable target support):

* `runtime/Java` (`me.sunlan:antlr4-runtime`) — Optimized Java 8 runtime. `4.13.2.23` shades minimized HPPC. `4.13.2.24-SNAPSHOT` has no HPPC classes in source or in the runtime JAR.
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
  * [Three-Way Distribution Comparison (`me.sunlan` vs. `com.tunnelvisionlabs` vs. `org.antlr`)](doc/antlr4-three-way-comparison.md)
  * [Optimized fork technical reference](doc/optimized-fork.md)
  * [Release notes (GitHub)](https://github.com/daniellansun/antlr4/releases) & [local release notes](doc/release-notes/) (latest tag: [4.13.2.23](doc/release-notes/4.13.2.23.md))
  * [Optimization plans and architectural blueprint](doc/opt-plans/)
  * [Reference ALL(\*) research papers](doc/papers/)
  * [Structural code reviews](doc/code-reviews/) & [Performance verification reports](doc/perf-reports/) (development line: [`4.13.2.24-SNAPSHOT` Wave 6 vs. `4.13.2.23` (JDK 8/17/25)](doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md))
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
