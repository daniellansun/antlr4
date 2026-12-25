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

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 1 coverage tests for {@link PrecedenceLL1Analyzer},
 * {@link StaticLL1Analyzer}, {@link LL1Analyzer},
 * {@link LexerStaticFastPathAnalyzer}, {@link LexerAcyclicRuleAnalyzer}, and
 * {@link ATNStaticSummary}.
 */
public class TestCovIter1RuntimeAtnAnalyzers {

	@Test
	public void testLL1AnalyzerRangeTransitionAndEdgeCases() {
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0 = new RuleStartState();
		BasicState mid = new BasicState();
		RuleStopState e0 = new RuleStopState();
		for (ATNState st : new ATNState[] { r0, mid, e0 }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.stopState = e0;
		r0.addTransition(new RangeTransition(mid, 2, 5)); // LL1Analyzer L499-502!
		mid.addTransition(new EpsilonTransition(e0));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };

		LL1Analyzer analyzer = new LL1Analyzer(atn);
		IntervalSet look = analyzer.LOOK(r0, PredictionContext.EMPTY_LOCAL);
		assertTrue(look.contains(2));
		assertTrue(look.contains(5));
		assertFalse(look.contains(6));

		// Also exercise LL1Analyzer subclass with depth-insensitive predicate policy (L375, L531)
		LL1Analyzer sub = new LL1Analyzer(atn) {
		};
		assertEquals(look, sub.LOOK(r0, PredictionContext.EMPTY_LOCAL));

		// ATNStaticSummary empty ATN (stateCount == 0 -> L114)
		ATN emptyAtn = new ATN(ATNType.PARSER, 0);
		emptyAtn.ruleToStartState = new RuleStartState[0];
		emptyAtn.ruleToStopState = new RuleStopState[0];
		ATNStaticSummary emptySummary = emptyAtn.getStaticSummary();
		assertNull(emptySummary);
	}

