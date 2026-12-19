# Code Review: Production Sources at `1ec59996b902`

**Tree:** `1ec59996b902` (*Add CI flaky-test triage skill*, 2026-12-19). This review is of the production sources in that tree. It is not a review of that commit's diff.

**Scope:** production Java under `runtime/Java/src`, `tool/src`, `antlr4-maven-plugin/src/main`, and `antlr4-testgen-maven-plugin/src/main`, plus the Java code-generation template `tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`. Tests, `runtime-testsuite`, and `perf-testsuite` are out of scope. That is 479 production Java files.

**Method:** every production Java file was sized. The deep read covered the prediction core, the lexer and token cursor, the parser, interpreter, error strategies, and child lists, ATN serialization, and the tool's grammar, codegen, and lexer-command paths. A finding appears below only when the cited lines were read in this tree. Small types that were inventoried and not line-reviewed are not given a pass or a fail.

**Verdict:** The structural bar is not met. The hot-path splits that the comments tie to HotSpot's 35-byte `MaxInlineSize` and 325-byte `FreqInlineSize` should stay. Several other machines have more than one owner, and two of those copies are already dead or able to disagree at runtime.

## What holds up

These were checked because an earlier review of `00188786f..77279a956` called them out. They are in better shape now, and they should stay this way.

`PredicateAllowListMatcher` is the only parser for the predicate allow-list. `JavaOutputModelOptimizer` calls `PredicateAllowListMatcher.isAllowListed` (`JavaOutputModelOptimizer.java` 877). `JavaIdentifierScanner` scans identifiers. It does not contain a second expression grammar.

`UseDefAnalyzer.actionIsContextDependent` (`UseDefAnalyzer.java` 61–87) returns only what `ActionSplitter` reports. A raw Java context reference emits `ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE` and does not change the boolean. `ActionSplitter` remains the writer of `isCtxDependent`.

`BfsClosureWorklist` is a pair of retained `ATNConfigSet` buffers (`BfsClosureWorklist.java` 19–48). It is not a second open-addressed map.

`MSLLResult.isSuccess` is `!truncated && inputExhausted && !trees.isEmpty()` (`MSLLResult.java` 93–95). `MSLLParserInterpreter.parseInternal` passes a real exhaustion flag (`MSLLParserInterpreter.java` 378–402). There is no `EVT_SET_ALT` event left in the runtime.

`Parser`'s generated entry points (`_enter`, `_enter1`, `_match`, `_syncPredict`, and the deferred-alt overloads around `Parser.java` 774–1013) are short hooks. The comments that mark them `<= 35 B` match the way `Java.stg` calls them. Moving those methods off `Parser` would change the generated call targets. `Parser.java` is 1,715 lines because it is that ABI.

`DFAState` still distinguishes the two empty edge sentinels: `EMPTY_FAST_EDGES` (length 0) and `EMPTY_ASCII_EDGES` (length 128) (`DFAState.java` 52–56, 371–373, 923). `getTarget` (660) and `getLexerTarget` (713) stay separate. `ATN.Ll1Table` is still one volatile record (`ATN.java` 144–166), and `probe` is one unsigned read.

## 1. `ParserInterpreter` runs two transition machines

`parse` says it uses one ATN loop (`ParserInterpreter.java` 291–299). The loop then forks.

`directLoop` is true only when the concrete class does not override `visitState`, `visitRuleStopState`, or `enterRecursionRule` (`306`). `GrammarParserInterpreter` overrides `createInterpreterRuleContext` and `visitDecisionState` only, so the tool interpreter stays on the direct machine. Any subclass that overrides one of the three hooked methods takes the other machine.

The direct machine is the switch at `429–533`. The hook machine is `visitState` at `692–738`, which calls `visitRuleTransition` at `743–752`. Both switches handle `EPSILON`, `ATOM`, `RANGE`/`SET`/`NOT_SET`, `WILDCARD`, `RULE`, `PREDICATE`, `ACTION`, and `PRECEDENCE`. The predicate, action, precedence, wildcard, and set arms do the same work. The other three have already drifted:

