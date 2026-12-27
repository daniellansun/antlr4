# Code Review: `718eaccc` through `5ec04b5a`

**Range.** The 65 commits are exactly `5624432b..5ec04b5a`, in ancestry order. `718eaccc` (*prepare for next development iteration*, 2026-12-22) is the first. `5ec04b5a` (*Add JDK 11/17/21/25 CI verification built with JDK 8 and fix cross-JDK test harness flags*, 2026-12-27) is the tip. `git rev-list` and the requested list compare equal as a sequence.

**Tree.** `5ec04b5a`. Root POM version `4.13.2.25-SNAPSHOT`.

**Diff.** 727 files, +138,985 / −109,878 against `5624432b`. That count includes tests, docs, skills, and reports. Production Java adds 102 files.

**Scope.** Production Java under `runtime/Java/src`, `tool/src`, and the Maven plugin main trees, plus `tool/resources/org/antlr/v4/tool/templates/codegen/Java/Java.stg`. Tests are cited only where they pin a production contract. Docs, skills, perf reports, and the lessons-learned archive in this range are outside the structural findings.

**Method.** Line counts are `wc -l` at `5ec04b5a`, and the same count on `git show 5624432b:<path>` for the before column. A finding appears below only when the cited lines were read in `5ec04b5a`. The deep read covered the direct Java emitters, the semantic-check split, `ATNCacheSupport` and `AtnOptRegistry`, flat CST, the flat parser DFA gates in `ParserATNSimulator`, predicate CSE, and the keyword tables. Small new types that were inventoried and not line-reviewed are not given a pass or a fail.

**Verdict.** The structural bar is not met. The HotSpot splits, the single `AtnOptRegistry` slot, and the flat-CST string owner should stay. The same range transcribed `Java.stg` into a second Java renderer, and it left `BasicSemanticChecks.validImportTypes` as a public matrix that import checking no longer reads.

## What holds up

These parts are the reason the findings below are about structure. They should stay.

`AtnOptRegistry` is one lazily installed object behind `ATN.getOptRegistry()`, with the structural epoch captured at install time (`AtnOptRegistry.java` 52–67, 109–118). Keyword tables, minterms, flat parser DFAs, and the other cold caches are slots on that object. They are not new fields on `ATN`, `DFA`, or `DFAState`. `ATN.java` is 974 lines.

`FlatCstCodeGenSupport` renders flat rule text once onto `Parser.flatCstMethods` (`FlatCstCodeGenSupport.java` 18–27, 86–87). `Java.stg` prints that list (`Java.stg` 308–309). `DirectJavaMetadataEmitter` prints the same list (`DirectJavaMetadataEmitter.java` 151–155). Flat CST has one text owner. That is the pattern the rule renderer did not follow.

`FlatCstBuilder` (946 lines) keeps the hot entries as short fast paths that bail into Ops. `enterRule` (188) and `pushRecursion` (318–361) do that. The cold dispatch lives in `FlatCstBuilderOps`: `matchSlowDispatch` (419) is documented as staying above 325 bytes so it does not inline into `match` / `matchSet2` / `matchSetMask` (414–418), and `syncOrRecoverSlow` (530) is documented the same way for `syncLa` and `syncPredict` (524–528). That split is the inline budget. Folding Ops back into the builder would put the cold switch on the hot type.

`PredicateAllowListMatcher` is still the predicate grammar. `PredicateCseSupport` resolves symbols and caches results (`PredicateCseSupport.java` 770–829). It does not contain a second expression parser. The matcher grew from 336 lines to 857 because the grammar grew in place, as the nested `Parser` at line 304.

`DefaultErrorStrategy.java` went from 1,012 lines to 928. `ParserATNSimulator.java` went from 3,358 to 3,305. `LexerATNSimulator.java` went from 1,150 to 1,079. `Parser.java` went from 1,691 to 1,659. `Grammar.java` went from 1,482 to 1,444. No production Java file crossed 1,000 lines in this range.

`LexerKeywordRuleSim` is a cold, bounded ASCII verifier for keyword factoring (`LexerKeywordRuleSim.java` 18–31, `MAX_SIM_CONFIGS = 256`, `MAX_RULE_CALL_DEPTH = 16`). It is not on the per-token path. The four `matchesInner*` loops in `LexerKeywordTable` (lines 434, 444, 454, 464) stay separate so each leaf can remain a tiny monomorphic compare.

