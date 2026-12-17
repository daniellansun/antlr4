# Review of the Unified Comparative Optimization Plan and Roadmap

**Document under review:** `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md` (commit `bd8dc292d`, 1051 lines)
**Baseline tree:** `opt` at `bd8dc292d`, parent `ce8c34ff3` (*release 4.13.2.23*). The roadmap is the only change in that commit.
**Review date:** 2026-12-17

This review was prepared as a joint pass by five specialist examinations of the same tree: ALL(\*) prediction, lexers and token streams, open-addressed tables and HotSpot layout, code generation and security, and internal consistency, provenance, and licensing. Claims below were checked against the source files and line numbers cited. Bytecode lengths named as confirmed were read from `runtime/Java/target/classes` on this tree. `Shard` field offsets were probed on JDK 8 and JDK 17. A full JOL 0.16 pass was not re-run. The JavaCC, fastutil, CongoCC, and Coco/R trees named in the preamble were not checked out.

---

## 1. Verdict

Do not adopt this file as the implementation specification for `4.13.2.23`.

It is a serious, source-anchored defect census and a candidate backlog. The §10.2 line counts match `wc -l`. The proposal matrix is 63 work items and 64 IDs, because `S2` and `L2` share one row. The rejection registry is 68 contiguous IDs (`RJ1`–`RJ12`, `RA1`–`RA14`, `RF1`–`RF15`, `RC1`–`RC15`, `RK1`–`RK12`), and none of those IDs is also proposed work. Several defects it names are present in the code: the default context-sensitivity check, the stale epsilon-cycle test, four tool bugs around `accessLevel`, `catch`/`finally`, `error(169)`, and the `@leftfactor` return edge, the walker exit on a null first child, a weak `mix64`, an overflowing capacity loop in `MsllStepMergeTable`, and MD5 plus `ObjectInputStream` in the Maven plugin.

It is not yet a specification an implementer can follow. The preamble calls the file an authoritative, independently peer-reviewed blueprint. Four of the five studies are not in the repository, and a second file in this directory still calls itself the implementation spec. Headline speedups do not match the baselines printed beside them. Default-on edits to the lexer, the LL conflict path, closure, and the walker sit under a SHA-256 gate that hashes only token streams and parse trees. `A4`, `A7`, `D2`, `D3`, `D4`, `D6`, `P2`, `T1`, and `T2` are specified in a form that can change observable behavior while the text calls them zero-breakage, bit-identical, or side-effect safe. “FIPS-140 compliance” and “100% behavioral compatibility” are not claims this design can support.

Use the file as a backlog. Rewrite the items in §5 before scheduling them. The narrow repairs in §8 can land on their own, each with the test named there.

---

## 2. What the roadmap gets right

These points were confirmed in the tree. They should survive a rewrite.

**The file-size watchlist is exact.** `ParserATNSimulator.java` is 3654 lines, `Parser.java` 1718, `LexerATNSimulator.java` 1669, `ATNDeserializer.java` 1486, `ATNConfigSet.java` 1305, `DFAState.java` 1044, `ATN.java` 985, `Tool.java` 972, `StaticLL1Analyzer.java` 968, `EpsilonClosure.java` 952, `IntervalSet.java` 914, `ParserInterpreter.java` 903, `SmallChildList.java` 881, `JavaOutputModelOptimizer.java` 873, `LexerATNFactory.java` 861, `ATNStaticSummary.java` 859, `CodePointLexerRunner.java` 750. `SmallChildList` lives in `org.antlr.v4.runtime`, not under `tree`. `ParseTreeWalker.java` is 106 lines and is already an explicit stack walk (`ArrayDeque` plus `IntegerStack` at lines 27–81). The comment at line 20 still says “recursively.”

**Lexer bytecode matches the citations that were re-read.** `CodePointLexerRunner.execString` is 769 bytes (lines 464–609). `execBuffered` is 566 bytes (lines 619–732). `ParserATNSimulator.execDFASllWarm` is 482 bytes. `DFAState.getLexerTarget` is 25 bytes. `DFAState.getActiveAsciiSelfLoopSnapshot` is 32 bytes.

**D1 is a real default-path bug.** `ReachComputation.needsContextSensitivityReport` (`ReachComputation.java:577–586`) returns true when the dispatch object’s class is neither `BaseErrorListener` nor `ConsoleErrorListener`. The default listener is `ConsoleErrorListener.INSTANCE` (`Recognizer.java:43–44`). `ConsoleErrorListener` implements `ANTLRErrorListener<Object>`, not `ParserErrorListener` (`ConsoleErrorListener.java:12`). `Parser.getErrorListenerDispatch` (`Parser.java:1617–1622`) therefore wraps it in `ProxyParserErrorListener`. That class fails the check, so `finishTransientFullContextAccept` (`ReachComputation.java:604–611`) clones a config set and allocates a `DFAState` in order to call a no-op report. An empty listener list returns `EMPTY_PARSER_ERROR_LISTENER`, a `BaseErrorListener`, and the check is false. “Always true” holds for a default parser, not for every parser.

**The epsilon-cycle test does not reach the threshold it names.** `EpsilonClosure.EPSILON_CYCLE_GUARD_THRESHOLD` is 64 (`EpsilonClosure.java:50`). `TestEpsilonClosureAndLeftRecursion.java:3306–3346` allocates `new BasicState[17]` and its comment still says `epsHops >= 16`. `FreshReturnTracker.recordNextWaveFresh` and `StampedConfigTable.putOrMergeFresh` (`FreshReturnTracker.java:115–116`, `461`) have no callers under `runtime/Java/src`.

**E2’s four tool defects are real in outline.** `accessLevel` is parsed (`Grammar.java:93`, `Recognizer.java:110`, `ListenerFile.java:82`, `VisitorFile.java:77`) and `doc/options.md` already says Java does not use it. `Java.stg` has no `accessLevel` attribute. `SemanticPipeline` runs `LeftRecursiveRuleTransformer` before `SymbolCollector`, and `LeftRecursiveRules.stg`’s `recRule` emits no `catch` or `finally`. `ErrorType.NONCONFORMING_LR_RULE` is commented out at `LeftRecursiveRuleTransformer.java:76–80`. The four tests at `TestLeftRecursionToolIssues.java:711–768` are `@Ignore`d, and they expect the rule name without the quotes that `ErrorType.java:959` actually prints. `ATNDeserializer.java:455–457` is `if (!returningFromLeftFactored && returningToLeftFactored) continue;`, which skips the stop-state return edge. `startState.leftFactored` is still read at line 344. Commit `ff752a47` is not in this clone. The TestRig sentences in the roadmap were not re-executed here.

**ASCII lexer edges are stored twice, and the self-loop mask omits newlines.** Every lexer `setTarget` writes `edges.put` and then `asciiEdges[symbol]` (`DFAState.java:808`, `847–853`). `getLexerTarget` reads only `asciiEdges`. `initStaticAsciiSelfLoop` clears `'\n'` and `'\r'` (`DFAState.java:725`). The inner self-loop in both runners loads the snapshot once per edge and then scans with plain loads (`CodePointLexerRunner.java:524–538`, `659–676`).

**`fromReader` splits a surrogate on a 4,096-char boundary.** `CharStreams.fromReader` reads 4,096 chars (`CharStreams.java:65`, `181–188`) and `CodePointBuffer.appendArray` flushes a trailing high surrogate as its own code unit (`CodePointBuffer.java:399–409`). `CharStreams.fromFile` goes through `fromStream`, a `CharsetDecoder`, and a `CodePointBuffer` that stores pure ASCII as bytes again.

**`mix64` does not avalanche the low 24 bits.** `OpenTableBase.mix64` (`OpenTableBase.java:48–51`) multiplies `(int) (key >>> 24)`, which is bits 24–55. Bits 0–23 appear only in `(int) key` and are xored. Bits 56–63 are only xored through `(int) (key >>> 48)`. Bits 48–55 are inside the multiplied word, so the roadmap’s sentence “bits 48..63 are never multiplied” is false for 48–55. `ClosureVisitedSet.packKey` (`ClosureVisitedSet.java:56–62`) puts `alt` in bits 0–23. Sequential alternatives therefore probe adjacent slots. The further claim that `mix64` equals `alt` whenever a packed slot is 0 holds only for `alt < 65536`.