- Direct `ATOM` calls `_matchEOF` or `_match` (`440–444`). `visitState` calls `match` (`700`).
- Direct `RULE` updates the zero-consumption spine and throws on a repeated rule at the same token index (`454–475`), then pushes the fast parent stack for a precedence rule (`479`). `visitRuleTransition` does neither.
- Direct `EPSILON` calls `pushLeftRecursionContextDirect` (`432`). `visitState` calls `pushLeftRecursionContext` (`695`).

The epsilon fast-forward at `337–348` also exists only on the direct path. A subclass that overrides `enterRecursionRule` loses the cycle guard and the fast-forward together, with no comment at the hook saying so.

Keep the direct loop's cursor, spine, fast parent stack, and `_match` / `_matchEOF` arms. Keep `visitState` as the override point. Move the five arms that already agree (`RANGE`/`SET`/`NOT_SET`, `WILDCARD`, `PREDICATE`, `ACTION`, `PRECEDENCE`) into one private applier that both switches call. Leave `EPSILON`, `ATOM`, and `RULE` on the direct switch. Folding the direct switch into `visitState` would drop the spine guard and change `getState()` timing for a subclass that overrides `visitState`.

## 2. One LL(1) dense byte has several decoders

`ATN.Ll1Table` stores an unsigned byte (`ATN.java` 121–132, 159–166):

- `0` is a miss.
- `1..254` (`MAX_LL1_DENSE_ALT`, `0xFE`) is a unique alternative.
- `255` (`LL1_NO_VIABLE_ALT`, `0xFF`) is a static reject.

`Ll1Table.probe` already returns that unsigned value. The callers then interpret it themselves.

`adaptivePredict` loads a signed `byte` and returns immediately only when `b > 0` (`ParserATNSimulator.java` 600–607). That covers alternatives 1..127. A negative byte falls into `adaptivePredictAfterLl1`, which does `b & 0xFF` and throws when the result is greater than `MAX_LL1_DENSE_ALT` (`868–870`). Alternatives 128..254 and the reject sentinel take that continuation.

`tryFastLl1` (`651–662`) and the LL(1) arm of `tryFastSll` (`688–695`) call `probe` and accept the slot only when `entry > 0 && entry <= MAX_LL1_DENSE_ALT`. A reject comes back as `0`. These methods must not throw. Their contract is "a positive alternative, or defer."

`tryLL1Prediction` (`1166–1177`) maps `entry > MAX_LL1_DENSE_ALT` to `ATNStaticSummary.LL1_NO_VIABLE_ALT`, which is `-1` (`ATNStaticSummary.java` 513), and the caller throws.

`getStaticLl1Alt` and `getStaticPrecedenceLl1Alt` (`ATNStaticSummary.java` 594–626) repeat the same test on the seed templates: unsigned `v == ATN.LL1_NO_VIABLE_ALT` becomes `-1`, and any other byte is returned as itself.

The encoding has one definition and five readings. A change to the reject sentinel has to be replayed in the signed hot load, the outlined continuation, both fast probes, the slow probe, and both static getters.

Put one leaf next to `Ll1Table` that maps an unsigned slot to a positive alternative, `0` for a miss, or `-1` for a reject, and keep that leaf small enough to inline. `adaptivePredict` keeps the inline signed load and the early return for `b > 0`. Reject and miss stay in `adaptivePredictAfterLl1`. `tryFastLl1` and `tryFastSll` keep mapping a non-positive result to `0`. `tryLL1Prediction` and the two summary getters call the same leaf. Overflow-map and precedence-cache lookups stay outside it. `adaptivePredictAfterLl1` stays outlined. The comment at `854–861` exists so the hot method stays under `FreqInlineSize`.

## 3. Packed-lexer eligibility is remembered in one path and recomputed in others

`Lexer.isDirectPackedTokenEligible` (`Lexer.java` 135–141) is a live predicate: default packed flags, `CommonTokenFactory.DEFAULT`, `_input instanceof CodePointCharStream`, a fast DFA interpreter, and debug off.

