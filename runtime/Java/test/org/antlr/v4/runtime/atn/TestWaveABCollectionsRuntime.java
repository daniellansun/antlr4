/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted coverage tests for Wave A+B runtime ATN optimizations:
 * SWAR token bitset materialization, {@link ATNConfig#contains},
 * {@link ATNDeserializationOptimizer#identifyTailCalls}, {@link ATNSerializer}
 * unified {@code SetIndexTable}, {@link ShadowFullDFA.ExpandScratch} pooling,
 * and {@link ConflictDetector} early exit.
 */
public class TestWaveABCollectionsRuntime {

	@Test
	public void testMaterializeTokenIntervalSetSwarRunsCrossWordAndEof() {
		// wordStride <= 0 -> EMPTY_SET
		assertSame(IntervalSet.EMPTY_SET, ATNCacheSupport.materializeTokenIntervalSet(new long[1], 0, 0, 0));

		// Empty bits -> EMPTY_SET
		assertSame(IntervalSet.EMPTY_SET, ATNCacheSupport.materializeTokenIntervalSet(new long[2], 0, 2, 127));

		// Only epsilon bit 0 set -> masked out -> EMPTY_SET
		assertSame(IntervalSet.EMPTY_SET, ATNCacheSupport.materializeTokenIntervalSet(new long[] { 1L }, 0, 1, 63));

		// eofWord == 0 (maxTokenType <= 62): EOF + contiguous run + isolated bit + bit 63
		long w0 = (1L << 0) // epsilon (must be ignored)
			| (1L << 1) | (1L << 2) | (1L << 3) // [1..3]
			| (1L << 10) // [10..10]
			| (1L << 62); // eofBit = 62 -> Token.EOF
		IntervalSet s0 = ATNCacheSupport.materializeTokenIntervalSet(new long[] { w0 }, 0, 1, 62);
		assertTrue(s0.isReadonly());
		assertEquals(Arrays.asList(Interval.of(Token.EOF, Token.EOF), Interval.of(1, 3), Interval.of(10, 10)),
			s0.getIntervals());

		// Cross-word carry spanning full word -1L across words 0, 1, 2 (bit 63 -> bit 64 -> bit 128) + EOF in word 2
		long[] cross = new long[] {
			-1L, // bits 1..63 (bit 0 masked out)
			-1L, // bits 64..127 -> coalesces with 1..63 into 1..127
			(1L << 0) | (1L << 1) | (1L << 10) | (1L << 63) // 128..129 coalesces into 1..129, 138, and eofBit=191
		};
		IntervalSet sCross = ATNCacheSupport.materializeTokenIntervalSet(cross, 0, 3, 191);
		assertEquals(Arrays.asList(Interval.of(Token.EOF, Token.EOF), Interval.of(1, 129), Interval.of(138, 138)),
			sCross.getIntervals());

		// No eofBit (< 0) and non-zero base offset
		long[] offsetBits = new long[] { 0L, (1L << 63), (1L << 0) | (1L << 1) };
		IntervalSet sOff = ATNCacheSupport.materializeTokenIntervalSet(offsetBits, 1, 2, -1);
		assertEquals(Arrays.asList(Interval.of(63, 65)), sOff.getIntervals());
	}

	@Test
	public void testAtnConfigContainsSingleBranchMultiBranchAndStackGrowth() {
		BasicState s = new BasicState();
		s.stateNumber = 1;

		PredictionContext emptyFull = PredictionContext.EMPTY_FULL;
		PredictionContext emptyLocal = PredictionContext.EMPTY_LOCAL;
		PredictionContext c1 = emptyLocal.getChild(10);
		PredictionContext c2 = c1.getChild(20);
		PredictionContext c3 = c2.getChild(30);

		ATNConfig cfgSingle = ATNConfig.create(s, 1, c3);
		assertTrue(cfgSingle.contains(cfgSingle));
		assertTrue(cfgSingle.contains(ATNConfig.create(s, 1, c3)));
		assertFalse(cfgSingle.contains(ATNConfig.create(s, 1, emptyFull))); // local vs full empty mismatch
		assertFalse(cfgSingle.contains(ATNConfig.create(s, 1, c1.getChild(99).getChild(30)))); // returnState mismatch
		assertFalse(cfgSingle.contains(ATNConfig.create(s, 1, c2))); // depth mismatch

		// Empty context single-branch: empty contains empty; non-empty does not equal empty
		ATNConfig cfgEmpty = ATNConfig.create(s, 1, emptyFull);
		assertTrue(cfgEmpty.contains(ATNConfig.create(s, 1, emptyFull)));
		assertFalse(cfgEmpty.contains(cfgSingle));
		assertFalse(cfgSingle.contains(cfgEmpty));

		// Multi-branch ArrayPredictionContext forcing DFS stack (including growth past 16 pairs)
		PredictionContext deepA = emptyFull;
		PredictionContext deepB = emptyFull;
		for (int i = 1; i <= 20; i++) {
			deepA = deepA.getChild(i);
			deepB = deepB.getChild(100 + i);
		}
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext wide = PredictionContext.join(deepA, deepB, cache);
		for (int k = 0; k < 10; k++) {
			PredictionContext branch = emptyFull.getChild(200 + k).getChild(300 + k);
			wide = PredictionContext.join(wide, branch, cache);
		}
		ATNConfig wideCfg = ATNConfig.create(s, 1, wide);
		assertTrue(wideCfg.contains(ATNConfig.create(s, 1, deepA)));
		assertTrue(wideCfg.contains(ATNConfig.create(s, 1, deepB)));
		assertTrue(wideCfg.contains(ATNConfig.create(s, 1, emptyFull.getChild(205).getChild(305))));
		assertFalse(wideCfg.contains(ATNConfig.create(s, 1, emptyFull.getChild(999))));
		assertFalse(wideCfg.contains(ATNConfig.create(s, 1, emptyFull.getChild(205).getChild(999))));
		// Nested multi-branch inside second level
		PredictionContext subJoin = PredictionContext.join(
			emptyFull.getChild(50), emptyFull.getChild(51), cache);
		PredictionContext superJoin = PredictionContext.join(
			subJoin.getChild(70), emptyFull.getChild(60).getChild(70), cache);
		assertTrue(ATNConfig.create(s, 1, superJoin).contains(ATNConfig.create(s, 1, emptyFull.getChild(51).getChild(70))));
		assertFalse(ATNConfig.create(s, 1, superJoin).contains(ATNConfig.create(s, 1, emptyFull.getChild(52).getChild(70))));
	}

	@Test
	public void testAtnSerializerSetIndexTableRehashBmpSmpAndDeserializationTailCalls() {
		// Build a valid ATN with 40 distinct BMP + SMP sets (forcing SetIndexTable rehash 32 -> 64 -> 128)
		// plus duplicate and empty sets, then deserialize with full verifyATN()
		ATN atn = new ATN(ATNType.PARSER, 200);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		start.stopState = stop;
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		atn.addState(start);
		atn.addState(stop);
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };

		ATNState prev = start;
		for (int i = 0; i < 40; i++) {
			BasicState next = new BasicState();
			next.ruleIndex = 0;
			atn.addState(next);
			IntervalSet set = (i < 25)
				? IntervalSet.of(i + 1, i + 2) // BMP
				: IntervalSet.of(0x10000 + i, 0x10005 + i); // SMP
			prev.addTransition(i % 2 == 0 ? new SetTransition(next, set) : new NotSetTransition(next, set));
			prev = next;
		}
		// Duplicate BMP set + empty set (SMP bucket) chained linearly to stop
		BasicState dup1 = new BasicState(); dup1.ruleIndex = 0; atn.addState(dup1);
		BasicState dup2 = new BasicState(); dup2.ruleIndex = 0; atn.addState(dup2);
		prev.addTransition(new SetTransition(dup1, IntervalSet.of(1, 2)));
		dup1.addTransition(new SetTransition(dup2, new IntervalSet()));
		dup2.addTransition(new EpsilonTransition(stop));

		IntegerList serialized = ATNSerializer.getSerialized(atn, Arrays.asList("r0"));
		char[] chars = ATNSerializer.getSerializedAsChars(atn, Arrays.asList("r0"));
		ATN restored = new ATNDeserializer().deserialize(chars);
		assertEquals(atn.states.size(), restored.states.size());
		assertTrue(serialized.size() > 0);

		// Verify identifyTailCalls directly across 1-hop, multi-hop epsilon cycle, non-tail, and detached 1-hop
		ATN tcAtn = new ATN(ATNType.PARSER, 10);
		RuleStartState tcStart = new RuleStartState(); tcStart.ruleIndex = 0;
		RuleStopState tcStop = new RuleStopState(); tcStop.ruleIndex = 0;
		tcStart.stopState = tcStop;
		tcAtn.addState(tcStart);
		tcAtn.addState(tcStop);
		tcAtn.ruleToStartState = new RuleStartState[] { tcStart };
		tcAtn.ruleToStopState = new RuleStopState[] { tcStop };
		BasicState eps1 = new BasicState(); eps1.ruleIndex = 0; tcAtn.addState(eps1);
		BasicState eps2 = new BasicState(); eps2.ruleIndex = 0; tcAtn.addState(eps2);
		BasicState eps3 = new BasicState(); eps3.ruleIndex = 0; tcAtn.addState(eps3);
		BasicState dead = new BasicState(); dead.ruleIndex = 0; tcAtn.addState(dead);
		BasicState c1 = new BasicState(); c1.ruleIndex = 0; tcAtn.addState(c1);
		BasicState c2 = new BasicState(); c2.ruleIndex = 0; tcAtn.addState(c2);
		BasicState c3 = new BasicState(); c3.ruleIndex = 0; tcAtn.addState(c3);
		BasicState c4 = new BasicState(); c4.ruleIndex = 0; tcAtn.addState(c4);
		eps1.addTransition(new EpsilonTransition(eps2));
		eps2.addTransition(new EpsilonTransition(eps1)); // cycle -> visited stamp hit
		eps2.addTransition(new EpsilonTransition(eps3));
		eps3.addTransition(new EpsilonTransition(tcStop));
		dead.addTransition(new AtomTransition(tcStop, 1));
		BasicState detached = new BasicState(); detached.stateNumber = -1;
		detached.addTransition(new EpsilonTransition(tcStop));

		RuleTransition rt1 = new RuleTransition(tcStart, 0, 0, tcStop);
		RuleTransition rt2 = new RuleTransition(tcStart, 0, 0, eps1);
		RuleTransition rt3 = new RuleTransition(tcStart, 0, 0, dead);
		RuleTransition rt4 = new RuleTransition(tcStart, 0, 0, detached);
		c1.addTransition(rt1);
		c2.addTransition(rt2);
		c3.addTransition(rt3);
		c4.addTransition(rt4);
		ATNDeserializationOptimizer.identifyTailCalls(tcAtn);
		assertTrue(rt1.tailCall);
		assertTrue(rt2.tailCall);
		assertFalse(rt3.tailCall);
		assertTrue(rt4.tailCall);

		// Multi-hop DFS into negative stateNumber must fail fast instead of looping infinitely
		ATN badAtn = new ATN(ATNType.PARSER, 10);
		BasicState badCaller = new BasicState(); badAtn.addState(badCaller);
		BasicState negA = new BasicState(); negA.stateNumber = -1;
		BasicState negB = new BasicState(); negB.stateNumber = -2;
		negA.addTransition(new EpsilonTransition(negB));
		negB.addTransition(new EpsilonTransition(negA));
		badCaller.addTransition(new RuleTransition(tcStart, 0, 0, negA));
		try {
			ATNDeserializationOptimizer.identifyTailCalls(badAtn);
			fail("Expected IllegalArgumentException for negative stateNumber in tail-call DFS");
		}
		catch (IllegalArgumentException expected) {
		}
	}

	@Test
	public void testShadowFullDfaExpandScratchPoolAndOversizedTrim() throws Exception {
		ATN atn = new ATN(ATNType.PARSER, 5);
		BasicBlockStartState ds = new BasicBlockStartState();
		ds.stateNumber = 0;
		ds.decision = 0;
		atn.addState(ds);
		atn.decisionToState.add(ds);
		DFA dfa = new DFA(ds, 0);
		atn.decisionToDFA = new DFA[] { dfa };
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(atn, dfa);
		assertNotNull(shadow);

		ParserATNSimulator sim = new ParserATNSimulator(atn);
		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();

		ShadowFullDFA.ExpandScratch s1 = new ShadowFullDFA.ExpandScratch();
		s1.bind(sim, shadow, new PredictionContextCache(), ParserRuleContext.emptyContext());
		s1.contextConfigs = new ATNConfigSet();
		s1.unbind();
		ts.shadowExpand = s1;
		ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_SHADOW_EXPAND;
		ts.clearAndTrim();
		assertSame("Small ExpandScratch must be retained", s1, ts.shadowExpand);

		// Grow contextElements past MAX_POOLED_SCRATCH_CAPACITY, clear intra-loop (size -> 0),
		// and verify clearAndTrim() still trims contextElements backing array without pinning it.
		for (int i = 0; i <= ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY; i++) {
			s1.contextElements.add(i);
		}
		s1.contextElements.clear(); // simulates intra-loop stepAndLink clear() before unbind()
		s1.unbind();
		ts.dirtyMask |= ThreadScratchPool.ThreadScratch.DIRTY_SHADOW_EXPAND;
		ts.clearAndTrim();
		assertSame("Retained ExpandScratch must trim contextElements in place", s1, ts.shadowExpand);
		Field dataField = IntegerList.class.getDeclaredField("_data");
		dataField.setAccessible(true);
		int[] backing = (int[]) dataField.get(s1.contextElements);
		assertTrue("Oversized contextElements backing array must be trimmed, got " + backing.length,
			backing.length <= ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY);

		// Verify ATN lazy contextCache and decoupled shadowFullDfaLock
		assertNotNull(atn.getContextCache());
		Field f = ATN.class.getDeclaredField("shadowFullDfaLock");
		assertNotNull(f);
	}
}
