/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.msll.ConflictDeathTrace;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 branch-focused coverage tests for {@link DFAStateEdgeSupport},
 * {@link DFA}, {@link DFAState}, {@link ArrayEdgeMap}, {@link HashEdgeMap},
 * {@link SingletonEdgeMap}, {@link DfaStatsCollector}, {@link DfaStats},
 * {@link DFASerializer}, {@link ConflictDeathTrace}, and cross-package
 * {@link LexerATNSimulator} hook inspection.
 */
public class TestCovIter2RuntimeDfaEdgeAndMsll {

	/** Different-package subclass of LexerATNSimulator to cover LexerATNSimulator L148 (samePkg == false). */
	private static final class CrossPackageLexerSim extends LexerATNSimulator {
		CrossPackageLexerSim(ATN atn) {
			super(atn);
		}
	}

	private static ATN buildLexerMatchA() {
		ATN atn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0;
		atn.addState(ts); atn.addState(r0); atn.addState(e0);
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(e0, 'a'));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", ts);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildParserAorB() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0; dec.endState = bend; bend.startState = dec;
		atn.addState(r0); atn.addState(dec); atn.addState(bend); atn.addState(e0);
		r0.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new AtomTransition(bend, 1));
		dec.addTransition(new AtomTransition(bend, 2));
		bend.addTransition(new EpsilonTransition(e0));
		atn.defineDecisionState(dec);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testDfaStateEdgeSupportDfaAndSerializerBranches() throws Exception {
		ATN lexAtn = buildLexerMatchA();
		CrossPackageLexerSim crossSim = new CrossPackageLexerSim(lexAtn);
		assertEquals(1, crossSim.match(CharStreams.fromString("a"), 0));

		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(lexAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState st1 = new DFAState(lexDfa, cfgA.clone(true));
		st1.stateNumber = 1;
		DFAState st2 = new DFAState(lexDfa, cfgA.clone(true));
		st2.stateNumber = 2;

		st1.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), false);
		assertNotNull(st1.getAsciiSelfLoopSnapshot());
		st1.setTarget('a', st2);
		assertSame(st2, st1.getTarget('a'));
		st1.initStaticAsciiSelfLoop(0L, 1L << ('b' - 64), false);
		st1.setLexerAsciiTarget('b', st2);
		assertSame(st2, st1.getTarget('b'));
		assertTrue(st1.setLexerAsciiTarget(200, st2));

		DFAState termAccept = new DFAState(lexDfa, cfgA.clone(true));
		termAccept.setAcceptState(new AcceptStateInfo(1));
		termAccept.setLexerAsciiTarget('a', ATNSimulator.ERROR);
		termAccept.setLexerAsciiTarget('b', null);
		assertSame(ATNSimulator.ERROR, termAccept.getTarget('a'));

		ATN pAtn = buildParserAorB();
		DFA pDfa = pAtn.decisionToDFA[0];
		DFAState pSt = new DFAState(pDfa, new ATNConfigSet().clone(true));
		pSt.setContextSensitive(pAtn);
		pSt.setContextSymbol(1);
		pSt.setContextSymbol(1);
		pSt.setContextSymbol(200);
		assertTrue(pSt.isContextSymbol(1));
		assertTrue(pSt.isContextSymbol(200));

		HashEdgeMap<DFAState> nonDirectMap = new HashEdgeMap<DFAState>(0, 200000);
		nonDirectMap = (HashEdgeMap<DFAState>) nonDirectMap.put(100000, st1);
		assertFalse(nonDirectMap.isDirectIndex());
		Field edgesF = DFAState.class.getDeclaredField("edges");
		edgesF.setAccessible(true);
		edgesF.set(st2, nonDirectMap);
		assertSame(st1, st2.getTarget(100000));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(pSt, pSt.getAsciiSelfLoopSnapshot(), 1, pSt));

		long[] out = new long[8];
		int pp = FlatLexerTable.packPageParams(0, 8, 0, 0);
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((lexDfa.scanFlatBytePage(new byte[4], (2L << 32) | (-1 & 0xFFFFFFFFL), out, crossSim, pp) >>> 16) & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((lexDfa.scanFlatBytePage(new byte[4], (-1L << 32), out, crossSim, pp) >>> 16) & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((lexDfa.scanFlatBytePage(new byte[4], (10L << 32), out, crossSim, pp) >>> 16) & 0xFFFFL));
		lexDfa.s0.set(null);
		assertEquals(-1L, lexDfa.scanFlatStringPage("a", out, 0, crossSim, pp));
		assertEquals(-1L, lexDfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, crossSim, pp));

		Field fsF = DFA.class.getDeclaredField("flatState");
		fsF.setAccessible(true);
		FlatLexerState fs = (FlatLexerState) fsF.get(lexDfa);
		Method actProbeM = FlatLexerState.class.getDeclaredMethod("activateProbing");
		actProbeM.setAccessible(true);
		actProbeM.invoke(fs);
		lexDfa.onLexerAsciiEdgeAdded();
		lexDfa.s0.set(st1);
		assertFalse(lexDfa.ensureFlatLexerReady(1));
		assertEquals(-1, lexDfa.scanFlatStringBatch("a", 1, out, 8, new int[8]));

		DFA pDfa2 = new DFA(pAtn.decisionToState.get(0), 0);
		DFAState locS0 = new DFAState(pDfa2, new ATNConfigSet().clone(true));
		locS0.setTarget(1, locS0);
		pDfa2.s0.set(locS0);
		assertFalse(pDfa2.isEmpty());
		pDfa2.s0.set(null);
		pDfa2.s0full.set(locS0);
		assertFalse(pDfa2.isEmpty());

		DFA serDfa = new DFA(pAtn.decisionToState.get(0), 0);
		DFAState serS0 = new DFAState(serDfa, new ATNConfigSet().clone(true));
		serS0.stateNumber = 0;
		DFAState maxNumSt = new DFAState(serDfa, new ATNConfigSet().clone(true));
		maxNumSt.stateNumber = Integer.MAX_VALUE;
		serS0.setTarget(1, maxNumSt);
		serS0.setContextSensitive(pAtn);
		serS0.setContextSymbol(2);
		serS0.setTarget(2, ATNSimulator.ERROR);
		serDfa.s0.set(serS0);
		serDfa.states.put(serS0, serS0);
		DFASerializer ser = new DFASerializer(serDfa,
			new VocabularyImpl(new String[] { null, "'A'", "'B'" }, new String[] { null, "A", "B" }),
			new String[0], pAtn);
		String serOut = ser.toString();
		assertNotNull(serOut);
		assertTrue(serOut.contains("->"));

		DecisionDfaStats d1 = new DecisionDfaStats(5, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 100L);
		DecisionDfaStats d2 = new DecisionDfaStats(2, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 100L);
		DfaStats stats = new DfaStats(2, 2, 20, 0, 0, 0, 0, 0, 0, 0, 0, 200L, 0L, 0L, new DecisionDfaStats[] { d1, d2 });
		assertEquals(2, stats.topDecisionsByStates(2).get(0).getDecision());
		assertEquals(2, stats.topDecisionsByBytes(2).get(0).getDecision());

		ATN statLex = buildLexerMatchA();
		DFA statDfa = statLex.modeToDFA[0];
		DFAState nullCfgSt = new DFAState(statDfa, new ATNConfigSet());
		nullCfgSt.stateNumber = 3;
		nullCfgSt.setLexerAsciiTarget('a', nullCfgSt);
		statDfa.states.put(nullCfgSt, nullCfgSt);
		Field cfgsF = DFAState.class.getDeclaredField("configs");
		cfgsF.setAccessible(true);
		cfgsF.set(nullCfgSt, null);
		DfaStats collected = DfaStatsCollector.collect(statLex.modeToDFA, true, new String[0], 0, 0L, 0L);
		assertNotNull(collected);
		assertTrue(collected.getTotalDfaStates() >= 1);
	}

	@Test
	public void testEdgeMapsAndConflictDeathTraceBranches() {
		// 1. SingletonEdgeMap L34 (key > maxIndex & key < minIndex) -> 100% L / 100% B!
		SingletonEdgeMap<String> oobHi = new SingletonEdgeMap<String>(0, 10, 99, "v");
		assertTrue(oobHi.isEmpty());
		SingletonEdgeMap<String> oobLo = new SingletonEdgeMap<String>(5, 10, 1, "v");
		assertTrue(oobLo.isEmpty());

		// 2. ArrayEdgeMap L41, L61, L77, L83, L170, L172
		try {
			new ArrayEdgeMap<String>(-10, Integer.MAX_VALUE);
			org.junit.Assert.fail("Expected IllegalArgumentException for overflowing range");
		}
		catch (IllegalArgumentException expected) {
		}
		ArrayEdgeMap<String> aem = new ArrayEdgeMap<String>(0, 5);
		aem = aem.put(1, "v1");
		aem = aem.put(1, "v1b");
		aem = aem.put(2, null);
		assertEquals("v1b", aem.get(1));
		ArrayEdgeMap<String> narrow = new ArrayEdgeMap<String>(2, 4);
		narrow = narrow.put(2, "a").put(3, "b");
		assertEquals("a", narrow.get(2));
		assertSame(narrow, narrow.put(99, "oob"));
		assertSame(narrow, narrow.put(-1, "oob"));

		// 3. HashEdgeMap L438, L439, L441, L547
		EdgeMap<String> hm = new HashEdgeMap<String>(0, 100);
		hm = hm.put(0, "a");
		hm = hm.put(1, "b");
		hm = hm.put(2, "c");
		hm = hm.put(3, "d");
		hm = hm.put(4, "e");
		hm = hm.put(5, "f");
		hm = hm.put(50, "g");
		assertEquals("g", hm.get(50));
		hm = hm.remove(50);
		assertNull(hm.get(50));

		// 4. ConflictDeathTrace L89 (offendingToken == null -> "<none>") -> 100% L / 100% B!
		ConflictDeathTrace traceNullTok = new ConflictDeathTrace(0, 1, 2, 0, 1, null, "mismatch");
		assertTrue(traceNullTok.toString().contains("<none>"));
		ConflictDeathTrace traceWithTok = new ConflictDeathTrace(0, 1, 2, 0, 1, new CommonToken(1, "foo"), "mismatch");
		assertTrue(traceWithTok.toString().contains("foo"));
	}
}
