/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 coverage tests for {@link ATNConfig}, {@link ATNConfigSet},
 * {@link LexerATNSimulator}, {@link LexerPredEdgeTable}, {@link SemanticContext},
 * {@link ThreadScratchPool}, and {@link LexerActionExecutor}.
 */
public class TestCovIter1RuntimeAtnMiscCore {

	private static final class CustomHookLexerSim extends LexerATNSimulator {
		CustomHookLexerSim(ATN atn) {
			super(atn);
		}

		@Override
		protected void accept(CharStream input, LexerActionExecutor lexerActionExecutor,
							  int startIndex, int index, int line, int charPos) {
			super.accept(input, lexerActionExecutor, startIndex, index, line, charPos);
		}

		@SuppressWarnings("unused")
		private void privateHelper() {
		}

		@SuppressWarnings("unused")
		static void staticHelper() {
		}

		@SuppressWarnings("unused")
		final void finalHelper() {
		}
	}

	@Test
	public void testATNConfigContainsArrayAndToStringEdges() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = atn.states.get(0);
		PredictionContext eFull = PredictionContext.EMPTY_FULL;
		PredictionContext p1 = new SingletonPredictionContext(eFull, 1);
		PredictionContext p2 = new SingletonPredictionContext(eFull, 2);

		// 1. ATNConfig.contains with ArrayPredictionContext (rSize > 1 -> L364-395!)
		ArrayPredictionContext leftArr = new ArrayPredictionContext(
			new PredictionContext[] { p1, p2, eFull }, new int[] { 10, 20, 30 });
		ArrayPredictionContext rightSub = new ArrayPredictionContext(
			new PredictionContext[] { p1, p2 }, new int[] { 10, 20 });
		ArrayPredictionContext rightMissing = new ArrayPredictionContext(
			new PredictionContext[] { p1, p2 }, new int[] { 10, 99 });

		ATNConfig cfgLeft = new ATNConfig(s0, 1, leftArr);
		ATNConfig cfgRightSub = new ATNConfig(s0, 1, rightSub);
		ATNConfig cfgRightMiss = new ATNConfig(s0, 1, rightMissing);
		assertTrue(cfgLeft.contains(cfgRightSub));
		assertFalse(cfgLeft.contains(cfgRightMiss));

		// Wide ArrayPredictionContext (> 8 elements) to trigger stack resize (sp + 2 > stack.length -> L383-384!)
		int n = 20;
		PredictionContext[] lp = new PredictionContext[n];
		PredictionContext[] rp = new PredictionContext[n];
		int[] rs = new int[n];
		PredictionContext inner = new ArrayPredictionContext(
			new PredictionContext[] { p1, p2 }, new int[] { 100, 200 });
		for (int i = 0; i < n; i++) {
			rs[i] = i + 1;
			lp[i] = new ArrayPredictionContext(new PredictionContext[] { inner, eFull }, new int[] { 1, 2 });
			rp[i] = new ArrayPredictionContext(new PredictionContext[] { inner, eFull }, new int[] { 1, 2 });
		}
		ATNConfig wideLeft = new ATNConfig(s0, 1, new ArrayPredictionContext(lp, rs));
		ATNConfig wideRight = new ATNConfig(s0, 1, new ArrayPredictionContext(rp, rs));
		assertTrue(wideLeft.contains(wideRight));

		// 2. ATNConfig.equals on reachesIntoOuterContext & passedThroughNonGreedy (L435, L437)
		//    and toString with SemanticContext (L588) & equalsNonIdentical semantic contexts (L345)
		ATNConfig depthCfg = new ATNConfig(s0, 1, p1);
		depthCfg.setOuterContextDepth(1);
		ATNConfig zeroDepthCfg = new ATNConfig(s0, 1, p1);
		assertFalse(depthCfg.equals(zeroDepthCfg));
		BasicBlockStartState ngState = new BasicBlockStartState();
		ngState.nonGreedy = true;
		ngState.stateNumber = s0.stateNumber;
		ATNConfig ngBase = new ATNConfig(ngState, 1, p1);
		ATNConfig nonGreedy2 = ngBase.transform(ngState, true);
		assertTrue(nonGreedy2.hasPassedThroughNonGreedyDecision());
		assertFalse(ngBase.equals(nonGreedy2));

