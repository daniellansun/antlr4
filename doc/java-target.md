# Java Target

The **Java target** is the sole bundled runtime and code-generation target in this repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**). All published JARs target **Java 8+** (bytecode classfile major `52`, compiled with `-Werror`). CI builds with Zulu JDK 8 and Maven `3.9.16` (also bundled via `./mvnw` / `mvnw.cmd`) on Linux (`ubuntu-24.04`) and Windows (`windows-2025`), and runs `mvn verify` (Surefire unit tests + Failsafe OSGi/packaging ITs) across **JDK 8, 11, 17, 21, and 25** plus GraalVM Community 25 JVM & Native Image CLI. Cross-JDK performance verification runs on OpenJDK 8, OpenJDK 17, and OpenJDK 25 (including downstream Apache Groovy verification).

---

## Artifacts Published for Java

| Maven Coordinate | Role |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.24` | Pure-Java, zero-dependency runtime library (`880.5 KiB`, `901,630 B`, `378` classes on `4.13.2.24`; `1,511.6 KiB` / `1.48 MiB`, `1,547,850 B`, `574` classes on `4.13.2.25-SNAPSHOT`; `0` HPPC/shaded classes; `Automatic-Module-Name: org.antlr.antlr4.runtime`). On `4.13.2.25-SNAPSHOT`, directly owns `@NotNull`, `@Nullable`, and `NullUsageProcessor` (with full `-sources.jar`/`-javadoc.jar` parity and `0` duplicate classes), ships OSGi Core R7/R8 `-noimport:=true` + optional `org.antlr.v4.gui`/`javax.*` manifest headers (`Provide-Capability: me.sunlan.antlr4.runtime`), and includes `META-INF/gradle/incremental.annotation.processors` (`RuleDependencyProcessor,aggregating`). |
| `me.sunlan:antlr4:4.13.2.24` | ANTLR 4 tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, Unicode 16.0 property tables (`icu4j:77.1` `<scope>provided</scope>`), and `JavaTarget` code generator (`Automatic-Module-Name: org.antlr.antlr4`); on `4.13.2.25-SNAPSHOT`, adds the `ToolFileSystem` virtual filesystem SPI, `org.antlr.v4.gui.Interpreter`, direct `.g4` frontend (`DirectG4Parser` / `DirectG4RuleParser` / `DirectG4ElementParser` / `DirectLeftRecursiveRuleAnalyzer`), 64 KiB chunked `DirectUtf8FileWriter`, zero-reflection `ToolOptionDispatcher`, and bundled GraalVM `native-image` metadata (`META-INF/native-image/me.sunlan/antlr4/*` + `-Pnative-image`). Runs natively on **Java 8+** with a **`2.71 MiB` 5-JAR** tool classpath on `4.13.2.24` (`3.52 MiB` / `3,685,835 B` on `4.13.2.25-SNAPSHOT`, where modular `antlr4` JAR is `1,647.4 KiB` / `1.61 MiB` / `1,686,911 B` / `705` classes with binary `unicodedata.bin` shrinking `org/antlr/v4/unicode/*` by `87.7%` to `81,657 B` / `79.7 KiB`, vs. **Java 11** / `15.75 MiB` for `org.antlr:4.13.2`). Maven Central publishes the modular JARs (recommended for library and build-tool dependencies) alongside the standalone zero-ICU CLI classified artifact `me.sunlan:antlr4:<version>:complete` (`3.54 MiB` / `3,621.6 KiB`, `3,708,566 B`, `1,542` classes, `Automatic-Module-Name: org.antlr.antlr4.complete`, matching upstream `org.antlr:antlr4:<version>:complete`, with bundled BSD-3-Clause third-party notices on `4.13.2.25-SNAPSHOT`). |
| `me.sunlan:antlr4-maven-plugin:4.13.2.24` | Parallel-safe (`threadSafe = true`) Maven plugin (`72.6 KiB` / `74,304 B`, `17` classes on `4.13.2.25-SNAPSHOT`) for compiling `.g4` grammars during builds with a plain-UTF-8 SHA-256 `dependencies.properties` v2 incremental cache; on `4.13.2.25-SNAPSHOT`, adds pure Java 8 NIO `GrammarFileScanner`, first-class parameters `splitParser`, `flatCst`, `greenCst`, `staticLexerDfa`, `staticParserDfa`, `boundedLl2`, `perfLint`, `diagAmbiguity`, `compileErrorMessages`, `checkErrorMessages`, `requireFullCoverage`, `genAst`, `astSpec`, `preserveUnchangedOutputs`, SHA-256 `.messages`/`.ast` spec tracking, and automatic execution-scoped stale/deleted-grammar output pruning (`Automatic-Module-Name: org.antlr.antlr4.maven.plugin`). |
| `me.sunlan:antlr4-annotations:4.13.2.24` | On `4.13.2.24`, separate JAR providing `@NotNull` / `@Nullable` and `NullUsageProcessor` (`<optional>true</optional>`). On `4.13.2.25-SNAPSHOT`, converted to a transitional Maven **POM-only `<relocation>`** pointing to `me.sunlan:antlr4-runtime` (zero duplicate classes, zero JPMS/OSGi split packages; planned for retirement in `4.14.0`). |

---

## Java Target Highlights in This Fork

Measured horizontally on **`me.sunlan:4.13.2.24`** against **`org.antlr:4.13.2`** and **`com.tunnelvisionlabs:4.9.0`** on OpenJDK 8 (and verified vertically across OpenJDK 8, 17, and 25 against `4.13.2.23`):

* **Opt-in Java codegen passes (`JavaTarget` + `JavaOutputModelOptimizer` & companions):** On tag `4.13.2.24`, `JavaTarget` enables **22** fork `Target.supports*` flags (all defaulting to `false` on `Target` and enabled exclusively in `JavaTarget`, including `supportsDirectPrecedenceCheck`, `supportsFastLeftRecursiveRule`, `supportsDirectPrecedenceSwitch`, `supportsCompactListenerAndVisitor`, and `supportsCompactControlFlow` with `getCompactLineWidth() = 220`). On unmodified upstream Java 8 grammars compiled with OpenJDK 8 `javac`, those 22 passes cut `JavaParser` source lines by **72.0%** (`10,268 → 2,873`), total method bytecode by **44.7%** (`36,992 B → 20,474 B`), top-level `.class` size by **23.5%** (`121,282 B → 92,841 B`; `−7.3%` across all `.class` files), and methods exceeding HotSpot C2's 325-byte `FreqInlineSize` threshold by **86.1%** (`36 → 5`). On the larger JLS SE 8 `Java8Parser`, source lines drop **71.7%** (`20,073 → 5,683`), bytecode drops **37.6%** (`66,344 B → 41,373 B`), `> 325 B` methods drop **66.1%** (`56 → 19`), and exact Modified-UTF-8 segmentation eliminates ATN string splitting (`2 → 0` split segments), while lexer LOC and bytecode drop **91.8% / 93.3%** and **93.3% / 93.9%** (`3 → 0` oversized methods). On `4.13.2.25-SNAPSHOT`, `Target` adds **`11`** more fork opt-in flags (**`33`** fork flags total on `Target`, **`34`** `supports*()` methods including base `supportsOverloadedMethods()`), and `JavaTarget` overrides **all `33`**—**`26` automatic** (`22` from `4.13.2.24` plus `supportsHugeRuleOutlining()`, `supportsCompactSwitchLowering()`, `supportsCompactRuleDispatch()` [`@since 4.13.2.25`], and `supportsSoftKeywords()`, activating only when a grammar declares `TOKEN_REF<text='...'>`) + **`7` CLI-gated opt-in**: `supportsSplitParser()` (`-split-parser`), `supportsBoundedLL2Dispatch()` (`-bounded-ll2`), `supportsFlatCst()` (`-flat-cst`), `supportsGreenCst()` (`-green-cst`), `supportsStaticLexerDfa()` (`-static-lexer-dfa`), `supportsStaticParserDfa()` (`-static-parser-dfa`), and `supportsAstProjection()` (`-gen-ast` / `-ast-spec`), further cutting `JavaParser` to `2,813` LOC (`−72.6%`) / `19,852 B` bytecode (`−46.3%`) and `Java8Parser` to `5,636` LOC (`−71.9%`) / `39,736 B` bytecode (`−40.1%`, `17` methods `> 325 B`).
* **High-throughput, low-allocation runtime:** Across 9 isolated-JVM OpenJDK 8 benchmarks on JDK 8's `src.zip` (17,689 `.java` files, 181.37 MiB), `me.sunlan:4.13.2.24` achieves a **`2.39×`** geometric-mean speedup / **`−78.5%`** heap allocation over `org.antlr:4.13.2` and **`2.87×`** / **`−83.6%`** over `com.tunnelvisionlabs:4.9.0` (**`29 / 29` universal sweep** against both opponents)—powered by quiescence-gated `FlatLexerTable` (`90.00 MiB/s` / `1.96×` lexing, `−85.6%` alloc), 256-slot compact 8 B/token `TokenList` pages, split `TokenStreamCursor` + `CommonTokenStreamCursor` + `CodePointTokenBatcher`, unified monomorphic 32-byte `SmallChildList` + depth-64 hybrid `ParseTreeWalker.DEFAULT` (`1.68×` on 100% tree walking), bounded `ShadowFullDFA` (`4.01×` default `LL`, `33.03×` warm / `14.23×` cold `Java8Spec`), `PrecedenceLL1Analyzer`, Loom-aware `ThreadScratchPool`, **49.2% smaller** retained live DFA heap on full JDK 8 parsing (`108.50 MiB` vs. `213.71 MiB`), and zero-HPPC pure-Java tables (also beating `4.13.2.23` across **`33 / 33`** primary suite × JDK geometric means on OpenJDK 8, 17, and 25 in the [4.13.2.24 Cross-JDK Report](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)).
* **New on `4.13.2.25-SNAPSHOT`:** Adds native Unicode 16.0 `options { caseInsensitive = true; }`, automatic 31-bit `varint32` ATN promotion beyond 16-bit v3 limits (`ADDED_VARINT32_ENCODING`), read-only upstream ATN v4 deserialization (`ATNDeserializer.deserialize(int[])` and `.interp` auto-detection), complete production Javadoc (enforced with `-Werror` compiler and Javadoc checks, Maven Wrapper `./mvnw`, and `ToolPackagingIT`), **`99.33%` project line / `97.58%` branch / `99.74%` method coverage** (`98.89%` diff line / `92.23%` diff branch) across **`2,434` unit & Failsafe tests (`416` suites; `943/943` portable `runtime/Java` tests across JDK 8–25; `40,726` downstream Groovy tests passed with `0` failures)**, compact binary `unicodedata.bin` (`−87.7%` compressed `org/antlr/v4/unicode/*` payload vs. `4.13.2.24`), precompiled templates (`1.24×–1.31×` faster cold `Tool` vs. `4.13.2.24`, with a `32 MiB` deserialization cap) compounded by unified direct Java code emission (`DirectJavaCodeEmitter` + `St4JavaFragmentBridge`: `1.45×–1.60×` additional cold `Tool` speedup vs. pre-direct-emitter `4.13.2.25-SNAPSHOT`), the zero-ST4 / zero-ANTLR3-parser direct `.g4` frontend (`DirectG4Parser`, `DirectG4RuleParser`, `DirectG4ElementParser`, `DirectLeftRecursiveRuleAnalyzer`, `TargetProviderDiscovery`, `StGroupDebugState`, `ErrorFormatLoader`), and 64 KiB chunked `DirectUtf8FileWriter` (`359 → 357` ANTLR classes, `6/6` cross-JDK cold `Tool` sweep atop prior waves; `1.71×–2.59×` faster than `org.antlr:4.13.2` / `tvl:4.9.0` across `50/50` rounds), zero-backtracking `ANTLRParser.g` + zero-reflection `ToolOptionDispatcher` + bundled GraalVM `native-image` metadata & `-Pnative-image` profile, and the `ToolFileSystem` virtual filesystem SPI (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`). On the runtime and codegen side, adds `FlatLexerByteScanner` (`1.63×–1.81×` 8-bit CRLF lexing vs. `4.13.2.24`; `1.93×–2.21×` faster UTF-8 JSON byte-stream lexing vs. earlier `4.13.2.25-SNAPSHOT`), `CodePointByteFrontierScanner` + `FlatLexerCharChunkScanner`/`FlatLexerCharChunkMultilineWalker`, reactive SWAR zero-wrap `CharStreams.fromByteBuffer` & `CodePointBuffer.Builder.appendUtf8`/`finishUtf8` (`1.29×–1.76×` faster and `−61.5%` to `−62.0%` alloc vs. `fromStream`, accelerated a further `1.47×–1.77×` with up to `−55.56%` heap-mixed alloc), `SmallChildListWalker` (`1.18×–2.25×` `IterativeParseTreeWalker` vs. `4.13.2.24`), split-table ATN-verified `LexerKeywordTable` (`−41.6%` Java lexer DFA heap vs. unfactored lexer DFA; `1.10×–1.20×` faster full `17,689`-file warm lexing across JDK 8/17/25), zero-copy fixed literals in `CommonToken.getText()` + `TokenTextCache`, compact `FlatParserDfaTable` (`lookupCompiled` `34 B`, `warmMultiHit` `22 B`, `execDFASllWarmMulti` `269 B`) + single-pass SLL→LL conflict bypass, unrolled-scalar `DESC_CTRL_RANGE` exclusion / `O(n)` CRLF multiline / line-free / non-ASCII flat-lexer scanners with lazy `LineIndex`, `ContextFollowAnalyzer` + `MultiHopContextGuard`, cache-line-padded `ColdEdgeSingleFlight`, lazy `AtnAotRegistrySupport.AotState` (`−24 B` COOPS retained live ATN+DFA heap vs. eager `AtnOptRegistry` on earlier `4.13.2.25-SNAPSHOT`), iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream` (with configurable `setMaxBufferedTokens`), per-ATN `ATN.setMaxDfaStates`/`ATN.setMaxDfaBytes`, compact rule dispatch (`Target.supportsCompactRuleDispatch()`), contextual soft keywords (`TOKEN_REF<text='...'>`), compile-time parameterized template rules (`rule<T>`, `@inline`, `options { stdMacros = true; }`), `BoundedRepairErrorStrategy`/`DelimiterRecoveryTable`, compiled `.messages` catalogs (`-gen-error-messages`/`-check-error-messages`/`-compile-error-messages`/`-require-full-coverage`), `-diag-ambiguity`, `-perf-lint`, `-split-parser`, `-bounded-ll2` (including `BoundedLL2PrecedenceOptimizer`), AOT v2 `-static-lexer-dfa` / `-static-parser-dfa`, broadened `-flat-cst` 4-column SoA CST + `FlatCstPackedCursor.bindCompactPage` + lossless `FlatCstTriviaIndex` / `FlatCstTriviaBridge.readTokenMeta4` (`126 B`, `−7.47%` further `FlatCst` alloc; paired same-JVM `1.055×` 3-JDK geomean speedup and `−67.16%` heap vs. default `treeOn`; `1.131× / 1.142× / 1.029×` parse-only, `−74.6%` parse alloc, `−57.1%` CST heap, `4.44× / 4.11× / 2.98×` cursor walk vs. default `ParserRuleContext`; combined `-bounded-ll2 -flat-cst` `1.11×–1.23×` faster and `−62.5%` to `−62.6%` alloc across JDK 8/17/25), incremental lossless `-green-cst` (`GreenCst`/`RedNode`/`RedCursor` + `GreenCstBuilder.leftRecCount` cutting fresh `GreenCst` allocation by `34.33%`; `47.80×–97.59×` single-edit speedup vs. fresh standard trees and `73.12×–155.49×` vs. fresh `GreenCst` on a `10,400`-line structured benchmark), and declarative typed AST projection (`-gen-ast`/`-ast-spec`). See [Optimized Fork Technical Reference](optimized-fork.md), the updated `4.13.2.25` release-candidate [Three-Way Distribution Comparison](antlr4-three-way-comparison.md), and the cross-JDK (`8 / 17 / 25`) reports: [Core `4.13.2.25-SNAPSHOT` vs. `4.13.2.24`](perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [Direct Java Emitter & Runtime Report](perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [Automatic Runtime & Codegen Optimizations Report](perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Structural Refactor & Codegen Unification Report](perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [Large-Scale ATN Varint32 & v4 Interop Report](perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [CST, AST, Incremental & Recovery Evolution Report](perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), [Cross-JDK Hot-Path & Tool Tuning Report](perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md), [Roofline Performance, Coverage & Downstream Groovy Verification Report (2027-01-01)](perf-reports/performance-verification-report-4.13.2.25-3iter-roofline-cov-vs-acc5bf8e1-jdk8-17-25-20270101.md), and [Three-Iteration Performance, Code-Quality & Downstream Groovy Verification Report (2027-01-02)](perf-reports/performance-verification-report-4.13.2.25-iter3-perf-quality-vs-cc49302b0-jdk8-17-25-20270102.md).
* **Static diagnostics:** `PredicatePurityAnalyzer` emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), Java-only `UseDefAnalyzer` emits **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`), and on `4.13.2.25-SNAPSHOT`, `caseInsensitive` (`@since 4.13.2.25`) emits Warnings `185` and `187`, opt-in **`-perf-lint`** (`@since 4.13.2.25`) emits `PL101`–`PL109` (including `PL106`/`PL107` via `AmbiguityCounterexampleLint` and `PL108`/`PL109` via `ActionPredicatePurityLint`), `PL201`–`PL204`, and `PL301`–`PL304` performance advisories to `stdout` without failing `-Werror`, and standalone **`-diag-ambiguity`** emits verified `PL106` (with dual derivation trees) and `PL107` witnesses to `stdout` without failing `-Werror`.
* **Opt-in runtime tools, VFS SPI & telemetry:** `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, `LexerDiagnostics` (`@since 4.13.2.24`), `PureSemanticSpec<V>`, `CommonTokenStream.setDiscardOffChannelTokens(boolean)`, pull-based `ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()` (`@since 4.13.2.24`), and on `4.13.2.25-SNAPSHOT` (`@since 4.13.2.25`): `org.antlr.v4.gui.Interpreter`, `ToolFileSystem` (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`), `SlidingWindowTokenStream`, `TokenTextCache`, `FlatCst` / `FlatCstTriviaIndex` / `FlatCstHybridSupport` (`-flat-cst`), `GreenCst` / `GreenSlab` / `RedNode` / `RedCursor` / `Incremental*` sessions (`-green-cst`), `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable`, `ErrorMessageCatalog` / `ErrorMessageContext`, `ATNDeserializer.deserialize(int[])` (read-only ATN v4), `RuntimeTreeSupport`, opt-in AOT `-static-lexer-dfa` / `-static-parser-dfa` (`StaticLexerDfaSupport` / `StaticParserDfaSupport`), and `ATN.setMaxDfaStates` / `ATN.setMaxDfaBytes` / `DfaEvictionPolicy`.
* **Migration & compatibility note:** `me.sunlan:4.13.2.24` is a **100% strict public-type superset** of `com.tunnelvisionlabs:4.9.0` (`193 → 208` public top-level runtime types on `4.13.2.24`, `242` on `4.13.2.25-SNAPSHOT`, `0` removed, on Java 8+). Migrating from `org.antlr:4.13.2` is simplified by `4.13.2.24`'s additive compatibility bridge (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—leaving `LexerATNConfig` as the sole absent top-level upstream type; full list in [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)) and `4.13.2.25-SNAPSHOT`'s native `caseInsensitive` option, read-only ATN v4 deserialization, and `org.antlr.v4.gui.Interpreter`; remaining structural differences (`ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`) are compile-time checked (see [Migration Friction Matrix](antlr4-three-way-comparison.md#52-migration-friction-matrix)). Within `me.sunlan:4.13.2.x`, previously compiled parsers remain binary-compatible with newer runtimes, whereas regenerated recognizers require the matching (or newer) `antlr4-runtime` version for newly introduced `protected final` `Parser` hooks (including `_kw`/`_matchKw` for soft keywords) and opt-in `4.13.2.25-SNAPSHOT` runtime support types (`FlatCst` / `FlatCstParserSupport` when `-flat-cst` or `-gen-ast` is enabled, `GreenCstParserDriver` when `-green-cst` is enabled, `StaticLexerDfaSupport`/`StaticParserDfaSupport` when `-static-lexer-dfa`/`-static-parser-dfa` is enabled, or `ErrorMessageCatalog`/`ErrorMessageContext` when `-compile-error-messages` is enabled).

See [Three-Way Distribution Comparison](antlr4-three-way-comparison.md) (updated for the `4.13.2.25` release candidate) for the complete horizontal evaluation and migration checklist, and [Optimized Fork Technical Reference](optimized-fork.md) for the complete catalog of runtime mechanisms, reserved `Parser` hooks, and compatibility contracts.

---

## Build Systems

### Maven

By default, `me.sunlan:antlr4-maven-plugin` (`Antlr4Mojo`) scans `src/main/antlr4` (using pure Java 8 NIO `GrammarFileScanner` with cross-OS case-sensitive Ant-style glob matching on `4.13.2.25-SNAPSHOT`, eliminating `plexus-compiler-api`) and automatically passes `-package` matching each grammar's subdirectory path relative to `src/main/antlr4`, so `.g4` files placed under `src/main/antlr4/org/abcd/examples/arrayinit/` do not need an explicit `@header { package ...; }` declaration. On `4.13.2.25-SNAPSHOT`, `Antlr4Mojo` exposes first-class Maven parameters (and `-Dantlr4.<param>` properties) for `<splitParser>`, `<flatCst>`, `<greenCst>`, `<staticLexerDfa>`, `<staticParserDfa>`, `<boundedLl2>`, `<perfLint>`, `<diagAmbiguity>`, `<compileErrorMessages>`, `<checkErrorMessages>`, `<requireFullCoverage>`, `<genAst>`, `<astSpec>`, and `<preserveUnchangedOutputs>` (using one-pass chunked streaming comparison in `ContentPreservingOutputWriter` with a 64 KiB initial buffer for `.java` outputs to keep existing file `mtime` untouched when generated content is byte-identical, `1.17×–1.51×` faster with `−44.4%` to `−55.7%` alloc on unchanged files across JDK 8/25), automatically prunes stale and deleted-grammar outputs scoped to each execution (`StaleOutputPruner`), tracks all configuration flags plus `.messages` and `.ast` spec file contents in the SHA-256 incremental cache, and still supports `<arguments>` for custom flags.

#### Maven Walkthrough (`ArrayInit.g4`)

1. Generate a minimal Maven project skeleton:
   ```bash
   mkdir SimpleAntlrMavenProject
   cd SimpleAntlrMavenProject
   mvn archetype:generate \
     -DgroupId=org.abcd.examples \
     -DartifactId=array-init \
     -Dpackage=org.abcd.examples.arrayinit \
     -Dversion=1.0 \
     -DinteractiveMode=false
   cd array-init
   ```

2. Create `src/main/antlr4/org/abcd/examples/arrayinit/ArrayInit.g4`:
   ```antlr
   grammar ArrayInit;
   init  : '{' value (',' value)* '}' ;
   value : init | INT ;
   INT   : [0-9]+ ;
   WS    : [ \t\r\n]+ -> skip ;
   ```

3. Replace `src/main/java/org/abcd/examples/arrayinit/App.java` with `ArrayInitApp.java` using `CharStreams` (avoiding deprecated `ANTLRInputStream`):
   ```java
   package org.abcd.examples.arrayinit;

   import org.antlr.v4.runtime.CharStream;
   import org.antlr.v4.runtime.CharStreams;
   import org.antlr.v4.runtime.CommonTokenStream;
   import org.antlr.v4.runtime.tree.ParseTree;

   public class ArrayInitApp {
       public static void main(String[] args) throws Exception {
           CharStream input = CharStreams.fromStream(System.in);
           ArrayInitLexer lexer = new ArrayInitLexer(input);
           CommonTokenStream tokens = new CommonTokenStream(lexer);
           ArrayInitParser parser = new ArrayInitParser(tokens);
           ParseTree tree = parser.init();
           System.out.println(tree.toStringTree(parser));
       }
   }
   ```

4. Configure `pom.xml` with `me.sunlan` coordinates and **Java 8+** (`1.8`):
   ```xml
   <project xmlns="http://maven.apache.org/POM/4.0.0"
            xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
            xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
     <modelVersion>4.0.0</modelVersion>
     <groupId>org.abcd.examples</groupId>
     <artifactId>array-init</artifactId>
     <version>1.0</version>
     <packaging>jar</packaging>

     <properties>
       <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
       <antlr4.version>4.13.2.24</antlr4.version>
     </properties>

     <dependencies>
       <dependency>
         <groupId>me.sunlan</groupId>
         <artifactId>antlr4-runtime</artifactId>
         <version>${antlr4.version}</version>
       </dependency>
       <dependency>
         <groupId>junit</groupId>
         <artifactId>junit</artifactId>
         <version>4.13.2</version>
         <scope>test</scope>
       </dependency>
     </dependencies>

     <build>
       <plugins>
         <plugin>
           <groupId>org.apache.maven.plugins</groupId>
           <artifactId>maven-compiler-plugin</artifactId>
           <version>3.11.0</version>
           <configuration>
             <source>1.8</source>
             <target>1.8</target>
           </configuration>
         </plugin>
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
         <plugin>
           <groupId>org.apache.maven.plugins</groupId>
           <artifactId>maven-assembly-plugin</artifactId>
           <version>3.6.0</version>
           <configuration>
             <descriptorRefs>
               <descriptorRef>jar-with-dependencies</descriptorRef>
             </descriptorRefs>
           </configuration>
           <executions>
             <execution>
               <id>make-assembly</id>
               <phase>package</phase>
               <goals>
                 <goal>single</goal>
               </goals>
             </execution>
           </executions>
         </plugin>
       </plugins>
     </build>
   </project>
   ```

5. Build and run the standalone JAR (or run directly with `exec:java`):
   ```bash
   mvn package
   echo '{1,2,3}' | java -cp target/array-init-1.0-jar-with-dependencies.jar org.abcd.examples.arrayinit.ArrayInitApp
   ```
   Expected output:
   ```text
   (init { (value 1) , (value 2) , (value 3) })
   ```

### Gradle

Gradle's built-in `antlr` plugin works seamlessly with `me.sunlan:antlr4`. Because Gradle makes `implementation` (when using the `java` plugin) or `api` (when using `java-library`) extend from `antlr` by default—which would leak the compiler tool and its dependencies onto your compile/runtime classpath—detach `antlr` from those configurations and depend on `antlr4-runtime` explicitly:

```groovy
plugins {
    id 'java'
    id 'antlr'
}

repositories {
    mavenCentral()
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

// Recommended: prevent Gradle's `antlr` plugin from adding the tool JAR to your compile/runtime classpath
configurations.matching { it.name in ['api', 'implementation'] }.configureEach {
    extendsFrom = extendsFrom.findAll { it.name != 'antlr' }
}

dependencies {
    antlr "me.sunlan:antlr4:4.13.2.24"
    implementation "me.sunlan:antlr4-runtime:4.13.2.24"
}
```

Place `.g4` grammars under `src/main/antlr/` and run `./gradlew build`. Unlike `antlr4-maven-plugin`, Gradle's built-in `antlr` plugin does not automatically pass `-package` based on directory layout—either configure `generateGrammarSource { arguments += ["-package", "org.abcd.examples.arrayinit"] }` or declare `package ...;` in `@header`.

### Nullability & Rule Dependency Annotation Processing (`JDK-8306819` / `JDK-8321314`)

On **`4.13.2.25-SNAPSHOT`**, `@NotNull`, `@Nullable`, and `NullUsageProcessor` (`org.antlr.v4.runtime.misc`) live directly inside **`me.sunlan:antlr4-runtime`** (and `me.sunlan:antlr4-annotations` is a Maven POM-only `<relocation>` pointing to `me.sunlan:antlr4-runtime`, eliminating duplicate classes and JPMS/OSGi split packages). Both `RuleDependencyProcessor` and `NullUsageProcessor` report `SourceVersion.latestSupported()` so builds stay warning-free under `-Werror` across JDK 8–25.

Per `JDK-8306819` (JDK 21–22 implicit-AP deprecation note) and `JDK-8321314` (JDK 23+ default-off implicit classpath annotation processing), declare `me.sunlan:antlr4-runtime` explicitly on your annotation-processor path when you want compile-time processor execution:

* **`RuleDependencyProcessor` (SPI-registered, Gradle-incremental `aggregating`):** Adding `me.sunlan:antlr4-runtime` to Maven `maven-compiler-plugin` `<annotationProcessorPaths>` or Gradle `annotationProcessor "me.sunlan:antlr4-runtime:<version>"` automatically discovers **`RuleDependencyProcessor` only** (and honors `META-INF/gradle/incremental.annotation.processors` for incremental Gradle builds).
* **`NullUsageProcessor` (explicit opt-in `-processor`, not SPI-registered):** `NullUsageProcessor` is intentionally omitted from `antlr4-runtime`'s `META-INF/services/javax.annotation.processing.Processor` so standard runtime consumers on JDK 8–22 (or `-proc:full` on JDK 23+) never suffer unexpected `-Werror` failures. To run `NullUsageProcessor` at compile time (validating conflicting `@NotNull`/`@Nullable` pairs, `void` methods, primitive types, and override variance), keep `me.sunlan:antlr4-runtime` on the annotation-processor path and pass `-processor org.antlr.v4.runtime.misc.NullUsageProcessor`.
  * **Multi-processor caveat:** Per the `javac` specification, passing `-processor` disables SPI auto-discovery for all other annotation processors (`RuleDependencyProcessor`, Lombok, MapStruct, Dagger, AutoValue, etc.). Projects using multiple processors must pass a comma-separated list of every desired processor FQN (for example, `-processor org.antlr.v4.runtime.misc.NullUsageProcessor,org.antlr.v4.runtime.misc.RuleDependencyProcessor`), and Gradle falls back to non-incremental Java compilation whenever `-processor` names a non-SPI processor.
  * **Migrating from `4.13.2.24`:** Remove obsolete `me.sunlan:antlr4-annotations` dependencies (including `compileOnly "me.sunlan:antlr4-annotations:..."`, which is no longer needed and would be redundant under relocation). Existing `annotationProcessor "me.sunlan:antlr4-annotations:4.13.2.24"` / `<annotationProcessorPaths>` users who want `NullUsageProcessor` active on `4.13.2.25-SNAPSHOT` and later must add `-processor org.antlr.v4.runtime.misc.NullUsageProcessor` as noted above (see [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)).

---

## Development Environments (IDEs)

* **IntelliJ IDEA:** Install the official [ANTLR v4 grammar plugin](https://plugins.jetbrains.com/plugin/7358-antlr-v4) from JetBrains Marketplace (*Settings/Preferences → Plugins → Marketplace*, see also the [plugin repository](https://github.com/antlr/intellij-plugin-v4)). Note that the plugin embeds its own ANTLR version for live preview; rely on Maven (`me.sunlan:antlr4-maven-plugin`) or Gradle (`me.sunlan:antlr4`) for generating the optimized Java sources used at build time.
* **Visual Studio Code:** Install the [ANTLR4 grammar syntax support extension](https://github.com/mike-lischke/vscode-antlr4) (`mike-lischke.vscode-antlr4`) for syntax highlighting, railroad diagrams, ATN graphs, and interactive grammar debugging (like IntelliJ's plugin, use Maven or Gradle for `me.sunlan` Java code generation).
* **Eclipse (legacy/unmaintained):** The archived [ANTLR 4 IDE plugin (`jknack/antlr4ide`)](https://github.com/jknack/antlr4ide) historically provided syntax highlighting, rule navigation, and syntax diagrams.
* **NetBeans / Standalone (legacy/unmaintained):** [ANTLRWorks 2](https://tunnelvisionlabs.com/products/demo/antlrworks) by Sam Harwell provides a NetBeans-based grammar editing environment.
