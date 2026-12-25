/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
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
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 branch-exhaustive coverage tests for {@link DFAStateEdgeSupport},
 * {@link DFA}, {@link DFAState}, {@link DfaStats}, {@link DFASerializer},
 * {@link ArrayEdgeMap}, {@link HashEdgeMap}, and {@link DfaStatsCollector}.
 */
public class TestCovIter3RuntimeDfaEdgesAndMsll {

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
	public void testDFAStateEdgeSupport100PercentLinesAndDfaStats100Percent() throws Exception {
		// 1. DFAStateEdgeSupport L324-325 (100% L!) & L545-546 (deterministic! closes #210 variance!)
		ATN lexAtn = buildLexerMatchA();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet cfg = new ATNConfigSet();
		cfg.add(ATNConfig.create(lexAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState st = new DFAState(lexDfa, cfg.clone(true));
		st.stateNumber = 1;
		st.setTarget('a', st); // sets asciiEdges['a'] = st AND consistent asciiSelfSnapshot!
		// Direct package-private call hits L324 true -> L325 return false!
		assertFalse(DFAStateEdgeSupport.setAsciiTargetLocked(st, 'a', st, DFAState.EMPTY_ASCII_EDGES));

		// L545-546: setContextTarget twice with the same non-null target -> deterministic L546 early return!
		ATN pAtn = buildParserAorB();
		DFA pDfa = pAtn.decisionToDFA[0];
		DFAState pSt = new DFAState(pDfa, new ATNConfigSet().clone(true));
		DFAState ctxTgt = new DFAState(pDfa, new ATNConfigSet().clone(true));
		pSt.setContextSensitive(pAtn);
		pSt.setContextTarget(1, ctxTgt);
		pSt.setContextTarget(1, ctxTgt); // cur.get(1) == ctxTgt -> hits L545-546!
		assertSame(ctxTgt, pSt.getContextTarget(1));

		// DFAStateEdgeSupport L171 & L464: crSelfLoop / lfSelfLoop / staticLo / staticHi combinations
		DFAState stCr = new DFAState(lexDfa, cfg.clone(true));
		stCr.setTarget('\r', stCr); // crSelfLoop == true, lo==0, hi==0!
		assertTrue(stCr.getAsciiSelfLoopSnapshot().crSelfLoop);
		DFAState stLf = new DFAState(lexDfa, cfg.clone(true));
		stLf.setTarget('\n', stLf); // lfSelfLoop == true, lo==0, hi==0!
		assertTrue(stLf.getAsciiSelfLoopSnapshot().lfSelfLoop);
		stLf.setTarget('\n', stCr); // clears lfSelfLoop -> newLo==0, newHi==0, !newLfSelfLoop (L171!)
		assertFalse(stLf.getAsciiSelfLoopSnapshot().lfSelfLoop);

		// DFAStateEdgeSupport L302: HashEdgeMap with isDirectIndex() == true (compact dfaBacked growth with small keys 0..2)!
		DFAState stDir = new DFAState(lexDfa, cfg.clone(true));
		HashEdgeMap<DFAState> dirMap = new HashEdgeMap<DFAState>(0, 60, 2, true);
		dirMap = (HashEdgeMap<DFAState>) dirMap.put(0, st).put(1, st).put(2, st);
		assertTrue(dirMap.isDirectIndex());
		Field edgesF = DFAState.class.getDeclaredField("edges");
		edgesF.setAccessible(true);
		edgesF.set(stDir, dirMap);
		assertSame(st, stDir.getTarget(2));

		// DFAState L471 (concurrent setContextSensitive locked double-check!)
		final DFAState raceCtxSt = new DFAState(pDfa, new ATNConfigSet().clone(true));
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Field csbF = DFAState.class.getDeclaredField("contextSymbolBits");
		csbF.setAccessible(true);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 50; r++) {
							if (idx == 0) {
								csbF.set(raceCtxSt, null);
							}
							barrier.await();
							raceCtxSt.setContextSensitive(pAtn);
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			pool[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			pool[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("setContextSensitive race failed", errs[ti]);
			}
		}

		// DFAState L894 (parser state minIndex != 0 & maxIndex <= 0xFFFF on setLexerAsciiTarget) & L903 (ACCEPT_TERMINAL)
		assertTrue(pSt.setLexerAsciiTarget(1, ctxTgt)); // minIndex != 0 -> L894!
		DFAState termSt = new DFAState(lexDfa, cfg.clone(true));
		termSt.setAcceptState(new AcceptStateInfo(1));
		termSt.setLexerAsciiTarget('a', st);  // first non-ERROR target invalidates terminalAcceptTransition
		termSt.setLexerAsciiTarget('b', st);  // !terminalAcceptTransition -> L903!
		assertSame(st, termSt.getTarget('b'));

		// 2. DfaStats L52 (equal states, DIFFERENT bytes -> cmp != 0 -> 100.00% L / 100.00% B!)
		DecisionDfaStats sA = new DecisionDfaStats(5, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 100L);
		DecisionDfaStats sB = new DecisionDfaStats(2, "r", false, false, 10, 0, 0, 0, 0, 0, 0, 500L);
		DfaStats stats = new DfaStats(2, 2, 20, 0, 0, 0, 0, 0, 0, 0, 0, 600L, 0L, 0L, new DecisionDfaStats[] { sA, sB });
		assertEquals(2, stats.topDecisionsByStates(2).get(0).getDecision()); // cmp != 0 on bytes tie-breaker (L52 2/2!)

		// 3. DFA L379 (scanFlatBytePage stale buildEpoch & wrong startState) & L855/L878 (empty local & full s0)
		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		DFAState ds0 = lexDfa.s0.get();
		Field fsF = DFA.class.getDeclaredField("flatState");
		fsF.setAccessible(true);
		FlatLexerState fs = (FlatLexerState) fsF.get(lexDfa);
		FlatLexerTable built = fs.buildAndPublish(lexDfa, ds0);
		assertNotNull(built);
		long[] out = new long[8];
		int pp = FlatLexerTable.packPageParams(0, 8, 0, 0);
		// Wrong startState: replace s0 with st != built.startState -> L379 tbl.startState != ds0!
		lexDfa.s0.set(st);
		assertEquals(-1L, lexDfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, sim, pp));
		// Stale buildEpoch: bump clearEpoch while keeping flatLexer & s0 matching -> L379 tbl.buildEpoch != clearEpoch!
		lexDfa.s0.set(ds0);
		Field epochF = DFA.class.getDeclaredField("clearEpoch");
		epochF.setAccessible(true);
		epochF.setInt(lexDfa, built.buildEpoch + 1);
		assertEquals(-1L, lexDfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, sim, pp));

		// DFA L855 & L878: precedence DFA isEmpty() & isContextSensitive() with null, empty, and non-empty s0/s0full!
		org.antlr.v4.runtime.atn.StarLoopEntryState sle = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		sle.precedenceRuleDecision = true;
		sle.atn = pAtn;
		DFA precDfa = new DFA(sle, 0);
		assertTrue(precDfa.isEmpty());
		assertFalse(precDfa.isContextSensitive());
		DFAState origLoc = precDfa.s0.get();
		DFAState origFull = precDfa.s0full.get();
		precDfa.s0.set(null);
		precDfa.s0full.set(null);
		assertTrue(precDfa.isEmpty());          // local == null && full == null -> L855!
		assertFalse(precDfa.isContextSensitive()); // full == null -> L878!
		precDfa.s0.set(origLoc);
		precDfa.s0full.set(origFull);
		precDfa.setPrecedenceStartState(0, true, st);
		assertFalse(precDfa.isEmpty());         // local empty && !full empty -> L855!
		assertTrue(precDfa.isContextSensitive()); // !full.isEdgesEmpty() -> L878!
	}

