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
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link ParserSimulatorColdSupport}, {@link ParserPredicateSupport},
 * {@link PrecedenceLL1Analyzer}, {@link SemanticContext},
 * {@link ATNConfigSet}, and {@link ArrayPredictionContext}.
 */
public class TestCovAtnParserSimPredAndColdIter4 {

	static ATN newParserAtn(int nRules, int maxTok) {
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

	static void finalizeParserAtn(ATN atn) {
		atn.decisionToDFA = new DFA[atn.decisionToState.size()];
		for (int i = 0; i < atn.decisionToState.size(); i++) {
			atn.decisionToDFA[i] = new DFA(atn.decisionToState.get(i), i);
		}
		ATNDeserializationOptimizer.identifyTailCalls(atn);
		ATNDeserializationOptimizer.freezeAndFinalize(atn);
	}

	static <T extends ATNState> T addState(ATN atn, T st, int ruleIndex) {
		st.ruleIndex = ruleIndex;
		atn.addState(st);
		return st;
	}

	static BasicState addBasic(ATN atn, int ruleIndex) {
		return addState(atn, new BasicState(), ruleIndex);
	}

	static BasicBlockStartState addBlock(ATN atn, int ruleIndex, boolean sll) {
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), ruleIndex);
		dec.sll = sll;
		BlockEndState be = addState(atn, new BlockEndState(), ruleIndex);
		dec.endState = be;
		be.startState = dec;
		atn.defineDecisionState(dec);
		return dec;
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
	// ParserSimulatorColdSupport & ParserPredicateSupport
	// =========================================================================

	@Test
	public void testParserSimulatorColdSupportAllFourLinesAndGuardBranches() {
		// 2-rule grammar: r0 calls r1 followed by token 4; r1 has a 2-alt decision:
		//   alt 1: token 1 token 2 -> stop1
		//   alt 2: token 1 -> stop1 (exits to outer context!)
		ATN atn = newParserAtn(2, 6);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0];
		RuleStopState s1 = atn.ruleToStopState[1];
		BasicBlockStartState dec = addBlock(atn, 1, false);
		BlockEndState be = dec.endState;
		BasicState a1 = addBasic(atn, 1);
		BasicState a1b = addBasic(atn, 1);
		BasicState a2 = addBasic(atn, 1);
		eps(r1, dec);
		eps(dec, a1);
		eps(dec, a2);
		atom(a1, a1b, 1);
		atom(a1b, be, 2);
		atom(a2, be, 1);
		eps(be, s1);