The flat-table gate is inlined three times, and the three copies agree on the encoding in `FlatParserDfaTable.minAllow` (`FlatParserDfaTable.java` 79–86, 110–114): `−2` is `SKIP`, `−1` is SLL-only, `0` walks in SLL and LL. `tryWalkMulti` (175–176), `walkFastSllMultiToken` (`ParserATNSimulator.java` 823–824), and `execDFASllWarmMulti` (944–945) all test `minAllow` against that pair of thresholds. `lookup` is documented as a `<= 35 B` leaf (117–122). Those three call sites should keep the inline test. `tryFastSll` already returns 0 when `reportAmbiguities` is set or the mode is `LL_EXACT_AMBIG_DETECTION` (676–680), so the extra mode test inside `execDFASllWarmMulti` (942) is the adaptive-predict path doing the same refusal.

## 1. Java rule entry now has two authors

`DirectJavaCodeEmitter.tryProcess` (`DirectJavaCodeEmitter.java` 77–158) is the Java path taken by `CodeGenPipeline.process` (`CodeGenPipeline.java` 50–52) whenever the generator is exactly `CodeGenerator`, the target is exactly `JavaTarget`, and StringTemplate debug is off (58–69). The ST4 pipeline, including `PrecompiledSTGroup`, runs only on the fallback. The direct emitter is the renderer that ships.

The eleven `DirectJava*.java` files are 3,618 lines. They re-encode `Java.stg` (1,587 lines, up from 1,493). The rule-entry cascade is the part that already had too many switches, and this range copied it.

`RuleFunction` still carries five independent discriminators (`RuleFunction.java` 83–119):

- `directAltLabel`
- `deferredLL1Block`
- `deferredAltBlock`
- `compactRuleEntry`
- `compactSingleAltEntry`

`Java.stg` `RuleFunction` (547–622) turns those into `deferredLL1Block`, then `deferredAltBlock`, then a four-way prologue. `DirectJavaRuleEmitter.emitNormalRule` (94–100) is the same outer order. `emitStandardRulePreamble` (173–205) is the same four-way prologue: `directAltLabel`, `compactSingleAltEntry`, `compactRuleEntry`, then the plain `enterRule` body.

The catch and `finally` text is written out again in `emitRuleTailStandard` (506–529), `emitRuleTailDeferred` (532–564), and `emitRuleFinally` (567–580). The compact standard tail at line 511 is the same character sequence as the `<% %>` body of `ruleTailStandard` (`Java.stg` 531–532). The compact fused deferred tail at lines 537–539 matches `ruleTailDeferred` (`Java.stg` 539–540). `DirectJavaChoiceEmitter` states that it mirrors the choice and loop templates (`DirectJavaChoiceEmitter.java` 29–32).

`TestDirectJavaEmitterParity` is what keeps those strings aligned. This review did not re-run it. The source already shows the failure mode of a hand transcription. Comments cite template line numbers as the specification, and those numbers do not describe this tree:

- `DirectJavaRuleEmitter.java` 105 says `Java.stg:606` is `<endif>\t\t<code>`. Line 606 of `Java.stg` is `<else>`. The standard-branch `<code>` is line 614.
- `DirectJavaChoiceEmitter.java` 31 says the mirror is `Java.stg` lines 810–1044. Line 810 is the `else` inside `outerAltDeferredAltLabeled`. Line 1044 is inside `AltBlock`.

A later edit that trusts those comments will change the wrong region, and the parity test will be the first place that notices.

Keep `tryProcess` and the ST4 fallback. `PrecompiledSTGroup` stays the fallback's template loader. The text of a rule prologue, a standard tail, and a deferred tail needs one writer, which is what `flatCstMethods` already is. Render those three fragments once onto the rule model, and have both `Java.stg` and `DirectJavaRuleEmitter` print the fragment. Give the five discriminators one entry kind on `RuleFunction`, and make both sides switch on that kind, so a boolean left set on the wrong arm cannot change one prologue while the other still looks exhaustive. `deferredLeftRec` (`RuleFunction.java` 108) stays on the left-recursive method. It is a different function shape.

