# Overview of the ANTLR Runtime Test Suite

ANTLR 4's test suite spans two complementary kinds of tests:

* **Direct Java unit tests** for runtime internals ([`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/)) and tool internals ([`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/): `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/`), plus plugin and performance-equivalence tests in `antlr4-maven-plugin` and `perf-testsuite`.
* **Template-generated runtime tests** generated from language-agnostic StringTemplate (`.stg`) test definitions in [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/) and executed inside the `tool` module against the Java target.

---

## How Template-Based Runtime Tests Work

This repository (`daniellansun/antlr4`, branch `opt`) builds and executes **Java** runtime tests only (external target repositories can consume `me.sunlan:runtime-testsuite` and `me.sunlan:antlr4-testgen-maven-plugin` with their own `<Target>.test.stg`).

1. **Test templates (`runtime-testsuite`):** [`TestGenerator.java`](../runtime-testsuite/src/org/antlr/v4/testgen/TestGenerator.java) reads the 16 test categories indexed in [`Index.stg`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg) alongside a target-specific template file—for Java, [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg).
2. **Automatic test generation (`tool`):** `tool/pom.xml` binds [`me.sunlan:antlr4-testgen-maven-plugin`](../antlr4-testgen-maven-plugin/pom.xml) (`antlr4.testgen` goal) directly to the `generate-test-sources` lifecycle phase—no special Maven profile is needed. Running `mvn -pl tool generate-test-sources` or `mvn test` emits 16 `Test*.java` classes under `tool/target/generated-test-sources/antlr4-tests/org/antlr/v4/test/runtime/`.
3. **Reactor execution order:** During `mvn test`, Maven executes `runtime/Java`'s runtime unit tests first, then runs `tool` (which generates and runs both the 16 `org.antlr.v4.test.runtime.Test*` suites and the hand-written `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/` suites in the same Surefire execution), followed by `antlr4-maven-plugin` and `perf-testsuite`. *(Note: `runtime/JavaAnnotations`, `runtime-testsuite`, and `antlr4-testgen-maven-plugin` run no JUnit tests.)*
4. **Updating `.stg` templates:** If you edit any file under `runtime-testsuite/resources/...`, reinstall `runtime-testsuite` before re-running `tool` tests so `antlr4-testgen-maven-plugin` sees the updated templates:
   ```bash
   mvn install -pl runtime-testsuite -Dgpg.skip=true
   mvn -pl tool test -Dantlr.testinprocess=true -Dtest=org.antlr.v4.test.runtime.TestParserExec
   ```

---

## Running Tests

* **Full suite (matching CI):** run `./test.sh` (quick local run) or the full CI command with JaCoCo coverage and JVM `-ea` assertions:
  ```bash
  MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test \
    -DENABLE_JACOCO=true \
    -Dantlr.testinprocess=true \
    -Djava.awt.headless=true \
    -DJDK_SOURCE_ROOT=../runtime/Java/src \
    -Dperformance.package=
  ```
* **Install locally without signing:** `mvn clean install -DskipTests -Dgpg.skip=true` (see [building-antlr.md](building-antlr.md) for brand-new-version bootstrap order).
* **Filter individual suites:** use `-Dtest=...` against `tool` or `runtime/Java` (for example, `mvn -pl tool test -Dantlr.testinprocess=true -Dtest='org.antlr.v4.test.runtime.Test*Lexer*'`).

For full system properties (`-DENABLE_JACOCO=true`, `BaseTest` flags) and instructions on adding or ignoring tests, see [ANTLR Project Unit Tests](antlr-project-testing.md).
