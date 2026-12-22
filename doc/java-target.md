# Java Target

The **Java target** is the sole bundled runtime and code-generation target in this repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.23`**, source line **`4.13.2.24-SNAPSHOT`**). All published JARs target **Java 8+** (bytecode classfile major `52`). CI runs on Zulu JDK `8.0.232` with Maven `3.9.16`. Release and Wave 6 cross-JDK verification run on OpenJDK 8, OpenJDK 17, and OpenJDK 25 (including downstream Apache Groovy verification).

---

## Artifacts Published for Java

| Maven Coordinate | Role |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.23` | Self-contained runtime library. This tag shades minimized HPPC (`0.9.1`) into `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc` with **zero** transitive HPPC dependency and **zero** HPPC types on any `public` or `protected` API. `4.13.2.24-SNAPSHOT` publishes a pure-Java runtime JAR (`880.5 KiB`, `901,667 B`, `378` classes) with zero HPPC classes. |
| `me.sunlan:antlr4:4.13.2.23` | ANTLR 4 tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, and `JavaTarget` code generator. Runs natively on **Java 8+** (unlike `org.antlr:antlr4:4.13.2`, whose Tool JAR targets **Java 11** / major `55`). `icu4j` stays `provided`. The `4.13.2.22` comparison measured a **2.54 MiB** tool classpath (`antlr4-runtime`, `antlr4-annotations`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`, versus `15.75 MiB` for `org.antlr:4.13.2`). Tag `4.13.2.23` builds classifier `complete` only under the inactive `sonatype-oss-release` profile. `4.13.2.24-SNAPSHOT` attaches executable `antlr4-<version>-complete.jar` (`2.72 MiB`, `2,853,749 B`, `Automatic-Module-Name: org.antlr.antlr4.complete`, ICU excluded) on every `package` and generates Unicode property tables from `icu4j:77.1` (Unicode 16.0). Tag `4.13.2.23` used `icu4j:58.3` (Unicode 9.0). |
| `me.sunlan:antlr4-maven-plugin:4.13.2.23` | Maven plugin for compiling `.g4` grammars during builds (`threadSafe = true` with SHA-256 incremental cache on `4.13.2.24-SNAPSHOT`). |
| `me.sunlan:antlr4-annotations:4.13.2.23` | `@NotNull` / `@Nullable` annotations (`org.antlr.v4.runtime.misc`) and `NullUsageProcessor` compile-time nullability validator. |

---

## Java Target Highlights in This Fork

The measured three-way figures in the next two bullets are the published `4.13.2.22` scorecard (compared horizontally against **`org.antlr:4.13.2`** and **`com.tunnelvisionlabs:4.9.0`**), followed by the **`4.13.2.24-SNAPSHOT` (Wave 6)** additions verified across OpenJDK 8, 17, and 25:

* **Opt-in Java codegen passes (`JavaTarget` + `JavaOutputModelOptimizer`):** Tag `4.13.2.22` / `4.13.2.23` enables **17** fork `Target.supports*` flags (all defaulting to `false` on `Target` and enabled exclusively in `JavaTarget`). On unmodified upstream Java 8 grammars compiled with OpenJDK 8 `javac`, those 17 passes cut `JavaParser` source lines by **−47.7%** (`10,268 → 5,371`), total method bytecode by **−43.9%** (`36,992 B → 20,749 B`), and methods exceeding HotSpot C2's 325-byte `FreqInlineSize` threshold by **−86.1%** (`36 → 5`). On the larger JLS SE 8 `Java8Parser`, bytecode drops **−36.8%** (`66,344 B → 41,960 B`), `> 325 B` methods drop **−62.5%** (`56 → 21`), and exact Modified-UTF-8 segmentation eliminates ATN string splitting (`2 → 0` split segments), while lexer bytecode drops **−93.3% / −93.9%** (`3 → 0` oversized methods). On **`4.13.2.24-SNAPSHOT`**, `JavaTarget` enables **22** fork `Target.supports*` flags (adding `supportsDirectPrecedenceCheck`, `supportsCompactListenerAndVisitor`, `supportsCompactControlFlow` with `getCompactLineWidth() = 220`, `supportsFastLeftRecursiveRule`, and `supportsDirectPrecedenceSwitch`), cutting generated `.java` LOC a further **`−54.9%` to `−61.4%`** beyond `4.13.2.23`.
* **High-throughput, low-allocation runtime:** Across 9 isolated-JVM OpenJDK 8 benchmarks on JDK 8's `src.zip` (17,689 `.java` files, 181.37 MiB), `me.sunlan:4.13.2.22` achieves a **`1.97×`** geometric-mean speedup / **`−70.1%`** heap-allocation reduction over `org.antlr:4.13.2` and **`2.17×`** / **`−77.2%`** over `com.tunnelvisionlabs:4.9.0` (including **−49.2%** smaller retained live DFA heap on full JDK 8 parsing: `108.51 MiB` vs. `213.56 MiB`). **`4.13.2.24-SNAPSHOT` (Wave 6)** builds further on that baseline with quiescence-gated `FlatLexerTable` / `FlatLexerState`, 256-slot compact 8 B/token `TokenList` pages, split `TokenStreamCursor` + `CommonTokenStreamCursor` + `CodePointTokenBatcher`, unified monomorphic 32-byte `SmallChildList` + `SmallChildListOps` (replacing `LazyTerminalChildList`), `ShadowFullDFA`, `PrecedenceLL1Analyzer`, Loom-aware `ThreadScratchPool`, and zero-HPPC pure-Java tables—beating `4.13.2.23` across **`33 / 33`** primary suite × JDK geometric means on OpenJDK 8, 17, and 25 ([Wave 6 verification report](perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)).
* **Static predicate diagnostics:** `PredicatePurityAnalyzer` emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), and Java-only `UseDefAnalyzer` emits **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`) for raw `_ctx`/`_localctx` usage inside semantic predicates.
* **Opt-in runtime tools & telemetry:** `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy` (with continuation & missing-separator diagnostics on `4.13.2.24-SNAPSHOT`), `LexerDiagnostics` (`@since 4.13.2.24`), `PureSemanticSpec<V>`, `CommonTokenStream.setDiscardOffChannelTokens(boolean)`, and pull-based `ATN.getDfaStats()` / `Parser.getDfaStats()` / `Lexer.getDfaStats()` (`@since 4.13.2.24`).
* **Migration & compatibility note:** The `4.13.2.22` audit counted a **100% strict public-type superset** of `com.tunnelvisionlabs:4.9.0` (`193 → 201` public runtime types, `0` removed, on Java 8+), preserved through `4.13.2.23` and `4.13.2.24-SNAPSHOT`. Migrating from `org.antlr:4.13.2` to tag `4.13.2.23` involves compile-time-checked differences inherited from the `tunnelvisionlabs` API lineage (such as `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` getters, `Parser.getInputStream()`, non-generic `TokenFactory`, `RecognitionException.getContext()`, and `CharStreams.fromFile` vs. `fromPath`; see the full [Migration Friction Matrix](antlr4-three-way-comparison.md#52-migration-friction-matrix)). **`4.13.2.24-SNAPSHOT`** adds an additive compatibility bridge (`CharStreams.fromPath`, `Parser.getTokenStream()`/`setTokenStream`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`; full list in [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)) eliminating most mechanical migration edits. Within `me.sunlan:4.13.2.x`, previously compiled parsers remain binary-compatible with newer runtimes, whereas regenerated recognizers require the matching (or newer) `antlr4-runtime` version for newly introduced `protected final` `Parser` hooks.

See [Three-Way Distribution Comparison](antlr4-three-way-comparison.md) for the complete horizontal evaluation and migration checklist, and [Optimized Fork Technical Reference](optimized-fork.md) for the complete catalog of runtime mechanisms, reserved `Parser` hooks, and compatibility contracts.

---

## Build Systems

### Maven

By default, `me.sunlan:antlr4-maven-plugin` (`Antlr4Mojo`) scans `src/main/antlr4` and automatically passes `-package` matching each grammar's subdirectory path relative to `src/main/antlr4`, so `.g4` files placed under `src/main/antlr4/org/abcd/examples/arrayinit/` do not need an explicit `@header { package ...; }` declaration.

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
       <antlr4.version>4.13.2.23</antlr4.version>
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
    antlr "me.sunlan:antlr4:4.13.2.23"
    implementation "me.sunlan:antlr4-runtime:4.13.2.23"
}
```

Place `.g4` grammars under `src/main/antlr/` and run `./gradlew build`. Unlike `antlr4-maven-plugin`, Gradle's built-in `antlr` plugin does not automatically pass `-package` based on directory layout—either configure `generateGrammarSource { arguments += ["-package", "org.abcd.examples.arrayinit"] }` or declare `package ...;` in `@header`.

### Nullability Validation (`me.sunlan:antlr4-annotations`)

`me.sunlan:antlr4-annotations:4.13.2.23` provides `@NotNull` / `@Nullable` (`org.antlr.v4.runtime.misc`) together with `NullUsageProcessor` (which reports `SourceVersion.RELEASE_8`), registered via `META-INF/services/javax.annotation.processing.Processor` so `javac` discovers it automatically when present on the annotation-processor path (or compile classpath on JDK 8–20). On JDK 21–22 implicit classpath annotation processing emits a deprecation note, and on **JDK 23+** it is disabled by default (JDK-8306819), so pass it explicitly on the annotation-processor path:

* **Maven:** add `me.sunlan:antlr4-annotations:4.13.2.23` as a `provided` dependency (and under `maven-compiler-plugin`'s `<annotationProcessorPaths>` on JDK 21+).
* **Gradle:** declare `compileOnly "me.sunlan:antlr4-annotations:4.13.2.23"` and `annotationProcessor "me.sunlan:antlr4-annotations:4.13.2.23"`.

`NullUsageProcessor` validates conflicting `@NotNull`/`@Nullable` pairs, annotations on `void` methods, `@Nullable` on primitive types, and incompatible override variance at compile time. Because `antlr4-annotations` shares `org.antlr.v4.runtime.misc` with `antlr4-runtime` (where it is an `<optional>true</optional>` dependency), modular JDK 9+ builds should keep `antlr4-annotations` on the annotation-processor path or compile classpath rather than alongside `antlr4-runtime` on `--module-path` (`4.13.2.23` and later also declare JPMS `Automatic-Module-Name` headers across all published JARs; see [optimized-fork.md](optimized-fork.md#api-compatibility-and-subclass-contracts)).

---

## Development Environments (IDEs)

* **IntelliJ IDEA:** Install the official [ANTLR v4 grammar plugin](https://plugins.jetbrains.com/plugin/7358-antlr-v4) from JetBrains Marketplace (*Settings/Preferences → Plugins → Marketplace*, see also the [plugin repository](https://github.com/antlr/intellij-plugin-v4)). Note that the plugin embeds its own ANTLR version for live preview; rely on Maven (`me.sunlan:antlr4-maven-plugin`) or Gradle (`me.sunlan:antlr4`) for generating the optimized Java sources used at build time.
* **Visual Studio Code:** Install the [ANTLR4 grammar syntax support extension](https://github.com/mike-lischke/vscode-antlr4) (`mike-lischke.vscode-antlr4`) for syntax highlighting, railroad diagrams, ATN graphs, and interactive grammar debugging (like IntelliJ's plugin, use Maven or Gradle for `me.sunlan` Java code generation).
* **Eclipse (legacy/unmaintained):** The archived [ANTLR 4 IDE plugin (`jknack/antlr4ide`)](https://github.com/jknack/antlr4ide) historically provided syntax highlighting, rule navigation, and syntax diagrams.
* **NetBeans / Standalone (legacy/unmaintained):** [ANTLRWorks 2](https://tunnelvisionlabs.com/products/demo/antlrworks) by Sam Harwell provides a NetBeans-based grammar editing environment.
