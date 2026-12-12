# Optimization Plan for Commit `34f440ee`

**Commit:** `34f440ee553474f556e13d209f7ca28f4b84d6b3` (*Optimize runtime/Java and tool grounded in post-2014 ALL(*) research*), parent `6acfb282a4dfdc75d637e9e12dc72d9269f05cee`  
**Status:** Implementation spec. The original packages were signed by the parsing-theory, predicate-semantics, performance, recovery, and architecture reviews. Section 1.1 is the code-quality review of `34f440ee`. Section 3.1, P0.16, the P0.1 recovery constraint, the P0.8 precedence-sibling rule, the P1.3 `set`/`remove` parent, and the `TestRig -msll` usage error were checked against the sources on this commit after that sign-off.  
**Runtime:** Java 8, 64-bit HotSpot with compressed ordinary object pointers, unless a rule below names 32-bit publication explicitly.

Commit `34f440ee` moves a large amount of post-2014 parsing research into the Java runtime and the Java code generator. The mechanisms that are actually in the tree — a static LL(1) summary, a one-hop SLL return memo, a struct-of-arrays token list, lazy terminal leaves, an opt-in recovery strategy, and an arena-backed multi-stack interpreter — are worth keeping. Several of them are specified more strongly in comments than the code implements, and a smaller set can change which alternative is predicted, which token is emitted, or which syntax error is reported.

This plan repairs those defects first. Measured allocation work comes second, and only behind a corpus gate. It does not open a new interpreter, a new token-free parser, or a verified CoStar++ layer on top of Java actions.

`doc/allstar-8-papers-architectural-analysis-and-roadmap.md` audits commit `1004a03`, the parent of the work that `34f440ee` then implemented. Section 3.1 records which of its blueprints are already in this tree, which this plan still has to repair, and which must not be reopened. A blueprint in that note is not a license to change prediction, recovery, or the token stream beyond the packages below.

---

## 1. Constraints

Every work package below is void if it breaks one of these.

1. **Binary and source compatibility with parent `6acfb282`.** Do not remove or change the descriptor of a `public` or `protected` method that already existed on the parent. Adding a `protected` method is allowed. `Parser._errHandler` stays `protected` and `Parser` still constructs a `DefaultErrorStrategy`.
2. **Generated parsers from older tools keep loading.** They call `match`, `sync`, and `adaptivePredict`. They do not need the new hooks.
3. **Non-Java targets stay opt-in false.** No `Target.supports*` default flips to true. New Java behavior stays behind the flags `JavaTarget` already overrides.
4. **Threading.** One thread owns a `ParserATNSimulator` or `LexerATNSimulator` for the duration of a parse or lex. `ATN`, `DFA`, and `PredictionContext` graphs are shared. Hit paths take no lock.
5. **HPPC** stays off every `public` and `protected` signature, including generic parameters and bridges.
6. **`DefaultErrorStrategy` observable recovery is frozen.** Same deletions, same FOLLOW union, same `consumeUntil`, same listener text. `ResilientErrorStrategy` and `MSLLParserInterpreter` may change, because both types are new in this commit and are not a promise against the parent runtime.
7. **Java 8 bytecode budgets.** Hot helpers that must inline stay at or under 35 bytes (`MaxInlineSize`). Confirm with `javap -c -p` on classes compiled with `-source 8 -target 8`.
8. **File boundaries in section 1.1.** A package that would push `DefaultErrorStrategy` to 1000 lines, or that adds a new subsystem to `ParserATNSimulator`, `Parser`, or `LexerATNSimulator`, is out of spec even if its oracle would pass. Put the new type next to the data it owns.

### 1.1 Code-quality review of `34f440ee`

The parent commit is `6acfb282`. Line counts are `wc -l` on the tree at `34f440ee`. No production file crossed from under 1000 lines to over 1000. `DefaultErrorStrategy` went from 845 to 997. The files that were already past 1000 grew again:

| File | Parent | This commit | What the diff did |
| --- | --- | --- | --- |
| `ParserATNSimulator` | 3101 | 3884 | LL(1) hit path, `tryFastSll`, `PurePredicateMemo`, and another predicate evaluator, inside the class |
| `LexerATNSimulator` | 1076 | 1706 | Dead-horizon table and the fast-string gate, beside the existing DFA walk |
| `Parser` | 1235 | 1689 | Another block of `protected` codegen hooks |
| `DefaultErrorStrategy` | 845 | 997 | Summary-backed `syncCore` plus the bitset recovery path |
| `EpsilonClosure` | 955 | 970 | Held under 1000 by moving the spill into `EpsilonClosureColdOps` (586, new) |
| `OutputModelController` | 997 | 563 | Java passes moved to `JavaOutputModelOptimizer` (814, new). This is the split that actually reduced the original type |

`EpsilonClosureColdOps` is not a module. Its header says it exists to keep `EpsilonClosure` under 1000 lines, and it then names CoStar termination and CoStar++ pruning that the class does not implement. Spine restore, rare transitions, and virtual-dispatch fallback share one file because they were the cold lines, not because they are one abstraction. P0.12’s busy-set check belongs on the push in `EpsilonClosure`. It does not belong as another regime inside `ColdOps`. If that push would carry `EpsilonClosure` across 1000 lines, extract the BFS worklist under its own name. Do not add a second `*ColdOps` dump.

`ParserATNSimulator` is already the place the commit put three unrelated policies: the dense LL(1) store, the predicate memo, and the decision-tree call. `evalPredicatesFast` (`ParserATNSimulator.java` around the `tree != null && memo == null` test) drops the tree whenever a memo exists, so the two mechanisms are coupled by an incidental boolean. P0.3’s volatile record is a field of `ATN`, and the check-and-set stays next to the one store in `execATN`. The allow-list matcher for P0.5 is a package-private type of its own. It is not another inner class of the simulator. The simulator file does not gain a new subsystem.

`CodePointLexerRunner` has two scan loops, `execString` and `execBuffered`. Each one calls `recordDeadRollback`, and each one re-reads `hasAsciiSelfLoop` plus the two masks. P0.7 deletes both rollback calls and the `fastStringReady` clear. P0.4’s snapshot load is one private helper used by both loops. A third copy of the mask read is a failed patch.

`MSLLParserInterpreter` (856 lines) is one type for the arena, the scheduler, EOF completion, tree materialization, and `PureSemanticSpec`. `dispatchTransition` and `expandEofCompletions` each switch on `PREDICATE`, `ACTION`, and `PRECEDENCE`. P0.8 refuses a predicate grammar once, before either method runs, and deletes the predicate-as-epsilon arm in both switches. Do not add a third switch, and do not split the class into wrappers that still share one mutable `StackState`. The arena methods (`appendTreeEvent`, `pushCallFrame`, `pushPrecFrame`) can move to a package-private arena type if `parseInternal` would otherwise grow past the point where the EOF rule and the cap rule are visible. That move is optional and behavior-preserving. The entry gate is not optional.

`JavaOutputModelOptimizer` is the right extraction from `OutputModelController`. The five context names are still written out in `UseDefAnalyzer`, in `hasGrammarRawCtxPredicates`, and again as a `_localctx`-only check in `analyzeActionChunks`. P0.2 adds `JavaIdentifierScanner.referencesParserContext` and makes those three call sites use it. A fourth copy of the list fails the package.

`Parser`’s `protected` hooks are the codegen ABI, and each hot one is sized for `MaxInlineSize`. P0.6 adds exactly `_consumeVerified`. It does not add `_consumeIf`, `_consumeChecked`, or a flag test at every verified template site.

New oracles go in the test that already names the behavior (`TestATNStaticSummaryAndLL1`, `TestEpsilonClosureAndLeftRecursion`, `TestResilientErrorStrategy`, `TestMSLLParserInterpreter`, `TestPredDecisionTreeAndMemo`, `TestToolCodegenOptimizations`). They do not go in a class named `TestRoundN` or `TestCommit…`. `TestRound1ToolBehaviorCoverage`, `TestRound2RuntimeBehaviorCoverage`, and `TestRound3GrammarRecoveryCoverage` are leftovers of that pattern. Leave them. Do not add another.

P0.15 also rewrites the header of `EpsilonClosureColdOps`. The file is a cold-path spill. It is not a termination proof.

---

## 2. What this commit already got right

Leave these designs in place. Later packages refine them. They do not get replaced.

