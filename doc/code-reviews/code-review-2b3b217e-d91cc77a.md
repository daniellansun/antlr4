# Code Review: `2b3b217e` through `d91cc77a`

**Range.** The 21 commits are exactly `2b3b217ed5f5d5a5bcb7ec3cfedcec139f290f47..d91cc77aea6b2fa6d59ec4490b5e7432634c75d7`, in ancestry order. `git rev-list --reverse` and the requested list compare equal as a sequence. `2b3b217e` (*Refactor Java codegen & ATN caches per Grok review*, 2026-12-27) is the first. `d91cc77a` (*docs: synchronize and audit living documentation for 4.13.2.25-SNAPSHOT*, 2026-12-31) is the tip, and it is `HEAD`. The parent of the range is `96be174ac` (*Add structural code review of 718eaccc through 5ec04b5a*).

**Tree.** `d91cc77aea6b2fa6d59ec4490b5e7432634c75d7`. Root POM version `4.13.2.25-SNAPSHOT`.

**Diff.** 788 files, +97,655 / −9,884 against `96be174ac`. That count includes tests, docs, skills, plans, and the Javadoc pass in `97d8ce9d4` (465 files, +22,142 / −295). Production Java under `runtime/Java/src`, `tool/src`, and the two Maven plugin main trees goes from 599 files to 719. One hundred twenty files were added. None were removed. `Java.stg` goes from 1,587 lines to 1,054.

**Scope.** Production Java in those trees, plus `tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`. Tests are cited only where they pin a production contract. Docs, skills, perf reports, and `doc/opt-plans/` in this range are outside the structural findings. The Javadoc pass is in the diff and is not, by itself, a finding.

**Method.** Line counts are `wc -l` at `d91cc77a`. The before column is the same count on `git show 96be174ac:<path>`. A finding appears below only when the cited lines were read in `d91cc77a`. The deep read covered the four items in the `96be174ac` review, rule-entry `EntryKind`, the green and flat CST emitters and their set-recovery calls, the flat-lexer string/byte split, static lexer version dispatch, the ATN v4 entry, and the repair-strategy entry. Files that were sized and not line-reviewed are not given a pass or a fail.

**Verdict.** The structural bar is not met. The four items from the review of `718eaccc..5ec04b5a` were addressed, and those repairs should stay. This range then grew a second compiled rule renderer for green CST, and it put the `lineFree` flag back into the byte lexer walk that the string path had just split apart to protect the inline budget.

## What the previous review asked for

These four were the blockers at `5ec04b5a`. They are in better shape at this tip.

`Java.stg` `RuleFunction` (520–524), `LeftRecursiveRuleFunction` (530–535), and the choice templates from `CodeBlockForOuterMostAlt` through `PlusBlock` (559–583) print `<_java>`. `OutputModelWalker` fills that formal by calling `St4JavaFragmentBridge.populate` (262–264), which calls `DirectJavaRuleEmitter` and `DirectJavaChoiceEmitter` (`St4JavaFragmentBridge.java` 86–136). `RuleFunction.EntryKind` is the discriminator (`RuleFunction.java` 115–171). `JavaOutputModelOptimizer.optimizeNormalRuleEntry` writes the enum and the matching payload in the same straight-line block (154–232): `compactRuleEntry` with `COMPACT_RULE_ENTRY`, then `compactSingleAltEntry` with `COMPACT_SINGLE_ALT_ENTRY`, `directAltLabel` with `DIRECT_ALT_LABEL`, `deferredLL1Block` with `DEFERRED_LL1_BLOCK`, `deferredAltBlock` with `DEFERRED_ALT_BLOCK`. `resolveEntryKind` (337–356) returns a non-`STANDARD` enum before it consults those fields. `DirectJavaRuleEmitter` switches on the enum and then reads `deferredLL1Block.stateNumber` or `directAltLabel` as payload (the calls at 158, 167, and 208).

