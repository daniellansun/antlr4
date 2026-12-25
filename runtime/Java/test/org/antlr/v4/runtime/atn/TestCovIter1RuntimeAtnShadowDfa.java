/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 1 coverage tests for {@link ShadowFullDFA} covering multi-level
 * post-edge context transitions, warm Common/Generic walks, cold expansion,
 * prefix context reconstruction, cap overflows, EOF filter fallback, conflict
 * deduplication, and defensive concurrency guards.
 */
public class TestCovIter1RuntimeAtnShadowDfa {

	private static final class CustomCommonTokenStream extends CommonTokenStream {
		CustomCommonTokenStream(TokenSource source) {
			super(source);
		}
	}

	private static final class ContextSensitivitySpyListener extends BaseErrorListener {
		@Override
		public void reportContextSensitivity(Parser recognizer,
											 DFA dfa,
											 int startIndex,
											 int stopIndex,
											 int prediction,
											 SimulatorState acceptState)
		{
			// Intentionally overrides default to activate context-sensitivity reporting.
		}
	}

	/**
	 * Fixture for post-edge context transitions:
	 * {@code t : X A B | X A ;} (decision 0; leading X keeps s0 non-context-sensitive so s1 gets post-edge context on A),
	 * {@code m : t ;},
	 * {@code g1 : m C ;},
	 * {@code g2 : m D ;},
	 * {@code wrapOpt : m ;} (optimized tail call),
	 * {@code wrapNonOpt : m ;} (tail call with optimizedTailCall=false).
	 */
	private static final class PostEdgeContextFixture {
		final ATN atn;
		final int mInvoking;
		final int g1Invoking;
		final int g2Invoking;
		final int wrapOptInvoking;
		final int wrapNonOptInvoking;

		PostEdgeContextFixture() {
			atn = new ATN(ATNType.PARSER, 5);

			// Rule 0: t : X(5) A(1) B(2) | X(5) A(1)
			RuleStartState tStart = new RuleStartState();
			BasicBlockStartState dec = new BasicBlockStartState();
			BasicState a1x = new BasicState();
			BasicState a1 = new BasicState();
			BasicState a1Mid = new BasicState();
			BasicState a2x = new BasicState();
			BasicState a2 = new BasicState();
			BlockEndState decEnd = new BlockEndState();
			RuleStopState tStop = new RuleStopState();
			for (ATNState s : new ATNState[] { tStart, dec, a1x, a1, a1Mid, a2x, a2, decEnd, tStop }) {
				s.ruleIndex = 0;
				atn.addState(s);
			}
			tStart.stopState = tStop;
			dec.endState = decEnd;
			decEnd.startState = dec;
			tStart.addTransition(new EpsilonTransition(dec));
			dec.addTransition(new EpsilonTransition(a1x));
			a1x.addTransition(new AtomTransition(a1, 5));   // X
			a1.addTransition(new AtomTransition(a1Mid, 1)); // A
			a1Mid.addTransition(new AtomTransition(decEnd, 2)); // B
			dec.addTransition(new EpsilonTransition(a2x));
			a2x.addTransition(new AtomTransition(a2, 5));   // X
			a2.addTransition(new AtomTransition(decEnd, 1)); // A
			decEnd.addTransition(new EpsilonTransition(tStop));
			atn.defineDecisionState(dec);

			// Rule 1: m : t ;
			RuleStartState mStart = new RuleStartState();
			BasicState mCall = new BasicState();
			RuleStopState mStop = new RuleStopState();
			for (ATNState s : new ATNState[] { mStart, mCall, mStop }) {
				s.ruleIndex = 1;
				atn.addState(s);
			}
			mStart.stopState = mStop;
			mStart.addTransition(new EpsilonTransition(mCall));
			mCall.addTransition(new RuleTransition(tStart, 0, 0, mStop));
			mInvoking = mCall.stateNumber;

			// Rule 2: g1 : m C(3) ;
			RuleStartState g1Start = new RuleStartState();
			BasicState g1Call = new BasicState();
			BasicState g1After = new BasicState();
			RuleStopState g1Stop = new RuleStopState();
			for (ATNState s : new ATNState[] { g1Start, g1Call, g1After, g1Stop }) {
				s.ruleIndex = 2;
				atn.addState(s);
			}
			g1Start.stopState = g1Stop;
			g1Start.addTransition(new EpsilonTransition(g1Call));
			g1Call.addTransition(new RuleTransition(mStart, 1, 0, g1After));
			g1After.addTransition(new AtomTransition(g1Stop, 3)); // C
			g1Invoking = g1Call.stateNumber;

			// Rule 3: g2 : m D(4) ;
			RuleStartState g2Start = new RuleStartState();
			BasicState g2Call = new BasicState();
			BasicState g2After = new BasicState();
			RuleStopState g2Stop = new RuleStopState();
			for (ATNState s : new ATNState[] { g2Start, g2Call, g2After, g2Stop }) {
				s.ruleIndex = 3;
				atn.addState(s);
			}
			g2Start.stopState = g2Stop;
			g2Start.addTransition(new EpsilonTransition(g2Call));
			g2Call.addTransition(new RuleTransition(mStart, 1, 0, g2After));
			g2After.addTransition(new AtomTransition(g2Stop, 4)); // D
			g2Invoking = g2Call.stateNumber;

			// Rule 4: wrapOpt : m ; (tailCall=true, optimizedTailCall=true)
			RuleStartState woStart = new RuleStartState();
			BasicState woCall = new BasicState();
			RuleStopState woStop = new RuleStopState();
			for (ATNState s : new ATNState[] { woStart, woCall, woStop }) {
				s.ruleIndex = 4;
				atn.addState(s);
			}
			woStart.stopState = woStop;
			woStart.addTransition(new EpsilonTransition(woCall));
			RuleTransition rtOpt = new RuleTransition(mStart, 1, 0, woStop);
			rtOpt.tailCall = true;
			rtOpt.optimizedTailCall = true;
			woCall.addTransition(rtOpt);
			wrapOptInvoking = woCall.stateNumber;

			// Rule 5: wrapNonOpt : m ; (tailCall=true, optimizedTailCall=false)
			RuleStartState wnoStart = new RuleStartState();
			BasicState wnoCall = new BasicState();
			RuleStopState wnoStop = new RuleStopState();
			for (ATNState s : new ATNState[] { wnoStart, wnoCall, wnoStop }) {
				s.ruleIndex = 5;
				atn.addState(s);
			}
			wnoStart.stopState = wnoStop;
			wnoStart.addTransition(new EpsilonTransition(wnoCall));
			RuleTransition rtNonOpt = new RuleTransition(mStart, 1, 0, wnoStop);
			rtNonOpt.tailCall = true;
			rtNonOpt.optimizedTailCall = false;
			wnoCall.addTransition(rtNonOpt);
			wrapNonOptInvoking = wnoCall.stateNumber;

			// Add RuleStopState FOLLOW epsilon transitions (as ATNDeserializer/Optimizer does)
			tStop.addTransition(new EpsilonTransition(mStop));
			mStop.addTransition(new EpsilonTransition(g1After));
			mStop.addTransition(new EpsilonTransition(g2After));
			mStop.addTransition(new EpsilonTransition(woStop));
			mStop.addTransition(new EpsilonTransition(wnoStop));
			woStop.addTransition(new EpsilonTransition(g1After));
			wnoStop.addTransition(new EpsilonTransition(g1After));

			atn.ruleToStartState = new RuleStartState[] { tStart, mStart, g1Start, g2Start, woStart, wnoStart };
			atn.ruleToStopState = new RuleStopState[] { tStop, mStop, g1Stop, g2Stop, woStop, wnoStop };
			atn.clearDFA();
		}

