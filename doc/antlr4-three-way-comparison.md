# Comprehensive Three-Way Comparison of ANTLR 4 Distributions: `me.sunlan:4.13.2.22`, `com.tunnelvisionlabs:4.9.0`, and `org.antlr:4.13.2`

> **Scope & Provenance.** This report presents an evidence-based architectural, bytecode, API, tooling, and JDK 8 runtime performance comparison of three published Maven Central ANTLR 4 distributions (referred to below by their short coordinates **`me.sunlan`**, **`tvl`**, and **`org.antlr`**):
>
> 1. **`me.sunlan`** — `me.sunlan:antlr4:4.13.2.22` / `me.sunlan:antlr4-runtime:4.13.2.22` (actively maintained optimized Java fork; built 2026-12-14, aligned with this repository's `opt` branch)
> 2. **`tvl`** — `com.tunnelvisionlabs:antlr4:4.9.0` / `com.tunnelvisionlabs:antlr4-runtime:4.9.0` (Sam Harwell's historical optimized fork; built 2020-12-28)
> 3. **`org.antlr`** — `org.antlr:antlr4:4.13.2` / `org.antlr:antlr4-runtime:4.13.2` (official upstream ANTLR 4 reference distribution; built 2024-08-03)
>
> Every static, bytecode, object-layout, API, and benchmark figure in this document was directly measured against the exact Maven Central JARs, generated parsers compiled on OpenJDK 8, and the unmodified OpenJDK 8 standard-library source archive (`src.zip`, 17,690 `.java` files, 181.46 MiB). All memory, heap-allocation, and throughput figures consistently use IEC binary units (`KiB` = 2¹⁰ B, `MiB` = 2²⁰ B, `GiB` = 2³⁰ B).
>
> **Later trees.** These figures stay attached to `4.13.2.22`. Tag `4.13.2.23` adds JPMS `Automatic-Module-Name` and the `GROOVY-12898` linear deep-nesting closure, and it still shades minimized HPPC ([release notes](release-notes/4.13.2.23.md)). On that tag the tool `complete` classifier lives only inside the inactive `sonatype-oss-release` profile. Branch `opt` is `4.13.2.24-SNAPSHOT`: its runtime JAR contains zero HPPC classes (`880.5 KiB`, `901,667 B`, `378` classes), the tool attaches the zero-ICU executable classifier `complete` (`2.72 MiB`, `2,853,749 B`) on every `package`, its Unicode property tables are generated from `icu4j:77.1` (Unicode 16.0, `<scope>provided</scope>`), Java codegen expands from 17 to 22 opt-in passes (`−54.9%` to `−61.4%` generated `.java` LOC vs. `4.13.2.23`), and it adds the additive `org.antlr:4.13.2` API bridge (`CharStreams.fromPath`, `Parser.getTokenStream`, `RecognitionException.getCtx`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, etc.), pull-based `ATN.getDfaStats()`, quiescence-gated `FlatLexerTable`, `ShadowFullDFA`, `PrecedenceLL1Analyzer`, and monomorphic 32-byte `SmallChildList` ([Wave 6 cross-JDK 8/17/25 verification report](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)).

---

## 1. Executive Summary

Evaluating these three distributions reveals a clear historical and architectural arc across a decade of ANTLR 4 engineering:

- **`org.antlr:4.13.2`** is the **canonical multi-language ecosystem standard**. It ships 10 built-in language targets, Unicode 15.0 (`icu4j:72.1`), ATN Serialization v4, grammar and lexer-rule `caseInsensitive` options, JPMS `Automatic-Module-Name`, a minimal 318.7 KiB runtime JAR, and an active upstream community. However, its Tool JAR requires **JDK 11+** (classfile major `55`) even though its runtime targets Java 8, its tool POM pulls a 13.72 MiB (`14,048.9 KiB`) `icu4j` dependency at compile scope, its generated parsers emit verbose bytecode with many methods exceeding HotSpot C2's 325-byte `FreqInlineSize` threshold, and its runtime exhibits severe latency and high memory growth on unfactored heavy-ALL(\*) grammars as well as high allocation pressure on modern left-recursive grammars.
- **`com.tunnelvisionlabs:4.9.0` (`tvl:4.9.0`)** pioneered foundational ALL(\*) runtime optimizations—most notably tail-call elimination, exact `PredictionContext` reduction, compact `ATNConfig` (24 B vs. 32 B) and `PredictionContext` (24 B vs. 32 B) layouts, iterative `ParseTreeWalker`, and Java 6 compatibility. On heavy-ALL(\*) non-left-factored grammars (`Java8Parser.g4`), those algorithmic advantages still outperform `org.antlr:4.13.2` by **3.77× warm** (**7.74× cold**) with **−71.8% less heap allocation** and **−68.2% smaller retained DFA heap**. Crucially, however, our benchmarks expose a striking regression on modern left-recursive grammars (`JavaParser.g4`): **`tvl:4.9.0` delivers 19% lower throughput (`0.81×`) on lexing (equal allocation) and 21%–40% lower throughput (`0.60×–0.79×`, i.e., `1.27×–1.66×` longer wall time) on warm parsing while allocating +73% to +120% *more* heap** than `org.antlr:4.13.2` because of three concrete warm-path allocation bottlenecks verified in its source (`DFA.isEmpty()` constructing a fresh `TreeMap` under `synchronized (this)` on every precedence prediction, boxed `Integer` lookups in `ATN.LL1Table`, and per-DFA-walk `SimulatorState` allocation, compounded under default `PredictionMode.LL` by non-pooled full-context ATN simulation). Furthermore, the fork has been unmaintained since December 2020.
- **`me.sunlan:4.13.2.22`** inherits the entire `com.tunnelvisionlabs` lineage (maintaining **100% public type compatibility** with `tvl:4.9.0`, with zero removed public types), **eliminates every warm-path bottleneck of `tvl:4.9.0`**, and introduces a unified compiler-and-runtime optimization architecture spanning 17 Java code-generation passes, zero-copy BMP `CodePointStringCharStream`, dual-mode chunked `TokenList` with lazy packed Structure-of-Arrays (SoA) token metadata, lock-free `fastEdges`/`asciiEdges`/`AsciiSelfLoopSnapshot` DFA dispatch, dense unsigned-`byte[]` `ATN.Ll1Table` / `ATN.precedenceLL1` tables, `SmallChildList`/`LazyTerminalChildList` parse-tree storage, pure-Java `OpenTableBase` sparse-cleared tables plus shaded HPPC primitive collections strictly sealed behind JDK interfaces (`0` public/protected leaks), and opt-in advanced capabilities (`MSLLParserInterpreter`, `ResilientErrorStrategy`, `PureSemanticSpec<V>`, `setDiscardOffChannelTokens`).

### Headline Three-Way Scorecard

| Dimension | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.22` |
| :--- | :--- | :--- | :--- |
| **Maintenance Status** | Active upstream (2024-08-03) | Unmaintained (2020-12-28) | **Active** (2026-12-14) |
| **Min JVM: Tool / Runtime** | **Java 11** (`55`) / Java 8 (`52`) | **Java 6** (`50`) / **Java 6** (`50`) | **Java 8** (`52`) / **Java 8** (`52`) |
| **Runtime JAR / Tool Classpath** | **318.7 KiB** / 15.75 MiB | 418.2 KiB / **1.91 MiB** | 827.8 KiB (incl. 80 shaded HPPC) / 2.54 MiB |
| **Built-In Language Targets** | **10** (Java, C++, C#, Go, JS, TS, Py3, PHP, Dart, Swift) | 1 (Java + pluggable `Target`) | 1 (Java + pluggable `Target`) |
| **Unicode / ATN Format** | **Unicode 15.0** / **ATN v4** | Unicode 9.0 / ATN v3 (UUID) | Unicode 9.0 / ATN v3 (UUID) |
| **`JavaParser` Bytecode / Methods >325 B** | 36,992 B / 36 methods | 36,869 B / 36 methods | **20,749 B (−43.9%) / 5 methods (−86.1%)** |
| **`Java8Parser` Bytecode / Methods >325 B** | 66,344 B / 56 methods | 66,197 B / 56 methods | **41,960 B (−36.8%) / 21 methods (−62.5%)** |
| **Full JDK 8 (17,689 files) Lexing (Warm)** | 3,779.9 ms (`1.00×`) / 2,015.5 MiB | 4,645.2 ms (`0.81×`) / 2,012.8 MiB | **2,536.6 ms (`1.49×`) / 443.3 MiB (−78.0%)** |
| **Full JDK 8 (17,689 files) Parse (Warm, Tree ON)** | 10,778.6 ms (`1.00×`) / 4,912.2 MiB | 17,913.1 ms (`0.60×`) / 8,622.9 MiB | **6,826.4 ms (`1.58×`) / 2,691.3 MiB (−45.2%)** |
| **Full JDK 8 Retained Live DFA Heap** | 213.56 MiB (`1.00×`) | 119.13 MiB (−44.2%) | **108.51 MiB (−49.2%)** |
| **Default `LL(*)` Warm Parse (`java/`, 1,869 files)** | 10,935.6 ms (`1.00×`) / 5,214.1 MiB | 16,795.8 ms (`0.65×`) / 10,030.9 MiB | **4,709.5 ms (`2.32×` pooled; `1.78×` warmed pass `M1`) / 843.3 MiB (−83.8%)** |
| **Cold-Start Parse (`java/`, 0 warmup)** | 5,988.1 ms (`1.00×`) / 1,740.3 MiB | 5,575.4 ms (`1.07×`) / 1,847.6 MiB | **3,037.9 ms (`1.97×`) / 430.3 MiB (−75.3%)** |
| **Heavy-LL JLS `Java8Spec` Warm / Cold** | 5,075.9 ms / 50,352.7 ms | 1,347.5 ms (`3.77×`) / 6,506.0 ms (`7.74×`) | **611.0 ms (`8.31×`) / 3,735.7 ms (`13.48×`)** |
| **9-Scenario Geometric Mean Speedup** | `1.00×` (baseline) | `0.91×` (`0.76×` on `Java8LR`) | **`1.97×` vs. `org.antlr` / `2.17×` vs. `tvl`** *(per-JVM: `1.92×` / `2.09×`)* |
| **9-Scenario Geometric Mean Heap Allocation** | `1.00×` (baseline) | `1.31×` (+31.2% overall; +59.0% on `Java8LR`) | **`0.299×` (−70.1% vs. `org.antlr`, −77.2% vs. `tvl`)** |
| **Paired Latin-Square Round Wins (`me.sunlan`)** | — | — | **28 / 29 vs. `org.antlr` · 29 / 29 vs. `tvl`** |

> **Honest Trade-Off Callout.** `me.sunlan:4.13.2.22` is not superior on every non-performance axis: its runtime JAR is larger (`827.8 KiB` vs. `318.7 KiB`) due to shaded HPPC and runtime optimizations; it lacks `org.antlr:4.13.2`'s non-Java codegen targets, `caseInsensitive` grammar/lexer-rule option, Unicode 15.0 tables, `Automatic-Module-Name` manifest entry, and `:complete` uber-JAR; its JDK 8 tool invocation adds ~0.26–0.41 s of one-time build-time static analysis relative to `tvl:4.9.0`; and when every single terminal node of a parse tree is immediately visited via `ParseTreeWalker` (Scenario 6), its runtime speedup narrows to `1.10×` over `org.antlr:4.13.2` (still `1.62×` over `tvl:4.9.0`, with `−39.9%` lower heap allocation and zero stack-overflow risk).

---

## 2. Provenance, Packaging, Dependencies & Toolchain Compatibility

### 2.1 Artifact Inventory & Bytecode Metadata

All six published JARs were resolved directly from Maven Central and verified by SHA-256 checksum and binary classfile header inspection:

| Artifact Coordinate | Build Date | JAR Size | `.class` Files (Shaded) | Classfile Major (Min JVM) | Manifest Metadata |
| :--- | :---: | ---: | :---: | :---: | :--- |
| `org.antlr:antlr4-runtime:4.13.2` | 2024-08-03 | 326,307 B (318.7 KiB) | 215 (0) | `52` (Java 8) | `Automatic-Module-Name: org.antlr.antlr4.runtime`; OSGi `Bundle-SymbolicName` |
| `org.antlr:antlr4:4.13.2` | 2024-08-03 | 1,350,599 B (1,318.9 KiB) | 434 (0) | **`55` (Java 11)** | `Main-Class: org.antlr.v4.Tool` |
| `com.tunnelvisionlabs:antlr4-runtime:4.9.0` | 2020-12-28 | 428,275 B (418.2 KiB) | 260 (0) | `50` (Java 6) | OSGi `Bundle-SymbolicName: com.tunnelvisionlabs.antlr4-runtime` |
| `com.tunnelvisionlabs:antlr4:4.9.0` | 2020-12-28 | 1,123,816 B (1,097.5 KiB) | 426 (0) | `50` (Java 6) | — |
| `me.sunlan:antlr4-runtime:4.13.2.22` | 2026-12-14 | 847,642 B (827.8 KiB) | 415 (80 HPPC) | `52` (Java 8) | OSGi `Bundle-SymbolicName: me.sunlan.antlr4-runtime` |
| `me.sunlan:antlr4:4.13.2.22` | 2026-12-14 | 1,348,864 B (1,317.2 KiB) | 429 (0) | `52` (Java 8) | — |

*(Verified SHA-256 digests are listed in the Appendix for exact artifact pinning.)*

### 2.2 Critical Toolchain & Packaging Findings

1. **`org.antlr:antlr4:4.13.2` Tool Cannot Execute on JDK 8.**
   Although `org.antlr:antlr4-runtime:4.13.2` compiles to classfile major `52` (Java 8), `org.antlr:antlr4:4.13.2` (the code-generation tool) is compiled to classfile major **`55` (Java 11)**. Invoking `org.antlr.v4.Tool` under OpenJDK 8 immediately fails with `java.lang.UnsupportedClassVersionError: org/antlr/v4/Tool : Unsupported major.minor version 55.0`. Teams locked to a pure JDK 8 build pipeline (e.g., legacy enterprise CI or JDK 8 compiler toolchains) cannot run `org.antlr:4.13.2` codegen without introducing a dual-JDK build or pre-generating sources on JDK 11+. Both `me.sunlan:4.13.2.22` (Java 8) and `tvl:4.9.0` (Java 6) run both Tool and Runtime natively on JDK 8.

2. **Compile-Scope `icu4j` Classpath Bloat in `org.antlr:antlr4:4.13.2` (15.75 MiB vs. 2.54 MiB / 1.91 MiB).**
   All three distributions generate `org.antlr.v4.unicode.UnicodeData.class` at ANTLR build time using ICU4J in `UnicodeDataTemplateController` (verified via bytecode scan to be the sole class referencing `com.ibm.icu` in all three tool JARs), so ICU4J is unnecessary when running the published tool. Both `tvl:4.9.0` (`icu4j:58.2`) and `me.sunlan:4.13.2.22` (`icu4j:58.3`) properly declare `com.ibm.icu:icu4j` as `<scope>provided</scope>` in their tool POMs (using it only inside the `com.webguys:string-template-maven-plugin` build execution). In contrast, `org.antlr:antlr4:4.13.2` declares `com.ibm.icu:icu4j:72.1` at `<scope>compile</scope>`, pulling a **13.72 MiB (`14,048.9 KiB`)** JAR into every consumer's tool classpath:

   | Distribution | Runtime Classpath (Total) | Tool Classpath (Total) | Transitive Runtime Dependencies |
   | :--- | ---: | ---: | :--- |
   | `org.antlr:4.13.2` | **0.31 MiB** (1 JAR) | 15.75 MiB (6 JARs, incl. `icu4j-72.1.jar` 13.72 MiB) | None |
   | `com.tunnelvisionlabs:4.9.0` | 0.41 MiB (1 JAR) | **1.91 MiB** (6 JARs) | `antlr4-annotations:4.9.0` (`optional=true`) |
   | `me.sunlan:4.13.2.22` | 0.81 MiB (1 JAR) | 2.54 MiB (6 JARs) | `antlr4-annotations:4.13.2.22` (`optional=true`) |

3. **Zero Transitive Runtime Dependencies & Strict HPPC Shading in `me.sunlan:4.13.2.22`.**
   `me.sunlan:antlr4-runtime:4.13.2.22` shades and minimizes `com.carrotsearch:hppc:0.9.1` (80 retained classes relocated under `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc.*`, excluded from OSGi `Export-Package`). Thus, its runtime classpath remains a single zero-dependency JAR (`827.8 KiB`), avoiding version conflicts on downstream classpaths. Exhaustive bytecode inspection across all 335 non-shaded classes confirms **zero references to HPPC or shaded types anywhere on any `public` or `protected` API** (Section 5.1).

4. **JPMS, Uber-JARs, and Non-Java Targets.**
   - `org.antlr:antlr4-runtime:4.13.2` is the only distribution declaring a JPMS `Automatic-Module-Name` (`org.antlr.antlr4.runtime`). Neither `tvl:4.9.0` nor `me.sunlan:4.13.2.22` sets `Automatic-Module-Name` yet (modular JDK 9+ consumers derive an automatic module name from the JAR filename).
   - Both `org.antlr:4.13.2` and `tvl:4.9.0` publish standalone fat uber-JARs (`antlr4-*-complete.jar`); `me.sunlan:4.13.2.22` publishes modular Maven artifacts (`antlr4`, `antlr4-runtime`, `antlr4-annotations`, `antlr4-maven-plugin`) without a `:complete` fat JAR (`release.sh` on that tag did not activate `-Psonatype-oss-release`, and the shade execution lived inside that profile).
   - `org.antlr:4.13.2` bundles 10 code-generation targets (`CSharp`, `Cpp`, `Dart`, `Go`, `Java`, `JavaScript`, `PHP`, `Python3`, `Swift`, `TypeScript`). Both `tvl:4.9.0` and `me.sunlan:4.13.2.22` bundle only `JavaTarget` (while preserving pluggable `Target` loading via reflective `Class.forName("org.antlr.v4.codegen.target." + language + "Target")` lookup in `CodeGenerator.loadLanguageTarget`).

---

## 3. Grammar Language, Tool Compiler & Code-Generation Comparison

### 3.1 Grammar & Compiler Feature Matrix

| Capability / Feature | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.22` |
| :--- | :---: | :---: | :---: |
| **ATN Serialization Version** | **v4** (int stream, 16-bit string-encoded on Java, no UUID) | v3 (16-bit char stream + UUID) | v3 (16-bit char stream + UUID, compatible with `tvl:4.9.0`) |
| **Unicode Property Database** | **Unicode 15.0** (ICU 72.1) | Unicode 9.0 (ICU 58.2) | Unicode 9.0 (ICU 58.3) |
| **Grammar & Lexer-Rule `options { caseInsensitive=true; }`** | **Yes** | No (emits Warning 83) | No (emits Warning 83) |
| **Rule `baseContext` & `@leftfactor`** | No | **Yes** | **Yes** |
| **Parser Block `options { sll=true; }` (SLL-only hint)** | No | **Yes** | **Yes** |
| **`@version` / `@RuleVersion` Compatibility Check** | No (`RuntimeMetaData` string check) | **Yes** (per-rule version annotations) | **Yes** (per-rule version annotations) |
| **Runtime Lexer Bare `\r` Line-Ending Tracking** | No (`\n` only) | No (`\n` only) | **Yes** (`LexerATNSimulator` / `CodePointLexerRunner`) |
| **Static Predicate Safety Warnings (206 & 207)** | No | No | **Yes** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, `RAW_JAVA_CONTEXT_IN_PREDICATE`) |
| **`Target.supports*` Codegen Hooks** | 1 (`supportsOverloadedMethods`) | 1 (`supportsOverloadedMethods`) | **18** (`1` base + `17` Java optimization passes) |
| **Exact Modified-UTF-8 ATN String Segmentation** | No (fixed 21,845-char split) | No (fixed 21,845-char split) | **Yes** (`supportsExactUtf8ATNSegments`) |

### 3.2 Generated Source & HotSpot Bytecode Analysis

To measure code-generation quality identically across all three compilers, we fed two **unmodified, pure-`.g4` upstream Java 8 grammars** from `antlr/grammars-v4` (containing zero `superClass` hooks, zero target-language actions, and zero semantic predicates) into each distribution's `org.antlr.v4.Tool`, then compiled all generated `.java` files with the exact same OpenJDK `1.8.0_514` `javac`:

1. **`Java8LR`** (`antlr/grammars-v4` @ `cbfe705dea`: `JavaLexer.g4` [211 lines] + `JavaParser.g4` [621 lines]) — idiomatic left-recursive Java 8 grammar using `-> channel(HIDDEN)` for whitespace/comments.
2. **`Java8Spec`** (`antlr/grammars-v4` @ `ba8d2be620`: `Java8Lexer.g4` [976 lines] + `Java8Parser.g4` [1,334 lines]) — direct transcription of the Java Language Specification SE 8 grammar using `-> skip`, well known for deep non-left-factored lookahead decisions that trigger heavy ALL(\*) LL fallback.

*(Because `org.antlr:4.13.2`'s Tool requires JDK 11+, its `.java` output was generated on OpenJDK 21 and then compiled on OpenJDK 8 `javac` alongside the other two distributions.)*

| Grammar / Class | Distribution | `.java` Lines (`wc -l`) | `.java` Size | `.class` Size | Methods | Total Bytecode | Methods >325 B (`FreqInlineSize`) | Largest Method (Bytes) | ATN Split Segments |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | :--- | :---: |
| **`Java8LR` / `JavaLexer`** | `org.antlr:4.13.2` | 758 | 53,675 B | 23,176 B | 13 | 2,300 B | 3 | `makeRuleNames` (708 B) | 0 |
| | `tvl:4.9.0` | 498 | 33,133 B | 20,045 B | 12 | 2,231 B | 3 | `makeRuleNames` (708 B) | 0 |
| | **`me.sunlan:4.13.2.22`** | **310 (−59.1%)** | **32,842 B** | **18,943 B** | **9** | **153 B (−93.3%)** | **0 (−100%)** | `<clinit>` (98 B) | **0** |
| **`Java8LR` / `JavaParser`** | `org.antlr:4.13.2` | 10,268 | 347,714 B | 121,282 B | 119 | 36,992 B | 36 | `expression` (3,770 B) | 0 |
| | `tvl:4.9.0` | 10,023 | 326,989 B | 119,040 B | 121 | 36,869 B | 36 | `expression` (3,702 B) | 0 |
| | **`me.sunlan:4.13.2.22`** | **5,371 (−47.7%)** | **280,887 B** | **95,133 B** | **117** | **20,749 B (−43.9%)** | **5 (−86.1%)** | `expression` (2,371 B) | **0** |
| **`Java8Spec` / `Java8Lexer`** | `org.antlr:4.13.2` | 992 | 71,936 B | 30,643 B | 13 | 2,506 B | 3 | `makeRuleNames` (944 B) | 0 |
| | `tvl:4.9.0` | 678 | 47,015 B | 26,456 B | 12 | 2,435 B | 3 | `makeRuleNames` (944 B) | 0 |
| | **`me.sunlan:4.13.2.22`** | **420 (−57.7%)** | **46,485 B** | **24,898 B** | **9** | **153 B (−93.9%)** | **0 (−100%)** | `<clinit>` (98 B) | **0** |
| **`Java8Spec` / `Java8Parser`** | `org.antlr:4.13.2` | 20,073 | 700,020 B | 238,820 B | 274 | 66,344 B | 56 | `makeRuleNames` (1,525 B) | 2 |
| | `tvl:4.9.0` | 19,595 | 661,940 B | 235,483 B | 276 | 66,197 B | 56 | `makeRuleNames` (1,525 B) | 2 |
| | **`me.sunlan:4.13.2.22`** | **10,815 (−46.1%)** | **575,718 B** | **195,676 B** | **260** | **41,960 B (−36.8%)** | **21 (−62.5%)** | `methodInvocation` (852 B) | **0** |

#### Why the 325-Byte Threshold Matters on HotSpot C2

HotSpot C2's default `-XX:FreqInlineSize=325` refuses to inline hot methods whose bytecode exceeds 325 bytes. `me.sunlan:4.13.2.22`'s 17 Java codegen passes (`supportsCompactRuleEntry`, `supportsFusedStateMatch`, `supportsCompactSingleTokenOpt`, `supportsCompactSingleTokenStarLoop`, `supportsCompactSyncLa`, `supportsVerifiedLL1Consume`, `supportsCompactBitmaskTests`, `supportsCompactAltBlocks`, `supportsCompactMetadataTables`, `supportsExactUtf8ATNSegments`, etc.) move critical hot Java grammar rules across the C2 inlining cliff:

| Hot `JavaParser` Rule Method | `org.antlr:4.13.2` | `tvl:4.9.0` | `me.sunlan:4.13.2.22` | C2 `FreqInlineSize` (`≤325 B`) Impact |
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
| `expression(int)` | 3,770 B | 3,702 B | **2,371 B (−37.1%)** | −37% bytecode pressure in hottest rule |

#### Side-by-Side Verbatim Generated Java Code (`importDeclaration()` in `JavaParser.java`)

Both `org.antlr:4.13.2` and `tvl:4.9.0` emit identical 47-line (`232 B` bytecode; `tvl:4.9.0` adds a leading `@RuleVersion(0)` annotation) rule bodies, whereas `me.sunlan:4.13.2.22` fuses state-set + match, optional single-token matches, verified LL(1) consumption, rule entry, and error recovery into an 18-line (`135 B` bytecode; plus leading `@RuleVersion(0)`) body:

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

// me.sunlan:4.13.2.22 (18 lines, 135 B bytecode, -41.8%)
public final ImportDeclarationContext importDeclaration() throws RecognitionException {
    ImportDeclarationContext _localctx = _enter1(new ImportDeclarationContext(_ctx, getState()), 4, RULE_importDeclaration);
    int _la;
    try {
        _match(237, IMPORT);
        _matchOpt(239, 238, STATIC);
        setState(241); qualifiedName();
        _la = _syncLa(244);
        if (_la==DOT) {
            _consumeVerified(242, DOT);
            _match(243, MUL);
        }
        _match(246, SEMI);
    }
    catch (RecognitionException re) { _recover(_localctx, re); }
    finally { exitRule(); }
    return _localctx;
}
```

Furthermore, on `Java8Parser.java`, `supportsExactUtf8ATNSegments` computes exact JVMS §4.4.7 Modified-UTF-8 byte lengths instead of conservatively dividing the 65,535-byte constant-pool limit by 3 (`21,845` chars), packing the entire ATN (`36,844 B`) into **one single `CONSTANT_Utf8` string literal (`0` split segments)** with zero `<clinit>` `StringBuilder` assembly (whereas both `org.antlr:4.13.2` and `tvl:4.9.0` split it into 2 segments). Similarly, `supportsCompactMetadataTables` shrinks `JavaLexer` and `Java8Lexer` total bytecode by **93.3%–93.9%** (`2,300 B / 2,506 B → 153 B`).

### 3.3 Tool Code-Generation Speed (Isolated JVMs)

We timed cold `org.antlr.v4.Tool` invocations across 5 rotated isolated JVMs (`-Xmx1g`) on both grammars. Because `org.antlr:4.13.2` cannot run on JDK 8, we report both native JDK 8 (`tvl` vs. `me.sunlan`) and a symmetric 3-way same-JVM comparison on OpenJDK `21.0.13.0.3`:

| Grammar | Run Configuration | Median (ms) | Mean (ms) | Min–Max (ms) | CV | Notes |
| :--- | :--- | ---: | ---: | ---: | ---: | :--- |
| **`Java8LR`** (`JavaLexer` + `JavaParser`) | `org.antlr:4.13.2` (JDK 8) | *Unsupported* | *Unsupported* | — | — | `UnsupportedClassVersionError` (major 55) |
| | `tvl:4.9.0` (JDK 8) | **1,746.6** | 1,839.4 | 1,674.7–2,223.8 | 12.4% | Fastest cold JDK 8 tool run (`4/5` rounds vs. `me.sunlan`) |
| | `me.sunlan:4.13.2.22` (JDK 8) | 2,154.5 | 2,147.3 | 1,980.8–2,270.5 | 5.1% | +0.41 s one-time build cost for 17 opt passes |
| | `org.antlr:4.13.2` (JDK 21) | **2,204.1** | 2,269.6 | 2,076.1–2,450.7 | 7.1% | Same-JVM 3-way tie (within 2.1%) |
| | `tvl:4.9.0` (JDK 21) | 2,250.4 | 2,293.4 | 2,075.0–2,563.4 | 9.1% | Same-JVM 3-way tie |
| | `me.sunlan:4.13.2.22` (JDK 21) | 2,230.0 | 2,389.4 | 2,166.7–2,729.3 | 11.6% | Same-JVM 3-way tie |
| **`Java8Spec`** (`Java8Lexer` + `Java8Parser`) | `org.antlr:4.13.2` (JDK 8) | *Unsupported* | *Unsupported* | — | — | `UnsupportedClassVersionError` (major 55) |
| | `tvl:4.9.0` (JDK 8) | **3,199.3** | 3,356.8 | 2,955.1–4,216.1 | 14.7% | Fastest cold JDK 8 tool run (`5/5` rounds vs. `me.sunlan`) |
| | `me.sunlan:4.13.2.22` (JDK 8) | 3,459.4 | 3,810.9 | 3,312.9–5,403.4 | 23.4% | +0.26 s median vs. `tvl:4.9.0` |
| | `org.antlr:4.13.2` (JDK 21) | 4,131.4 | 4,198.5 | 3,821.1–4,864.9 | 10.4% | 20,073 LOC emitted |
| | `tvl:4.9.0` (JDK 21) | 4,212.2 | 4,271.0 | 3,876.7–4,723.5 | 7.9% | 19,595 LOC emitted |
| | **`me.sunlan:4.13.2.22` (JDK 21)** | **3,887.7** | **4,141.3** | 3,449.7–4,754.0 | 14.0% | Lower median (−5.9% / −7.7%), within 8%–14% cold-JVM noise (`3/5` & `2/5` rounds) |

**Takeaway:** On JDK 8, `me.sunlan:4.13.2.22`'s 17 extra codegen passes and static checks cost ~0.26–0.41 s once at build time relative to `tvl:4.9.0`. On JDK 21 (the only JVM where all three tools execute), all three distributions achieve statistical parity on both `Java8LR` (within 2.1%) and `Java8Spec` (where `me.sunlan`'s lower median of `3,887.7 ms` vs. `4,131.4` / `4,212.2 ms` lies within the `8%–14%` cold-JVM variance—`mean 4,141.3` vs. `4,198.5` / `4,271.0 ms`, `3/5` and `2/5` paired rounds—confirming that emitting 46% fewer source lines offsets the cost of the 17 optimization passes).

---

## 4. Runtime Architecture, Memory Layout & Root-Cause Diagnosis

### 4.1 64-Bit CompressedOops Object Layouts

Inspecting the compiled classfiles directly (HotSpot 8 64-bit CompressedOops: 12-byte object header, 4-byte OOP references, 8-byte object alignment) exposes deliberate architectural trade-offs across the three runtimes:

| Runtime Class | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.22` | Architectural Meaning |
| :--- | :---: | :---: | :---: | :--- |
| `ATNConfig` | 32 B (5 fields) | **24 B (3 fields)** | **24 B (3 fields)** | −25% per config during ATN simulation & DFA closure |
| `SingletonPredictionContext` | 32 B (4 fields) | **24 B (3 fields)** | **24 B (3 fields)** | Removes `org.antlr`'s global `AtomicInteger` `id` field (−25%) |
| `ArrayPredictionContext` | 32 B (4 fields) | **24 B (3 fields)** | **24 B (3 fields)** | −25% per merged multi-parent context node |
| `ATNConfigSet` | 40 B (9 fields) | 40 B (9 fields) | 48 B (11 fields) | Inlines `ArrayList` as flat `ATNConfig[] elements` + `int size` (eliminating 24 B `ArrayList` wrapper per `DFAState`, net −16 B) + `boolean contextJoined` |
| `DFAState` | 40 B (8 fields) | 40 B (7 fields) | **80 B (20 fields)** | Deliberate +40 B trade-off for lock-free `fastEdges`, `asciiEdges`, `AsciiSelfLoopSnapshot`, `predTree` |
| `CommonToken` | 48 B (9 fields) | 48 B (9 fields) | 48 B (9 fields) | Same object size when materialized, but `me.sunlan` avoids materializing off-channel & unused tokens via SoA buffering |
| `ParserRuleContext` | 40 B (6 fields) | 40 B (6 fields) | 40 B (6 fields) | Binary-compatible layout |
| `TerminalNodeImpl` | 24 B (2 fields) | 24 B (2 fields) | 24 B (2 fields) | Deferred in `me.sunlan` until accessed via `LazyTerminalChildList` |
| `ParserRuleContext.children` backing | `ArrayList` (24 B + `Object[10]` 56 B = **80 B**) | `ArrayList` (**80 B**) | `SmallChildList` (**24 B** inline) / `LazyTerminalChildList` (**32 B**) | Eliminates `Object[]` completely for 1–2 child rules and defers `TerminalNodeImpl` creation |
| `SimulatorState` | *N/A* | 32 B (4 fields) | 32 B (4 fields) | Allocated per DFA walk in `tvl:4.9.0`; bypassed in `me.sunlan`'s warm SLL loop |

> **Why `me.sunlan`'s 80 B `DFAState` Still Yields −49.2% *Smaller* Total Retained Live DFA Heap.**
> At first glance, doubling `DFAState` from 40 B to 80 B looks memory-expensive. In practice, live heap measurements across the full 17,689-file JDK 8 corpus (Scenario 8) show the opposite: `me.sunlan:4.13.2.22` retains **`108.51 MiB`** of live DFA heap vs. **`213.56 MiB`** for `org.antlr:4.13.2` (**−49.2%**) and **`119.13 MiB`** for `tvl:4.9.0` (**−8.9%**). Three verified mechanisms explain this reduction:
> 1. **Vs. `org.antlr:4.13.2`:** `org.antlr` allocates dense `DFAState[atn.maxTokenType + 2]` arrays (`DFAState[113]` = **472 B** per state with outgoing edges on `Java8LR`'s 111 tokens, mostly `null`), 32 B `ATNConfig`/`PredictionContext` objects, and lacks tail-call elimination and exact `PredictionContext` reduction—whereas `me.sunlan` uses adaptive sparse edge maps (with `fastEdges` aliasing `ArrayEdgeMap.dfaTable()` zero-copy when `minEdgeIndex == -1`), tail-call elimination, exact `PredictionContext` reduction, and 24 B configs/contexts.
> 2. **Vs. both `org.antlr` and `tvl:4.9.0`:** `me.sunlan`'s read-only `ATNConfigSet` stores a trimmed direct `ATNConfig[] elements` array (eliminating the 24 B `ArrayList` wrapper + capacity slack per `DFAState`), `ATN.contextCache` uses flat sharded `ConcurrentContextInterner` arrays (eliminating 32 B `ConcurrentHashMap.Node` / `HashMap.Node` entries per interned `PredictionContext`), and `ArrayEdgeMap` / `HashEdgeMap` drop `tvl:4.9.0`'s `AtomicReferenceArray` / `AtomicIntegerArray` wrapper objects.
> 3. **Avoided DFA states & lexer pruning:** Statically seeded `ATN.Ll1Table` and `ATN.precedenceLL1` resolve statically decided LL(1) and precedence-LL(1) transitions without constructing DFA states at all, while `ATNConfigSet.pruneShadowedLexerStops()` trims shadowed stop configs during lexer DFA construction.

### 4.2 Subsystem-by-Subsystem Architecture Matrix

| Subsystem | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.22` |
| :--- | :--- | :--- | :--- |
| **`CharStreams.fromString`** | Copies into `byte[]`/`char[]`/`int[]` | Copies into `byte[]`/`char[]`/`int[]` | **Zero-copy `CodePointStringCharStream`** for BMP `String`s (0 B copy) |
| **`BufferedTokenStream`** | Eager `ArrayList<Token>` of 48 B `CommonToken`s | Eager `ArrayList<Token>` of 48 B `CommonToken`s | **Dual-mode chunked `TokenList`** (256-slot `Token[]` chunks + lazy 128-slot paired `long[128]` SoA metadata pages, 16 B/token + lazy `byte[256]` delta index) + `TokenStreamCursor` + opt-in `setDiscardOffChannelTokens(true)` |
| **Lexer DFA Execution** | `DFAState[] edges` array (`0..127`), char-by-char loop | `AbstractEdgeMap` virtual dispatch, char-by-char loop | **`asciiEdges` direct volatile table + `AsciiSelfLoopSnapshot` (64-bit bitmask `lo`/`hi` bulk ASCII identifier/whitespace/digit run scanning)** |
| **LL(1) Fast Path** | None in `adaptivePredict` (walks DFA `s0`) | `ConcurrentHashMap<Integer, Integer> LL1Table` (**autoboxing every non-precedence probe**) | **Volatile-snapshot dense unsigned-`byte[]` `ATN.Ll1Table` & `ATN.precedenceLL1`**, zero boxing (`precedenceLL1` eagerly seeded; `Ll1Table` lazily merged via `ATN.ensureStaticLl1Seeded()`) |
| **Warm Parser DFA Path** | Single `execATN` / `DFAState.edges` | Calls `DFA.isEmpty()` (`TreeMap` alloc + lock) + `new SimulatorState` | **Allocation-free `execDFASllWarm`** via `DFAState.getTarget(t)` (`29 B <= 35 B`, hitting volatile `fastEdges` on dense states and `SingletonEdgeMap`/`HashEdgeMap` on sparse states) |
| **ALL(\*) Cold & LL Engine** | Baseline OOPSLA 2014 ALL(\*); global `AtomicInteger` `PredictionContext.id` | Tail-call elimination (SLL/LL), `PredictionContext` reduction, `SimulatorState` | All `tvl:4.9.0` wins + **CoStar-style closure cycle termination** (`EpsilonClosure`), transient full-context stepping (`ReachComputation`), zero-sort O(n) `ConflictDetector`, `ATNStaticSummary.NoPredEpsilonSummary`, sharded `ConcurrentContextInterner`, `PredDecisionTree`, `PredicateAllowListMatcher`-gated `PurePredicateMemo` |
| **Parse Tree Children** | `ArrayList<ParseTree>` + eager `TerminalNodeImpl` | `ArrayList<ParseTree>` + eager `TerminalNodeImpl` | **`SmallChildList`** (inline 1–2 children, 24 B) + **`LazyTerminalChildList`** (deferred `TerminalNodeImpl`, 32 B) |
| **`ParseTreeWalker.DEFAULT`** | Recursive (throws `StackOverflowError` on deep trees; requires separate `IterativeParseTreeWalker`) | **Iterative** (`ArrayDeque` + `IntegerStack`, stack-safe) | **Iterative** (`ArrayDeque` + `IntegerStack`, stack-safe) |
| **Error Recovery** | `DefaultErrorStrategy`, `BailErrorStrategy` | `DefaultErrorStrategy`, `BailErrorStrategy` | + Opt-in **`ResilientErrorStrategy`** (anchor/unclosed-closer-protected `singleTokenDeletion`, delimiter-scoped `getErrorRecoverySet`, balanced `consumeUntil`, optional condensed diagnostics; inspired by—but not a port of—Medeiros & Mascarenhas 2018) |
| **Specialized Modes** | `ParserInterpreter` | `ParserInterpreter` | + Opt-in **`MSLLParserInterpreter`** (Multi-Stack LL, Zhang 2026, append-only `MsllEventArena` & `ConflictDeathTrace`) & **`PureSemanticSpec<V>`** (post-parse bottom-up semantic evaluation/validation) |
| **Internal Primitive Collections** | Hand-rolled `Array2DHashSet` / boxed JDK maps | Boxed JDK `HashMap<Long, ATNConfig>` / `ConcurrentHashMap` (`Array2DHashSet` unused) | **Pure-Java `OpenTableBase` open-addressed tables + shaded `hppc:0.9.1`** (5 internal sites), strictly encapsulated behind JDK interfaces (`0` API leakage) |

### 4.3 Root-Cause Source Diagnosis: Why `com.tunnelvisionlabs:4.9.0` Regresses on Warm `Java8LR` Yet Outperforms `org.antlr:4.13.2` on `Java8Spec`

One of the most important empirical findings of this study is `tvl:4.9.0`'s sharply split performance profile: it is **3.77× faster (warm) and 7.74× faster (cold)** than `org.antlr:4.13.2` on the non-left-factored JLS `Java8Parser.g4` (Scenario 9), yet delivers **19% lower throughput (`0.81×`, equal allocation) on lexing** and **21%–40% lower throughput (`0.60×–0.79×`, i.e., `1.27×–1.66×` longer wall time) with +73% to +120% higher heap allocation** on warm parsing of the modern left-recursive `JavaParser.g4` (Scenarios 2–6, 8).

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
   On every warm entry into a left-recursive precedence decision (such as Java's `expression()`, whose `[0..200]` `s0` stays a `HashEdgeMap`), `ParserATNSimulator.java:367` skips `LL1Table` and `ParserATNSimulator.java:393` unconditionally probes `dfa.isEmpty()`. That acquires `synchronized (this)` inside `HashEdgeMap.toMap()` (serializing concurrent readers) and allocates a fresh temporary `TreeMap` plus `TreeMap.Entry` nodes for every populated SLL precedence edge before Java's `&&` short-circuits `s0full`. Combined with Bottlenecks 2 and 3, this drives `tvl:4.9.0`'s **+75.5%** warm-SLL allocation excess on Scenario 8 (`8,622.94 MiB` vs. `4,912.21 MiB`). Under default `PredictionMode.LL` (Scenario 4, `10,030.85 MiB` vs. `5,214.09 MiB`, `+92.4%` on just 1/6th the corpus of Scenario 8), these warm-path bottlenecks compound with `tvl:4.9.0`'s non-pooled full-context `computeTargetState` allocations (`HashMap<Long, ATNConfig>` boxed `Long` keys, `ArrayList` copies, and throwaway `DFAState`/`SimulatorState` wrappers on every full-context step).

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
   Combined with virtual `AbstractEdgeMap` indirection during character-by-character lexing (explaining Scenario 1's `4,645.2 ms` vs. `org.antlr`'s `3,779.9 ms`), these warm-path bottlenecks outweigh `tvl:4.9.0`'s superior cold/LL algorithms whenever a grammar runs predominantly on warm SLL DFAs.

**How `me.sunlan:4.13.2.22` Resolves All Three Bottlenecks:**
`me.sunlan:4.13.2.22` replaces `DFA.isEmpty()` with an allocation-free `isEdgesEmpty()` check (`DFA.java:461`), supersedes `ATN.LL1Table` on the hot path with dense unsigned-`byte[]` `ATN.Ll1Table` (lazily seeded via `ATN.ensureStaticLl1Seeded()`) and `ATN.precedenceLL1` (eagerly seeded from `ATNStaticSummary`, zero boxing, while retaining the `protected LL1Table` view for subclass compatibility), executes warm SLL decisions via an allocation-free `execDFASllWarm` loop calling `DFAState.getTarget(t)` (hitting volatile `DFAState.fastEdges` on dense states and `SingletonEdgeMap`/`HashEdgeMap` on sparse states without constructing `SimulatorState`), runs transient full-context LL over `ThreadScratch`-pooled `RetainedConfigSet`s without boxed `Long` keys or throwaway `DFAState` wrappers, and accelerates lexing via `DFAState.asciiEdges` + `AsciiSelfLoopSnapshot` + zero-copy `CodePointStringCharStream` + dual-mode packed SoA `TokenList`. The result: **`me.sunlan:4.13.2.22` preserves and amplifies every `tvl:4.9.0` heavy-LL advantage (`8.31×` vs. `org.antlr`, `2.21×` vs. `tvl:4.9.0`) while turning every `tvl:4.9.0` warm-path deficit into a decisive lead (`1.10×–2.32×` vs. `org.antlr`, `1.62×–3.57×` vs. `tvl:4.9.0`, or `1.49×–2.32×` vs. `org.antlr` outside full-walk Scenario 6).**

---

## 5. Public API Compatibility, Encapsulation & Migration Guide

### 5.1 Public Type Inventory & Strict Superset Verification

Binary classfile scanning of all public top-level types (excluding inner classes, `package-info`, and shaded internals) in the three runtime JARs yields:

| Metric | `org.antlr:4.13.2` | `com.tunnelvisionlabs:4.9.0` | `me.sunlan:4.13.2.22` |
| :--- | ---: | ---: | ---: |
| **Public Top-Level Runtime Types** | 171 | 193 | **201** |
| **Types Removed Relative to `tvl:4.9.0`** | — | — | **0 (100% strict superset)** |
| **Types Added Over `tvl:4.9.0`** | — | — | **+8** (`ResilientErrorStrategy`, `ATNStaticSummary`, `PredicateAllowListMatcher`, `PredDecisionTree`, `ConflictDeathTrace`, `MSLLParserInterpreter`, `MSLLResult`, `PureSemanticSpec`) |
| **Types in `org.antlr:4.13.2` Absent from `me.sunlan`** | — | — | **5** (`RuntimeMetaData`, `LexerATNConfig`, `Pair`, `Triple`, `IterativeParseTreeWalker`) |
| **HPPC / Shaded Types on `public`/`protected` APIs** | 0 | 0 | **0** (verified across all 335 non-shaded classes) |

### 5.2 Migration Friction Matrix

#### Migrating from `com.tunnelvisionlabs:4.9.0` → `me.sunlan:4.13.2.22` (Near Drop-In)

- **API surface:** Strict public-type superset (`0` removed public/protected types or fields; identical `ANTLRErrorListener<Symbol>`, `ParserErrorListener`, `CharStreams.fromFile`, `Tuple2`/`Tuple3`, `@RuleVersion`, `baseContext`, `@leftfactor`, and ATN v3 UUID format; the only removed method across all non-anonymous runtime classes is `FlexibleHashMap.main(String[])`).
- **Only requirements:** (1) Runtime JVM must be **Java 8+** (vs. Java 6 for `tvl:4.9.0`); (2) update Maven `groupId` from `com.tunnelvisionlabs` to `me.sunlan`; (3) regenerate parsers with `me.sunlan:antlr4:4.13.2.22` to unlock the 17 Java codegen optimization passes.

#### Migrating Between `org.antlr:4.13.2` ↔ `me.sunlan:4.13.2.22` (Compile-Time-Checked Source Adjustments)

Because `me.sunlan:4.13.2.22` descends from the `com.tunnelvisionlabs` API lineage, migrating existing `org.antlr:4.13.2` Java code requires addressing well-defined compile-time-checked source differences where referenced:

| Area | `org.antlr:4.13.2` | `me.sunlan:4.13.2.22` & `tvl:4.9.0` | Migration Action |
| :--- | :--- | :--- | :--- |
| **Error Listeners** | Raw `ANTLRErrorListener`; `BaseErrorListener` works on both `Lexer` and `Parser`; `syntaxError(Recognizer<?,?>, Object, ...)`; `reportAttemptingFullContext` / `reportContextSensitivity` take `ATNConfigSet` | Generic `ANTLRErrorListener<Symbol>` + `ParserErrorListener`; **`BaseErrorListener` is parser-only** (`implements ParserErrorListener`); `syntaxError` uses `<T extends Token>` on `ParserErrorListener`; ambiguity/context callbacks take `SimulatorState`; `ConsoleErrorListener` does not extend `BaseErrorListener`; `ProxyParserErrorListener` splits parser forwarding | For **parsers**, extend `BaseErrorListener` and update overridden signatures (`<T extends Token>`, `SimulatorState`). For **lexers**, implement `ANTLRErrorListener<Integer>` or `ANTLRErrorListener<Object>` (do not attach `BaseErrorListener` to a `Lexer`) |
| **Context List Getters** | Invariant `List<ExprContext> expr()` / `List<TerminalNode>` | Covariant `List<? extends ExprContext> expr()` / `List<? extends TerminalNode>` | Change caller variable types to `List<? extends T>` (read-only iteration unchanged) |
| **`Parser` / `Lexer` Streams & Non-Generic `TokenFactory`** | `Parser.getTokenStream()` / `setTokenStream(...)` / `setTokenFactory(...)` / `dumpDFA(PrintStream)`; `Recognizer.setInputStream(IntStream)` / `getTokenFactory()` / `setTokenFactory(...)`; generic `TokenFactory<Symbol>` & `UnbufferedTokenStream<T>` | `Parser.getInputStream()` (already returns `TokenStream`) & `Parser.setInputStream(TokenStream)`; `Parser.getTokenFactory()` & 0-arg `Parser.dumpDFA()` exist (no `Parser.setTokenFactory` or `dumpDFA(PrintStream)`); `Lexer.setInputStream(CharStream)` & `Lexer.getTokenFactory()` / `setTokenFactory(TokenFactory)` exist (`Recognizer` has neither); **non-generic** `TokenFactory` & `UnbufferedTokenStream`; `Tuple2` in `TokenFactory.create` / `CommonToken` | Replace `parser.getTokenStream()` / `setTokenStream(...)` with `getInputStream()` / `setInputStream(...)`; configure custom `TokenFactory` on the `Lexer` (not `Parser`); drop type arguments on `TokenFactory` and `UnbufferedTokenStream`; use `Tuple2` instead of `Pair` |
| **`CharStreams` File & Stream APIs** | `CharStreams.fromPath(Path)`; 3-arg `fromStream(is, charset, inputSize)` | `CharStreams.fromFile(File)` (no `fromPath`; has `fromFileName`, `fromString`, `fromStream`, `fromChannel`, `fromReader`, `bufferFromChannel`); 4-arg `fromStream(is, charset, sourceName, inputSize)` | Replace `CharStreams.fromPath(p)` with `CharStreams.fromFile(p.toFile())` or `CharStreams.fromFileName(p.toString())`; pass `sourceName` to sized `fromStream` |
| **Exceptions & Parse Trees** | `RecognitionException.getCtx()`; public `ParserRuleContext.EMPTY`; `addChild(...)` returns child; `ParseTree.setParent(...)`; `TerminalNodeImpl.getParent()` returns `ParseTree` | `RecognitionException.getContext()`; `ParserRuleContext.emptyContext()` (`EMPTY` is `private`); `addChild(RuleContext)` / `addChild(TerminalNode)` return `void`; no `ParseTree.setParent`; `TerminalNodeImpl.getParent()` returns `RuleNode` | Rename `getCtx()` → `getContext()`, `EMPTY` → `emptyContext()`, and adjust chained `addChild(...)` calls |
| **Iterative Tree Walking** | Separate `IterativeParseTreeWalker` class | `ParseTreeWalker.DEFAULT` is already iterative | Replace `new IterativeParseTreeWalker()` with `ParseTreeWalker.DEFAULT` |
| **Simulators, Tuples & Utilities** | `ParserATNSimulator(parser, atn, decisionToDFA, sharedContextCache)`; `Pair`, `Triple`, `LexerATNConfig`, `RuntimeMetaData`; `Predicate.test(T)`; `VocabularyImpl.getLiteralNames()` / `getSymbolicNames()` / `getDisplayNames()`; `IntervalSet.get(int)` | 2-arg `ParserATNSimulator(parser, atn)` / `LexerATNSimulator(lexer, atn)` (DFAs live on `ATN`); `Tuple2`/`Tuple3`, unified `ATNConfig`, `@RuleVersion`; `Predicate.eval(T)` | Update custom simulator constructors, tuple/predicate imports, and `Vocabulary` / `IntervalSet` accessors where directly referenced |
| **Grammar Features** | Grammar & lexer-rule `options { caseInsensitive=true; }`; Unicode 15.0; 10 bundled targets; ATN v4 | Not available; offers `baseContext`, `@leftfactor`, parser-block `sll=true` (plus Warnings 206/207 and runtime bare `\r` in `me.sunlan` only) | Use case-insensitive character-set fragments instead of `caseInsensitive` when targeting `me.sunlan` |

---

## 6. Rigorous JDK 8 Performance Benchmark Evaluation

### 6.1 Testbed, Corpus & Equivalence Verification

- **Hardware & OS:** Dedicated Linux VM (`Linux 6.18.65 x86_64`, Ubuntu 24.04.5 LTS), `Intel(R) Xeon(R) CPU @ 2.30GHz`, 2 vCPUs (2 cores × 1 thread/core, 32 KiB L1d / 32 KiB L1i / 256 KiB L2 / 45 MiB L3), 7.8 GiB RAM.
- **Benchmark JVM (Identical for All 3 Distributions):** OpenJDK `1.8.0_514` (`OpenJDK 64-Bit Server VM, build 25.514-b01, mixed mode`), fixed flags `-Xms1g -Xmx2g -XX:+UseG1GC`.
- **Corpus:** Complete OpenJDK 8 standard-library source archive (`/usr/lib/jvm/java-8-openjdk-amd64/src.zip` from `openjdk-8-source`): **17,690 `.java` files, 190,277,111 B (181.46 MiB)** across `com/` (7,839 files, 64.49 MiB), `sun/` (4,856 files, 55.56 MiB), `javax/` (2,021 files, 24.88 MiB), `java/` (1,869 files, 29.76 MiB), `org/` (780 files, 3.81 MiB), and `jdk/` (325 files, 2.97 MiB).
  - **Exact Corpus Filtering:** Unmodified `Java8LR` parses **17,689 / 17,690 files (99.994%, 190,185,406 B = 181.37 MiB)** with **0 syntax errors and 0 LL fallbacks**. The single excluded file—`com/sun/xml/internal/rngom/parse/compact/CompactSyntax.java` (91,705 B)—uses a JLS §3.3 pre-lexical Unicode escape `'\u005cn'` inside a character literal that requires `javac`'s pre-lex translation phase before any pure `.g4` Java lexer. All three distributions parse the exact same 17,689 files.
- **Preloaded In-Memory Inputs:** All `.java` files are loaded into `String[]` in memory before measurement begins, eliminating disk I/O variance and measuring pure lexer/parser CPU, JIT, memory, and GC performance.
- **100% Bit-Identical Output Equivalence Proof (SHA-256):**
  Before timing, a dedicated verification harness hashed the complete token stream (`type:channel:start:stop`) and full serialized S-expression parse tree (`Trees.toStringTree`) across every parsed file:
  - **`Java8LR` on `jdk8-src/java` (1,869 files, 31,208,109 B, 3,024,645 tokens, 0 errors):**
    - `org.antlr:4.13.2` == `tvl:4.9.0` == `me.sunlan:4.13.2.22`
    - Token-stream SHA-256: `d712fb446a66daad1dee530e0c573336beda88bf66cf8dae1c0986018c15f6b9`
    - Parse-tree SHA-256: `c8036bbf551fab809a04c6d75e99f5e7a6c03aa28b196c8f0cbb9b0f205b3117`
  - **`Java8Spec` on `jdk8-src/java/lang/reflect` (32 files, 317,892 B, 15,572 tokens, 0 errors):**
    - `org.antlr:4.13.2` == `tvl:4.9.0` == `me.sunlan:4.13.2.22`
    - Token-stream SHA-256: `d69f223bc34efa004ee4b2134ef7b7e8fe11955142b79ce8652658b124b1e77f`
    - Parse-tree SHA-256: `46b5d263af47a30eedbf3cdcb28535b978ac42e7fc7e40fab14c47a987066c8c`
  - During every timed pass, all three distributions additionally produced bit-identical anti-DCE structural sink checksums (e.g., `24,596,469` on `s8`, `5,879,562` on `s2`/`s5`, `317,217,758` on `s6`, `15,759` on `s9`).

### 6.2 Benchmarking Methodology

1. **Full JVM Process Isolation:** Every trial launches a fresh OpenJDK 8 JVM process so JIT profiles, classloading, G1GC heap regions, and static `DFA[]` caches cannot leak between distributions.
2. **Latin-Square Round Rotation:** Rounds rotate execution order (`[org.antlr, tvl, me.sunlan]`, `[tvl, me.sunlan, org.antlr]`, `[me.sunlan, org.antlr, tvl]`, …) across 3 rounds (5 rounds for Cold Start) to cancel thermal or cloud-host temporal drift.
3. **Comprehensive Telemetry per Pass:** Wall-clock pass latency (`System.nanoTime()`), per-pass throughput (`MiB/s`), per-file latency percentiles (`P50`, `P95`, `P99`), exact thread-level byte allocation (`com.sun.management.ThreadMXBean.getThreadAllocatedBytes`, divided by 2²⁰ for `MiB`), G1GC total pause time & collection count (`GarbageCollectorMXBean`), and live retained DFA heap delta (post-3×`System.gc()` heap after warmup minus baseline heap before parsing, in `MiB`).
4. **Apples-to-Apples Primary Comparison + Separate Opt-In Reporting:** Primary comparisons always hold token-channel semantics identical across all three distributions (`discardOffChannel=false`). `me.sunlan:4.13.2.22`'s opt-in `CommonTokenStream.setDiscardOffChannelTokens(true)` (which discards hidden-channel whitespace/comments during lexing when callers do not need comments/formatting) is reported separately as `sunlan_discard` and excluded from primary geometric means and round-win counts.

### 6.3 Master 9-Scenario Results Table (OpenJDK 8)

All primary figures report the pooled **median** across isolated-JVM measurement passes (`N = rounds × measure_passes`), alongside paired per-round win counts (`me.sunlan` JVM median vs. opponent JVM median). *(Note: `Throughput (MiB/s)` in Section 6.4 reports the pooled median of per-pass throughputs; on even-`N` scenarios such as S4 and S8, averaging the two middle reciprocal throughputs can differ slightly from `corpus_MiB / median_s`.)*

| Scenario | Corpus (Files / Size) | `org.antlr:4.13.2` Med ms (Alloc MiB) | `tvl:4.9.0` Med ms (Alloc MiB) | `me.sunlan:4.13.2.22` Med ms (Alloc MiB) | `me.sunlan` vs. `org.antlr` (Speed / Alloc) | `me.sunlan` vs. `tvl` (Speed / Alloc) | `tvl` vs. `org.antlr` (Speed) | Round Wins (`me.sunlan` vs. `org.antlr` / `tvl`) |
| :--- | :--- | ---: | ---: | ---: | :---: | :---: | :---: | :---: |
| **S1: Serial Lexing (Warm)** | Full JDK 8 (17,689 / 181.37 MiB) | 3,779.9 ms (2,015.5 MiB) | 4,645.2 ms (2,012.8 MiB) | **2,536.6 ms (443.3 MiB)** | **1.49× / −78.0%** | **1.83× / −78.0%** | 0.81× | 3/3 · 3/3 |
| **S2: Two-Stage Parse, Tree ON (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 3,092.2 ms (1,208.2 MiB) | 3,982.6 ms (2,092.1 MiB) | **1,937.8 ms (645.4 MiB)** | **1.60× / −46.6%** | **2.06× / −69.1%** | 0.78× | 3/3 · 3/3 |
| **S3: Two-Stage Parse, Tree OFF (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 2,553.2 ms (736.1 MiB) | 3,265.4 ms (1,620.0 MiB) | **1,333.7 ms (449.0 MiB)** | **1.91× / −39.0%** | **2.45× / −72.3%** | 0.78× | 3/3 · 3/3 |
| **S4: Default `LL(*)` Parse, Tree ON (Warm)** | `java/` (1,869 / 29.76 MiB) | 10,935.6 ms (5,214.1 MiB) | 16,795.8 ms (10,030.9 MiB) | **4,709.5 ms (843.3 MiB)** | **2.32× / −83.8%** *(1.78× warmed pass `M1`)* | **3.57× / −91.6%** *(3.26× warmed pass `M1`)* | 0.65× | 3/3 · 3/3 |
| **S5: Parallel 2-Thread Parse, Tree ON (Warm)** | `java+javax` (3,890 / 54.64 MiB) | 1,721.0 ms (1,208.2 MiB) | 2,190.7 ms (2,092.1 MiB) | **1,145.7 ms (645.4 MiB)** | **1.50× / −46.6%** | **1.91× / −69.1%** | 0.79× | 3/3 · 3/3 |
| **S6: Parse + 100% `ParseTreeWalker` (Warm)** | `java/` (1,869 / 29.76 MiB) | 2,261.7 ms (627.7 MiB) | 3,319.2 ms (1,084.7 MiB) | **2,047.1 ms (377.2 MiB)** | **1.10× / −39.9%** | **1.62× / −65.2%** | 0.68× | 2/3 · 3/3 |
| **S7: Cold-Start Parse (0 Warmup, 5 Rds)** | `java/` (1,869 / 29.76 MiB) | 5,988.1 ms (1,740.3 MiB) | 5,575.4 ms (1,847.6 MiB) | **3,037.9 ms (430.3 MiB)** | **1.97× / −75.3%** | **1.84× / −76.7%** | **1.07×** | 5/5 · 5/5 |
| **S8: Full JDK 8 Two-Stage Parse (Warm)** | Full JDK 8 (17,689 / 181.37 MiB) | 10,778.6 ms (4,912.2 MiB) | 17,913.1 ms (8,622.9 MiB) | **6,826.4 ms (2,691.3 MiB)** | **1.58× / −45.2%** | **2.62× / −68.8%** | 0.60× | 3/3 · 3/3 |
| **S9: `Java8Spec` Heavy-LL Parse (Warm)** | `java/lang/reflect` (32 / 0.30 MiB) | 5,075.9 ms (1,883.9 MiB) | 1,347.5 ms (531.4 MiB) | **611.0 ms (72.0 MiB)** | **8.31× / −96.2%** | **2.21× / −86.4%** | **3.77×** | 3/3 · 3/3 |
| **Geometric Mean (All 9 Scenarios)** | — | `1.00×` / `1.00×` | `0.91×` / `1.31×` | — | **`1.97×` / −70.1%** | **`2.17×` / −77.2%** | `0.91×` | **28/29 · 29/29** |
| **Geometric Mean (`Java8LR` S1–S8 Only)** | — | `1.00×` | `0.76×` | — | **`1.65×`** | **`2.17×`** | `0.76×` | **25/26 · 26/26** |

> **Estimator Sensitivity & Cloud-Host Variance Disclosure.** Computing geometric means over **per-JVM medians** (one median per isolated JVM, `n = 3` or `5`) rather than pooled passes yields very close aggregate results: **`1.92×`** vs. `org.antlr:4.13.2` and **`2.09×`** vs. `tvl:4.9.0` across all 9 scenarios (`1.60×` / `2.09×` across `Java8LR` S1–S8). Individual scenarios with elevated cloud-host jitter shift in both directions under per-JVM medians: **S2** (`org.antlr` CV `24.0%`, `me.sunlan` CV `25.9%`) moves from `1.60×` pooled to `1.31×` per-JVM (`2.06× → 1.75×` vs. `tvl`); **S3** (`org.antlr` CV `23.5%`) moves from `1.91×` to `1.75×`; conversely, **S8** (`me.sunlan` CV `20.4%`) strengthens from `1.58×` pooled to **`1.73×`** per-JVM (`2.62× → 2.48×` vs. `tvl`). Heap-allocation and retained-DFA figures are deterministic (`< 0.1%` CV across all rounds).

### 6.4 Deep-Dive Analysis by Workload Category

#### A. Lexing & Memory Bandwidth (Scenario 1: Full 17,689-File JDK 8, 24.46M Tokens)

| Distribution | Throughput (MiB/s) | Median ms (Mean / CV) | Per-File P50 / P95 / P99 (ms) | Heap Alloc (B/char) | Median G1GC Pause (Count) | Retained DFA Heap |
| :--- | ---: | ---: | :---: | ---: | ---: | ---: |
| `org.antlr:4.13.2` | 47.98 | 3,779.9 (3,908.1 / 7.4%) | 0.080 / 0.869 / 2.006 | 2,015.48 MiB (11.11) | 7.0 ms (3.0×) | 0.09 MiB |
| `tvl:4.9.0` | 39.05 | 4,645.2 (4,695.4 / 4.9%) | 0.101 / 1.073 / 2.425 | 2,012.78 MiB (11.10) | 7.0 ms (3.0×) | 0.09 MiB |
| **`me.sunlan:4.13.2.22`** | **71.50** | **2,536.6** (2,995.1 / 36.8%) | **0.049 / 0.582 / 1.653** | **443.33 MiB (2.44)** | **0.0 ms (0.0×)** *(mean 1.6 ms)* | 0.33 MiB |
| `sunlan_discard` *(opt-in)* | 66.10 | 2,743.9 (3,043.2 / 28.6%) | 0.056 / 0.605 / 1.558 | **304.08 MiB (1.68)** | **0.0 ms (0.0×)** | 0.34 MiB |

- `me.sunlan:4.13.2.22` reaches **71.50 MiB/s** (**1.49×** `org.antlr`, **1.83×** `tvl:4.9.0`) while slashing allocation by **−78.0%** (`11.11 → 2.44 B/char`) and cutting per-pass G1GC pauses to a **`0.0 ms` median** (`1` young GC every 3 passes, mean `1.6 ms`, vs. `3` collections / `7.0 ms` median every pass for `org.antlr` and `tvl:4.9.0`). Zero-copy `CodePointStringCharStream` avoids copying the 181.37 MiB corpus, dual-mode packed `TokenList` defers `CommonToken` object creation across all 24.46 million tokens, and `AsciiSelfLoopSnapshot` scans identifier/whitespace/numeric runs via 64-bit ASCII bitmasks.
- **Honest Variance Note:** Three of the 9 passes of `me.sunlan`—specifically pass `M[1]` of each round (`3,941.6`, `5,252.8`, and `3,867.0 ms`, coinciding with the periodic young G1GC pass and transient host jitter)—spiked, raising pooled CV to `36.8%`, while all 3 per-JVM round medians remained tightly clustered (`2,536.6`, `2,596.3`, `2,248.8 ms` vs. `org.antlr`'s `3,752.3`, `3,664.3`, `4,311.0 ms`). `sunlan_discard` cut allocation by another **−31.4%** (`304.08 MiB`, `1.68 B/char`) because 8.48 million hidden whitespace/comment tokens were never even buffered, though its median wall time was slightly noisier (`2,743.9 ms`, due to a slow Round 2 JVM at `4,036.9 ms`; Round 1 & 3 medians were `2,743.9` and `2,632.1 ms`).

#### B. Full-Scale Production Parsing, Retained DFA Memory & Opt-In Off-Channel Discarding (Scenarios 2, 3, 5, 8)

On the flagship **Scenario 8 (Full 17,689-file JDK 8 `src.zip`, 181.37 MiB, Two-Stage `SLL→LL`, Tree ON)**:

| Distribution | Throughput (MiB/s) | Median ms (Mean / CV) | Per-File P50 / P95 / P99 (ms) | Heap Alloc (B/char) | Median G1GC Pause (Count) | Retained Live DFA Heap |
| :--- | ---: | ---: | :---: | ---: | ---: | ---: |
| `org.antlr:4.13.2` | 16.87 | 10,778.6 (11,441.4 / 16.5%) | 0.200 / 2.638 / 6.146 | 4,912.21 MiB (27.08) | 25.0 ms (4.0×) | 213.56 MiB |
| `tvl:4.9.0` | 10.13 | 17,913.1 (17,732.0 / 10.0%) | 0.285 / 4.321 / 11.135 | 8,622.94 MiB (47.54) | 52.5 ms (7.5×) | 119.13 MiB |
| **`me.sunlan:4.13.2.22`** | **26.67** | **6,826.4** (7,338.4 / 20.4%) | **0.113 / 1.607 / 4.166** | **2,691.34 MiB (14.84)** | **18.0 ms (3.0×)** | **108.51 MiB (−49.2%)** |
| `sunlan_discard` *(opt-in)* | **29.51** | **6,147.5** (6,150.4 / 7.3%) | **0.105 / 1.435 / 3.708** | **2,478.33 MiB (13.66)** | **15.5 ms (2.5×)** | 108.52 MiB |

- **Speed & Tail Latency:** `me.sunlan:4.13.2.22` parses the entire 17,689-file JDK 8 standard library in **6.83 s** (`26.67 MiB/s`, **1.58×** pooled / **1.73×** per-JVM vs. `org.antlr`, **2.62×** vs. `tvl:4.9.0`), slashing per-file median latency (`0.200 → 0.113 ms`) and P99 tail latency (`6.146 → 4.166 ms`, **−32.2%**).
- **Opt-In `setDiscardOffChannelTokens(true)`:** On full JDK 8 parsing (Scenario 8, low `7.3%` CV), where 34.7% of all tokens (8,480,462 of 24,455,229) are hidden whitespace/comments, enabling `setDiscardOffChannelTokens(true)` pushes `me.sunlan:4.13.2.22` to **29.51 MiB/s (`6,147.5 ms`, 1.75× `org.antlr`, 2.91× `tvl:4.9.0`)** and **2,478.33 MiB (−49.5% vs. `org.antlr`)**—a clean **+11.0% additional speedup** and **−7.9% allocation drop** for compilers/linters that do not consume hidden comments. On the smaller, noisier `java+javax` runs, allocation drops consistently (`S2`: `594.13 MiB`, `−7.9%` vs. default `me.sunlan`; `S3`: `397.87 MiB`, `−11.4%`), while wall-clock timing is jitter-dominated (`S2`: `1,650.0 ms` pooled [`1.87×` vs. `org.antlr`] vs. `2,497.8 ms` per-JVM at `36.3%` CV; `S3`: `1,397.3 ms` [`0.95×` vs. default `me.sunlan`] at `55.9%` CV).
- **Tree-OFF Validation / Streaming (Scenario 3):** When `setBuildParseTree(false)` removes parse-tree construction overhead, `me.sunlan`'s parser engine speedup widens to **1.91× vs. `org.antlr`** (`1,333.7 ms` vs. `2,553.2 ms`, `40.97 MiB/s`) and **2.45× vs. `tvl:4.9.0`** (`3,265.4 ms`), while `tvl:4.9.0`'s warm-path allocation bottlenecks stand out even more sharply (`+120.1%` more allocation than `org.antlr`).
- **Multi-Threaded Scaling (Scenario 5, 2 Threads on 2-vCPU VM):** All three distributions scale well across 2 threads sharing the static `DFA[]` cache (`org.antlr`: `3,092.2 → 1,721.0 ms` [`1.80×`]; `tvl:4.9.0`: `3,982.6 → 2,190.7 ms` [`1.82×`]; `me.sunlan`: `1,937.8 → 1,145.7 ms` [`1.69×` pooled; `2.06×` using per-JVM S2 medians]), with `me.sunlan:4.13.2.22` maintaining a **1.50× lead over `org.antlr`** (`47.69 vs. 31.75 MiB/s`) and **1.91× over `tvl:4.9.0`** (`24.94 MiB/s`) with lock-free `DFAState.fastEdges` reads and identical `−46.6%` / `−69.1%` allocation savings.

#### C. Default `PredictionMode.LL` Out-of-the-Box Experience (Scenario 4)

Most ANTLR 4 users never implement manual two-stage `SLL → BailErrorStrategy → LL` boilerplate; they run with ANTLR's default `PredictionMode.LL`. On `jdk8-src/java` (1,869 files, 29.76 MiB):

- **`org.antlr:4.13.2`:** `10,935.6 ms` (`2.82 MiB/s` per-pass median; `2.72 MiB/s` from `corpus / median_s`), `5,214.09 MiB` (`175.19 B/char`), P99 `76.21 ms`, retained DFA `62.62 MiB`.
- **`tvl:4.9.0`:** `16,795.8 ms` (`1.78 MiB/s`, `0.65×`), `10,030.85 MiB` (`337.03 B/char`, **+92.4%**), P99 `127.11 ms`, retained DFA `38.04 MiB`.
- **`me.sunlan:4.13.2.22`:** **`4,709.5 ms` (`6.32 MiB/s`, `2.32×` vs. `org.antlr`, `3.57×` vs. `tvl:4.9.0`)**, **`843.35 MiB` (`28.34 B/char`, −83.8% vs. `org.antlr`, −91.6% vs. `tvl:4.9.0`)**, P99 **`29.99 ms` (−60.6%)**, retained DFA **`36.16 MiB` (−42.3%)**.

Because `PredictionMode.LL` performs full-context tracking across deep left-recursive expressions, `me.sunlan:4.13.2.22` delivers **6.18× lower heap allocation than `org.antlr:4.13.2`** and **11.89× lower heap allocation than `tvl:4.9.0`** out of the box.

> **Warmup-Progression Caveat (`warmup=1, measure=2`).** Under Scenario 4's single warmup pass, `me.sunlan` reached steady state by pass `M0` (`3.57–5.13 s` vs. `M1` `4.19–5.47 s`), whereas `org.antlr:4.13.2` was still stabilizing across `M0 → M1` in all 3 JVMs (`13.0–14.0 s → 8.3–8.9 s`, pooled CV `25.3%`), as was `tvl:4.9.0` (`17.9–19.2 s → 15.0–15.7 s`). Restricting strictly to the fully warmed **`M1` pass** yields medians of `8,469.6 ms` (`org.antlr`), `15,474.8 ms` (`tvl:4.9.0`), and **`4,751.4 ms` (`me.sunlan`)**—a **`1.78×`** steady-state speedup over `org.antlr:4.13.2` and **`3.26×`** over `tvl:4.9.0`, alongside the same deterministic `−83.8%` / `−91.6%` allocation savings.

#### D. Honest Trade-Off Stress Test: Parse + Exhaustive 100% `ParseTreeWalker` (Scenario 6)

Scenario 6 intentionally stress-tests `me.sunlan:4.13.2.22`'s `LazyTerminalChildList` optimization by immediately walking 100% of every parse tree via `ParseTreeWalker.DEFAULT.walk(...)` and reading every `TerminalNode`'s token type and every `ParserRuleContext`'s rule index (`sink = 317,217,758` identical across all three):

- **`org.antlr:4.13.2` (recursive walker, eager `TerminalNodeImpl`):** `2,261.7 ms`, `627.73 MiB` (`21.09 B/char`), median GC `3.0 ms`.
- **`tvl:4.9.0` (iterative walker, eager `TerminalNodeImpl`):** `3,319.2 ms` (`0.68×`), `1,084.69 MiB` (`36.44 B/char`), median GC `6.0 ms`.
- **`me.sunlan:4.13.2.22` (iterative walker, lazy `TerminalNodeImpl`):** **`2,047.1 ms` (`1.10×` vs. `org.antlr`, `1.62×` vs. `tvl:4.9.0`)**, **`377.23 MiB` (`12.67 B/char`, −39.9% vs. `org.antlr`, −65.2% vs. `tvl:4.9.0`)**, median GC **`0.0 ms`** *(mean `1.3 ms`)*.

**Why the Speedup Narrows Here (2/3 Round Wins vs. `org.antlr`):** Walking every single terminal forces `ParserRuleContext.getChild(i)` / `LazyTerminalChildList.materializeAt(...)` to materialize every deferred `TerminalNodeImpl` during the walk, and `me.sunlan`'s stack-safe iterative `ParseTreeWalker` pushes nodes onto a heap `ArrayDeque` + `IntegerStack` rather than the JVM call stack (unlike `org.antlr`'s recursive `ParseTreeWalker.DEFAULT`, which throws `StackOverflowError` on deeply nested inputs). Even under this worst-case traversal pattern, `me.sunlan:4.13.2.22` remains **10% faster** than `org.antlr:4.13.2` (winning 2 of 3 paired rounds; Round 3 was `2,310.7` vs. `2,261.7 ms`), **62% faster** than `tvl:4.9.0`, and **39.9% lighter on heap allocation**.

#### E. Cold-Start Performance (Scenario 7: 0 Warmup, 5 Isolated JVMs)

For CLI tools, build-step linters, serverless functions, and test suites that start a fresh JVM with an empty DFA cache:

- **`org.antlr:4.13.2`:** `5,988.1 ms` (`4.97 MiB/s`), `1,740.26 MiB` (`58.47 B/char`), G1GC `431.0 ms` (11×), P99 `51.03 ms`.
- **`tvl:4.9.0`:** `5,575.4 ms` (`5.34 MiB/s`, **`1.07×` vs. `org.antlr`**, 4/5 rounds), `1,847.55 MiB` (`62.08 B/char`), G1GC `338.0 ms` (9×), P99 `46.40 ms`.
- **`me.sunlan:4.13.2.22`:** **`3,037.9 ms` (`9.80 MiB/s`, `1.97×` vs. `org.antlr`, `1.84×` vs. `tvl:4.9.0`, 5/5 wins)**, **`430.34 MiB` (`14.46 B/char`, −75.3% vs. `org.antlr`, −76.7% vs. `tvl:4.9.0`)**, G1GC `277.0 ms` (8×), P99 **`26.24 ms` (−48.6%)**.

Notably, Scenario 7 is one of only two scenarios where `tvl:4.9.0` edges out `org.antlr:4.13.2` (`1.07×`), because its faster cold ATN closure and tail-call elimination outweigh its warm-path allocation bottlenecks when DFAs are initially empty. `me.sunlan:4.13.2.22` cuts cold-start time nearly in **half** (`1.97×`) and cuts cold heap allocation by **4.04×** (`−75.3%`) because its compact bytecode JIT-compiles faster, its dense `ATN.Ll1Table` and `ATN.precedenceLL1` tables are statically seeded via `ATNStaticSummary`, and its ATN/DFA construction combines pure-Java `OpenTableBase` sparse-cleared tables with internal HPPC primitive structures.

#### F. Heavy-ALL(\*) Non-Left-Factored Grammar Stress Test (Scenario 9: JLS SE 8 `Java8Parser.g4`)

Parsing `jdk8-src/java/lang/reflect` (32 files, 317,892 B, 15,572 tokens) with the unmodified official JLS SE 8 specification grammar (`Java8Lexer.g4` + `Java8Parser.g4`) forces repeated deep SLL→LL ambiguity resolution (`8` LL fallbacks in `org.antlr:4.13.2`; `7` in `tvl:4.9.0` and `me.sunlan:4.13.2.22`, producing bit-identical parse trees):

| Phase | Distribution | Median ms (Min–Max) | Speedup vs. `org.antlr` | Speedup vs. `tvl` | Heap Alloc (B/char) | Median G1GC Pause | Retained DFA Heap |
| :--- | :--- | ---: | :---: | :---: | ---: | ---: | ---: |
| **Warm Parse (6 passes, 3 JVMs)** | `org.antlr:4.13.2` | 5,075.9 (4,289.6–5,371.6) | `1.00×` | — | 1,883.94 MiB (6,214.2) | 193.5 ms (3.5×) | 50.57 MiB |
| | `tvl:4.9.0` | 1,347.5 (1,200.3–1,593.3) | **3.77×** | `1.00×` | 531.37 MiB (1,752.7, −71.8%) | 2.0 ms (0.5×) | 16.06 MiB (−68.2%) |
| | **`me.sunlan:4.13.2.22`** | **611.0** (568.4–693.8) | **8.31×** | **2.21×** | **72.01 MiB (237.5, −96.2%)** | 3.5 ms (0.5×) | **15.48 MiB (−69.4%)** |
| **Cold Warmup Pass (3 isolated JVMs)** | `org.antlr:4.13.2` | 50,352.7 (48,423.6–56,360.0) | `1.00×` | — | 11,123.08 MiB | 15,761.0 ms | 50.57 MiB |
| | `tvl:4.9.0` | 6,506.0 (5,902.1–6,674.7) | **7.74×** | `1.00×` | 1,300.93 MiB (−88.3%) | 242.0 ms | 16.06 MiB (−68.2%) |
| | **`me.sunlan:4.13.2.22`** | **3,735.7** (3,642.2–4,041.2) | **13.48×** | **1.74×** | **208.27 MiB (−98.1%)** | **136.0 ms** | **15.48 MiB (−69.4%)** |

On this classic ALL(\*) stress grammar, the contrast is pronounced:
- `org.antlr:4.13.2` spends **50.35 s** (15.76 s in G1GC alone) and allocates **11,123.1 MiB (10.86 GiB)** of heap just to warm up on 32 files, then still requires **5.08 s** and **1,883.9 MiB (1.84 GiB)** per warm pass (P99 file latency: `916.70 ms`).
- `tvl:4.9.0` demonstrates the enduring value of Harwell's core ALL(\*) algorithms: **7.74× faster cold** (`6.51 s`), **3.77× faster warm** (`1.35 s`), and **−68.2% smaller DFA heap** (`16.06 MiB`).
- **`me.sunlan:4.13.2.22`** advances that algorithmic core much further: **13.48× faster cold** (`3.74 s`, **−98.1% cold allocation** — 53.4× less heap allocation), **8.31× faster warm** (`611.0 ms`, **2.21× faster than `tvl:4.9.0`**), **−96.2% warm allocation** (`72.01 MiB` vs. `1,883.94 MiB` — **26.2× less heap allocation**), P99 file latency cut from `916.70 ms` to **`133.05 ms` (−85.5%)**, and retained DFA heap reduced by **−69.4%** (`15.48 MiB`).

---

## 7. Decision Framework & Engineering Recommendations

Choosing the right ANTLR 4 distribution depends on your project's target languages, JVM baseline, grammar features, and performance envelope. The bullets below describe the published `4.13.2.22` scorecard. Tag `4.13.2.23` already publishes JPMS `Automatic-Module-Name` and still uses Unicode 9.0. This source line generates Unicode 16.0 property tables from `icu4j:77.1` and attaches a tool `complete` classifier on every `package`, so Unicode 10.0–15.0 coverage, a JPMS name, and a `complete` JAR are not, by themselves, reasons to prefer `org.antlr:4.13.2` over the current tree. Grammar `caseInsensitive` and ATN Serialization v4 remain upstream-only.

### Choose `me.sunlan:4.13.2.22` when:
- **You target Java (JDK 8+) and performance, latency, or memory footprint matters** — compilers (such as Apache Groovy's Parrot parser), SQL/DSL engines, static analyzers, IDE language servers, high-throughput log/query parsers, or CLI tools sensitive to cold start.
- **You run on a pure JDK 8 build toolchain** and cannot adopt `org.antlr:4.13.2`'s JDK 11+ tool requirement.
- **You are currently on `com.tunnelvisionlabs:4.9.0` (on Java 8+).** `me.sunlan:4.13.2.22` is an **actively maintained, 100% public-type-compatible successor** that wins 29/29 runtime benchmark rounds against `tvl:4.9.0` (`2.17×` pooled / `2.09×` per-JVM geometric mean speedup, `−77.2%` heap allocation), trading only a larger runtime JAR (`827.8 KiB` vs. `418.2 KiB`), modular-only packaging, and ~0.26–0.41 s of one-time JDK 8 build-time analysis.
- **You want production hardening** without sacrificing standard ANTLR 4 semantics: stack-safe iterative `ParseTreeWalker.DEFAULT`, static predicate safety warnings (Warnings 206 & 207), bare `\r` lexer line-ending tracking, `@leftfactor` / `baseContext`, opt-in `setDiscardOffChannelTokens(true)`, `ResilientErrorStrategy`, or `MSLLParserInterpreter`.

### Choose `org.antlr:4.13.2` when:
- **You need multi-language code generation** (C++, C#, Go, Python 3, TypeScript, JavaScript, Dart, PHP, Swift) from a single `.g4` grammar.
- **You rely on upstream-only features:** grammar and lexer-rule `options { caseInsensitive=true; }`, Unicode 10.0–15.0 character properties (e.g., modern emoji/script blocks beyond Unicode 9.0), ATN Serialization v4 compatibility with third-party tools, JPMS `Automatic-Module-Name: org.antlr.antlr4.runtime`, or an official `:complete` uber-JAR.
- **Minimal runtime JAR size (`318.7 KiB`) or zero API friction** with existing upstream tutorials, StackOverflow snippets, and third-party `org.antlr:antlr4-runtime` plugins outweighs a `1.1×–8.3×` throughput (`1.5×–8.3×` outside exhaustive full-tree walking) and `39%–96%` allocation advantage.

### Choose `com.tunnelvisionlabs:4.9.0` only when:
- **You are strictly constrained to Java 6 or Java 7** (classfile major `50`). In Java 8+ environments, `me.sunlan:4.13.2.22` supersedes `tvl:4.9.0` on maintainability (6 years unmaintained), across all 9 runtime lexing/parsing benchmarks, and on overall heap allocation and parser DFA retention.

---

## Appendix: Reproducibility & Artifact Manifest

### Locked Maven Central Artifact SHA-256 Checksums

| Artifact | SHA-256 |
| :--- | :--- |
| `org.antlr:antlr4-runtime:4.13.2` | `dd3e8a13a2d669bf84fb8d834de35ce4875f27157698d206241ec8488aadcaf7` |
| `org.antlr:antlr4:4.13.2` | `e6f0b10d2ad206f338afe16867fc47148b6729d6e3a260ea28379b91f03a3657` |
| `com.tunnelvisionlabs:antlr4-runtime:4.9.0` | `e4193ba8034cedf920905bdb318b8a5097d767f999f87ba97a4298de69f3ffab` |
| `com.tunnelvisionlabs:antlr4:4.9.0` | `c4634458bc4a9d5751979e93314df4991abf5fa061057c9263256e9503e1cc3b` |
| `me.sunlan:antlr4-runtime:4.13.2.22` | `1560ae8adaf92f0e3eada0dd15721d0c9eb722f9be06e65d878c2a2b4a247728` |
| `me.sunlan:antlr4:4.13.2.22` | `684856f6ebc2abb7c374e6787276ee97bc14ff4e04e47bd56646b6554b57e581` |

### Exact Benchmark Inputs & Configuration

- **Primary Grammar (`Java8LR`):** [`antlr/grammars-v4` @ `cbfe705dea`](https://github.com/antlr/grammars-v4/tree/cbfe705dea/java/java) (`java/java/JavaLexer.g4`, `java/java/JavaParser.g4`), unmodified.
- **Secondary Grammar (`Java8Spec`):** [`antlr/grammars-v4` @ `ba8d2be620`](https://github.com/antlr/grammars-v4/tree/ba8d2be620/java/java8) (`java/java8/Java8Lexer.g4`, `java/java8/Java8Parser.g4`), unmodified.
- **Java 8 Source Corpus:** Ubuntu 24.04 package `openjdk-8-source` (`/usr/lib/jvm/java-8-openjdk-amd64/src.zip`, 17,690 `.java` files, 181.46 MiB; 17,689 files parsed after excluding `CompactSyntax.java` for JLS §3.3 pre-lex `\u005cn`).
- **Runtime JVM:** OpenJDK `1.8.0_514` (`build 25.514-b01`), flags `-Xms1g -Xmx2g -XX:+UseG1GC`.
- **Tool Benchmark JVMs:** OpenJDK `1.8.0_514` (`tvl:4.9.0`, `me.sunlan:4.13.2.22`) and OpenJDK `21.0.13.0.3` (`org.antlr:4.13.2`, `tvl:4.9.0`, `me.sunlan:4.13.2.22`), flag `-Xmx1g`, 5 rotated isolated JVMs per grammar.