The leaf statements remain in both places, and that is the override surface rather than a second rule prologue. The cold path writes them in `DirectJavaOpEmitter.emitMatchToken` (313–334). The StringTemplate path still has `MatchToken` in `Java.stg` (624–627), and the bridge splices the already-rendered child (`St4JavaFragmentBridge.emitOpList`, 179–209) so a custom `Target` template override survives. This review did not re-run `TestDirectJavaEmitterParity`. A change to either `MatchToken` has to be typed in the other, and the parity test is what notices.

`validImportTypes` is the map `isValidImport` reads once `BasicSemanticChecks` has been initialized. The static block (34–40) installs `externalImportTypes`, and `isValidImport` (81–100) uses that supplier when it is non-null. Assigning the public field initializes the class first, so the supplier is in place before the assignment is visible. Until that class is loaded, `SemanticPipeline` constructs `BasicSemanticCheckEngine` directly and the null supplier reads `DEFAULT_IMPORT_PAIRS` (46–52). `createDefaultValidImportTypes` (43–49) copies those pairs into the public map. An absent key and a null map both accept the import, which is the old `MultiMap` contract: the error fires when the delegate type is present and the delegator type is not in its list.

`ATNCacheSupport` is 191 lines, down from 899. It is the structural-mutation collaborator: `invalidateClosureTables` (26–48), `clearDFA` (54–127), `freezeStatesSnapshot` (129–141), `addState` (156–164), `removeState` (166–173), `defineMode` (175–181), and `defineDecisionState` (183–190). The LL(1) republish inside `clearDFA` (112–121) is the reset of that cache, called under `precedenceLL1Lock`. Keyword classification builds one key. `LexerKeywordTable.signature` (449–451) is the only `(len << 24) | (first << 16) | (mid << 8) | last`, and the four probes call it.

`nonFragmentRuleCount` on the visitor is the storage for the legacy walker. `BasicSemanticChecks` overrides `getNonFragmentRuleCount` and `setNonFragmentRuleCount` (95–102). The engine updates the count through those methods (253, 264, 354).

## What else holds

No production Java file moved from below 1,000 lines to 1,000 or above. `ParserATNSimulator.java` went from 3,305 to 3,211. `LexerATNSimulator.java` went from 1,079 to 1,052. `Parser.java` went from 1,659 to 1,651. `Grammar.java` went from 1,444 to 1,437.

New `Target.supports*` hooks added in this range default to `false` (`supportsStaticLexerDfa` at 891, `supportsStaticParserDfa` at 904, `supportsSoftKeywords` at 917, `supportsAstProjection` at 928, `supportsGreenCst` at 940). `JavaTarget` turns the static-DFA, AST, and green-CST hooks on only from the matching tool flag (751–763, 966–977). `supportsSoftKeywords` returns `true` (946–947). `SoftKeywordLowerer.lower` returns before any ATN edit when the grammar has no soft site (156–158), and `MatchToken` records `softKeywordText` only when a non-empty `text` option is present. A grammar that does not use the option keeps the previous match chain.

`ParameterizedRuleExpander.expand` runs after import integration and before `reduceBlocksToSets` (`GrammarTransformPipeline.process`, 68–72). `expandParameterizedLoops` (121–123) returns immediately when the receiver is `GrammarTransformPipeline`.

`ResilientErrorStrategy` extends `DefaultErrorStrategy` (58). `BoundedRepairErrorStrategy` extends `ResilientErrorStrategy`. `recoverInline` and `sync` call `AtnRepairSimulator.findRepair` (249 and 303) and then `super` when there is no plan. `Parser` still constructs `DefaultErrorStrategy` by default; the class comment on `ResilientErrorStrategy` (23–25) says so.

`ATNDeserializer.SERIALIZED_VERSION` is 3 (41). `deserialize(int[])` (246–248) is the version-4 entry. `ATNv4Deserializer.deserialize` refuses any version other than 4 (42–47) and then calls `ATNVarint32Deserializer.deserializeSections` (60–61). There is no second edge loop on that path.