`CommonTokenStream` caches the answer in `fastPackedLexer` (`CommonTokenStream.java` 90–94). The cache is refreshed from the constructor (`72`), `setTokenSource` (`100`), and `setDiscardOffChannelTokens` (`128`). `Lexer.setInputStream` (`581–588`) and `Lexer.setTokenFactory` (`576–578`) change inputs of that predicate and do not tell the stream.

`fetchNextOnChannelFrontier` trusts the cache and then calls the live predicate again (`307–308`). If the lexer becomes eligible only after `setInputStream` replaces the character stream, `fastPackedLexer` is still null, and this path calls `pullNextOnChannelFrontierObject` (`315`).

`TokenStreamCursor.fetchBatch` (`66–68`) and `pullNextMatchIndexFrontier` (`471`) ignore the cache. They test `tokenSource instanceof Lexer` and call `isDirectPackedTokenEligible` on the live lexer. After the same `setInputStream`, a batch fetch can append packed records while the on-channel frontier still pulls object tokens.

The cache does not remove the `instanceof` test from the cursor, and on the frontier it is a second gate in front of a check that already re-reads the lexer. One helper should perform the `instanceof` test and the live predicate. `fetchBatch`, `pullNextMatchIndexFrontier`, and `fetchNextOnChannelFrontier` should call it. `fastPackedLexer` can go. Eligibility is not a constructor constant, because `_input` and `_factory` are mutable.

## 4. `nextTokenOnChannel` walks the same stop rule three times

`BufferedTokenStream.nextTokenOnChannel` (`517–571`) stops on the requested channel or on `EOF`. It implements that stop three times.

The first loop (`521–535`) runs when `tokens == fastTokens` and the index is non-negative. It uses `channelAtFast` and `typeAtFast`. A failed `sync` returns `list.size - 1`. This loop must stay. It is the path that does not materialize a packed slot.

The second loop (`537–551`) handles a non-negative index that is already inside `tokenCount()`. It uses `tokenAt`. A failed `sync` returns `tokenCount() - 1`.

The third loop (`554–570`) runs for every other index, including a negative one. It calls `sync` and then `tokenAt` or `tokens.get`. A failed `sync` is not turned into "last index" before the `get`.

The second and third loops are the legacy walk, split by whether `i` was in range on entry. The stop rule has to be read three times to see what `adjustSeekIndex` will observe. Collapse the second and third into one legacy loop. When `i` is already in range, a failed `sync` returns `tokenCount() - 1`, which is what lines 544–547 do today. `tokens.get(i)` stays for `i < 0`, which is what line 560 does. The fast-list loop stays in front and keeps returning `list.size - 1` when `sync` fails.

## 5. The lexer command guard cannot match

`LexerATNFactory.ruleCommands` is an `ArrayList<String>` (`LexerATNFactory.java` 82). `checkCommands` (`734–776`) wraps the `skip` / `more` / `type` / `channel` incompatibility switch in:

```java
if (!ruleCommands.equals("mode")) {
```

`List.equals` is true only for another list with the same elements. A `String` is not a list, so the comparison is false and the body always runs. The switch is the real matrix. The `mode` test does not exempt anything.

Delete the condition and leave the switch. Today's `INCOMPATIBLE_COMMANDS` warnings stay the same. Replacing `equals` with `contains("mode")`, or comparing `command` instead of `ruleCommands`, would change which grammars warn. That needs an explicit test. `TestSymbolIssues` does not pin a `mode` command next to an incompatible pair, so the current always-check behavior is what the source actually does.

## 6. Java rule entry is still a boolean cascade, and the template repeats the wrapper

Outer alternatives already dispatch through `OuterAltEntryKind` (`JavaOutputModelOptimizer.assignOuterAltEntryKind`, `405–417`). Rule entry does not. `RuleFunction` carries `directAltLabel`, `deferredLL1Block`, `deferredAltBlock`, `deferredLeftRec`, `compactRuleEntry`, and `compactSingleAltEntry` (`RuleFunction.java` 75–111). `Java.stg` `RuleFunction` (`464–595`) turns that into a three-way `if` / `elseif` / `else`:

