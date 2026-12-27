/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestParserExecDfaAndFullContext.findFirstRuleInvokeState;
import static org.antlr.v4.runtime.atn.TestPrecedenceLl1AndTailCallOracles.freezeAll;
import static org.antlr.v4.runtime.atn.TestPrecedenceLl1AndTailCallOracles.freezeState;
import static org.antlr.v4.runtime.atn.TestPrecedenceLl1AndTailCallOracles.reparse;
import static org.junit.Assert.*;

/**
 * Unit tests and differential oracles for {@link StaticLL1Analyzer} guards,
 * multi-word transitive predicates, {@link ATNStaticSummary.MemoScratch},
 * dense {@link ATN.Ll1Table} guards, and tail-call elision.
 */
public class TestStaticLl1AndTailCallOracles {

	@Test
	public void staticLl1AnalyzerGuardsMultiWordTransitivePredsAndMemoScratch() {
		// 1. StaticLL1Analyzer.seed guard early returns
		byte[] guardDense = new byte[32];
		StaticLL1Analyzer.seed(new ATN(ATNType.LEXER, 10), guardDense, 16);
		ATN emptyP = new ATN(ATNType.PARSER, 10);
		StaticLL1Analyzer.seed(emptyP, guardDense, 16);
		emptyP.ruleToStartState = new RuleStartState[0];
		emptyP.ruleToStopState = new RuleStopState[0];
		StaticLL1Analyzer.seed(emptyP, guardDense, 16);
		RuleStartState ers0 = new RuleStartState();
		RuleStopState est0 = new RuleStopState();
		ers0.stopState = est0;
		emptyP.ruleToStartState = new RuleStartState[] { ers0 };
		StaticLL1Analyzer.seed(emptyP, guardDense, 16);
		emptyP.ruleToStopState = new RuleStopState[] { est0 };
		StaticLL1Analyzer.seed(emptyP, guardDense, 16);
		BasicBlockStartState dBad = new BasicBlockStartState();
		dBad.decision = 0;
		emptyP.decisionToState.add(dBad);
		StaticLL1Analyzer.seed(emptyP, new byte[8], 16);
		StaticLL1Analyzer.seed(emptyP, guardDense, 5);
		StaticLL1Analyzer.seed(emptyP, guardDense, 16);
		for (byte bv : guardDense) assertEquals(0, bv);

		// 2. 22-rule multi-word ATN (maxTok=140, 19-deep FOLLOW dep growth, caller-depth preds, all transitions, null holes)
		AtnBuilder mb = AtnBuilder.parser(140);
		RuleStartState[] starts = new RuleStartState[22];
		for (int r = 0; r < 22; r++) starts[r] = mb.rule(r);
		for (int r = 0; r < 19; r++) {
			BasicState fol = mb.basic(r);
			call(starts[r], starts[r + 1], 0, fol);
			eps(fol, starts[r].stopState);
			if (r == 0) atom(fol, starts[r].stopState, 5);
			if (r == 1) {
				BasicState p1 = mb.basic(r), p2 = mb.basic(r), p3 = mb.basic(r);
				pred(fol, p1, r, 0, true);
				atom(p1, starts[r].stopState, 6);
				pred(fol, p2, r, 1, false);
				atom(p2, starts[r].stopState, 7);
				precPred(fol, p3, 1);
				atom(p3, starts[r].stopState, 8);
			}
		}
		eps(starts[19], starts[19].stopState);
		atom(starts[19], starts[19].stopState, 9);
		BasicState mid20 = mb.basic(20);
		atom(starts[20], starts[20].stopState, Token.EOF);
		range(starts[20], starts[20].stopState, 10, 135);
		range(starts[20], starts[20].stopState, 20, 10);
		range(starts[20], starts[20].stopState, -5, 2);
		range(starts[20], starts[20].stopState, -5, -2);
		wild(starts[20], starts[20].stopState);
		set(starts[20], starts[20].stopState, new IntervalSet());
		notSet(starts[20], starts[20].stopState, IntervalSet.of(1, 5));
		notSet(starts[20], starts[20].stopState, new IntervalSet());
		eps(starts[20], mid20);
		eps(starts[19].stopState, mb.basic(999));
		mb.atn.states.add(null);
		BasicBlockStartState dNonGreedy = mb.block(0);
		dNonGreedy.nonGreedy = true;
		atom(dNonGreedy, starts[0].stopState, 1);
		mb.block(0);
		BasicBlockStartState dMain = mb.block(0);
		BasicState fMain = mb.basic(0), pTgt = mb.basic(0);
		atom(fMain, starts[0].stopState, 12);
		call(dMain, starts[19], 0, fMain);
		atom(dMain, starts[0].stopState, 13);
		pred(dMain, pTgt, 0, 0, false);
		atom(pTgt, starts[0].stopState, 14);
		atom(dMain, starts[0].stopState, Token.INVALID_TYPE);
		mb.atn.decisionToState.add(null);
		ATN multi = mb.buildRaw();
		multi.ruleToStartState = Arrays.copyOf(multi.ruleToStartState, 23);
		multi.ruleToStopState = Arrays.copyOf(multi.ruleToStopState, 23);
		int stride = 141;
		byte[] dense1 = new byte[multi.decisionToState.size() * stride];
		StaticLL1Analyzer.seed(multi, dense1, stride);
		assertEquals(0, dense1[1]);
		assertEquals((byte) 2, dense1[2 * stride + 13]);
		assertEquals(0, dense1[2 * stride + 14]);
		assertEquals(0, dense1[2 * stride]);
		multi.statesSnapshot = multi.states.toArray(new ATNState[multi.states.size()]);
		byte[] dense2 = new byte[multi.decisionToState.size() * stride];
		StaticLL1Analyzer.seed(multi, dense2, stride);
		assertEquals((byte) 2, dense2[2 * stride + 13]);
	}