`IncrementalParserATNSimulator` extends `ParserATNSimulator` (36). Its constructor forces `optimize_tail_calls` and `enable_global_context_dfa` off (49–51) so full-context prediction keeps the physical caller depth that green CST records. `GreenCst.adaptivePredict` documents that depth (`GreenCstParserDriver.java` 503–510).

The string-side flat lexer split should stay. `FlatLexerTable.scanPage` sends `packedParams < 0` to `FlatLexerLineFreeScanner.scanPage` and does not pass a boolean into the eager walk (692–699). `walkDirect` (554–597) has no `lineFree` parameter. Its comment (547–552) is the inline budget: five arguments, `<= 325` bytes, a separate `scanSelfLoopEager`. `FlatLexerLineFreeScanner` (19–23) states why the eager loops must not carry the flag.

## 1. Green CST rule rendering is a second copy of the flat renderer

`GreenCstBuilder` is a different tree from `FlatCstBuilder`. Flat stores token indexes in four columns (`FlatCstBuilder.java` 31–34, 54–56). Green stores relative widths, trivia, and slice refs (`GreenCstBuilder.java` 15–18, 51–70). That split should stay. The compiled rule text should not have been copied to get it.

`OutputModelController.buildParserOutputModel` runs both gates (159–164). `supportsFlatCst` is `gen_flat_cst` (`JavaTarget.java` 740–741). `supportsGreenCst` is `gen_green_cst` (976–977). Nothing chooses one. Both append into `parser.flatCstMethods`:

- `GreenCstCodeGenSupport` (83–89) assigns the list when it is null and otherwise `addAll`s.
- `Java.stg` (308–309) prints `<parser.flatCstMethods>` whenever the list is non-null.

The field contract says the list is null when `flatCstEnabled` is false (`Parser.java` 57–63). `-green-cst` alone leaves `flatCstEnabled` false and still fills the list. Both flags emit `<rule>Flat` and `<rule>Green` for one rule. The emission works because the template tests the list, not the flag. The comment tells the next edit the opposite.

The op and choice emitters already take one context. `FlatCstRuleEmitter.EmitContext` (84–116) carries `driverVar` (`_fc` or `_gc`), `workerSuffix` (`_flat` or `_green`), and `precPrefix`. `FlatCstOpEmitter` and `FlatCstChoiceEmitter` print those fields. The three helpers that wrap a rule do not. They were copied:

| Flat | Green | What the copy changes |
| --- | --- | --- |
| `renderDirectPrecSwitchFlat` (299–327) | `renderDirectPrecSwitchGreen` (159–186) | `FlatCstBuilder _fc` / `_precSwitchFlat` versus `GreenCstParserDriver _gc` / `_precSwitchGreen` |
| `renderOutlinedAltHelperFlat` (329–360) | `renderOutlinedAltHelperGreen` (189–218) | the same substitution, then both call `FlatCstOpEmitter.emitSrcOps` |
| `renderDirectLl2SwitchFlat` (362–403) | `renderDirectLl2SwitchGreen` (221–263) | the same substitution, including the inner `la(2)` switch |

`renderPrivateWorker` on the flat side (181–286) and `renderPrivateWorker` on the green side (100–156) are the same try / catch `RecognitionException` / finally `exitRule` or `unrollRecursion` shape. Green adds the `tryReuseRule` guard (114–121). Flat adds the broad-eligibility arguments, locals, and user `catch` clauses (195–271). Those two prefixes are the real difference. The three helper copies are not.

Render the three helpers once, from `EmitContext`, and add the driver type name next to `driverVar`. Keep `tryReuseRule` as the green prefix inside one `renderPrivateWorker`. `DirectJavaGreenCstEmitter` then keeps the two public entry wrappers (`<rule>Green()` and `<rule>Green(IncrementalParseSession)`, 68–96) and stops being a second switch writer. Point `flatCstMethods`'s comment at the list that both flags fill, or give green its own list that `Java.stg` prints beside it. One list is enough if the comment matches the writers.

