# Building ANTLR from Source

Most users consume ANTLR 4 directly from Maven Central (`me.sunlan:antlr4`, `me.sunlan:antlr4-runtime`, `me.sunlan:antlr4-maven-plugin`, `me.sunlan:antlr4-annotations`). Follow this guide if you are contributing to this repository (`daniellansun/antlr4`, branch `opt`) or testing local runtime/codegen changes.

---

## Prerequisites

* **JDK 8** to build the repository and run the authoritative full-reactor test suite (`BaseTest.getCompileOptions()` compiles generated test recognizers with `-g -source 1.8 -target 1.8 -implicit:class -Xlint:-options`, and `tool/test` relies on JDK 8 `SecurityManager` and in-process `javac` APIs). CI ([`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml)) builds with Zulu **JDK 8** + Maven `3.9.16` and runs Surefire across **JDK 8, 11, 17, 21, and 25** (forking Surefire onto JDK 11/17/21/25 via `-Djvm`). Published JARs compile to Java 8 bytecode (`<source>1.8</source>` / `<target>1.8</target>`, classfile major `52`) and run on **Java 8+**; portable `runtime/Java` and `antlr4-maven-plugin` tests also compile and run directly on JDK 11, 17, 21, and 25 with `-Dmaven.compiler.release=8` (`0` `--add-opens`).
* **Apache Maven 3.9 or newer** (`MAVEN_OPTS="-Xmx1g"` is recommended; CI uses `3.9.16`). `maven-surefire-plugin` 3.7.0 refuses Maven 3.8 and older. `runtime/Java`'s `verify-runtime-jar` gate is pure Ant. It runs during `verify`/`install`, requires `Automatic-Module-Name: org.antlr.antlr4.runtime`, and fails if the runtime JAR contains any `com/carrotsearch/**`, `org/antlr/v4/runtime/shaded/**`, or `it/unimi/dsi/fastutil/**` entry.

---

## Clone the Repository

```bash
git clone -b opt https://github.com/daniellansun/antlr4.git
cd antlr4
```

---

## Reactor Modules

Root `pom.xml` (Maven group `me.sunlan`, version **`4.13.2.25-SNAPSHOT`**; latest published tag **`4.13.2.24`**) coordinates **8 Maven projects** (1 parent POM + 7 submodules):

| Module Path | Maven Artifact | Purpose |
| --- | --- | --- |
| `.` | `me.sunlan:antlr4-master` | Parent POM |
| `runtime/JavaAnnotations` | `me.sunlan:antlr4-annotations` | `@NotNull`/`@Nullable` annotations and `NullUsageProcessor` |
| `runtime/Java` | `me.sunlan:antlr4-runtime` | Optimized Java 8 runtime (`0` HPPC/shaded classes; `verify-runtime-jar` fails the build if any remain) |
| `tool` | `me.sunlan:antlr4` | Grammar compiler, `TestRig`, `Interpreter`, zero-reflection `ToolOptionDispatcher` & bundled GraalVM `native-image` metadata (`META-INF/native-image/me.sunlan/antlr4/*`), `ToolFileSystem` VFS SPI, opt-in AOT static DFA builders, `.messages`/AST/CST/incremental codegen, static lints, and `JavaTarget` code generator. Local `package` builds also assemble the standalone CLI shaded artifact `antlr4-<version>-complete.jar` (Maven Central publishes modular JARs only). |
| `antlr4-maven-plugin` | `me.sunlan:antlr4-maven-plugin` | Parallel-safe (`threadSafe = true`) Maven plugin with SHA-256 incremental builds & spec tracking, opt-in `splitParser`, `flatCst`, `greenCst`, `staticLexerDfa`/`staticParserDfa`, `boundedLl2`, `perfLint`, `diagAmbiguity`, `compileErrorMessages`/`checkErrorMessages`/`requireFullCoverage`, `genAst`/`astSpec`, `preserveUnchangedOutputs`, and automatic stale-output pruning |
| `antlr4-testgen-maven-plugin` | `me.sunlan:antlr4-testgen-maven-plugin` | Generates Java runtime JUnit tests from `.stg` templates |
| `runtime-testsuite` | `me.sunlan:runtime-testsuite` | Language-agnostic `.stg` runtime test templates & `TestGenerator` |
| `perf-testsuite` | `me.sunlan:antlr4-perf-testsuite` | Serial/parallel Groovy & Java checks and JMH `1.37` benchmarks |

---

## Installing Locally (`-Dgpg.skip=true`)

Root `pom.xml` binds `maven-gpg-plugin` to the `verify` phase for Maven Central releases, so unsigned local installs **must** pass `-Dgpg.skip=true`.

### First Build of a Brand-New Version (Bootstrap Order)

When building a version not yet present in `~/.m2/repository/me/sunlan/`, install the parent POM and internal plugins first so `tool` (`antlr4-testgen-maven-plugin`) and `perf-testsuite` (`antlr4-maven-plugin`) can resolve them:

```bash
export MAVEN_OPTS="-Xmx1g"
mvn install -N -Dgpg.skip=true
mvn clean install -pl runtime-testsuite,antlr4-testgen-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl runtime/JavaAnnotations,runtime/Java,tool,antlr4-maven-plugin -DskipTests -Dgpg.skip=true
mvn clean install -pl perf-testsuite -DskipTests -Dgpg.skip=true
```

### Subsequent Builds

Once the version's internal plugins exist in `~/.m2/repository/me/sunlan/`, a single reactor build works directly:

```bash
mvn clean install -DskipTests -Dgpg.skip=true
```

Local artifacts are installed under `~/.m2/repository/me/sunlan/` (for example, `antlr4-runtime/4.13.2.25-SNAPSHOT/antlr4-runtime-4.13.2.25-SNAPSHOT.jar` and `antlr4/4.13.2.25-SNAPSHOT/antlr4-4.13.2.25-SNAPSHOT.jar`, plus the local CLI shaded `antlr4-4.13.2.25-SNAPSHOT-complete.jar`). Depend on published tag **`4.13.2.24`** from Maven Central when you are not building this tree. *(Warning: never run `mvn install` while POMs carry an already-published release version, as it would overwrite cached Maven Central release artifacts in `~/.m2/repository/me/sunlan/`.)*

### Optional: Build the JMH Microbenchmark JAR

After running the local bootstrap install above (so `me.sunlan:antlr4-maven-plugin:${project.version}` is installed in `~/.m2/repository`), package and run the JMH microbenchmark JAR (the shaded benchmark JAR itself can be executed on JDK 8 or higher, including JDK 11, 17, 21, and 25; remove untracked `perf-testsuite/dependency-reduced-pom.xml` afterwards if generated):

```bash
mvn -pl perf-testsuite -am package -DskipTests -Pjmh
java -Xms1g -Xmx2g -XX:+UseG1GC -jar perf-testsuite/target/benchmarks.jar RuntimeHotPathJmhBenchmark -prof gc
```

### Optional: Build a GraalVM Native Image CLI (`-Pnative-image`, `4.13.2.25-SNAPSHOT`)

`tool` bundles reachability metadata under `tool/resources/META-INF/native-image/me.sunlan/antlr4/` (`native-image.properties`, `reflect-config.json`, `resource-config.json`) paired with zero-reflection CLI dispatch (`ToolOptionDispatcher`) and an optional `-Pnative-image` profile in `tool/pom.xml`. With GraalVM `native-image` on `PATH`, compile the standalone native binary `tool/target/antlr4` from the local shaded `-complete.jar`:

```bash
mvn -pl tool -am verify -DskipTests -Dgpg.skip=true -Pnative-image
```

---

## How Bootstrapping Works

ANTLR 4 uses earlier tools to compile its own internal grammars and build-time binary resources:

* `tool/pom.xml` compiles its ANTLR 3 `.g` grammars using `org.antlr:antlr3-maven-plugin:3.5.3` and, during `process-classes` (`maven-antrun-plugin`), runs `UnicodeDataBinaryGenerator` (with `com.ibm.icu:icu4j:77.1`, **Unicode 16.0**, `<scope>provided</scope>`) to emit `unicodedata.bin` and `PrecompiledSTGroupGenerator` to precompile `Java.stg`, `JavaSplitParser.stg`, and `LeftRecursiveRules.stg` into binary `.stg.bin` resources (replacing `4.13.2.24`'s `string-template-maven-plugin` / generated `UnicodeData.java`).
* `runtime/Java/pom.xml` generates `RuntimeVersion.java` (`RuntimeMetaData.VERSION`) from `${project.version}` via `templating-maven-plugin:3.2.1` and compiles `XPathLexer.g4` using `me.sunlan:antlr4-maven-plugin:${antlr4.bootstrap.version}` (currently `4.13.2.23`, strictly prior to `${project.version}` to avoid a Maven reactor cycle).
* `tool/pom.xml` generates its 16 Java runtime JUnit test classes using `me.sunlan:antlr4-testgen-maven-plugin:${project.version}`.
* `perf-testsuite/pom.xml` compiles benchmark grammars using `me.sunlan:antlr4-maven-plugin:${project.version}`.

---

## Running Tests & IDE Import

* **Unit tests & JaCoCo coverage:** See [ANTLR Project Unit Tests](antlr-project-testing.md) (or run `./test.sh`).
* **IntelliJ IDEA:** Open the root `pom.xml` via *File → Open* (import as Maven project). Run the bootstrap `mvn install ... -Dgpg.skip=true` (or *Generate Sources and Update Folders*) once so generated sources (`tool/target/generated-sources/antlr3`, `tool/target/generated-test-sources/antlr4-tests`, `runtime/Java/target/generated-sources/antlr4`, `runtime/Java/target/generated-sources/java-templates`, `perf-testsuite/target/generated-sources/antlr4`) and `process-classes` binary resources (`unicodedata.bin`, `*.stg.bin`) are populated for IDE indexing (do not manually mark `runtime/Java/src-templates` as a Sources Root).
