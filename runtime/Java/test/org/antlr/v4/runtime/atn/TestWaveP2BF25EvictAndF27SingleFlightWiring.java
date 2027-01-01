/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * End-to-end Wave P2B integration tests for {@code F25-EVICT}
 * ({@link ATN#setMaxDfaStates}, ghost-{@code s0} epoch guards,
 * {@link ShadowFullDFA}/{@link FlatParserDfaTable} cleanup, 100k-query bounded
 * soak) and {@code F27-SF} ({@link ColdEdgeSingleFlight} wiring across
 * {@link ParserATNSimulator}, {@link ReachComputation}, and
 * {@link LexerPredEdgeTable}).
 */
public class TestWaveP2BF25EvictAndF27SingleFlightWiring {

	private static final int MAX_TOK = 40;

	/**
	 * Builds a multi-decision parser ATN where each decision {@code d} in
	 * {@code 0..numDecisions-1} has an ambiguous-prefix chain
	 * {@code alt 1: (1..K)* 39 | alt 2: (1..K)* 40} generating arbitrary
	 * multi-token DFA states plus a final precedence decision when requested.
	 */
	private static ATN buildMultiDecisionParserAtn(int numDecisions, boolean addPrecedenceDec) {
		int totalRules = numDecisions + (addPrecedenceDec ? 1 : 0);
		ATN atn = new ATN(ATNType.PARSER, MAX_TOK);
		RuleStartState[] starts = new RuleStartState[totalRules];
		RuleStopState[] stops = new RuleStopState[totalRules];
		for (int r = 0; r < totalRules; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]); atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		for (int d = 0; d < numDecisions; d++) {
			BasicBlockStartState ds = new BasicBlockStartState(); ds.ruleIndex = d;
			BlockEndState end = new BlockEndState(); end.ruleIndex = d; ds.endState = end;
			BasicState a1 = new BasicState(); a1.ruleIndex = d;
			BasicState a2 = new BasicState(); a2.ruleIndex = d;
			atn.addState(ds); atn.addState(end);
			atn.addState(a1); atn.addState(a2);
			atn.defineDecisionState(ds);
			starts[d].addTransition(new EpsilonTransition(ds));
			ds.addTransition(new EpsilonTransition(a1));
			ds.addTransition(new EpsilonTransition(a2));
			// 20 distinct shared prefixes 1..20 -> distinct mid states so each prefix materializes a unique DFAState!
			for (int t = 1; t <= 20; t++) {
				BasicState m1 = new BasicState(); m1.ruleIndex = d;
				BasicState m2 = new BasicState(); m2.ruleIndex = d;
				atn.addState(m1); atn.addState(m2);
				a1.addTransition(new AtomTransition(m1, t));
				a2.addTransition(new AtomTransition(m2, t));
				m1.addTransition(new AtomTransition(a1, t));
				m2.addTransition(new AtomTransition(a2, t));
				m1.addTransition(new AtomTransition(end, 39));
				m2.addTransition(new AtomTransition(end, 40));
			}
			a1.addTransition(new AtomTransition(end, 39));
			a2.addTransition(new AtomTransition(end, 40));
			end.addTransition(new EpsilonTransition(stops[d]));
		}

		if (addPrecedenceDec) {
			int r = numDecisions;
			starts[r].isPrecedenceRule = true;
			StarLoopEntryState loopEntry = new StarLoopEntryState();
			loopEntry.ruleIndex = r;
			loopEntry.precedenceRuleDecision = true;
			StarBlockStartState star = new StarBlockStartState(); star.ruleIndex = r;
			BlockEndState starEnd = new BlockEndState(); starEnd.ruleIndex = r; star.endState = starEnd;
			StarLoopbackState back = new StarLoopbackState(); back.ruleIndex = r;
			LoopEndState loopEnd = new LoopEndState(); loopEnd.ruleIndex = r; loopEnd.loopBackState = back;
			BasicState pAlt = new BasicState(); pAlt.ruleIndex = r;
			BasicState pTok = new BasicState(); pTok.ruleIndex = r;
			atn.addState(loopEntry); atn.addState(star); atn.addState(starEnd);
			atn.addState(back); atn.addState(loopEnd); atn.addState(pAlt); atn.addState(pTok);
			atn.defineDecisionState(loopEntry);
			starts[r].addTransition(new EpsilonTransition(loopEntry));
			loopEntry.addTransition(new EpsilonTransition(star));
			loopEntry.addTransition(new EpsilonTransition(loopEnd));
			star.addTransition(new PrecedencePredicateTransition(pAlt, 2));
			pAlt.addTransition(new AtomTransition(pTok, 1));
			pTok.addTransition(new AtomTransition(starEnd, 2));
			starEnd.addTransition(new EpsilonTransition(back));
			back.addTransition(new EpsilonTransition(loopEntry));
			loopEnd.addTransition(new EpsilonTransition(stops[r]));
		}

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	/**
	 * Builds a simple 2-mode lexer ATN:
	 * - Mode 0: deterministic (predicate-free, non-position-dependent {@code -> skip} whitespace + ID)
	 * - Mode 1: contains a {@link PredicateTransition}
	 * - Mode 2: contains a position-dependent {@link LexerCustomAction}
	 */
	private static ATN buildThreeModeLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 4);
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		atn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,
			new LexerCustomAction(3, 0)
		};
		RuleStartState[] starts = new RuleStartState[4];
		RuleStopState[] stops = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]); atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// Rule 0: [a-z]+ (ID)
		BasicState idMid = new BasicState(); idMid.ruleIndex = 0;
		atn.addState(idMid);
		starts[0].addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(stops[0]));

		// Rule 1: ' ' -> skip (non-position-dependent LexerSkipAction)
		BasicState wsMid = new BasicState(); wsMid.ruleIndex = 1;
		atn.addState(wsMid);
		starts[1].addTransition(new AtomTransition(wsMid, ' '));
		wsMid.addTransition(new ActionTransition(stops[1], 1, 0, false));

		// Rule 2: {pred}? 'x'
		BasicState predMid = new BasicState(); predMid.ruleIndex = 2;
		atn.addState(predMid);
		starts[2].addTransition(new PredicateTransition(predMid, 2, 0, false));
		predMid.addTransition(new AtomTransition(stops[2], 'x'));

		// Rule 3: 'y' {customAction}
		BasicState actMid = new BasicState(); actMid.ruleIndex = 3;
		atn.addState(actMid);
		starts[3].addTransition(new AtomTransition(actMid, 'y'));
		actMid.addTransition(new ActionTransition(stops[3], 3, 1, false));

		TokensStartState m0 = new TokensStartState(); m0.ruleIndex = -1;
		TokensStartState m1 = new TokensStartState(); m1.ruleIndex = -1;
		TokensStartState m2 = new TokensStartState(); m2.ruleIndex = -1;
		atn.addState(m0); atn.addState(m1); atn.addState(m2);
		m0.addTransition(new RuleTransition(starts[0], 0, 0, stops[0]));
		m0.addTransition(new RuleTransition(starts[1], 1, 0, stops[1]));
		m1.addTransition(new RuleTransition(starts[2], 2, 0, stops[2]));
		m2.addTransition(new RuleTransition(starts[3], 3, 0, stops[3]));
		atn.defineMode("DEFAULT_MODE", m0);
		atn.defineMode("PRED_MODE", m1);
		atn.defineMode("CUSTOM_ACT_MODE", m2);

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	private static CommonTokenStream streamOf(int... types) {
		List<Token> list = new ArrayList<Token>(types.length);
		for (int i = 0; i < types.length; i++) {
			list.add(new CommonToken(types[i], "t" + types[i]));
		}
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(list));
		cts.fill();
		return cts;
	}

	private static final class TestParser extends Parser {
		private final ATN atn;
		private final String[] ruleNames;

		TestParser(ATN atn, TokenStream stream) {
			super(stream);
			this.atn = atn;
			this.ruleNames = new String[atn.ruleToStartState.length];
		}

		@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[MAX_TOK + 1]; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "WaveP2B.g4"; }
		@Override public ATN getATN() { return atn; }
		void pushPrec(int prec) { _precedenceStack.push(prec); }
		void popPrec() { _precedenceStack.pop(); }
	}

	private static TestParser makeParser(final ATN atn, TokenStream stream) {
		return new TestParser(atn, stream);
	}

	private static Lexer makeLexer(final ATN atn, CharStream input) {
		return new Lexer(input) {
			@Override public String[] getRuleNames() { return new String[] { "ID", "WS", "P", "A" }; }
			@Override public String getGrammarFileName() { return "WaveP2BLex.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	@Test
	public void testSetMaxDfaStatesValidationImmediateEvictionShadowAndFlatCleanup() {
		ATN atn = buildMultiDecisionParserAtn(4, false);
		assertEquals(0, atn.getMaxDfaStates());
		// Disabling when already unbounded must not allocate optRegistry
		atn.setMaxDfaStates(0);
		assertNull(atn.optRegistry);
		try {
			atn.setMaxDfaStates(-1);
			fail("Expected IllegalArgumentException for negative maxStates");
		}
		catch (IllegalArgumentException expected) {
		}
		try {
			atn.setMaxDfaStates(10, null);
			fail("Expected NullPointerException for null policy");
		}
		catch (NullPointerException expected) {
		}

		// Grow decision 0 to > 10 states, compile its FlatParserDfaTable, and seed a dummy ShadowFullDFA slot
		CommonTokenStream warm0 = streamOf(1, 39);
		Parser p = makeParser(atn, warm0);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		sim.setPredictionMode(PredictionMode.LL);
		p.setInterpreter(sim);
		for (int tok = 1; tok <= 16; tok++) {
			assertEquals(1, sim.adaptivePredict(streamOf(tok, 39), 0, ParserRuleContext.emptyContext()));
			assertEquals(2, sim.adaptivePredict(streamOf(tok, 40), 0, ParserRuleContext.emptyContext()));
		}
		for (int i = 0; i < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS + FlatParserDfaBuilder.QUIESCENCE_HITS + 2; i++) {
			assertEquals(1, sim.adaptivePredict(warm0, 0, ParserRuleContext.emptyContext()));
		}
		assertNotNull("Decision 0 must compile FlatParserDfaTable", atn.optRegistry.getFlatParserDfa(0));
		assertNotNull(ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[0]));
		assertTrue(atn.decisionToDFA[0].states.size() > 8);

		// Configure tight budget -> immediate eviction clears decision 0 + ShadowFullDFA[0] + FlatParserDfa[0]!
		DfaEvictionPolicy policy = new DfaEvictionPolicy(true, 4, 0.5f);
		atn.setMaxDfaStates(8, policy);
		assertEquals(8, atn.getMaxDfaStates());
		assertEquals(0, atn.decisionToDFA[0].states.size());
		assertNull(atn.decisionToDFA[0].s0.get());
		assertNull("Eviction must null victim ShadowFullDFA slot", atn.shadowFullDfas.get(0));
		assertNull("Eviction must clear victim FlatParserDfaTable", atn.optRegistry.getFlatParserDfa(0));
		assertTrue(atn.optRegistry.dfaEvictor.getEvictionRounds() >= 1L);
		assertTrue(atn.optRegistry.dfaEvictor.getEvictedDecisions() >= 1L);

		// clearDFA() resets approximate state count while preserving configured maxDfaStates
		atn.clearDFA();
		assertEquals(8, atn.getMaxDfaStates());
		assertEquals(0L, atn.optRegistry.dfaEvictor.getApproxTotalStates());

		// Setting maxStates=0 disables eviction cleanly
		atn.setMaxDfaStates(0);
		assertEquals(0, atn.getMaxDfaStates());
		assertNull(atn.optRegistry.dfaEvictor);

		// invalidateClosureTables() drops optRegistry cleanly
		atn.setMaxDfaStates(16);
		assertEquals(16, atn.getMaxDfaStates());
		atn.invalidateClosureTables();
		assertEquals(0, atn.getMaxDfaStates());
		assertNull(atn.optRegistry);
	}

	@Test
	public void test100kQueryBoundedDfaEvictionSoak() {
		ATN atn = buildMultiDecisionParserAtn(6, false);
		DfaEvictionPolicy policy = new DfaEvictionPolicy(true, 4, 0.75f);
		atn.setMaxDfaStates(64, policy);

		CommonTokenStream[] streams = new CommonTokenStream[40];
		for (int i = 0; i < 40; i++) {
			int t1 = (i % 20) + 1;
			streams[i] = streamOf(t1, (i & 1) == 0 ? 39 : 40);
		}
		Parser parser = makeParser(atn, streams[0]);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.LL);
		parser.setInterpreter(sim);

		int peakTotalStates = 0;
		for (int q = 0; q < 100_000; q++) {
			int dec = (q / 500) % 6;
			int si = q % streams.length;
			int expectedAlt = (si & 1) == 0 ? 1 : 2;
			assertEquals(expectedAlt, sim.adaptivePredict(streams[si], dec, ParserRuleContext.emptyContext()));
			if ((q & 1023) == 0) {
				int live = 0;
				for (DFA d : atn.decisionToDFA) {
					live += d.states.size();
				}
				if (live > peakTotalStates) {
					peakTotalStates = live;
				}
			}
		}

		DfaEvictor ev = atn.optRegistry.dfaEvictor;
		assertNotNull(ev);
		assertTrue("Expected selective evictions during 100k soak", ev.getEvictionRounds() > 0L);
		assertTrue("Expected victim decisions evicted", ev.getEvictedDecisions() > 0L);
		assertTrue("Peak retained DFA states must stay bounded (got " + peakTotalStates + ")", peakTotalStates <= 128);
		assertNotNull("ATN.ll1Table must survive selective eviction", atn.ll1Table);
	}

	@Test
	public void testGhostS0EpochGuardsForNormalPrecedenceAndConcurrentEviction() throws Exception {
		// 1. Direct unit proof: non-precedence publishStartState skips install when clearEpoch advanced
		ATN atn = buildMultiDecisionParserAtn(1, true);
		DFA dfa = atn.decisionToDFA[0];
		int e0 = dfa.getClearEpoch();
		DFAState ghost = new DFAState(dfa, new ATNConfigSet().clone(true));
		dfa.clear();
		assertSame(ghost, ColdDfaSupport.publishStartState(dfa, false, ghost, e0));
		assertNull("Ghost s0 must NOT be installed after clearEpoch advance", dfa.s0.get());

		// Matching epoch installs cleanly; racing loser receives existing winner
		int e1 = dfa.getClearEpoch();
		DFAState winner = new DFAState(dfa, new ATNConfigSet().clone(true));
		DFAState loser = new DFAState(dfa, new ATNConfigSet().clone(true));
		assertSame(winner, ColdDfaSupport.publishStartState(dfa, false, winner, e1));
		assertSame(winner, dfa.s0.get());
		assertSame(winner, ColdDfaSupport.publishStartState(dfa, false, loser, e1));

		// 2. Direct unit proof: precedence publishPrecedenceStartState skips install after clear()
		DFA precDfa = atn.decisionToDFA[1];
		int pe0 = precDfa.getClearEpoch();
		DFAState oldSynth = precDfa.s0.get();
		DFAState precGhost = new DFAState(precDfa, new ATNConfigSet().clone(true));
		precDfa.clear();
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 2, precGhost, pe0, oldSynth);
		assertNull("Ghost precedence start must NOT leak into new synthetic s0", precDfa.getPrecedenceStartState(2, false));

		int pe1 = precDfa.getClearEpoch();
		DFAState curSynth = precDfa.s0.get();
		DFAState precLive = new DFAState(precDfa, new ATNConfigSet().clone(true));
		ColdDfaSupport.publishPrecedenceStartState(precDfa, false, 2, precLive, pe1, curSynth);
		assertSame(precLive, precDfa.getPrecedenceStartState(2, false));

		// 3. Concurrent ghost-s0 race stress: 4 parsers + 2 aggressive clearers
		final ATN raceAtn = buildMultiDecisionParserAtn(2, true);
		raceAtn.setMaxDfaStates(24, new DfaEvictionPolicy(true, 4, 0.5f));
		final AtomicBoolean stop = new AtomicBoolean(false);
		ExecutorService pool = Executors.newFixedThreadPool(6);
		try {
			List<Future<Integer>> workers = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				workers.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						CommonTokenStream s1 = streamOf(1 + (tid % 5), 39);
						CommonTokenStream s2 = streamOf(1 + (tid % 5), 40);
						CommonTokenStream sp = streamOf(1, 2);
						TestParser p = makeParser(raceAtn, s1);
						ParserATNSimulator sim = new ParserATNSimulator(p, raceAtn);
						sim.setPredictionMode(PredictionMode.LL);
						p.setInterpreter(sim);
						for (int i = 0; i < 400; i++) {
							assertEquals(1, sim.adaptivePredict(s1, i & 1, ParserRuleContext.emptyContext()));
							assertEquals(2, sim.adaptivePredict(s2, i & 1, ParserRuleContext.emptyContext()));
							p.pushPrec(0);
							try {
								assertEquals(1, sim.adaptivePredict(sp, 2, ParserRuleContext.emptyContext()));
							}
							finally {
								p.popPrec();
							}
						}
						return Integer.valueOf(400);
					}
				}));
			}
			Future<?> clearer = pool.submit(new Runnable() {
				@Override
				public void run() {
					while (!stop.get()) {
						raceAtn.decisionToDFA[0].clear();
						raceAtn.decisionToDFA[2].clear();
						Thread.yield();
					}
				}
			});
			for (Future<Integer> f : workers) {
				assertEquals(Integer.valueOf(400), f.get(30, java.util.concurrent.TimeUnit.SECONDS));
			}
			stop.set(true);
			clearer.get(10, java.util.concurrent.TimeUnit.SECONDS);
		}
		finally {
			stop.set(true);
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
		}
		raceAtn.clearDFA();
		assertNull(raceAtn.decisionToDFA[0].s0.get());
		assertEquals(0, raceAtn.decisionToDFA[0].states.size());
		assertNull(raceAtn.decisionToDFA[2].getPrecedenceStartState(0, false));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testSingleFlight1TBypass8TDedupAndStrictEligibilityExclusions() throws Exception {
		// 1. Single-thread cold build must NEVER activate multi-thread single-flight slots
		ATN singleAtn = buildMultiDecisionParserAtn(1, true);
		CommonTokenStream st1 = streamOf(1, 1, 39);
		TestParser sp = makeParser(singleAtn, st1);
		ParserATNSimulator sSim = new ParserATNSimulator(sp, singleAtn);
		sp.setInterpreter(sSim);
		assertEquals(1, sSim.adaptivePredict(st1, 0, ParserRuleContext.emptyContext()));
		sp.pushPrec(0);
		assertEquals(1, sSim.adaptivePredict(streamOf(1, 2), 1, ParserRuleContext.emptyContext()));
		sp.popPrec();
		assertNotNull(singleAtn.optRegistry);
		assertNotNull(singleAtn.optRegistry.singleFlight);
		assertFalse("1T cold build must keep single-flight multi-thread slots unallocated",
			singleAtn.optRegistry.singleFlight.isMultiThreadActive());

		// 2. Strict parser exclusions: useContext=true, ProfilingATNSimulator, non-default flags, custom precpred
		ATN exclAtn = buildMultiDecisionParserAtn(1, true);
		Parser ep = makeParser(exclAtn, st1);
		ParserATNSimulator eSim = new ParserATNSimulator(ep, exclAtn);
		ep.setInterpreter(eSim);
		assertTrue(ColdDfaSupport.canSingleFlightSll(eSim));
		eSim.optimize_tail_calls = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(eSim));
		eSim.optimize_tail_calls = true;
		eSim.tail_call_preserves_sll = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(eSim));
		eSim.tail_call_preserves_sll = true;
		eSim.optimize_unique_closure = false;
		assertFalse(ColdDfaSupport.canSingleFlightSll(eSim));
		eSim.optimize_unique_closure = true;
		eSim.optimize_hidden_conflicted_configs = true;
		assertFalse(ColdDfaSupport.canSingleFlightSll(eSim));
		eSim.optimize_hidden_conflicted_configs = false;

		ProfilingATNSimulator profSim = new ProfilingATNSimulator(ep);
		assertFalse("ProfilingATNSimulator must never engage single-flight",
			ColdDfaSupport.canSingleFlightSll(profSim));
		assertEquals(1, profSim.adaptivePredict(st1, 0, ParserRuleContext.emptyContext()));
		assertTrue("ProfilingATNSimulator must not allocate singleFlight",
			exclAtn.optRegistry == null || exclAtn.optRegistry.singleFlight == null);

		// Full-context LL (force_global_context=true) must never engage single-flight
		ATN fullAtn = buildMultiDecisionParserAtn(1, false);
		Parser fp = makeParser(fullAtn, st1);
		ParserATNSimulator fSim = new ParserATNSimulator(fp, fullAtn);
		fSim.force_global_context = true;
		assertEquals(1, fSim.adaptivePredict(st1, 0, ParserRuleContext.emptyContext()));
		assertTrue("Full-context LL must never allocate singleFlight",
			fullAtn.optRegistry == null || fullAtn.optRegistry.singleFlight == null);

		// Custom precpred override -> _defaultPrecedence() == MIN_VALUE -> precedence start bypass
		Parser customPrecParser = new Parser(streamOf(1, 2)) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[MAX_TOK + 1]; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "CustomPrec.g4"; }
			@Override public ATN getATN() { return exclAtn; }
			@Override public boolean precpred(RuleContext localctx, int precedence) { return true; }
		};
		ParserATNSimulator cpSim = new ParserATNSimulator(customPrecParser, exclAtn);
		ColdEdgeSingleFlight dummySf = new ColdEdgeSingleFlight();
		assertNull("Overridden precpred must bypass precedence start single-flight",
			ColdDfaSupport.tryEnterParserStartSingleFlight(cpSim, dummySf, exclAtn.decisionToDFA[1], true, 0,
				exclAtn.decisionToDFA[1].getClearEpoch(), exclAtn.decisionToDFA[1].s0.get()));

		// 3. Lexer static predicate/position-action freedom & optimize_tail_calls guard
		ATN lexAtn = buildThreeModeLexerAtn();
		AtnOptRegistry lexReg = lexAtn.getOptRegistry();
		assertTrue("Deterministic mode 0 (with non-position-dependent skip) must be eligible", lexReg.isLexerModePredFree(0));
		assertFalse("Predicated mode 1 must be excluded", lexReg.isLexerModePredFree(1));
		assertFalse("Position-dependent custom action mode 2 must be excluded", lexReg.isLexerModePredFree(2));
		assertFalse("Out-of-range mode must return false", lexReg.isLexerModePredFree(-1));
		assertFalse("Out-of-range mode must return false", lexReg.isLexerModePredFree(99));
		Lexer testLex = makeLexer(lexAtn, CharStreams.fromString("abc"));
		LexerATNSimulator testLsim = new LexerATNSimulator(testLex, lexAtn);
		assertTrue("Default deterministic lexer must be eligible for single-flight",
			ColdDfaSupport.canSingleFlightLexer(testLsim, 0));
		testLsim.optimize_tail_calls = false;
		assertFalse("optimize_tail_calls=false must disable lexer single-flight",
			ColdDfaSupport.canSingleFlightLexer(testLsim, 0));
		testLsim.optimize_tail_calls = true;
		assertFalse("Predicated mode 1 must disable lexer single-flight",
			ColdDfaSupport.canSingleFlightLexer(testLsim, 1));

		// 4. Deterministic 2-thread activation + 8-thread concurrent cold-start single-flight race (zero flake)
		final ATN parAtn = buildMultiDecisionParserAtn(2, true);
		final ATN parLexAtn = buildThreeModeLexerAtn();
		// Deterministically activate multi-thread mode on two distinct threads before the 8-thread race so
		// fast OS scheduling on warm JVMs cannot let Thread 0 finish before Threads 1..7 pass the barrier.
		final java.util.concurrent.atomic.AtomicReference<Throwable> tActivateErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread tActivate = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					CommonTokenStream p1 = streamOf(1, 1, 39);
					TestParser p = makeParser(parAtn, p1);
					ParserATNSimulator sim = new ParserATNSimulator(p, parAtn);
					p.setInterpreter(sim);
					assertEquals(1, sim.adaptivePredict(p1, 0, ParserRuleContext.emptyContext()));
					CharStream cs = CharStreams.fromString("abc");
					Lexer lex = makeLexer(parLexAtn, cs);
					LexerATNSimulator lsim = new LexerATNSimulator(lex, parLexAtn);
					lex.setInterpreter(lsim);
					assertTrue(lsim.match(cs, 0) != Token.EOF);
				}
				catch (Throwable t) {
					tActivateErr.set(t);
				}
			}
		});
		tActivate.start();
		tActivate.join(15_000L);
		assertFalse("tActivate thread hung", tActivate.isAlive());
		if (tActivateErr.get() != null) {
			throw new AssertionError("tActivate failed", tActivateErr.get());
		}
		parAtn.decisionToDFA[0].clear();
		parLexAtn.modeToDFA[0].clear();
		// Second distinct thread (test thread) enters cold start -> deterministically flips multiThreadActive.
		{
			CommonTokenStream p1 = streamOf(1, 1, 39);
			TestParser p = makeParser(parAtn, p1);
			ParserATNSimulator sim = new ParserATNSimulator(p, parAtn);
			p.setInterpreter(sim);
			assertEquals(1, sim.adaptivePredict(p1, 0, ParserRuleContext.emptyContext()));
			CharStream cs = CharStreams.fromString("abc");
			Lexer lex = makeLexer(parLexAtn, cs);
			LexerATNSimulator lsim = new LexerATNSimulator(lex, parLexAtn);
			lex.setInterpreter(lsim);
			assertTrue(lsim.match(cs, 0) != Token.EOF);
		}
		assertTrue("2 distinct threads entering parser cold start must activate ColdEdgeSingleFlight",
			parAtn.optRegistry.singleFlight.isMultiThreadActive());
		assertTrue("2 distinct threads entering deterministic lexer cold start must activate ColdEdgeSingleFlight",
			parLexAtn.optRegistry.singleFlight.isMultiThreadActive());
		// Reset DFAs (keeping singleFlight active) so all 8 threads hit real single-flight contention simultaneously.
		for (DFA d : parAtn.decisionToDFA) {
			d.clear();
		}
		parLexAtn.modeToDFA[0].clear();
		final int threads = 8;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		boolean poolTerminated = false;
		try {
			List<Future<Integer>> futs = new ArrayList<Future<Integer>>();
			for (int t = 0; t < threads; t++) {
				futs.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() throws Exception {
						CommonTokenStream p1 = streamOf(1, 1, 39);
						CommonTokenStream p2 = streamOf(1, 1, 40);
						CommonTokenStream pp = streamOf(1, 2);
						TestParser p = makeParser(parAtn, p1);
						ParserATNSimulator sim = new ParserATNSimulator(p, parAtn);
						sim.setPredictionMode(PredictionMode.LL);
						p.setInterpreter(sim);

						CharStream cs = CharStreams.fromString("abc def ghi");
						Lexer lex = makeLexer(parLexAtn, cs);
						LexerATNSimulator lsim = new LexerATNSimulator(lex, parLexAtn);
						lex.setInterpreter(lsim);

						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						assertEquals(1, sim.adaptivePredict(p1, 0, ParserRuleContext.emptyContext()));
						assertEquals(2, sim.adaptivePredict(p2, 0, ParserRuleContext.emptyContext()));
						assertEquals(1, sim.adaptivePredict(p1, 1, ParserRuleContext.emptyContext()));
						p.pushPrec(0);
						try {
							assertEquals(1, sim.adaptivePredict(pp, 2, ParserRuleContext.emptyContext()));
						}
						finally {
							p.popPrec();
						}
						int tokCount = 0;
						while (lsim.match(cs, 0) != Token.EOF) {
							tokCount++;
						}
						return Integer.valueOf(tokCount);
					}
				}));
			}
			for (Future<Integer> f : futs) {
				assertEquals(Integer.valueOf(5), f.get(30, java.util.concurrent.TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
			try {
				poolTerminated = pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", poolTerminated);
		assertTrue("8-thread parser cold burst must keep ColdEdgeSingleFlight active",
			parAtn.optRegistry.singleFlight.isMultiThreadActive());
		assertTrue("8-thread deterministic lexer cold burst must keep ColdEdgeSingleFlight active",
			parLexAtn.optRegistry.singleFlight.isMultiThreadActive());

		// 5. Post-flight clearEpoch mismatch check: completeIfEpoch must pass null on stale epoch
		ColdEdgeSingleFlight sfEpochTest = new ColdEdgeSingleFlight();
		DFA d0 = parAtn.decisionToDFA[0];
		int epBefore = d0.getClearEpoch();
		// Force multi-thread activation via a helper thread
		final java.util.concurrent.atomic.AtomicReference<Throwable> activatorErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread activator = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					sfEpochTest.enterOrJoin(d0, null, -1, epBefore);
				}
				catch (Throwable t) {
					activatorErr.set(t);
				}
			}
		});
		activator.start();
		activator.join(15_000L);
		assertFalse("activator thread hung", activator.isAlive());
		if (activatorErr.get() != null) {
			throw new AssertionError("activator failed", activatorErr.get());
		}
		Object lead = sfEpochTest.enterOrJoin(d0, null, -1, epBefore);
		assertTrue(lead instanceof ColdEdgeSingleFlight.InFlight);
		ColdEdgeSingleFlight.InFlight inflight = (ColdEdgeSingleFlight.InFlight) lead;
		d0.clear(); // advance clearEpoch!
		ColdDfaSupport.completeIfEpoch(sfEpochTest, inflight, d0, epBefore, new DFAState(d0, new ATNConfigSet().clone(true)));
		assertNull("Stale-epoch completeIfEpoch must publish null result", inflight.result);
	}

	/**
	 * Builds a heavy parser ATN whose start state {@code s0} has {@code >= 64}
	 * distinct closure configs so {@link ReachComputation#computeTargetState}
	 * engages {@link ColdEdgeSingleFlight} strictly at or above
	 * {@link ColdDfaSupport#MIN_SF_PARSER_EDGE_CONFIGS}.
	 */
	private static ATN buildHeavyClosureParserAtn(int branchesPerAlt) {
		ATN atn = new ATN(ATNType.PARSER, MAX_TOK);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start); atn.addState(stop);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		BasicBlockStartState ds = new BasicBlockStartState(); ds.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; ds.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		atn.addState(ds); atn.addState(end); atn.addState(a1); atn.addState(a2);
		atn.defineDecisionState(ds);
		start.addTransition(new EpsilonTransition(ds));
		ds.addTransition(new EpsilonTransition(a1));
		ds.addTransition(new EpsilonTransition(a2));

		for (int b = 0; b < branchesPerAlt; b++) {
			BasicState b1 = new BasicState(); b1.ruleIndex = 0;
			BasicState b2 = new BasicState(); b2.ruleIndex = 0;
			BasicState m1 = new BasicState(); m1.ruleIndex = 0;
			BasicState m2 = new BasicState(); m2.ruleIndex = 0;
			atn.addState(b1); atn.addState(b2); atn.addState(m1); atn.addState(m2);
			a1.addTransition(new EpsilonTransition(b1));
			a2.addTransition(new EpsilonTransition(b2));
			for (int t = 1; t <= 8; t++) {
				b1.addTransition(new AtomTransition(m1, t));
				b2.addTransition(new AtomTransition(m2, t));
			}
			m1.addTransition(new AtomTransition(end, 39));
			m2.addTransition(new AtomTransition(end, 40));
		}
		end.addTransition(new EpsilonTransition(stop));
		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testReachComputationSingleFlightConfigThreshold() throws Exception {
		// 1. Small source state (< MIN_SF_PARSER_EDGE_CONFIGS): cold edge on Thread 2 must bypass single-flight.
		final ATN smallAtn = buildMultiDecisionParserAtn(1, false);
		{
			CommonTokenStream s1 = streamOf(1, 39);
			TestParser p = makeParser(smallAtn, s1);
			ParserATNSimulator sim = new ParserATNSimulator(p, smallAtn);
			assertEquals(1, sim.adaptivePredict(s1, 0, ParserRuleContext.emptyContext()));
		}
		DFAState smallS0 = smallAtn.decisionToDFA[0].s0.get();
		assertNotNull(smallS0);
		assertTrue("Expected small s0 < 64 configs, got " + smallS0.configs.size(),
			smallS0.configs.size() < ColdDfaSupport.MIN_SF_PARSER_EDGE_CONFIGS);
		assertFalse(smallAtn.optRegistry.singleFlight.isMultiThreadActive());

		final java.util.concurrent.atomic.AtomicReference<Throwable> smallWorkerErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread smallWorker = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					CommonTokenStream s2 = streamOf(2, 40); // cold edge t=2 from already-built small s0
					TestParser p = makeParser(smallAtn, s2);
					ParserATNSimulator sim = new ParserATNSimulator(p, smallAtn);
					assertEquals(2, sim.adaptivePredict(s2, 0, ParserRuleContext.emptyContext()));
				}
				catch (Throwable t) {
					smallWorkerErr.set(t);
				}
			}
		});
		smallWorker.start();
		smallWorker.join(15_000L);
		assertFalse("smallWorker thread hung", smallWorker.isAlive());
		if (smallWorkerErr.get() != null) {
			throw new AssertionError("smallWorker failed", smallWorkerErr.get());
		}
		assertFalse("Cold edge below MIN_SF_PARSER_EDGE_CONFIGS must bypass single-flight",
			smallAtn.optRegistry.singleFlight.isMultiThreadActive());

		// 2. Heavy source state (>= MIN_SF_PARSER_EDGE_CONFIGS): cold edge on Thread 2 MUST engage single-flight,
		//    and an 8-thread cold-edge burst must deduplicate cleanly with identical predictions.
		final ATN heavyAtn = buildHeavyClosureParserAtn(36); // > 72 configs in s0
		{
			CommonTokenStream s1 = streamOf(1, 39);
			TestParser p = makeParser(heavyAtn, s1);
			ParserATNSimulator sim = new ParserATNSimulator(p, heavyAtn);
			assertEquals(1, sim.adaptivePredict(s1, 0, ParserRuleContext.emptyContext()));
		}
		DFAState heavyS0 = heavyAtn.decisionToDFA[0].s0.get();
		assertNotNull(heavyS0);
		assertTrue("Expected heavy s0 >= 64 configs, got " + heavyS0.configs.size(),
			heavyS0.configs.size() >= ColdDfaSupport.MIN_SF_PARSER_EDGE_CONFIGS);
		assertFalse(heavyAtn.optRegistry.singleFlight.isMultiThreadActive());

		final java.util.concurrent.atomic.AtomicReference<Throwable> heavyActivatorErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread heavyActivator = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					CommonTokenStream s2 = streamOf(2, 40); // cold edge t=2 from heavy s0
					TestParser p = makeParser(heavyAtn, s2);
					ParserATNSimulator sim = new ParserATNSimulator(p, heavyAtn);
					assertEquals(2, sim.adaptivePredict(s2, 0, ParserRuleContext.emptyContext()));
				}
				catch (Throwable t) {
					heavyActivatorErr.set(t);
				}
			}
		});
		heavyActivator.start();
		heavyActivator.join(15_000L);
		assertFalse("heavyActivator thread hung", heavyActivator.isAlive());
		if (heavyActivatorErr.get() != null) {
			throw new AssertionError("heavyActivator failed", heavyActivatorErr.get());
		}
		assertTrue("Cold edge at >= MIN_SF_PARSER_EDGE_CONFIGS must engage single-flight",
			heavyAtn.optRegistry.singleFlight.isMultiThreadActive());

		final int threads = 8;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		boolean poolTerminated = false;
		try {
			List<Future<Integer>> futs = new ArrayList<Future<Integer>>();
			for (int i = 0; i < threads; i++) {
				futs.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() throws Exception {
						CommonTokenStream[] streams = new CommonTokenStream[6];
						for (int k = 0; k < 6; k++) {
							streams[k] = streamOf(k + 3, (k % 2 == 0) ? 39 : 40);
						}
						TestParser p = makeParser(heavyAtn, streams[0]);
						ParserATNSimulator sim = new ParserATNSimulator(p, heavyAtn);
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						int sum = 0;
						for (int k = 0; k < 6; k++) {
							int alt = sim.adaptivePredict(streams[k], 0, ParserRuleContext.emptyContext());
							assertEquals((k % 2 == 0) ? 1 : 2, alt);
							sum += alt;
						}
						return Integer.valueOf(sum);
					}
				}));
			}
			for (Future<Integer> f : futs) {
				assertEquals(Integer.valueOf(9), f.get(30, java.util.concurrent.TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
			try {
				poolTerminated = pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", poolTerminated);
	}
}