- `deferredLL1Block` (`464–513`)
- `deferredAltBlock` (`514–554`)
- the direct / compact / plain prologue (`555–594`)

The recognition-exception catch and the `finally` / `exitRule` wrapper are written out in all three branches. They are not textually identical. The first two guard `exitRule` with `_localctx != null` and, when `fusedDeferredAltEntry` is on, recover through `_enterDeferredError`. The third branch calls `exitRule()` unconditionally, and its compact catch is `_recover(_localctx, re)` on one line. A sixth entry mode means a fourth copy of that wrapper, and a boolean left set on the wrong arm changes the prologue while the template still looks exhaustive.

Compute one rule-entry kind next to `assignOuterAltEntryKind`, and select the prologue from that kind. The catch and `finally` text can move into subtemplates cut from these three branches. The rendered method, including whitespace, has to stay byte-identical. In particular, the listener ternary on `directAltLabel` (`557`) and the `_localctx != null` guard on the deferred `finally` blocks have to survive. `LL1PlusBlockSingleAlt` (`Java.stg` 930–942) stays `do` / `while`. Its final alternative must not become a bare `else`.

If a shared subtemplate cannot keep the render identical, keep the three template bodies and replace only the boolean priority with the kind. That still gives the entry mode one owner.

## 7. Deferred labeled-alt eligibility is written twice

Non-left-recursive rules take `JavaOutputModelOptimizer.optimizeLabeledAltRule`. Left-recursive rules skip that call (`OutputModelController.java` 173–180) and re-check the policy in `buildLeftRecursiveRuleFunction` (`235–260`).

Both sites require `supportsDeferredAltBlockContext`, `!force_atn`, no raw context predicates, null args, locals, and retvals, no `init` action, no exceptions, no `finally`, an unlabeled `AltBlock` with an empty preamble, and at least one label that is present in `altLabelCtxs`. Inside the optimizer, the `LL1AltBlock` loop (`226–255`) and the `AltBlock` loop (`259–290`) scan alternatives the same way and then stamp `deferredRule`, `deferredStateNumber`, and `fusedDeferredSwap`.

One gate should answer "may this `AltBlock` defer?" for `optimizeLabeledAltRule` and for `buildLeftRecursiveRuleFunction`. One helper should stamp the deferred outer alts. The left-recursive template splice (`recRuleDeferredAltInit` / `recRuleReplaceContext`) stays in the controller, because it reads `LeftRecursiveRuleAltInfo.altLabel` rather than `CodeBlockForOuterMostAlt.altLabel`.

The `LL1AltBlock` arm is not behind `supportsDeferredAltBlockContext` or the raw-context scan (`226–257` versus `259`). A shared helper must not add that gate to the LL(1) arm. Doing so would change generated parsers. The helper also must not start deferring `LL1PlusBlock`, star, or optional blocks.

## 8. ATN deserialization hides two graph passes, and the debug decoder has forked

`ATNDeserializer.deserializeMutating` (`203–731`) is one method. It shifts the buffer, checks the version and UUID, reads states, edges, decisions, and lexer actions, then verifies, optionally rewrites, optimizes, freezes, and publishes the static summary.

Two stretches inside it never touch the cursor `p` or the char buffer:

- After the edge loop (`418–429`), lines `431–507` synthesize rule-stop epsilons, set `BlockEndState.startState`, and fill plus/star `loopBackState`. The next cursor read is the decision count at `512`.
- `591–683`, under `isGenerateRuleBypassTransitions`, inserts a bypass block per parser rule. The cursor is already finished.

`markPrecedenceDecisions` (`579`) is the first consumer of the links from `431–507`. The decision loop and both lexer-action paths do not read rule-stop epsilons, `startState`, or `loopBackState`. Those two stretches can be `linkOmittedStructure` and `addRuleBypassTransitions`, called in the same order. State, edge, rule, mode, set, decision, and action reads stay on the char cursor, in today's order. A new `SerializedATN` object would be an extra type on the load path. The char buffer is already the record.