**`capacityFor` rounds one power of two too high when the element count is a multiple of 3.** The non-half-load formula is `expected * 4 / 3 + 1` (`OpenTableBase.java:63`). For 12, 24, and 48 elements that `+ 1` pushes the next power of two (12 → minimum 17 → capacity 32, although 16 already holds 12 at a three-quarter load). Integer ceiling `(4 * expected + 2) / 3` fixes that boundary. Replacing the shift loop with `numberOfLeadingZeros` is optional.

**`MsllStepMergeTable`’s constructor can spin.** `while (cap < initialCapacity) cap <<= 1` (`MsllStepMergeTable.java:37–40`) overflows past `1 << 30` to `Integer.MIN_VALUE` and then to 0, and `0 << 1` stays 0.

**Packed tokens are 16 bytes, and `delta == 0` is a real slot.** `TokenList` stores `start << 32 | (type + 1) << 16 | channel` (`TokenList.java:150`). A zero delta is the first packed record in a chunk, not an empty marker.

**The Maven plugin is not thread-safe, and its incremental cache is a deserialization sink.** `Antlr4Mojo` does not set `threadSafe`. `getGrammarFiles` mutates the injected `excludes` list (`Antlr4Mojo.java:473`). `DOTGenerator.stlib` is a public static `STGroup` (`DOTGenerator.java:52`). `GrammarDependencies` writes and reads `dependencies.ser` with `ObjectOutputStream` / `ObjectInputStream` (`GrammarDependencies.java:75`, `284–290`). The digest is MD5 (`MojoUtils.java:29`).

**A few hard constraints in the roadmap are the right ones.** `E1` leaves `DefaultErrorStrategy` message text frozen and puts richer expected-token text on `ResilientErrorStrategy`. `D6` refuses a fourth `PredictionMode`. `RA13` refuses to make `walkTransient` the default walk. `A1` refuses to delete HPPC until a five-site microbenchmark shows no regression. New `Target.supports*` flags are specified to default to false. Coco/R’s GPL-2.0-or-later runtime exception is correctly described as covering generated parsers, not the generator sources.

**HPPC arithmetic is consistent once gross and net are separated.** Shaded HPPC is 80 classes and 109.27 KiB. The replacement is described as 3 classes and about 4.6 KiB. Net is −77 classes and −104.7 KiB, and 836.44 − 104.7 ≈ 731.7. The label around that jar is not consistent: the audit names `antlr4-runtime-4.13.2.22.jar` built from `ebb86d0`, while the scorecard calls the same 836.44 KiB “`4.13.2.23` today.” The runtime POM on this tree is `4.13.2.23`.

---

## 3. Authority and provenance

The preamble says this is the authoritative blueprint, unifying five studies that were each independently peer-reviewed. The repository supports one of those five.

| Study named in the preamble | In this repository |
| :--- | :--- |
| Three-way ANTLR 4 comparison | `doc/antlr4-three-way-comparison.md` (542 lines). It is a benchmark report. It does not say a panel peer-reviewed it. |
| JavaCC / JJTree | A URL and a short hash `6374549`. No local study. |
| fastutil 8.5.19 | A URL and a short hash `e70f36a`. No local study. |
| CongoCC | One full hash in the roadmap. No local study. |
| Coco/R-Java | One full hash in the roadmap. No local study. |

Line-precise claims about `HashCommon.java`, `OpenHashMap.drv`, `Lexer.java.ctl`, and `Parser.frame` cannot be checked from this checkout. “Unanimously passed 3-referee independent peer review” has no referee record in the tree.

`doc/opt-plans/optimization-plan-34f440ee.md` is also in this directory and calls itself the implementation spec for commit `34f440ee`. That commit is not an ancestor of `opt`. The roadmap never names it. On this branch the runtime baseline is `ce8c34ff3`. This review judges the roadmap against that tree. Two documents that both claim to be the spec, one of them for a commit outside the history, will cause the next implementer to apply the wrong constraints or to apply none.

The following prediction rules are still the right engineering on `opt`, whether or not that other file is binding:

- A full-context accept must not be written into a shared LL(1) cell that SLL later trusts.
- Skipping a predicate edge inside a static analyzer is not evidence that the predicate is absent.
- `DefaultErrorStrategy` deletion, FOLLOW union, and listener text stay stable in any package that claims the default strategy is frozen. `E1` already says this. `E3b` must keep saying it.
- `ActionSplitter` remains the only writer of `isCtxDependent`. The roadmap does not reopen that bug. Keep it that way.

The corpus the roadmap says it is summarizing does not match the study it cites. The roadmap says 17,689 files and 181.37 MiB. `doc/antlr4-three-way-comparison.md` says 17,690 files and 181.46 MiB. Gate 1 repeats 17,689.

---

## 4. Already landed, or already narrower than the prose

Scheduling these as new P0 work will churn correct code.

**`ParseTreeWalker` is already iterative.** `W1` diagnoses an `ArrayDeque` walk and then proposes to put depth-64 recursion back in front of it. The stack-overflow problem belongs to upstream’s recursive walker. The cost on this tree, if the scenario-6 gap is real, is the deque, the `instanceof` chain, and `getChild` past the end. A null child 0 is a real unmatched-`exitRule` bug (`ParseTreeWalker.java:42–50`). A later null sibling already pops and exits. The fix is a null guard that still calls `exitRule`. It is not a new walker.

**The self-loop scan already keeps the snapshot in locals.** `getActiveAsciiSelfLoopSnapshot` runs when `t > '\r'` (`CodePointLexerRunner.java:524`). The inner loop does not reload it. Identifier, comment, and string bodies that stay on one self-loop edge already avoid a per-character volatile load. `'\n'` is not greater than `'\r'`, so a newline does not take that load at all. The sentence “2 volatile loads + 2 `asciiEdges` lookups per newline” does not match this control flow. One `getLexerTarget('\n')` handles the newline. The following character pays the normal edge cost.

**`FLAG_STATIC_ACYCLIC` misses the states `L1a` is aimed at.** The flag is set only for `ACCEPT_TERMINAL`, or when `computeStaticAsciiSelfLoop` finishes with no bailout and an empty mask. Acyclic keyword prefixes return null earlier, before any mask exists (`LexerATNSimulator.java:1294–1296`, `if (totalTrans == 0 || !anyLoopCandidate) return null`). Implemented as written, those prefixes still take the volatile load. The “~90% of lexer chars” figure is not computed in this tree.

**Several FA2 overflows are already guarded.** `IntegerList.MAX_ARRAY_SIZE` is `Integer.MAX_VALUE - 8` (`IntegerList.java:21`). `EMPTY_DATA` exists (line 18). `trimToSize()` exists (line 172). `ensureCapacity` rejects a negative size and saturates at `MAX_ARRAY_SIZE` (lines 291–312). Growth is still `* 2`, not `* 3 / 2`. A `public final trim(int)` is not `trimToSize()`. `FreshReturnTracker.nextArenaCapacity` already throws when a shift becomes non-positive (`FreshReturnTracker.java:63–68`). `ATNConfigSet.growElements` is already `oldCap + (oldCap >> 1) + 1`, and the following line repairs a negative wrap (`ATNConfigSet.java:518–526`). Shipping those three as latent overflow bugs produces a no-op or a behavior change dressed up as a fix.

What remains is narrower. `UnbufferedCharStream.add` and `UnbufferedTokenStream` still do an unguarded `length * 2` past `1 << 30`, which becomes a negative `Arrays.copyOf`. `CodePointBuffer`’s 32-bit `remaining + toAppend` adds (`CodePointBuffer.java:417–450`) can wrap and then ask for a smaller buffer or a negative length. `roundUpToNextPowerOfTwo` returns `Integer.MAX_VALUE` once the needed size exceeds `1 << 30` (`CodePointBuffer.java:184–192`), and `ByteBuffer.allocate` will refuse that. `Utils.readFile` truncates `f.length()` to `int`. These are cold, huge-input failures. They are not a reason to rewrite `IntegerList`.

