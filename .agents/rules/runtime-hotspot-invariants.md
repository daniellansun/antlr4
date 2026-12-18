---
trigger: glob
description: HotSpot C2 budgets, JOL 0.16 multi-mode object layouts, JMM ordering, and verified ANTLR 4 runtime soundness invariants.
globs:
  - "runtime/Java/src/**/*.java"
  - "runtime/Java/test/**/*.java"
---

# Runtime HotSpot C2, JOL & Soundness Invariants

## HotSpot C2 & Object Layout Guardrails
- Keep hot leaf methods `<= 35 B` (`MaxInlineSize`), mid-tier helpers `<= 325 B` (`FreqInlineSize`), and static hot loops `<= 6` register-argument slots (`j_rarg0..5`); verify compiled Java 8 bytecode with `javap -c -p` rather than estimating.
- Respect HotSpot `TypeProfileWidth = 2`: never add a 5th `CodePointCharStream` subclass or a 3rd/4th `EdgeMap` implementation, and preserve `DFAState.getTarget` (`29 B`), `DFAState.getLexerTarget` (`25 B`), and `HashEdgeMap.getSingleProbe` (`30 B`).
- Protect verified COOPS JOL ceilings on high-cardinality objects: `DFAState` (`80 B`), `IntervalSet` (`48 B`), `ParserRuleContext` (`40 B`, preserving its 4 B tail gap for 1-field `*Context` subclasses), `CommonToken` (`48 B`), `ATNConfig` (`24 B`), and `PredictionContext` subclasses (`24 B`).
- Never rely on declaring `long` padding fields *after* 4-byte/reference fields in the same class: HotSpot reorders wider fields first (causing `7/8` adjacent-shard 64 B cache-line overlap on `ConcurrentContextInterner$Shard`). Separate hot fields into a superclass and place trailing `long` padding (`>= 56 B` for 64 B lines) in the subclass; verify under BOTH COOPS and `-XX:-UseCompressedOops`.

## JMM Publication & Concurrency Ordering
- When returning reusable scratch buffers to a concurrent pool (`ThreadScratchPool`), `clearAndTrim()` MUST strictly happen-before CAS publication into the pool (never after publication).
- Keep plain pre-publication flag bytes on `DFAState` (e.g., `prePubFlags`) strictly immutable post-publication; synchronize cold RMW updates on shared volatile flag bytes (`staticLexerStartFlags`) while preserving unrelated bit masks.
- Publish canonical flyweight `DFAState` terminals through release-fenced storage (`AtomicReferenceArray` or volatile COW array), never insert them into `DFA.states`, forbid outgoing edges on them, and reset them inside `DFA.clear()`.

