# Code Review: `3d57644b`

**Commit.** `3d57644b9866e14eaf54ce3121404d8752a9c609` (*perf(runtime,tool,plugin): 3-iter cross-JDK Roofline opts, 98.9% JaCoCo coverage, report & docs*, 2027-01-01). Parent `d2930751f`.

**Tree.** Production sources were read at this commit with `git show 3d57644b:PATH`. The dirty worktree was not used. This review did not run the reactor, JaCoCo, or the 3-JDK campaign, and it does not certify the speedups or the coverage percentages in the commit message.

**Diff.** 78 production Java files, +9,015 / −1,199, plus a large JaCoCo suite, one performance report, and living-doc edits. The structural review is of the production Java. The new coverage classes are branch sweeps. They are not a second design, and they are outside the verdict below.

**Verdict.** The structural bar is not met.

The monomorphic leaves are the right shape, and several extractions are real. The context-follow probe no longer fires on the LL(1) byte. The packed-page cursor is its own type. DFA start-flag maintenance moved off `DFAState`. The Maven compare no longer materializes the whole file as a `byte[]`. Left-recursion recording is shared by map instead of copied.

Four designs still keep a second implementation beside the one they were meant to retire: a hand-written `.g4` front end beside the ANTLR 3 grammar parser, a second left-recursion classifier beside `LeftRecursiveRuleWalker`, a second LL(2) collision builder beside `BoundedLL2Optimizer`, and a hand-rolled classpath scanner beside `ServiceLoader`. `FlatLexerCharChunkScanner` folds distinct failures into one stop code and re-runs the `String` scanner. `appendUtf8` advances the source buffer before the decoder owns the bytes. The post-SLL context-follow check has two policies.

No production file in this diff crossed 1,000 lines. `ParserATNSimulator` was already over that line and shrank (3,211 → 3,195). The files that are now against the ceiling are named in §6. The next feature does not land in them.

## 1. One grammar front end

`Tool.parse` (`Tool.java:807–812`) calls `DirectG4Parser.tryParse` and, on `null`, calls `Antlr3GrammarParserFallback.parse`. `parseArtificialRule` does the same with `tryParseRule`. `DirectG4Lexer` (638 lines), `DirectG4Parser` (459), and `DirectG4RuleParser` (849) are a recursive-descent reimplementation of the grammar the ANTLR 3 lexer and parser already accept. `DirectGrammarAstWalker` is an AST consumer. `GrammarToken` is display escaping. Neither is this parser.

Fail-closed `DirectG4TokenStream.Fallback` is the right reaction to a construct the hand parser does not recognize. A successful tree never falls back. Two parsers that both return a tree can disagree on a valid grammar, and nothing in this commit compares the trees. That is the structural defect. A cold class-loading wall in front of `ToolANTLRParser` is fine. A second success path is not.

The parser-versus-rule split should stay. Folding `DirectG4Parser` and `DirectG4RuleParser` back together would be a grammar file of about 1,300 lines. `DirectG4TokenStream` is a real index-preserving stream. `parseParserRule` is a straight header sequence of about 107 lines and should stay one method. The lexer-element and parser-element pairs (`parseLexerElement` at 303 and `parseElement` at 425, `parseLexerAtom` at 509 and `parseAtom` at 538) are the copy. One element parser that takes the atom and block parsers as the part that varies deletes that copy. A lexer boolean threaded through every method does not.

`DirectG4RuleParser` is 849 lines. The next grammar construct extracts the element parsers, or this file crosses 1,000.

## 2. One left-recursion classifier

`LeftRecursiveRuleTransformer.translateLeftRecursiveRule` (`LeftRecursiveRuleTransformer.java:167–199`) still has two classifiers.

When `canDeferJavaTemplates` is true, `DirectLeftRecursiveRuleAnalyzer.analyzeRule` classifies the rule and renders the artificial rule text. Otherwise `LeftRecursiveRuleAnalyzer` still extends `LeftRecursiveRuleWalker`, still builds a `CommonTreeNodeStream`, and still classifies with `rec_rule()`. Both arms then read the same alt maps. The recording and the render moved once. That part deleted code: `LeftRecursiveRuleAnalyzer` went from 832 lines to 396, and `hasImmediateRecursiveRuleRefs` on the walker (`LeftRecursiveRuleAnalyzer.java:327–328`) forwards to the direct analyzer.