| Mechanism | Keep because |
| --- | --- |
| `ATNStaticSummary` canonical bit layout | Bit 0 is epsilon, bits `1..maxTokenType` are token types, bit `maxTokenType + 1` is EOF. One summary object is published under the class-init lock at deserialization, with a volatile lazy fallback for ATNs built in tests. |
| Depth-0 predicate exclusion on the decision alt | A predicate written on the decision alternative itself stays out of the LL(1) under-approximation. Package P0.1 extends that rule to callees. It does not weaken this case. |
| `PredDecisionTree` | Immutable, published through a volatile field before the DFA state is shared, limited to at most four context-independent atomic predicates. It re-evaluates. It does not store booleans. `0` means no alternative holds. `-1` means ambiguity only when the caller asked for a unique alternative. |
| ATN closure does not execute embedded actions | `actionTransition` only retargets the configuration. That matches the reason the dissertation gives for refusing to run imperative actions during lookahead. |
| `TokenList` dual-mode layout | Two `long`s per packed slot, lazy `CommonToken`, stable `get(i)`. Package P1 tells the stream when a slot may stay packed. |
| `LazyTerminalChildList` identity | `get` materializes one `TerminalNodeImpl`, stores it, and returns that instance thereafter. Visitors are not handed a raw `Token`. |
| `ConfigMergeTable` | Keyless `ATNConfig[]` probed by `(state, alt)`, with semantic-context equality and an overflow list. Leave the probe alone unless a profile names this table. |
| Deferred choice sync on non-nullable `LL1AltBlock` | Case labels equal `nextTokens`, the block is non-nullable, and a single-token deletion retries from `default`. Package P1.5 adds the missing throw-path test and does not extend the transform. |
| Speculative prediction does not call the error strategy | `adaptivePredict` stays free of `ANTLRErrorStrategy`. That is the property the SAC paper requires of lookahead. |
| MSLL event arena | Fork copies a stack descriptor and an arena index. It does not copy the tree prefix. Package P0.8 fixes success, predicates, and the cap. It does not replace the arena. |

---

## 3. How the papers constrain the code

The eight papers justify specific invariants. They do not justify the comments that currently cite them.

| Source | Invariant the code must respect | What `34f440ee` actually is |
| --- | --- | --- |
| Parr, Harwell, Fisher, OOPSLA 2014 | SLL is an over-approximation. A conflict retries with the real call stack. A predicate must hold for its production to be viable. The DFA is the memo of record. | The simulator still has SLL then LL. A positive `ll1Dense` byte skips both. A full-context accept can still be stored in the shared LL(1) cell. |
| Lasser et al., PLDI 2021 (CoStar) §3.5 | SLL stable-return frames are computed statically as the consume-ready continuations of every caller, for non-left-recursive grammars. | `sllEmptyReturns` is a one-hop, predicate-blind memo of the existing rule-stop edges. The dynamic walker is still the semantics. |
| CoStar §4 | A nonterminal re-entered since the last consume is an error. The theorem holds for grammars that are not left-recursive. | `ClosureVisitedSet` is a per-closure busy set of configurations. The rule-index spine silently drops some pushes and is not consulted on the early BFS waves. |
| Lasser dissertation, Ch. 2 (Vermillion) | A populated LL(1) cell is the unique production. An empty cell is Reject. A conflict means the generator builds no table. | `1..254` is a unique-alt cache. `0xFF` is Reject for a non-nullable, non-precedence, non-EOF slice. `0` means “not a certificate.” |
| Lasser et al., NFM 2023 (CoStar++) | Validation predicates are pure functions of the right-hand-side semantic tuple. SLL may assume them true and stay cacheable. Impure actions are not executed during speculation. | SLL still evaluates hoisted semantic predicates. The memo caches booleans for predicates that close over parser state. `PureSemanticSpec` runs after one tree is built. |
| Yallop, Xie, Krishnaswami, PLDI 2023 (flap) | Materializing every token dominates a deterministic one-token parser. Fusion deletes the token stream. | The applicable residue is “do not call `sync` when the switch already tested `LA(1)`,” plus an ASCII self-loop scan. The token stream, channels, and `Token` objects stay. |
| Vo et al., arXiv:2606.08465 | Deterministic table parsers use far less memory than a nullable-dense top-down graph-structured stack, in a zero-GC Rust harness. | Their megabyte figures are not Java heap figures. `ConfigMergeTable` is not that stack. |
| Medeiros and Mascarenhas, ACM SAC 2018 | ANTLR 4.6/4.7 deleted the keyword `then` in `if then … end` and then reported a second, spurious error. Recovery must not run inside lookahead. | `DefaultErrorStrategy` still deletes `then`. `ResilientErrorStrategy` blocks a fixed literal list, and it also refuses every closer. |
| Zhang, arXiv:2609.19063 (MSLL) | Fork on a real conflict, prune on mismatch, return every survivor at EOF, and report farthest failure when none survive. The paper’s own prototype has no left recursion, no predicates, and quadratic tree copies. | The arena removes the quadratic copy. Success does not require EOF. Predicates are taken as epsilon. The cap can drop the only surviving alternative and still report success. A static precedence alternative that then fails its guard drops the stack without trying its siblings. |

---

## 3.1 Disposition of the `1004a03` roadmap

The roadmap’s blueprints BP-1 through BP-9 are the design `34f440ee` implemented. The table uses the code on this commit, not the roadmap’s file names from `1004a03` (`PureEpsilonClosure`, the 6-slot busy array, and `TrackedLongHashSet` are gone).

| Roadmap claim | On `34f440ee` | This plan |
| --- | --- | --- |
| One `ATNStaticSummary`, canonical bit layout, `stateNextBits` from the predicate-true over-approximation | `StaticLL1Analyzer.computeStateNextBits` fills `stateNextBits` from `firstOver` / `nullOver` via `walkFresh(..., seeAll=true)`. `DefaultErrorStrategy.syncCore` and `ParserDiagnostics.isExpectedToken` read that matrix when a summary exists. The `IntervalSet` / `nextTokenWithinRule` path remains only when `getStaticSummary()` returns null. | Keep the over-approx matrix. P0.1 must not change `seeAll == true`. Do not delete the null-summary fallback. |
| Bi-directional LL(1): `1..254` unique, `0xFF` reject, `0` means conflict | `0xFF` exists for a non-nullable, non-precedence, non-EOF slice. `0` still means “not a certificate,” including nullable decisions, precedence rows, EOF, and conflicts. `adaptivePredict` throws on `0xFF`. `tryFastLl1` / `tryFastSll` treat `0xFF` as a miss and fall through. | P0.1 stops a callee predicate from becoming a positive byte. P0.3 publishes the array safely and stops a dipped or full-context accept from occupying a global cell. P1.4 may add nullable `0xFF` only from `firstOver` / `followOver`, and only when full `adaptivePredict` agrees. `0` stays the fallthrough. |
| Static `precedenceLL1` rows | `computeStaticPrecedenceTables` builds them. `precedenceLL1` is already a volatile array; a racing reader that sees `0` takes the DFA. | P0.1’s under-approx rule applies to those rows. Do not rebuild the table from scratch, and do not put `0xFF` on a precedence row. |
| CoStar §3.5 inter-rule stable-return frames | `sllEmptyReturns` is a one-hop, predicate-blind memo. The dynamic rule-stop walker is still the semantics. The summary follows predicate, precedence, and action edges as bare epsilon and is valid only for `EMPTY_LOCAL`, `!collectPredicates`, and `!treatEofAsEpsilon`. | Rename the comment in P0.15. Do not delete the walker and do not build the paper’s consume-ready frame table. The theorem excludes left recursion and predicates. ANTLR grammars have both. |
| Fuel-free visited-nonterminal set, including non-tail left recursion | `ClosureVisitedSet` is a configuration busy set. The rule-index spine is not consulted on BFS waves 0..16. `addState` / `removeState` / `defineDecisionState` null `staticSummary` without clearing `ATNState.noPredClosure`. `invalidateClosureTables` clears those memos only while `staticSummary != null`, so a mutation after the summary was already dropped leaves the old memo in place. | P0.12 puts the configuration busy set on every rule push. P0.16 invalidates the memo in constant time per structural edit. Neither package is CoStar’s set \(V\), and neither adds fuel or `stackScore`. |
| Raw Java `_localctx` sets `isCtxDependent` | The scan does set the bit, for every target, including on a backslash or an inconclusive comment. That changes which predicate closure collects. | P0.2 reverts the bit. The scan becomes a Java-only warning. `ActionSplitter` stays the only writer. This is the opposite of the roadmap’s BP-3.1, and it is the sound one: flipping the bit changes predictions. |
| Warn when a predicate sits after a token or an action | `PredicatePurityAnalyzer.check` exists. `Tool.process` never calls it. | P0.10 wires the warning, or deletes the analyzer. The runtime still assumes the predicate true during prediction and evaluates it on the committed alternative. |
| Cross-stage predicate memo and a parser predicate tree | `PurePredicateMemo` caches every context-independent predicate, including ones that assign or read parser fields. `PredDecisionTree` re-evaluates at most four context-independent atoms and does not store booleans. | P0.5 keeps the tree and reduces the memo to a closed allow-list. Do not cache booleans on a shared `DFAState`. |
| `PureSemanticSpec` as store-isolated speculation | It is a post-parse callback. MSLL ignores grammar predicates and actions, then validates the finished tree. There is no rollback. | P0.8 and P0.15 say so. Do not call it from inside the speculative token loop, and do not describe it as the predicate evaluator. |
| SoA tokens, 16 bytes, `LA(1)` never allocates | `TokenList` has two `long`s per packed slot and a lazy `CommonToken`. The hot `CommonTokenStream` frontier still allocates an on-channel `CommonToken` before the parser decides the token is worth keeping. A packed slot plus that object is larger than an object-mode slot. | P1.1 and P1.2 are one contract. `LA` does not allocate. A stream whose every token is immediately an object stays in object mode. `-> skip` allocation must not rise. The roadmap’s 95 MB and 144 MB figures are not measurements of this tree. |
| Verbatim++ dead-horizon, O(n) maximal munch | The table records non-accept self-loops. The quadratic case is an accepting self-loop plus a failed longer continuation. The early break can hand `Lexer.recover` a different index, and recording a horizon clears `fastStringReady` for the rest of the file. | P0.7 turns the break off, stops allocating the table, and stops clearing `fastStringReady`. A later memo needs the accepting-self-loop fixture and an identical recover index. |
| Deferred `sync` on a non-nullable `LL1AltBlock` | Implemented. Loops, optionals, and epsilon blocks still sync first. Loop-back recovery consumes until FOLLOW. | P1.5 locks the existing transform and does not extend it. |
| Lazy terminal leaves, including an operator after a rule child | The first rule child locks a plain `SmallChildList`. A later terminal is an eager `TerminalNodeImpl`. `set` / `remove` of a raw token returns a `TerminalNodeImpl` that is parented to the owner and is not the child. | P1.3 converts on the first terminal and makes the returned node parentless. No `int` token index in that package. |
| Keyless `ATNConfig[]` merge, `OpenAddressedHashSet` shrink, closure engines in `ThreadScratch` | `ConfigMergeTable` is that array. A dense `OpenAddressedHashSet.clear` above `OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY` allocates a new minimum table. A sparse clear leaves the large backing array in place. `ThreadScratch` already holds `EpsilonClosure` and `ReachComputation`. | Do not retune these without a profile that names the structure. The probe key stays `(state, alt)` plus semantic-context equality. |
| Grammar-adaptive interner shard count | `ConcurrentContextInterner` is still a fixed shard table. | Out of scope until a profile shows cold ATN memory dominated by that table. A smaller table that splits a deep context under parallel parsing is a functional change, not a free memory win. |
| `ResilientErrorStrategy` blocks the SAC `then` deletion | It blocks a fixed literal list. Closers are also anchors, so an extra `)` with no open `(` is not deleted. `}` can pop an open `(`. | P0.9. The keyword list does not grow. `DefaultErrorStrategy` stays byte-for-byte on deletion, FOLLOW union, and listener text. |
| `MSLLParserInterpreter`, O(1) fork, left recursion, `TestRig -msll` | The arena fork is O(1) in the tree. `isSuccess` does not require EOF. Predicates are epsilon. The spine is 64 bits. `-msll` runs only when the grammar argument ends with `.g4`; any other name ignores the flag and loads compiled classes. `GrammarParserInterpreter.visitDecisionState` also writes `outerAltNum` for left-recursive alternatives, so the interpreter fast loop must keep calling it. | P0.8. Do not bypass `visitDecisionState` to recover the roadmap’s “fast path when no breakpoint” idea. That override is not a pure breakpoint hook. |
| Direct `_errHandler` assignment skips `reportMatch` | `_consume` and the other match hooks compare `_errHandler` with `fastNoReportMatchHandler` and call `ensureErrorHandlerSynced` on the mismatch path. `setErrorHandler` refreshes the sentinels. | Closed. Do not add another compare on the hit path, and do not narrow the `protected` field. |
| Four OOPSLA gaps: non-EOF start rules, SLL hiding a real ambiguity, stage-1 mutation of the user store, predicates after the first token | Actions are not executed during closure. Hoisted predicates still run on SLL accept states. Post-token predicates are assumed true while predicting and run on the committed alternative. Two-stage SLL-then-LL is a user-selected `PredictionMode`, not an implicit pass. | Do not add an EOF anchor, a store snapshot, or predicate-oblivious SLL to close those four bullets. P0.5 bounds the memo. P0.10 warns about the dropped predicate. `LL_EXACT_AMBIG_DETECTION` remains the mode that reports the ambiguity SLL would otherwise hide. |

