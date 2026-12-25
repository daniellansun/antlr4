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
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Method;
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
 * Iteration 2 branch-focused coverage tests for {@link ParserATNSimulator},
 * {@link ReachComputation}, {@link ConflictDetector}, and
 * {@link ProfilingATNSimulator}.
 */
public class TestCovIter2RuntimeAtnParserSimBranches {

	private static class NoThrowParserSim extends ParserATNSimulator {
		int noViableCalls;

		NoThrowParserSim(ATN atn) {
			super(atn);
		}

		@Override
		protected int handleNoViableAlt(TokenStream input, int startIndex, SimulatorState previous) {
			noViableCalls++;
			return 1;
		}
	}

	private static final class SubProfilingSim extends ProfilingATNSimulator {
		SubProfilingSim(Parser parser) {
			super(parser);
		}
	}

	private static final class PrecedenceStubParser extends ParserInterpreter {
		PrecedenceStubParser(ATN atn, Vocabulary vocab, List<String> rules, TokenStream input, int defaultPrec) {
			super("PrecStub", vocab, rules, atn, input);
			_precedenceStack.clear();
			_precedenceStack.push(defaultPrec);
		}

		@Override
		public boolean precpred(org.antlr.v4.runtime.RuleContext localctx, int precedence) {
			return precedence >= _defaultPrecedence();
		}