Classification did not. `canDeferJavaTemplates` is true only for the default language, a live `tool`, ST debug off, and `target.getClass() == JavaTarget.class` (`LeftRecursiveRuleTransformer.java:140–146`). Every other target, and a Java run with the ST inspector on, still classifies through the walker. The two walks of the same AST shape can accept different alternatives. `ternaryAlts` is threaded through both arms and neither classifier writes it.

`analyzeRule` should be the only classifier. `getArtificialOpPrecRule` stays as the StringTemplate renderer over those tables. The walker subclass and the forwarding overrides (`setAltAssoc`, `binaryAlt`, `prefixAlt`, `suffixAlt`, `otherAlt`) go away. The Java text renderer in `DirectLeftRecursiveRuleAnalyzer` stays.

## 3. One LL(2) arm model

`BoundedLL2PrecedenceOptimizer` (352 lines) is a second optimizer. The `short[]` at `BoundedLL2PrecedenceOptimizer.java:142–160`, `(prec << 8) | altNum`, with `0` for a non-operator and `-1` for a collision, is the part that is new. It should stay.

`buildCollisionArm` (`BoundedLL2PrecedenceOptimizer.java:225–316`) repeats `BoundedLL2Optimizer.buildCollisionArm` / `buildMaskAssistedArm` (`BoundedLL2Optimizer.java:371–470`): colliding alternatives, the LA(2) union, small exact cases, one large positive mask, then a byte estimate. The two builders already disagree. The precedence copy returns `null`, and `buildLl2Arms` skips that token (`BoundedLL2PrecedenceOptimizer.java:202–208`). The choice copy aborts the decision or returns `CollisionBuild.SKIP`. `collectAfterPrefixToken` (`BoundedLL2PrecedenceOptimizer.java:319–340`) is a private epsilon walk beside `BoundedLL2Lookahead.collectAfterToken`. The new walker drops rule calls, synthetic actions, and the budget, and returns an empty list where the shared walker returns `null`. `StarBlock.PrecLl2Arm` and `PrecMaskCase` are `DirectLL2Switch.CollisionArm` and `MaskCase` plus a precedence field.

One arm model, whose payload is either an alternative or a `(prec, alt)` pair, should be built by `BoundedLL2Optimizer.buildMaskAssistedArm`. The precedence class only packs the `short[]` and attaches those arms to the `-1` slots. `collectAfterPrefixToken` goes away. `hasOnlySyntheticEmptyActions` moves to `BoundedLL2Lookahead`, which already calls back into the precedence class for it.

The positive-mask fast-exit is one predicate, and that part is right. It lives in `BoundedLL2Optimizer.java:322–338`. `DirectJavaRuleEmitter` and `FlatCstRuleEmitter` both call `DirectJavaLl2ChoiceSupport`. There is no parallel mask template in `Java.stg`.

`DirectJavaLl2ChoiceSupport` grew from 80 lines to 406 and is the right single author. Inside it, `emitPrecLl2Helper` (`DirectJavaLl2ChoiceSupport.java:171–206`) and `emitCollisionArm` (`:347–377`) are the same control flow twice: no masks means `switch (LA(2))`; masks mean a block, a one-or-two-token `if`, else a switch, then an `_inMask` return. Collapse them into one printer that takes the exact cases, the mask tests, and the return expression (`return alt` versus `return _p <= prec ? alt : 0`). Do not add a third emitter class. `BoundedLL2Optimizer` at 643 lines stays one file. It is thick because it proves a `DirectLL2Switch`. Splitting it for the line count would add a class without deleting the duplicated model.

## 4. Register `JavaTargetProvider`; do not reimplement the classpath

`CodeGenerator.discoverTargetProviders` (`CodeGenerator.java:237–238`) now calls `TargetProviderDiscovery.discover`. The extraction out of `CodeGenerator` is right. The body is a second service loader.

`discover` (`TargetProviderDiscovery.java:47–52`) tries `tryScanClasspathForBuiltInOnly` and otherwise calls `ServiceLoaderFallback`. The only successful fast result is a one-entry map for `JavaTargetProvider` (`:111–113`). Reaching it walks `java.class.path`, opens directories and ZIP files, parses `MANIFEST.MF` for a `Class-Path` header, and reflects on the module name of the loader. Any unreadable entry, any `*` entry, or any extra service line returns `null` and falls through to `ServiceLoader`.

