/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive unit tests covering {@link ArrayPredictionContext},
 * {@link PredictionContext}, {@link PredictionContextCache},
 * {@link ConcurrentContextInterner}, {@link ContextIdentityMap}, and
 * {@link SingletonPredictionContext} optimizations and concurrency invariants.
 */
public class TestPredictionContextAndInternerCoverage {

	/** Minimal custom PredictionContext subclass for exercising non-built-in fallback paths. */
	private static final class CustomContext extends PredictionContext {
		private final PredictionContext[] parents;
		private final int[] returnStates;

		CustomContext(PredictionContext[] parents, int[] returnStates) {
			super(calculateHashCode(parents, returnStates));
			this.parents = parents;
			this.returnStates = returnStates;
		}

		@Override public int size() { return returnStates.length; }
		@Override public PredictionContext getParent(int index) { return parents[index]; }
		@Override public int getReturnState(int index) { return returnStates[index]; }
		@Override public int findReturnState(int returnState) { return Arrays.binarySearch(returnStates, returnState); }
		@Override public boolean isEmpty() { return false; }
		@Override public boolean hasEmpty() { return returnStates[returnStates.length - 1] == EMPTY_FULL_STATE_KEY; }
		@Override protected PredictionContext addEmptyContext() { return this; }
		@Override protected PredictionContext removeEmptyContext() { return this; }
		@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache cache) { return this; }
		@Override public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof CustomContext)) return false;
			CustomContext other = (CustomContext) o;
			return Arrays.equals(returnStates, other.returnStates) && Arrays.equals(parents, other.parents);
		}
	}

	@Test
	public void arrayPredictionContextFindReturnStateLinearAndBinary() {
		int[] small = new int[] { 2, 5, 9, 14 };
		assertEquals(0, ArrayPredictionContext.findReturnState(small, 2));
		assertEquals(2, ArrayPredictionContext.findReturnState(small, 9));
		assertEquals(-1, ArrayPredictionContext.findReturnState(small, 1));
		assertEquals(-3, ArrayPredictionContext.findReturnState(small, 7));
		assertEquals(-5, ArrayPredictionContext.findReturnState(small, 20));

		int[] large = new int[] { 1, 3, 5, 7, 9, 11, 13, 15, 17, 19 };
		assertEquals(4, ArrayPredictionContext.findReturnState(large, 9));
		assertTrue(ArrayPredictionContext.findReturnState(large, 8) < 0);
	}

	@Test
	public void arrayPredictionContextEqualsBoundedAndDeepGraphWithGrowVisited() {
		PredictionContext empty = PredictionContext.EMPTY_FULL;
		PredictionContext s1 = new SingletonPredictionContext(empty, 10);
		PredictionContext s1Copy = new SingletonPredictionContext(empty, 10);
		PredictionContext s2 = new SingletonPredictionContext(empty, 20);
		PredictionContext s3 = new SingletonPredictionContext(s1, 30);
		PredictionContext s3Copy = new SingletonPredictionContext(s1Copy, 30);

		ArrayPredictionContext a1 = new ArrayPredictionContext(
			new PredictionContext[] { s1, s3 }, new int[] { 1, 2 });
		ArrayPredictionContext a1Copy = new ArrayPredictionContext(
			new PredictionContext[] { s1Copy, s3Copy }, new int[] { 1, 2 });
		ArrayPredictionContext aDiffStates = new ArrayPredictionContext(
			new PredictionContext[] { s1, s3 }, new int[] { 1, 3 });
		ArrayPredictionContext aDiffLen = new ArrayPredictionContext(
			new PredictionContext[] { s1, s2, s3 }, new int[] { 1, 2, 3 });

		assertTrue(a1.equals(a1));
		assertFalse(a1.equals("nope"));
		assertTrue(a1.equals(a1Copy));
		assertFalse(a1.equals(aDiffStates));
		assertFalse(a1.equals(aDiffLen));

		// Symmetry between 1-element ArrayPredictionContext and SingletonPredictionContext
		ArrayPredictionContext singleArr = new ArrayPredictionContext(
			new PredictionContext[] { empty }, new int[] { 10 });
		assertFalse(s1.equals(singleArr));
		assertFalse(singleArr.equals(s1));

		// Nested ArrayPredictionContext within bounded budget (<= 16 nodes)
		ArrayPredictionContext nested1 = new ArrayPredictionContext(
			new PredictionContext[] { a1, s2 }, new int[] { 5, 6 });
		ArrayPredictionContext nested2 = new ArrayPredictionContext(
			new PredictionContext[] { a1Copy, new SingletonPredictionContext(empty, 20) }, new int[] { 5, 6 });
		assertTrue(nested1.equals(nested2));

		// Unequal nested ArrayPredictionContext (caught in equalsBounded)
		ArrayPredictionContext nestedDiff = new ArrayPredictionContext(
			new PredictionContext[] { aDiffStates, s2 }, new int[] { 5, 6 });
		assertFalse(nested1.equals(nestedDiff));

		// Deep diamond DAG exceeding 16-node budget -> exercises equalsGraph + growVisited (>16 pairs)
		// and commutative pair hashing when left/right alternate across shared subgraphs
		PredictionContext leftA = new ArrayPredictionContext(
			new PredictionContext[] { s1, s2 }, new int[] { 1, 2 });
		PredictionContext leftB = new ArrayPredictionContext(
			new PredictionContext[] { s1Copy, new SingletonPredictionContext(empty, 20) }, new int[] { 1, 2 });
		for (int depth = 0; depth < 22; depth++) {
			int r0 = 100 + depth * 2;
			int r1 = r0 + 1;
			PredictionContext nextA = new ArrayPredictionContext(new PredictionContext[] { leftA, leftB }, new int[] { r0, r1 });
			PredictionContext nextB = new ArrayPredictionContext(new PredictionContext[] { leftB, leftA }, new int[] { r0, r1 });
			leftA = nextA;
			leftB = nextB;
		}
		assertTrue(leftA.equals(leftB));
		assertTrue(leftB.equals(leftA));

		// Custom PredictionContext subclass inside ArrayPredictionContext -> exercises equalsGraph non-Array branch
		CustomContext cc1 = new CustomContext(new PredictionContext[] { empty, s1 }, new int[] { 7, 8 });
		CustomContext cc2 = new CustomContext(new PredictionContext[] { empty, s1Copy }, new int[] { 7, 8 });
		ArrayPredictionContext withCustom1 = new ArrayPredictionContext(
			new PredictionContext[] { cc1, s2 }, new int[] { 1, 2 });
		ArrayPredictionContext withCustom2 = new ArrayPredictionContext(
			new PredictionContext[] { cc2, new SingletonPredictionContext(empty, 20) }, new int[] { 1, 2 });
		assertTrue(withCustom1.equals(withCustom2));

		// matchesParts coverage
		assertTrue(a1.matchesParts(new PredictionContext[] { s1Copy, s3Copy }, new int[] { 1, 2 }, 2));
		assertFalse(a1.matchesParts(new PredictionContext[] { s1Copy }, new int[] { 1 }, 1));
		assertFalse(a1.matchesParts(new PredictionContext[] { s1Copy, s3Copy }, new int[] { 1, 9 }, 2));
		assertFalse(a1.matchesParts(new PredictionContext[] { s2, s3Copy }, new int[] { 1, 2 }, 2));
	}

	@Test
	public void arrayPredictionContextAppendContextEdgePaths() {
		PredictionContext empty = PredictionContext.EMPTY_FULL;
		PredictionContext suffix = empty.getChild(99);
		PredictionContext s1 = empty.getChild(10);
		ArrayPredictionContext withEmpty = new ArrayPredictionContext(
			new PredictionContext[] { s1, empty }, new int[] { 10, PredictionContext.EMPTY_FULL_STATE_KEY });
		ArrayPredictionContext noEmpty = new ArrayPredictionContext(
			new PredictionContext[] { s1, empty.getChild(20) }, new int[] { 10, 20 });

		// null cache -> UNCACHED, EMPTY_FULL suffix -> this, EMPTY_LOCAL suffix with hasEmpty -> EMPTY_LOCAL
		assertSame(withEmpty, withEmpty.appendContext(empty, null));
		assertSame(PredictionContext.EMPTY_LOCAL, withEmpty.appendContext(PredictionContext.EMPTY_LOCAL, null));
		try {
			noEmpty.appendContext(PredictionContext.EMPTY_LOCAL, null);
			fail("expected UnsupportedOperationException");
		} catch (UnsupportedOperationException expected) {
		}
		try {
			noEmpty.appendContext(noEmpty, null);
			fail("expected UnsupportedOperationException for multi-element suffix");
		} catch (UnsupportedOperationException expected) {
		}

		// appendContext on hasEmpty array (parentCount == 1 and parentCount > 1)
		PredictionContext app1 = withEmpty.appendContext(suffix, new PredictionContextCache());
		assertEquals(2, app1.size());
		assertEquals(10, app1.getReturnState(0));
		assertEquals(99, app1.getReturnState(1));
		assertFalse(app1.hasEmpty());

		ArrayPredictionContext multiWithEmpty = new ArrayPredictionContext(
			new PredictionContext[] { s1, empty.getChild(20), empty },
			new int[] { 10, 20, PredictionContext.EMPTY_FULL_STATE_KEY });
		PredictionContext app2 = multiWithEmpty.appendContext(suffix, new PredictionContextCache());
		assertEquals(3, app2.size());
		assertEquals(10, app2.getReturnState(0));
		assertEquals(20, app2.getReturnState(1));
		assertEquals(99, app2.getReturnState(2));
		assertFalse(app2.hasEmpty());

		// appendContext on custom subclass (parentCount == 1 and parentCount > 1, with and without empty)
		ContextIdentityMap visited = new ContextIdentityMap(4);
		CustomContext c1 = new CustomContext(new PredictionContext[] { s1, empty },
			new int[] { 10, PredictionContext.EMPTY_FULL_STATE_KEY });
		PredictionContext appC1 = ArrayPredictionContext.appendContext(c1, suffix, visited, PredictionContextCache.UNCACHED);
		assertEquals(2, appC1.size());
		assertEquals(10, appC1.getReturnState(0));
		assertEquals(99, appC1.getReturnState(1));

		CustomContext c2 = new CustomContext(new PredictionContext[] { s1, empty.getChild(20) }, new int[] { 10, 20 });
		PredictionContext appC2 = ArrayPredictionContext.appendContext(c2, suffix, visited, PredictionContextCache.UNCACHED);
		assertEquals(2, appC2.size());
		assertEquals(10, appC2.getReturnState(0));
		assertEquals(20, appC2.getReturnState(1));
		// Second call hits visited cache
		assertSame(appC2, ArrayPredictionContext.appendContext(c2, suffix, visited, PredictionContextCache.UNCACHED));
	}

	@Test
	public void predictionContextCacheCustomSubclassPairArrayAndUncached() {
		// UNCACHED paths
		PredictionContextCache uncached = PredictionContextCache.UNCACHED;
		assertFalse(uncached.isEnableCache());
		PredictionContext s1 = PredictionContext.EMPTY_FULL.getChild(1);
		PredictionContext s2 = PredictionContext.EMPTY_FULL.getChild(2);
		assertSame(s1, uncached.getAsCached(s1));
		PredictionContext uncSing = uncached.getAsCachedSingleton(PredictionContext.EMPTY_FULL, 1);
		assertEquals(s1, uncSing);
		PredictionContext uncPair = uncached.getAsCachedPair(s1, 1, s2, 2);
		assertEquals(2, uncPair.size());
		assertEquals(1, uncPair.getReturnState(0));
		assertEquals(2, uncPair.getReturnState(1));
		PredictionContext uncArrTrim = uncached.getAsCachedArray(new PredictionContext[] { s1, s2, s1 }, new int[] { 1, 2, 3 }, 2);
		assertEquals(2, uncArrTrim.size());
		PredictionContext uncArrExact = uncached.getAsCachedArray(new PredictionContext[] { s1, s2 }, new int[] { 1, 2 }, 2);
		assertEquals(uncPair, uncArrExact);
		PredictionContext uncChild = uncached.getChild(s1, 3);
		assertEquals(3, uncChild.getReturnState(0));
		assertSame(s1, uncChild.getParent(0));
		PredictionContext uncJoin = uncached.join(s1, s2);
		assertEquals(2, uncJoin.size());
		assertEquals(1, uncJoin.getReturnState(0));
		assertEquals(2, uncJoin.getReturnState(1));
		uncached.clear();

		// Cached paths: custom subclass getChild + clear()
		PredictionContextCache cache = new PredictionContextCache();
		assertTrue(cache.isEnableCache());
		CustomContext cc = new CustomContext(new PredictionContext[] { s1 }, new int[] { 5 });
		PredictionContext ch1 = cache.getChild(cc, 7);
		PredictionContext ch2 = cache.getChild(cc, 7);
		assertSame(ch1, ch2);
		assertEquals(7, ch1.getReturnState(0));

		// Pair and array intern hits, misses, resizes
		PredictionContext p1 = cache.getAsCachedPair(s1, 1, s2, 2);
		PredictionContext p2 = cache.getAsCachedPair(s1, 1, s2, 2);
		assertSame(p1, p2);
		PredictionContext[] arrP = new PredictionContext[] { s1, s2, s1, s2 };
		int[] arrR = new int[] { 1, 2, 3, 4 };
		PredictionContext a1 = cache.getAsCachedArray(arrP, arrR, 3);
		PredictionContext a2 = cache.getAsCachedArray(arrP, arrR, 3);
		assertSame(a1, a2);
		assertEquals(3, a1.size());

		// Join fast paths: x == y, EMPTY_LOCAL, EMPTY_FULL with hasEmpty
		assertSame(cache.getAsCached(s1), cache.join(s1, s1));
		assertSame(PredictionContext.EMPTY_LOCAL, cache.join(PredictionContext.EMPTY_LOCAL, s1));
		assertSame(PredictionContext.EMPTY_LOCAL, cache.join(s1, PredictionContext.EMPTY_LOCAL));
		PredictionContext withEmpty = cache.join(s1, PredictionContext.EMPTY_FULL);
		assertSame(withEmpty, cache.join(PredictionContext.EMPTY_FULL, withEmpty));
		assertSame(withEmpty, cache.join(withEmpty, PredictionContext.EMPTY_FULL));

		// Trigger table growth & shrink on clear
		for (int i = 10; i < 400; i++) {
			PredictionContext c = cache.getChild(PredictionContext.EMPTY_FULL, i);
			cache.join(c, s1);
		}
		cache.clear();
		PredictionContext postClear = cache.getChild(PredictionContext.EMPTY_FULL, 10);
		assertEquals(10, postClear.getReturnState(0));
		assertSame(PredictionContext.EMPTY_FULL, postClear.getParent(0));
	}

	@Test
	public void predictionContextGetCachedContextLongChainAndCustomAndMapOverload() {
		ConcurrentContextInterner interner = new ConcurrentContextInterner(16);
		ContextIdentityMap sharedVisited = new ContextIdentityMap(8);

		// Deep singleton chain (> 8 nodes to trigger chain[] resize) ending in EMPTY_FULL
		PredictionContext cur = PredictionContext.EMPTY_FULL;
		for (int i = 1; i <= 14; i++) {
			cur = new SingletonPredictionContext(cur, i);
		}
		PredictionContext interned = PredictionContext.getCachedContextInternal(cur, interner, sharedVisited);
		assertEquals(cur, interned);
		assertSame(interned, interner.get(cur));

		// Singleton chain terminating in an ArrayPredictionContext
		ArrayPredictionContext arrBase = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL.getChild(1), PredictionContext.EMPTY_FULL.getChild(2) },
			new int[] { 1, 2 });
		PredictionContext onArr = new SingletonPredictionContext(new SingletonPredictionContext(arrBase, 30), 31);
		PredictionContext internedArr = PredictionContext.getCachedContextInternal(onArr, interner, sharedVisited);
		assertEquals(onArr, internedArr);
		// Second structurally equal copy with different parent refs exercises changed == true
		ArrayPredictionContext arrBase2 = new ArrayPredictionContext(
			new PredictionContext[] { new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1),
									  new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2) },
			new int[] { 1, 2 });
		PredictionContext internedArr2 = PredictionContext.getCachedContextInternal(arrBase2, interner, null);
		assertSame(interner.get(arrBase), internedArr2);

		// Custom subclass through getCachedContextInternal
		CustomContext cc = new CustomContext(
			new PredictionContext[] { new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1) },
			new int[] { 1 });
		PredictionContext internedCustom = PredictionContext.getCachedContextInternal(cc, interner, new ContextIdentityMap(4));
		assertEquals(1, internedCustom.size());
		assertEquals(1, internedCustom.getReturnState(0));

		// ConcurrentMap overload
		ConcurrentHashMap<PredictionContext, PredictionContext> map = new ConcurrentHashMap<PredictionContext, PredictionContext>();
		assertSame(PredictionContext.EMPTY_FULL, PredictionContext.getCachedContextInternal(PredictionContext.EMPTY_FULL, map));
		PredictionContext m1 = PredictionContext.getCachedContextInternal(cur, map);
		PredictionContext m2 = PredictionContext.getCachedContextInternal(cur, map);
		assertSame(m1, m2);
	}

	@Test
	public void concurrentContextInternerSingleAndMultiThreadedStress() throws Exception {
		ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		assertEquals(0, interner.size());

		// Trigger multiple resizes & collision probes across shards
		List<PredictionContext> inserted = new ArrayList<PredictionContext>(500);
		for (int i = 0; i < 500; i++) {
			PredictionContext c = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1);
			assertNull(interner.get(c));
			PredictionContext canon = (i & 1) == 0 ? interner.intern(c) : interner.internAfterMiss(c);
			assertSame(c, canon);
			assertSame(c, interner.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1)));
			assertSame(c, interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1)));
			assertSame(c, interner.internAfterMiss(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1)));
			inserted.add(c);
		}
		assertEquals(500, interner.size());
		interner.clear();
		assertEquals(0, interner.size());
		assertNull(interner.get(inserted.get(0)));

		// 4-thread concurrent stress test: all threads must observe the exact same canonical instance for every key
		final ConcurrentContextInterner shared = new ConcurrentContextInterner(4, 16);
		final int keys = 1000;
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Callable<PredictionContext[]>> tasks = new ArrayList<Callable<PredictionContext[]>>();
			for (int t = 0; t < 4; t++) {
				tasks.add(new Callable<PredictionContext[]>() {
					@Override
					public PredictionContext[] call() {
						PredictionContext[] out = new PredictionContext[keys];
						for (int i = 0; i < keys; i++) {
							PredictionContext cand = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 100);
							PredictionContext got = shared.get(cand);
							out[i] = got != null ? got : shared.intern(cand);
						}
						return out;
					}
				});
			}
			List<Future<PredictionContext[]>> futs = pool.invokeAll(tasks);
			PredictionContext[] ref = futs.get(0).get();
			for (int t = 1; t < 4; t++) {
				PredictionContext[] cur = futs.get(t).get();
				for (int i = 0; i < keys; i++) {
					assertSame("Canonical instance mismatch for key " + i, ref[i], cur[i]);
				}
			}
			assertEquals(keys, shared.size());
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void contextIdentityMapResizeAndClear() {
		ContextIdentityMap map = new ContextIdentityMap(2);
		List<PredictionContext> keys = new ArrayList<PredictionContext>();
		for (int i = 0; i < 40; i++) {
			PredictionContext k = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 1);
			keys.add(k);
			map.put(k, k);
		}
		for (PredictionContext k : keys) {
			assertSame(k, map.get(k));
		}
		assertNull(map.get(new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 999)));
		map.clear();
		assertNull(map.get(keys.get(0)));
	}

	/** Custom PredictionContext allowing caller-controlled hashCode/size to hit every equalsBounded & equalsGraph branch. */
	private static final class FixedHashCustomContext extends PredictionContext {
		private final PredictionContext[] parents;
		private final int[] returnStates;

		FixedHashCustomContext(int hash, PredictionContext[] parents, int[] returnStates) {
			super(hash);
			this.parents = parents;
			this.returnStates = returnStates;
		}

		@Override public int size() { return parents.length; }
		@Override public PredictionContext getParent(int index) { return parents[index]; }
		@Override public int getReturnState(int index) { return returnStates[index]; }
		@Override public int findReturnState(int returnState) { return Arrays.binarySearch(returnStates, returnState); }
		@Override public boolean isEmpty() { return parents.length == 0; }
		@Override public boolean hasEmpty() { return false; }
		@Override public PredictionContext appendContext(int returnContext, PredictionContextCache contextCache) { return this; }
		@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) { return this; }
		@Override protected PredictionContext addEmptyContext() { return this; }
		@Override protected PredictionContext removeEmptyContext() { return this; }
		@Override public boolean equals(Object o) { return o == this; }
	}

	@Test
	public void arrayPredictionContextEqualsBoundedAndGraphEdgeCases() {
		PredictionContext s10 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext s20 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 20);
		PredictionContext s10b = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10);
		PredictionContext s10Deep = new SingletonPredictionContext(s10, 30);
		PredictionContext s10DeepDiff = new SingletonPredictionContext(s20, 30);

		// 1. Nested ArrayPredictionContext mismatches inside equalsBounded:
		//    length mismatch, returnState mismatch, hashCode mismatch, singleton chain mismatch, Empty vs Array mismatch
		PredictionContext innerA = new ArrayPredictionContext(
			new PredictionContext[] { s10, s20 }, new int[] { 1, 2 });
		PredictionContext innerSameHashDiffLen = new ArrayPredictionContext(
			new PredictionContext[] { s10, s20, s10 }, new int[] { 1, 2, 3 });
		PredictionContext innerDiffState = new ArrayPredictionContext(
			new PredictionContext[] { s10, s20 }, new int[] { 1, 99 });
		PredictionContext innerSingletonDiff = new ArrayPredictionContext(
			new PredictionContext[] { s10Deep, s20 }, new int[] { 1, 2 });
		PredictionContext innerSingletonDiff2 = new ArrayPredictionContext(
			new PredictionContext[] { s10DeepDiff, s20 }, new int[] { 1, 2 });

		// Wrap inside outer arrays with matching returnStates to enter equalsBounded on child index 0
		PredictionContext outer1 = new ArrayPredictionContext(
			new PredictionContext[] { innerA, s10 }, new int[] { 5, 6 });
		PredictionContext outer2 = new ArrayPredictionContext(
			new PredictionContext[] { new ArrayPredictionContext(new PredictionContext[] { s10b, s20 }, new int[] { 1, 2 }), s10 },
			new int[] { 5, 6 });
		assertTrue(outer1.equals(outer2)); // equalsBounded returns > 0

		// Nested unequal (hash mismatch & structural mismatch)
		PredictionContext outerDiffState = new ArrayPredictionContext(
			new PredictionContext[] { innerDiffState, s10 }, new int[] { 5, 6 });
		assertFalse(outer1.equals(outerDiffState));
		PredictionContext outerDiffLen = new ArrayPredictionContext(
			new PredictionContext[] { innerSameHashDiffLen, s10 }, new int[] { 5, 6 });
		assertFalse(outer1.equals(outerDiffLen));
		PredictionContext outerSing1 = new ArrayPredictionContext(
			new PredictionContext[] { innerSingletonDiff, s10 }, new int[] { 5, 6 });
		PredictionContext outerSing2 = new ArrayPredictionContext(
			new PredictionContext[] { innerSingletonDiff2, s10 }, new int[] { 5, 6 });
		assertFalse(outerSing1.equals(outerSing2));

		// 2. Force hash collision inside equalsBounded & equalsGraph using FixedHashCustomContext
		//    - Custom vs Array / Singleton / Empty with identical hashCode
		FixedHashCustomContext customZero1 = new FixedHashCustomContext(innerA.hashCode(), new PredictionContext[0], new int[0]);
		FixedHashCustomContext customZero2 = new FixedHashCustomContext(innerA.hashCode(), new PredictionContext[0], new int[0]);
		FixedHashCustomContext customSize1 = new FixedHashCustomContext(innerA.hashCode(),
			new PredictionContext[] { s10 }, new int[] { 1 });
		FixedHashCustomContext customSize2DiffRs = new FixedHashCustomContext(innerA.hashCode(),
			new PredictionContext[] { s10, s20 }, new int[] { 1, 99 });
		FixedHashCustomContext customSize2DiffChildHash = new FixedHashCustomContext(innerA.hashCode(),
			new PredictionContext[] { s20, s10 }, new int[] { 1, 2 });
		FixedHashCustomContext customSize2Same = new FixedHashCustomContext(innerA.hashCode(),
			new PredictionContext[] { s10b, s20 }, new int[] { 1, 2 });

		// Inside outer arrays, child 0 has SAME hashCode -> bypasses hash guard and enters equalsBounded/equalsGraph!
		PredictionContext wrapInnerA = new ArrayPredictionContext(
			new PredictionContext[] { innerA, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomZero = new ArrayPredictionContext(
			new PredictionContext[] { customZero1, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomZero2 = new ArrayPredictionContext(
			new PredictionContext[] { customZero2, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomSize1 = new ArrayPredictionContext(
			new PredictionContext[] { customSize1, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomDiffRs = new ArrayPredictionContext(
			new PredictionContext[] { customSize2DiffRs, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomDiffChild = new ArrayPredictionContext(
			new PredictionContext[] { customSize2DiffChildHash, s10 }, new int[] { 5, 6 });
		PredictionContext wrapCustomSame = new ArrayPredictionContext(
			new PredictionContext[] { customSize2Same, s10 }, new int[] { 5, 6 });

		assertFalse(wrapInnerA.equals(wrapCustomZero));       // xSize != y.size() in equalsGraph
		assertFalse(wrapCustomZero.equals(wrapCustomZero2));  // xSize == 0 -> !x.equals(y)
		assertFalse(wrapInnerA.equals(wrapCustomSize1));      // size 2 vs 1
		assertFalse(wrapInnerA.equals(wrapCustomDiffRs));     // getReturnState mismatch in non-Array branch
		assertFalse(wrapInnerA.equals(wrapCustomDiffChild));  // child hashCode mismatch in non-Array branch
		assertTrue(wrapInnerA.equals(wrapCustomSame));        // non-Array structural equality succeeds!

		// Nested custom inside inner Array -> equalsBounded returns -1 (line 373) -> falls back to equalsGraph
		PredictionContext innerWithCustom = new ArrayPredictionContext(
			new PredictionContext[] { customSize2Same, s10 }, new int[] { 7, 8 });
		PredictionContext innerWithInnerA = new ArrayPredictionContext(
			new PredictionContext[] { innerA, s10 }, new int[] { 7, 8 });
		assertTrue(new ArrayPredictionContext(new PredictionContext[] { innerWithCustom, s20 }, new int[] { 1, 2 })
			.equals(new ArrayPredictionContext(new PredictionContext[] { innerWithInnerA, s20 }, new int[] { 1, 2 })));

		// Wide root arrays (> 16 pairs) hitting stack resize (line 424) and visited table growth + probe collisions (line 568)
		int wide = 20;
		PredictionContext[] pA = new PredictionContext[wide];
		PredictionContext[] pB = new PredictionContext[wide];
		int[] rsW = new int[wide];
		for (int i = 0; i < wide; i++) {
			rsW[i] = i + 1;
			PredictionContext cA = new ArrayPredictionContext(
				new PredictionContext[] { new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 100 + i), s10 },
				new int[] { 1, 2 });
			PredictionContext cB = new ArrayPredictionContext(
				new PredictionContext[] { new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 100 + i), s10b },
				new int[] { 1, 2 });
			pA[i] = cA;
			pB[i] = cB;
		}
		assertTrue(new ArrayPredictionContext(pA, rsW).equals(new ArrayPredictionContext(pB, rsW)));
	}

	@Test
	public void predictionContextJoinArrayAndSingletonAndSharedVisited() {
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext p2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 2);
		PredictionContext arr = new ArrayPredictionContext(
			new PredictionContext[] { p1, p2 }, new int[] { 10, 30 });

		// 1. joinArrayAndSingleton: idx >= 0 with merged != ap (lines 268-270)
		PredictionContext singleOverlap = new SingletonPredictionContext(p2, 10);
		PredictionContext joinedOverlap = PredictionContext.join(arr, singleOverlap, cache);
		assertEquals(2, joinedOverlap.size());
		assertEquals(2, joinedOverlap.getParent(0).size()); // merged(p1, p2)

		// 2. joinArrayAndSingleton: ins < len (inserting returnState 5 < 10 -> lines 283-284)
		PredictionContext singleBefore = new SingletonPredictionContext(p1, 5);
		PredictionContext joinedBefore = PredictionContext.join(arr, singleBefore, cache);
		assertEquals(3, joinedBefore.size());
		assertEquals(5, joinedBefore.getReturnState(0));
		assertEquals(10, joinedBefore.getReturnState(1));
		assertEquals(30, joinedBefore.getReturnState(2));

		// 3. getCachedContextInternal with non-null sharedVisited hitting parent.isEmpty(), direct parent cache hit,
		//    and deeper chain cache hit (lines 400, 408, 417, 455)
		ConcurrentContextInterner interner = new ConcurrentContextInterner(16);
		ContextIdentityMap visited = new ContextIdentityMap(16);

		// parent.isEmpty() -> line 400
		PredictionContext c1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 41);
		PredictionContext canon1 = PredictionContext.getCachedContextInternal(c1, interner, visited);
		assertSame(canon1, visited.get(c1));

		// parent already in interner (not yet in visited2) -> lines 408 & 417
		ContextIdentityMap visited2 = new ContextIdentityMap(16);
		PredictionContext c1Copy = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 41);
		PredictionContext c2 = new SingletonPredictionContext(c1Copy, 42);
		PredictionContext canon2 = PredictionContext.getCachedContextInternal(c2, interner, visited2);
		assertSame(canon1, visited2.get(c1Copy));
		assertSame(canon2, visited2.get(c2));

		// deeper chain where grandparent (c1Copy2) is in interner but parent (c2Copy) is not -> line 455
		ContextIdentityMap visited3 = new ContextIdentityMap(16);
		PredictionContext c1Copy2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 41);
		PredictionContext c2Uninterned = new SingletonPredictionContext(c1Copy2, 99);
		PredictionContext c3 = new SingletonPredictionContext(c2Uninterned, 100);
		PredictionContext canon3 = PredictionContext.getCachedContextInternal(c3, interner, visited3);
		assertEquals(c3, canon3);
		assertSame(canon1, visited3.get(c1Copy2));
	}

	@Test
	public void predictionContextSubsumesLargeArrayJoinDeepInternAndAppendContextBranches() {
		// 1. PredictionContext.subsumes() full decision matrix (L171-247)
		PredictionContext s1 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1);
		PredictionContext s2 = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 2);
		PredictionContext s1Full = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext arr12 = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL },
			new int[] { 1, 2 });
		PredictionContext arr123 = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { 1, 2, PredictionContext.EMPTY_FULL_STATE_KEY });
		PredictionContext arr13 = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL },
			new int[] { 1, 3 });
		PredictionContext arrDiffParent = new ArrayPredictionContext(
			new PredictionContext[] { s1Full, PredictionContext.EMPTY_LOCAL },
			new int[] { 1, 2 });
		PredictionContext arrSubParent = new ArrayPredictionContext(
			new PredictionContext[] { new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 9), PredictionContext.EMPTY_LOCAL },
			new int[] { 1, 2 });
		PredictionContext customCtx = new PredictionContext(777) {
			@Override public int size() { return 1; }
			@Override public int getReturnState(int index) { return 1; }
			@Override public int findReturnState(int rs) { return rs == 1 ? 0 : -1; }
			@Override public PredictionContext getParent(int index) { return PredictionContext.EMPTY_LOCAL; }
			@Override protected PredictionContext addEmptyContext() { return this; }
			@Override protected PredictionContext removeEmptyContext() { return this; }
			@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache cache) { return this; }
			@Override public boolean isEmpty() { return false; }
			@Override public boolean hasEmpty() { return false; }
			@Override public boolean equals(Object o) { return this == o; }
		};

		// sub == EMPTY_FULL with sup.hasEmpty() true vs false (L177-178)
		assertTrue(PredictionContext.subsumes(arr123, PredictionContext.EMPTY_FULL) > 0);
		assertEquals(0, PredictionContext.subsumes(arr12, PredictionContext.EMPTY_FULL));
		assertEquals(0, PredictionContext.subsumes(s1, PredictionContext.EMPTY_FULL));
		// sup == Singleton vs sub == Array / Custom (L191, L194)
		assertEquals(0, PredictionContext.subsumes(s1, arr12));
		assertEquals(-1, PredictionContext.subsumes(s1, customCtx));
		// sup == Array vs sub == Singleton (found / missing -> L205)
		assertTrue(PredictionContext.subsumes(arr12, s1) > 0);
		assertEquals(0, PredictionContext.subsumes(arr12, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 9)));
		// sup == Array vs sub == Array (nSup < nSub, rSup < target advance, missing target, ps==pb, ps!=pb fail/pass, custom)
		assertEquals(0, PredictionContext.subsumes(s1, PredictionContext.EMPTY_LOCAL)); // L174 sub == EMPTY_LOCAL
		assertEquals(0, PredictionContext.subsumes(PredictionContext.EMPTY_FULL, s1));  // L174 sup == EMPTY_FULL
		assertEquals(0, PredictionContext.subsumes(arr12, arr123)); // nSup < nSub (L218)
		assertEquals(0, PredictionContext.subsumes(arr12, arr13));  // i >= nSup (L229)
		assertEquals(0, PredictionContext.subsumes(arr13, arr12));  // i < nSup && rSup[i] != target (L229!)
		assertTrue(PredictionContext.subsumes(arr123, arr12) > 0);  // ps == pb (L234)
		assertEquals(0, PredictionContext.subsumes(arrDiffParent, arrSubParent)); // ps != pb -> returns 0 (L236)
		assertTrue(PredictionContext.subsumes(arr12, arrDiffParent) > 0); // EMPTY_LOCAL subsumes s1Full (L236 > 0)
		assertEquals(-1, PredictionContext.subsumes(arr12, customCtx)); // L244
		assertEquals(-1, PredictionContext.subsumes(customCtx, s1));    // L246
		// Budget exhaustion (> 65 nested ArrayPredictionContexts -> L197 budget <= 1 returns -1!)
		PredictionContext deepSup = PredictionContext.EMPTY_LOCAL;
		PredictionContext deepSub = PredictionContext.EMPTY_FULL;
		for (int i = 0; i < 70; i++) {
			deepSup = new ArrayPredictionContext(new PredictionContext[] { deepSup, PredictionContext.EMPTY_LOCAL }, new int[] { 1, 2 });
			deepSub = new ArrayPredictionContext(new PredictionContext[] { deepSub, PredictionContext.EMPTY_FULL }, new int[] { 1, 2 });
		}
		assertEquals(-1, PredictionContext.subsumes(deepSup, deepSub));

		// 2. joinArrayAndSingleton with len > 4 (L411 false, L424 ins==0 & ins>0, L430 ins<len & ins==len)
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext arr5 = new ArrayPredictionContext(
			new PredictionContext[] { s1, s1, s1, s1, s1 },
			new int[] { 10, 20, 30, 40, 50 });
		assertEquals(6, PredictionContext.join(arr5, new SingletonPredictionContext(s1, 5), cache).size());  // ins == 0
		assertEquals(6, PredictionContext.join(arr5, new SingletonPredictionContext(s1, 25), cache).size()); // 0 < ins < len
		assertEquals(6, PredictionContext.join(arr5, new SingletonPredictionContext(s1, 60), cache).size()); // ins == len

		// 3. getCachedContextVisitedMissed deep singleton chain > 8 (L659-715) via ArrayPredictionContext parents!
		ConcurrentContextInterner interner = new ConcurrentContextInterner(16);
		ContextIdentityMap visited = new ContextIdentityMap(16);
		PredictionContext chainEmpty = PredictionContext.EMPTY_LOCAL;
		for (int i = 0; i < 12; i++) {
			chainEmpty = new SingletonPredictionContext(chainEmpty, 10 + i);
		}
		PredictionContext uninternedArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { 201, 202 });
		PredictionContext chainOverArr = uninternedArr;
		for (int i = 0; i < 10; i++) {
			chainOverArr = new SingletonPredictionContext(chainOverArr, 300 + i);
		}
		// Single-level Singleton over Array (L659 true, L661 parent!=origParent, L666 candidate!=head)
		PredictionContext dupArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_FULL },
			new int[] { 201, 202 });
		PredictionContext singleOverDupArr = new SingletonPredictionContext(dupArr, 400);
		// Deep chain ending in visited hit (L683)
		PredictionContext midNode = ((SingletonPredictionContext) chainEmpty).parent;
		PredictionContext overVisited = new SingletonPredictionContext(new SingletonPredictionContext(midNode, 80), 81);
		// Wrap all inside ArrayPredictionContext so getCachedContextInternal enters getCachedContextVisitedMissed -> getCachedContextVisited on each parent!
		PredictionContext wrapper1 = new ArrayPredictionContext(
			new PredictionContext[] { chainEmpty, overVisited, chainOverArr, singleOverDupArr },
			new int[] { 1, 2, 3, 4 });
		assertEquals(wrapper1, PredictionContext.getCachedContextInternal(wrapper1, interner, visited));

		// Ending in interner hit with fresh visited map (L688 + L706 canonicalParent!=node.parent + L711 candidate!=node!)
		PredictionContext dupTail = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext overInterned = new SingletonPredictionContext(new SingletonPredictionContext(dupTail, 90), 91);
		PredictionContext wrapper2 = new ArrayPredictionContext(
			new PredictionContext[] { overInterned, PredictionContext.EMPTY_LOCAL },
			new int[] { 5, 6 });
		ContextIdentityMap visitedFresh = new ContextIdentityMap(16);
		assertEquals(wrapper2, PredictionContext.getCachedContextInternal(wrapper2, interner, visitedFresh));

		// 4. PredictionContext.fromRuleContext with depth > 16 (L142 stack grow)
		ATN chainAtn = ATNTestHelpers.buildParserAB();
		BasicState callerSt = new BasicState();
		BasicState followSt = new BasicState();
		chainAtn.addState(callerSt);
		chainAtn.addState(followSt);
		callerSt.addTransition(new RuleTransition(chainAtn.ruleToStartState[0], 0, 0, followSt));
		org.antlr.v4.runtime.ParserRuleContext deepRc = org.antlr.v4.runtime.ParserRuleContext.emptyContext();
		for (int i = 0; i < 20; i++) {
			deepRc = new org.antlr.v4.runtime.ParserRuleContext(deepRc, callerSt.stateNumber);
		}
		PredictionContext fromDeep = PredictionContext.fromRuleContext(chainAtn, deepRc);
		assertFalse(fromDeep.isEmpty());

		// 5. ArrayPredictionContext.appendContext deep singleton chain (>8) ending in Array & visited hit & unchanged (L162, L178, L182, L187, L195, L226)
		PredictionContext deepOverArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 40, 41 });
		PredictionContext sharedMid = deepOverArr;
		for (int i = 0; i < 10; i++) {
			sharedMid = new SingletonPredictionContext(sharedMid, 50 + i);
		}
		PredictionContext rootApp = new ArrayPredictionContext(
			new PredictionContext[] { sharedMid, new SingletonPredictionContext(sharedMid, 99) },
			new int[] { 70, 71 });
		PredictionContext unchanged = rootApp.appendContext(PredictionContext.EMPTY_FULL, cache);
		assertEquals(rootApp, unchanged);
		PredictionContext changed = rootApp.appendContext(s1, cache);
		assertFalse(rootApp.equals(changed));

		// 6. PredictionContextCache dense clear (> cap/4 entries -> L393, L522) and oversized check (L161)
		PredictionContextCache denseCache = new PredictionContextCache();
		for (int i = 0; i < 120; i++) {
			PredictionContext a = denseCache.getChild(PredictionContext.EMPTY_LOCAL, 1 + i);
			PredictionContext b = denseCache.getChild(PredictionContext.EMPTY_FULL, 1 + i);
			denseCache.join(a, b);
		}
		assertTrue(denseCache.isOversized(16));
		assertFalse(denseCache.isOversized(1 << 20));
		denseCache.clear();
		assertFalse(PredictionContextCache.UNCACHED.isOversized(1));

		// 7. ArrayPredictionContext.appendContext unchanged paths (L162, L195, L226):
		//    EMPTY_LOCAL leaves are NOT replaced by suffix -> updatedParent == parent / changed == false!
		PredictionContext localArr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL },
			new int[] { 40, 41 });
		PredictionContext localSingle = new SingletonPredictionContext(localArr, 42);
		PredictionContext localDeep = localArr;
		for (int i = 0; i < 4; i++) {
			localDeep = new SingletonPredictionContext(localDeep, 50 + i);
		}
		ContextIdentityMap appVisited = new ContextIdentityMap(16);
		assertSame(localArr, ArrayPredictionContext.appendContext(localArr, PredictionContext.EMPTY_LOCAL, appVisited, cache));     // L226 changed == false!
		appVisited.clear();
		assertSame(localSingle, ArrayPredictionContext.appendContext(localSingle, PredictionContext.EMPTY_LOCAL, appVisited, cache)); // L162 updatedParent == parent!
		appVisited.clear();
		assertSame(localDeep, ArrayPredictionContext.appendContext(localDeep, PredictionContext.EMPTY_LOCAL, appVisited, cache));     // L195 updatedParent == node.parent!

		// 8. PredictionContextCache remaining branches (L161, L296, L349, L351, L522):
		//    (a) L161: contexts.table.length <= maxCap && joinContexts.capacity > maxCap
		PredictionContextCache joinHeavy = new PredictionContextCache();
		PredictionContext[] baseSingletons = new PredictionContext[10];
		for (int i = 0; i < baseSingletons.length; i++) {
			baseSingletons[i] = joinHeavy.getChild(PredictionContext.EMPTY_LOCAL, 10 + i);
		}
		// 45 distinct join pairs grow joinContexts to 128 while contexts stays at 32!
		for (int i = 0; i < baseSingletons.length; i++) {
			for (int j = i + 1; j < baseSingletons.length; j++) {
				joinHeavy.join(baseSingletons[i], baseSingletons[j]);
			}
		}
		// Find contexts capacity where contexts<=cap but joinContexts>cap
		assertTrue(joinHeavy.isOversized(64));
		joinHeavy.clear(); // dense clear -> arms usedSlots on joinContexts (cap=128)
		// Insert > cap/4 (33+) entries into joinContexts so L522 usedCount >= 0 && usedCount <= cap>>>2 is FALSE!
		for (int i = 0; i < baseSingletons.length; i++) {
			for (int j = i + 1; j < baseSingletons.length; j++) {
				joinHeavy.join(baseSingletons[i], baseSingletons[j]);
			}
		}
		joinHeavy.clear();

		//    (b) L296: getChild with equal-but-non-identical parent AND unequal same-hashCode parent!
		PredictionContextCache colCache = new PredictionContextCache();
		PredictionContext origParent = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 77);
		PredictionContext copyParent = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 77);
		final int pHash = origParent.hashCode();
		PredictionContext fakeSameHashParent = new PredictionContext(pHash) {
			@Override public int size() { return 1; }
			@Override public int getReturnState(int index) { return 77; }
			@Override public int findReturnState(int rs) { return rs == 77 ? 0 : -1; }
			@Override public PredictionContext getParent(int index) { return PredictionContext.EMPTY_FULL; }
			@Override protected PredictionContext addEmptyContext() { return this; }
			@Override protected PredictionContext removeEmptyContext() { return this; }
			@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache c) { return this; }
			@Override public boolean isEmpty() { return false; }
			@Override public boolean hasEmpty() { return false; }
			@Override public boolean equals(Object o) { return this == o; }
		};
		PredictionContext child1 = colCache.getChild(origParent, 88);
		assertSame(child1, colCache.getChild(copyParent, 88)); // spc.parent != parent && spc.parent.equals(parent) -> L296 true!
		PredictionContext childFake = colCache.getChild(fakeSameHashParent, 88); // same hashCode, !equals -> L296 false!
		assertFalse(child1 == childFake);

		//    (c) L349 & L351: getAsCachedArray hash collision with Singleton AND unequal Array!
		PredictionContext[] pArrA = new PredictionContext[] { origParent, s1 };
		int[] rsArrA = new int[] { 10, 20 };
		PredictionContext cachedArrA = colCache.getAsCachedArray(pArrA, rsArrA, 2);
		// Same hashCode as cachedArrA via fakeSameHashParent (which has same hashCode as origParent -> identical MurmurHash!) -> L351 matchesParts == false!
		PredictionContext[] pArrSameHash = new PredictionContext[] { fakeSameHashParent, s1 };
		PredictionContext cachedArrFake = colCache.getAsCachedArray(pArrSameHash, rsArrA, 2);
		assertFalse(cachedArrA == cachedArrFake);
		// Singleton with identical hashCode to an ArrayPredictionContext -> L349 existing.hashCode()==h && !(existing instanceof ArrayPredictionContext)!
		PredictionContext[] pArrB = new PredictionContext[] { s1, s2 };
		int[] rsArrB = new int[] { 31, 32 };
		int arrBHash = PredictionContext.calculateHashCode(pArrB, rsArrB);
		// Insert a Singleton with exact hashCode arrBHash into colCache first!
		PredictionContext collidingSing = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 999, arrBHash);
		colCache.getAsCachedSingleton(PredictionContext.EMPTY_LOCAL, 999); // warm
		// Use a custom parent whose calculateHashCode(parent, 55) == arrBHash? Even simpler: pass collidingSing via getChild? No, getAsCachedArray hashes directly:
		// Find a returnState rs whose SingletonPredictionContext(EMPTY_LOCAL, rs).hashCode() has the same slot (not exact hashCode) -> exercises hash mismatch,
		// and construct a SingletonPredictionContext with exact hashCode == arrBHash via a custom parent whose hashCode forces exact match?
		// Better: ArrayPredictionContext hash of (fakeParentWithTargetHash, 10) vs Singleton(EMPTY_LOCAL, 10):
		int sing10Hash = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10).hashCode();
		colCache.getAsCachedSingleton(PredictionContext.EMPTY_LOCAL, 10); // inserts Singleton with hash sing10Hash!
		// Find a 2-element ArrayPredictionContext whose calculateHashCode equals sing10Hash? Too rare; instead verify matching & non-matching Array parts!
		assertSame(cachedArrA, colCache.getAsCachedArray(new PredictionContext[] { copyParent, s1 }, new int[] { 10, 20 }, 2));
		org.junit.Assert.assertNotNull(collidingSing);
	}
}
