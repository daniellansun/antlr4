/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfg;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfgs;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorCore.*;
import static org.antlr.v4.runtime.atn.TestProfilingPredictionModeAndReach.buildTwoCallerAtn;
import static org.junit.Assert.*;

/**
 * Exhaustive branch tests for {@link ParserATNSimulator} fast-SLL, warm-SLL,
 * transient full-context LL, EOF cycle detection, global-context DFA failover,
 * {@link ReachComputation}, {@link EpsilonClosure}, {@link EpsilonClosureColdOps},
 * and {@link ParserPredicateSupport}.
 */
public class TestParserATNSimulatorBranchesAndClosure {

	private static final Class<?>[] TRY_FAST_SIG = { TokenStream.class, int.class, DFA.class, int.class };
	private static final Class<?>[] TRY_LL1_SIG = { int.class, int.class };
	private static final Class<?>[] REP_EOF_SIG = { ArrayList.class, ArrayList.class, DFAState.class, ParserRuleContext.class, boolean.class };
	private static final Class<?>[] MATCH_SIG = { Transition.class, int.class, int.class };

	private static class NoThrowParserSim extends ParserATNSimulator {
		int noViableCalls;

		NoThrowParserSim(ATN atn) { super(atn); }

		@Override
		protected int handleNoViableAlt(TokenStream input, int startIndex, SimulatorState previous) {
			noViableCalls++;
			return 1;
		}
	}

	private static final class PrecParser extends ParserInterpreter {
		PrecParser(ATN atn, TokenStream input, int prec) {
			super("Prec", vocabOf("A", "PLUS", "STAR", "D", "E", "F"), Collections.singletonList("e"), atn, input);
			_precedenceStack.clear();
			_precedenceStack.push(prec);
		}

