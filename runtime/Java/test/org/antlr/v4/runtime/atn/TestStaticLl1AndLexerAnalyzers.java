/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.AbstractList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.notSet;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.precPred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.pred;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.range;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.set;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.newInstance;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.setField;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.CustomKeyConfigSet;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.NullSemConfig;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.buildSimplePrecLoop;
import static org.antlr.v4.runtime.atn.TestLL1AndStaticAnalyzers.cfgSet;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.arr;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.ps;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.rs;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.sc;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link StaticLL1Analyzer}, {@link PrecedenceLL1Analyzer},
 * {@link LexerAcyclicRuleAnalyzer}, {@link LexerStaticFastPathAnalyzer}, and
 * analyzer-adjacent {@link PredictionMode}, {@link ATNConfig},
 * {@link ATNConfigSet}, and {@link ConflictDetector} edge paths.
 */
public class TestStaticLl1AndLexerAnalyzers {

	@Test
	public void staticLl1AnalyzerGuardsBitsetBoundariesAndMultiPrecPaths() {
		assertNull(StaticLL1Analyzer.buildSummary(ATNTestHelpers.buildLexerMatchA()));
		ATN gAtn = new ATN(ATNType.PARSER, 2);
		assertNull(StaticLL1Analyzer.buildSummary(gAtn));
		StaticLL1Analyzer.seed(gAtn, new byte[10], 5);
		gAtn.ruleToStartState = new RuleStartState[0];
		gAtn.ruleToStopState = new RuleStopState[0];
		assertNull(gAtn.getStaticSummary());
		RuleStartState ds = new RuleStartState();
		RuleStopState de = new RuleStopState();
		gAtn.ruleToStartState = new RuleStartState[] { ds };
		assertNull(StaticLL1Analyzer.buildSummary(gAtn));
		gAtn.ruleToStopState = null;
		assertNull(StaticLL1Analyzer.buildSummary(gAtn));
		StaticLL1Analyzer.seed(gAtn, new byte[10], 5);
		gAtn.ruleToStopState = new RuleStopState[] { de };
		assertNull(StaticLL1Analyzer.buildSummary(gAtn));

		ATN negTok = new ATN(ATNType.PARSER, -1);
		negTok.ruleToStartState = new RuleStartState[] { ds };
		negTok.ruleToStopState = new RuleStopState[] { de };
		assertNull(StaticLL1Analyzer.buildSummary(negTok));
		StaticLL1Analyzer.seed(negTok, new byte[10], 5);

		ATN aorB = ATNTestHelpers.buildParserAorB();
		StaticLL1Analyzer.seed(aorB, new byte[1], 1);
		StaticLL1Analyzer.seed(aorB, new byte[10], 2);
		StaticLL1Analyzer.seed(aorB, new byte[1], 5);
		aorB.decisionToDFA[0] = null;
		aorB.statesSnapshot = null;
		StaticLL1Analyzer.seed(aorB, new byte[10], 5);

		// Null slots/rules, NotSet at 63 & 0, null SetTransition, overflow guards
		AtnBuilder bn = AtnBuilder.parser(4);
		RuleStartState nr0 = bn.rule(0);
		bn.atn.addState(null);
		BasicBlockStartState emptyD = bn.block(0);
		eps(nr0, emptyD);
		eps(emptyD.endState, nr0.stopState);
		ATN badDec = bn.buildRaw();
		badDec.ruleToStartState = new RuleStartState[] { nr0, null };
		badDec.ruleToStopState = new RuleStopState[] { nr0.stopState, null };
		badDec.clearDFA();
		StaticLL1Analyzer.seed(badDec, new byte[16], 5);

		AtnBuilder bw63 = AtnBuilder.parser(63);
		RuleStartState wr0 = bw63.rule(0);
		BasicBlockStartState wDec = bw63.block(0);
		BasicState wa1 = bw63.basic(0), wa2 = bw63.basic(0);
		eps(wr0, wDec);
		eps(wDec, wa1);
		eps(wDec, wa2);
		atom(wa1, wDec.endState, 1);
		notSet(wa2, wDec.endState, IntervalSet.of(1));
		eps(wDec.endState, wr0.stopState);
		byte[] wideDense = new byte[64];
		StaticLL1Analyzer.seed(bw63.build(), wideDense, 64);
		assertEquals(1, wideDense[1]);
		assertEquals(2, wideDense[63]);

		AtnBuilder bz = AtnBuilder.parser(0);
		RuleStartState zr0 = bz.rule(0);
		notSet(zr0, zr0.stopState, IntervalSet.of(1));
		assertNotNull(StaticLL1Analyzer.buildSummary(bz.buildRaw()));

		AtnBuilder bNullSet = AtnBuilder.parser(2);
		RuleStartState ns0 = bNullSet.rule(0);
		setField(set(ns0, ns0.stopState, IntervalSet.of(1)), "set", null);
		assertNotNull(StaticLL1Analyzer.buildSummary(bNullSet.buildRaw()));

		AtnBuilder bHuge = AtnBuilder.parser(10000);
		RuleStartState hs = bHuge.rule(0);
		for (int i = 0; i < 510; i++) {
			BasicBlockStartState bd = bHuge.block(0);
			atom(bd, bd.endState, 1);
			eps(bd.endState, hs.stopState);
		}
		assertNull(StaticLL1Analyzer.buildSummary(bHuge.buildRaw()).ll1SeedTemplate);

		AtnBuilder bWideTok = AtnBuilder.parser(ATN.MAX_PRECEDENCE_LL1_STRIDE + 5);
		RuleStartState ws = bWideTok.rule(0);
		BasicBlockStartState wd = bWideTok.block(0);
		eps(ws, wd);
		atom(wd, wd.endState, 1);
		atom(wd, wd.endState, 2);
		eps(wd.endState, ws.stopState);
		assertNull(StaticLL1Analyzer.buildSummary(bWideTok.buildRaw()).precedenceSeedTemplates);

		// Range(1,63), bad tokens/rules/decisions/targets, proxyNull, walkFresh(null), computeFirstUnderSubset(null)
		AtnBuilder b64 = AtnBuilder.parser(64);
		RuleStartState s0 = b64.rule(0), s1 = b64.rule(1);
		BasicState s1Pred = b64.basic(1);
		pred(s1, s1Pred, 1, 0, false);
		eps(s1Pred, s1.stopState);
		b64.block(0);
		BasicBlockStartState dHuge = b64.block(0);
		BasicBlockStartState dNegRule = b64.block(-1), dHiRule = b64.block(99), dValid = b64.block(0);
		BasicState a1 = b64.basic(0), a1Tok = b64.basic(0), a2 = b64.basic(0), a3 = b64.basic(0);
		BasicState nullSlot = b64.basic(0), badC1 = b64.basic(-1), badC2 = b64.basic(99);
		int nullIdx = nullSlot.stateNumber;
		BasicState proxyNull = new BasicState();
		proxyNull.stateNumber = nullIdx;
		b64.atn.states.set(nullIdx, null);

		eps(s0, dValid);
		eps(dValid, a1);
		eps(a1, a1Tok);
		range(a1Tok, dValid.endState, 1, 63);
		atom(a1Tok, dValid.endState, -2);
		atom(a1Tok, dValid.endState, 999);
		set(a1Tok, dValid.endState, new IntervalSet());
		eps(a1, proxyNull);
		a1.addTransition(new RuleTransition(s1, -1, 0, dValid.endState));
		a1.addTransition(new RuleTransition(s1, 99, 0, dValid.endState));
		call(a1, s1, 0, dValid.endState).followState = null;
		eps(a1, dValid.endState).target = null;
		eps(dValid, a2);
		atom(a2, dValid.endState, 64);
		eps(dValid, a3);
		eps(a3, s0.stopState);
		eps(dValid.endState, s0.stopState);
		for (int i = 0; i < 128; i++) {
			eps(dHuge, a2);
		}
		eps(dNegRule, a2);
		eps(dHiRule, a2);
		eps(s0.stopState, badC1);
		eps(s0.stopState, badC2);
		ATN a64 = b64.build();
		byte[] dense64 = new byte[5 * 65];
		StaticLL1Analyzer.seed(a64, dense64, 65);
		assertEquals(2, dense64[4 * 65 + 64]);

		StaticLL1Analyzer slInst = newInstance(StaticLL1Analyzer.class,
			new Class<?>[] { ATNState[].class, int.class }, a64.states.toArray(new ATNState[0]), 64);
		assertFalse(slInst.walkFresh(null, true, StaticLL1Analyzer.DEPTH_ZERO,
			new long[1][2], new boolean[1], null, new long[2], -1));
		invoke(slInst, "computeFirstUnderSubset",
			new Class<?>[] { RuleStartState[].class, boolean[].class, long[][].class, boolean[].class },
			new RuleStartState[] { null }, new boolean[] { true }, new long[1][2], new boolean[1]);

		// multiPrec: 2 prec decisions, nonGreedy, bad ruleIdx, >MAX_PRECEDENCE_LL1, 3-trans, EOF/>maxTok, depth>0 PrecPred, 0xFF cell
		AtnBuilder bm = AtnBuilder.parser(3);
		RuleStartState p0 = bm.precRule(0), p1 = bm.precRule(1);
		StarLoopEntryState pd0 = bm.add(new StarLoopEntryState(), 0);
		pd0.precedenceRuleDecision = true;
		StarLoopEntryState pd1 = bm.add(new StarLoopEntryState(), 1);
		pd1.precedenceRuleDecision = true;
		StarLoopEntryState pdOob = bm.add(new StarLoopEntryState(), 9);
		pdOob.precedenceRuleDecision = true;
		StarLoopEntryState pdNeg = bm.add(new StarLoopEntryState(), -1);
		pdNeg.precedenceRuleDecision = true;
		StarLoopEntryState pdNonGreedy = bm.add(new StarLoopEntryState(), 0);
		pdNonGreedy.precedenceRuleDecision = true;
		pdNonGreedy.nonGreedy = true;
		StarLoopEntryState pdThree = bm.add(new StarLoopEntryState(), 0);
		pdThree.precedenceRuleDecision = true;
		StarLoopEntryState pdHiPrec = bm.add(new StarLoopEntryState(), 0);
		pdHiPrec.precedenceRuleDecision = true;
		BasicState pd0B = bm.basic(0), pd0A = bm.basic(0), pd1B = bm.basic(1), pd1A = bm.basic(1);
		BasicState hiB = bm.basic(0), hiA = bm.basic(0), dn1 = bm.basic(0), dn2 = bm.basic(0);
		BasicBlockStartState dNorm = bm.block(0);
		for (DecisionState dsItem : new DecisionState[] { pd0, pd1, pdOob, pdNeg, pdNonGreedy, pdThree, pdHiPrec }) {
			bm.atn.defineDecisionState(dsItem);
		}
		eps(pd0, pd0B);
		eps(pd0, p0.stopState);
		precPred(pd0B, pd0A, 1);
		atom(pd0A, p0.stopState, 1);
		atom(pd0A, p0.stopState, Token.EOF);
		atom(pd0A, p0.stopState, 99);
		atom(p0.stopState, p0.stopState, 2);
		atom(p0.stopState, p0.stopState, Token.EOF);
		atom(p0.stopState, p0.stopState, 99);
		eps(pd1, pd1B);
		eps(pd1, p1.stopState);
		precPred(pd1B, pd1A, 1);
		atom(pd1A, p1.stopState, 1);
		eps(p1, pd1);
		eps(pdThree, p0.stopState);
		eps(pdThree, p0.stopState);
		eps(pdThree, p0.stopState);
		eps(pdHiPrec, hiB);
		eps(pdHiPrec, p0.stopState);
		precPred(hiB, hiA, ATN.MAX_PRECEDENCE_LL1 + 5);
		atom(hiA, p0.stopState, 1);
		eps(dNorm, dn1);
		eps(dNorm, dn2);
		atom(dn1, dNorm.endState, 1);
		atom(dn1, dNorm.endState, Token.EOF);
		atom(dn1, dNorm.endState, 99);
		call(dn2, p1, 0, dNorm.endState);
		eps(dNorm.endState, p0.stopState);

		ATN mp = bm.buildRaw();
		mp.decisionToDFA = null;
		assertNotNull(StaticLL1Analyzer.buildSummary(mp));
		mp.clearDFA();
		mp.decisionToDFA[dNorm.decision] = null;
		ATNStaticSummary mpSum = StaticLL1Analyzer.buildSummary(mp);
		for (int[] q : new int[][] { { -1, 0, 1 }, { 99, 0, 1 }, { pd0.decision, -1, 1 },
				{ dNorm.decision, 0, 1 }, { pd0.decision, 99, 1 }, { pd0.decision, 0, 0 }, { pd0.decision, 0, 99 } }) {
			assertEquals(0, mpSum.getStaticPrecedenceLl1Alt(q[0], q[1], q[2]));
		}
		if (mpSum.precedenceSeedTemplates != null && mpSum.precedenceSeedTemplates[pd0.decision] != null) {
			mpSum.precedenceSeedTemplates[pd0.decision].data[3] = (byte) ATN.LL1_NO_VIABLE_ALT;
			assertEquals(ATNStaticSummary.LL1_NO_VIABLE_ALT, mpSum.getStaticPrecedenceLl1Alt(pd0.decision, 0, 3));
		}
	}