The runtime drivers have already started to disagree on a shared recovery call. `FlatCstRecoverySupport.recoverInlineAndDrain` inserts a synthetic error leaf only when `recordMissingAsError` is true and the recovered token index is −1 (236–237). Flat set misses pass false: `OP_MATCH_SET`, `OP_MATCH_SET2`, `OP_MATCH_SET_MASK`, and a failed `OP_MATCH_SET_EOF` (`FlatCstBuilderOps.java` 426–452). Green `matchSet`, `matchSet2`, `matchSetMask`, and `matchSetEOF` (`GreenCstParserDriver.java` 302–337) all miss through `GreenCstDriverSupport.recoverInlineAt`, which passes true (237–242). A missing set token becomes an error leaf on the green tree and is omitted on the flat tree. Neither call site says that split is the contract.

Pick one contract and make both set-miss calls pass that boolean from one helper. If green must record the missing token, the flat set arms should say why they pass false. If they must agree, `recoverInlineAt` is the wrong door for a set miss.

Two other driver differences are real and should stay, with the reason written once. `FlatCstBuilder.adaptivePredict` always tries `tryFastSll` (518–524). `GreenCstDriverSupport.adaptivePredict` skips that fast path when `incSim` is installed and always builds a spine, then records full-context depth (220–234). That is the `P-4` behavior the incremental simulator's constructor is there to preserve. The deferred-sync flush walks the same live-prefix-then-saved-frames shape in `FlatCstBuilderOps` (521–549) and `GreenCstDriverSupport.DeferredSyncTracker.flush` (431–456), and both end at `installDeferredNextTokens`. The frame sources differ (the flat frame stack versus the green rule and invoking-state stacks), so one flusher needs a frame cursor. That cursor is worth it only after the renderer copy is gone. Folding the green slab back into `FlatCstBuilder` would drop slice refs and relative widths.

## 2. The byte flat lexer puts `lineFree` back into the walk the string path split apart

`FlatLexerLineFreeScanner` (19–23) and `FlatLexerTable.scanPage` (686–699) exist so an eager-line hot loop has no `lineFree` branch and a line-free loop carries no line or column registers. `FlatLexerTable.walkDirect` (554–597) is that eager loop. On `'\n'` or `'\r'` it returns `WALK_LINE_BREAK` (586–587). The sealed-exit test inside the self-loop arm is `t < 128 && t != '\r'` (569).

`FlatLexerByteScanner` is 861 lines and undoes that split. `walkDirect` takes `lineFree` (130–131). The newline bail is `if (!lineFree && (t == '\n' || t == '\r'))` (160–161). The sealed-exit test in the accept arm is `t < 128` with no `'\r'` exclusion (147–150). `scanChunk` (621–644) then unpacks `lineFree`, `safeCoords`, `leadingSpaceTabOnly`, `hasExt`, `emitHidden`, `skipEligible`, and `hiddenEligible` into one loop. The string side keeps those as separate chunk methods and lets `scanPage` pick the method.

The cold multiline walk has forked the same way. `FlatLexerLineBreakWalker.walkWithLineBreaks` (103–180) is the string walker. On a self-loop it can call `scanExclMultiline` (137–141), and its sealed exit is `t < 128 && t != '\r'` (177). `FlatLexerByteScanner.walkWithLineBreaks` (290–346) is a private twin. It strips the exclusion tag bits and calls `scanSelfLoopMasks` (320–324). It does not call `scanExclMultiline`. Its sealed exit is `t < 128` (344). This review did not run `javap` on these methods, and it does not pick which sealed-exit predicate is the right token boundary. The source already shows they are not one predicate with a different character load.

Give the byte path the same entry split `scanPage` already uses. `packedParams < 0` selects a line-free byte walk and a line-free byte chunk, and those methods do not take `lineFree`. The eager byte walk stays a monomorphic Latin-1 load with the newline bail unconditional, matching `FlatLexerTable.walkDirect`. One cold `walkWithLineBreaks` sits next to `FlatLexerLineBreakWalker`. The character load is the parameter. `scanExclMultiline` stays on that cold path. Leave `FlatLexerTable.walkDirect`, `walkCompressed`, and `FlatLexerLineFreeScanner` as they are. A shared leaf with a character-source callback would put a call into the methods whose comments exist to stay inside 325 bytes.

