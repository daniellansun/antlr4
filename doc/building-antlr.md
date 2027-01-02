# Building ANTLR from Source

Most users consume ANTLR 4 directly from Maven Central (`me.sunlan:antlr4`, `me.sunlan:antlr4-runtime`, `me.sunlan:antlr4-maven-plugin`; `me.sunlan:antlr4-annotations` is relocated to `antlr4-runtime` on `4.13.2.25-SNAPSHOT`). Follow this guide if you are contributing to this repository (`daniellansun/antlr4`, branch `opt`) or testing local runtime/codegen changes.

---

## Prerequisites

* **JDK 8** to build the repository and run the authoritative full-reactor test suite (`BaseTest.getCompileOptions()` compiles generated test recognizers with `-g -source 1.8 -target 1.8 -implicit:class -Xlint:-options`, and `tool/test` relies on JDK 8 `SecurityManager` and in-process `javac` APIs). CI ([`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml)) builds with Zulu **JDK 8** + Maven `3.9.16` on Linux (`ubuntu-24.04`) and Windows (`windows-2025`), runs `mvn verify` (Surefire unit tests + Failsafe OSGi/packaging ITs) across **JDK 8, 11, 17, 21, and 25** (forking Surefire/Failsafe onto JDK 11/17/21/25 via `-Djvm`), runs Gate G4 consumer AP/JPMS `--module-path` (`verify-gate-g4.sh`), Gate G5 cross-timezone reproducible builds (`maven-artifact-plugin:3.7.0`), Gradle relocation, and JDK 25 build-JDK `--release 8` verification, plus GraalVM Community 25 JVM & Native Image CLI legs (`verify-native-image.sh`). Published JARs compile to Java 8 bytecode (`<source>1.8</source>` / `<target>1.8</target>`, classfile major `52`) under `-Xlint -Xlint:-serial` with `<maven.compiler.failOnWarning>true</maven.compiler.failOnWarning>` (`-Werror` across all modules) and run on **Java 8+**; when building directly on JDK 9+, root `pom.xml`'s `jdk9plus-release` profile activates `--release 8` automatically (`-Dmaven.compiler.release=8` can also be passed explicitly), and all `943 / 943` portable `runtime/Java` tests pass with `0` skips and `0` `--add-opens`.
* **Apache Maven `3.9.2` or newer — or the bundled Maven Wrapper (`./mvnw` / `mvnw.cmd`):** The repository includes Maven Wrapper `3.3.4` (`only-script`, pinned to Apache Maven **`3.9.16`** with SHA-256 verification in [`.mvn/wrapper/maven-wrapper.properties`](../.mvn/wrapper/maven-wrapper.properties)), and [`.mvn/jvm.config`](../.mvn/jvm.config) automatically sets `-Xmx1g -Djava.awt.headless=true` for every Maven invocation. Root `pom.xml` enforces Maven `>= 3.9.2` (`central-publishing-maven-plugin:0.12.0` requirement; `maven-surefire-plugin:3.7.0` requires `>= 3.9.0`), Java 8 bytecode across compile/runtime/provided dependencies, zero duplicate classes, pinned plugin versions (`banSnapshots=true`, `banMavenDefaults=true`), and strict Javadoc (`<maven.javadoc.failOnError>true</maven.javadoc.failOnError>`, `<maven.javadoc.failOnWarnings>true</maven.javadoc.failOnWarnings>`, `<doclint>html,syntax,reference</doclint>`) via `maven-enforcer-plugin:3.6.2`, while [`.gitattributes`](../.gitattributes) enforces LF line endings and binary attributes across OSes. During `verify`, `runtime/Java` runs `verify-runtime-jar` (pure Ant), `RuntimePackagingManifestIT` (Gate G1), and `RuntimeOsgiResolutionIT` (Gate G2, embedded Apache Felix `7.0.5`), and `tool` runs `ToolPackagingIT` (verifying both modular `antlr4.jar` and shaded `antlr4-complete.jar`).

---

## Clone the Repository

```bash
git clone -b opt https://github.com/daniellansun/antlr4.git
cd antlr4
```

---

## Reactor Modules

Root `pom.xml` (Maven group `me.sunlan`, version **`4.13.2.25-SNAPSHOT`**; latest published tag **`4.13.2.24`**) coordinates **7 Maven projects** (1 parent POM + 6 submodules; legacy `antlr4-testgen-maven-plugin` was retired from the reactor in `4.13.2.25-SNAPSHOT` while prior `<= 4.13.2.24` releases remain on Maven Central):

| Module Path | Maven Artifact | Published to Central? | Purpose |
| --- | --- | :---: | --- |
| `.` | `me.sunlan:antlr4-master` | Yes (POM) | Self-contained parent POM (`org.sonatype.oss:oss-parent:9` retired) |
| `runtime/Java` | `me.sunlan:antlr4-runtime` | Yes (JAR) | Optimized Java 8 runtime directly owning `@NotNull`, `@Nullable`, and `NullUsageProcessor` (`0` HPPC/shaded classes; `verify-runtime-jar` fails the build if any remain; OSGi R7/R8 manifest + Gradle incremental AP metadata) |
| `runtime/JavaAnnotations` | `me.sunlan:antlr4-annotations` | Yes (POM relocation) | Transitional Maven POM-only `<relocation>` -> `me.sunlan:antlr4-runtime` (zero duplicate classes; retired in `4.14.0`) |
| `tool` | `me.sunlan:antlr4` | Yes (modular JAR + `:complete` CLI JAR) | Grammar compiler (with direct zero-ANTLR3-parser `.g4` frontend `DirectG4Parser` / `DirectG4RuleParser` / `DirectG4ElementParser` + `Antlr3GrammarParserFallback`, direct `LeftRecursiveRuleTransformer` → `DirectLeftRecursiveRuleAnalyzer`, zero-ST4 cold startup via `DirectJavaCodeEmitter` / `DirectUtf8FileWriter` / `StGroupDebugState` / `ErrorFormatLoader` / `TargetProviderDiscovery`), `TestRig`, `Interpreter`, zero-reflection `ToolOptionDispatcher` & bundled GraalVM `native-image` metadata (`-Pnative-image`), `ToolFileSystem` VFS SPI, opt-in AOT static DFA builders, `.messages`/AST/CST/incremental codegen, static lints, `JavaTarget` code generator, and `ToolPackagingIT` Failsafe JAR verification |
| `antlr4-maven-plugin` | `me.sunlan:antlr4-maven-plugin` | Yes (JAR) | Parallel-safe (`threadSafe = true`) Maven plugin with pure Java 8 NIO `GrammarFileScanner`, SHA-256 incremental builds & spec tracking, opt-in `splitParser`, `flatCst`, `greenCst`, `staticLexerDfa`/`staticParserDfa`, `boundedLl2`, `perfLint`, `diagAmbiguity`, `compileErrorMessages`/`checkErrorMessages`/`requireFullCoverage`, `genAst`/`astSpec`, streaming `preserveUnchangedOutputs`, and automatic stale-output pruning |
| `runtime-testsuite` | `me.sunlan:runtime-testsuite` | No (internal) | Language-agnostic `.stg` runtime test templates & `TestGenerator` |
| `perf-testsuite` | `me.sunlan:antlr4-perf-testsuite` | No (internal) | Serial/parallel Groovy & Java checks, Unicode 11+ `graphemes.g4` (`TestGraphemesLexer`), and JMH `1.37` benchmarks |

---

## Installing Locally

GPG signing (`maven-gpg-plugin`), `-sources.jar` (`source:jar-no-fork`), and `-javadoc.jar` (`javadoc:jar`) are bound strictly inside `-Prelease`, and internal reactor plugin cycles (`MNG-1911`) have been eliminated—so even a brand-new version builds and installs locally in **one command** without `-Dgpg.skip=true`:

```bash
./mvnw clean install -DskipTests   # or: mvn clean install -DskipTests
```

To also verify `-sources.jar`, strict Javadoc (`failOnError=true`, `failOnWarnings=true`, `doclint=html,syntax,reference`), `-Werror` compilation, and release-mode Enforcer checks locally without a GPG key:

```bash
./mvnw clean verify -Prelease -Dgpg.skip=true -DskipTests
```

Local artifacts are installed under `~/.m2/repository/me/sunlan/` (for example, `antlr4-runtime/4.13.2.25-SNAPSHOT/antlr4-runtime-4.13.2.25-SNAPSHOT.jar` and `antlr4/4.13.2.25-SNAPSHOT/antlr4-4.13.2.25-SNAPSHOT.jar`, plus `antlr4-4.13.2.25-SNAPSHOT-complete.jar`). Depend on published tag **`4.13.2.24`** from Maven Central when you are not building this tree. *(Warning: never run `mvn install` while POMs carry an already-published release version, as it would overwrite cached Maven Central release artifacts in `~/.m2/repository/me/sunlan/`.)*

### Optional: Build the JMH Microbenchmark JAR

Package and run the JMH microbenchmark JAR (the shaded benchmark JAR itself runs on JDK 8 or higher, including JDK 11, 17, 21, and 25; `createDependencyReducedPom=false` keeps the workspace clean):

```bash
mvn -pl perf-testsuite -am package -DskipTests -Pjmh
java -Xms1g -Xmx2g -XX:+UseG1GC -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark -prof gc
```

### Optional: Build a GraalVM Native Image CLI (`-Pnative-image`, `4.13.2.25-SNAPSHOT`)

`tool` bundles reachability metadata under `tool/resources/META-INF/native-image/me.sunlan/antlr4/` (`native-image.properties`, `reflect-config.json`—explicitly registering `GrammarAST` subclasses, `LexerGrammar`, ST4 writers `AutoIndentWriter` / `NoIndentWriter` / `FastAutoIndentWriter`, and output-model types, verified by `TestNativeImageReflectConfig`—and `resource-config.json`) paired with zero-reflection CLI dispatch (`ToolOptionDispatcher`) and an optional `-Pnative-image` profile in `tool/pom.xml`. With GraalVM `native-image` on `PATH`, compile the standalone native binary `tool/target/antlr4` from the shaded `-complete.jar`:

```bash
./mvnw -pl tool -am verify -DskipTests -Pnative-image
```

---

## How Bootstrapping Works

ANTLR 4 uses earlier tools or isolated `antrun` passes to compile its own internal grammars, annotation processor, and binary resources without reactor cycles:

* `runtime/Java/pom.xml` generates `RuntimeVersion.java` (`RuntimeMetaData.VERSION`) from `${project.version}` via `templating-maven-plugin:3.2.1`, compiles `XPathLexer.g4` using `me.sunlan:antlr4-maven-plugin:${antlr4.bootstrap.version}` (currently `4.13.2.24`, strictly prior to `${project.version}` to avoid a Maven reactor cycle), compiles `NotNull`/`Nullable`/`NullUsageProcessor` in Pass 1 (`process-sources`, `fork="true"`) into `target/null-processor-classes`, and runs Pass 2 (`default-compile`) with `-processor org.antlr.v4.runtime.misc.NullUsageProcessor`.
* `tool/pom.xml` compiles its ANTLR 3 `.g` grammars using `org.antlr:antlr3-maven-plugin:3.5.3`, runs `UnicodeDataBinaryGenerator` (`com.ibm.icu:icu4j:77.1`, Unicode 16.0, `<scope>provided</scope>`) and `PrecompiledSTGroupGenerator` during `process-classes`, and compiles + invokes `runtime-testsuite`'s 5-file `TestGenerator` directly via `maven-antrun-plugin` + `build-helper-maven-plugin` during `generate-test-sources` (zero unpublished `<dependency>` in `me.sunlan:antlr4`'s published POM).
* `perf-testsuite/pom.xml` invokes freshly built `org.antlr.v4.Tool` directly via `maven-antrun-plugin` (`fork="true"`) + `build-helper-maven-plugin` during `generate-sources`.

---

## Running Tests & IDE Import

* **Unit & integration tests with JaCoCo coverage:** See [ANTLR Project Unit Tests](antlr-project-testing.md) (or run `./test.sh` / `./mvnw verify -DENABLE_JACOCO=true`).
* **IntelliJ IDEA:** Open the root `pom.xml` via *File → Open* (import as Maven project). Run `mvn clean test-compile` (or *Generate Sources and Update Folders*) once so generated sources (`tool/target/generated-sources/antlr3`, `tool/target/generated-test-sources/antlr4-tests`, `runtime/Java/target/generated-sources/antlr4`, `runtime/Java/target/generated-sources/java-templates`, `perf-testsuite/target/generated-sources/antlr4`) and `process-classes` binary resources (`unicodedata.bin`, `*.stg.bin`) are populated for IDE indexing (do not manually mark `runtime/Java/src-templates` as a Sources Root).