---

## 4. Phase 0 — correctness

Land every package in this phase before any package in Phase 1. Each package lists the files an implementer should expect to touch, the change, and the oracle. Line numbers drift. Search for the method names.

### P0.1 — Stop certifying callee predicates as LL(1)

**Defect.** `StaticLL1Analyzer.walkFresh` lets the under-approximation (`seeAll == false`) traverse `AbstractPredicateTransition` once the depth is no longer the decision site. `computeFirst` and `computeFollow` copy those sets into `firstUnder` and `followUnder`. `seedDecisions` then writes a permanent alternative. `adaptivePredict` returns that byte and never builds a DFA or evaluates the predicate. A context-dependent `{false}?` inside a callee, and a precedence predicate inside a callee that is the only path to a token, are both in this hole. A predicate written on the decision alternative itself is already excluded.

**Change.**

- When `seeAll == false`, do not traverse any `AbstractPredicateTransition`, at `DEPTH_ZERO`, `DEPTH_CALLEE`, or `DEPTH_CALLER`, including edges reached from `computeFirst`, `computeFollow`, and a copied `firstUnder[callee]`.
- The one exception stays the existing arm: `PrecedencePredicateTransition` with `minPrecedence >= 0` and `depthKind == DEPTH_ZERO`. That arm is only the precedence-table walk.
- When `seeAll == true`, keep traversing semantic and precedence predicates as epsilon, except that same precedence arm. The over-approximation continues to assume predicates true.
- `computeStateNextBits` calls `walkFresh` with `seeAll == true` and writes `stateNextBits`. `DefaultErrorStrategy.syncCore` and `ParserDiagnostics.isExpectedToken` (and through it `singleTokenInsertion`) treat `stateAcceptsToken` as “expected.” P0.1 must leave `firstOver`, `nullOver`, `followOver`, and `stateNextBits` unchanged for a token that is reachable only by assuming a predicate true. A tighter over-approx here changes default sync and default single-token insertion.

**Oracle.** Grammar shape `s : p | INT ; p : {getContext() != null}? ID ;`.

- `getStaticLl1Alt` for `ID` is `0`, not `1`. The same holds for a precedence predicate in the callee that is the only path to the token, on every precedence row.
- On a fresh ATN, before any `execATN` learning, `tryFastLl1` and the `ll1Dense` hit inside `adaptivePredict` do not return that alternative.
- The slow path may still return it. Closure already takes a context-dependent predicate without conjoining it once depth leaves the decision. That is existing ALL(*). The test must not require the slow path to reject the alternative.
- A depth-0 `{false}?` on the decision alternative stays uncertified.
- A token reachable only through a semantic predicate is still `stateAcceptsToken` and still `isExpectedToken`. `syncCore` on an exact `DefaultErrorStrategy` does not enter `syncRecover` for that token, and `singleTokenInsertion` does not lose it. The listener text of `DefaultErrorStrategy` stays the same on that input.

**Files.** `StaticLL1Analyzer.java`, `TestATNStaticSummaryAndLL1.java`, and a parser-level test next to the existing LL(1) prediction tests.

### P0.2 — Stop letting a Java identifier scan flip `isCtxDependent`

**Defect.** `UseDefAnalyzer.actionIsContextDependent` ORs a lexical scan for `_localctx`, `_ctx`, `getContext`, `getRuleContext`, and `getInvokingContext` into the ATN bit. The bit changes whether closure at non-zero depth collects the predicate, so it can change the predicted alternative. The scan also returns true on a raw backslash, a text block, or `\u` inside a comment, even when none of those names occur. It runs for every target.

**Change.**

- `ActionSplitter` is the only writer of `isCtxDependent`.
- Add a distinct warning, Java target only. Text: a raw `_localctx` (and the other four names) is evaluated with a null local context while `isCtxDependent` is false, so a dereference can throw; the spelling that sets the bit is `$ctx` or a label. An inconclusive scan warns and does nothing else.
- Add `JavaIdentifierScanner.referencesParserContext`. It is the only copy of the five names. `UseDefAnalyzer` uses it for the warning and does not write `isCtxDependent`. `hasGrammarRawCtxPredicates` and `analyzeActionChunks` call it instead of inlining another list. An inconclusive scan must not disable deferral for the whole grammar. The guard changes when `Parser._ctx` is installed. It does not make a raw `_localctx` safe inside `sempred`.

**Oracle.** `foo.getContext()` and a name inside a string or a comment do not set the bit. A predicate that is only a raw `_localctx` dereference warns and stays `isCtxDependent == false`. A `$ctx` predicate stays context-dependent. A non-Java target does not run the scan. An inconclusive scan does not disable deferred context for the whole grammar. Do not use “the predicted alternative is unchanged” as the acceptance test. The deferral guard still moves `enterRule` for a grammar whose predicate text contains a strict `_localctx` / `_ctx` / `getContext()` match, and a predicate that reads `Parser._ctx` can observe that move. The bit itself stays whatever `ActionSplitter` wrote.

**Files.** `UseDefAnalyzer.java`, `JavaIdentifierScanner.java`, `JavaOutputModelOptimizer.java`, `ErrorType.java`, `TestPredicatePurityAndUseDef.java`.

### P0.3 — Publish `ll1Dense` as one record

**Defect.** `byte[] ll1Dense`, `ll1Stride`, and `ll1NumDecisions` are plain fields. A reader can observe a new array with a stale stride. `clearDFA` fills the live array. `execATN` stores a learned alternative with no `!useContext` test on the non-precedence path and can overwrite a static `0xFF`. A full-context answer then occupies the global cell for every other stack, which skips the SLL-to-LL retry ALL(*) uses for a stack-sensitive conflict. `ensureStaticLl1Seeded` runs after the first slow prediction of any decision and copies the whole template. The comment that says this preserves each decision’s first DFA edge is false.

**Change.**

