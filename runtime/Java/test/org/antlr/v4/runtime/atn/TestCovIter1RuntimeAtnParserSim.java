/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 coverage tests for {@link ParserATNSimulator},
 * {@link ReachComputation}, {@link PredictionMode}, {@link ConflictDetector},
 * {@link ProfilingATNSimulator}, and {@link ParserPredicateSupport}.
 */
public class TestCovIter1RuntimeAtnParserSim {

	private static final class SubCommonTokenStream extends CommonTokenStream {
		SubCommonTokenStream(TokenSource source) {
			super(source);
		}
	}

	private static final class SubParserATNSimulator extends ParserATNSimulator {
		SubParserATNSimulator(ATN atn) {
			super(atn);
		}

		SubParserATNSimulator(Parser parser, ATN atn) {
			super(parser, atn);
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	private static TokenStream subStreamOf(int... types) {
		SubCommonTokenStream cts = new SubCommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	/**
	 * Builds a context-sensitive ATN where decision 0 in {@code t : X A B | X A ;}
	 * is called from {@code s1 : t C ;} and {@code s2 : t D ;}, with FOLLOW transitions
	 * wired on {@code tStop} so full-context LL creates post-edge context transitions.
	 */
	private static ATN buildContextSensitiveFollowAtn(int[] invokingOut) {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState tStart = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1x = new BasicState();
		BasicState a1 = new BasicState();
		BasicState a1b = new BasicState();
		BasicState a2x = new BasicState();
		BasicState a2 = new BasicState();
		BlockEndState decEnd = new BlockEndState();
		RuleStopState tStop = new RuleStopState();
		for (ATNState s : new ATNState[] { tStart, dec, a1x, a1, a1b, a2x, a2, decEnd, tStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		tStart.stopState = tStop;
		dec.endState = decEnd;
		decEnd.startState = dec;
		tStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1x));
		a1x.addTransition(new AtomTransition(a1, 5)); // X
		a1.addTransition(new AtomTransition(a1b, 1)); // A
		a1b.addTransition(new AtomTransition(decEnd, 2)); // B
		dec.addTransition(new EpsilonTransition(a2x));
		a2x.addTransition(new AtomTransition(a2, 5)); // X
		a2.addTransition(new AtomTransition(decEnd, 1)); // A
		decEnd.addTransition(new EpsilonTransition(tStop));
		atn.defineDecisionState(dec);

		RuleStartState s1Start = new RuleStartState();
		BasicState s1Call = new BasicState();
		BasicState s1After = new BasicState();
		RuleStopState s1Stop = new RuleStopState();
		for (ATNState s : new ATNState[] { s1Start, s1Call, s1After, s1Stop }) {
			s.ruleIndex = 1;
			atn.addState(s);
		}
		s1Start.stopState = s1Stop;
		s1Start.addTransition(new EpsilonTransition(s1Call));
		s1Call.addTransition(new RuleTransition(tStart, 0, 0, s1After));
		s1After.addTransition(new AtomTransition(s1Stop, 3)); // C

		RuleStartState s2Start = new RuleStartState();
		BasicState s2Call = new BasicState();
		BasicState s2After = new BasicState();
		RuleStopState s2Stop = new RuleStopState();
		for (ATNState s : new ATNState[] { s2Start, s2Call, s2After, s2Stop }) {
			s.ruleIndex = 2;
			atn.addState(s);
		}
		s2Start.stopState = s2Stop;
		s2Start.addTransition(new EpsilonTransition(s2Call));
		s2Call.addTransition(new RuleTransition(tStart, 0, 0, s2After));
		s2After.addTransition(new AtomTransition(s2Stop, 4)); // D

		tStop.addTransition(new EpsilonTransition(s1After));
		tStop.addTransition(new EpsilonTransition(s2After));

		atn.ruleToStartState = new RuleStartState[] { tStart, s1Start, s2Start };
		atn.ruleToStopState = new RuleStopState[] { tStop, s1Stop, s2Stop };
		atn.clearDFA();
		invokingOut[0] = s1Call.stateNumber;
		invokingOut[1] = s2Call.stateNumber;
		return atn;
	}

	@Test
	public void testParserATNSimulatorFastSllWalkAndEdgeBranches() throws Exception {
		// 1. tryFastSllWithOverflowOrPrec / walkFastSllFromStart / acceptFastSllPredicated / walkFastSllMultiToken (L710-838)
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		DFA dfa = atn.decisionToDFA[0];
		Method tryFastM = ParserATNSimulator.class.getDeclaredMethod(
			"tryFastSllWithOverflowOrPrec", TokenStream.class, int.class, DFA.class, int.class);
		tryFastM.setAccessible(true);

		// s0 == null -> returns 0 (L733-734)
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1), 0, dfa, 1)).intValue());

