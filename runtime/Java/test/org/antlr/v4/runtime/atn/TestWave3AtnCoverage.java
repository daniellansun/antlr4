/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted Wave 3 ATN coverage tests for {@link ShadowFullDFA},
 * {@link ProfilingATNSimulator}, {@link ParserATNSimulator},
 * {@link PrecedenceLL1Analyzer}, {@link LexerStaticFastPathAnalyzer}
 * {@code ModeStartSummary}, {@link ATNCacheSupport}, and
 * {@link ATNStaticSummary}.
 */
public class TestWave3AtnCoverage {

	private static ATN buildChoiceAB() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState rs = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		rs.ruleIndex = 0; stop.ruleIndex = 0; rs.stopState = stop;
		BasicBlockStartState blk = new BasicBlockStartState(); blk.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; blk.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		atn.addState(rs); atn.addState(stop); atn.addState(blk); atn.addState(end);
		atn.addState(a1); atn.addState(a2);
		atn.defineDecisionState(blk);
		rs.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(a1));
		blk.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testShadowFullDfaTryWarmPredictAndGetOrCreateBranches() {
		ATN atn = buildChoiceAB();
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ParserInterpreter parser = new ParserInterpreter("T.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("s"), atn, cts);
		ParserATNSimulator sim = parser.getInterpreter();
		DFA dfa = atn.decisionToDFA[0];
		ParserRuleContext ctx = new ParserRuleContext();
		cts.LA(1);

		// 1. Guard branches in tryWarmPredict
		sim.enable_global_context_dfa = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));
		sim.enable_global_context_dfa = false;

		ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {};
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(subSim, dfa, cts, 0, ctx, false));

		// Non-CommonTokenStream input
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(
			Collections.<Token>singletonList(new CommonToken(1, "a"))));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, bts, 0, ctx, false));

		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));
		sim.reportAmbiguities = false;

		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));
		sim.setPredictionMode(PredictionMode.LL);

		// Negative startIndex & negative decision
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, -1, ctx, false));
		DFA negDfa = new DFA(atn.decisionToState.get(0), -1);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, negDfa, cts, 0, ctx, false));
		assertNull(ShadowFullDFA.getOrCreate(atn, negDfa));

		// shadowFullDfas == null
		atn.shadowFullDfas = null;
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));

		// getOrCreate creates initial table; tryWarmPredict with decision >= length & null slot & stale epoch
		ShadowFullDFA s0 = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(s0);
		assertSame(s0, ShadowFullDFA.getOrCreate(atn, dfa));

		DFA oobDfa = new DFA(atn.decisionToState.get(0), 5);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, oobDfa, cts, 0, ctx, false));
		// Grow existing shadowFullDfas array (covers lines 127-137 copy loop)
		ShadowFullDFA grown = ShadowFullDFA.getOrCreate(atn, oobDfa);
		assertNotNull(grown);
		assertSame(s0, atn.shadowFullDfas.get(0));

		// Null slot in tables
		atn.shadowFullDfas.set(0, null);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));

		// Recreate in existing array (CAS path) & stale clearEpoch
		ShadowFullDFA recreated = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(recreated);
		dfa.clear(); // bumps clearEpoch
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, cts, 0, ctx, false));
		ShadowFullDFA refreshed = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(refreshed);
		assertEquals(dfa.getClearEpoch(), refreshed.clearEpoch);

		// Precedence branches: null parser, negative precedence, and valid precedence >= 0
		StarLoopEntryState pStart = new StarLoopEntryState();
		pStart.atn = atn;
		pStart.precedenceRuleDecision = true;
		DFA precDfa = new DFA(pStart, 0);
		atn.shadowFullDfas.set(0, null);
		assertNotNull(ShadowFullDFA.getOrCreate(atn, precDfa));
		ParserATNSimulator noParserSim = new ParserATNSimulator(atn);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(noParserSim, precDfa, cts, 0, ctx, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, precDfa, cts, 0, ctx, true)); // prec == 0 on stack, empty shadow -> miss
		// Push negative precedence so prec < 0 branch executes
		parser.enterRecursionRule(new ParserRuleContext(), 0, 0, -2);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, precDfa, cts, 0, ctx, true));

		// Concurrent getOrCreate race after clear to exercise CAS contention paths cleanly
		for (int round = 0; round < 20; round++) {
			dfa.clear();
			final ShadowFullDFA[] out = new ShadowFullDFA[2];
			Thread t1 = new Thread(new Runnable() {
				@Override public void run() { out[0] = ShadowFullDFA.getOrCreate(atn, dfa); }
			});
			Thread t2 = new Thread(new Runnable() {
				@Override public void run() { out[1] = ShadowFullDFA.getOrCreate(atn, dfa); }
			});
			t1.start();
			t2.start();
			try {
				t1.join();
				t2.join();
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
			assertNotNull(out[0]);
			assertSame(out[0], out[1]);
		}
	}

	@Test
	public void testProfilingATNSimulatorTryProfileWarmSllAllGuards() {
		ATN atn = buildChoiceAB();
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		ParserInterpreter parser = new ParserInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("s"), atn, cts);
		ProfilingATNSimulator prof = new ProfilingATNSimulator(parser);
		parser.setInterpreter(prof);
		ParserRuleContext ctx = new ParserRuleContext();
		cts.LA(1);

		// Cold DFA -> falls back to adaptivePredictSlow and warms DFA
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));
		// Warm 1-token hit -> exercises tryProfileWarmSll fast path!
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));

		// Guard toggles: optimize_ll1, always_try_local_context, force_global_context, LL_EXACT_AMBIG_DETECTION
		prof.optimize_ll1 = true;
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));
		prof.optimize_ll1 = false;

		prof.always_try_local_context = false;
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));
		prof.always_try_local_context = true;

		prof.force_global_context = true;
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));
		prof.force_global_context = false;

		prof.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(1, prof.adaptivePredict(cts, 0, ctx));
		prof.setPredictionMode(PredictionMode.SLL);

		// Subclass ProfilingATNSimulator -> bypasses fast path
		ProfilingATNSimulator subProf = new ProfilingATNSimulator(parser) {};
		assertEquals(1, subProf.adaptivePredict(cts, 0, ctx));

		// Non-CommonTokenStream input -> bypasses fast path
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(
			Collections.<Token>singletonList(new CommonToken(1, "a"))));
		bts.LA(1);
		assertEquals(1, prof.adaptivePredict(bts, 0, ctx));
	}

	@Test
	public void testParserATNSimulatorWarmMultiAndStaticNoViableAlt() {
		// 2-token choice: alt 1 = A B, alt 2 = A C (exercises execDFASllWarmMulti + adaptivePredictAfterLl1!)
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState rs = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		rs.ruleIndex = 0; stop.ruleIndex = 0; rs.stopState = stop;
		BasicBlockStartState blk = new BasicBlockStartState();
		blk.ruleIndex = 0;
		BlockEndState end = new BlockEndState();
		end.ruleIndex = 0;
		blk.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a1b = new BasicState(); a1b.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		BasicState a2c = new BasicState(); a2c.ruleIndex = 0;
		atn.addState(rs); atn.addState(stop); atn.addState(blk); atn.addState(end);
		atn.addState(a1); atn.addState(a1b); atn.addState(a2); atn.addState(a2c);
		atn.defineDecisionState(blk);
		rs.addTransition(new EpsilonTransition(blk));
		blk.addTransition(new EpsilonTransition(a1));
		blk.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(end, 2));
		a2.addTransition(new AtomTransition(a2c, 1));
		a2c.addTransition(new AtomTransition(end, 3));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();

		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(3, "c"))));
		ParserInterpreter parser = new ParserInterpreter("M2.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Collections.singletonList("s"), atn, cts);
		ParserATNSimulator sim = parser.getInterpreter();
		sim.setPredictionMode(PredictionMode.SLL);
		ParserRuleContext ctx = new ParserRuleContext();

		// Cold -> builds 2-token SLL DFA
		assertEquals(2, sim.adaptivePredict(cts, 0, ctx));
		// Warm 2-token hit via adaptivePredictAfterLl1 -> execDFASllWarmMulti!
		assertEquals(2, sim.adaptivePredict(cts, 0, ctx));

		// Non-CommonTokenStream warm 2-token hit (covers execDFASllWarmMulti fallback line)
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(3, "c"))));
		assertEquals(2, sim.adaptivePredict(bts, 0, ctx));

		// Concurrent DFA.clear() race simulation: exact CommonTokenStream whose TokenSource clears
		// multiDfa when execDFASllWarmMulti fetches token 2 and returns a custom Token (forcing
		// nextOnChannelIndexAndType < 0L -> fallbackWarmStart -> execDFASllWarmSlow(kind == 1, s == null)
		// -> adaptivePredictSlow with ZERO NullPointerException!).
		final DFA multiDfa = atn.decisionToDFA[0];
		final org.antlr.v4.runtime.TokenSource racingSource = new org.antlr.v4.runtime.TokenSource() {
			private int n;
			@Override
			public Token nextToken() {
				if (n == 0) {
					n++;
					return new CommonToken(1, "a");
				}
				if (n == 1) {
					n++;
					multiDfa.clear();
					return new Token() {
						@Override public String getText() { return "c"; }
						@Override public int getType() { return 3; }
						@Override public int getLine() { return 1; }
						@Override public int getCharPositionInLine() { return 1; }
						@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
						@Override public int getTokenIndex() { return 1; }
						@Override public int getStartIndex() { return 1; }
						@Override public int getStopIndex() { return 1; }
						@Override public org.antlr.v4.runtime.TokenSource getTokenSource() { return null; }
						@Override public org.antlr.v4.runtime.CharStream getInputStream() { return null; }
					};
				}
				return new CommonToken(Token.EOF, "<EOF>");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public org.antlr.v4.runtime.CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "race"; }
			@Override public void setTokenFactory(org.antlr.v4.runtime.TokenFactory factory) { }
			@Override public org.antlr.v4.runtime.TokenFactory getTokenFactory() { return org.antlr.v4.runtime.CommonTokenFactory.DEFAULT; }
		};
		CommonTokenStream raceCts = new CommonTokenStream(racingSource);
		assertEquals(1, raceCts.LA(1)); // loads token 0 ("a") while multiDfa.s0 is still warm!
		assertEquals(2, sim.adaptivePredict(raceCts, 0, ctx));
		assertNotNull(multiDfa.s0.get());

		// Also exercise LexerStaticFastPathAnalyzer 3-arg computeStaticFastSkipAndHidden overload directly
		ATN tinyLex = new ATN(ATNType.LEXER, 2);
		TokensStartState tStart = new TokensStartState();
		tStart.ruleIndex = -1;
		tinyLex.addState(tStart);
		tinyLex.ruleToStartState = new RuleStartState[0];
		tinyLex.ruleToStopState = new RuleStopState[0];
		tinyLex.ruleToTokenType = new int[0];
		tinyLex.defineMode("DEFAULT_MODE", tStart);
		tinyLex.clearDFA();
		LexerATNSimulator tinySim = new LexerATNSimulator(tinyLex);
		org.antlr.v4.runtime.dfa.DFAState tinyDs0 = new org.antlr.v4.runtime.dfa.DFAState(tinyLex.modeToDFA[0], new ATNConfigSet());
		LexerStaticFastPathAnalyzer.computeStaticFastSkipAndHidden(tinySim, tinyLex.modeToDFA[0], tinyDs0);

		// Direct ThreadScratchPool platform acquire/release round-trip (bootstrap Object[] slot, zero ClassLoader leak)
		ThreadScratchPool.ThreadScratch ts = ThreadScratchPool.acquirePlatform();
		assertNotNull(ts);
		ThreadScratchPool.releasePlatform(ts);
		assertSame(ts, ThreadScratchPool.acquirePlatform());
		ThreadScratchPool.releasePlatform(ts);

		// adaptivePredictInternal warm-SLL hit (optimize_ll1=false)
		sim.optimize_ll1 = false;
		assertEquals(2, sim.adaptivePredict(cts, 0, ctx));
		sim.optimize_ll1 = true;

		// Warm 2-token miss on unseen second token (A A -> syntax error / ERROR edge)
		CommonTokenStream badCts = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(1, "a"))));
		badCts.LA(1);
		try {
			sim.adaptivePredict(badCts, 0, ctx);
			fail("Expected NoViableAltException");
		}
		catch (NoViableAltException expected) {
			// expected
		}

		// ATNCacheSupport.createStaticNoViableAlt on base simulator & subclass & out-of-range decision
		parser.setState(blk.stateNumber);
		NoViableAltException baseEx = ATNCacheSupport.createStaticNoViableAlt(sim, badCts, 0, null);
		assertNotNull(baseEx.getExpectedTokens());
		NoViableAltException oobEx = ATNCacheSupport.createStaticNoViableAlt(sim, badCts, 99, ctx);
		assertNotNull(oobEx);
		ParserATNSimulator subSim = new ParserATNSimulator(parser, atn) {};
		NoViableAltException subEx = ATNCacheSupport.createStaticNoViableAlt(subSim, badCts, 0, ctx);
		assertNotNull(subEx);

		// ATNStaticSummary lazy getStateNextTokens
		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		IntervalSet nextToks = summary.getStateNextTokens(blk.stateNumber);
		assertTrue(nextToks.contains(1));
		// Second call hits already-computed stateNextBits cache
		assertEquals(nextToks, summary.getStateNextTokens(blk.stateNumber));
	}

	@Test
	public void testLexerModeStartSummaryCacheAcrossClearDfaAndEpochInvalidation() {
		// Lexer with skip [ \t]+ and hidden [\n]+ to exercise both skip & hidden in ModeStartSummary
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		RuleStartState r0 = new RuleStartState(); RuleStopState s0 = new RuleStopState();
		r0.ruleIndex = 0; s0.ruleIndex = 0; r0.stopState = s0;
		BasicState idM = new BasicState(); idM.ruleIndex = 0;
		atn.addState(r0); atn.addState(s0); atn.addState(idM);
		start.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new RangeTransition(idM, 'a', 'z'));
		idM.addTransition(new RangeTransition(idM, 'a', 'z'));
		idM.addTransition(new EpsilonTransition(s0));

		RuleStartState r1 = new RuleStartState(); RuleStopState s1 = new RuleStopState();
		r1.ruleIndex = 1; s1.ruleIndex = 1; r1.stopState = s1;
		BasicState wsM = new BasicState(); wsM.ruleIndex = 1;
		BasicState wsA = new BasicState(); wsA.ruleIndex = 1;
		atn.addState(r1); atn.addState(s1); atn.addState(wsM); atn.addState(wsA);
		start.addTransition(new EpsilonTransition(r1));
		IntervalSet spTab = IntervalSet.of(' ', ' '); spTab.add('\t');
		r1.addTransition(new SetTransition(wsM, spTab));
		wsM.addTransition(new SetTransition(wsM, spTab));
		wsM.addTransition(new ActionTransition(wsA, 1, 0, false));
		wsA.addTransition(new EpsilonTransition(s1));

		RuleStartState r2 = new RuleStartState(); RuleStopState s2 = new RuleStopState();
		r2.ruleIndex = 2; s2.ruleIndex = 2; r2.stopState = s2;
		BasicState nlM = new BasicState(); nlM.ruleIndex = 2;
		BasicState nlA = new BasicState(); nlA.ruleIndex = 2;
		atn.addState(r2); atn.addState(s2); atn.addState(nlM); atn.addState(nlA);
		start.addTransition(new EpsilonTransition(r2));
		IntervalSet ff = IntervalSet.of('\f', '\f');
		r2.addTransition(new SetTransition(nlM, ff));
		nlM.addTransition(new SetTransition(nlM, ff));
		nlM.addTransition(new ActionTransition(nlA, 2, 1, false));
		nlA.addTransition(new EpsilonTransition(s2));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2 };
		atn.ruleToStopState = new RuleStopState[] { s0, s1, s2 };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN) };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();

		// Pass 1: populates atn.lexerModeStartSummaries[0]
		LexerInterpreter l1 = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS", "FF"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(" \f abc"));
		assertEquals(3, l1.nextToken().getType()); // HIDDEN '\f'
		assertEquals(1, l1.nextToken().getType()); // ID 'abc'
		assertNotNull(atn.lexerModeStartSummaries);
		assertEquals((1L << ' ') | (1L << '\t'), atn.modeToDFA[0].getFastSkipLo());
		assertEquals(1L << '\f', atn.modeToDFA[0].getFastHiddenLo());

		// Pass 2 after clearDFA(): hits ModeStartSummary O(1) cache!
		atn.clearDFA();
		assertEquals(0L, atn.modeToDFA[0].getFastSkipLo());
		LexerInterpreter l2 = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS", "FF"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(" \f def"));
		assertEquals(3, l2.nextToken().getType());
		assertEquals(1, l2.nextToken().getType());
		assertEquals((1L << ' ') | (1L << '\t'), atn.modeToDFA[0].getFastSkipLo());
		assertEquals(1L << '\f', atn.modeToDFA[0].getFastHiddenLo());

		// Pass 3 after invalidateClosureTables(): cache invalidated and recomputed cleanly!
		atn.invalidateClosureTables();
		assertNull(atn.lexerModeStartSummaries);
		atn.clearDFA();
		LexerInterpreter l3 = new LexerInterpreter("L.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS", "FF"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(" ghi"));
		assertEquals(1, l3.nextToken().getType());
		assertNotNull(atn.lexerModeStartSummaries);
	}

	@Test
	public void testPrecedenceLl1AnalyzerSinglePassAndNestedPrecBranches() {
		// Build a precedence ATN containing:
		//  - alt 0: direct non-epsilon transition Atom(1)
		//  - alt 1: PrecedencePredicateTransition(prec=3) -> Atom(2) (no nested depth-0 prec)
		//  - alt 2: PrecedencePredicateTransition(prec=5) -> PrecedencePredicateTransition(prec=2) -> Atom(3) (nested depth-0 prec!)
		//  - alt 3: RuleTransition to nullable helper rule r1 followed by Atom(4)
		//  - alt 4: PrecedencePredicateTransition(prec=5) -> RuleTransition(nullable r1, y) -> PrecedencePredicateTransition(prec=2) -> Atom(6)
		//           (verifies reachesDepthZeroPrecedence follows nullable RuleTransition.followState so rows 3..5 stay 0!)
		//  - alt 5: PrecedencePredicateTransition(prec=Integer.MAX_VALUE) -> Atom(7) (no int overflow in prec+1!)
		ATN atn = new ATN(ATNType.PARSER, 7);
		RuleStartState r0 = new RuleStartState(); RuleStopState r0Stop = new RuleStopState();
		r0.ruleIndex = 0; r0Stop.ruleIndex = 0; r0.stopState = r0Stop; r0.isPrecedenceRule = true;

		RuleStartState r1 = new RuleStartState(); RuleStopState r1Stop = new RuleStopState();
		r1.ruleIndex = 1; r1Stop.ruleIndex = 1; r1.stopState = r1Stop;

		StarLoopEntryState star = new StarLoopEntryState();
		star.ruleIndex = 0; star.precedenceRuleDecision = true;
		StarBlockStartState sb = new StarBlockStartState(); sb.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0; sb.endState = bend;
		StarLoopbackState lb = new StarLoopbackState();
		lb.ruleIndex = 0;
		LoopEndState lend = new LoopEndState(); lend.ruleIndex = 0; lend.loopBackState = lb;
		star.loopBackState = lb;

		BasicState t1 = new BasicState(); t1.ruleIndex = 0;
		BasicState t2 = new BasicState(); t2.ruleIndex = 0;
		BasicState t3a = new BasicState(); t3a.ruleIndex = 0;
		BasicState t3b = new BasicState(); t3b.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 0;
		BasicState t5a = new BasicState(); t5a.ruleIndex = 0;
		BasicState t5Follow = new BasicState(); t5Follow.ruleIndex = 0;
		BasicState t5After = new BasicState(); t5After.ruleIndex = 0;
		BasicState t6 = new BasicState(); t6.ruleIndex = 0;

		for (ATNState st : Arrays.asList(r0, r0Stop, r1, r1Stop, star, sb, bend, lend, lend.loopBackState,
				t1, t2, t3a, t3b, r1Follow, t5a, t5Follow, t5After, t6)) {
			atn.addState(st);
		}
		atn.defineDecisionState(star);
		atn.defineDecisionState(sb);

		r0.addTransition(new EpsilonTransition(star));
		star.addTransition(new EpsilonTransition(sb));
		star.addTransition(new EpsilonTransition(lend));
		lend.addTransition(new EpsilonTransition(r0Stop));
		bend.addTransition(new EpsilonTransition(lend.loopBackState));
		lend.loopBackState.addTransition(new EpsilonTransition(star));

		// sb alts
		sb.addTransition(new AtomTransition(t1, 1));
		t1.addTransition(new EpsilonTransition(bend));

		sb.addTransition(new PrecedencePredicateTransition(t2, 3));
		t2.addTransition(new AtomTransition(bend, 2));

		sb.addTransition(new PrecedencePredicateTransition(t3a, 5));
		t3a.addTransition(new PrecedencePredicateTransition(t3b, 2));
		t3b.addTransition(new AtomTransition(bend, 3));

		sb.addTransition(new RuleTransition(r1, 1, 0, r1Follow));
		r1Follow.addTransition(new AtomTransition(bend, 4));

		// alt 4: PrecPred(5) -> RuleTransition(nullable r1, t5Follow) -> PrecPred(2) -> Atom(6)
		sb.addTransition(new PrecedencePredicateTransition(t5a, 5));
		t5a.addTransition(new RuleTransition(r1, 1, 0, t5Follow));
		t5Follow.addTransition(new PrecedencePredicateTransition(t5After, 2));
		t5After.addTransition(new AtomTransition(bend, 6));

		// alt 5: PrecPred(Integer.MAX_VALUE) -> Atom(7)
		sb.addTransition(new PrecedencePredicateTransition(t6, Integer.MAX_VALUE));
		t6.addTransition(new AtomTransition(bend, 7));

		// r1 is nullable and also matches token 5
		r1.addTransition(new EpsilonTransition(r1Stop));
		r1.addTransition(new AtomTransition(r1Stop, 5));

		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.clearDFA();

		ATNStaticSummary summary = atn.getStaticSummary();
		assertNotNull(summary);
		ATN.PrecedenceTable[] tables = summary.sharedPrecedenceTemplates();
		assertNotNull(tables);
		// Decision 1 is sb (precedence-aware inner block)
		assertEquals(1, atn.cachedPrecedenceAlt(1, 0, 1));
		assertEquals(2, atn.cachedPrecedenceAlt(1, 3, 2));
		assertEquals(0, atn.cachedPrecedenceAlt(1, 4, 2));
		assertEquals(3, atn.cachedPrecedenceAlt(1, 2, 3));
		assertEquals(0, atn.cachedPrecedenceAlt(1, 3, 3));
		assertEquals(4, atn.cachedPrecedenceAlt(1, 0, 4));
		// alt 4 (token 6): active at prec 0..2, MUST be 0 (not over-stamped!) at prec 3..5!
		assertEquals(5, atn.cachedPrecedenceAlt(1, 2, 6));
		assertEquals(0, atn.cachedPrecedenceAlt(1, 3, 6));
		assertEquals(0, atn.cachedPrecedenceAlt(1, 5, 6));
		// alt 5 (token 7, Integer.MAX_VALUE prec): valid across all rows without int wrap!
		assertEquals(6, atn.cachedPrecedenceAlt(1, 0, 7));
		assertEquals(6, atn.cachedPrecedenceAlt(1, 5, 7));
	}
}