- Replace the three fields, as observed by the hot path, with one volatile record `(byte[] dense, int stride, int decisionCount)`. The hit path loads that record once and indexes with its stride and length. No lock on the hit path. A stale `0` is a miss and falls through to the DFA.
- `clearDFA`, static seeding, any stride change, and any `LL1Table` update that would change a non-zero slot — `put`, `replace`, and `remove` — publish a new array in that record. They do not `Arrays.fill` an array a reader already holds, and they do not store a different alternative into a live non-zero slot.
- Learning is a slow-path check-and-set under `ll1Lock`. It is the only in-place write, and only into a slot that is still `0`. The accept must be SLL (`!useContext`), the accepting configuration set must not have dipped into outer context (`getDipsIntoOuterContext()` is false), and that set must have no semantic context. “Outer context did not shrink” (`outerContext == remainingOuterContext`) is a different test and is not sufficient: SLL routinely dips into global FOLLOW without shrinking the invoking context. Learning never overwrites a non-zero byte, including `0xFF`. Two racers cannot publish two different alternatives into a live cell.
- `ATN.LL1Table` stays `protected final ConcurrentMap<Integer,Integer>`.
- The record type and its publication live on `ATN`. `ParserATNSimulator` keeps the one store inside `execATN` and does not gain a second LL(1) subsystem. Section 1.1 is the size bound.
- Keep global seed-on-first-slow-prediction, and run it only after P0.1. Do not switch to per-decision seeding in this change. Rewrite the comment: one slow prediction merges the entire template and does not preserve each decision’s first DFA edge.

**Oracle.** Two threads share one ATN. One loops `adaptivePredict` on a fixed `(decision, token)`. The other loops `clearDFA` and `LL1Table` updates. Every returned alternative is `0` (a miss), the single expected alternative, or a `NoViableAltException` for a seeded reject. A third alternative fails the test. A full-context accept does not become the SLL answer for a different stack. An SLL accept whose configurations dipped into outer context does not occupy the shared cell. Extend `TestConcurrentIntIntMap` or the existing LL(1) concurrency test. Re-run the LL(1) hot-path microbenchmark. One extra volatile load per decision is the budget.

### P0.4 — Publish the ASCII self-loop mask as one snapshot

**Defect.** `DFAState.asciiSelfLo` and `asciiSelfHi` are non-volatile `long`s updated under `synchronized (this)`, including a clear when a self-edge is replaced. A non-volatile `long` write is two 32-bit writes. `CodePointLexerRunner` reads the mask and skips every ASCII code point whose bit is set. A torn or stale-superset mask emits the wrong token. Two volatile `long`s would each be atomic and would still publish a pair that never existed. `asciiSelfSealed` is cleared in the same critical section and is read again after the scan.

**Change.**

- One immutable snapshot (`final long lo`, `final long hi`, `final boolean sealed`) stored through one volatile reference at the end of the existing `synchronized (this)` in `setTarget` and in `initStaticAsciiSelfLoop`.
- Delete the separate plain `hasAsciiSelfLoop` boolean as a second racy read. The runner derives the gate from the snapshot it just loaded.
- `CodePointLexerRunner` loads the reference once on entry to the state, copies `lo` and `hi` into locals, and scans with the loop it already has. The sealed check after the scan uses that same snapshot. `execString` and `execBuffered` call one private helper for that load. They do not each read the mask fields.
- No volatile load inside the character loop. `DFA.fastSkipLo` is already one volatile `long` and stays that way. Public getter signatures stay. The snapshot field may be private.

**Oracle.** Writer thread finishes `setTarget` (the volatile write is done). Reader thread then lexes a string of the demoted code point through `CodePointLexerRunner`. The token type matches a single-threaded lexer. A torn pair, or `hasAsciiSelfLoop == true` together with a cleared mask, fails. A clear that races inside the character loop is out of scope: the scan is defined to use the snapshot it loaded.

**Files.** `DFAState.java`, `CodePointLexerRunner.java`, `TestCodePointLexerRunner.java`, `TestStaticSelfLoopAndSoATokenStream.java`.

### P0.5 — Cache a predicate boolean only on a closed allow-list

**Defect.** `PurePredicateMemo` caches the boolean of any predicate with `isCtxDependent == false`, keyed only by `(ruleIndex, predIndex)`. That bit means the five Java names and `$` attributes were absent. `{n++ > 0}?` and a read of a parser field qualify. The class comment calls this CoStar++ single-evaluation. CoStar++ single-evaluation is sound for a pure function of the semantic tuple. Here the second stage can replay a boolean computed before another predicate mutated parser or lexer state. The memo also clears the outer decision’s table when a nested `adaptivePredict` runs at a different input index, and it stops claiming single-evaluation past 16 entries by simply calling the predicate again.

**Change.**

- The memo stays off unless, after ordinary comment and string skipping, the predicate text matches a closed allow-list and nothing else:
  - boolean literals combined with `&&`, `||`, `!`, and parentheses;
  - `_input.LA(<decimal integer>)` compared with `==` or `!=` to a decimal integer or to `Token.EOF`.
- No `LT`. No `getType`, `getText`, or any other call. No assignment, increment, or field read. An inconclusive scan is not cached. A user `Token` can override `getType`, so a `getType` test is not on the list.
- A predicate outside the list is re-evaluated. Its boolean does not change.
- Re-entrant `adaptivePredict` on the same thread uses a generation counter or a stacked table. It must not read, write, or `clear` the outer decision’s table.
- Capacity 16, `reportAmbiguities`, and a non-base simulator may call `sempred` twice. That is re-evaluation, and the comment must say so.
- `PredDecisionTree` stays a re-evaluation tree: at most four context-independent atoms, no precedence predicates, no context-dependent predicates, no booleans stored on the shared `DFAState`.
- Rewrite the `PurePredicateMemo` comment. It is a dedup filter for the allow-list. It is not a proof that the predicate is a function of an RHS semantic tuple.
- Move the allow-list match out of `ParserATNSimulator`. A package-private type owns the text check. The simulator calls it. `evalPredicatesFast` may still prefer a memo hit over the tree, but only for an allow-listed predicate. A predicate that fails the allow-list does not suppress `PredDecisionTree`. The `tree != null && memo == null` branch must not be the way a non-allow-listed predicate loses the tree.

**Oracle.** `{n++ > 0}?` and `{_input.LT(1).getType() == ID}?` are evaluated on every stage that reaches them. `{_input.LA(1) == 7}?` and `{true || false}?` are evaluated once across an SLL-to-LL failover at the same index. A nested `adaptivePredict` at the same index does not observe the outer boolean. Two threads sharing one `DFAState` get the alternative `PredDecisionTree.eval` computes for each thread’s own `sempred`. Extend `TestPredDecisionTreeAndMemo`.

### P0.6 — Keep verified consume off an overridden `enterOuterAlt`

**Defect.** `JavaOutputModelOptimizer.tryMarkVerifiedLL1FirstMatch` emits `_consume(state)`, which consumes `LT(1)` with no type test. `enterOuterAlt` is public, not final, and sits between the LL(1) dispatch and that consume. A subclass or `@parser::members` override that consumes or seeks feeds the next symbol to an unchecked consume. Previously `_match` rejected it and recovered.

**Change.**

- Do not modify the bytecode of `_consume(int)`. No `ClassValue.get`, no type test, and no new branch inside it.
- In the `Parser` constructor, the same `ClassValue` pattern already used for `createTerminalNode` sets a `final boolean` that is true when `enterOuterAlt` is the method declared on `Parser`.
- Verified sites call a new `protected final Token _consumeVerified(int state, int ttype)`. The method stays at or under 35 bytes. The signed shape is:

```java
protected final Token _consumeVerified(int state, int ttype) throws RecognitionException {
    if (defaultEnterOuterAlt) {
        return _consume(state);
    }
    return _match(state, ttype);
}
```

- Do not inline the type test into `_consumeVerified`. Confirm the size with `javap -c -p`. If a local edit pushes it over 35 bytes, outline `_match` and keep the flag test plus the `_consume` call.
- `Java.stg` emits `_consumeVerified` at sites that are marked verified today. Non-Java templates do not emit it. `supportsVerifiedLL1Consume` stays false on `Target` and true on `JavaTarget`.

**Oracle.** A parser subclass whose `enterOuterAlt` consumes one extra token, grammar `s : A | B ;`, input that is legal for `A` only after that consume, recovers with the same exception type and the same consumed span as `-Xforce-atn` (or as `JavaTarget` with `supportsVerifiedLL1Consume` false). An unoverridden `enterOuterAlt` still executes type-check-free `_consume`. Add the case beside `TestToolCodegenOptimizations`.

### P0.7 — Turn the dead-horizon early break off

**Defect.** `CodePointLexerRunner` records a failed non-accept self-loop and can break before the scan reaches the real failure index. `Lexer.recover` then consumes from that index. The quadratic maximal-munch case is an accepting self-loop followed by a failed longer continuation, which this table does not memoize. `recordDeadHorizon` also clears `fastStringReady` for the rest of the simulator lifetime, so one long failure moves every later token off `execString` even if the break is deleted. The existing test checks a token sequence on a short input whose expected tokenization is linear without a horizon. The dissertation’s Verbatim++ result is a derivative memo with a different structure. This table is not that result.

**Change.**