	@Test
	public void staticLl1TransitivePredicatesPredFreeEdgesAndMemoScratch() {
		// 3. D3.3 transitive predicates + D3.4 single-edge non-epsilon fast path + DfaStats bytes
		AtnBuilder tb = AtnBuilder.parser(8);
		RuleStartState tr0 = tb.rule(0), tr1 = tb.rule(1), tr2 = tb.rule(2), tr3 = tb.rule(3);
		BasicBlockStartState td0 = tb.block(0);
		BasicState r0a1 = tb.basic(0), r0a2 = tb.basic(0), r0a3 = tb.basic(0);
		eps(tr0, td0);
		eps(td0, r0a1);
		eps(td0, r0a2);
		eps(td0, r0a3);
		call(r0a1, tr1, 0, td0.endState);
		range(r0a2, td0.endState, 2, 3);
		call(r0a3, tr3, 0, td0.endState);
		eps(td0.endState, tr0.stopState);
		BasicState r1f = tb.basic(1);
		call(tr1, tr2, 0, r1f);
		eps(r1f, tr1.stopState);
		BasicBlockStartState td1 = tb.block(2);
		BasicState r2a = tb.basic(2), r2p = tb.basic(2), r2t = tb.basic(2), r2b = tb.basic(2);
		eps(tr2, td1);
		eps(td1, r2a);
		eps(td1, r2b);
		action(r2a, r2p, 2, 0, false);
		pred(r2p, r2t, 2, 0, false);
		atom(r2t, td1.endState, 4);
		atom(r2b, td1.endState, 5);
		eps(td1.endState, tr2.stopState);
		BasicState sAtom = tb.basic(3), sRange = tb.basic(3), sWild = tb.basic(3);
		BasicState sSet = tb.basic(3), sNotSet = tb.basic(3), sEof = tb.basic(3);
		eps(tr3, sAtom);
		atom(sAtom, sRange, 6);
		range(sRange, sWild, 7, 8);
		wild(sWild, sSet);
		set(sSet, sNotSet, IntervalSet.of(4, 5));
		notSet(sNotSet, sEof, IntervalSet.of(1));
		atom(sEof, tr3.stopState, Token.EOF);
		ATN tAtn = tb.build();
		ATNStaticSummary sum = StaticLL1Analyzer.buildSummary(tAtn);
		assertEquals(0, sum.ll1SeedTemplate[1 * 9 + 4] & 0xFF);
		assertEquals(2, sum.ll1SeedTemplate[1 * 9 + 5] & 0xFF);
		assertEquals(0, sum.ll1SeedTemplate[4] & 0xFF);
		assertEquals(1, sum.ll1SeedTemplate[5] & 0xFF);
		assertEquals(2, sum.ll1SeedTemplate[2] & 0xFF);
		assertEquals(3, sum.ll1SeedTemplate[6] & 0xFF);
		assertEquals(ATN.LL1_NO_VIABLE_ALT, sum.ll1SeedTemplate[1] & 0xFF);
		assertTrue(sum.stateAcceptsToken(sAtom.stateNumber, 6) && !sum.stateAcceptsToken(sAtom.stateNumber, 5));
		assertTrue(sum.stateAcceptsToken(sRange.stateNumber, 7) && !sum.stateAcceptsToken(sRange.stateNumber, 6));
		assertTrue(sum.stateAcceptsToken(sWild.stateNumber, 1) && sum.stateAcceptsToken(sSet.stateNumber, 4));
		assertTrue(!sum.stateAcceptsToken(sNotSet.stateNumber, 1) && sum.stateAcceptsToken(sNotSet.stateNumber, 2));
		assertTrue(sum.stateAcceptsToken(sEof.stateNumber, Token.EOF) && !sum.stateAcceptsToken(sEof.stateNumber, 1));
		byte[] seedOnly = new byte[2 * 9];
		StaticLL1Analyzer.seed(tAtn, seedOnly, 9);
		assertEquals(0, seedOnly[1] & 0xFF);
		assertEquals(1, seedOnly[5] & 0xFF);
		StarLoopEntryState precDec = tb.add(new StarLoopEntryState(), 3);
		precDec.precedenceRuleDecision = true;
		int precIdx = tAtn.defineDecisionState(precDec);
		tAtn.clearDFA();
		tAtn.learnLl1Alt(0, 2, 2);
		tAtn.cachePrecedenceAlt(precIdx, 0, 5, 2);
		DfaStats stats = tAtn.getDfaStats();
		assertTrue(stats.getLl1TableBytes() > 0L && stats.getPrecedenceTableBytes() > 0L);
		assertTrue(stats.getEstimatedTotalDfaBytes() >= stats.getLl1TableBytes() + stats.getPrecedenceTableBytes());

		// 4. 12 pred-free rules with 36 cross-rule edges (predRuleCount == 0 & recordCallEdge resize)
		AtnBuilder pfB = AtnBuilder.parser(16);
		RuleStartState[] pfr = new RuleStartState[12];
		for (int r = 0; r < 12; r++) pfr[r] = pfB.rule(r);
		for (int r = 0; r < 12; r++) {
			BasicBlockStartState blk = pfB.block(r);
			eps(pfr[r], blk);
			BasicState leaf = pfB.basic(r);
			eps(blk, leaf);
			atom(leaf, blk.endState, r + 1);
			for (int c = 1; c <= 3 && r + c < 12; c++) {
				BasicState cs = pfB.basic(r);
				eps(blk, cs);
				call(cs, pfr[r + c], 0, blk.endState);
			}
			eps(blk.endState, pfr[r].stopState);
		}
		ATNStaticSummary pfSum = StaticLL1Analyzer.buildSummary(pfB.build());
		assertEquals(1, pfSum.ll1SeedTemplate[1] & 0xFF);
		assertEquals(1, pfSum.ll1SeedTemplate[11 * 17 + 12] & 0xFF);

		// 5. D3.5 MemoScratch 36-way fan-out resize, reuse, mid-loop aborts & leak checks
		AtnBuilder msB = AtnBuilder.parser(4);
		RuleStartState mr0 = msB.rule(0), mr1 = msB.rule(1);
		BasicState fanJoin = msB.basic(0);
		for (int i = 0; i < 36; i++) {
			BasicState br = msB.basic(0);
			eps(mr0, br);
			eps(br, fanJoin);
		}
		BasicState callSite = msB.basic(0), afterCall = msB.basic(0);
		eps(fanJoin, callSite);
		call(callSite, mr1, 0, afterCall);
		atom(afterCall, mr0.stopState, 2);
		BasicState r1Mid = msB.basic(1), r1Leaf = msB.basic(1);
		eps(mr1, r1Mid);
		eps(r1Mid, r1Leaf);
		atom(r1Leaf, mr1.stopState, 1);
		eps(mr1.stopState, afterCall);
		ATN msAtn = msB.buildRaw();
		freezeAll(msAtn, false);
		ATNStaticSummary msSum = StaticLL1Analyzer.buildSummary(msAtn);
		ATNStaticSummary.MemoScratch scratch = new ATNStaticSummary.MemoScratch();
		ATNStaticSummary.NoPredEpsilonSummary closure = msSum.getNoPredClosure(mr0, scratch);
		assertTrue(scratch.stack.length >= 64);
		assertEquals(1, closure.directRuleCount);
		assertSame(r1Leaf, closure.ruleTargets[0]);
		assertScratchClean(scratch);
		ATNStaticSummary.NoPredEpsilonSummary ret = msSum.getSllEmptyReturn(mr1.stopState, scratch);
		assertSame(afterCall, ret.singleAdd);
		assertScratchClean(scratch);
		assertSame(closure, msSum.getNoPredClosure(mr0));
		assertSame(ret, msSum.getSllEmptyReturn(mr1.stopState));

		BasicState vA = new BasicState();
		vA.stateNumber = 1;
		BasicState vB = new BasicState();
		vB.stateNumber = 2;
		BasicState midAbort = new BasicState();
		midAbort.stateNumber = 500;
		eps(midAbort, vA);
		eps(midAbort, vB);
		midAbort.addTransition(new Transition(vA) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean isEpsilon() { return true; }
			@Override public boolean matches(int sym, int min, int max) { return false; }
		});
		freezeState(midAbort);
		assertNull(msSum.getNoPredClosure(midAbort, scratch));
		assertScratchClean(scratch);
		EpsilonTransition nullTarget = new EpsilonTransition(vA);
		nullTarget.target = null;
		BasicState nullSt = new BasicState();
		nullSt.stateNumber = 501;
		eps(nullSt, vA);
		nullSt.addTransition(nullTarget);
		freezeState(nullSt);
		assertNull(msSum.getNoPredClosure(nullSt, scratch));
		assertScratchClean(scratch);
		RuleStopState badStop = new RuleStopState();
		badStop.ruleIndex = 0;
		badStop.stateNumber = 502;
		eps(badStop, vA);
		badStop.addTransition(nullTarget);
		freezeState(badStop);
		assertNull(msSum.getSllEmptyReturn(badStop, scratch));
		assertScratchClean(scratch);
		RuleStartState badCallee = new RuleStartState();
		badCallee.stateNumber = 504;
		eps(badCallee, vA);
		badCallee.addTransition(nullTarget);
		freezeState(badCallee);
		BasicState callerBad = new BasicState();
		callerBad.stateNumber = 503;
		call(callerBad, badCallee, 0, afterCall);
		freezeState(callerBad);
		ATNStaticSummary.NoPredEpsilonSummary badSum = msSum.getNoPredClosure(callerBad, scratch);
		assertEquals(0, badSum.directRuleCount);
		assertSame(badCallee, badSum.ruleTargets[0]);
		assertScratchClean(scratch);
		assertTrue(scratch.isOversized(100, 4096) && scratch.isOversized(4096, 32) && !scratch.isOversized(4096, 4096));
	}

	@Test
	public void ll1DenseTableGuardsAndTailCallDifferentialOracle() throws Exception {
		// 1. Dense index & Ll1Table stride/overflow/realloc/clear guards
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ensureLl1Dense(2);
		int stride = atn.ll1Table.stride;
		byte[] seeded = atn.ll1Table.dense.clone();
		seeded[1] = 9;
		atn.ll1Table = new ATN.Ll1Table(seeded, 0, 2);
		assertEquals(-1, ATN.denseIndexForPacked(1, atn.ll1Table));
		atn.LL1Table.put(1, 3);
		assertEquals(9, atn.ll1Table.dense[1]);
		atn.ll1Table = new ATN.Ll1Table(seeded, Integer.MAX_VALUE, 2);
		assertEquals(-1, ATN.denseIndexForPacked(2 << 16, atn.ll1Table));
		atn.ll1Table = new ATN.Ll1Table(seeded, stride, 2);
		atn.LL1Table.put(1, 2);
		assertEquals(2, atn.ll1Table.dense[1]);
		assertEquals(-1, ATN.denseIndexForPacked((20 << 16) + 1, atn.ll1Table));
		atn.LL1Table.put((20 << 16) + 1, 8);
		assertEquals(Integer.valueOf(8), atn.LL1Table.get((20 << 16) + 1));

		ATN reallocAtn = new ATN(ATNType.PARSER, 2);
		reallocAtn.ensureLl1Dense(1);
		int need = reallocAtn.ll1Table.dense.length;
		byte[] dirty = reallocAtn.ll1Table.dense.clone();
		dirty[0] = 6;
		reallocAtn.ll1Table = new ATN.Ll1Table(dirty, reallocAtn.ll1Table.stride + 7, 1);
		reallocAtn.ensureLl1Dense(1);
		assertEquals(need, reallocAtn.ll1Table.dense.length);
		assertEquals(0, reallocAtn.ll1Table.dense[0]);
		ATN noDense = new ATN(ATNType.PARSER, 2);
		noDense.LL1Table.put(1, 2);
		noDense.LL1Table.clear();
		assertTrue(noDense.LL1Table.isEmpty() && noDense.ll1Table == null);

		// tryLL1Prediction EOF, stride overflow, unexpected token, dense null & OOB write, learnLl1 negative/OOB
		ATN star = ATNTestHelpers.buildParserAStar();
		ParserInterpreter emptyStar = createParser(star);
		emptyStar.getInterpreter().optimize_ll1 = true;
		assertNotNull(emptyStar.parse(0));
		ParserInterpreter oneStar = createParser(star, 1);
		oneStar.getInterpreter().optimize_ll1 = true;
		assertNotNull(oneStar.parse(0));
		reparse(oneStar);
		star.ll1Table = new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 1);
		assertEquals(ATN.INVALID_ALT_NUMBER, ((Integer) ReflectTestSupport.invoke(oneStar.getInterpreter(),
			"tryLL1Prediction", new Class<?>[] { int.class, int.class }, oneStar.getInputStream().LA(1), 2)).intValue());

		ATN ab = ATNTestHelpers.buildParserAorB();
		ParserInterpreter bad = createParser(ab, 3);
		bad.removeErrorListeners();
		bad.getInterpreter().optimize_ll1 = true;
		try { bad.parse(0); } catch (RuntimeException ignored) { }
		ParserInterpreter good = createParser(ab, 1);
		ParserATNSimulator goodSim = good.getInterpreter();
		goodSim.optimize_ll1 = true;
		assertNotNull(good.parse(0));
		goodSim.clearDFA();
		ab.LL1Table.clear();
		ab.ll1Table = null;
		reparse(good);
		goodSim.clearDFA();
		ab.ll1Table = new ATN.Ll1Table(new byte[1], Integer.MAX_VALUE, 1);
		reparse(good);
		for (Method m : ParserATNSimulator.class.getDeclaredMethods()) {
			if (m.getName().contains("Ll1") && m.getParameterTypes().length == 3
				&& m.getParameterTypes()[0] == int.class && m.getParameterTypes()[1] == int.class && m.getParameterTypes()[2] == int.class) {
				m.setAccessible(true);
				m.invoke(goodSim, -1, 1, 1);
				m.invoke(goodSim, 0, -1, 1);
				m.invoke(goodSim, 0, 999, 1);
			}
		}

		// 2. D3.1 buildFullContextInitial: 1 non-tail + 1 tailCall-only + 40 optimized tail calls
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0), r1 = b.rule(1), r2 = b.rule(2);
		BasicState cNon = b.basic(0), fNon = b.basic(0);
		call(cNon, r1, 0, fNon);
		atom(fNon, r0.stopState, 1);
		BasicState cTail = b.basic(1), fTail = b.basic(1);
		RuleTransition rtTail = call(cTail, r2, 0, fTail);
		rtTail.tailCall = true;
		eps(fTail, r1.stopState);
		BasicState cOpt = b.basic(2), fOpt = b.basic(2);
		RuleTransition rtOpt = call(cOpt, r2, 0, fOpt);
		rtOpt.tailCall = true;
		rtOpt.optimizedTailCall = true;
		eps(fOpt, r2.stopState);
		ATN tcAtn = b.buildRaw();
		ParserRuleContext ctx = new ParserRuleContext(new ParserRuleContext(ParserRuleContext.emptyContext(), cNon.stateNumber), cTail.stateNumber);
		for (int i = 0; i < 40; i++) ctx = new ParserRuleContext(ctx, cOpt.stateNumber);
		ParserATNSimulator sim = new ParserATNSimulator(tcAtn);
		PredictionContextCache cache = new PredictionContextCache();
		sim.optimize_tail_calls = true;
		PredictionContext optCtx = sim.buildFullContextInitial(ctx, cache);
		assertEquals(fTail.stateNumber, optCtx.getReturnState(0));
		assertEquals(fNon.stateNumber, optCtx.getParent(0).getReturnState(0));
		assertSame(PredictionContext.EMPTY_FULL, optCtx.getParent(0).getParent(0));
		sim.optimize_tail_calls = false;
		int count = 0;
		for (PredictionContext cur = sim.buildFullContextInitial(ctx, cache); !cur.isEmpty(); cur = cur.getParent(0)) count++;
		assertEquals(42, count);

		// 3. D3.1 Differential Prediction Oracle: optimize_tail_calls true vs false
		AtnBuilder ob = AtnBuilder.parser(4);
		RuleStartState or0 = ob.rule(0), or1 = ob.rule(1), or2 = ob.rule(2), or3 = ob.rule(3);
		BasicState or0f = ob.basic(0), or1f = ob.basic(1), or2f = ob.basic(2), altFol = ob.basic(0);
		call(or0, or1, 0, or0f);
		atom(or0f, or0.stopState, 3);
		RuleTransition ort1 = call(or1, or2, 0, or1f);
		ort1.tailCall = true;
		ort1.optimizedTailCall = true;
		eps(or1f, or1.stopState);
		RuleTransition ort2 = call(or2, or3, 0, or2f);
		ort2.tailCall = true;
		ort2.optimizedTailCall = false;
		eps(or2f, or2.stopState);
		BasicBlockStartState oDec = ob.block(3);
		BasicState oa1 = ob.basic(3), oa2 = ob.basic(3);
		eps(or3, oDec);
		eps(oDec, oa1);
		eps(oDec, oa2);
		atom(oa1, oDec.endState, 1);
		ob.chainAtoms(3, oa2, oDec.endState, 1, 2);
		eps(oDec.endState, or3.stopState);
		atom(altFol, or0.stopState, 2);
		eps(or3.stopState, or2f);
		eps(or3.stopState, altFol);
		eps(or2.stopState, or1f);
		eps(or1.stopState, or0f);
		ATN oracleAtn = ob.build();
		for (ATNState s : oracleAtn.states) s.onlyHasEpsilonTransitions();
		ParserRuleContext oc2 = new ParserRuleContext(new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.emptyContext(), or0.stateNumber), or1.stateNumber), or2.stateNumber);
		for (int[] inp : new int[][] { { 1, 3 }, { 1, 2, 3 } }) {
			int altTrue = oraclePredict(oracleAtn, inp, oc2, true);
			oracleAtn.clearDFA();
			assertEquals("Differential oracle mismatch for " + Arrays.toString(inp), oraclePredict(oracleAtn, inp, oc2, false), altTrue);
		}

		// 4. skipTailCalls & getReturnState direct contracts on base ParserATNSimulator
		ATN callAtn = ATNTestHelpers.buildParserRuleCall();
		ParserATNSimulator cs = createParser(callAtn, vocabABC(), Arrays.asList("s", "t"), 1).getInterpreter();
		cs.optimize_tail_calls = true;
		ParserRuleContext empty = new ParserRuleContext();
		assertSame(empty, cs.skipTailCalls(empty));
		assertEquals(PredictionContext.EMPTY_FULL_STATE_KEY, cs.getReturnState(empty));
		int inv = findFirstRuleInvokeState(callAtn);
		RuleTransition callRt = (RuleTransition) callAtn.states.get(inv).transition(0);
		ParserRuleContext child = new ParserRuleContext(ParserRuleContext.emptyContext(), inv);
		assertEquals(callRt.followState.stateNumber, cs.getReturnState(child));
		callRt.tailCall = false;
		assertSame(child, cs.skipTailCalls(child));
		callRt.tailCall = true;
		assertTrue(cs.skipTailCalls(child).isEmpty());
		cs.optimize_tail_calls = false;
		assertSame(child, cs.skipTailCalls(child));
	}

	private static int oraclePredict(ATN atn, int[] inp, ParserRuleContext ctx, boolean optTail) {
		CommonTokenStream ts = streamOf(inp);
		ParserATNSimulator s = StubRecognizers.stubParser(atn, ts, "r0", "r1", "r2", "r3").getInterpreter();
		s.optimize_tail_calls = optTail;
		s.enable_global_context_dfa = false;
		return s.adaptivePredict(ts, 0, ctx);
	}

	private static void assertScratchClean(ATNStaticSummary.MemoScratch scratch) {
		for (int i = 0; i < scratch.stack.length; i++) {
			assertNull("MemoScratch.stack[" + i + "] leaked reference", scratch.stack[i]);
		}
		assertTrue(scratch.adds.isEmpty() && scratch.rules.isEmpty() && scratch.precLoops.isEmpty() && scratch.stops.isEmpty());
	}
}
