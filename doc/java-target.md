# Java Target

The **Java target** is the sole bundled runtime and code-generation target in this repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**). All published JARs target **Java 8+** (bytecode classfile major `52`). CI builds with Zulu JDK 8 and Maven `3.9.16` and runs Surefire across **JDK 8, 11, 17, 21, and 25**. Cross-JDK performance verification runs on OpenJDK 8, OpenJDK 17, and OpenJDK 25 (including downstream Apache Groovy verification).

---

## Artifacts Published for Java

| Maven Coordinate | Role |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.24` | Pure-Java, zero-dependency runtime library (`880.5 KiB`, `901,630 B`, `378` classes on `4.13.2.24`; `1,460.0 KiB` / `1.43 MiB`, `1,495,033 B`, `564` classes on `4.13.2.25-SNAPSHOT`; `0` HPPC/shaded classes; `Automatic-Module-Name: org.antlr.antlr4.runtime`). |
| `me.sunlan:antlr4:4.13.2.24` | ANTLR 4 tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, Unicode 16.0 property tables (`icu4j:77.1` `<scope>provided</scope>`), and `JavaTarget` code generator (`Automatic-Module-Name: org.antlr.antlr4`); on `4.13.2.25-SNAPSHOT`, adds the `ToolFileSystem` virtual filesystem SPI, `org.antlr.v4.gui.Interpreter`, zero-reflection `ToolOptionDispatcher`, and bundled GraalVM `native-image` metadata (`META-INF/native-image/me.sunlan/antlr4/*` + `-Pnative-image`). Runs natively on **Java 8+** with a **`2.71 MiB` 5-JAR** tool classpath on `4.13.2.24` (`3.39 MiB` / `3,558,520 B` on `4.13.2.25-SNAPSHOT`, where modular `antlr4` JAR is `1,574.6 KiB` / `1,612,413 B` / `684` classes with binary `unicodedata.bin`, vs. **Java 11** / `15.75 MiB` for `org.antlr:4.13.2`). Maven Central publishes modular JARs only; local builds also assemble the standalone zero-ICU CLI shaded artifact `antlr4-<version>-complete.jar` (`3.41 MiB`, `3,571,644 B`, `1,511` classes, `Automatic-Module-Name: org.antlr.antlr4.complete` on `4.13.2.25-SNAPSHOT`). |
| `me.sunlan:antlr4-maven-plugin:4.13.2.24` | Parallel-safe (`threadSafe = true`) Maven plugin for compiling `.g4` grammars during builds with a plain-UTF-8 SHA-256 `dependencies.properties` v2 incremental cache; on `4.13.2.25-SNAPSHOT`, adds first-class parameters `splitParser`, `flatCst`, `greenCst`, `staticLexerDfa`, `staticParserDfa`, `boundedLl2`, `perfLint`, `diagAmbiguity`, `compileErrorMessages`, `checkErrorMessages`, `requireFullCoverage`, `genAst`, `astSpec`, `preserveUnchangedOutputs`, SHA-256 `.messages`/`.ast` spec tracking, and automatic execution-scoped stale/deleted-grammar output pruning (`Automatic-Module-Name: org.antlr.antlr4.maven.plugin`). |
| `me.sunlan:antlr4-annotations:4.13.2.24` | `@NotNull` / `@Nullable` annotations (`org.antlr.v4.runtime.misc`) and `NullUsageProcessor` compile-time nullability validator (`<optional>true</optional>`, `Automatic-Module-Name: org.antlr.antlr4.annotations`). |

---

## Java Target Highlights in This Fork

Measured horizontally on **`me.sunlan:4.13.2.24`** against **`org.antlr:4.13.2`** and **`com.tunnelvisionlabs:4.9.0`** on OpenJDK 8 (and verified vertically across OpenJDK 8, 17, and 25 against `4.13.2.23`):

* **Opt-in Java codegen passes (`JavaTarget` + `JavaOutputModelOptimizer` & companions):** On tag `4.13.2.24`, `JavaTarget` enables **22** fork `Target.supports*` flags (all defaulting to `false` on `Target` and enabled exclusively in `JavaTarget`, including `supportsDirectPrecedenceCheck`, `supportsFastLeftRecursiveRule`, `supportsDirectPrecedenceSwitch`, `supportsCompactListenerAndVisitor`, and `supportsCompactControlFlow` with `getCompactLineWidth() = 220`). On unmodified upstream Java 8 grammars compiled with OpenJDK 8 `javac`, those 22 passes cut `JavaParser` source lines by **72.0%** (`10,268 → 2,873`), total method bytecode by **44.7%** (`36,992 B → 20,474 B`), top-level `.class` size by **23.5%** (`121,282 B → 92,841 B`; `−7.3%` across all `.class` files), and methods exceeding HotSpot C2's 325-byte `FreqInlineSize` threshold by **86.1%** (`36 → 5`). On the larger JLS SE 8 `Java8Parser`, source lines drop **71.7%** (`20,073 → 5,683`), bytecode drops **37.6%** (`66,344 B → 41,373 B`), `> 325 B` methods drop **66.1%** (`56 → 19`), and exact Modified-UTF-8 segmentation eliminates ATN string splitting (`2 → 0` split segments), while lexer LOC and bytecode drop **91.8% / 93.3%** and **93.3% / 93.9%** (`3 → 0` oversized methods). On `4.13.2.25-SNAPSHOT`, `Target` adds **`10`** more fork opt-in flags (**`32`** fork flags total on `Target`, `33` `supports*()` methods including base `supportsOverloadedMethods()`), and `JavaTarget` overrides **all `32`**—**`25` automatic** (`22` from `4.13.2.24` plus `supportsHugeRuleOutlining()`, `supportsCompactSwitchLowering()`, and `supportsSoftKeywords()`, activating only when a grammar declares `TOKEN_REF<text='...'>`) + **`7` CLI-gated opt-in**: `supportsSplitParser()` (`-split-parser`), `supportsBoundedLL2Dispatch()` (`-bounded-ll2`), `supportsFlatCst()` (`-flat-cst`), `supportsGreenCst()` (`-green-cst`), `supportsStaticLexerDfa()` (`-static-lexer-dfa`), `supportsStaticParserDfa()` (`-static-parser-dfa`), and `supportsAstProjection()` (`-gen-ast` / `-ast-spec`).
* **High-throughput, low-allocation runtime:** Across 9 isolated-JVM OpenJDK 8 benchmarks on JDK 8's `src.zip` (17,689 `.java` files, 181.37 MiB), `me.sunlan:4.13.2.24` achieves a **`2.39×`** geometric-mean speedup / **`−78.5%`** heap allocation over `org.antlr:4.13.2` and **`2.87×`** / **`−83.6%`** over `com.tunnelvisionlabs:4.9.0` (**`29 / 29` universal sweep** against both opponents)—powered by quiescence-gated `FlatLexerTable` (`90.00 MiB/s` / `1.96×` lexing, `−85.6%` alloc), 256-slot compact 8 B/token `TokenList` pages, split `TokenStreamCursor` + `CommonTokenStreamCursor` + `CodePointTokenBatcher`, unified monomorphic 32-byte `SmallChildList` + depth-64 hybrid `ParseTreeWalker.DEFAULT` (`1.68×` on 100% tree walking), bounded `ShadowFullDFA` (`4.01×` default `LL`, `33.03×` warm / `14.23×` cold `Java8Spec`), `PrecedenceLL1Analyzer`, Loom-aware `ThreadScratchPool`, **49.2% smaller** retained live DFA heap on full JDK 8 parsing (`108.50 MiB` vs. `213.71 MiB`), and zero-HPPC pure-Java tables (also beating `4.13.2.23` across **`33 / 33`** primary suite × JDK geometric means on OpenJDK 8, 17, and 25 in the [4.13.2.24 Cross-JDK Report](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)).
* **New on `4.13.2.25-SNAPSHOT`:** Adds native Unicode 16.0 `options { caseInsensitive = true; }`, automatic 31-bit `varint32` ATN promotion beyond 16-bit v3 limits (`ADDED_VARINT32_ENCODING`), read-only upstream ATN v4 deserialization (`ATNDeserializer.deserialize(int[])` and `.interp` auto-detection), complete production Javadoc, compact binary `unicodedata.bin` (`−87.7%` compressed `org/antlr/v4/unicode/*` payload vs. `4.13.2.24`), precompiled templates (`1.24×–1.31×` faster cold `Tool` vs. `4.13.2.24`) compounded by unified direct Java code emission (`DirectJavaCodeEmitter` + `St4JavaFragmentBridge`: `1.45×–1.60×` additional cold `Tool` speedup vs. pre-direct-emitter `4.13.2.25-SNAPSHOT`), zero-backtracking `ANTLRParser.g` + zero-reflection `ToolOptionDispatcher` + bundled GraalVM `native-image` metadata & `-Pnative-image` profile (`1.0345×` further cold `Tool` 3-JDK geomean and `−4`/`−5` ANTLR/ST classloads vs. earlier `4.13.2.25-SNAPSHOT`), and the `ToolFileSystem` virtual filesystem SPI (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`). On the runtime and codegen side, adds `FlatLexerByteScanner` (`1.63×–1.81×` 8-bit CRLF lexing vs. `4.13.2.24`; `1.93×–2.21×` faster UTF-8 JSON byte-stream lexing vs. earlier `4.13.2.25-SNAPSHOT`), `SmallChildListWalker` (`1.18×–2.25×` `IterativeParseTreeWalker` vs. `4.13.2.24`), ATN-verified `LexerKeywordTable` (`−41.6%` Java lexer DFA heap vs. unfactored lexer DFA), zero-copy fixed literals in `CommonToken.getText()` + `TokenTextCache`, `FlatParserDfaTable` + single-pass SLL→LL conflict bypass, vectorized-scalar `DESC_CTRL_RANGE` exclusion / `O(n)` CRLF multiline / line-free / non-ASCII flat-lexer scanners with lazy `LineIndex`, `ContextFollowAnalyzer` + `MultiHopContextGuard`, cache-line-padded `ColdEdgeSingleFlight`, lazy `AtnAotRegistrySupport.AotState` (`−24 B` COOPS retained live ATN+DFA heap vs. eager `AtnOptRegistry` on earlier `4.13.2.25-SNAPSHOT`), iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream`, per-ATN `ATN.setMaxDfaStates`/`ATN.setMaxDfaBytes`, contextual soft keywords (`TOKEN_REF<text='...'>`), compile-time parameterized template rules (`rule<T>`, `@inline`, `options { stdMacros = true; }`), `BoundedRepairErrorStrategy`/`DelimiterRecoveryTable`, compiled `.messages` catalogs (`-gen-error-messages`/`-check-error-messages`/`-compile-error-messages`/`-require-full-coverage`), `-diag-ambiguity`, `-perf-lint`, `-split-parser`, `-bounded-ll2`, AOT v2 `-static-lexer-dfa` / `-static-parser-dfa`, broadened `-flat-cst` 4-column SoA CST + lossless `FlatCstTriviaIndex` (`1.131× / 1.142× / 1.029×` parse-only, `−74.6%` parse alloc, `−57.1%` CST heap, `4.44× / 4.11× / 2.98×` cursor walk vs. default `ParserRuleContext`), incremental lossless `-green-cst` (`GreenCst`/`RedNode`/`RedCursor`: `47.80×–97.59×` single-edit speedup vs. fresh standard trees and `73.12×–155.49×` vs. fresh `GreenCst` on a `10,400`-line structured benchmark), and declarative typed AST projection (`-gen-ast`/`-ast-spec`). See [Optimized Fork Technical Reference](optimized-fork.md) and the cross-JDK (`8 / 17 / 25`) reports: [Core `4.13.2.25-SNAPSHOT` vs. `4.13.2.24`](perf-reports/performance-verification-report-4.13.2.25-snapshot-vs-5624432-jdk8-17-25-20261225.md), [Direct Java Emitter & Runtime Report](perf-reports/performance-verification-report-swarm-vs-082209cfd-jdk8-17-25-20261225.md), [Automatic Runtime & Codegen Optimizations Report](perf-reports/performance-verification-report-4.13.2.25-frontier-vs-8549e9f6f-jdk8-17-25-20261226.md), [Structural Refactor & Codegen Unification Report](perf-reports/performance-verification-report-4.13.2.25-grok-review-refactor-vs-96be174ac-jdk8-17-25-20261227.md), [Large-Scale ATN Varint32 & v4 Interop Report](perf-reports/performance-verification-report-4.13.2.25-atn-varint32-v4-vs-c72d573c6-jdk8-17-25-20261230.md), [CST, AST, Incremental & Recovery Evolution Report](perf-reports/performance-verification-report-4.13.2.25-nextgen-evolution-vs-37be4a9ca-jdk8-17-25-20261230.md), and [Cross-JDK Hot-Path & Tool Tuning Report](perf-reports/performance-verification-report-4.13.2.25-nextgen-perf-recovery-vs-37be4a9ca-jdk8-17-25-20261231.md).
* **Static diagnostics:** `PredicatePurityAnalyzer` emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), Java-only `UseDefAnalyzer` emits **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`), and on `4.13.2.25-SNAPSHOT`, `caseInsensitive` (`@since 4.13.2.25`) emits Warnings `185` and `187`, opt-in **`-perf-lint`** (`@since 4.13.2.25`) emits `PL101`–`PL109` (including `PL106`/`PL107` via `AmbiguityCounterexampleLint` and `PL108`/`PL109` via `ActionPredicatePurityLint`), `PL201`–`PL204`, and `PL301`–`PL304` performance advisories to `stdout` without failing `-Werror`, and standalone **`-diag-ambiguity`** emits verified `PL106` (with dual derivation trees) and `PL107` witnesses to `stdout` without failing `-Werror`.
* **Opt-in runtime tools, VFS SPI & telemetry:** `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, `LexerDiagnostics` (`@since 4.13.2.24`), `PureSemanticSpec<V>`, `CommonTokenStream.setDiscardOffChannelTokens(boolean)`, pull-based `ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()` (`@since 4.13.2.24`), and on `4.13.2.25-SNAPSHOT` (`@since 4.13.2.25`): `org.antlr.v4.gui.Interpreter`, `ToolFileSystem` (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`), `SlidingWindowTokenStream`, `TokenTextCache`, `FlatCst` / `FlatCstTriviaIndex` / `FlatCstHybridSupport` (`-flat-cst`), `GreenCst` / `GreenSlab` / `RedNode` / `RedCursor` / `Incremental*` sessions (`-green-cst`), `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable`, `ErrorMessageCatalog` / `ErrorMessageContext`, `ATNDeserializer.deserialize(int[])` (read-only ATN v4), `RuntimeTreeSupport`, opt-in AOT `-static-lexer-dfa` / `-static-parser-dfa` (`StaticLexerDfaSupport` / `StaticParserDfaSupport`), and `ATN.setMaxDfaStates` / `ATN.setMaxDfaBytes` / `DfaEvictionPolicy`.
* **Migration & compatibility note:** `me.sunlan:4.13.2.24` is a **100% strict public-type superset** of `com.tunnelvisionlabs:4.9.0` (`193 → 208` public top-level runtime types on `4.13.2.24`, `242` on `4.13.2.25-SNAPSHOT`, `0` removed, on Java 8+). Migrating from `org.antlr:4.13.2` is simplified by `4.13.2.24`'s additive compatibility bridge (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—leaving `LexerATNConfig` as the sole absent top-level upstream type; full list in [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)) and `4.13.2.25-SNAPSHOT`'s native `caseInsensitive` option, read-only ATN v4 deserialization, and `org.antlr.v4.gui.Interpreter`; remaining structural differences (`ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`) are compile-time checked (see [Migration Friction Matrix](antlr4-three-way-comparison.md#52-migration-friction-matrix)). Within `me.sunlan:4.13.2.x`, previously compiled parsers remain binary-compatible with newer runtimes, whereas regenerated recognizers require the matching (or newer) `antlr4-runtime` version for newly introduced `protected final` `Parser` hooks (including `_kw`/`_matchKw` for soft keywords) and opt-in `4.13.2.25-SNAPSHOT` runtime support types (`FlatCst` / `FlatCstParserSupport` when `-flat-cst` or `-gen-ast` is enabled, `GreenCstParserDriver` when `-green-cst` is enabled, `StaticLexerDfaSupport`/`StaticParserDfaSupport` when `-static-lexer-dfa`/`-static-parser-dfa` is enabled, or `ErrorMessageCatalog`/`ErrorMessageContext` when `-compile-error-messages` is enabled).

See [Three-Way Distribution Comparison](antlr4-three-way-comparison.md) for the complete horizontal evaluation and migration checklist, and [Optimized Fork Technical Reference](optimized-fork.md) for the complete catalog of runtime mechanisms, reserved `Parser` hooks, and compatibility contracts.

---

## Build Systems

### Maven

By default, `me.sunlan:antlr4-maven-plugin` (`Antlr4Mojo`) scans `src/main/antlr4` and automatically passes `-package` matching each grammar's subdirectory path relative to `src/main/antlr4`, so `.g4` files placed under `src/main/antlr4/org/abcd/examples/arrayinit/` do not need an explicit `@header { package ...; }` declaration. On `4.13.2.25-SNAPSHOT`, `Antlr4Mojo` exposes first-class Maven parameters (and `-Dantlr4.<param>` properties) for `<splitParser>`, `<flatCst>`, `<greenCst>`, `<staticLexerDfa>`, `<staticParserDfa>`, `<boundedLl2>`, `<perfLint>`, `<diagAmbiguity>`, `<compileErrorMessages>`, `<checkErrorMessages>`, `<requireFullCoverage>`, `<genAst>`, `<astSpec>`, and `<preserveUnchangedOutputs>` (buffering outputs via `ContentPreservingOutputWriter` to keep existing file `mtime` untouched when generated content is byte-identical), automatically prunes stale and deleted-grammar outputs scoped to each execution (`StaleOutputPruner`), tracks all configuration flags plus `.messages` and `.ast` spec file contents in the SHA-256 incremental cache, and still supports `<arguments>` for custom flags.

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

### Nullability Validation (`me.sunlan:antlr4-annotations`)

`me.sunlan:antlr4-annotations:4.13.2.24` provides `@NotNull` / `@Nullable` (`org.antlr.v4.runtime.misc`) together with `NullUsageProcessor` (which reports `SourceVersion.RELEASE_8`), registered via `META-INF/services/javax.annotation.processing.Processor` so `javac` discovers it automatically when present on the annotation-processor path (or compile classpath on JDK 8–20). On JDK 21–22 implicit classpath annotation processing emits a deprecation note, and on **JDK 23+** it is disabled by default (JDK-8306819), so pass it explicitly on the annotation-processor path:

* **Maven:** add `me.sunlan:antlr4-annotations:4.13.2.24` as a `provided` dependency (and under `maven-compiler-plugin`'s `<annotationProcessorPaths>` on JDK 21+).
* **Gradle:** declare `compileOnly "me.sunlan:antlr4-annotations:4.13.2.24"` and `annotationProcessor "me.sunlan:antlr4-annotations:4.13.2.24"`.

`NullUsageProcessor` validates conflicting `@NotNull`/`@Nullable` pairs, annotations on `void` methods, `@Nullable` on primitive types, and incompatible override variance at compile time. Because `antlr4-annotations` shares `org.antlr.v4.runtime.misc` with `antlr4-runtime` (where it is an `<optional>true</optional>` dependency), modular JDK 9+ builds should keep `antlr4-annotations` on the annotation-processor path or compile classpath rather than alongside `antlr4-runtime` on `--module-path` (`4.13.2.23` and later also declare JPMS `Automatic-Module-Name` headers across all published JARs; see [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)).

---

## Development Environments (IDEs)

* **IntelliJ IDEA:** Install the official [ANTLR v4 grammar plugin](https://plugins.jetbrains.com/plugin/7358-antlr-v4) from JetBrains Marketplace (*Settings/Preferences → Plugins → Marketplace*, see also the [plugin repository](https://github.com/antlr/intellij-plugin-v4)). Note that the plugin embeds its own ANTLR version for live preview; rely on Maven (`me.sunlan:antlr4-maven-plugin`) or Gradle (`me.sunlan:antlr4`) for generating the optimized Java sources used at build time.
* **Visual Studio Code:** Install the [ANTLR4 grammar syntax support extension](https://github.com/mike-lischke/vscode-antlr4) (`mike-lischke.vscode-antlr4`) for syntax highlighting, railroad diagrams, ATN graphs, and interactive grammar debugging (like IntelliJ's plugin, use Maven or Gradle for `me.sunlan` Java code generation).
* **Eclipse (legacy/unmaintained):** The archived [ANTLR 4 IDE plugin (`jknack/antlr4ide`)](https://github.com/jknack/antlr4ide) historically provided syntax highlighting, rule navigation, and syntax diagrams.
* **NetBeans / Standalone (legacy/unmaintained):** [ANTLRWorks 2](https://tunnelvisionlabs.com/products/demo/antlrworks) by Sam Harwell provides a NetBeans-based grammar editing environment.