- Disable the early break.
- Stop allocating the horizon table and stop clearing `fastStringReady`.
- Do not add an accepting-self-loop memo in this change.
- Add a fixture whose self-loop state accepts (`ID` over `[a-z]`, plus a longer rule that shares those characters and fails). Record the step count and the token stream against an unguarded lexer. The break stays off. A later patch may enable a real memo only when that fixture’s tokens match and the step count drops, and a no-accept failure still feeds `Lexer.recover` the same index as the unguarded scan.
- ASCII self-loop scanning (P0.4) stays. This package does not delete it.
- Delete Verbatim++ and O(n) claims from comments and from `doc/optimized-fork.md`.

**Oracle.** The new fixture’s token stream matches the unguarded lexer. `fastStringReady` remains true after a long failed extension. `TestStaticSelfLoopAndSoATokenStream` still passes.

### P0.8 — Make MSLL say when it did not parse the input

**Defect.** `MSLLParserInterpreter` records a completion when the start-rule frame returns, including when on-channel tokens remain. `MSLLResult.isSuccess` does not require EOF. The 4096 stack cap drops alternatives, including a greedy-first alternative, and can still return success. `PREDICATE` and `ACTION` transitions are followed as epsilon, so a `{false}?` alternative survives. The cycle guard is one `long`, so `ruleIndex >= 64` is invisible. A deterministic root failure records no death trace. The class comment promises full ANTLR 4 left recursion and LL(*).

The interpreter is not a `Parser`. It has no `sempred`, no predicate registry, and no invoking context. Calling `sempred` would run user code on stacks that are about to die. Killing every predicate edge would also reject `{true}?`.

**Change.** Behavior changes here are allowed because `MSLLParserInterpreter`, `MSLLResult`, and `ConflictDeathTrace` are new in this commit.

- `isSuccess` is true only when the start rule reduces and `LT(1)` is EOF. Do not require an EOF alternative in the grammar. The existing precedence expression test has none and must stay green. A prefix reduction while a real token is pending is not a survivor.
- If the cap drops any alternative, set `truncated` and force `isSuccess` false for the whole parse. Trees may still be returned for debugging. `isAmbiguous()` is not authoritative when `truncated`.
- If the ATN contains any `Transition.PREDICATE` and the caller did not pass an explicit evaluator, refuse to start: `isSuccess` false, a distinct reason (`semantic predicate not supported`), no tree. Check the dispatch path and the EOF-completion walk, or refuse before either runs. Do not call `Parser.sempred`. If an evaluator is passed and returns false, kill that stack only. `PureSemanticSpec.validateAlt` is not that evaluator. It still runs after the tree is materialized, with no rollback.
- `ACTION` edges stay skipped. Do not execute them and do not refuse the grammar because it contains an action. Say so in the class comment.
- `PRECEDENCE` transitions stay evaluated against the precedence stack. They are not epsilon and they do not refuse the grammar. A positive `getStaticPrecedenceLl1Alt` may dispatch that one edge only when the edge is not a precedence guard, or when the guard holds at the current precedence. If the chosen edge is a precedence guard and the guard fails, fall through to the sibling fork. Do not kill the stack on that failure while untried siblings remain. `LL1_NO_VIABLE_ALT` still drops the stack: the table already says no alternative accepts the token.
- Replace the `ruleIndex < 64` mask with a `BitSet` over every rule index, matching the high-rule handling already in `ParserInterpreter`.
- On zero survivors, keep every trace, including a death for the unforked root (`forkDecision` may stay `-1`). Add a farthest-death query (maximum `deathTokenIndex`). Do not reorder the list. The existing fork test reads `get(0)`.
- Narrow the class comment to this behavior. MSLL is not the generated-parser path and is not installed as `Parser`’s interpreter. Do not remove `parse`, `parseAndEvaluate`, or `isSuccess`.
- Refuse predicate grammars at the start of `parseInternal`, before `dispatchTransition` and `expandEofCompletions`. Delete the predicate-as-epsilon arm in both switches so they cannot drift. Do not add a third transition switch. Moving `appendTreeEvent` / `pushCallFrame` / `pushPrecFrame` into a package-private arena type is allowed when it keeps the EOF rule and the cap rule visible in `parseInternal`. The move must not change stack identity or event order.

**Oracle.** `s : A ;` on input `A B` is not success. `setMaxActiveStacks` small enough to drop alternative 1 while alternative 2 also matches yields `truncated` and `isSuccess == false`. A grammar with `{false}?` on one alternative of an ambiguity refuses to start when no evaluator is passed. A 70-rule grammar whose rule 64 is left-recursive through epsilon is detected by the spine. The existing precedence tree `(e (e 1) + (e (e 2) * (e 3)))` still builds and still reduces to 7. A precedence decision whose static byte names an alternative that fails at the current precedence, while another alternative matches the same token, still parses that other alternative. `TestRig -msll` on a `.g4` still bypasses `GrammarParserInterpreter`. `TestRig -msll` with a grammar argument that does not end in `.g4` prints a usage error and does not load compiled classes. Do not route `GrammarParserInterpreter` around `visitDecisionState`: that override writes `outerAltNum` for left-recursive alternatives, which the direct loop would skip.

### P0.9 — Repair opt-in recovery without touching the default

**Defect.** `pairDelimiters` puts every closer into the anchor bitset, and `singleTokenDeletion` returns null for every anchor. The unclosed-opener check never gets to allow a correct deletion of an extra `)` or `}`. `consumeUntil` lets `}` pop an open `(` by searching outward. Two tests lock both bugs: `TestATNStaticSummaryAndLL1` (“anchors include closers”) and `TestResilientErrorStrategy` (a `}` unwinds a `(`). The SAC sentence `if then print("that") end` is not parsed. The keyword list is a fixed set of literals. It is not the labeled recovery relation in the SAC paper.

**Change.** `ResilientErrorStrategy` stays opt-in. `Parser` still constructs `DefaultErrorStrategy`. Do not edit `DefaultErrorStrategy` deletion, FOLLOW union, base `consumeUntil`, or any default message. That class is 997 lines after this commit. This package adds no lines to it. The closer rule and the unwind rule live entirely in `ResilientErrorStrategy`.

- Closers are not anchors. Deletion of a closer is refused only by the existing unclosed-opener check.
- Unwind pops only when the closer equals the top expected closer. It does not search outward and it does not change depth on a mismatched closer.
- Update both locking tests in the same change.
- Keep the existing English literals as anchors. Do not add keywords.

**SAC oracle.** A real parse, not a direct `singleTokenDeletion` call. Grammar shape `if expr then expr end`, where `expr` can start with the body token and cannot start with `then`. Input `if then print("that") end`.

1. `ResilientErrorStrategy` reports one syntax error.
2. A terminal `then` remains in the tree between `if` and the body. The body is not the condition.
3. No message of the form `missing 'then' at 'end'`.
4. The body token is in the tree on the `then` branch.
5. The same input with an exact `DefaultErrorStrategy` still reports two errors: extraneous `then`, and missing `then` at `end`.
6. Do not require the PEG wording “expected a condition after 'if'.” A single mismatched-input diagnostic passes when (1)–(4) hold.

Also: an extra `)` or `}` with no open opener is deleted once, one error, and the tokens consumed match `DefaultErrorStrategy` on that input. A closer with a matching open frame is not deleted. A literal keyword that is not in `isStructuralAnchorLiteral` (`while` or `return`) is still deleted when `LA(2)` is expected.

**Residual, written into the class comment, not fixed in this change.** An opener that exists only as a child of a subrule is invisible to the frame scan. A recovery set that stops at the inner frame can still drop an outer FOLLOW token. This package does not implement the paper’s `stmtb` loop-stay rule, labeled failures, or PEG recovery expressions.

### P0.10 — Emit the ignored-predicate warning from the tool, or delete the analyzer

**Defect.** `PredicatePurityAnalyzer.check` is called from its unit test and not from `Tool.process`. A normal compile of `s : A {true}? B | A C ;` stays silent. The runtime still assumes that predicate true during prediction, which is classic ALL(*), and the user is not told. When `check` is called, the walker stops at `RuleStopState`, so a predicate after a rule call in the same alternative is missed, and a callee’s own left-edge predicate is reported against the caller. The diagnostic has a null token, so it has no line or column.

**Change.** Either wire `ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION` from the semantic pipeline, or delete the analyzer until that call exists. Severity stays `WARNING`. Do not renumber existing `ErrorType` ordinals.

The walker that ships:

- follows `RuleTransition.followState` only inside the decision’s rule;
- does not attribute a callee’s left-edge predicate to the caller;
- attaches the `PredAST` so the warning has a location;
- says the predicate is not used while predicting that decision. It does not say the committed alternative will skip it. The committed alternative still evaluates a predicate it reaches.

Do not reuse this error code for the raw-identifier warning from P0.2.

**Oracle.** `Tool.process` on `s : A {true}? B | A C ;` warns, with no direct `check` call in the test. `A r {p}? B | A C` warns. A callee’s own left-edge `{p}?` does not warn as if it belonged to the caller. A predicate that closure still collects at depth 0 does not warn.

### P0.11 — Attach an expected-token accessor to a static reject

**Defect.** `throwStaticNoViableAlt` stores `s0.configs` or `ATNConfigSet.EMPTY_READONLY`. When the DFA start state is null, a static reject of `C` on `A | B` carries an empty dead-end set. `DefaultErrorStrategy.reportNoViableAlternative` does not print expected tokens. It prints `no viable alternative at input` plus the quoted span. Changing the dead-end configs therefore does not change the listener string, and it must not be used as an excuse to rewrite the reporter.

