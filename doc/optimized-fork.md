# Optimized Fork

## Overview

The optimized fork of ANTLR 4 originated with Sam Harwell at Tunnel Vision Laboratories, LLC, and is continued and extended in this repository (`daniellansun/antlr4`, branch `opt`, Maven group `me.sunlan`, current release **`4.13.2.22`**, targeting **Java 8+**). It builds on the reference ANTLR 4 implementation with grammar features, research-grounded ALL(\*) runtime architectural improvements, and Java code-generation optimizations aimed at large, demanding, production-scale recognizers such as Apache Groovy's Parrot parser.

### Measured Performance Trajectory & Verification Snapshot

Across three major optimization releases on real Apache Groovy source corpora (OpenJDK `1.8.0_514`, isolated-JVM alternating paired crossover benchmarks; 70-file corpus in `4.13.2.20` and expanded **13,793-file** / `53.19 MiB` corpus in `4.13.2.21` and `4.13.2.22`; note that the `4.13.2.21` report ran on 6 vCPU / 4 threads whereas `4.13.2.22` ran on 2 vCPU / 2 threads), cumulative real-world throughput compounds to an estimated **~3.36×–3.43×** over `4.13.2.19` with zero parse-tree divergence (100% SHA-256 bit-identical):

| Release | Key Milestone | Measured Macro Speedup | Heap / Codegen / Verification Highlights |
| --- | --- | --- | --- |
| [`4.13.2.20`](release-notes/4.13.2.20.md) | Architectural unification, `CodePointLexerRunner`, cursorless SLL, `ConflictDetector`, `TokenList`, flat dispatch | **2.257×** vs. `4.13.2.19` (`1.904×` + `1.186×`, 11/11 wins, 70 Groovy files) | `GroovyParser` bytecode **−33.8%**, methods `> 325 B` down `48 → 21` (earlier grammar), `GroovyLexer` methods **−41.7%** |
| [`4.13.2.21`](release-notes/4.13.2.21.md) | 24 B `ATNConfig`, 24 B `SmallChildList`, zero-copy `CodePointStringCharStream`, `StaticLL1Analyzer`, 8 new `JavaTarget` flags | **1.3004×** 11-core / **1.3361×** 12-scenario vs. `4.13.2.20` (`42/42` wins, 13,793 Groovy files, 6 vCPU / 4T) | Heap alloc **−21.60% – −40.79%**, G1GC **−9.76% – −65.03%**, `GroovyParser.java` **−39.27%** (`16,861 → 10,240` lines, methods `> 325 B` `22 → 17` on `apache/groovy` `971168869a`) |
| [`4.13.2.22`](release-notes/4.13.2.22.md) | Post-2014 ALL(\*) blueprint (Phase 0 & 1), `LazyTerminalChildList`, `TokenStreamCursor`, `MSLLParserInterpreter`, `ResilientErrorStrategy`, Compact Strings | Wave 1: **1.1083× mean / 1.1147× med** (`12/12` PASS) vs. `4.13.2.21`; Wave 2: **+3.22% mean / +4.59% med** (`12/12` positive medians, `8/12` strict multi-metric gate vs. `77279a95`; `~1.144× / ~1.166×` compounded, 13,793 Groovy files, 2 vCPU / 2T) | Additional **−24.23%** LL(\*) alloc, **459.87× median** (`454.08×` mean) OpenJDK 25 LATIN1/ASCII JMH (`charStreams_fromString_ascii`), `GroovyParser.java` **−3.88%** (`9,843` lines, `15` methods `> 325 B` on `apache/groovy` `971168869a`), **10,516/10,516** `groovy-parser` (JDK 8) & **29,781** `apache/groovy` tests (JDK 25, `0` failures) |

### Contents

