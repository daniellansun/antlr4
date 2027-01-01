# ANTLR Project Unit Tests

This repository (`daniellansun/antlr4`, branch `opt`) ships and tests the **Java** runtime and tool only (requiring **JDK 8** and **Apache Maven `3.9.2` or newer** to compile the source reactor and run authoritative full-reactor tests and JaCoCo coverage; enforced by `maven-enforcer-plugin:3.6.2`; CI builds with JDK 8 and runs `mvn verify`—Surefire unit tests + Failsafe OSGi/packaging ITs—across **JDK 8, 11, 17, 21, and 25**; no C#, Python, Node.js, Go, Swift, or C++ toolchains are needed).

---

## Test Suite Layout

Unit and integration tests are organized across four Maven modules:

| Module | Test Location | Scope |
| --- | --- | --- |
| `runtime/Java` | [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/) | Direct Java runtime unit tests (`804` Surefire tests across `195` suites) plus Failsafe packaging/OSGi integration tests (`5` ITs across `2` suites: `RuntimePackagingManifestIT` Gate G1 and `RuntimeOsgiResolutionIT` Gate G2 with embedded Apache Felix `7.0.5`), covering lexing, `CharStreams` (including `fromByteBuffer` and `CodePointBuffer.Builder.appendUtf8` / `CodePointUtf8ChunkDecoder`), `TokenList` / `LineIndex` / `TokenStreamCursor` / `CommonTokenStreamCursor` / `CodePointTokenBatcher` / `CodePointByteFrontierScanner`, `SlidingWindowTokenStream` (including `setMaxBufferedTokens`), `TokenTextCache`, `SmallChildList` / `SmallChildListOps` / `SmallChildListWalker`, iterative stack-safe `Trees`, `FlatCst` / `FlatCstTriviaIndex` / `FlatCstHybridSupport` / `FlatCstPackedCursor` (`-flat-cst`), `GreenCst` / `GreenSlab` / `RedNode` / `RedCursor` / `Incremental*` sessions (`-green-cst`), `FlatLexerTable` / `FlatLexerCharChunkScanner` / `FlatLexerCharChunkMultilineWalker` / `FlatLexerByteScanner` / `FlatLexerByteLineFreeScanner` / `FlatLexerByteTableSupport` / `FlatLexerExclusionScanner` / `FlatLexerLineFreeScanner` / `FlatLexerNonAsciiWalker` / `FlatLexerHopcroftMinimizer` / `LexerKeywordTable` / `LexerModeMinterms`, `StaticLexerDfaSupport` / `StaticLexerDfaV2Decoder` / `StaticParserDfaSupport` (opt-in AOT static DFAs), `FlatParserDfaTable` / `ShadowFullDFA` / `DfaEvictor` / `DfaByteEstimator` / `ColdEdgeSingleFlight`, `ATNVarint32Serializer` / `ATNVarint32Deserializer` / `ATNv4Deserializer` (large-scale `varint32` & read-only ATN v4), `PrecedenceLL1Analyzer` / `ContextFollowAnalyzer` / `MultiHopContextGuard`, `ATNStaticSummary` / `StaticLL1Analyzer` / `ZeroTokenCycleAnalyzer`, `EpsilonClosure` / `BfsClosureWorklist` / `FreshReturnTracker`, `ThreadScratchPool`, `DFA` / edge maps / `DfaStats`, `PredDecisionTree` / `PredicateAllowListMatcher` / `PredicateCseSupport`, `SoftKeywordSupport`, `ResilientErrorStrategy` / `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable` / `ErrorMessageCatalog` / `ErrorMessageContext` / `LexerDiagnostics`, `MSLLParserInterpreter`, `RuntimeMetaData`, `NullUsageProcessor` (`TestNullUsageProcessor`), `RuleDependencyProcessor` (`TestRuleDependencyProcessor`), and `TestHppcApiBoundary` (`0` HPPC API leaks). |
| `tool` (hand-written) | [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) | Tool static-analysis, direct `.g4` parsing (`DirectG4Parser` / `DirectG4Lexer` / `DirectG4RuleParser` / `Antlr3GrammarParserFallback`), direct left-recursion analysis (`DirectLeftRecursiveRuleAnalyzer` / `DirectLeftRecursiveAstMatcher`), grammar-transformation, `ToolOptionDispatcher`, `StGroupDebugState`, `ErrorFormatLoader`, GraalVM native-image metadata, `ToolFileSystem` VFS SPI (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`, `TestToolVirtualFileSystem`, `TestToolVfsIntegrationAndConcurrency`, `BaseTestInMemorySupport`), `caseInsensitive`, `unicodedata.bin` / `UnicodeBinaryReader`, `DirectJavaCodeEmitter` / `St4JavaFragmentBridge` / `PrecompiledSTGroup`, `JavaTarget` / `JavaOutputModelOptimizer` (plus `JavaCompactLayoutOptimizer`, `JavaFlatDispatchOptimizer`, `JavaLeftRecursiveSafetyAnalyzer`, `JavaPrecedenceSwitchOptimizer`, `HugeRuleOutliner`, `CompactSwitchOptimizer`, `BoundedLL2Optimizer`, `BoundedLL2PrecedenceOptimizer`, `FlatCstEligibilityAnalyzer` / `FlatCstBroadEligibilityHelper`, `GreenCstCodeGenSupport` / `DirectJavaGreenCstEmitter`, `AstProjectionValidator` / `AstProjectionCodeGen`, `SoftKeywordLowerer`, `ParameterizedRuleExpander`, `LexerQuantifierSimplifier`), opt-in AOT static DFA builders (`StaticLexerDfaBuilder`, `StaticLexerDfaV2Encoder`, `StaticParserDfaBuilder`, `StaticPrecedenceDfaBuilder`), `-split-parser`, `-flat-cst`, `-green-cst`, `-bounded-ll2`, `-gen-ast` / `-ast-spec`, `-diag-ambiguity` (`AmbiguityCounterexampleLint`), `-perf-lint` (`GrammarPerfLinter` / `ActionPredicatePurityLint` / `LexerRuleShadowingAnalyzer`), `.messages` compiler (`ErrorMessagesCompiler`), large-scale ATN end-to-end tests, `TargetProvider` SPI / `TargetProviderDiscovery`, `ATNSerializationCache`, `PredicatePurityAnalyzer` / `UseDefAnalyzer`, `TestRig`, and `Interpreter` tests (`910` tests across `168` suites under `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/`). |
| `tool` (generated runtime tests) | `tool/target/generated-test-sources/antlr4-tests/org/antlr/v4/test/runtime/` | 16 JUnit test classes (`379` tests in `Test*.java`, extending `org.antlr.v4.test.tool.BaseTest`) generated automatically during `generate-test-sources` by `tool/pom.xml`'s `maven-antrun-plugin` + `build-helper-maven-plugin` invoking `TestGenerator.main` directly against [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/) and [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg). |
| `antlr4-maven-plugin` | [`antlr4-maven-plugin/src/test/`](../antlr4-maven-plugin/src/test/) | Maven plugin integration, incremental-cache, content-preserving output, AOT static DFA, opt-in CLI/config fingerprinting, stale-output pruning, and edge-case coverage tests (`46` tests across `11` suites, including `Antlr4MojoTest` with `1` skipped, `TestAntlr4MojoNextGenOptions`, `TestContentPreservingOutput`, `TestGrammarDependencies`, `TestHelpMojo`, `TestMojoIncrementalAndConcurrency`, `TestStaleOutputPrunerEf10`, `TestStaticDfaMojoEf9`, and `TestCovMojo*`). |
| `perf-testsuite` | [`perf-testsuite/test/`](../perf-testsuite/test/) | Serial & parallel Groovy and Java parse-equivalence tests (`TestGroovySerialParallelParse`, `TestJavaSerialParallelParse`, `10` tests across `2` suites). |

> **Note:** `runtime-testsuite` itself contains **no** JUnit tests—it holds `TestGenerator` and the `.stg` test definitions compiled and invoked directly by `tool/pom.xml` during `generate-test-sources` (see [Runtime Test Generation Overview](runtimetests-overview.md)). Across all four test modules on OpenJDK 8, `mvn verify` executes **`2,154` tests across `394` suites** (`804` Surefire unit tests across `195` suites + `5` Failsafe packaging/OSGi ITs across `2` suites in `runtime/Java`, `1,289` across `184` suites in `tool`—`379` in the `16` generated runtime suites and `910` in `168` hand-written suites—`46` across `11` suites in `antlr4-maven-plugin`, and `10` across `2` suites in `perf-testsuite`), delivering **`98.90%` line / `94.51%` branch / `99.69%` method** combined JaCoCo coverage across `runtime/Java` (`99.27%` / `96.05%` / `99.82%`), `tool` (`98.53%` / `92.69%` / `99.52%`), and `antlr4-maven-plugin` (`98.59%` / `96.63%` / `100.00%`)—with **`99.17%` line / `94.95%` branch / `99.78%` method** on hand-written non-GUI production code. Surefire reports `9` skipped tool tests when `-DJDK_SOURCE_ROOT=...` is set (`10` without it) and `1` skipped plugin test. Across the 5-JDK CI matrix (JDK 8, 11, 17, 21, and 25) and direct modern-JDK runs (`-Dmaven.compiler.release=8` on JDK 11, 17, 21, and 25), all **`809 / 809`** `runtime/Java` unit & Failsafe packaging/OSGi tests (`197` suites) pass with `0` skips and `0` `--add-opens` flags.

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

*(On headless Linux environments, prefer the `mvn verify` CI command below with `-Djava.awt.headless=true` and `MAVEN_OPTS="-Xmx1g"`, which also runs Failsafe OSGi/packaging integration tests; zero bootstrap install is needed even on a freshly bumped version—see [building-antlr.md](building-antlr.md#installing-locally).)*

### Full CI Command (Headless + Failsafe ITs + JaCoCo Coverage + Multi-JDK Matrix)

Matches [`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml) on JDK 8 and generates JaCoCo XML/HTML coverage reports at `runtime/Java/target/site/jacoco/`, `tool/target/site/jacoco/`, and `antlr4-maven-plugin/target/site/jacoco/`:

```bash
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn verify \
  -DENABLE_JACOCO=true \
  -Dantlr.testinprocess=true \
  -Djava.awt.headless=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=
```

To verify on **JDK 11, 17, 21, or 25** while building with JDK 8 (matching the cross-JDK CI matrix):

```bash
MAVEN_OPTS="-Xmx1g -Djava.awt.headless=true" mvn verify \
  -Djvm="/path/to/jdk-25/bin/java" \
  -DargLine="-ea -Djava.awt.headless=true" \
  -Dantlr.testinprocess=true \
  -DJDK_SOURCE_ROOT=../runtime/Java/src \
  -Dperformance.package=
```

### Important System Properties

* `-Dantlr.testinprocess=true` — runs generated test recognizers in-process inside the Surefire JVM rather than spawning a separate `java` process per test. Surefire 3.7.0 still does **not** automatically forward POM `<properties>` into the forked test JVM, so pass `-Dantlr.testinprocess=true` explicitly on the command line (including for `-pl tool` subset runs).
* `-DJDK_SOURCE_ROOT=../runtime/Java/src` — enables `org.antlr.v4.test.tool.TestPerformance.compileJdk` (skipped via `Assume.assumeTrue` when unset). Note that a `JDK_SOURCE_ROOT` environment variable takes precedence over `-DJDK_SOURCE_ROOT` if set.
* `-Dperformance.package=` — overrides `TestPerformance`'s default `"java.lang"` subpackage filter so it parses the specified `JDK_SOURCE_ROOT` tree directly.
* `-Djava.awt.headless=true` — prevents AWT GUI crashes on headless CI runners (headless AWT tests assert `HeadlessException` and bypass live `JDialog` paths).
* `-DENABLE_JACOCO=true` — activates the root-hoisted JaCoCo `0.8.16` profile across the reactor, enabling JVM `-ea` assertions in forked Surefire and Failsafe test JVMs.
* `BaseTest` debugging flags: `-Dantlr.strictcompile=true`, `-Dantlr.preserve-test-dir=true`, `-Dantlr.java-test-dir=/path/to/existing/dir` *(the target directory must already exist)*.

---

## Running Test Subsets

Ensure artifacts are installed locally first (`mvn clean install -DskipTests`; see [building-antlr.md](building-antlr.md#installing-locally)).

### Run `runtime/Java` Unit & Integration Tests

```bash
mvn -pl runtime/Java -am verify -Dsurefire.failIfNoSpecifiedTests=false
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
3. Register the new `<TestName>` entry in `<Category>/Index.stg` (**mandatory**—`TestGenerator` discovers tests exclusively through each category's `Index.stg`). Because `tool/pom.xml` reads `../runtime-testsuite/resources` directly during `generate-test-sources`, run `tool` tests immediately without reinstalling `runtime-testsuite`:
   ```bash
   mvn -pl tool -am test -Dantlr.testinprocess=true -Dtest=org.antlr.v4.test.runtime.TestParserExec -Dsurefire.failIfNoSpecifiedTests=false
   ```

### Ignoring a Template Test

* Across all targets: add `Options ::= [ "Ignore": "reason" ]` inside the `.stg` test template.
* For Java only: add `"<Category>.<TestName>": "reason"` to the `IgnoredTests` map in [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg).

### Adding Java Runtime API or Tool Unit Tests

* **Java runtime internals / API tests:** Add JUnit 4 tests under [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/).
* **Tool / codegen / static-analysis tests:** Add JUnit 4 tests under [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) (extending `org.antlr.v4.test.tool.BaseTest` when compiling/executing generated grammars).