	@Test
	public void precedenceLl1AnalyzerPureBlocksMalformedGuardsAndBudgetOverflow() {
		AtnBuilder b = AtnBuilder.parser(6);
		RuleStartState r0 = b.precRule(0), r1 = b.rule(1), r2 = b.rule(2);
		eps(r1, r1.stopState);
		atom(r2, r2.stopState, 3);

		StarLoopEntryState loopA = b.starLoop(0);
		loopA.precedenceRuleDecision = true;
		StarBlockStartState starBlk = (StarBlockStartState) loopA.transition(0).target;
		LoopEndState loopEnd = (LoopEndState) loopA.transition(1).target;
		b.atn.defineDecisionState(starBlk);
		BasicState gate1 = b.basic(0), op1 = b.basic(0), gateNeg = b.basic(0), opNeg = b.basic(0);
		BasicState gateHi = b.basic(0), opHi = b.basic(0), callSite = b.basic(0);
		BasicState deadEnd = b.basic(0), toNeg = b.basic(0), toOob = b.basic(0), stopMid = b.basic(0);
		BasicState dTop = b.basic(0), dL = b.basic(0), dR = b.basic(0), dJoin = b.basic(0);
		BasicState nullSlot = b.basic(0), badCNeg = b.basic(-1), badCHi = b.basic(99);
		int nullSlotIdx = nullSlot.stateNumber;
		BasicState proxyNull = new BasicState();
		proxyNull.stateNumber = nullSlotIdx;
		b.atn.states.set(nullSlotIdx, null);
		BasicState negState = new BasicState();
		negState.stateNumber = -5;
		BasicState oobState = new BasicState();
		oobState.stateNumber = 999;

		atom(r0, loopA, 1);
		eps(starBlk, gate1);
		precPred(gate1, op1, 2);
		atom(op1, starBlk.endState, 2);
		eps(starBlk, gateNeg);
		precPred(gateNeg, opNeg, -1);
		atom(opNeg, starBlk.endState, 3);
		eps(starBlk, gateHi);
		precPred(gateHi, opHi, 65);
		atom(opHi, starBlk.endState, 4);
		eps(starBlk, callSite);
		callSite.addTransition(new RuleTransition(r1, -1, 0, starBlk.endState));
		callSite.addTransition(new RuleTransition(r1, 99, 0, starBlk.endState));
		call(callSite, r1, 0, starBlk.endState).followState = null;
		call(callSite, r2, 0, starBlk.endState);
		eps(callSite, starBlk.endState).target = null;
		eps(callSite, proxyNull);
		eps(callSite, r0.stopState);
		eps(callSite, starBlk.endState);
		atom(callSite, starBlk.endState, Token.EOF);
		atom(callSite, starBlk.endState, 99);
		eps(loopEnd, r0.stopState);

		eps(toNeg, negState);
		eps(toOob, oobState);
		eps(stopMid, loopA).target = null;
		eps(dTop, dL);
		eps(dTop, dR);
		eps(dL, dJoin);
		eps(dR, dJoin);
		eps(dJoin, loopA);
		atom(badCNeg, r1.stopState, 5);
		atom(badCHi, r1.stopState, 6);
		eps(r0.stopState, stopMid).target = null;
		for (ATNState tgt : new ATNState[] { deadEnd, r1.stopState, toNeg, toOob, stopMid, dTop, proxyNull, negState, oobState, badCNeg, badCHi }) {
			eps(r0.stopState, tgt);
		}

		BasicBlockStartState pureBlk = b.block(0);
		BasicState pp1 = b.basic(0), pp2 = b.basic(0), pp3 = b.basic(0), pp3T = b.basic(0), pp4 = b.basic(0), pp4T = b.basic(0);
		eps(pureBlk, pp1);
		atom(pp1, pureBlk.endState, 2);
		eps(pureBlk, pp2);
		precPred(pp2, pureBlk.endState, 3).target = null;
		eps(pureBlk, pp3);
		precPred(pp3, pp3T, 0);
		atom(pp3T, pureBlk.endState, 5);
		eps(pureBlk, pp4);
		precPred(pp4, pp4T, 2);
		atom(pp4T, pureBlk.endState, 2);

		StarLoopEntryState nullExit = b.add(new StarLoopEntryState(), 0);
		nullExit.precedenceRuleDecision = true;
		eps(nullExit, starBlk);
		eps(nullExit, loopEnd).target = null;
		StarLoopEntryState nullEnter = b.add(new StarLoopEntryState(), 0);
		nullEnter.precedenceRuleDecision = true;
		eps(nullEnter, starBlk).target = null;
		eps(nullEnter, loopEnd);

		StarLoopEntryState confLoop = b.add(new StarLoopEntryState(), 0);
		confLoop.precedenceRuleDecision = true;
		BasicState clIn = b.basic(0), clOut = b.basic(0), clGate = b.basic(0), clOp = b.basic(0);
		eps(confLoop, clIn);
		eps(confLoop, clOut);
		atom(clIn, r0.stopState, 2);
		atom(clOut, r0.stopState, 2);
		eps(clIn, clGate);
		precPred(clGate, clOp, 2);
		atom(clOp, confLoop, 2);
		atom(clIn, confLoop, Token.EOF);
		atom(clIn, confLoop, 99);
		clIn.addTransition(new RuleTransition(r1, -1, 0, confLoop));
		clIn.addTransition(new RuleTransition(r1, 99, 0, confLoop));
		call(clIn, r1, 0, confLoop).followState = null;
		call(clIn, r2, 0, confLoop);
		eps(clIn, confLoop).target = null;

		LoopEndState badLoopEnd = b.add(new LoopEndState(), 0);
		atom(badLoopEnd, r0.stopState, 1);
		StarLoopEntryState badExit = b.add(new StarLoopEntryState(), 0);
		badExit.precedenceRuleDecision = true;
		eps(badExit, starBlk);
		eps(badExit, badLoopEnd);

		b.block(0);
		BasicBlockStartState hugeDec = b.block(0);
		for (int i = 0; i < 128; i++) {
			eps(hugeDec, op1);
		}
		for (DecisionState ds : new DecisionState[] { nullExit, nullEnter, confLoop, badExit }) {
			b.atn.defineDecisionState(ds);
		}
		b.atn.decisionToDFA = null;
		ATN atn = b.build();
		atn.decisionToState.add(null);
		assertNotNull(StaticLL1Analyzer.buildSummary(atn));

		// Reflective isDirectLoopEndToStop guards
		Class<?>[] dirSig = new Class<?>[] { ATNState.class, RuleStopState.class };
		LoopEndState twoTr = new LoopEndState();
		eps(twoTr, r0.stopState);
		eps(twoTr, r1.stopState);
		LoopEndState wrongStop = new LoopEndState();
		eps(wrongStop, r1.stopState);
		for (Object[] args : new Object[][] { { loopEnd, null }, { clOut, r0.stopState },
				{ badLoopEnd, r0.stopState }, { twoTr, r0.stopState }, { wrongStop, r0.stopState } }) {
			assertFalse((Boolean) invokeStatic(PrecedenceLL1Analyzer.class, "isDirectLoopEndToStop", dirSig, args[0], args[1]));
		}

		// Budget overflow + enhanced appendBlockedRoot(null) + short/null ll1Template calls
		assertNotNull(StaticLL1Analyzer.buildSummary(buildSimplePrecLoop(100, 20000, false)));
		ATN smallPrec = buildSimplePrecLoop(4, 2, true);
		assertNotNull(StaticLL1Analyzer.buildSummary(smallPrec));
		StaticLL1Analyzer slInst = newInstance(StaticLL1Analyzer.class,
			new Class<?>[] { ATNState[].class, int.class }, smallPrec.states.toArray(new ATNState[0]), 4);
		long[][] z = new long[1][1];
		boolean[] nb = new boolean[1];
		PrecedenceLL1Analyzer pla = new PrecedenceLL1Analyzer(slInst, z, nb, z, nb, z, z, nb, nb);
		assertNotNull(pla.computeStaticPrecedenceTables(smallPrec, smallPrec.ruleToStopState, 1, 1, 5, new byte[1]));
		assertNotNull(pla.computeStaticPrecedenceTables(smallPrec, smallPrec.ruleToStopState, 1, 1, 5, null));
	}

