# ANTLR 4 (Optimized Fork)

[![Java 8+](https://img.shields.io/badge/Java-8%2B-4c7e9f.svg)](https://openjdk.org/)
[![Maven Central](https://img.shields.io/maven-central/v/me.sunlan/antlr4.svg)](https://central.sonatype.com/artifact/me.sunlan/antlr4)
[![License: BSD-3-Clause](https://img.shields.io/badge/License-BSD--3--Clause-blue.svg)](LICENSE.txt)
[![Build & Test](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml/badge.svg?branch=opt)](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml?query=branch%3Aopt)
[![Codecov](https://codecov.io/gh/daniellansun/antlr4/branch/opt/graph/badge.svg)](https://codecov.io/gh/daniellansun/antlr4)

**ANTLR** (ANother Tool for Language Recognition) is a powerful parser generator for reading, processing, executing, or translating structured text or binary files. From a grammar, ANTLR generates a lexer and parser that build parse trees along with listener and visitor interfaces for walking them.

---

## About This Fork

This repository (`daniellansun/antlr4`, default branch `opt`, Maven group `me.sunlan`) is an actively maintained continuation and extension of the **optimized fork of ANTLR 4** originally created by Sam Harwell at Tunnel Vision Laboratories, LLC. Publishing **Java 8+** bytecode (classfile major `52`, verified on OpenJDK 8 and OpenJDK 25), it is engineered for high-throughput, low-allocation, production-scale JVM recognizers—most notably Apache Groovy's Parrot parser.

### Why This Fork? (Highlights & Verified Impact)

| Dimension | Measured Result (`4.13.2.22`) | Engineering Foundation |
| --- | --- | --- |
| **End-to-End Throughput** | **~3.36×–3.43×** estimated cumulative speedup over `4.13.2.19` across Apache Groovy corpora (`2.257×` in `4.13.2.20` on 70 files / 6 vCPUs 4T; `1.3004×` in `4.13.2.21` and two-wave `1.1083×` + `1.0322×` = `~1.144×` mean / `~1.166×` median in `4.13.2.22` on **13,793** files / 2 vCPUs 2T); **459.87×** median (`454.08×` mean) faster `CharStreams.fromString` on OpenJDK 25 for LATIN1/ASCII JMH (`1.8914×` all-10 / `1.0287×` 9 non-`charStreams` JMH geomean) | Lock-free LL(1) & cursorless warm SLL prediction, atomic ASCII lexer self-loops, HotSpot C2-inlined `String.codePointCount` `LATIN1` fast path on JDK 9+ Compact Strings, HotSpot C2 `<= 35 B` inlining discipline |
| **Heap Allocation & GC** | Cold DFA build down **−40.79%** (`4.13.2.21`) plus **−15.54%** (`4.13.2.22`); full-context LL(\*) down **−38.60%** + **−24.23%**; error recovery down **−38.36%** + **−24.12%**; heavy `channel(HIDDEN)` Java corpora down **−9.44% – −12.82%** | 24 B `ATNConfig`, 24 B inline `SmallChildList` + `LazyTerminalChildList`, dual-mode 256-slot chunked `TokenList` + `TokenStreamCursor`, zero-copy BMP `CodePointStringCharStream`, `OpenTableBase` sparse clearing |
| **Leaner Generated Java** | `GroovyParser.java` shrank **41.62%** across `4.13.2.21`–`4.13.2.22` (`16,861 → 9,843` lines); oversized methods `> 325 B` fell from **22 → 15** on the same `apache/groovy` grammar (after `48 → 21` in `4.13.2.20` on an earlier grammar) | **17** Java-only opt-in `Target.supports*` flags factored into `JavaOutputModelOptimizer` (pluggable non-Java targets untouched) |
| **Research-Grounded ALL(\*)** | Grounded in the OOPSLA 2014 ALL(\*) paper plus 7 post-2014 parsing papers (8 archived in [doc/papers/](doc/papers/)) | Sound static LL(1) under-/over-approximation, CoStar-style closure cycle termination, allow-listed predicate memoization, opt-in `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, `PureSemanticSpec<V>` |
| **Drop-In Compatibility** | **218/218** runtime + **400/400** tool public/protected ABI parity vs. `4.13.2.21`; **0** HPPC API leaks | Java 8+ bytecode; minimized HPPC `0.9.1` relocated internally (`org.antlr.v4.runtime.shaded.*`) with zero transitive HPPC dependency |
| **Verification & Coverage** | **3,086** ANTLR 4 reactor tests (`15` pre-existing headless/env skips); **10,516/10,516** `daniellansun/groovy-parser` (OpenJDK 8); **29,781** `apache/groovy` tests across **2,546** suites (OpenJDK 25: `29,391` passed, `390` env skipped, **0 failures, 0 errors**) | **98.14%** `runtime/Java` and **96.44%** `tool` line coverage (**99.15%** lines / **97.79%** branches on the `4.13.2.22` diff), 100% SHA-256 bit-identical parse trees on 13,793 Groovy files |

---

## Key Capabilities Beyond Reference ANTLR 4

### Grammar & Runtime Features

* **Shared rule contexts (`baseContext`):** Multiple parser rules can share a single `ParserRuleContext` class via `options { baseContext=otherRule; }` without duplicating visitor or listener code.
* **Parse-tree-preserving left factoring (`@leftfactor`):** Opt-in `@leftfactor{ruleName}` factors a single common leading rule reference across alternatives while preserving valid-input parse-tree shapes (note: ANTLR 4 eliminates *direct* left recursion automatically; mutual/indirect left recursion remains rejected with `error(119)`).
* **Rule versioning (`@version` / `@RuleVersion`):** Compile-time (`RuleDependencyProcessor`) and runtime (`RuleDependencyChecker`) validation for listeners, visitors, and IDE integrations via `@RuleDependency` / `@RuleDependencies`.
* **Compile-time nullability validation (`me.sunlan:antlr4-annotations`):** `@NotNull` / `@Nullable` annotations validated during `javac` compilation by `NullUsageProcessor`.
* **Bare carriage-return (`\r`) line endings:** Standalone `\r` characters (including `\r` at EOF and `\r\r`) increment line numbers consistently while keeping `\r\n` as a single line break.
* **Opt-in interactive debugging, resilient recovery, and pure post-parse evaluation:**
  * `MSLLParserInterpreter` & `TestRig <Grammar.g4> <rule> -msll` — copy-free arena-backed multi-stack interpreter for exploring ambiguities and `ConflictDeathTrace` diagnostics directly on `.g4` grammars without running `javac`.
  * `ResilientErrorStrategy` (backed by `StructuralTokens`) — opt-in cascade-reducing recovery with opener-stack delimiter scoping, leaving `DefaultErrorStrategy` unchanged as the default.
  * `PureSemanticSpec<V>` — opt-in bottom-up post-parse semantic evaluation for `ParserInterpreter.parseAndEvaluate` and `MSLLParserInterpreter.parseAndEvaluate`.

### Runtime Performance & Memory Architecture

* **Zero-copy strings & register-resident lexing:** `CharStreams.fromString` wraps BMP strings in zero-copy `CodePointStringCharStream` (using an O(1) HotSpot C2-inlined `isLatin1()` check via `String.codePointCount` on JDK 9+ Compact Strings JVMs and an 8-char strided scan on JDK 8), paired with `CodePointLexerRunner`, atomic `DFAState.AsciiSelfLoopSnapshot` tight loops, in-place `-> skip` fusion, and lock-free `LexerPredEdgeTable` caching for predicated ASCII transitions.
* **Compact chunked token streams:** Dual-mode 256-slot `TokenList` with lazy 128-slot packed Struct-of-Arrays (SoA) metadata pages (zero packed metadata on `-> skip` streams), unified non-allocating `TokenStreamCursor`, and opt-in `CommonTokenStream.setDiscardOffChannelTokens(true)`.
* **Low-overhead inline & lazy parse trees:** 24-byte `SmallChildList` (storing 1–2 children inline with zero backing array) plus `LazyTerminalChildList` (converting on the first terminal child and deferring `TerminalNodeImpl` materialization until first access while preserving `List<ParseTree>` semantics).
* **Lock-free prediction & verified closure engines:** Volatile-snapshot `ATN.Ll1Table` and `ATN.precedenceLL1` tables, cursorless warm SLL prediction (`execDFASllWarm`), optional full-context DFA caching (`enable_global_context_dfa`), tail-call elimination, 24-byte `ATNConfig` subclass factoring, unified `EpsilonClosure` / 82-line `BfsClosureWorklist` / `ReachComputation` / 3-pass O(n) zero-sort `ConflictDetector`, grammar-adaptive `ConcurrentContextInterner` (`4..128` shards), monomorphic `PredictionContextCache`, and internally shaded HPPC primitive collections.

### Static Analysis & Java Code Generation

* **HotSpot C2-tuned Java code generation (`JavaOutputModelOptimizer`):** 17 opt-in `Target.supports*` switches (all defaulting to `false`, enabled exclusively in `JavaTarget`) emit compact `<= 35 B` `Parser` hooks (such as `_enter`, `_enter1`, `_syncPredict`, `_consumeVerified`, `_syncLa`, `_laAt`, `_inMask`, `_matchOpt`, and `_matchStarPredict`), deferred labeled-alternative context allocation, compact metadata tables, exact 65,535-byte Modified-UTF-8 ATN segments, and flat `tableswitch` `action()`/`sempred()` dispatch.
* **ALL(\*)-sound lookahead & predicate diagnostics:** EBNF exit LL(1) recovery and exact unpredicated shadowing in `AnalysisPipeline`, intra-rule `PredicatePurityAnalyzer` **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), Java-only **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`), and a single shared runtime+tool `PredicateAllowListMatcher` gating safe cross-stage predicate memoization (`PurePredicateMemo`) and cached-state `PredDecisionTree` evaluation.

For the full technical deep dive, see [doc/optimized-fork.md](doc/optimized-fork.md). Release notes, architectural blueprints, archived research papers, code reviews, and empirical benchmark reports live under [doc/release-notes/](doc/release-notes/), [doc/opt-plans/](doc/opt-plans/), [doc/papers/](doc/papers/), [doc/code-reviews/](doc/code-reviews/), and [doc/perf-reports/](doc/perf-reports/).

---

## Maven Artifacts and Quick Start

> **Drop-in migration:** Existing Java ANTLR 4 projects migrate simply by changing `groupId` from `org.antlr` to `me.sunlan` (version **`4.13.2.22`**, Java 8+). Standard ANTLR 4 grammars and public runtime APIs work out of the box.

Published releases are available on Maven Central under group ID `me.sunlan` (Java 8+ bytecode; current release **`4.13.2.22`**):

| Artifact | Purpose |
| --- | --- |
| `me.sunlan:antlr4-runtime` | Self-contained runtime library (HPPC `0.9.1` is minimized and relocated internally; zero transitive HPPC dependency) |
| `me.sunlan:antlr4` | ANTLR 4 tool (grammar compiler, `TestRig`, and Java code generator) |
| `me.sunlan:antlr4-maven-plugin` | Maven plugin for compiling `.g4` grammars during builds |
| `me.sunlan:antlr4-annotations` | `@NotNull` / `@Nullable` annotations and `NullUsageProcessor` compile-time validator |

Check the Maven Central badge above or [GitHub Releases](https://github.com/daniellansun/antlr4/releases) for the latest version.

### Maven

```xml
<properties>
    <antlr4.version>4.13.2.22</antlr4.version>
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
    antlr "me.sunlan:antlr4:4.13.2.22"
    implementation "me.sunlan:antlr4-runtime:4.13.2.22"
}

// Optional: prevent Gradle's `antlr` configuration from adding the tool JAR to your runtime classpath
configurations.implementation {
    extendsFrom = extendsFrom.findAll { it.name != 'antlr' }
}
```

### Quick Interactive Grammar Testing (`TestRig -msll`)

Test a `.g4` grammar directly—without running `antlr4` codegen or `javac`—using the opt-in MSLL interpreter mode (with `me.sunlan:antlr4:4.13.2.22` and its Maven dependencies on your classpath; see [doc/getting-started.md](doc/getting-started.md)):

```bash
java -cp "$ANTLR4_CP" \
  org.antlr.v4.gui.TestRig MyGrammar.g4 startRule -msll -tree -diagnostics input.txt
```

---

## Repository Modules

This repository ships the optimized **Java** runtime and code-generation target (see [doc/targets.md](doc/targets.md) for separate external C# and TypeScript repositories and pluggable target support):

* `runtime/Java` (`me.sunlan:antlr4-runtime`) — Optimized Java 8 runtime with shaded HPPC internals
* `runtime/JavaAnnotations` (`me.sunlan:antlr4-annotations`) — Nullability annotations and `NullUsageProcessor`
* `tool` (`me.sunlan:antlr4`) — Grammar analysis pipeline, `TestRig`, and Java target code generator
* `antlr4-maven-plugin` (`me.sunlan:antlr4-maven-plugin`) — Maven build plugin
* `antlr4-testgen-maven-plugin` — Internal plugin generating Java runtime JUnit tests from `.stg` templates
* `runtime-testsuite` — Language-agnostic `.stg` runtime test templates and `TestGenerator`
* `perf-testsuite` — Serial/parallel Groovy & Java correctness checks and JMH `1.37` microbenchmarks (`-Pjmh`)

---

## Building and Testing from Source

**Prerequisites:** **JDK 8** and Maven 3.x to build and run this repository's Maven reactor (legacy `maven-javadoc-plugin` / `jacoco-maven-plugin` bindings target JDK 8; published JARs run on **Java 8+**, verified on OpenJDK 8 and OpenJDK 25). Setting `MAVEN_OPTS="-Xmx1g"` is recommended, and `bash` is required for `runtime/Java`'s `verify-shaded-hppc` `maven-antrun-plugin` gate during `verify`/`install`.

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

After installing artifacts locally (bootstrap above), build and run the JMH `1.37` microbenchmark suite (`RuntimeHotPathJmhBenchmark`, runnable on OpenJDK 8 or OpenJDK 25):

```bash
mvn -pl perf-testsuite -am package -DskipTests -Pjmh
java -Xms1g -Xmx2g -XX:+UseG1GC -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark -prof gc
```

---

## Documentation and Resources

* **Optimized Fork Reference & Reports**
  * [Optimized fork technical reference](doc/optimized-fork.md)
  * [Release notes (GitHub)](https://github.com/daniellansun/antlr4/releases) & [local release notes](doc/release-notes/) (latest: [4.13.2.22](doc/release-notes/4.13.2.22.md))
  * [Optimization plans and architectural blueprint](doc/opt-plans/)
  * [Reference ALL(\*) research papers](doc/papers/)
  * [Structural code reviews](doc/code-reviews/) & [Performance verification reports](doc/perf-reports/)
* **ANTLR 4 User & Contributor Guides**
  * [Documentation index](doc/index.md)
  * [Getting started with ANTLR 4](doc/getting-started.md)
  * [Java target & Maven/Gradle guide](doc/java-target.md) & [IDEs and build systems](doc/IDEs.md)
  * [Parser and lexer interpreters (including MSLL)](doc/interpreters.md)
  * [Runtime libraries and targets](doc/targets.md) & [Creating a language target](doc/creating-a-language-target.md)
  * [FAQ](doc/faq/index.md) & [ANTLR 3 to 4 migration guide](doc/faq/general.md#what-is-the-difference-between-antlr-3-and-4)
  * [Building ANTLR](doc/building-antlr.md), [Project testing](doc/antlr-project-testing.md), and [Releasing ANTLR](doc/releasing-antlr.md)
* **External Ecosystem**
  * [Official ANTLR website](https://www.antlr.org/) & [Java API documentation](https://www.antlr.org/api/Java/index.html)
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
