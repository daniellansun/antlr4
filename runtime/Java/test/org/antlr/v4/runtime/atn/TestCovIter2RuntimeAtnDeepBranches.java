/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.Collections;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 deep branch coverage tests for {@link PrecedenceLL1Analyzer},
 * {@link ATNConfigSet}, {@link ATNDeserializer}, {@link ATNSerializer},
 * {@link ParserATNSimulator}, {@link ReachComputation}, and
 * {@link ShadowFullDFA}.
 */
public class TestCovIter2RuntimeAtnDeepBranches {

	/** Custom ATNConfigSet with constant key to force collision/unmerged paths cleanly. */
	private static final class CollidingKeyConfigSet extends ATNConfigSet {
		CollidingKeyConfigSet() {
			super();
		}

		CollidingKeyConfigSet(ATNConfigSet set, boolean readonly) {
			super(set, readonly);
		}

		@Override
		protected long getKey(ATNConfig e) {
			return 1L;
		}
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(ATNTestHelpers.createTokens(types)));
		cts.LA(1);
		return cts;
	}

	@Test
	public void testPrecedenceLL1AnalyzerDirectTransitionsAndATNConfigSetUnmerged() throws Exception {
		// 1. PrecedenceLL1Analyzer L387, L393-394 (100% L!), L398, L402, L483, L491, L505, L531, L634:
		//    Direct non-epsilon AtomTransition + direct PrecedencePredicateTransitions on ds itself!
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.isPrecedenceRule = true; r0.ruleIndex = 0;
		BasicBlockStartState directPrecDec = new BasicBlockStartState(); directPrecDec.ruleIndex = 0;
		BasicState pptNegTarget = new BasicState(); pptNegTarget.ruleIndex = 0;
		BasicState pptConflictTarget = new BasicState(); pptConflictTarget.ruleIndex = 0;
		BasicState pptUniqueTarget = new BasicState(); pptUniqueTarget.ruleIndex = 0;
		BlockEndState bend = new BlockEndState(); bend.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0; directPrecDec.endState = bend; bend.startState = directPrecDec;

		for (ATNState st : new ATNState[] { r0, directPrecDec, pptNegTarget, pptConflictTarget, pptUniqueTarget, bend, e0 }) {
			atn.addState(st);
		}
		r0.addTransition(new EpsilonTransition(directPrecDec));
		// Alt 1 (a=0): direct AtomTransition on token 1 (conflicts with Alt 4 -> stampDecidedAcrossRows false -> L387!)
		// Note: separate epsilon/non-epsilon not checked when adding to directPrecDec after? Avoid stderr by using
		// direct transitions on separate pure-prec decisions!
		BasicBlockStartState directAtomDec = new BasicBlockStartState(); directAtomDec.ruleIndex = 0;
		BasicState atomEnd = new BasicState(); atomEnd.ruleIndex = 0;
		atn.addState(directAtomDec); atn.addState(atomEnd);
		directAtomDec.addTransition(new AtomTransition(bend, 1)); // direct non-epsilon alt 1!
		directAtomDec.addTransition(new AtomTransition(bend, 1)); // conflicts on token 1 -> L387 false!

		// Decision 0 (directPrecDec): all epsilon/PrecedencePredicateTransitions (zero stderr!)
		PrecedencePredicateTransition nullPpt = new PrecedencePredicateTransition(bend, 2);
		nullPpt.target = null; // direct ppt.target == null -> hits L393-394 (100% L!!)!
		directPrecDec.addTransition(nullPpt);
		directPrecDec.addTransition(new PrecedencePredicateTransition(pptNegTarget, -1)); // activeRows = Math.max(0, 0) == 0 -> L398 false!
		pptNegTarget.addTransition(new AtomTransition(bend, 3));
		directPrecDec.addTransition(new PrecedencePredicateTransition(pptConflictTarget, 2)); // conflicts on token 2 -> L402 false!
		pptConflictTarget.addTransition(new AtomTransition(bend, 2));
		directPrecDec.addTransition(new PrecedencePredicateTransition(pptUniqueTarget, 2)); // also token 2 -> conflicts with alt 3!
		pptUniqueTarget.addTransition(new AtomTransition(bend, 2));
		directPrecDec.addTransition(new PrecedencePredicateTransition(atomEnd, 3)); // unique token 4 -> seeds!
		atomEnd.addTransition(new AtomTransition(bend, 4));
		bend.addTransition(new EpsilonTransition(e0));

		atn.defineDecisionState(directPrecDec);
		atn.defineDecisionState(directAtomDec);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();

		ATNStaticSummary sum = StaticLL1Analyzer.buildSummary(atn);
		assertNotNull(sum);
		// Also call buildPurePrecedenceBlockTable on a decision combining AtomTransition + PrecedencePredicate via reflection
		// (using walkEnterOverCheckNullOrTail with followOnStop == null -> L634 false!)
		java.lang.reflect.Constructor<?> slCtor = StaticLL1Analyzer.class.getDeclaredConstructor(ATNState[].class, int.class);
		slCtor.setAccessible(true);
		StaticLL1Analyzer sl = (StaticLL1Analyzer) slCtor.newInstance((Object) atn.states.toArray(new ATNState[0]), 4);
		long[][] z = new long[1][1];
		boolean[] nb = new boolean[1];
		PrecedenceLL1Analyzer pla = new PrecedenceLL1Analyzer(sl, z, nb, z, nb, z, z, nb, nb);
		Method walkEnterM = PrecedenceLL1Analyzer.class.getDeclaredMethod("walkEnterOverCheckNullOrTail", ATNState.class, int.class, long[].class);
		walkEnterM.setAccessible(true);
		assertTrue((Boolean) walkEnterM.invoke(pla, e0, 0, null)); // followOnStop == null -> L634 false!

		// 2. ATNConfigSet L992-993 (100.00% L!!), L200, L595, L757, L898, L1195, L1197, L1206, L1207, L1244!
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = pAtn.states.get(0);
		ATNState s1 = pAtn.states.get(1);
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);

		// L200: writable clone of empty read-only ATNConfigSet (n == 0!)
		ATNConfigSet emptyCopy = new ATNConfigSet().clone(true).clone(false);
		assertTrue(emptyCopy.isEmpty());

		// L757: add(ATNConfig, null) on plain base ATNConfigSet with distinct contexts -> PredictionContext.join (contextCache == null!)
		ATNConfigSet plainNoCache = new ATNConfigSet();
		plainNoCache.add(new ATNConfig(s0, 1, c1), null);
		plainNoCache.add(new ATNConfig(s0, 1, c2), null);
		assertEquals(1, plainNoCache.size());

		// L595: distinct non-equal SemanticContext on same (state, alt) -> equalsNonIdentical returns false
		ATNConfigSet diffSem = new ATNConfigSet();
		diffSem.add(ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 0, false)));
		diffSem.add(ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 1, false)));
		assertEquals(2, diffSem.size());

		// L992-993, L1195, L1197, L1206, L1207: CollidingKeyConfigSet with distinct SemanticContexts spills into unmerged!
		CollidingKeyConfigSet colSet = new CollidingKeyConfigSet();
		ATNConfig cfgA = ATNConfig.create(s0, 1, c1, new SemanticContext.Predicate(0, 0, false));
		ATNConfig cfgB = ATNConfig.create(s1, 2, c1, new SemanticContext.Predicate(0, 1, false));
		ATNConfig cfgC = ATNConfig.create(s0, 2, c2, new SemanticContext.Predicate(0, 2, false));
		colSet.add(cfgA);
		colSet.add(cfgB);
		colSet.add(cfgC);
		assertTrue(colSet.hasUnmerged());
		assertTrue(colSet.contains(cfgB));
		assertTrue(colSet.contains(cfgC));
		assertFalse(colSet.contains(new ATNConfig(s1, 9, c2)));
		colSet.remove(0);
		assertEquals(2, colSet.size());
		ATNConfigSet rwCol = colSet.clone(true).clone(false);
		assertEquals(2, rwCol.size());
	}

	@Test
	public void testATNDeserializerAndParserATNSimulatorDeepBranches() throws Exception {
		ATN dupCallAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		BasicBlockStartState r0Dec = new BasicBlockStartState(); r0Dec.ruleIndex = 0;
		BasicState c1 = new BasicState(); c1.ruleIndex = 0;
		BasicState c2 = new BasicState(); c2.ruleIndex = 0;
		BlockEndState r0End = new BlockEndState(); r0End.ruleIndex = 0;
		BasicState sharedFollow = new BasicState(); sharedFollow.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0; r0Dec.endState = r0End; r0End.startState = r0Dec;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState e1 = new RuleStopState(); e1.ruleIndex = 1;
		r1.stopState = e1;
		for (ATNState st : new ATNState[] { r0, r0Dec, c1, c2, r0End, sharedFollow, e0, r1, e1 }) {
			dupCallAtn.addState(st);
		}
		r0.addTransition(new EpsilonTransition(r0Dec));
		r0Dec.addTransition(new EpsilonTransition(c1));
		r0Dec.addTransition(new EpsilonTransition(c2));
		c1.addTransition(new RuleTransition(r1, 1, 0, sharedFollow));
		c2.addTransition(new RuleTransition(r1, 1, 0, sharedFollow)); // duplicate (r1, sharedFollow) -> L457 false!
		sharedFollow.addTransition(new EpsilonTransition(r0End));
		r0End.addTransition(new EpsilonTransition(e0));
		r1.addTransition(new AtomTransition(e1, 1));
		dupCallAtn.defineDecisionState(r0Dec);
		dupCallAtn.ruleToStartState = new RuleStartState[] { r0, r1 };
		dupCallAtn.ruleToStopState = new RuleStopState[] { e0, e1 };

		char[] dupSer = ATNSerializer.getSerializedAsChars(dupCallAtn, Collections.<String>emptyList());
		ATNDeserializer deser = new ATNDeserializer();
		ATN deserDup = deser.deserialize(dupSer);
		assertNotNull(deserDup);

		// L499 (isPrecedenceRule && target != StarLoopEntryState): mark r0 precedence on simple ATN & round-trip!
		ATN nonLoopPrec = new ATN(ATNType.PARSER, 2);
		RuleStartState npr0 = new RuleStartState(); npr0.isPrecedenceRule = true; npr0.ruleIndex = 0;
		BasicState npMid = new BasicState(); npMid.ruleIndex = 0;
		RuleStopState npe0 = new RuleStopState(); npe0.ruleIndex = 0;
		npr0.stopState = npe0;
		nonLoopPrec.addState(npr0); nonLoopPrec.addState(npMid); nonLoopPrec.addState(npe0);
		npr0.addTransition(new EpsilonTransition(npMid));
		npMid.addTransition(new AtomTransition(npe0, 1));
		nonLoopPrec.ruleToStartState = new RuleStartState[] { npr0 };
		nonLoopPrec.ruleToStopState = new RuleStopState[] { npe0 };
		char[] nonLoopSer = ATNSerializer.getSerializedAsChars(nonLoopPrec, Collections.<String>emptyList());
		ATN deserNonLoop = deser.deserialize(nonLoopSer);
		assertNotNull(deserNonLoop);

		// L759 (StarLoopEntryState != 2 trans) & L763 (nonGreedy StarLoopEntryState) & L800 (BasicState >1 trans in verifyATN)
		ATN badLoop1 = new ATN(ATNType.PARSER, 2);
		StarLoopEntryState sle1 = new StarLoopEntryState(); sle1.ruleIndex = 0;
		BasicState tgt = new BasicState(); tgt.ruleIndex = 0;
		badLoop1.addState(sle1); badLoop1.addState(tgt);
		sle1.addTransition(new EpsilonTransition(tgt)); // only 1 transition -> L759 fails checkCondition!
		try {
			deser.verifyATN(badLoop1);
			fail("Expected IllegalStateException for StarLoopEntryState with 1 transition");
		}
		catch (IllegalStateException expected) {
		}

		sle1.addTransition(new EpsilonTransition(tgt));
		sle1.nonGreedy = true; // nonGreedy == true -> L763 fails checkCondition!
		try {
			deser.verifyATN(badLoop1);
			fail("Expected IllegalStateException for nonGreedy StarLoopEntryState");
		}
		catch (IllegalStateException expected) {
		}

		// L800: BasicState with 2 non-epsilon transitions fails verifyATN!
		ATN badMulti = new ATN(ATNType.PARSER, 2);
		BasicState m1 = new BasicState(); m1.ruleIndex = 0;
		BasicState m2 = new BasicState(); m2.ruleIndex = 0;
		badMulti.addState(m1); badMulti.addState(m2);
		m1.addTransition(new AtomTransition(m2, 1));
		m1.addTransition(new AtomTransition(m2, 2));
		try {
			deser.verifyATN(badMulti);
			fail("Expected IllegalStateException for BasicState with 2 transitions");
		}
		catch (IllegalStateException expected) {
		}

		// 2. ParserATNSimulator deep branches:
		//    L1186 (learnLl1 decision < 0, ll_1 < 0, ll_1 > maxTokenType),
		//    L1223/L1226 (execDFA accept state with predicates != null in SLL vs LL mode),
		//    L1397 (completeAccept input.index() != stopIndex),
		//    L1587 (execDFA context-sensitive state with remainingOuterContext == null),
		//    L1953 (repeatedEof with two transient states: unequal configs vs equal configs!),
		//    L2368 (concurrent computeStartState s0 CAS race!),
		//    L3076 (getReachableTarget with SetTransition matching & not matching)!
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator sim = new ParserATNSimulator(pAtn);

		// L1186 via recordLl1Alt / cacheLl1Alt reflection
		for (Method m : ParserATNSimulator.class.getDeclaredMethods()) {
			if (m.getName().contains("Ll1") && m.getParameterTypes().length == 3
				&& m.getParameterTypes()[0] == int.class && m.getParameterTypes()[1] == int.class && m.getParameterTypes()[2] == int.class) {
				m.setAccessible(true);
				m.invoke(sim, -1, 1, 1);
				m.invoke(sim, 0, -1, 1);
				m.invoke(sim, 0, 999, 1);
			}
		}

		// L3076: getReachableTarget with SetTransition matching & non-matching
		ATNConfig dummyCfg = new ATNConfig(pAtn.states.get(0), 1, PredictionContext.EMPTY_FULL);
		SetTransition stMatch = new SetTransition(pAtn.states.get(1), IntervalSet.of(1, 2));
		assertNotNull(sim.getReachableTarget(dummyCfg, stMatch, 1));
		assertNull(sim.getReachableTarget(dummyCfg, stMatch, 9));

		// L1953: repeatedEof with transient states (stateNumber < 0) having unequal configs vs equal configs!
		Method repEofM = ParserATNSimulator.class.getDeclaredMethod(
			"repeatedEof", java.util.ArrayList.class, java.util.ArrayList.class, DFAState.class, ParserRuleContext.class, boolean.class);
		repEofM.setAccessible(true);
		DFA dfa0 = pAtn.decisionToDFA[0];
		ATNConfigSet cA = new ATNConfigSet(); cA.add(new ATNConfig(pAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		ATNConfigSet cB = new ATNConfigSet(); cB.add(new ATNConfig(pAtn.states.get(1), 2, PredictionContext.EMPTY_FULL));
		DFAState trA = new DFAState(dfa0, cA.clone(true)); // stateNumber == -1
		DFAState trA2 = new DFAState(dfa0, cA.clone(true)); // distinct object, equal configs, stateNumber == -1
		DFAState trB = new DFAState(dfa0, cB.clone(true)); // unequal configs, stateNumber == -1
		java.util.ArrayList<DFAState> seenStates = new java.util.ArrayList<DFAState>();
		java.util.ArrayList<ParserRuleContext> seenCtxs = new java.util.ArrayList<ParserRuleContext>();
		assertFalse((Boolean) repEofM.invoke(null, seenStates, seenCtxs, trA, ParserRuleContext.EMPTY, false));
		assertFalse((Boolean) repEofM.invoke(null, seenStates, seenCtxs, trB, ParserRuleContext.EMPTY, false)); // unequal configs!
		assertTrue((Boolean) repEofM.invoke(null, seenStates, seenCtxs, trA2, ParserRuleContext.EMPTY, false)); // equal configs!

		// L1223/L1226 (execDFA on predicated accept state in SLL vs LL mode) & L1587 (execDFA ctx-sensitive with remainingOuterContext==null)
		Vocabulary vocab = new VocabularyImpl(new String[] { null, "'A'", "'B'" }, new String[] { null, "A", "B" });
		ParserInterpreter predParser = new ParserInterpreter("PredP", vocab, Collections.singletonList("s"), pAtn, streamOf(1)) {
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				return predIndex == 0;
			}
		};
		ParserATNSimulator predSim = predParser.getInterpreter();
		DFAState predS0 = new DFAState(dfa0, cA.clone(true));
		predS0.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		predS0.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.Predicate(0, 0, false), 1)
		};
		predSim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, predSim.execDFA(dfa0, streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, predS0, false, ParserRuleContext.EMPTY)));
		predSim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, predSim.execDFA(dfa0, streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, predS0, false, ParserRuleContext.EMPTY)));

		// L1587: execDFA on context-sensitive state with remainingOuterContext == null -> falls back to execATN
		DFAState ctxNullS0 = new DFAState(dfa0, cA.clone(true));
		ctxNullS0.setContextSensitive(pAtn);
		ctxNullS0.setContextSymbol(1);
		try {
			predSim.execDFA(dfa0, streamOf(1), 0, new SimulatorState(ParserRuleContext.EMPTY, ctxNullS0, true, null));
			fail("Expected NoViableAltException on unmatchable ctxNullS0");
		}
		catch (org.antlr.v4.runtime.NoViableAltException expected) {
		}

		// L2368: deterministic 4-thread race on computeStartState s0 CAS!
		final ATN raceAtn = ATNTestHelpers.buildParserAorB();
		final DFA raceDfa = raceAtn.decisionToDFA[0];
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] pool = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			pool[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					ParserATNSimulator localSim = new ParserATNSimulator(raceAtn);
					localSim.optimize_ll1 = false;
					try {
						for (int r = 0; r < 50; r++) {
							if (idx == 0) {
								raceDfa.clear();
							}
							barrier.await();
							assertEquals(1, localSim.adaptivePredict(streamOf(1), 0, ParserRuleContext.EMPTY));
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
				throw new AssertionError("computeStartState race failed", errs[ti]);
			}
		}
	}
}
