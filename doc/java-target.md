# Java Target

The **Java target** is the sole bundled runtime and code-generation target in this repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, current release **`4.13.2.22`**). All published JARs target **Java 8+** (bytecode classfile major `52`) and are continuously verified on both OpenJDK 8 and OpenJDK 25.

---

## Artifacts Published for Java

| Maven Coordinate | Role |
| --- | --- |
| `me.sunlan:antlr4-runtime:4.13.2.22` | Self-contained runtime library. Internal HPPC (`0.9.1`) collections are minimized and relocated into `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc` with **zero** transitive HPPC dependency and **zero** HPPC types on any `public` or `protected` API. |
| `me.sunlan:antlr4:4.13.2.22` | ANTLR 4 tool (`org.antlr.v4.Tool`), `org.antlr.v4.gui.TestRig`, and `JavaTarget` code generator. Published as a standard Maven artifact (with transitive dependencies `antlr4-runtime`, `antlr4-annotations`, `antlr-runtime:3.5.3`, `ST4:4.3.4`, `org.abego.treelayout.core:1.0.3`; no `:complete` uber-JAR is published). |
| `me.sunlan:antlr4-maven-plugin:4.13.2.22` | Maven plugin for compiling `.g4` grammars during builds. |
| `me.sunlan:antlr4-annotations:4.13.2.22` | `@NotNull` / `@Nullable` annotations (`org.antlr.v4.runtime.misc`) and `NullUsageProcessor` compile-time nullability validator. |

---

## Java Target Highlights in This Fork

Beyond standard ANTLR 4 Java target capabilities, `me.sunlan:antlr4` and `me.sunlan:antlr4-runtime` provide:

* **17 Java-only opt-in codegen passes (`JavaTarget` + `JavaOutputModelOptimizer`):** All 17 fork `Target.supports*` flags default to `false` on `Target` and are enabled exclusively in `JavaTarget`, shrinking generated parsers (e.g., `GroovyParser.java` down `41.62%` across `4.13.2.21`–`4.13.2.22` to `9,843` lines, with oversized methods `> 325 B` down `22 → 15` on `apache/groovy`'s grammar) and aligning generated rules with HotSpot C2 inlining thresholds.
* **High-throughput, low-allocation runtime:** Zero-copy `CharStreams.fromString` (including a JDK 9+ Compact Strings fast path where HotSpot C2 inlines `String.codePointCount(0, len)` to an O(1) `LATIN1` coder check), `CodePointLexerRunner` with atomic `DFAState.AsciiSelfLoopSnapshot`, dual-mode chunked `TokenList` + unified `TokenStreamCursor`, 24-byte `SmallChildList` + `LazyTerminalChildList`, volatile-snapshot `ATN.Ll1Table`, cursorless warm SLL, and 24-byte `ATNConfig`.
* **Static predicate diagnostics:** `PredicatePurityAnalyzer` emits **Warning `206`** (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`), and Java-only `UseDefAnalyzer` emits **Warning `207`** (`RAW_JAVA_CONTEXT_IN_PREDICATE`) for raw `_ctx`/`_localctx` usage inside semantic predicates.
* **Opt-in runtime tools:** `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, `PureSemanticSpec<V>`, and `CommonTokenStream.setDiscardOffChannelTokens(boolean)`.
* **Compatibility note:** Existing recognizers compiled with `4.13.2.21` and earlier `4.13.2.x` releases remain binary-compatible with `antlr4-runtime:4.13.2.22`. Recognizers regenerated with `antlr4:4.13.2.22` rely on new reserved `protected final` / `protected static` hooks on `Parser` and therefore require `antlr4-runtime:4.13.2.22` or newer.

See [Optimized Fork Technical Reference](optimized-fork.md) for the complete catalog of runtime mechanisms, reserved `Parser` hooks, and compatibility contracts.

---

## Build Systems

### Maven

By default, `me.sunlan:antlr4-maven-plugin` (`Antlr4Mojo`) scans `src/main/antlr4` and automatically passes `-package` matching each grammar's subdirectory path relative to `src/main/antlr4`, so `.g4` files placed under `src/main/antlr4/org/example/arrayinit/` do not need an explicit `@header { package ...; }` declaration.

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
       <antlr4.version>4.13.2.22</antlr4.version>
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

Gradle's built-in `antlr` plugin works seamlessly with `me.sunlan:antlr4`. Because Gradle's `antlr` configuration extends `api` by default (which would leak the compiler tool and its dependencies onto your runtime classpath), isolate the tool configuration and depend on `antlr4-runtime` for compilation/runtime:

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

// Keep the ANTLR compiler tool off the runtime classpath
configurations.implementation {
    exclude group: 'me.sunlan', module: 'antlr4'
}

dependencies {
    antlr "me.sunlan:antlr4:4.13.2.22"
    implementation "me.sunlan:antlr4-runtime:4.13.2.22"
}
```

Place `.g4` grammars under `src/main/antlr/` (or configure `generateGrammarSource`) and run `./gradlew build`.

### Nullability Validation (`me.sunlan:antlr4-annotations`)

`me.sunlan:antlr4-annotations:4.13.2.22` provides `@NotNull` / `@Nullable` (`org.antlr.v4.runtime.misc`) together with `NullUsageProcessor`, registered via `META-INF/services/javax.annotation.processing.Processor` so `javac` discovers it automatically when present on the annotation-processor path (or compile classpath on JDK 8–20). On JDK 21+ (where implicit annotation processing from the classpath is disabled by default), pass it explicitly on the annotation-processor path:

* **Maven:** add `me.sunlan:antlr4-annotations:4.13.2.22` as a `provided` dependency (and under `maven-compiler-plugin`'s `<annotationProcessorPaths>` on JDK 21+).
* **Gradle:** declare `compileOnly "me.sunlan:antlr4-annotations:4.13.2.22"` and `annotationProcessor "me.sunlan:antlr4-annotations:4.13.2.22"`.

`NullUsageProcessor` validates conflicting `@NotNull`/`@Nullable` pairs, annotations on `void` methods, `@Nullable` on primitive types, and incompatible override variance at compile time.

---

## Development Environments (IDEs)

* **IntelliJ IDEA:** Install the official [ANTLR v4 grammar plugin](https://plugins.jetbrains.com/plugin/7358-antlr-v4) from JetBrains Marketplace (*Settings/Preferences → Plugins → Marketplace*, see also the [plugin repository](https://github.com/antlr/intellij-plugin-v4)). Note that the plugin embeds its own ANTLR version for live preview; rely on Maven (`me.sunlan:antlr4-maven-plugin`) or Gradle (`me.sunlan:antlr4`) for generating the optimized Java sources used at build time.
* **Eclipse:** The [ANTLR 4 IDE plugin](https://marketplace.eclipse.org/content/antlr-ide) provides syntax highlighting, rule navigation, and syntax diagrams.
* **NetBeans / Standalone:** [ANTLRWorks 2](http://tunnelvisionlabs.com/products/demo/antlrworks) by Sam Harwell provides a NetBeans-based grammar editing environment.