**`OpenAddressedHashSet.clear` already returns when `assigned == 0 && !hasNull`** (`OpenAddressedHashSet.java:178–183`). The remaining gap is the case `assigned == 0 && hasNull`: only the null key was inserted, and the method still falls into a dense clear. That is a one-line guard, not a P0 redesign.

---

## 5. Blockers

These items must be rewritten before anyone codes them. A green Gate 1 on JDK and Groovy sources would not make them safe.

### 5.1 `D2` — shadow full-context DFA on the default LL path

`PredictionMode.LL` is the out-of-the-box mode. `D2` turns on when that mode is selected and the usual simulator flags hold, and it is invisible to `dumpDFA()`. The section’s own label is “Projected Payoff”: 4,709.5 ms down to about 1,100–1,400 ms. Phase 2 repeats “~3.5×” and “~6×–8× versus `org.antlr`” with the word “projected” removed.

4,709.5 / 1,400 is 3.36×. 4,709.5 / 1,100 is 4.28×. “~3.5×” fits the slow end of that band only. This file’s own pooled `org.antlr` Scenario 4 time is the 2.32× comparison (about 10,936 ms). 1,100–1,400 ms against that baseline is about 7.8×–9.9×, not 6×–8×. The 6×–8× band fits a warmed single-JVM opponent that this file never places next to the claim.

The architecture is not a memo of the routine it would replace. With `enable_global_context_dfa` false, an SLL conflict rewinds and calls `execTransientFullContextLL`. That path builds one context with `buildFullContextInitial` (`ParserATNSimulator.java:2472–2476`, `2643–2686`), which pushes every return state. It does not call `skipTailCalls`. The `skipTailCalls` loops at lines 2481 and 2605 belong to the global-context DFA, which this path does not run. Closure strips a different bit, `optimizedTailCall`, and only when `tail_call_preserves_sll` allows it (`EpsilonClosure.java:633–634`). `identifyTailCalls` assigns `tailCall` and `optimizedTailCall` with two searches (`ATNDeserializer.java:1298–1299`). A shadow walk that “expands one non-tail frame via `skipTailCalls`” drops frames the transient simulator still closes over, and it drops them by the wrong bit. Left-recursive precedence decisions are where that extra follow frame changes the alternative.

The cap is not specified as a fallthrough. The text never says that hitting 256 or 4,096 states, or failing to consume the whole outer stack, discards the partial walk and calls `execTransientFullContextLL`. An accept from a truncated stack is a shallower answer than `adaptivePredict` would return. “Never cache `ERROR`” does not cover that. The activation gate requires `!enable_global_context_dfa`, and a later bullet also runs the walker when the flag is true, on `dfa.s0full`. Those are different machines.

`execATN` already refuses to learn an LL(1) byte from a full-context or dipped accept (`ParserATNSimulator.java:2000–2015`: `!useContext`, index still at the decision, `!getDipsIntoOuterContext()`). A shadow result must not be fed through `learnLl1Alt` or `cachePrecedenceAlt`. A cursorless walk specified only in terms of `CommonTokenStream.nextOnChannelIndexAndType` disagrees with `UnbufferedTokenStream`, which has no such cursor. `execDFASllWarm` already bails off non-`CommonTokenStream` inputs.

Contexts built in a thread-local cache and then published into a shared `ConcurrentHashMap<DFAState, DFAState>` need structural equality. Hiding the structure from `dumpDFA()` makes `DFA.clear`, `DFA.states`, and the machine that actually predicted three different objects.

Do not add a second predictor. A memo, if one is still wanted, has to replay one full `buildFullContextInitial` context with the same tail frames, the same outermost bit, and the same precedence filter, and any cap, predicate, non-`CommonTokenStream`, or incomplete walk must `seek` back and call `execTransientFullContextLL`. Do not set `s0full` from that memo. Label the 3.5× figure as a hypothesis. It has no hit-rate evidence in the file.

### 5.2 `D4` — one flyweight accept state for many config sets

`execATN` returns as soon as an unconflicted accept is usable (`ParserATNSimulator.java:2077–2086`). Outgoing edges of that state are not walked on that path. A shared terminal object keyed by `(alt, dipsIntoOuterContext)` can therefore be prediction-equivalent **for that return**, provided no later path computes a reach set from the flyweight’s configs.

`DFAState.equals` and `hashCode` include `configs` (`DFAState.java:996`, `1024`). `setAcceptState` still walks `configs` when `size() > 0` (`DFAState.java:430–433`). An empty canonical config set that compares equal for every state with the same alt will collapse two DFA states that are not the same reach set, the moment any code inserts the flyweight into `DFA.states` or computes an edge from it. The roadmap says `optimize_accept_states` defaults to true. That is a default-on change to DFA identity, `dumpDFA()`, and any reader of `configs`.

There is no `requiresFullContext` field on this tree. The signals that exist are `dipsIntoOuterContext`, `conflictInfo` / `isExactConflict`, `hasSemanticContext`, the `PredictionContext` inside each `ATNConfig`, `DFAState.predicates`, and `contextSymbolBits`. `ATNConfigSet.equals` does not look at `dipsIntoOuterContext`, `hasSemanticContext`, or `uniqueAlt` (`ATNConfigSet.java:1068–1102`). Empty sets already hash alike, because the element loop does not run. Special-casing empty sets in `equals` / `hashCode`, keyed only by `(alt, dips)`, collides states that differ in `outermostConfigSet`, predicates, or prediction context.

`AcceptStateInfo` is already interned for small alternatives (`ParserATNSimulator.java:3504–3516`). That is the flyweight that does not break `DFAState.equals`. Replacing `configs` is the step that breaks it.

The spec has to say all of the following, or `D4` stays blocked: do not replace the `ATNConfigSet`; do not special-case empty sets in `equals` or `hashCode`; no routine adds an outgoing edge from a shared terminal; `DFA.clear()` drops any canonical table in the same breath as `nextStateNumber`; `learnLl1Alt` keeps the dipped-context guard. “35–55% fewer objects” and “108.51 → 65–75 MiB” are estimates. A 25% cut of 108.51 MiB leaves 81 MiB, not 75. The −25% to −40% range and the 65–75 MiB range are not the same cut. The “−65% versus `org.antlr`” sentence compares the 75 MiB end with 213.56 MiB and does not describe the cut against today’s 108.51 MiB.

### 5.3 `D3` — copying `firstOver` onto `firstUnder`

For a rule that truly cannot reach an `AbstractPredicateTransition`, including through rule calls, the predicate-sensitive and predicate-blind FIRST sets should already match. Assigning `firstUnder[r] = firstOver[r]` is then a cache. If the fixed-point misses a callee, a precedence predicate, or a predicate behind an action, the assignment certifies an alternative the predicate would have killed. That is an LL(1) under-approximation bug, and it is default-on. Item 4 of `D3` is the one that says “bit-identical to `walkFresh`.” Item 3 does not. `skipTailCalls` inside `buildFullContextInitial` is also default when tail-call optimization is on, and it can change full-context prediction.

A positive LL(1) byte is consulted by `tryLL1Prediction` / `adaptivePredict` and skips both the SLL DFA and the LL failover (`ParserATNSimulator.java:1062–1064`, `1211–1214`). Widening `firstUnder` can mint that byte. A call graph of `RuleTransition`s is the wrong graph: a predicate on an epsilon edge inside the rule never appears as a call. Precedence predicates are `AbstractPredicateTransition`s, and left-recursive expression rules are full of them. The intersection already at `StaticLL1Analyzer.java:287` exists so a callee predicate does not become a positive byte. Item 3 can undo it.

Item 1 is not a cold 0.00% edit either. `buildFullContextInitial` is the context used by the default full-context path. It records every return state. Adding `skipTailCalls` there changes the `PredictionContext` of every warm LL conflict, including Scenario 4. The `skipTailCalls` sites the roadmap cites as precedent (`1714`, `2481`, `2605`) belong to the global-context DFA walk, which that path does not execute. The two tail bits are not interchangeable. Leave `buildFullContextInitial` alone unless an oracle shows the same alternative as today’s transient closure on precedence decisions, with `tail_call_preserves_sll` both ways, on inputs where `tailCall != optimizedTailCall`.