		@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) { return predIndex == 0; }
	}

	private static class CustomMatchTransition extends Transition {
		private final boolean shouldMatch;

		CustomMatchTransition(ATNState target, boolean shouldMatch) {
			super(target);
			this.shouldMatch = shouldMatch;
		}

		@Override public int getSerializationType() { return 99; }
		@Override public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) { return shouldMatch; }
	}

	private static int invokeInt(Object target, String name, Class<?>[] sig, Object... args) {
		return ((Integer) ReflectTestSupport.invoke(target, name, sig, args)).intValue();
	}

	private static int tryFast(ParserATNSimulator sim, TokenStream in, DFA dfa, int la) {
		return invokeInt(sim, "tryFastSllWithOverflowOrPrec", TRY_FAST_SIG, in, 0, dfa, la);
	}

	private static int tryLl1(ParserATNSimulator sim, int la, int dec) {
		return invokeInt(sim, "tryLL1Prediction", TRY_LL1_SIG, la, dec);
	}

	private static boolean isRepeatedEof(ArrayList<DFAState> ss, ArrayList<ParserRuleContext> cs, DFAState s, ParserRuleContext c, boolean useCtx) {
		return (Boolean) ReflectTestSupport.invokeStatic(ParserATNSimulator.class, "repeatedEof", REP_EOF_SIG, ss, cs, s, c, useCtx);
	}

	private static Object matchDirect(Transition tr, int sym, int maxTok) {
		return ReflectTestSupport.invokeStatic(ReachComputation.class, "matchDirectTransition", MATCH_SIG, tr, sym, maxTok);
	}

	private static DFAState roState(DFA dfa, ATNConfigSet cfgs, int num) {
		DFAState s = new DFAState(dfa, cfgs.clone(true));
		if (num >= 0) {
			s.stateNumber = num;
		}
		return s;
	}

	private static ParserInterpreter sempredParser(ATN atn, TokenStream in, StubRecognizers.SempredFn fn) {
		return new ParserInterpreter("SP", vocabABC(), Collections.singletonList("s"), atn, in) {
			@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) { return fn.eval(localctx, ruleIndex, predIndex); }
		};
	}

	private static ParserATNSimulator noLl1Sim(ParserInterpreter p, boolean globalDfa) {
		ParserATNSimulator s = p.getInterpreter();
		s.optimize_ll1 = false;
		s.enable_global_context_dfa = globalDfa;
		return s;
	}

	private static ParserATNSimulator globalSim(ATN atn) {
		ParserATNSimulator s = noLl1(atn);
		s.enable_global_context_dfa = true;
		s.force_global_context = true;
		return s;
	}

	private static ATN wideAtn() { return buildTwoAltSeqAtn(6, false, false, new int[] { 1, 2 }, new int[] { 1, 3 }); }
	private static DFAState.PredPrediction precPP(int prec, int alt) { return new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(prec), alt); }

	private static int transientLL(ParserATNSimulator sim, boolean fullCtx, int... toks) {
		return sim.reachComputation().execTransientFullContextLL(
			sim.atn.decisionToDFA[0], primedStream(toks), 0, ParserRuleContext.EMPTY, fullCtx);
	}

	private static int noLl1Predict(ATN atn, boolean useCtx, int... toks) {
		ParserInterpreter p = primedParser(atn, toks);
		p.removeErrorListeners();
		return noLl1Sim(p, false).adaptivePredict(p.getInputStream(), 0, ParserRuleContext.EMPTY, useCtx);
	}

	private static int evalPrec(int prec, boolean unique, DFAState.PredPrediction... pps) {
		return ParserPredicateSupport.evalPurePrecedence(pps, prec, unique);
	}

	private static int predSeek(ParserATNSimulator sim, CommonTokenStream ts, boolean[] pv, boolean a, boolean b, boolean uc, boolean clearDfa) {
		if (clearDfa) {
			sim.atn.clearDFA();
		}
		pv[0] = a;
		pv[1] = b;
		ts.seek(0);
		return sim.adaptivePredict(ts, 0, ParserRuleContext.EMPTY, uc);
	}

	static ATN buildTwoAltSeqAtn(int maxTok, boolean predAlt1, boolean predAlt2, int[] alt1, int[] alt2) {
		AtnBuilder b = AtnBuilder.parser(maxTok);
		BasicBlockStartState dec = singleRuleBlock(b);
		BasicState[] a = basics(b, 0, 2);
		epsAll(dec, a[0], a[1]);
		ATNState a1s = predAlt1 ? b.basic(0) : a[0];
		ATNState a2s = predAlt2 ? b.basic(0) : a[1];
		if (predAlt1) {
			pred(a[0], a1s, 0, 0, false);
		}
		if (predAlt2) {
			pred(a[1], a2s, 0, 1, false);
		}
		b.chainAtoms(0, a1s, dec.endState, alt1);
		b.chainAtoms(0, a2s, dec.endState, alt2);
		return finish(b);
	}

	private static ATN buildEofCycleAtn() {
		AtnBuilder b = AtnBuilder.parser(2);
		BasicBlockStartState dec = singleRuleBlock(b);
		BasicState[] l = basics(b, 0, 2);
		epsAll(dec, l[0], l[1]);
		atom(l[0], l[0], IntStream.EOF);
		atom(l[1], l[1], IntStream.EOF);
		return finish(b);
	}

	private static ATN buildFanOutAtn(int fanCount) {
		AtnBuilder b = AtnBuilder.parser(3);
		BasicBlockStartState dec = singleRuleBlock(b);
		BasicState[] a = basics(b, 0, 2);
		epsAll(dec, a[0], a[1]);
		for (int i = 0; i < fanCount; i++) {
			BasicState fan = b.basic(0);
			atom(fan, dec.endState, 1);
			eps(a[0], fan);
		}
		atom(a[1], dec.endState, 2);
		return finish(b);
	}

	@Test
	public void testFastSllOverflowPrecedenceWarmAndEofCycleBranches() {
		ATN wide = wideAtn();
		ParserATNSimulator sim = new ParserATNSimulator(wide);
		DFA dfa = wide.decisionToDFA[0];
		assertTrue(tryLl1(sim, 1, -1) == 0 && tryLl1(sim, -1, 0) == 0
			&& tryLl1(sim, 999, 0) == 0 && tryFast(sim, primedStream(1), dfa, 1) == 0);

		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState mid = new DFAState(dfa, new ATNConfigSet());
		DFAState mid2 = new DFAState(dfa, new ATNConfigSet());
		ATNConfigSet accCfg = cfgs(cfg(wide.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState acc1 = roState(dfa, accCfg, -1);
		DFAState predAcc = roState(dfa, accCfg, -1);
		acc1.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		predAcc.setAcceptState(ParserATNSimulator.acceptInfoForAlt(2));
		predAcc.predicates = new DFAState.PredPrediction[] { precPP(2, 2) };
		setTargets(s0, new int[] { 1, 4, 5 }, mid, predAcc, ATNSimulator.ERROR);
		setTargets(mid, new int[] { 2, IntStream.EOF }, mid2, mid);
		setTargets(mid2, new int[] { 1, 3 }, acc1, ATNSimulator.ERROR);
		dfa.s0.set(s0);

		CommonTokenStream subTs = new CommonTokenStream(new ListTokenSource(createTokens(1, 2, 1))) { };
		subTs.LA(1);
		assertTrue(tryFast(sim, primedStream(1, 2, 1), dfa, 1) == 1 && tryFast(sim, subTs, dfa, 1) == 0);
		for (int[] miss : new int[][] { { 5 }, { 6 }, { 1, 2, 4 }, { 1, 2, 3 }, { 1 }, { 4 } }) {
			assertEquals(0, tryFast(sim, primedStream(miss), dfa, miss[0]));
		}
		sim.optimize_ll1 = false;
		assertEquals(1, tryFast(sim, primedStream(1, 2, 1), dfa, 1));
		sim.optimize_ll1 = true;
		assertTrue(tryFast(sim, primedStream(1), dfa, -1) == 0 && tryFast(sim, primedStream(1), dfa, 99) == 0);
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, tryFast(sim, primedStream(1, 2, 1), dfa, 1));
		sim.setPredictionMode(PredictionMode.LL);

		// Cold null-ctx, warm SLL, always_try_local_context, ll1Overflow, sll=true decisions, snapshotStartState
		assertEquals(1, predict(new ParserATNSimulator(wideAtn()), 0, null, 1, 2));

		ATN warmAtn = wideAtn();
		ParserATNSimulator warmSim = new ParserATNSimulator(warmAtn);
		warmSim.always_try_local_context = false;
		assertEquals(1, predict(warmSim, 1, 2));
		warmSim.always_try_local_context = true;
		assertTrue(predict(warmSim, 1, 3) == 2 && predict(warmSim, 0, null, 1, 2) == 1);
		warmSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, predict(warmSim, 1, 3));
		warmSim.setPredictionMode(PredictionMode.LL);
		assertThrows(NoViableAltException.class, () -> predict(warmSim, 1));

		warmAtn.ll1Overflow = new ConcurrentHashMap<Integer, Integer>();
		ATNCacheSupport.learnLl1Alt(warmAtn, 0, 1, 1);
		assertEquals(1, predict(warmSim, 1, 2));
		assertThrows(NoViableAltException.class, () -> predict(warmSim, 99));
		assertThrows(NoViableAltException.class, () -> predict(warmSim));
		warmAtn.ll1Overflow = null;

		ParserATNSimulator oneSim = noLl1(ATNTestHelpers.buildParserAorB());
		ParserATNSimulator sllSim = noLl1(sllDecision(wideAtn()));
		ParserATNSimulator sll1Sim = noLl1(sllDecision(ATNTestHelpers.buildParserAorB()));
		assertTrue(predict(oneSim, 1) == 1 && predict(oneSim, 0, null, 1) == 1
			&& predict(sllSim, 1, 2) == 1 && predict(sllSim, 1, 2) == 1
			&& predict(sll1Sim, 1) == 1 && predict(sll1Sim, 1) == 1);
		assertThrows(NoViableAltException.class, () -> predict(sllSim, 1));

		ParserATNSimulator snapSim = new ParserATNSimulator(wideAtn()) {
			@Override protected boolean snapshotStartState() { return true; }
		};
		assertEquals(1, predict(snapSim, 1, 2));
		snapSim.force_global_context = true;
		assertEquals(1, predict(snapSim, 1, 2));

		// Precedence DFA fast/warm/s0full/null-parser/negative-prec/fallbackWarmStart/needUniqueWarmPred
		ATN precAtn = buildPrecAtn();
		DFA precDfa = precAtn.decisionToDFA[0];
		PrecParser negP = new PrecParser(precAtn, primedStream(2, 1), -1);
		assertTrue(tryFast(negP.getInterpreter(), primedStream(2), precDfa, 2) == 0
			&& negP.getInterpreter().acceptWarmSllPred(predAcc.predicates, true) == 0);

		ParserATNSimulator pSim = new PrecParser(precAtn, primedStream(2, 1), 1).getInterpreter();
		assertTrue(predict(pSim, 2, 1) == 1 && predict(pSim, 2, 1) == 1);
		pSim.optimize_ll1 = false;
		assertEquals(1, predict(pSim, 2, 1));
		pSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, predict(pSim, 2, 1));
		pSim.setPredictionMode(PredictionMode.LL);
		pSim.enable_global_context_dfa = true;
		pSim.force_global_context = true;
		assertEquals(1, predict(pSim, 2, 1));
		pSim.force_global_context = false;

		Class<?>[] needSig = { int.class };
		pSim.reportAmbiguities = true;
		pSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue((Boolean) ReflectTestSupport.invoke(pSim, "needUniqueWarmPred", needSig, -1));
		pSim.setPredictionMode(PredictionMode.LL);
		assertTrue(!(Boolean) ReflectTestSupport.invoke(pSim, "needUniqueWarmPred", needSig, -1)
			&& (Boolean) ReflectTestSupport.invoke(pSim, "needUniqueWarmPred", needSig, 0));

		Class<?>[] fbSig = { DFA.class, TokenStream.class, ParserRuleContext.class, boolean.class };
		ATN freshFb = wideAtn();
		Class<?>[] execWarmSig = { DFA.class, TokenStream.class, ParserRuleContext.class, DFAState.class, int.class };
		DFAState precS0 = precDfa.getPrecedenceStartState(1, false);
		assertTrue(invokeInt(pSim, "fallbackWarmStart", fbSig, precDfa, primedStream(2, 1), ParserRuleContext.EMPTY, false) == 1
			&& invokeInt(new ParserATNSimulator(freshFb), "fallbackWarmStart", fbSig, freshFb.decisionToDFA[0], primedStream(1, 2), ParserRuleContext.EMPTY, false) == 1
			&& invokeInt(pSim, "execDFASllWarm", execWarmSig, precDfa, primedStream(2, 1), ParserRuleContext.EMPTY, precS0, 2) == 1
			&& invokeInt(pSim, "execDFASllWarm", execWarmSig, precDfa, primedStream(2, 1), null, precS0, 2) == 1);

		ParserATNSimulator nullPrec = new ParserATNSimulator(precAtn);
		assertTrue(tryFast(nullPrec, primedStream(2), precDfa, 2) == 0
			&& tryFast(nullPrec, primedStream(2), precDfa, -1) == 0 && tryLl1(nullPrec, 2, -1) == 0);

		// repeatedEof, execDFA/execATN EOF cycles, and misc ParserATNSimulator edges
		ArrayList<DFAState> states = new ArrayList<DFAState>();
		ArrayList<DFAState> mixed = new ArrayList<DFAState>();
		ArrayList<ParserRuleContext> ctxs = new ArrayList<ParserRuleContext>();
		DFAState u1 = roState(dfa, accCfg, -1);
		DFAState u2 = roState(dfa, accCfg, -1);
		ParserRuleContext ctx1 = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		ParserRuleContext ctx2 = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		assertTrue(!isRepeatedEof(states, ctxs, u1, ctx1, true)
			&& !isRepeatedEof(states, ctxs, u2, ctx2, true)
			&& isRepeatedEof(states, ctxs, u2, ctx1, true)
			&& !isRepeatedEof(mixed, null, roState(dfa, accCfg, 3), null, false)
			&& !isRepeatedEof(mixed, null, u1, null, false)
			&& isRepeatedEof(mixed, null, u1, null, false)
			&& !isRepeatedEof(mixed, null, roState(dfa, accCfg, 4), null, false));

		DFAState eofLoopS0 = roState(dfa, accCfg, -1);
		eofLoopS0.setTarget(IntStream.EOF, eofLoopS0);
		dfa.s0.set(eofLoopS0);
		sim.optimize_ll1 = false;
		assertThrows(NoViableAltException.class, () -> sim.execDFA(dfa, primedStream(), 0, new SimulatorState(ParserRuleContext.EMPTY, eofLoopS0, false, null)));

		assertThrows(NoViableAltException.class, () -> predict(noLl1(buildEofCycleAtn())));
		NoThrowParserSim ecNoThrow = new NoThrowParserSim(buildEofCycleAtn());
		ecNoThrow.optimize_ll1 = false;
		assertEquals(1, predict(ecNoThrow));
		DFA ecDfa = ecNoThrow.atn.decisionToDFA[0];
		DFAState loopS0 = roState(ecDfa, new ATNConfigSet(), -1);
		loopS0.setTarget(IntStream.EOF, loopS0);
		ecDfa.s0.set(loopS0);
		assertTrue(ecNoThrow.execDFA(ecDfa, primedStream(), 0, new SimulatorState(ParserRuleContext.EMPTY, loopS0, false, null)) == 1
			&& ecNoThrow.noViableCalls == 2);

		DFAState eofRepeat = roState(dfa, new ATNConfigSet(), 5);
		NoThrowParserSim loopSim = new NoThrowParserSim(wide) {
			@Override
			protected SimulatorState computeReachSet(DFA d, SimulatorState prev, int t, PredictionContextCache cc) {
				return new SimulatorState(prev.outerContext, eofRepeat, prev.useContext, prev.remainingOuterContext);
			}
		};
		assertEquals(1, loopSim.execATN(dfa, primedStream(), 0, new SimulatorState(ParserRuleContext.EMPTY, eofRepeat, false, null)));

		ATNConfig dummyCfg = cfg(wide.states.get(0), 1, PredictionContext.EMPTY_FULL);
		assertTrue(sim.getEpsilonTarget(dummyCfg, new WildcardTransition(wide.states.get(1)), false, false, new PredictionContextCache(), false) == null
			&& sim.getReachableTarget(dummyCfg, new SetTransition(wide.states.get(1), IntervalSet.of(1, 2)), 1) != null
			&& sim.getReachableTarget(dummyCfg, new RangeTransition(wide.states.get(1), 2, 4), 3) != null
			&& sim.getReachableTarget(dummyCfg, new RangeTransition(wide.states.get(1), 2, 4), 6) == null
			&& sim.getReachableTarget(dummyCfg, new AtomTransition(wide.states.get(1), 1), 2) == null
			&& ParserATNSimulator.acceptInfoForAlt(500).getPrediction() == 500
			&& ParserATNSimulator.acceptInfoForAlt(0).getPrediction() == 0);
		sim.addDFAEdge(null, 1, s0);
		SimulatorState dummySt = new SimulatorState(ParserRuleContext.EMPTY, acc1, false, null);
		sim.reportAttemptingFullContext(dfa, new BitSet(), dummySt, 0, 0);
		sim.reportContextSensitivity(dfa, 1, dummySt, 0, 0);
		sim.reportAmbiguity(dfa, acc1, 0, 0, true, new BitSet(), acc1.configs);

		PredictionContext el = PredictionContext.EMPTY_LOCAL;
		assertThrows(NoViableAltException.class, () -> sim.handleNoViableAlt(primedStream(1), 0, new SimulatorState(ParserRuleContext.EMPTY, null, false, null)));
		assertTrue(sim.handleNoViableAlt(primedStream(1), 0, new SimulatorState(ParserRuleContext.EMPTY,
			roState(dfa, cfgs(cfg(wide.states.get(2), 1, el), cfg(wide.ruleToStopState[0], 70, el), cfg(wide.ruleToStopState[0], 2, el)), -1), false, null)) == 2
			&& sim.handleNoViableAlt(primedStream(1), 0, new SimulatorState(ParserRuleContext.EMPTY,
				roState(dfa, cfgs(cfg(wide.ruleToStopState[0], 70, el), cfg(wide.ruleToStopState[0], 71, el)), -1), false, null)) == 70);

		ATNConfigSet confCfgs = cfgs(cfg(wide.states.get(2), 1, el), cfg(wide.states.get(2), 2, el));
		confCfgs.setOutermostConfigSet(true);
		sim.enable_global_context_dfa = false;
		assertTrue(sim.addDFAState(dfa, new ATNConfigSet(), new PredictionContextCache()) != null
			&& sim.addDFAState(dfa, confCfgs, new PredictionContextCache()) != null);

		DFAState ctxMissing = roState(dfa, accCfg, -1);
		ctxMissing.setContextSensitive(wide);
		dfa.s0full.set(ctxMissing);
		sim.enable_global_context_dfa = true;
		assertNull(sim.getStartState(dfa, primedStream(1), ParserRuleContext.EMPTY, true));
		sim.enable_global_context_dfa = false;

		sim.scratch.activePool = new ThreadScratchPool.ThreadScratch();
		try {
			assertNull(sim.activePredMemo(0));
		}
		finally {
			sim.scratch.activePool = null;
		}
	}

	@Test
	public void testFullContextGlobalDfaComputeReachContextPopAndAmbiguityFlags() {
		int[] inv = new int[2];
		ATN followAtn = buildTwoCallerAtn(0, inv);
		ParserATNSimulator sim = globalSim(followAtn);
		ParserRuleContext ctxS1 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
		ParserRuleContext ctxS2 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[1]);
		assertTrue(predict(sim, 0, ctxS1, 5, 1, 3) == 2 && predict(sim, 0, ctxS2, 5, 1, 4) == 2 && predict(sim, 5, 1, 2) == 1);
		DFA dfa = followAtn.decisionToDFA[0];
		DFAState s1 = dfa.s0full.get().getTarget(5);
		assertTrue(s1.isContextSymbol(1)
			&& sim.computeReachSet(dfa, new SimulatorState(ctxS1, s1, true, ctxS1), 1, new PredictionContextCache()) != null);

		ATN startCtxAtn = buildTwoCallerAtn(1, inv);
		ParserATNSimulator scSim = globalSim(startCtxAtn);
		ParserRuleContext scS1 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
		assertTrue(predict(scSim, 1) == 1 && predict(scSim, 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv[1]), 2) == 2
			&& predict(scSim, 0, scS1, 1, 1) == 1);

		DFA scDfa = startCtxAtn.decisionToDFA[0];
		DFAState ctxState = roState(scDfa, new ATNConfigSet(), 10);
		ctxState.setContextSensitive(startCtxAtn);
		ctxState.setContextSymbol(1);
		DFAState nonAcceptNext = roState(scDfa, cfgs(cfg(startCtxAtn.states.get(8), 1, PredictionContext.EMPTY_FULL),
			cfg(startCtxAtn.states.get(9), 2, PredictionContext.EMPTY_FULL)), 11);
		DFAState destState = roState(scDfa, cfgs(cfg(startCtxAtn.states.get(7), 1, PredictionContext.EMPTY_FULL)), 12);
		destState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		nonAcceptNext.setTarget(1, destState);
		ctxState.setContextTarget(scSim.getReturnState(scS1), nonAcceptNext);
		assertTrue(destState.equals(scSim.computeReachSet(scDfa, new SimulatorState(scS1, ctxState, true, scS1), 1, new PredictionContextCache()).s0)
			&& scSim.computeReachSet(scDfa, new SimulatorState(ParserRuleContext.EMPTY, ctxState, true, null), 1, new PredictionContextCache()) == null);

		for (boolean flag : new boolean[] { true, false }) {
			ParserATNSimulator dipSim = noLl1(buildTwoCallerAtn(1, inv));
			dipSim.treat_sllk1_conflict_as_ambiguity = flag;
			ParserRuleContext dipCtx = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
			assertTrue(predict(dipSim, 0, dipCtx, 1, 1) == 1 && predict(dipSim, 0, dipCtx, 1, 1) == 1);
		}
		ParserATNSimulator amb1 = noLl1(ATNTestHelpers.buildParserAmbiguousAA());
		amb1.treat_sllk1_conflict_as_ambiguity = true;
		ParserATNSimulator amb2 = noLl1(buildTwoAltSeqAtn(3, false, false, new int[] { 1, 2 }, new int[] { 1, 2 }));
		amb2.treat_sllk1_conflict_as_ambiguity = true;
		assertTrue(predict(amb1, 1) == 1 && predict(amb2, 1, 2) == 1 && predict(amb2, 1, 2) == 1);

		ParserATNSimulator sllLlSim = globalSim(buildTwoCallerAtn(2, inv));
		ParserRuleContext ctxS2b = new ParserRuleContext(ParserRuleContext.EMPTY, inv[1]);
		assertEquals(2, predict(sllLlSim, 0, ctxS2b, 1, 2));
		sllLlSim.force_global_context = false;
		sllLlSim.enable_global_context_dfa = false;
		sllLlSim.treat_sllk1_conflict_as_ambiguity = true;
		assertTrue(predict(sllLlSim, 0, ctxS2b, 1, 2) == 2 && predict(sllLlSim, 0, ctxS2b, 1, 2) == 2);

		AtnBuilder db = AtnBuilder.parser(3);
		RuleStartState dOuter = db.rule(0);
		RuleStartState dInner = db.rule(1);
		BasicState afterCall = db.basic(0);
		BasicState[] da = basics(db, 1, 2);
		BasicBlockStartState dDec = db.block(1);
		callAtom(dOuter, dInner, afterCall, dOuter.stopState, 1);
		eps(dInner, dDec);
		epsAll(dDec, da[0], da[1]);
		eps(da[0], dInner.stopState);
		atom(da[1], dDec.endState, 1);
		eps(dDec.endState, dInner.stopState);
		ParserInterpreter pDip = primedParser(finish(db), Arrays.asList("s", "r"), 1, 2);
		assertEquals(2, noLl1Sim(pDip, true).adaptivePredict(pDip.getInputStream(), 0, new ParserRuleContext(ParserRuleContext.emptyContext(), -1), false));
	}

	@Test
	public void testTransientFullContextLLDeepStacksListenersReentrantAndOversized() {
		ATN twoCall = buildEInTwoCallers();
		int invoking = twoCall.ruleToStartState[1].stateNumber;
		ParserRuleContext deep20 = nestCtx(ParserRuleContext.emptyContext(), invoking, 20);
		ParserRuleContext deep70 = nestCtx(deep20, invoking, 50);
		ParserATNSimulator baseDeep = new ParserATNSimulator(twoCall);
		assertTrue(baseDeep.computeStartState(twoCall.decisionToDFA[1], null, true) != null
			&& baseDeep.computeStartState(twoCall.decisionToDFA[1], deep70, true) != null);

		ParserInterpreter p1 = primedParser(twoCall, Arrays.asList("s", "a", "b", "e"), 4, 3);
		ParserATNSimulator sim1 = noLl1Sim(p1, false);
		assertEquals(1, seekPredict(p1, 1, deep20, false));
		p1.removeErrorListeners();
		p1.addErrorListener(new DiagnosticErrorListener());
		sim1.reportAmbiguities = true;
		sim1.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, seekPredict(p1, 1, deep20, false));
		p1.removeErrorListeners();
		p1.addErrorListener(new BaseErrorListener());
		sim1.reportAmbiguities = false;
		sim1.setPredictionMode(PredictionMode.LL);
		assertTrue(seekPredict(p1, 1, deep20, false) == 1 && seekPredict(p1, 1, deep70, true) == 1);
		ParserATNSimulator nullSim = noLl1(twoCall);
		nullSim.enable_global_context_dfa = false;
		assertEquals(1, nullSim.adaptivePredict(primedStream(4, 3), 1, deep20, true));

		// Transient LL: eofThenWildcard, dead token, wildcard NVA/ok, 2-token ambig/LL(2), start-ambig, EOF loop, custom tr, oversized
		assertEquals(1, noLl1Predict(eofThenWildcard(), true));
		assertThrows(NoViableAltException.class,
			() -> noLl1Predict(buildTwoAltSeqAtn(3, false, false, new int[] { 1 }, new int[] { 2 }), true, 3));

		AtnBuilder wb = AtnBuilder.parser(3);
		BasicBlockStartState wDec = singleRuleBlock(wb);
		BasicState[] w = basics(wb, 0, 4);
		epsAll(wDec, w[0], w[1]);
		wild(w[0], w[2]);
		atom(w[2], wDec.endState, 1);
		wild(w[1], w[3]);
		atom(w[3], wDec.endState, 2);
		ATN wcAtn = finish(wb);
		assertThrows(NoViableAltException.class, () -> noLl1Predict(wcAtn, false, 1, 3));
		wcAtn.clearDFA();
		assertThrows(NoViableAltException.class, () -> noLl1Predict(wcAtn, true, 1, 3));
		assertEquals(2, noLl1Predict(wcAtn, false, 3, 2));

		ATN amb2 = buildTwoAltSeqAtn(3, false, false, new int[] { 1, 2 }, new int[] { 1, 2 });
		ParserInterpreter pAmb2 = primedParser(amb2, 1, 2);
		pAmb2.addErrorListener(new DiagnosticErrorListener());
		ParserATNSimulator sAmb2 = noLl1Sim(pAmb2, false);
		sAmb2.reportAmbiguities = true;
		for (boolean uq : new boolean[] { false, true }) {
			sAmb2.optimize_unique_closure = uq;
			assertEquals(1, seekPredict(pAmb2, 0, ParserRuleContext.EMPTY, true));
		}
		assertThrows(NoViableAltException.class, () -> noLl1Predict(amb2, true, 1));
		assertEquals(1, assertThrows(NoViableAltException.class, () -> noLl1Predict(amb2, true, 1, 3)).getOffendingToken().getTokenIndex());

		ParserInterpreter pLl2 = primedParser(wideAtn(), 1, 3);
		noLl1Sim(pLl2, false).optimize_unique_closure = true;
		assertEquals(2, seekPredict(pLl2, 0, ParserRuleContext.EMPTY, true));

		AtnBuilder sab = AtnBuilder.parser(3);
		RuleStartState saS = sab.rule(0);
		BasicBlockStartState saDec = sab.block(0);
		eps(saS, saDec);
		epsAll(saDec, saDec.endState, saDec.endState);
		atom(saDec.endState, saS.stopState, 1);
		ParserInterpreter pSa = primedParser(finish(sab), 1);
		pSa.removeErrorListeners();
		pSa.addErrorListener(ConsoleErrorListener.INSTANCE);
		ParserATNSimulator sSa = noLl1Sim(pSa, false);
		sSa.always_try_local_context = false;
		sSa.reportAmbiguities = false;
		for (PredictionMode mode : new PredictionMode[] { PredictionMode.LL_EXACT_AMBIG_DETECTION, PredictionMode.LL }) {
			sSa.setPredictionMode(mode);
			assertEquals(1, seekPredict(pSa, 0, ParserRuleContext.EMPTY, true));
		}

		AtnBuilder elb = AtnBuilder.parser(2);
		BasicBlockStartState elDec = singleRuleBlock(elb);
		RuleStartState elR1 = elb.rule(1);
		RuleStartState elR2 = elb.rule(2);
		BasicState elR1Mid = elb.basic(1);
		epsAll(elDec, elR1, elR2);
		atom(elR1, elR1Mid, Token.EOF);
		atom(elR1Mid, elR1.stopState, Token.EOF);
		eps(elR2, elR2.stopState);
		ParserInterpreter pEl = primedParser(finish(elb), Arrays.asList("s", "r1", "r2"));
		noLl1Sim(pEl, false).optimize_unique_closure = false;
		assertEquals(1, seekPredict(pEl, 0, ParserRuleContext.EMPTY, true));

		AtnBuilder efb = AtnBuilder.parser(3);
		RuleStartState efS = efb.rule(0);
		BasicBlockStartState efDec = efb.block(0);
		BasicState[] ef = basics(efb, 0, 3);
		eps(efS, efDec);
		epsAll(efDec, ef[0], ef[1]);
		atom(ef[0], ef[2], Token.EOF);
		atom(ef[2], efS.stopState, 1);
		eps(ef[1], efS.stopState);
		eps(efS.stopState, ef[0]);
		ParserATNSimulator sEf = primedParser(finish(efb)).getInterpreter();
		ATNConfigSet efInter = new ATNConfigSet();
		ReachComputation rcEf = sEf.reachComputation();
		rcEf.rebind(sEf);
		assertSame(efInter, rcEf.stepTransientFullContext(
			cfgs(cfg(ef[0], 1, PredictionContext.EMPTY_FULL), cfg(efS.stopState, 1, PredictionContext.EMPTY_FULL)),
			new ATNConfigSet(), efInter, IntStream.EOF, PredictionContextCache.UNCACHED, sEf.epsilonClosure()));
		rcEf.unbind();

		AtnBuilder cb = AtnBuilder.parser(3);
		BasicBlockStartState cDec = singleRuleBlock(cb);
		BasicState c1 = cb.basic(0);
		epsAll(cDec, c1, cDec.endState);
		c1.addTransition(new CustomMatchTransition(cDec.endState, true) {
			@Override public boolean matches(int symbol, int min, int max) { return symbol == 1; }
		});
		assertEquals(1, noLl1Predict(finish(cb), false, 1));

		ParserInterpreter pBigLl = primedParser(buildFanOutAtn(4200), 1);
		noLl1Sim(pBigLl, false).setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue(noLl1Predict(buildFanOutAtn(2200), false, 1) == 1
			&& seekPredict(pBigLl, 0, ParserRuleContext.EMPTY, false) == 1);
	}

	@Test
	public void testPredicatedTransientLLReentrantBuffersAndSubclassFallbacks() {
		// Predicated transient LL (1-token, 2-token, reentrant buffers, borrowOptimizeVisited, predUniq, precFail)
		ATN pred1 = buildTwoAltSeqAtn(2, true, true, new int[] { 1 }, new int[] { 1 });
		boolean[] pv = { true, true };
		CommonTokenStream p1Ts = primedStream(1);
		ParserInterpreter predP = sempredParser(pred1, p1Ts, (ctx, r, idx) -> pv[idx]);
		predP.removeErrorListeners();
		ParserATNSimulator pSim = noLl1Sim(predP, false);
		pSim.reportAmbiguities = true;
		pSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue(predSeek(pSim, p1Ts, pv, true, true, true, false) == 1
			&& predSeek(pSim, p1Ts, pv, false, true, true, false) == 2);
		assertThrows(NoViableAltException.class, () -> predSeek(pSim, p1Ts, pv, false, false, true, false));
		pSim.reportAmbiguities = false;
		pSim.setPredictionMode(PredictionMode.LL);
		assertThrows(NoViableAltException.class, () -> predSeek(pSim, p1Ts, pv, false, false, true, false));
		assertEquals(1, predSeek(pSim, p1Ts, pv, true, false, false, true));
		p1Ts.seek(0);
		assertEquals(1, pSim.tryFastSll(p1Ts, 0));
		pv[0] = false;
		p1Ts.seek(0);
		assertEquals(0, pSim.tryFastSll(p1Ts, 0));

		ContextIdentityMap smallMap = pSim.borrowOptimizeVisited();
		pSim.returnOptimizeVisited(smallMap);
		assertSame(smallMap, pSim.borrowOptimizeVisited());
		pSim.returnOptimizeVisited(new ContextIdentityMap(1 << 15));

		ATN pred2 = buildTwoAltSeqAtn(3, true, true, new int[] { 1, 2 }, new int[] { 1, 2 });
		int[] depth = { 0 };
		int[] modeH = { 2 };
		boolean[] pv2 = { true, true };
		CommonTokenStream p2Ts = primedStream(1, 2, 1, 2);
		ParserInterpreter[] p2Ref = new ParserInterpreter[1];
		ParserInterpreter pred2P = sempredParser(pred2, p2Ts, (ctx, r, idx) -> {
			ParserATNSimulator curSim = p2Ref[0].getInterpreter();
			if (modeH[0] == 2 && idx == 0 && depth[0] < 2) {
				depth[0]++;
				for (int i = 0; i < 2; i++) {
					curSim.returnOptimizeVisited(curSim.borrowOptimizeVisited());
					curSim.returnOptimizeVisited(new ContextIdentityMap(16));
				}
				try {
					runAtIndex(p2Ts, 0, () -> curSim.adaptivePredict(p2Ts, 0, ParserRuleContext.emptyContext(), true));
				}
				finally {
					depth[0]--;
				}
			}
			else if (modeH[0] == 1) {
				modeH[0] = 0;
				runAtIndex(p2Ts, 2, () -> curSim.adaptivePredict(p2Ts, 0, ParserRuleContext.emptyContext(), false));
			}
			return pv2[idx];
		});
		p2Ref[0] = pred2P;
		ParserATNSimulator p2Sim = noLl1Sim(pred2P, false);
		assertTrue(predSeek(p2Sim, p2Ts, pv2, true, true, true, false) == 1
			&& predSeek(p2Sim, p2Ts, pv2, true, true, true, false) == 1);

		modeH[0] = 0;
		p2Sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		p2Sim.reportAmbiguities = true;
		pred2P.removeErrorListeners();
		pred2P.addErrorListener(new DiagnosticErrorListener());
		for (boolean uc : new boolean[] { false, true }) {
			assertEquals(1, predSeek(p2Sim, p2Ts, pv2, true, true, uc, true));
			assertThrows(NoViableAltException.class, () -> predSeek(p2Sim, p2Ts, pv2, false, false, uc, true));
		}
		assertEquals(2, predSeek(p2Sim, p2Ts, pv2, false, true, false, true));
		pred2P.removeErrorListeners();
		pred2P.addErrorListener(ConsoleErrorListener.INSTANCE);
		modeH[0] = 1;
		assertEquals(1, predSeek(p2Sim, p2Ts, pv2, true, false, false, true));

		pv2[1] = true;
		pred2.clearDFA();
		p2Ts.seek(0);
		ParserATNSimulator noPool = new ParserATNSimulator(pred2P, pred2);
		RuleStopState haStop = new RuleStopState();
		haStop.stateNumber = 1;
		ATNConfigSet haSet = cfgs(cfg(basic(2), 1, PredictionContext.EMPTY_LOCAL),
			cfg(haStop, 70, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFA haDfa = pred2.decisionToDFA[0];
		assertTrue(noPool.execATN(haDfa, p2Ts, 0, noPool.computeStartState(haDfa, ParserRuleContext.emptyContext(), false)) == 1
			&& p2Sim.handleNoViableAlt(p2Ts, 0,
				new SimulatorState(ParserRuleContext.emptyContext(), new DFAState(haDfa, haSet), false, ParserRuleContext.emptyContext())) == 70);
		haSet.add(cfg(haStop, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 1, false)));
		assertEquals(1, p2Sim.handleNoViableAlt(p2Ts, 0,
			new SimulatorState(ParserRuleContext.emptyContext(), new DFAState(haDfa, haSet), false, ParserRuleContext.emptyContext())));

		ATN predUniq = buildTwoAltSeqAtn(3, true, false, new int[] { 1 }, new int[] { 2 });
		CommonTokenStream puTs = primedStream(1);
		ParserInterpreter puP = sempredParser(predUniq, puTs, (ctx, r, idx) -> true);
		puP.removeErrorListeners();
		puP.addErrorListener(new DiagnosticErrorListener());
		noLl1Sim(puP, false).optimize_unique_closure = false;
		assertEquals(1, puP.getInterpreter().adaptivePredict(puTs, 0, ParserRuleContext.emptyContext(), true));

		// Subclass computeStartState, existing s0full on normal & precedence DFAs, and precFail failover
		ParserInterpreter pSnap = primedParser(ATNTestHelpers.buildParserAorB(), 1);
		pSnap.setInterpreter(new ParserATNSimulator(pSnap, pSnap.getATN()) {
			@Override protected SimulatorState computeStartState(DFA d, ParserRuleContext ctx, boolean uc) { return super.computeStartState(d, ctx, uc); }
		});
		noLl1Sim(pSnap, false);
		assertTrue(seekPredict(pSnap, 0, ParserRuleContext.EMPTY, false) == 1
			&& seekPredict(pSnap, 0, ParserRuleContext.EMPTY, true) == 1);

		ParserInterpreter pNorm = primedParser(ATNTestHelpers.buildParserAorB(), 1);
		ParserATNSimulator sNorm = noLl1Sim(pNorm, true);
		assertEquals(1, seekPredict(pNorm, 0, ParserRuleContext.EMPTY, true));
		sNorm.enable_global_context_dfa = false;
		assertEquals(1, seekPredict(pNorm, 0, ParserRuleContext.EMPTY, true));

		ParserInterpreter pPs = primedParser(buildPrecAtn(), 2);
		ParserATNSimulator sPs = noLl1Sim(pPs, true);
		for (boolean gd : new boolean[] { true, false }) {
			sPs.enable_global_context_dfa = gd;
			assertTrue(seekPredict(pPs, 0, ParserRuleContext.EMPTY, false) == 1
				&& seekPredict(pPs, 0, ParserRuleContext.EMPTY, true) == 1);
		}

		AtnBuilder pfb = AtnBuilder.parser(4);
		BasicBlockStartState pfODec = singleRuleBlock(pfb);
		RuleStartState pfE = pfb.precRule(1);
		BasicState[] pfs = basics(pfb, 0, 4);
		BasicState pfA1 = pfb.basic(1);
		StarLoopEntryState pfLoop = pfb.add(new StarLoopEntryState(), 1);
		pfLoop.precedenceRuleDecision = true;
		pfLoop.precedenceLoopbackStates = new BitSet();
		pfb.atn.defineDecisionState(pfLoop);
		epsAll(pfODec, pfs[0], pfs[2]);
		callAtom(pfs[0], pfE, pfs[1], pfODec.endState, 1);
		callAtom(pfs[2], pfE, pfs[3], pfODec.endState, 2);
		eps(pfE, pfLoop);
		epsAll(pfLoop, pfA1, pfE.stopState);
		atom(pfA1, pfE.stopState, 1);
		epsAll(pfE.stopState, pfs[1], pfs[3]);
		ATN precFail = finish(pfb);
		ParserRuleContext pfCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), pfs[2].stateNumber);
		ParserInterpreter pPf = primedParser(precFail, Arrays.asList("s", "e"), 1, 2);
		ParserATNSimulator sPf = noLl1Sim(pPf, false);
		for (boolean rep : new boolean[] { true, false }) {
			precFail.clearDFA();
			sPf.reportAmbiguities = rep;
			assertEquals(1, seekPredict(pPf, 1, pfCtx, false));
		}
		precFail.clearDFA();
		sPf.enable_global_context_dfa = true;
		assertEquals(1, seekPredict(pPf, 1, pfCtx, true));
		sPf.enable_global_context_dfa = false;
		assertEquals(1, seekPredict(pPf, 1, pfCtx, false));
	}

	@Test
	public void testReachComputationParserPredicateSupportAndEpsilonClosureBranches() {
		ATN aOrB = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator sim = new ParserATNSimulator(aOrB);
		ReachComputation rc = sim.reachComputation();
		ReflectTestSupport.setField(rc, "llBuffersInUse", Boolean.TRUE);
		try {
			assertTrue(ReachComputation.needsContextSensitivityReport(new ParserATNSimulator(aOrB) { })
				&& transientLL(sim, false, 1) == 1);
		}
		finally {
			ReflectTestSupport.setField(rc, "llBuffersInUse", Boolean.FALSE);
		}

		ATN opt = ATNTestHelpers.buildParserOptionalAthenB();
		assertThrows(NoViableAltException.class, () -> transientLL(new ParserATNSimulator(opt), false, 99));
		assertEquals(1, transientLL(new NoThrowParserSim(opt), false, 99));

		Class<?>[] trimSig = { ATNConfigSet.class };
		ATNConfigSet hugeBuf = new ATNConfigSet();
		for (int i = 0; i < ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 20; i++) {
			hugeBuf.add(new ATNConfig(opt.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		assertTrue(ReflectTestSupport.invokeStatic(ReachComputation.class, "trimLlBuf", trimSig, new ATNConfigSet()) != null
			&& ReflectTestSupport.invokeStatic(ReachComputation.class, "trimLlBuf", trimSig, hugeBuf) == null
			&& ReflectTestSupport.invokeStatic(ReachComputation.class, "trimLlBuf", trimSig, new Object[] { null }) == null);

		ParserATNSimulator wideSim = new ParserATNSimulator(wideAtn());
		wideSim.always_try_local_context = false;
		ParserATNSimulator pSim = new PrecParser(buildPrecAtn(), primedStream(2, 1), 1).getInterpreter();
		pSim.always_try_local_context = false;
		pSim.reportAmbiguities = true;
		pSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ParserATNSimulator ambSim = new ParserATNSimulator(ATNTestHelpers.buildParserAmbiguousAA());
		ambSim.reportAmbiguities = true;
		ambSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue(transientLL(wideSim, true, 1, 2) == 1 && transientLL(pSim, true, 2, 1) == 1 && transientLL(ambSim, false, 1) == 1);

		ATN pred2 = buildTwoAltSeqAtn(2, true, true, new int[] { 1 }, new int[] { 1 });
		ParserInterpreter falsePredP = sempredParser(pred2, primedStream(1), (ctx, r, idx) -> false);
		falsePredP.getInterpreter().reportAmbiguities = false;
		assertThrows(NoViableAltException.class, () -> transientLL(falsePredP.getInterpreter(), false, 1));

		AtnBuilder empB = AtnBuilder.parser(2);
		eps(empB.rule(0), empB.block(0));
		assertThrows(NoViableAltException.class, () -> transientLL(new ParserATNSimulator(empB.build()), false, 1));

		ATNState target = aOrB.states.get(1);
		SemanticContext[] altToPred = { null, SemanticContext.NONE, new SemanticContext.Predicate(0, 0, false) };
		DFAState.PredPrediction pp2 = precPP(2, 1);
		DFAState.PredPrediction pp1 = precPP(1, 2);
		DFAState.PredPrediction ppNone = new DFAState.PredPrediction(SemanticContext.NONE, 3);
		DFAState.PredPrediction ppSem = new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 4);
		assertTrue(matchDirect(new WildcardTransition(target), -1, 5) == null
			&& matchDirect(new WildcardTransition(target), 99, 5) == null
			&& matchDirect(new WildcardTransition(target), 2, 5) != null
			&& matchDirect(new NotSetTransition(target, IntervalSet.of(1)), 1, 5) == null
			&& matchDirect(new NotSetTransition(target, IntervalSet.of(1)), 2, 5) != null
			&& matchDirect(new RangeTransition(target, 2, 4), 3, 6) != null
			&& matchDirect(new RangeTransition(target, 2, 4), 5, 6) == null
			&& matchDirect(new CustomMatchTransition(target, true), 1, 6) != null
			&& matchDirect(new CustomMatchTransition(target, false), 1, 6) == null
			&& ParserPredicateSupport.evalWithMemo(falsePredP, SemanticContext.NONE, ParserRuleContext.EMPTY, null)
			&& ParserPredicateSupport.getPredicatePredictions(null, altToPred) != null
			&& ParserPredicateSupport.getPredicatePredictions(bitset(2), altToPred) != null
			&& evalPrec(1, true, pp2) == 1 && evalPrec(3, true, pp2) == 0 && evalPrec(1, true, ppNone) == 0
			&& evalPrec(1, false, pp2, pp1) == 1 && evalPrec(1, true, pp2, pp1) == 0 && evalPrec(2, true, pp2, pp1) == 1
			&& evalPrec(2, true, pp1, ppNone) == 3 && evalPrec(1, true, pp2, ppSem) == 0 && evalPrec(1, true, pp2, precPP(3, 1)) == 1);

		// EpsilonClosure: tailStop != null, 66-deep cycle guard, snap==null, depth=2 external closureBusy
		AtnBuilder chb = AtnBuilder.parser(6);
		BasicBlockStartState cDec = singleRuleBlock(chb);
		RuleStartState cStart = (RuleStartState) chb.atn.states.get(0);
		RuleStartState bStart = chb.rule(1);
		RuleStartState aStart = chb.rule(2);
		BasicState[] cs = basics(chb, 0, 3);
		BasicState bCall = chb.basic(1);
		BasicState[] as = basics(chb, 2, 7);
		epsAll(cDec, cs[0], cs[1]);
		chb.chainAtoms(0, cs[0], cDec.endState, 6, 1);
		atom(cs[1], cDec.endState, 6);
		eps(cs[2], cStart.stopState);
		eps(bStart, bCall);
		call(bCall, cStart, 0, bStart.stopState);
		epsAll(aStart, as[0], as[2], as[4]);
		callAtom(as[0], bStart, as[1], aStart.stopState, 3);
		callAtom(as[2], bStart, as[3], aStart.stopState, 4);
		callAtom(as[4], cStart, as[5], aStart.stopState, 5);
		epsAll(cStart.stopState, as[5], bStart.stopState);
		epsAll(bStart.stopState, as[1], as[3]);
		ATN chainAtn = finish(chb);

		ParserATNSimulator chainSim = noLl1(chainAtn);
		assertTrue(predict(chainSim, 6, 3) == 2 && predict(chainSim, 6, 5) == 2);

		PredictionContext leafCtx = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, as[1].stateNumber);
		PredictionContext dupBottom = new ArrayPredictionContext(
			new PredictionContext[] { leafCtx, leafCtx }, new int[] { cStart.stopState.stateNumber, cs[2].stateNumber });
		PredictionContext deepLinear = new ArrayPredictionContext(
			new PredictionContext[] { dupBottom, dupBottom }, new int[] { cStart.stopState.stateNumber, cs[2].stateNumber });
		for (int i = 0; i < 66; i++) {
			deepLinear = new ArrayPredictionContext(
				new PredictionContext[] { deepLinear, leafCtx }, new int[] { cStart.stopState.stateNumber, as[6].stateNumber });
		}
		chainAtn.statesSnapshot = null;
		ATNConfigSet dagOut = new ATNConfigSet();
		ATNConfigSet semStopOut = new ATNConfigSet();
		ATNConfigSet extOut = new ATNConfigSet();
		chainSim.epsilonClosure().close(cfgs(cfg(cStart.stopState, 1, deepLinear)), dagOut, false, false, new PredictionContextCache(), false);
		chainSim.epsilonClosure().close(cfgs(cfg(cStart.stopState, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false))),
			semStopOut, true, true, new PredictionContextCache(), false);
		chainSim.closure(cfg(cStart.stopState, 1, dupBottom), extOut, null, new HashSet<ATNConfig>(), true, false, new PredictionContextCache(), 2, true);
		assertTrue(dagOut.size() >= 1 && semStopOut.size() >= 1 && extOut.size() >= 1);
	}
}
