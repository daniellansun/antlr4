# General

## What is the `me.sunlan` / `daniellansun/antlr4` optimized fork?

This repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**, **Java 8+**) continues and extends Sam Harwell's optimized fork of ANTLR 4 for high-throughput, low-allocation JVM recognizers such as Apache Groovy's Parrot parser.

Key horizontal highlights of **`me.sunlan:4.13.2.24`** compared with **`org.antlr:4.13.2`** (official upstream) and **`com.tunnelvisionlabs:4.9.0`** (`tvl`, the original optimized fork) on OpenJDK 8 against the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, 181.37 MiB):

* **`2.39×` geometric-mean speedup vs. `org.antlr:4.13.2` and `2.87×` vs. `tvl:4.9.0`** across 9 isolated-JVM Latin-square benchmarks (**`29/29` and `29/29` universal paired round sweep**; per-JVM `2.37×` / `2.90×`; 100% SHA-256 bit-identical token streams and parse trees)—ranging from **`1.96×`** on full JDK 8 lexing (`90.00 MiB/s`; `2.57×` with opt-in `setDiscardOffChannelTokens(true)`), **`1.43×`** on full JDK 8 two-stage parsing (`1.71×` with opt-in off-channel discarding), and **`1.68×`** on exhaustive 100% `ParseTreeWalker` traversal up to **`4.01×`** pooled (`4.21×` `M1`) on default `PredictionMode.LL` and **`33.03×` warm / `14.23×` cold** on heavy-LL JLS SE 8 `Java8Spec`.
* **Deep heap-allocation and retained-DFA reductions (`−78.5%` geomean alloc vs. `org.antlr`, `−83.6%` vs. `tvl`):** Full JDK 8 parsing cuts retained live DFA heap by **49.2%** (`108.50 MiB` vs. `213.71 MiB`), backed by 24 B `ATNConfig` / `PredictionContext`, monomorphic 32 B inline & lazy `SmallChildList`, compact 8 B/token 256-slot `TokenList`, quiescence-gated `FlatLexerTable`, bounded `ShadowFullDFA`, zero-copy BMP `CodePointStringCharStream`, and 100% pure-Java `OpenTableBase` primitive tables (`0` HPPC or shaded third-party classes in `antlr4-runtime`).
* **Native JDK 8 Tool, Unicode 16.0, JPMS, and lean tool classpath:** Both Tool and Runtime target Java 8 (`major 52`) with a `2.71 MiB` 5-JAR tool classpath (`icu4j:77.1` / **Unicode 16.0** is `<scope>provided</scope>` and `antlr4-annotations` is `<optional>true</optional>`), upstream-aligned JPMS `Automatic-Module-Name` headers across all 7 JAR modules (plus the local/CLI shaded `:complete` artifact), and faster cold JDK 8 Tool runs than `tvl:4.9.0`—whereas `org.antlr:antlr4:4.13.2`'s Tool requires **Java 11+** (`major 55`), ships Unicode 15.0, and pulls `icu4j:72.1` (`13.72 MiB`) at compile scope (`15.75 MiB` total).
* **Leaner generated Java parsers & opt-in extensions:** On tag `4.13.2.24`, **`22` opt-in Java `Target.supports*` passes** cut `JavaParser` `.java` LOC by **72.0%** (`10,268 → 2,873`) and bytecode by **44.7%** (`> 325 B` methods `36 → 5`, **−86.1%**) and cut `Java8Parser` `.java` LOC by **71.7%** and bytecode by **37.6%** (`56 → 19`, `0` ATN split segments), alongside predicate-purity warnings (`206`, `207`), pull-based `ATN.getDfaStats()`, `LexerDiagnostics`, `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, and `PureSemanticSpec<V>`.
* **New on `opt` (`4.13.2.25-SNAPSHOT`):** Adds native Unicode 16.0 `options { caseInsensitive = true; }`, complete production Javadoc, compact binary `unicodedata.bin` (`−87.7%` compressed `org/antlr/v4/unicode/*` payload, `−9.0%` net `antlr4` JAR vs. `4.13.2.24`), `org.antlr.v4.gui.Interpreter`, precompiled templates (`1.24×–1.31×` faster cold `Tool` vs. `4.13.2.24`) + unified `DirectJavaCodeEmitter` (`1.45×–1.60×` additional modular-classpath cold `Tool` speedup vs. pre-direct-emitter `4.13.2.25-SNAPSHOT`), the `ToolFileSystem` virtual filesystem SPI, Maven `preserveUnchangedOutputs` + automatic `StaleOutputPruner`, `7` new fork `Target.supports*` hooks (`29` total on `Target`; `24` automatic + `4` CLI-gated opt-in in `JavaTarget`, plus unoverridden `supportsBoundedLL2Dispatch()`), `-perf-lint`, opt-in AOT `-static-lexer-dfa`/`-static-parser-dfa`, `-flat-cst`, and further runtime optimizations (`FlatLexerByteScanner`, exclusion/line-free/non-ASCII flat-lexer scanners with lazy `LineIndex`, `LexerKeywordTable`, zero-copy fixed literals in `CommonToken.getText()` + `TokenTextCache`, `FlatParserDfaTable` + single-pass SLL→LL bypass, `ContextFollowAnalyzer` + `MultiHopContextGuard`, `ColdEdgeSingleFlight`, iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream`, and opt-in `ATN.setMaxDfaStates`; `221` public top-level runtime types; full catalog in [optimized-fork.md](../optimized-fork.md)).

See [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), [Optimized Fork Technical Reference](../optimized-fork.md), [Performance Verification Reports](../perf-reports/), and [Release Notes](../release-notes/) (latest: [4.13.2.24](../release-notes/4.13.2.24.md)).

---

## How does `me.sunlan:4.13.2.24` compare with `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`?

Choose the distribution that fits your target languages, JVM baseline, and performance requirements (full benchmarks and migration matrix in [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md)):

* **Choose `me.sunlan:4.13.2.24`** for **Java (JDK 8+)** compilers, DSLs, static analyzers, language servers, and high-throughput or cold-start-sensitive parsers—and as a near drop-in, actively maintained upgrade for any Java 8+ user of `com.tunnelvisionlabs:4.9.0` (unmaintained since December 2020). `me.sunlan:4.13.2.24` is a **100% strict public-type superset** of `tvl:4.9.0` (`193 → 208` public top-level runtime types, `0` removed), sweeps `29/29` runtime rounds against both opponents, publishes a pure-Java zero-HPPC runtime JAR (`880.5 KiB`, `901,630 B`, `378` classes), generates **Unicode 16.0** tables from build-time `icu4j:77.1`, declares JPMS `Automatic-Module-Name` headers across all 7 JAR modules, and runs `22` opt-in Java codegen passes.
* **Choose `org.antlr:4.13.2`** when you need **multi-language code generation** (10 bundled targets: Java, C++, C#, Go, JavaScript, TypeScript, Python 3, PHP, Dart, Swift), grammar and lexer-rule `options { caseInsensitive = true; }` (absent on published tag `4.13.2.24`; implemented on `4.13.2.25-SNAPSHOT`), ATN Serialization v4, a minimal `318.7 KiB` runtime JAR, or zero structural API differences with existing upstream tutorials/plugins.
* **Choose `com.tunnelvisionlabs:4.9.0`** only if you are strictly constrained to **Java 6 or Java 7** runtimes (`classfile major 50`).

When migrating from `org.antlr:4.13.2` to `me.sunlan:4.13.2.24`, most mechanical API differences are already bridged (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`, leaving `LexerATNConfig` as the sole absent top-level upstream type; full list in [optimized-fork.md](../optimized-fork.md#api-compatibility-and-subclass-contracts)), and `4.13.2.25-SNAPSHOT` additionally implements native `options { caseInsensitive = true; }` and `org.antlr.v4.gui.Interpreter`. Remaining compile-time-checked differences come from the `tunnelvisionlabs` lineage: generic `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`, and ATN v3 (plus no `caseInsensitive` option on tag `4.13.2.24`). See the complete [Migration Friction Matrix](../antlr4-three-way-comparison.md#52-migration-friction-matrix).

---

<a id="why-do-we-need-antlr-v4"></a>

## Why do we need ANTLR 4?

*Oliver Zeigermann asked Terence Parr about ANTLR 4. See also the [preface of The Definitive ANTLR 4 Reference](https://media.pragprog.com/titles/tpantlr2/preface.pdf).*

**Q: Why is ANTLR 4 also called "honey badger"?**

ANTLR 4 was nicknamed the honey badger release because its adaptive LL(\*) algorithm accepts almost any context-free grammar that avoids indirect (mutual) left recursion without requiring manual grammar contortions.

**Q: Why did you create a new version of ANTLR?**

ANTLR 3 had grown complex internally and relied on grammars written in ANTLR 2 (which had an unclear license for projects like Eclipse until Sam Harwell converted all ANTLR 2 grammars to BSD-licensed ANTLR 3). While rewriting ANTLR, Terence Parr developed **adaptive LL(\*)** (`ALL(*)`), shifting grammar lookahead analysis to runtime so the parser warms up like a JIT compiler and accepts much richer grammars—including direct left recursion (while still rejecting indirect/mutual left recursion where `x` calls `y` which calls `x`).

**Q: What makes you excited about ANTLR 4?**

The adaptive parsing strategy lets you write natural, direct left-recursive expression grammars:

```antlr
e : e '*' e
  | e '+' e
  | INT
  ;
```

In addition, automatic parse-tree construction plus generated listeners and visitors keep target-specific action code out of grammars, making grammars far easier to read, test, and reuse.

**Q: What were the biggest pain points in ANTLR 3?**

Static grammar analysis in ANTLR 3 often rejected grammars with cryptic lookahead failures. Adaptive LL(\*) eliminates most static-analysis rejections.

**Q: How does ANTLR 4 compare with other parser generators?**

Top-down recursive-descent parsers generated by ANTLR 4 are readable code you can step through in a standard debugger (unlike table-driven LR/GLR generators), while providing far stronger lookahead than static LL(k) tools and stronger error recovery than PEG parsers.

**Q: What are the main design decisions in ANTLR 4?**

Reference ANTLR 4 prioritized simplicity and ease of use (automatic parse trees and pure-code listeners/visitors instead of manual AST rewrite rules and tree grammars). This optimized fork retains that ease of use while engineering JVM-level runtime and codegen optimizations suitable for production compilers like Apache Groovy.

**Q: What kinds of problems do people solve with ANTLR 4?**

Everything from configuration formats and DSLs to full commercial IDEs and production compilers (such as Apache Groovy's Parrot parser).

---

## What is the difference between ANTLR 3 and 4?

* **Adaptive LL(\*) & direct left recursion:** ANTLR 4 accepts almost any grammar except those with mutual/indirect left recursion (which is rejected with `error(119)` `LEFT_RECURSION_CYCLES`; see [left-recursion.md](../left-recursion.md)). Syntactic predicates `(...)=>` and backtracking are no longer needed and are rejected as **`error(205)`** (`V3_SYNPRED`, `ErrorSeverity.ERROR`). Direct left recursion is rewritten automatically:
  ```antlr
  expr : expr '*' expr
       | expr '+' expr
       | INT
       ;
  ```
  *(In this fork, opt-in `@leftfactor{ruleName}` also supports parse-tree-preserving left factoring; see [optimized-fork.md](../optimized-fork.md#automated-left-factoring).)*
* **Automatic parse trees instead of manual AST/tree grammars:** ANTLR 4 builds concrete parse trees automatically and generates [listeners and visitors](../listeners.md) along with [Parse Tree Matching and XPath](../tree-matching.md). See [What if I need ASTs instead of parse trees?](parse-trees.md#what-if-i-need-asts-instead-of-parse-trees).
* **Semantic predicates and actions:** Both remain supported (as are actions in parser and lexer rules). Keep lexer predicates on the right edge of lexer rules; see [predicates.md](../predicates.md) and [actions.md](../actions.md).

---

## Why is my expression parser slow?

Use **two-stage parsing** (`PredictionMode.SLL` with `BailErrorStrategy` first, falling back to `PredictionMode.LL` with `DefaultErrorStrategy` only on `ParseCancellationException`; see [antlr/antlr4#374](https://github.com/antlr/antlr4/issues/374)):

```java
CharStream input = CharStreams.fromFileName(args[0]);
ExprLexer lexer = new ExprLexer(input);
CommonTokenStream tokens = new CommonTokenStream(lexer);
ExprParser parser = new ExprParser(tokens);

// Stage 1: fast SLL prediction; bail out immediately on any syntax ambiguity/error
parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
parser.removeErrorListeners();
parser.setErrorHandler(new BailErrorStrategy());
ParseTree tree;
try {
    tree = parser.stat();
}
catch (ParseCancellationException ex) {
    // Stage 2: rewind and re-parse with full LL(*) context and normal error handling
    tokens.seek(0); // explicit rewind (parser.reset() also rewinds the underlying token stream)
    parser.reset();
    parser.addErrorListener(ConsoleErrorListener.INSTANCE);
    parser.setErrorHandler(new DefaultErrorStrategy());
    parser.getInterpreter().setPredictionMode(PredictionMode.LL);
    tree = parser.stat();
}
```

> **Two-stage helper & caveat (`@since 4.13.2.25`):** On `4.13.2.25-SNAPSHOT`, `Parser.parseTwoStage(Supplier<T>)` encapsulates two-stage SLL → LL fallback in one call (`ParseTree tree = parser.parseTwoStage(parser::stat);`, installing an internal silent bail strategy for Stage 1 and restoring the parser's prior error handler for Stage 2). For grammars with side-effecting embedded actions, remember that Stage 1 executes embedded actions as it parses before throwing `ParseCancellationException`: reset that application state before Stage 2—or keep grammar rules free of side effects.

### Additional Performance Levers in This Fork

* **Automatic fast paths (enabled by default):** `BailErrorStrategy.isSyncRequired()` returns `false` (skipping virtual `sync()` calls on Stage 1), dense `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`, `optimize_ll1 = true`), cursorless warm SLL (`execDFASllWarm`), bounded `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, automatic on `PredictionMode.LL` since `4.13.2.24`, leaving public `DFA.s0full` and `dumpDFA()` untouched), quiescence-gated `FlatLexerTable` (`4.13.2.24`), tail-call elimination (`optimize_tail_calls = true`, `tail_call_preserves_sll = true`), linear O(D) deep-nesting closure scaling (`ZeroTokenCycleAnalyzer`, wave-bounded `FreshReturnTracker`, and O(D) bottom-up `computeStartState`), plus (`4.13.2.25-SNAPSHOT`) `FlatLexerByteScanner`, `FlatLexerExclusionScanner`, `FlatLexerLineFreeScanner` with lazy `LineIndex`, `FlatLexerNonAsciiWalker`, `FlatParserDfaTable` + single-pass flat SLL→LL bypass, `LexerKeywordTable`, `ContextFollowAnalyzer` + `MultiHopContextGuard`, `ColdEdgeSingleFlight`, `PredicateCseSupport`, iterative stack-safe `Trees`, and zero-copy fixed literals in `CommonToken.getText()`.
* **DFA memory vs. SLL lookahead trade-off:** Setting `parser.getInterpreter().tail_call_preserves_sll = false` can shrink DFA state count on grammars where occasional SLL fallback is acceptable.
* **Opt-in unbounded full-context DFA caching:** Since `4.13.2.24`, `PredictionMode.LL` automatically caches bounded full-context transitions in `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, leaving public `DFA.s0full` untouched); for grammars that still benefit from unbounded full-context DFA caching, you can test `parser.getInterpreter().enable_global_context_dfa = true` (default `false`; always profile first because it can significantly increase DFA memory).
* **Grammar-level left factoring, off-channel discarding, `-perf-lint`, `-flat-cst`, & AOT static DFAs:** Consider `@leftfactor{ruleName}` on deep shared-prefix rules, `tokens.setDiscardOffChannelTokens(true)` (called on `CommonTokenStream` *before* any `fill()`, `LT()`, `LA()`, or parsing starts) when hidden tokens are never inspected, and (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) `org.antlr.v4.Tool -perf-lint` to spot lookahead/fast-path cliffs, `TokenTextCache` for identifier-heavy workloads, `-static-lexer-dfa` / `-static-parser-dfa` for cold-start elimination, or `-flat-cst` for pure grammars. See [optimized-fork.md](../optimized-fork.md#prediction-strategy-and-dfa-architecture).

---

## Are generated parsers and DFAs thread-safe (and when should I call `clearDFA()`)?

* **Per-thread instances:** `Lexer`, `Parser`, `CharStream`, `TokenStream`, `LexerATNSimulator`, and `ParserATNSimulator` instances are **not** thread-safe—create (or pool) one recognizer/stream chain per thread or parse invocation. Since `4.13.2.24`, `ThreadScratchPool` automatically uses `SoftReference`-backed `ThreadLocal` storage for platform threads and a bounded striped pool for Project Loom virtual threads (JDK 21+).
* **Shared static caches (thread-safe):** The generated static `_ATN` (including lazy `AtnOptRegistry` on `4.13.2.25-SNAPSHOT`), `ATN.shadowFullDfas` (`ShadowFullDFA`), per-decision `DFA[]` tables (including `FlatLexerTable` / `FlatLexerState`, `FlatParserDfaTable`, and decoded immutable opt-in AOT static lexer/parser DFAs), `ATNStaticSummary`, `ATN.Ll1Table` / `ATN.precedenceLL1`, `ConcurrentContextInterner`, `ColdEdgeSingleFlight`, `LexerKeywordTable`, `LexerModeMinterms` / `LexerMintermEdgeCache`, and `LexerPredEdgeTable` are **safe to share concurrently across threads** with lock-free warm reads (`DFAState.fastEdges` / `asciiEdges` / `AsciiSelfLoopSnapshot`).
* **Observing and bounding DFA memory (`getDfaStats()`, `setMaxDfaStates()`, & `clearDFA()`):** Call `parser.getDfaStats()`, `lexer.getDfaStats()`, or `atn.getDfaStats()` (`@since 4.13.2.24`) to inspect live DFA state counts and estimated heap usage with zero parse-thread overhead. On `4.13.2.25-SNAPSHOT`, long-running servers can also set an opt-in soft state cap via `atn.setMaxDfaStates(int[, DfaEvictionPolicy])` (`DfaEvictor`, zero overhead when unbounded) to evict cold parser DFA decisions automatically. Alternatively, calling `parser.getInterpreter().clearDFA()` (and/or `lexer.getInterpreter().clearDFA()`) resets the shared DFA tables in place (`ATN.clearDFA()` reuses existing `DFA` objects, increments `DFA.clearEpoch`, resets `FlatLexerState` with backoff, clears `ATN.shadowFullDfas`, resets `AtnOptRegistry`'s `LexerMintermEdgeCache[]`, `nonAsciiTables`, `FlatParserDfaTable`, `flatParserGuards`, and `DfaEvictor` state while preserving static `ContextFollowAnalyzer`, decoded immutable AOT static lexer/parser DFAs, and epoch-keyed `ColdEdgeSingleFlight`, republishes a fresh `ATN.Ll1Table`, and re-seeds `precedenceLL1`) to reclaim heap memory without discarding the `ATN`. Note that `clearDFA()` affects all threads sharing that static `_ATN` and requires dynamically built DFAs to warm up again.
