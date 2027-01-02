# ANTLR 4 (Optimized Fork)

[![Java 8+](https://img.shields.io/badge/Java-8%2B-4c7e9f.svg)](https://openjdk.org/)
[![Maven Central](https://img.shields.io/maven-central/v/me.sunlan/antlr4.svg)](https://central.sonatype.com/artifact/me.sunlan/antlr4)
[![License: BSD-3-Clause](https://img.shields.io/badge/License-BSD--3--Clause-blue.svg)](LICENSE.txt)
[![Build & Test](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml/badge.svg?branch=opt)](https://github.com/daniellansun/antlr4/actions/workflows/build-test.yml?query=branch%3Aopt)
[![Codecov](https://codecov.io/gh/daniellansun/antlr4/branch/opt/graph/badge.svg)](https://codecov.io/gh/daniellansun/antlr4)

**A high-throughput, low-allocation ANTLR 4 for Java 8+**—engineered for production compilers, language servers, and query engines, and battle-tested as the foundation of **Apache Groovy's Parrot parser**.

Actively maintained under Maven group `me.sunlan` (`daniellansun/antlr4`, branch `opt`) as the continuation of Sam Harwell's optimized ANTLR 4 fork, release **`4.13.2.24`** delivers a **`2.39×` geometric-mean speedup** and **`−78.5%` heap allocation** vs. `org.antlr:4.13.2` across a 9-scenario OpenJDK 8 benchmark suite while producing **100% SHA-256 bit-identical** token streams and parse trees.

> **Latest Maven Central release:** [`4.13.2.24`](doc/release-notes/4.13.2.24.md) · **Active branch (`opt`):** `4.13.2.25-SNAPSHOT` · **CI tested on:** Java 8, 11, 17, 21, 25

---

## Highlights

* **`2.39×` geomean (`1.20×–33.03×`) faster, `−78.5%` heap allocation (`4.13.2.24`):** Sweeps `29/29` isolated-JVM rounds against both `org.antlr:4.13.2` (`2.39×` geomean, `−78.5%` alloc) and `com.tunnelvisionlabs:4.9.0` (`tvl:4.9.0`; `2.87×`, `−83.6%`), delivering **`4.01×` faster default `LL(*)` parsing** (`−90.2%` alloc) and **`49.2%` smaller retained DFA heap**.
* **Compact, JIT-friendly generated Java code:** Java codegen passes (`22` automatic on `4.13.2.24`; all `33` fork `Target` hooks overridden in `JavaTarget` on `4.13.2.25-SNAPSHOT`: `26` automatic [`25` default-on incl. compact rule dispatch, plus grammar-syntax soft keywords] + `7` CLI-gated) shrink generated parser and lexer `.java` LOC (**`−71.7%` to `−93.3%`**; `−72.0%` on `JavaParser`) and parser bytecode (**`−37.6%` to `−44.7%`**), helping HotSpot C2 inlining and **`1.86×` faster cold-start parsing** (`−75.4%` alloc).
* **Native Java 8+ end-to-end & zero runtime dependencies:** Both Tool and Runtime ship Java 8 bytecode (`major 52`, unlike `org.antlr:4.13.2`'s Java 11+ Tool), with **`0` external or shaded runtime dependencies**, a lean **`2.71 MiB`** `4.13.2.24` tool classpath (no runtime `icu4j`), **Unicode 16.0**, and JPMS `Automatic-Module-Name` headers across all 7 reactor JAR modules.
* **Production grammar & runtime ergonomics:** Adds shared rule contexts (`baseContext`), automated left factoring (`@leftfactor`), rule versioning (`@version`), stack-safe tree walking, pull-based DFA telemetry (`getDfaStats()`), opt-in `ResilientErrorStrategy`, a parallel-safe incremental Maven plugin, and zero-`javac` interactive testing (`TestRig -msll`).
* **Near drop-in upgrade from `tvl:4.9.0`, smooth migration from `org.antlr:4.13.2`:** **100% strict public-type superset** of `com.tunnelvisionlabs:4.9.0` on Java 8+ (`0` removed types) plus an additive API bridge for `org.antlr:4.13.2` (`LexerATNConfig` is the sole absent top-level runtime type).

---

## At-a-Glance Comparison (`me.sunlan:4.13.2.24`)

Measured on OpenJDK 8 across 9 isolated-JVM Latin-square scenarios parsing the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, `181.37 MiB`) with identical upstream Java 8 grammars (`Java8LR` & JLS `Java8Spec`, 100% SHA-256 bit-identical tokens and parse trees). `tvl:4.9.0` = `com.tunnelvisionlabs:4.9.0`.

| Benchmark | `org.antlr:4.13.2` | `tvl:4.9.0` | **`me.sunlan:4.13.2.24`** |
| :--- | :--- | :--- | :--- |
| **9-Scenario Geomean** | `1.00×` · `1.00×` alloc | `0.83×` · `+31.2%` alloc | **`2.39×` · `−78.5%` alloc** *(29/29 wins)* |
| **Full JDK 8 Lexing** *(Warm)* | `3,940.9 ms` · `2,017.0 MiB` alloc | `4,669.6 ms` · `2,013.2 MiB` alloc | **`2,015.4 ms` (`1.96×`) · `291.0 MiB` alloc (`−85.6%`)** |
| **Full JDK 8 Parse & DFA** *(Warm)* | `9,602.2 ms` · `213.71 MiB` DFA | `15,917.0 ms` · `119.27 MiB` DFA | **`6,738.3 ms` (`1.43×`) · `108.50 MiB` DFA (`−49.2%`)** |
| **Default `LL(*)` Parse** *(`java/` subset)* | `9,002.5 ms` · `5,214.2 MiB` alloc | `16,093.7 ms` · `10,028.6 MiB` alloc | **`2,243.6 ms` (`4.01×`) · `510.4 MiB` alloc (`−90.2%`)** |
| **Heavy-LL `Java8Spec`** *(Warm / Cold)* | `3,472.1` / `35,011.1 ms` | `1,147.9` / `4,759.9 ms` | **`105.1 ms` (`33.03×`) / `2,459.9 ms` (`14.23×`)** |
| **Generated `JavaParser`** *(LOC · Bytecode)* | `10,268` · `36,992 B` | `10,023` · `36,869 B` | **`2,873` (`−72.0%`) · `20,474 B` (`−44.7%`)** |

Also in the same 9-scenario suite: **`1.68×`** faster parse + full `ParseTreeWalker` (`−40.7%` alloc), **`−46.0%`** full JDK 8 parse allocation (`4,912.9 → 2,652.0 MiB`), and opt-in off-channel token discarding reaching **`2.57×`** lexing (`118.42 MiB/s`) and **`1.71×`** parsing (`32.30 MiB/s`).

**Full evidence:** [Three-Way Distribution Comparison](doc/antlr4-three-way-comparison.md) *(updated for the `4.13.2.25` release candidate: **`2.30×`** geomean / **`−79.0%`** alloc vs. `org.antlr:4.13.2`, **`3.00×`** / **`−84.0%`** vs. `tvl:4.9.0`, `29/29` runtime + `50/50` cold Tool wins)* · **Cross-JDK (`8 / 17 / 25`) verification:** [4.13.2.24 Cross-JDK Report](doc/perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)

---

## Choosing Between `me.sunlan` and `org.antlr`

| Factor | `me.sunlan:4.13.2.24` | `org.antlr:4.13.2` |
| :--- | :--- | :--- |
| **Target languages** | **Java** bundled (+ JPMS `TargetProvider` SPI for external targets) | **10 bundled targets** (Java, C++, C#, Go, Py3, JS, TS, Dart, PHP, Swift) |
| **Min JVM (Tool / Runtime)** | **Java 8 / Java 8** (verified on JDK 8, 11, 17, 21, 25) | Java 11 / Java 8 |
| **Tool classpath / Runtime JAR** | **`2.71 MiB`** (5 JARs, `0` ICU) / `880.5 KiB` (`901,630 B`, `0` deps) | `15.75 MiB` (`13.72 MiB` `icu4j`) / **`318.7 KiB`** |
| **Unicode & JPMS** | **Unicode 16.0** · `Automatic-Module-Name` on all 7 reactor JAR modules | Unicode 15.0 · Runtime JPMS only |
| **Grammar & ATN format** | ATN v3 · `baseContext`, `@leftfactor`, `@version` *(`caseInsensitive`, `varint32` ATN scaling & read-only ATN v4 interop in unreleased `4.13.2.25-SNAPSHOT`)* | **ATN v4** · native `options { caseInsensitive = true; }` |

* **Choose `me.sunlan`** for **Java / JVM (JDK 8+)** compilers, DSLs, language servers, and query engines where throughput, memory/GC footprint, cold start, JDK 8 Tool support, or Unicode 16.0 matter—or as an actively maintained upgrade from `com.tunnelvisionlabs:4.9.0`.
* **Choose `org.antlr:4.13.2`** if you need multi-language codegen out of the box, native ATN v4 generation, the smallest runtime JAR (`318.7 KiB`), `caseInsensitive` in a published release today, or zero structural API differences from upstream tutorials *(stay on `tvl:4.9.0` only if strictly locked to Java 6/7)*.

---

## Maven Artifacts and Quick Start

Published artifacts are available on Maven Central under group ID `me.sunlan` (latest tag **`4.13.2.24`**; prefer the modular JARs for library/build-tool dependencies—a standalone CLI classified artifact `me.sunlan:antlr4:<version>:complete` is also published alongside them, matching upstream `org.antlr:antlr4:<version>:complete`). See [GitHub Releases](https://github.com/daniellansun/antlr4/releases) for release history.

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
                    <goals><goal>antlr4</goal></goals>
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
    antlr 'me.sunlan:antlr4:4.13.2.24'
    implementation 'me.sunlan:antlr4-runtime:4.13.2.24'
}

// Recommended: keep the codegen Tool JAR off your compile/runtime classpath
configurations.matching { it.name in ['api', 'implementation'] }.configureEach {
    extendsFrom = extendsFrom.findAll { it.name != 'antlr' }
}
```

<details>
<summary>Gradle (Kotlin DSL)</summary>

```kotlin
plugins {
    java
    antlr
}

repositories {
    mavenCentral()
}

dependencies {
    antlr("me.sunlan:antlr4:4.13.2.24")
    implementation("me.sunlan:antlr4-runtime:4.13.2.24")
}

configurations.matching { it.name == "api" || it.name == "implementation" }.configureEach {
    setExtendsFrom(extendsFrom.filterNot { it.name == "antlr" })
}
```

</details>

<details>
<summary>Published modular artifacts (4.13.2.24) &amp; JPMS modules</summary>

| Artifact (`4.13.2.24`) | Purpose |
| :--- | :--- |
| `me.sunlan:antlr4-runtime` | Zero-dependency pure-Java runtime (`880.5 KiB` / `901,630 B`, `378` classes, `0` external or shaded deps; JPMS: `org.antlr.antlr4.runtime`). |
| `me.sunlan:antlr4` | Grammar compiler, `TestRig`, Unicode 16.0 (`icu4j:77.1` `<scope>provided</scope>`), and `JavaTarget` (`1,456.7 KiB` / `1,491,677 B`, `447` classes; JPMS: `org.antlr.antlr4`). |
| `me.sunlan:antlr4-maven-plugin` | Parallel-safe (`threadSafe = true`) Maven plugin with SHA-256 incremental cache (JPMS: `org.antlr.antlr4.maven.plugin`). |
| `me.sunlan:antlr4-annotations` | Optional `@NotNull` / `@Nullable` annotations and compile-time validator (`<optional>true</optional>`, JPMS: `org.antlr.antlr4.annotations`). |

</details>

<details>
<summary>Migrating from <code>org.antlr:4.13.2</code> or <code>com.tunnelvisionlabs:4.9.0</code></summary>

* **From `com.tunnelvisionlabs:4.9.0` (Java 8+):** Near drop-in—100% strict public-type superset (`193 → 208` public top-level types on `4.13.2.24`, `242` on `4.13.2.25-SNAPSHOT`, `0` removed). Switch `groupId` to `me.sunlan` and regenerate parsers.
* **From `org.antlr:4.13.2`:** Most mechanical APIs are bridged (`CharStreams.fromPath`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Parser.getTokenStream()`, `RecognitionException.getCtx()`, `Pair`/`Triple`, etc.; see [API Compatibility](doc/optimized-fork.md#api-compatibility-and-subclass-contracts)). Remaining compile-time-checked differences come from the `tunnelvisionlabs` lineage (generic `ANTLRErrorListener<Symbol>`, parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`); see the [Migration Friction Matrix](doc/antlr4-three-way-comparison.md#52-migration-friction-matrix).

</details>

For CLI setup (`org.antlr.v4.Tool`, `TestRig`), zero-compile grammar testing (`TestRig -msll`), and IDE configuration, see [Getting Started](doc/getting-started.md) and [Java Target, Maven & Gradle Guide](doc/java-target.md).

---

## What's Coming in `4.13.2.25-SNAPSHOT` *(Unreleased on `opt`)*

> Looking for the stable Maven Central release? Use **`4.13.2.24`** above. Active development on `opt` adds the following verified improvements (CI tested across JDK 8, 11, 17, 21, and 25; benchmarked across OpenJDK 8, 17, and 25):

* **Upstream parity, large-scale ATN scaling, packaging & test coverage:** Native Unicode 16.0 **`options { caseInsensitive = true; }`**, automatic 31-bit **`varint32` ATN promotion** beyond legacy 16-bit v3 limits plus **read-only upstream ATN v4 deserialization** (`ATNDeserializer.deserialize(int[])` and `.interp` auto-detection), zero-`javac` **`org.antlr.v4.gui.Interpreter`**, `antlr4-annotations` relocated into zero-dependency `antlr4-runtime` (`1.48 MiB` / `1,547,850 B`, `574` classes, `0` HPPC/ICU4J; `3.52 MiB` 5-JAR modular Tool classpath), complete production Javadoc across all modules (enforced with `-Werror` compiler and Javadoc checks), **`99.33%` project line / `97.58%` branch / `99.74%` method coverage** (`98.89%` diff line / `92.23%` diff branch) across **`2,434` unit & Failsafe packaging/OSGi tests** (`416` suites; **`943/943`** portable `runtime/Java` tests across JDK 8/11/17/21/25), and **`40,726` downstream Groovy tests passed (`0` failures)** across `daniellansun/groovy-parser` (JDK 8) and `apache/groovy` (JDK 25).
* **Faster `Tool` builds, GraalVM native-image readiness, VFS SPI & Maven upgrades:** Compact binary Unicode tables (**`−87.7%`** compressed `org/antlr/v4/unicode/*` payload vs. `4.13.2.24`), precompiled templates (**`1.24×–1.31×`** faster cold `Tool` vs. `4.13.2.24`, with a `32 MiB` deserialization cap), direct Java code emission (**`1.45×–1.60×`** additional cold `Tool` speedup vs. pre-direct-emitter `4.13.2.25-SNAPSHOT`), a direct `.g4` parser & left-recursion frontend plus 64 KiB chunked UTF-8 writing (`DirectUtf8FileWriter`) and compact rule dispatch (`Target.supportsCompactRuleDispatch()`) loading **`0`** ST4 and **`0`** ANTLR 3 parser classes on error-free direct-Java runs (**`1.71×–2.59×`** faster cold `Tool` than `org.antlr:4.13.2` / `tvl:4.9.0`, `50/50` wins; `−46.3%` `JavaParser` bytecode vs. `org.antlr:4.13.2`), zero-reflection CLI dispatch + bundled **GraalVM `native-image`** metadata (`-Pnative-image`, CI verified on Linux & Windows GraalVM 25), a zero-overhead **`ToolFileSystem`** virtual filesystem SPI (in-memory, overlay, and chrooted/ZIP NIO backends), bundled Maven Wrapper (`./mvnw` / `mvnw.cmd` pinned to Maven `3.9.16`), plus first-class Maven plugin parameters, streaming **`preserveUnchangedOutputs`** (`1.17×–1.51×` faster and `−44.4%` to `−55.7%` alloc on unchanged files), and automatic stale-output pruning.
* **Further runtime speed, reactive streaming, memory governance & recovery:** Vs. `4.13.2.24`, **`1.63×–1.81×`** faster 8-bit CRLF lexing (`−43.7%` alloc) and **`1.18×–2.25×`** faster iterative tree walking; reactive SWAR zero-wrap **`CharStreams.fromByteBuffer`** & incremental **`CodePointBuffer.Builder.appendUtf8`** (`1.29×–1.76×` faster and `−61.5%` to `−62.0%` alloc vs. `fromStream`, accelerated a further **`1.47×–1.77×`** with up to **`−55.6%`** heap-mixed alloc across JDK 8/17/25), split-table ATN-verified keyword factoring (**`−41.6%`** Java lexer DFA heap vs. unfactored lexer DFA; **`1.10×–1.20×`** faster full 17,689-file warm lexing across JDK 8/17/25), unrolled-scalar UTF-8/UTF-16 exclusion & `O(n)` ASCII CRLF multiline lexing, zero-copy fixed literals (`CommonToken.getText()` + opt-in `TokenTextCache`), compact flat SLL→LL parser tables, iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream` (with configurable backpressure), per-ATN bounded DFA eviction (`ATN.setMaxDfaStates` / `ATN.setMaxDfaBytes`), and opt-in **`BoundedRepairErrorStrategy`** + `DelimiterRecoveryTable` + compiled **`.messages`** error catalogs.
* **Opt-in grammar, CST, AST & incremental tooling:** Contextual soft keywords (**`ID<text='...'>`**), compile-time parameterized template rules (**`rule<T>`**, `@inline`, `options { stdMacros = true; }`), **`-flat-cst`** flat-array CST (+ compact packed cursor & lossless **`FlatCstTriviaIndex`**; paired same-JVM **`1.06×`** 3-JDK geomean speedup and **`−67.2%`** heap vs. default parse trees across JDK 8/17/25, or **`1.11×–1.23×`** faster and `−62.5%` to `−62.6%` alloc combined with **`-bounded-ll2`**), **`-green-cst`** immutable structural-sharing Red-Green CST + incremental lexing/parsing (`−34.3%` fresh `GreenCst` alloc; on a `10.4k`-line benchmark across OpenJDK 8 / 17 / 25, **`47.80×–97.59×`** single-edit speedup and **`575×–600×`** allocation cut vs. fresh standard `ParserRuleContext` trees, or **`73.12×–155.49×`** speedup and **`1,370×–1,429×`** allocation cut vs. fresh `GreenCst`), declarative typed AST projection (**`-gen-ast`** / **`-ast-spec`**), AOT v2 **`-static-lexer-dfa`** / **`-static-parser-dfa`**, extended **`-bounded-ll2`** (including precedence switches), **`-split-parser`**, **`-diag-ambiguity`**, and **`-perf-lint`**.

Full architecture details live in [Optimized Fork Technical Reference](doc/optimized-fork.md), [Tool CLI Options](doc/tool-options.md), and [Grammar Options](doc/options.md), with horizontal `4.13.2.25` release-candidate benchmarks in [Three-Way Distribution Comparison](doc/antlr4-three-way-comparison.md) and cross-JDK (`8 / 17 / 25`) verification reports in [Core `4.13.2.25-SNAPSHOT` vs. `4.13.2.24`](doc/perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [Direct Java Emitter & Runtime](doc/perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [Automatic Runtime & Codegen Optimizations](doc/perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Structural Refactor & Codegen Unification](doc/perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [Large-Scale ATN Varint32 & v4 Interop](doc/perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [CST, AST, Incremental & Recovery Evolution](doc/perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), [Cross-JDK Hot-Path & Tool Tuning](doc/perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md), [Roofline Performance, Coverage & Downstream Groovy Verification (2027-01-01)](doc/perf-reports/performance-verification-report-4.13.2.25-3iter-roofline-cov-vs-acc5bf8e1-jdk8-17-25-20270101.md), and [Three-Iteration Performance, Code-Quality & Downstream Groovy Verification (2027-01-02)](doc/perf-reports/performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md).

---

## Documentation

| Topic | Resources |
| :--- | :--- |
| **Getting Started** | [Getting Started](doc/getting-started.md) · [Java Target, Maven & Gradle](doc/java-target.md) · [IDEs](doc/IDEs.md) · [FAQ](doc/faq/index.md) |
| **Benchmarks & Migration** | [Three-Way Comparison & Migration Matrix](doc/antlr4-three-way-comparison.md) · [Performance Verification Reports](doc/perf-reports/) |
| **Fork Internals & Guides** | [Optimized Fork Technical Reference](doc/optimized-fork.md) · [Case-Insensitive Lexing](doc/case-insensitive-lexing.md) · [Interpreters (`Interpreter`, `MSLL`, & `IncrementalParserInterpreter`)](doc/interpreters.md) · [Tool CLI Options](doc/tool-options.md) |
| **Releases & Research** | [Release Notes](doc/release-notes/) (latest: [4.13.2.24](doc/release-notes/4.13.2.24.md)) · [Optimization Plans](doc/opt-plans/) · [ALL(\*) Research Papers](doc/papers/) · [Code Reviews](doc/code-reviews/) · [Lessons Learned](doc/lessons-learned/) |
| **Full Reference & API** | [Documentation Index](doc/index.md) · [Fork Runtime Javadoc](https://javadoc.io/doc/me.sunlan/antlr4-runtime) · [*The Definitive ANTLR 4 Reference*](https://pragprog.com/titles/tpantlr2/the-definitive-antlr-4-reference/) ([source code](https://pragprog.com/titles/tpantlr2/source_code)) |
| **Ecosystem & Targets** | [Targets & External Runtimes](doc/targets.md) · [Creating a Target](doc/creating-a-language-target.md) · [grammars-v4](https://github.com/antlr/grammars-v4) · [Upstream ANTLR 4](https://github.com/antlr/antlr4) · [ANTLR 3](https://www.antlr3.org/) |

---

## Building and Testing from Source

Requires **JDK 8** and **Maven 3.9.2+**—or use the bundled Maven Wrapper `./mvnw` / `mvnw.cmd` pinned to Maven `3.9.16` (`.mvn/jvm.config` automatically sets `-Xmx1g -Djava.awt.headless=true`; published JARs run on **Java 8+**, CI tested on Linux & Windows across JDK 8, 11, 17, 21, and 25 plus GraalVM 25):

```bash
./mvnw clean install -DskipTests   # or: mvn clean install -DskipTests
./test.sh
```

For repository module layout, `-Prelease` verification, CI/JaCoCo flags, JMH microbenchmarks, and contribution guidelines, see [Building ANTLR from Source](doc/building-antlr.md), [Project Unit Tests](doc/antlr-project-testing.md), [Releasing ANTLR](doc/releasing-antlr.md), and [CONTRIBUTING.md](CONTRIBUTING.md).

---

## Authors, Maintainers, and License

* [Terence Parr](https://www.cs.usfca.edu/~parrt/) — ANTLR project lead (University of San Francisco)
* [Sam Harwell](https://tunnelvisionlabs.com/) — ANTLR 4 tool co-author and creator of the optimized fork (optimized Java, C#, and TypeScript targets)
* [Daniel Sun](https://sunlan.me) — Maintainer and lead developer of the `me.sunlan` optimized fork continuation (`daniellansun/antlr4`)
* Burt Harris — Co-author of the optimized TypeScript target
* [Ben Hamilton](https://github.com/bhamiltoncx) — Full Unicode support

ANTLR 4 is licensed under the **BSD-3-Clause** license. See [LICENSE.txt](LICENSE.txt) for details.