		ParserRuleContext ctxG1M() {
			ParserRuleContext g1 = new ParserRuleContext(ParserRuleContext.EMPTY, g1Invoking);
			return new ParserRuleContext(g1, mInvoking);
		}

		ParserRuleContext ctxG2M() {
			ParserRuleContext g2 = new ParserRuleContext(ParserRuleContext.EMPTY, g2Invoking);
			return new ParserRuleContext(g2, mInvoking);
		}

		ParserRuleContext ctxG1WrapOptM() {
			ParserRuleContext g1 = new ParserRuleContext(ParserRuleContext.EMPTY, g1Invoking);
			ParserRuleContext wo = new ParserRuleContext(g1, wrapOptInvoking);
			return new ParserRuleContext(wo, mInvoking);
		}

		ParserRuleContext ctxG1WrapNonOptM() {
			ParserRuleContext g1 = new ParserRuleContext(ParserRuleContext.EMPTY, g1Invoking);
			ParserRuleContext wno = new ParserRuleContext(g1, wrapNonOptInvoking);
			return new ParserRuleContext(wno, mInvoking);
		}
	}

	/**
	 * Fixture for start-state context transitions:
	 * {@code t : | A ;} (decision 0 dips immediately at s0),
	 * {@code m : t ;}, {@code g1 : m C ;}, {@code g2 : m D ;}.
	 */
	private static final class StartContextFixture {
		final ATN atn;
		final int mInvoking;
		final int g1Invoking;
		final int g2Invoking;

		StartContextFixture() {
			atn = new ATN(ATNType.PARSER, 4);

			RuleStartState tStart = new RuleStartState();
			BasicBlockStartState dec = new BasicBlockStartState();
			BasicState a2 = new BasicState();
			BlockEndState decEnd = new BlockEndState();
			RuleStopState tStop = new RuleStopState();
			for (ATNState s : new ATNState[] { tStart, dec, a2, decEnd, tStop }) {
				s.ruleIndex = 0;
				atn.addState(s);
			}
			tStart.stopState = tStop;
			dec.endState = decEnd;
			decEnd.startState = dec;
			tStart.addTransition(new EpsilonTransition(dec));
			dec.addTransition(new EpsilonTransition(decEnd)); // alt 1: empty
			dec.addTransition(new EpsilonTransition(a2));     // alt 2: A
			a2.addTransition(new AtomTransition(decEnd, 1));
			decEnd.addTransition(new EpsilonTransition(tStop));
			atn.defineDecisionState(dec);

			RuleStartState mStart = new RuleStartState();
			BasicState mCall = new BasicState();
			RuleStopState mStop = new RuleStopState();
			for (ATNState s : new ATNState[] { mStart, mCall, mStop }) {
				s.ruleIndex = 1;
				atn.addState(s);
			}
			mStart.stopState = mStop;
			mStart.addTransition(new EpsilonTransition(mCall));
			mCall.addTransition(new RuleTransition(tStart, 0, 0, mStop));
			mInvoking = mCall.stateNumber;

			RuleStartState g1Start = new RuleStartState();
			BasicState g1Call = new BasicState();
			BasicState g1After = new BasicState();
			RuleStopState g1Stop = new RuleStopState();
			for (ATNState s : new ATNState[] { g1Start, g1Call, g1After, g1Stop }) {
				s.ruleIndex = 2;
				atn.addState(s);
			}
			g1Start.stopState = g1Stop;
			g1Start.addTransition(new EpsilonTransition(g1Call));
			g1Call.addTransition(new RuleTransition(mStart, 1, 0, g1After));
			g1After.addTransition(new AtomTransition(g1Stop, 3)); // C
			g1Invoking = g1Call.stateNumber;

			RuleStartState g2Start = new RuleStartState();
			BasicState g2Call = new BasicState();
			BasicState g2After = new BasicState();
			RuleStopState g2Stop = new RuleStopState();
			for (ATNState s : new ATNState[] { g2Start, g2Call, g2After, g2Stop }) {
				s.ruleIndex = 3;
				atn.addState(s);
			}
			g2Start.stopState = g2Stop;
			g2Start.addTransition(new EpsilonTransition(g2Call));
			g2Call.addTransition(new RuleTransition(mStart, 1, 0, g2After));
			g2After.addTransition(new AtomTransition(g2Stop, 4)); // D
			g2Invoking = g2Call.stateNumber;

			tStop.addTransition(new EpsilonTransition(mStop));
			mStop.addTransition(new EpsilonTransition(g1After));
			mStop.addTransition(new EpsilonTransition(g2After));

			atn.ruleToStartState = new RuleStartState[] { tStart, mStart, g1Start, g2Start };
			atn.ruleToStopState = new RuleStopState[] { tStop, mStop, g1Stop, g2Stop };
			atn.clearDFA();
		}