The nested `ServiceLoaderFallback` (`TargetProviderDiscovery.java:327`) is the right cold wall. It keeps `ServiceLoader` off the boring CLI path. The ZIP and manifest scanner is not. When the loader is the application loader, register `JavaTargetProvider` directly. If a `META-INF/services/org.antlr.v4.codegen.TargetProvider` resource is anything other than that one class name, call `ServiceLoader`. Do not grow a third reader.

`StGroupDebugState` is a real class-loading wall, and `StGroupBridge` (`StGroupDebugState.java:62–70`) is the right place for the `STGroup` reference. `tryClaimDirectCliMain` then treats a stack of length exactly 2, whose second frame is `Tool.main`, as proof that StringTemplate defaults are untouched (`StGroupDebugState.java:43–47`, `Tool.java:310`, `:320`, `:428`). A debugger frame, a test wrapper, or a security manager changes that length and the fast path silently turns off. Fail-closed is safe. Startup behavior that depends on `Throwable.getStackTrace()` is not a specification. The inspector flags on `Tool` are the specification. The stack-length test should go.

## 5. The char-chunk leaf stays; `STOP_FALLBACK_ONE` does not

`FlatLexerCharChunkScanner` (822 lines) is the JDK 21+ compressed-ext page walk. `USE_CHAR_CHUNK` is a `static final` from `java.specification.version` (`FlatLexerCharChunkScanner.java:52–53`). `FlatLexerTable.scanPage` consults it only when `dispatch == 2` (`FlatLexerTable.java:724–726`). `FlatLexerLineFreeScanner.scanPageCompressedExt` does the same. The boolean is not a parameter of the chunk loops. That is the C2 cut this tree already uses for the byte scanners, and it should stay. A `CharSequence` or `isBytes` branch inside `scanChunkEager` would put the `String.charAt` cost back. Do not merge this class into `FlatLexerTable` or into `FlatLexerByteScanner`.

It is not a third `walkDirect` and it does not copy `handleComplexToken`. It does copy the compressed-ext chunk walk: `scanChunkEager` (`FlatLexerCharChunkScanner.java:263`) beside `FlatLexerTableSupport.scanChunkCompressedExt`, and `scanChunkLineFree` (`:446`) beside `FlatLexerLineFreeScanner.scanChunkCompressedExt`. `walkCompressedChars` (`:634`) and `walkCompressedLineFreeChars` (`:696`) are the same pair. The `lineFree` boolean is only the page selector at `:194–196`. Eager and line-free stay two methods. Copying the byte-path class split here would duplicate the refill state machine and delete nothing.

`FlatLexerCharChunkMultilineWalker` (509 lines) duplicates `FlatLexerLineBreakWalker.walkWithLineBreaks`, not the compressed token walk. Window refill is pasted at six sites inside `walkWithLineBreaksChars` (`FlatLexerCharChunkMultilineWalker.java:123`, `:150`, `:160`, `:176`, `:207`, `:244`). A local `refill` deletes those six copies. The two `scanSelfLoopChars` bodies (`FlatLexerCharChunkScanner.java:609–617` and `FlatLexerCharChunkMultilineWalker.java:452–460`) are the same loop. One package-private leaf is enough. The two walks stay separate: one accepts a compressed token, the other walks a line break.

`STOP_FALLBACK_ONE` is the defect. `scanPageLoop` (`FlatLexerCharChunkScanner.java:245–256`) on stop code 6 calls the full `String` chunk scanner for a one-slot window and then adopts that scanner's stop. A miss is not dropped: a non-`STOP_FULL` result breaks out of the page. The problem is that one private code means all of the following:

- a token that starts on the chunk boundary and must not be treated as EOF (the case the class javadoc at `:35–41` describes);
- `t >= 128` inside `scanChunkEager` and `scanChunkLineFree`;
- a self-loop whose next character is non-ASCII;
- a compressed walk that is not a plain token, a keyword, or an eligible skip;
- a leading run that hits the end of the final chunk, because `scanLeadingRunChars` returns `-1` for both "hit the window" and "not eligible."

