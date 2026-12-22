# General

## What is the `me.sunlan` / `daniellansun/antlr4` optimized fork?

This repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.23`**, source line **`4.13.2.24-SNAPSHOT`**, **Java 8+**) continues and extends Sam Harwell's optimized fork of ANTLR 4 for high-throughput, low-allocation JVM recognizers such as Apache Groovy's Parrot parser. The numbers in the next list were measured on **`4.13.2.22`**.

Key horizontal highlights compared with **`org.antlr:4.13.2`** (official upstream) and **`com.tunnelvisionlabs:4.9.0`** (`tvl`, the original optimized fork) on OpenJDK 8 against the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, 181.37 MiB):

* **`1.97×` geometric-mean speedup vs. `org.antlr:4.13.2` and `2.17×` vs. `tvl:4.9.0`** across 9 isolated-JVM Latin-square benchmarks (`28/29` and `29/29` paired round wins; 100% SHA-256 bit-identical token streams and parse trees)—ranging from `1.49×` on full JDK 8 lexing and `1.58×` on full JDK 8 two-stage parsing (`1.75×` with opt-in `setDiscardOffChannelTokens(true)`) up to `2.32×` pooled (`1.78×` `M1`) on default `PredictionMode.LL` and **`8.31×` warm / `13.48×` cold** on heavy-LL JLS SE 8 `Java8Spec`.
* **Deep heap-allocation and retained-DFA reductions (`−70.1%` geomean alloc vs. `org.antlr`, `−77.2%` vs. `tvl`):** Full JDK 8 parsing cuts retained live DFA heap by **−49.2%** (`108.51 MiB` vs. `213.56 MiB`), backed by 24 B `ATNConfig` / `PredictionContext`, 24 B `SmallChildList` + 32 B `LazyTerminalChildList`, dual-mode 256-slot chunked `TokenList` + `TokenStreamCursor`, and zero-copy BMP `CodePointStringCharStream`.
* **Native JDK 8 Tool & lean tool classpath:** Both Tool and Runtime target Java 8 (`major 52`) with a `2.54 MiB` tool classpath on `4.13.2.22` (`icu4j:58.3` is `provided`), whereas `org.antlr:antlr4:4.13.2`'s Tool requires **Java 11+** (`major 55`) and pulls `icu4j:72.1` (`13.72 MiB`) at compile scope (`15.75 MiB` total). `4.13.2.23` still shades minimized HPPC inside the runtime JAR and exposes none of it on `public` or `protected` APIs. `4.13.2.24-SNAPSHOT` has no HPPC classes in the runtime JAR and generates Unicode property tables from `icu4j:77.1` (Unicode 16.0, still `provided`).
* **Leaner generated Java parsers & opt-in extensions:** `17` Java-only opt-in `Target.supports*` passes on `4.13.2.22`/`4.13.2.23` cut `JavaParser` bytecode by **−43.9%** (`> 325 B` methods `36 → 5`, **−86.1%**) and `Java8Parser` bytecode by **−36.8%** (`56 → 21`, `0` ATN split segments), alongside predicate-purity warnings (`206`, `207`), opt-in `MSLLParserInterpreter` (`TestRig -msll`), opt-in `ResilientErrorStrategy`, and opt-in `PureSemanticSpec<V>`. `4.13.2.24-SNAPSHOT` expands Java codegen to **22** opt-in passes (`−54.9%` to `−61.4%` generated `.java` LOC vs. `4.13.2.23`), adds pull-based `ATN.getDfaStats()`, `LexerDiagnostics`, quiescence-gated `FlatLexerTable`, `ShadowFullDFA`, `PrecedenceLL1Analyzer`, and unified 32-byte `SmallChildList`, and beats `4.13.2.23` across `33 / 33` primary suite × JDK geometric means on OpenJDK 8, 17, and 25 ([Wave 6 report](../perf-reports/performance-verification-report-wave6-vs-ce8c34f-jdk8-17-25-20261222.md)).

See [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), [Optimized Fork Technical Reference](../optimized-fork.md), and [Release Notes](../release-notes/) (for vertical release-to-release history).

---

## How does `me.sunlan:4.13.2.22` compare with `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`?

Choose the distribution that fits your target languages, JVM baseline, and performance requirements (full benchmarks and migration matrix in [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md)):

* **Choose `me.sunlan:4.13.2.23`** (or the current `4.13.2.24-SNAPSHOT` line) for **Java (JDK 8+)** compilers, DSLs, static analyzers, language servers, and high-throughput or cold-start-sensitive parsers—and as a near drop-in, actively maintained upgrade for any Java 8+ user of `com.tunnelvisionlabs:4.9.0` (unmaintained since December 2020). The `4.13.2.22` audit counted a **100% strict public-type superset** (`193 → 201` public runtime types, `0` removed), preserved through `4.13.2.23` and `4.13.2.24-SNAPSHOT`. `4.13.2.23` adds JPMS `Automatic-Module-Name` and still shades minimized HPPC. `4.13.2.24-SNAPSHOT` removes all HPPC classes from the runtime JAR (`880.5 KiB`, `901,667 B`, `378` classes), attaches the zero-ICU executable `complete` classifier (`2.72 MiB`, `2,853,749 B`) on every tool `package`, expands Java codegen to 22 opt-in passes, and generates Unicode 16.0 tables from `icu4j:77.1`.
* **Choose `org.antlr:4.13.2`** when you need **multi-language code generation** (10 bundled targets: Java, C++, C#, Go, JavaScript, TypeScript, Python 3, PHP, Dart, Swift), grammar and lexer-rule `options { caseInsensitive = true; }`, or ATN Serialization v4. Tag `4.13.2.23` still ships Unicode 9.0 tables; this source line generates Unicode 16.0 tables from `icu4j:77.1`. The `4.13.2.22` runtime JAR in that comparison was `827.8 KiB`; upstream's was `318.7 KiB`.
* **Choose `com.tunnelvisionlabs:4.9.0`** only if you are strictly constrained to **Java 6 or Java 7** runtimes (`classfile major 50`).

When migrating from `org.antlr:4.13.2` to tag `4.13.2.23`, expect compile-time-checked API adjustments inherited from the `tunnelvisionlabs` lineage where referenced—such as `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, `Parser.getInputStream()` / `setInputStream(TokenStream)`, non-generic `TokenFactory`, `RecognitionException.getContext()`, `CharStreams.fromFile` / `fromFileName` instead of `fromPath`, and an already-iterative `ParseTreeWalker.DEFAULT` (`IterativeParseTreeWalker` is absent on that tag). **`4.13.2.24-SNAPSHOT`** closes most mechanical migration gaps via an additive compatibility bridge (`CharStreams.fromPath`, `Parser.getTokenStream()`/`setTokenStream`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`; full list in [optimized-fork.md](../optimized-fork.md#api-compatibility-and-subclass-contracts)), and its `ParseTreeWalker.DEFAULT` recurses to depth 64 before spilling onto a heap stack. See the full [Migration Friction Matrix](../antlr4-three-way-comparison.md#52-migration-friction-matrix) for the `4.13.2.22` audit.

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

> **Two-stage caveat for grammars with side-effecting embedded actions:** Stage 1 executes embedded parser actions as it parses before throwing `ParseCancellationException`. If your grammar has stateful embedded actions (rather than pure parse trees walked afterward by a listener/visitor), reset that application state in the `catch` block before Stage 2—or keep grammar rules free of side effects.

### Additional Performance Levers in This Fork

* **Automatic fast paths (enabled by default):** `BailErrorStrategy.isSyncRequired()` returns `false` (skipping virtual `sync()` calls on Stage 1), dense `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`, `optimize_ll1 = true`), cursorless warm SLL (`execDFASllWarm`), bounded `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, automatic on `PredictionMode.LL` in `4.13.2.24-SNAPSHOT`, leaving public `DFA.s0full` and `dumpDFA()` untouched), quiescence-gated `FlatLexerTable` (`4.13.2.24-SNAPSHOT`), tail-call elimination (`optimize_tail_calls = true`, `tail_call_preserves_sll = true`), and linear O(D) deep-nesting closure scaling (`ZeroTokenCycleAnalyzer`, wave-bounded `FreshReturnTracker`, and O(D) bottom-up `computeStartState`; see [optimized-fork.md](../optimized-fork.md#unified-epsilonclosure-bfsclosureworklist-freshreturntracker-reachcomputation-zero-sort-conflictdetector-and-interpreters)).
* **DFA memory vs. SLL lookahead trade-off:** Setting `parser.getInterpreter().tail_call_preserves_sll = false` can shrink DFA state count on grammars where occasional SLL fallback is acceptable.
* **Opt-in unbounded full-context DFA caching:** On `4.13.2.24-SNAPSHOT`, `PredictionMode.LL` automatically caches bounded full-context transitions in `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, leaving public `DFA.s0full` untouched); for grammars that still benefit from unbounded full-context DFA caching, you can test `parser.getInterpreter().enable_global_context_dfa = true` (default `false`; always profile first because it can significantly increase DFA memory).
* **Grammar-level left factoring & off-channel discarding:** Consider `@leftfactor{ruleName}` on deep shared-prefix rules and `tokens.setDiscardOffChannelTokens(true)` (called on `CommonTokenStream` *before* any `fill()`, `LT()`, `LA()`, or parsing starts) when hidden tokens are never inspected. See [optimized-fork.md](../optimized-fork.md#prediction-strategy-and-dfa-architecture).

---

## Are generated parsers and DFAs thread-safe (and when should I call `clearDFA()`)?

* **Per-thread instances:** `Lexer`, `Parser`, `CharStream`, `TokenStream`, `LexerATNSimulator`, and `ParserATNSimulator` instances are **not** thread-safe—create (or pool) one recognizer/stream chain per thread or parse invocation. On `4.13.2.24-SNAPSHOT`, `ThreadScratchPool` automatically uses `SoftReference`-backed `ThreadLocal` storage for platform threads and a bounded striped pool for Project Loom virtual threads (JDK 21+).
* **Shared static caches (thread-safe):** The generated static `_ATN`, `ATN.shadowFullDfas` (`ShadowFullDFA`), per-decision `DFA[]` tables (including `FlatLexerTable` / `FlatLexerState`), `ATNStaticSummary`, `ATN.Ll1Table` / `ATN.precedenceLL1`, `ConcurrentContextInterner`, and `LexerPredEdgeTable` are **safe to share concurrently across threads** with lock-free warm reads (`DFAState.fastEdges` / `asciiEdges` / `AsciiSelfLoopSnapshot`).
* **Observing and managing DFA memory (`getDfaStats()` & `clearDFA()`):** On `4.13.2.24-SNAPSHOT`, call `parser.getDfaStats()`, `lexer.getDfaStats()`, or `atn.getDfaStats()` (`@since 4.13.2.24`) to inspect live DFA state counts and estimated heap usage with zero parse-thread overhead. In long-running servers or IDEs that parse millions of diverse inputs, static DFA caches can grow over time. Calling `parser.getInterpreter().clearDFA()` (and/or `lexer.getInterpreter().clearDFA()`) resets the shared DFA tables in place (`ATN.clearDFA()` reuses existing `DFA` objects, increments `DFA.clearEpoch`, resets `FlatLexerState` with backoff, clears `ATN.shadowFullDfas`, republishes a fresh `ATN.Ll1Table`, and re-seeds `precedenceLL1`) to reclaim heap memory without discarding the `ATN`. Note that `clearDFA()` affects all threads sharing that static `_ATN` and requires DFAs to warm up again.
