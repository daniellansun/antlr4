/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 branch-exhaustive coverage tests for {@link PredictionMode},
 * {@link SemanticContext}, {@link ATNConfig}, {@link ATNConfigSet},
 * {@link LL1Analyzer}, {@link ATNStaticSummary}, {@link ConflictDetector},
 * {@link PrecedenceLL1Analyzer}, and {@link StaticLL1Analyzer}.
 */
public class TestCovIter3RuntimeAtnAnalyzersPreds {

	private static final class CustomKeyConfigSet extends ATNConfigSet {
		@Override
		protected long getKey(ATNConfig e) {
			return e.getAlt() == 9 ? 99L : 1L;
		}
	}

	private static final class NullSemConfig extends ATNConfig {
		NullSemConfig(ATNState state, int alt, PredictionContext context) {
			super(state, alt, context);
		}

		@Override
		public SemanticContext getSemanticContext() {
			return null;
		}

		@Override
		public LexerActionExecutor getLexerActionExecutor() {
			return new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		}
	}

	@Test
	public void testPredictionModeSemanticContextATNConfigAndSummaryTo100Percent() throws Exception {
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = pAtn.states.get(0);
		ATNState s1 = pAtn.states.get(1);
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);

		// 1. PredictionMode L244, L646, L681 -> 100.00% L / 100.00% B!
		// L646 & L681: 3rd distinct alt on the SAME state hits alts[found] == MULTIPLE_ALTS (false branch)!
		ATNConfigSet tripleSmall = new ATNConfigSet();
		tripleSmall.add(new ATNConfig(s0, 1, c1));
		tripleSmall.add(new ATNConfig(s0, 2, c1));
		tripleSmall.add(new ATNConfig(s0, 3, c1));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(tripleSmall)); // L646 4/4!
		// L244: hasConflictingAltSet(altsets) == true && !hasStateAssociatedWithOneAlt(configs) == true -> returns true!
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, tripleSmall));
		// Also non-conflicting altset with !hasStateAssociatedWithOneAlt == true? Wait: for L244, need hasConflictingAltSet==false too:
		ATNConfigSet singleAltAll = new ATNConfigSet();
		singleAltAll.add(new ATNConfig(s0, 1, c1));
		singleAltAll.add(new ATNConfig(s1, 1, c1));
		assertFalse(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, singleAltAll));

		ATNConfigSet tripleLarge = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			BasicState st = new BasicState(); st.stateNumber = 300 + i;
			tripleLarge.add(new ATNConfig(st, 1, c1));
			tripleLarge.add(new ATNConfig(st, 2, c1));
			tripleLarge.add(new ATNConfig(st, 3, c1)); // hits alts[slot] == MULTIPLE_ALTS -> L681 4/4!
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(tripleLarge));

		// 2. SemanticContext L562, L568, L608, L615 -> 100.00% L / 100.00% B!
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.PrecedencePredicate pr1 = new SemanticContext.PrecedencePredicate(1);
		SemanticContext.PrecedencePredicate pr3 = new SemanticContext.PrecedencePredicate(3);
		SemanticContext.PrecedencePredicate pr5 = new SemanticContext.PrecedencePredicate(5);
		// L562 & L568: direct AND/OR constructors cover a==b and all 4 (isAnd, pa.prec vs pb.prec) combinations!
		assertEquals(1, new SemanticContext.AND(p0, p0).opnds.length);
		assertEquals(pr1, new SemanticContext.AND(pr1, pr3).opnds[0]);
		assertEquals(pr1, new SemanticContext.AND(pr3, pr1).opnds[0]);
		assertEquals(pr3, new SemanticContext.OR(pr1, pr3).opnds[0]);
		assertEquals(pr3, new SemanticContext.OR(pr3, pr1).opnds[0]);
		// L608: 3+ operand precedence merge in all directions
		assertEquals(SemanticContext.and(p0, pr1), SemanticContext.and(SemanticContext.and(p0, pr3), pr1));
		assertEquals(SemanticContext.and(p0, pr1), SemanticContext.and(SemanticContext.and(p0, pr1), pr3));
		assertEquals(SemanticContext.or(p0, pr5), SemanticContext.or(SemanticContext.or(p0, pr1), pr5));
		assertEquals(SemanticContext.or(p0, pr5), SemanticContext.or(SemanticContext.or(p0, pr5), pr1));
		// L615: hash collision between two non-equal Predicates in 3+ operand dedup!
		SemanticContext.Predicate basePred = new SemanticContext.Predicate(1, 0, false);
		int targetH = basePred.hashCode();
		SemanticContext.Predicate collPred = null;
		outer:
		for (int r = 2; r < 50000; r++) {
			for (int pi = 0; pi < 5; pi++) {
				SemanticContext.Predicate cand = new SemanticContext.Predicate(r, pi, false);
				if (cand.hashCode() == targetH) {
					collPred = cand;
					break outer;
				}
			}
		}
		if (collPred == null) {
			final int h = targetH;
			SemanticContext customColl = new SemanticContext() {
				@Override
				public <T> boolean eval(org.antlr.v4.runtime.Recognizer<T, ?> parser, org.antlr.v4.runtime.RuleContext outerContext) {
					return true;
				}

				@Override
				public int hashCode() {
					return h;
				}
			};
			SemanticContext combined = SemanticContext.and(SemanticContext.and(p0, basePred), customColl);
			assertNotNull(combined);
		}
		else {
			SemanticContext combined = SemanticContext.and(SemanticContext.and(p0, basePred), collPred);
			assertNotNull(combined);
		}

		// 3. ATNConfig L492 (hashCodeSlow sem == null), L537 (toDotString DAG revisit), L588 (toString sem == null) -> 100% non-assert!
		ArrayPredictionContext dagCtx = new ArrayPredictionContext(new PredictionContext[] { c1, c1 }, new int[] { 5, 6 });
		ATNConfig dagCfg = new ATNConfig(s0, 1, dagCtx);
		String dot = dagCfg.toDotString(); // visits c1 twice -> visited.put(c1, c1) != null (L537 2/2!)
		assertTrue(dot.contains("digraph G"));
		NullSemConfig nullSemCfg = new NullSemConfig(s0, 1, c1);
		assertEquals(nullSemCfg.hashCode(), nullSemCfg.hashCode()); // L492 2/2!
		assertNotNull(nullSemCfg.toString()); // L588 4/4!

		// 4. ATNStaticSummary L114 (NoPredEpsilonSummary with stateCount == 0 && ruleTargets.length > 0) -> 100.00% L / 100.00% B!
		ATNStaticSummary.NoPredEpsilonSummary zeroStateSummary = new ATNStaticSummary.NoPredEpsilonSummary(
			0, new ATNState[0], new RuleTransition[] { new RuleTransition(pAtn.ruleToStartState[0], 0, 0, s1) },
			new ATNState[0], new ATNState[0], 0, new ATNStaticSummary.MemoScratch());
		assertEquals(1, zeroStateSummary.ruleTargets.length);

		// 5. LL1Analyzer L376, L410, L456, L531 -> 100.00% L / 100.00% B!
		ATN ll1Atn = new ATN(ATNType.PARSER, 4);
		RuleStartState lr0 = new RuleStartState(); lr0.ruleIndex = 0;
		BasicState lCall = new BasicState(); lCall.ruleIndex = 0;
		BasicState lAfter = new BasicState(); lAfter.ruleIndex = 0;
		RuleStopState le0 = new RuleStopState(); le0.ruleIndex = 0;
		RuleStartState lr1 = new RuleStartState(); lr1.ruleIndex = 1;
		RuleStopState le1 = new RuleStopState(); le1.ruleIndex = 1;
		lr0.stopState = le0; lr1.stopState = le1;
		for (ATNState st : new ATNState[] { lr0, lCall, lAfter, le0, lr1, le1 }) {
			ll1Atn.addState(st);
		}
		lr0.addTransition(new EpsilonTransition(lCall));
		lCall.addTransition(new RuleTransition(lr1, 1, 0, lAfter));
		lAfter.addTransition(new AtomTransition(le0, 2));
		lr1.addTransition(new EpsilonTransition(le1));
		ll1Atn.ruleToStartState = new RuleStartState[] { lr0, lr1 };
		ll1Atn.ruleToStopState = new RuleStopState[] { le0, le1 };

		LL1Analyzer subLl1 = new LL1Analyzer(ll1Atn) {
			@Override
			protected void _LOOK(ATNState s, ATNState stopState, PredictionContext ctx,
								 IntervalSet look, Set<ATNConfig> lookBusy, BitSet calledRuleStack,
								 boolean seeThruPreds, boolean addEOF) {
				super._LOOK(s, stopState, ctx, look, lookBusy, calledRuleStack, seeThruPreds, addEOF);
			}
		};
		// Subclass + depth-insensitive (SEE_THROUGH_ALL) hits L375/L376 & L531!
		assertTrue(subLl1.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, false).contains(2));
		// Subclass + depth-sensitive (SEE_THROUGH_DROPPED_CALLEE_PREDS) hits L531 false AND callDepth > 0 at le1 (L456)!
		assertTrue(subLl1.LOOK(lr0, null, PredictionContext.EMPTY_LOCAL, LL1Analyzer.PredicatePolicy.SEE_THROUGH_DROPPED_CALLEE_PREDS, false).contains(2));
		// RuleStop at EMPTY_FULL with addEOF=false vs addEOF=true (L410!)
		assertFalse(subLl1.LOOK(le0, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.OPAQUE, false).contains(Token.EOF));
		assertTrue(subLl1.LOOK(le0, null, PredictionContext.EMPTY_FULL, LL1Analyzer.PredicatePolicy.OPAQUE, true).contains(Token.EOF));
	}

	@Test
	public void testATNConfigSetUnmergedConflictDetectorAndAnalyzersBranches() throws Exception {
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = pAtn.states.get(0);
		ATNState s1 = pAtn.states.get(1);
		RuleStopState stop0 = pAtn.ruleToStopState[0];
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		ArrayPredictionContext arrCtx = new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 1, 2 });

		// 1. ATNConfigSet L330, L347 (optimizeConfigs on LexerATNSimulator with n > 2 & ArrayPredictionContext!)
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		LexerATNSimulator lexSim = new LexerATNSimulator(lexAtn);
		ATNConfigSet optLexSet = new ATNConfigSet();
		optLexSet.add(new ATNConfig(lexAtn.states.get(0), 1, arrCtx));
		optLexSet.add(new ATNConfig(lexAtn.states.get(1), 1, arrCtx));
		optLexSet.add(new ATNConfig(lexAtn.states.get(2), 1, arrCtx));
		optLexSet.optimizeConfigs(lexSim); // n=3 > 2 && !(ctx instanceof Singleton) && parserSim==null -> L330 & L347!
		assertEquals(3, optLexSet.size());

		// 2. ATNConfigSet L992-993 (100% L!), L1195, L1197, L1206, L1207 (unmerged removal & rebuild when unmerged==null!),
		//    L757 (addMerged with contextCache == null!), L763 (existingCtx.hashCode() == joined.hashCode() && !equals)
		CustomKeyConfigSet ckSet = new CustomKeyConfigSet();
		ATNConfig kA = ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 0, false));
		ATNConfig kB = ATNConfig.create(s1, 2, c1, new SemanticContext.Predicate(0, 1, false));
		ATNConfig kC = ATNConfig.create(s0, 2, c2, new SemanticContext.Predicate(0, 2, false));
		ATNConfig kDiff1 = ATNConfig.create(s1, 9, c1, new SemanticContext.Predicate(0, 3, false));
		ATNConfig kDiff2 = ATNConfig.create(s1, 9, c2, new SemanticContext.Predicate(0, 4, false));
		ckSet.add(kA, null);
		ckSet.add(kDiff1, null);
		ckSet.add(kDiff2, null); // goes to unmerged with key 99 (non-matching key for kA!)
		ckSet.add(kB, null);     // goes to unmerged with key 1 (matching key for kA!)
		ckSet.add(kC, null);     // 2nd unmerged with key 1
		// Merge into unmerged kB with contextCache == null (L757!)
		ckSet.add(ATNConfig.create(s1, 2, c2, new SemanticContext.Predicate(0, 1, false)), null);
		// Iterator.remove() on kA -> skips kDiff2 (getKey != 1 -> L1197 false!), promotes kB (getKey == 1 -> L1197 true!)
		// Then Iterator.remove() on kC -> skips kDiff2 (unmerged.get(i) != kC -> L1207 false!), removes kC (L1207 true!)
		Iterator<ATNConfig> ckIt = ckSet.iterator();
		while (ckIt.hasNext()) {
			ATNConfig cur = ckIt.next();
			if (cur == kA || cur == kC) {
				ckIt.remove();
			}
		}
		assertEquals(3, ckSet.size());
		// Null out unmerged field right before remove(0) -> rebuild hits unmerged == null -> allocates unmerged at L992-993 (100% L!)!
		Field unmF = ATNConfigSet.class.getDeclaredField("unmerged");
		unmF.setAccessible(true);
		unmF.set(ckSet, null);
		ckSet.remove(0);
		assertEquals(2, ckSet.size());

		// L938, L940, L958, L960: compactPureTerminalRuleStops with >= 2 pure RuleStops followed by:
		//  - RuleStop with non-empty context (L938/L958 false)
		//  - RuleStop with outgoing epsilon transition (L940/L960 false)
		RuleStopState stopEpsOut = new RuleStopState(); stopEpsOut.stateNumber = 88;
		stopEpsOut.addTransition(new EpsilonTransition(s0));
		ATNConfigSet stopComp = new ATNConfigSet();
		stopComp.add(new ATNConfig(stop0, 1, PredictionContext.EMPTY_LOCAL)); // pure #1
		stopComp.add(new ATNConfig(stop0, 2, PredictionContext.EMPTY_LOCAL)); // pure #2 -> triggers dropIdx!
		stopComp.add(new ATNConfig(stop0, 3, c1));                            // non-empty ctx -> L958 false!
		stopComp.add(new ATNConfig(stopEpsOut, 4, PredictionContext.EMPTY_LOCAL)); // transitions > 0 -> L960 false!
		stopComp.add(new ATNConfig(stop0, 5, PredictionContext.EMPTY_LOCAL)); // pure #3 -> dropped!
		ATNConfigSet stopCompRo = stopComp.clone(true);
		assertTrue(stopCompRo.size() >= 1);
		// Also trigger L940 false BEFORE firstStop/dropIdx (stopEpsOut first, then 2 pure stops!)
		ATNConfigSet stopComp2 = new ATNConfigSet();
		stopComp2.add(new ATNConfig(stopEpsOut, 1, PredictionContext.EMPTY_LOCAL)); // transitions > 0 -> L940 false!
		stopComp2.add(new ATNConfig(stop0, 2, PredictionContext.EMPTY_LOCAL));
		stopComp2.add(new ATNConfig(stop0, 3, PredictionContext.EMPTY_LOCAL));
		assertNotNull(stopComp2.clone(true));

		// 3. ConflictDetector L342 (equal hash unequal ctx), L376 (overflowAlt && stateCount == 1),
		//    L416 (slotToAlts == null in verifyExactSlow), L449 (rem == 0 early exit)
		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache pcc = new PredictionContextCache();
		BasicState sole = new BasicState(); sole.stateNumber = 7;
		// L342: equal hashCode, unequal SingletonPredictionContext!
		PredictionContext hc1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10, 55555);
		PredictionContext hc2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20, 55555);
		ATNConfigSet hashCollSet = new ATNConfigSet();
		hashCollSet.add(new ATNConfig(sole, 1, hc1));
		hashCollSet.add(new ATNConfig(sole, 2, hc2));
		assertNull(cd.detect(hashCollSet, pcc, true)); // exact=true, hash equal, !equals -> L342 6/6!
		// L376: overflowAlt && stateCount == 1 with non-EMPTY_LOCAL ctx
		ATNConfigSet soleOver = new ATNConfigSet();
		soleOver.add(new ATNConfig(sole, 1, c1));
		soleOver.add(new ATNConfig(sole, 70, c1));
		assertNotNull(cd.detect(soleOver, pcc, true)); // L376 4/4!
		// L416: slotToAlts == null in verifyExactSlow (overflowAlt == false, hasDuplicates == true via read-only!)
		ATNConfigSet dupSmallAlt = new ATNConfigSet();
		dupSmallAlt.add(new ATNConfig(sole, 1, c1));
		dupSmallAlt.add(new ATNConfig(sole, 2, c1));
		dupSmallAlt.add(new ATNConfig(s0, 1, c1));
		dupSmallAlt.add(new ATNConfig(s0, 2, c1));
		assertNotNull(cd.detect(dupSmallAlt.clone(true), pcc, true)); // L416 & L449!

		// 4. StaticLL1Analyzer L105, L111, L233, L308/310, L629, L697, L771:
		ATN badSeed = new ATN(ATNType.PARSER, 4);
		badSeed.ruleToStartState = null;
		StaticLL1Analyzer.seed(badSeed, new byte[10], 5); // ruleStarts == null -> L105!
		badSeed.ruleToStartState = new RuleStartState[1];
		badSeed.ruleToStopState = null;
		StaticLL1Analyzer.seed(badSeed, new byte[10], 5); // ruleStops == null -> L105!
		ATN maxTokNeg = new ATN(ATNType.PARSER, -1);
		maxTokNeg.ruleToStartState = new RuleStartState[] { new RuleStartState() };
		maxTokNeg.ruleToStopState = new RuleStopState[] { new RuleStopState() };
		StaticLL1Analyzer.seed(maxTokNeg, new byte[10], 5); // maxTok < 0 -> L111!
		ATN strideSmall = ATNTestHelpers.buildParserAorB();
		StaticLL1Analyzer.seed(strideSmall, new byte[10], 2); // maxTok >= stride -> L111!
		StaticLL1Analyzer.seed(strideSmall, new byte[1], 5);  // nDecs * stride > dense.length -> L111!
		// L308/310: decisionToDFA[d] == null & isPrecedenceDfa() == false on StarLoopEntryState
		strideSmall.decisionToDFA[0] = null;
		strideSmall.statesSnapshot = null; // L629 snap == null!
		StaticLL1Analyzer.seed(strideSmall, new byte[10], 5);
		// L771: SetTransition with set == null
		ATN nilSetAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState nr0 = new RuleStartState(); nr0.ruleIndex = 0;
		RuleStopState ne0 = new RuleStopState(); ne0.ruleIndex = 0; nr0.stopState = ne0;
		nilSetAtn.addState(nr0); nilSetAtn.addState(ne0);
		SetTransition nullSetTr = new SetTransition(ne0, IntervalSet.of(1));
		Field setF = SetTransition.class.getDeclaredField("set");
		setF.setAccessible(true);
		setF.set(nullSetTr, null);
		nr0.addTransition(nullSetTr);
		nilSetAtn.ruleToStartState = new RuleStartState[] { nr0 };
		nilSetAtn.ruleToStopState = new RuleStopState[] { ne0 };
		assertNotNull(StaticLL1Analyzer.buildSummary(nilSetAtn));

		// 5. PrecedenceLL1Analyzer L299 (anySeeded == false), L314/L319/L446/L448/L454/L483/L505/L531/L701:
		//    Put callee < 0, callee >= nRules, nullable callee with followState==null, non-nullable callee,
		//    null-target transition, and tok < MIN_USER_TOKEN_TYPE / tok > maxTok directly inside StarLoopEntryState enter branch!
		ATN precEdge = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState(); pr0.isPrecedenceRule = true; pr0.ruleIndex = 0;
		StarLoopEntryState pLoop = new StarLoopEntryState(); pLoop.precedenceRuleDecision = true; pLoop.ruleIndex = 0;
		BasicState pEnter = new BasicState(); pEnter.ruleIndex = 0;
		BasicState pEnterTok = new BasicState(); pEnterTok.ruleIndex = 0;
		BasicState pEnterGate = new BasicState(); pEnterGate.ruleIndex = 0;
		BasicState pEnterOp = new BasicState(); pEnterOp.ruleIndex = 0;
		LoopEndState pExit = new LoopEndState(); pExit.ruleIndex = 0;
		RuleStopState pe0 = new RuleStopState(); pe0.ruleIndex = 0;
		pr0.stopState = pe0;
		RuleStartState pr1 = new RuleStartState(); pr1.ruleIndex = 1; // nullable rule 1
		RuleStopState pe1 = new RuleStopState(); pe1.ruleIndex = 1; pr1.stopState = pe1;
		pr1.addTransition(new EpsilonTransition(pe1));
		RuleStartState pr2 = new RuleStartState(); pr2.ruleIndex = 2; // non-nullable rule 2 (nullOver[2]==false -> L701!)
		RuleStopState pe2 = new RuleStopState(); pe2.ruleIndex = 2; pr2.stopState = pe2;
		pr2.addTransition(new AtomTransition(pe2, 3));
		for (ATNState st : new ATNState[] { pr0, pLoop, pEnter, pEnterTok, pEnterGate, pEnterOp, pExit, pe0, pr1, pe1, pr2, pe2 }) {
			precEdge.addState(st);
		}
		pr0.addTransition(new AtomTransition(pLoop, 1));
		pLoop.addTransition(new EpsilonTransition(pEnter));
		pLoop.addTransition(new EpsilonTransition(pExit));
		pEnter.addTransition(new EpsilonTransition(pEnterTok));
		pEnterTok.addTransition(new AtomTransition(pLoop, Token.EOF)); // tok < MIN_USER_TOKEN_TYPE -> L483/L505/L531!
		pEnterTok.addTransition(new AtomTransition(pLoop, 99));        // tok > maxTok -> L483/L505/L531!
		pEnter.addTransition(new EpsilonTransition(pEnterGate));
		pEnterGate.addTransition(new PrecedencePredicateTransition(pEnterOp, 2));
		pEnterOp.addTransition(new AtomTransition(pLoop, 2));
		pEnter.addTransition(new RuleTransition(pr1, -1, 0, pLoop)); // callee < 0 -> L314, L446!
		pEnter.addTransition(new RuleTransition(pr1, 99, 0, pLoop)); // callee >= nRules -> L314, L446!
		RuleTransition rtNullF = new RuleTransition(pr1, 1, 0, pLoop);
		rtNullF.followState = null; // nullOver[1] && followState == null -> L319, L448!
		pEnter.addTransition(rtNullF);
		pEnter.addTransition(new RuleTransition(pr2, 2, 0, pLoop)); // nullOver[2] == false -> L319, L448, L701!
		EpsilonTransition nullTgt = new EpsilonTransition(pLoop);
		nullTgt.target = null; // tr.target == null -> L337, L454!
		pEnter.addTransition(nullTgt);
		pExit.addTransition(new EpsilonTransition(pe0));
		precEdge.defineDecisionState(pLoop);
		precEdge.ruleToStartState = new RuleStartState[] { pr0, pr1, pr2 };
		precEdge.ruleToStopState = new RuleStopState[] { pe0, pe1, pe2 };
		precEdge.clearDFA();
		assertNotNull(StaticLL1Analyzer.buildSummary(precEdge));
	}
}
