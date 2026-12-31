# Code Review: `229efc50`

**Commit.** `229efc50adba6cd53d8ba024f3ff17a5223cda42` (*refactor(runtime,tool): remediate code-review-2b3b217e-d91cc77a structural findings*, 2026-12-31). Parent `a411c536c`. The only later commit on `HEAD` is `7e2d285d9`, and it does not touch the files in this diff.

**Tree.** The production files below were read at this commit. `7e2d285d9` leaves them byte-identical.

**Diff.** 26 files, +2,789 / −1,201. Production Java is the CST emitters, the green driver, the byte flat lexer, and `StaticLexerDfaDecoder`. Six living-doc lines rename the byte scanners and bump the test inventory. This review did not recount those suites and did not run `javap`. The bytecode sizes in the commit message are not certified here.

**Scope.** The three findings in `doc/code-reviews/code-review-2b3b217e-d91cc77a.md`. A line is cited only when it was read in this tree.

**Verdict.** The structural bar is met. Each of the three findings was removed rather than relocated. The residuals below are the parts that must stay, and the one cold helper that is still a twin.

## 1. Green and flat rule text now have one writer

`DirectJavaGreenCstEmitter` is 77 lines. `emitRule` (39–43) writes the two public wrappers and then calls `FlatCstRuleEmitter.emitWorkerAndHelpers`. The three copied helpers (`renderDirectPrecSwitchGreen`, `renderOutlinedAltHelperGreen`, `renderDirectLl2SwitchGreen`) are gone.

`emitWorkerAndHelpers` (189–206) is the only renderer of the private worker, the precedence switch, the outlined arm, and the LL(2) switch. `renderDirectPrecSwitch` (370), `renderOutlinedAltHelper` (408), and `renderDirectLl2Switch` (435) take `EmitContext` and print `driverTypeName`, `driverVar`, `workerSuffix`, and `precPrefix`. `greenMode` is read in one place: `emitWorkerEntry` (282–284) emits `tryReuseRule` and returns. Broad-plan arguments stay off for green because `DirectJavaGreenCstEmitter` passes a null plan (43), and `emitBroadArgs` / `emitBroadLocals` / the user `catch` clauses key off `ctx.plan`.

`Parser.flatCstMethods` (59–64) now says the list is filled by `-flat-cst` or `-green-cst`, and that `-green-cst` alone leaves `flatCstEnabled` false. `FlatCstCodeGenSupport.appendFlatCstMethods` (122–129) is the writer that sets the flag. `GreenCstCodeGenSupport` (83–89) still has its own six-line append and does not set the flag, which is what keeps the `FlatCst` import off a green-only parser. That second append is the flag, not a second method renderer.

Set misses now share one contract, and the contract matches `Parser`.

`Parser._match` and `matchWildcard` miss through `_matchRecover` (304–307, 291–293). `_matchRecover` (483–487) calls `recoverInline` and, when the tree is being built and the token index is −1, adds an error node. `_matchSet`, `_matchSet2`, `_matchSetMask`, and `_matchSetEOF` miss through `_recoverInline` (414–457), which returns the token and does not add the error node. `reportMatch` (143–146 in `DefaultErrorStrategy`) ends the error condition. `_match` calls that before `consume` (307–308).

`FlatCstBuilderOps` (401–454) passes `recordMissingAsError = false` for `OP_MATCH_SET`, `OP_MATCH_SET2`, `OP_MATCH_SET_MASK`, and a failed `OP_MATCH_SET_EOF`, and leaves it true for a single token, EOF, or wildcard. The comment at 401–402 names those two `Parser` hooks. `FlatCstRecoverySupport.recoverInlineAndDrain` still inserts the synthetic leaf only when the flag is true and the index is −1.

`GreenCstDriverSupport.recoverInlineAt` (242–251) takes the same flag. `match` and `matchWildcard` pass true (122, and `GreenCstParserDriver.java` 291). `matchSet`, `matchSet2`, `matchSetMask`, and `matchSetEOF` pass false (190, 211). `IncrementalParserInterpreter.matchTerminalTransition` (331–334) appends a synthetic only for `AtomTransition` or `WildcardTransition`. `GreenCstDriverSupport.buildSpine` now calls `FlatCstParserSupport.createSpineContext` (391–396). The private `DriverSpineContext` subclass is gone.

`reportMatchIfNeeded` moved to before `isInErrorRecoveryMode` in `match`, `matchKw`, `matchSetEOF`, and the consume path (the hunks at the old lines 83, 106, 136, and 195). That is the order `_match` uses: end recovery, then record the leaf. Reading the mode after `reportMatch` would mark a recovered-and-then-matched token as an error leaf. The new order does not.

`adaptivePredict` (223–238) still skips `tryFastSll` when `incSim` is installed. The comment at 232–233 is the `P-4` reason. That split stays.

## 2. The byte hot walk no longer carries `lineFree`

