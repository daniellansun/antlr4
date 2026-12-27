# ANTLR Project Unit Tests

This repository (`daniellansun/antlr4`, branch `opt`) ships and tests the **Java** runtime and tool only (requiring **JDK 8** and **Maven 3.9 or newer** to run the source test suite and JaCoCo coverage (`maven-surefire-plugin` 3.7.0 refuses Maven 3.8 and older); no C#, Python, Node.js, Go, Swift, or C++ toolchains are needed).

---

## Test Suite Layout

Unit tests are organized across four Maven modules:

| Module | Test Location | Scope |
| --- | --- | --- |
| `runtime/Java` | [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/) | Direct Java runtime unit tests (`474` tests across `102` suites) covering lexing, `CharStreams`, `TokenList` / `TokenStreamCursor` / `CommonTokenStreamCursor` / `CodePointTokenBatcher`, `SlidingWindowTokenStream`, `TokenTextCache`, `SmallChildList` / `SmallChildListOps` / `SmallChildListWalker`, `FlatCst` (`-flat-cst`), `FlatLexerTable` / `FlatLexerByteScanner` / `FlatLexerHopcroftMinimizer` / `LexerKeywordTable` / `LexerModeMinterms`, `FlatParserDfaTable` / `ShadowFullDFA` / `DfaEvictor` / `ColdEdgeSingleFlight`, `PrecedenceLL1Analyzer` / `ContextFollowAnalyzer`, `ATNStaticSummary` / `StaticLL1Analyzer` / `ZeroTokenCycleAnalyzer`, `EpsilonClosure` / `BfsClosureWorklist` / `FreshReturnTracker`, `ThreadScratchPool`, `DFA` / edge maps / `DfaStats`, `PredDecisionTree` / `PredicateAllowListMatcher` / `PredicateCseSupport`, `ResilientErrorStrategy` / `LexerDiagnostics`, `MSLLParserInterpreter`, `RuntimeMetaData`, and `TestHppcApiBoundary` (`0` HPPC API leaks). |
| `tool` (hand-written) | [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) | Tool static-analysis, grammar-transformation, `caseInsensitive`, `unicodedata.bin` / `UnicodeBinaryReader`, `DirectJavaCodeEmitter` / `PrecompiledSTGroup`, `JavaTarget` / `JavaOutputModelOptimizer` (plus `JavaCompactLayoutOptimizer`, `JavaFlatDispatchOptimizer`, `JavaLeftRecursiveSafetyAnalyzer`, `JavaPrecedenceSwitchOptimizer`, `HugeRuleOutliner`, `CompactSwitchOptimizer`, `BoundedLL2Optimizer`, `FlatCstEligibilityAnalyzer`, `LexerQuantifierSimplifier`), `-split-parser`, `-flat-cst`, `-perf-lint` (`GrammarPerfLinter` / `LexerRuleShadowingAnalyzer`), `TargetProvider` SPI, `ATNSerializationCache`, `PredicatePurityAnalyzer` / `UseDefAnalyzer`, `TestRig`, and `Interpreter` tests (`702` tests across `102` suites under `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/`). |
| `tool` (generated runtime tests) | `tool/target/generated-test-sources/antlr4-tests/org/antlr/v4/test/runtime/` | 16 JUnit test classes (`379` tests in `Test*.java`, extending `org.antlr.v4.test.tool.BaseTest`) generated automatically during `generate-test-sources` by `me.sunlan:antlr4-testgen-maven-plugin` from language-agnostic `.stg` templates in [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/) and [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg). |
| `antlr4-maven-plugin` | [`antlr4-maven-plugin/src/test/`](../antlr4-maven-plugin/src/test/) | Maven plugin integration and incremental-cache tests (`23` tests across `4` suites: `Antlr4MojoTest` with `1` skipped, `TestGrammarDependencies`, `TestHelpMojo`, and `TestMojoIncrementalAndConcurrency`). |
| `perf-testsuite` | [`perf-testsuite/test/`](../perf-testsuite/test/) | Serial & parallel Groovy and Java parse-equivalence tests (`TestGroovySerialParallelParse`, `TestJavaSerialParallelParse`, `10` tests across `2` suites). |

> **Note:** `runtime-testsuite` itself contains **no** JUnit tests—it packages `TestGenerator` and the `.stg` test definitions consumed by `antlr4-testgen-maven-plugin` when `tool` builds (see [Runtime Test Generation Overview](runtimetests-overview.md)). Across all four test modules on OpenJDK 8, the current reactor executes **`1,588` tests across `226` suites** (`474` across `102` suites in `runtime/Java`, `1,081` across `118` suites in `tool`—`379` in the `16` generated runtime suites and `702` in `102` hand-written suites—`23` across `4` suites in `antlr4-maven-plugin`, and `10` across `2` suites in `perf-testsuite`), delivering **`98.51%` line / `93.53%` branch** JaCoCo coverage across `runtime/Java` (`99.00%` / `94.95%`), `tool` (`97.99%` / `91.73%`), and `antlr4-maven-plugin` (`99.23%` / `98.94%`). Surefire reports `9` skipped tool tests when `-DJDK_SOURCE_ROOT=...` is set (`10` without it) and `1` skipped plugin test. On OpenJDK 17 and OpenJDK 25 (`-Dmaven.compiler.release=8`), all **`474 / 474`** `runtime/Java` tests (`102` suites) pass with `0` skips and `0` `--add-opens` flags.

---

## Running the Full Test Suite

### Quick Script (`./test.sh`)

```bash
./test.sh
```

which executes:

```bash
mvn clean test -Dantlr.testinprocess=true -DJDK_SOURCE_ROOT=../runtime/Java/src -Dperformance.package=
```

*(On headless Linux environments, prefer the CI command below with `-Djava.awt.headless=true` and `MAVEN_OPTS="-Xmx1g"`; on a brand-new version not yet in `~/.m2/repository`, run the bootstrap install in [building-antlr.md](building-antlr.md#first-build-of-a-brand-new-version-bootstrap-order) first so `antlr4-testgen-maven-plugin` and `antlr4-maven-plugin` resolve locally.)*

### Full CI Command (Headless + JaCoCo Coverage)

Matches [`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml) and generates JaCoCo XML/HTML coverage reports at `runtime/Java/target/site/jacoco/`, `tool/target/site/jacoco/`, and `antlr4-maven-plugin/target/site/jacoco/`:

```bash
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn test \
  -DENABLE_JACOCO=true \
  -Dantlr.testinprocess=true \
  -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=
```

### Important System Properties

* `-Dantlr.testinprocess=true` — runs generated test recognizers in-process inside the Surefire JVM rather than spawning a separate `java` process per test. Surefire 3.7.0 still does **not** automatically forward POM `<properties>` into the forked test JVM, so pass `-Dantlr.testinprocess=true` explicitly on the command line (including for `-pl tool` subset runs).
* `-DJDK_SOURCE_ROOT=../runtime/Java/src` — enables `org.antlr.v4.test.tool.TestPerformance.compileJdk` (skipped via `Assume.assumeTrue` when unset). Note that a `JDK_SOURCE_ROOT` environment variable takes precedence over `-DJDK_SOURCE_ROOT` if set.
* `-Dperformance.package=` — overrides `TestPerformance`'s default `"java.lang"` subpackage filter so it parses the specified `JDK_SOURCE_ROOT` tree directly.
* `-Djava.awt.headless=true` — prevents AWT GUI crashes on headless CI runners (headless AWT tests assert `HeadlessException` and bypass live `JDialog` paths).
* `-DENABLE_JACOCO=true` — activates the JaCoCo `0.8.16` profile on `runtime/Java`, `tool`, and `antlr4-maven-plugin`, and enables JVM `-ea` assertions in those forked test JVMs.
* `BaseTest` debugging flags: `-Dantlr.strictcompile=true`, `-Dantlr.preserve-test-dir=true`, `-Dantlr.java-test-dir=/path/to/existing/dir` *(the target directory must already exist)*.

---

## Running Test Subsets

Ensure artifacts are installed locally first (`mvn clean install -DskipTests -Dgpg.skip=true`; see [building-antlr.md](building-antlr.md)).

### Run `runtime/Java` Unit Tests

```bash
mvn -pl runtime/Java test
mvn -pl runtime/Java test -Dtest=TestMSLLParserInterpreter,TestResilientErrorStrategy
```

### Run Specific Generated Runtime or Tool Tests in `tool`

```bash
# Single generated runtime test category
mvn -pl tool test -Dantlr.testinprocess=true -Dtest=org.antlr.v4.test.runtime.TestParserExec

# All generated lexer runtime tests
mvn -pl tool test -Dantlr.testinprocess=true -Dtest='org.antlr.v4.test.runtime.Test*Lexer*'

# Specific hand-written tool test
mvn -pl tool test -Dantlr.testinprocess=true -Dtest=org.antlr.v4.semantics.TestSemanticsPipelinesAndPurity
```

### Run `perf-testsuite` Correctness Checks or JMH Benchmarks

```bash
mvn -pl perf-testsuite test
```

For JMH microbenchmarks, see [building-antlr.md](building-antlr.md#optional-build-the-jmh-microbenchmark-jar).

---

## Adding or Ignoring Tests

### Adding a Runtime Template Test (`.stg`)

1. Choose one of the 16 categories listed in [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg) (for example, `ParserExec/`, `LexerExec/`, `LeftRecursion/`, `BaseContext/`).
2. Create `<TestName>.stg` in that category directory defining `TestType`, `Grammar`, `Rule` (omitted for `Lexer` tests), `Input`, `Output`, `Errors`, and optional `Options` (use language-neutral templates such as `<writeln("$text")>` mapped per target in `Java.test.stg`).
3. Register the new `<TestName>` entry in `<Category>/Index.stg` (**mandatory**—`TestGenerator` discovers tests exclusively through each category's `Index.stg`), then reinstall `runtime-testsuite` before running `tool` tests (because `tool` resolves `runtime-testsuite` as a plugin dependency of `antlr4-testgen-maven-plugin` from `~/.m2/repository`):
   ```bash
   mvn install -pl runtime-testsuite -Dgpg.skip=true
   mvn -pl tool test -Dantlr.testinprocess=true -Dtest=org.antlr.v4.test.runtime.TestParserExec
   ```

### Ignoring a Template Test

* Across all targets: add `Options ::= [ "Ignore": "reason" ]` inside the `.stg` test template.
* For Java only: add `"<Category>.<TestName>": "reason"` to the `IgnoredTests` map in [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg).

### Adding Java Runtime API or Tool Unit Tests

* **Java runtime internals / API tests:** Add JUnit 4 tests under [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/).
* **Tool / codegen / static-analysis tests:** Add JUnit 4 tests under [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) (extending `org.antlr.v4.test.tool.BaseTest` when compiling/executing generated grammars).