* [Grammar and Runtime Features](#grammar-and-runtime-features)
* [Runtime Optimizations](#runtime-optimizations)
  * [Prediction Strategy and DFA Architecture](#prediction-strategy-and-dfa-architecture)
  * [ATN Data Structures and Prediction Context Caching](#atn-data-structures-and-prediction-context-caching)
  * [Parser ATN Simulation and Hot-Path Engines](#parser-atn-simulation-and-hot-path-engines)
  * [Lexer Simulation, Character Streams, and Token Streams](#lexer-simulation-character-streams-and-token-streams)
  * [Parser Runtime, Parse Trees, and Error Handling](#parser-runtime-parse-trees-and-error-handling)
  * [Internal Primitive Collections (HPPC) and API Encapsulation](#internal-primitive-collections-hppc-and-api-encapsulation)
* [Tool Static Analysis and Java Code Generation](#tool-static-analysis-and-java-code-generation)
* [API Compatibility and Subclass Contracts](#api-compatibility-and-subclass-contracts)

In general, features and optimizations in this fork are not part of the reference ANTLR 4 release for one or more of the following reasons:

* **Implementation complexity:** Many mechanisms were introduced to solve throughput, allocation, or memory-footprint bottlenecks observed in large-scale commercial and language-tooling workloads. Their implementations can be intricate and tightly tuned to JVM behavior, whereas the reference release prioritizes simplicity and maintainability for educational use and small- to medium-sized grammars.
* **Specialized scope:** Several grammar transformations were designed for specific large grammars and may not handle every corner case of arbitrary user grammars.
* **Configuration and tuning trade-offs:** Certain high-impact optimizations can substantially accelerate some grammars while increasing memory consumption or regressing throughput on others. Using them effectively requires grammar-specific measurement rather than one-size-fits-all defaults.
* **Internal dependencies:** Hot-path primitive collections rely on HPPC (`com.carrotsearch:hppc`), which is kept strictly internal and shaded into the published runtime artifact to avoid transitive dependency conflicts.

---

## Grammar and Runtime Features

### Base Context

**Reason for exclusion:** Specialized scope (not guaranteed to work across all grammars)

Multiple parser rules can be instructed to share a single parse-tree context type via the `baseContext` rule option. This is especially useful for specification-derived grammars (such as a [Java 8 grammar](https://github.com/sharwell/antlr4/blob/java8-grammar/tool/test/org/antlr/v4/test/Java.g4)) where syntactic variants must be separated in the grammar without duplicating downstream parse-tree visitor or listener logic:

```antlr
primitiveType
    :   annotation* numericType
    |   annotation* 'boolean'
    ;

unannPrimitiveType
options { baseContext=primitiveType; }
    :   numericType
    |   'boolean'
    ;
```

In the example above, `unannPrimitiveType` disallows leading annotations syntactically, yet produces a `PrimitiveTypeContext` node in the resulting parse tree.

### Automated Left Factoring

**Reason for exclusion:** Specialized scope (not guaranteed to work across all grammars)

A rule can automatically left-factor a single named rule reference out of its alternatives via `@leftfactor{ruleName}` without altering the parse tree shape produced for valid input. This transformation was originally created for Sam Harwell's GoWorks Go IDE to cut lookahead depth and DFA memory consumption without rewriting downstream code that depended on the original tree structure (for example, factoring `expression` out of `simpleStmt` in [GoParser.g4](https://github.com/tunnelvisionlabs/goworks/blob/5543a633dfc0d9b0e2ab407445a82bc70b24f100/goworks.editor/src/org/tvl/goworks/editor/go/parser/GoParser.g4#L435-L444)):

```antlr
simpleStmt
@version{1}
@leftfactor{expression}
    :   shortVarDecl
    |   sendStmt
    |   incDecStmt
    |   assignment
    |   expressionStmt
    |   emptyStmt
    ;
```

> **Warning — Scope and caveats:**
> * Although the parse tree shape is preserved for *valid* input, automated left factoring can alter error-recovery behavior: on syntactically invalid input, recovery may produce parse trees whose node arrangement would not be reachable in the unfactored grammar.
> * `LeftFactoringRuleTransformer` currently supports a single factored rule name per `@leftfactor{...}` annotation (chained multi-rule `@leftfactor{a, b}` throws `UnsupportedOperationException`).
> * **Direct vs. indirect left recursion:** Like reference ANTLR 4, `SemanticPipeline` transforms **direct (immediate)** left recursion only (`LeftRecursiveRuleTransformer` / `LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs`). Mutual/indirect left-recursion cycles are **not** automatically eliminated and are rejected by `LeftRecursionDetector` with `error(119)` (`LEFT_RECURSION_CYCLES`). See [left-recursion.md](left-recursion.md).

### Rule Versioning

**Reason for exclusion:** Implementation complexity

Rules can be annotated with `@version{N}`, emitting `@RuleVersion(N)` on the generated rule methods. Together with `@RuleDependency` / `@RuleDependencies` and the compile-time `RuleDependencyProcessor` / runtime `RuleDependencyChecker`, this lets downstream listeners, visitors, and IDE integrations declare and verify compatibility with specific rule revisions. See the [Rule Versioning](https://github.com/sharwell/antlr4/wiki/Rule-Versioning) design notes for details.

### `@NotNull` and `@Nullable` Annotations

**Reason for exclusion:** Implementation complexity

The companion `me.sunlan:antlr4-annotations` artifact provides `@NotNull` and `@Nullable` annotations (`org.antlr.v4.runtime.misc`) together with `NullUsageProcessor`, a `javac` compile-time annotation processor. During compilation of the runtime (and optionally consumer code), `NullUsageProcessor` validates nullability contracts—reporting errors for conflicting `@NotNull`/`@Nullable` pairs, annotations on `void` methods, `@Nullable` on primitive types, and incompatible override variance (such as widening a `@NotNull` return type to `@Nullable` or narrowing a `@Nullable` parameter to `@NotNull`).

### Bare Carriage Return (`\r`) Line Endings

**Reason for exclusion:** Behavioral extension introduced for real-world legacy source files (since `4.13.2.19`)

Both `LexerATNSimulator.consume` (including the `consume(CharStream, int)` overload used on the DFA walk) and `CodePointLexerRunner` treat a standalone carriage return (`\r` not immediately followed by `\n`, including `\r` at EOF and consecutive `\r\r`) as a line break, incrementing the line number and resetting `charPositionInLine` to `0`. Standard `\r\n` pairs remain a single line break whose line increment occurs on `\n`, leaving `\r\n` and `\n` line/column coordinates unchanged. `Lexer.recover(RecognitionException)` advances through the same path, keeping token positions consistent during recovery.

### Backwards Compatibility

**Reason for exclusion:** Implementation complexity

The optimized fork places strong emphasis on preserving source and binary compatibility across runtime upgrades. In most cases, existing generated recognizers continue to run without regeneration when upgrading `me.sunlan:antlr4-runtime` (for example, legacy generated parsers that call `match`, `getInterpreter().adaptivePredict`, or `_errHandler.sync(this)` remain fully supported). Regenerating grammars with the matching tool version is nonetheless recommended to unlock the Java code-generation optimizations described below.

---

## Runtime Optimizations

**End-to-End Optimization Pipeline:** Source text flows through zero-copy `CharStreams` → register-resident `CodePointLexerRunner` → dual-mode chunked `TokenList` & unified `TokenStreamCursor` → volatile-snapshot LL(1) / cursorless warm SLL / transient full-context `ParserATNSimulator` → compact `SmallChildList` / `LazyTerminalChildList` `ParserRuleContext` trees, paired with 17 opt-in Java code-generation passes in `JavaOutputModelOptimizer` (`JavaTarget`).

### Prediction Strategy and DFA Architecture

#### Improved SLL Termination Condition

**Reason for exclusion:** Implementation complexity

The parser ATN simulator enforces a stronger termination condition during SLL prediction, allowing SLL conflicts to be detected with fewer lookahead symbols than in the reference release. Under normal parsing this is transparent, while the shorter lookahead improves throughput and can yield cleaner error recovery in edge cases.

#### Full-Context DFA

**Reason for exclusion:** Implementation complexity; unproven worst-case impact on ALL(\*) complexity

Whereas reference ANTLR 4 maintains a DFA only for local-context (SLL) prediction, this fork optionally caches full-context (LL) transitions in the DFA as well.

> **Tip:** Full-context DFA caching is **disabled by default** (`ParserATNSimulator.enable_global_context_dfa = false`). It can be enabled per parser instance:
>
> ```java
> Parser myParser = new MyParser(input);
> myParser.getInterpreter().enable_global_context_dfa = true;
> ```
>
> **Warning:** Enabling `enable_global_context_dfa` can substantially increase DFA memory consumption. For grammars that rarely enter full-context prediction—especially under two-stage parsing (`SLL` then `LL`)—the memory overhead may outweigh the speed benefit. Leave this option disabled initially and enable it only after profiling demonstrates that full-context recomputation is a bottleneck. For certain heavily context-sensitive grammars, however, this option is essential for acceptable performance.

#### Tail Call Elimination

**Reason for exclusion:** Incomplete formal specification

During ATN closure, the simulator compacts `PredictionContext` chains by eliding redundant return states on tail calls (`ParserATNSimulator.optimize_tail_calls`, default `true`). Eliminating unnecessary stack frames reduces context-graph depth and allows equivalent `DFAState` instances to be shared where the reference runtime treats them as distinct.

> **Tip:** Tail-call compaction is governed by `ParserATNSimulator.tail_call_preserves_sll` (default `true`):
>
> * **`tail_call_preserves_sll = true` (default):**
>   * Preserves maximum `PredictionMode.SLL` accuracy. Setting this to `false` can cause pure SLL parsing to report a syntax error on inputs that succeed when `true`.
>   * Minimizes SLL lookahead length. Setting this to `false` can lengthen SLL lookahead (even under `PredictionMode.LL`), which has been observed to degrade overall throughput on some grammars.
> * **`tail_call_preserves_sll = false`:**
>   * Further reduces DFA state count and memory footprint. In two-stage parsing setups where occasional SLL fallback is acceptable and lookahead does not hit pathological cases, disabling preservation can noticeably shrink the DFA.

#### Adaptive DFA Edge Maps and Lock-Free Lookups

**Reason for exclusion:** Implementation complexity (the reference release implements only a subset)

Each `DFAState` dynamically selects an `AbstractEdgeMap` implementation according to its outgoing edge count (`EmptyEdgeMap` → `SingletonEdgeMap` → `HashEdgeMap` → `ArrayEdgeMap`), keeping sparse DFA regions compact while giving dense states O(1) array lookup:

* **`HashEdgeMap` and `ArrayEdgeMap`:** `HashEdgeMap` uses an open-addressed power-of-two table starting at capacity 8 (`DEFAULT_MAX_SIZE = 8`, max capacity guarded at `1 << 30`), promoting to `ArrayEdgeMap` via a 3-tiered density heuristic in `shouldPromoteToArray` (`range <= 256`: `nextCap >= 32 || (nextCap >= 16 && size >= 5) || nextCap >= range / 2`; `257..4096`: `nextCap >= range / 2`; `> 4096`: `nextCap >= range || size >= range / 4`). `ArrayEdgeMap.dfaTable()` and `HashEdgeMap.directDfaTable()` publish copy-on-write `DFAState[]` snapshots with full JMM happens-before visibility. An occupancy counter makes `size()` and `isEmpty()` O(1), while `toMap()` stays a cold diagnostic path (sorted `TreeMap` for deterministic `DFASerializer` output).
* **Lock-free fast-edge tables (`DFAState.getTarget` & `DFAState.getLexerTarget`) and atomic `DFAState.AsciiSelfLoopSnapshot`:** `DFAState` holds `volatile DFAState[] fastEdges` initialized to a shared zero-length `EMPTY_FAST_EDGES` sentinel (eliminating null checks so `getTarget` stays at 29 B and `getLexerTarget` at 25 B on JDK 8, both strictly within HotSpot C2's 35-byte `MaxInlineSize`):
  * For dense parser states, `fastEdges` is indexed by `symbol + 1` (covering `Token.EOF == -1` at slot `0`): `ArrayEdgeMap` with `minEdgeIndex == -1` aliases `ArrayEdgeMap.dfaTable()` directly with zero duplication, whereas `ArrayEdgeMap` with `minEdgeIndex == 0` and direct-indexed `HashEdgeMap` (`minEdgeIndex == 0 && maxIndex <= 0xFFFF`) publish a 1-shifted `length + 1` copy for `fastEdges` (while `directValues` aliases `directDfaTable()` directly).
  * For lexer states (`minEdgeIndex == 0 && maxIndex > 0xFFFF`):
    * Dedicated `volatile DFAState[] asciiEdges` holds a copy-on-write length-128 ASCII table (`0..127`), paired with `volatile DFAState[] directValues` for wider identity-indexed ranges.
    * A single immutable `volatile DFAState.AsciiSelfLoopSnapshot` (`final long lo`, `final long hi`, `final boolean sealed`, `final long staticLo`, `final long staticHi`, excluding `\n` and `\r`) is published as the final write inside `synchronized (this)` in `setTarget` and `initStaticAsciiSelfLoop` (and unsealed inside `synchronized (this)` in `setAcceptState`).
    * `CodePointLexerRunner.loadActiveAsciiSelfLoop` (5 B, delegating to 32 B `DFAState.getActiveAsciiSelfLoopSnapshot`) loads this snapshot once on state entry (zero volatile loads inside the character loop), scanning identifier/whitespace runs in registers and breaking directly on ASCII delimiter exit when `sealed` holds.
  * Monomorphic `instanceof` fallback dispatch (`lookupEdge`) checks `SingletonEdgeMap` and `HashEdgeMap` before falling through to virtual `map.get(symbol)` for non-zero-based `ArrayEdgeMap`.
* **O(1) DFA emptiness and context-sensitivity checks:** `DFA.isEmpty()` and `DFA.isContextSensitive()` delegate to `DFAState.isEdgesEmpty()` (checking `s0` / `s0full` directly) rather than calling `getEdgeMap().isEmpty()`, avoiding cold `TreeMap` materialization. Warm LL(1), precedence LL(1), and warm SLL calls in `ParserATNSimulator.adaptivePredict` bypass `DFA.isEmpty()` entirely; only `adaptivePredictSlow` consults it for precedence DFAs.
* **Compact state metadata:** `DFAState` caches immutable `minEdgeIndex`, publishes `volatile long[] contextSymbolBits` copy-on-write for lock-free O(1) `isContextSymbol` checks, maintains plain `byte acceptKind` (`ACCEPT_NONE` / `ACCEPT_CONTINUE` / `ACCEPT_TERMINAL`, `getAcceptKind` 23 B, `isAcceptState` 13 B) paired with `volatile boolean terminalDemoted` (read solely on the `ACCEPT_TERMINAL` exit branch, zero `MemBarAcquire` on continuing iterations), tracks `volatile byte staticLexerStartFlags` and plain `boolean singleSkipAccept`, caches `unconflictedPrediction` (`getUnconflictedPrediction()`) before safe DFA publication, and optionally attaches a compiled `PredDecisionTree` (`getPredTree()` / `setPredTree(PredDecisionTree)`) on predicated parser accept states.

---

### ATN Data Structures and Prediction Context Caching

#### Compact 24-Byte `ATNConfig` Hierarchy

**Reason for exclusion:** Implementation complexity

To minimize DFA memory overhead and G1GC young-generation promotion pressure on large grammars, `ATNConfig` uses specialized concrete subclasses selected automatically by `ATNConfig.create` / `transform` / `transformParser` (`ATNConfig`, `SemanticContextATNConfig`, `ActionATNConfig`, `ActionSemanticContextATNConfig`) so default parser configurations store only the fields they need:

* **24-byte base layout (64-bit CompressedOops):** Base `ATNConfig` stores only `ATNState state`, `PredictionContext context`, and bit-packed `int altAndOuterContextDepth` (alternative number, outer-context depth saturated at `0x7F`, and `SUPPRESS_PRECEDENCE_FILTER`). Dropping the 4-byte `cachedHashCode` field shrinks base `ATNConfig` from 32 B down to **24 B (−25%)**, eliminating a full cache-line slice per config during cold DFA construction and full-context LL(\*) closure. The `passedThroughNonGreedyDecision` flag lives only on `ActionATNConfig` and `ActionSemanticContextATNConfig`.
* **Fast inline MurmurHash3 (`ATNConfig.hashCode`):** Computes a bit-exact MurmurHash3 on the dominant base-class path (well under HotSpot C2's 325-byte `FreqInlineSize`) and outlines non-base subclasses (`SemanticContext` / non-greedy / `LexerActionExecutor`) to `hashCodeSlow`.
* **Zero-allocation merge-on-hit (`ATNConfigSet.addTransformed`):** On base `ATNConfigSet`, `EpsilonClosure` and `ReachComputation` probe the keyless `ConfigMergeTable` (`ATNConfig[]`, 4 B/slot) by `(targetState, alt)` and `SemanticContext.equals` *before* allocating a transformed `ATNConfig`. On a merge hit, the existing entry's context is merged in place; on a miss, a fresh transformed instance is allocated so templates are never aliased.
* **Lexer shadowed-stop pruning (`ATNConfigSet.pruneShadowedLexerStops`):** During lexer DFA state construction, stops shadowed by a higher-priority unpredicated stop are pruned in place while rebuilding the merge index and recomputing `uniqueAlt`.

#### Exact `PredictionContext` Reduction, Grammar-Adaptive Sharded Interning, and Bounded Graph Equality

**Reason for exclusion:** Implementation complexity

The fork implements an exact merge algorithm for `PredictionContext` graphs, ensuring contexts stored in the DFA are fully reduced (maximally shared) rather than leaving redundant unreduced subgraphs.

* **Grammar-adaptive `ConcurrentContextInterner` (`4..128` shards) with lock-free depth-1 `AtomicReferenceArray`:** Replaces `ConcurrentHashMap` for `ATN.contextCache` with a lock-free-read, power-of-two sharded open-addressed canonicalization table sized by `ConcurrentContextInterner.forATN(ATNType, int)` (4, 16, 64, or 128 shards for parser ATNs depending on state count; 16 shards for lexers; installed by `ATN.freezeStatesSnapshot()`). Depth-1 `SingletonPredictionContext` nodes over `EMPTY_LOCAL` / `EMPTY_FULL` are cached in a single volatile-published `AtomicReferenceArray<SingletonPredictionContext>` (`emptyChildren`), eliminating `ConcurrentHashMap.Node` allocations, lock overhead, and O(1) swap races on `clear()`.
* **Iterative stack-safe canonicalization & appending (`PredictionContext.getCachedContextInternal`, `ArrayPredictionContext.appendContext`):** Package-private `PredictionContext.getCachedContextInternal` (used by `ATN.getCachedContext`; public `PredictionContext.getCachedContext` remains recursive) walks `SingletonPredictionContext` chains iteratively without recursion depth limits or visited-map allocation on pure singleton paths, falling back to a compact per-simulator reusable `ContextIdentityMap` (extending `OpenTableBase` with overflow-safe capacity guards) when `ArrayPredictionContext` DAG nodes appear. Package-private 4-argument `ArrayPredictionContext.appendContext` similarly unwinds `SingletonPredictionContext` chains iteratively while recursing only on nested `ArrayPredictionContext` DAG nodes.
* **Bounded non-allocating `ArrayPredictionContext.equals`:** Performs a direct `equalsBounded` structural walk for graphs up to 16 nodes with zero heap allocations, falling back to an iterative `equalsGraph` with commutative `identityHashCode`-keyed visited-pair hashing only for deeper DAGs.
* **Monomorphic `PredictionContextCache`:** Backed by two specialized open-addressed tables at 0.5 load factor—`ContextInternSet` and `JoinContextMap`—sharing capacity, sparse-clear tracking (`SPARSE_TRACK_LIMIT = 4096`), shrink-on-clear (`MAX_RETAINED_CAPACITY = 16384`), and `OutOfMemoryError` max-capacity sentinel guards through package-private `OpenTableBase`. Built-in `PredictionContext` implementations resolve `getChild`, pair joins, and array joins directly inside `ContextInternSet` with zero wrapper or candidate allocations on hit (falling back lazily to `customChildContexts` only for custom user `PredictionContext` subclasses).
* **Canonical `SemanticContext` deduplication:** Caches `PrecedencePredicate` flyweights `[0..63]` (`PrecedencePredicate.of(int)`), caches predicate objects directly on `PredicateTransition` / `PrecedencePredicateTransition`, uses fast 2-leaf `and`/`or` paths, and sorts/deduplicates `AND` / `OR` operands canonically without temporary `HashSet` allocations for small operand counts (`<= 16`), using internal HPPC `ObjectHashSet` only for large merges.

#### Frozen ATN Snapshots, `ATNStaticSummary`, `StaticLL1Analyzer`, and O(1) `IntervalSet` Bitsets

**Reason for exclusion:** Implementation complexity

* **Hardened single-buffer deserialization (`ATNDeserializer`):** `deserialize(String)` converts the serialized literal with a single `toCharArray()` call and decodes the `+2` shift in place (avoiding a second defensive clone); `deserialize(char[])` preserves its defensive `clone()`. Pre-`verifyATN` bounds, null, and state-type checks (`requireRemaining`, `requireState`, `requireStateOfType`, overflow-safe set truncation checks, and `markPrecedenceDecisions` guards) reject malformed ATNs with `IllegalArgumentException` / `IllegalStateException` rather than raw `NullPointerException` / `ArrayIndexOutOfBoundsException`. Chained epsilon optimization also deduplicates diamond epsilon targets cleanly.
* **Frozen ATN snapshots, O(1) `ATN.structuralEpoch`, and `ATNStaticSummary`:** Once deserialization and ATN optimization complete, `ATNDeserializer` freezes every state's optimized transitions (`ATNState.freezeOptimizedTransitions()`), computes `ATNState.pureLeaf`, freezes `ATN.statesSnapshot`, and builds an immutable `ATNStaticSummary`:
  * Each `ATNState` caches `stateType`, `optimizedTransitionsArray`, `singleNonEpsilonTransition`, `noNonEpsilonOptimizedTransitions`, and `pureLeaf` (a non-`RULE_STOP`, non-epsilon-only state with no outgoing epsilon transitions, allowing `EpsilonClosure` to add configs directly without closure traversal).
  * Structural ATN edits (`addState`, `removeState`, `defineDecisionState`, `invalidateClosureTables`, `freezeStatesSnapshot`, and raw `ATNState` transition edits) atomically increment `private volatile int ATN.structuralEpoch` via `AtomicIntegerFieldUpdater` (`bumpStructuralEpoch()` / `structuralEpoch()`) in O(1) (avoiding O(|states|) scans). Every `ATNStaticSummary.NoPredEpsilonSummary` embeds its creation `epoch`, which is validated before reuse at all closure sites (`EpsilonClosure`, `ATNStaticSummary.getNoPredClosure`, and `NoPredEpsilonSummary.resolveDirectSingleLeaf`).
  * `ATNStaticSummary.NoPredEpsilonSummary` lazily memoizes intra-rule predicate-blind epsilon summaries (`addStates`, `ruleTransitions`, `precLoopStates`, `ruleStopStates`) for `!collectPredicates && !treatEofAsEpsilon` closures, together with a one-hop predicate-blind `EMPTY_LOCAL` rule-stop return memo (`sllEmptyReturns`; the dynamic rule-stop walker remains the normative semantics).
  * Delimiter/block-anchor metadata lives in standalone `org.antlr.v4.runtime.StructuralTokens.getCached(Vocabulary, int)`, keeping `ATNStaticSummary` focused purely on `FIRST`/`FOLLOW` and closure summaries.
  * **`StaticLL1Analyzer`:** Performs a single-pass monotone bitset `FIRST`/`FOLLOW` fixed-point analysis at ATN deserialization time to produce `ATNStaticSummary` (`stateNextBits`, `ll1SeedTemplate`, and `precedenceSeedTemplates`):
    * Positive LL(1) bytes (`1..254`) for alternative `a` require **both** `tok ∈ S[a]` (the predicate-free under-approximation, `seeAll == false`, blocking all `AbstractPredicateTransition`s across depth 0, callee, and caller) **and** `tok ∉ U[b]` for every competing alternative `b ≠ a` (the over-approximation, `seeAll == true`). Depth-0 `PrecedencePredicateTransition` evaluation at `minPrecedence >= 0` applies exclusively inside `computeStaticPrecedenceTables` (`precedenceSeedTemplates`), not `ll1SeedTemplate`.
    * Negative reject bytes (`0xFF` = `ATN.LL1_NO_VIABLE_ALT`) come strictly from the over-approximation (`seeAll == true`, traversing predicates as epsilon) on multi-alternative (`nAlts > 1`), non-precedence, non-rule-nullable decisions (`!anyNullable`, where `Token.EOF` is excluded and `ll1Stride == maxTokenType + 1`).
    * Static LL(1) seeds in `ll1SeedTemplate` are merged globally into a fresh `ATN.Ll1Table` snapshot by `ATN.ensureStaticLl1Seeded()` after the first slow-path prediction of each `clearDFA()` cycle (not at deserialization, and not per decision).
* **O(1) `IntervalSet` lookup (`fastBits`) and fast set operations:** During read-only sealing (`setReadonly(true)`—invoked automatically for every `SetTransition` set at the end of `ATNDeserializer`), any non-empty immutable set (`validCount > 0`) whose elements all fall within `[-2..511]` (`Token.EPSILON` through `511`) materializes a compact `long[]` bitmask (`fastBits`) so `contains(int)` executes in O(1) without binary search or unsynchronized lazy initialization; sets with elements outside `[-2..511]` materialize inline 128-bit `asciiLo`/`asciiHi` bitmasks paired with a flat `int[] flatBounds` array.

---

### Parser ATN Simulation and Hot-Path Engines

All per-simulator retained caches and scratch buffers assume ANTLR's standard threading model: **one thread owns a given simulator instance for the duration of a parse or lex call**, while `ATN`, `DFA` tables, `ATNStaticSummary`, and `PredictionContext` graphs are safely shared across threads.

#### Volatile-Snapshot Dense LL(1) (`ATN.Ll1Table`) and Precedence LL(1) Prediction Tables

Before touching any volatile DFA start-state reference or allocating simulator state, `ParserATNSimulator.adaptivePredict` (when `optimize_ll1` is enabled and `!useContext && !debug && !dfa_debug`) reads a single `volatile ATN.Ll1Table` record (`final byte[] dense`, `final int stride`, `final int decisionCount`) using overflow-safe row-bounded index arithmetic (`0 <= decision < decisionCount`, `0 <= la < stride`):

* **Standard decisions (`ATN.ll1Table`):** A flat unsigned-`byte[]` table (halving L1/L2 cache footprint vs `short[]`) indexed by `decision * stride + la`:
  * `0` = miss (`ATN.INVALID_ALT_NUMBER`; also checked against `ll1Overflow` for alternatives `> 254` or out-of-range keys).
  * `1..254` (`ATN.MAX_LL1_DENSE_ALT`) = cached or statically seeded unique alternative.
  * `255` (`0xFF` = `ATN.LL1_NO_VIABLE_ALT`) = static reject certificate causing `adaptivePredict` to throw `NoViableAltException` with `getStaticExpectedTokens()` populated from `ATNStaticSummary.getStateNextTokens(ds.stateNumber)` (while preserving the exact default error message).
  * `clearDFA()`, `ensureStaticLl1Seeded()`, and all `LL1Table` (`ConcurrentIntIntMapView`) mutations publish a fresh `ATN.Ll1Table` array via copy-on-write under `ATN.ll1Lock` (zero `Arrays.fill` or live non-zero overwrites on a published array). Slow-path `ATN.learnLl1Alt` is the sole in-place `0 -> alt` transition under `ll1Lock` (never overwriting non-zero/`0xFF` entries or conflicting with `ll1Overflow`) and is strictly gated on `!useContext && !D.configs.getDipsIntoOuterContext() && !D.configs.hasSemanticContext()`.
* **Left-recursive precedence decisions (`ATN.precedenceLL1`):** Per-decision `PrecedenceTable` objects store flat unsigned-`byte[]` arrays indexed by `precedence * stride + la` for precedences in `0..200` (when vocabulary stride `<= 4096`), seeded from `ATNStaticSummary.precedenceSeedTemplates` and refined dynamically on context-free, predicate-free accepts.
* **In-place `ATN.clearDFA()`:** Reuses existing `DFA` objects via `DFA.clear()` (which increments per-DFA `DFA.clearEpoch` to reject stale concurrent `LexerPredEdgeTable` writes), republishes a fresh zeroed `ATN.Ll1Table`, re-seeds `precedenceLL1` from `staticSummary`, and resets `staticLl1Seeded` for lazy re-seeding on the next slow prediction.

#### Cursorless Warm SLL Fast Path, Transient Full-Context Simulation, Allow-Listed Predicate Memoization, and `tryFastSll`

* **Warm SLL fast path (`execDFASllWarm`):** For base `ParserATNSimulator` instances on warm local-context decisions (`!useContext && isBaseSimulator && !debug && !dfa_debug`), `adaptivePredict` dispatches directly to `execDFASllWarm` (zero `try/finally`), handling both single-token and multi-token warm SLL accepts without allocating `SimulatorState`, mutating `this.dfa`, or calling `input.mark()` / `consume()` / `seek()` / `release()`. Multi-token lookahead reads ahead via cursorless `CommonTokenStream.nextOnChannel(int)`.
* **Transient full-context LL(\*) simulation (`execATN`, `ReachComputation.stepTransientFullContext`, `finishTransientFullContextAccept`):** When `enable_global_context_dfa` is `false` (default) on base simulators, full-context prediction steps directly between retained `ATNConfigSet` buffers without constructing, hashing, or caching throwaway `DFAState` wrappers, applies depth-0 precedence predicate pruning in `closeStartTransitions`, and evaluates predicates on transient full-context accepts via `evalPredicatesFast(..., null, ..., activePredMemo)`. Compiled `PredDecisionTree`s are attached to and used on **cached** predicated `DFAState`s in `execDFA` / `execATN` (for up to 4 context-independent `!isCtxDependent` atomic predicates via direct or `BiPredicate` `eval`, making no claim that those predicates are side-effect-free).
* **Allow-listed cross-stage predicate memoization (`PredicateAllowListMatcher`, `PurePredicateMemo`, `Recognizer.getSempredText`):**
  * To avoid silently deduplicating impure user predicates across SLL→LL failover, `PurePredicateMemo` (`implements BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>`, capacity 16) uses linked stack frames with explicit `inheritMemoFrame` so nested re-entrant `adaptivePredict` calls never read, write, or clear an outer frame.
  * It memoizes only predicates whose source text returned by `Recognizer.getSempredText(int, int)` (default `null`) matches `PredicateAllowListMatcher`'s closed pure grammar (`true`/`false`, `&&`/`||`/`!`/`()`, `_input.LA(<dec int>) ==|!= <dec int>|Token.EOF`).
  * For Java parser grammars, `JavaOutputModelOptimizer.populateAllowListedSempredTexts` queries `PredicateAllowListMatcher.isAllowListed(String)` at codegen time and `Java.stg` conditionally emits `getSempredText` only when allow-listed predicates exist. `PredDecisionTree` remains active independently for non-allow-listed and mixed cached DFA states.
* **Per-thread `ThreadScratch` pooling:** Base `ParserATNSimulator` instances borrow a thread-local `ThreadScratch` bundle (`enterPoolSession` / `exitPoolSession`) across sequential parses on the same thread, amortizing `EpsilonClosure`, `ReachComputation`, `ConflictDetector`, and `PredictionContextCache` warmup across short-lived parser instances.
* **`ParserATNSimulator.tryFastSll(TokenStream, int)`:** A zero-allocation LL(1) + warm-SLL probe called by `Parser._syncPredictDeferred` for deferred-context `AltBlock` and left-recursive rules (guarded at codegen time against grammars with strict raw `_ctx`/`_localctx`/`getContext`/`getRuleContext`/`getInvokingContext` predicate matches). It inspects `ATN.ll1Table` and warm SLL DFA edges—evaluating only `!isCtxDependent` semantic predicates—without building DFA states, mutating `_ctx`, or firing listeners, returning `0` on any cold DFA state, context-dependent/failing/ambiguous predicate, conflict requiring full context, `LL_EXACT_AMBIG_DETECTION`, or `force_global_context` so the generated rule falls back cleanly to allocating the authentic rule context before calling `_syncPredict`.

#### Unified `EpsilonClosure`, `BfsClosureWorklist`, `ReachComputation`, Zero-Sort `ConflictDetector`, and Interpreters

To keep `ParserATNSimulator` orchestration-focused without diverging fast and subclass-overridable semantics, ATN simulation is factored into lazily allocated, package-private per-simulator engines:

* **`EpsilonClosure` (`< 1,000` LOC), `BfsClosureWorklist` (`82` LOC), & `EpsilonClosureColdOps`:** Unifies both the base direct walker (`walk`, which uses `ATNState.pureLeaf`, epoch-validated `ATNStaticSummary.NoPredEpsilonSummary`, lazy `(state, template)` propagation, single/final-edge tail-looping, and `ATNConfigSet.addTransformed` merge-on-hit) and overriding-subclass virtual dispatch (`walkVirtual`) around a single closure core and shared rule-stop / precedence-suppression logic:
  * Uses a single unified `ClosureVisitedSet` (extending `OpenTableBase`, owning `CtxVisitedTable` for arbitrary context/semantic keys with `CTX_SPARSE_TRACK = 256` sparse clearing on `tags` / `parents` + lazy `sems`, and lazy `ReturnStateTable` + `anyRepeatedReturnState` multi-wave return-state gating) to deduplicate rule-stop returns, intra-rule cycle states, return-state cycle hits, and **every** rule push (`KIND_RULE_PUSH`) across BFS waves, summaries, tail calls, rule-stop pushes, and virtual dispatch.
  * `BfsClosureWorklist` manages the pure double-buffered BFS wave pair (`bufferA` / `bufferB` via `prepareFirstNext` / `swapNext` / `clearBuffers`), while `EpsilonClosure` guards BFS left-recursion using `ClosureVisitedSet`'s O(1) `anyRepeatedReturnState` gate and bounded 2-fresh-occurrence DAG checks. Recursive closure and `walkVirtual` maintain a matching active push-return stack. `EpsilonClosureColdOps` holds cold-path spill helpers keeping `EpsilonClosure` compact (`977` LOC).
* **`ReachComputation`:** Encapsulates both DFA-cached `computeTargetState` and transient full-context stepping (`stepTransientFullContext`) using `ATNState.singleNonEpsilonTransition` / `noNonEpsilonOptimizedTransitions` fast checks, index-based config walks (no `Iterator` allocations), and a retained `ReachConfigSource` view that stays zero-copy on SLL paths and lazily materializes a capacity-preserving rewrite list only when full-context step-out calls `appendContext`.
* **`ConflictDetector`:** Implements Sam Harwell's exact join-semilattice conflict definition in 3-pass O(n) time using lazily allocated, sparsely cleared open-addressed primitive arrays—completely eliminating `DualPivotQuicksort.sort` during DFA state construction (with an internal HPPC `LongObjectHashMap` fallback for read-only or duplicate-entry sets).
* **O(D) bottom-up `computeStartState`:** Uses a lazily retained `int[] startReturnStates` stack on `ParserATNSimulator` to construct full-context start states in linear time relative to call-stack depth `D`.
* **Unified `ParserInterpreter` and opt-in `MSLLParserInterpreter`:**
  * `ParserInterpreter.parse(int)` runs one unified iterative loop probed via `ClassValue<Integer> INTERP_HOOK_FLAGS` (eliminating `Tuple2` boxing on left-recursive rules while preserving `GrammarParserInterpreter.visitDecisionState` so `outerAltNum` is set on left-recursive trees, plus a visited-rule active-spine cycle guard). `parseAndEvaluate` runs `PureSemanticSpec` strictly post-parse after tree materialization (no speculative rollback).
  * Opt-in `org.antlr.v4.runtime.msll.MSLLParserInterpreter` (also reachable via `Grammar.createMSLLParserInterpreter` and `TestRig <Grammar.g4> <rule> -msll`; see [interpreters.md](interpreters.md)) provides interactive multi-stack ATN exploration and is never installed as `Parser`'s interpreter or used by generated parsers:
    * Backed by package-private `MsllEventArena` (`3 ints` = 12 B per tree event, `EVENT_STRIDE = 3`, overflow-guarded growth) and `MsllStepMergeTable` (exact 5-component `(atnState, callSpine, precSpine, inputIndex, treeEventHead)` deduplication—keeping distinct `treeEventHead`s separate and never merging on semantic value).
    * Refuses grammars containing `PredicateTransition` unless an explicit `PredicateEvaluator` is passed; skips `ACTION` edges without executing them; evaluates `PRECEDENCE` guards with sibling fallthrough via unified `dispatchTransition` (shared across active input steps and `postEofDrain`); and tracks visited rules with an arbitrary-size `BitSet` spine.
    * Exposes explicit `MSLLResult.isInputExhausted()` (`isSuccess()` requires `!truncated && inputExhausted && !trees.isEmpty()`), farthest-death queries (`getFarthestDeathTrace()` / `getFarthestDeathTraces()`), and post-parse `PureSemanticSpec<V>` evaluation (`parseAndEvaluate`). `-msll` in `TestRig` prints a usage error and exits without loading compiled classes if the grammar argument does not end in `.g4`.

#### Retained Scratch Buffers and Occupancy-Aware O(k) Sparse Clearing

Hot ATN reach and closure paths reuse lazily allocated scratch sets rather than allocating fresh `ATNConfigSet` instances on every missing DFA edge:

| Owner (all per-simulator or `ThreadScratch`, single-threaded) | Retained Scratch Structures |
| --- | --- |
| `ReachComputation` | `retainedReach` (`RetainedConfigSet`), `retainedIntermediate` (`RetainedConfigSet`), `retainedReachConfigs` (`ReachConfigSource`) |
| `ParserATNSimulator` (`SimulatorScratch` & `ThreadScratch`) | `retainedStartConfigs` / `retainedStartIntermediate` / `retainedContextConfigs` / `retainedPrecedenceConfigs` (`RetainedConfigSet`), `retainedPrecedenceAlt1` (`ClearableIntObjectHashMap`), `startReturnStates` (`int[]`), `retainedContextCache` (`PredictionContextCache`), `retainedOptimizeVisited` (`ContextIdentityMap`), `conflictDetector` (`ConflictDetector`), plus thread-local `ThreadScratch` pool (owning `activePredMemo` `PurePredicateMemo`) |
| `EpsilonClosure` & `BfsClosureWorklist` | `closureBusy` (`OpenAddressedHashSet` typed as `Set<ATNConfig>`), `visited` (`ClosureVisitedSet` owning `CtxVisitedTable` & `ReturnStateTable`), double-buffered `bufferA` / `bufferB` (`ATNConfigSet`) |
| `LexerATNSimulator` | `retainedReach` (ordered `RetainedConfigSet`), lazy `closureBusy` (allocated only when `closureDepth > 64`), lazy `predTrace` (`LexerPredEdgeTable.PredTrace`) |

**Ownership contract:** `RetainedConfigSet.obtain(sourceSize)` always returns an empty writable set (sized via `ATNConfigSet.scratchCapacity`); `release()` runs in `finally` to drop config-graph references while preserving backing capacity. DFA states always receive a read-only `clone`, never a retained buffer. `ATNConfigSet.clear()` also resets `outermostConfigSet` so flags cannot leak across edges.

**Eliminating wholesale `Arrays.fill` clear overhead:** Stock open-addressed `clear()` fills the entire table (O(capacity)), even when already empty. Pure-Java open-addressed runtime tables share `OpenTableBase` (`MAX_CAPACITY = 1 << 30`, `DEFAULT_SPARSE_TRACK = 64`, `DEFAULT_MAX_RETAINED_CAPACITY = 1024`) for O(1) empty clear, O(k) slot-tracked sparse clear, and dense-clear shrinking:

| Mechanism | Effect |
| --- | --- |
| `ConfigMergeTable` (`extends OpenTableBase`) | Pure-Java keyless `ATNConfig[]` merge table (4 B/slot, `0.5` load factor) replacing `long -> ATNConfig` maps; O(1) empty clear, O(k) sparse clear up to 64 slots, dense-clear shrinking above 1024 |
| `ClearableIntObjectHashMap` (`extends OpenTableBase`) | Pure-Java `int -> V` open-addressed map (zero HPPC dependency); O(1) empty clear, O(k) sparse clear up to 64 slots, dense-clear shrinking above 1024 |
| `ClosureVisitedSet` (`extends OpenTableBase`) | Pure-Java unified visited table for rule-stop, intra-rule cycle, and `KIND_RULE_PUSH` deduplication with slot-tracked O(k) sparse clear on both primitive keys and context-keyed `tags`/`parents` plus lazy `sems` |
| `OpenAddressedHashSet` (`extends AbstractSet`, using `OpenTableBase` helpers) | Pure-Java 0.75-load-factor `AbstractSet` with deterministic mixing, O(1) empty clear, O(k) sparse clear up to 64 elements, and shrink-on-dense-clear above 1024 |
| `ATNConfigSet.clear()` sparse path | Delegates directly to `ConfigMergeTable.clear()` |
| `ArrayList.clear()` | Nulls only the used prefix `[0, size)`, never full capacity |
| `RetainedConfigSet` obtain + release | Both remain defensive; `release()` clears once after work and the next `obtain()` is a free O(1) empty clear |

---

### Lexer Simulation, Character Streams, and Token Streams

#### Zero-Copy `CodePointStringCharStream`, `CodePointCharStream`, and `CodePointLexerRunner`

* **`CharStreams.fromString`, `CodePointCharStream`, and `CodePointBuffer`:**
  * `CodePointCharStream.fromString` (`20 B <= 35 B`) dispatches between `fromStringCompact` (`37 B`) on JDK 9+ and `fromStringJdk8Scan` (`161 B`, 8-char strided scan) on JDK 8. On JDK 9+ Compact Strings, HotSpot C2 inlines `String.codePointCount(0, len)` (pure Java, 31 B) and folds `if (isLatin1()) return endIndex - beginIndex;` into an O(1) `LATIN1` coder check (non-Latin1 UTF-16 BMP strings such as CJK or Cyrillic still execute an O(N) `StringUTF16.codePointCount` scan).
  * BMP `String` inputs wrap the `String` directly in package-private `CodePointStringCharStream` (`extends CodePointCharStream`) with **zero `char[]` or `byte[]` copy**. When supplementary code points are encountered, fallback constructs `new int[len]` → `CodePoint32BitCharStream` directly without `CodePointBuffer` (JDK 8 falls back on any high surrogate `0xD800..0xDBFF`, JDK 9+ on valid surrogate pairs).
  * `CodePointBuffer.Builder` processes array-backed `CharBuffer` inputs in one `appendArray` call, and loops in 256-char chunks for non-array/read-only `CharBuffer` and package-private `append(String)` (with `ensureRemaining` reserving the full remaining length across `BYTE` → `CHAR` → `INT` upgrades).
  * `getText(int start, int stop)` avoids `Interval` allocations, uses 64-bit overflow-safe bounds math (`computeTextLength`), and caches single-character `ASCII_STRINGS[0..127]` and `"\r\n"` in `CodePointStringCharStream`, `CodePoint8BitCharStream`, and `CodePoint16BitCharStream`. All concrete subclasses (`CodePointStringCharStream`, `CodePoint{8,16,32}BitCharStream`) and their backing arrays remain strictly package-private in `org.antlr.v4.runtime`.
* **`CodePointLexerRunner`:** Package-private in `org.antlr.v4.runtime`, invoked from `Lexer.nextToken()` via `matchAndPrepare` (initializing per-token `Lexer` fields before any leading predicate runs) and from `TokenStreamCursor` / `CommonTokenStream` frontier fetching via `nextOnChannelFrontier` (`150 B` single-hit fast path + outlined `nextOnChannelFrontierLoop` `331 B`). Executes two register-resident DFA scan loops—zero-copy `execString` (`769 B`) for BMP `String` streams and unified `execBuffered` for all array-backed `CodePointCharStream` subclasses—with:
  * **Immediate `ACCEPT_TERMINAL` exit** (exiting the inner character loop without an extra lookahead step on terminal accept states).
  * **Atomic `AsciiSelfLoopSnapshot` tight-scanning and sealed early-break:** `loadActiveAsciiSelfLoop` (`5 B`, delegating to `32 B` `DFAState.getActiveAsciiSelfLoopSnapshot`) reads the immutable `DFAState.AsciiSelfLoopSnapshot` once on state entry (zero volatile loads inside the character loop), scans identifier/whitespace runs using register-held `lo`/`hi` bitmasks with zero DFA reads per character, and breaks immediately on an ASCII delimiter exit when `snap.isSealedExit(nextT)` holds.
  * **In-place `-> skip` fusion** (`DFAState.isSingleSkipAccept()` + `Lexer.tryFastSkipAdvance`) avoiding return/re-entry overhead on whitespace and comments.
  * Speculative dead-horizon rollback early-break is disabled (see [API Compatibility and Subclass Contracts](#api-compatibility-and-subclass-contracts) for the inert compatibility stubs); `CodePointLexerRunner` makes no worst-case linear-time claim on pathological unclosed lexemes.
* **Safe subclass gating:** Fast DFA execution is governed by `LexerATNSimulator.fastDfaEligibleClass()` together with a metadata-driven `ClassValue<Boolean> NO_HOOK_OVERRIDES` check (backed by single-entry `volatile ClassFlag lastHookCheck`). Helper-only subclasses that override no `LexerATNSimulator` or `ATNSimulator` hooks remain eligible automatically; subclasses that override hooks fall back safely to standard `LexerATNSimulator.match`. Likewise, `Lexer` tracks `ClassValue<Integer> LEXER_FAST_FLAGS` (cached via `volatile ClassFlags lastLexerFastFlags`) so in-place `-> skip` fusion (`isDefaultSkipEligible()`) and direct packed token emission (`isDirectPackedTokenEligible()`) run only when the relevant `Lexer` hooks are unoverridden.

#### Predicate-Guarded ASCII Lexer Edge Cache (`LexerPredEdgeTable`)

Standard ANTLR suppresses static DFA edges whenever lexer ATN reach encounters a `PredicateTransition`, forcing full ATN reach and closure on every subsequent occurrence of `(state, char)`—a major hotspot for context-sensitive tokens in languages like Groovy (such as `/` and `'`).

Package-private `LexerPredEdgeTable` caches deterministic binary decision trees of `(ruleIndex, predIndex)` boolean outcomes (up to `MAX_PRED_DEPTH = 8`) for both **predicated mode start states** (`resolveFastStartState`) and **predicated ASCII transitions** (`resolveFast`) in lock-free copy-on-write `AtomicReferenceArray<PredNode>[]` rows, bound to both the owning mode's `dfaS0` identity and `DFA.clearEpoch` so `DFA.clear()` automatically invalidates stale entries. Warm single-predicate hits execute with zero `PredTrace` allocation. `LexerPredEdgeTable.resolveFast` stays above HotSpot C2's 325-byte `FreqInlineSize` so its cold ATN-capture path does not spill registers in `CodePointLexerRunner`'s scan loops.

#### Compiled `LexerActionExecutor` Dispatch

`LexerActionExecutor` precomputes dispatch metadata at construction time:

* `hasUnfixedPositionDependent` makes `fixOffsetBeforeMatch` O(1) when no unindexed position-dependent actions are present.
* `isSingleSkip()` (`public final`) identifies single built-in `LexerSkipAction` executors in O(1) for safe in-place skip fusion.
* `fastMode` classifies common non-indexed action sequences into `MODE_SINGLE`, `MODE_MULTI`, `MODE_CUSTOM_OPT_BUILTIN` (a leading `LexerCustomAction` with an optional trailing built-in command), or `MODE_SLOW`.

#### Dual-Mode Chunked `TokenList`, Unified `TokenStreamCursor`, and Opt-In Off-Channel Discarding

* **Dual-mode chunked `TokenList`:** `BufferedTokenStream.tokens` defaults to package-private `TokenList`, combining fixed **256-slot** `Token[]` object chunks (`CHUNK_SIZE = 256`, 1 KiB per chunk under 64-bit CompressedOops, eliminating `ArrayList` resize copies) with lazily allocated **128-slot** packed Struct-of-Arrays (SoA) pages (`PACKED_SIZE = 128`, 16 B/token across `long[128]` metadata pairs indexed per 256-slot chunk by a lazily allocated `byte[256]` delta array and `chunkPackedBase`):
  * Object-only chunks (such as `-> skip` grammars where tokens are materialized directly as `CommonToken`s) allocate **zero** packed metadata pages (`appendFast` `59 B`, `appendPacked` `250 B <= 325 B`, `getExistingObject` `19 B` + `getExistingInDir` `29 B`).
  * `typeAtFast` (`34 B`) and `channelAtFast` (`34 B`) read packed metadata without allocating a `CommonToken`, while `getPackedFast` (`20 B`) lazily materializes and caches the exact `CommonToken` instance on first observation—preserving object identity (`get(i) == get(i)`) and immediate `WritableToken.setType` / `setChannel` visibility.
  * If a subclass replaces `tokens` with an `ArrayList`, `setup()` / `fill()` still pre-size it (~4 characters per token) when `CharStream.size()` is finite.
* **Unified `TokenStreamCursor` and non-allocating `LA` / `seek` / channel-skip contract:** Package-private `TokenStreamCursor` (`733` LOC) centralizes stream subclass policy (`resolveMode`: `MODE_BUFFERED_BASE`, `MODE_ON_CHANNEL_BASE`, or `MODE_LEGACY` chosen once at construction), lazy fetching (`sync(int)` / `fetchBatch`), channel scanning (`pullNextMatchIndex` `44 B <= 60 B`), and non-allocating lookahead across `BufferedTokenStream` (`768` LOC) and `CommonTokenStream` (`442` LOC):
  * On standard base streams backed by `TokenList`, `LA(k)`, `seek(int)`, `setup()`, `nextTokenOnChannel`, `previousTokenOnChannel`, and `getNumberOfOnChannelTokens` read `typeAtFast`/`channelAtFast` without allocating `CommonToken` objects—including on cold `laSlow` misses—and never populate `cachedLT1` (`seek` clears `cachedLT1 = null` on move and preserves existing cache on a no-op move). `filterForChannel` likewise skips allocating `CommonToken` for non-matching tokens via `channelAtFast` and materializes only matching tokens on return. Only `LT(1)` and `consume` write non-null `cachedLT1`.
* **Opt-in `CommonTokenStream.setDiscardOffChannelTokens(boolean)`:** Defaults to `false` (preserving full off-channel token history). On grammars with heavy `channel(HIDDEN)` traffic (e.g., whitespace/comments routed to `HIDDEN`), deferred packed storage lowers allocation substantially on both JDK 8 and JDK 25, while microbenchmark throughput can trade off slightly across HotSpot versions (e.g., JDK 8 vs. JDK 25) when scanning dense hidden runs. When a caller never inspects hidden tokens, enabling `setDiscardOffChannelTokens(true)` discards off-channel tokens at the lexer frontier without retaining packed pages or `CommonToken` objects.
* **Lookahead caches (`cachedLT1` / `cachedLTMinus1`) & C2 inline-shape budgets:** `BufferedTokenStream.LA(int)` (`32 B`), `BufferedTokenStream.LT(int)` (`27 B`), `CommonTokenStream.LT(int)` (`27 B`), `CommonTokenStream.consumeNonEOF(Token)` (`27 B`), and `CommonTokenStream.fetchNextOnChannelFrontier` (`53 B`) pair with C2-split `TokenStreamCursor` helpers (`ltCommonSlow` `57 B`, `ltCommonFallback` `67 B`, `ltOneCommonCold` `81 B`, `ltOneBufferedCold` `129 B`, `ltForwardFast` `276 B`, `laSlow` `452 B`) to keep MDO profiles unpolluted.
* **`CommonTokenFactory`:** Uses the 7-argument `CommonToken` constructor (passing start line and column directly) rather than querying `TokenSource.getLine()` / `getCharPositionInLine()` after matching.

---

### Parser Runtime, Parse Trees, and Error Handling

* **24-Byte Inline `SmallChildList` and Deferred `LazyTerminalChildList` (`ParserRuleContext.children`):** Replaces `ArrayList<ParseTree>` (`24 B` `ArrayList` instance + `32 B` `Object[4]` for `CHILDREN_INITIAL_CAPACITY = 4` = `56 B` minimum per context node) with package-private `SmallChildList` (`implements List<ParseTree>, RandomAccess`) and its subclass `LazyTerminalChildList`:
  * Base `SmallChildList` fits in **24 bytes** under 64-bit CompressedOops (`int sizeAndMod`, `Object first`, `Object tail`), storing 1-child and 2-child rule-only contexts completely inline with zero backing array allocation and promoting lazily to an `Object[]` tail array starting at size 3. It bit-packs a 24-bit element count (`0..16,777,215`) and an 8-bit structural `modCount` (`MOD_AND_SIZE_INC = (1 << 24) + 1`, wrapping at 256 structural updates to preserve the 24-byte layout) for fail-fast iteration.
  * `LazyTerminalChildList` (32 bytes under CompressedOops) stores matched terminal leaves as raw `Token` references—including converting an existing `SmallChildList` on the first `addRawTokenChild` after rule children via `LazyTerminalChildList.fromSmall` (11 B)—and materializes `TerminalNodeImpl` wrappers lazily on first observation (`materializeAt` 25 B, without bumping `modCount`; `set`/`remove`/`removeLast` return parentless `TerminalNodeImpl` via `materializeRaw` 9 B). Hot `ParserRuleContext` entry helpers stay within 35 B (`addRawTokenChild` 22 B, `addFirstRawTokenChild` 30 B, `addAnyChild` 33 B); parse listeners, error recovery, and overridden `createTerminalNode` remain eager.
  * Both remain strictly package-private behind the existing `public List<ParseTree> children` field; custom `List` subclasses remain 100% supported via fast-path guards.
* **`Parser` and `ParserDiagnostics`:**
  * **Hot generated-parser hooks:** `Parser` exposes `protected final` hooks (and `protected static` `_inMask`) tuned to HotSpot C2 thresholds (`_enter` 9 B, `_enter1` 15 B, `_enterRecAlt` 8/19 B, `_consumeVerified` 20 B, `_adaptivePredict` 20 B, `_inMask` 23/30 B, `_syncPredict` 26 B, `_syncLa` 34 B, `_laAt` 34 B, `_consume` 44 B, `_enterDeferredSyncAlt` 51 B, `_match` 54/59 B, `_syncChoiceMiss` 74 B), paired with internal helpers (package-private `final` `clearRootLastConsumed` 23 B; `private` `finishFastExit` 25 B and `_syncDeferredEntered` 28 B) and outlined cold paths (`_syncSlow`, `_syncLaSlow`, `_rollbackDeferredEnter`, `_reportMatchSlow`, `_recoverInline`, `_consumeMatchedAt`, `_consumeEOF`).
  * **Fast subclass & strategy guards:** Uses `ClassValue<Integer> PARSER_FAST_FLAGS` (folding `defaultEnterOuterAlt` once in the constructor with zero strong static `Class<?>` retention), exact-class `fastCommonInput`, and identity-guarded `fastErrorHandler` (`des == _errHandler`, backed by a `@NotNull` `NO_FAST_DES` sentinel to avoid null checks).
  * **Root-boundary & listener bookkeeping:** Enforces post-`_ctx`-assignment root-boundary `clearRootLastConsumed()` across all root entry paths (including `enterRecursionRule`, `_initRecContext`, and `ParserDiagnostics.enterLeftFactoredRule` with `_buildParseTrees == false`), and caches `Parser.ErrorDispatchCache` keyed by `Recognizer.getErrorListenersSnapshot()` reference identity. Cold diagnostic, expected-token, and tracing utilities live in package-private `ParserDiagnostics`.
  * **Parse-tree trimming caveat:** `setTrimParseTree(true)` registers `TrimToSizeListener.INSTANCE` via `addParseListener(...)`, which makes `_parseListeners != null` and therefore disables `LazyTerminalChildList` (reverting terminal leaves to eager `TerminalNodeImpl` allocation).
* **`ANTLRErrorStrategy`, Frozen `DefaultErrorStrategy`, and Opt-In `ResilientErrorStrategy`:**
  * `ANTLRErrorStrategy` adds two Java 8 default methods—`isSyncRequired()` (default `true`; `BailErrorStrategy` returns `false`) and `isReportMatchRequired()` (default `true`; `DefaultErrorStrategy` returns `false`)—allowing generated parsers to skip virtual `sync` and `reportMatch` calls on the common success path via `Parser`'s cached flags.
  * `DefaultErrorStrategy` remains the default strategy constructed by `Parser` and retains **frozen ANTLR 4 observable recovery behavior** (`997` LOC). On base `DefaultErrorStrategy` (`isBaseStrategy`), `syncCore` / `syncFast` / `tryFastSync` consult `ATNStaticSummary.stateNextBits` when present (falling back to `atn.nextTokens` when null), and `recover` / `syncRecover` reuse an **instance-retained heap `long[]` bitset** (`reusableFollowBits` in `consumeUntilRecoveryBits`) to avoid intermediate `IntervalSet` union allocations during panic-mode recovery.
  * Opt-in `ResilientErrorStrategy` (`extends DefaultErrorStrategy`, never installed by default) is backed by package-private `StructuralTokens.getCached(Vocabulary, int)` (a 16-slot lock-free weak cache deriving delimiter pairs and anchors once per vocabulary):
    * **Targeted overrides (4):** (1) refuses `singleTokenDeletion` on fixed literal anchors (`;`, `then`, `else`, `elif`, `elsif`, `elseif`, `end`, `catch`, `finally`, `do`, `fi`, `done`) or on closing delimiters (`)`, `}`, `]`) with an unclosed matching opener directly on an active `ParserRuleContext` frame (unmatched closers are not unconditional anchors and still delete once); (2) single-pass O(n) opener-stack delimiter-scoped `getErrorRecoverySet`; (3) top-frame-only balanced `consumeUntil` (popping depth only when a closer equals the top expected closer, never searching outward); and (4) optional rule-condensed expected-set formatting.
    * **Documented limitations (3):** (1) uses a fixed English literal anchor list rather than a labeled-PEG recovery relation; (2) openers inside child subrules are invisible to direct-child frame scans; and (3) an inner-frame recovery stop can still omit an outer `FOLLOW` token.
* **Lock-free `Recognizer` error listeners:** Replaces `synchronized (this)` listener mutation with a copy-on-write `ANTLRErrorListener<?>[]` updated via `AtomicReferenceFieldUpdater` (exposed internally via package-private `getErrorListenersSnapshot()` and invalidation callback `onErrorListenersChanged()`), starting on a shared default array so constructing a recognizer or calling `removeErrorListeners()` allocates nothing and acquires no locks.
* **Metadata unpacking helpers:** `Utils.unpackNames(String)` and `VocabularyImpl.buildTokenNames(Vocabulary, int)` allow generated recognizers to unpack compact `\u0000`-delimited rule, literal, and symbolic name tables cleanly without emitting hundreds of lines of static initializer boilerplate.

---

### Internal Primitive Collections (HPPC) and API Encapsulation

**Reason for exclusion:** Additional dependency (mitigated by shading and strict API encapsulation)

Hot ATN and prediction data structures combine custom pure-Java open-addressed tables (`OpenTableBase`, `ConfigMergeTable`, `ClearableIntObjectHashMap`, `ClosureVisitedSet`, `OpenAddressedHashSet`, `ContextIdentityMap`, `PredictionContextCache`) with internal HPPC (`com.carrotsearch:hppc:0.9.1`, the last HPPC release targeting Java 8 bytecode) to avoid boxed keys and `HashMap.Node` allocations. **HPPC types never appear in any `public` or `protected` class, field, method, constructor, generic parameter, synthetic bridge, or annotation signature.**

| Subsystem | Internal Storage (never `public`/`protected`) | Exposed API Boundary | Role |
| --- | --- | --- | --- |
| `ATNConfigSet` merge index | Pure-Java `ConfigMergeTable` (`extends OpenTableBase`, 4 B/slot `ATNConfig[]`) | `Set<ATNConfig>` | Keyless `(state, alt)` + `SemanticContext` merge probe; O(1) empty, O(k) sparse clear (`<= 64`), dense-clear shrink (`> 1024`) |
| `EpsilonClosure` busy & visited sets | Pure-Java `OpenAddressedHashSet` (`extends AbstractSet`, using `OpenTableBase` helpers) & `ClosureVisitedSet` (`extends OpenTableBase`) | `Set<ATNConfig>` (`closureBusy` at protected SPI) | Right-recursion / `EOF*` / rule-stop / intra-rule / `KIND_RULE_PUSH` deduplication with O(k) sparse clear |
| `ParserATNSimulator` precedence filter | Pure-Java `ClearableIntObjectHashMap` (`extends OpenTableBase`, zero HPPC) | Not in any method signature | State number → alt-1 `PredictionContext`; lazily retained; O(1) empty and O(k) sparse `clear()` |
| `ConflictDetector` duplicate fallback | Local HPPC `LongObjectHashMap` (on read-only / duplicate-entry path) | Not in any method signature | Packed `(slot, alt)` → joined `PredictionContext` |
| `SemanticContext` large merges (`> 16` ops) | Local HPPC `ObjectHashSet` in `AND` / `OR` deduplication | `SemanticContext` | Deduplicates large operand merges without `HashSet` node overhead |
| `PredictionMode` / `ATNDeserializer` / `LexerATNSimulator` | Local HPPC `ObjectIntHashMap` / `LongHashSet` / `ObjectByteHashMap` | Standard JDK / ANTLR types | Internal ambiguity-set, epsilon-deduplication, and lexer-state maps |

Cold paths (such as ATN deserialization) retain standard JDK collections. At package time, `maven-shade-plugin` minimizes and relocates HPPC exclusively into `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc` and publishes a dependency-reduced POM with zero transitive HPPC dependency, ensuring the runtime is self-contained and cannot clash with a consumer's own HPPC version. Both `TestHppcApiBoundary` (reflective scan of all `public`/`protected` signatures in `runtime/Java`) and Maven's `verify-shaded-hppc` build gate enforce zero HPPC leakage.

---

## Tool Static Analysis and Java Code Generation

**Reason for exclusion:** Implementation complexity (target-specific; all 17 fork Java codegen optimizations are opt-in via `Target` boolean flags defaulting to `false` and enabled only in `JavaTarget`)

The ANTLR 4 tool (`tool/src/...`, `JavaOutputModelOptimizer`, and `tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`) includes static-analysis and Java target code-generation optimizations that shrink generated recognizer source & bytecode and align hot rule methods with HotSpot C2 inlining thresholds without altering parse semantics.

| Pattern / Subsystem | Reference / Prior Codegen | Optimized Fork Codegen | Engineering Benefit |
| --- | --- | --- | --- |
| LL(\*) adaptive decisions & sync | `setState(s); _errHandler.sync(this);` + `getInterpreter().adaptivePredict(_input, d, _ctx)` | Inherited `protected final` `_sync()`, `_sync(int)`, `_syncLa(int)` (34 B, opt-in via `Target.supportsCompactSyncLa()`), `_adaptivePredict(int)` (20 B), and fused `_syncPredict(int, int)` (26 B) | Monomorphic hooks strictly `<= 35 B` (`MaxInlineSize`); `_syncLa` fuses sync + `LA(1)` into a single token-stream probe on `DefaultErrorStrategy.syncFast` and skips virtual `sync` when `errorSyncEnabled` is false |
| Deferred choice sync (`LL1AltBlock`) | Eager `_syncLa(s)` before every LL(1) choice switch/chain | Inherited `_laAt(int)` (34 B) + cold `_syncChoiceMiss()` (74 B) retry loop (opt-in via `Target.supportsDeferredChoiceSync()`, locked strictly to non-nullable `LL1AltBlock`s in `JavaOutputModelOptimizer`) | Skips error-strategy `sync()` on valid tokens at non-nullable LL(1) switches while preserving exact deletion-retry and `InputMismatchException` parity on misses |
| Fused state + token / verified LL(1) consume / set / wildcard matching | Separate `setState(s);` + `match(...)` / inline set check | Inherited `protected final` `_match(s, T)` (59 B), `_consume(s)` (44 B), `_consumeVerified(s, T)` (20 B, guarding overridden `enterOuterAlt` after `enterOuterAlt` via `Target.supportsVerifiedLL1Consume()`), `_matchEOF(s)`, `_matchSet2(s, t1, t2)`, `_matchSetMask(s, shift, mask)`, `_matchWildcard(s)`, `_lt1(s)` (`Target.supportsFusedStateMatch()`) | Eliminates duplicate `setState` and redundant `LA(1) == T` checks at statically verified non-EOF LL(1) sites (suppressing `verifiedLL1` on outer-alt `MatchSet`s after `enterOuterAlt` for full subclass soundness) |
| Compact 64-bit lookahead bitmasks & 2-alt switches | Repeated `(((_la) & ~0x3f) == 0 && ((1L << _la) & mask) != 0)` expressions and 2-case `switch` statements | Inherited `protected static` `_inMask(la, mask)` (23 B) / `_inMask(la, shift, mask)` (30 B) (`Target.supportsCompactBitmaskTests()`) and compact 2-alt `if`/`else if` (`Target.supportsCompactTwoAltSwitch()`) | Shrinks generated parser source & bytecode across large multi-token lookahead tests (`GroovyParser` total method bytecode `−4.46%` and `.class` file size `−0.94%` vs `4.13.2.21` baseline) |
| Compact rule entry | `XContext _localctx = new XContext(...); enterRule(...); enterOuterAlt(_localctx, 1);` | Inherited `protected final _enter(...)` (9 B) / `_enter1(...)` (15 B) (opt-in via `Target.supportsCompactRuleEntry()`) | Eliminates repetitive entry & single-alt boilerplate across every parser rule |
| Single-token `?` and `*` blocks | Inline `setState` / `_sync` / `if` or `while` / `_match` per site | Inherited `protected final _matchOpt(...)` / `_matchOptPredict(...)` (opt-in via `Target.supportsCompactSingleTokenOpt()`) and `_matchStar(...)` / `_matchStarPredict(...)` (`Target.supportsCompactSingleTokenStarLoop()`); automatically falls back to standard `expr`/`loopExpr` if a `CodeGeneratorExtension` adds a label or preamble/iteration op | Removes repetitive single-token loop & optional boilerplate and keeps hot rules compact for C2 inlining |
| Star/plus loop exit test | `while (_alt!=2 && _alt!=org.antlr.v4.runtime.atn.ATN.INVALID_ALT_NUMBER)` | `while (_alt==continueAlt)` | Single comparison per iteration; immune to `ATN` token-name shadowing |
| Compact LL(1) multi-alt tests | Sparse `switch (_input.LA(1))` or verbose `==` chains | Compact `if` / 64-bit bitmask test chains for 1–3 alternatives (`LL1AltBlock`, opt-in via `Target.supportsCompactLL1AltTests()`) | Replaces bloated sparse `lookupswitch` tables when 1–2 tiny alts (`<= 3` cases) or 1–3 sparse alts (`>= 6` cases) fit cleanly in `<= 4` words/arm (`<= 6` total) |
| Deferred context allocation (Tier 2a / 2b / 2c) & fused deferred entry | Allocate base `RuleContext` then `copyFrom()` into `AltContext` | Direct `AltContext` allocation (Tier 2a), LL(1) deferred entry via `_enterDeferred` / `_enterDeferredSyncAlt` (51 B), LL(\*) `AltBlock` / left-recursive primary deferred entry via `_syncPredictDeferred` + `_enterDeferredAlt` / `_enterRecAlt` (8/19 B) (`Target.supportsDeferredAltBlockContext()`), and fused enter-or-swap overloads (`Target.supportsFusedDeferredAltEntry()`, guarded by `JavaOutputModelOptimizer.canFuseDeferredSwap` verifying `contextSuperClass == null` and empty `attrs`/`extensionMembers`) | Eliminates wasted base-context allocations and `copyFrom()` on warm SLL/LL(1) paths while preserving 100% `contextSuperClass` `copyFrom` contracts and exception-safe rollback if `sync()` throws |
| Compact metadata tables & exact UTF-8 ATN segments | Verbose multi-hundred-line `makeRuleNames()` / `makeLiteralNames()` / `makeSymbolicNames()` / `tokenNames` static blocks and conservative 21,845-char ATN segments | Line-wrapped `\u0000`-delimited `Utils.unpackNames(...)` + `VocabularyImpl.buildTokenNames(...)` (`Target.supportsCompactMetadataTables()`) and exact Modified-UTF-8 65,535-byte ATN segmentation wrapped at 120 chars (`Target.supportsExactUtf8ATNSegments()`) | Shrinks generated parser/lexer source lines and `.class` `<clinit>` bytecode while preserving readability and JVM `CONSTANT_Utf8` limits |
| Compact context classes & redundant brace elision | Multi-line boilerplate getters/constructors and redundant `{ ... }` around local-free switch/branch bodies | Concise context getters/constructors (`Target.supportsCompactContextClasses()`) and provably local-free brace elision (`Target.supportsCompactAltBlocks()`) | Substantially reduces generated parser source LOC without sacrificing readability or IDE navigation |
| Flat `action()` / `sempred()` dispatch & conditional `getSempredText` | Two-level switch (`ruleIndex` → per-rule helper → `actionIndex`/`predIndex`) | Flat O(1) `tableswitch` directly on `actionIndex` / `predIndex` (opt-in via `Target.supportsFlatActionAndSempredDispatch()`), using exhaustive `ActionChunk` analysis in `JavaOutputModelOptimizer` and single-pass JLS §3.3 `JavaIdentifierScanner`; `_localctx`-dependent parser predicates outline to typed helpers; `JavaOutputModelOptimizer.populateAllowListedSempredTexts` queries runtime's shared `PredicateAllowListMatcher.isAllowListed(String)` for Java parser grammars and `Java.stg` conditionally emits `getSempredText` only when allow-listed predicates exist (`0 B` overhead otherwise) | Eliminates the second dispatch hop and helper overhead on lexer/parser actions and predicates without duplicating the allow-list grammar or affecting non-Java targets |
| Static predicate diagnostics (`PredicatePurityAnalyzer` & `UseDefAnalyzer`) | Silent dropping of post-token/post-action predicates during prediction and silent raw `_ctx`/`_localctx` predicate mismatches | Intra-rule `PredicatePurityAnalyzer.check(g)` wired in `Tool.processNonCombinedGrammar` emits warning `206` (`PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION`, noting prediction ignores the predicate while the committed alternative still evaluates it); `UseDefAnalyzer` preserves `ActionSplitter` as sole writer of `isCtxDependent` and emits Java-only warning `207` (`RAW_JAVA_CONTEXT_IN_PREDICATE`) for raw Java context identifiers (`_ctx`, `_localctx`, `getContext`, `getRuleContext`, `getInvokingContext`) or inconclusive lexical constructs | Surfaces subtle predicate-evaluation boundaries at grammar compile time (integrating cleanly with `-Werror`) without altering `isCtxDependent` semantics or non-Java targets |
| EBNF exit LL(1) recovery & Exact Unpredicated Shadowing (`AnalysisPipeline`) | Greedy `X*` / `X+` / `X?` and multi-alt `(A \| B)?` before a left-recursive or shadowed-predicate callee fell back to adaptive prediction | Delegates to `LL1Analyzer.LOOK(..., PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS)` (exact 3-regime `callDepth`: `== 0`, `> 0`, `< 0`) plus Exact Unpredicated Shadowing for context-independent predicates and multi-alt optional exit recovery | Eliminates a large share of adaptive prediction sites while keeping hoisted predicates 100% ALL(\*)-sound |
| Linear-time `.tokens` parser (`TokenVocabParser`) | Regex `Pattern` vulnerable to quadratic backtracking on malformed whitespace lines | Single-pass O(N) hand-written scanner validating `id`, `=`, digits, and trailing whitespace | Eliminates ReDoS risk and speeds up `.tokens` vocabulary loading |
| ATN initialization & imports | `deserialize(_serializedATN.toCharArray())` + unconditional `java.util.Iterator` | `deserialize(_serializedATN)` + omit unused `Iterator` import | Single buffer allocation on class init and cleaner generated Java sources |

---

## API Compatibility and Subclass Contracts

* **Public source and binary compatibility:** Generated recognizers preserve standard ANTLR 4 public APIs. Existing compiled parsers continue to function on newer `me.sunlan:antlr4-runtime` releases, though regeneration is recommended to take advantage of the Java code-generation improvements.
* **Non-contractual internal and opt-in additions:** The internal/opt-in types `ATNStaticSummary`, `PredDecisionTree`, `PredicateAllowListMatcher`, `DFAState.AsciiSelfLoopSnapshot` (`getAsciiSelfLoopSnapshot()`), `MSLLParserInterpreter`, `MSLLResult`, `ConflictDeathTrace`, `PureSemanticSpec`, `ResilientErrorStrategy`, and the inert `LexerATNSimulator` dead-horizon compatibility stubs (`hasDeadHorizonState`, `getDeadHorizonMaxEnd`, `recordDeadHorizon`, `isDeadHorizon`) are not part of the long-term supported binary stability contract and may evolve in future releases.
* **Reserved `Parser` hooks:** The `protected final` (and `protected static` `_inMask`) hooks on `Parser` (`errorSyncEnabled`, `_adaptivePredict`, `_sync`, `_syncLa`, `_laAt`, `_syncChoiceMiss`, `_syncPredict`, `_syncPredictDeferred`, `_inMask`, `_match`, `_consume`, `_consumeVerified`, `_matchEOF`, `_matchWildcard`, `_lt1`, `_matchSet`, `_matchSet2`, `_matchSetMask`, `_matchSetEOF`, `_prec`, `_recover`, `_enter`, `_enter1`, `_enterDeferred`, `_enterDeferredAlt`, `_enterDeferredSyncAlt`, `_enterDeferredError`, `_swapOuterAlt`, `_enterRecAlt`, `_enterRecDeferred`, `_enterRecDeferredError`, `_unrollDeferredRec`, `_matchOpt`, `_matchOptPredict`, `_matchStar`, `_matchStarPredict`) are reserved for generated Java parsers and cannot be overridden by third-party subclasses. `Parser.consume(Token)` is `protected` for generated code and subclasses.
* **Error-strategy opt-in defaults:** `ANTLRErrorStrategy.isSyncRequired()` and `ANTLRErrorStrategy.isReportMatchRequired()` are Java 8 `default` methods returning `true`, so custom implementations of `ANTLRErrorStrategy` retain the historical always-invoke contract without code changes. Subclasses of `DefaultErrorStrategy` that override `reportMatch` or `inErrorRecoveryMode` to run logic on every successful match should override `isReportMatchRequired()` to return `true`; subclasses of `BailErrorStrategy` that override `sync` should override `isSyncRequired()` to return `true`. While generated-parser hooks guard `fastErrorHandler` via identity sentinel checks (`des == _errHandler`), subclasses changing the error handler should always call `setErrorHandler(...)` rather than directly reassigning `protected ANTLRErrorStrategy _errHandler` so cached flags read by `errorSyncEnabled()` and `ParserInterpreter` stay synchronized.
* **`ParserATNSimulator` subclass SPI:** The protected recursive `closure(ATNConfig, ..., Set<ATNConfig>, ...)` entry point accepts any JDK `Set<ATNConfig>` (production code passes `EpsilonClosure`'s retained `OpenAddressedHashSet`). Overriding subclasses bypass `isBaseSimulator` fast paths automatically so every protected hook remains observable.
* **`LexerATNSimulator` subclass SPI:** `LexerATNSimulator.fastDfaEligibleClass()` defaults to `LexerATNSimulator.class`. Helper-only subclasses that override no `LexerATNSimulator` or `ATNSimulator` methods remain automatically eligible for `CodePointLexerRunner`; subclasses may also return their own class literal to opt in explicitly (without reflective inspection) or `null` to opt out.
* **Multi-target tool compatibility:** All 17 fork Java code-generation opt-in flags on `Target` (`supportsCompactSingleTokenStarLoop`, `supportsCompactLL1AltTests`, `supportsFlatActionAndSempredDispatch`, `supportsCompactMetadataTables`, `supportsCompactContextClasses`, `supportsDeferredAltBlockContext`, `supportsFusedStateMatch`, `supportsCompactSingleTokenOpt`, `supportsExactUtf8ATNSegments`, `supportsCompactAltBlocks`, `supportsCompactRuleEntry`, `supportsVerifiedLL1Consume`, `supportsCompactSyncLa`, `supportsCompactBitmaskTests`, `supportsCompactTwoAltSwitch`, `supportsFusedDeferredAltEntry`, `supportsDeferredChoiceSync`) default to `false` and are enabled only in `JavaTarget`, preserving full compatibility with pluggable non-Java targets.
* **Encapsulation guarantees:** `Recognizer._stateNumber` stays `private`; `CodePointStringCharStream`, `CodePoint{8,16,32}BitCharStream`, `SmallChildList`, `LazyTerminalChildList`, `TokenList`, `TokenStreamCursor`, `StructuralTokens`, `ConcurrentContextInterner`, `ContextIdentityMap`, `OpenTableBase`, `ConfigMergeTable`, `ClearableIntObjectHashMap`, `ClosureVisitedSet`, `OpenAddressedHashSet`, `StaticLL1Analyzer`, `BfsClosureWorklist`, `EpsilonClosureColdOps`, `MsllEventArena`, `MsllStepMergeTable`, and their backing arrays stay package-private (zero mutable internal array exposure); `PredicateAllowListMatcher` exposes solely `isAllowListed(String)` publicly for tool sharing; and HPPC remains strictly confined to package-private runtime internals, never emitted into generated code, and enforced by `TestHppcApiBoundary` and Maven's `verify-shaded-hppc`.