**Change.**

- Do not edit `reportNoViableAlternative`, `reportInputMismatch`, `reportMissingToken`, `reportUnwantedToken`, `singleTokenDeletion`, `singleTokenInsertion`, or `ParserDiagnostics.isExpectedToken`.
- When the throw is a `0xFF` certificate and `s0` is null, an accessor on the exception returns the over-approximation next-token set for that decision. For `A | B` rejecting `C`, the accessor returns `A` and `B`. If the summary is missing, the accessor returns empty.
- The set does not decide whether to throw. The dense byte already did.
- A predicate-guarded token that the over-approximation can see stays in the set. The set is not claimed to equal `LL1Analyzer` on predicate or precedence grammars.

**Oracle.** The accessor returns `{A, B}`. `notifyErrorListeners` still receives exactly `no viable alternative at input` plus the quoted offending span, with no `expecting` clause.

### P0.12 — Consult a configuration busy set on every rule push

**Defect.** The “fuel-free active spine” drops a recursive push of a rule index that is already on the spine, and it is not used on the SLL BFS hot path. BFS waves `0..16` enqueue rule edges with no cycle check. After that, `isFreshBfsCycle` scans at most 128 singleton frames and returns false when the top context is an `ArrayPredictionContext`. An indirect left-recursive cycle in that shape does not terminate, or it drops a nullable follow that only the second entry would contribute. CoStar reports re-entry as an error and proves the error absent only for grammars that are not left-recursive. A comment that says the spine guarantees termination on every unrewritten left-recursive ATN oversells both the code and the theorem.

**Change.**

- On every rule push, including BFS waves `0..16` and tail calls, consult a busy set keyed by `(state, alt, context, semantic context)`. The check sits on the push in `EpsilonClosure`. It is not a new regime in `EpsilonClosureColdOps`. If the push would carry `EpsilonClosure` past 1000 lines, extract the BFS worklist under its own name rather than adding another cold-ops file. Section 1.1 records why `ColdOps` is not that name.
- A rule-index bitset may add drops. It may not replace that key. A drop is safe only when the busy set has already recorded the same key.
- Do not drop a nullable follow that exists only on a second entry.
- Do not add `stackScore`. Do not add a fuel parameter.
- Do not delete the dynamic rule-stop walker. `sllEmptyReturns` stays the one-hop `EMPTY_LOCAL` memo it is, and P0.15 renames the comment.

**Oracle.** An indirect left recursion whose contexts merge into an `ArrayPredictionContext` returns. A full-context closure of `A : B A | 'a' ; B : ;` still contains the configuration that consumes `'a'`. The existing mutual-recursion test that sees terminals `'a'` and `'b'` stays green. A timeout fails the test. No microbenchmark is required.

**Files.** `EpsilonClosure.java`, `EpsilonClosureColdOps.java`, `ClosureVisitedSet.java`, `TestEpsilonClosureAndLeftRecursion.java`.

### P0.16 — Drop a closure memo when the ATN structure changes

**Defect.** `EpsilonClosure` prefers `ATNState.noPredClosure` over `ATNStaticSummary.getNoPredClosure` whenever the field is non-null. `addState`, `removeState`, and `defineDecisionState` assign `staticSummary = null` and leave those fields set. `invalidateClosureTables` clears them only inside `if (staticSummary != null)`, so a transition edit that happens after the summary was already dropped does not clear them either. The next parse rebuilds a summary and then applies the memo from the previous structure. Clearing every state inside `addState` would also be wrong: deserialization calls `addState` once per state, and a full scan there is quadratic in the number of states.

**Change.**

- Add an `int` epoch on `ATN`, incremented on `addState`, `removeState`, `defineDecisionState`, and `invalidateOptimizedSnapshot`. Incrementing is the whole structural edit. Do not walk `states` inside `addState`.
- Store the epoch beside `noPredClosure`. `EpsilonClosure` uses the cached summary only when the stored epoch equals `ATN`’s epoch. A miss recomputes through `getNoPredClosure` and stores the new epoch.
- `invalidateClosureTables` may still null the summary. It does not need to touch every `noPredClosure` once the epoch check is in place. A reader that already holds a `NoPredEpsilonSummary` object from before the edit must not apply it after the epoch changes.
- `ATNDeserializer` calls `addState` once per state, before any `noPredClosure` exists. The epoch increment on that path stays proportional to the number of states. The stale memo appears only when a state is added, removed, or a transition is edited after a closure has already cached `noPredClosure`. This package is that invalidation. It is not a new closure algorithm.

**Oracle.** Close an epsilon chain, then add a transition or remove the state the memo names, then close again. The second closure follows the edited graph. A counter on `addState` during deserialization of a grammar with more than one state stays proportional to the number of states, not to its square. An untouched ATN returns the same closure targets as before this package.

**Files.** `ATN.java`, `ATNState.java`, `EpsilonClosure.java`, `TestEpsilonClosureAndLeftRecursion.java`.

### P0.13 — Publish structural tokens with their vocabulary

**Defect.** `getStructuralTokens` writes two volatile fields, tokens then vocabulary. Two threads calling it with different `Vocabulary` instances can observe vocabulary A with tokens built for vocabulary B. `ResilientErrorStrategy` then protects the wrong delimiters.

**Change.** Publish one immutable `(StructuralTokens, Vocabulary)` pair through one volatile write. The return type stays `StructuralTokens`.

**Oracle.** Two threads, one summary, two vocabularies with different delimiter literals. Every returned pair matches the vocabulary that was requested.

### P0.14 — Clear a root’s `lastConsumed` after the root is installed

**Defect.** `lastConsumed = null` is open-coded on several entry paths. A root entry that forgets it reports the previous parse’s last token as this root’s `stop` when the rule matches empty. `clearRootLastConsumed` reads `_ctx.parent` and throws if `_ctx` is null.

**Change.**

- Call `clearRootLastConsumed` only after `_ctx` is the non-null root being entered.
- `enterRule` / `addContextToParseTree` already have `_ctx` set. The parent-null branch calls the helper.
- `enterRecursionRule` and `_initRecContext` currently clear before `_ctx` is assigned. Move the clear to after that assignment, then call the helper.
- Leave `reset` as it is. It sets `_ctx = null` and then clears unconditionally. The helper would throw.
- Leave `_restoreContext` unchanged on every branch. Do not call the helper from it. A non-null parent can itself be a root of a rule that is still open, and clearing `lastConsumed` there drops that rule’s stop token. The null-parent clear that is already in the method stays as written.
- Leave `pushNewRecursionContext` as it is. `lastConsumed` is the previous context’s stop token.

**Oracle.** On one parser instance, parse a non-empty rule, then an empty root rule, without constructing a new parser. The empty rule’s `stop` is not the previous rule’s last token. `TestRound2RuntimeBehaviorCoverage` is the place.

### P0.15 — Make the documents describe this tree

Rewrite these claims. They are false on this commit and they stay false after Phase 0, except where a package above changes the code and the comment must follow the new code.

In `doc/optimized-fork.md`:

- `ATN.PureEpsilonClosure`, `TrackedLongHashSet`, and the 6-slot `intraRuleBusyByRegime` are gone. The replacements are `ATNStaticSummary.NoPredEpsilonSummary` and `ClosureVisitedSet`.
- Dense value `255` is `LL1_NO_VIABLE_ALT`. Alternatives above 254 spill to `ll1Overflow` only when the dense slot is `0`. `adaptivePredict` throws on `255`.
- Static LL(1) seeds are merged by `ensureStaticLl1Seeded` after the first slow prediction, not at deserialization, and not inside `clearDFA` as a per-decision first-edge preservation. There is no `dfaEpoch` field. The per-DFA counter is `DFA.clearEpoch`.
- Delete the sentence that closure is fuel-free for every left-recursive ATN.

In code comments and class javadoc:

- `sllEmptyReturns` is a one-hop, predicate-blind `EMPTY_LOCAL` memo. It is not CoStar §3.5. Keep the dynamic walker.
- `PurePredicateMemo` is the P0.5 allow-list, not CoStar++ single-evaluation.
- `PureSemanticSpec` is a post-parse callback. It does not snapshot parser state and it does not validate speculative alternatives.
- `PredicatePurityAnalyzer` reports predicates that prediction will not consult. It is not a CoStar++ completeness boundary.
- `MSLLParserInterpreter` says what P0.8 implements.
- `PredDecisionTree` re-evaluates at most four context-independent atoms. It does not say those atoms are pure.
- Dead horizon is not Verbatim++ and is not an O(n) bound. After P0.7 the early break is off.
- `EpsilonClosureColdOps` is a cold-path spill that keeps `EpsilonClosure` under 1000 lines. Its header does not claim CoStar termination or CoStar++ pruning.

Add a one-paragraph banner at the top of `doc/allstar-8-papers-architectural-analysis-and-roadmap.md`: that note audits `1004a03`, and `doc/optimization-plan-34f440ee.md` is the spec for work after `34f440ee`.

Do not un-publish methods in the documentation pass. These new types are not a supported stability contract, and P0 does not need a binary break against in-tree callers.

---

## 5. Phase 1 — measured follow-on work