The format is also decoded a second time. `ATNSerializer.decode` (`439–489`) says it must track `ATNDeserializer` (`487–489`) and then reimplements the walk. Two forks are already visible:

- `deserializeMutating` accepts any UUID in `SUPPORTED_UUIDS` (`ATNDeserializer.java` 238). `decode` accepts only `uuid.equals(SERIALIZED_UUID)` (`ATNSerializer.java` 456).
- A block-start's extra integer is `instanceof BlockStartState` while deserializing (`ATNDeserializer.java` 284–287). `decode` tests `PLUS_BLOCK_START || STAR_BLOCK_START || BLOCK_START` (`ATNSerializer.java` 478–480`).

Rule index `-1` is `Character.MAX_VALUE` on both sides (`ATNSerializer.java` 129, `ATNDeserializer.java` 274). Lexer EOF and action data use the same 16-bit `0xFFFF` without a shared name. Edge width `6` is the multiplier at `ATNDeserializer.java` 417 and six separate reads in `decode`.

The absent/EOF sentinel needs one constant, and the fixed header fields need one cursor used by `serialize`, `decode`, and `deserializeMutating`. Each caller keeps its own UUID policy: the deserializer still accepts legacy UUIDs, and `decode` still rejects a non-current UUID. The `+2` / `-2` shift stays, including the skipped version word. Logical `0xFFFE` becomes NUL after the shift. Tightening that range, or treating every `Character.MAX_VALUE` as the sentinel, would change the v3 format. The BMP set split and the serializer's range check are the 16-bit domain, not the sentinel.

Edge payloads are the same kind of paired switch: `ATNSerializer.java` 254–306 writes them, `edgeFactory` (`ATNDeserializer.java` 1379–1416) reads them, and `inlineSetRules` builds `ATOM` / `RANGE` / `SET` a third time (`1041–1056`). A package-private codec table indexed by the existing type code can hold those arms verbatim. An abstract `encode` on `Transition` or `LexerAction` would change a public type. `RULE` must keep storing `followState` as the target and the rule start in `arg1`. Action `arg2` must stay unmapped in `edgeFactory`: a serialized `-1` action index is `65535` today.

## 9. `ResilientErrorStrategy` recopies the FOLLOW walk

`ResilientErrorStrategy` extends `DefaultErrorStrategy`, and `singleTokenDeletion` does call `super` after its anchor check (`ResilientErrorStrategy.java` 117–129`). `getErrorRecoverySet` does not.

The base method (`DefaultErrorStrategy.java` 907–930) walks `ctx` while `ctx != null && ctx.invokingState >= 0`, casts the invoking transition to `RuleTransition`, unions `nextTokens(followState)`, and removes `EPSILON`.

The override (`ResilientErrorStrategy.java` 134–162`) walks `while (ctx != null)`. Before the invoking-state test it scans the frame for an unclosed closer and, on a hit, adds that token and stops. The invoking-state test, the null and empty checks, the `RuleTransition` cast, the `nextTokens` union, and the `EPSILON` removal are the same statements as the base.

The closer stop is the strategy. The FOLLOW walk is not. A protected hook on the base, defaulting to "do not stop," lets the override add the closer and return, while the root frame (`invokingState < 0`) is still offered to the hook before the loop gives up. The base loop today never enters a context whose `invokingState` is negative (`912`). The override does, and that is how a start-rule opener is seen. A hook that runs only after the base's `invokingState >= 0` test would drop that frame.

`consumeUntil` (`166–195`) is a real override. It tracks opener depth and must not be replaced by the base loop at `DefaultErrorStrategy.java` 987–996. The closer stack inside that override and the similar stack in `findUnclosedCloserInFrame` can share one push/pop. `hasUnclosedTokenPair` stays separate.

The report methods that swap `IntervalSet.toString(vocabulary)` for `ParserDiagnostics.formatExpectedSummary` are the same shape: a `formatExpected` hook on the base, overridden only when `condenseExpectedRules` is set, keeps `DefaultErrorStrategy` output unchanged.