		@Override
		public boolean sempred(org.antlr.v4.runtime.RuleContext localctx, int ruleIndex, int predIndex) {
			return predIndex == 0;
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	private static CommonTokenStream unprimedStreamOf(int... types) {
		return new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
	}

	/** Builds a parser ATN with maxTokenType=6 and rule {@code s : A B | A C ;}. */
	private static ATN buildWideParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1 = new BasicState();
		BasicState a1b = new BasicState();
		BasicState a2 = new BasicState();
		BasicState a2c = new BasicState();
		BlockEndState bend = new BlockEndState();
		RuleStopState e0 = new RuleStopState();
		for (ATNState s : new ATNState[] { r0, dec, a1, a1b, a2, a2c, bend, e0 }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		r0.stopState = e0;
		dec.endState = bend;
		bend.startState = dec;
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

	/** Builds a simple precedence ATN with decision 0 = precedence StarLoopEntryState. */
	private static ATN buildPrecedenceAtn() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState r0 = new RuleStartState();
		r0.isPrecedenceRule = true;
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.precedenceRuleDecision = true;
		StarBlockStartState starBlk = new StarBlockStartState();
		BasicState predGate = new BasicState();
		BasicState opState = new BasicState();
		BlockEndState starEnd = new BlockEndState();
		StarLoopbackState loopback = new StarLoopbackState();
		LoopEndState loopEnd = new LoopEndState();
		RuleStopState e0 = new RuleStopState();
		for (ATNState s : new ATNState[] { r0, loopEntry, starBlk, predGate, opState, starEnd, loopback, loopEnd, e0 }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		r0.stopState = e0;
		loopEntry.loopBackState = loopback;
		loopEnd.loopBackState = loopback;
		starBlk.endState = starEnd;
		starEnd.startState = starBlk;
		r0.addTransition(new AtomTransition(loopEntry, 1));
		loopEntry.addTransition(new EpsilonTransition(starBlk));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		starBlk.addTransition(new EpsilonTransition(predGate));
		predGate.addTransition(new PrecedencePredicateTransition(opState, 2));
		opState.addTransition(new AtomTransition(starEnd, 2));
		starEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(e0));
		atn.defineDecisionState(loopEntry);
		atn.defineDecisionState(starBlk);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();
		return atn;
	}

	/** Builds start-dips-into-outer-context ATN: {@code t : A | /*eps*\/ ;}, callers {@code s1 : t B ;}, {@code s2 : t C ;}. */
	private static ATN buildStartContextAtn(int[] invokingOut) {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState tStart = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1 = new BasicState();
		BasicState a2 = new BasicState();
		BlockEndState decEnd = new BlockEndState();
		RuleStopState tStop = new RuleStopState();
		for (ATNState s : new ATNState[] { tStart, dec, a1, a2, decEnd, tStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		tStart.stopState = tStop;
		dec.endState = decEnd;
		decEnd.startState = dec;
		tStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		a1.addTransition(new AtomTransition(decEnd, 1));
		dec.addTransition(new EpsilonTransition(a2));
		a2.addTransition(new EpsilonTransition(decEnd));
		decEnd.addTransition(new EpsilonTransition(tStop));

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
		s1After.addTransition(new AtomTransition(s1Stop, 1));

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
		s2After.addTransition(new AtomTransition(s2Stop, 2));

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
	public void testFastSllOverflowPrecedenceAndWarmPaths() throws Exception {
		ATN atn = buildWideParserAtn();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		DFA dfa = atn.decisionToDFA[0];

		Method tryFastM = ParserATNSimulator.class.getDeclaredMethod(
			"tryFastSllWithOverflowOrPrec", TokenStream.class, int.class, DFA.class, int.class);
		tryFastM.setAccessible(true);

		// Build wide DFA with valid targets within [0..6]:
		// s0 --4--> predAcc (parser == null -> hits L769-770!), s0 --5--> ERROR (L745), s0 --1--> mid --3--> ERROR (L830)
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState mid = new DFAState(dfa, new ATNConfigSet());
		ATNConfigSet accCfg = new ATNConfigSet();
		accCfg.add(new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState acc1 = new DFAState(dfa, accCfg.clone(true));
		acc1.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		DFAState predAcc = new DFAState(dfa, accCfg.clone(true));
		predAcc.setAcceptState(ParserATNSimulator.acceptInfoForAlt(2));
		predAcc.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(2), 2)
		};
		s0.setTarget(1, mid);
		s0.setTarget(4, predAcc);
		s0.setTarget(5, ATNSimulator.ERROR);
		mid.setTarget(2, acc1);
		mid.setTarget(3, ATNSimulator.ERROR);
		mid.setTarget(IntStream.EOF, mid);
		dfa.s0.set(s0);

		// L769-770: acceptFastSllPredicated with parser == null!
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(4), 0, dfa, 4)).intValue());
		// L745: target == null (symbol 6) and target == ERROR (symbol 5)
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(6), 0, dfa, 6)).intValue());
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(5), 0, dfa, 5)).intValue());
		// L830: mid target == null (symbol 6) and target == ERROR (symbol 3)
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1, 6), 0, dfa, 1)).intValue());
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1, 3), 0, dfa, 1)).intValue());
		// L713: optimize_ll1 == false & L715: la < 0 and la > maxTokenType
		sim.optimize_ll1 = false;
		assertEquals(1, ((Integer) tryFastM.invoke(sim, streamOf(1, 2), 0, dfa, 1)).intValue());
		sim.optimize_ll1 = true;
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1), 0, dfa, -1)).intValue());
		assertEquals(0, ((Integer) tryFastM.invoke(sim, streamOf(1), 0, dfa, 99)).intValue());
		// L740: predictionMode == SLL vs LL
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, ((Integer) tryFastM.invoke(sim, streamOf(1, 2), 0, dfa, 1)).intValue());
		sim.setPredictionMode(PredictionMode.LL);

		// Warm SLL adaptivePredict paths with outerContext == null (L882, L916-917, L957-958, L966)
		ATN warmAtn = buildWideParserAtn();
		ParserATNSimulator warmSim = new ParserATNSimulator(warmAtn);
		// Warm up DFA on [1, 2] and [1, 3]
		assertEquals(1, warmSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		assertEquals(2, warmSim.adaptivePredict(streamOf(1, 3), 0, ParserRuleContext.EMPTY));
		// Now warm multi-token & 1-token paths with outerContext == null & SLL mode!
		assertEquals(1, warmSim.adaptivePredict(streamOf(1, 2), 0, null));
		warmSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, warmSim.adaptivePredict(streamOf(1, 3), 0, ParserRuleContext.EMPTY));
		// Force warm EOF & missing-edge fallback in execDFASllWarm (L928, L932)
		warmSim.setPredictionMode(PredictionMode.LL);
		try {
			warmSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on [1, EOF]");
		}
		catch (NoViableAltException expected) {
		}
		// Warm 1-token accept with outerContext == null (L957-966)
		ATN oneTokAtn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator oneSim = new ParserATNSimulator(oneTokAtn);
		oneSim.optimize_ll1 = false;
		assertEquals(1, oneSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));
		assertEquals(1, oneSim.adaptivePredict(streamOf(1), 0, null));

		// Precedence DFA fast paths with prec < 0, parser == null, and LL_EXACT_AMBIG_DETECTION (L686, L722-724, L799, L803, L858, L874, L951, L1014, L1111, L1145)
		ATN precAtn = buildPrecedenceAtn();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'+'", "'*'", "'D'", "'E'", "'F'" },
			new String[] { null, "A", "PLUS", "STAR", "D", "E", "F" });
		List<String> rules = Collections.singletonList("e");
		PrecedenceStubParser negPrecParser = new PrecedenceStubParser(precAtn, vocab, rules, streamOf(2, 1), -1);
		ParserATNSimulator negPrecSim = negPrecParser.getInterpreter();
		// prec < 0 hits L724 false, L799 true, L858 false
		assertEquals(0, ((Integer) tryFastM.invoke(negPrecSim, streamOf(2), 0, precAtn.decisionToDFA[0], 2)).intValue());
		assertEquals(0, negPrecSim.acceptWarmSllPred(predAcc.predicates, true));
		// prec == 1 <= 2 hits warm precedence start state (L686, L724 true, L858 true, L951, L1111)
		PrecedenceStubParser posPrecParser = new PrecedenceStubParser(precAtn, vocab, rules, streamOf(2, 1), 1);
		ParserATNSimulator posPrecSim = posPrecParser.getInterpreter();
		assertEquals(1, posPrecSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		assertEquals(1, posPrecSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		posPrecSim.optimize_ll1 = false;
		assertEquals(1, posPrecSim.adaptivePredict(streamOf(2, 1), 0, ParserRuleContext.EMPTY));
		Method needUniqueM = ParserATNSimulator.class.getDeclaredMethod("needUniqueWarmPred", int.class);
		needUniqueM.setAccessible(true);
		posPrecSim.reportAmbiguities = true;
		posPrecSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue((Boolean) needUniqueM.invoke(posPrecSim, -1));
		posPrecSim.setPredictionMode(PredictionMode.LL);
		assertFalse((Boolean) needUniqueM.invoke(posPrecSim, -1));
		assertTrue((Boolean) needUniqueM.invoke(posPrecSim, 0));

		ParserATNSimulator nullParserPrecSim = new ParserATNSimulator(precAtn);
		assertEquals(0, ((Integer) tryFastM.invoke(nullParserPrecSim, streamOf(2), 0, precAtn.decisionToDFA[0], 2)).intValue());
		assertEquals(0, ((Integer) tryFastM.invoke(nullParserPrecSim, streamOf(2), 0, precAtn.decisionToDFA[0], -1)).intValue());

		ATN ovAtn = buildWideParserAtn();
		ovAtn.ll1Overflow = new ConcurrentHashMap<Integer, Integer>();
		ATNCacheSupport.learnLl1Alt(ovAtn, 0, 1, 1);
		ParserATNSimulator ovSim = new ParserATNSimulator(ovAtn);
		assertEquals(1, ovSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		try {
			ovSim.adaptivePredict(streamOf(), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on EOF");
		}
		catch (NoViableAltException expected) {
		}
	}

	@Test
	public void testEofCyclesComputeReachContextPopAndStartEmptyContext() {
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

		NoThrowParserSim ecSim = new NoThrowParserSim(eofCycleAtn);
		ecSim.optimize_ll1 = false;
		assertEquals(1, ecSim.adaptivePredict(streamOf(), 0, ParserRuleContext.EMPTY));
		assertEquals(1, ecSim.noViableCalls);

		DFA ecDfa = eofCycleAtn.decisionToDFA[0];
		DFAState loopS0 = new DFAState(ecDfa, new ATNConfigSet().clone(true));
		loopS0.setTarget(IntStream.EOF, loopS0);
		ecDfa.s0.set(loopS0);
		assertEquals(1, ecSim.execDFA(ecDfa, streamOf(), 0, new SimulatorState(ParserRuleContext.EMPTY, loopS0, false, null)));
		assertEquals(2, ecSim.noViableCalls);

		int[] inv = new int[2];
		ATN startCtxAtn = buildStartContextAtn(inv);
		ParserATNSimulator scSim = new ParserATNSimulator(startCtxAtn);
		scSim.enable_global_context_dfa = true;
		scSim.force_global_context = true;
		scSim.optimize_ll1 = false;
		assertEquals(1, scSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));
		assertEquals(2, scSim.adaptivePredict(streamOf(2), 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv[1])));
		assertEquals(1, scSim.adaptivePredict(streamOf(1, 1), 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv[0])));

		DFA scDfa = startCtxAtn.decisionToDFA[0];
		DFAState ctxState = new DFAState(scDfa, new ATNConfigSet().clone(true));
		ctxState.stateNumber = 10;
		ctxState.setContextSensitive(startCtxAtn);
		ctxState.setContextSymbol(1);
		ATNConfigSet nextCfg = new ATNConfigSet();
		nextCfg.add(new ATNConfig(startCtxAtn.states.get(2), 1, PredictionContext.EMPTY_FULL));
		nextCfg.add(new ATNConfig(startCtxAtn.states.get(3), 2, PredictionContext.EMPTY_FULL));
		DFAState nonAcceptNext = new DFAState(scDfa, nextCfg.clone(true));
		nonAcceptNext.stateNumber = 11;
		ATNConfigSet destCfg = new ATNConfigSet();
		destCfg.add(new ATNConfig(startCtxAtn.states.get(4), 1, PredictionContext.EMPTY_FULL));
		DFAState destState = new DFAState(scDfa, destCfg.clone(true));
		destState.stateNumber = 12;
		destState.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		nonAcceptNext.setTarget(1, destState);
		ParserRuleContext ctxS1 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
		int retState = scSim.getReturnState(ctxS1);
		ctxState.setContextTarget(retState, nonAcceptNext);
		assertEquals(nonAcceptNext, ctxState.getContextTarget(retState));
		assertEquals(destState, nonAcceptNext.getTarget(1));
		SimulatorState stepped = scSim.computeReachSet(scDfa, new SimulatorState(ctxS1, ctxState, true, ctxS1), 1, new PredictionContextCache());
		assertNotNull("ret=" + retState + " isCtx=" + ctxState.isContextSymbol(1), stepped);
		assertEquals(destState, stepped.s0);
		SimulatorState noCtxStep = scSim.computeReachSet(scDfa, new SimulatorState(ParserRuleContext.EMPTY, ctxState, true, null), 1, new PredictionContextCache());
		assertNull(noCtxStep);

		ATN twoTokAmbig = new ATN(ATNType.PARSER, 3);
		RuleStartState r0 = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState a1 = new BasicState(); BasicState a1b = new BasicState();
		BasicState a2 = new BasicState(); BasicState a2b = new BasicState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		for (ATNState st : new ATNState[] { r0, dec, a1, a1b, a2, a2b, end, stop }) {
			st.ruleIndex = 0;
			twoTokAmbig.addState(st);
		}
		r0.stopState = stop; dec.endState = end; end.startState = dec;
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		a1.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(end, 2));
		dec.addTransition(new EpsilonTransition(a2));
		a2.addTransition(new AtomTransition(a2b, 1));
		a2b.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		twoTokAmbig.defineDecisionState(dec);
		twoTokAmbig.ruleToStartState = new RuleStartState[] { r0 };
		twoTokAmbig.ruleToStopState = new RuleStopState[] { stop };
		twoTokAmbig.clearDFA();

		ParserATNSimulator ambSim = new ParserATNSimulator(twoTokAmbig);
		ambSim.treat_sllk1_conflict_as_ambiguity = true;
		ambSim.optimize_ll1 = false;
		assertEquals(1, ambSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		assertEquals(1, ambSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void testReachComputationConflictDetectorAndProfilingBranches() throws Exception {
		ATN optAtn = ATNTestHelpers.buildParserOptionalAthenB();
		NoThrowParserSim noThrow = new NoThrowParserSim(optAtn);
		assertEquals(1, noThrow.reachComputation().execTransientFullContextLL(
			optAtn.decisionToDFA[0], streamOf(99), 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, noThrow.noViableCalls);

		Method trimBufM = ReachComputation.class.getDeclaredMethod("trimLlBuf", ATNConfigSet.class);
		trimBufM.setAccessible(true);
		ATNConfigSet smallBuf = new ATNConfigSet();
		assertNotNull(trimBufM.invoke(null, smallBuf));
		ATNConfigSet hugeBuf = new ATNConfigSet();
		for (int i = 0; i < ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 20; i++) {
			hugeBuf.add(new ATNConfig(optAtn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		assertNull(trimBufM.invoke(null, hugeBuf));
		assertNull(trimBufM.invoke(null, new Object[] { null }));

		ATN widePlain = buildWideParserAtn();
		ParserATNSimulator nullPrecSim = new ParserATNSimulator(widePlain);
		nullPrecSim.always_try_local_context = false;
		assertEquals(1, nullPrecSim.reachComputation().execTransientFullContextLL(
			widePlain.decisionToDFA[0], streamOf(1, 2), 0, ParserRuleContext.EMPTY, true));

		ATN precAtn = buildPrecedenceAtn();
		Vocabulary pVocab = new VocabularyImpl(
			new String[] { null, "'A'", "'+'", "'*'", "'D'", "'E'", "'F'" },
			new String[] { null, "A", "PLUS", "STAR", "D", "E", "F" });
		PrecedenceStubParser pParser = new PrecedenceStubParser(precAtn, pVocab, Collections.singletonList("e"), streamOf(2, 1), 1);
		ParserATNSimulator pSim = pParser.getInterpreter();
		pSim.always_try_local_context = false;
		pSim.reportAmbiguities = true;
		pSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, pSim.reachComputation().execTransientFullContextLL(
			precAtn.decisionToDFA[0], streamOf(2, 1), 0, ParserRuleContext.EMPTY, true));

		ATN ambigAtn = ATNTestHelpers.buildParserAmbiguousAA();
		ParserATNSimulator ambReachSim = new ParserATNSimulator(ambigAtn);
		ambReachSim.reportAmbiguities = true;
		ambReachSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, ambReachSim.reachComputation().execTransientFullContextLL(
			ambigAtn.decisionToDFA[0], streamOf(1), 0, ParserRuleContext.EMPTY, false));

		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache pcc = new PredictionContextCache();
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20);
		ATNConfigSet threeSingleAlt = new ATNConfigSet();
		for (int i = 0; i < 4; i++) {
			BasicState st = new BasicState();
			st.stateNumber = 10 + i;
			threeSingleAlt.add(new ATNConfig(st, 1, c1));
		}
		assertNull(cd.detect(threeSingleAlt, pcc, true));

		ATNConfigSet singleStateOver = new ATNConfigSet();
		BasicState sole = new BasicState(); sole.stateNumber = 7;
		singleStateOver.add(new ATNConfig(sole, 1, PredictionContext.EMPTY_LOCAL));
		singleStateOver.add(new ATNConfig(sole, 70, c1));
		singleStateOver.add(new ATNConfig(sole, 70, c2));
		ConflictInfo ciSole = cd.detect(singleStateOver, pcc, true);
		assertNotNull(ciSole);

		// Find two distinct stateNumbers colliding under OpenTableBase.mix32(s) & 7
		int collA = 1, collB = -1;
		int bucketA = OpenTableBase.mix32(collA) & 7;
		for (int cand = 2; cand < 1000; cand++) {
			if ((OpenTableBase.mix32(cand) & 7) == bucketA) {
				collB = cand;
				break;
			}
		}
		assertTrue(collB > 0);
		BasicState stA = new BasicState(); stA.stateNumber = collA;
		BasicState stB = new BasicState(); stB.stateNumber = collB;
		ATNConfigSet collSet = new ATNConfigSet();
		collSet.add(new ATNConfig(stA, 1, c1));
		collSet.add(new ATNConfig(stB, 1, c1));
		collSet.add(new ATNConfig(stA, 70, c1));
		collSet.add(new ATNConfig(stB, 70, c1)); // probes past collA in keys[] -> L413-414!
		// Add a second config on (stB, 70) with SAME context c1 via distinct semantic context -> hits prev == cCtx (L427)!
		collSet.add(ATNConfig.create(stB, 70, c1, new SemanticContext.Predicate(0, 0, false)));
		ConflictInfo ciColl = cd.detect(collSet, pcc, true);
		assertNotNull(ciColl);
		assertTrue(ciColl.getConflictedAlts().get(70));

		// 3. ProfilingATNSimulator branches: L84 (subclass), L91 (unprimed index() < 0), L100 (target == ERROR), L226 (outerContext == null)
		ATN wideAtn = buildWideParserAtn();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'", "'D'", "'E'", "'F'" },
			new String[] { null, "A", "B", "C", "D", "E", "F" });
		ParserInterpreter pi = new ParserInterpreter("Prof2", vocab, Collections.singletonList("s"), wideAtn, streamOf(1, 2));
		ProfilingATNSimulator prof = new ProfilingATNSimulator(pi);
		pi.setInterpreter(prof);
		// Warm up DFA first, then pass unprimed stream (cts.index() < 0 -> L91 false on fast path, slow path throws IAE on seek(-1))
		assertEquals(1, prof.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		try {
			prof.adaptivePredict(unprimedStreamOf(1, 2), 0, ParserRuleContext.EMPTY);
			fail("Expected IllegalArgumentException for unprimed stream with index -1");
		}
		catch (IllegalArgumentException expected) {
		}
		assertEquals(1, prof.adaptivePredict(streamOf(1, 2), 0, null));
		// Error token 6 creates ERROR edge, second call hits target == ERROR (L100!)
		try {
			prof.adaptivePredict(streamOf(6), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException expected) {
		}
		try {
			prof.adaptivePredict(streamOf(6), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on warm ERROR edge");
		}
		catch (NoViableAltException expected) {
		}
		// Subclass ProfilingATNSimulator hits L84 false!
		SubProfilingSim subProf = new SubProfilingSim(pi);
		assertEquals(1, subProf.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void testAdditionalParserSimReachAndConflictBranches() throws Exception {
		// 1. ParserATNSimulator L1926 (execATN repeatedEof -> handleNoViableAlt returns normally!)
		ATN wideAtn = buildWideParserAtn();
		final DFA wideDfa = wideAtn.decisionToDFA[0];
		final DFAState eofRepeatState = new DFAState(wideDfa, new ATNConfigSet().clone(true));
		eofRepeatState.stateNumber = 5;
		NoThrowParserSim loopSim = new NoThrowParserSim(wideAtn) {
			@Override
			protected SimulatorState computeReachSet(DFA dfa, SimulatorState previous, int t, PredictionContextCache contextCache) {
				return new SimulatorState(previous.outerContext, eofRepeatState, previous.useContext, previous.remainingOuterContext);
			}
		};
		assertEquals(1, loopSim.execATN(wideDfa, streamOf(), 0,
			new SimulatorState(ParserRuleContext.EMPTY, eofRepeatState, false, null)));
		assertEquals(1, loopSim.noViableCalls);

		// 2. ParserATNSimulator SLL-decision branches (L740, L882, L900, L916, L957, L928, L932, L966)
		ATN sllAtn = buildWideParserAtn();
		sllAtn.decisionToState.get(0).sll = true;
		DFA sllDfa = new DFA(sllAtn.decisionToState.get(0), 0);
		sllAtn.decisionToDFA[0] = sllDfa;
		assertTrue(sllDfa.isSllDecision());
		ParserATNSimulator sllSim = new ParserATNSimulator(sllAtn);
		sllSim.optimize_ll1 = false;
		assertEquals(1, sllSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		assertEquals(1, sllSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		try {
			sllSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY);
			fail("Expected NoViableAltException on [1, EOF]");
		}
		catch (NoViableAltException expected) {
		}
		ATN sll1Atn = ATNTestHelpers.buildParserAorB();
		sll1Atn.decisionToState.get(0).sll = true;
		sll1Atn.decisionToDFA[0] = new DFA(sll1Atn.decisionToState.get(0), 0);
		ParserATNSimulator sll1Sim = new ParserATNSimulator(sll1Atn);
		sll1Sim.optimize_ll1 = false;
		assertEquals(1, sll1Sim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));
		assertEquals(1, sll1Sim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));

		// 3. snapshotStartState() == true subclass (L1096, L1110, L1124) & force_global_context with optimize_ll1=true (L1003)
		ParserATNSimulator snapSim = new ParserATNSimulator(buildWideParserAtn()) {
			@Override
			protected boolean snapshotStartState() {
				return true;
			}
		};
		assertEquals(1, snapSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));
		snapSim.force_global_context = true;
		assertEquals(1, snapSim.adaptivePredict(streamOf(1, 2), 0, ParserRuleContext.EMPTY));

		// 4. treat_sllk1_conflict_as_ambiguity = true on context-dipping conflict at index==startIndex & index!=startIndex (L1317, L1832-1833!)
		int[] inv = new int[2];
		ATN dipAtn = buildStartContextAtn(inv);
		ParserATNSimulator dipSim = new ParserATNSimulator(dipAtn);
		dipSim.treat_sllk1_conflict_as_ambiguity = true;
		dipSim.optimize_ll1 = false;
		ParserRuleContext ctxS1 = new ParserRuleContext(ParserRuleContext.EMPTY, inv[0]);
		assertEquals(1, dipSim.adaptivePredict(streamOf(1, 1), 0, ctxS1));
		assertEquals(1, dipSim.adaptivePredict(streamOf(1, 1), 0, ctxS1));
		ATN dipAtn2 = buildStartContextAtn(inv);
		ParserATNSimulator dipSim2 = new ParserATNSimulator(dipAtn2);
		dipSim2.treat_sllk1_conflict_as_ambiguity = false;
		dipSim2.optimize_ll1 = false;
		assertEquals(1, dipSim2.adaptivePredict(streamOf(1, 1), 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv[0])));

		// 5. handleNoViableAlt edges: previous.s0 == null (L2023, L2099), alt >= 64 (L2044), activePool != null with parser == null (L1429)
		try {
			sllSim.handleNoViableAlt(streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, null, false, null));
			fail("Expected NoViableAltException for null previous.s0");
		}
		catch (NoViableAltException expected) {
		}
		ATNConfigSet highAltCfg = new ATNConfigSet();
		ATNConfig hc1 = new ATNConfig(sllAtn.ruleToStopState[0], 70, PredictionContext.EMPTY_LOCAL);
		ATNConfig hc2 = new ATNConfig(sllAtn.ruleToStopState[0], 71, PredictionContext.EMPTY_LOCAL);
		highAltCfg.add(hc1);
		highAltCfg.add(hc2);
		DFAState highAltState = new DFAState(sllDfa, highAltCfg.clone(true));
		assertEquals(70, sllSim.handleNoViableAlt(streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, highAltState, false, null)));
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'A'", "'B'" }, new String[] { null, "A", "B" });
		ParserInterpreter pi = new ParserInterpreter("RN", vocab, Collections.singletonList("s"), sll1Atn, streamOf(1));
		assertEquals("<rule -1>", pi.getInterpreter().getRuleName(-1));
		assertNull(sllSim.getReachableTarget(hc1, new AtomTransition(sllAtn.states.get(1), 1), 2));
		assertNotNull(sllSim.addDFAState(sllDfa, new ATNConfigSet(), new PredictionContextCache()));

		// activePool != null with parser == null (L1429)
		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();
		sllSim.scratch.activePool = ts;
		try {
			assertNull(sllSim.activePredMemo(0));
		}
		finally {
			sllSim.scratch.activePool = null;
		}

		// 6. ConflictDetector L180-181 (firstOtherIdx < 0), L171 (existing == cCtx), L413-414 (mask-15 collision!)
		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache pcc = new PredictionContextCache();
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		ATNConfigSet customSingleAlt = new ATNConfigSet() {
			@Override
			public int getUniqueAlt() {
				return ATN.INVALID_ALT_NUMBER;
			}
		};
		for (int i = 0; i < 3; i++) {
			BasicState st = new BasicState(); st.stateNumber = 20 + i;
			customSingleAlt.add(new ATNConfig(st, 1, c1));
		}
		assertNull(cd.detect(customSingleAlt, pcc, true)); // hits L180-181!

		// Find two distinct stateNumbers colliding under mask 15 AND mask 31!
		int collA = 1, collB = -1;
		int b31 = OpenTableBase.mix32(collA) & 31;
		for (int cand = 2; cand < 10000; cand++) {
			if ((OpenTableBase.mix32(cand) & 31) == b31) {
				collB = cand;
				break;
			}
		}
		assertTrue(collB > 0);
		BasicState stA = new BasicState(); stA.stateNumber = collA;
		BasicState stB = new BasicState(); stB.stateNumber = collB;
		ATNConfigSet collSet = new ATNConfigSet();
		collSet.add(new ATNConfig(stA, 1, c1));
		collSet.add(ATNConfig.create(stA, 1, c1, new SemanticContext.Predicate(0, 0, false))); // existing == cCtx (L171!)
		collSet.add(new ATNConfig(stB, 1, c1));
		collSet.add(new ATNConfig(stA, 70, c1));
		collSet.add(new ATNConfig(stB, 70, c1)); // probes past collA in keys[] -> L413-414!
		ConflictInfo ci = cd.detect(collSet, pcc, true);
		assertNotNull(ci);
		assertTrue(ci.getConflictedAlts().get(70));

		// 7. ReachComputation L454 (RangeTransition match/miss), L542 (cur.size() <= 1 with INVALID uniqueAlt)
		Method matchDirectM = ReachComputation.class.getDeclaredMethod("matchDirectTransition", Transition.class, int.class, int.class);
		matchDirectM.setAccessible(true);
		RangeTransition rt = new RangeTransition(sllAtn.states.get(1), 2, 4);
		assertNotNull(matchDirectM.invoke(null, rt, 3, 6));
		assertNull(matchDirectM.invoke(null, rt, 5, 6));
	}
}
