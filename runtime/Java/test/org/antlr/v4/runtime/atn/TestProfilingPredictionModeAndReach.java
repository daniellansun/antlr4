/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.junit.Test;

import java.util.*;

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
}