## 10. Child-list queries re-encode the small-list layout

`SmallChildList` documents one layout and exposes it as `rawGet` / `rawSet` (`SmallChildList.java` 120–141): index 0 is `first`, size 2 stores the second child in `tail`, and a larger list stores the tail in an array at `tail[index - 1]`.

`ParserRuleContext.getChild(Class, int)` (`354–394`) and `getToken` (`396–441`) each test `instanceof SmallChildList`, walk with `rawGet`, and materialize a raw `Token` only on a hit. Each then has a second loop that calls `List.get` for every other list. The same `instanceof SmallChildList` fork opens `getTokens` (`452`) and `getRuleContexts` (`511`). `getChild(int)` (`342–347`) already goes through the list's own `get`. The filtered queries do not, because `get` materializes and `rawGet` does not.

`SmallChildList.set` (`475–492`) repeats the three `rawSet` branches, then materializes a removed `Token`. `rawSet` is the in-place write. `set` should be `rawGet`, `rawSet`, and the existing materialize of a removed token.

One private raw-child read on `ParserRuleContext` should return `rawGet` for a `SmallChildList` and `get` otherwise, and it should not materialize. Each query keeps a single loop and its current match rule. A raw `Token` is materialized only where that query already materializes: `getToken`, and `getChild(Class)` when the requested type is assignable from `TerminalNodeImpl`. Walking a lazy list with `get` during a filter would materialize every slot.

`addFast` stays the hot append path. Routing it through the `set` helper would put growth on the append that the outline exists to keep small.

## 11. Four interpreter factories repeat one serialize/deserialize

`Grammar.createLexerInterpreter` (`1416–1417`), `createGrammarParserInterpreter` (`1432–1433`), `createParserInterpreter` (`1442–1443`), and `createMSLLParserInterpreter` (`1458–1459`) each call `ATNSerializer.getSerializedAsChars(atn, Arrays.asList(getRuleNames()))` and `new ATNDeserializer().deserialize(...)`. The lexer factory then builds channel and mode name lists. The other three only differ by the interpreter type and by the lexer-versus-parser guard above the call.

One private helper should return the deserialized ATN. The four public methods keep their guards and their constructors. The helper must run the serializer and the deserializer. Interpreters rely on that round trip to set state flags (`GrammarParserInterpreter` says so at its constructor, `tool/src/org/antlr/v4/tool/GrammarParserInterpreter.java` 81).

`Grammar.java` is 1,492 lines. The token and channel tables (`230–275`, and the `define*` / lookup methods from `689` through `1187`) are a second component inside it. A package-private collaborator can own those operations on the existing maps. The public fields stay public. Tests and callers read `tokenNameToTypeMap` directly. Replacing those fields with a new vocabulary type would be an API change. A delegate layer alone also does not bring the file under 1,000 lines. The serialize helper is the part that deletes a copy. The symbol-table move is the part that gives the next edit a place to go.

## 12. The pure-semantic walk is private to each interpreter

`PureSemanticSpec` is the shared post-parse contract. The only walkers are private.

`ParserInterpreter.evaluatePureTree` (`583–612`) collects direct terminal tokens, calls `onTerminal`, recurses, then `validateAlt` / `reduceAlt`. Rejection throws `IllegalStateException`.

`MSLLParserInterpreter.evaluatePureTree` (`734–767`) does the same child split and the same two callbacks. Rejection returns false, and the caller at `386–390` records a `ConflictDeathTrace` and drops that tree.

One package-private walker next to `PureSemanticSpec` can return the reduced value or signal rejection without throwing. `ParserInterpreter` keeps the terminal-root check and the exception. MSLL keeps the death trace. Those failure policies are observable. The walker must not make MSLL throw, and it must not make `ParserInterpreter` return null on rejection.

## Files already past 1,000 lines

