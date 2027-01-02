# General

## What is the `me.sunlan` / `daniellansun/antlr4` optimized fork?

This repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, latest tag **`4.13.2.24`**, source line **`4.13.2.25-SNAPSHOT`**, **Java 8+**) continues and extends Sam Harwell's optimized fork of ANTLR 4 for high-throughput, low-allocation JVM recognizers such as Apache Groovy's Parrot parser.

Key horizontal highlights of **`me.sunlan:4.13.2.24`** compared with **`org.antlr:4.13.2`** (official upstream) and **`com.tunnelvisionlabs:4.9.0`** (`tvl`, the original optimized fork) on OpenJDK 8 against the unmodified JDK 8 `src.zip` corpus (17,689 `.java` files, 181.37 MiB):

* **`2.39×` geometric-mean speedup vs. `org.antlr:4.13.2` and `2.87×` vs. `tvl:4.9.0`** across 9 isolated-JVM Latin-square benchmarks (**`29/29` and `29/29` universal paired round sweep**; per-JVM `2.37×` / `2.90×`; 100% SHA-256 bit-identical token streams and parse trees)—ranging from **`1.96×`** on full JDK 8 lexing (`90.00 MiB/s`; `2.57×` with opt-in `setDiscardOffChannelTokens(true)`), **`1.43×`** on full JDK 8 two-stage parsing (`1.71×` with opt-in off-channel discarding), and **`1.68×`** on exhaustive 100% `ParseTreeWalker` traversal up to **`4.01×`** pooled (`4.21×` `M1`) on default `PredictionMode.LL` and **`33.03×` warm / `14.23×` cold** on heavy-LL JLS SE 8 `Java8Spec`.
* **Deep heap-allocation and retained-DFA reductions (`−78.5%` geomean alloc vs. `org.antlr`, `−83.6%` vs. `tvl`):** Full JDK 8 parsing cuts retained live DFA heap by **49.2%** (`108.50 MiB` vs. `213.71 MiB`), backed by 24 B `ATNConfig` / `PredictionContext`, monomorphic 32 B inline & lazy `SmallChildList`, compact 8 B/token 256-slot `TokenList`, quiescence-gated `FlatLexerTable`, bounded `ShadowFullDFA`, zero-copy BMP `CodePointStringCharStream`, and 100% pure-Java `OpenTableBase` primitive tables (`0` HPPC or shaded third-party classes in `antlr4-runtime`).
* **Native JDK 8 Tool, Unicode 16.0, JPMS, and lean tool classpath:** Both Tool and Runtime target Java 8 (`major 52`) with a `2.71 MiB` 5-JAR tool classpath (`icu4j:77.1` / **Unicode 16.0** is `<scope>provided</scope>` and `antlr4-annotations` is `<optional>true</optional>`), upstream-aligned JPMS `Automatic-Module-Name` headers across all 7 JAR modules (plus the classified CLI shaded `:complete` artifact), and faster cold JDK 8 Tool runs than `tvl:4.9.0`—whereas `org.antlr:antlr4:4.13.2`'s Tool requires **Java 11+** (`major 55`), ships Unicode 15.0, and pulls `icu4j:72.1` (`13.72 MiB`) at compile scope (`15.75 MiB` total).
* **Leaner generated Java parsers & opt-in extensions:** On tag `4.13.2.24`, **`22` opt-in Java `Target.supports*` passes** cut `JavaParser` `.java` LOC by **72.0%** (`10,268 → 2,873`) and bytecode by **44.7%** (`> 325 B` methods `36 → 5`, **−86.1%**) and cut `Java8Parser` `.java` LOC by **71.7%** and bytecode by **37.6%** (`56 → 19`, `0` ATN split segments), alongside predicate-purity warnings (`206`, `207`), pull-based `ATN.getDfaStats()`, `LexerDiagnostics`, `MSLLParserInterpreter` (`TestRig -msll`), `ResilientErrorStrategy`, and `PureSemanticSpec<V>`.
* **New on `opt` (`4.13.2.25-SNAPSHOT`):** Adds native Unicode 16.0 `options { caseInsensitive = true; }`, automatic 31-bit `varint32` ATN promotion beyond 16-bit v3 limits (`ADDED_VARINT32_ENCODING`) + read-only upstream ATN v4 deserialization (`ATNDeserializer.deserialize(int[])` and `.interp` auto-detection), complete production Javadoc, compact binary `unicodedata.bin` (`−87.7%` compressed `org/antlr/v4/unicode/*` payload—`664,200 B → 81,657 B` / `79.7 KiB`—vs. `4.13.2.24`, with `perf-testsuite`'s `graphemes.g4` updated to Unicode 11+ `Emoji_Modifier_Base` / `Emoji_Modifier` / `Extended_Pictographic` under `-Werror`), `org.antlr.v4.gui.Interpreter`, precompiled templates (`PrecompiledSTGroup` with a `32 MiB` cumulative deserialization budget cap; `1.24×–1.31×` faster cold `Tool` vs. `4.13.2.24`) + unified `DirectJavaCodeEmitter` (`1.45×–1.60×` additional cold `Tool` speedup vs. pre-direct-emitter `4.13.2.25-SNAPSHOT`) + direct zero-ANTLR3-parser `.g4` frontend (`DirectG4Parser` / `DirectG4ElementParser` / `DirectLeftRecursiveRuleAnalyzer`, with `LeftRecursiveRuleTransformer` delegating classification directly to `DirectLeftRecursiveRuleAnalyzer`) and zero-ST4 cold startup (`StGroupDebugState` / `ErrorFormatLoader` [adding `1 MiB`-bounded `STGroupString` fallback for non-`file`/`jar` URLs] / `TargetProviderDiscovery` + hardened `CodeGenerator` reflective target validation, cutting cold `Tool` wall time a further `1.19×–1.39×` with `0` ST4 and `0` ANTLR 3 parser classloads) + single-buffer (`32 KiB`/`8 KiB`) + `64 KiB` chunked `DirectUtf8FileWriter` (delivering a 6/6 Cold Tool geomean sweep across JDK 8/17/25 with `359 → 357` loaded ANTLR classes) + zero-reflection `ToolOptionDispatcher` / bundled GraalVM `native-image` metadata (`-Pnative-image`, covering `GrammarAST` subclasses, `LexerGrammar`, and ST4 writers), the `ToolFileSystem` virtual filesystem SPI, Maven Wrapper (`./mvnw` / `mvnw.cmd`, Maven `3.9.16`) + Maven plugin first-class parameters + pure-NIO `GrammarFileScanner` + streaming `preserveUnchangedOutputs` (`ContentPreservingOutputWriter`) + SHA-256 `.messages`/`.ast` tracking + automatic `StaleOutputPruner`, `11` new fork `Target.supports*` hooks (`33` fork flags total on `Target`, `34` `supports*()` including base `supportsOverloadedMethods()`, all `33` overridden in `JavaTarget`: `26` default-on [`25` automatic including `supportsCompactRuleDispatch()` + grammar-syntax `supportsSoftKeywords()`] + `7` CLI-gated opt-in; `supportsCompactRuleDispatch()` hoists unlabeled left-recursive `pushNewRecursionContext` and non-LL(1) `enterOuterAlt` calls, shrinking `perf-Java.g4`'s `JavaParser.class` by `819 B` and `expression(int)` bytecode by `19.96%` vs. prior `4.13.2.25-SNAPSHOT`), contextual soft keywords (`TOKEN_REF<text='...'>`), compile-time parameterized template rules (`rule<P1, P2>`, `@inline`, `options { stdMacros = true; }`), mask-assisted & table-backed `-bounded-ll2` (`BoundedLL2Optimizer` + `BoundedLL2PrecedenceOptimizer`), `-perf-lint` (`PL101`–`PL304`), `-diag-ambiguity`, Menhir-style `.messages` compiler (`-gen-error-messages`/`-check-error-messages`/`-compile-error-messages`/`-require-full-coverage`), opt-in AOT Format v2 `-static-lexer-dfa` / `-static-parser-dfa`, broadened `-flat-cst` (+ packed `CommonTokenStream.nextOnChannelIndexAndType` / `nextOnChannelPackedIndexAndType`, single-bind `FlatCstPackedCursor`, `FlatCstTriviaBridge.readTokenMeta4`, and lossless `FlatCstTriviaIndex`: `1.17×` JDK 17 throughput and `−7.5%` heap allocation vs. prior `4.13.2.25-SNAPSHOT`), incremental lossless `-green-cst` (`GreenCst`/`RedNode`/`RedCursor` + `Incremental*` sessions; exact `GreenCstBuilder.leftRecCount` tracking cuts fresh `GreenCst` heap allocation by `34.3%` vs. prior `4.13.2.25-SNAPSHOT`), declarative typed AST projection (`-gen-ast`/`-ast-spec`), `BoundedRepairErrorStrategy` / `DelimiterRecoveryTable`, and further runtime optimizations (reactive `CharStreams.fromByteBuffer` & `CodePointBuffer.Builder.appendUtf8` with zero-`wrap` 64-bit SWAR `CodePointUtf8ChunkDecoder`, 64-byte `probeLeadingType`, and lazy `CodePointBuffer.Builder.directScratch` [`1.47×–1.77×` across JDK 8/17/25, up to `−55.6%` mixed UTF-8 heap allocation vs. pre-SWAR `4.13.2.25-SNAPSHOT`], `FlatLexerByteScanner`, `FlatLexerCharChunkScanner` / `FlatLexerCharChunkMultilineWalker`, `CodePointByteFrontierScanner`, unrolled-scalar `DESC_CTRL_RANGE` exclusion / `O(n)` ASCII CRLF / line-free / non-ASCII flat-lexer scanners with lazy `LineIndex`, split-`int[]` `LexerKeywordTable` [`classify` `2,176 → 1,824 B` Tier-4 native code on JDK 8, eliminating `InlineSmallCode` inline rejections], `LexerMintermEdgeCache.isStaticEofError` [`@since 4.13.2.25`], zero-copy fixed literals in `CommonToken.getText()` + `TokenTextCache`, `FlatParserDfaTable` [`lookupCompiled`/`warmMultiHit` `<= 35 B` leaf helpers] + single-pass SLL→LL bypass, `ATNConfigSetColdSupport` [shrinking `ATNConfigSet` `1,254 → 1,114` LOC alongside `ParserATNSimulator` `3,193 → 2,780` LOC and `LexerATNSimulator` `1,052 → 911` LOC], `ParserSimulatorColdSupport.tryFastFullContext`, `ContextFollowAnalyzer` + `MultiHopContextGuard`, cache-line-padded `ColdEdgeSingleFlight`, lazy `AtnAotRegistrySupport.AotState` [`−24 B` COOPS retained live ATN+DFA heap vs. eager `AtnOptRegistry` on earlier `4.13.2.25-SNAPSHOT`], Loom-aware `SmallChildListWalker.VirtualWalkPoolHolder` + `RuntimeTreeSupport.isCurrentThreadVirtual()`, iterative stack-safe `Trees`, `Parser.parseTwoStage`, `SlidingWindowTokenStream` with `setMaxBufferedTokens`, and per-ATN `ATN.setMaxDfaStates`/`ATN.setMaxDfaBytes`). Freshly measured on `4.13.2.25-SNAPSHOT` in [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), the `4.13.2.25` pre-release candidate delivers a **`2.30×`** geometric-mean speedup / **`−79.0%`** heap allocation vs. `org.antlr:4.13.2` (**`3.00×`** / **`−84.0%`** vs. `tvl:4.9.0`, `29/29` runtime and `50/50` cold-Tool wins), with `242` public top-level runtime types, **`2,434`** unit & Failsafe tests across **`416`** suites (`2,424` passed, `10` pre-existing skipped, `0` failures/errors; `943/943` portable `runtime/Java` tests on JDK 8/11/17/21/25 with `0` `--add-opens`), **`99.33%`** line / **`97.58%`** branch / **`99.74%`** method Core-3 shipped JaCoCo coverage (`runtime/Java` `99.53%` L / `98.04%` B, `tool` `99.12%` L / `97.02%` B, `antlr4-maven-plugin` `99.24%` L / `98.66%` B; `98.89%` line / `92.23%` branch diff coverage across `77` changed production files), and **`40,726`** downstream Groovy tests passed with `0` failures (full catalog in [optimized-fork.md](../optimized-fork.md)).

