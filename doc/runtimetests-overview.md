# Overview of the ANTLR Runtime Test Suite

ANTLR 4's test suite spans two complementary kinds of tests:

* **Direct Java unit tests** for runtime internals ([`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/)) and tool internals ([`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/): root `org.antlr.v4` [`TestStGroupDebugAndInterpreterData`, `TestDirectUtf8FileWriterAndInterp`] plus `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/`), plus plugin and performance-equivalence tests in `antlr4-maven-plugin` and `perf-testsuite`.
* **Template-generated runtime tests** generated from language-agnostic StringTemplate (`.stg`) test definitions in [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/) and executed inside the `tool` module against the Java target.

---

## How Template-Based Runtime Tests Work

This repository (`daniellansun/antlr4`, branch `opt`) builds and executes **Java** runtime tests only. Starting with `4.13.2.25-SNAPSHOT`, `runtime-testsuite` is an internal reactor module excluded from Maven Central publishing and legacy `antlr4-testgen-maven-plugin` was retired from the reactor (external target repositories can build/install `runtime-testsuite` from source, invoke `TestGenerator.main` directly, or pin published `<= 4.13.2.24` coordinates with their own `<Target>.test.stg`).

1. **Test templates (`runtime-testsuite`):** [`TestGenerator.java`](../runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java) reads the 16 test categories indexed in [`Index.stg`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg) alongside a target-specific template file—for Java, [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg).
2. **Automatic test generation (`tool`):** `tool/pom.xml` compiles and invokes `runtime-testsuite`'s 5-file [`TestGenerator`](../runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java) directly during `generate-test-sources` via `maven-antrun-plugin` + `build-helper-maven-plugin` (honoring `-Dmaven.test.skip=true` and requiring zero unpublished POM dependencies or bootstrap plugin installs). Running `mvn -pl tool -am generate-test-sources` or `mvn verify` emits 16 `Test*.java` classes under `tool/target/generated-test-sources/antlr4-tests/org/antlr/v4/test/runtime/`.
3. **Reactor execution order:** During `mvn verify`, Maven executes `runtime/Java`'s runtime unit tests and Failsafe packaging/OSGi integration tests (`RuntimePackagingManifestIT`, `RuntimeOsgiResolutionIT`) first, then runs `tool` (which generates and runs both the 16 `org.antlr.v4.test.runtime.Test*` suites and the hand-written root `org.antlr.v4` (`TestStGroupDebugAndInterpreterData`, `TestDirectUtf8FileWriterAndInterp`) plus `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/` suites in Surefire, plus `ToolPackagingIT` in Failsafe), followed by `antlr4-maven-plugin` and `perf-testsuite`. *(Note: `runtime/JavaAnnotations` and `runtime-testsuite` run no JUnit tests.)*
4. **Updating `.stg` templates:** Because `tool/pom.xml` reads `../runtime-testsuite/resources` directly during `generate-test-sources`, edits under `runtime-testsuite/resources/...` take effect immediately on the next `tool` test run without reinstalling `runtime-testsuite`:
   ```bash
   mvn -pl tool -am test -Dtest=org.antlr.v4.test.runtime.TestParserExec -Dsurefire.failIfNoSpecifiedTests=false
   ```

---

## Running Tests

* **Full suite (matching CI):** run `./test.sh` (or `./mvnw verify -DENABLE_JACOCO=true` / `mvn verify -DENABLE_JACOCO=true` directly; the bundled Maven Wrapper `./mvnw` / `mvnw.cmd` pins Maven `3.9.16`, while `.mvn/jvm.config`, root `pom.xml`, and `tool/pom.xml` automatically configure `-Xmx1g`, JVM `-ea`, headless AWT, `antlr.testinprocess=true`, `JDK_SOURCE_ROOT`, and `performance.package=`):
  ```bash
  ./mvnw verify -DENABLE_JACOCO=true
  ```
* **Install locally:** `./mvnw clean install -DskipTests` (or `mvn clean install -DskipTests`; no `-Dgpg.skip=true` or multi-step bootstrap required—GPG signing runs only under `-Prelease`).
* **Filter individual suites:** use `-Dtest=...` against `tool` or `runtime/Java` (for example, `./mvnw -pl tool -am test -Dtest='org.antlr.v4.test.runtime.Test*Lexer*' -Dsurefire.failIfNoSpecifiedTests=false`, or `mvn` on Maven `>= 3.9.2`; `antlr.testinprocess=true` is forwarded automatically by root `pom.xml`).

For full system properties (`-DENABLE_JACOCO=true`, `BaseTest` flags) and instructions on adding or ignoring tests, see [ANTLR Project Unit Tests](antlr-project-testing.md).
