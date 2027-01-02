/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfg;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfgs;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorBranchesAndClosure.buildTwoAltSeqAtn;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorCore.*;
import static org.junit.Assert.*;

/**
 * Unit tests for {@link ProfilingATNSimulator}, {@link ParseInfo}, decision event
 * records, {@link ATNDeserializationOptions}, {@link PredictionMode}, and
 * {@link ReachConfigSource}.
 */
public class TestProfilingPredictionModeAndReach {

	private static final class SlowOnlyProfiler extends ProfilingATNSimulator {
		SlowOnlyProfiler(Parser parser) { super(parser); }
	}

	/**
	 * Builds two-caller context ATNs:
	 * variant 0 = {@code t: X A B | X A; s1: t C; s2: t D;}
	 * variant 1 = {@code t: A | eps; s1: t A; s2: t B;}
	 * variant 2 = {@code t: A B | A; s1: t C; s2: t B;}
	 */
	static ATN buildTwoCallerAtn(int variant, int[] invOut) {
		AtnBuilder b = AtnBuilder.parser(5);
		BasicBlockStartState dec = singleRuleBlock(b);
		RuleStartState t = (RuleStartState) b.atn.states.get(0);
		RuleStartState s1 = b.rule(1);
		RuleStartState s2 = b.rule(2);
		BasicState[] a = basics(b, 0, 2);
		epsAll(dec, a[0], a[1]);
		if (variant == 0) {
			b.chainAtoms(0, a[0], dec.endState, 5, 1, 2);
			b.chainAtoms(0, a[1], dec.endState, 5, 1);
		}
		else if (variant == 1) {
			atom(a[0], dec.endState, 1);
			eps(a[1], dec.endState);
		}
		else {
			b.chainAtoms(0, a[0], dec.endState, 1, 2);
			atom(a[1], dec.endState, 1);
		}
		BasicState[] r1 = basics(b, 1, 2);
		BasicState[] r2 = basics(b, 2, 2);
		eps(s1, r1[0]);
		callAtom(r1[0], t, r1[1], s1.stopState, variant == 1 ? 1 : 3);
		eps(s2, r2[0]);
		callAtom(r2[0], t, r2[1], s2.stopState, variant == 0 ? 4 : 2);
		epsAll(t.stopState, r1[1], r2[1]);
		invOut[0] = r1[0].stateNumber;
		invOut[1] = r2[0].stateNumber;
		return finish(b);
	}

	private static DFAState emptyDfaState() {
		return new DFAState(new EmptyEdgeMap<DFAState>(0, 10), new EmptyEdgeMap<DFAState>(-1, 10), new ATNConfigSet());
	}

	static CommonTokenStream channelStream(int... typesAndChannels) {
		List<Token> toks = new ArrayList<Token>();
		for (int i = 0; i < typesAndChannels.length; i += 2) {
			CommonToken ct = new CommonToken(typesAndChannels[i], "t" + i);
			ct.setChannel(typesAndChannels[i + 1]);
			toks.add(ct);
		}
		toks.add(new CommonToken(Token.EOF, "<EOF>"));
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		return cts;
	}

	private static ParserInterpreter interpreter(ATN atn, TokenStream input) {
		return new ParserInterpreter("Prof.g4", vocabABC(), Collections.singletonList("r0"), atn, input);
	}

	private static ProfilingATNSimulator attachProf(ParserInterpreter p) {
		ProfilingATNSimulator prof = new ProfilingATNSimulator(p);
		p.setInterpreter(prof);
		return prof;
	}

	private static void consumeN(TokenStream ts, int count) {
		for (int i = 0; i < count; i++) {
			ts.consume();
		}
	}

	private static void checkProfGuard(ProfilingATNSimulator prof, boolean localCtx, boolean forceGlobal, boolean ll1, PredictionMode mode) {
		prof.always_try_local_context = localCtx;
		prof.force_global_context = forceGlobal;
		prof.optimize_ll1 = ll1;
		prof.setPredictionMode(mode);
		assertEquals(1, predict(prof, 1, 2));
	}

	@Test
	public void testEventHierarchySimulatorStateConflictInfoAndDeserializationOptions() {
		DFAState s0 = emptyDfaState();
		SimulatorState st = new SimulatorState(null, s0, false, null);
		assertTrue(st.outerContext != null && st.s0 == s0 && !st.useContext && st.remainingOuterContext == null);
		ParserRuleContext ctx = new ParserRuleContext();
		SimulatorState st2 = new SimulatorState(ctx, s0, true, ctx);
		assertTrue(st2.outerContext == ctx && st2.useContext);

		TokenStream input = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		SimulatorState state = new SimulatorState(null, emptyDfaState(), true, null);
		BitSet alts = bitset(1, 2);

		AmbiguityInfo ambig = new AmbiguityInfo(0, state, alts, input, 0, 1);
		assertTrue(ambig.decision == 0 && ambig.getAmbiguousAlternatives() == alts
			&& ambig.fullCtx && ambig.startIndex == 0 && ambig.stopIndex == 1
			&& ambig.input == input && ambig.state == state);
		assertTrue(new ContextSensitivityInfo(1, state, input, 0, 2).fullCtx
			&& new ErrorInfo(2, state, input, 0, 3).fullCtx);
		LookaheadEventInfo look = new LookaheadEventInfo(3, state, 1, input, 0, 4, false);
		PredicateEvalInfo pe = new PredicateEvalInfo(state, 4, input, 0, 5, SemanticContext.NONE, true, 1);
		DecisionEventInfo base = new DecisionEventInfo(9, null, input, 1, 2, false);
		assertTrue(look.predictedAlt == 1 && !look.fullCtx
			&& pe.semctx == SemanticContext.NONE && pe.evalResult && pe.predictedAlt == 1
			&& base.decision == 9 && base.state == null && !base.fullCtx);

		ConflictInfo c1 = new ConflictInfo(alts, true);
		ConflictInfo c2 = new ConflictInfo(alts, true);
		assertTrue(c1.isExact() && c1.getConflictedAlts() == alts && c1.equals(c2) && c1.hashCode() == c2.hashCode()
			&& !c1.equals(new ConflictInfo(alts, false)) && c1.equals(c1) && !c1.equals(null) && !c1.equals("x"));

		DecisionInfo info = new DecisionInfo(5);
		assertTrue(info.decision == 5 && info.invocations == 0
			&& info.contextSensitivities != null && info.errors != null
			&& info.ambiguities != null && info.predicateEvals != null
			&& info.toString().contains("decision=5"));

		ATNDeserializationOptions def = ATNDeserializationOptions.getDefaultOptions();
		assertTrue(def.isReadOnly() && def.isVerifyATN() && !def.isGenerateRuleBypassTransitions() && def.isOptimize());
		assertThrows(IllegalStateException.class, () -> def.setVerifyATN(false));
		ATNDeserializationOptions opts = new ATNDeserializationOptions();
		assertFalse(opts.isReadOnly());
		opts.setVerifyATN(false);
		opts.setGenerateRuleBypassTransitions(true);
		opts.setOptimize(false);
		ATNDeserializationOptions copy = new ATNDeserializationOptions(opts);
		assertTrue(!copy.isVerifyATN() && copy.isGenerateRuleBypassTransitions() && !copy.isOptimize());
		copy.makeReadOnly();
		assertTrue(copy.isReadOnly());

		ATN aOrB = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = createParser(aOrB, 1);
		p.parse(0);
		DFA dfa = aOrB.decisionToDFA[0];
		SimulatorState held = p.getInterpreter().getStartState(dfa, p.getInputStream(), ParserRuleContext.EMPTY, false);
		SimulatorState second = p.getInterpreter().getStartState(dfa, p.getInputStream(), ParserRuleContext.EMPTY, false);
		assertTrue(held != second && held.s0 == second.s0);
		DFAState heldS0 = held.s0;
		resetAndParse(p);
		assertTrue(heldS0 == held.s0 && !held.useContext);
		assertFalse(new ParserATNSimulator(new ATN(ATNType.PARSER, 2)).snapshotStartState());
		assertTrue(new ParserATNSimulator(new ATN(ATNType.PARSER, 2)) {
			@Override protected boolean snapshotStartState() { return true; }
		}.snapshotStartState());
	}