	@Test
	public void testLexerAcyclicRuleAnalyzerEdgePaths() throws Exception {
		Method computeM = LexerAcyclicRuleAnalyzer.class.getDeclaredMethod("computeAcyclicStates", ATN.class);
		computeM.setAccessible(true);
		ATN emptyLex = new ATN(ATNType.LEXER, 1);
		assertEquals(0, ((boolean[]) computeM.invoke(null, emptyLex)).length);

		ATN weirdLex = new ATN(ATNType.LEXER, 2);
		BasicState s0 = new BasicState();
		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		BasicState detached = new BasicState();
		detached.stateNumber = 999;
		weirdLex.addState(s0);
		weirdLex.addState(null);
		weirdLex.addState(s1);
		weirdLex.addState(s2);
		s2.stateNumber = 42;
		s0.addTransition(new EpsilonTransition(detached));
		EpsilonTransition nullTargetTr = new EpsilonTransition(s0);
		nullTargetTr.target = null;
		s1.addTransition(nullTargetTr);
		weirdLex.statesSnapshot = null;
		boolean[] res = (boolean[]) computeM.invoke(null, weirdLex);
		assertFalse(res[0]);
		assertFalse(res[1]);
		assertFalse(res[2]);
		assertFalse(res[3]);

		Method runDfsM = LexerAcyclicRuleAnalyzer.class.getDeclaredMethod(
			"runDfs", ATNState[].class, int.class, byte[].class, int.class, int[][].class);
		runDfsM.setAccessible(true);

		ATNState[] withNull = new ATNState[] { null };
		byte[] color1 = new byte[1];
		runDfsM.invoke(null, withNull, 1, color1, 0, new int[][] { new int[1], new int[1] });
		assertEquals(3, color1[0]);

		BasicState nullTrState = new BasicState();
		nullTrState.stateNumber = 0;
		nullTrState.transitions.add(null);
		byte[] color2 = new byte[1];
		runDfsM.invoke(null, new ATNState[] { nullTrState }, 1, color2, 0, new int[][] { new int[1], new int[1] });
		assertEquals(3, color2[0]);

		BasicState c0 = new BasicState(); c0.stateNumber = 0;
		BasicState c1 = new BasicState(); c1.stateNumber = 1;
		BasicState c2 = new BasicState(); c2.stateNumber = 2;
		c0.addTransition(new EpsilonTransition(c1));
		c1.addTransition(new EpsilonTransition(c2));
		byte[] color3 = new byte[3];
		runDfsM.invoke(null, new ATNState[] { c0, c1, c2 }, 3, color3, 0, new int[][] { new int[1], new int[1] });
		assertEquals(2, color3[0]);

		boolean[] acyc = new boolean[] { true, false };
		ATNConfigSet mixSet = new ATNConfigSet();
		mixSet.add(new ATNConfig(c0, 0, PredictionContext.EMPTY_LOCAL));
		mixSet.add(new ATNConfig(c0, 70, PredictionContext.EMPTY_LOCAL));
		mixSet.add(new ATNConfig(c1, 70, PredictionContext.EMPTY_LOCAL));
		mixSet.add(new ATNConfig(c1, 1, PredictionContext.EMPTY_LOCAL));
		BasicState negSt = new BasicState(); negSt.stateNumber = -1;
		assertFalse(LexerAcyclicRuleAnalyzer.isRootAcyclic(new ATNConfig(negSt, 1, PredictionContext.EMPTY_LOCAL), acyc));
		assertFalse(LexerAcyclicRuleAnalyzer.isRootAcyclic(new ATNConfig(c2, 1, PredictionContext.EMPTY_LOCAL), acyc));
		ATNConfigSet impureHigh = new ATNConfigSet();
		impureHigh.add(new ATNConfig(c0, 70, PredictionContext.EMPTY_LOCAL));
		impureHigh.add(new ATNConfig(c1, 70, PredictionContext.EMPTY_LOCAL));
		impureHigh.add(new ATNConfig(c1, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(impureHigh, impureHigh.size(), acyc));
	}

	@Test
	public void testLexerStaticFastPathAnalyzerEdgePaths() throws Exception {
		ATN atn = ATNTestHelpers.buildLexerMatchA();
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		DFA dfa = atn.modeToDFA[0];
		DFAState ds0 = new DFAState(dfa, new ATNConfigSet().clone(true));

		Class<?> sumCls = Class.forName("org.antlr.v4.runtime.atn.LexerStaticFastPathAnalyzer$ModeStartSummary");
		Constructor<?> sumCtor = sumCls.getDeclaredConstructor(
			int.class, ATNState.class, ATNConfigSet.class, boolean.class, long[].class, boolean.class, long[].class);
		sumCtor.setAccessible(true);
		Method applyToM = sumCls.getDeclaredMethod("applyTo", DFA.class, DFAState.class);
		applyToM.setAccessible(true);

		long[] selfMasks = new long[] { 1L << ' ', 0L };
		long[] fastMasks = new long[] { 1L << ' ', 0L, 1L << '\t', 1L, 0L };
		Object sum1 = sumCtor.newInstance(
			atn.structuralEpoch(), dfa.atnStartState, ds0.configs, false, selfMasks, false, fastMasks);
		applyToM.invoke(sum1, dfa, ds0);
		assertNotNull(ds0.getAsciiSelfLoopSnapshot());

		Object sumSealed = sumCtor.newInstance(
			atn.structuralEpoch(), dfa.atnStartState, ds0.configs, false, null, true, new long[] { 0L, 0L, 0L, -1L, 0L });
		applyToM.invoke(sumSealed, dfa, ds0);

		Method pubM = LexerStaticFastPathAnalyzer.class.getDeclaredMethod("publishModeStartSummary", ATN.class, int.class, sumCls);
		pubM.setAccessible(true);
		Object staleSum = sumCtor.newInstance(
			atn.structuralEpoch() + 99, dfa.atnStartState, ds0.configs, true, null, false, new long[] { 0L, 0L, 0L, -1L, 0L });
		pubM.invoke(null, atn, 0, staleSum);
		assertNull(atn.lexerModeStartSummaries);

		Method epsTargetM = LexerStaticFastPathAnalyzer.class.getDeclaredMethod(
			"buildEpsilonTarget", LexerATNSimulator.class, ATNConfig.class, Transition.class);
		epsTargetM.setAccessible(true);
		RuleStartState r0 = atn.ruleToStartState[0];
		RuleStopState e0 = atn.ruleToStopState[0];
		PredictionContext nonEmptyCtx = PredictionContext.EMPTY_LOCAL.getChild(1);
		ATNConfig nonEmptyCfg = new ATNConfig(r0, 1, nonEmptyCtx);
		RuleTransition optTail = new RuleTransition(r0, 0, 0, e0);
		optTail.tailCall = true;
		optTail.optimizedTailCall = true;
		sim.optimize_tail_calls = true;
		assertNotNull(epsTargetM.invoke(null, sim, nonEmptyCfg, optTail));
		assertNotNull(epsTargetM.invoke(null, sim, nonEmptyCfg, new ActionTransition(e0, 0, 0, false)));
		assertNull(epsTargetM.invoke(null, sim, nonEmptyCfg, new AtomTransition(e0, 'a')));

		ATN eofHidAtn = ATNTestHelpers.buildLexerMatchA();
		eofHidAtn.ruleToTokenType = new int[] { Token.EOF };
		eofHidAtn.lexerActions = new LexerAction[] { new LexerChannelAction(1) };
		LexerATNSimulator eofSim = new LexerATNSimulator(eofHidAtn);
		ATNConfigSet src = new ATNConfigSet();
		LexerStaticFastPathAnalyzer.analyzeStaticStartState(
			eofSim, eofHidAtn.modeToDFA[0], new DFAState(eofHidAtn.modeToDFA[0], src.clone(true)));
	}

	@Test
	public void testStaticLL1AndPrecedenceLL1AnalyzerEdgePaths() throws Exception {
		ATN emptyAtn = new ATN(ATNType.PARSER, 4);
		emptyAtn.ruleToStartState = null;
		emptyAtn.ruleToStopState = null;
		StaticLL1Analyzer.seed(emptyAtn, new byte[10], 5);

		ATN atn = ATNTestHelpers.buildParserAorB();
		StaticLL1Analyzer.seed(atn, new byte[1], 1);

		ATN badDecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		BasicBlockStartState emptyDec = new BasicBlockStartState();
		BlockEndState bend = new BlockEndState();
		RuleStopState e0 = new RuleStopState();
		r0.ruleIndex = 0; emptyDec.ruleIndex = 0; bend.ruleIndex = 0; e0.ruleIndex = 0;
		r0.stopState = e0; emptyDec.endState = bend; bend.startState = emptyDec;
		badDecAtn.addState(r0);
		badDecAtn.addState(null);
		badDecAtn.addState(emptyDec);
		badDecAtn.addState(bend);
		badDecAtn.addState(e0);
		r0.addTransition(new EpsilonTransition(emptyDec));
		bend.addTransition(new EpsilonTransition(e0));
		badDecAtn.defineDecisionState(emptyDec);
		badDecAtn.ruleToStartState = new RuleStartState[] { r0, null };
		badDecAtn.ruleToStopState = new RuleStopState[] { e0, null };
		badDecAtn.clearDFA();
		StaticLL1Analyzer.seed(badDecAtn, new byte[16], 5);

		ATN wideAtn = new ATN(ATNType.PARSER, 63);
		RuleStartState wr0 = new RuleStartState();
		BasicBlockStartState wDec = new BasicBlockStartState();
		BasicState wAlt1 = new BasicState();
		BasicState wAlt2 = new BasicState();
		BlockEndState wEnd = new BlockEndState();
		RuleStopState we0 = new RuleStopState();
		for (ATNState st : new ATNState[] { wr0, wDec, wAlt1, wAlt2, wEnd, we0 }) {
			st.ruleIndex = 0;
			wideAtn.addState(st);
		}
		wr0.stopState = we0; wDec.endState = wEnd; wEnd.startState = wDec;
		wr0.addTransition(new EpsilonTransition(wDec));
		wDec.addTransition(new EpsilonTransition(wAlt1));
		wAlt1.addTransition(new AtomTransition(wEnd, 1));
		wDec.addTransition(new EpsilonTransition(wAlt2));
		wAlt2.addTransition(new NotSetTransition(wEnd, IntervalSet.of(1)));
		wEnd.addTransition(new EpsilonTransition(we0));
		wideAtn.defineDecisionState(wDec);
		wideAtn.ruleToStartState = new RuleStartState[] { wr0 };
		wideAtn.ruleToStopState = new RuleStopState[] { we0 };
		wideAtn.clearDFA();
		byte[] wideDense = new byte[64];
		StaticLL1Analyzer.seed(wideAtn, wideDense, 64);
		assertEquals(1, wideDense[1]);
		assertEquals(2, wideDense[63]);

		// PrecedenceLL1Analyzer via StaticLL1Analyzer.buildSummary(precAtn)
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState();
		pr0.isPrecedenceRule = true;
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		loopEntry.precedenceRuleDecision = true;
		StarBlockStartState starBlk = new StarBlockStartState();
		BasicState predGate = new BasicState();
		BasicState opState = new BasicState();
		BasicState hiPredGate = new BasicState();
		BasicState hiOp = new BasicState();
		BlockEndState starEnd = new BlockEndState();
		StarLoopbackState loopback = new StarLoopbackState();
		LoopEndState loopEnd = new LoopEndState();
		RuleStopState pe0 = new RuleStopState();
		for (ATNState st : new ATNState[] { pr0, loopEntry, starBlk, predGate, opState, hiPredGate, hiOp, starEnd, loopback, loopEnd, pe0 }) {
			st.ruleIndex = 0;
			precAtn.addState(st);
		}
		pr0.stopState = pe0;
		loopEntry.loopBackState = loopback;
		loopEnd.loopBackState = loopback;
		starBlk.endState = starEnd;
		starEnd.startState = starBlk;

		pr0.addTransition(new AtomTransition(loopEntry, 1));
		loopEntry.addTransition(new EpsilonTransition(starBlk));
		loopEntry.addTransition(new EpsilonTransition(loopEnd));
		starBlk.addTransition(new EpsilonTransition(predGate));
		predGate.addTransition(new PrecedencePredicateTransition(opState, 2));
		opState.addTransition(new AtomTransition(starEnd, 2));
		starBlk.addTransition(new EpsilonTransition(hiPredGate));
		hiPredGate.addTransition(new PrecedencePredicateTransition(hiOp, 65));
		hiOp.addTransition(new AtomTransition(starEnd, 3));
		starEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		loopEnd.addTransition(new EpsilonTransition(pe0));

		StarLoopEntryState nonGreedy = new StarLoopEntryState();
		nonGreedy.ruleIndex = 0;
		nonGreedy.nonGreedy = true;
		nonGreedy.precedenceRuleDecision = true;
		precAtn.addState(nonGreedy);

		precAtn.defineDecisionState(loopEntry);
		precAtn.defineDecisionState(starBlk);
		precAtn.defineDecisionState(nonGreedy);
		precAtn.ruleToStartState = new RuleStartState[] { pr0 };
		precAtn.ruleToStopState = new RuleStopState[] { pe0 };
		precAtn.clearDFA();

		ATNStaticSummary precSummary = StaticLL1Analyzer.buildSummary(precAtn);
		assertNotNull(precSummary);

		// Exercise PrecedenceLL1Analyzer malformed/defensive guards directly (L222, L394, L523, L556, L563, L585, L589, L614, L630, L738, L852)
		ATN malPrec = new ATN(ATNType.PARSER, 4);
		RuleStartState mr0 = new RuleStartState(); mr0.isPrecedenceRule = true; mr0.ruleIndex = 0;
		StarLoopEntryState mLoop = new StarLoopEntryState(); mLoop.precedenceRuleDecision = true; mLoop.ruleIndex = 0;
		StarBlockStartState mBlk = new StarBlockStartState(); mBlk.ruleIndex = 0;
		BasicState mGate = new BasicState(); mGate.ruleIndex = 0;
		BasicState mOp = new BasicState(); mOp.ruleIndex = 0;
		BlockEndState mStarEnd = new BlockEndState(); mStarEnd.ruleIndex = 0;
		StarLoopbackState mBack = new StarLoopbackState(); mBack.ruleIndex = 0;
		LoopEndState mLoopEnd = new LoopEndState(); mLoopEnd.ruleIndex = 0;
		RuleStopState me0 = new RuleStopState(); me0.ruleIndex = 0;
		BasicState mStopFollow = new BasicState(); mStopFollow.ruleIndex = 0;
		BasicState mDetached = new BasicState(); mDetached.stateNumber = 999; // OOB stateNumber -> L556/L589/L852!
		for (ATNState st : new ATNState[] { mr0, mLoop, mBlk, mGate, mOp, mStarEnd, mBack, mLoopEnd, me0, mStopFollow }) {
			malPrec.addState(st);
		}
		malPrec.addState(null); // null entry at index 10 -> L563/L630!
		mr0.stopState = me0; mLoop.loopBackState = mBack; mLoopEnd.loopBackState = mBack;
		mBlk.endState = mStarEnd; mStarEnd.startState = mBlk;
		mr0.addTransition(new AtomTransition(mLoop, 1));
		mLoop.addTransition(new EpsilonTransition(mBlk));
		mLoop.addTransition(new EpsilonTransition(mLoopEnd));
		mBlk.addTransition(new EpsilonTransition(mGate));
		PrecedencePredicateTransition nullPpt = new PrecedencePredicateTransition(mOp, 2);
		nullPpt.target = null; // null target on PrecedencePredicateTransition -> L394, L738!
		mGate.addTransition(nullPpt);
		mGate.addTransition(new PrecedencePredicateTransition(mOp, 3));
		mOp.addTransition(new AtomTransition(mStarEnd, 2));
		mStarEnd.addTransition(new EpsilonTransition(mBack));
		mBack.addTransition(new EpsilonTransition(mLoop));
		mLoopEnd.addTransition(new EpsilonTransition(me0));

		// Stop transitions hitting computeExternalFollow & isDirectSelfLoopback guards:
		EpsilonTransition stopNull = new EpsilonTransition(mStopFollow); stopNull.target = null; // L551, L614!
		EpsilonTransition stopOob = new EpsilonTransition(mDetached); // L556, L852!
		EpsilonTransition stopMid = new EpsilonTransition(mStopFollow);
		EpsilonTransition midNull = new EpsilonTransition(mLoop); midNull.target = null; // L585!
		mStopFollow.addTransition(midNull);
		me0.addTransition(stopNull);
		me0.addTransition(stopOob);
		me0.addTransition(stopMid);

		// Second malformed StarLoopEntryState with null enterTarget -> L222!
		StarLoopEntryState nullEnterLoop = new StarLoopEntryState();
		nullEnterLoop.precedenceRuleDecision = true;
		nullEnterLoop.ruleIndex = 0;
		malPrec.addState(nullEnterLoop);
		EpsilonTransition nullEnter = new EpsilonTransition(mBlk); nullEnter.target = null;
		nullEnterLoop.addTransition(nullEnter);
		nullEnterLoop.addTransition(new EpsilonTransition(mLoopEnd));

		malPrec.defineDecisionState(mLoop);
		malPrec.defineDecisionState(mBlk);
		malPrec.defineDecisionState(nullEnterLoop);
		malPrec.ruleToStartState = new RuleStartState[] { mr0 };
		malPrec.ruleToStopState = new RuleStopState[] { me0 };
		malPrec.clearDFA();

		ATNStaticSummary malSum = StaticLL1Analyzer.buildSummary(malPrec);
		assertNotNull(malSum);

		BasicState toOob = new BasicState(); toOob.ruleIndex = 0;
		malPrec.addState(toOob);
		toOob.addTransition(new EpsilonTransition(mDetached));
		me0.addTransition(new EpsilonTransition(toOob));
		assertNotNull(StaticLL1Analyzer.buildSummary(malPrec));
	}
}