`STOP_REFILL` (`:203–207`) is the honest window reset. Virtual-thread bailout before the loop (`:114–116`) is an entry guard and is fine. Semantic bails should return the `String` scanner's own stop, or call the existing complex-token writer. `scanLeadingRunChars` needs two results. Do not add another scanner to this file. At 822 lines it is the next one that hits 1,000.

`CodePointByteFrontierScanner` (368 lines) is the same kind of twin, and the same rule applies. The scan loop stays monomorphic. Cold edge resolution is already shared: `stampColdStart` and `resolveColdEdge` live on `CodePointFrontierScanner` and the byte scanner calls them (`CodePointByteFrontierScanner.java:254–257`). The line-break policy is not shared. `skipLeadingRun` (`CodePointFrontierScanner.java:507–540`) and `skipLeadingRunBytes` (`CodePointByteFrontierScanner.java:320–351`) encode the same `"\r\n"` versus bare `'\r'` rule. `classifyKeyword` and `classifyKeywordBytes` are the same one-liner. One static line-break step, small enough for C2 to inline, keeps the two loops and deletes the policy copy. A cursor interface on the hot loop would put a virtual load back on the path this split exists to remove. Do not add a third frontier scanner.

The same "is this the packed lexer subclass" test is then routed three times: `CodePointFrontierScanner.nextLexerToken`, `CommonTokenStreamCursor.advanceNonEOF`, and `SlidingWindowTokenSupport.fetchNext`. `Lexer.nextToken` already calls `nextLexerToken` (`Lexer.java:302–307`). Extend that entry. The cursor and the sliding window should not name `CodePoint8BitCharStream`. `advanceNonEOFByte` (`CommonTokenStreamCursor.java:320–341`) reloads `ds0` and restamps a token that `nextByteToken` already stamps. `CommonTokenStreamCursor` went from 672 lines to 712 for that ladder. `TokenList.modCountFast` (`TokenList.java:150–152`) exists so the cursor can read `AbstractList.modCount`, and it pushed `TokenList` from 994 lines to 998. That getter belongs on `TokenListSupport`.

## 6. One UTF-8 decoder, and it consumes a byte only after it owns it

`CodePointBuffer.Builder.appendUtf8` (`CodePointBuffer.java:440–443`) correctly forwards to `CodePointUtf8ChunkDecoder`. That is the public incremental API and it should stay, together with `finishUtf8`.

`CharStreams` still has a second policy. `fromStream` decodes with `CharsetDecoder`. `fromByteBuffer` (`CharStreams.java:539–639`) special-cases ISO-8859-1, special-cases all-ASCII UTF-8, special-cases heap all-ASCII US-ASCII, and otherwise opens another `CharsetDecoder` loop. `findFirstNonAscii` exists in both `CharStreams` and `CodePointUtf8ChunkDecoder`. The three `fromByteBuffer` overloads match `fromStream` and should stay. The body should be: empty, Latin-1 copy, UTF-8 `appendUtf8`, otherwise one shared charset loop. `CharStreams` went from 768 lines to 886 because of that ladder. The overloads did not require the ladder.

Inside the new decoder the 2/3/4-byte rules are written twice, in `decodeArray` (`CodePointUtf8ChunkDecoder.java:167–269`) and in `completePending` (`:272–280`). One `feed(byte)` transition deletes the second copy.

The position update is not atomic. On a heap buffer, `appendUtf8` sets `position` to `limit` and only then calls `decodeArray` (`CodePointUtf8ChunkDecoder.java:57–58`). On a direct buffer it `ByteBuffer.get`s into the builder's `BYTE` array before the builder position accounts for a non-ASCII tail (`:73–81`). A failure after that `get` has dropped bytes: they are no longer in the source, they are not all in `utf8Pending`, and they are not all in the logical builder. Carry is a raw `int` on the builder (`CodePointBuffer.java:199`). Every other append path has to remember `finishUtf8()` (`CodePointBuffer.java:356`, `:388`, `:412`) or a later `append(CharBuffer)` turns a partial sequence into `U+FFFD`. Do not consume a source byte until the code point or the pending word owns it. Finish the carry in `build()` only.

## 7. One post-SLL context-follow policy

Removing the `0xFD` probe from `adaptivePredictAfterLl1` is the right deletion. `ParserATNSimulator.java:871–877` now treats `LL1_CHECK_CTX_FOLLOW` as "fall through to the DFA" and treats `LL1_CHECK_PRECEDENCE` as the precedence cache. Unambiguous SLL no longer specializes on caller context. Keep that.