## Verified Runtime Soundness Traps
- **`DFAState.asciiEdges` dual empty sentinels:** Parser `DFAState`s initialize `asciiEdges = EMPTY_FAST_EDGES` (length `0`), whereas lexer states use `EMPTY_ASCII_EDGES` (length `128`). Shared accessors (`isEdgesEmpty()`, `getEdgeMap()`, `lookupEdge()`) MUST check BOTH sentinels (`ascii == EMPTY_FAST_EDGES || ascii == EMPTY_ASCII_EDGES`).
- **`TokenList` packed encoding:** `deltaChunk[off] == 0` is ALSO the valid first packed slot—never treat `delta == 0` as empty/unpackable; always check `tokChunk[off] != null` first in mixed chunks. Packed token types use `type + 1` encoding (`type = ((int) ((mA >>> 16) & 0xFFFFL)) - 1`, mapping `EOF = -1` to `0`). Lookahead helpers (`nextOnChannelIndexAndType`) must check `packed < 0L` before unpacking and never mutate `p`, `cachedLT1`, or `cachedLTMinus1`.
- **`IntervalSet.flatBounds` omits pure-ASCII intervals:** Populate BMP/page lookup structures from `intervals` (clamped to `[0..0xFFFF]`, or `flatBounds` plus `asciiLo`/`asciiHi` for page 0), never from `flatBounds` alone.
- **`OpenTableBase` resize timing:** Always check `if (assigned >= resizeAt)` **before** writing an entry (never post-insert `assigned++ >= resizeAt`), guaranteeing at least one empty sentinel slot survives `OutOfMemoryError` at `MAX_CAPACITY`.
- **ATN v3 zero-`\u0000` range:** Legacy ATN v3 safe capacity is `0..65,533` (`0xFFFD`), NOT `65,535`, because the `+2` shift wraps `0xFFFE` to `\u0000`.
- **Mutable `ProxyErrorListener` delegates:** `ProxyErrorListener` retains the caller's `Collection` without copying; never cache a negative `ClassValue` mask on `ProxyParserErrorListener.class`—inspect `Parser`'s flat listener snapshot array directly and conservatively treat user-supplied `ProxyParserErrorListener` instances as reporting-enabled.
- **`ParseTreeWalker` & `Trees` contracts:** Always test `instanceof ErrorNode` strictly *before* `instanceof TerminalNode` (`ErrorNodeImpl extends TerminalNodeImpl`); invoke `exitRule` cleanly even when `getChild(0) == null`; keep `parseTwoStage` Stage 1 restricted to top-level parses (`_ctx == null`) and document that SLL→LL equivalence requires `EOF`-terminated entry rules without side-effectful/context-dependent predicates.
- **ALL(\*) tail calls & callee predicates:** Skip full-context/shadow DFA frames only when `optimize_tail_calls && transition.tailCall && transition.optimizedTailCall`, and abort/seek back to `execTransientFullContextLL` on any cap overflow or unexpanded edge; remember that context-dependent callee predicates at `depth != 0` are dropped in both SLL and full-context LL.
- **Channel-aware lexer fast-skip:** Require `keepChannel >= 0` (disabling hidden-channel fast-skip when `keepChannel == -1`) and `recog.isDefaultChannelEligible()` in both leading hidden pre-scanners and in-place hidden-skip loops.
- **BFS `EpsilonClosure` & `FreshReturnTracker` depth independence:** Never traverse pre-existing `PredictionContext` DAGs inside per-closure cycle checks (turns deep nesting into `O(D^2)` work and risks `StackOverflowError`). Keep `FreshReturnTracker` strictly iterative and wave-bounded (`EMPTY_FRESH = 0` as the existential `union` monoid identity), and bypass return-cycle tracking via `ATNStaticSummary.hasZeroTokenRuleCycle` only when `direct && !treatEofAsEpsilon && summary != null && !summary.hasZeroTokenRuleCycle`.
- **Static ATN certificates gating `EpsilonClosure` (`optimizedTransitions` parity):** `StaticLL1Analyzer.walkFresh` reads unoptimized `transition(i)`, whereas `EpsilonClosure` traverses `getOptimizedTransition(i)`. Any static certificate gating `EpsilonClosure` (such as `hasZeroTokenRuleCycle`) MUST close its nullability/reachability fixed point over `getOptimizedTransition(i)` and fall back conservatively when any `RuleStopState` in `states[]` carries a `RuleTransition` or any target/follow state is null or detached.
- **Virtual `ParserATNSimulator` closure ownership & recursive `PredictionContext.join`:** On `!sim.isBaseSimulator`, `EpsilonClosure.runWaves` calls back into `sim.closure(...)` → `sim.epsilonClosure().closeOne(...)`; never invoke `close()` on a detached `new EpsilonClosure(sim)` for a virtual/overriding simulator (desynchronizes `nestedSameSession`/`curBfsWave`/`visited`/`returnTracker` and can loop infinitely). In deep-nesting tests, note that `PredictionContext.join` is recursive on matching return states across `ArrayPredictionContext` levels—use distinct outer caller return states when building deep pre-existing DAG fixtures.
