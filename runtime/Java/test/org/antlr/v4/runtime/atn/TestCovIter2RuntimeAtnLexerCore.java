/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 branch-focused coverage tests for {@link LexerATNSimulator},
 * {@link LexerPredEdgeTable}, {@link LexerStaticFastPathAnalyzer},
 * {@link LexerAcyclicRuleAnalyzer}, {@link LexerActionExecutor},
 * {@link LexerIndexedCustomAction}, and {@link LexerMoreAction}.
 */
public class TestCovIter2RuntimeAtnLexerCore {

	private static final class FastDfaOverrideSubSim extends LexerATNSimulator {
		FastDfaOverrideSubSim(ATN atn) {
			super(atn);
		}

		@Override
		protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() {
			return FastDfaOverrideSubSim.class;
		}
	}

	private static final class PredCustomActionLexer extends LexerInterpreter {
		boolean predValue = true;

		PredCustomActionLexer(ATN atn, CharStream input) {
			super("PredAct",
				new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" }),
				Collections.singletonList("A"),
				Arrays.asList("DEFAULT_TOKEN_CHANNEL", "HIDDEN"),
				Collections.singletonList("DEFAULT_MODE"),
				atn,
				input);
		}

		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return predValue;
		}

		@Override
		public void action(RuleContext localctx, int ruleIndex, int actionIndex) {
		}
	}

	@Test
	public void testLexerActionEqualityAndRetainedReachAndRecordAbort() throws Exception {
		LexerCustomAction rawAct = new LexerCustomAction(0, 0);
		LexerIndexedCustomAction indexed = new LexerIndexedCustomAction(3, rawAct);
		assertTrue(indexed.equals(indexed));
		assertFalse(indexed.equals("other"));
		assertTrue(LexerMoreAction.INSTANCE.equals(LexerMoreAction.INSTANCE));
		assertFalse(LexerMoreAction.INSTANCE.equals("other"));

		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		ATNConfigSet retained1 = sim.obtainRetainedReach(4);
		assertNotNull(retained1);
		sim.releaseRetainedReach();
		ATNConfigSet retained2 = sim.obtainRetainedReach(4);
		assertSame(retained1, retained2);
		sim.releaseRetainedReach();

		FastDfaOverrideSubSim fastSub = new FastDfaOverrideSubSim(lexAtn);
		assertEquals(1, fastSub.match(CharStreams.fromString("a"), 0));

		DFAState p = new DFAState(lexAtn.modeToDFA[0], new ATNConfigSet().clone(true));
		ATNConfigSet mutQ = new ATNConfigSet();
		mutQ.add(new ATNConfig(lexAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState dfaQ = sim.addDFAEdge(p, 'a', mutQ);
		assertNotNull(dfaQ);
		sim.mode = -1;
		sim.addDFAEdge(p, 'b', dfaQ);
		sim.mode = 99;
		sim.addDFAEdge(p, 'c', dfaQ);
		sim.mode = 0;

		ATN predActAtn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicState afterA = new BasicState(); afterA.ruleIndex = 0;
		BasicState afterPred = new BasicState(); afterPred.ruleIndex = 0;
		BasicState afterAct = new BasicState(); afterAct.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0;
		for (ATNState st : new ATNState[] { ts, r0, afterA, afterPred, afterAct, e0 }) {
			predActAtn.addState(st);
		}
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(afterA, 'a'));
		afterA.addTransition(new PredicateTransition(afterPred, 0, 0, false));
		afterPred.addTransition(new ActionTransition(afterAct, 0, 0, false));
		afterAct.addTransition(new AtomTransition(e0, 'b'));
		predActAtn.ruleToStartState = new RuleStartState[] { r0 };
		predActAtn.ruleToStopState = new RuleStopState[] { e0 };
		predActAtn.ruleToTokenType = new int[] { 1 };
		predActAtn.lexerActions = new LexerAction[] { new LexerCustomAction(0, 0) };
		predActAtn.defineMode("DEFAULT_MODE", ts);
		predActAtn.clearDFA();

		PredCustomActionLexer predLex = new PredCustomActionLexer(predActAtn, CharStreams.fromString("ab"));
		assertEquals(1, predLex.nextToken().getType());

		DFA dfa = lexAtn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet().clone(true));
		s0.stateNumber = 0;
		DFAState tA = new DFAState(dfa, new ATNConfigSet().clone(true));
		DFAState tB = new DFAState(dfa, new ATNConfigSet().clone(true));
		LexerPredEdgeTable tbl = new LexerPredEdgeTable(s0, 0);

		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, true }, 2, tA);
		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, tB);
		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { false, true }, 2, tA);
		tbl.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { false, false }, 2, tB);
		assertNotNull(tbl.getRoot(0, 'a'));

		tbl.putNonAscii(-1, 0x0100, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, tA);
		tbl.putNonAscii(0, 0x10000, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, tA);
		tbl.putNonAscii(0, 0x0100, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 0, tA);
		assertNull(tbl.getNonAsciiRoot(0, 0x0100));

		// LexerPredEdgeTable.PredTrace replay mismatch (L114-115) & resolveFastStartState recog==null / !optimize_tail_calls (L304)
		LexerPredEdgeTable.PredTrace pt = new LexerPredEdgeTable.PredTrace();
		pt.ensureBuffers();
		pt.captureActive = true;
		pt.recordAbort = false;
		LexerATNSimulator predRecSim = new LexerATNSimulator(predLex, predActAtn);
		assertTrue(pt.evaluateOrReplay(predRecSim, CharStreams.fromString("ab"), 0, 0, false));
		java.lang.reflect.Field replayLenF = LexerPredEdgeTable.PredTrace.class.getDeclaredField("replayLen");
		java.lang.reflect.Field stepF = LexerPredEdgeTable.PredTrace.class.getDeclaredField("step");
		replayLenF.setAccessible(true);
		stepF.setAccessible(true);
		replayLenF.setInt(pt, 1);
		stepF.setInt(pt, 0);
		assertTrue(pt.evaluateOrReplay(predRecSim, CharStreams.fromString("ab"), 0, 99, false));
		assertTrue(pt.recordAbort);
		assertNull(LexerPredEdgeTable.resolveFastStartState(sim, CharStreams.fromString("a"), 0)); // recog == null -> L304
		predRecSim.optimize_tail_calls = false;
		assertNull(LexerPredEdgeTable.resolveFastStartState(predRecSim, CharStreams.fromString("a"), 0)); // !optimize_tail_calls -> L304
	}

	@Test
	public void testDeterministicConcurrentLexerStartStateRaces() throws Exception {
		final ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		final DFA dfa = lexAtn.modeToDFA[0];
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];

		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					LexerATNSimulator localSim = new LexerATNSimulator(lexAtn);
					PredCustomActionLexer localRecog = new PredCustomActionLexer(lexAtn, CharStreams.fromString("a"));
					LexerATNSimulator recogSim = new LexerATNSimulator(localRecog, lexAtn);
					try {
						for (int round = 0; round < 60; round++) {
							if (idx == 0) {
								dfa.s0.set(null);
								lexAtn.lexerAcyclicRules = null;
							}
							barrier.await();
							assertEquals(1, localSim.match(CharStreams.fromString("a"), 0));
							barrier.await();
							if (idx == 0) {
								dfa.s0.set(null);
							}
							barrier.await();
							DFAState resolved = LexerPredEdgeTable.resolveFastStartState(
								recogSim, CharStreams.fromString("a"), 0);
							assertNotNull(resolved);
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
				throw new AssertionError("Concurrent lexer race thread failed", errs[ti]);
			}
		}
	}

	@Test
	public void testLexerStaticFastPathAndAcyclicAnalyzerBranches() throws Exception {
		ATN eofChAtn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicState sA = new BasicState(); sA.ruleIndex = 0;
		BasicState sAct = new BasicState(); sAct.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0;
		for (ATNState st : new ATNState[] { ts, r0, sA, sAct, e0 }) {
			eofChAtn.addState(st);
		}
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(sA, ' '));
		sA.addTransition(new ActionTransition(sAct, 0, 0, false));
		sAct.addTransition(new EpsilonTransition(e0));
		eofChAtn.ruleToStartState = new RuleStartState[] { r0 };
		eofChAtn.ruleToStopState = new RuleStopState[] { e0 };
		eofChAtn.ruleToTokenType = new int[] { Token.EOF };
		eofChAtn.lexerActions = new LexerAction[] { new LexerChannelAction(1) };
		eofChAtn.defineMode("DEFAULT_MODE", ts);
		eofChAtn.clearDFA();

		LexerATNSimulator eofSim = new LexerATNSimulator(eofChAtn);
		assertEquals(Token.EOF, eofSim.match(CharStreams.fromString(" "), 0));

		ATN skipHidAtn = new ATN(ATNType.LEXER, 127);
		TokensStartState shTs = new TokensStartState(); shTs.ruleIndex = -1;
		RuleStartState shR0 = new RuleStartState(); shR0.ruleIndex = 0;
		BasicState shS0 = new BasicState(); shS0.ruleIndex = 0;
		RuleStopState shE0 = new RuleStopState(); shE0.ruleIndex = 0;
		shR0.stopState = shE0;
		RuleStartState shR1 = new RuleStartState(); shR1.ruleIndex = 1;
		BasicState shS1 = new BasicState(); shS1.ruleIndex = 1;
		RuleStopState shE1 = new RuleStopState(); shE1.ruleIndex = 1;
		shR1.stopState = shE1;
		for (ATNState st : new ATNState[] { shTs, shR0, shS0, shE0, shR1, shS1, shE1 }) {
			skipHidAtn.addState(st);
		}
		shTs.addTransition(new EpsilonTransition(shR0));
		shR0.addTransition(new AtomTransition(shS0, ' '));
		shS0.addTransition(new ActionTransition(shE0, 0, 0, false));
		shTs.addTransition(new EpsilonTransition(shR1));
		shR1.addTransition(new AtomTransition(shS1, '\t'));
		shS1.addTransition(new ActionTransition(shE1, 1, 1, false));
		skipHidAtn.ruleToStartState = new RuleStartState[] { shR0, shR1 };
		skipHidAtn.ruleToStopState = new RuleStopState[] { shE0, shE1 };
		skipHidAtn.ruleToTokenType = new int[] { 1, 2 };
		skipHidAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(1) };
		skipHidAtn.defineMode("DEFAULT_MODE", shTs);
		skipHidAtn.clearDFA();

		LexerATNSimulator shSim = new LexerATNSimulator(skipHidAtn);
		assertEquals(1, shSim.match(CharStreams.fromString(" "), 0));
		DFA shDfa = skipHidAtn.modeToDFA[0];
		DFAState shS0Dfa = shDfa.s0.get();
		assertNotNull(shS0Dfa);
		Method fastSkipHidM = LexerStaticFastPathAnalyzer.class.getDeclaredMethod(
			"computeStaticFastSkipAndHidden", LexerATNSimulator.class, DFA.class, DFAState.class, long[].class);
		fastSkipHidM.setAccessible(true);
		fastSkipHidM.invoke(null, shSim, shDfa, shS0Dfa, null);

		// ModeStartSummary matches() false branches (epoch, startState, configs) & applyTo() branches (L86, L93, L99)
		Class<?> sumCls = Class.forName("org.antlr.v4.runtime.atn.LexerStaticFastPathAnalyzer$ModeStartSummary");
		Constructor<?> sumCtor = sumCls.getDeclaredConstructor(
			int.class, ATNState.class, ATNConfigSet.class, boolean.class, long[].class, boolean.class, long[].class);
		sumCtor.setAccessible(true);
		Method matchesM = sumCls.getDeclaredMethod("matches", int.class, ATNState.class, ATNConfigSet.class);
		matchesM.setAccessible(true);
		Method applyToM = sumCls.getDeclaredMethod("applyTo", DFA.class, DFAState.class);
		applyToM.setAccessible(true);

		ATNConfigSet cfgOther = new ATNConfigSet();
		cfgOther.add(new ATNConfig(shR0, 1, PredictionContext.EMPTY_LOCAL));
		Object sumObj = sumCtor.newInstance(
			skipHidAtn.structuralEpoch(), shDfa.atnStartState, shS0Dfa.configs,
			false, null, false, new long[] { 0L, 0L, 1L << '\t', -1L, 0L });
		assertFalse((Boolean) matchesM.invoke(sumObj, skipHidAtn.structuralEpoch() + 1, shDfa.atnStartState, shS0Dfa.configs));
		assertFalse((Boolean) matchesM.invoke(sumObj, skipHidAtn.structuralEpoch(), shR0, shS0Dfa.configs));
		assertFalse((Boolean) matchesM.invoke(sumObj, skipHidAtn.structuralEpoch(), shDfa.atnStartState, cfgOther));
		assertTrue((Boolean) matchesM.invoke(sumObj, skipHidAtn.structuralEpoch(), shDfa.atnStartState, shS0Dfa.configs));
		// applyTo with startAcyclic=false, startSelfLo|Hi==0, startSelfSealed=false, fastHiddenPublishLo!=0 && fastHiddenChannel<0 (L93, L99!)
		applyToM.invoke(sumObj, shDfa, new DFAState(shDfa, shS0Dfa.configs));

		// buildEpsilonTarget with !optimize_tail_calls & !optimizedTailCall (L925)
		Method epsM = LexerStaticFastPathAnalyzer.class.getDeclaredMethod(
			"buildEpsilonTarget", LexerATNSimulator.class, ATNConfig.class, Transition.class);
		epsM.setAccessible(true);
		PredictionContext nonEmpty = PredictionContext.EMPTY_LOCAL.getChild(1);
		ATNConfig neCfg = new ATNConfig(shR0, 1, nonEmpty);
		RuleTransition nonOptRt = new RuleTransition(shR0, 0, 0, shE0);
		nonOptRt.optimizedTailCall = false;
		assertNotNull(epsM.invoke(null, shSim, neCfg, nonOptRt)); // optimizedTailCall == false
		shSim.optimize_tail_calls = false;
		nonOptRt.optimizedTailCall = true;
		assertNotNull(epsM.invoke(null, shSim, neCfg, nonOptRt)); // optimize_tail_calls == false
		shSim.optimize_tail_calls = true;

		// 2. LexerAcyclicRuleAnalyzer L90, L115, L124, L152, L225 (target.stateNumber < 0 & states[tn] != target)
		ATN badTargetLex = new ATN(ATNType.LEXER, 127);
		BasicState b0 = new BasicState();
		BasicState b1 = new BasicState();
		BasicState negTarget = new BasicState(); negTarget.stateNumber = -1;
		BasicState impostor = new BasicState(); impostor.stateNumber = 0; // states[0] == b0 != impostor!
		badTargetLex.addState(b0);
		badTargetLex.addState(b1);
		b0.addTransition(new EpsilonTransition(negTarget)); // target.stateNumber < 0 -> L225!
		b1.addTransition(new EpsilonTransition(impostor));  // states[0] != impostor -> L225!
		badTargetLex.statesSnapshot = new ATNState[1]; // length != nStates -> L152!
		boolean[] acycRes = LexerAcyclicRuleAnalyzer.getAcyclicLexerStates(badTargetLex);
		assertNotNull(acycRes);
		assertFalse(acycRes[0]);
		assertFalse(acycRes[1]);

		// hasPureAcyclicAlt with high alt pure acyclic & non-acyclic first config (L90, L115, L124)
		boolean[] acycFlags = new boolean[] { true, false };
		ATNConfigSet highOnly = new ATNConfigSet();
		highOnly.add(new ATNConfig(b1, 70, PredictionContext.EMPTY_LOCAL)); // high alt non-acyclic -> L115!
		highOnly.add(new ATNConfig(b0, 71, PredictionContext.EMPTY_LOCAL)); // high alt pure acyclic -> returns true!
		highOnly.add(new ATNConfig(b0, 71, PredictionContext.EMPTY_LOCAL));
		assertTrue(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(highOnly, highOnly.size(), acycFlags));
		// alt <= 0 only non-acyclic -> returns false
		ATNConfigSet zeroNonAcyc = new ATNConfigSet();
		zeroNonAcyc.add(new ATNConfig(b1, 0, PredictionContext.EMPTY_LOCAL));
		assertFalse(LexerAcyclicRuleAnalyzer.hasPureAcyclicAlt(zeroNonAcyc, zeroNonAcyc.size(), acycFlags));
	}
}
