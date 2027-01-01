/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link ParserSimulatorColdSupport}, {@link ParserPredicateSupport},
 * {@link ParserATNSimulator}, {@link PrecedenceLL1Analyzer},
 * {@link SemanticContext}, {@link ATNConfigSet}, and
 * {@link ArrayPredictionContext}.
 */
public class TestCovAtnParserSimPredAndColdIter4 {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	private static void finalizeParserAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.identifyTailCalls(atn);
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
	}

	private static final class PredEvalParser extends Parser {
		private final ATN atn;
		boolean pred0Result = false;
		boolean pred1Result = false;
		boolean pred2Result = false;
		int evalCount;

		PredEvalParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
			removeErrorListeners();
		}

		@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B", "C", "D" }; }
		@Override public String getGrammarFileName() { return "PredEval.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			evalCount++;
			if (predIndex == 0) return pred0Result;
			if (predIndex == 1) return pred1Result;
			return pred2Result;
		}

		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			if (predIndex == 0) return "_input.LA(1) == 1";
			return null; // predIndex 1 & 2 are impure / non-allowlisted!
		}
	}

	// =========================================================================
	// ParserSimulatorColdSupport & ParserATNSimulator cold branches
	// =========================================================================

	@Test
	public void testParserSimulatorColdSupportAllFourLinesAndGuardBranches() {
		// 2-rule grammar: r0 calls r1 followed by token 4; r1 has a 2-alt decision:
		//   alt 1: token 1 token 2 -> stop1
		//   alt 2: token 1 -> stop1 (exits to outer context!)
		ATN atn = newParserAtn(2, 6);
		RuleStartState r0 = atn.ruleToStartState[0], r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0], s1 = atn.ruleToStopState[1];
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 1; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 1; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 1; atn.addState(a1);
		BasicState a1b = new BasicState(); a1b.ruleIndex = 1; atn.addState(a1b);
		BasicState a2 = new BasicState(); a2.ruleIndex = 1; atn.addState(a2);
		eps(r1, dec); eps(dec, a1); eps(dec, a2);
		atom(a1, a1b, 1); atom(a1b, be, 2);
		atom(a2, be, 1);
		eps(be, s1);

		BasicState callR1 = new BasicState(); callR1.ruleIndex = 0; atn.addState(callR1);
		BasicState afterR1 = new BasicState(); afterR1.ruleIndex = 0; atn.addState(afterR1);
		eps(r0, callR1);
		callR1.addTransition(new RuleTransition(r1, 1, 0, afterR1));
		eps(s1, afterR1);
		atom(afterR1, s0, 4);
		finalizeParserAtn(atn);

		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ts.fill();
		PredEvalParser parser = new PredEvalParser(ts, atn);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		DFA dfa = atn.decisionToDFA[0];
		ParserRuleContext ctx = new ParserRuleContext(ParserRuleContext.EMPTY, callR1.stateNumber);

		// 1. outerContext == null (line 63!) + ShadowFullDFA miss + adaptivePredictSlowAfterWarmShadow!
		int altNullCtx = ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, null, ts, null, -1);
		assertEquals(1, altNullCtx);

		// 2. ParserATNSimulator.adaptivePredict with outerContext == null (hits ParserATNSimulator line 1271!)
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 0, null));

		// 3. Guard failed path (sim.reportAmbiguities = true) with dfa.s0 == null (line 113!)
		dfa.clear();
		sim.reportAmbiguities = true;
		ts.seek(0);
		int altNoS0 = ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, null, ts, ctx, -1);
		assertEquals(1, altNoS0);

		// 4. Guard failed path with dfa.s0 != null -> enters live execDFA + pushPredMemoFrame + seek(idx) (lines 122..134!)
		//    Ensure dfa.s0 is populated (from previous call!) and input advances inside execDFA then restores to idx.
		assertNotNull(dfa.s0.get());
		ts.seek(0);
		int altLiveReplay = ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, null, ts, ctx, -1);
		assertEquals(1, altLiveReplay);
		assertEquals(0, ts.index());
		sim.reportAmbiguities = false;

		// 5. EF7 guard hit and miss paths (lines 73..87!):
		//    Publish a dummy FlatParserDfaTable + FlatGuardSet with slot 0 guard accepting alt 1 for callR1.
		FlatParserDfaTable dummyFlat = new FlatParserDfaTable(
			new byte[] { 0, 1, 1, 1, 1, 1 }, new short[] { 1, 1, 1, 1, 1, 1 }, new short[4], 1, 1, 2, true, false);
		ATNStaticSummary sum = atn.getStaticSummary();
		StaticLL1Analyzer an = StaticLL1Analyzer.createForSummary(sum);
		MultiHopContextGuard.CallerIndex ci = new MultiHopContextGuard.CallerIndex(sum.statesSnapshot, sum.ruleCount);
		MultiHopContextGuard guard = MultiHopContextGuard.buildForToken(sum, an, ci, 1, 1, 2);
		assertNotNull(guard);
		MultiHopContextGuard.FlatGuardSet gs = new MultiHopContextGuard.FlatGuardSet(
			dummyFlat, new MultiHopContextGuard[] { guard }, InvokingReturnStateSupport.buildInvokingReturnStates(atn));
		atn.getOptRegistry().publishFlatTableWithGuards(0, dummyFlat, gs);
		ts.seek(0);
		int guardSlot0Arg = -FlatParserDfaTable.GUARD_RETURN_BASE; // slot 0
		// Guard succeeds -> returns alt 1 immediately!
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ctx, guardSlot0Arg));
		// Guard misses on EMPTY context -> falls through to ShadowFullDFA / adaptivePredictSlowAfterWarmShadow!
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ParserRuleContext.EMPTY, guardSlot0Arg));
		// Out-of-bounds guard slot & ownerToken mismatch -> falls through cleanly!
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ctx, guardSlot0Arg - 5));
		FlatParserDfaTable otherFlat = new FlatParserDfaTable(
			new byte[] { 0, 1, 1, 1, 1, 1 }, new short[] { 1, 1, 1, 1, 1, 1 }, new short[4], 1, 1, 2, true, false);
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, otherFlat, ts, ctx, guardSlot0Arg));

		// 6. Test force_global_context & always_try_local_context=false & LL_EXACT_AMBIG_DETECTION branches on ParserATNSimulator!
		ts.seek(0);
		sim.force_global_context = true;
		assertEquals(1, sim.adaptivePredict(ts, 0, ctx));
		sim.force_global_context = false;
		sim.always_try_local_context = false;
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 0, ctx));
		sim.always_try_local_context = true;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ts.seek(0);
		assertEquals(1, sim.adaptivePredict(ts, 0, ctx));
		sim.setPredictionMode(PredictionMode.LL);
	}

	@Test
	public void testParserPredicateSupportCrossInvalidateAndNoViableAltFastSlow() {
		ATN atn = newParserAtn(1, 5);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
		eps(atn.ruleToStartState[0], dec);
		dec.addTransition(new PredicateTransition(a1, 0, 0, false));
		eps(dec, a2);
		atom(a1, be, 1); atom(a2, be, 2);
		eps(be, atn.ruleToStopState[0]);
		finalizeParserAtn(atn);

		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		ts.fill();
		PredEvalParser parser = new PredEvalParser(ts, atn);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		DFA dfa = atn.decisionToDFA[0];
		sim.dfa = dfa;

		// 1. ParserPredicateSupport.evalPureMemo line 182: impure predicate (canonicalId == 0) invalidates crossCache!
		PredicateCseSupport.PredicateCseTable cse = PredicateCseSupport.resolveForSimulator(sim, ts);
		assertNotNull(cse);
		PredicateCseSupport.CrossDecisionPredCache cross = PredicateCseSupport.prepareCrossCache(sim, ts, cse);
		assertNotNull(cross);
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		memo.cseTable = cse;
		memo.crossCache = cross;
		// Pure pred (predIndex 0): memoizes into memo & cross
		parser.pred0Result = true;
		assertTrue(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 0, false)));
		assertTrue(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 0, false))); // memo hit!
		// Impure pred (predIndex 1 -> getSempredText returns null -> canonicalId == 0): hits cross.invalidate() (line 182!)
		parser.pred1Result = false;
		assertFalse(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 1, false)));

		// 2. ParserPredicateSupport.handleNoViableAlt fast path (lines 542, 613!) with mixed outer & non-outer configs,
		//    duplicate predicates for an alt (isDuplicatePredForAlt), and all-false fallback!
		RuleStopState stop0 = atn.ruleToStopState[0];
		RuleStopState stopAlt = new RuleStopState(); stopAlt.ruleIndex = 0; atn.addState(stopAlt);
		ATNConfigSet fastCfgs = new ATNConfigSet();
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		// Non-outer config (BasicState, reachesIntoOuterContext == false -> !isOuterConfig -> hits lines 542 & 613!)
		fastCfgs.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL, p0));
		// Outer configs (RuleStopState -> isOuterConfig == true) for alt 1 (with duplicate p0 -> exercises isDuplicatePredForAlt!) and alt 2 (with p1)
		ATNConfig o1a = ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, p0);
		ATNConfig o1b = ATNConfig.create(stopAlt, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false));
		ATNConfig o2 = ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, p1);
		fastCfgs.add(o1a);
		fastCfgs.add(o1b);
		fastCfgs.add(o2);
		DFAState fastDfaSt = new DFAState(dfa, fastCfgs.clone(true));
		SimulatorState prevFast = new SimulatorState(ParserRuleContext.EMPTY, fastDfaSt, true, ParserRuleContext.EMPTY);

		parser.pred0Result = false;
		parser.pred1Result = true;
		assertEquals(2, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevFast));
		// All predicates false -> returns fallback lowest alt (1)
		parser.pred1Result = false;
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevFast));

		// 3. ParserPredicateSupport.handleNoViableAlt SLOW path (line 666!):
		//    Alt 1 has TWO distinct PrecedencePredicates (distinctPrecCount >= 2 -> canEvalWithoutAbsorption == false!),
		//    forcing evalPredicatedNoViableAltSlow -> predicates all fail -> falls through to return alts.nextSetBit(0) (line 666)!
		ATNConfigSet slowCfgs = new ATNConfigSet();
		SemanticContext prec5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext prec9 = new SemanticContext.PrecedencePredicate(9);
		slowCfgs.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, prec5));
		slowCfgs.add(ATNConfig.create(stopAlt, 1, PredictionContext.EMPTY_FULL, prec9));
		slowCfgs.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, p1));
		DFAState slowDfaSt = new DFAState(dfa, slowCfgs.clone(true));
		SimulatorState prevSlow = new SimulatorState(ParserRuleContext.EMPTY, slowDfaSt, true, ParserRuleContext.EMPTY);
		// Default precedence is 0, so prec5 (5<=0 false) & prec9 (9<=0 false) & p1 (false) all fail -> line 666 returns alt 1!
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevSlow));

		// Also test Operator + second pred on same alt -> hasOperator && distinctCount >= 2 -> slow path with alt 2 passing!
		ATNConfigSet opCfgs = new ATNConfigSet();
		SemanticContext andPred = SemanticContext.and(p0, p1);
		opCfgs.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, andPred));
		opCfgs.add(ATNConfig.create(stopAlt, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 2, false)));
		opCfgs.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, p0));
		DFAState opDfaSt = new DFAState(dfa, opCfgs.clone(true));
		SimulatorState prevOp = new SimulatorState(ParserRuleContext.EMPTY, opDfaSt, true, ParserRuleContext.EMPTY);
		parser.pred0Result = true;
		parser.pred1Result = false;
		parser.pred2Result = false;
		assertEquals(2, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevOp));
	}

	// =========================================================================
	// SemanticContext, ATNConfigSet, ArrayPredictionContext, PrecedenceLL1Analyzer
	// =========================================================================

	@Test
	public void testSemanticContextAtnConfigSetAndArrayPredictionContextEdgeLines() {
		// 1. SemanticContext lines 586, 759, 892!
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext p3 = new SemanticContext.Predicate(0, 3, false);
		SemanticContext p4 = new SemanticContext.Predicate(0, 4, false);

		// and(OR(p1,p2), OR(p3,p4)): neither subsumes the other -> falls through line 586 to makeAndPair!
		SemanticContext or12 = SemanticContext.or(p1, p2);
		SemanticContext or34 = SemanticContext.or(p3, p4);
		SemanticContext andOrs = SemanticContext.and(or12, or34);
		assertTrue(andOrs instanceof SemanticContext.AND);

		// and(AND(p1,p2), OR(p3,p4)): calls isAbsorbedBySet(or34, {p1,p2}, true) returning false (line 759!)
		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext andWithOr = SemanticContext.and(and12, or34);
		assertTrue(andWithOr instanceof SemanticContext.AND);
		// Absorbed case: and(AND(p1,p2), OR(p1,p3)) -> absorbed, returns AND(p1,p2)!
		SemanticContext or13 = SemanticContext.or(p1, p3);
		assertEquals(and12, SemanticContext.and(and12, or13));
		// Opposite subsumption: and(OR(p1,p2), OR(p1,p2,p3)) -> returns OR(p1,p2)!
		SemanticContext or123 = SemanticContext.or(or12, p3);
		assertEquals(or12, SemanticContext.and(or12, or123));
		assertEquals(or12, SemanticContext.and(or123, or12));

		// PrecedencePredicate min/max merging (line 892: both orders for AND and OR!)
		SemanticContext prec2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext prec5 = new SemanticContext.PrecedencePredicate(5);
		assertEquals(prec2, SemanticContext.and(prec2, prec5));
		assertEquals(prec2, SemanticContext.and(prec5, prec2));
		assertEquals(prec5, SemanticContext.or(prec2, prec5));
		assertEquals(prec5, SemanticContext.or(prec5, prec2));

		// 2. ATNConfigSet line 993: clearExplicitSemanticContext when two configs share (stateNumber, alt)
		//    with distinct semantic contexts -> rebuild puts second into newly allocated unmerged list!
		BasicState st = new BasicState();
		st.stateNumber = 7;
		ATNConfigSet cfgSet = new ATNConfigSet();
		cfgSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, p1));
		cfgSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL, p2));
		assertEquals(2, cfgSet.size());
		assertTrue(cfgSet.hasSemanticContext());
		cfgSet.clearExplicitSemanticContext();
		assertFalse(cfgSet.hasSemanticContext());
		assertEquals(2, cfgSet.size());
		assertFalse(cfgSet.isEmpty());

		// 3. ArrayPredictionContext.equals commutative visited-pair cache (line 805!)
		//    Build two deep DAG ArrayPredictionContexts with shared sub-branches that cause swapped (x,y)/(y,x) probes!
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		PredictionContext c3 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 3);
		PredictionContext arrA = new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 10, 20 });
		PredictionContext arrB = new ArrayPredictionContext(new PredictionContext[] { c2, c3 }, new int[] { 20, 30 });
		PredictionContext top1 = new ArrayPredictionContext(new PredictionContext[] { arrA, arrB }, new int[] { 40, 50 });
		PredictionContext top2 = new ArrayPredictionContext(new PredictionContext[] { arrB, arrA }, new int[] { 50, 40 });
		assertFalse(top1.equals(top2));
		PredictionContext top1Copy = new ArrayPredictionContext(
			new PredictionContext[] {
				new ArrayPredictionContext(new PredictionContext[] { c1, c2 }, new int[] { 10, 20 }),
				new ArrayPredictionContext(new PredictionContext[] { c2, c3 }, new int[] { 20, 30 })
			},
			new int[] { 40, 50 });
		assertTrue(top1.equals(top1Copy));
		// Shared diamond where left child of x equals right child of y and vice versa -> hits (vx==y && vy==x)!
		PredictionContext d1 = new ArrayPredictionContext(new PredictionContext[] { arrA, arrA }, new int[] { 40, 50 });
		PredictionContext d2 = new ArrayPredictionContext(new PredictionContext[] { arrA, arrA }, new int[] { 40, 50 });
		assertTrue(d1.equals(d2));
	}

	@Test
	public void testPrecedenceLl1AnalyzerBranches() {
		// Build a precedence rule (rule 0) with a StarLoopEntryState precedence decision whose arms:
		//  - call a nullable helper rule (rule 1: eps | token 2) -> exercises nullOver/nullUnder follow walks (lines 344, 473!)
		//  - match tokens 1, 3, and EOF (exercises tok >= MIN_USER_TOKEN_TYPE checks lines 508, 556!)
		//  - loop back via StarLoopbackState so blockedWalked & auxVisited re-visit states (lines 756, 892!)
		ATN atn = newParserAtn(2, 6);
		RuleStartState r0 = atn.ruleToStartState[0], r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0], s1 = atn.ruleToStopState[1];
		r0.isPrecedenceRule = true;

		// Rule 1: nullable helper (token 2 | eps)
		BasicBlockStartState hDec = new BasicBlockStartState(); hDec.ruleIndex = 1; atn.addState(hDec);
		BlockEndState hBe = new BlockEndState(); hBe.ruleIndex = 1; atn.addState(hBe);
		hDec.endState = hBe; hBe.startState = hDec; atn.defineDecisionState(hDec);
		BasicState hTok = new BasicState(); hTok.ruleIndex = 1; atn.addState(hTok);
		eps(r1, hDec); eps(hDec, hTok); eps(hDec, hBe);
		atom(hTok, hBe, 2); eps(hBe, s1);

		// Rule 0: prefix atom(1) -> StarLoopEntryState (precedence decision with 2 transitions: StarBlockStartState, LoopEndState):
		//   arm 1: PrecPred(2) -> call nullable r1 -> atom(3) -> BlockEndState -> StarLoopbackState -> StarLoopEntryState
		//   arm 2: PrecPred(4) -> atom(4) -> BlockEndState -> StarLoopbackState -> StarLoopEntryState
		//   exit: LoopEndState -> stop0
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; sle.precedenceRuleDecision = true; atn.addState(sle);
		StarBlockStartState sbs = new StarBlockStartState(); sbs.ruleIndex = 0; atn.addState(sbs);
		BlockEndState sbe = new BlockEndState(); sbe.ruleIndex = 0; atn.addState(sbe);
		sbs.endState = sbe; sbe.startState = sbs;
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 0; atn.addState(slb);
		LoopEndState le = new LoopEndState(); le.ruleIndex = 0; le.loopBackState = slb; atn.addState(le);
		sle.loopBackState = slb;
		atn.defineDecisionState(sle);
		atn.defineDecisionState(sbs);

		BasicState pref = new BasicState(); pref.ruleIndex = 0; atn.addState(pref);
		eps(r0, pref); atom(pref, sle, 1);

		BasicState arm1 = new BasicState(); arm1.ruleIndex = 0; atn.addState(arm1);
		BasicState arm1Call = new BasicState(); arm1Call.ruleIndex = 0; atn.addState(arm1Call);
		BasicState arm1After = new BasicState(); arm1After.ruleIndex = 0; atn.addState(arm1After);
		eps(sle, sbs);
		eps(sle, le);
		eps(sbs, arm1);
		arm1.addTransition(new PrecedencePredicateTransition(arm1Call, 2));
		arm1Call.addTransition(new RuleTransition(r1, 1, 0, arm1After));
		eps(s1, arm1After);
		atom(arm1After, sbe, 3);

		BasicState arm2 = new BasicState(); arm2.ruleIndex = 0; atn.addState(arm2);
		BasicState arm2Tok = new BasicState(); arm2Tok.ruleIndex = 0; atn.addState(arm2Tok);
		eps(sbs, arm2);
		arm2.addTransition(new PrecedencePredicateTransition(arm2Tok, 4));
		atom(arm2Tok, sbe, 4);

		eps(sbe, slb);
		eps(le, s0);
		eps(slb, sle);
		eps(s0, slb); // loopback on stop0 so precedenceLoopbackStates is populated!

		ATNDeserializationOptimizer.markPrecedenceDecisions(atn);
		finalizeParserAtn(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertNotNull(summary.precedenceSeedTemplates);
		// On sle (enter=1, exit=2): prec 1 enters on tok 2/3/4; prec 3 blocks arm1 (exits=2 on tok 2/3, enters=1 on tok 4); prec 5 exits=2!
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 2));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 3));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 4));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 2));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 3));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 4));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 5, 4));
		// On sbs (arm1=1, arm2=2): prec 1 selects arm1 on tok 2/3 and arm2 on tok 4!
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 2));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 3));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 4));
	}
}