	@Test
	public void lexerAnalyzersAndConfigConflictPredictionModeEdgePaths() throws Exception {
		// 1. LexerAcyclicRuleAnalyzer
		assertEquals(0, ((boolean[]) invokeStatic(LexerAcyclicRuleAnalyzer.class, "computeAcyclicStates",
			new Class<?>[] { ATN.class }, new ATN(ATNType.LEXER, 1))).length);
		ATN weirdLex = new ATN(ATNType.LEXER, 2);
		BasicState s0 = new BasicState(), s1 = new BasicState(), s2 = new BasicState();
		BasicState detached = new BasicState();
		detached.stateNumber = 999;
		weirdLex.addState(s0);
		weirdLex.addState(null);
		weirdLex.addState(s1);
		weirdLex.addState(s2);
		s2.stateNumber = 42;
		eps(s0, detached);
		eps(s1, s0).target = null;
		weirdLex.statesSnapshot = null;
		boolean[] acRes = (boolean[]) invokeStatic(LexerAcyclicRuleAnalyzer.class, "computeAcyclicStates",
			new Class<?>[] { ATN.class }, weirdLex);
		assertFalse(acRes[0] || acRes[1] || acRes[2] || acRes[3]);

		Class<?>[] dfsSig = new Class<?>[] { ATNState[].class, int.class, byte[].class, int.class, int[][].class };
		byte[] col1 = new byte[1], col2 = new byte[1], col3 = new byte[3];
		invokeStatic(LexerAcyclicRuleAnalyzer.class, "runDfs", dfsSig, new ATNState[] { null }, 1, col1, 0, new int[][] { new int[1], new int[1] });
		assertEquals(3, col1[0]);
		BasicState nullTrSt = new BasicState();
		nullTrSt.stateNumber = 0;
		nullTrSt.transitions.add(null);
		invokeStatic(LexerAcyclicRuleAnalyzer.class, "runDfs", dfsSig, new ATNState[] { nullTrSt }, 1, col2, 0, new int[][] { new int[1], new int[1] });
		assertEquals(3, col2[0]);
		BasicState c0 = new BasicState(), c1 = new BasicState(), c2 = new BasicState();
		c0.stateNumber = 0;
		c1.stateNumber = 1;
		c2.stateNumber = 2;
		eps(c0, c1);
		eps(c1, c2);
		invokeStatic(LexerAcyclicRuleAnalyzer.class, "runDfs", dfsSig, new ATNState[] { c0, c1, c2 }, 3, col3, 0, new int[][] { new int[1], new int[1] });
		assertEquals(2, col3[0]);

		boolean[] acyc = new boolean[] { true, false };
		BasicState negSt = new BasicState();
		negSt.stateNumber = -1;
		assertFalse(LexerAcyclicRuleAnalyzer.isRootAcyclic(new ATNConfig(negSt, 1, PredictionContext.EMPTY_LOCAL), acyc));
		assertFalse(LexerAcyclicRuleAnalyzer.isRootAcyclic(new ATNConfig(c2, 1, PredictionContext.EMPTY_LOCAL), acyc));
		ATNConfigSet mixSet = new ATNConfigSet(), impure = new ATNConfigSet();
		mixSet.add(new ATNConfig(c0, 0, PredictionContext.EMPTY_LOCAL));
		for (ATNConfig cfg : new ATNConfig[] { new ATNConfig(c0, 70, PredictionContext.EMPTY_LOCAL),
				new ATNConfig(c1, 70, PredictionContext.EMPTY_LOCAL), new ATNConfig(c1, 1, PredictionContext.EMPTY_LOCAL) }) {
			mixSet.add(cfg);
			impure.add(cfg);
		}
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(mixSet, mixSet.size(), acyc));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(impure, impure.size(), acyc));

		// 2. LexerStaticFastPathAnalyzer
		ATN lexA = ATNTestHelpers.buildLexerMatchA();
		LexerATNSimulator lexSim = new LexerATNSimulator(lexA);
		DFA lexDfa = lexA.modeToDFA[0];
		DFAState ds0 = new DFAState(lexDfa, new ATNConfigSet().clone(true));
		Class<?> sumCls = Class.forName("org.antlr.v4.runtime.atn.LexerStaticFastPathAnalyzer$ModeStartSummary");
		Class<?>[] sumSig = new Class<?>[] {
			int.class, ATNState.class, DFAState.class, long[].class, long[].class
		};
		DFAState ds0Plain = new DFAState(lexDfa, ds0.configs);
		Object sum1 = newInstance(sumCls, sumSig, lexA.structuralEpoch(), lexDfa.atnStartState, ds0Plain,
			new long[] { 1L << ' ', 0L }, new long[] { 1L << ' ', 0L, 1L << '\t', 1L, 0L });
		invoke(sum1, "applyTo", new Class<?>[] { DFA.class, DFAState.class }, lexDfa, ds0);
		assertNotNull(ds0.getAsciiSelfLoopSnapshot());
		DFAState ds0Sealed = new DFAState(lexDfa, ds0.configs);
		ds0Sealed.initStaticAsciiSelfLoop(0L, 0L, true);
		Object sumSealed = newInstance(sumCls, sumSig, lexA.structuralEpoch(), lexDfa.atnStartState, ds0Sealed,
			null, new long[] { 0L, 0L, 0L, -1L, 0L });
		invoke(sumSealed, "applyTo", new Class<?>[] { DFA.class, DFAState.class }, lexDfa, ds0);
		DFAState ds0Acyclic = new DFAState(lexDfa, ds0.configs);
		ds0Acyclic.markStaticAcyclic();
		Object stale = newInstance(sumCls, sumSig, lexA.structuralEpoch() + 99, lexDfa.atnStartState, ds0Acyclic,
			null, new long[] { 0L, 0L, 0L, -1L, 0L });
		invokeStatic(LexerStaticFastPathAnalyzer.class, "publishModeStartSummary",
			new Class<?>[] { ATN.class, int.class, sumCls }, lexA, 0, stale);
		assertNull(lexA.lexerModeStartSummaries);

		Class<?>[] epsSig = new Class<?>[] { LexerATNSimulator.class, ATNConfig.class, Transition.class };
		RuleStartState lr0 = lexA.ruleToStartState[0];
		RuleStopState le0 = lexA.ruleToStopState[0];
		ATNConfig neCfg = new ATNConfig(lr0, 1, PredictionContext.EMPTY_LOCAL.getChild(1));
		RuleTransition optTail = new RuleTransition(lr0, 0, 0, le0);
		optTail.tailCall = true;
		optTail.optimizedTailCall = true;
		lexSim.optimize_tail_calls = true;
		assertNotNull(invokeStatic(LexerStaticFastPathAnalyzer.class, "buildEpsilonTarget", epsSig, lexSim, neCfg, optTail));
		assertNotNull(invokeStatic(LexerStaticFastPathAnalyzer.class, "buildEpsilonTarget", epsSig, lexSim, neCfg, new ActionTransition(le0, 0, 0, false)));
		assertNull(invokeStatic(LexerStaticFastPathAnalyzer.class, "buildEpsilonTarget", epsSig, lexSim, neCfg, new AtomTransition(le0, 'a')));

		ATN eofLex = ATNTestHelpers.buildLexerMatchA();
		eofLex.ruleToTokenType = new int[] { Token.EOF };
		eofLex.lexerActions = new LexerAction[] { new LexerChannelAction(1) };
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(
			new LexerATNSimulator(eofLex), eofLex.modeToDFA[0], new DFAState(eofLex.modeToDFA[0], new ATNConfigSet().clone(true)));

		// 3. PredictionMode, ATNConfig, ATNConfigSet, ConflictDetector edge branches
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ATNState ps0 = pAtn.states.get(0), ps1 = pAtn.states.get(1);
		RuleStopState pStop = pAtn.ruleToStopState[0];
		PredictionContext pc1 = sc(PredictionContext.EMPTY_FULL, 1), pc2 = sc(PredictionContext.EMPTY_FULL, 2);

		ATNConfigSet tripleSmall = cfgSet(new ATNConfig(ps0, 1, pc1), new ATNConfig(ps0, 2, pc1), new ATNConfig(ps0, 3, pc1));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(tripleSmall));
		assertTrue(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL, tripleSmall));
		assertFalse(PredictionMode.hasSLLConflictTerminatingPrediction(PredictionMode.SLL,
			cfgSet(new ATNConfig(ps0, 1, pc1), new ATNConfig(ps1, 1, pc1))));
		ATNConfigSet tripleLarge = new ATNConfigSet();
		for (int i = 0; i < 20; i++) {
			BasicState st = new BasicState();
			st.stateNumber = 300 + i;
			for (int alt = 1; alt <= 3; alt++) {
				tripleLarge.add(new ATNConfig(st, alt, pc1));
			}
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(tripleLarge));

		assertTrue(new ATNConfig(ps0, 1, arr(ps(pc1, pc1), rs(5, 6))).toDotString().contains("digraph G"));
		NullSemConfig nullSem = new NullSemConfig(ps0, 1, pc1);
		assertEquals(nullSem.hashCode(), nullSem.hashCode());
		assertNotNull(nullSem.toString());

		ArrayPredictionContext arrCtx = arr(ps(pc1, pc2), rs(1, 2));
		ATNConfigSet optLex = cfgSet(
			new ATNConfig(lexA.states.get(0), 1, arrCtx),
			new ATNConfig(lexA.states.get(1), 1, arrCtx),
			new ATNConfig(lexA.states.get(2), 1, arrCtx));
		optLex.optimizeConfigs(lexSim);
		assertEquals(3, optLex.size());

		CustomKeyConfigSet ck = new CustomKeyConfigSet();
		ATNConfig kA = ATNConfig.create(ps0, 1, pc1, new SemanticContext.Predicate(0, 0, false));
		ATNConfig kB = ATNConfig.create(ps1, 2, pc1, new SemanticContext.Predicate(0, 1, false));
		ATNConfig kC = ATNConfig.create(ps0, 2, pc2, new SemanticContext.Predicate(0, 2, false));
		for (ATNConfig c : new ATNConfig[] {
			kA,
			ATNConfig.create(ps1, 9, pc1, new SemanticContext.Predicate(0, 3, false)),
			ATNConfig.create(ps1, 9, pc2, new SemanticContext.Predicate(0, 4, false)),
			kB, kC,
			ATNConfig.create(ps1, 2, pc2, new SemanticContext.Predicate(0, 1, false))
		}) {
			ck.add(c, null);
		}
		for (Iterator<ATNConfig> it = ck.iterator(); it.hasNext(); ) {
			ATNConfig cur = it.next();
			if (cur == kA || cur == kC) {
				it.remove();
			}
		}
		assertEquals(3, ck.size());
		setField(ck, "unmerged", null);
		ck.remove(0);
		assertEquals(2, ck.size());

		RuleStopState stopEpsOut = new RuleStopState();
		stopEpsOut.stateNumber = 88;
		eps(stopEpsOut, ps0);
		ATNConfigSet stopComp = cfgSet(
			new ATNConfig(pStop, 1, PredictionContext.EMPTY_LOCAL),
			new ATNConfig(pStop, 2, PredictionContext.EMPTY_LOCAL),
			new ATNConfig(pStop, 3, pc1),
			new ATNConfig(stopEpsOut, 4, PredictionContext.EMPTY_LOCAL),
			new ATNConfig(pStop, 5, PredictionContext.EMPTY_LOCAL));
		assertTrue(stopComp.clone(true).size() >= 1);
		assertNotNull(cfgSet(
			new ATNConfig(stopEpsOut, 1, PredictionContext.EMPTY_LOCAL),
			new ATNConfig(pStop, 2, PredictionContext.EMPTY_LOCAL),
			new ATNConfig(pStop, 3, PredictionContext.EMPTY_LOCAL)).clone(true));

		ConflictDetector cd = new ConflictDetector();
		PredictionContextCache pcc = new PredictionContextCache();
		BasicState sole = new BasicState();
		sole.stateNumber = 7;
		assertNull(cd.detect(cfgSet(
			new ATNConfig(sole, 1, sc(PredictionContext.EMPTY_FULL, 10, 55555)),
			new ATNConfig(sole, 2, sc(PredictionContext.EMPTY_FULL, 20, 55555))), pcc, true));
		assertNotNull(cd.detect(cfgSet(new ATNConfig(sole, 1, pc1), new ATNConfig(sole, 70, pc1)), pcc, true));
		assertNotNull(cd.detect(cfgSet(
			new ATNConfig(sole, 1, pc1), new ATNConfig(sole, 2, pc1),
			new ATNConfig(ps0, 1, pc1), new ATNConfig(ps0, 2, pc1)).clone(true), pcc, true));
	}

	@Test
	public void staticLl1AnalyzerConcurrentMutationGuardsAndSeedEdgeBranches() throws Exception {
		// 1. StaticLL1Analyzer L109-111, L116-117 (buildSummary) and L132-134, L142-143 (seed):
		//    hook atn.states so isWithinBudget() succeeds and then ruleStarts/ruleStops or snapshotStates fails budget!
		for (int mode = 0; mode < 5; mode++) {
			final int curMode = mode;
			final ATN a = ATNTestHelpers.buildParserAorB();
			final List<ATNState> realStates = a.states;
			final int[] calls = new int[1];
			List<ATNState> hookList = new AbstractList<ATNState>() {
				@Override public ATNState get(int index) { return realStates.get(index); }
				@Override public int size() {
					int n = realStates.size();
					if (calls[0]++ == 0) {
						if (curMode == 0) a.ruleToStartState = null;
						else if (curMode == 1) a.ruleToStopState = null;
						else if (curMode == 2) a.ruleToStartState = new RuleStartState[0];
						else if (curMode == 3) a.ruleToStopState = new RuleStopState[2];
					}
					return n;
				}
				@Override
				@SuppressWarnings("unchecked")
				public <T> T[] toArray(T[] arr) {
					if (curMode == 4) {
						return (T[]) new ATNState[0]; // states.length == 0 fails isWithinBudgetCounts!
					}
					return realStates.toArray(arr);
				}
			};
			setField(a, "states", hookList);
			a.statesSnapshot = null;
			assertNull(StaticLL1Analyzer.buildSummary(a));

			// Repeat for StaticLL1Analyzer.seed()
			final ATN a2 = ATNTestHelpers.buildParserAorB();
			final List<ATNState> real2 = a2.states;
			final int[] calls2 = new int[1];
			List<ATNState> hookList2 = new AbstractList<ATNState>() {
				@Override public ATNState get(int index) { return real2.get(index); }
				@Override public int size() {
					int n = real2.size();
					if (calls2[0]++ == 0) {
						if (curMode == 0) a2.ruleToStartState = null;
						else if (curMode == 1) a2.ruleToStopState = null;
						else if (curMode == 2) a2.ruleToStartState = new RuleStartState[0];
						else if (curMode == 3) a2.ruleToStopState = new RuleStopState[2];
					}
					return n;
				}
				@Override
				@SuppressWarnings("unchecked")
				public <T> T[] toArray(T[] arr) {
					if (curMode == 4) {
						return (T[]) new ATNState[0];
					}
					return real2.toArray(arr);
				}
			};
			setField(a2, "states", hookList2);
			a2.statesSnapshot = null;
			byte[] dense = new byte[16];
			StaticLL1Analyzer.seed(a2, dense, 8);
			assertEquals(0, dense[1]);
		}

		// 2. StaticLL1Analyzer.seed L138 guards (maxTok >= stride, nDecs == 0, nDecs*stride > dense.length),
		//    L349 (bad callee in RuleTransition), L373 (prec DFA on non-StarLoop), L425/441 (pre-filled dense & EOF bit),
		//    L776 (minPrecedence >= 0 with DEPTH_CALLEE), L850 (NotSetTransition null/nil set)
		ATN aSeed = ATNTestHelpers.buildParserAorB();
		byte[] small = new byte[1];
		StaticLL1Analyzer.seed(aSeed, small, 1); // maxTok >= stride
		assertEquals(0, small[0]);
		StaticLL1Analyzer.seed(aSeed, small, 8); // nDecs * stride > dense.length
		assertEquals(0, small[0]);
		ATN zeroDec = new ATN(ATNType.PARSER, 4);
		RuleStartState zr = new RuleStartState();
		zr.ruleIndex = 0;
		RuleStopState zs = new RuleStopState();
		zs.ruleIndex = 0;
		zr.stopState = zs;
		zeroDec.addState(zr);
		zeroDec.addState(zs);
		zeroDec.ruleToStartState = new RuleStartState[] { zr };
		zeroDec.ruleToStopState = new RuleStopState[] { zs };
		byte[] zeroDense = new byte[16];
		StaticLL1Analyzer.seed(zeroDec, zeroDense, 8); // nDecs == 0
		org.junit.Assert.assertArrayEquals(new byte[16], zeroDense);

		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		eps(r0, dec);
		dec.addTransition(new RuleTransition(r0, -1, 0, dec.endState)); // callee < 0 (L349)
		dec.addTransition(new RuleTransition(r0, 99, 0, dec.endState)); // callee >= nRules (L349)
		BasicState nsState = b.basic(0);
		eps(dec, nsState);
		NotSetTransition nilNs = new NotSetTransition(dec.endState, new IntervalSet());
		NotSetTransition nullNs = new NotSetTransition(dec.endState, IntervalSet.of(1));
		setField(nullNs, "set", null);
		nsState.addTransition(nilNs);
		nsState.addTransition(nullNs);
		BasicState ppState = b.basic(0);
		eps(dec, ppState);
		precPred(ppState, dec.endState, 2);
		BasicState aState = b.basic(0);
		eps(dec, aState);
		atom(aState, dec.endState, 1);
		eps(dec.endState, r0.stopState);
		ATN edgeAtn = b.build();
		byte[] prefilled = new byte[16];
		prefilled[1] = 9; // dense[base + tok] != 0 (L425/L441)
		StaticLL1Analyzer.seed(edgeAtn, prefilled, 8);
		assertEquals(9, prefilled[1]);

		ATNStaticSummary sum = StaticLL1Analyzer.buildSummary(edgeAtn);
		assertNotNull(sum);
		StaticLL1Analyzer an = StaticLL1Analyzer.createForSummary(sum);
		// L776: minPrecedence >= 0 with depthKind == DEPTH_CALLEE (not DEPTH_ZERO)
		long[] outBits = new long[sum.wordStride];
		boolean reachedStop = an.walkFresh(ppState, false, StaticLL1Analyzer.DEPTH_CALLEE,
			sum.ruleFirstOver, sum.nullableRules, null, outBits, 2);
		assertFalse(reachedStop);
		assertEquals(0L, outBits[0]);
	}

}