	@Test
	public void testDFASerializerArrayEdgeMapAndHashEdgeMapRemainingBranches() throws Exception {
		// 1. DFASerializer L131 (ruleNames == null & ruleIndex < 0) & L93 (null target)
		ATN pAtn = buildParserAorB();
		DFA pDfa = new DFA(pAtn.decisionToState.get(0), 0);
		DFAState s0 = new DFAState(pDfa, new ATNConfigSet().clone(true));
		s0.stateNumber = 0;
		s0.setTarget(1, s0);
		pDfa.s0.set(s0);
		pDfa.states.put(s0, s0);
		DFASerializer serNullRules = new DFASerializer(pDfa,
			new VocabularyImpl(new String[] { null, "'A'", "'B'" }, new String[] { null, "A", "B" }),
			null, pAtn); // ruleNames == null -> L131!
		assertNotNull(serNullRules.toString());

		// 2. ArrayEdgeMap L170 & L172: put(1, null) removing existing key AND put(2, null) on absent key!
		ArrayEdgeMap<String> aem = new ArrayEdgeMap<String>(0, 5);
		aem = aem.put(1, "v1");
		assertEquals(1, aem.size());
		aem = aem.put(1, null); // existing != null && value == null -> L172 true!
		assertEquals(0, aem.size());
		aem = aem.put(2, null); // existing == null && value == null -> L170 false, L172 false!
		assertEquals(0, aem.size());

		// 3. HashEdgeMap L223, L233, L438, L439, L441, L547 (use DFAState values for dfaBacked=true!):
		EdgeMap<DFAState> compactHm = new HashEdgeMap<DFAState>(0, 60, 4, true);
		compactHm = compactHm.put(1, s0).put(2, s0).put(3, s0).put(10, s0);
		assertSame(s0, compactHm.get(10));
		EdgeMap<DFAState> tinyHm = new HashEdgeMap<DFAState>(0, 20, 4, true);
		tinyHm = tinyHm.put(1, s0).put(2, s0).put(3, s0).put(4, s0).put(5, s0);
		assertSame(s0, tinyHm.get(5));
		EdgeMap<DFAState> negHm = new HashEdgeMap<DFAState>(-5, 40, 2, true);
		negHm = negHm.put(-2, s0).put(0, s0).put(-1, s0).put(35, s0);
		assertSame(s0, negHm.get(-2));
		assertSame(s0, negHm.get(35));
		EdgeMap<DFAState> wideHm = new HashEdgeMap<DFAState>(0, 200000, 4, true);
		wideHm = wideHm.put(1, s0).put(2, s0).put(3, s0).put(4, s0).put(5, s0);
		assertSame(s0, wideHm.get(5));
	}
}