Start Phase 1 only after Phase 0 is green. Each package ships only when its own oracle holds. A throughput win does not excuse a hash mismatch.

**Corpus gate**, unless a package names a stronger oracle. The same Groovy protocol as `doc/perf-reports/performance-verification-report-vs-6acfb28-20261210.md`: paired isolated JVMs, allocation and throughput. Report `-> skip` grammars and `channel(HIDDEN)` grammars separately, and `buildParseTrees` on and off. Ship only when token-stream and parse-tree hashes match and `-> skip` allocation does not rise. HIDDEN allocation may drop. flap’s megabytes per second and Vo et al.’s Rust megabytes are not the bar. The 2026-12-10 geometric mean describes an earlier wave. It is not the speedup of this commit’s token list.

The 2026-12-10 report measured lexer allocation at 285.64 MB/loop with a 0.00% change. It does not measure `TokenList`, `LazyTerminalChildList`, or `ConfigMergeTable`. Do not quote the older roadmap’s 95 MB, 144 MB, or 1,244.52 MB targets as measurements of this tree.

### P1.1 and P1.2 — One token-stream contract

Taken separately, “`LA(1)` does not materialize” and “the on-channel frontier stays in object mode” contradict each other: the frontier allocates the `CommonToken` before `LA` returns. Implement both as this contract.

**Who allocates.**

- `LA(k)`, channel skips, and `seek` do not call `getFast` and do not allocate a `CommonToken`. They do not set `cachedLT1`.
- `LT(k)`, `consume`, a label that binds a `Token`, `get`, and `getHiddenTokens*` do allocate. Only `LT(1)` and `consume` set `cachedLT1`.
- `seek` sets `cachedLT1 = null`. It does not materialize the token at the new index.

**What `LA` returns.**

- On `CommonTokenStream`, the type of the same on-channel index that today’s `LT(1)` would use. Skip with `channelAtFast` / `typeAtFast`. EOF counts on any channel. Do not read `typeAtFast(p)` when `p` can sit on a hidden token.
- On `BufferedTokenStream` with no channel filter, `typeAtFast(p)` when `p` is in range.
- After a `WritableToken` mutation, `typeAtFast` and `channelAtFast` already prefer the object slot. A `setType` or `setChannel` on a materialized token is visible to the next `LA`. Do not add a second type cache.

**`consume` when `cachedLT1` was never filled.** If the caller already holds the on-channel token at `p` as `current`, advance with `channelAtFast` and materialize only the next on-channel token into `cachedLT1`. If `cachedLT1 == current`, keep today’s `consumeNonEOF` path.

**Frontier.**

- A fetch that exists only to answer `LA` uses `appendPacked` for every retained token, including on-channel. No `CommonToken`.
- A fetch that exists to return an object allocates that on-channel `CommonToken` and stores it with `appendFast`. Hidden tokens skipped to reach it stay packed, or are dropped when discard is on.
- `setup` stores an index and leaves `cachedLT1` null.

**So `-> skip` does not regress.**

- Do not call `promoteToPackedMode` merely because the lexer is eligible.
- `long[]` pages exist only after a real `appendPacked` (a hidden token, or an on-channel token fetched for `LA` and not yet returned as an object).
- A stream whose every token is immediately an object stays in object mode. It does not carry sentinel `long` pages under those tokens.
- `setDiscardOffChannelTokens` stays default false.

**Stay on the object path.** A custom `Token` factory, and a lexer that overrides `nextToken` or `emit`. A `TokenStream` that is neither `BufferedTokenStream` nor `CommonTokenStream` stays on the object path as well. `BufferedTokenStream` with no channel filter is on the contract above: `LA` uses `typeAtFast`, and an LA-only fetch uses `appendPacked`. No `TokenStream` signature change.

**Oracle.** The corpus gate above, plus: `get(i) == get(i)` after materialization; a `WritableToken.setType` is visible to the next `LA`; `getHiddenTokensToLeft` and `getHiddenTokensToRight` still see hidden tokens when discard is false; a `-> skip` grammar’s allocation does not rise.

### P1.3 — Lazy leaves for a terminal that follows a rule child

**Defect.** The first `addAnyChild` of a rule context locks a plain `SmallChildList`. A later terminal, such as the operator in `expr '+' expr`, is an eager `TerminalNodeImpl`.

**Change.** On the first `addRawTokenChild` of a `CommonToken`:

- If `children` is null, keep today’s `new LazyTerminalChildList(owner, token)`.
- If `children` is a `SmallChildList` and not already a `LazyTerminalChildList`, replace it with `new LazyTerminalChildList(owner)` and copy existing child references in order. No `materialize`, no parent rewrite.
- If `children` is any other `List`, keep `new TerminalNodeImpl`.

Listeners, error nodes, and an overridden `createTerminalNode` stay on the eager path. Do not store an `int` token index. That experiment waits until a profile after P1.1 still shows `CommonToken` as the wall, and it must keep `get(i) == get(i)`, parent, `WritableToken`, and listener order.

`List.set` and `List.remove` of a still-raw token return the previous element, which is no longer the child. `LazyTerminalChildList.materializeRaw` currently returns `new TerminalNodeImpl(raw, owner)`, so the returned node’s parent is the owner while `get` at that index is a different object. The returned node’s parent is null. `get(i) == get(i)` for the value that remains in the list is unchanged. Update the test that currently locks the parented return. Do not bump `modCount` on materialization.

Rule contexts with no terminals stay a 24-byte `SmallChildList`. Making every context lazy would add the owner reference on rules that never have a terminal.

**Oracle.** `expr '+' expr` does not allocate a `TerminalNodeImpl` for `'+'` until something calls `get`, `iterator`, or `getChild` on that slot. A listener, an error node, and an overridden `createTerminalNode` still allocate eagerly. Identity, parent, and child order match the eager tree. Corpus hashes match.

### P1.4 — Nullable LL(1) reject cells, from the over-approximation only

**Defect.** A nullable decision stores `0` for every token, including tokens outside FIRST and FOLLOW. Those decisions pay a full closure to rediscover a syntax error. Vermillion’s empty cell is Reject. `0` in this runtime also means conflict, unknown, EOF, and precedence, so it cannot be redefined as Reject.

**Change.** After P0.1, for a nullable, non-precedence decision, write `0xFF` only when all of the following hold:

- the token is outside `firstOver`;
- every alternative that `nullOver` says is nullable also has the token outside `followOver`;
- those three sets are the `seeAll == true` sets. Never `firstUnder`, `nullUnder`, or `followUnder`;
- the over-approximation actually traversed predicates as epsilon. If it skipped a predicate, do not emit the new byte for that decision;
- the decision is not a precedence row;
- the token is not EOF. EOF stays on the slow path. Do not add an EOF column and do not change `ll1Stride`.

`0` remains “not a certificate.” The existing non-nullable `C -> 0xFF` on `A | B` stays. A nullable alternative whose over-approx FOLLOW contains `B` must not be `0xFF` for `B`.

**Oracle.** Golden comparison against full `adaptivePredict`, not the throughput gate. Same alternative or same throw, on: a nullable `A |` with a token outside FOLLOW, a predicate-guarded nullable alternative, and a precedence rule. If `adaptivePredict` rejects because a predicate failed and the over-approximation still contains the token, the cell stays `0`. Do not emit `0xFF` to force the two results to agree. Any other disagreement means do not emit the byte. The Groovy gate still applies before the change is called a win. A false reject is invisible to an allocation number.

### P1.5 — Lock deferred sync, and do not extend it

Deferred sync stays limited to non-nullable `LL1AltBlock`s whose case labels equal `nextTokens`. Do not move `sync` into the default arm of star, plus, optional, or epsilon blocks. Loop-back recovery consumes until FOLLOW. That is not a one-token retry.

**Oracle.** Beside the existing `"x b d"` deletion-retry test, assert that a token which cannot be deleted throws `InputMismatchException`. Compile the same grammar three ways: deferred sync on with an exact `DefaultErrorStrategy`, deferred sync on with a subclass that overrides `sync`, and deferred sync off. Same error count, same exception type, same `start` and `stop`.

### P1.6 — Merge only duplicate MSLL stacks

After P0.8, `MSLLParserInterpreter` may merge two stacks when ATN state, call spine, precedence spine, input index, and `treeEventHead` are all equal. That is one derivation recorded twice. Same state and spine with a different arena head are two trees, and both survive. Do not merge on semantic value. Do not drop a distinct tree to keep the greedy-first one. Do not run this merge on the generated parser. The current dedup key mixes `branchId`. A merge that keeps `branchId` in the key merges nothing.

---

## 6. Order

| Step | Packages | Why this order |
| --- | --- | --- |
| 1 | P0.1, then P0.3 | A racy or global publish of a callee-predicate byte certifies the wrong alternative for every later decision. Fix the byte, then publish it. |
| 2 | P0.2, P0.5, P0.10 | The scan, the memo, and the warning are one predicate story. P0.2 lands before anyone rebuilds grammars against the flipped bit. |
| 3 | P0.12, P0.16 | Termination and the dropped nullable follow are independent of the LL(1) table. The closure epoch is independent of both and must not scan every state inside `addState`. |
| 4 | P0.6, P0.4, P0.7 | Codegen and lexer publication. No dependency on the predicate work. |
| 5 | P0.8, P0.9, P0.11, P0.13 | Opt-in interpreters and recovery. P0.11 uses the over-approx next-bits and does not change default text. P0.13 makes the vocabulary pair that P0.9 reads race-free. |
| 6 | P0.14, P0.15 | Root stop-token hygiene, then documentation that names the code Phase 0 actually left behind. |
| 7 | P1.1–P1.3 together | One token and leaf contract. Splitting them reintroduces the contradiction in section 5. |
| 8 | P1.4 | After P0.1, and only with the golden `adaptivePredict` oracle. |
| 9 | P1.5 | Test-only besides the comment. Can land with step 4 if the tests are ready. |
| 10 | P1.6 | After P0.8. Optional. |