`FlatLexerByteScanner.scanPage` (434–436) sends `packedParams < 0` to `FlatLexerByteLineFreeScanner.scanPage` and does not pass a boolean into the eager walk. `walkDirect` (184–226) has five parameters, an unconditional `'\n'` / `'\r'` bail (215–216), and no `lineFree` argument. `walkCompressed` (240–285) is the same shape. `scanChunkDirectSpaceTab` (507–529) tracks `curLine` and `lineStartPos` from the interpreter. It does not unpack `CHUNK_LINE_FREE`.

`FlatLexerByteLineFreeScanner.walkDirect` (73–112) is the other leaf. It calls `scanSelfLoopLineFreeBytes`, has no newline bail, and returns through `finishWalkBytes` with the state id tagged by `Integer.MIN_VALUE` (98–99). `scanChunkDirectSpaceTab` (221–232) keeps `safeCoords` and does not keep a line or a column. `FlatLexerByteTableSupport` holds the eager compressed and general page loops so `FlatLexerByteScanner` could shrink from 861 lines to 656. The line-free class is 778. Neither file crossed 1,000.

`handleComplexToken` (302–408) still reads `lineFree` from `packedParams`. Both the eager chunks and `FlatLexerByteLineFreeScanner` call it (621, and the line-free calls at 333, 522, and 752). That matches the string side: `FlatLexerLineFreeScanner` calls `FlatLexerTableSupport.handleComplexToken`, and the line-free bit is decoded once in the cold record writer. The hot chunk loops stay monomorphic. Do not push that flag back into `walkDirect` or `scanChunkDirectSpaceTab`.

The cold multiline walk is one method. `walkWithLineBreaks(String, ...)` (112–118) forwards to the six-argument method with a null byte array. `FlatLexerByteScanner.handleComplexToken` (346) calls that method with a null string. The sealed-exit test is `t < 128` (223), and the comment names the builder invariant. `FlatLexerTableBuilder` sets `FLAG_SEALED_EXIT` only when there is no LF or CR self-loop and both `raw['\r']` and `raw['\n']` are `EDGE_ERROR` (440–443). `StaticLexerDfaDecoder.isValidStateMeta` (100–105) rejects a sealed flag without a self-loop, without `FLAG_EOF_ERROR`, or with an LF/CR loop flag.

`FlatLexerTable.walkDirect` and `walkCompressed` still write `t < 128 && t != '\r'` (569, 624). This commit left those four string hot classes alone. Under the builder invariant the extra conjunct does not change the accept: `'\r'` misses the early return, the edge load is `EDGE_ERROR`, and the walk breaks with the same accept position before the newline bail at 586. The byte walk returns one load earlier. Leave the string spelling in place unless a later change is willing to give up that bit-identity. Do not "align" it by editing only one of the two string methods.

`advanceLineSelfLoop` (408–453) and `advanceLineSelfLoopBytes` (455–500) are still the same loop. One loads with `charAt` and calls `FlatLexerTable.scanSelfLoop`. The other loads with `data[pos] & 0xFF` and calls `FlatLexerByteScanner.scanSelfLoopMasks`. `charAtOrEof` (285–289) already exists for the outer walk. Folding the two line-self-loop helpers through that load is the remaining deletion. It is cold, and it is not a reason to merge the hot walks back together. `scanExclMultiline` (292) keeps the `String.indexOf` stop. `scanExclMultilineBytes` (358) is the linear Latin-1 scan. Those two stay split. `byte[]` has no `indexOf`.

`walkWithLineBreaks` (135–142) takes a nullable `String` and a nullable `byte[]`, and `charAtOrEof` treats a non-null `byte[]` as the winner. The two call sites pass exactly one buffer. A byte[] overload next to the string overload (112) would keep a double-null or a double-non-null pair out of the signature. The loop itself should stay one loop.

## 3. Format v1 decoding is gone

`StaticLexerDfaDecoder` is 240 lines, down from 453. `FORMAT_VERSION` 1 and `decodeModeTable` are gone. `decodeAndPublishAll` (67–72) requires magic `'A' 'L'` and `FORMAT_VERSION_V2`, and otherwise publishes every mode absent. Version 2 still expands in `StaticLexerDfaV2Decoder`. The shared meta and start-edge checks stayed in this file, which is where version 2 already called them.

`scanSelfLoopOrExclBytes` remains only in `doc/perf-reports/`, which this commit correctly left alone. The living docs now name `scanSelfLoopEagerBytes` and `FlatLexerByteLineFreeScanner`.

## What this commit must not undo

No production file in the diff crossed 1,000 lines. `FlatCstParserSupport.java` is 924. The next edit there extracts before it adds a feature.

Keep one `emitWorkerAndHelpers`. Keep `tryReuseRule` as the green prefix. Keep set misses on `recordMissingAsError = false` and single-token, EOF, and wildcard misses on `true`, in `FlatCstBuilderOps`, `GreenCstDriverSupport`, and `IncrementalParserInterpreter` together. Keep `scanPage`'s `packedParams < 0` dispatch and the two byte `walkDirect` leaves. Keep `handleComplexToken` as the only byte path that reads `lineFree`. Keep version 2 as the only static-lexer blob the tool writes and the runtime accepts.

The line-self-loop twin in `FlatLexerLineBreakWalker` is the one copy still worth deleting. It does not reopen the three findings.