Item 2, seeding `publishStaticLl1Seeds` before the first `learnLl1Alt`, inverts today’s writer. The publish is at the exit, including on the full-context early return (`ParserATNSimulator.java:1295`, `1324`, `1347–1350`). `learnLl1Alt` will not overwrite a non-zero slot (`ATN.java:721–744`). Seeding first lets the static byte win when it disagrees with the SLL k=1 alternative the first walk would have learned. Keep the exit publishes. An earlier publish is acceptable only as a duplicate under the same `canUseFastLl1()` condition the exit already checks.

Ship item 3 only behind a test that the LL(1) bytes for Java and Groovy are unchanged, and only with a fixed-point that sees every predicate edge, not only rule calls. Do not list item 1 as cold-start work.

### 5.4 `D6` — `parseTwoStage` does not implement two-stage parsing

`D6` refuses a fourth `PredictionMode`, which is the right refusal. The helper it specifies instead does not perform the two-stage contract that already exists in `TestPerformance` and `BailErrorStrategy`.

That contract sets `PredictionMode.SLL`, installs `BailErrorStrategy`, and removes listeners. `BailErrorStrategy.recover` and `recoverInline` stamp `exception` up the context chain and throw `ParseCancellationException`. `sync` is empty, which is why generated parsers skip `sync` when `isSyncRequired` is false. Stage 2 runs only when that cancellation’s cause is a `RecognitionException`, seeks back, and restores LL. `PredictionMode.SLL`’s javadoc says a successful SLL parse is the LL tree (`PredictionMode.java:35–42`). The simulator does not implement that sentence. In SLL mode, `execDFASllWarm` returns `getPrediction()` for a conflict accept whose predicates are null (`ParserATNSimulator.java:1164–1169`). That prediction is the minimum conflicting alternative. A dangling-else conflict can therefore commit the SLL tree and never reach stage 2, because stage 2 runs only when stage 1 throws.

The helper text never sets `PredictionMode.SLL` or restores the previous mode. Without that switch, LL resolves the conflict inside `adaptivePredict` and stage 2 is dead. It says `reportError` is a no-op and `isSyncRequired` is false, and it does not say `recover` / `recoverInline` throw. `_recover` calls both (`Parser.java:737–740`). A strategy that returns from `recover` repairs the input and returns a tree. That is not two-stage. `resetStateWithoutSeek` is not defined against `_ctx`, the precedence stack, `matchedEOF`, `errorRecoveryMode`, or the half-built tree. A `Supplier` invoked on the live parser, which is the case `D6` cites in order to preserve `_recursionDepth`, calls `enterRule` into the caller’s `_ctx` unless stage 1 parses against an isolated context. Actions and stateful predicates run twice on retry. The roadmap says to document that. `RK6` then calls the helper side-effect safe. Those two sentences disagree.

Do not add `PredictionMode.SLL_THEN_LL`. Do not ship `parseTwoStage` until it switches to SLL, throws from `recover` and `recoverInline`, restores mode and context in `finally`, and documents that a stage-1 success is not a proof of the LL tree.

### 5.5 `A7` — a new UUID is not “v3” to any loader that exists

`ATNDeserializer.deserializeMutating` subtracts 2 from every character after index 0 **before** it checks the UUID (`ATNDeserializer.java:223–241`). An unknown UUID throws. `ATNSerializer` stores `(value + 2) & 0xFFFF` (`ATNSerializer.java:368–379`). Logical `0xFFFE` (65534) becomes 0. Logical 65535 becomes 1, which is also the encoding of logical −1. The roadmap’s safe interval “0..65,534” includes the value that wraps to NUL.

`RA1` correctly rejects switching the default to upstream ATN v4. An `ADDED_VARINT32_ENCODING` UUID is a third wire format. Old `me.sunlan` jars, `org.antlr`, and `tvl` will reject it after they have already rewritten the payload. Non-overflow grammars can stay on `ADDED_UNICODE_SMP` and keep today’s bytes. Overflow grammars are unloadable by every runtime that does not contain the new decoder. The matrix cell “100% v3 compat” is false for every grammar that actually overflows.

Rewrite `A7` to state that split in one paragraph. Until it does, do not implement it.

### 5.6 `A4` — `ParserRuleContext.EMPTY` is a behavior change

`ParserRuleContext.EMPTY` is a private mutable singleton (`ParserRuleContext.java:44`). `emptyContext()` returns that object (lines 84–86). `addAnyChild`, `copyFrom`, and `RuleContext.setParent` work on it today. Replacing it with an `EmptyParserRuleContext` whose mutators throw `UnsupportedOperationException` changes every current caller of `emptyContext()`. That contradicts “100% additive” and “zero-breakage.”

The rest of the bridge is largely new surface: `CharStreams` has no `fromPath` and no three-argument `fromStream`; `Parser` has `getTokenFactory` and `dumpDFA()` and does not have `getTokenStream`, `setTokenStream`, `setTokenFactory`, or `dumpDFA(PrintStream)`; `RuntimeMetaData`, `IterativeParseTreeWalker`, `Pair`, and `Triple` are absent; `Tuple2` and `Tuple3` exist and should stay. `IterativeParseTreeWalker.walk` delegating to `super.walk` matches **this** iterative walker. It does not restore upstream’s recursive walker, and the name will tell migrants that it does. `ParseTree.getText` already exists. Do not add it again. `IntervalSet.get(int)` returning −1 for both an out-of-range index and a stored `Token.EOF` needs an explicit rule. `VocabularyImpl` returning a defensive clone is a behavior change for any caller that mutated the array upstream used to return; it is the right hardening if the spec says so.

Widen `EMPTY` only if `emptyContext()` keeps today’s mutable object, or if the spec lists every in-tree and downstream caller and accepts the throw.

### 5.7 `P2` — a bare `else` is not an LL(1) proof

The five conditions for static SLL(2) are an argument about the decisions they quantify. The same section then folds the last arm of a multi-alt LL(1) loop into a bare `else` and deletes `NoViableAltException`. That accepts a token the adaptive decision would reject unless the outer loop-continue set equals the union of the inner FIRST sets. The four preconditions (not a precedence decision, not non-greedy, outer and inner LL(1), no epsilon, no predicates) do not state that equality. Embedded actions do not run during prediction, and they do run on the alternative static code commits to. A wrong `else` runs the wrong action and the wrong `finally`.

`LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS` sees through callee predicates. Using that policy as “this decision has no predicates” matches SLL dropping. It does not justify deleting the failure arm. Context-dependent predicates on a callee are invisible to that policy and visible to `adaptivePredict`.

`P2` is opt-in through `#19`, which keeps Gate 1 green while the flag is false. Opt-in does not make a divergent code generator acceptable. The spec needs a machine-checked inclusion: every token the static code accepts is a token `execDFASllWarm` would accept, and every token it rejects is one the adaptive path would reject or would send to full context. The bare `else` fails that test until the FIRST-set equality is an explicit precondition.

### 5.8 `T1` and `T2` — opt-in tree elision is still a different language of trees

`T1` deletes the fragment rule’s context. Listeners and visitors for that rule do not run. Recovery moves into the caller’s FOLLOW. The roadmap calls this “100% valid-input ALL(\*) semantics.” That is a recognition claim. It is not a claim about trees, action order, or listeners. Inlining runs before `LeftRecursiveRuleTransformer`. Nothing shows that splicing a fragment into a directly left-recursive rule preserves precedence or the `error(169)` shape. The cap fallback that compiles the rule normally is the sound branch. The inline branch needs a proof the roadmap does not have.

`T2` allows `R (tail)*` and `R (tail)?` and auto-disables only when parse listeners are installed. It does not ban `finally`, predicates in `tail`, or left recursion. Tier (a) returns the inner context and never builds the wrapper, so `start`, `stop`, and `exception` on the wrapper do not exist. Tier (b) reparents the sole child after `R()` returns. `RuleContext.getText` and any visitor that switches on the runtime context class then see a different tree from the one `adaptivePredict` plus ordinary `enterRule` / `exitRule` built. `#21` defaulting to false keeps the default corpus green. It does not make the transform sound.