`ContextFollowAnalyzer.probeOnFullContext` (`ContextFollowAnalyzer.java:557–576`) is the real gate: base simulator, `optimize_ll1`, no global-context DFA, no debug, seed byte `0xFD`, then `probe`. `probe` does not repeat those checks.

The callers do not share one policy.

- `ParserSimulatorColdSupport.tryFastFullContext` (`ParserSimulatorColdSupport.java:152–156`) probes only when `!precedence && s0full == null`, then tries the shadow DFA. `adaptivePredictSlow` and `completeAccept` go through it.
- The exec arm at `ParserATNSimulator.java:1917–1921` calls `probeOnFullContext` itself, including on a precedence DFA, and only when `D.predicates == null`. It then goes to `execTransientFullContextLL` and skips the shadow DFA.

Precedence is excluded in one site and allowed in the other. The simulator still names the analyzer. One method on `ParserSimulatorColdSupport`, called from all three sites, is the method that already exists. `tryFastFullContext` should be that method for the exec arm too. `probe` stays the table lookup.

`ParameterizedAstCloner` (`ParameterizedAstCloner.java:92–95`) returns early so an option block is cloned verbatim and `key=value` is not treated as a rule label. That is one early return in the method that already special-cases `NOT` and `ASSIGN`. `IncrementalLexerSession.java:362` seeks to 0 before `lexInitial` on stack overflow. That is one line at the full-relex boundary. Both stay.

## 8. The EOF bit, the packed cursor, and the compare

`FLAG_STATIC_EOF_ERROR` is one bit on `DFAState.prePubFlags` (`DFAState.java:84`, `:571–583`). `DFAState` went from 995 lines to 999 because the flag and `isStaticEofError` stayed here after `markStaticLexerStart`, the skip and hidden syncs, and `getEdgeMap` moved to `DFAStateEdgeSupport` (964 → 991). That split is right. The next flag method does not go on `DFAState`.

The proof belongs in one place. `ColdDfaSupport.isStaticEofError` (`ColdDfaSupport.java:266–292`) is that place. `FlatLexerTableBuilder.java:429` ORs the new bit with a second `isStaticEofError` (`:603–622`) that repeats the cold proof without the frozen-transition short circuit. Trust the bit, or call `ColdDfaSupport` once. `fastMasks[1]` used to be the skip-CR flag and now packs CR in bit 0 and EOF in bit 1 (`LexerStaticFastPathAnalyzer.java:87`, `:92`, `:200`). `ModeStartSummary` already has `startEofError`. Store that, and stop narrowing the CR test with `& 1L`.

The hot-loop checks in front of the cold edge (`CodePointFrontierScanner.java:353–354`, `CodePointByteFrontierScanner.java:248–249`) have to stay, or the allocation win disappears. `CodePointLexerRunner.java:219–220` and `LexerPredEdgeTable.java:159–160` are the same check twice on one resolution path. Keep it at the shared resolve only.

`FlatCstPackedCursor` (213 lines) is the right type. `FlatCstParserSupport.fastLa1`, `tryMatchPacked`, `tryConsumePacked`, and `invalidateCursor` (`FlatCstParserSupport.java:939–985`) are one-line forwards. They are the codegen surface. They earn their keep. The file went from 924 lines to 986 on that Javadoc. The next packed-cursor method lands on `FlatCstPackedCursor`, not here. The same validity conjunction is written three times inside the cursor (`FlatCstPackedCursor.java:50–53`, `:73–77`, `:102–106`). One `pageOrNull` makes the three hot methods a load and a compare.

`ContentPreservingOutputWriter` went from 279 lines to 500, and the old `content.getBytes(charset)` compare is gone. `close` (`ContentPreservingOutputWriter.java:181–193`) compares the `CharSequence` and, on mismatch, rewrites through a new stream. A mid-file mismatch does not splice the destination. The ASCII path (`compareAsciiChunked`, `:393–418`) and the `CharsetEncoder` path (`isIdenticalViaEncoder`, `:422`) are the two strategies, and a non-ASCII character restarts the encoder from byte 0 rather than leaving a cursor mid-file. That replacement should stay. Do not add a third compare. If the ASCII path has to fall into the encoder mid-buffer (`:410–411`), the branch is optional: either prove the whole buffer is ASCII first, or always stream with the encoder.

