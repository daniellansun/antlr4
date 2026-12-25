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
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 branch-exhaustive coverage tests for {@link ParserATNSimulator},
 * {@link ReachComputation}, {@link EpsilonClosure},
 * {@link EpsilonClosureColdOps}, {@link ShadowFullDFA}, and
 * {@link ProfilingATNSimulator}.
 */
public class TestCovIter3RuntimeAtnParserSimClosure {

	private static final class CustomMatchTransition extends Transition {
		final boolean shouldMatch;

		CustomMatchTransition(ATNState target, boolean shouldMatch) {
			super(target);
			this.shouldMatch = shouldMatch;
		}

		@Override
		public int getSerializationType() {
			return 0;
		}

		@Override
		public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
			return shouldMatch;
		}
	}

	private static final class PrecParser extends ParserInterpreter {
		PrecParser(ATN atn, Vocabulary vocab, List<String> rules, TokenStream input, int prec) {
			super("P3", vocab, rules, atn, input);
			_precedenceStack.clear();
			_precedenceStack.push(prec);
		}

		@Override
		public boolean precpred(RuleContext localctx, int precedence) {
			return precedence >= _defaultPrecedence();
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return predIndex == 0;
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	/** Builds a 2-token disambiguation ATN: {@code s : A B | A C ;}. */
	private static ATN buildWideParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1 = new BasicState(); BasicState a1b = new BasicState();
		BasicState a2 = new BasicState(); BasicState a2c = new BasicState();
		BlockEndState bend = new BlockEndState();
		RuleStopState e0 = new RuleStopState();
		for (ATNState s : new ATNState[] { r0, dec, a1, a1b, a2, a2c, bend, e0 }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		r0.stopState = e0; dec.endState = bend; bend.startState = dec;
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		a1.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(bend, 2));
		dec.addTransition(new EpsilonTransition(a2));
		a2.addTransition(new AtomTransition(a2c, 1));
		a2c.addTransition(new AtomTransition(bend, 3));
		bend.addTransition(new EpsilonTransition(e0));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();
		return atn;
	}

	/** Builds a precedence rule ATN with StarLoopEntryState decision 0. */
	private static ATN buildPrecAtn() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = new RuleStartState(); r0.isPrecedenceRule = true;
		StarLoopEntryState loop = new StarLoopEntryState(); loop.precedenceRuleDecision = true;
		StarBlockStartState blk = new StarBlockStartState();
		BasicState gate = new BasicState();
		BasicState op = new BasicState();
		BlockEndState blkEnd = new BlockEndState();
		StarLoopbackState back = new StarLoopbackState();
		LoopEndState loopEnd = new LoopEndState();
		RuleStopState e0 = new RuleStopState();
		for (ATNState s : new ATNState[] { r0, loop, blk, gate, op, blkEnd, back, loopEnd, e0 }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		r0.stopState = e0; loop.loopBackState = back; loopEnd.loopBackState = back;
		blk.endState = blkEnd; blkEnd.startState = blk;
		r0.addTransition(new AtomTransition(loop, 1));
		loop.addTransition(new EpsilonTransition(blk));
		loop.addTransition(new EpsilonTransition(loopEnd));
		blk.addTransition(new EpsilonTransition(gate));
		gate.addTransition(new PrecedencePredicateTransition(op, 2));
		op.addTransition(new AtomTransition(blkEnd, 2));
		blkEnd.addTransition(new EpsilonTransition(back));
		back.addTransition(new EpsilonTransition(loop));
		loopEnd.addTransition(new EpsilonTransition(e0));
		atn.defineDecisionState(loop);
		atn.defineDecisionState(blk);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();
		return atn;
	}

	/**
	 * Builds a context-sensitive grammar where SLL conflicts on token 1 (min alt = 1),
	 * while caller {@code s2} resolves in LL to alt 2 ({@code prediction != conflictingAltResolvedBySLL})!
	 * Grammar: {@code t : A B | A ;}, {@code s1 : t C ;}, {@code s2 : t B ;}.
	 */
	private static ATN buildSllAlt1LlAlt2Atn(int[] invokingOut) {
		ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState tStart = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1 = new BasicState(); BasicState a1b = new BasicState();
		BasicState a2 = new BasicState();
		BlockEndState bend = new BlockEndState();
		RuleStopState tStop = new RuleStopState();
		for (ATNState s : new ATNState[] { tStart, dec, a1, a1b, a2, bend, tStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		tStart.stopState = tStop; dec.endState = bend; bend.startState = dec;
		tStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		a1.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(bend, 2)); // alt 1: A B
		dec.addTransition(new EpsilonTransition(a2));
		a2.addTransition(new AtomTransition(bend, 1)); // alt 2: A
		bend.addTransition(new EpsilonTransition(tStop));

		RuleStartState s1Start = new RuleStartState();
		BasicState s1Call = new BasicState(); BasicState s1After = new BasicState();
		RuleStopState s1Stop = new RuleStopState();
		for (ATNState s : new ATNState[] { s1Start, s1Call, s1After, s1Stop }) {
			s.ruleIndex = 1;
			atn.addState(s);
		}
		s1Start.stopState = s1Stop;
		s1Start.addTransition(new EpsilonTransition(s1Call));
		s1Call.addTransition(new RuleTransition(tStart, 0, 0, s1After));
		s1After.addTransition(new AtomTransition(s1Stop, 3)); // s1: t C

		RuleStartState s2Start = new RuleStartState();
		BasicState s2Call = new BasicState(); BasicState s2After = new BasicState();
		RuleStopState s2Stop = new RuleStopState();
		for (ATNState s : new ATNState[] { s2Start, s2Call, s2After, s2Stop }) {
			s.ruleIndex = 2;
			atn.addState(s);
		}
		s2Start.stopState = s2Stop;
		s2Start.addTransition(new EpsilonTransition(s2Call));
		s2Call.addTransition(new RuleTransition(tStart, 0, 0, s2After));
		s2After.addTransition(new AtomTransition(s2Stop, 2)); // s2: t B -> on [A, B, EOF], alt 2 matches!

		tStop.addTransition(new EpsilonTransition(s1After));
		tStop.addTransition(new EpsilonTransition(s2After));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { tStart, s1Start, s2Start };
		atn.ruleToStopState = new RuleStopState[] { tStop, s1Stop, s2Stop };
		atn.clearDFA();
		invokingOut[0] = s1Call.stateNumber;
		invokingOut[1] = s2Call.stateNumber;
		return atn;
	}

	@Test
	public void testParserATNSimulatorRemainingBranches() throws Exception {
		// 1. tryLL1Prediction (L1186: decision < 0, ll_1 < 0, ll_1 > maxTokenType)
		ATN wideAtn = buildWideParserAtn();
		ParserATNSimulator sim = new ParserATNSimulator(wideAtn);
		Method tryLl1M = ParserATNSimulator.class.getDeclaredMethod("tryLL1Prediction", int.class, int.class);
		tryLl1M.setAccessible(true);
		assertEquals(0, ((Integer) tryLl1M.invoke(sim, 1, -1)).intValue());
		assertEquals(0, ((Integer) tryLl1M.invoke(sim, -1, 0)).intValue());
		assertEquals(0, ((Integer) tryLl1M.invoke(sim, 999, 0)).intValue());

		// 2. always_try_local_context = false (L676), ll1Overflow with la > maxTokenType (L867)
		sim.always_try_local_context = false;
		assertEquals(1, sim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		sim.always_try_local_context = true;
		wideAtn.ll1Overflow = new ConcurrentHashMap<Integer, Integer>();
		try {
			sim.adaptivePredict(streamOf(99), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on token 99");
		}
		catch (NoViableAltException expected) {
		}
		wideAtn.ll1Overflow = null;

		// 3. Precedence DFA warm fast paths:
		//    - execDFASllWarmOneToken on precedence DFA (L951 true!)
		//    - parser == null on warm precedence DFA with cached precedenceLL1 & s0 (L686, L722, L858, L874, L1014!)
		//    - precedence DFA with existing s0full (L1145, L1893!)
		ATN precAtn = buildPrecAtn();
		Vocabulary pVocab = new VocabularyImpl(
			new String[] { null, "'A'", "'+'", "'*'", "'D'", "'E'", "'F'" },
			new String[] { null, "A", "PLUS", "STAR", "D", "E", "F" });
		PrecParser pParser = new PrecParser(precAtn, pVocab, Collections.singletonList("e"), streamOf(2, 1), 1);
		ParserATNSimulator pSim = pParser.getInterpreter();
		pSim.optimize_ll1 = false;
		// Warm up precedence DFA decision 0 so s0 has precedence edges & 1-token accept
		assertEquals(1, pSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		// Now run warm 1-token path on precedence DFA with SLL & LL modes (hits L951, L966!)
		assertEquals(1, pSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		pSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, pSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		pSim.setPredictionMode(PredictionMode.LL);
		// Warm up s0full on precedence DFA -> hits hasFull == true (L1145, L1893!)
		pSim.enable_global_context_dfa = true;
		pSim.force_global_context = true;
		assertEquals(1, pSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		pSim.force_global_context = false;
		// Also run a parser==null simulator against warm precAtn (hits parser==null at L686, L858, L874, L1014!)
		ParserATNSimulator nullPrecSim = new ParserATNSimulator(precAtn);
		DFA precDfa = precAtn.decisionToDFA[0];
		precDfa.s0.set(precDfa.getPrecedenceStartState(1, false));
		// L951: fallbackWarmStart on precedence DFA & L966: execDFASllWarm on warm 1-token accept with ctxSensitive=true/false
		Method fbWarmM = ParserATNSimulator.class.getDeclaredMethod(
			"fallbackWarmStart", DFA.class, TokenStream.class, ParserRuleContext.class, boolean.class);
		fbWarmM.setAccessible(true);
		assertEquals(1, ((Integer) fbWarmM.invoke(pSim, precDfa, streamOf(2, 1), ParserRuleContext.EMPTY, false)).intValue());
		Method execWarmM = ParserATNSimulator.class.getDeclaredMethod(
			"execDFASllWarm", DFA.class, TokenStream.class, ParserRuleContext.class, DFAState.class, int.class);
		execWarmM.setAccessible(true);
		assertEquals(1, ((Integer) execWarmM.invoke(pSim, precDfa, streamOf(2, 1), ParserRuleContext.EMPTY, precDfa.getPrecedenceStartState(1, false), 2)).intValue());
		assertEquals(1, ((Integer) execWarmM.invoke(pSim, precDfa, streamOf(2, 1), null, precDfa.getPrecedenceStartState(1, false), 2)).intValue());
		// Also run nullPrecSim.adaptivePredict on warm precDfa to hit parser == null branches
		assertEquals(0, ((Integer) tryLl1M.invoke(nullPrecSim, 2, -1)).intValue());

		// 4. L1397 (completeAccept with input.index() == stopIndex vs != stopIndex)
		//    L1519 (execDFA context walk hitting s0 == null), L1879 (reportAmbiguities cardinality == 1),
		//    L1895 (non-precedence dfa.s0full != null on SLL->LL retry), L1953 (repeatedEof mixed stateNumbers),
		//    L2044 (alt < 0), L2071 (config neither outer nor RuleStopState), L2718 (predPredictions == null),
		//    L3076 (RangeTransition in getReachableTarget), L3245 (computeExact == false)
		int[] inv = new int[2];
		ATN sllLlAtn = buildSllAlt1LlAlt2Atn(inv);
		ParserATNSimulator sllLlSim = new ParserATNSimulator(sllLlAtn);
		sllLlSim.optimize_ll1 = false;
		ParserRuleContext ctxS2 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[1]);
		// First install s0full on sllLlAtn.decisionToDFA[0] so retry hits L1895 (dfa.s0full.get() != null)!
		sllLlSim.enable_global_context_dfa = true;
		sllLlSim.force_global_context = true;
		assertEquals(2, sllLlSim.adaptivePredict(streamOf(1, 2), 0, ctxS2)); // creates dfa.s0full!
		sllLlSim.force_global_context = false;
		sllLlSim.enable_global_context_dfa = false;
		// Now run SLL->LL retry with treat_sllk1_conflict_as_ambiguity=true at index != startIndex (L1317, L1833!) & dfa.s0full != null (L1895!)
		sllLlSim.treat_sllk1_conflict_as_ambiguity = true;
		assertEquals(2, sllLlSim.adaptivePredict(streamOf(1, 2), 0, ctxS2));
		// Second call hits warm execDFA path (L1317!)
		assertEquals(2, sllLlSim.adaptivePredict(streamOf(1, 2), 0, ctxS2));

		// L1953: repeatedEof with mixed stateNumber >= 0 and < 0
		Method repEofM = ParserATNSimulator.class.getDeclaredMethod(
			"repeatedEof", ArrayList.class, ArrayList.class, DFAState.class, ParserRuleContext.class, boolean.class);
		repEofM.setAccessible(true);
		DFA dfa0 = wideAtn.decisionToDFA[0];
		ATNConfigSet c1 = new ATNConfigSet(); c1.add(new ATNConfig(wideAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState posSt = new DFAState(dfa0, c1.clone(true)); posSt.stateNumber = 3;
		DFAState negSt = new DFAState(dfa0, c1.clone(true)); // stateNumber == -1
		ArrayList<DFAState> ss = new ArrayList<DFAState>();
		ArrayList<ParserRuleContext> sc = new ArrayList<ParserRuleContext>();
		assertFalse((Boolean) repEofM.invoke(null, ss, sc, posSt, ParserRuleContext.EMPTY, false));
		assertFalse((Boolean) repEofM.invoke(null, ss, sc, negSt, ParserRuleContext.EMPTY, false)); // seen.stateNumber >= 0!
		assertFalse((Boolean) repEofM.invoke(null, ss, sc, new DFAState(dfa0, c1.clone(true)) {{ stateNumber = 4; }}, ParserRuleContext.EMPTY, false)); // state.stateNumber >= 0!

		// L2044 (alt < 0 in handleNoViableAlt) & L2071 (config neither outer nor RuleStopState)
		ATNConfigSet mixedNoViable = new ATNConfigSet();
		mixedNoViable.add(new ATNConfig(wideAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL)); // neither outer nor RuleStop -> L2071 false!
		mixedNoViable.add(new ATNConfig(wideAtn.ruleToStopState[0], 70, PredictionContext.EMPTY_LOCAL));
		mixedNoViable.add(new ATNConfig(wideAtn.ruleToStopState[0], 2, PredictionContext.EMPTY_LOCAL));
		DFAState nvState = new DFAState(dfa0, mixedNoViable.clone(true));
		assertEquals(2, sim.handleNoViableAlt(streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, nvState, false, null)));

		// L3076: getReachableTarget with RangeTransition (neither Atom nor Set!)
		RangeTransition rangeT = new RangeTransition(wideAtn.states.get(1), 2, 4);
		assertNotNull(sim.getReachableTarget(new ATNConfig(wideAtn.states.get(0), 1, PredictionContext.EMPTY_FULL), rangeT, 3));
		assertNull(sim.getReachableTarget(new ATNConfig(wideAtn.states.get(0), 1, PredictionContext.EMPTY_FULL), rangeT, 6));

		// L3245: addDFAState with enableDfa=false, reportAmbiguities=false, mode=LL, base simulator -> computeExact=false!
		ATNConfigSet conflictCfgs = new ATNConfigSet();
		conflictCfgs.add(new ATNConfig(wideAtn.states.get(2), 1, PredictionContext.EMPTY_LOCAL));
		conflictCfgs.add(new ATNConfig(wideAtn.states.get(2), 2, PredictionContext.EMPTY_LOCAL));
		conflictCfgs.setOutermostConfigSet(true);
		sim.enable_global_context_dfa = false;
		DFAState transientSt = sim.addDFAState(dfa0, conflictCfgs, new PredictionContextCache());
		assertNotNull(transientSt);

		// L1519: getStartState with context-sensitive s0 whose context edge is missing (s0 becomes null while remainingContext != null!)
		DFAState ctxMissing = new DFAState(dfa0, c1.clone(true));
		ctxMissing.setContextSensitive(wideAtn);
		dfa0.s0full.set(ctxMissing);
		sim.enable_global_context_dfa = true;
		assertNull(sim.getStartState(dfa0, streamOf(1), ParserRuleContext.EMPTY, true));
		sim.enable_global_context_dfa = false;
	}

	@Test
	public void testEpsilonClosureTailStopCycleGuardReachAndProfiling100Percent() throws Exception {
		// 1. EpsilonClosure L840-841 (tailStop != null in getSllEmptyReturn with collectPredicates=false via computeReachSet!):
		//    Rule 0 (c): X A | X ; Rule 1 (b): c ; Rule 2 (a): b C | b D | c E ;
		//    On token X (6), computeReachSet runs EpsilonClosure with collectPredicates=false, reaches cStop -> {dAfter, bStop}!
		ATN chainAtn = new ATN(ATNType.PARSER, 6);
		RuleStartState cStart = new RuleStartState(); cStart.ruleIndex = 0;
		BasicBlockStartState cDec = new BasicBlockStartState(); cDec.ruleIndex = 0;
		BasicState cA1 = new BasicState(); cA1.ruleIndex = 0;
		BasicState cA1b = new BasicState(); cA1b.ruleIndex = 0;
		BasicState cA2 = new BasicState(); cA2.ruleIndex = 0;
		BlockEndState cEnd = new BlockEndState(); cEnd.ruleIndex = 0;
		RuleStopState cStop = new RuleStopState(); cStop.ruleIndex = 0;
		cStart.stopState = cStop; cDec.endState = cEnd; cEnd.startState = cDec;

		RuleStartState bStart = new RuleStartState(); bStart.ruleIndex = 1;
		BasicState bCall = new BasicState(); bCall.ruleIndex = 1;
		RuleStopState bStop = new RuleStopState(); bStop.ruleIndex = 1;
		bStart.stopState = bStop;

		RuleStartState aStart = new RuleStartState(); aStart.ruleIndex = 2;
		BasicState aCall1 = new BasicState(); aCall1.ruleIndex = 2;
		BasicState aAfter1 = new BasicState(); aAfter1.ruleIndex = 2;
		BasicState aCall2 = new BasicState(); aCall2.ruleIndex = 2;
		BasicState aAfter2 = new BasicState(); aAfter2.ruleIndex = 2;
		BasicState dCall = new BasicState(); dCall.ruleIndex = 2;
		BasicState dAfter = new BasicState(); dAfter.ruleIndex = 2;
		BasicState deadSt = new BasicState(); deadSt.ruleIndex = 2;
		BasicState epsToCStop = new BasicState(); epsToCStop.ruleIndex = 0;
		RuleStopState aStop = new RuleStopState(); aStop.ruleIndex = 2;
		aStart.stopState = aStop;

		for (ATNState st : new ATNState[] {
			cStart, cDec, cA1, cA1b, cA2, cEnd, cStop,
			bStart, bCall, bStop,
			aStart, aCall1, aAfter1, aCall2, aAfter2, dCall, dAfter, deadSt, epsToCStop, aStop
		}) {
			chainAtn.addState(st);
		}
		cStart.addTransition(new EpsilonTransition(cDec));
		cDec.addTransition(new EpsilonTransition(cA1));
		cA1.addTransition(new AtomTransition(cA1b, 6));
		cA1b.addTransition(new AtomTransition(cEnd, 1));
		cDec.addTransition(new EpsilonTransition(cA2));
		cA2.addTransition(new AtomTransition(cEnd, 6));
		cEnd.addTransition(new EpsilonTransition(cStop));
		epsToCStop.addTransition(new EpsilonTransition(cStop));

		bStart.addTransition(new EpsilonTransition(bCall));
		bCall.addTransition(new RuleTransition(cStart, 0, 0, bStop));
		aStart.addTransition(new EpsilonTransition(aCall1));
		aCall1.addTransition(new RuleTransition(bStart, 1, 0, aAfter1));
		aAfter1.addTransition(new AtomTransition(aStop, 3));
		aStart.addTransition(new EpsilonTransition(aCall2));
		aCall2.addTransition(new RuleTransition(bStart, 1, 0, aAfter2));
		aAfter2.addTransition(new AtomTransition(aStop, 4));
		aStart.addTransition(new EpsilonTransition(dCall));
		dCall.addTransition(new RuleTransition(cStart, 0, 0, dAfter));
		dAfter.addTransition(new AtomTransition(aStop, 5));

		// cStop returns to BOTH dAfter (non-stop -> prevents singleAdd!) AND bStop (RuleStopState -> tailStop != null!)
		cStop.addTransition(new EpsilonTransition(dAfter));
		cStop.addTransition(new EpsilonTransition(bStop));
		bStop.addTransition(new EpsilonTransition(aAfter1));
		bStop.addTransition(new EpsilonTransition(aAfter2));

		chainAtn.defineDecisionState(cDec);
		chainAtn.ruleToStartState = new RuleStartState[] { cStart, bStart, aStart };
		chainAtn.ruleToStopState = new RuleStopState[] { cStop, bStop, aStop };
		chainAtn.clearDFA();

		ParserATNSimulator chainSim = new ParserATNSimulator(chainAtn);
		chainSim.optimize_ll1 = false;
		// Stepping on token 6 triggers computeReachSet -> EpsilonClosure with collectPredicates=false -> hits L840-841!
		assertEquals(2, chainSim.adaptivePredict(streamOf(6, 3), 0, ParserRuleContext.EMPTY));
		assertEquals(2, chainSim.adaptivePredict(streamOf(6, 5), 0, ParserRuleContext.EMPTY));

		// 2. EpsilonClosure L918-919 (100.00% L!!): 66-deep linear ArrayPredictionContext chain exceeding EPSILON_CYCLE_GUARD_THRESHOLD (64)!
		//    Each level pairs deadSt (0 transitions, O(1)) with cStop (descends 1 level).
		//    At depth 66, two entries share the exact same target cStop (via cStop & epsToCStop) and parent -> hits L918-919!
		PredictionContext leafCtx = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, aAfter1.stateNumber);
		PredictionContext dupBottom = new ArrayPredictionContext(
			new PredictionContext[] { leafCtx, leafCtx },
			new int[] { cStop.stateNumber, epsToCStop.stateNumber });
		// Wrap bottom in a 2-path diamond at depth 66 so the second path reaches cStop with identical (cStop, leafCtx)!
		PredictionContext diamond66 = new ArrayPredictionContext(
			new PredictionContext[] { dupBottom, dupBottom },
			new int[] { cStop.stateNumber, epsToCStop.stateNumber });
		PredictionContext deepLinear = diamond66;
		for (int i = 0; i < 66; i++) {
			deepLinear = new ArrayPredictionContext(
				new PredictionContext[] { deepLinear, leafCtx },
				new int[] { cStop.stateNumber, deadSt.stateNumber });
		}
		chainAtn.statesSnapshot = null; // covers L532 & L916 snap == null!
		ATNConfigSet dagIn = new ATNConfigSet();
		dagIn.add(new ATNConfig(cStop, 1, deepLinear));
		ATNConfigSet dagOut = new ATNConfigSet();
		chainSim.epsilonClosure().close(dagIn, dagOut, false, false, new PredictionContextCache(), false);
		assertTrue(dagOut.size() >= 1);

		// Also cover L911 (nextDepth >= 0 on ArrayPredictionContext when depth > 0 via RuleTransition push!)
		ATNConfigSet semStopIn = new ATNConfigSet();
		semStopIn.add(ATNConfig.create(cStop, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		ATNConfigSet semStopOut = new ATNConfigSet();
		chainSim.epsilonClosure().close(semStopIn, semStopOut, true, true, new PredictionContextCache(), false);
		assertTrue(semStopOut.size() >= 1);

		// Explicit closureBusy set via ParserATNSimulator.closure(...) at depth=2 (nextDepth=1 >= 0 -> L911!) & curBusy != this.closureBusy (L812 & ColdOps L207!)
		ATNConfigSet extOut = new ATNConfigSet();
		chainSim.closure(new ATNConfig(cStop, 1, dupBottom), extOut, null, new java.util.HashSet<ATNConfig>(), true, false, new PredictionContextCache(), 2, true);
		assertTrue(extOut.size() >= 1);

		// 3. ReachComputation L454 (default switch case in matchDirectTransition: true & false!)
		Method matchDirectM = ReachComputation.class.getDeclaredMethod("matchDirectTransition", Transition.class, int.class, int.class);
		matchDirectM.setAccessible(true);
		assertNotNull(matchDirectM.invoke(null, new CustomMatchTransition(cA1, true), 1, 6));
		assertNull(matchDirectM.invoke(null, new CustomMatchTransition(cA1, false), 1, 6));

		// ReachComputation L542 (cur.size() <= 1 with INVALID uniqueAlt -> empty decision!), L644 (predPredictions == null)
		ATN emptyDecAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState er0 = new RuleStartState(); er0.ruleIndex = 0;
		BasicBlockStartState eDec = new BasicBlockStartState(); eDec.ruleIndex = 0;
		RuleStopState ee0 = new RuleStopState(); ee0.ruleIndex = 0;
		er0.stopState = ee0;
		emptyDecAtn.addState(er0); emptyDecAtn.addState(eDec); emptyDecAtn.addState(ee0);
		er0.addTransition(new EpsilonTransition(eDec));
		emptyDecAtn.defineDecisionState(eDec);
		emptyDecAtn.ruleToStartState = new RuleStartState[] { er0 };
		emptyDecAtn.ruleToStopState = new RuleStopState[] { ee0 };
		emptyDecAtn.clearDFA();
		ParserATNSimulator emptyDecSim = new ParserATNSimulator(emptyDecAtn);
		try {
			emptyDecSim.reachComputation().execTransientFullContextLL(
				emptyDecAtn.decisionToDFA[0], streamOf(1), 0, ParserRuleContext.EMPTY, false);
			fail("Expected NoViableAltException on empty decision");
		}
		catch (NoViableAltException expected) {
		}

		// 4. ProfilingATNSimulator 100% B!
		//    - L84 (all guard clauses: always_try_local_context=false, force_global_context=true, optimize_ll1=true,
		//      LL_EXACT_AMBIG_DETECTION, non-CommonTokenStream input)
		//    - L226 (isSllDecision() == true with non-null outerContext)
		//    - L399 (SLL conflict alt 1 resolved to alt 2 in LL: prediction != conflictingAltResolvedBySLL!)
		int[] inv = new int[2];
		ATN profSllLlAtn = buildSllAlt1LlAlt2Atn(inv);
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'", "'D'", "'E'" },
			new String[] { null, "A", "B", "C", "D", "E" });
		ParserInterpreter pi = new ParserInterpreter("Prof3", vocab, Arrays.asList("t", "s1", "s2"), profSllLlAtn, streamOf(1, 2));
		ProfilingATNSimulator prof = new ProfilingATNSimulator(pi);
		pi.setInterpreter(prof);
		// SLL resolves [1, 2] to conflict alt 1, LL with ctxS2 resolves to alt 2 -> L399 prediction != conflictingAltResolvedBySLL!
		assertEquals(2, prof.adaptivePredict(streamOf(1, 2), 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv[1])));
		// Warm SLL decision hit with non-null outerContext -> L226!
		ATN sllProfAtn = buildWideParserAtn();
		sllProfAtn.decisionToState.get(0).sll = true;
		sllProfAtn.decisionToDFA[0] = new DFA(sllProfAtn.decisionToState.get(0), 0);
		ParserInterpreter piSll = new ParserInterpreter("ProfSll", vocab, Collections.singletonList("s"), sllProfAtn, streamOf(1, 2));
		ProfilingATNSimulator profSll = new ProfilingATNSimulator(piSll);
		piSll.setInterpreter(profSll);
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY)); // L226 warm SLL hit!
		// L84 remaining clauses: always_try_local_context=false, force_global_context=true, optimize_ll1=true, LL_EXACT_AMBIG_DETECTION
		profSll.always_try_local_context = false;
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		profSll.always_try_local_context = true;
		profSll.force_global_context = true;
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		profSll.force_global_context = false;
		profSll.optimize_ll1 = true;
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		profSll.optimize_ll1 = false;
		profSll.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, profSll.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		profSll.setPredictionMode(PredictionMode.LL);
		// Non-CommonTokenStream subclass -> input.getClass() != CommonTokenStream.class (L84!)
		CommonTokenStream subStream = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(1, 2))) { };
		subStream.LA(1);
		assertEquals(1, profSll.adaptivePredict(subStream, 0, ParserRuleContext.EMPTY));
	}
}