| File | Lines | What a further split has to respect |
| --- | ---: | --- |
| `ParserATNSimulator.java` | 3,466 | `adaptivePredict`, `adaptivePredictAfterLl1`, `execDFASllWarm`, and `execDFASllWarmSlow` are outlined so the hot method stays under 325 bytes and the cold method stays above it (`854–861`, `908–914`, `1066–1069`, `1180–1187`). `execDFASllWarmSlow`'s `kind` argument is that cold-method budget, not an accidental mode flag. `ProfilingATNSimulator` overrides `adaptivePredict`, `computeReachSet`, `computeTargetState`, and the report hooks. Those signatures stay on the simulator. |
| `Parser.java` | 1,715 | Generated code calls the protected hooks. See the section above. |
| `Grammar.java` | 1,492 | Finding 11. Public symbol maps stay. |
| `ATNDeserializer.java` | 1,478 | Finding 8. The wire cursor stays one pass. |
| `ErrorType.java` | 1,286 | Message catalog. Length is the catalog. |
| `ATNConfigSet.java` | 1,257 | `add` / `addTransformed` are kept large on purpose so the cold merge stays above `FreqInlineSize`. Splitting those two methods fights that comment. |
| `LexerATNSimulator.java` | 1,164 | Closure, reach, and predicate evaluation sit in this file beside DFA execution. A package-private collaborator is the same shape as `EpsilonClosure`, with the protected methods left as delegates. `LexerStaticFastPathAnalyzer`'s closure is a separate prover. It aborts on predicates and actions. It must not call the live closure. |
| `DFAState.java` | 1,026 | Edge mutation already lives in `DFAStateEdgeSupport`. `AsciiSelfLoopSnapshot` is a public nested class. Moving it renames `DFAState$AsciiSelfLoopSnapshot`. |

`ATN.java` is 993 lines. `Ll1Table` and `PrecedenceTable` are already the LL(1) and precedence records. `DefaultErrorStrategy.java` is 997. Finding 9 is a hook, not a requirement to split the file before the next edit. `EpsilonClosure.java` is 977, and the BFS driver is already `BfsClosureWorklist`.

## Load-bearing splits that should stay

These look like duplication. Merging them would change bytecode shape or prediction behavior.

The parser simulator's warm DFA walk and the cold `kind` dispatch stay split for the inline budgets cited in the table above. `tryFastLl1` returning `0` on a reject, while `adaptivePredict` throws, is a contract difference. Finding 2 shares the decode and keeps both contracts.

`EpsilonClosure.walk` and the virtual closure path stay split so a subclass `getEpsilonTarget` runs only on the virtual path. Folding that dispatch into the base walk puts it on the monomorphic loop. `isBaseSimulator` (`ParserATNSimulator.java` 312–317) exists for the same reason.

`skipTailCalls` (`ParserATNSimulator.java` 3441–3457) follows `transition.tailCall`. The full-context initial build drops a frame only when `tailCall && optimizedTailCall`. One helper would record a different set of return states.

`CodePointLexerRunner.execString` and `execBuffered` are two DFA loops because the string loop uses `String.charAt` and must not virtual-call `codePointAt` across the four `CodePointCharStream` subclasses. A fifth subclass would blow `TypeProfileWidth`. The same bound is why `getTarget` special-cases `SingletonEdgeMap` and then `HashEdgeMap` (`DFAState.java` 671–700`) and why another `EdgeMap` implementation should not appear on that path. `SparseEdgeMap` is already deprecated.

`OpenTableBase` is the open-addressed metadata for the tables that extend it (`ConfigMergeTable`, `ClosureVisitedSet`, `LexerClosureBusyMap`). `OpenAddressedHashSet` reimplements `clear` (`179–221`) because it extends `AbstractSet` and cannot also extend `OpenTableBase`. The control flow matches `canSparseClear` / `finishDenseClear`. It is a real copy, and it is the cost of one inheritance slot. A composed metadata object would delete it. It is not in the same class of problem as the transition machines above, and it should not grow a third copy the next time a set needs a sparse clear.

`Pair` and `Tuple2` are both public. Removing either is an ABI change. `ErrorNode` is tested before `TerminalNode` in `ParseTreeWalker` because `ErrorNodeImpl` extends `TerminalNodeImpl`. That order stays.