	@Test
	public void testProfilingSimulatorRealisticDecisionsLoopsPredicatesAndParseInfo() {
		List<String> sRule = Collections.singletonList("s");
		ATN atn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(atn, sRule, 1);
		ProfilingATNSimulator prof = attachProf(p);
		ParseInfo pi0 = new ParseInfo(prof);
		assertTrue(pi0.getDecisionInfo().length == atn.getNumberOfDecisions()
			&& pi0.getLLDecisions().isEmpty() && pi0.getDFASize() >= 0 && pi0.getDFASize(0) >= 0
			&& prof.getCurrentState() == null && pi0.getDecisionInfo() == prof.getDecisionInfo()
			&& prof.snapshotStartState());
		assertEquals(0, pi0.getTotalTimeInPrediction() + pi0.getTotalSLLLookaheadOps() + pi0.getTotalLLLookaheadOps()
			+ pi0.getTotalSLLATNLookaheadOps() + pi0.getTotalLLATNLookaheadOps() + pi0.getTotalATNLookaheadOps());

		p.setProfile(true);
		assertNotNull(p.parse(0));
		ParseInfo pi = p.getParseInfo();
		assertTrue(pi.getTotalTimeInPrediction() >= 0 && pi.getTotalSLLLookaheadOps() >= 0
			&& pi.getTotalATNLookaheadOps() >= 0 && pi.getDFASize() >= 0);
		p.getInputStream().seek(0);
		p.reset();
		p.setProfile(true);
		assertNotNull(p.parse(0));

		ParserInterpreter amb = parser(ATNTestHelpers.buildParserAmbiguousAA(), sRule, 1);
		amb.removeErrorListeners();
		amb.addErrorListener(new DiagnosticErrorListener(false));
		ProfilingATNSimulator ambProf = attachProf(amb);
		ambProf.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertTrue(amb.parse(0) != null && ambProf.getDecisionInfo()[0].invocations >= 1);

		for (ATN loopAtn : new ATN[] { ATNTestHelpers.buildParserAStar(), ATNTestHelpers.buildParserAPlus() }) {
			ParserInterpreter lp = parser(loopAtn, sRule, 1, 1);
			lp.setProfile(true);
			assertTrue(lp.parse(0) != null && lp.getParseInfo().getDecisionInfo() != null);
		}

		for (boolean forceGlobal : new boolean[] { false, true }) {
			ParserInterpreter cs = parser(ATNTestHelpers.buildParserContextSensitive(), Arrays.asList("s", "t"), 1, forceGlobal ? 1 : 2);
			cs.removeErrorListeners();
			cs.addErrorListener(new DiagnosticErrorListener(false));
			ProfilingATNSimulator csProf = attachProf(cs);
			csProf.enable_global_context_dfa = !forceGlobal;
			csProf.force_global_context = forceGlobal;
			assertNotNull(cs.parse(0));
			ParseInfo csPi = new ParseInfo(csProf);
			assertTrue(csPi.getLLDecisions() != null && csPi.getDFASize(0) >= 0 && csPi.getTotalLLLookaheadOps() >= 0
				&& csPi.getTotalSLLATNLookaheadOps() >= 0 && csPi.getTotalLLATNLookaheadOps() >= 0);
		}

		for (boolean bail : new boolean[] { true, false }) {
			ParserInterpreter errP = parser(ATNTestHelpers.buildParserAorB(), sRule, 3);
			errP.removeErrorListeners();
			if (bail) {
				errP.setErrorHandler(new BailErrorStrategy());
			}
			attachProf(errP).optimize_ll1 = bail;
			for (int i = 0; i < (bail ? 1 : 2); i++) {
				try {
					errP.parse(0);
				}
				catch (RuntimeException expected) {
				}
				errP.reset();
			}
		}

		ParserInterpreter fullP = parser(ATNTestHelpers.buildParserAorB(), sRule, 1);
		ProfilingATNSimulator fullProf = attachProf(fullP);
		fullProf.optimize_ll1 = false;
		fullProf.force_global_context = true;
		fullProf.enable_global_context_dfa = true;
		assertNotNull(fullP.parse(0));
		fullP.reset();
		assertTrue(fullP.parse(0) != null
			&& fullProf.getDecisionInfo()[0].LL_MinLook >= 0 && fullProf.getDecisionInfo()[0].LL_DFATransitions >= 0);

		ParserInterpreter predP = predInterpreter(ATNTestHelpers.buildParserWithPredicate(), true, 1);
		attachProf(predP);
		assertNotNull(predP.parse(0));
	}