		BasicState callR1 = addBasic(atn, 0);
		BasicState afterR1 = addBasic(atn, 0);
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
		assertNotNull(dfa.s0.get());
		ts.seek(0);
		int altLiveReplay = ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, null, ts, ctx, -1);
		assertEquals(1, altLiveReplay);
		assertEquals(0, ts.index());
		sim.reportAmbiguities = false;

		// 5. EF7 guard hit and miss paths (lines 73..87!)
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
		int guardSlot0Arg = -FlatParserDfaTable.GUARD_RETURN_BASE;
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ctx, guardSlot0Arg));
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ParserRuleContext.EMPTY, guardSlot0Arg));
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, dummyFlat, ts, ctx, guardSlot0Arg - 5));
		FlatParserDfaTable otherFlat = new FlatParserDfaTable(
			new byte[] { 0, 1, 1, 1, 1, 1 }, new short[] { 1, 1, 1, 1, 1, 1 }, new short[4], 1, 1, 2, true, false);
		assertEquals(1, ParserSimulatorColdSupport.handleFlatSllConflict(sim, dfa, otherFlat, ts, ctx, guardSlot0Arg));

		// 6. force_global_context, always_try_local_context=false, & LL_EXACT_AMBIG_DETECTION branches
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
		BasicBlockStartState dec = addBlock(atn, 0, false);
		BlockEndState be = dec.endState;
		BasicState a1 = addBasic(atn, 0);
		BasicState a2 = addBasic(atn, 0);
		eps(atn.ruleToStartState[0], dec);
		dec.addTransition(new PredicateTransition(a1, 0, 0, false));
		eps(dec, a2);
		atom(a1, be, 1);
		atom(a2, be, 2);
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
		parser.pred0Result = true;
		assertTrue(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 0, false)));
		assertTrue(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 0, false)));
		parser.pred1Result = false;
		assertFalse(ParserPredicateSupport.evalPureMemo(memo, parser, new SemanticContext.Predicate(0, 1, false)));

		// 2. ParserPredicateSupport.handleNoViableAlt fast path (lines 542, 613!)
		RuleStopState stop0 = atn.ruleToStopState[0];
		RuleStopState stopAlt = addState(atn, new RuleStopState(), 0);
		ATNConfigSet fastCfgs = new ATNConfigSet();
		SemanticContext p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		fastCfgs.add(ATNConfig.create(a1, 1, PredictionContext.EMPTY_LOCAL, p0));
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
		parser.pred1Result = false;
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevFast));

		// 3. ParserPredicateSupport.handleNoViableAlt SLOW path (line 666!)
		ATNConfigSet slowCfgs = new ATNConfigSet();
		SemanticContext prec5 = new SemanticContext.PrecedencePredicate(5);
		SemanticContext prec9 = new SemanticContext.PrecedencePredicate(9);
		slowCfgs.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, prec5));
		slowCfgs.add(ATNConfig.create(stopAlt, 1, PredictionContext.EMPTY_FULL, prec9));
		slowCfgs.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, p1));
		DFAState slowDfaSt = new DFAState(dfa, slowCfgs.clone(true));
		SimulatorState prevSlow = new SimulatorState(ParserRuleContext.EMPTY, slowDfaSt, true, ParserRuleContext.EMPTY);
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(sim, ts, 0, prevSlow));

		// Operator + second pred on same alt -> slow path with alt 2 passing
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
		// 1. SemanticContext lines 586, 759, 892
		SemanticContext p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext p3 = new SemanticContext.Predicate(0, 3, false);
		SemanticContext p4 = new SemanticContext.Predicate(0, 4, false);

		SemanticContext or12 = SemanticContext.or(p1, p2);
		SemanticContext or34 = SemanticContext.or(p3, p4);
		SemanticContext andOrs = SemanticContext.and(or12, or34);
		assertTrue(andOrs instanceof SemanticContext.AND);

		SemanticContext and12 = SemanticContext.and(p1, p2);
		SemanticContext andWithOr = SemanticContext.and(and12, or34);
		assertTrue(andWithOr instanceof SemanticContext.AND);
		SemanticContext or13 = SemanticContext.or(p1, p3);
		assertEquals(and12, SemanticContext.and(and12, or13));
		SemanticContext or123 = SemanticContext.or(or12, p3);
		assertEquals(or12, SemanticContext.and(or12, or123));
		assertEquals(or12, SemanticContext.and(or123, or12));

		SemanticContext prec2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext prec5 = new SemanticContext.PrecedencePredicate(5);
		assertEquals(prec2, SemanticContext.and(prec2, prec5));
		assertEquals(prec2, SemanticContext.and(prec5, prec2));
		assertEquals(prec5, SemanticContext.or(prec2, prec5));
		assertEquals(prec5, SemanticContext.or(prec5, prec2));

		// 2. ATNConfigSet line 993: clearExplicitSemanticContext with shared (stateNumber, alt)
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
		PredictionContext d1 = new ArrayPredictionContext(new PredictionContext[] { arrA, arrA }, new int[] { 40, 50 });
		PredictionContext d2 = new ArrayPredictionContext(new PredictionContext[] { arrA, arrA }, new int[] { 40, 50 });
		assertTrue(d1.equals(d2));
	}

	@Test
	public void testPrecedenceLl1AnalyzerBranches() {
		ATN atn = newParserAtn(2, 6);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStartState r1 = atn.ruleToStartState[1];
		RuleStopState s0 = atn.ruleToStopState[0];
		RuleStopState s1 = atn.ruleToStopState[1];
		r0.isPrecedenceRule = true;

		// Rule 1: nullable helper (token 2 | eps)
		BasicBlockStartState hDec = addBlock(atn, 1, false);
		BlockEndState hBe = hDec.endState;
		BasicState hTok = addBasic(atn, 1);
		eps(r1, hDec);
		eps(hDec, hTok);
		eps(hDec, hBe);
		atom(hTok, hBe, 2);
		eps(hBe, s1);

		// Rule 0: prefix atom(1) -> StarLoopEntryState precedence decision
		StarLoopEntryState sle = addState(atn, new StarLoopEntryState(), 0);
		sle.precedenceRuleDecision = true;
		StarBlockStartState sbs = addState(atn, new StarBlockStartState(), 0);
		BlockEndState sbe = addState(atn, new BlockEndState(), 0);
		sbs.endState = sbe;
		sbe.startState = sbs;
		StarLoopbackState slb = addState(atn, new StarLoopbackState(), 0);
		LoopEndState le = addState(atn, new LoopEndState(), 0);
		le.loopBackState = slb;
		sle.loopBackState = slb;
		atn.defineDecisionState(sle);
		atn.defineDecisionState(sbs);

		BasicState pref = addBasic(atn, 0);
		eps(r0, pref);
		atom(pref, sle, 1);

		BasicState arm1 = addBasic(atn, 0);
		BasicState arm1Call = addBasic(atn, 0);
		BasicState arm1After = addBasic(atn, 0);
		eps(sle, sbs);
		eps(sle, le);
		eps(sbs, arm1);
		arm1.addTransition(new PrecedencePredicateTransition(arm1Call, 2));
		arm1Call.addTransition(new RuleTransition(r1, 1, 0, arm1After));
		eps(s1, arm1After);
		atom(arm1After, sbe, 3);

		BasicState arm2 = addBasic(atn, 0);
		BasicState arm2Tok = addBasic(atn, 0);
		eps(sbs, arm2);
		arm2.addTransition(new PrecedencePredicateTransition(arm2Tok, 4));
		atom(arm2Tok, sbe, 4);

		eps(sbe, slb);
		eps(le, s0);
		eps(slb, sle);
		eps(s0, slb);

		ATNDeserializationOptimizer.markPrecedenceDecisions(atn);
		finalizeParserAtn(atn);
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		assertNotNull(summary.precedenceSeedTemplates);
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 2));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 3));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 1, 4));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 2));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 3));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sle.decision, 3, 4));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sle.decision, 5, 4));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 2));
		assertEquals(1, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 3));
		assertEquals(2, summary.getStaticPrecedenceLl1Alt(sbs.decision, 1, 4));
	}
}