		ParserRuleContext ctxG1M() {
			ParserRuleContext g1 = new ParserRuleContext(ParserRuleContext.EMPTY, g1Invoking);
			return new ParserRuleContext(g1, mInvoking);
		}

		ParserRuleContext ctxG2M() {
			ParserRuleContext g2 = new ParserRuleContext(ParserRuleContext.EMPTY, g2Invoking);
			return new ParserRuleContext(g2, mInvoking);
		}
	}

	private static CommonTokenStream commonStream(int... types) {
		return new CommonTokenStream(new org.antlr.v4.runtime.ListTokenSource(ATNTestHelpers.createTokens(types)));
	}

	private static TokenStream genericStream(int... types) {
		return new CustomCommonTokenStream(new org.antlr.v4.runtime.ListTokenSource(ATNTestHelpers.createTokens(types)));
	}

	@Test
	public void testExpandScratchIsOversizedAllBranches() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ShadowFullDFA.ExpandScratch scratch = new ShadowFullDFA.ExpandScratch();
		assertFalse(scratch.isOversized(256));

		// Populate reach past threshold
		for (int i = 0; i < 300; i++) {
			scratch.reach.add(new ATNConfig(atn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		assertTrue(scratch.isOversized(256));

		// Reset reach, grow intermediate past threshold
		ShadowFullDFA.ExpandScratch scratch2 = new ShadowFullDFA.ExpandScratch();
		for (int i = 0; i < 300; i++) {
			scratch2.intermediate.add(new ATNConfig(atn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		assertTrue(scratch2.isOversized(256));

		// Small contextConfigs -> false; oversized contextConfigs -> true
		ShadowFullDFA.ExpandScratch scratch3 = new ShadowFullDFA.ExpandScratch();
		scratch3.contextConfigs = new ATNConfigSet(4);
		assertFalse(scratch3.isOversized(256));
		for (int i = 0; i < 300; i++) {
			scratch3.contextConfigs.add(new ATNConfig(atn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		assertTrue(scratch3.isOversized(256));

		scratch3.unbind();
		scratch3.trim(8);
		assertEquals(0, scratch3.contextConfigs.size());
	}

	@Test
	public void testContextSymbolAfterEdgeWarmCommonGenericAndExpand() {
		PostEdgeContextFixture fx = new PostEdgeContextFixture();
		ParserATNSimulator sim = new ParserATNSimulator(fx.atn);
		sim.optimize_tail_calls = true;
		DFA dfa = fx.atn.decisionToDFA[0];

		// 1. Cold expand on g1 -> m -> t with [X(5), A(1), C(3)]:
		//    s0 --X--> s1 (not context-sensitive), then on A(1) s1 gets 2-level post-edge context (m -> g1)!
		CommonTokenStream cts1 = commonStream(5, 1, 3);
		int alt1 = ShadowFullDFA.predict(sim, dfa, cts1, 0, fx.ctxG1M(), false);
		assertEquals(2, alt1);

		// 2. Warm CommonTokenStream hit traversing 2-level contextSymbolAfterEdge loop
		CommonTokenStream cts2 = commonStream(5, 1, 3);
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, cts2, 0, fx.ctxG1M(), false));

		// 3. Warm GenericTokenStream hit traversing 2-level contextSymbolAfterEdge loop
		TokenStream gen1 = genericStream(5, 1, 3);
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, gen1, 0, fx.ctxG1M(), false));

		// 4. Warm Common & Generic with optimized tail call (hits rs < 0 slow resolution inside post-edge loop)
		CommonTokenStream ctsTail = commonStream(5, 1, 3);
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, ctsTail, 0, fx.ctxG1WrapOptM(), false));
		TokenStream genTail = genericStream(5, 1, 3);
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, genTail, 0, fx.ctxG1WrapOptM(), false));

		// 5. Cold expand with g2 -> m -> t on [X, A, D]:
		//    follows existing s1 -> s1_m (expand L482-485), misses g2-edge (L478-480),
		//    and re-enters stepAndLink hitting existing-context-target branch (L745-747)!
		//    First verify warm common misses on missing second-level edge (L328)
		CommonTokenStream ctsMiss = commonStream(5, 1, 4);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, ctsMiss, 0, fx.ctxG2M(), false));
		//    Generic warm misses on missing second-level edge (L382) then expand fills it
		TokenStream genG2 = genericStream(5, 1, 4);
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, genG2, 0, fx.ctxG2M(), false));

		// 6. Non-optimized tail call wrapper hits skipOptimizedTailCalls (!transition.optimizedTailCall, L909-911)
		CommonTokenStream ctsNonOpt = commonStream(5, 1, 3);
		int nonOptAlt = ShadowFullDFA.predict(sim, dfa, ctsNonOpt, 0, fx.ctxG1WrapNonOptM(), false);
		assertEquals(2, nonOptAlt);

		// 7. Shallow context (only 1 frame m -> null parent, missing parent frame):
		//    steps through s1 -> s1_m, then hits rem == null in walkWarmCommon (L321), walkWarmGeneric (L375), expand (L473)
		ParserRuleContext shallowOnlyM = new ParserRuleContext(null, fx.mInvoking);
		CommonTokenStream ctsShallow = commonStream(5, 1, 3);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, ctsShallow, 0, shallowOnlyM, false));
		TokenStream genShallow = genericStream(5, 1, 3);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, genShallow, 0, shallowOnlyM, false));

		// 8. Fresh decision called with ParserRuleContext.EMPTY:
		//    stepAndLink produces ctxElem == EMPTY_FULL_STATE_KEY -> addShadowContextState L813-816!
		fx.atn.clearDFA();
		DFA freshDfa = fx.atn.decisionToDFA[0];
		CommonTokenStream ctsEmpty = commonStream(5, 1, 2); // X A B -> alt 1
		assertEquals(1, ShadowFullDFA.predict(sim, freshDfa, ctsEmpty, 0, ParserRuleContext.EMPTY, false));
		// Second call with EMPTY also exercises warm path with EMPTY_FULL_STATE_KEY
		CommonTokenStream ctsEmpty2 = commonStream(5, 1, 2);
		assertEquals(1, ShadowFullDFA.tryWarmPredict(sim, freshDfa, ctsEmpty2, 0, ParserRuleContext.EMPTY, false));
	}

	@Test
	public void testBuildPrefixContextWithConsumedFramesAndEmptyFrame() throws Exception {
		StartContextFixture fx = new StartContextFixture();
		ParserATNSimulator sim = new ParserATNSimulator(fx.atn);
		DFA dfa = fx.atn.decisionToDFA[0];

		// Warm g1 -> m -> t on [C] (alt 1: empty)
		CommonTokenStream cts1 = commonStream(3);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, cts1, 0, fx.ctxG1M(), false));

		// Predict g2 -> m -> t on [D]: resolveOrBuildStart follows s0 -> m (consumedFrames=1),
		// misses g2, and calls buildPrefixContext with consumedFrames=1!
		CommonTokenStream cts2 = commonStream(4);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, cts2, 0, fx.ctxG2M(), false));

		// Direct check of buildPrefixContext with EMPTY frame & cur becoming null before consumedFrames
		Method m = ShadowFullDFA.class.getDeclaredMethod(
			"buildPrefixContext",
			ParserATNSimulator.class, ParserRuleContext.class, int.class, int.class, PredictionContextCache.class);
		m.setAccessible(true);
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext emptyRes = (PredictionContext) m.invoke(
			null, sim, ParserRuleContext.EMPTY, 3, PredictionContext.EMPTY_FULL_STATE_KEY, cache);
		assertSame(PredictionContext.EMPTY_FULL, emptyRes);

		// Also test single-frame non-empty context whose parent is EMPTY (consumedFrames=3 stops on cur==null)
		ParserRuleContext oneFrame = new ParserRuleContext(ParserRuleContext.EMPTY, fx.g1Invoking);
		PredictionContext oneRes = (PredictionContext) m.invoke(
			null, sim, oneFrame, 3, PredictionContext.EMPTY_FULL_STATE_KEY, cache);
		assertNotNull(oneRes);
		assertFalse(oneRes.isEmpty());
	}

	@Test
	public void testWalkWarmAndExpandAcceptAfterContextErrorAndEofPaths() throws Exception {
		PostEdgeContextFixture fx = new PostEdgeContextFixture();
		ParserATNSimulator sim = new ParserATNSimulator(fx.atn);
		DFA dfa = fx.atn.decisionToDFA[0];
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(fx.atn, dfa);
		assertNotNull(shadow);
		DFA sdfa = shadow.shadowDfa;

		// Construct a controlled shadow DFA graph to exercise:
		// 1) start state is already accept -> walkWarmGeneric L371
		ATNConfigSet acceptCfg = new ATNConfigSet();
		acceptCfg.add(new ATNConfig(fx.atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState acceptStart = new DFAState(sdfa, acceptCfg);
		acceptStart.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		sdfa.s0full.set(acceptStart);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, genericStream(1), 0, ParserRuleContext.EMPTY, false));

		// 2) start state is contextSensitive; single-frame m->null leaves stillCtx contextSensitive -> walkWarmGeneric L367
		DFAState ctxStart = new DFAState(sdfa, acceptCfg);
		ctxStart.setContextSensitive(fx.atn);
		int mRet = sim.getReturnState(new ParserRuleContext(ParserRuleContext.EMPTY, fx.mInvoking));
		DFAState stillCtx = new DFAState(sdfa, acceptCfg);
		stillCtx.setContextSensitive(fx.atn);
		ctxStart.setContextTarget(mRet, stillCtx);
		sdfa.s0full.set(ctxStart);
		ParserRuleContext onlyM = new ParserRuleContext(null, fx.mInvoking);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, genericStream(1), 0, onlyM, false));

		// 3) Post-edge contextSymbolAfterEdge lands directly on an accept state:
		//    plainRoot --B(2)--> step1 (contextSensitive, contextSymbol(A=1) --ctx(m)--> acceptAfterCtx)
		//    hits L332 (walkWarmCommon), L387-391 (walkWarmGeneric, index!=start), L486-490 (expand, index!=start)!
		DFAState plainRoot = new DFAState(sdfa, acceptCfg);
		DFAState step1 = new DFAState(sdfa, acceptCfg);
		DFAState acceptAfterCtx = new DFAState(sdfa, acceptCfg);
		acceptAfterCtx.setAcceptState(ParserATNSimulator.acceptInfoForAlt(2));

		step1.setContextSensitive(fx.atn);
		step1.setContextTarget(mRet, acceptAfterCtx);
		step1.setContextSymbol(1); // A after B -> acceptAfterCtx with index != startIndex!
		plainRoot.setTarget(2, step1); // B -> step1
		// Also add an ERROR edge on token 3 (C) -> hits L335, L393, L493-494!
		plainRoot.setTarget(3, ATNSimulator.ERROR);
		// Also add an EOF self-loop on step1 -> hits walkWarmGeneric L403, L407-411!
		step1.setTarget(IntStream.EOF, step1);

		sdfa.s0full.set(plainRoot);
		ParserRuleContext ctxM = new ParserRuleContext(ParserRuleContext.EMPTY, fx.mInvoking);

		// Consumed B(2), then post-edge contextSymbolAfterEdge(A=1) -> acceptAfterCtx on Common & Generic!
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, commonStream(2, 1), 0, ctxM, false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, genericStream(2, 1), 0, ctxM, false));

		// ERROR edge hits L335 (walkWarmCommon), L393 (walkWarmGeneric), L493-494 (expand)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, commonStream(3), 0, ctxM, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, genericStream(3), 0, ctxM, false));

		// EOF self-loop in walkWarmGeneric: consumes B(2), then sees EOF twice (sawEof false -> true -> INVALID)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, genericStream(2), 0, ctxM, false));

		// Exercise expand() directly hitting L486-490 (post-edge context -> accept with index != startIndex)
		Method expandM = ShadowFullDFA.class.getDeclaredMethod(
			"expand", ParserATNSimulator.class, ShadowFullDFA.class, TokenStream.class, int.class, ParserRuleContext.class, int.class);
		expandM.setAccessible(true);
		int expAlt = (Integer) expandM.invoke(null, sim, shadow, genericStream(2, 1), 0, ctxM, -1);
		assertEquals(2, expAlt);

		// Also test walkWarmGeneric L388 (index == startIndex) and expand L487 (index == startIndex):
		// Put step1 as s0full and call walkWarmGeneric / expand directly bypassing start context loop
		// (only possible if step1 is reached at index == startIndex via walkWarmGeneric with non-context-sensitive entry;
		//  here step1 itself is accept via context only when start loop doesn't run, so test acceptStart directly in expand)
		sdfa.s0full.set(acceptStart);
		int expAlt0 = (Integer) expandM.invoke(null, sim, shadow, genericStream(1), 0, ctxM, -1);
		assertEquals(1, expAlt0);
	}

	@Test
	public void testStepAndLinkEofFilterFallbackCapOverflowAndOutermostEmpty() throws Exception {
		// Build ATN where t == EOF triggers filterEofStopStates returning intermediate != reach
		// while reach.getDipsIntoOuterContext() is true:
		// rule 0 (t): alt 1: EOF -> tStop ; alt 2: EOF -> afterEof -> B -> tStop
		// rule 1 (s): t C
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState tStart = new RuleStartState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BasicState alt1 = new BasicState();
		BasicState alt2 = new BasicState();
		BasicState afterEof = new BasicState();
		BlockEndState decEnd = new BlockEndState();
		RuleStopState tStop = new RuleStopState();
		for (ATNState st : new ATNState[] { tStart, dec, alt1, alt2, afterEof, decEnd, tStop }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		tStart.stopState = tStop;
		dec.endState = decEnd;
		decEnd.startState = dec;
		tStart.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(alt1));
		alt1.addTransition(new AtomTransition(tStop, IntStream.EOF));
		dec.addTransition(new EpsilonTransition(alt2));
		alt2.addTransition(new AtomTransition(afterEof, IntStream.EOF));
		afterEof.addTransition(new AtomTransition(decEnd, 2)); // B
		decEnd.addTransition(new EpsilonTransition(tStop));
		atn.defineDecisionState(dec);

		RuleStartState sStart = new RuleStartState();
		BasicState sCall = new BasicState();
		BasicState sAfter = new BasicState();
		RuleStopState sStop = new RuleStopState();
		for (ATNState st : new ATNState[] { sStart, sCall, sAfter, sStop }) {
			st.ruleIndex = 1;
			atn.addState(st);
		}
		sStart.stopState = sStop;
		sStart.addTransition(new EpsilonTransition(sCall));
		sCall.addTransition(new RuleTransition(tStart, 0, 0, sAfter));
		sAfter.addTransition(new AtomTransition(sStop, 3)); // C
		// FOLLOW edge so tStop dips into outer context when hasMoreContext == true!
		tStop.addTransition(new EpsilonTransition(sAfter));

		atn.ruleToStartState = new RuleStartState[] { tStart, sStart };
		atn.ruleToStopState = new RuleStopState[] { tStop, sStop };
		atn.clearDFA();

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		DFA dfa = atn.decisionToDFA[0];
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.EMPTY, sCall.stateNumber);
		// On empty token stream (LA(1) == EOF), stepAndLink hits L702-703 and returns null -> INVALID_ALT_NUMBER
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, commonStream(), 0, outer, false));

		// Cap overflow tests in stepAndLink:
		// Case A: shadowDfa.states already at MAX_SHADOW_STATES -> addShadowState returns null at L725-726
		PostEdgeContextFixture fx = new PostEdgeContextFixture();
		ParserATNSimulator sim2 = new ParserATNSimulator(fx.atn);
		DFA dfa2 = fx.atn.decisionToDFA[0];
		ShadowFullDFA shadow2 = ShadowFullDFA.getOrCreate(fx.atn, dfa2);
		assertNotNull(shadow2);
		// Run one predict so s0full is created
		assertEquals(1, ShadowFullDFA.predict(sim2, dfa2, commonStream(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
		// Fill shadow2.shadowDfa.states to MAX_SHADOW_STATES with distinct dummy states
		int baseAlt = 10;
		while (shadow2.shadowDfa.states.size() < ShadowFullDFA.MAX_SHADOW_STATES) {
			ATNConfigSet dummyCfg = new ATNConfigSet();
			dummyCfg.add(new ATNConfig(fx.atn.states.get(0), baseAlt++, PredictionContext.EMPTY_FULL));
			shadow2.shadowDfa.addState(new DFAState(shadow2.shadowDfa, dummyCfg));
		}
		// Now stepAndLink on an unseen edge (g1 -> m -> t on [X, A, C]) hits to == null (L725-726)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim2, dfa2, commonStream(5, 1, 3), 0, fx.ctxG1M(), false));
		assertTrue(shadow2.capped);

		// Case B: shadowDfa.states at MAX_SHADOW_STATES - 1 so `to` succeeds (hitting 512),
		// then addShadowContextState returns null (L739-740)!
		fx.atn.clearDFA();
		DFA dfa3 = fx.atn.decisionToDFA[0];
		ShadowFullDFA shadow3 = ShadowFullDFA.getOrCreate(fx.atn, dfa3);
		assertNotNull(shadow3);
		// Build s0full -> s1 on X(5) by running [X(5), C(3)] (error on C -> s0full and s1 built!)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim2, dfa3, commonStream(5, 3), 0, fx.ctxG1M(), false));
		assertNotNull(shadow3.shadowDfa.s0full.get());
		baseAlt = 1000;
		while (shadow3.shadowDfa.states.size() < ShadowFullDFA.MAX_SHADOW_STATES - 1) {
			ATNConfigSet dummyCfg = new ATNConfigSet();
			dummyCfg.add(new ATNConfig(fx.atn.states.get(0), baseAlt++, PredictionContext.EMPTY_FULL));
			shadow3.shadowDfa.addState(new DFAState(shadow3.shadowDfa, dummyCfg));
		}
		// Now [X(5), A(1), C(3)] steps from s1 on A(1): creates `to` (512th state) and then addShadowContextState hits cap -> null (L739-740)!
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim2, dfa3, commonStream(5, 1, 3), 0, fx.ctxG1M(), false));
		assertTrue(shadow3.capped);

		// Case C: stepAndLink L733-734 (ctxElem == EMPTY_FULL_STATE_KEY && from.configs.isOutermostConfigSet())
		fx.atn.clearDFA();
		DFA dfa4 = fx.atn.decisionToDFA[0];
		ShadowFullDFA shadow4 = ShadowFullDFA.getOrCreate(fx.atn, dfa4);
		assertNotNull(shadow4);
		// Build s0full -> s1 on X(5)
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim2, dfa4, commonStream(5, 3), 0, ParserRuleContext.EMPTY, false));
		DFAState s1 = shadow4.shadowDfa.s0full.get().getTarget(5);
		assertNotNull(s1);
		ATNConfigSet outermostClone = s1.configs.clone(false);
		outermostClone.setOutermostConfigSet(true);
		DFAState outermostS1 = new DFAState(shadow4.shadowDfa, outermostClone.clone(true));
		shadow4.shadowDfa.s0full.get().setTarget(5, outermostS1);
		// Now predict on [X, A, B] with ParserRuleContext.EMPTY: stepAndLink dips into EMPTY_FULL_STATE_KEY
		// while from.configs.isOutermostConfigSet() is true -> hits continue at L734!
		assertEquals(1, ShadowFullDFA.predict(sim2, dfa4, commonStream(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
	}

	@Test
	public void testAddShadowStateConflictDedupReadOnlyEmptyAndNullCache() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAmbiguousAA();
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		DFA dfa = atn.decisionToDFA[0];
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(shadow);

		Method addShadowStateM = ShadowFullDFA.class.getDeclaredMethod(
			"addShadowState", ParserATNSimulator.class, ShadowFullDFA.class, ATNConfigSet.class, PredictionContextCache.class);
		addShadowStateM.setAccessible(true);
		PredictionContextCache cache = new PredictionContextCache();

		// 1. Conflicting mutable ATNConfigSet -> detects ConflictInfo and adds state
		ATNState sharedState = atn.states.get(0);
		ATNConfigSet conflict1 = new ATNConfigSet();
		conflict1.add(new ATNConfig(sharedState, 1, PredictionContext.EMPTY_FULL));
		conflict1.add(new ATNConfig(sharedState, 2, PredictionContext.EMPTY_FULL));
		DFAState first = (DFAState) addShadowStateM.invoke(null, sim, shadow, conflict1, cache);
		assertNotNull(first);
		assertTrue(first.isAcceptState());

		// 2. Identical fresh mutable ATNConfigSet (conflictInfo == null):
		//    initial lookup misses because conflictInfo differs, detect() computes same ConflictInfo,
		//    second lookup hits existing != null (L857-858)!
		ATNConfigSet conflict2 = new ATNConfigSet();
		conflict2.add(new ATNConfig(sharedState, 1, PredictionContext.EMPTY_FULL));
		conflict2.add(new ATNConfig(sharedState, 2, PredictionContext.EMPTY_FULL));
		DFAState deduped = (DFAState) addShadowStateM.invoke(null, sim, shadow, conflict2, cache);
		assertSame(first, deduped);

		// 2b. Mutable ATNConfigSet with conflictInfo ALREADY set (L846 false branch)
		ATNConfigSet presetConflict = new ATNConfigSet();
		presetConflict.add(new ATNConfig(sharedState, 1, PredictionContext.EMPTY_FULL));
		presetConflict.add(new ATNConfig(sharedState, 2, PredictionContext.EMPTY_FULL));
		presetConflict.setConflictInfo(conflict1.getConflictInfo());
		assertSame(first, addShadowStateM.invoke(null, sim, shadow, presetConflict, cache));

		// 2c. Mutable ATNConfigSet with 2 configs of same alt -> uniqueAlt != INVALID (L847) and size > 1
		ATNConfigSet sameAltTwo = new ATNConfigSet();
		sameAltTwo.add(new ATNConfig(atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		sameAltTwo.add(new ATNConfig(atn.states.get(1), 1, PredictionContext.EMPTY_FULL));
		assertNotNull(addShadowStateM.invoke(null, sim, shadow, sameAltTwo, cache));

		// 3. Read-only ATNConfigSet (L845 false) & empty ATNConfigSet (L870 false)
		ATNConfigSet readOnlyEmpty = new ATNConfigSet().clone(true);
		DFAState emptyState = (DFAState) addShadowStateM.invoke(null, sim, shadow, readOnlyEmpty, cache);
		assertNotNull(emptyState);
		assertFalse(emptyState.isAcceptState());

		// 4. Single-config mutable set (configs.size() == 1 -> L848 false)
		ATNConfigSet singleCfg = new ATNConfigSet();
		singleCfg.add(new ATNConfig(sharedState, 1, PredictionContext.EMPTY_FULL));
		DFAState singleState = (DFAState) addShadowStateM.invoke(null, sim, shadow, singleCfg, cache);
		assertNotNull(singleState);
		assertEquals(1, singleState.getPrediction());

		// 5. appendContextToConfigs with null contextCache (L776 false branch)
		ATNConfigSet dest = new ATNConfigSet();
		ShadowFullDFA.appendContextToConfigs(sim, singleCfg, 1, null, dest);
		assertEquals(1, dest.size());

		// 6. StartContextFixture with EMPTY context twice on different tokens -> resolveOrBuildStart L565 (rem.isEmpty()==true)
		StartContextFixture sfx = new StartContextFixture();
		ParserATNSimulator ssim = new ParserATNSimulator(sfx.atn);
		DFA sdfa2 = sfx.atn.decisionToDFA[0];
		assertEquals(2, ShadowFullDFA.predict(ssim, sdfa2, commonStream(1), 0, ParserRuleContext.EMPTY, false));
		// Second call with EMPTY on EOF: s0full is contextSensitive, follows EMPTY edge -> rem becomes null (L565 true)
		// and hits stepAndLink with t == EOF && hasMoreContext == false (L702)!
		assertEquals(1, ShadowFullDFA.predict(ssim, sdfa2, commonStream(), 0, ParserRuleContext.EMPTY, false));

		// 7. PostEdgeContextFixture: warm EMPTY context on [X, A, B], then expand on unseen [X, A, C] with EMPTY -> L482 (ex.rem.isEmpty()==true)
		PostEdgeContextFixture pfx = new PostEdgeContextFixture();
		ParserATNSimulator psim = new ParserATNSimulator(pfx.atn);
		DFA pdfa = pfx.atn.decisionToDFA[0];
		assertEquals(1, ShadowFullDFA.predict(psim, pdfa, commonStream(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
		assertEquals(2, ShadowFullDFA.predict(psim, pdfa, commonStream(5, 1, 3), 0, ParserRuleContext.EMPTY, false));
	}

	@Test
	public void testTryWarmPredictGuardsAndFastReturnStateOob() throws Exception {
		PostEdgeContextFixture fx = new PostEdgeContextFixture();
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'", "'D'", "'X'" },
			new String[] { null, "A", "B", "C", "D", "X" });
		List<String> rules = Arrays.asList("t", "m", "g1", "g2", "wrapOpt", "wrapNonOpt");
		CommonTokenStream cts = commonStream(5, 1, 3);
		ParserInterpreter parser = new ParserInterpreter("Test", vocab, rules, fx.atn, cts);
		ParserATNSimulator sim = parser.getInterpreter();
		DFA dfa = fx.atn.decisionToDFA[0];

		// Warm shadow DFA first
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, fx.ctxG1M(), false));

		// 1. ContextSensitivity listener -> tryWarmPredict L187
		parser.addErrorListener(new ContextSensitivitySpyListener());
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, commonStream(5, 1, 3), 0, fx.ctxG1M(), false));
		parser.removeErrorListeners();

		// 2. fastReturnStateOrNeg with inv >= retTable.length (L282):
		//    put a valid invokingState beyond a trimmed retTable (or wrap in valid state):
		//    verify via direct invoke or OOB context when retTable is shorter than inv
		ShadowFullDFA sh = ShadowFullDFA.getOrCreate(fx.atn, dfa);
		assertNotNull(sh);
		// Build a fresh StartContextFixture with a shorter retTable scenario or test inv >= retTable.length directly
		Method fastRetM = ShadowFullDFA.class.getDeclaredMethod("fastReturnStateOrNeg", int[].class, ParserRuleContext.class);
		fastRetM.setAccessible(true);
		ParserRuleContext oobCtx = new ParserRuleContext(ParserRuleContext.EMPTY, 99999);
		assertEquals(Integer.MIN_VALUE, ((Integer) fastRetM.invoke(null, sh.invokingReturnStates, oobCtx)).intValue());

		// 3. Re-entrant expand when ts.shadowExpand is already occupied on return (L526):
		//    verify scratch pooling returns cleanly when shadowExpand is occupied during expand.
		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();
		try {
			sim.scratch.activePool = ts;
			ShadowFullDFA.ExpandScratch existing = new ShadowFullDFA.ExpandScratch();
			ts.shadowExpand = existing;
			assertEquals(2, ShadowFullDFA.predict(sim, dfa, commonStream(5, 1, 4), 0, fx.ctxG2M(), false));
			assertSame(existing, ts.shadowExpand);
		}
		finally {
			sim.scratch.activePool = null;
		}
	}

	@Test
	public void testGetOrInstallAndAllocateOrGrowEdgeBranches() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAorB();
		DFA dfa = atn.decisionToDFA[0];
		int epoch = dfa.getClearEpoch();

		Method getOrInstallM = ShadowFullDFA.class.getDeclaredMethod(
			"getOrInstallInSlot", ATN.class, AtomicReferenceArray.class, DFA.class, int.class, int.class);
		getOrInstallM.setAccessible(true);

		Method allocOrGrowM = ShadowFullDFA.class.getDeclaredMethod(
			"allocateOrGrowAndGet", ATN.class, DFA.class, int.class, int.class);
		allocOrGrowM.setAccessible(true);

		// 1. allocateOrGrowAndGet with stale epoch -> L150-151 returns null
		assertNull(allocOrGrowM.invoke(null, atn, dfa, 0, epoch - 1));

		// 2. allocateOrGrowAndGet creates tables; second direct call hits L154-155 (tables != null && decision < len)
		ShadowFullDFA created = (ShadowFullDFA) allocOrGrowM.invoke(null, atn, dfa, 0, epoch);
		assertNotNull(created);
		ShadowFullDFA again = (ShadowFullDFA) allocOrGrowM.invoke(null, atn, dfa, 0, epoch);
		assertSame(created, again);

		// 3. getOrInstallInSlot with stale epoch -> L137-138 returns null
		AtomicReferenceArray<ShadowFullDFA> tables = atn.shadowFullDfas;
		assertNull(getOrInstallM.invoke(null, atn, tables, dfa, 0, epoch - 1));

		// 4. getOrInstallInSlot with detached tables (atn.shadowFullDfas != tables) -> L137-138 returns null
		AtomicReferenceArray<ShadowFullDFA> detached = new AtomicReferenceArray<ShadowFullDFA>(1);
		assertNull(getOrInstallM.invoke(null, atn, detached, dfa, 0, epoch));

		// 5. Fast deterministic 4-thread race exercising getOrCreate slot CAS & s0full CAS
		final PostEdgeContextFixture fx = new PostEdgeContextFixture();
		final DFA raceDfa = fx.atn.decisionToDFA[0];
		final int threads = 4;
		final java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(threads);
		final Throwable[] errors = new Throwable[threads];
		Thread[] workers = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					ParserATNSimulator localSim = new ParserATNSimulator(fx.atn);
					try {
						for (int round = 0; round < 40; round++) {
							if (idx == 0) {
								raceDfa.clear();
							}
							barrier.await();
							ShadowFullDFA sh = ShadowFullDFA.getOrCreate(fx.atn, raceDfa);
							if (sh != null) {
								int alt = ShadowFullDFA.predict(localSim, raceDfa, commonStream(5, 1, 3), 0, fx.ctxG1M(), false);
								if (alt != ATN.INVALID_ALT_NUMBER && alt != 2) {
									throw new AssertionError("Unexpected alt: " + alt);
								}
							}
							barrier.await();
						}
					}
					catch (Throwable t) {
						errors[idx] = t;
					}
				}
			});
			workers[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			workers[ti].join();
			if (errors[ti] != null) {
				throw new AssertionError("Race thread failed", errors[ti]);
			}
		}
	}
}