See [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), [Optimized Fork Technical Reference](../optimized-fork.md), [Performance Verification Reports](../perf-reports/), and [Release Notes](../release-notes/) (latest: [4.13.2.24](../release-notes/4.13.2.24.md)).

---

## How does `me.sunlan:4.13.2.24` compare with `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0`?

Choose the distribution that fits your target languages, JVM baseline, and performance requirements (full benchmarks and migration matrix in [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md)):

* **Choose `me.sunlan:4.13.2.24`** for **Java (JDK 8+)** compilers, DSLs, static analyzers, language servers, and high-throughput or cold-start-sensitive parsers—and as a near drop-in, actively maintained upgrade for any Java 8+ user of `com.tunnelvisionlabs:4.9.0` (unmaintained since December 2020). `me.sunlan:4.13.2.24` is a **100% strict public-type superset** of `tvl:4.9.0` (`193 → 208` public top-level runtime types, `0` removed), sweeps `29/29` runtime rounds against both opponents, publishes a pure-Java zero-HPPC runtime JAR (`880.5 KiB`, `901,630 B`, `378` classes), generates **Unicode 16.0** tables from build-time `icu4j:77.1`, declares JPMS `Automatic-Module-Name` headers across all 7 JAR modules, and runs `22` opt-in Java codegen passes.
* **Choose `org.antlr:4.13.2`** when you need **multi-language code generation** (10 bundled targets: Java, C++, C#, Go, JavaScript, TypeScript, Python 3, PHP, Dart, Swift), grammar and lexer-rule `options { caseInsensitive = true; }` (absent on published tag `4.13.2.24`; implemented on `4.13.2.25-SNAPSHOT`), upstream ATN Serialization v4 code emission (read-only ATN v4 deserialization and automatic 31-bit `varint32` ATN scaling beyond legacy 16-bit v3 limits [`> 65,535` non-sentinel counts/slots, `>= 65,535` sentinel-aliased fields] are implemented on `4.13.2.25-SNAPSHOT`), a minimal `318.7 KiB` runtime JAR, or zero structural API differences with existing upstream tutorials/plugins.
* **Choose `com.tunnelvisionlabs:4.9.0`** only if you are strictly constrained to **Java 6 or Java 7** runtimes (`classfile major 50`).

When migrating from `org.antlr:4.13.2` to `me.sunlan:4.13.2.24`, most mechanical API differences are already bridged (`CharStreams.fromPath`, `CharStreams.fromStream(is, charset, long)`, `Parser.getTokenStream()`/`setTokenStream`/`dumpDFA(PrintStream)`, `RecognitionException.getCtx()`, `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`/`Triple`, `ParserRuleContext.EMPTY`, `VocabularyImpl.get*Names`, `IntervalSet.get`, `ParseTree.setParent`, `Recognizer.getTokenFactory`/`setTokenFactory`, etc.—all `@since 4.13.2.24`, leaving `LexerATNConfig` as the sole absent top-level upstream type; full list in [optimized-fork.md](../optimized-fork.md#api-compatibility-and-subclass-contracts)), and `4.13.2.25-SNAPSHOT` additionally implements native `options { caseInsensitive = true; }`, read-only upstream ATN v4 deserialization (`ATNDeserializer.deserialize(int[])` and `.interp` auto-detection), and `org.antlr.v4.gui.Interpreter`. Remaining compile-time-checked differences come from the `tunnelvisionlabs` lineage: generic `ANTLRErrorListener<Symbol>` / parser-only `BaseErrorListener`, covariant `List<? extends T>` context getters, non-generic `TokenFactory` & `UnbufferedTokenStream`, 2-arg simulator constructors, `Predicate.eval(T)`, and ATN v3 default emission (with automatic `varint32` promotion and read-only ATN v4 deserialization on `4.13.2.25-SNAPSHOT`; no `caseInsensitive` option on tag `4.13.2.24`). See the complete [Migration Friction Matrix](../antlr4-three-way-comparison.md#52-migration-friction-matrix).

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

* **Automatic fast paths (enabled by default):** `BailErrorStrategy.isSyncRequired()` returns `false` (skipping virtual `sync()` calls on Stage 1), dense `ATN.Ll1Table` and `ATN.precedenceLL1` (`PrecedenceLL1Analyzer`, `optimize_ll1 = true`), cursorless warm SLL (`execDFASllWarm`), bounded `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, automatic on `PredictionMode.LL` since `4.13.2.24`, leaving public `DFA.s0full` and `dumpDFA()` untouched), quiescence-gated `FlatLexerTable` (`4.13.2.24`), tail-call elimination (`optimize_tail_calls = true`, `tail_call_preserves_sll = true`), linear O(D) deep-nesting closure scaling (`ZeroTokenCycleAnalyzer`, wave-bounded `FreshReturnTracker`, and O(D) bottom-up `computeStartState`), plus (`4.13.2.25-SNAPSHOT`) `FlatLexerByteScanner`, unrolled-scalar `DESC_CTRL_RANGE` `FlatLexerExclusionScanner` + `O(n)` CRLF `FlatLexerLineBreakWalker`, `FlatLexerLineFreeScanner` with lazy `LineIndex`, `FlatLexerNonAsciiWalker`, `FlatParserDfaTable` + single-pass flat SLL→LL bypass, `LexerKeywordTable`, `ContextFollowAnalyzer` + `MultiHopContextGuard`, cache-line-padded `ColdEdgeSingleFlight`, `PredicateCseSupport`, iterative stack-safe `Trees`, and zero-copy fixed literals in `CommonToken.getText()`.
* **DFA memory vs. SLL lookahead trade-off:** Setting `parser.getInterpreter().tail_call_preserves_sll = false` can shrink DFA state count on grammars where occasional SLL fallback is acceptable.
* **Opt-in unbounded full-context DFA caching:** Since `4.13.2.24`, `PredictionMode.LL` automatically caches bounded full-context transitions in `ShadowFullDFA` (`ATN.shadowFullDfas`, capped at `512` states/decision, leaving public `DFA.s0full` untouched); for grammars that still benefit from unbounded full-context DFA caching, you can test `parser.getInterpreter().enable_global_context_dfa = true` (default `false`; always profile first because it can significantly increase DFA memory).
* **Grammar-level left factoring, off-channel discarding, `-perf-lint`, `-diag-ambiguity`, `-bounded-ll2`, `-flat-cst`, `-green-cst`, `-gen-ast`, & AOT static DFAs:** Consider `@leftfactor{ruleName}` on deep shared-prefix rules, `tokens.setDiscardOffChannelTokens(true)` (called on `CommonTokenStream` *before* any `fill()`, `LT()`, `LA()`, or parsing starts) when hidden tokens are never inspected, and (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) `org.antlr.v4.Tool -perf-lint` (`PL101`–`PL304`) / `-diag-ambiguity` to spot lookahead, ambiguity, and purity cliffs, `TokenTextCache` for identifier-heavy workloads, `-bounded-ll2` for direct strong-SLL(2) dispatch, AOT Format v2 `-static-lexer-dfa` / `-static-parser-dfa` for cold-start elimination, broadened `-flat-cst` (+ lossless `FlatCstTriviaIndex`) for SoA CSTs, `-green-cst` for incremental IDE/LSP re-parsing, or `-gen-ast` / `-ast-spec` for declarative typed AST projection. See [optimized-fork.md](../optimized-fork.md#prediction-strategy-and-dfa-architecture).

---

## Are generated parsers and DFAs thread-safe (and when should I call `clearDFA()`)?

* **Per-thread instances:** `Lexer`, `Parser`, `CharStream`, `TokenStream`, `LexerATNSimulator`, and `ParserATNSimulator` instances are **not** thread-safe—create (or pool) one recognizer/stream chain per thread or parse invocation. Since `4.13.2.24`, `ThreadScratchPool` automatically uses `SoftReference`-backed `ThreadLocal` storage for platform threads and a bounded striped pool for Project Loom virtual threads (JDK 21+).
* **Shared static caches (thread-safe):** The generated static `_ATN` (including lazy `AtnOptRegistry` and lazy `AtnAotRegistrySupport.AotState` on `4.13.2.25-SNAPSHOT`), `ATN.shadowFullDfas` (`ShadowFullDFA`), per-decision `DFA[]` tables (including `FlatLexerTable` / `FlatLexerState`, `FlatParserDfaTable`, and decoded immutable opt-in AOT static lexer/parser DFAs), `ATNStaticSummary`, `ATN.Ll1Table` / `ATN.precedenceLL1`, `ConcurrentContextInterner`, cache-line-padded `ColdEdgeSingleFlight`, `LexerKeywordTable`, `LexerModeMinterms` / `LexerMintermEdgeCache`, and `LexerPredEdgeTable` are **safe to share concurrently across threads** with lock-free warm reads (`DFAState.fastEdges` / `asciiEdges` / `AsciiSelfLoopSnapshot`).
* **Observing and bounding DFA memory (`getDfaStats()`, `setMaxDfaStates()`, `setMaxDfaBytes()`, & `clearDFA()`):** Call `parser.getDfaStats()`, `lexer.getDfaStats()`, or `atn.getDfaStats()` (`@since 4.13.2.24`) to inspect live DFA state counts and estimated heap usage with zero parse-thread overhead. On `4.13.2.25-SNAPSHOT`, long-running servers can also set opt-in soft caps via `atn.setMaxDfaStates(int[, DfaEvictionPolicy])` or `atn.setMaxDfaBytes(long[, DfaEvictionPolicy])` (`DfaEvictor` + `DfaByteEstimator`, guarded by a per-ATN `volatile boolean evictorActive` so peer ATNs pay zero overhead when unbounded) to evict cold parser DFA decisions and lexer mode DFAs automatically. Alternatively, calling `parser.getInterpreter().clearDFA()` (and/or `lexer.getInterpreter().clearDFA()`) resets the shared DFA tables in place (`ATN.clearDFA()` invokes `AtnOptRegistry.onClearDFA()`—clearing `LexerMintermEdgeCache[]`, `flatParserGuards`, and `FlatParserState`, resetting `DfaEvictor` counters/thresholds via `ev.onClearAll()` while retaining the installed `DfaEvictor` policy/budget and `ATN.evictorActive`, and re-seeding `nonAsciiTables` and `flatTables` from lazy `AtnAotRegistrySupport.AotState` when AOT static DFAs are registered—reuses existing `DFA` objects, increments `DFA.clearEpoch`, resets `FlatLexerState` with backoff, runs `AtnOptRegistry.onPostClearDFA()`, then clears `ATN.shadowFullDfas` and republishes a fresh `ATN.Ll1Table` inside `ATNLl1TableSupport.ensureLl1Dense(..., true)`, preserves static `ContextFollowAnalyzer`, decoded immutable AOT static lexer/parser DFAs, and epoch-keyed `ColdEdgeSingleFlight`, and re-seeds `precedenceLL1`) to reclaim heap memory without discarding the `ATN`. Note that `clearDFA()` affects all threads sharing that static `_ATN` and requires dynamically built DFAs to warm up again.