Keep both items as research notes. Do not schedule them beside `P2` and `P4` in a phase that is described as a shippable security and codegen package.

### 5.9 `S2` / `L2` — channel skip and CR loops change the token stream

`Lexer.tryFastSkipAdvance` advances the token start and returns without appending a token (`Lexer.java:131–134`). That is the right shape for `-> skip`. The same shape for `-> channel(HIDDEN)`, in the branch after `isSingleSkipAccept`, drops the hidden token whenever `discardOffChannel` is false. Parser `LA` will not see it, and `getHiddenTokensToLeft` will not either. The roadmap says both “keep them” and “in-place hidden skip.” Those sentences disagree. On-channel text can stay the same while indexes and channels change. Gate 1 would then fail, or, if the corpus uses `discardOffChannel`, it would miss the bug.

`scanAsciiSelfLoop` does not update line or column (`CodePointCharStream.java:387–396`). Today the leading pre-scan refuses to consume `'\r'` (`CodePointLexerRunner.java:438–445`). Putting `'\r'` into the mask passed to that scan desynchronizes line and column unless the runner, not the scan helper, applies the same bare-`'\r'` / `'\r\n'` rules as `LexerATNSimulator.consume` (`LexerATNSimulator.java:560–565`). The roadmap describes that loop. It has to be a requirement on the helper that actually consumes, not a comment that “line numbers remain exact.”

`syncFastSkipFlags` keeps bit 1 and then sets bit 2 or 4 (`DFAState.java:550–558`). Hidden-channel bits 8 and 16, which the roadmap packs into the same byte, are wiped unless that read-modify-write is changed. The roadmap mentions the requirement. An implementer who follows only the flag list will drop it.

### 5.10 `FA1` / `P1` — a zero delta is a token

The numbered steps of `FA1` correctly consult a materialized `Token` first. A parenthetical still says `deltaChunk[off] == 0` marks `appendUnpackable`. It does not (`TokenList.java:149`, `198`). An implementation that treats 0 as empty drops the first token of every packed chunk. Type is stored as `type + 1` in bits 16–31. Masking the raw field without subtracting 1 turns EOF (`-1`) into type 0 and shifts every other type. `execDFASllWarm` currently bails when the object is not a `CommonToken` or `matchesBufferSlot` fails (`ParserATNSimulator.java:1145–1148`). Decoding a sentinel `-1L` as an index and a type feeds a wrong symbol into `getTarget`.

`nextOnChannelIndexAndType` preserves `LA(-1)` and `LT(1)` only if it does not write `p`, `cachedLT1`, or `cachedLTMinus1`. `nextOnChannel` does not move those today (`CommonTokenStream.java:374–386`). The new helper has to have the same contract, in the spec, as a tested invariant.

### 5.11 `L5` — a page table filled from `flatBounds` reports ASCII as absent

`IntervalSet` omits pure-ASCII intervals from `flatBounds` on purpose (`IntervalSet.java:868–872`). A `BmpPageTable` built from `flatBounds` answers false for ASCII members. It has to be filled from `intervals` and the ASCII masks. `containsSlow` has to keep the binary search for supplementary characters and for `Token.EOF`. This is a default-on change to set membership if the miss path is wrong. Do not implement `L5` from the sentence that names `flatBounds` as the source.

### 5.12 `L6` — a quiesced matrix goes stale on ordinary `setTarget`

`L6` invalidates on `DFA.clear` and on demotion. A normal `setTarget` that adds an edge (`DFAState.java:808–853`) changes the DFA after quiescence and leaves a stale `short[]` row. Mode push, pop, and `-> more` are outside the “no `PredicateTransition` in the fragment closure” check. The matrix must not be consulted across a mode change that happens before the token is finished. `L6` is already marked research. The invalidation rule has to be part of the research note, or the prototype will “win” by lexing a stale automaton.

### 5.13 `M1` — `Thread.isVirtual` in `<clinit>` will not load on JDK 8

Scratch is a `ThreadLocal<SoftReference<ThreadScratch>>` today (`ParserATNSimulator.java:361`). `Thread.class.getMethod("isVirtual")` throws `NoSuchMethodException` on JDK 8. That exception is checked. If it escapes `<clinit>`, `ParserATNSimulator` fails to initialize and the runtime does not start. The roadmap says C2 folds a null handle on JDK 8. It never says the exception is caught and the handle left null.

A shared CAS pool is also a cross-parse hazard. One scratch handed to two virtual threads mixes simulator state across requests. The publish protocol has to happen-before `clearAndTrim`, and a failed publish must not allocate without bound if the cap is 128. Platform threads can keep the current `ThreadLocal`. That split is compatible with JDK 8 only if the virtual-thread lookup cannot fail class initialization.

### 5.14 `M3` — untouched warm loops and a cancel bound cannot both be true

The roadmap says `adaptivePredict`, `execDFASllWarm`, and `enterRule` gain no instructions for opt-in features, and it also says cancel latency stays under 0.2 ms. A fully buffered warm SLL parse never enters `adaptivePredictSlow` and may never fetch another token. A budget checked only at `adaptivePredictSlow`, at full-context reach, every 64 closure steps, and on the fetch frontier is not polled on that parse. “0.00% when unused” can be true. “Bounded cancel on a warm DFA parse” is then false. The threat model has to say “cold ATN simulation and token fetch only,” or the warm loop has to poll. Polling inside `execDFASllWarm` costs instructions the gate forbids. Pick one, and write it in `M3`.

### 5.15 `Q1` — unifying three tail-call formulas is a closure change

The threshold bug, the dead `recordNextWaveFresh` path, and the 3,472-line test file are maintainability defects. They are worth a patch series. Finding 3 also says to extract one `isTailCall` helper that unifies “three subtly differing formulas.” Formulas the text itself calls different are not known to be observationally identical. A JDK-and-Groovy token hash will not show a one-token difference in a grammar those corpora do not stress. Split `Q1`. Land the test fix, the dead-code deletion, and the session-predicate split only after a caller audit. Leave the three tail-call formulas alone until each is shown equivalent on a fixture that distinguishes them.

`Q1` is also the wrong priority label for a structural cleanup that must not change predictions. Call it a merge blocker for later edits to the same files. Do not call it a user-visible P0 defect.

### 5.16 `W3` — seeding `LazyTerminalChildList` changes the child-list class

Inlining the `s == 2` arm of `SmallChildList.addFast` matches what `addSlow` already does (`new Object[4]`, `INITIAL_TAIL_CAPACITY` is 4). That part can be behavior-preserving. `Parser.pushNewRecursionContext` (`Parser.java:1524–1535`) always `addChild(previous)` when trees are on. Seeding a `LazyTerminalChildList` under extra gates changes `children.getClass()` for a recursion context that never gains a token, and it skips `assertParentInvariant`. There is no `ofRule` today. Do not ship that path as a pure allocation cut. `W2`’s `instanceof SmallChildList` split is an outline of a dispatch `getChild` already has (`ParserRuleContext.java:327–335`). It is a bytecode budget patch, not a missing feature.

### 5.17 `L1a` — `synchronized (this)` on a shared `DFAState`

The roadmap guards the `prePubFlags` write in `setAcceptState` with `synchronized (this)`. `DFAState` objects are published to other threads. A lock on the state, taken on a path that may already be shared, needs a lock order this file does not give. The immutability rule the same paragraph states is the right protocol: write the flag before publication, and do not write it after. The lock is then unnecessary. If a post-publication `setTarget` must clear the acyclic flag, that write needs a release that readers already have (the existing volatile snapshot), not a new per-state monitor.

---

## 6. Major issues that are not blockers by themselves

**`FH1` names one mixer and specifies another.** The title says to replace `mix64` with `HashCommon.mix(long)` and cites `HashCommon.java:30` and `104–108`. The body then specifies

```java
long h = key * 0x9E3779B97F4A7C15L;
h ^= h >>> 32;
return (int) (h ^ (h >>> 16));
```