	@Test
	public void testProfilingWarmSllParityMinLookShrinkGuardsAndLlFallback() {
		ATN atn = buildSimpleDecisionAtn(false, false);
		DFA dfa = atn.decisionToDFA[0];
		DFAState[] m = new DFAState[7];
		for (int i = 0; i < m.length; i++) {
			m[i] = makeMidState(dfa, 10 + i);
		}
		DFAState acc1 = makeAcceptState(dfa, 1, false, false);
		DFAState acc2 = makeAcceptState(dfa, 2, false, false);
		DFAState accConf = makeAcceptState(dfa, 1, true, false);
		DFAState accPred = makeAcceptState(dfa, 2, false, true);
		setTargets(m[0], new int[] { 1, 2, 4, 5, 6, 7, 8, 9, IntStream.EOF },
			acc1, m[1], accConf, accPred, m[2], m[3], m[4], ATNSimulator.ERROR, m[6]);
		setTargets(m[1], new int[] { 3, 4 }, acc2, m[5]);
		m[5].setTarget(3, acc2);
		m[2].setTarget(3, accConf);
		m[3].setTarget(3, accPred);
		m[4].setTarget(3, ATNSimulator.ERROR);
		m[6].setTarget(IntStream.EOF, acc1);
		dfa.s0.set(m[0]);

		int[] seq = new int[] { 1, 0, 2, 0, 99, 1, 99, 1, 3, 0, 4, 0, 6, 0, 3, 0 };
		CommonTokenStream fastTs = channelStream(seq);
		CommonTokenStream slowTs = channelStream(seq);
		ParserInterpreter pFast = interpreter(atn, fastTs);
		ParserInterpreter pSlow = interpreter(atn, slowTs);
		ProfilingATNSimulator fastProf = attachProf(pFast);
		SlowOnlyProfiler slowProf = new SlowOnlyProfiler(pSlow);
		fastProf.setPredictionMode(PredictionMode.SLL);
		slowProf.setPredictionMode(PredictionMode.SLL);
		pSlow.setInterpreter(slowProf);

		ParserRuleContext ctx = ParserRuleContext.EMPTY;
		assertTrue(fastProf.adaptivePredict(fastTs, 0, ctx) == 1 && fastProf.currentDecision == -1);
		assertEquals(1, slowProf.adaptivePredict(slowTs, 0, ctx));
		SimulatorState st1 = fastProf.getCurrentState();
		assertTrue(st1.s0 == acc1 && st1 == fastProf.getCurrentState());

		int[] advances = new int[] { 1, 2, 1 };
		int[] expectedAlts = new int[] { 2, 1, 1 };
		for (int i = 0; i < advances.length; i++) {
			consumeN(fastTs, advances[i]);
			consumeN(slowTs, advances[i]);
			assertEquals(expectedAlts[i], fastProf.adaptivePredict(fastTs, 0, ctx));
			assertEquals(expectedAlts[i], slowProf.adaptivePredict(slowTs, 0, ctx));
		}

		DecisionInfo fi = fastProf.getDecisionInfo()[0];
		DecisionInfo si = slowProf.getDecisionInfo()[0];
		assertArrayEquals(
			new long[] { si.invocations, si.SLL_DFATransitions, si.SLL_TotalLook, si.SLL_MinLook, si.SLL_MaxLook,
				si.SLL_MaxLookEvent.startIndex, si.SLL_MaxLookEvent.stopIndex },
			new long[] { fi.invocations, fi.SLL_DFATransitions, fi.SLL_TotalLook, fi.SLL_MinLook, fi.SLL_MaxLook,
				fi.SLL_MaxLookEvent.startIndex, fi.SLL_MaxLookEvent.stopIndex });

		fastProf.setPredictionMode(PredictionMode.LL);
		assertTrue(fastProf.adaptivePredict(channelStream(4, 0), 0, null) == 1 && fastProf.getCurrentState() != null
			&& fastProf.adaptivePredict(channelStream(5, 0), 0, ctx) == 2
			&& fastProf.adaptivePredict(channelStream(7, 0, 3, 0), 0, ctx) == 2
			&& fastProf.adaptivePredict(channelStream(), 0, ctx) == 1);
		CommonTokenStream sEof = channelStream(2, 0);
		sEof.consume();
		assertTrue(fastProf.adaptivePredict(sEof, 0, ctx) == 1 && fastProf.adaptivePredict(bufferedStream(1), 0, ctx) == 1);
		assertThrows(NoViableAltException.class, () -> fastProf.adaptivePredict(channelStream(8, 0, 3, 0), 0, ctx));

		CommonTokenStream mTs = channelStream(2, 0, 99, 1, 99, 1, 3, 0, 2, 0, 3, 0, 2, 0, 4, 0, 3, 0, 6, 0, 3, 0);
		ParserInterpreter mp = interpreter(atn, mTs);
		ProfilingATNSimulator mProf = attachProf(mp);
		mProf.setPredictionMode(PredictionMode.SLL);
		assertTrue(mProf.adaptivePredict(mTs, 0, ctx) == 2 && mProf.getDecisionInfo()[0].SLL_MinLook == 4);
		consumeN(mTs, 2);
		assertTrue(mProf.adaptivePredict(mTs, 0, ctx) == 2 && mProf.getDecisionInfo()[0].SLL_MinLook == 2);
		mProf.setPredictionMode(PredictionMode.LL);
		consumeN(mTs, 2);
		assertEquals(2, mProf.adaptivePredict(mTs, 0, ctx));
		consumeN(mTs, 3);
		assertThrows(NoViableAltException.class, () -> mProf.adaptivePredict(mTs, 0, ctx));
		assertThrows(ArrayIndexOutOfBoundsException.class, () -> mProf.adaptivePredict(mTs, -1, ctx));
		assertThrows(ArrayIndexOutOfBoundsException.class, () -> mProf.adaptivePredict(mTs, 99, ctx));

		CommonTokenStream customStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(2, "t2"), new CommonToken(3, "c3") { }, new CommonToken(Token.EOF, "<EOF>")
		)));
		customStream.fill();
		assertEquals(2, mProf.adaptivePredict(customStream, 0, ctx));
		ParserATNSimulator baseSim = new ParserATNSimulator(mp, atn);
		baseSim.setPredictionMode(PredictionMode.SLL);
		assertTrue(baseSim.adaptivePredict(customStream, 0, ctx) == 2 && baseSim.adaptivePredict(bufferedStream(2, 3), 0, ctx) == 2);

		for (boolean sllFlag : new boolean[] { false, true }) {
			ATN precAtn = buildSimpleDecisionAtn(true, sllFlag);
			DFA psDfa = precAtn.decisionToDFA[0];
			DFAState ps0 = makeMidState(psDfa, 40);
			ps0.setTarget(1, makeAcceptState(psDfa, 1, false, false));
			psDfa.setPrecedenceStartState(0, false, ps0);
			CommonTokenStream pts = channelStream(1, 0);
			ProfilingATNSimulator pp = new ProfilingATNSimulator(interpreter(precAtn, pts));
			assertTrue(pp.adaptivePredict(pts, 0, ctx) == 1 && pp.currentDecision == -1);
		}

		int[] invX = new int[2];
		int[] inv2 = new int[2];
		Vocabulary v5 = vocabOf("A", "B", "C", "D", "X");
		List<String> tRules = Arrays.asList("t", "s1", "s2");
		ProfilingATNSimulator profX = attachProf(createParser(buildTwoCallerAtn(0, invX), v5, tRules, 5, 1, 3));
		profX.enable_global_context_dfa = true;
		profX.force_global_context = true;
		profX.optimize_ll1 = false;
		ParserRuleContext ctxS1 = new ParserRuleContext(ctx, invX[0]);
		assertTrue(predict(profX, 0, ctxS1, 5, 1, 3) == 2 && predict(profX, 0, ctxS1, 5, 1, 3) == 2
			&& profX.getDecisionInfo()[0].LL_DFATransitions > 0);

		ProfilingATNSimulator profSllLl = attachProf(createParser(buildTwoCallerAtn(2, inv2), v5, tRules, 1, 2));
		assertEquals(2, predict(profSllLl, 0, new ParserRuleContext(ctx, inv2[1]), 1, 2));

		ATN wide = buildTwoAltSeqAtn(6, false, false, new int[] { 1, 2 }, new int[] { 1, 3 });
		ParserInterpreter pW = createParser(wide, vocabOf("A", "B", "C", "D", "E", "F"), Collections.singletonList("s"), 1, 2);
		ProfilingATNSimulator profW = attachProf(pW);
		assertTrue(predict(profW, 1, 2) == 1 && predict(profW, 0, null, 1, 2) == 1 && predict(new SlowOnlyProfiler(pW), 1, 2) == 1);
		assertThrows(IllegalArgumentException.class, () -> profW.adaptivePredict(streamOf(1, 2), 0, ctx));
		assertThrows(NoViableAltException.class, () -> predict(profW, 6));
		assertThrows(NoViableAltException.class, () -> predict(profW, 6));

		ATN sllProfAtn = sllDecision(buildTwoAltSeqAtn(6, false, false, new int[] { 1, 2 }, new int[] { 1, 3 }));
		ProfilingATNSimulator profSll = attachProf(createParser(sllProfAtn, v5, Collections.singletonList("s"), 1, 2));
		assertTrue(predict(profSll, 1, 2) == 1 && predict(profSll, 1, 2) == 1);
		checkProfGuard(profSll, false, false, false, PredictionMode.LL);
		checkProfGuard(profSll, true, true, false, PredictionMode.LL);
		checkProfGuard(profSll, true, false, true, PredictionMode.LL);
		checkProfGuard(profSll, true, false, false, PredictionMode.LL_EXACT_AMBIG_DETECTION);
		profSll.setPredictionMode(PredictionMode.LL);
		CommonTokenStream subStream = new CommonTokenStream(new ListTokenSource(createTokens(1, 2))) { };
		subStream.LA(1);
		assertEquals(1, profSll.adaptivePredict(subStream, 0, ctx));
	}

	@Test
	public void testPredictionModeHelpersSubsetsTerminationAndComparator() throws Exception {
		assertTrue(PredictionMode.values().length == 3
			&& PredictionMode.valueOf("SLL") == PredictionMode.SLL
			&& PredictionMode.valueOf("LL") == PredictionMode.LL
			&& PredictionMode.valueOf("LL_EXACT_AMBIG_DETECTION") == PredictionMode.LL_EXACT_AMBIG_DETECTION);

		ATNConfigSet empty = new ATNConfigSet();
		assertTrue(!PredictionMode.hasConfigInRuleStopState(empty) && PredictionMode.allConfigsInRuleStopStates(empty));
		ATNConfigSet oneBasic = cfgs(cfg(basic(1), 1, PredictionContext.EMPTY_FULL));
		assertTrue(!PredictionMode.hasConfigInRuleStopState(oneBasic) && !PredictionMode.allConfigsInRuleStopStates(oneBasic));

		RuleStopState stop1 = new RuleStopState();
		stop1.stateNumber = 1;
		ATNConfigSet stops = cfgs(cfg(stop1, 1, PredictionContext.EMPTY_FULL));
		assertTrue(PredictionMode.hasConfigInRuleStopState(stops) && PredictionMode.allConfigsInRuleStopStates(stops)
			&& PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, stops)
			&& PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.LL, stops));
		stops.add(cfg(basic(2), 2, PredictionContext.EMPTY_FULL));
		assertTrue(PredictionMode.hasConfigInRuleStopState(stops) && !PredictionMode.allConfigsInRuleStopStates(stops));

		BitSet a = bitset(1);
		BitSet b = bitset(1, 2);
		BitSet c = bitset(2);
		BitSet emptyBs = new BitSet();
		List<BitSet> sets = Arrays.asList(a, b);
		assertTrue(PredictionMode.hasConflictingAltSet(sets) && PredictionMode.hasNonConflictingAltSet(sets)
			&& !PredictionMode.allSubsetsConflict(sets) && !PredictionMode.allSubsetsEqual(sets)
			&& PredictionMode.allSubsetsConflict(Arrays.asList(b, bitset(1, 3)))
			&& !PredictionMode.hasNonConflictingAltSet(Arrays.asList(b, bitset(1, 3)))
			&& PredictionMode.allSubsetsEqual(Arrays.asList(b, (BitSet) b.clone())));
		assertTrue(PredictionMode.getUniqueAlt(Arrays.asList(a, a)) == 1
			&& PredictionMode.getUniqueAlt(sets) == ATN.INVALID_ALT_NUMBER
			&& PredictionMode.getUniqueAlt(Collections.singletonList(emptyBs)) == ATN.INVALID_ALT_NUMBER
			&& PredictionMode.getUniqueAlt(Arrays.asList(emptyBs, a)) == 1
			&& PredictionMode.getUniqueAlt(Arrays.asList(a, c)) == ATN.INVALID_ALT_NUMBER);
		BitSet union = PredictionMode.getAlts(sets);
		assertTrue(union.get(1) && union.get(2)
			&& PredictionMode.getSingleViableAlt(Arrays.asList(a, b)) == 1
			&& PredictionMode.getSingleViableAlt(Arrays.asList(a, c)) == ATN.INVALID_ALT_NUMBER
			&& PredictionMode.resolvesToJustOneViableAlt(Arrays.asList(a, b)) == 1);
		assertThrows(IndexOutOfBoundsException.class, () -> PredictionMode.getSingleViableAlt(Collections.singletonList(emptyBs)));

		BasicState s5 = basic(5);
		ATNConfigSet configs = cfgs(cfg(s5, 1, PredictionContext.EMPTY_FULL), cfg(s5, 2, PredictionContext.EMPTY_FULL));
		BitSet alts = PredictionMode.getAlts(configs);
		Map<ATNState, BitSet> map = PredictionMode.getStateToAltMap(configs);
		assertTrue(alts.get(1) && alts.get(2)
			&& PredictionMode.hasConflictingAltSet(PredictionMode.getConflictingAltSubsets(configs))
			&& map.get(s5).get(1) && map.get(s5).get(2)
			&& !PredictionMode.hasStateAssociatedWithOneAlt(configs)
			&& PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.LL, configs));
		configs.add(cfg(basic(6), 3, PredictionContext.EMPTY_FULL));
		assertFalse(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.LL, configs));
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(
			cfgs(cfg(basic(1), 1, PredictionContext.EMPTY_FULL), cfg(basic(2), 1, PredictionContext.EMPTY_FULL))));

		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20);
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(cfgs(cfg(s5, 1, c1), cfg(s5, 2, c1), cfg(s5, 3, c1))));
		ATNConfigSet largeMulti = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			BasicState st = basic(100 + i);
			largeMulti.addAll(Arrays.asList(cfg(st, 1, c1), cfg(st, 2, c1), cfg(st, 3, c1)));
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(largeMulti));

		SemanticContext.Predicate pred0 = new SemanticContext.Predicate(0, 0, false);
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL,
			cfgs(cfg(s5, 1, PredictionContext.EMPTY_FULL, pred0), cfg(s5, 2, PredictionContext.EMPTY_FULL, pred0)))
			&& PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL,
				cfgs(cfg(s5, 1, c1, pred0), cfg(s5, 2, c1))));

		PredictionMode.AltAndContextMap acMap = new PredictionMode.AltAndContextMap();
		ATNConfig first = cfg(basic(1), 1, PredictionContext.EMPTY_FULL);
		acMap.put(first, a);
		acMap.put(first, a);
		assertTrue(acMap.get(cfg(basic(1), 4, PredictionContext.EMPTY_FULL)) == a && acMap.get(null) == null);

		Class<?> cmpCls = Class.forName("org.antlr.v4.runtime.atn.PredictionMode$AltAndContextConfigEqualityComparator");
		Object cmp = ReflectTestSupport.getStaticField(cmpCls, "INSTANCE");
		Class<?>[] eqTypes = new Class<?>[] { ATNConfig.class, ATNConfig.class };
		ATNConfig cfg1 = cfg(s5, 1, c1);
		ATNConfig cfg2 = cfg(s5, 1, c2);
		assertFalse((Boolean) ReflectTestSupport.invoke(cmp, "equals", eqTypes, null, cfg1));
		assertFalse((Boolean) ReflectTestSupport.invoke(cmp, "equals", eqTypes, cfg1, null));
		assertFalse((Boolean) ReflectTestSupport.invoke(cmp, "equals", eqTypes, cfg1, cfg2));
	}

	@Test
	public void testReachConfigSourceViewMaterializeReuseAndReleaseGuards() {
		ATNConfigSet set = cfgs(cfg(basic(0), 1, PredictionContext.EMPTY_LOCAL), cfg(basic(1), 2, PredictionContext.EMPTY_LOCAL));
		ReachConfigSource source = new ReachConfigSource();
		assertNull(source.directArray());
		source.reset(set);
		assertTrue(!source.isMaterialized() && source.size() == 2
			&& source.get(0).getState().stateNumber == 0 && source.get(1).getState().stateNumber == 1
			&& source.rewriteScratch() == null);

		PredictionContextCache cache = new PredictionContextCache();
		source.appendContext(42, cache);
		assertTrue(source.isMaterialized() && source.size() == 2
			&& source.get(0).getContext().size() == 1 && source.get(0).getContext().getReturnState(0) == 42
			&& source.get(1).getContext().size() == 1 && source.get(1).getContext().getReturnState(0) == 42);
		source.appendContext(99, cache);
		ArrayList<ATNConfig> scratch = source.rewriteScratch();
		assertTrue(source.isMaterialized() && source.size() == 2 && source.get(0).getContext().size() >= 1
			&& scratch != null && scratch.size() == 2);
		source.release();
		assertTrue(!source.isMaterialized() && scratch.isEmpty() && scratch == source.rewriteScratch());

		source.reset(cfgs(cfg(basic(2), 2, PredictionContext.EMPTY_LOCAL), cfg(basic(2), 3, PredictionContext.EMPTY_LOCAL)));
		assertFalse(source.isMaterialized());
		source.appendContext(11, cache);
		assertTrue(source.isMaterialized() && source.size() == 2 && scratch == source.rewriteScratch());
		source.release();

		assertThrows(IllegalStateException.class, source::size);
		assertThrows(IllegalStateException.class, () -> source.get(0));

		ParserATNSimulator sim = new ParserATNSimulator(new ATN(ATNType.PARSER, 1));
		ReachConfigSource retained = sim.retainedReachConfigs();
		assertTrue(retained != null && retained == sim.retainedReachConfigs());
	}

	@Test(timeout = 30000)
	public void deterministicSingleFlightReachJoinRacedAndCanSingleFlightFalse() throws Exception {
		// Build a valid parser ATN with >= MIN_SF_PARSER_EDGE_CONFIGS (64) states so a single DFAState can hold 64+ configs
		AtnBuilder b = AtnBuilder.parser(8);
		BasicBlockStartState dec = singleRuleBlock(b);
		ATNConfigSet bigConfigs = new ATNConfigSet();
		for (int i = 0; i < ColdDfaSupport.MIN_SF_PARSER_EDGE_CONFIGS + 2; i++) {
			BasicState bs = new BasicState();
			bs.ruleIndex = 0;
			b.atn.addState(bs);
			atom(bs, dec.endState, 1);
			eps(dec, bs);
			bigConfigs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
		}
		ATN atn = b.build();
		final DFA dfa = atn.decisionToDFA[0];
		final DFAState s = dfa.addState(new DFAState(dfa, bigConfigs.clone(true)));
		final DFAState existingTarget = dfa.addState(new DFAState(dfa, new ATNConfigSet().clone(true)));
		final DFAState joinedTarget = dfa.addState(new DFAState(dfa, new ATNConfigSet().clone(true)));
		final ParserATNSimulator sim = new ParserATNSimulator(atn);
		final PredictionContextCache cache = new PredictionContextCache();
		final ColdEdgeSingleFlight sf = atn.getOptRegistry().getOrCreateSingleFlight();

		// Prime ColdEdgeSingleFlight into multi-thread mode using a helper thread
		final int epoch = dfa.getClearEpoch();
		assertNull(sf.enterOrJoin(dfa, s, 99, epoch)); // firstColdThreadId = main thread
		final AtomicReference<Throwable> primeErr = new AtomicReference<Throwable>();
		Thread primer = new Thread(new Runnable() {
			@Override public void run() {
				try {
					Object tok = sf.enterOrJoin(dfa, s, 98, epoch);
					if (tok instanceof ColdEdgeSingleFlight.InFlight) {
						sf.complete((ColdEdgeSingleFlight.InFlight) tok, existingTarget);
					}
				}
				catch (Throwable t) {
					primeErr.compareAndSet(null, t);
				}
			}
		});
		primer.start();
		boolean primeHung = false;
		try {
			primer.join(15_000L);
		}
		finally {
			primeHung = primer.isAlive();
			if (primeHung) {
				primer.interrupt();
				try {
					primer.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("single-flight primer hung", primeHung);
		if (primeErr.get() != null) throw new AssertionError(primeErr.get());
		assertTrue(sf.isMultiThreadActive());

		// 1. ReachComputation L158-160: s already has target for symbol 1 when single-flight claims leader -> raced != null!
		s.setTarget(1, existingTarget);
		Tuple2<DFAState, ParserRuleContext> racedRes =
			sim.reachComputation().computeTargetState(dfa, s, null, 1, false, cache);
		assertSame(existingTarget, racedRes.getItem1());

		// 2. ReachComputation L150-151: deterministic follower join (sfTok instanceof DFAState) via LockSupport blocker poll
		final Thread callerThread = Thread.currentThread();
		final CountDownLatch leaderClaimed = new CountDownLatch(1);
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> leaderErr = new AtomicReference<Throwable>();
		ReflectTestSupport.setField(sf, "waitNanos", Long.valueOf(TimeUnit.SECONDS.toNanos(10)));
		Thread leader = new Thread(new Runnable() {
			@Override public void run() {
				ColdEdgeSingleFlight.InFlight flight = null;
				try {
					Object tok = sf.enterOrJoin(dfa, s, 2, epoch);
					assertTrue("expected InFlight leader token", tok instanceof ColdEdgeSingleFlight.InFlight);
					flight = (ColdEdgeSingleFlight.InFlight) tok;
					leaderClaimed.countDown();
					long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
					while (LockSupport.getBlocker(callerThread) != flight
							&& !stop.get() && !Thread.currentThread().isInterrupted()
							&& System.nanoTime() - dl < 0L) {
						Thread.yield();
					}
					if (stop.get() || Thread.currentThread().isInterrupted()) {
						return;
					}
					assertSame("caller did not park on flight", flight, LockSupport.getBlocker(callerThread));
					sf.complete(flight, joinedTarget);
					flight = null;
				}
				catch (Throwable t) {
					leaderErr.compareAndSet(null, t);
					leaderClaimed.countDown();
				}
				finally {
					if (flight != null) {
						sf.complete(flight, null);
					}
				}
			}
		});
		leader.start();
		boolean leaderHung = false;
		Tuple2<DFAState, ParserRuleContext> joinedRes;
		try {
			assertTrue(leaderClaimed.await(15, TimeUnit.SECONDS));
			joinedRes = sim.reachComputation().computeTargetState(dfa, s, null, 2, false, cache);
			leader.join(15_000L);
		}
		finally {
			stop.set(true);
			leaderHung = leader.isAlive();
			if (leaderHung) {
				leader.interrupt();
				try {
					leader.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
			ReflectTestSupport.setField(sf, "waitNanos", Long.valueOf(ColdEdgeSingleFlight.DEFAULT_WAIT_NANOS));
		}
		assertFalse("single-flight leader hung", leaderHung);
		if (leaderErr.get() != null) throw new AssertionError(leaderErr.get());
		assertSame(joinedTarget, joinedRes.getItem1());

		// 3. ReachComputation L132 false: bigConfigs >= MIN_SF_PARSER_EDGE_CONFIGS but canSingleFlightSll == false
		sim.optimize_tail_calls = false;
		Tuple2<DFAState, ParserRuleContext> nonSfRes =
			sim.reachComputation().computeTargetState(dfa, s, null, 3, false, cache);
		assertNotNull(nonSfRes.getItem1());
		sim.optimize_tail_calls = true;

		// 4. ReachComputation.execTransientFullContextLL / finishTransientFullContextAccept branches (L597, L603-604, L625, L697-732)
		//    Ambiguous start decision: alt1 = {p1}? A | alt2 = {p2}? A (start conflict with predicates)
		AtnBuilder ambB = AtnBuilder.parser(4);
		BasicBlockStartState ambDec = singleRuleBlock(ambB);
		BasicState p1 = ambB.basic(0);
		BasicState p2 = ambB.basic(0);
		BasicState a1 = ambB.basic(0);
		BasicState a2 = ambB.basic(0);
		eps(ambDec, p1);
		eps(ambDec, p2);
		pred(p1, a1, 0, 0, false);
		pred(p2, a2, 0, 1, false);
		atom(a1, ambDec.endState, 1);
		atom(a2, ambDec.endState, 1);
		ATN ambAtn = ambB.build();
		DFA ambDfa = ambAtn.decisionToDFA[0];
		CommonTokenStream ambTs = primedStream(1);
		StubRecognizers.StubParser ambParser = new StubRecognizers.StubParser(ambAtn, ambTs, vocabOf("A", "B"), new String[] { "r0" }) {
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return true; }
		};
		ParserATNSimulator ambSim = new ParserATNSimulator(ambParser, ambAtn);
		ambSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		ambSim.reportAmbiguities = true;
		assertEquals(1, ambSim.reachComputation().execTransientFullContextLL(
			ambDfa, ambTs, 0, ParserRuleContext.emptyContext(), false)); // L603/604/625/703/732!

		// Non-exact start conflict with LL_EXACT_AMBIG_DETECTION (alt1 = A B | alt2 = A | alt3 = B):
		// start has configs for alt 1,2,3 (non-exact) -> steps on token 1 -> exact conflict on alt 1 & 2!
		AtnBuilder neB = AtnBuilder.parser(4);
		BasicBlockStartState neDec = singleRuleBlock(neB);
		BasicState n1 = neB.basic(0);
		BasicState n2 = neB.basic(0);
		BasicState n3 = neB.basic(0);
		epsAll(neDec, n1, n2, n3);
		neB.chainAtoms(0, n1, neDec.endState, 1, 2);
		atom(n2, neDec.endState, 1);
		atom(n3, neDec.endState, 2);
		ATN neAtn = neB.build();
		CommonTokenStream neTs = primedStream(1, 2);
		ParserATNSimulator neSim = new ParserATNSimulator(
			new StubRecognizers.StubParser(neAtn, neTs, vocabOf("A", "B"), new String[] { "r0" }), neAtn);
		neSim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		neSim.reportAmbiguities = true;
		assertEquals(1, neSim.reachComputation().execTransientFullContextLL(
			neAtn.decisionToDFA[0], neTs, 0, ParserRuleContext.emptyContext(), false));
		// Also test fromStep == false exact conflict with reportAmbiguities == true (L703, L732)
		ATNConfigSet dupStart = new ATNConfigSet();
		ATNState stSame = neAtn.states.get(0);
		dupStart.add(ATNConfig.create(stSame, 1, PredictionContext.EMPTY_FULL));
		dupStart.add(ATNConfig.create(stSame, 2, PredictionContext.EMPTY_FULL));
		BitSet cbs = new BitSet(); cbs.set(1); cbs.set(2);
		dupStart.setConflictInfo(new ConflictInfo(cbs, true));
		Class<?>[] ftSig = new Class<?>[] {
			ParserATNSimulator.class, DFA.class, TokenStream.class, ParserRuleContext.class,
			ATNConfigSet.class, int.class, int.class, boolean.class
		};
		assertEquals(1, ((Integer) ReflectTestSupport.invokeStatic(ReachComputation.class, "finishTransientFullContextAccept",
			ftSig, neSim, neAtn.decisionToDFA[0], neTs, ParserRuleContext.emptyContext(), dupStart, 0, 0, false)).intValue());
		// finishTransientFullContextAccept with hasSemanticContext == true but getPredsForAmbigAlts returning null (L697/699)
		ATNConfigSet onePredStart = new ATNConfigSet();
		onePredStart.add(ATNConfig.create(stSame, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		onePredStart.add(ATNConfig.create(stSame, 2, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		onePredStart.setConflictInfo(new ConflictInfo(cbs, true));
		assertEquals(1, ((Integer) ReflectTestSupport.invokeStatic(ReachComputation.class, "finishTransientFullContextAccept",
			ftSig, neSim, neAtn.decisionToDFA[0], neTs, ParserRuleContext.emptyContext(), onePredStart, 0, 0, false)).intValue());
	}

	@Test
	public void testReachComputationAndParserPredicateSupportRemainingBranches() {
		// 1. ReachComputation L597 (cur.size() <= 1 && startUniqueAlt == INVALID -> empty start!),
		//    L697/L699 (getPredsForAmbigAlts returning null when all conflicted alts have SemanticContext.NONE!),
		//    L703 (reportAmbiguities=true && !fromStep && predictionMode != LL_EXACT_AMBIG_DETECTION -> complete=false),
		//    L732 (fromStep=true && conflictingAlts != null && !reportAmbiguities)!
		AtnBuilder rb = AtnBuilder.parser(4);
		BasicBlockStartState rDec = singleRuleBlock(rb);
		BasicState ra1 = rb.basic(0), ra2 = rb.basic(0), ra3 = rb.basic(0);
		epsAll(rDec, ra1, ra2, ra3);
		atom(ra1, rDec.endState, 1);
		atom(ra2, rDec.endState, 1);
		atom(ra3, rDec.endState, 2);
		ATN rAtn = rb.build();
		CommonTokenStream rTs = primedStream(1);
		StubRecognizers.StubParser rParser = new StubRecognizers.StubParser(rAtn, rTs, vocabOf("A", "B"), new String[] { "r0" }) {
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return true; }
		};
		ParserATNSimulator rSim = new ParserATNSimulator(rParser, rAtn);
		// fromStep == true, conflictingAlts != null, reportAmbiguities == false (L732!)
		rSim.reportAmbiguities = false;
		assertEquals(1, rSim.reachComputation().execTransientFullContextLL(
			rAtn.decisionToDFA[0], rTs, 0, ParserRuleContext.emptyContext(), false));

		Class<?>[] ftSig = new Class<?>[] {
			ParserATNSimulator.class, DFA.class, TokenStream.class, ParserRuleContext.class,
			ATNConfigSet.class, int.class, int.class, boolean.class
		};
		// L697 & L699: hasSemanticContext == true (predicate on alt 3), conflicted alts are 1 & 2 (both NONE -> altToPred == null!)
		ATNConfigSet noAmbigPreds = new ATNConfigSet();
		ATNState st0 = rAtn.states.get(0);
		noAmbigPreds.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_FULL));
		noAmbigPreds.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_FULL));
		noAmbigPreds.add(ATNConfig.create(st0, 3, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		BitSet c12 = new BitSet(); c12.set(1); c12.set(2);
		noAmbigPreds.setConflictInfo(new ConflictInfo(c12, true));
		rSim.reportAmbiguities = true;
		rSim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, ((Integer) ReflectTestSupport.invokeStatic(ReachComputation.class, "finishTransientFullContextAccept",
			ftSig, rSim, rAtn.decisionToDFA[0], rTs, ParserRuleContext.emptyContext(), noAmbigPreds, 0, 0, false)).intValue());

		// L703: reportAmbiguities == true, !fromStep, predictionMode == LL (not LL_EXACT_AMBIG_DETECTION) with predicates!
		ATNConfigSet predStart = new ATNConfigSet();
		predStart.add(ATNConfig.create(st0, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		predStart.add(ATNConfig.create(st0, 2, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 1, false)));
		predStart.setConflictInfo(new ConflictInfo(c12, true));
		assertEquals(1, ((Integer) ReflectTestSupport.invokeStatic(ReachComputation.class, "finishTransientFullContextAccept",
			ftSig, rSim, rAtn.decisionToDFA[0], rTs, ParserRuleContext.emptyContext(), predStart, 0, 0, false)).intValue());

		// 2. ParserPredicateSupport L197-198 (PurePredicateMemo capacity overflow & hit), L235 (tree.usesPureCse() && !cse.hasPurePreds),
		//    L469 (alt >= 64), L570 (distinct equal predicates prevSc != sc && prevSc.equals(sc)), L649/L651 (altToPred == null)!
		// L469: alt >= 64 in getConflictingAlts / collectAlts
		ATNConfigSet hiAltSet = new ATNConfigSet();
		hiAltSet.add(ATNConfig.create(st0, 65, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		hiAltSet.add(ATNConfig.create(st0, 66, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 1, false)));
		BitSet hiAlts = new BitSet(); hiAlts.set(65); hiAlts.set(66);
		SemanticContext[] hiPreds = ParserPredicateSupport.getPredsForAmbigAlts(hiAlts, hiAltSet, 70);
		assertNotNull(hiPreds);

		// L570: distinct equal SemanticContext.Predicate instances on outer configs (prevSc != sc && prevSc.equals(sc))
		ATNConfigSet outerDupSem = new ATNConfigSet();
		ATNConfig oc1 = ATNConfig.create(st0, 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 5, false));
		oc1.setOuterContextDepth(1);
		ATNConfig oc2 = ATNConfig.create(rAtn.states.get(1), 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 5, false));
		oc2.setOuterContextDepth(1);
		outerDupSem.add(oc1);
		outerDupSem.add(oc2);
		assertNotNull(rSim.getPredsForAmbigAlts(c12, outerDupSem, 3));

		// L649: handleNoViableAlt when altToPred == null (two outer configs at RuleStopState, both SemanticContext.NONE!)
		ATNConfigSet outerNone = new ATNConfigSet();
		RuleStopState stop0 = rAtn.ruleToStopState[0];
		ATNConfig on1 = ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL);
		ATNConfig on2 = ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL);
		outerNone.add(on1);
		outerNone.add(on2);
		DFAState prevSt = new DFAState(rAtn.decisionToDFA[0], outerNone.clone(true));
		SimulatorState prevSimState = new SimulatorState(ParserRuleContext.EMPTY, prevSt, true, null);
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(rSim, rTs, 0, prevSimState));

		// L197-198: PurePredicateMemo hit & capacity fill (> CAPACITY = 16 distinct pure predicates!)
		ParserATNSimulator.PurePredicateMemo memo = new ParserATNSimulator.PurePredicateMemo();
		memo.resetForFrame(0);
		DFAState.PredPrediction[] manyPreds = new DFAState.PredPrediction[18];
		for (int i = 0; i < 18; i++) {
			manyPreds[i] = new DFAState.PredPrediction(new SemanticContext.Predicate(0, i, false), i + 1);
		}
		// Evaluate with false parser so all 18 predicates execute -> fills CAPACITY (16) and hits n >= CAPACITY!
		StubRecognizers.StubParser falseParser = new StubRecognizers.StubParser(rAtn, rTs, vocabOf("A", "B"), new String[] { "r0" }) {
			@Override public boolean sempred(RuleContext ctx, int ruleIndex, int predIndex) { return false; }
		};
		ParserATNSimulator falseSim = new ParserATNSimulator(falseParser, rAtn);
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPredicatesFast(
			falseSim, manyPreds, null, rTs, ParserRuleContext.EMPTY, false, memo));
		// Second evaluation hits cached memo entries!
		assertEquals(ATN.INVALID_ALT_NUMBER, ParserPredicateSupport.evalPredicatesFast(
			falseSim, manyPreds, null, rTs, ParserRuleContext.EMPTY, false, memo));

		// L197-198 (evalPureMemo cross-cache hit true/false when memo.count == CAPACITY & < CAPACITY),
		// L235 (evalPredTreeFast when tree.usesPureCse() && !cse.hasPurePreds -> EVAL_BAIL),
		// L469 (handleNoViableAlt alt >= 64), L570 (distinct equal outer predicates), L649 (hasSemanticContext with altToPred == null)!
		int[] cseIds = new int[20];
		int[] cseRules = new int[20];
		for (int i = 0; i < 20; i++) {
			cseIds[i] = i + 1;
			cseRules[i] = 0;
		}
		PredicateCseSupport.PredicateCseTable pureCse = new PredicateCseSupport.PredicateCseTable(
			true, false, false, cseIds, cseRules, null, null, null, 20);
		PredicateCseSupport.CrossDecisionPredCache crossCache = new PredicateCseSupport.CrossDecisionPredCache();
		crossCache.reset();
		ReflectTestSupport.setField(crossCache, "cseTable", pureCse);
		crossCache.store(1, true);
		crossCache.store(2, false);
		crossCache.store(19, true);
		ParserATNSimulator.PurePredicateMemo fullMemo = new ParserATNSimulator.PurePredicateMemo();
		fullMemo.resetForFrame(0);
		fullMemo.cseTable = pureCse;
		fullMemo.crossCache = crossCache;
		// Hit crossCache with true (1) & false (2) while n < CAPACITY (L197 both branches, L198 true!)
		assertTrue(ParserPredicateSupport.evalPureMemo(fullMemo, rParser, new SemanticContext.Predicate(0, 0, false)));
		assertFalse(ParserPredicateSupport.evalPureMemo(fullMemo, rParser, new SemanticContext.Predicate(0, 1, false)));
		// Fill memo to CAPACITY (16) and hit crossCache for canonicalId 19 -> L198 n < CAPACITY false!
		fullMemo.count = ParserATNSimulator.PurePredicateMemo.CAPACITY;
		assertTrue(ParserPredicateSupport.evalPureMemo(fullMemo, rParser, new SemanticContext.Predicate(0, 18, false)));

		// L235: PredDecisionTree compiled WITH pureCse (two distinct Predicate objects sharing canonicalId=1!),
		// evaluated against simulator with !cse.hasPurePreds -> EVAL_BAIL!
		int[] dupCseIds = new int[] { 1, 1, 2 };
		int[] dupCseRules = new int[] { 0, 0, 0 };
		PredicateCseSupport.PredicateCseTable dupPureCse = new PredicateCseSupport.PredicateCseTable(
			true, false, false, dupCseIds, dupCseRules, null, null, null, 2);
		SemanticContext.Predicate sharedP0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate sharedP1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate otherP2 = new SemanticContext.Predicate(0, 2, false);
		DFAState.PredPrediction[] csePreds = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.and(sharedP0, otherP2), 1),
			new DFAState.PredPrediction(sharedP1, 2),
			new DFAState.PredPrediction(SemanticContext.NONE, 3)
		};
		PredDecisionTree cseTree = PredDecisionTree.compile(csePreds, dupPureCse);
		assertNotNull(cseTree);
		assertTrue(cseTree.usesPureCse());
		assertEquals(PredDecisionTree.EVAL_BAIL,
			ParserPredicateSupport.evalPredTreeFast(falseSim, cseTree, rTs, ParserRuleContext.EMPTY, false));

		// L469 (alt >= 64), L570 (distinct equal outer predicates), L649 (non-outer pred + NONE outer alts -> altToPred == null)
		ATNConfigSet hiOuterCs = new ATNConfigSet();
		hiOuterCs.add(ATNConfig.create(stop0, 65, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		hiOuterCs.add(ATNConfig.create(stop0, 66, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 1, false)));
		DFAState hiOuterSt = new DFAState(rAtn.decisionToDFA[0], hiOuterCs.clone(true));
		assertEquals(65, ParserPredicateSupport.handleNoViableAlt(rSim, rTs, 0,
			new SimulatorState(ParserRuleContext.EMPTY, hiOuterSt, true, null)));

		ATNConfigSet dupOuterPredCs = new ATNConfigSet();
		dupOuterPredCs.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 5, false)));
		RuleStopState stopDup = new RuleStopState(); stopDup.stateNumber = 99;
		dupOuterPredCs.add(ATNConfig.create(stopDup, 1, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 5, false)));
		dupOuterPredCs.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 6, false)));
		DFAState dupOuterSt = new DFAState(rAtn.decisionToDFA[0], dupOuterPredCs.clone(true));
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(rSim, rTs, 0,
			new SimulatorState(ParserRuleContext.EMPTY, dupOuterSt, true, null)));

		ATNConfigSet noneOuterWithInnerPred = new ATNConfigSet();
		noneOuterWithInnerPred.add(ATNConfig.create(stop0, 1, PredictionContext.EMPTY_FULL));
		noneOuterWithInnerPred.add(ATNConfig.create(stop0, 2, PredictionContext.EMPTY_FULL));
		noneOuterWithInnerPred.add(ATNConfig.create(st0, 3, PredictionContext.EMPTY_FULL, new SemanticContext.Predicate(0, 0, false)));
		DFAState noneOuterSt = new DFAState(rAtn.decisionToDFA[0], noneOuterWithInnerPred.clone(true));
		assertEquals(1, ParserPredicateSupport.handleNoViableAlt(rSim, rTs, 0,
			new SimulatorState(ParserRuleContext.EMPTY, noneOuterSt, true, null)));
	}
}