`SmallChildListWalker.walkIterative` (`SmallChildListWalker.java:103–114`) skips the `ThreadLocal` and `clearCacheAndRelease` on a virtual thread, and `newBundle(false)` skips the `SoftReference`. That is a second lifetime for the bundle. `ThreadScratchPool.isCurrentThreadVirtual` is the pool's own detector, and that pool already has a bounded virtual-thread stripe. Use that policy. `FlatCstTriviaBridge.isCurrentThreadVirtual` should not become the walker’s thread test. `TokenListSupport.nextDirLen` throwing before `len <<= 1` sticks at 0 is the right one-line guard. Leave it.

`SlidingWindowTokenStream.setMaxBufferedTokens` is a real stream property. The same cap expression is then tested in `SlidingWindowTokenSupport` and again in `SlidingWindowTokenStream`, and `evictIfReady` was widened so the support class can reach it. One `reserveSlot()` that evicts or throws, called before the page allocation, is enough.

## 9. File-size watch

None of these crossed 1,000 in this commit. The ones that will on the next feature are listed with the home of that feature.

| File | Lines before → after | Where the next edit goes |
| :--- | ---: | :--- |
| `ParserATNSimulator.java` | 3,211 → 3,195 | Already over the cap. This commit shrank it. Keep shrinking. |
| `DFAState.java` | 995 → 999 | Flag bit stays. The next flag method goes to `DFAStateEdgeSupport`. |
| `TokenList.java` | 994 → 998 | `modCountFast` moves to `TokenListSupport`. |
| `Tool.java` | 998 → 996 | Direct-parse dispatch stays a call. |
| `FlatCstBuilder.java` | 984 → 993 | No new helper here. |
| `Lexer.java` | 996 → 993 | `nextToken` keeps one call to `nextLexerToken`. |
| `LexerStaticFastPathAnalyzer.java` | 976 → 992 | EOF proof stays in `ColdDfaSupport`. |
| `DFAStateEdgeSupport.java` | 964 → 991 | This is the home of the start-flag methods that left `DFAState`. |
| `FlatCstParserSupport.java` | 924 → 986 | Forwards stay. The next cursor method goes to `FlatCstPackedCursor`. |
| `CharStreams.java` | 768 → 886 | Overloads stay. The charset ladder moves behind `appendUtf8` and one decoder loop. |
| `FlatLexerCharChunkScanner.java` | new, 822 | No fourth scanner. Split only if a new token kind would cross 1,000. |
| `DirectG4RuleParser.java` | new, 849 | Element parsers extract before the next grammar construct. |
| `DirectLeftRecursiveRuleAnalyzer.java` | new, 704 | Becomes the only classifier. Does not gain a second render path. |
| `BoundedLL2Optimizer.java` | 399 → 643 | Absorbs the precedence collision builder. Does not gain a sibling optimizer. |
| `ContentPreservingOutputWriter.java` | 279 → 500 | Stays one class. Does not gain a third compare. |
| `CommonTokenStreamCursor.java` | 672 → 712 | Loses the 8-bit ladder. |
| `CodePointFrontierScanner.java` | 561 → 629 | Keeps the char loop and the shared cold helpers. |

## What the next edit keeps

Keep `USE_CHAR_CHUNK` as a `static final` consulted at the two `dispatch == 2` sites, and keep the `char[]` chunk loops monomorphic. Keep the byte frontier loop monomorphic, with `stampColdStart` and `resolveColdEdge` shared. Keep `appendUtf8` / `finishUtf8` as the incremental API, after the position update is fixed. Keep `FLAG_STATIC_EOF_ERROR` on `DFAState` and one proof in `ColdDfaSupport`. Keep `0xFD` off the LL(1) fast path. Keep `FlatCstPackedCursor` and the one-line forwards on `FlatCstParserSupport`. Keep `DirectJavaLl2ChoiceSupport` as the only LL(2) printer, after the two arm printers become one. Keep `StGroupBridge`, `ErrorFormatLoader`, and `ServiceLoaderFallback` as cold walls.

Delete the second success path only after `DirectG4Parser` reports the diagnostics the ANTLR 3 parser reports today. Until then, `Antlr3GrammarParserFallback` may stay as the error path. It may not stay as a peer parser of grammars the direct parser already accepts.
