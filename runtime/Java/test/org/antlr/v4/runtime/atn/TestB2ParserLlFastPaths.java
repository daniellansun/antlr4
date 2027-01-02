/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and integration tests for Phase P0 B2 runtime parser optimizations:
 * <ul>
 *   <li>{@link DFAState#isLocalExactConflict()} ({@code FLAG_LOCAL_EXACT_CONFLICT = 4})
 *       and {@link ParserATNSimulator#acceptFastSllUnpredicated} /
 *       {@link ParserATNSimulator#tryFastSll} gating;</li>
 *   <li>Direct {@code completeAccept -> ShadowFullDFA.tryWarmPredict}
 *       short-circuit (warm hit, mandatory pre-call {@code startIndex} seek,
 *       cold miss via {@code adaptivePredictSlowAfterWarmShadow}, and every
 *       guard bypass);</li>
 *   <li>Extracted cold helpers in {@link ParserSimulatorColdSupport} and
 *       {@link org.antlr.v4.runtime.dfa.DFAStateEdgeSupport}.</li>
 * </ul>
 */
public class TestB2ParserLlFastPaths {

	/**
	 * Context-sensitive multi-token fixture:
	 * {@code t : X(5) A(1) B(2) | X(5) A(1) ;} (decision 0),
	 * {@code m : t ;},
	 * {@code g1 : m B(2) ;},
	 * {@code g2 : m C(3) ;}.
	 * On {@code [X, A, B, ...]}, SLL conflicts because {@code FOLLOW(t)} includes {@code B} from {@code g1},
	 * forcing full-context {@link ShadowFullDFA} failover: {@code g1} on {@code [X, A, B, EOF]} predicts alt 2,
	 * {@code g1} on {@code [X, A, B, B, EOF]} predicts alt 1, and {@code g2} on {@code [X, A, B, C, EOF]} predicts alt 1.
	 */
	private static final class ContextSensitiveFixture {
		final ATN atn;
		final int mInvoking;
		final int g1Invoking;
		final int g2Invoking;

		ContextSensitiveFixture() {
			atn = new ATN(ATNType.PARSER, 5);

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
			a1x.addTransition(new AtomTransition(a1, 5));
			a1.addTransition(new AtomTransition(a1Mid, 1));
			a1Mid.addTransition(new AtomTransition(decEnd, 2));
			dec.addTransition(new EpsilonTransition(a2x));
			a2x.addTransition(new AtomTransition(a2, 5));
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
			g1After.addTransition(new AtomTransition(g1Stop, 2));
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
			g2After.addTransition(new AtomTransition(g2Stop, 3));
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

	/**
	 * Local exact conflict with semantic predicates:
	 * {@code s : {p0}? A | {p1}? A ;} (decision 0).
	 */
	private static ATN buildPredicatedAmbiguousAA() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		BasicState a1 = new BasicState();
		BasicState a1p = new BasicState();
		BasicState a2 = new BasicState();
		BasicState a2p = new BasicState();
		for (ATNState st : new ATNState[] { r0, stop, dec, end, a1, a1p, a2, a2p }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.stopState = stop;
		dec.endState = end;
		end.startState = dec;
		atn.defineDecisionState(dec);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new PredicateTransition(a1p, 0, 0, false));
		a1p.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new PredicateTransition(a2p, 0, 1, false));
		a2p.addTransition(new AtomTransition(end, 1));
		end.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static CommonTokenStream streamOf(int... types) {
		return new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
	}

	private static BufferedTokenStream bufferedStreamOf(int... types) {
		return new BufferedTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
	}

	private static ParserInterpreter parserFor(ATN atn, TokenStream tokens) {
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'", "'C'", "'D'", "'X'" },
			new String[] { null, "A", "B", "C", "D", "X" });
		return new ParserInterpreter("B2Test", vocab, Arrays.asList("t", "m", "g1", "g2"), atn, tokens);
	}

	@Test
	public void localExactConflictFlagAndFastSllGating() {
		ATN atn = ATNTestHelpers.buildParserAmbiguousAA();
		CommonTokenStream tokens = streamOf(1);
		ParserInterpreter parser = parserFor(atn, tokens);
		ParserATNSimulator sim = parser.getInterpreter();
		sim.setPredictionMode(PredictionMode.LL);

		// Cold build of s : A | A -> local exact conflict on A(1).
		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));

		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = dfa.s0.get();
		assertNotNull(s0);
		DFAState target = s0.getTarget(1);
		assertNotNull(target);
		assertTrue("local exact unpredicated conflict must set FLAG_LOCAL_EXACT_CONFLICT",
			target.isLocalExactConflict());
		assertEquals("public getUnconflictedPrediction ABI must remain INVALID_ALT_NUMBER on conflicts",
			ATN.INVALID_ALT_NUMBER, target.getUnconflictedPrediction());

		// acceptFastSllUnpredicated returns prediction for both allowConflictMask == 0 and -1.
		assertEquals(1, ParserATNSimulator.acceptFastSllUnpredicated(target, 0));
		assertEquals(1, ParserATNSimulator.acceptFastSllUnpredicated(target, -1));

		// Warm tryFastSll hits under LL when !reportAmbiguities.
		assertEquals(1, sim.tryFastSll(tokens, 0));

		// Warm tryFastSll MUST bail (0) when reportAmbiguities == true or LL_EXACT_AMBIG_DETECTION.
		sim.reportAmbiguities = true;
		assertEquals(0, sim.tryFastSll(tokens, 0));
		sim.reportAmbiguities = false;

		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, sim.tryFastSll(tokens, 0));
		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));

		// Warm adaptivePredict under LL and SLL.
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void localExactConflictPreservesColdAmbiguityCallbackWhenReportingEnabled() {
		ATN atn = ATNTestHelpers.buildParserAmbiguousAA();
		CommonTokenStream tokens = streamOf(1);
		ParserInterpreter parser = parserFor(atn, tokens);
		final AtomicInteger ambigs = new AtomicInteger();
		parser.removeErrorListeners();
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public void reportAmbiguity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
										boolean exact, BitSet ambigAlts, ATNConfigSet configs)
			{
				ambigs.incrementAndGet();
			}
		});
		ParserATNSimulator sim = parser.getInterpreter();
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		sim.reportAmbiguities = true;

		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));
		assertEquals("cold ambiguity callback must still fire", 1, ambigs.get());
		// Warm repeat still returns alt 1 cleanly.
		assertEquals(1, sim.adaptivePredict(tokens, 0, ParserRuleContext.EMPTY));
	}

	@Test
	public void localExactConflictExcludedWhenPredicatedOrNonLocalOrInexactOrMutable() {
		// 1. Predicated local exact conflict MUST NOT set FLAG_LOCAL_EXACT_CONFLICT.
		ATN predAtn = buildPredicatedAmbiguousAA();
		CommonTokenStream predTokens = streamOf(1);
		final boolean[] predVals = { false, true };
		Parser predParser = new Parser(predTokens) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "PredTest.g4"; }
			@Override public ATN getATN() { return predAtn; }
			@Override
			public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
				return predVals[predIndex];
			}
		};
		ParserATNSimulator predSim = new ParserATNSimulator(predParser, predAtn);
		predParser.setInterpreter(predSim);
		predSim.setPredictionMode(PredictionMode.LL);

		// Cold + warm must evaluate predicates and pick alt 2 (not alt 1!).
		assertEquals(2, predSim.adaptivePredict(predTokens, 0, ParserRuleContext.EMPTY));
		DFAState predTarget = predAtn.decisionToDFA[0].s0.get().getTarget(1);
		assertNotNull(predTarget);
		assertFalse("predicated conflict must NOT set FLAG_LOCAL_EXACT_CONFLICT",
			predTarget.isLocalExactConflict());
		assertEquals(2, predSim.adaptivePredict(predTokens, 0, ParserRuleContext.EMPTY));
		assertEquals(2, predSim.tryFastSll(predTokens, 0));

		// Flip predicates: warm evaluation must observe updated predicate result.
		predVals[0] = true;
		predVals[1] = false;
		assertEquals(1, predSim.adaptivePredict(predTokens, 0, ParserRuleContext.EMPTY));

		// 2. Direct DFAState edge cases: inexact conflict, dipsIntoOuterContext, mutable configs, null accept clear.
		ATN simpleAtn = ATNTestHelpers.buildParserAmbiguousAA();
		DFA dfa = simpleAtn.decisionToDFA[0];
		ATNState st = simpleAtn.states.get(0);
		BitSet alts = new BitSet();
		alts.set(1);
		alts.set(2);

		// 2a. Non-read-only configs
		ATNConfigSet mutableSet = new ATNConfigSet();
		mutableSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		mutableSet.setConflictInfo(new ConflictInfo(alts, true));
		DFAState mutableState = new DFAState(dfa, mutableSet);
		mutableState.setAcceptState(new AcceptStateInfo(1));
		assertFalse(mutableState.isLocalExactConflict());
		assertEquals(ATN.INVALID_ALT_NUMBER, mutableState.getUnconflictedPrediction());

		// 2b. Inexact conflict (exact == false)
		ATNConfigSet inexactSet = new ATNConfigSet();
		inexactSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		inexactSet.setConflictInfo(new ConflictInfo(alts, false));
		DFAState inexactState = new DFAState(dfa, inexactSet.clone(true));
		inexactState.setAcceptState(new AcceptStateInfo(1));
		assertFalse(inexactState.isLocalExactConflict());
		assertEquals(0, ParserATNSimulator.acceptFastSllUnpredicated(inexactState, 0));
		assertEquals(1, ParserATNSimulator.acceptFastSllUnpredicated(inexactState, -1));

		// 2c. Dips into outer context
		ATNConfigSet dipsSet = new ATNConfigSet();
		ATNConfig dipsCfg = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL);
		dipsCfg.setOuterContextDepth(1);
		dipsSet.add(dipsCfg);
		assertTrue(dipsSet.getDipsIntoOuterContext());
		dipsSet.setConflictInfo(new ConflictInfo(alts, true));
		DFAState dipsState = new DFAState(dfa, dipsSet.clone(true));
		dipsState.setAcceptState(new AcceptStateInfo(1));
		assertFalse(dipsState.isLocalExactConflict());

		// 2d. Valid local exact conflict, then cleared via setAcceptState(null)
		ATNConfigSet localExactSet = new ATNConfigSet();
		localExactSet.add(ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL));
		localExactSet.setConflictInfo(new ConflictInfo(alts, true));
		DFAState localState = new DFAState(dfa, localExactSet.clone(true));
		localState.setAcceptState(new AcceptStateInfo(1));
		assertTrue(localState.isLocalExactConflict());
		localState.setAcceptState(null);
		assertFalse("clearing accept state must clear FLAG_LOCAL_EXACT_CONFLICT", localState.isLocalExactConflict());
	}

	@Test
	public void completeAcceptShadowFullDfaWarmHitColdMissAndPreCallSeek() {
		ContextSensitiveFixture fix = new ContextSensitiveFixture();

		// 1. Pass 1 builds SLL conflict state (+ transient LL); Pass 2 populates ShadowFullDFA (dfa.s0full stays null).
		CommonTokenStream ts0 = streamOf(5, 1, 2);
		ParserInterpreter p0 = parserFor(fix.atn, ts0);
		ParserATNSimulator sim0 = p0.getInterpreter();
		sim0.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim0.adaptivePredict(ts0, 0, fix.ctxG1M()));
		CommonTokenStream ts1 = streamOf(5, 1, 2);
		ParserInterpreter p1 = parserFor(fix.atn, ts1);
		ParserATNSimulator sim1 = p1.getInterpreter();
		sim1.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix.ctxG1M()));
		assertNotNull("ShadowFullDFA must be populated after warm SLL conflict", fix.atn.shadowFullDfas);
		assertNull("dfa.s0full must stay null under shadow full-context mode", fix.atn.decisionToDFA[0].s0full.get());
		assertEquals(0, ts1.index());

		// 2. Warm hit via execDFASllWarmMulti -> completeAccept -> direct ShadowFullDFA.tryWarmPredict.
		// Reset staticLl1Seeded to verify publishStaticLl1Seeds() is invoked on warm shadow hit.
		fix.atn.staticLl1Seeded = false;
		CommonTokenStream ts2 = streamOf(5, 1, 2);
		ParserInterpreter p2 = parserFor(fix.atn, ts2);
		ParserATNSimulator sim2 = p2.getInterpreter();
		sim2.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim2.adaptivePredict(ts2, 0, fix.ctxG1M()));
		assertTrue("publishStaticLl1Seeds must run on warm shadow hit", fix.atn.staticLl1Seeded);
		assertEquals(0, ts2.index());

		// 3. Cold miss in completeAccept -> adaptivePredictSlowAfterWarmShadow (new caller context g2 on [X, A, B, C]).
		CommonTokenStream ts3 = streamOf(5, 1, 2, 3);
		ParserInterpreter p3 = parserFor(fix.atn, ts3);
		ParserATNSimulator sim3 = p3.getInterpreter();
		sim3.setPredictionMode(PredictionMode.LL);
		assertEquals(1, sim3.adaptivePredict(ts3, 0, fix.ctxG2M()));
		assertEquals(0, ts3.index());

		// Warm hit for g2 ([X, A, B, C] -> alt 1) and g1 alt 1 ([X, A, B, B] -> alt 1).
		CommonTokenStream ts4 = streamOf(5, 1, 2, 3);
		assertEquals(1, sim3.adaptivePredict(ts4, 0, fix.ctxG2M()));
		CommonTokenStream ts5 = streamOf(5, 1, 2, 2);
		assertEquals(1, sim3.adaptivePredict(ts5, 0, fix.ctxG1M()));

		// 4. Mandatory pre-call startIndex seek: BufferedTokenStream enters execDFA which advances input.index()
		//    to stopIndex != startIndex before entering completeAccept; completeAccept MUST seek back to startIndex=1!
		BufferedTokenStream bts = bufferedStreamOf(3, 5, 1, 2);
		bts.seek(1);
		ParserInterpreter pBts = parserFor(fix.atn, bts);
		ParserATNSimulator simBts = pBts.getInterpreter();
		simBts.setPredictionMode(PredictionMode.LL);
		assertEquals(2, simBts.adaptivePredict(bts, 0, fix.ctxG1M()));
		assertEquals("stream index must be restored to non-zero startIndex", 1, bts.index());

		// Warm shadow hit at non-zero startIndex on CommonTokenStream.
		CommonTokenStream ts6 = streamOf(3, 5, 1, 2);
		ts6.seek(1);
		ParserInterpreter p6 = parserFor(fix.atn, ts6);
		ParserATNSimulator sim6 = p6.getInterpreter();
		sim6.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim6.adaptivePredict(ts6, 0, fix.ctxG1M(), false));
		assertEquals(1, ts6.index());
	}

	@Test
	public void completeAcceptDirectShadowShortCircuitRespectsAllGuards() {
		// 1. reportAmbiguities = true must bypass short-circuit and invoke reportAttemptingFullContext.
		ContextSensitiveFixture fix1 = new ContextSensitiveFixture();
		CommonTokenStream ts1 = streamOf(5, 1, 2);
		ParserInterpreter p1 = parserFor(fix1.atn, ts1);
		final AtomicInteger fullCtxAttempts = new AtomicInteger();
		p1.removeErrorListeners();
		p1.addErrorListener(new BaseErrorListener() {
			@Override
			public void reportAttemptingFullContext(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
													BitSet conflictingAlts, SimulatorState conflictState)
			{
				fullCtxAttempts.incrementAndGet();
			}
		});
		ParserATNSimulator sim1 = p1.getInterpreter();
		sim1.setPredictionMode(PredictionMode.LL);
		// Warm SLL DFA + shadowFullDfas first while reportAmbiguities == false (2 passes).
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix1.ctxG1M()));
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix1.ctxG1M()));
		assertNotNull(fix1.atn.shadowFullDfas);
		// Now enable reportAmbiguities: warm SLL conflict MUST bypass shadow short-circuit and reportAttemptingFullContext!
		sim1.reportAmbiguities = true;
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix1.ctxG1M()));
		assertEquals(1, fullCtxAttempts.get());

		// 2. enable_global_context_dfa = true must bypass short-circuit and populate dfa.s0full.
		sim1.reportAmbiguities = false;
		sim1.enable_global_context_dfa = true;
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix1.ctxG1M()));
		assertNotNull("enable_global_context_dfa must populate dfa.s0full", fix1.atn.decisionToDFA[0].s0full.get());

		// 3. With dfa.s0full != null and enable_global_context_dfa = false, guard dfa.s0full.get() == null skips short-circuit cleanly.
		sim1.enable_global_context_dfa = false;
		assertEquals(2, sim1.adaptivePredict(ts1, 0, fix1.ctxG1M()));

		// 4. Non-base simulator subclass (!isBaseSimulator) must bypass short-circuit and invoke overridden adaptivePredict.
		final AtomicInteger subclassFullCalls = new AtomicInteger();
		ContextSensitiveFixture fix2 = new ContextSensitiveFixture();
		CommonTokenStream ts2 = streamOf(5, 1, 2);
		ParserInterpreter p2 = parserFor(fix2.atn, ts2);
		// Warm SLL DFA + shadowFullDfas using base sim first (2 passes).
		assertEquals(2, p2.getInterpreter().adaptivePredict(ts2, 0, fix2.ctxG1M()));
		assertEquals(2, p2.getInterpreter().adaptivePredict(ts2, 0, fix2.ctxG1M()));
		assertNotNull(fix2.atn.shadowFullDfas);
		ParserATNSimulator subSim = new ParserATNSimulator(p2, fix2.atn) {
			@Override
			public int adaptivePredict(TokenStream input, int decision, ParserRuleContext outerContext, boolean useContext) {
				if (useContext) {
					subclassFullCalls.incrementAndGet();
				}
				return super.adaptivePredict(input, decision, outerContext, useContext);
			}
		};
		subSim.setPredictionMode(PredictionMode.LL);
		assertEquals(2, subSim.adaptivePredict(ts2, 0, fix2.ctxG1M()));
		assertEquals("non-base simulator must invoke virtual adaptivePredict(..., true)", 1, subclassFullCalls.get());

		// 5. Conflict state with predicates != null while shadowFullDfas != null must skip short-circuit and evaluate predicates.
		ContextSensitiveFixture fix3 = new ContextSensitiveFixture();
		CommonTokenStream ts3 = streamOf(5, 1, 2);
		ParserInterpreter p3 = parserFor(fix3.atn, ts3);
		assertEquals(2, p3.getInterpreter().adaptivePredict(ts3, 0, fix3.ctxG1M()));
		assertEquals(2, p3.getInterpreter().adaptivePredict(ts3, 0, fix3.ctxG1M()));
		assertNotNull(fix3.atn.shadowFullDfas);
		DFAState sConflict = fix3.atn.decisionToDFA[0].s0.get().getTarget(5).getTarget(1).getTarget(2);
		assertNotNull(sConflict);
		sConflict.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.NONE, 1),
			new DFAState.PredPrediction(SemanticContext.NONE, 2)
		};
		assertEquals(2, p3.getInterpreter().adaptivePredict(ts3, 0, fix3.ctxG1M()));
	}

	@Test
	public void extractedColdHelpersTokenNameDumpDeadEndRepeatedEofAndContextSymbol() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		CommonTokenStream ts = streamOf(1, 2);
		ParserInterpreter p = parserFor(atn, ts);
		ParserATNSimulator sim = p.getInterpreter();

		// getTokenName (EOF, known display name, raw int display name, null parser)
		assertEquals("EOF", sim.getTokenName(Token.EOF));
		assertEquals("'A'<1>", sim.getTokenName(1));
		assertEquals("99", sim.getTokenName(99));
		ParserATNSimulator nullParserSim = new ParserATNSimulator(null, atn);
		assertEquals("1", nullParserSim.getTokenName(1));

		// dumpDeadEndConfigs (no edges, AtomTransition, SetTransition, NotSetTransition)
		ATNConfigSet dead = new ATNConfigSet();
		BasicState sNone = new BasicState(); sNone.stateNumber = 10;
		BasicState sAtom = new BasicState(); sAtom.stateNumber = 11;
		sAtom.addTransition(new AtomTransition(sNone, 1));
		BasicState sSet = new BasicState(); sSet.stateNumber = 12;
		sSet.addTransition(new SetTransition(sNone, IntervalSet.of(1, 2)));
		BasicState sNot = new BasicState(); sNot.stateNumber = 13;
		sNot.addTransition(new NotSetTransition(sNone, IntervalSet.of(2)));
		BasicState sWild = new BasicState(); sWild.stateNumber = 14;
		sWild.addTransition(new WildcardTransition(sNone));
		dead.add(ATNConfig.create(sNone, 1, PredictionContext.EMPTY_LOCAL));
		dead.add(ATNConfig.create(sAtom, 1, PredictionContext.EMPTY_LOCAL));
		dead.add(ATNConfig.create(sSet, 1, PredictionContext.EMPTY_LOCAL));
		dead.add(ATNConfig.create(sNot, 1, PredictionContext.EMPTY_LOCAL));
		dead.add(ATNConfig.create(sWild, 1, PredictionContext.EMPTY_LOCAL));
		NoViableAltException nvae = new NoViableAltException(p, ts, ts.LT(1), ts.LT(1), dead, ParserRuleContext.EMPTY);
		PrintStream origErr = System.err;
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(baos));
			sim.dumpDeadEndConfigs(nvae);
		}
		finally {
			System.setErr(origErr);
		}
		String dumped = baos.toString();
		assertTrue(dumped.contains("no edges"));
		assertTrue(dumped.contains("Atom 'A'<1>"));
		assertTrue(dumped.contains("Set "));
		assertTrue(dumped.contains("~Set "));

		// repeatedEof (SLL identity, LL distinct vs same ctx, non-interned stateNumber < 0 config equality)
		DFA dfa = atn.decisionToDFA[0];
		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(sNone, 1, PredictionContext.EMPTY_LOCAL));
		DFAState d1 = new DFAState(dfa, cfgA.clone(true));
		d1.stateNumber = 1;
		DFAState dUninterned1 = new DFAState(dfa, cfgA.clone(true));
		DFAState dUninterned2 = new DFAState(dfa, cfgA.clone(true));

		ArrayList<DFAState> states = new ArrayList<DFAState>();
		ArrayList<ParserRuleContext> ctxs = new ArrayList<ParserRuleContext>();
		ParserRuleContext ctx1 = new ParserRuleContext(ParserRuleContext.EMPTY, 1);
		ParserRuleContext ctx2 = new ParserRuleContext(ParserRuleContext.EMPTY, 2);
		assertFalse(ParserSimulatorColdSupport.repeatedEof(states, ctxs, d1, ctx1, true));
		assertFalse("different context is progress, not repeat",
			ParserSimulatorColdSupport.repeatedEof(states, ctxs, d1, ctx2, true));
		assertTrue("same state and context is repeat",
			ParserSimulatorColdSupport.repeatedEof(states, ctxs, d1, ctx1, true));
		assertFalse(ParserSimulatorColdSupport.repeatedEof(states, null, dUninterned1, null, false));
		assertTrue("non-interned equal configs must be detected as repeat",
			ParserSimulatorColdSupport.repeatedEof(states, null, dUninterned2, null, false));
		ArrayList<DFAState> nullCtxStates = new ArrayList<DFAState>();
		assertFalse("contexts == null with useContext == true must not throw NPE",
			ParserSimulatorColdSupport.repeatedEof(nullCtxStates, null, d1, ctx1, true));
		assertTrue("repeat detected cleanly when contexts == null and useContext == true",
			ParserSimulatorColdSupport.repeatedEof(nullCtxStates, null, d1, ctx2, true));

		// DFAState.setContextSymbol (negative offset no-op + valid symbol)
		d1.setContextSensitive(atn);
		d1.setContextSymbol(-100);
		assertFalse(d1.isContextSymbol(-100));
		d1.setContextSymbol(1);
		assertTrue(d1.isContextSymbol(1));
		assertTrue(d1.contextSymbolAfterEdge(1));
	}

	@Test
	public void completeAcceptWarmHitPreservesOuterDfaAndExecDFAPath() {
		ContextSensitiveFixture fix = new ContextSensitiveFixture();
		CommonTokenStream warmTs = streamOf(5, 1, 2);
		ParserInterpreter warmParser = parserFor(fix.atn, warmTs);
		// Warm SLL DFA + shadowFullDfas (2 passes).
		assertEquals(2, warmParser.getInterpreter().adaptivePredict(warmTs, 0, fix.ctxG1M()));
		assertEquals(2, warmParser.getInterpreter().adaptivePredict(warmTs, 0, fix.ctxG1M()));
		assertNotNull(fix.atn.shadowFullDfas);

		// Direct useContext=true exercises adaptivePredictSlow -> ShadowFullDFA.tryWarmPredict hit.
		CommonTokenStream ts = streamOf(3, 5, 1, 2);
		ts.seek(1);
		ParserInterpreter p = parserFor(fix.atn, ts);
		ParserATNSimulator sim = p.getInterpreter();
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim.adaptivePredict(ts, 0, fix.ctxG1M(), true));
		assertEquals(1, ts.index());
		// Direct useContext=true on cold context g2 exercises adaptivePredictSlow miss -> adaptivePredictSlowAfterWarmShadow.
		CommonTokenStream tsCold = streamOf(3, 5, 1, 2, 3);
		tsCold.seek(1);
		assertEquals(1, sim.adaptivePredict(tsCold, 0, fix.ctxG2M(), true));
		assertEquals(1, tsCold.index());
	}

	@Test
	public void parserSimAdaptivePredictCompleteAcceptExecAtnAndAddDfaStateEdgeBranches() throws Exception {
		// 1. L723 (adaptivePredict with la < 0 i.e. EOF on warm/ll1 path) and L902/924/983 (outerContext == null)
		ATN atn = ATNTestHelpers.buildParserAorB();
		CommonTokenStream eofTs = streamOf(Token.EOF);
		ParserATNSimulator nullParserSim = new ParserATNSimulator(atn);
		assertEquals(1, nullParserSim.adaptivePredict(eofTs, 0, null));
		assertEquals(1, nullParserSim.adaptivePredict(eofTs, 0, null));

		// 2. L1346 & L1351: completeAccept with dfa.s0full != null (L1351) and non-DecisionState atnStartState (L1346)
		ContextSensitiveFixture fix = new ContextSensitiveFixture();
		CommonTokenStream ts = streamOf(5, 1, 2);
		ParserInterpreter parser = parserFor(fix.atn, ts);
		ParserATNSimulator sim = parser.getInterpreter();
		DFA dfa0 = fix.atn.decisionToDFA[0];
		ATNConfigSet confSet = new ATNConfigSet();
		confSet.add(ATNConfig.create(fix.atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		confSet.add(ATNConfig.create(fix.atn.states.get(0), 2, PredictionContext.EMPTY_LOCAL));
		java.util.BitSet cbs = new java.util.BitSet(); cbs.set(1); cbs.set(2);
		confSet.setConflictInfo(new ConflictInfo(cbs, false));
		DFAState confAcc = new DFAState(dfa0, confSet.clone(true));
		confAcc.setAcceptState(new AcceptStateInfo(1));
		// Populate dfa0.s0full so L1351 sees dfa.s0full.get() != null!
		DFAState fakeFull = new DFAState(dfa0, new ATNConfigSet().clone(true));
		dfa0.s0full.set(fakeFull);
		Class<?>[] caSig = new Class<?>[] {
			DFA.class, TokenStream.class, ParserRuleContext.class, ParserRuleContext.class,
			DFAState.class, int.class, int.class, boolean.class, boolean.class, boolean.class
		};
		assertEquals(2, ((Integer) ReflectTestSupport.invoke(sim, "completeAccept", caSig,
			dfa0, ts, fix.ctxG1M(), fix.ctxG1M(), confAcc, 0, 1, false, true, true)).intValue());
		dfa0.s0full.set(null);

		// L1346: dfa.atnStartState not a DecisionState
		BasicState nonDecSt = new BasicState();
		nonDecSt.atn = fix.atn;
		DFA nonDecDfa = new DFA(nonDecSt, 0);
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(sim, "completeAccept", caSig,
			nonDecDfa, ts, fix.ctxG1M(), fix.ctxG1M(), confAcc, 0, 1, false, true, false)).intValue());

		// 3. L1818/1848/1895/1905-1906/1910: execATN with predicated ambiguous accept state under reportAmbiguities=true
		//    where 0, 1, and 2 predicates evaluate true and conflictIndex != startIndex!
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState pr0 = pb.rule(0);
		BasicBlockStartState pdec = pb.block(0);
		BasicState a1 = pb.basic(0), p1 = pb.basic(0), b1 = pb.basic(0);
		BasicState a2 = pb.basic(0), p2 = pb.basic(0), b2 = pb.basic(0);
		ATNTestHelpers.eps(pr0, pdec);
		ATNTestHelpers.eps(pdec, p1); ATNTestHelpers.eps(pdec, p2);
		ATNTestHelpers.pred(p1, a1, 0, 0, false); ATNTestHelpers.atom(a1, b1, 1); ATNTestHelpers.atom(b1, pdec.endState, 2);
		ATNTestHelpers.pred(p2, a2, 0, 1, false); ATNTestHelpers.atom(a2, b2, 1); ATNTestHelpers.atom(b2, pdec.endState, 2);
		ATNTestHelpers.eps(pdec.endState, pr0.stopState);
		ATN predAtn = pb.build();
		final boolean[] pRes = new boolean[] { true, true };
		CommonTokenStream pts = streamOf(1, 2);
		StubRecognizers.StubParser predParser = new StubRecognizers.StubParser(
			predAtn, pts, ATNTestHelpers.vocabOf("A", "B"), new String[] { "r0" }) {
			@Override public boolean sempred(org.antlr.v4.runtime.RuleContext ctx, int ruleIndex, int predIndex) {
				return pRes[predIndex];
			}
		};
		ParserATNSimulator predSim = new ParserATNSimulator(predParser, predAtn);
		predSim.reportAmbiguities = true;
		predSim.setPredictionMode(PredictionMode.SLL);
		// 2 preds true -> reports ambiguity at conflictIndex != startIndex (L1895, L1905-1906, L1910)!
		assertEquals(1, predSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext()));
		// 1 pred true -> unique pred accept (L1895)!
		predAtn.clearDFA();
		pRes[0] = false; pRes[1] = true;
		pts.seek(0);
		assertEquals(2, predSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext()));
		// 0 preds true -> NoViableAltException (L1895)!
		predAtn.clearDFA();
		pRes[0] = false; pRes[1] = false;
		pts.seek(0);
		try {
			predSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext());
			fail("expected NoViableAltException");
		}
		catch (org.antlr.v4.runtime.NoViableAltException expected) {
			assertSame(predParser, expected.getRecognizer());
			assertEquals(1, expected.getOffendingToken().getType());
		}

		// 4. L2054 (computeReachSet with useContext && !enable_global_context_dfa && s0.stateNumber >= 0 vs < 0)
		//    and L3082 (addDFAState with enableDfa == false across base/sub/reportAmbiguities/LL_EXACT)
		DFA pDfa = predAtn.decisionToDFA[0];
		ATNConfigSet outerSet = new ATNConfigSet();
		outerSet.setOutermostConfigSet(true);
		outerSet.add(ATNConfig.create(predAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		outerSet.add(ATNConfig.create(predAtn.states.get(0), 2, PredictionContext.EMPTY_FULL));
		ParserATNSimulator baseNoGlobal = new ParserATNSimulator(predAtn);
		baseNoGlobal.enable_global_context_dfa = false;
		baseNoGlobal.reportAmbiguities = false;
		baseNoGlobal.setPredictionMode(PredictionMode.LL);
		assertNotNull(baseNoGlobal.addDFAState(pDfa, outerSet, new PredictionContextCache()));
		ATNConfigSet outerSet2 = new ATNConfigSet();
		outerSet2.setOutermostConfigSet(true);
		outerSet2.add(ATNConfig.create(predAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		outerSet2.add(ATNConfig.create(predAtn.states.get(0), 2, PredictionContext.EMPTY_FULL));
		baseNoGlobal.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertNotNull(baseNoGlobal.addDFAState(pDfa, outerSet2, new PredictionContextCache()));
		ATNConfigSet outerSet3 = new ATNConfigSet();
		outerSet3.setOutermostConfigSet(true);
		outerSet3.add(ATNConfig.create(predAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		outerSet3.add(ATNConfig.create(predAtn.states.get(0), 2, PredictionContext.EMPTY_FULL));
		ParserATNSimulator subNoGlobal = new ParserATNSimulator(predAtn) { };
		subNoGlobal.enable_global_context_dfa = false;
		assertNotNull(subNoGlobal.addDFAState(pDfa, outerSet3, new PredictionContextCache()));
	}
}
