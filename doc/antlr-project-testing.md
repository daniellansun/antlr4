# ANTLR Project Unit Tests

This repository (`daniellansun/antlr4`, branch `opt`) ships and tests the **Java** runtime and tool only (requiring **JDK 8** and **Apache Maven `3.9.2` or newer**—or the bundled Maven Wrapper `./mvnw` / `mvnw.cmd` pinned to Maven **`3.9.16`**, with [`.mvn/jvm.config`](../.mvn/jvm.config) automatically setting `-Xmx1g -Djava.awt.headless=true`—to compile the source reactor under `-Werror` and run authoritative full-reactor tests and JaCoCo coverage; enforced by `maven-enforcer-plugin:3.6.2`; CI builds with Zulu JDK 8 on Linux `ubuntu-24.04` and Windows `windows-2025` and runs `mvn verify`—Surefire unit tests + Failsafe OSGi/packaging ITs—across **JDK 8, 11, 17, 21, and 25** plus GraalVM Community 25 JVM & Native Image CLI; no C#, Python, Node.js, Go, Swift, or C++ toolchains are needed).

---

## Test Suite Layout

Unit and integration tests are organized across four Maven modules:

| Module | Test Location | Scope |
| --- | --- | --- |
| `runtime/Java` | [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/) | Direct Java runtime unit tests (`938` Surefire tests across `204` suites) plus Failsafe packaging/OSGi integration tests (`5` ITs across `2` suites: `RuntimePackagingManifestIT` Gate G1 and `RuntimeOsgiResolutionIT` Gate G2 with embedded Apache Felix `7.0.5`), covering lexing, `CharStreams` (including `fromByteBuffer` and `CodePointBuffer.Builder.appendUtf8` / `CodePointUtf8ChunkDecoder`), `TokenList` / `LineIndex` / `TokenStreamCursor` / `CommonTokenStreamCursor` / `CodePointTokenBatcher` / `CodePointByteFrontierScanner`, `SlidingWindowTokenStream` (including `setMaxBufferedTokens`), `TokenTextCache`, `SmallChildList` / `SmallChildListOps` / `SmallChildListWalker` (including `VirtualWalkPoolHolder` & `RuntimeTreeSupport.isCurrentThreadVirtual`), iterative stack-safe `Trees`, `FlatCst` / `FlatCstTriviaIndex` / `FlatCstHybridSupport` / `FlatCstPackedCursor` / `FlatCstTriviaBridge` (`-flat-cst`), `GreenCst` / `GreenSlab` / `RedNode` / `RedCursor` / `Incremental*` sessions (`-green-cst`), `FlatLexerTable` / `FlatLexerCharChunkScanner` / `FlatLexerCharChunkMultilineWalker` / `FlatLexerByteScanner` / `FlatLexerByteLineFreeScanner` / `FlatLexerByteTableSupport` / `FlatLexerExclusionScanner` / `FlatLexerLineFreeScanner` / `FlatLexerNonAsciiWalker` / `FlatLexerHopcroftMinimizer` / `LexerKeywordTable` / `LexerModeMinterms` / `LexerMintermEdgeCache` (including `isStaticEofError`), `StaticLexerDfaSupport` / `StaticLexerDfaV2Decoder` / `StaticParserDfaSupport` (opt-in AOT static DFAs), `FlatParserDfaTable` / `ATNConfigSetColdSupport` / `ParserSimulatorColdSupport` (including `tryFastFullContext`) / `ShadowFullDFA` / `DfaEvictor` / `DfaByteEstimator` / `ColdEdgeSingleFlight`, `ATNVarint32Serializer` / `ATNVarint32Deserializer` / `ATNv4Deserializer` (large-scale `varint32` & read-only ATN v4), `PrecedenceLL1Analyzer` / `ContextFollowAnalyzer` / `MultiHopContextGuard`, `ATNStaticSummary` / `StaticLL1Analyzer` / `ZeroTokenCycleAnalyzer`, `EpsilonClosure` / `BfsClosureWorklist` / `FreshReturnTracker`, `ThreadScratchPool`, `DFA` / edge maps / `DfaStats`, `PredDecisionTree` / `PredicateAllowListMatcher` / `PredicateCseSupport`, `SoftKeywordSupport`, `ResilientErrorStrategy` / `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable` / `ErrorMessageCatalog` / `ErrorMessageContext` / `LexerDiagnostics`, `MSLLParserInterpreter`, `RuntimeMetaData`, `NullUsageProcessor` (`TestNullUsageProcessor`), `RuleDependencyProcessor` (`TestRuleDependencyProcessor`), and `TestHppcApiBoundary` (`0` HPPC API leaks). |
| `tool` (hand-written & Failsafe IT) | [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) | Tool static-analysis, direct `.g4` parsing (`DirectG4Parser` / `DirectG4Lexer` / `DirectG4RuleParser` / `DirectG4ElementParser` / `Antlr3GrammarParserFallback`), direct left-recursion analysis (`LeftRecursiveRuleTransformer` / `DirectLeftRecursiveRuleAnalyzer` / `DirectLeftRecursiveAstMatcher`), grammar-transformation, `ToolOptionDispatcher`, `StGroupDebugState`, `ErrorFormatLoader`, `DirectUtf8FileWriter`, GraalVM native-image metadata (`TestNativeImageReflectConfig` / `ReflectConfigJsonParser`), `ToolFileSystem` VFS SPI (`MemoryToolFileSystem`, `OverlayToolFileSystem`, `NioToolFileSystem`, `TestToolVirtualFileSystem`, `TestToolVfsIntegrationAndConcurrency`, `BaseTestInMemorySupport`), `caseInsensitive`, `unicodedata.bin` / `UnicodeBinaryReader`, `DirectJavaCodeEmitter` / `St4JavaFragmentBridge` / `PrecompiledSTGroup`, `JavaTarget` / `JavaOutputModelOptimizer` (plus `JavaCompactLayoutOptimizer` / `Target.supportsCompactRuleDispatch()` / `TestCompactRuleDispatchCodegen`, `JavaFlatDispatchOptimizer`, `JavaLeftRecursiveSafetyAnalyzer`, `JavaPrecedenceSwitchOptimizer`, `HugeRuleOutliner`, `CompactSwitchOptimizer`, `BoundedLL2Optimizer`, `BoundedLL2PrecedenceOptimizer`, `FlatCstEligibilityAnalyzer` / `FlatCstBroadEligibilityHelper`, `GreenCstCodeGenSupport` / `DirectJavaGreenCstEmitter`, `AstProjectionValidator` / `AstProjectionCodeGen`, `SoftKeywordLowerer`, `ParameterizedRuleExpander`, `LexerQuantifierSimplifier`), opt-in AOT static DFA builders (`StaticLexerDfaBuilder`, `StaticLexerDfaV2Encoder`, `StaticParserDfaBuilder`, `StaticPrecedenceDfaBuilder`), `-split-parser`, `-flat-cst`, `-green-cst`, `-bounded-ll2`, `-gen-ast` / `-ast-spec`, `-diag-ambiguity` (`AmbiguityCounterexampleLint`), `-perf-lint` (`GrammarPerfLinter` / `ActionPredicatePurityLint` / `LexerRuleShadowingAnalyzer`), `.messages` compiler (`ErrorMessagesCompiler`), large-scale ATN end-to-end tests, `TargetProvider` SPI / `TargetProviderDiscovery`, `ATNSerializationCache`, `PredicatePurityAnalyzer` / `UseDefAnalyzer`, `TestRig`, and `Interpreter` unit tests (`1,042` Surefire tests across `177` suites under root `org.antlr.v4` [`TestStGroupDebugAndInterpreterData`, `TestDirectUtf8FileWriterAndInterp`] plus `analysis/`, `automata/`, `codegen/`, `gui/`, `misc/`, `parse/`, `semantics/`, `test/tool/`, `tool/`, and `unicode/`), plus Failsafe packaging integration tests (`2` ITs in `1` suite: `ToolPackagingIT`, verifying modular `antlr4.jar` and shaded `antlr4-complete.jar` manifests, licenses, isolation, and Java 8 bytecode). |
| `tool` (generated runtime tests) | `tool/target/generated-test-sources/antlr4-tests/org/antlr/v4/test/runtime/` | 16 JUnit test classes (`379` tests in `Test*.java`, extending `org.antlr.v4.test.tool.BaseTest`) generated automatically during `generate-test-sources` by `tool/pom.xml`'s `maven-antrun-plugin` + `build-helper-maven-plugin` invoking `TestGenerator.main` directly against [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/) and [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg). |
| `antlr4-maven-plugin` | [`antlr4-maven-plugin/src/test/`](../antlr4-maven-plugin/src/test/) | Maven plugin integration, pure Java 8 NIO glob scanning (`GrammarFileScanner` / `TestGrammarFileScanner`), incremental-cache, content-preserving output, AOT static DFA, opt-in CLI/config fingerprinting, stale-output pruning, and edge-case coverage tests (`56` tests across `13` suites, including `Antlr4MojoTest` with `1` skipped, `TestGrammarFileScanner`, `TestAntlr4MojoNextGenOptions`, `TestContentPreservingOutput`, `TestGrammarDependencies`, `TestHelpMojo`, `TestMojoIncrementalAndConcurrency`, `TestPluginWave1QualityAndPerf`, `TestStaleOutputPrunerEf10`, `TestStaticDfaMojoEf9`, and `TestCovMojo*`). |
| `perf-testsuite` | [`perf-testsuite/test/`](../perf-testsuite/test/) | Serial & parallel Groovy and Java parse-equivalence tests plus Unicode 11+ Emoji modifier lexing checks (`TestGroovySerialParallelParse`, `TestJavaSerialParallelParse`, and `TestGraphemesLexer` exercising `graphemes.g4`, `12` tests across `3` suites). |

> **Note:** `runtime-testsuite` itself contains **no** JUnit tests—it holds `TestGenerator` and the `.stg` test definitions compiled and invoked directly by `tool/pom.xml` during `generate-test-sources` (see [Runtime Test Generation Overview](runtimetests-overview.md)). Across all four test modules on OpenJDK 8, `mvn verify` executes **`2,434` tests across `416` suites** (`938` Surefire unit tests across `204` suites + `5` Failsafe packaging/OSGi ITs across `2` suites = `943` across `206` suites in `runtime/Java`; `1,421` Surefire unit tests across `193` suites—`379` in `16` generated runtime suites and `1,042` in `177` hand-written suites—+ `2` Failsafe packaging ITs in `1` suite [`ToolPackagingIT`] = `1,423` across `194` suites in `tool`; `56` across `13` suites in `antlr4-maven-plugin`; and `12` across `3` suites in `perf-testsuite`), delivering **`99.33%` line (`97,061/97,717`) / `97.58%` branch (`70,782/72,535`) / `99.16%` instruction / `99.74%` method (`10,555/10,582`) / `99.84%` class (`1,211/1,213`)** combined JaCoCo coverage across the 3 shipped modules: `runtime/Java` (`99.53%` L / `98.04%` B / `99.83%` M), `tool` (`99.12%` L / `97.02%` B / `99.63%` M), and `antlr4-maven-plugin` (`99.24%` L / `98.66%` B / `100.00%` M; `HelpMojo.java` `100.00%` L / `100.00%` B / `100.00%` M, handwritten plugin sources `99.15%` L / `98.50%` B / `100.00%` M), with **`98.89%` line (`2,493/2,521`) / `92.23%` branch (`1,910/2,071`)** diff coverage across the `77` changed production files. Surefire reports `9` pre-existing skipped `tool` tests under the default `JDK_SOURCE_ROOT` (`10` if overridden to empty) and `1` pre-existing skipped plugin test (`10` total). Across the 5-JDK CI matrix (JDK 8, 11, 17, 21, and 25 on Linux & Windows) and direct modern-JDK runs (`jdk9plus-release` automatic `--release 8` on JDK 11, 17, 21, and 25), all **`943 / 943`** `runtime/Java` unit & Failsafe packaging/OSGi tests (`206` suites) pass with `0` skips and `0` `--add-opens` flags, portable `tool` suites (`TestCompactRuleDispatchCodegen,TestPrecompiledSTGroupAndFastAdaptor`) pass `8 / 8` on JDK 17 & 25, and 2-vCPU plugin concurrency stress (`TestMojoIncrementalAndConcurrency`) passes `20 / 20` consecutive runs.

---

## Running the Full Test Suite

### Quick Script (`./test.sh`)

```bash
./test.sh
```

which executes:

```bash
exec mvn verify -DENABLE_JACOCO=true "$@"
```

*(Extra Maven flags such as `-pl runtime/Java -am` or `-Dtest=...` can be passed directly to `./test.sh`. [`.mvn/jvm.config`](../.mvn/jvm.config) automatically supplies `-Xmx1g -Djava.awt.headless=true`, and root `pom.xml` / `tool/pom.xml` automatically forward `-ea`, headless AWT, `antlr.testinprocess=true`, `JDK_SOURCE_ROOT`, and `performance.package=` to all forked Surefire & Failsafe JVMs—running both unit tests and Failsafe OSGi/packaging ITs with zero bootstrap install needed even on a freshly bumped version; see [building-antlr.md](building-antlr.md#installing-locally).)*

### Full CI Command (Headless + Failsafe ITs + JaCoCo Coverage + Multi-JDK Matrix)

Matches [`.github/workflows/build-test.yml`](../.github/workflows/build-test.yml) on Linux JDK 8 (Windows JDK 8 runs `mvn verify`) and generates merged UT+IT JaCoCo XML/HTML coverage reports at `runtime/Java/target/site/jacoco/`, `tool/target/site/jacoco/`, and `antlr4-maven-plugin/target/site/jacoco/`:

```bash
./mvnw verify -DENABLE_JACOCO=true   # or: mvn verify -DENABLE_JACOCO=true
```

To verify on **JDK 11, 17, 21, or 25** while building with JDK 8 (matching the Linux & Windows cross-JDK CI matrix):

```bash
./mvnw verify -Djvm="/path/to/jdk-25/bin/java"
```

### Important System Properties & Fork Configuration

* **Automatic Surefire & Failsafe `3.7.0` forwarding:** Root `pom.xml` configures `<systemPropertyVariables>` to forward `<antlr.testinprocess>${antlr.testinprocess}</antlr.testinprocess>` (default `true`, running generated test recognizers in-process inside the forked Surefire JVM) and sets `<argLine>@{jacoco.argLine} ${antlr.defaultArgLine} ${argLine}</argLine>` where `<antlr.defaultArgLine>` defaults to `-ea -Djava.awt.headless=${antlr.headless}` (`antlr.headless=true`, preventing AWT GUI crashes on headless CI runners; pass `-Dantlr.headless=false` to exercise non-headless `TreeViewer` dialogs).
* **Automatic `tool` defaults (`JDK_SOURCE_ROOT` & `performance.package`):** `tool/pom.xml` defaults `<JDK_SOURCE_ROOT>${project.basedir}/../runtime/Java/src</JDK_SOURCE_ROOT>` and `<performance.package/>` and forwards both automatically to forked Surefire JVMs via `<systemPropertyVariables>`, enabling `org.antlr.v4.test.tool.TestPerformance.compileJdk` out of the box (override via `-DJDK_SOURCE_ROOT=...` or the `JDK_SOURCE_ROOT` environment variable, which takes precedence when set; setting it empty skips `compileJdk` via `Assume.assumeTrue`).
* **Parallel Surefire forks (`<surefire.forkCount>`):** Root `pom.xml` defines `<surefire.forkCount>1C</surefire.forkCount>` while `<pluginManagement>` defaults `<forkCount>1</forkCount>` (inherited by `perf-testsuite`); `runtime/Java` and `tool` explicitly opt in via `<forkCount>${surefire.forkCount}</forkCount>` (`reuseForks=true`), whereas `antlr4-maven-plugin` explicitly pins `<forkCount>1</forkCount>` to prevent Takari `AbstractTestResources.getBasedir()` cross-fork directory races on `target/test-projects`.
* `-DENABLE_JACOCO=true` — activates the root-hoisted `jacoco-maven-plugin:0.8.16` profile across the reactor, writing per-fork `jacoco-ut-${surefire.forkNumber}.exec` and `jacoco-it-${surefire.forkNumber}.exec` files and merging both unit and integration coverage into `target/jacoco.exec` and XML/HTML reports (excluding `Test*.class`, `*Test.class`, and `*IT.class`).
* `BaseTest` debugging flags: `-Dantlr.strictcompile=true`, `-Dantlr.preserve-test-dir=true`, `-Dantlr.java-test-dir=/path/to/existing/dir` *(the target directory must already exist)*.

---

## Running Test Subsets

Ensure reactor modules are built/resolved cleanly (use `-am -Dsurefire.failIfNoSpecifiedTests=false` for filtered SNAPSHOT runs, or run `./mvnw clean install -DskipTests` first; see [building-antlr.md](building-antlr.md#installing-locally)).

### Run `runtime/Java` Unit & Integration Tests

```bash
./mvnw -pl runtime/Java -am verify -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl runtime/Java -am test -Dtest=TestMSLLParserInterpreter,TestResilientErrorStrategy -Dsurefire.failIfNoSpecifiedTests=false
```

### Run Specific Generated Runtime, Tool Unit, or Packaging IT Tests in `tool`

```bash
# Single generated runtime test category (antlr.testinprocess=true is forwarded automatically)
./mvnw -pl tool -am test -Dtest=org.antlr.v4.test.runtime.TestParserExec -Dsurefire.failIfNoSpecifiedTests=false

# All generated lexer runtime tests
./mvnw -pl tool -am test -Dtest='org.antlr.v4.test.runtime.Test*Lexer*' -Dsurefire.failIfNoSpecifiedTests=false

# Specific hand-written tool test
./mvnw -pl tool -am test -Dtest=org.antlr.v4.semantics.TestSemanticsPipelinesAndPurity -Dsurefire.failIfNoSpecifiedTests=false

# Tool Failsafe packaging IT (modular antlr4.jar & shaded antlr4-complete.jar)
./mvnw -pl tool -am verify -Dit.test=ToolPackagingIT -DskipUTs -Dsurefire.failIfNoSpecifiedTests=false
```

### Run `perf-testsuite` Correctness Checks or JMH Benchmarks

```bash
./mvnw -pl perf-testsuite -am test -Dsurefire.failIfNoSpecifiedTests=false
```

For JMH microbenchmarks, see [building-antlr.md](building-antlr.md#optional-build-the-jmh-microbenchmark-jar).

---

## Adding or Ignoring Tests

### Adding a Runtime Template Test (`.stg`)

1. Choose one of the 16 categories listed in [`runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg`](../runtime-testsuite/resources/org/antlr/v4/test/runtime/templates/Index.stg) (for example, `ParserExec/`, `LexerExec/`, `LeftRecursion/`, `BaseContext/`).
2. Create `<TestName>.stg` in that category directory defining `TestType`, `Grammar`, `Rule` (omitted for `Lexer` tests), `Input`, `Output`, `Errors`, and optional `Options` (use language-neutral templates such as `<writeln("$text")>` mapped per target in `Java.test.stg`).
3. Register the new `<TestName>` entry in `<Category>/Index.stg` (**mandatory**—`TestGenerator` discovers tests exclusively through each category's `Index.stg`). Because `tool/pom.xml` reads `../runtime-testsuite/resources` directly during `generate-test-sources`, run `tool` tests immediately without reinstalling `runtime-testsuite`:
   ```bash
   ./mvnw -pl tool -am test -Dtest=org.antlr.v4.test.runtime.TestParserExec -Dsurefire.failIfNoSpecifiedTests=false
   ```

### Ignoring a Template Test

* Across all targets: add `Options ::= [ "Ignore": "reason" ]` inside the `.stg` test template.
* For Java only: add `"<Category>.<TestName>": "reason"` to the `IgnoredTests` map in [`tool/test/org/antlr/v4/test/runtime/java/Java.test.stg`](../tool/test/org/antlr/v4/test/runtime/java/Java.test.stg).

### Adding Java Runtime API or Tool Unit Tests

* **Java runtime internals / API tests:** Add JUnit 4 tests under [`runtime/Java/test/org/antlr/v4/runtime/`](../runtime/Java/test/org/antlr/v4/runtime/).
* **Tool / codegen / static-analysis tests:** Add JUnit 4 tests under [`tool/test/org/antlr/v4/`](../tool/test/org/antlr/v4/) (extending `org.antlr.v4.test.tool.BaseTest` when compiling/executing generated grammars).