		// Build controlled multi-token SLL DFA:
		// s0 --1--> mid --2--> mid2 --1--> acc1; s0 --3--> ERROR; mid --EOF--> mid (EOF loop -> L823-827!);
		// s0 --4--> predAcc (predicates != null with parser == null -> L769-770!)
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState mid = new DFAState(dfa, new ATNConfigSet());
		DFAState mid2 = new DFAState(dfa, new ATNConfigSet());
		ATNConfigSet acc1Cfg = new ATNConfigSet();
		acc1Cfg.add(new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState acc1 = new DFAState(dfa, acc1Cfg.clone(true));
		acc1.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		DFAState predAcc = new DFAState(dfa, new ATNConfigSet());
		predAcc.setAcceptState(ParserATNSimulator.acceptInfoForAlt(2));
		predAcc.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(1), 2)
		};

		s0.setTarget(1, mid);
		s0.setTarget(3, ATNSimulator.ERROR);
		s0.setTarget(4, predAcc);
		mid.setTarget(2, mid2);
		mid.setTarget(IntStream.EOF, mid); // EOF self-loop -> sawEof false -> true -> returns 0 (L823-827)!
		mid2.setTarget(1, acc1);
		mid2.setTarget(3, ATNSimulator.ERROR);
		dfa.s0.set(s0);

		// Multi-token 3-step hit on CommonTokenStream (L736, L754, L815, L834-837)
		assertEquals(1, ((Integer) tryFastM.invoke(sim, streamOf(1, 2, 1), 0, dfa, 1)).intValue());
		// Non-CommonTokenStream subclass on multi-token step -> L751-752 returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, subStreamOf(1, 2, 1), 0, dfa, 1)).intValue());
		// ERROR edge from s0 -> L745-746 returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(3), 0, dfa, 3)).intValue());
		// Missing edge from mid2 -> L830-831 returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1, 2, 4), 0, dfa, 1)).intValue());
		// ERROR edge from mid2 -> L830-831 returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1, 2, 3), 0, dfa, 1)).intValue());
		// EOF self-loop on mid -> L823-827 sawEof false then true -> returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1), 0, dfa, 1)).intValue());
		// Predicated accept with parser == null -> acceptFastSllPredicated L769-770 returns 0!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(4), 0, dfa, 4)).intValue());

		// 2. repeatedEof (L1945, L1953, L1958), execDFA EOF cycle (L1667) & execATN EOF cycle (L1926)
		Method repeatedEofM = ParserATNSimulator.class.getDeclaredMethod(
			"repeatedEof", ArrayList.class, ArrayList.class, DFAState.class, ParserRuleContext.class, boolean.class);
		repeatedEofM.setAccessible(true);
		ArrayList<DFAState> states = new ArrayList<DFAState>();
		ArrayList<ParserRuleContext> ctxs = new ArrayList<ParserRuleContext>();
		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState uninterned1 = new DFAState(dfa, cfgA.clone(true));
		DFAState uninterned2 = new DFAState(dfa, cfgA.clone(true));
		uninterned1.stateNumber = -1;
		uninterned2.stateNumber = -1;
		ParserRuleContext ctx1 = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		ParserRuleContext ctx2 = new ParserRuleContext(ParserRuleContext.EMPTY, 0);

		assertFalse((Boolean) repeatedEofM.invoke(null, states, ctxs, uninterned1, ctx1, true));
		assertFalse((Boolean) repeatedEofM.invoke(null, states, ctxs, uninterned2, ctx2, true));
		assertTrue((Boolean) repeatedEofM.invoke(null, states, ctxs, uninterned2, ctx1, true));
		ArrayList<DFAState> statesNoCtx = new ArrayList<DFAState>();
		assertFalse((Boolean) repeatedEofM.invoke(null, statesNoCtx, null, uninterned1, null, false));
		assertTrue((Boolean) repeatedEofM.invoke(null, statesNoCtx, null, uninterned1, null, false));

		// Trigger execDFA repeatedEof -> handleNoViableAlt (L1667): s0 has EOF self-loop
		DFAState eofLoopS0 = new DFAState(dfa, cfgA.clone(true));
		eofLoopS0.setTarget(IntStream.EOF, eofLoopS0);
		dfa.s0.set(eofLoopS0);
		sim.optimize_ll1 = false;
		try {
			sim.execDFA(dfa, streamOf(), 0, new SimulatorState(ParserRuleContext.EMPTY, eofLoopS0, false, null));
			fail("Expected NoViableAltException on EOF cycle in execDFA");
		}
		catch (NoViableAltException expected) {
		}

		// Trigger execATN repeatedEof -> handleNoViableAlt (L1926): ATN with two distinct EOF self-loop states!
		ATN eofCycleAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ecStart = new RuleStartState();
		BasicBlockStartState ecDec = new BasicBlockStartState();
		BasicState ecLoop1 = new BasicState();
		BasicState ecLoop2 = new BasicState();
		BlockEndState ecEnd = new BlockEndState();
		RuleStopState ecStop = new RuleStopState();
		for (ATNState st : new ATNState[] { ecStart, ecDec, ecLoop1, ecLoop2, ecEnd, ecStop }) {
			st.ruleIndex = 0;
			eofCycleAtn.addState(st);
		}
		ecStart.stopState = ecStop;
		ecDec.endState = ecEnd;
		ecEnd.startState = ecDec;
		ecStart.addTransition(new EpsilonTransition(ecDec));
		ecDec.addTransition(new EpsilonTransition(ecLoop1));
		ecLoop1.addTransition(new AtomTransition(ecLoop1, IntStream.EOF));
		ecDec.addTransition(new EpsilonTransition(ecLoop2));
		ecLoop2.addTransition(new AtomTransition(ecLoop2, IntStream.EOF));
		ecEnd.addTransition(new EpsilonTransition(ecStop));
		eofCycleAtn.defineDecisionState(ecDec);
		eofCycleAtn.ruleToStartState = new RuleStartState[] { ecStart };
		eofCycleAtn.ruleToStopState = new RuleStopState[] { ecStop };
		eofCycleAtn.clearDFA();
		ParserATNSimulator ecSim = new ParserATNSimulator(eofCycleAtn);
		ecSim.optimize_ll1 = false;
		try {
			ecSim.adaptivePredict(streamOf(), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on EOF cycle in execATN");
		}
		catch (NoViableAltException expected) {
		}

		// 3. Miscellaneous ParserATNSimulator edge branches
		ATNConfig dummyCfg = new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL);
		assertNull(sim.getEpsilonTarget(dummyCfg, new WildcardTransition(atn.states.get(1)), false, false, new PredictionContextCache(), false));
		assertNotNull(sim.getReachableTarget(dummyCfg, new SetTransition(atn.states.get(1), IntervalSet.of(1, 2)), 1));
		assertEquals(500, ParserATNSimulator.acceptInfoForAlt(500).getPrediction());
		assertEquals(0, ParserATNSimulator.acceptInfoForAlt(0).getPrediction());
		assertEquals("<rule -1>", sim.getRuleName(-1));
		sim.addDFAEdge(null, 1, s0);
		SimulatorState dummySimState = new SimulatorState(ParserRuleContext.EMPTY, acc1, false, null);
		sim.reportAttemptingFullContext(dfa, new BitSet(), dummySimState, 0, 0);
		sim.reportContextSensitivity(dfa, 1, dummySimState, 0, 0);
		sim.reportAmbiguity(dfa, acc1, 0, 0, true, new BitSet(), acc1.configs);
		ATN ambigAtn = ATNTestHelpers.buildParserAmbiguousAA();
		ParserATNSimulator ambigSim = new ParserATNSimulator(ambigAtn);
		ambigSim.treat_sllk1_conflict_as_ambiguity = true;
		ambigSim.optimize_ll1 = false;
		assertEquals(1, ambigSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void testParserSimFullContextGlobalDfaAndComputeReachContextPop() {
		int[] inv = new int[2];
		ATN atn = buildContextSensitiveFollowAtn(inv);
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		sim.enable_global_context_dfa = true;
		sim.force_global_context = true;
		sim.optimize_ll1 = false;
		DFA dfa = atn.decisionToDFA[0];
		ParserRuleContext ctxS1 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
		ParserRuleContext ctxS2 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[1]);

		// 1. Cold full-context LL with enable_global_context_dfa=true builds s0full -> s1(ctxSymbol A) -> ctx(s1After) -> to
		assertEquals(2, sim.adaptivePredict(streamOf(5, 1, 3), 0, ctxS1));
		// 2. Second call with ctxS2 on [X, A, D] hits execDFA contextSymbolAfterEdge failover to execATN -> computeReachSet (L1595)!
		assertEquals(2, sim.adaptivePredict(streamOf(5, 1, 4), 0, ctxS2));
		// 3. Call with EMPTY context on [X, A, B] hits remainingGlobalContext.isEmpty() in computeTargetState (L2408-2409)
		assertEquals(1, sim.adaptivePredict(streamOf(5, 1, 2), 0, ParserRuleContext.EMPTY));

		// 4. Directly exercise computeReachSet stepping through an existing context edge (L2136-2139)
		DFAState s0full = dfa.s0full.get();
		assertNotNull(s0full);
		DFAState s1 = s0full.getTarget(5);
		assertNotNull(s1);
		assertTrue(s1.isContextSymbol(1));
		SimulatorState prevAtS1 = new SimulatorState(ctxS1, s1, true, ctxS1);
		SimulatorState reached = sim.computeReachSet(dfa, prevAtS1, 1, new PredictionContextCache());
		assertNotNull(reached);

		// 5. ProfilingATNSimulator on global-context LL hits LL_DFATransitions++ (L322-323), LL_MinLook/LL_MaxLook (L176-177)!
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'", "'D'", "'X'" },
			new String[] { null, "A", "B", "C", "D", "X" });
		List<String> rules = Arrays.asList("t", "s1", "s2");
		CommonTokenStream pCts = streamOf(5, 1, 3);
		ParserInterpreter parser = new ParserInterpreter("ProfTest", vocab, rules, atn, pCts);
		ProfilingATNSimulator prof = new ProfilingATNSimulator(parser);
		prof.enable_global_context_dfa = true;
		prof.force_global_context = true;
		prof.optimize_ll1 = false;
		parser.setInterpreter(prof);
		assertEquals(2, prof.adaptivePredict(streamOf(5, 1, 3), 0, ctxS1));
		assertEquals(2, prof.adaptivePredict(streamOf(5, 1, 3), 0, ctxS1));
		assertTrue(prof.getDecisionInfo()[0].LL_DFATransitions > 0);
	}

	@Test
	public void testReachComputationReentrancyNoViableAndPredicateFailure() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAorB();
		SubParserATNSimulator subSim = new SubParserATNSimulator(atn);
		assertTrue(ReachComputation.needsContextSensitivityReport(subSim));

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ReachComputation rc = sim.reachComputation();
		DFA dfa = atn.decisionToDFA[0];
		Field inUseF = ReachComputation.class.getDeclaredField("llBuffersInUse");
		inUseF.setAccessible(true);
		inUseF.setBoolean(rc, true);
		try {
			int alt = rc.execTransientFullContextLL(dfa, streamOf(1), 0, ParserRuleContext.EMPTY, false);
			assertEquals(1, alt);
		}
		finally {
			inUseF.setBoolean(rc, false);
		}

		ATN optAtn = ATNTestHelpers.buildParserOptionalAthenB();
		ParserATNSimulator optSim = new ParserATNSimulator(optAtn);
		try {
			optSim.reachComputation().execTransientFullContextLL(
				optAtn.decisionToDFA[0], streamOf(99), 0, ParserRuleContext.EMPTY, false);
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException expected) {
		}

		// 3. Build clean 2-predicate ambiguous ATN: dec -eps-> a1 -pred0-> p1Gate -A-> end | dec -eps-> a2 -pred1-> p2Gate -A-> end
		ATN predAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState pStart = new RuleStartState();
		BasicBlockStartState pDec = new BasicBlockStartState();
		BasicState a1Start = new BasicState();
		BasicState p1Gate = new BasicState();
		BasicState a2Start = new BasicState();
		BasicState p2Gate = new BasicState();
		BlockEndState pEnd = new BlockEndState();
		RuleStopState pStop = new RuleStopState();
		for (ATNState st : new ATNState[] { pStart, pDec, a1Start, p1Gate, a2Start, p2Gate, pEnd, pStop }) {
			st.ruleIndex = 0;
			predAtn.addState(st);
		}
		pStart.stopState = pStop;
		pDec.endState = pEnd;
		pEnd.startState = pDec;
		pStart.addTransition(new EpsilonTransition(pDec));
		pDec.addTransition(new EpsilonTransition(a1Start));
		a1Start.addTransition(new PredicateTransition(p1Gate, 0, 0, false));
		p1Gate.addTransition(new AtomTransition(pEnd, 1));
		pDec.addTransition(new EpsilonTransition(a2Start));
		a2Start.addTransition(new PredicateTransition(p2Gate, 0, 1, false));
		p2Gate.addTransition(new AtomTransition(pEnd, 1));
		pEnd.addTransition(new EpsilonTransition(pStop));
		predAtn.defineDecisionState(pDec);
		predAtn.ruleToStartState = new RuleStartState[] { pStart };
		predAtn.ruleToStopState = new RuleStopState[] { pStop };
		predAtn.clearDFA();

		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'A'", "'B'" }, new String[] { null, "A", "B" });
		ParserInterpreter predParser = new ParserInterpreter("PredTest", vocab, Collections.singletonList("s"), predAtn, streamOf(1)) {
			@Override
			public boolean sempred(org.antlr.v4.runtime.RuleContext _localctx, int ruleIndex, int predIndex) {
				return false;
			}
		};
		ParserATNSimulator predSim = predParser.getInterpreter();
		predSim.reportAmbiguities = false;
		try {
			predSim.reachComputation().execTransientFullContextLL(
				predAtn.decisionToDFA[0], streamOf(1), 0, ParserRuleContext.EMPTY, false);
			fail("Expected NoViableAltException when all predicates return false");
		}
		catch (NoViableAltException expected) {
		}

		// 4. matchDirectTransition edge branches (L452 Wildcard OOB, L454 NotSet)
		Method matchDirectM = ReachComputation.class.getDeclaredMethod("matchDirectTransition", Transition.class, int.class, int.class);
		matchDirectM.setAccessible(true);
		ATNState target = atn.states.get(1);
		assertNull(matchDirectM.invoke(null, new WildcardTransition(target), -1, 5));
		assertNull(matchDirectM.invoke(null, new WildcardTransition(target), 99, 5));
		assertNotNull(matchDirectM.invoke(null, new WildcardTransition(target), 2, 5));
		assertNull(matchDirectM.invoke(null, new NotSetTransition(target, IntervalSet.of(1)), 1, 5));
		assertNotNull(matchDirectM.invoke(null, new NotSetTransition(target, IntervalSet.of(1)), 2, 5));

		// 5. ParserPredicateSupport.evalWithMemo with SemanticContext.NONE (L173-174) & getPredicatePredictions (L257)
		assertTrue(ParserPredicateSupport.evalWithMemo(predParser, SemanticContext.NONE, ParserRuleContext.EMPTY, null));
		SemanticContext[] altToPred = new SemanticContext[] { null, SemanticContext.NONE, new SemanticContext.Predicate(0, 0, false) };
		assertNotNull(ParserPredicateSupport.getPredicatePredictions(null, altToPred));
		BitSet onlyAlt2 = new BitSet();
		onlyAlt2.set(2);
		assertNotNull(ParserPredicateSupport.getPredicatePredictions(onlyAlt2, altToPred));
	}

	@Test
	public void testPredictionModeAndConflictDetectorEdgePaths() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = atn.states.get(0);
		ATNState s1 = atn.states.get(1);
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20);

		// 1. PredictionMode.AltAndContextConfigEqualityComparator (L115, L117)
		ATNConfig cfg1 = new ATNConfig(s0, 1, c1);
		ATNConfig cfg2 = new ATNConfig(s0, 1, c2);
		Class<?> cmpCls = Class.forName("org.antlr.v4.runtime.atn.PredictionMode$AltAndContextConfigEqualityComparator");
		Field instF = cmpCls.getDeclaredField("INSTANCE");
		instF.setAccessible(true);
		Object cmp = instF.get(null);
		Method eqM = cmpCls.getDeclaredMethod("equals", ATNConfig.class, ATNConfig.class);
		eqM.setAccessible(true);
		assertFalse((Boolean) eqM.invoke(cmp, null, cfg1));
		assertFalse((Boolean) eqM.invoke(cmp, cfg1, null));
		assertFalse((Boolean) eqM.invoke(cmp, cfg1, cfg2));

		// 2. PredictionMode.getUniqueAlt(Collection<BitSet>) L513-526 & getSingleViableAlt L707-708
		BitSet emptyBs = new BitSet();
		BitSet bs1 = new BitSet(); bs1.set(1);
		BitSet bs2 = new BitSet(); bs2.set(2);
		assertEquals(ATN.INVALID_ALT_NUMBER, PredictionMode.getUniqueAlt(Collections.singletonList(emptyBs)));
		assertEquals(1, PredictionMode.getUniqueAlt(Arrays.asList(emptyBs, bs1)));
		assertEquals(ATN.INVALID_ALT_NUMBER, PredictionMode.getUniqueAlt(Arrays.asList(bs1, bs2)));
		try {
			PredictionMode.getSingleViableAlt(Collections.singletonList(emptyBs));
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
		}

		// 3. PredictionMode.hasStateAssociatedWithOneAlt & hasSLLConflictTerminatingPrediction (L228, L646, L681)
		ATNConfigSet emptySet = new ATNConfigSet();
		ATNConfigSet multiAltsSameState = new ATNConfigSet();
		multiAltsSameState.add(new ATNConfig(s0, 1, c1));
		multiAltsSameState.add(new ATNConfig(s0, 2, c1));
		multiAltsSameState.add(new ATNConfig(s0, 3, c1));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(multiAltsSameState));
		ATNConfigSet largeMulti = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			ATNState st = new BasicState();
			st.stateNumber = 100 + i;
			largeMulti.add(new ATNConfig(st, 1, c1));
			largeMulti.add(new ATNConfig(st, 2, c1));
			largeMulti.add(new ATNConfig(st, 3, c1));
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(largeMulti));

		ATNConfigSet semSet = new ATNConfigSet();
		semSet.add(ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 0, false)));
		semSet.add(new ATNConfig(s0, 2, c1));
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, semSet));

		// 4. ConflictDetector edge paths (L171, L180-181, L342, L376, L413-414, L427):
		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache pcc = new PredictionContextCache();
		// Empty set -> stateCount == 0 (L180-181)
		assertNull(cd.detect(emptySet, pcc, true));
		// Single-alt set -> firstOtherIdx < 0 (L180-181)
		ATNConfigSet singleAlt = new ATNConfigSet();
		singleAlt.add(new ATNConfig(s0, 1, c1));
		singleAlt.add(new ATNConfig(s1, 1, c2));
		assertNull(cd.detect(singleAlt, pcc, true));

		// minCtx == EMPTY_LOCAL subsuming same-hash unequal otherCtx (L342)
		PredictionContext sameAsLocalHash = new SingletonPredictionContext(
			PredictionContext.EMPTY_FULL, 51, PredictionContext.EMPTY_LOCAL.hashCode());
		ATNConfigSet sameHashDiffCtx = new ATNConfigSet();
		sameHashDiffCtx.add(new ATNConfig(s0, 1, PredictionContext.EMPTY_LOCAL));
		sameHashDiffCtx.add(new ATNConfig(s0, 2, sameAsLocalHash));
		ConflictInfo ciHash = cd.detect(sameHashDiffCtx, pcc, true);
		assertNotNull(ciHash);
		assertFalse(ciHash.isExact());

		// Multi-state with overflowAlt (alt >= 64) + multi-context join on non-min alt + stateKey slot collision (L376, L413-414, L427)!
		ATNConfigSet overflowCollide = new ATNConfigSet();
		// Add 6 distinct states so mask is 15 -> stateKeys collide in open-addressed keys[] table (L413-414!)
		for (int i = 0; i < 12; i++) {
			ATNState st = new BasicState();
			st.stateNumber = i * 16; // probe collisions
			overflowCollide.add(new ATNConfig(st, 1, c1));
			overflowCollide.add(new ATNConfig(st, 1, c2)); // same state/minAlt, different context (L171!)
			overflowCollide.add(new ATNConfig(st, 70, c1)); // alt >= 64 -> overflowAlt=true!
			overflowCollide.add(new ATNConfig(st, 70, c2)); // same state/non-min alt, different context (L427!)
		}
		ConflictInfo ciOver = cd.detect(overflowCollide, pcc, true);
		assertNotNull(ciOver);
		assertTrue(ciOver.getConflictedAlts().get(70));
	}
}