That is not the Stafford mix used by fastutil’s `HashCommon.mix(long)`. It is a single multiply and two xorshifts. It is a better avalanche than today’s `mix64`. It is not a full 64-bit finalizer, and the inverse constants cited from `HashCommon.java` are not shown to invert this function. Specify the function in the repository, delete the `HashCommon.java` line numbers, and keep the test-only inverses next to the function they actually invert. `ConflictDetector.mix` delegating to `OpenTableBase.mix32` is a straightforward deduplication.

The clustering bug is real and should land before `A1` copies `mix64` into new tables. It is not, by itself, a user-visible correctness emergency. P0 as a sequencing constraint before `A1` is fair. P0 as a product defect overstates it.

**`FH4` is a layout argument, not a measured hit rate.** The source declares `long p0..p4` after `size` and `table` (`ConcurrentContextInterner.java:252–258`) and the comment claims 64-byte alignment. A field-offset probe on JDK 8 and JDK 17 with compressed oops puts `initialCapacity` at 12, the five longs at 16–55, `size` at 56, and `table` at 60. The instance is 64 bytes and only 8-byte aligned. Hot fields in the last 8 bytes share a line with the next shard’s mark word on 7 of 8 alignments, if the allocator placed the next shard immediately after. “87.5% false sharing” is that count. It is not a profile of contended cycles. Shards are allocated with `new Shard` in a loop (`ConcurrentContextInterner.java:64–68`). Default large grammars (`stateCount >= 1500`) use 128 shards, so `+16` bytes each is about 2 KiB, not the 1 KiB quoted for the 64-shard tier.

Putting the hot fields in a superclass, so the subclass padding cannot be reordered in front of them, is the right kind of fix. An 80-byte object whose hot fields occupy offsets 12–24 keeps those fields off the next equal shard’s mark word on every 8-byte alignment. It does not pin the object to a cache-line boundary, and it says nothing about a neighbor that is not another `Shard`. Report the result as “tail fields share a line on 7 of 8 alignments when shards are adjacent,” and require a JOL dump on JDK 8 and JDK 25 in the patch, including the uncompressed-oops layout. On JDK 17 without compressed oops the same class is already 72 bytes, with `table` at offset 64, which the roadmap’s “64 B” baseline does not state. `p0..p7` is the option that also separates an unrelated neighbor. `sun.misc.Contended` is not a free substitute while `RestrictContended` stays on.

**`CL1` can be sound, and its speedup table is the wrong column.** An identifier accept, a null executor, a per-mode table, and an exact slice compare preserve maximal munch for keywords that the identifier rule covers. A collision must fall back to the DFA. `-> more`, `-> type`, and `pushMode` are sound only if the original command still runs at the right boundary, which the roadmap’s ten-point list mostly states. The cold ratios 1.98× and 2.24× in the matrix are the keyword-deleted column (`WITH→NO_KW`), not the fingerprint runner. The matrix repeats them as `CL1`’s payoff. `SQL-300KW` common-keyword `ZeroAllocO1Fp` is an em dash in the same table. Do not quote those cold ratios as a result for the runner.

**`M4` and `P3` disagree about which phase sees outlined bytecode.** Phase 3 includes warning 209. The `M4` section says 209 runs on the post-outliner model. Phase 4 says `P3` runs before `M4` W209. Phase 3 cannot both ship W209 and wait until Phase 4 has outlined. Split W209 out of the Phase 3 warning set, or stop claiming it sees outlined methods. `M2` is P0 in Phase 1 and its section includes `FC3` top-k heaps. `FC3` is Phase 4. The footnote that allows either phase is not what the `M2` section says.

**`A2`’s lambda count matches, and the latency does not follow.** Thirteen non-GUI tool lambdas plus two `ATNSerializer` method references are present. Deleting them removes `invokedynamic` from those sites. It does not, by itself, establish a 300–500 ms cold JDK 8 win. Gate text that demands zero `CONSTANT_InvokeDynamic` in non-GUI tool classes will also fail on any method reference left on a class `Tool` loads.

**`A5` changes tokens for any grammar that uses Unicode properties.** The tool POM is `icu4j:58.3`, `provided`. The roadmap moves generation to Unicode 15.0 and deletes the TR35 pictographic table. JDK `src.zip` is described as pure 7-bit ASCII, so Gate 1 does not see `\p{ExtPict}` or case folding. That is a real upstream gap and a real compatibility break for property escapes. Keep it behind a recorded property-set diff, not behind the ASCII corpus hash. The “793 code point” counts were not remeasured here.

**`P4` counts Java calls, not simulator stack.** An opt-in depth guard on cyclic SCCs does not change `adaptivePredict`’s alternative. It aborts. The roadmap never says whether `--_recursionDepth` runs before or after the user’s `finally`. A `finally` that re-enters the same SCC sees the wrong depth either way. `deferredLeftRec` can push a precedence frame without `enterRecursionRule`. Putting the decrement only next to `exitRule` underflows that path. The roadmap mentions `_unrollDeferredRec`, which is necessary, and then also says not to clear `_recursionDepth` in `Parser.reset`. After a fatal exit that skips the generated `finally`, the next parse aborts early. State the `reset` rule so a fatal exit cannot stick.

**`W1` class-first dispatch is safe only if the cold path preserves today’s order.** `ErrorNodeImpl` extends `TerminalNodeImpl`. The current walk tests `ErrorNode` before `TerminalNode` (`ParseTreeWalker.java:36–42`). An exact `getClass() == TerminalNodeImpl.class` test is the right fast path if `walkNonStandard` still calls `visitErrorNode` first and still calls `visitTerminal` for any other `TerminalNode`. Fixing the null child-0 exit adds an `exitRule` that today is missing. Token and tree hashes stay the same. Listener traces do not. Gate 1 will not see it.

**`CT1` is the right place for tree queries.** Static methods on `Trees` avoid clashes with generated rule accessors. `Trees.java` already imports `org.antlr.v4.runtime.misc.Predicate`. A helper that takes `java.util.function.Predicate` has to stay fully qualified or it will not compile. `getDescendants` and `getAncestors` algorithm fixes are behavior-preserving if order and the null-child rule match today’s results. The roadmap’s decision to leave `Trees.isAncestorOf` untouched is the right ABI note: the existing test expects a negative answer for a root and a grandchild.

---

## 7. Numeric contradictions

These are pairs of phrases in the roadmap. They should be reconciled before the phase table is used as a success criterion.

| Topic | Phrase A | Phrase B | What the arithmetic says |
| :--- | :--- | :--- | :--- |
| Lexer DFA heap | “345 states, 405.2 KiB total”, “`edges` 132.0 KiB (32.6%)” | “−32.6% (0.33 → ~0.22 MiB)” | 0.33 MiB is about 338 KiB, not 405.2. Removing 132.0 KiB from 405.2 leaves 273 KiB (0.27 MiB). The five anatomy bullets add to 387.3 KiB and 95.6%, not 405.2 KiB and 100%. Duplication of ASCII edges is real. The percentage is an internal worksheet. |
| Parser DFA | Matrix: “−25% to −40% (108.5 → ~65–75 MiB)” | `D4`: “108.51 → ~65–75 MiB (−65% versus `org.antlr`’s 213.56)” | 25% off 108.51 is 81.4, not 75. 65 is a 40% cut and 75 is a 31% cut. −65% versus 213.56 is the 75 MiB end only. Phase 2 repeats “−25% to −40% (~65–75 MiB)” with no baseline, so 65–75 can be read as the bytes removed. |
| Scenario 4 | Measured “4,709.5 ms / 843.35 MiB”, scorecard “2.32× versus `org.antlr`” | “→ ~1,100–1,400 ms (~3.5×, ~6×–8× versus `org.antlr`)” | 3.5× fits only the slow end of 1,100–1,400 against 4,709.5. 6×–8× does not fit this file’s pooled `org.antlr` time. Phase 2 drops “projected.” |
| Scenario 6 | Measured “1.10× (2/3 wins)” | “→ ~1.35×–1.46× (3/3)”; Phase 1 “~1.40×”; Gate 5 “≥ 1.35×” | The walk split is estimated from “~930–1,035 ms” versus “~654 ms.” Gate 5 turns the low end of an estimate into a pass condition. |
| `CL1` cold lex | Table header “Cold Lex (`WITH→NO_KW`)”, fingerprint column “—” for SQL common-keyword | Matrix: “1.98–2.24× cold lex” | 31.3 → 15.8 ms and 316.1 → 141.3 ms are keyword-deleted DFA runs. |
| Huge methods | “`GroovyParser.expression(int)` is 4,083 B (3,143 B in `groovy-parser`)” | `P3` trigger “~6,000 B”, cliff “8,000 B”, “motivated by” that method | 4,083 and 3,143 are below both thresholds. The method does not motivate the trigger. Those two sizes do not appear elsewhere in this repository. |
| Tool classpath | Scorecard folds “−450+ KiB UnicodeData + −105 KiB HPPC” into a tool classpath | `A1`’s −104.7 KiB is a runtime JAR figure | The runtime saving is being added to a different artifact. |

