/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

import static org.antlr.v4.runtime.atn.TestEpsilonClosureAndLeftRecursion.newStubParser;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and regression tests for {@link FreshReturnTracker} and its
 * {@link FreshReturnTracker.StampedConfigTable}.
 */
public class TestFreshReturnTracker {

	@Test
	public void testFreshReturnTrackerAlgebraAndStampedConfigTable() {
		FreshReturnTracker wl = new FreshReturnTracker();
		BasicState dummyState = new BasicState(); dummyState.stateNumber = 1;

		// 1. EMPTY_FRESH and single push never report 2 fresh hits
		assertFalse(wl.hasTwoFresh(FreshReturnTracker.EMPTY_FRESH, 10));
		int p10 = wl.push(FreshReturnTracker.EMPTY_FRESH, 10);
		assertFalse(wl.hasTwoFresh(p10, 10));
		assertNull("Pure PUSH chain must never allocate memoStamp/workStack", wl.memoStamp);
		assertNull(wl.workStack);

		// 2. Pure PUSH chain with 2 occurrences of 77 short-circuits without DAG traversal
		int p77a = wl.push(p10, 77);
		int p77b = wl.push(p77a, 77);
		assertTrue(wl.hasTwoFresh(p77b, 77));
		assertFalse(wl.hasTwoFresh(p77b, 10));
		assertNull("Pure PUSH chain must not allocate memoStamp", wl.memoStamp);

		// 3. Union identities, structural PUSH dedup, immediate-child dedup, and pop algebra
		assertEquals(p10, wl.union(FreshReturnTracker.EMPTY_FRESH, p10));
		assertEquals(p10, wl.union(p10, FreshReturnTracker.EMPTY_FRESH));
		assertEquals(p10, wl.union(p10, p10));
		int p10Dup = wl.push(FreshReturnTracker.EMPTY_FRESH, 10);
		assertEquals("Structural PUSH equality collapses duplicate wave-0 pushes without UNION", p10, wl.union(p10, p10Dup));
		int u1 = wl.union(p10, p77a);
		assertEquals("Immediate-child dedup on left union operand", u1, wl.union(u1, p10));
		assertEquals("Immediate-child dedup on left union right-child", u1, wl.union(u1, p77a));
		assertEquals("Immediate-child dedup on right union operand", u1, wl.union(p10, u1));
		assertEquals("Immediate-child dedup on right union right-child", u1, wl.union(p77a, u1));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(FreshReturnTracker.EMPTY_FRESH, 10));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(p10, 10));
		assertEquals("Mismatched PUSH pop falls back safely to EMPTY_FRESH",
			FreshReturnTracker.EMPTY_FRESH, wl.pop(p10, 99));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(u1, 10));
		assertEquals(p10, wl.pop(u1, 77));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.pop(u1, 999));

		// 4. Genuine 2-hit UNION DAG exercises iterative post-order DP (both needed=2 and needed=1)
		int p10b = wl.push(p10, 10);
		int pOther = wl.push(FreshReturnTracker.EMPTY_FRESH, 55);
		int uTwo = wl.union(p10b, pOther);
		assertTrue(wl.hasTwoFresh(uTwo, 10));
		assertFalse(wl.hasTwoFresh(uTwo, 99));
		int uOneAbove = wl.push(wl.union(p10, pOther), 10);
		assertTrue(wl.hasTwoFresh(uOneAbove, 10));
		assertFalse(wl.hasTwoFresh(uOneAbove, 99));

		// 5. StampedConfigTable waveA/waveB record/get/merge/advance/GC-safe clearAndTrim
		ATNConfig c1 = ATNConfig.create(dummyState, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c2 = ATNConfig.create(dummyState, 2, PredictionContext.EMPTY_LOCAL);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c1, true));
		wl.recordNextWavePush(c1, p10, 99, true, true);
		wl.recordNextWavePush(c1, p10, 99, true, true); // identical tail handle no-op
		wl.recordNextWavePush(c1, p77a, 99, true, true); // merges via union
		assertTrue(wl.getCurrentWaveFresh(c1, true) > 0);
		wl.recordNextWavePush(c2, p77b, 99, true, false);
		assertEquals(p77b, wl.getCurrentWaveFresh(c2, false));
		wl.advanceWave(true);
		wl.advanceWave(true); // no-op when assigned == 0
		wl.advanceWave(false);
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c1, true));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, wl.getCurrentWaveFresh(c2, false));

		ATNConfig[] retainedKeysA = wl.waveA.keys;
		ATNConfig[] retainedKeysB = wl.waveB.keys;
		wl.clearAndTrim();
		assertSame(retainedKeysA, wl.waveA.keys);
		assertSame(retainedKeysB, wl.waveB.keys);
		for (int i = 0; i < retainedKeysA.length; i++) {
			assertNull("clearAndTrim must null waveA key[" + i + "]", retainedKeysA[i]);
		}
		for (int i = 0; i < retainedKeysB.length; i++) {
			assertNull("clearAndTrim must null waveB key[" + i + "]", retainedKeysB[i]);
		}

		// 6. Stamp wraparound (-1 -> 0 -> reset stamps[] and set stamp = 1) never returns stale values
		int missIdx = wl.waveA.indexOf(c1);
		assertTrue(missIdx < 0);
		wl.waveA.indexInsert(missIdx, c1, 42);
		assertEquals(42, wl.waveA.get(c1));
		int hitIdx = wl.waveA.indexOf(c1);
		assertTrue(hitIdx >= 0);
		assertEquals(42, wl.waveA.indexGet(hitIdx));
		wl.waveA.indexSet(hitIdx, 43);
		assertEquals(43, wl.waveA.get(c1));
		wl.waveA.stamp = -1;
		wl.waveA.advanceStamp();
		assertEquals(1, wl.waveA.stamp);
		assertEquals(FreshReturnTracker.StampedConfigTable.NOT_FOUND, wl.waveA.get(c1));

		// 7. Deep iterative arena (> 1024 nodes) and clearAndTrim() dropping oversized arena/stack/table arrays
		wl.reset();
		int chain = wl.push(FreshReturnTracker.EMPTY_FRESH, 100);
		int altBranch = wl.push(FreshReturnTracker.EMPTY_FRESH, 101);
		for (int i = 0; i < 650; i++) {
			int nextPush = wl.push(chain, 200 + i);
			chain = wl.union(nextPush, altBranch);
			wl.recordNextWavePush(ATNConfig.create(dummyState, i + 1, PredictionContext.EMPTY_LOCAL), chain, 0, true, true);
		}
		assertFalse("Iterative 1300-node UNION/PUSH DAG must not overflow stack", wl.hasTwoFresh(chain, 99999));
		wl.memoEpoch = -1;
		assertFalse(wl.hasTwoFresh(chain, 99998));
		assertEquals(1, wl.memoEpoch);
		assertTrue(wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		wl.clearAndTrim();
		assertNull("Oversized arena must be dropped on clearAndTrim()", wl.nodeRs);
		assertNull("Oversized workStack must be dropped on clearAndTrim()", wl.workStack);
		assertNull("Oversized waveA must be dropped on clearAndTrim()", wl.waveA.keys);
		assertFalse(wl.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
	}

	@Test
	public void testPopUnionMultiBranchResizeMemoValGrowthOverflowAndPushDedup() {
		// 1. popUnion merging >= 2 distinct non-empty matching branches right at the 32 -> 64 arena resize boundary
		FreshReturnTracker t = new FreshReturnTracker();
		int pA = t.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int pB = t.push(FreshReturnTracker.EMPTY_FRESH, 20);
		int b1 = t.push(pA, 50);
		int b2 = t.push(pB, 50);
		int merged = t.union(b1, b2);
		while (t.nodeCount < FreshReturnTracker.INITIAL_NODE_CAP) {
			t.push(FreshReturnTracker.EMPTY_FRESH, 1000 + t.nodeCount);
		}
		assertEquals(32, t.nodeRs.length);
		int popped = t.pop(merged, 50);
		assertEquals("popUnion merging 2 non-empty branches must grow arena cleanly from 32 to 48",
			48, t.nodeRs.length);
		assertTrue("Popped UNION must preserve branch pA (10)", t.hasTwoFresh(t.push(popped, 10), 10));
		assertTrue("Popped UNION must preserve branch pB (20)", t.hasTwoFresh(t.push(popped, 20), 20));
		assertFalse("Popped UNION must not invent absent returnState 30", t.hasTwoFresh(t.push(popped, 30), 30));

		// 2. memoVal != null && memoVal.length < minLen growth sequence
		FreshReturnTracker mv = new FreshReturnTracker();
		int mvU = mv.union(mv.push(FreshReturnTracker.EMPTY_FRESH, 1), mv.push(FreshReturnTracker.EMPTY_FRESH, 2));
		assertFalse(mv.hasTwoFresh(mvU, 99));
		assertEquals(32, mv.memoStamp.length);
		assertEquals(32, mv.memoVal.length);
		for (int i = 0; i < 16; i++) {
			mvU = mv.union(mvU, mv.push(FreshReturnTracker.EMPTY_FRESH, 100 + i));
		}
		assertEquals(48, mv.nodeRs.length);
		mv.pop(mvU, 1);
		assertEquals(48, mv.memoStamp.length);
		assertEquals(32, mv.memoVal.length);
		assertFalse("hasTwoFreshDag must resize stale memoVal to match memoStamp", mv.hasTwoFresh(mvU, 99));
		assertEquals(48, mv.memoVal.length);

		// 3. ensureStack initial needed > 32 & overflow OOM + nextArenaCapacity OOM
		FreshReturnTracker freshStack = new FreshReturnTracker();
		int[] big = freshStack.ensureStack(50);
		assertEquals("Initial ensureStack(50) must allocate >= 50 (64), never undersized 32", 64, big.length);
		try {
			freshStack.ensureStack(-1);
			fail("Expected OutOfMemoryError for negative needed");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("work stack"));
		}
		try {
			freshStack.ensureStack(OpenTableBase.MAX_CAPACITY + 1);
			fail("Expected OutOfMemoryError for needed > MAX_CAPACITY");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("work stack"));
		}
		assertEquals(48, FreshReturnTracker.nextArenaCapacity(32));
		assertEquals(2, FreshReturnTracker.nextArenaCapacity(1));
		assertEquals(FreshReturnTracker.MAX_ARRAY_SIZE, FreshReturnTracker.nextArenaCapacity(1_600_000_000));
		try {
			FreshReturnTracker.nextArenaCapacity(FreshReturnTracker.MAX_ARRAY_SIZE);
			fail("Expected OutOfMemoryError on arena capacity overflow");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}

		// 4. clearAndTrim drops oversized workStack (> 1024) while retaining small nodeRs (<= 1024)
		FreshReturnTracker wsTrim = new FreshReturnTracker();
		wsTrim.push(FreshReturnTracker.EMPTY_FRESH, 1);
		wsTrim.ensureStack(2048);
		assertEquals(32, wsTrim.nodeRs.length);
		assertEquals(2048, wsTrim.workStack.length);
		wsTrim.clearAndTrim();
		assertNotNull("Small nodeRs (32) must be retained", wsTrim.nodeRs);
		assertNull("Oversized workStack (2048 > 1024) must be dropped", wsTrim.workStack);

		// 5. Unallocated guards (nodeRs == null with id > 0) and alreadyContainsPush branches
		FreshReturnTracker unalloc = new FreshReturnTracker();
		assertFalse(unalloc.alreadyContainsPush(1, 0, 10));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, unalloc.pop(1, 10));
		assertFalse(unalloc.hasTwoFresh(1, 10));

		FreshReturnTracker ft = new FreshReturnTracker();
		int p1 = ft.push(FreshReturnTracker.EMPTY_FRESH, 10);
		int p2 = ft.push(p1, 20);
		int p3 = ft.push(FreshReturnTracker.EMPTY_FRESH, 20);
		assertFalse(ft.alreadyContainsPush(p2, FreshReturnTracker.EMPTY_FRESH, 20));
		int u = ft.union(p2, p3);
		assertTrue(ft.alreadyContainsPush(u, FreshReturnTracker.EMPTY_FRESH, 20));
		assertFalse(ft.alreadyContainsPush(u, p2, 20));
		assertFalse(ft.alreadyContainsPush(u, FreshReturnTracker.EMPTY_FRESH, 99));

		// 6. Single-probe recordNextWavePush pre-push structural dedup (0 extra arena nodes on duplicate wave pushes)
		FreshReturnTracker dedup = new FreshReturnTracker();
		BasicState st = new BasicState(); st.stateNumber = 1;
		ATNConfig slot = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL);
		assertFalse(dedup.alreadyContainsPush(FreshReturnTracker.EMPTY_FRESH, 0, 10));
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		int countAfterFirst = dedup.nodeCount;
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		assertEquals("Duplicate PUSH(0, 10) on same slot must allocate 0 arena nodes", countAfterFirst, dedup.nodeCount);
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 20, false, true);
		int countAfterSecond = dedup.nodeCount;
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 10, false, true);
		dedup.recordNextWavePush(slot, FreshReturnTracker.EMPTY_FRESH, 20, false, true);
		assertEquals("1-level UNION left/right PUSH dedup must allocate 0 arena nodes", countAfterSecond, dedup.nodeCount);
		int p30 = dedup.push(FreshReturnTracker.EMPTY_FRESH, 30);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		dedup.recordNextWavePush(slot, p30, 99, true, true);
		assertTrue(dedup.hasTwoFresh(dedup.push(dedup.getCurrentWaveFresh(slot, true), 30), 30));

		// 7. StampedConfigTable deterministic collision + multi-wave sparse-to-dense GC hygiene
		FreshReturnTracker.StampedConfigTable tbl = new FreshReturnTracker.StampedConfigTable();
		ATNConfig kA = ATNConfig.create(st, 1, PredictionContext.EMPTY_LOCAL);
		int targetBucket = OpenTableBase.mix32(System.identityHashCode(kA)) & 31;
		ATNConfig kB = null;
		for (int i = 0; i < 4096; i++) {
			ATNConfig cand = ATNConfig.create(st, 2 + i, PredictionContext.EMPTY_LOCAL);
			if ((OpenTableBase.mix32(System.identityHashCode(cand)) & 31) == targetBucket) {
				kB = cand;
				break;
			}
		}
		assertNotNull("Must find colliding identity hash bucket mod 32", kB);
		tbl.indexInsert(tbl.indexOf(kA), kA, 111);
		tbl.indexInsert(tbl.indexOf(kB), kB, 222);
		assertEquals(111, tbl.get(kA));
		assertEquals(222, tbl.get(kB));
		int slotB = tbl.indexOf(kB);
		assertTrue(slotB >= 0);
		tbl.indexSet(slotB, 223);
		assertEquals(223, tbl.get(kB));
		assertEquals(FreshReturnTracker.StampedConfigTable.NOT_FOUND,
			tbl.get(ATNConfig.create(st, 99999, PredictionContext.EMPTY_LOCAL)));
		for (int i = 0; i < 20; i++) {
			ATNConfig k = ATNConfig.create(st, 100 + i, PredictionContext.EMPTY_LOCAL);
			tbl.indexInsert(tbl.indexOf(k), k, i);
		}
		tbl.clearAndTrim();
		assertEquals(64, tbl.keys.length);
		assertEquals(0, tbl.usedCount);
		for (int wave = 0; wave < 5; wave++) {
			for (int i = 0; i < 15; i++) {
				ATNConfig k = ATNConfig.create(st, 500 + wave * 20 + i, PredictionContext.EMPTY_LOCAL);
				tbl.indexInsert(tbl.indexOf(k), k, i);
			}
			tbl.advanceStamp();
		}
		tbl.clearAndTrim();
		for (int i = 0; i < tbl.keys.length; i++) {
			assertNull("Multi-wave clearAndTrim must null every key slot[" + i + "]", tbl.keys[i]);
		}
	}

	@Test
	public void testDeepPreExistingContextDagWithCyclicClosureAndHeterogeneousDepths() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0.stopState = r0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1.stopState = r1Stop;
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2;
		RuleStopState r2Stop = new RuleStopState(); r2Stop.ruleIndex = 2; r2.stopState = r2Stop;
		RuleStartState outer = new RuleStartState(); outer.ruleIndex = 3;
		RuleStopState outerStop = new RuleStopState(); outerStop.ruleIndex = 3; outer.stopState = outerStop;
		BasicState r0Follow = new BasicState(); r0Follow.ruleIndex = 0;
		BasicState r1Follow = new BasicState(); r1Follow.ruleIndex = 1;
		BasicState r2Follow = new BasicState(); r2Follow.ruleIndex = 2;
		BasicState r0Leaf = new BasicState(); r0Leaf.ruleIndex = 0;
		BasicState r1Leaf = new BasicState(); r1Leaf.ruleIndex = 1;
		BasicState r2AfterLeaf = new BasicState(); r2AfterLeaf.ruleIndex = 0;
		BasicState outerFollowA = new BasicState(); outerFollowA.ruleIndex = 3;
		BasicState outerFollowB = new BasicState(); outerFollowB.ruleIndex = 3;
		for (ATNState st : new ATNState[] {
			r0, r0Stop, r1, r1Stop, r2, r2Stop, outer, outerStop,
			r0Follow, r1Follow, r2Follow, r0Leaf, r1Leaf, r2AfterLeaf, outerFollowA, outerFollowB
		}) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, outer };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop, r2Stop, outerStop };

		r0.addTransition(new RuleTransition(r1, 1, 0, r0Follow));
		r0.addTransition(new RuleTransition(r2, 2, 0, r2Follow));
		r0.addTransition(new EpsilonTransition(r0Leaf));
		r0Leaf.addTransition(new AtomTransition(r0Stop, 2));
		r0Follow.addTransition(new AtomTransition(r0Stop, 1));
		r2Follow.addTransition(new RuleTransition(r0, 0, 0, r0Follow));
		r2Follow.addTransition(new EpsilonTransition(r2AfterLeaf));
		r2AfterLeaf.addTransition(new AtomTransition(r0Stop, 4));
		r1.addTransition(new RuleTransition(r0, 0, 0, r1Follow));
		RuleTransition tailToR0 = new RuleTransition(r0, 0, 0, r1Stop);
		tailToR0.optimizedTailCall = true;
		r1.addTransition(tailToR0);
		r1.addTransition(new EpsilonTransition(r1Leaf));
		r1Leaf.addTransition(new AtomTransition(r1Stop, 1));
		r1Follow.addTransition(new AtomTransition(r1Stop, 3));
		r2.addTransition(new EpsilonTransition(r2Stop));
		outer.addTransition(new AtomTransition(outerFollowA, 4));
		outerFollowA.addTransition(new AtomTransition(outerStop, 4));
		outerFollowB.addTransition(new AtomTransition(outerStop, 3));

		for (ATNState st : atn.states) {
			st.freezeOptimizedTransitions();
		}
		atn.freezeStatesSnapshot();
		assertTrue(atn.getStaticSummary().hasZeroTokenRuleCycle);

		PredictionContext deep = PredictionContext.EMPTY_LOCAL;
		for (int i = 0; i < 1000; i++) {
			PredictionContext left = new SingletonPredictionContext(deep, outerFollowA.stateNumber);
			PredictionContext right = new SingletonPredictionContext(deep, outerFollowB.stateNumber);
			deep = new ArrayPredictionContext(
				new PredictionContext[] { left, right },
				new int[] { outerFollowA.stateNumber, outerFollowB.stateNumber });
		}

		ATNConfigSet src = new ATNConfigSet();
		src.add(ATNConfig.create(r0, 1, deep));
		src.add(ATNConfig.create(r0, 2, PredictionContext.EMPTY_LOCAL));

		Parser parser = newStubParser(atn, Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b")));
		ParserATNSimulator directSim = parser.getInterpreter();
		directSim.optimize_tail_calls = true;
		directSim.tail_call_preserves_sll = false;
		EpsilonClosure directEc = new EpsilonClosure(directSim);
		PredictionContextCache cache = new PredictionContextCache();

		ATNConfigSet directOut = new ATNConfigSet();
		directEc.close(src, directOut, false, true, cache, false);
		assertTrue(directOut.getStates().contains(r0Leaf));
		assertTrue(directOut.getStates().contains(r1Leaf));
		assertTrue(directOut.getStates().contains(r2AfterLeaf));
		assertNotNull(directEc.returnTracker);
		assertTrue("Wave-fresh arena must stay tiny regardless of 2000-deep pre-existing DAG",
			directEc.returnTracker.nodeRs == null || directEc.returnTracker.nodeRs.length <= 256);

		ParserATNSimulator virtualSim = new ParserATNSimulator(parser, atn) {
			@Override
			protected void closure(ATNConfig config, ATNConfigSet configs, ATNConfigSet intermediate,
								   Set<ATNConfig> closureBusy, boolean collectPredicates, boolean hasMoreContexts,
								   PredictionContextCache contextCache, int depth, boolean treatEofAsEpsilon) {
				super.closure(config, configs, intermediate, closureBusy, collectPredicates, hasMoreContexts,
					contextCache, depth, treatEofAsEpsilon);
			}
		};
		virtualSim.optimize_tail_calls = true;
		virtualSim.tail_call_preserves_sll = false;
		ATNConfigSet virtualOut = new ATNConfigSet();
		virtualSim.closure(src, virtualOut, false, true, new PredictionContextCache(), false);
		assertEquals("Direct and virtual paths must discover identical reachable states",
			directOut.getStates(), virtualOut.getStates());
		EpsilonClosure virtualEc = virtualSim.epsilonClosure();
		assertNotNull(virtualEc.returnTracker);
		assertTrue("Virtual wave-fresh arena must stay tiny regardless of 2000-deep pre-existing DAG",
			virtualEc.returnTracker.nodeRs == null || virtualEc.returnTracker.nodeRs.length <= 256);

		// Also verify null-safe popFresh & activePushReturns shrink via unbind
		ATN tinyAtn = new ATN(ATNType.PARSER, 1);
		BasicState leaf = new BasicState(); leaf.ruleIndex = 0;
		tinyAtn.addState(leaf);
		Parser tinyParser = newStubParser(tinyAtn, Collections.<Token>singletonList(new CommonToken(1, "a")));
		EpsilonClosure shrinkEc = new EpsilonClosure(tinyParser.getInterpreter());
		for (int i = 0; i < 1050; i++) {
			shrinkEc.pushActiveReturn(i);
		}
		assertTrue(shrinkEc.isOversized(OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY));
		shrinkEc.shrinkActivePushReturns();
		assertFalse("shrinkActivePushReturns must trim oversized activePushReturns", shrinkEc.isOversized(64));
		assertEquals(FreshReturnTracker.EMPTY_FRESH, shrinkEc.popFresh(1, 10));
	}
}
