# Optimized Fork

## Overview

The optimized fork of ANTLR 4 originated with Sam Harwell at Tunnel Vision Laboratories, LLC, and is continued and extended in this repository (`daniellansun/antlr4`, published under Maven group `me.sunlan` targeting Java 8). It builds on the reference ANTLR 4 implementation with grammar features, runtime architectural improvements, and Java code-generation optimizations aimed at large, demanding, production-scale recognizers such as Apache Groovy's Parrot parser.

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

A rule can automatically left-factor a named rule reference out of its alternatives via `@leftfactor{...}` without altering the parse tree shape produced for valid input. This transformation was originally created for GoWorks to cut lookahead depth and DFA memory consumption without rewriting downstream code that depended on the original tree structure (for example, factoring `expression` out of `simpleStmt` in [GoParser.g4](https://github.com/tunnelvisionlabs/goworks/blob/5543a633dfc0d9b0e2ab407445a82bc70b24f100/goworks.editor/src/org/tvl/goworks/editor/go/parser/GoParser.g4#L435-L444)):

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

> :warning: Although the parse tree shape is preserved for *valid* input, automated left factoring can alter error-recovery behavior. On syntactically invalid input, recovery may produce parse trees whose node arrangement would not be reachable in the unfactored grammar.

### Indirect Left Recursion Elimination

**Reason for exclusion:** Specialized scope (not guaranteed to work across all grammars)

This fork extends ANTLR 4's direct left-recursion transformation to eliminate indirect ("mutual") left recursion, building on the same grammar-rewriting infrastructure as automated left factoring.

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

### Prediction Strategy and DFA Architecture

#### Improved SLL Termination Condition

**Reason for exclusion:** Implementation complexity

The parser ATN simulator enforces a stronger termination condition during SLL prediction, allowing SLL conflicts to be detected with fewer lookahead symbols than in the reference release. Under normal parsing this is transparent, while the shorter lookahead improves throughput and can yield cleaner error recovery in edge cases.

#### Full-Context DFA

**Reason for exclusion:** Implementation complexity; unproven worst-case impact on ALL(\*) complexity

Whereas reference ANTLR 4 maintains a DFA only for local-context (SLL) prediction, this fork optionally caches full-context (LL) transitions in the DFA as well.

> :bulb: Full-context DFA caching is **disabled by default** (`ParserATNSimulator.enable_global_context_dfa = false`). It can be enabled per parser instance:
>
> ```java
> Parser myParser = new MyParser(input);
> myParser.getInterpreter().enable_global_context_dfa = true;
> ```
>
> :warning: Enabling `enable_global_context_dfa` can substantially increase DFA memory consumption. For grammars that rarely enter full-context prediction—especially under two-stage parsing (`SLL` then `LL`)—the memory overhead may outweigh the speed benefit. Leave this option disabled initially and enable it only after profiling demonstrates that full-context recomputation is a bottleneck. For certain heavily context-sensitive grammars, however, this option is essential for acceptable performance.

#### Tail Call Elimination

**Reason for exclusion:** Incomplete formal specification

During ATN closure, the simulator compacts `PredictionContext` chains by eliding redundant return states on tail calls (`ParserATNSimulator.optimize_tail_calls`, default `true`). Eliminating unnecessary stack frames reduces context-graph depth and allows equivalent `DFAState` instances to be shared where the reference runtime treats them as distinct.

> :bulb: Tail-call compaction is governed by `ParserATNSimulator.tail_call_preserves_sll` (default `true`):
>
> * **`tail_call_preserves_sll = true` (default):**
>   * Preserves maximum `PredictionMode.SLL` accuracy. Setting this to `false` can cause pure SLL parsing to report a syntax error on inputs that succeed when `true`.
>   * Minimizes SLL lookahead length. Setting this to `false` can lengthen SLL lookahead (even under `PredictionMode.LL`), which has been observed to degrade overall throughput on some grammars.
> * **`tail_call_preserves_sll = false`:**
>   * Further reduces DFA state count and memory footprint. In two-stage parsing setups where occasional SLL fallback is acceptable and lookahead does not hit pathological cases, disabling preservation can noticeably shrink the DFA.

#### Adaptive DFA Edge Maps and Lock-Free Lookups

**Reason for exclusion:** Implementation complexity (the reference release implements only a subset)

Each `DFAState` dynamically selects an `AbstractEdgeMap` implementation according to its outgoing edge count (`EmptyEdgeMap` → `SingletonEdgeMap` → `HashEdgeMap` → `ArrayEdgeMap`), keeping sparse DFA regions compact while giving dense states O(1) array lookup:

* **`HashEdgeMap`:** Uses an open-addressed power-of-two table starting at capacity 8 (`DEFAULT_MAX_SIZE = 8`), promoting to `ArrayEdgeMap` when density approaches half of the allowed symbol range. For small hashed tables, structural writes publish an immutable copy-on-write `volatile V[] fastValues` snapshot alongside the key table so warm hashed lookups avoid `AtomicReferenceArray` barriers, while identity-indexed lexer maps (`directArray()`) continue to release-publish targets via `AtomicReferenceArray.lazySet` / acquire-load. An `AtomicInteger` occupancy counter makes `size()` and `isEmpty()` O(1), while `toMap()` stays a cold diagnostic path (sorted `TreeMap` for deterministic `DFASerializer` output).
* **Lock-free fast-edge tables (`DFAState.getTarget` & `DFAState.getLexerTarget`):** `DFAState` holds a single `volatile DFAState[] fastEdges` field initialized to a shared zero-length `EMPTY_FAST_EDGES` sentinel (eliminating null checks so `getTarget` stays at ~32 B and `getLexerTarget` at ~35 B, both within HotSpot C2's 35-byte `MaxInlineSize`):
  * For parser states backed by `ArrayEdgeMap` (`minEdgeIndex <= 0`), `fastEdges` stores a copy-on-write flat `DFAState[]` indexed by `symbol - minEdgeIndex` for O(1) monomorphic lookups.
  * For lexer states (`minEdgeIndex == 0 && maxIndex > 0xFFFF`), `fastEdges` holds a copy-on-write length-128 ASCII table (`0..127`), paired with a `volatile AtomicReferenceArray<DFAState> directValues` reference for wider identity-indexed ranges and two 64-bit ASCII self-loop bitmasks (`asciiSelfLoopLo` / `asciiSelfLoopHi`, excluding `\n` and `\r`) that allow `CodePointLexerRunner` to tight-loop over identifier and whitespace runs.
  * Exact-class fallback dispatch (`getTargetSlow`) handles `SingletonEdgeMap`, `HashEdgeMap`, and non-zero-based `ArrayEdgeMap` without megamorphic virtual stubs.
* **O(1) DFA emptiness and context-sensitivity checks:** `DFA.isEmpty()` and `DFA.isContextSensitive()` delegate to `DFAState.isEdgesEmpty()` and `DFAState.isContextEdgesEmpty()` rather than calling `getEdgeMap().isEmpty()`, avoiding cold `TreeMap` materialization. Warm LL(1), precedence LL(1), and warm SLL calls in `ParserATNSimulator.adaptivePredict` bypass `DFA.isEmpty()` entirely; only `adaptivePredictSlow` consults it for precedence DFAs.
* **Compact state metadata:** `DFAState` caches immutable `minEdgeIndex`, publishes `volatile long[] contextSymbolBits` copy-on-write for lock-free O(1) `isContextSymbol` checks, maintains `volatile byte acceptKind` (`ACCEPT_NONE` / `ACCEPT_CONTINUE` / `ACCEPT_TERMINAL`) for immediate terminal-accept exit in lexer loops, tracks `volatile boolean staticLexerStart` and `singleSkipAccept`, and caches `unconflictedPrediction` (`getUnconflictedPrediction()`) before safe DFA publication.

---

### ATN Data Structures and Prediction Context Caching

#### Compact 24-Byte `ATNConfig` Hierarchy

**Reason for exclusion:** Implementation complexity

To minimize DFA memory overhead and G1GC young-generation promotion pressure on large grammars, `ATNConfig` uses specialized concrete subclasses selected automatically by `ATNConfig.create` / `transform` / `transformParser` (`ATNConfig`, `SemanticContextATNConfig`, `ActionATNConfig`, `ActionSemanticContextATNConfig`) so default parser configurations store only the fields they need:

* **24-byte base layout (64-bit CompressedOops):** Base `ATNConfig` stores only `ATNState state`, `PredictionContext context`, and bit-packed `int altAndOuterContextDepth` (alternative number, outer-context depth saturated at `0x7F`, and `SUPPRESS_PRECEDENCE_FILTER`). Dropping the 4-byte `cachedHashCode` field shrinks base `ATNConfig` from 32 B down to **24 B (−25%)**, eliminating a full cache-line slice per config during cold DFA construction and full-context LL(\*) closure. The `passedThroughNonGreedyDecision` flag lives only on `ActionATNConfig` and `ActionSemanticContextATNConfig`.
* **Fast inline MurmurHash3 (`ATNConfig.hashCode`):** Computes a bit-exact MurmurHash3 on the dominant base-class path (`~156 B`, well under HotSpot C2's 325-byte `FreqInlineSize`) and outlines non-base subclasses (`SemanticContext` / non-greedy / `LexerActionExecutor`) to `hashCodeSlow` (`~131 B`).
* **Zero-allocation merge-on-hit (`ATNConfigSet.addTransformed`):** On base `ATNConfigSet`, `EpsilonClosure` and `ReachComputation` probe the merge index by packed `(targetState, alt)` *before* allocating a transformed `ATNConfig`. On a merge hit, the existing entry's context is merged in place; on a miss, a fresh transformed instance is allocated so templates are never aliased.
* **Lexer shadowed-stop pruning (`ATNConfigSet.pruneShadowedLexerStops`):** During lexer DFA state construction, stops shadowed by a higher-priority unpredicated stop are pruned in place while rebuilding the merge index and recomputing `uniqueAlt`.

#### Exact `PredictionContext` Reduction, 128-Shard Interning, and Bounded Graph Equality

**Reason for exclusion:** Implementation complexity

The fork implements an exact merge algorithm for `PredictionContext` graphs, ensuring contexts stored in the DFA are fully reduced (maximally shared) rather than leaving redundant unreduced subgraphs.

* **128-shard `ConcurrentContextInterner`:** Replaces `ConcurrentHashMap` for `ATN.contextCache` with a lock-free-read, 128-shard open-addressed canonicalization table (`ConcurrentContextInterner`), avoiding `ConcurrentHashMap.Node` wrapper allocations and cross-thread lock contention during parallel cold DFA construction.
* **Zero-map fast canonicalization (`PredictionContext.getCachedContextInternal`):** Walks pure `SingletonPredictionContext` chains iteratively using a tiny stack buffer without allocating a visited map, falling back to a compact per-simulator reusable `ContextIdentityMap` (open-addressed linear-probing identity table) only when an `ArrayPredictionContext` node is encountered.
* **Bounded non-allocating `ArrayPredictionContext.equals`:** Performs a direct `equalsBounded` structural walk for graphs up to 16 nodes with zero heap allocations, falling back to an iterative `equalsGraph` with commutative `identityHashCode`-keyed visited-pair hashing only for deeper DAGs.
* **Monomorphic `PredictionContextCache`:** Backed by three specialized open-addressed tables at 0.5 load factor—`ContextInternSet`, stride-2 `ChildContextMap`, and stride-3 `JoinContextMap`—sharing capacity, sparse-clear tracking (`SPARSE_TRACK_LIMIT = 4096`), and shrink-on-clear (`MAX_RETAINED_CAPACITY = 16384`) logic through `private` `OpenTableBase`. Also provides specialized `joinArrayAndSingleton` and `getAsCachedPair` / `getAsCachedArray` fast paths.
* **Canonical `SemanticContext` deduplication:** Caches `PrecedencePredicate` flyweights `[0..63]` (`PrecedencePredicate.of(int)`), caches predicate objects directly on `PredicateTransition` / `PrecedencePredicateTransition`, and sorts/deduplicates `AND` / `OR` operands canonically without temporary `HashSet` allocations for small operand counts (`<= 16`), using internal HPPC `ObjectHashSet` only for large merges.

#### Frozen ATN Snapshots, `StaticLL1Analyzer`, and O(1) `IntervalSet` Bitsets

**Reason for exclusion:** Implementation complexity

* **Single-buffer deserialization (`ATNDeserializer`):** `deserialize(String)` converts the serialized literal with a single `toCharArray()` call and decodes the `+2` shift in place (avoiding a second defensive clone). `deserialize(char[])` preserves its defensive `clone()` for full backwards compatibility when callers may reuse the input array.
* **Frozen ATN state and transition arrays:** Once deserialization and ATN optimization complete, `ATNDeserializer` calls `ATNState.freezeOptimizedTransitions()` on every state, calls `ATN.freezeStatesSnapshot()`, and runs `ATN.ensureLl1Dense(...)` to pre-seed unambiguous LL(1) entries via `StaticLL1Analyzer`:
  * Each `ATNState` caches its constant `stateType`, freezes `optimizedTransitions` into a `Transition[]` (`optimizedTransitionsArray`), and precomputes `singleNonEpsilonTransition` and `noNonEpsilonOptimizedTransitions` so `ReachComputation` skips array loading and loop iteration on single-edge and epsilon-only states. Any subsequent mutation to transitions automatically invalidates the snapshot.
  * `ATN.statesSnapshot` backs closure return-state lookups with a plain array load rather than `ArrayList.get`.
  * **`StaticLL1Analyzer`:** Performs a fast single-pass bitset FIRST/FOLLOW fixed-point analysis at ATN deserialization time (and on `ATN.clearDFA()`) to pre-populate provably unambiguous, predicate-free LL(1) entries into `ATN.ll1Dense` before the first parse—eliminating cold DFA construction for thousands of single-token decisions.
* **O(1) `IntervalSet` lookup (`fastBits`):** During read-only sealing (`setReadonly(true)`—invoked automatically for every `SetTransition` set at the end of `ATNDeserializer`), immutable sets with more than 2 disjoint intervals whose elements all fall within `[-2..511]` (`Token.EPSILON` through `511`) materialize a compact `long[]` bitmask (`fastBits`) so `contains(int)` executes in O(1) without binary search or unsynchronized lazy initialization.

---

### Parser ATN Simulation and Hot-Path Engines

All per-simulator retained caches and scratch buffers assume ANTLR's standard threading model: **one thread owns a given simulator instance for the duration of a parse or lex call**, while `ATN`, `DFA` tables, and `PredictionContext` graphs are safely shared across threads.

#### Dense Unsigned-Byte LL(1) and Precedence LL(1) Prediction Tables

Before touching any volatile DFA start-state reference or allocating simulator state, `ParserATNSimulator.adaptivePredict` (when `optimize_ll1` is enabled and `!useContext && !debug && !dfa_debug`) probes lock-free primitive arrays on `ATN` using overflow-safe row-bounded index arithmetic (`0 <= decision < ll1NumDecisions`, `0 <= la < ll1Stride`):

* **Standard decisions (`ATN.ll1Dense`):** A flat unsigned-`byte[]` table (halving L1/L2 cache footprint vs `short[]`) indexed by `decision * ll1Stride + la` (`0` = miss, `1..254` = direct alt, `255` = sentinel delegating to `ll1Overflow` for decisions with `>= 255` alternatives) answers cached and statically pre-seeded single-token LL(1) decisions without hashing or boxing. `protected final ConcurrentMap<Integer, Integer> LL1Table` (`ConcurrentIntIntMapView`) is backed directly by `ll1Dense` plus a lazily allocated `ll1Overflow` map (`ConcurrentHashMap`), eliminating the redundant dual-write cache while preserving full subclass and test compatibility.
* **Left-recursive precedence decisions (`ATN.precedenceLL1`):** Per-decision `PrecedenceTable` objects store flat unsigned-`byte[]` arrays indexed by `precedence * stride + la` for precedences in `0..200` (when vocabulary stride `<= 4096`), capturing the steady state of left-recursive expression loops (operator-or-stop decisions that accept without consuming input or evaluating semantic predicates).
* **In-place `ATN.clearDFA()`:** Reuses existing `DFA` objects via `DFA.clear()` whenever decision/mode counts are unchanged, bumps an atomic `dfaEpoch` guard to reject stale concurrent writes, and re-seeds `ll1Dense` via `StaticLL1Analyzer`.

#### Cursorless Warm SLL Fast Path and Pure `tryFastSll`

For base `ParserATNSimulator` instances on warm local-context decisions (`!useContext && isBaseSimulator && !debug && !dfa_debug`), `adaptivePredict` dispatches directly to `execDFASllWarm` (zero `try/finally`):

* Handles **both single-token and multi-token** warm SLL accepts without allocating `SimulatorState`, mutating `this.dfa` (avoiding G1GC write barriers), or calling `input.mark()` / `consume()` / `seek()` / `release()`.
* Multi-token lookahead on base `CommonTokenStream` reads ahead via cursorless `CommonTokenStream.nextOnChannel(int)`, keeping the stream cursor (`p`) and `cachedLTMinus1` intact.
* **`ParserATNSimulator.tryFastSll(TokenStream, int)`:** A zero-allocation LL(1) + warm-SLL probe called by `Parser._syncPredictDeferred` for deferred-context `AltBlock` and left-recursive rules (guarded at codegen time against grammars with raw `_ctx`/`_localctx`/`getContext` predicates). It inspects `ATN.ll1Dense` and warm SLL DFA edges—evaluating only provably context-independent semantic predicates (`!isCtxDependent`)—without building DFA states, mutating `_ctx`, or firing listeners, returning `0` on any cold DFA state, context-dependent/failing/ambiguous predicate, conflict requiring full context, `LL_EXACT_AMBIG_DETECTION`, or `force_global_context` so the generated rule falls back cleanly to allocating the authentic rule context before calling `_syncPredict`.

#### Unified `EpsilonClosure`, `ReachComputation`, and Zero-Sort `ConflictDetector`

To keep `ParserATNSimulator` orchestration-focused without diverging fast and subclass-overridable semantics, ATN simulation is factored into three lazily allocated, package-private per-simulator engines:

* **`EpsilonClosure`:** Unifies both the base direct walker (`walk`, which carries `(state, template)` lazily along pure-epsilon chains, tail-loops on single/final edges, and merges via `ATNConfigSet.addTransformed`) and overriding-subclass virtual dispatch (`walkVirtual`) around a single closure core and shared rule-stop / precedence-suppression logic. Uses an internal `TrackedLongHashSet` for O(k) sparse-cleared `(state, alt)` cycle detection on fast SLL/LL closures, and skips non-epsilon transitions before `getEpsilonTarget` when EOF is not treated as epsilon.
* **`ReachComputation`:** Encapsulates `computeTargetState` using `ATNState.singleNonEpsilonTransition` / `noNonEpsilonOptimizedTransitions` fast checks, index-based config walks (no `Iterator` allocations), and a retained `ReachConfigSource` view that stays zero-copy on SLL paths and lazily materializes a capacity-preserving rewrite list only when full-context step-out calls `appendContext`. Both unique-closure and general reach paths converge through `finishTargetEdge`.
* **`ConflictDetector`:** Implements Sam Harwell's exact join-semilattice conflict definition in 3-pass O(n) time using lazily allocated, sparsely cleared open-addressed primitive arrays—completely eliminating `DualPivotQuicksort.sort` during DFA state construction (with a `ClearableLongObjectHashMap` fallback for read-only or duplicate-entry sets).
* **O(D) bottom-up `computeStartState`:** Uses a lazily retained `int[] startReturnStates` stack on `ParserATNSimulator` to construct full-context start states in linear time relative to call-stack depth `D`.

#### Retained Scratch Buffers and Occupancy-Aware O(k) Sparse Clearing

Hot ATN reach and closure paths reuse lazily allocated scratch sets rather than allocating fresh `ATNConfigSet` instances on every missing DFA edge:

| Owner (all per-simulator, single-threaded) | Retained Scratch Structures |
| --- | --- |
| `ReachComputation` | `retainedReach` (`RetainedConfigSet`), `retainedIntermediate` (`RetainedConfigSet`), `retainedReachConfigs` (`ReachConfigSource`) |
| `ParserATNSimulator` | `retainedStartConfigs` / `retainedStartIntermediate` (`RetainedConfigSet`), `retainedPrecedenceAlt1` (`ClearableIntObjectHashMap`), `startReturnStates` (`int[]`), `retainedContextCache` (`PredictionContextCache`), `retainedInternVisited` (`ContextIdentityMap`), `retainedContextConfigs` (`ATNConfigSet`), `conflictDetector` (`ConflictDetector`) |
| `EpsilonClosure` | `closureBusy` (`OpenAddressedHashSet` typed as `Set<ATNConfig>`), `sllBusy` (`TrackedLongHashSet`), double-buffered `bufferA` / `bufferB` (`ATNConfigSet`) |
| `LexerATNSimulator` | `retainedReach` (ordered `RetainedConfigSet`), lazy `closureBusy` (allocated only when `closureDepth > 64`), lazy `predTrace` (`LexerPredEdgeTable.PredTrace`) |

**Ownership contract:** `RetainedConfigSet.obtain(sourceSize)` always returns an empty writable set (sized via `ATNConfigSet.scratchCapacity`); `release()` runs in `finally` to drop config-graph references while preserving backing capacity. DFA states always receive a read-only `clone`, never a retained buffer. `ATNConfigSet.clear()` also resets `outermostConfigSet` so flags cannot leak across edges.

**Eliminating wholesale `Arrays.fill` clear overhead:** Stock HPPC `clear()` fills the entire open-addressed table (O(capacity)), even when already empty. This fork eliminates that cost via slot-tracked O(k) sparse clearing:

| Mechanism | Effect |
| --- | --- |
| `ClearableLongObjectHashMap` / `ClearableIntObjectHashMap` | O(1) no-op when empty; tracks up to `MAX_SPARSE_TRACK = 64` inserted slots on tables `>= 64` and zeroes only touched slots in O(k) without Knuth backward-shift probing; `copy()` resets tracking state cleanly without exposing any HPPC bridge signature |
| `OpenAddressedHashSet` | O(1) no-op when empty; O(k) sparse clear up to 64 elements; shrinks oversized tables (`> 1024`) back down on dense clear |
| `ATNConfigSet.clear()` sparse path | Delegates directly to `ClearableLongObjectHashMap.clear()` (O(k) sparse clear when `size * 4 < tableLength`, falling back to bulk clear otherwise) |
| `ArrayList.clear()` | Nulls only the used prefix `[0, size)`, never full capacity |
| `RetainedConfigSet` obtain + release | Both remain defensive; `release()` clears once after work and the next `obtain()` is a free O(1) empty clear |

---

### Lexer Simulation, Character Streams, and Token Streams

#### Zero-Copy `CodePointStringCharStream`, `CodePointCharStream`, and `CodePointLexerRunner`

* **`CharStreams.fromString` & `CodePointStringCharStream`:** For pure BMP `String` inputs (the overwhelming majority of JVM source files), `CharStreams.fromString` wraps the `String` directly in package-private `CodePointStringCharStream` (`extends CodePointCharStream`) with **zero `char[]` or `byte[]` copy**, falling back lazily to `CodePointBuffer` (`CodePoint32BitCharStream`) only when a surrogate pair is detected. `CodePointBuffer.Builder` processes `CharBuffer` and `String` inputs in bounded chunks with exact per-chunk capacity reservations (`ensureRemaining`) across `BYTE` → `CHAR` → `INT` upgrades. `getText(int start, int stop)` avoids `Interval` allocations, uses 64-bit overflow-safe bounds math (`computeTextLength`), and returns cached single-character `ASCII_STRINGS[0..127]` and `"\r\n"`. All concrete subclasses (`CodePointStringCharStream`, `CodePoint{8,16,32}BitCharStream`) and their backing arrays remain strictly package-private in `org.antlr.v4.runtime`.
* **`CodePointLexerRunner`:** Package-private in `org.antlr.v4.runtime`, invoked from `Lexer.nextToken()` via `matchAndPrepare` (initializing per-token `Lexer` fields before any leading predicate runs). Executes register-resident `execString`, `exec8Bit`, `exec16Bit`, and `exec32Bit` DFA scan loops with:
  * **Immediate `ACCEPT_TERMINAL` exit** (exiting the inner character loop without an extra lookahead step on terminal accept states).
  * **ASCII self-loop tight-scanning** via `DFAState.asciiSelfLoopLo` / `asciiSelfLoopHi` bitmasks (scanning identifier/whitespace runs without reloading `DFAState` on every character).
  * **In-place `-> skip` fusion** (`DFAState.isSingleSkipAccept()` + `Lexer.tryFastSkipAdvance`) avoiding return/re-entry overhead on whitespace and comments.
* **Safe subclass gating:** Fast DFA execution is governed by `LexerATNSimulator.fastDfaEligibleClass()` together with a metadata-driven `ClassValue<Boolean> NO_HOOK_OVERRIDES` check (backed by a single-entry `volatile Class<?>` cache `lastFastEligibleClass`). Helper-only subclasses that override no `LexerATNSimulator` or `ATNSimulator` hooks remain eligible automatically; subclasses that override hooks fall back safely to standard `LexerATNSimulator.match`. Likewise, `Lexer` tracks a single-entry `volatile Class<?>` cache (`lastDefaultSkipClass`) so in-place `-> skip` fusion runs only when `Lexer.skip()` is not overridden.

#### Predicate-Guarded ASCII Lexer Edge Cache (`LexerPredEdgeTable`)

Standard ANTLR suppresses static DFA edges whenever lexer ATN reach encounters a `PredicateTransition`, forcing full ATN reach and closure on every subsequent occurrence of `(state, char)`—a major hotspot for context-sensitive tokens in languages like Groovy (such as `/` and `'`).

Package-private `LexerPredEdgeTable` caches deterministic binary decision trees of `(ruleIndex, predIndex)` boolean outcomes (up to `MAX_PRED_DEPTH = 8`) for both **predicated mode start states** (`resolveFastStartState`) and **predicated ASCII transitions** (`resolveFast`) in lock-free copy-on-write `AtomicReferenceArray<PredNode>[]` rows, bound to the owning mode's `dfaS0` identity so `DFA.clear()` automatically invalidates stale entries. Warm single-predicate hits execute with zero `PredTrace` allocation. `LexerPredEdgeTable.resolveFast` stays above HotSpot C2's 325-byte `FreqInlineSize` so its cold ATN-capture path does not spill registers in `CodePointLexerRunner`'s scan loops.

#### Compiled `LexerActionExecutor` Dispatch

`LexerActionExecutor` precomputes dispatch metadata at construction time:

* `hasUnfixedPositionDependent` makes `fixOffsetBeforeMatch` O(1) when no unindexed position-dependent actions are present.
* `isSingleSkip()` (`public final`) identifies single built-in `LexerSkipAction` executors in O(1) for safe in-place skip fusion.
* `fastMode` classifies common non-indexed action sequences into `MODE_SINGLE`, `MODE_MULTI`, `MODE_CUSTOM_OPT_BUILTIN` (a leading `LexerCustomAction` with an optional trailing built-in command), or `MODE_SLOW`.

#### Chunked `TokenList`, On-Demand Streaming, and Lookahead Caching

* **Chunked `TokenList`:** `BufferedTokenStream.tokens` defaults to package-private `TokenList`, which stores tokens in fixed **256-slot** `Token[]` chunks (1 KiB per chunk under 64-bit CompressedOops, initial chunk directory of 4). Appending never copies prior token references, eliminating `ArrayList` resize stalls and G1GC copy barriers on large files; `clear()` releases excess chunks when the directory has grown past its initial size. If a subclass replaces `tokens` with an `ArrayList`, `setup()` / `fill()` still pre-size it (~4 characters per token) when `CharStream.size()` is finite.
* **On-demand fetch semantics preserved:** Token fetching remains lazy via 64-bit overflow-safe `BufferedTokenStream.sync(int)`.
* **Lookahead caches (`cachedLT1` / `cachedLTMinus1`):** `BufferedTokenStream` maintains package-private `cachedLT1` and `cachedLTMinus1` fields—refreshed on `consume()` and on in-buffer `seek()` (keeping `cachedLT1` intact on no-op `seek(p)`), and cleared on `setTokenSource()` or when `consume()` cannot advance. `cachedLTMinus1` eliminates repeated backward channel scans from `Parser.pushNewRecursionContext` and `unrollRecursionContexts`.
* **Fused `CommonTokenStream` operations:** When `getClass() == CommonTokenStream.class && tokens == fastTokens`, `consume()`, `LT(k > 1)` (`ltForwardFast`), and cursor-safe `nextOnChannel(int)` operate directly on `TokenList` and pull unbuffered frontier tokens via `fetchNextOnChannel` without intermediate `lazyInit` / `sync` frames.
* **MDO profile isolation and inline-shape preservation:** `BufferedTokenStream.LA(int)`, `BufferedTokenStream.LT(int)`, and `CommonTokenStream.LT(int)` stay below HotSpot C2's 35-byte `MaxInlineSize` on the `k == 1` hit path (`cachedLT1`), splitting rare `k == 1` cache misses (`laOneSlow`, `ltOneSlow`) from `k != 1` lookahead (`laSlow`, `ltSlow`, `ltCommonSlow`).
* **`CommonTokenFactory`:** Uses the 7-argument `CommonToken` constructor (passing start line and column directly) rather than querying `TokenSource.getLine()` / `getCharPositionInLine()` after matching.

---

### Parser Runtime, Parse Trees, and Error Handling

* **24-Byte Inline `SmallChildList` (`ParserRuleContext.children`):** Replaces `ArrayList<ParseTree>` (`24 B` header + `32 B` `Object[4]` = `56 B` minimum per context node) with package-private `SmallChildList` (`implements List<ParseTree>, RandomAccess`):
  * Fits in **24 bytes** under 64-bit CompressedOops (`int sizeAndMod`, `ParseTree first`, `Object secondOrTail`), storing 1-child and 2-child rule contexts **completely inline with zero backing array allocation** (eliminating >65% of child-array allocations on typical Groovy ASTs) and promoting lazily to a `ParseTree[]` tail array starting at size 3.
  * Bit-packs a 24-bit element count (`0..16,777,215`) and an 8-bit structural `modCount` into `sizeAndMod` (`MOD_AND_SIZE_INC = (1 << 24) + 1`), providing full fail-fast `ConcurrentModificationException` semantics on `Iterator`, `ListIterator`, and `SubList` with zero object-size inflation.
  * Exposed exclusively through the existing `public List<ParseTree> children` field on `ParserRuleContext`; custom `List` subclasses remain 100% supported via `instanceof SmallChildList` fast-path guards.
* **`Parser` and `ParserDiagnostics`:** `Parser` hosts the `protected final` generated-parser hooks (`<= 35 B` `MaxInlineSize` on hot single-step helpers) and outlined cold helpers (`_syncSlow`, `_reportMatchSlow`, `_recoverInline`, `_consumeMatched`, `_consumeEOF`), fuses `consume(Token)` and `addChild` using `TerminalNodeImpl(Token, RuleNode)`, caches `errorSyncEnabled`, `reportMatchRequired`, `errorRecoveryMode`, and `lastConsumed` (so `exitRule()` avoids backward `LT(-1)` scans), and offers `setTrimParseTree(boolean)` (`TrimToSizeListener`). Cold diagnostic, expected-token, and tracing utilities live in package-private `ParserDiagnostics`.
* **`ANTLRErrorStrategy` and `DefaultErrorStrategy`:** `ANTLRErrorStrategy` adds two Java 8 default methods—`isSyncRequired()` (default `true`; `BailErrorStrategy` returns `false`) and `isReportMatchRequired()` (default `true`; `DefaultErrorStrategy` returns `false`)—allowing generated parsers to skip virtual `sync` and `reportMatch` calls on the common success path via `Parser`'s cached flags. `DefaultErrorStrategy` also provides package-private non-mutating `tryFastSync(Parser, int)` to support deferred-context prediction safely.
* **Lock-free `Recognizer` error listeners:** Replaces `synchronized (this)` listener mutation with a copy-on-write `ANTLRErrorListener<?>[]` updated via `AtomicReferenceFieldUpdater`, starting on a shared default array so constructing a recognizer or calling `removeErrorListeners()` allocates nothing and acquires no locks.
* **Metadata unpacking helpers:** `Utils.unpackNames(String)` and `VocabularyImpl.buildTokenNames(Vocabulary, int)` allow generated recognizers to unpack compact `\u0000`-delimited rule, literal, and symbolic name tables cleanly without emitting hundreds of lines of static initializer boilerplate.

---

### Internal Primitive Collections (HPPC) and API Encapsulation

**Reason for exclusion:** Additional dependency (mitigated by shading and strict API encapsulation)

Hot ATN and prediction data structures use HPPC (`com.carrotsearch:hppc:0.9.1`, the last HPPC release targeting Java 8 bytecode) to avoid boxed keys and `HashMap.Node` allocations. **HPPC types never appear in any `public` or `protected` class, field, method, constructor, generic parameter, synthetic bridge, or annotation signature.**

| Subsystem | Internal Storage (never `public`/`protected`) | Exposed API Boundary | Role |
| --- | --- | --- | --- |
| `ATNConfigSet` merge index | `ClearableLongObjectHashMap` extends HPPC `LongObjectHashMap` | `Set<ATNConfig>` | Packed `(state, alt)` → `ATNConfig`; single-hash `indexOf` / `indexGet` / `indexInsert`; O(1) empty and O(k) sparse `clear()` |
| `ParserATNSimulator` precedence filter | `ClearableIntObjectHashMap` extends HPPC `IntObjectHashMap` (private field) | Not in any method signature | State number → alt-1 `PredictionContext`; lazily retained; O(1) empty and O(k) sparse `clear()` |
| `ConflictDetector` duplicate fallback | `ClearableLongObjectHashMap` (local on read-only / duplicate-entry path) | Not in any method signature | Packed `(slot, alt)` → joined `PredictionContext` |
| `EpsilonClosure` busy set | Package-private `OpenAddressedHashSet` **composes** HPPC `ObjectHashSet` | `Set<ATNConfig>` | Right-recursion / `EOF*` guards; no `HashMap.Node`; O(1) empty and O(k) sparse `clear()` |
| `SemanticContext` large merges (`> 16` ops) | Local HPPC `ObjectHashSet` in `AND` / `OR` deduplication | `SemanticContext` | Deduplicates large operand merges without `HashSet` node overhead |

Cold paths (such as ATN deserialization) retain standard JDK collections. At package time, `maven-shade-plugin` minimizes and relocates HPPC exclusively into `org.antlr.v4.runtime.shaded.com.carrotsearch.hppc` and publishes a dependency-reduced POM with zero transitive HPPC dependency, ensuring the runtime is self-contained and cannot clash with a consumer's own HPPC version. Both `TestHppcApiBoundary` (reflective scan of all `public`/`protected` signatures in `runtime/Java`) and Maven's `verify-shaded-hppc` build gate enforce zero HPPC leakage.

---

## Tool Static Analysis and Java Code Generation

**Reason for exclusion:** Implementation complexity (target-specific; all new Java codegen optimizations are opt-in via `Target` boolean flags defaulting to `false` and enabled only in `JavaTarget`)

The ANTLR 4 tool (`tool/src/...` and `tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`) includes static-analysis and Java target code-generation optimizations that shrink generated recognizer source & bytecode and align hot rule methods with HotSpot C2 inlining thresholds without altering parse semantics.

| Pattern / Subsystem | Reference / Prior Codegen | Optimized Fork Codegen | Engineering Benefit |
| --- | --- | --- | --- |
| LL(\*) adaptive decisions & sync | `setState(s); _errHandler.sync(this);` + `getInterpreter().adaptivePredict(_input, d, _ctx)` | Inherited `protected final` `_sync()`, `_sync(int)`, `_adaptivePredict(int)`, and fused `_syncPredict(int, int)` (`<= 35 B`) | Monomorphic hooks strictly `<= 35 B` (`MaxInlineSize`); skips virtual `sync` via cached `errorSyncEnabled`; eliminates per-parser boilerplate |
| Fused state + token / set / wildcard matching | Separate `setState(s);` + `match(...)` / inline set check | Inherited `protected final` `_match(s, T)` (11 B), `_matchEOF(s)`, `_matchSet2(s, t1, t2)`, `_matchSetMask(s, shift, mask)`, `_matchWildcard(s)`, `_lt1(s)` (opt-in via `Target.supportsFusedStateMatch()`) | Eliminates hundreds of duplicate `setState` call sites and shrinks large rule methods below HotSpot C2's 325-byte `FreqInlineSize` |
| Compact rule entry | `XContext _localctx = new XContext(...); enterRule(...); enterOuterAlt(_localctx, 1);` | Inherited `protected final _enter(...)` (9 B) / `_enter1(...)` (15 B) (opt-in via `Target.supportsCompactRuleEntry()`) | Eliminates repetitive entry & single-alt boilerplate across every parser rule |
| Single-token `?` and `*` blocks | Inline `setState` / `_sync` / `if` or `while` / `_match` per site | Inherited `protected final _matchOpt(...)` / `_matchOptPredict(...)` (opt-in via `Target.supportsCompactSingleTokenOpt()`) and `_matchStar(...)` / `_matchStarPredict(...)` (`Target.supportsCompactSingleTokenStarLoop()`); automatically falls back to standard `expr`/`loopExpr` if a `CodeGeneratorExtension` adds a label or preamble/iteration op | Removes repetitive single-token loop & optional boilerplate and keeps hot rules compact for C2 inlining |
| Star/plus loop exit test | `while (_alt!=2 && _alt!=org.antlr.v4.runtime.atn.ATN.INVALID_ALT_NUMBER)` | `while (_alt==continueAlt)` | Single comparison per iteration; immune to `ATN` token-name shadowing |
| Compact LL(1) multi-alt tests | Sparse `switch (_input.LA(1))` or verbose `==` chains | Compact `if` / 64-bit bitmask test chains for 1–3 alternatives (`LL1AltBlock`, opt-in via `Target.supportsCompactLL1AltTests()`) | Replaces bloated sparse `lookupswitch` tables when 1–2 tiny alts (`<= 3` cases) or 1–3 sparse alts (`>= 6` cases) fit cleanly in `<= 4` words/arm (`<= 6` total) |
| Deferred context allocation (Tier 2a / 2b / 2c) | Allocate base `RuleContext` then `copyFrom()` into `AltContext` | Direct `AltContext` allocation (Tier 2a), LL(1) deferred entry via `_enterDeferred(...)` (Tier 2b), and LL(\*) `AltBlock` / left-recursive primary deferred entry via `_syncPredictDeferred(decState, decision)` (33 B) + `_enterDeferredAlt` / `_enterRecAlt` (Tier 2c, opt-in via `Target.supportsDeferredAltBlockContext()`) | Eliminates wasted base-context allocations and `copyFrom()` on warm SLL/LL(1) paths while falling back cleanly (`_dalt == 0`) to authentic rule-context allocation whenever cold DFA build, semantic predicates, full-context resolution, or error listeners are involved |
| Compact metadata tables & exact UTF-8 ATN segments | Verbose multi-hundred-line `makeRuleNames()` / `makeLiteralNames()` / `makeSymbolicNames()` / `tokenNames` static blocks and conservative 21,845-char ATN segments | Line-wrapped `\u0000`-delimited `Utils.unpackNames(...)` + `VocabularyImpl.buildTokenNames(...)` (`Target.supportsCompactMetadataTables()`) and exact Modified-UTF-8 65,535-byte ATN segmentation wrapped at 120 chars (`Target.supportsExactUtf8ATNSegments()`) | Shrinks generated parser/lexer source lines and `.class` `<clinit>` bytecode while preserving readability and JVM `CONSTANT_Utf8` limits |
| Compact context classes & redundant brace elision | Multi-line boilerplate getters/constructors and redundant `{ ... }` around local-free switch/branch bodies | Concise context getters/constructors (`Target.supportsCompactContextClasses()`) and provably local-free brace elision (`Target.supportsCompactAltBlocks()`) | Substantially reduces generated parser source LOC (~40% on Groovy) without sacrificing readability or IDE navigation |
| Flat `action()` / `sempred()` dispatch | Two-level switch (`ruleIndex` → per-rule helper → `actionIndex`/`predIndex`) | Flat O(1) `tableswitch` directly on `actionIndex` / `predIndex` (opt-in via `Target.supportsFlatActionAndSempredDispatch()`), using exhaustive `ActionChunk` analysis in `OutputModelController` and zero-alloc JLS §3.3 `JavaIdentifierScanner`; `_localctx`-dependent parser predicates outline to typed helpers | Eliminates the second dispatch hop and helper overhead on lexer/parser actions and predicates without affecting non-Java targets |
| EBNF exit LL(1) recovery & Exact Unpredicated Shadowing (`AnalysisPipeline`) | Greedy `X*` / `X+` / `X?` and multi-alt `(A \| B)?` before a left-recursive or shadowed-predicate callee fell back to adaptive prediction | Delegates to `LL1Analyzer.LOOK(..., PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS)` (exact 3-regime `callDepth`: `== 0`, `> 0`, `< 0`) plus Exact Unpredicated Shadowing for context-independent predicates and multi-alt optional exit recovery | Eliminates a large share of adaptive prediction sites while keeping hoisted predicates 100% ALL(\*)-sound |
| Linear-time `.tokens` parser (`TokenVocabParser`) | Regex `Pattern` vulnerable to quadratic backtracking on malformed whitespace lines | Single-pass O(N) hand-written scanner validating `id`, `=`, digits, and trailing whitespace | Eliminates ReDoS risk and speeds up `.tokens` vocabulary loading |
| ATN initialization & imports | `deserialize(_serializedATN.toCharArray())` + unconditional `java.util.Iterator` | `deserialize(_serializedATN)` + omit unused `Iterator` import | Single buffer allocation on class init and cleaner generated Java sources |

---

## API Compatibility and Subclass Contracts

* **Public source and binary compatibility:** Generated recognizers preserve standard ANTLR 4 public APIs. Existing compiled parsers continue to function on newer `me.sunlan:antlr4-runtime` releases, though regeneration is recommended to take advantage of the Java code-generation improvements.
* **Reserved `Parser` hooks:** The `protected final` hooks on `Parser` (`_adaptivePredict`, `_sync`, `_syncPredict`, `_syncPredictDeferred`, `_match`, `_matchEOF`, `_matchWildcard`, `_lt1`, `_matchSet`, `_matchSet2`, `_matchSetMask`, `_matchSetEOF`, `_prec`, `_recover`, `_enter`, `_enter1`, `_enterDeferred`, `_enterDeferredAlt`, `_swapOuterAlt`, `_enterRecAlt`, `_enterRecDeferred`, `_unrollDeferredRec`, `_matchOpt`, `_matchOptPredict`, `_matchStar`, `_matchStarPredict`) are reserved for generated Java parsers and cannot be overridden by third-party subclasses. `Parser.consume(Token)` is `protected` for generated code and subclasses.
* **Error-strategy opt-in defaults:** `ANTLRErrorStrategy.isSyncRequired()` and `ANTLRErrorStrategy.isReportMatchRequired()` are Java 8 `default` methods returning `true`, so custom implementations of `ANTLRErrorStrategy` retain the historical always-invoke contract without code changes. Subclasses of `DefaultErrorStrategy` that override `reportMatch` or `inErrorRecoveryMode` to run logic on every successful match should override `isReportMatchRequired()` to return `true`; subclasses of `BailErrorStrategy` that override `sync` should override `isSyncRequired()` to return `true`.
* **`ParserATNSimulator` subclass SPI:** The protected recursive `closure(ATNConfig, ..., Set<ATNConfig>, ...)` entry point accepts any JDK `Set<ATNConfig>` (production code passes `EpsilonClosure`'s retained `OpenAddressedHashSet`). Overriding subclasses bypass `isBaseSimulator` fast paths automatically so every protected hook remains observable.
* **`LexerATNSimulator` subclass SPI:** `LexerATNSimulator.fastDfaEligibleClass()` defaults to `LexerATNSimulator.class`. Helper-only subclasses that override no `LexerATNSimulator` or `ATNSimulator` methods remain automatically eligible for `CodePointLexerRunner`; subclasses may also return their own class literal to opt in explicitly (without reflective inspection) or `null` to opt out.
* **Multi-target tool compatibility:** All 11 Java code-generation opt-in flags on `Target` (`supportsCompactSingleTokenStarLoop`, `supportsCompactLL1AltTests`, `supportsFlatActionAndSempredDispatch`, `supportsCompactMetadataTables`, `supportsCompactContextClasses`, `supportsDeferredAltBlockContext`, `supportsFusedStateMatch`, `supportsCompactSingleTokenOpt`, `supportsExactUtf8ATNSegments`, `supportsCompactAltBlocks`, `supportsCompactRuleEntry`) default to `false` and are enabled only in `JavaTarget`, preserving full compatibility with pluggable non-Java targets.
* **Encapsulation guarantees:** `Recognizer._stateNumber` stays `private`; `CodePointStringCharStream`, `CodePoint{8,16,32}BitCharStream`, `SmallChildList`, `ConcurrentContextInterner`, `ContextIdentityMap`, `StaticLL1Analyzer`, and their backing arrays stay package-private (zero mutable internal array exposure); and HPPC remains strictly confined to package-private runtime internals, never emitted into generated code, and enforced by `TestHppcApiBoundary` and Maven's `verify-shaded-hppc`.
