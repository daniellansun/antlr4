/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit and concurrency tests for Iteration 3 P5 optimizations:
 * {@link ConcurrentContextInterner} cold shard right-sizing (including 4-thread
 * 300-round canonical-uniqueness torture), zero-allocation {@code Array + Singleton}
 * insert/replace probes in {@link PredictionContextCache} / {@link ArrayPredictionContext},
 * and lazy-allocation {@link ArrayPredictionContext#joinArrays}.
 */
public class TestSwarmIter3ColdBuildAndJoin {

	private static ArrayPredictionContext makeArray(PredictionContext parent, int... states) {
		PredictionContext[] parents = new PredictionContext[states.length];
		Arrays.fill(parents, parent);
		return new ArrayPredictionContext(parents, states);
	}

	@Test
	public void testCalculateHashCodeInsertAndReplaceExactBitParity() {
		PredictionContext pBase = PredictionContext.EMPTY_FULL.getChild(1);
		PredictionContext pAlt = PredictionContext.EMPTY_FULL.getChild(2);
		PredictionContext pNew = PredictionContext.EMPTY_FULL.getChild(3);

		for (int len : new int[] { 2, 3, 4, 6 }) {
			int[] rs = new int[len];
			PredictionContext[] aps = new PredictionContext[len];
			for (int i = 0; i < len; i++) {
				rs[i] = (i + 1) * 10;
				aps[i] = (i & 1) == 0 ? pBase : pAlt;
			}
			// Check every insertion position 0..len
			for (int ins = 0; ins <= len; ins++) {
				int rNew = ins * 10 + 5;
				PredictionContext[] expP = new PredictionContext[len + 1];
				int[] expR = new int[len + 1];
				System.arraycopy(aps, 0, expP, 0, ins);
				System.arraycopy(rs, 0, expR, 0, ins);
				expP[ins] = pNew;
				expR[ins] = rNew;
				System.arraycopy(aps, ins, expP, ins + 1, len - ins);
				System.arraycopy(rs, ins, expR, ins + 1, len - ins);
				assertEquals(
					PredictionContext.calculateHashCode(expP, expR),
					PredictionContext.calculateHashCodeInsert(aps, rs, ins, pNew, rNew));
			}
			// Check every replacement position 0..len-1
			for (int idx = 0; idx < len; idx++) {
				PredictionContext[] expP = aps.clone();
				expP[idx] = pNew;
				assertEquals(
					PredictionContext.calculateHashCode(expP, rs),
					PredictionContext.calculateHashCodeReplace(aps, rs, idx, pNew));
			}
		}
	}

	@Test
	public void testArrayPlusSingletonInsertReplaceCachedAndUncachedAndMatchers() {
		PredictionContext p1 = PredictionContext.EMPTY_FULL.getChild(100);
		PredictionContext p2 = PredictionContext.EMPTY_FULL.getChild(200);

		// Small array (len=3 <= 4) and large array (len=6 > 4)
		ArrayPredictionContext smallArr = makeArray(p1, 20, 40, 60);
		ArrayPredictionContext largeArr = makeArray(p1, 10, 20, 30, 40, 50, 60);

		for (int rNew : new int[] { 5, 35, 75 }) {
			SingletonPredictionContext single = new SingletonPredictionContext(p2, rNew);
			// UNCACHED vs CACHED parity for small and large arrays
			PredictionContext uncachedSmall = PredictionContextCache.UNCACHED.join(smallArr, single);
			PredictionContext uncachedSmallRev = PredictionContextCache.UNCACHED.join(single, smallArr);
			assertEquals(uncachedSmall, uncachedSmallRev);

			PredictionContextCache cache = new PredictionContextCache();
			PredictionContext first = cache.join(smallArr, single);
			assertEquals(uncachedSmall, first);
			// Clear join map via fresh second cache seeded only in intern set? Use same cache with reverse pair
			// to hit ContextInternSet.getOrAddArrayInsert directly without JoinContextMap!
			PredictionContext viaReverse = PredictionContext.join(smallArr, single, cache);
			assertSame(first, viaReverse);

			PredictionContext uncachedLarge = PredictionContextCache.UNCACHED.join(largeArr, single);
			PredictionContext cachedLarge = cache.join(largeArr, single);
			assertEquals(uncachedLarge, cachedLarge);
			assertSame(cachedLarge, PredictionContext.join(largeArr, single, cache));
		}

		// Replace path (idx >= 0): matching returnState with different parent merges parents
		SingletonPredictionContext sameStateSameParent = new SingletonPredictionContext(p1, 40);
		assertSame(smallArr, PredictionContextCache.UNCACHED.join(smallArr, sameStateSameParent));

		SingletonPredictionContext sameStateDiffParent = new SingletonPredictionContext(p2, 40);
		PredictionContext uncachedRep = PredictionContextCache.UNCACHED.join(smallArr, sameStateDiffParent);
		assertTrue(uncachedRep instanceof ArrayPredictionContext);
		assertArrayEquals(new int[] { 20, 40, 60 }, ((ArrayPredictionContext) uncachedRep).returnStates);

		PredictionContextCache repCache = new PredictionContextCache();
		PredictionContext cachedRep1 = repCache.join(smallArr, sameStateDiffParent);
		assertEquals(uncachedRep, cachedRep1);
		// Second direct join bypasses JoinContextMap and exercises ContextInternSet.getOrAddArrayReplace hit!
		PredictionContext cachedRep2 = PredictionContext.join(smallArr, sameStateDiffParent, repCache);
		assertSame(cachedRep1, cachedRep2);

		// Direct matchesInsert / matchesReplace edge cases (mismatched lengths, states, parents, distinct rs array)
		ArrayPredictionContext targetIns = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(
			smallArr, new SingletonPredictionContext(p2, 35));
		assertTrue(targetIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p2, 35));
		assertFalse(targetIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p2, 36));
		assertFalse(targetIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p1, 35));
		assertFalse(targetIns.matchesInsert(largeArr.parents, largeArr.returnStates, 1, p2, 35));
		assertFalse(targetIns.matchesInsert(smallArr.parents, new int[] { 21, 40, 60 }, 1, p2, 35));
		assertFalse(targetIns.matchesInsert(smallArr.parents, new int[] { 20, 40, 61 }, 1, p2, 35));
		assertFalse(targetIns.matchesInsert(new PredictionContext[] { p2, p1, p1 }, smallArr.returnStates, 1, p2, 35));
		assertFalse(targetIns.matchesInsert(new PredictionContext[] { p1, p1, p2 }, smallArr.returnStates, 1, p2, 35));

		ArrayPredictionContext targetRep = (ArrayPredictionContext) cachedRep1;
		PredictionContext mergedMid = targetRep.parents[1];
		assertTrue(targetRep.matchesReplace(smallArr.parents, smallArr.returnStates, 1, mergedMid));
		assertTrue(targetRep.matchesReplace(smallArr.parents, smallArr.returnStates.clone(), 1, mergedMid));
		assertFalse(targetRep.matchesReplace(smallArr.parents, new int[] { 20, 40, 61 }, 1, mergedMid));
		assertFalse(targetRep.matchesReplace(largeArr.parents, largeArr.returnStates, 1, mergedMid));
		assertFalse(targetRep.matchesReplace(smallArr.parents, smallArr.returnStates, 1, p1));
		assertFalse(targetRep.matchesReplace(new PredictionContext[] { p2, p1, p1 }, smallArr.returnStates, 1, mergedMid));
		assertFalse(targetRep.matchesReplace(new PredictionContext[] { p1, p1, p2 }, smallArr.returnStates, 1, mergedMid));
	}

	@Test
	public void testJoinArraysLazyAllocationAllSubsumptionAndDivergenceShapes() {
		PredictionContext p1 = PredictionContext.EMPTY_FULL.getChild(10);
		PredictionContext p2 = PredictionContext.EMPTY_FULL.getChild(20);
		PredictionContext p12 = PredictionContextCache.UNCACHED.join(p1, p2);

		// 1. Left strictly subsumes right (exact same instance returned, zero array allocation)
		ArrayPredictionContext sup = makeArray(p1, 10, 20, 30, 40);
		ArrayPredictionContext sub = makeArray(p1, 10, 30);
		assertSame(sup, PredictionContextCache.UNCACHED.join(sup, sub));
		assertSame(sup, PredictionContextCache.UNCACHED.join(sub, sup));

		// 2. Left subsumes right via merged parent at overlapping state
		ArrayPredictionContext supParent = new ArrayPredictionContext(
			new PredictionContext[] { p12, p1 }, new int[] { 10, 20 });
		ArrayPredictionContext subParent = new ArrayPredictionContext(
			new PredictionContext[] { p1, p1 }, new int[] { 10, 20 });
		assertSame(supParent, PredictionContextCache.UNCACHED.join(supParent, subParent));
		assertSame(supParent, PredictionContextCache.UNCACHED.join(subParent, supParent));

		// 3. Divergence at index 0 (disjoint ranges)
		ArrayPredictionContext d0 = makeArray(p1, 10, 20);
		ArrayPredictionContext d1 = makeArray(p1, 30, 40);
		ArrayPredictionContext merged01 = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(d0, d1);
		assertArrayEquals(new int[] { 10, 20, 30, 40 }, merged01.returnStates);
		assertEquals(merged01, PredictionContextCache.UNCACHED.join(d1, d0));

		// 4. Mid-array divergence after prefix matching left (prevLeft == true backfill)
		ArrayPredictionContext mLeft = makeArray(p1, 10, 20, 40);
		ArrayPredictionContext mRight = makeArray(p1, 10, 30, 40);
		ArrayPredictionContext mRes = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(mLeft, mRight);
		assertArrayEquals(new int[] { 10, 20, 30, 40 }, mRes.returnStates);

		// 5. Tail-only divergence: right dominates prefix [10, 20], then left has trailing 30
		ArrayPredictionContext tailL = makeArray(p1, 20, 30);
		ArrayPredictionContext tailR = makeArray(p1, 10, 20);
		ArrayPredictionContext tailRes1 = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(tailL, tailR);
		ArrayPredictionContext tailRes2 = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(tailR, tailL);
		assertArrayEquals(new int[] { 10, 20, 30 }, tailRes1.returnStates);
		assertEquals(tailRes1, tailRes2);

		// 6. Overlapping state where merged parent != lp && merged != rp (forces allocation mid-loop)
		ArrayPredictionContext ovA = new ArrayPredictionContext(new PredictionContext[] { p1, p1 }, new int[] { 10, 20 });
		ArrayPredictionContext ovB = new ArrayPredictionContext(new PredictionContext[] { p1, p2 }, new int[] { 10, 20 });
		ArrayPredictionContext ovRes = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(ovA, ovB);
		assertNotSame(ovA, ovRes);
		assertNotSame(ovB, ovRes);
		assertEquals(p1, ovRes.parents[0]);
		assertEquals(p12, ovRes.parents[1]);

		// 7. Cached Array + Array join parity & intern reuse
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext c1 = cache.join(mLeft, mRight);
		PredictionContext c2 = cache.join(mRight, mLeft);
		assertSame(c1, c2);
		assertEquals(mRes, c1);
	}

	@Test
	public void testConcurrentContextInterner4Thread300RoundCanonicalTorture() throws Exception {
		// Verify all size tiers construct and work cleanly
		for (int states : new int[] { 32, 200, 1284, 3000 }) {
			ConcurrentContextInterner cci = ConcurrentContextInterner.forATN(ATNType.PARSER, states);
			cci.hintMaxState(states);
			SingletonPredictionContext d1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5);
			SingletonPredictionContext d2 = new SingletonPredictionContext(d1, 12);
			assertSame(d1, cci.intern(d1));
			assertSame(d2, cci.intern(d2));
			assertSame(d2, cci.intern(new SingletonPredictionContext(d1, 12)));
			cci.clear();
			assertEquals(0, cci.size());
		}

		// 4-thread x 300-round canonical uniqueness torture on JavaParser-sized (1284-state, 32x128) interner
		final int threads = 4;
		final int rounds = 300;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			final ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 1284);
			interner.hintMaxState(1284);
			final SingletonPredictionContext depth1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7);
			interner.intern(depth1);

			for (int round = 0; round < rounds; round++) {
				if (round > 0 && (round % 50) == 0) {
					interner.clear();
					interner.intern(depth1);
				}
				final int r = round;
				final CyclicBarrier barrier = new CyclicBarrier(threads);
				List<Future<PredictionContext>> futures = new ArrayList<>(threads);
				for (int t = 0; t < threads; t++) {
					final int tid = t;
					futures.add(pool.submit(new Callable<PredictionContext>() {
						@Override
						public PredictionContext call() throws Exception {
							barrier.await();
							SingletonPredictionContext cand = new SingletonPredictionContext(depth1, 100 + r);
							return (tid & 1) == 0 ? interner.intern(cand) : interner.internAfterMiss(cand);
						}
					}));
				}
				Set<PredictionContext> distinct = Collections.newSetFromMap(new IdentityHashMap<PredictionContext, Boolean>());
				for (Future<PredictionContext> f : futures) {
					distinct.add(f.get());
				}
				assertEquals("Round " + round + " produced duplicate canonical instances", 1, distinct.size());
			}
		}
		finally {
			pool.shutdownNow();
		}
	}
}