`FlatLexerByteScanner` is still under 1,000 lines. The next feature added to `scanChunk` is what pushes it over, and the boolean unpacking at 633–644 is already the reason to split first.

## 3. Static lexer version 1 is a decoder the tool no longer writes

`StaticLexerDfaBuilder.buildEncodedSegments` writes `StaticLexerDfaV2Encoder.FORMAT_VERSION_V2` and only that version byte (142). `StaticLexerDfaDecoder.decodeAndPublishAll` still decodes version 1 when `raw[2] == 1` (78–85) by calling `decodeModeTable` (142–299): raw state meta, raw self-masks, raw `startTrans`, then a raw direct table or an uncompressed class row. Version 2 is a different encoding. `StaticLexerDfaV2Decoder` (16–27) expands RLE, column compression, unique rows, exclusion descriptors, and optional non-ASCII sidecars back into the same `FlatLexerTable`. The version byte is the right dispatch. Folding the two decoders into one walk would mix those layouts.

The tool has no writer for version 1. The in-tree version-1 bytes are built by `TestWave3Ef9StaticLexerRuntime`. `4.13.2.25` is still `SNAPSHOT`, so a generated parser from an intermediate commit of this line is the only compatibility surface for that blob. If that surface is accepted as frozen, leave `decodeModeTable` and stop adding fields to it. If it is not, delete the version-1 arm and retarget those tests at version 2. `decodeBase64Segments`, `publishAllAbsent`, and the shared meta checks stay. Version 2 uses them.

## Files near 1,000 lines

None of these crossed 1,000. The counts are `wc -l` at `d91cc77a`. The next edit to any file in the first group extracts a collaborator before adding a feature.

| File | Lines | What this review actually read |
| --- | ---: | --- |
| `Tool.java` | 998 | Not line-reviewed. Sized only. |
| `Lexer.java` | 996 | Not line-reviewed. Sized only. |
| `DFAState.java` | 995 | Not line-reviewed. Sized only. |
| `TokenList.java` | 994 | Not line-reviewed. Sized only. |
| `ATNConfig.java` | 988 | The diff against `96be174ac` adds Javadoc. The instance fields stay `state`, `altAndOuterContextDepth`, and `context`. |
| `BasicSemanticCheckEngine.java` | 984 | Import check and the non-fragment counter. The rest of the file was not line-reviewed. |
| `JavaTarget.java` | 979 | The new `supports*` overrides. |
| `FlatLexerByteScanner.java` | 861 | Finding 2. Split before the next chunk feature. |
| `ATNCacheSupport.java` | 191 | The mutation collaborator above. It should stay this size. |

Fifty-one production Java files are at 850 lines or more. That is the ceiling working. It is not room for another policy block inside `FlatLexerByteScanner.scanChunk` or another copied renderer beside `FlatCstRuleEmitter`.

## Approval bar

Do not treat a green reactor, or a green parity test, as approval for this range.

The green public entries may stay. The three helper renderers may not stay as copies. `EmitContext` already has the strings they differ by. The set-miss boolean needs one contract, written at the call. The byte lexer may keep monomorphic Latin-1 loads. It may not keep `lineFree` inside `walkDirect` and `scanChunk` after the string path removed that flag to hold the 325-byte budget. The cold multiline walk is one method. The version-1 lexer decoder is deleted, or it is explicitly frozen and left alone.

`EntryKind`, the `<_java>` bridge, `ATNCacheSupport` at 191 lines, `LexerKeywordTable.signature`, the `supports*` defaults, the repair subclass chain, `ATNv4Deserializer`'s call into `deserializeSections`, and the string-side `scanPage` split stay as they are.