“Verified” tables also contain tildes, ranges, and the word “implied” (`~14.5 ms *(Sep, implied)*`). A phase-outcome line that says “flips `sunlan_discard` −8% → +15–25%” is a hypothesis. The three-way study is where −8% and the 66.10 versus 71.50 MiB/s pair come from. The +15–25% does not.

The three-way environment (2-vCPU Xeon at 2.30 GHz, Ubuntu 24.04, OpenJDK `1.8.0_514`, 1–2 GiB G1, and a cloud-host coefficient of variation large enough to move a scenario from a pooled ratio to a much smaller per-JVM ratio) is not attached to the ratios this file asks the reader to trust. The `CL1` table adds a second statistic, “best of 7,” on OpenJDK 25, with no heap flags and no in-repo harness.

---

## 8. License and security wording

The license facts are the usual ones. This tree is BSD-3-Clause. fastutil is Apache-2.0 plus the CERN notice on some `.drv` files. CongoCC is MIT. Coco/R-Java is GPL-2.0-or-later, and its runtime exception does not cover copying the generator into another generator. The roadmap’s refusal to shade fastutil, and its refusal to paste Coco/R `.frame` files, are the right policy.

The policy is not operational. Gate 3 scans jar entries for `com/carrotsearch/`, `it/unimi/dsi/fastutil/`, and `com/ibm/icu/`. A transcription into `org.antlr.*` passes that scan. The specification then points at the files to transcribe:

- `FH1` cites `HashCommon.java` line numbers. See §6. The function to implement should be written out, and the Apache file should not be opened while coding it.
- `FA2` cites `Arrays.drv:247–279` and `SafeMath.java:31–64` for the growth loop and the narrowing checks. `Integer.MAX_VALUE - 8` is a JDK idiom (`ArrayList` uses it). The surrounding control flow should be specified as behavior: reject a negative length, never allocate above `MAX_ARRAY_SIZE`, grow by 3/2 with a widen-to-`long` multiply.
- `FA3` cites `ArrayList.drv:615–622` for `trim(int)`.
- `FC3` says to inline about 25 lines of `Heaps.drv:32–124` and `SemiIndirectHeaps.drv:37–253`. A 25-line inline of a template is template control flow. Specify the heap operations (`siftDown` on an `int[]` of decision indexes) without the line range.
- `P2`, `P3`, and `E1` are labeled “Coco/R clean-room” while the text still describes the GPL template’s control flow (`else` folding, a condition-set outline, a missing-separator diagnostic). “Clean-room” needs a rule: the person who writes the patch does not have the upstream file open, and the spec does not quote its line numbers. That rule is absent.

`CL1` itself does not paste Coco/R `CheckLiteral` or `Scanner.frame`. “Match an identifier, then classify a finite keyword list, and confirm with an exact compare” is an idea, and the specified table is built from this tree’s ATN and `OpenTableBase.mix32`. It stops being clean-room if an implementer transcribes `Tab.java` or a `.frame` while coding. `L6` is not JavaCC `jjMoveStringLiteralDfa`. The same transcription hazard applies.

**SHA-256 is not FIPS 140.** The matrix says “FIPS-140 compliance.” The section title says “FIPS-Clean.” The body replaces MD5 with SHA-256. FIPS 140 is a certificate for a cryptographic module: boundary, self-tests, approved mode. `MessageDigest.getInstance("SHA-256")` uses whatever JCE provider the JVM supplies. That provider is not a validated module because the algorithm name is on an approved list. MD5 at `MojoUtils.java:29` can refuse to start on a JVM that enforces approved-only algorithms, so switching the cache digest can make the plugin start. Call the change “MD5 removed; SHA-256 digest of grammar bytes and Mojo configuration.” The security fix that matters on this plugin is replacing `ObjectInputStream.readObject` on `dependencies.ser` with a UTF-8 properties file, and stopping the mutation of the shared `excludes` list. Those are real. They are not a FIPS claim.

**“100% backward API/ABI and behavioral compatibility”** cannot sit on the same page as `E2` and `D2`. `E2` documents that both `tvl:4.9.0` and current `me.sunlan` reject a valid `@leftfactor` sentence that the fix will accept, and that `error(169)` replaces an internal error. `D2`, `D3`, and `D4` change the default `PredictionMode.LL` path. An additive method list does not make this runtime behavior-identical to `org.antlr:4.13.2`, which this same file measures at 1.00× against a fork that is already faster on Scenario 4. “Public-type superset of `tvl:4.9.0`” is an API-coverage claim. Keep it there.

---

## 9. The six gates do not lock the behavior they name

Gate 1 hashes token streams and parse trees of valid OpenJDK and Groovy sources. It does not hash `syntaxError` text, `reportAmbiguity`, `reportContextSensitivity`, `reportAttemptingFullContext`, walker enter/exit traces, `\p{…}` lexers, or `@leftfactor` grammars.

That hole is large enough for the following default-on or default-visible changes:

| Item | What can change while a tree hash stays green |
| :--- | :--- |
| `D1` | Whether `reportContextSensitivity` runs, and whether an extra DFA accept state is allocated. The predicted alternative can stay the same. |
| `D2`, `D3`, `D4` | The alternative, on inputs the corpus does not contain. A hash of Java and Groovy does not discharge an equivalence proof. |
| `W1` | An `exitRule` appears for a null child 0. The tree bytes do not. |
| `E1` | The spec says `DefaultErrorStrategy` text stays frozen. Gate 1 never records the message, so an implementation that changes it still passes on valid files, which often never enter the error strategy. |
| `E2` | Accept/reject and `error(169)` on `@leftfactor` and nonconforming left recursion. Those grammars are not in Gate 1. |
| `E3b` | Which tokens are deleted, and whether a report is suppressed, on invalid input. |
| `A5` | Tokens for Unicode property escapes. The gate corpus is ASCII. |
| `S3` / `FI1` | Indexes and text for a supplementary character split across a 4,096-char reader chunk. |
| `A7` | Serialized bytes of grammars that overflow 16 bits. |

Gate 5 then turns estimated ratios into pass conditions (`S6 ≥ 1.35×`, `S4 ~3.5×`). An estimate cannot be a merge gate. A gate can require “no regression against `ce8c34f` on the nine scenarios, both JDKs, paired runs, median not best-of,” and it can require a separate, labeled experiment before any item claims a speedup.

Gate 6 (`/grok-code-review`, 1,000 lines, no field-poking tests) is the right maintainability bar for this tree. It does not make a 63-item phase merge reviewable. One proposal per change, on the files §10.2 already says conflict, is the rule that keeps `Parser.java`, `ParserATNSimulator.java`, `DFAState.java`, and `ATNDeserializer.java` from becoming the integration bottleneck the watchlist is trying to prevent.

Add, at least:

1. A recorded sequence of `syntaxError`, ambiguity, and context-sensitivity events on a fixed bad-input suite, compared with `ce8c34f`.
2. A differential prediction oracle for any default-on change in `D2`, `D3`, or `D4`.
3. An `@leftfactor` and nonconforming-left-recursion tool fixture for `E2`, including the quote style of `error(169)`.
4. A surrogate-split `fromReader` fixture and a packed-chunk fixture whose first delta is 0, for `FI1` and `FA1`.
5. A JOL dump, checked in beside the patch, for every class whose size the spec states in bytes.
6. A clean-room rule that forbids opening Apache and GPL sources while implementing `FH1`, `FC3`, `P2`, `P3`, and `E1`.