		SemanticContext predA = new SemanticContext.Predicate(0, 1, false);
		SemanticContext predA2 = new SemanticContext.Predicate(0, 1, false);
		ATNConfig semCfg1 = ATNConfig.create(s0, 1, p1, predA);
		ATNConfig semCfg2 = ATNConfig.create(s0, 1, p1, predA2);
		assertTrue(semCfg1.contains(semCfg2));
		assertTrue(semCfg1.toString().contains("{0:1}?"));
	}

	@Test
	public void testATNConfigSetUnmergedBoundsAndIteratorEdges() throws Exception {
		ATN atn = ATNTestHelpers.buildParserAorB();
		ATNState s0 = atn.states.get(0);
		ATNState s1 = atn.states.get(1);
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext c2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);

		ATNConfigSet set = new ATNConfigSet();
		set.add(new ATNConfig(s0, 1, c1));
		try {
			set.get(-1);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			set.get(5);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			set.remove(-1);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
		}
		try {
			set.remove(5);
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
		}

		Iterator<ATNConfig> it = set.iterator();
		assertNotNull(it.next());
		it.remove();
		try {
			it.remove();
			fail("Expected IllegalStateException on double remove");
		}
		catch (IllegalStateException expected) {
		}

		ATNConfigSet unmSet = new ATNConfigSet();
		ATNConfig ca = new ATNConfig(s0, 1, c1);
		ATNConfig cb = new ATNConfig(s0, 1, c2);
		unmSet.add(ca, null);
		unmSet.add(cb, null);

		ATNConfigSet outSet = new ATNConfigSet();
		outSet.setOutermostConfigSet(true);
		try {
			outSet.setOutermostConfigSet(false);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
		}

		Field unmergedF = ATNConfigSet.class.getDeclaredField("unmerged");
		unmergedF.setAccessible(true);
		ATNConfigSet dupSet = new ATNConfigSet();
		dupSet.add(ca);
		ArrayList<ATNConfig> unmList = new ArrayList<ATNConfig>();
		unmList.add(ca);
		unmList.add(cb);
		unmergedF.set(dupSet, unmList);
		assertTrue(dupSet.contains(cb));
		ATNConfigSet clonedWithUnm = dupSet.clone(false);
		assertEquals(2, ((ArrayList<?>) unmergedF.get(clonedWithUnm)).size());
		assertFalse(dupSet.contains(new ATNConfig(s1, 2, c1)));
		dupSet.clear();
		assertTrue(dupSet.isEmpty());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testLexerATNSimulatorSubclassesClosureBusyAndGetText() throws Exception {
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		CustomHookLexerSim customSim = new CustomHookLexerSim(lexAtn);
		assertEquals(1, customSim.match(CharStreams.fromString("a"), 0));

		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		org.antlr.v4.runtime.ANTLRInputStream legacyInput = new org.antlr.v4.runtime.ANTLRInputStream("aaa");
		assertEquals(1, sim.match(legacyInput, 0));
		assertEquals("a", sim.getText(legacyInput));

		ATN cyclicLex = ATNTestHelpers.buildLexerMatchA();
		RuleStartState lr0 = cyclicLex.ruleToStartState[0];
		ATNConfig cfg = new ATNConfig(lr0, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig cfg2 = new ATNConfig(cyclicLex.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL);
		LexerATNSimulator lexSim = new LexerATNSimulator(cyclicLex);

		Method reuseM = LexerATNSimulator.class.getDeclaredMethod("reuseClosure", ATNConfig.class, boolean.class);
		reuseM.setAccessible(true);
		assertFalse((Boolean) reuseM.invoke(lexSim, cfg, true));
		assertTrue((Boolean) reuseM.invoke(lexSim, cfg, true));
		assertFalse((Boolean) reuseM.invoke(lexSim, cfg, false));
		assertTrue((Boolean) reuseM.invoke(lexSim, cfg, false));
		assertFalse((Boolean) reuseM.invoke(lexSim, cfg2, false));
		lexSim.reset();

		lexSim.addDFAEdge(null, 'a', new DFAState(cyclicLex.modeToDFA[0], new ATNConfigSet()));
		Method addStateM = LexerATNSimulator.class.getDeclaredMethod("addDFAState", ATNConfigSet.class, boolean.class);
		addStateM.setAccessible(true);
		ATNConfigSet mutableQ = new ATNConfigSet();
		mutableQ.add(cfg);
		DFAState addedQ = (DFAState) addStateM.invoke(lexSim, mutableQ, false);
		assertFalse(addedQ.isStaticLexerStart());
		DFAState upgraded = (DFAState) addStateM.invoke(lexSim, mutableQ.clone(true), true);
		assertSame(addedQ, upgraded);
		assertTrue(upgraded.isStaticLexerStart());

		LexerCustomAction posDep1 = new LexerCustomAction(0, 0);
		LexerCustomAction posDep2 = new LexerCustomAction(0, 1);
		LexerActionExecutor twoPosDep = new LexerActionExecutor(new LexerAction[] { posDep1, posDep2 });
		LexerActionExecutor fixedTwo = twoPosDep.fixOffsetBeforeMatch(5);
		assertNotNull(fixedTwo);
		assertSame(fixedTwo, fixedTwo.fixOffsetBeforeMatch(5));
		LexerActionExecutor noPosDep = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		assertSame(noPosDep, noPosDep.fixOffsetBeforeMatch(5));
	}

	@Test
	public void testLexerPredEdgeTableSemanticContextAndThreadScratchPool() throws Exception {
		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		DFA dfa = lexAtn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		s0.stateNumber = 0;
		DFAState target1 = new DFAState(dfa, new ATNConfigSet());
		DFAState target2 = new DFAState(dfa, new ATNConfigSet());
		LexerPredEdgeTable table = new LexerPredEdgeTable(s0, 0);

		table.put(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, target1);
		assertNotNull(table.getRoot(0, 'a'));
		table.put(0, 'a', new int[] { 0, 0 }, new int[] { 0, 1 }, new boolean[] { true, false }, 2, target2);
		table.put(0, 'a', new int[] { 0 }, new int[] { 9 }, new boolean[] { true }, 1, target2);
		assertNotNull(table.getRoot(0, 'a'));
		table.putNonAscii(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, target1);
		assertNull(table.getNonAsciiRoot(0, 'a'));
		table.putNonAscii(0, 0x0100, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, target1);
		assertNotNull(table.getNonAsciiRoot(0, 0x0100));

		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate p1 = new SemanticContext.Predicate(0, 1, false);
		SemanticContext.Predicate p2 = new SemanticContext.Predicate(0, 2, false);
		SemanticContext.Predicate pCtx = new SemanticContext.Predicate(0, 0, true);
		assertFalse(SemanticContext.equalsNonIdentical(null, p0));
		assertFalse(p0.equals(pCtx));

		SemanticContext.PrecedencePredicate pr2 = new SemanticContext.PrecedencePredicate(2);
		SemanticContext.PrecedencePredicate pr5 = new SemanticContext.PrecedencePredicate(5);
		assertEquals(pr2, SemanticContext.and(pr2, pr5));
		assertEquals(pr2, SemanticContext.and(pr5, pr2));
		assertEquals(pr5, SemanticContext.or(pr2, pr5));
		assertEquals(pr5, SemanticContext.or(pr5, pr2));

		SemanticContext andShort = SemanticContext.and(p0, p1);
		SemanticContext andLong = SemanticContext.and(andShort, p2);
		SemanticContext orPrefix = SemanticContext.or(andLong, andShort);
		assertNotNull(orPrefix);

		Method cmpM = SemanticContext.class.getDeclaredMethod("compareCanonical", SemanticContext.class, SemanticContext.class);
		cmpM.setAccessible(true);
		assertEquals(0, ((Integer) cmpM.invoke(null, p0, p0)).intValue());

		// 3. ThreadScratchPool.ThreadScratch.clearAndTrim() with oversized shadowExpand (L410-411) & predMemoRoot != null (L397)
		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();
		ts.shadowExpand = new ShadowFullDFA.ExpandScratch();
		ATN pAtn = ATNTestHelpers.buildParserAorB();
		for (int i = 0; i < ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY + 20; i++) {
			ts.shadowExpand.reach.add(new ATNConfig(pAtn.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		}
		ts.predMemoRoot = new ParserATNSimulator.PurePredicateMemo();
		ts.dirtyMask = -1;
		ts.clearAndTrim();
		assertNull(ts.shadowExpand);
		assertNotNull(ts.predMemoRoot);
	}
}
