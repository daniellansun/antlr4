/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.antlr.v4.runtime.ParserTestSupport.MiniParser;
import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.tokAt;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated runtime tests covering {@link ATNStaticSummary#probeStateSync},
 * {@link DefaultErrorStrategy} fast-sync hooks, {@link ParserATNSimulator#tryFastSll},
 * {@code execDFASllWarmMulti} EOF-cycle fallback, and {@code ShadowFullDFA}
 * flat return-state tables &amp; concurrency.
 */
public class TestRuntimeSyncAndShadowFullDfa {

	private static ATN buildCleanSyncRuleAtn(int maxTokenType, boolean nullable, boolean acceptEof, int... acceptedTokens) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		RuleStartState start = addState(atn, new RuleStartState(), 0);
		RuleStopState stop = addState(atn, new RuleStopState(), 0);
		BasicState dec = addState(atn, new BasicState(), 0);
		start.stopState = stop;
		start.addTransition(new EpsilonTransition(dec));
		for (int tok : acceptedTokens) {
			BasicState branch = addState(atn, new BasicState(), 0);
			dec.addTransition(new EpsilonTransition(branch));
			branch.addTransition(new AtomTransition(stop, tok));
		}
		if (acceptEof) {
			BasicState eofBranch = addState(atn, new BasicState(), 0);
			dec.addTransition(new EpsilonTransition(eofBranch));
			eofBranch.addTransition(new AtomTransition(stop, Token.EOF));
		}
		if (nullable) {
			dec.addTransition(new EpsilonTransition(stop));
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		return atn;
	}

	@Test
	public void testProbeStateSyncStridesAndDefaultErrorStrategySyncFastHooks() {
		// 1. ATNStaticSummary.probeStateSync across word strides 1, 2, 3 with eofBit collision guard
		int[] maxTokens = { 10, 109, 170 };
		int[][] accepted = {
			{ 1, 7, 10 },
			{ 1, 63, 64, 65, 109 },
			{ 1, 63, 64, 127, 128, 170 }
		};
		for (int idx = 0; idx < maxTokens.length; idx++) {
			int maxTok = maxTokens[idx];
			int[] toks = accepted[idx];
			for (boolean nullable : new boolean[] { false, true }) {
				ATN atn = buildCleanSyncRuleAtn(maxTok, nullable, true, toks);
				ATNStaticSummary summary = atn.getStaticSummary();
				assertEquals(idx + 1, summary.getWordStride());
				int decState = 2;
				int miss = nullable ? 0 : -1;
				assertEquals(1, summary.probeStateSync(decState, toks[0]));
				for (int tok : toks) {
					assertEquals(1, summary.probeStateSync(decState, tok));
				}
				assertEquals(1, summary.probeStateSync(decState, Token.EOF));
				assertEquals("eofBit numeric collision guard", miss, summary.probeStateSync(decState, maxTok + 1));
				assertEquals(miss, summary.probeStateSync(decState, 0));
				assertEquals(miss, summary.probeStateSync(decState, Token.EPSILON));
				assertEquals(miss, summary.probeStateSync(decState, 2));
				if (maxTok >= 66) {
					assertEquals(miss, summary.probeStateSync(decState, 66));
				}
				if (maxTok >= 129) {
					assertEquals(miss, summary.probeStateSync(decState, 129));
				}
				assertEquals(-1, summary.probeStateSync(-1, toks[0]));
				assertEquals(-1, summary.probeStateSync(999, toks[0]));
			}
		}

		// 2. DefaultErrorStrategy syncFast/tryFastSync & DefaultErrorStrategySupport override hooks
		ATN atn = new ATN(ATNType.PARSER, 109);
		RuleStartState start0 = addState(atn, new RuleStartState(), 0);
		RuleStopState stop0 = addState(atn, new RuleStopState(), 0);
		BasicState invoke0 = addState(atn, new BasicState(), 0);
		BasicState follow0 = addState(atn, new BasicState(), 0);
		RuleStartState start1 = addState(atn, new RuleStartState(), 1);
		RuleStopState stop1 = addState(atn, new RuleStopState(), 1);
		BasicState dec1 = addState(atn, new BasicState(), 1);
		BasicState branch65 = addState(atn, new BasicState(), 1);
		start0.stopState = stop0;
		start1.stopState = stop1;
		start0.addTransition(new EpsilonTransition(invoke0));
		invoke0.addTransition(new RuleTransition(start1, 1, 0, follow0));
		follow0.addTransition(new AtomTransition(stop0, 90));
		start1.addTransition(new EpsilonTransition(dec1));
		dec1.addTransition(new EpsilonTransition(branch65));
		dec1.addTransition(new EpsilonTransition(stop1));
		branch65.addTransition(new AtomTransition(stop1, 65));
		atn.ruleToStartState = new RuleStartState[] { start0, start1 };
		atn.ruleToStopState = new RuleStopState[] { stop0, stop1 };

		List<Token> toks = Arrays.<Token>asList(
			new CommonToken(65, "tok65"),
			new LexerTestSupport.NonWritableToken(90, Token.DEFAULT_CHANNEL, "custom90", 1),
			new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		MiniParser p = new MiniParser(cts, atn, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "r0", "r1" }, false, true);
		DefaultErrorStrategy des = (DefaultErrorStrategy) p.getErrorHandler();
		ParserRuleContext ctx0 = new ParserRuleContext(null, -1);
		ParserRuleContext ctx1 = new ParserRuleContext(ctx0, invoke0.stateNumber);
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);

		cts.clearCachedLT1();
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));
		assertSame(toks.get(0), cts.LT(1));
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		cts.consume();
		assertSame(toks.get(1), cts.LT(1));
		assertEquals(90, des.syncFast(p));
		assertSame(ctx1, des.nextTokensContext);
		assertEquals(dec1.stateNumber, des.nextTokensState);
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		assertTrue(des.getErrorRecoverySet(p).contains(90));
		final int[] stopHookCalls = new int[1];
		DefaultErrorStrategy customStop = new DefaultErrorStrategy() {
			@Override protected int findRecoveryStopToken(Parser r, RuleContext ctx) {
				stopHookCalls[0]++;
				return 77;
			}
		};
		assertEquals(IntervalSet.of(77), customStop.getErrorRecoverySet(p));
		assertEquals(1, stopHookCalls[0]);

		final boolean[] constructed = new boolean[1];
		DefaultErrorStrategy customMissing = new DefaultErrorStrategy() {
			@Override protected Token constructToken(TokenSource ts, int tt, String txt, Token cur) {
				constructed[0] = true;
				return super.constructToken(ts, tt, txt, cur);
			}
		};
		assertEquals(65, customMissing.getMissingSymbol(p).getType());
		assertTrue(constructed[0]);

		p.setInputStream(new BufferedTokenStream(new ListTokenSource(toks)));
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));

		final int[] customLaCalls = new int[1];
		p.setInputStream(new BufferedTokenStream(new ListTokenSource(toks)) {
			@Override public int LA(int i) {
				customLaCalls[0]++;
				return super.LA(i);
			}
		});
		p._ctx = ctx1;
		p.setState(dec1.stateNumber);
		assertEquals(65, des.syncFast(p));
		assertTrue(des.tryFastSync(p, dec1.stateNumber));
		assertEquals(2, customLaCalls[0]);
	}

	@Test
	public void testParserAtnSimulatorTryFastSllAndWarmMultiEofCycleFallback() {
		// 1. tryFastSll compound predicates without decision tree (AND, OR, ctx-dependent fallback)
		ATN predAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ps = addState(predAtn, new RuleStartState(), 0);
		BasicBlockStartState pdec = addState(predAtn, new BasicBlockStartState(), 0);
		BlockEndState pend = addState(predAtn, new BlockEndState(), 0);
		RuleStopState pstop = addState(predAtn, new RuleStopState(), 0);
		BasicState a1 = addState(predAtn, new BasicState(), 0);
		BasicState a1b = addState(predAtn, new BasicState(), 0);
		BasicState a2 = addState(predAtn, new BasicState(), 0);
		BasicState a2b = addState(predAtn, new BasicState(), 0);
		ps.stopState = pstop;
		pdec.endState = pend;
		pend.startState = pdec;
		ps.addTransition(new EpsilonTransition(pdec));
		pdec.addTransition(new EpsilonTransition(a1));
		pdec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new PredicateTransition(a1b, 0, 0, false));
		a1b.addTransition(new AtomTransition(pend, 1));
		a2.addTransition(new PredicateTransition(a2b, 0, 1, false));
		a2b.addTransition(new AtomTransition(pend, 1));
		pend.addTransition(new EpsilonTransition(pstop));
		predAtn.defineDecisionState(pdec);
		predAtn.ruleToStartState = new RuleStartState[] { ps };
		predAtn.ruleToStopState = new RuleStopState[] { pstop };
		predAtn.clearDFA();

		CommonTokenStream pIn = ParserTestSupport.streamOfTypes(1);
		pIn.LA(1);
		MiniParser predParser = new MiniParser(pIn, predAtn, true) {
			@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) { return true; }
		};
		ParserATNSimulator predSim = new ParserATNSimulator(predParser, predAtn);
		predSim.optimize_ll1 = false;
		predSim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, predSim.adaptivePredict(pIn, 0, ParserRuleContext.emptyContext(), false));
		DFAState accept = predAtn.decisionToDFA[0].s0.get();
		if (accept == null || accept.predicates == null) {
			for (DFAState s : predAtn.decisionToDFA[0].states.values()) {
				if (s.predicates != null) {
					accept = s;
					break;
				}
			}
		}
		assertNotNull(accept);
		accept.setPredTree(null);
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate dep = new SemanticContext.Predicate(0, 0, true);
		accept.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.and(p0, p1), 1) };
		pIn.seek(0);
		assertEquals(1, predSim.tryFastSll(pIn, 0));
		accept.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.or(p0, p1), 1) };
		pIn.seek(0);
		assertEquals(1, predSim.tryFastSll(pIn, 0));
		accept.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.and(dep, p1), 1) };
		pIn.seek(0);
		assertEquals(0, predSim.tryFastSll(pIn, 0));

		// 2. tryFastSll gives up on non-CommonToken + execDFASllWarmMulti EOF-cycle fallback
		ATN multiAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState ms = addState(multiAtn, new RuleStartState(), 0);
		RuleStopState mstop = addState(multiAtn, new RuleStopState(), 0);
		BasicBlockStartState mdec = addState(multiAtn, new BasicBlockStartState(), 0);
		BlockEndState mend = addState(multiAtn, new BlockEndState(), 0);
		BasicState m1a = addState(multiAtn, new BasicState(), 0);
		BasicState m1b = addState(multiAtn, new BasicState(), 0);
		BasicState m2a = addState(multiAtn, new BasicState(), 0);
		BasicState m2b = addState(multiAtn, new BasicState(), 0);
		ms.stopState = mstop;
		mdec.endState = mend;
		mend.startState = mdec;
		ms.addTransition(new EpsilonTransition(mdec));
		mdec.addTransition(new EpsilonTransition(m1a));
		mdec.addTransition(new EpsilonTransition(m2a));
		m1a.addTransition(new AtomTransition(m1b, 1));
		m1b.addTransition(new AtomTransition(mend, 2));
		m2a.addTransition(new AtomTransition(m2b, 1));
		m2b.addTransition(new AtomTransition(mend, Token.EOF));
		mend.addTransition(new EpsilonTransition(mstop));
		multiAtn.defineDecisionState(mdec);
		multiAtn.ruleToStartState = new RuleStartState[] { ms };
		multiAtn.ruleToStopState = new RuleStopState[] { mstop };
		multiAtn.clearDFA();

		ParserATNSimulator mSim = new ParserATNSimulator(multiAtn);
		mSim.optimize_ll1 = false;
		mSim.setPredictionMode(PredictionMode.SLL);
		ParserRuleContext ctx = new ParserRuleContext(null, -1);
		CommonTokenStream s12a = ParserTestSupport.streamOfTypes(1, 2);
		s12a.LA(1);
		CommonTokenStream s1a = ParserTestSupport.streamOfTypes(1);
		s1a.LA(1);
		CommonTokenStream s12b = ParserTestSupport.streamOfTypes(1, 2);
		s12b.LA(1);
		CommonTokenStream s1b = ParserTestSupport.streamOfTypes(1);
		s1b.LA(1);
		assertEquals(1, mSim.adaptivePredict(s12a, 0, ctx));
		assertEquals(2, mSim.adaptivePredict(s1a, 0, ctx));
		assertEquals(1, mSim.adaptivePredict(s12b, 0, ctx));
		assertEquals(2, mSim.adaptivePredict(s1b, 0, ctx));

		CommonTokenStream broken = ParserTestSupport.streamOfTokens(tokAt(1, "a", 0),
			new LexerTestSupport.NonWritableToken(2, Token.DEFAULT_CHANNEL, "b", 1));
		broken.LA(1);
		assertEquals(0, mSim.tryFastSll(broken, 0));

		// Synthesize 2-state EOF cycle in warm DFA -> sawEof -> fallbackWarmStart terminates cleanly
		DFA dfa = multiAtn.decisionToDFA[0];
		DFAState d1 = dfa.s0.get().getTarget(1);
		DFAState loopState = new DFAState(dfa, d1.configs);
		d1.setTarget(Token.EOF, loopState);
		loopState.setTarget(Token.EOF, loopState);
		try {
			CommonTokenStream sLoop = ParserTestSupport.streamOfTypes(1);
			sLoop.LA(1);
			mSim.adaptivePredict(sLoop, 0, ctx);
		}
		catch (NoViableAltException expected) {
		}
	}

	@Test
	public void testShadowFullDfaFlatInvokingReturnStatesTailCallsInvalidationAndConcurrency() throws Exception {
		final ATN atn = new ATN(ATNType.PARSER, 5);
		RuleStartState s0 = addState(atn, new RuleStartState(), 0);
		RuleStopState e0 = addState(atn, new RuleStopState(), 0);
		BasicState inv0 = addState(atn, new BasicState(), 0);
		BasicState fol0 = addState(atn, new BasicState(), 0);
		RuleStartState s1 = addState(atn, new RuleStartState(), 1);
		RuleStopState e1 = addState(atn, new RuleStopState(), 1);
		BasicState inv1 = addState(atn, new BasicState(), 1);
		BasicState fol1 = addState(atn, new BasicState(), 1);
		RuleStartState s2 = addState(atn, new RuleStartState(), 2);
		RuleStopState e2 = addState(atn, new RuleStopState(), 2);
		BasicBlockStartState dec = addState(atn, new BasicBlockStartState(), 2);
		BlockEndState bend = addState(atn, new BlockEndState(), 2);
		BasicState a1 = addState(atn, new BasicState(), 2);
		BasicState a2 = addState(atn, new BasicState(), 2);
		BasicState a2b = addState(atn, new BasicState(), 2);
		s0.stopState = e0;
		s1.stopState = e1;
		s2.stopState = e2;
		dec.endState = bend;
		atn.defineDecisionState(dec);

		s0.addTransition(new EpsilonTransition(inv0));
		inv0.addTransition(new RuleTransition(s2, 2, 0, fol0));
		fol0.addTransition(new AtomTransition(e0, 3));

		s1.addTransition(new EpsilonTransition(inv1));
		RuleTransition rtTail = new RuleTransition(s2, 2, 0, fol1);
		rtTail.tailCall = true;
		rtTail.optimizedTailCall = true;
		inv1.addTransition(rtTail);
		fol1.addTransition(new AtomTransition(e1, 4));

		s2.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(bend, 1));
		a2.addTransition(new AtomTransition(a2b, 1));
		a2b.addTransition(new AtomTransition(bend, 2));
		bend.addTransition(new EpsilonTransition(e2));

		BasicBlockStartState dec1 = addState(atn, new BasicBlockStartState(), 2);
		BlockEndState bend1 = addState(atn, new BlockEndState(), 2);
		dec1.endState = bend1;
		atn.defineDecisionState(dec1);
		dec1.addTransition(new AtomTransition(bend1, 1));
		dec1.addTransition(new AtomTransition(bend1, 2));

		atn.ruleToStartState = new RuleStartState[] { s0, s1, s2 };
		atn.ruleToStopState = new RuleStopState[] { e0, e1, e2 };
		atn.clearDFA();

		final List<Token> inpA = Arrays.<Token>asList(new CommonToken(1, "t1"), new CommonToken(3, "t3"), new CommonToken(Token.EOF, "<EOF>"));
		final List<Token> inpB = Arrays.<Token>asList(
			new CommonToken(1, "t1"), new CommonToken(2, "t2"), new CommonToken(3, "t3"), new CommonToken(Token.EOF, "<EOF>"));
		final ParserRuleContext ctxNormal = new ParserRuleContext(new ParserRuleContext(null, -1), inv0.stateNumber);
		final ParserRuleContext ctxTail = new ParserRuleContext(ctxNormal, inv1.stateNumber);
		final ParserRuleContext ctxOrphanTail = new ParserRuleContext(null, inv1.stateNumber);
		final String[] rules = { "r0", "r1", "r2" };

		MiniParser p = new MiniParser(new CommonTokenStream(new ListTokenSource(inpA)), atn, VocabularyImpl.EMPTY_VOCABULARY, rules, false, true);
		ParserATNSimulator sim = p.getInterpreter();
		sim.setPredictionMode(PredictionMode.LL);
		sim.optimize_tail_calls = true;

		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(2, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpB)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxTail));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxOrphanTail));
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpA)), 0, ctxNormal));
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpA)), 0, ctxTail));

		sim.optimize_tail_calls = false;
		List<Token> inpTailFol = Arrays.<Token>asList(new CommonToken(1, "t1"), new CommonToken(4, "t4"), new CommonToken(Token.EOF, "<EOF>"));
		assertEquals(1, sim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpTailFol)), 0, ctxTail));
		assertEquals(1, sim.adaptivePredict(new BufferedTokenStream(new ListTokenSource(inpTailFol)), 0, ctxTail));

		// Structural invalidation via addState/removeState
		BasicState extra = new BasicState();
		atn.addState(extra);
		atn.removeState(extra);

		// Post-invalidation 4-thread concurrent stress
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						MiniParser tp = new MiniParser(new CommonTokenStream(new ListTokenSource(inpA)), atn, VocabularyImpl.EMPTY_VOCABULARY, rules, false, true);
						ParserATNSimulator tsim = tp.getInterpreter();
						tsim.setPredictionMode(PredictionMode.LL);
						tsim.optimize_tail_calls = (tid & 1) == 0;
						int sum = 0;
						for (int i = 0; i < 40; i++) {
							TokenStream tsA = (i & 1) == 0
								? new CommonTokenStream(new ListTokenSource(inpA))
								: new BufferedTokenStream(new ListTokenSource(inpA));
							sum += tsim.adaptivePredict(tsA, 0, ctxNormal);
							sum += tsim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpB)), 0, ctxNormal);
							if (tsim.optimize_tail_calls) {
								sum += tsim.adaptivePredict(new CommonTokenStream(new ListTokenSource(inpA)), 0, ctxTail);
							}
						}
						return sum;
					}
				}));
			}
			for (int t = 0; t < 4; t++) {
				int expected = (t & 1) == 0 ? 40 * (1 + 2 + 1) : 40 * (1 + 2);
				assertEquals(Integer.valueOf(expected), futures.get(t).get());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}
}