Until that lands, every whitespace-sensitive edit to `Java.stg` `RuleFunction`, `ruleTailStandard`, `ruleTailDeferred`, `ruleFinally`, or the choice templates from `LL1AltBlock` through `AltBlock` has to be typed again under `tool/src/org/antlr/v4/codegen/DirectJava*.java`, and the line-number comments have to be rewritten or deleted. Deleting the direct emitter would put ST4 construction back on the cold tool path this range removed. Deleting `Java.stg` would drop the inspector, `verbose` / `trackCreationEvents`, custom `Target` subclasses, and the `UnsupportedModelNode` fallback (`DirectJavaCodeEmitter.java` 155–157).

## 2. Import checking no longer reads the public matrix

`BasicSemanticChecks` shrank from 724 lines to 287 because the checks moved into `BasicSemanticCheckEngine` (626 lines). The happy path constructs the engine and walks with `DirectGrammarAstWalker` (`SemanticPipeline.java` 186–192). `GrammarTreeVisitor` loads only when that walker throws `UnsupportedAstShape`, through `LegacySemanticFallback` (191–192, and `LegacySemanticFallback.java` 29–35). That classloading split is worth keeping.

The data the check uses did not stay in one place.

`BasicSemanticChecks.validImportTypes` is still a public static `org.stringtemplate.v4.misc.MultiMap` (`BasicSemanticChecks.java` 33–44). A repository search finds no reader. Before this range, `checkImport` read that field (the base file's `checkImport` used `validImportTypes.get`). The engine now has a second map, `VALID_IMPORT_TYPES`, of type `org.antlr.v4.runtime.misc.MultiMap` (`BasicSemanticCheckEngine.java` 43–52). `checkImport` reads only that map (610–616).

The six pairs are the same at this tree: lexer imports into lexer and combined, parser imports into parser and combined, combined imports into combined. Nothing in the tree asserts that. A write to the public field still type-checks and still changes what a caller observes on the field. It does not change `ErrorType.INVALID_IMPORT`. The public field has to remain if the published `BasicSemanticChecks` surface stays a superset of `4.13.2.24`. It has to be the map `checkImport` consults, or it has to stop being a mutable matrix.

The same class also keeps a second `nonFragmentRuleCount`. `enterMode` zeros the visitor field and then calls `engine.enterMode`, which zeros the engine field (`BasicSemanticChecks.java` 107–109, `BasicSemanticCheckEngine.java` 115–116). `discoverLexerRule` copies the count in, calls the engine, and copies it back (135–140). `exitMode` copies the visitor field onto the engine and then evaluates `MODE_WITHOUT_RULES` (112–115, engine 120–132). The direct path never touches the visitor field. The legacy path is correct only while those three sites stay paired. One counter on the engine, with the visitor reading it, removes the pairing.

`discoverLexerRule` on the visitor passes `null` as the options argument (139). The engine method does not read `options` (155–171). That null is harmless at this tree. It is one more sign the visitor signature and the engine signature have already drifted.

## 3. `ATNCacheSupport` is the next grab bag

`ATNCacheSupport.java` grew from 292 lines to 899. The class comment says it was extracted so `ATN` stays under 1,000 lines (`ATNCacheSupport.java` 27–34). `ATN.java` is 974, so the extract did that job. The file it landed in is a list of unrelated cold procedures:

| Lines | Procedure | Owner it belongs with |
| --- | --- | --- |
| 41–60 | `createStaticNoViableAlt` | static summary / simulator cold errors |
| 64–95 | `getOrCreateLexerPredEdgeTable` | `LexerPredEdgeTable` |
| 104–160 | `mergePrecedenceFromSummary` | precedence LL(1) publication |
| 162–232 | `cachePrecedenceAlt` | precedence LL(1) publication |
| 234–277 | `learnLl1Alt` | `ATN.Ll1Table` |
| 279–296 | `computeStaticSummarySlow` | `ATNStaticSummary` |
| 322–367 | `getExpectedTokens` | expected-token walk |
| 369–407 | `getOrCreateOptRegistry`, `dropOptRegistry` | `AtnOptRegistry` |
| 427–456 | `ensureLl1Dense` | `ATN.Ll1Table` |
| 458–486 | `initContextCache` | `ConcurrentContextInterner` |
| 488–566 | `materializeTokenIntervalSet` | interval materialization |
| 619–673 | `skipOptimizedTailCallsFast`, `resolveReturnStateSlow` | tail-call return states |
| 742–788 | `ensureStaticLl1Seeded` | `ATN.Ll1Table` |
| 790–860 | `clearDFA` | DFA reset |
| 862–899 | `addDFAContextState` | DFA state publication |

`getOrCreateOptRegistry` (369–398) is registry lifecycle: epoch check, install under `shadowFullDfaLock`, detach on a racing invalidation. `AtnOptRegistry` is 570 lines and already documents that lifecycle (`AtnOptRegistry.java` 21–28). The install and drop methods belong on that type. LL(1) learning, overflow insertion, dense allocation, and static seeding are one collaborator next to `Ll1Table`. `clearDFA` can stay as the DFA reset. A further "support" class that receives whichever cold method is next will cross 1,000 lines, or the method will be pushed back onto `ATN` and the 974-line file will cross.

The registry publication protocol itself is sound. The double epoch check under the lock, and `resetKeywordModeDfas` on a dropped or detached registry (392–397), should move with the methods. They should not be rewritten.

## 4. The keyword hash key is four copies

`LexerKeywordTable` classifies a matched identifier from `String`, `byte[]`, `char[]`, and `int[]`. Each probe builds the same key:

```text
(len << 24) | (first << 16) | (mid << 8) | last
```

at lines 279, 320, 360, and 401, then runs the same open-addressed probe (283–288, 324–329, 364–369, 405–410). The only intended difference is the load of `first` / `mid` / `last` and which `matchesInner*` leaf confirms a hit.

The four `matchesInner*` leaves stay. A shared probe that takes a matcher callback puts a call into the leaf the inline budget is protecting. The key formula is not that leaf. One `signature(len, first, mid, last)` used by all four probes deletes the way those keys can drift apart. A change to the mid-byte or the hash multiplier then happens once. `classify(CharStream, ...)` (425–431) already delegates to the `String` overload after `getText`, so it does not need a fifth probe.

## Files against the 1,000-line line

None of these crossed 1,000. Several are now one edit away from it. The next change to any of them extracts a collaborator first.

| File | `5624432b` | `5ec04b5a` | What the next edit has to respect |
| --- | ---: | ---: | --- |
| `DFA.java` | 920 | 996 | `getStates` (943–947) and the lexer-start flag sync inside state publication. A new DFA policy goes beside `AtnOptRegistry` or a DFA collaborator. |
| `DFAState.java` | 985 | 995 | `setTarget` and `setLexerAsciiTarget` stay in this file. Moving them adds a frame on the cold-build inline depth. |
| `TokenList.java` | 926 | 986 | Packed on-channel scan stays out of line above 325 bytes. |
| `CodePointCharStream.java` | 763 | 966 | The JDK 8 Latin-1 scratch added in this range is the piece to lift before the file crosses. |
| `FlatCstBuilder.java` | — | 946 | Hot entries stay here. Cold dispatch stays in `FlatCstBuilderOps`. |
| `PredicateCseSupport.java` | — | 940 | `RuntimeSymbolResolver` (770–939) is the piece to lift. The `ClassValue` policy stays. |
| `ATNCacheSupport.java` | 292 | 899 | Finding 3. |
| `PredicateAllowListMatcher.java` | 336 | 857 | The nested parser at line 304 is the piece to lift. It remains the only predicate grammar. |
| `ATN.java` | 965 | 974 | New cold caches go on `AtnOptRegistry`, not on `ATN`. |
| `DefaultErrorStrategy.java` | 1,012 | 928 | Stays under 1,000. |
| `ErrorType.java` | 1,286 | 1,313 | Message catalog. The +27 lines are new diagnostics. |
| `ParserATNSimulator.java` | 3,358 | 3,305 | `adaptivePredictAfterLl1`, `execDFASllWarm`, and `execDFASllWarmSlow` stay outlined for the 325-byte boundary. The flat-table calls at 822–826 and 942–947 stay inline in the warm walks. |

## Approval bar

Do not treat a green parity test, or a green reactor, as approval for this range.

The direct emitter may keep bypassing StringTemplate. It may not keep a second handwritten copy of rule entry, rule tails, and choice blocks. `validImportTypes` may stay public. It may not stay disconnected from `checkImport`. `ATNCacheSupport` needs to be split along the owners in the table above before another cold helper is added to it. The keyword signature belongs in one method. The four match leaves, the flat-CST hot/cold split, the inlined `minAllow` tests, and `AtnOptRegistry` stay as they are.