Within a step, packages that do not share files may land as separate changes. P0.1 and P0.3 share `ParserATNSimulator` and `ATN` and should be reviewed as a sequence even if they are separate commits.

---

## 7. Verification

1. **Runtime and tool unit tests** on JDK 8, including every oracle named above. New tests fail on the current tree and pass after the package.
2. **`javap -c -p`** for `_consume` (unchanged), `_consumeVerified` (≤ 35 bytes), and the LL(1) hit path (no lock, one volatile get).
3. **HPPC boundary.** `TestHppcApiBoundary` stays green. No new `public` or `protected` signature mentions `com.carrotsearch.hppc`.
4. **Non-Java templates.** A grep of `*.stg` other than `Java.stg` shows no `_consumeVerified`, `_laAt`, or `verifiedLL1`.
5. **Default recovery golden.** The SAC input under an exact `DefaultErrorStrategy` still reports two errors after P0.9. Deferred-sync on and off agree on P1.5.
6. **Phase 1 corpus gate** from section 5, only for P1.1–P1.4. P1.4 additionally requires the golden `adaptivePredict` comparison.
7. **Concurrency smoke** from P0.3 and P0.4. These are stress tests with a fixed expected alternative, not benchmarks.

`doc/perf-reports/performance-verification-report-vs-6acfb28-20261210.md` is evidence for the pre-SoA lexer number 285.64 MB/loop. It is not evidence that this commit’s token list, lazy leaves, or merge table moved that number.

---

## 8. Out of scope

The following were considered and rejected. An implementation that adds them is out of spec.

- Full flap lexer/parser fusion, and any target stated as flap’s 2×–7× or 1359 MB/s, or as Vo et al.’s Rust memory figures.
- CoStar’s `stackScore`, a fuel parameter, and a true §3.5 stable-frame table in place of the dynamic SLL return walk.
- Predicate-oblivious SLL as the default `adaptivePredict`. Hoisted semantic predicates stay on DFA accept states. Users ship grammars whose hoisted `{…}?` is the disambiguator.
- Installing `ResilientErrorStrategy` or `MSLLParserInterpreter` as the default parse, or routing generated parsers through either one.
- Further open-addressing work on `ClosureVisitedSet` or `ConfigMergeTable` without a profile that names that structure on a real grammar.
- A throwing `else` on the compact two-alternative form, unless the `switch` form receives the same `default` in the same change. Both shapes fall through today.
- Any change to observable `DefaultErrorStrategy` recovery.
- Predicate booleans stored in any structure reachable from a shared `DFAState`.
- Evaluating Java actions, or `PureSemanticSpec.reduceAlt`, during SLL or during DFA construction.
- Growing `isStructuralAnchorLiteral` and describing the list as a port of Medeiros and Mascarenhas.
- PEG labeled failures, recovery expressions, or `stmtb` inside this plan’s P0.9 change.
- An `int` token-index leaf inside P1.1–P1.3.
- Per-decision LL(1) seeding inside the P0.3 change.
- A per-character volatile load on the ASCII self-loop scan.
- Turning `setDiscardOffChannelTokens` on by default.
- Marking `ATNStaticSummary`, `PredDecisionTree`, `MSLLParserInterpreter`, or `PureSemanticSpec` as a supported API in `doc/optimized-fork.md`.
- Setting `isCtxDependent` from a Java identifier scan. That is roadmap BP-3.1. It changes which predicate closure collects. P0.2 is the warning, and `ActionSplitter` remains the writer.
- Adding an EOF anchor, a parser-store snapshot between SLL and LL, or predicate-oblivious SLL in order to close the four OOPSLA bullets in section 3.1.
- Rebuilding `precedenceLL1`, moving `EpsilonClosure` into `ThreadScratch` again, shrinking `OpenAddressedHashSet` again, or resizing `ConcurrentContextInterner` by grammar size. The first three are already in this tree. The interner change waits on a profile.
- Bypassing `GrammarParserInterpreter.visitDecisionState` when `overrideDecision < 0`. The override also assigns `outerAltNum`.
- Walking every `ATNState` inside `addState` to clear closure memos. P0.16 is an epoch increment.
- Widening `SmallChildList`’s 8-bit `modCount`. The structural counter lives in the top 8 bits of `sizeAndMod` so the list stays 24 bytes. It wraps after 256 structural updates. A separate `int` would make the list 32 bytes. Fail-fast iterators are guaranteed only inside one wrap. Materialization does not bump the counter.
- A drive-by split of `ParserATNSimulator`, `LexerATNSimulator`, or `Parser` that only moves methods. Section 1.1 names the extractions that earn their keep: the LL(1) record stays on `ATN`, the predicate allow-list leaves the simulator, and `EpsilonClosure` does not gain another `*ColdOps` file.
- A new test class whose name is a review round or a commit hash. Oracles extend the behavior-named tests listed in section 1.1.

---

## 9. Residual limitations

These remain true after every package above. Comments, javadoc, and the fork document have to keep saying them.

1. **P0.1 does not make closure predicate-aware.** A context-dependent predicate in a callee can still be returned by full `adaptivePredict`. The static byte and the dense hit stay `0`. The generated alternative, or the callee’s own decision, is what evaluates `{false}?`. A positive byte is still not a Vermillion “all and only” cell.
2. **`0` is not Reject.** Conflicts, EOF, precedence rows, and tokens the over-approximation still mentions stay `0` and take the slow path. P1.4 adds nullable `0xFF` only from `firstOver` and `followOver`. FOLLOW is an over-approximation, so some real syntax errors stay on the slow path.
3. **Global seeding does not record each decision’s first DFA edge.** One slow prediction merges the whole template. That is intentional in P0.3.
4. **P0.2 does not make raw `_localctx` safe, and it is not prediction-neutral.** With `isCtxDependent == false`, `sempred` is still called with a null context. The warning says so. `$ctx` or a label remains the spelling that sets the bit. The deferral guard, on a strict identifier match, still moves `enterRule`. A predicate that reads `Parser._ctx` can see that move. An inconclusive scan does not trip the guard.
5. **P0.5 is a dedup allow-list.** It is not a proof that a predicate is a function of an RHS semantic tuple. Predicates outside the list are re-evaluated. Capacity 16, `reportAmbiguities`, and a subclassed simulator may call `sempred` twice.
6. **P0.6’s unchecked path** holds when `enterOuterAlt` is the method on `Parser` and nothing else between the LL(1) dispatch and the consume moves the input. The override bit is folded once in the constructor. It is not a per-token `ClassValue.get` inside `_consume`.
7. **P0.8 skips actions.** An explicit predicate evaluator that reads fields an action would have written can disagree with the generated parser. `isSuccess` means the input is exhausted. It does not mean the grammar contained an EOF alternative. `PureSemanticSpec` still runs after the tree is built, with no rollback.
8. **P0.9 is not the SAC algorithm.** Closers are no longer unconditional anchors, and the `if then` oracle is required. Openers that are not direct terminal children, and recovery sets that stop at the inner frame, can still escape or over-skip. The keyword list does not grow.
9. **P0.11’s accessor** is the over-approx next set for a certificate this analysis emitted. It is not `LL1Analyzer`, and it is not the `DefaultErrorStrategy` message.
10. **P0.12 is not CoStar’s visited-nonterminal set.** CoStar errors when a nonterminal is already open since the last consume, and the proof excludes left recursion. This runtime keeps a distinct `(state, alt, context, semantic context)`. The MSLL `BitSet` is a different field. Neither one is that proof. The dynamic rule-stop walker stays.
11. **P1.4’s golden compare is one-directional.** Emit `0xFF` only when the over-approximation excludes the token and `adaptivePredict` also rejects. If `adaptivePredict` rejects because a predicate failed and the over-approximation still contains the token, the cell stays `0`.
12. **P1.6.** Same ATN state and spine with a different `treeEventHead` are two derivations.
13. **Nothing in this plan is a verified CoStar++ interpreter.** Hoisted semantic predicates stay on DFA accept states. Post-token predicates stay validating checks on the committed alternative. Left recursion stays outside that paper’s theorem.
14. **`SmallChildList` fail-fast wraps at 256 structural updates.** That is the cost of keeping the 24-byte layout. P1.3 does not change it.
15. **`GrammarParserInterpreter` does not take `ParserInterpreter`’s direct loop.** `visitDecisionState` writes `outerAltNum`. Skipping it would change left-recursive trees even when no decision override is set.
16. **`syncCore` is volatile-free only when a summary exists.** A null summary, which is the lexer ATN and a parser ATN whose summary was dropped and not yet rebuilt, still uses `nextTokens` and `nextTokenWithinRule`. P0.1 and P0.16 must leave that fallback in place.