---

## 10. What may proceed, and what waits

### Repair on its own

Each of these is small, confirmed, and separable. None of them depends on the phase table.

| Change | Acceptance test |
| :--- | :--- |
| `D1`: treat the default `ConsoleErrorListener` wrap as “no context-sensitivity listener,” and treat a listener that overrides `reportContextSensitivity` or `reportAmbiguity` as a listener. Do not use a `ClassValue` on the proxy class alone. | Default parser allocates no extra DFA state on a known LL conflict. `DiagnosticErrorListener` still receives the report. A parser subclass that overrides `getErrorListenerDispatch` keeps today’s answer. |
| Walker: if `getChild(0)` is null, still call `exitRule`, and do not abandon the parent on the stack. | A rule node with a null child 0 produces a balanced enter/exit. A non-null tree walk matches today’s listener trace byte for byte. |
| Test: allocate `EPSILON_CYCLE_GUARD_THRESHOLD` states, not 17. Delete the field-poking tests only after the branches they poke are gone. | The test reaches `EpsilonClosure.java:515–517`. |
| `MsllStepMergeTable` constructor: clamp the shift, or reject `initialCapacity` above `MAX_CAPACITY`. | `initialCapacity == (1 << 30) + 1` returns or throws. It does not spin. |
| `capacityFor`: integer ceiling `(4 * expected + 2) / 3`, then next power of two, with the existing `maxCap` clamp. | 12, 24, and 48 elements stay at 16, 32, and 64. `Integer.MAX_VALUE` stays at `maxCap`. |
| `mix64`: ship the function written in the spec, not a transcription of `HashCommon`. Retarget `ConflictDetector.mix` at `mix32`. | A sequential-`alt` fixture no longer probes a contiguous run. Existing set equality tests stay green. |
| `OpenAddressedHashSet.clear`: return after clearing `hasNull` when `assigned == 0`. | A set that contained only the null key clears without a dense fill, and a non-empty set still clears. |
| Maven plugin: stop appending to the injected `excludes` list; replace `dependencies.ser` with a UTF-8 stamp; replace MD5 with SHA-256; give `DOTGenerator.stlib` a thread-local group if the mojo sets `threadSafe`. Do not say FIPS. | Two parallel mojos do not corrupt `excludes`. A hostile `dependencies.ser` is not deserialized. |
| `E2` wiring, as four patches: `accessLevel` in the ST attributes; copy `CATCH`/`FINALLY` across the left-recursion rewrite and render `exceptions` in the three rule templates; uncomment `error(169)` and fix the four ignored tests to expect quotes; `ANTLRMessage` defines `arg` when `args.length < 1`. | The four tests pass. A grammar with `catch` on a left-recursive rule still contains that clause in the generated `finally`/`catch`. |
| `E2` `@leftfactor` and the deserializer `continue`: land only with the TestRig sentences in the roadmap executed as tests, including a valid input that today is rejected and an invalid input that must stay rejected. | Those tests fail before the patch and pass after. Grammars with no `leftFactored` rule keep today’s ATN bytes. |

### Rewrite the specification, then implement

`S1` (stop the duplicate `edges.put` for ASCII, and update every reader of `getEdgeMap`, `DFASerializer`, and `DOTGenerator`). `L1a` without the 90% claim, without the double-load-per-newline claim, with the early-null path setting the acyclic flag, and without a per-state monitor. `S2`/`L2` with one answer on whether a hidden-channel token is emitted, and with line tracking owned by the routine that consumes `'\r'`. `FA1`/`P1` with `delta == 0` defined as a slot and with an explicit `LA(-1)` contract. `FI1`’s surrogate fix, which is a real bug and a token change. `FH4` after a fresh JOL dump. `A1` after `FH1` and the five-site benchmark. `A4` except `EMPTY`. `A5` with a property-set diff. `M2` without `FC3`. `W2` as a bytecode split, confirmed with `javap -c -p` on classes compiled at `--release 8`, not as a new child-list design.

### Do not schedule from this text

`D2`, `D4`, `D6`, `D3` item 1, and `D3` item 3, until the equivalence obligations in §5 exist. `A7`, until old loaders and the `0xFFFE` wrap are stated honestly. `P2`’s bare `else`, `T1`, and `T2`. `L5` from `flatBounds`. `L6` without invalidation on every `setTarget`. `M1`’s `<clinit>` lookup. `M3` until the threat model matches the loops that are allowed to change. `CL1` quoted at 1.98×–2.24×. `P3` motivated by a 4,083-byte `expression`. `FC3` as an inline of a `.drv` file. Any phase gate whose pass condition is a tilde.

---

## 11. HotSpot budgets, applied to this text

`MaxInlineSize` of 35 bytes is the right budget for a cold helper that must inline. Several leaves the roadmap lists (`recordUsedSlot` at 40 bytes in the plan’s own table, `IntegerList.add`, `getChild`) are plausible outline candidates. This review re-measured the lexer and DFA leaves named in §2 and did not re-run `javap` on every “43 → 33 B” claim. A patch that exists to hit 35 bytes should show the `javap -c -p` listing. It should not ride along with a semantic edit.

`FreqInlineSize` of 325 bytes is not a cap on generated rule methods. The roadmap is mostly careful: it uses 325 as the budget for an outlined interpreter loop (`execDFAFullWarm`, `walkRuleContext`) and uses 8,000 as `HugeMethodLimit`. It then treats “outlined loops > 325 B” as a house style for those hot loops. That is reasonable. It is not a finding against `GroovyParser.expression`, and a 4,083-byte method does not motivate a 6,000-byte outliner.

`MaxInlineLevel` is 9 on JDK 8 and higher on JDK 25. `W3`’s account of an `addSlow` call at depth 9 is a JDK 8 inlining-depth hypothesis. It needs a `-XX:+PrintInlining` line on the parse that actually spends 4.78% in `addSlow`. The roadmap asserts that profile and does not include it.

Register ABI: a static leaf with more than six arguments spills on the x86-64 Java calling convention. The note that instance `execDFASllWarm` is already `this` plus six parameters is the right reason to keep `execDFAFullWarm` static and at six arguments. That constraint is sound and is independent of the `D2` equivalence problem.

---

## 12. Editorial defects that change how the file can be used

The mandate line is a slogan (“Own What Others Lack; Excel Where Others Compete”), and the API-bridge table repeats a bilingual marketing header. A file that also calls itself the spec should not do that. Readers cannot tell which sentences are normative.

Four markdown rows contain raw `|` and will render as extra columns: `L1b` (`snap.lo | snap.staticLo`), `E3c` (`md|html|ebnf`), and the rejection rows `RA14` and `RC9`. Those rows are part of the ID list. Escape the pipes.

Priority and phase are two axes, and the file uses both words as if they were one. P1 items sit in Phase 2 and Phase 3. P2 items sit in Phase 3 and Phase 4. That is allowed if “P0” means “do this before the items it blocks” and the phase table is the schedule. It is not allowed when a section and the phase table disagree about the schedule, as `M4` W209 and `M2`/`FC3` do. Add one column, “blocks / blocked by,” and delete the priority word from the phase outcome cells.

Shrink targets such as “`StaticLL1Analyzer` 968 → ~720” and “`ATNDeserializer` < 1,420 via `E2` + `FC1`” cross phases. `FC1` is Phase 2. The Phase 1 deserializer will not be under 1,420 if that extraction waits.

---

## 13. Limits of this review

`ConcurrentContextInterner.Shard` field offsets were probed on JDK 8 and JDK 17. A full JOL 0.16 pass, including JDK 25 and the other classes in the §2.1 tables, was not re-run. The `@leftfactor` TestRig sentences were not executed. External commits of JavaCC, fastutil, CongoCC, and Coco/R were not checked out, so citations into those trees are unverified. Bytecode was re-read for the lexer runner, `execDFASllWarm`, `getLexerTarget`, and `getActiveAsciiSelfLoopSnapshot`, and not for every leaf in the §2.1 tables. No scenario was re-benchmarked. Where this review says a speedup is an estimate, it is because the roadmap’s own arithmetic does not close, not because a new run produced a different number.
