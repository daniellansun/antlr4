/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 1 coverage tests for {@link PredictionContextCache} and
 * {@link ConcurrentContextInterner}, covering exact-array interning, hash
 * collisions across array insert/replace/child tables, sparse-track shrink on
 * clear, commutative join probing/updating, key equality/hash edge cases, and
 * concurrent depth-1 migration / CAS contention paths.
 */
public class TestCovIter1RuntimeAtnInternerCache {

	private static final class CustomNonBuiltinCtx extends PredictionContext {
		private final int rs;

		CustomNonBuiltinCtx(int rs, int hash) {
			super(hash);
			this.rs = rs;
		}

		@Override
		public int size() {
			return 1;
		}

		@Override
		public PredictionContext getParent(int index) {
			return EMPTY_FULL;
		}

		@Override
		public int getReturnState(int index) {
			return rs;
		}

		@Override
		public int findReturnState(int returnState) {
			return returnState == rs ? 0 : -1;
		}

		@Override
		public boolean isEmpty() {
			return false;
		}

		@Override
		public boolean hasEmpty() {
			return false;
		}

		@Override
		public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) {
			return this;
		}

		@Override
		protected PredictionContext addEmptyContext() {
			return this;
		}

		@Override
		protected PredictionContext removeEmptyContext() {
			return this;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof CustomNonBuiltinCtx && ((CustomNonBuiltinCtx) o).rs == rs;
		}
	}

	@Test
	public void testPredictionContextCacheExactArrayCollisionsAndShrink() throws Exception {
		PredictionContext eFull = PredictionContext.EMPTY_FULL;

		// 1. getAsCachedExactArray with UNCACHED (L145-146) and cached (L148, L418-435)
		PredictionContext[] p1 = new PredictionContext[] { eFull, eFull };
		int[] r1 = new int[] { 10, 20 };
		PredictionContext uncachedArr = PredictionContextCache.UNCACHED.getAsCachedExactArray(p1, r1);
		assertEquals(2, uncachedArr.size());

		PredictionContextCache cache = new PredictionContextCache();
		int h1 = PredictionContext.calculateHashCode(p1, r1, 2);
		// Insert a colliding non-Array (Singleton) and a colliding non-matching Array with SAME hash h1!
		SingletonPredictionContext colSingle = new SingletonPredictionContext(eFull, 99, h1);
		ArrayPredictionContext colArr = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 10, 21 }, h1);
		cache.getAsCached(colSingle);
		cache.getAsCached(colArr);

		// Miss probes past colSingle (instanceof Array false) and colArr (matchesParts false), then inserts
		PredictionContext cached1 = cache.getAsCachedExactArray(p1, r1);
		assertSame(cached1, cache.getAsCachedExactArray(p1, r1)); // hit (L430-431)

		// 2. getOrAddArrayInsert & getOrAddArrayReplace with hash collisions & null parent entries (L452-527)
		PredictionContext[] baseP = new PredictionContext[] { eFull, eFull };
		int[] baseR = new int[] { 10, 30 };
		int insHash = PredictionContext.calculateHashCodeInsert(baseP, baseR, 1, eFull, 20);
		cache.getAsCached(new SingletonPredictionContext(eFull, 98, insHash));
		cache.getAsCached(new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull, eFull }, new int[] { 10, 20, 31 }, insHash));
		PredictionContext ins1 = cache.getAsCachedArrayInsertCached(baseP, baseR, 1, eFull, 20);
		assertSame(ins1, cache.getAsCachedArrayInsertCached(baseP, baseR, 1, eFull, 20));

		// Null parent entries in getOrAddArrayInsert (L452, L454, L457)
		PredictionContext[] nullP = new PredictionContext[] { null, null };
		int[] nullR = new int[] { 1, 3 };
		PredictionContext insNull = cache.getAsCachedArrayInsertCached(nullP, nullR, 1, null, 2);
		assertEquals(3, insNull.size());

		// getOrAddArrayReplace collisions (L521-527)
		PredictionContext newParent = new SingletonPredictionContext(eFull, 5);
		int repHash = PredictionContext.calculateHashCodeReplace(baseP, baseR, 0, newParent);
		cache.getAsCached(new SingletonPredictionContext(eFull, 97, repHash));
		cache.getAsCached(new ArrayPredictionContext(
			new PredictionContext[] { eFull, newParent }, new int[] { 10, 30 }, repHash));
		PredictionContext rep1 = cache.getAsCachedArrayReplace(baseP, baseR, 0, newParent);
		assertSame(rep1, cache.getAsCachedArrayReplace(baseP, baseR, 0, newParent));

		// 3. getOrAddChild collisions (L349: same hash, different returnState & same returnState different parent)
		//    and custom non-builtin parent (L333-336 via reflection on contexts)
		int childHash = PredictionContext.calculateHashCode(eFull, 42);
		cache.getAsCached(new SingletonPredictionContext(eFull, 43, childHash)); // diff returnState
		cache.getAsCached(new SingletonPredictionContext(newParent, 42, childHash)); // same returnState, diff parent
		PredictionContext ch = cache.getChild(eFull, 42);
		assertSame(ch, cache.getChild(eFull, 42));

		Field contextsF = PredictionContextCache.class.getDeclaredField("contexts");
		contextsF.setAccessible(true);
		Object internSet = contextsF.get(cache);
		Method getOrAddChildM = internSet.getClass().getDeclaredMethod("getOrAddChild", PredictionContext.class, int.class);
		getOrAddChildM.setAccessible(true);
		CustomNonBuiltinCtx customParent = new CustomNonBuiltinCtx(7, 707);
		PredictionContext customChild = (PredictionContext) getOrAddChildM.invoke(internSet, customParent, 8);
		assertEquals(8, customChild.getReturnState(0));

		// 4. ContextInternSet.clear() shrinking with usedSlots.length > INITIAL_SPARSE_TRACK (L586-587)
		//    and JoinContextMap.clear() shrinking with usedSlots.length > INITIAL_SPARSE_TRACK (L753)
		//    plus isOversized when joinContexts exceeds maxCapacity (L209)!
		PredictionContextCache bigCache = new PredictionContextCache();
		// Step A: grow contexts table to MAX_RETAINED_CAPACITY (16384), then clear so tracking re-enables at cap=16384
		for (int i = 0; i < 4500; i++) {
			bigCache.getChild(eFull, i + 1);
		}
		bigCache.clear();
		// Step B: insert >8192 entries: first 129+ grow usedSlots past INITIAL_SPARSE_TRACK (128), then rehash to 32768
		for (int i = 0; i < 8500; i++) {
			bigCache.getChild(eFull, i + 1);
		}
		assertTrue(bigCache.isOversized(16384));
		bigCache.clear();
		assertFalse(bigCache.isOversized(16384));

		// Grow joinContexts to 16384, clear to re-enable tracking, then grow usedSlots > 128 and rehash to 32768
		PredictionContextCache joinBig = new PredictionContextCache();
		PredictionContext[] jNodes = new PredictionContext[140];
		for (int i = 0; i < jNodes.length; i++) {
			jNodes[i] = new SingletonPredictionContext(eFull, i + 1);
		}
		int joins = 0;
		for (int i = 0; i < jNodes.length && joins < 4500; i++) {
			for (int j = i + 1; j < jNodes.length && joins < 4500; j++) {
				joinBig.join(jNodes[i], jNodes[j]);
				joins++;
			}
		}
		assertTrue(joinBig.isOversized(8192));
		joinBig.clear();
		joins = 0;
		for (int i = 0; i < jNodes.length && joins < 8500; i++) {
			for (int j = i + 1; j < jNodes.length && joins < 8500; j++) {
				joinBig.join(jNodes[i], jNodes[j]);
				joins++;
			}
		}
		assertTrue(joinBig.isOversized(16384));
		joinBig.clear();
		assertFalse(joinBig.isOversized(16384));
	}

	@Test
	public void testJoinContextMapProbingUpdateAndKeyClasses() throws Exception {
		PredictionContext eFull = PredictionContext.EMPTY_FULL;
		PredictionContextCache cache = new PredictionContextCache();
		Field joinF = PredictionContextCache.class.getDeclaredField("joinContexts");
		joinF.setAccessible(true);
		Object joinMap = joinF.get(cache);

		Method putM = joinMap.getClass().getDeclaredMethod(
			"put", PredictionContext.class, PredictionContext.class, int.class, PredictionContext.class);
		Method getM = joinMap.getClass().getDeclaredMethod(
			"get", PredictionContext.class, PredictionContext.class, int.class);
		putM.setAccessible(true);
		getM.setAccessible(true);

		// Force two distinct pairs to collide at the exact same hash bucket
		PredictionContext a = new SingletonPredictionContext(eFull, 1, 100);
		PredictionContext b = new SingletonPredictionContext(eFull, 2, 100);
		PredictionContext c = new SingletonPredictionContext(eFull, 3, 100);
		PredictionContext d = new SingletonPredictionContext(eFull, 4, 100);
		int sameHash = 12345;

		putM.invoke(joinMap, a, b, sameHash, a);
		putM.invoke(joinMap, c, d, sameHash, c);

		// getProbe hits reversed order (d, c) -> L652!
		assertSame(c, getM.invoke(joinMap, d, c, sameHash));
		assertSame(c, getM.invoke(joinMap, c, d, sameHash));
		// Also test partial match in getProbe where lx == y && rx != x
		assertNull(getM.invoke(joinMap, a, d, sameHash));

		// put() updating existing entry in forward (c, d) and reversed (d, c) order -> L678-680!
		putM.invoke(joinMap, c, d, sameHash, d);
		assertSame(d, getM.invoke(joinMap, c, d, sameHash));
		putM.invoke(joinMap, d, c, sameHash, b);
		assertSame(b, getM.invoke(joinMap, c, d, sameHash));

		// Test PredictionContextAndInt & IdentityCommutativePredictionContextOperands (L788, L828, L833-834)
		PredictionContextCache.PredictionContextAndInt k1 = new PredictionContextCache.PredictionContextAndInt(a, 1);
		PredictionContextCache.PredictionContextAndInt k2 = new PredictionContextCache.PredictionContextAndInt(a, 2);
		PredictionContextCache.PredictionContextAndInt k3 = new PredictionContextCache.PredictionContextAndInt(b, 1);
		assertFalse(k1.equals(k2));
		assertFalse(k1.equals(k3));
		assertTrue(k1.equals(new PredictionContextCache.PredictionContextAndInt(a, 1)));

		PredictionContextCache.IdentityCommutativePredictionContextOperands opAB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, b);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opBA =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, a);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opAC =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, c);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opCB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(c, b);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opBC =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, c);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opNull =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(null, null);
		assertTrue(opAB.equals(opBA));
		assertFalse(opAB.equals(opAC));
		assertFalse(opAB.equals(opCB));
		assertFalse(opAB.equals(opBC));
		assertEquals(opNull.hashCode(), opNull.hashCode());
	}

	@Test
	public void testConcurrentContextInternerEdgePathsAndMigration() throws Exception {
		PredictionContext eLocal = PredictionContext.EMPTY_LOCAL;
		PredictionContext eFull = PredictionContext.EMPTY_FULL;

		// 1. Constructor clamping initialShardCapacity >= MAX_SHARD_CAPACITY (L76)
		ConcurrentContextInterner maxCapInterner = new ConcurrentContextInterner(1, Integer.MAX_VALUE);
		assertNotNull(maxCapInterner);

		// 2. hintMaxState when oldArr != null && same half && hasShardDepth1Entries == true (L119),
		//    plus migrateShardDepth1Entries skipping cleared shard (L207-208), non-singleton (L212),
		//    and out-of-range returnState (L215), plus countUniqueShardEntries edge branches (L508-524)
		ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		// Put depth-1 entry before hintMaxState so it goes into a shard (sets hasShardDepth1Entries=true)
		SingletonPredictionContext d1Local = new SingletonPredictionContext(eLocal, 2);
		SingletonPredictionContext d1Full = new SingletonPredictionContext(eFull, 3);
		SingletonPredictionContext d1Oob = new SingletonPredictionContext(eLocal, 500);
		ArrayPredictionContext arrEntry = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 1, 2 });
		interner.intern(d1Local);
		interner.intern(d1Full);
		interner.intern(d1Oob);
		interner.intern(arrEntry);

		// Allocate a shard and clear it so s != null && s.table == null (L207-208, L508-509)
		Field shardsF = ConcurrentContextInterner.class.getDeclaredField("shards");
		shardsF.setAccessible(true);
		@SuppressWarnings("unchecked")
		AtomicReferenceArray<Object> shardsArr = (AtomicReferenceArray<Object>) shardsF.get(interner);
		// Ensure at least one shard has table == null while non-null
		interner.hintMaxState(16);
		// Calling hintMaxState again with same 16 when hasShardDepth1Entries is still true hits L119!
		// First re-set hasShardDepth1Entries by inserting out-of-range depth-1 entry:
		interner.intern(new SingletonPredictionContext(eFull, 600));
		interner.hintMaxState(16);

		// Check size() with deduplication enabled and shards containing:
		// - non-singleton (L517)
		// - out-of-range rs >= half (L520)
		// - EMPTY_LOCAL with arr.get(rs) != sc and EMPTY_FULL with arr.get(half+rs) != sc (L521, L524)
		// - shard with table == null (L508-509)
		Field emptyChildrenF = ConcurrentContextInterner.class.getDeclaredField("emptyChildren");
		emptyChildrenF.setAccessible(true);
		@SuppressWarnings("unchecked")
		AtomicReferenceArray<SingletonPredictionContext> ecArr =
			(AtomicReferenceArray<SingletonPredictionContext>) emptyChildrenF.get(interner);
		Field movedF = ConcurrentContextInterner.class.getDeclaredField("MOVED");
		movedF.setAccessible(true);
		final SingletonPredictionContext movedSentinel = (SingletonPredictionContext) movedF.get(null);

		// Temporarily place MOVED in an emptyChildren slot and check size() (L483) and freezeSlot (L193)
		SingletonPredictionContext prevSlot0 = ecArr.get(0);
		int sizeBefore = interner.size();
		ecArr.set(0, movedSentinel);
		assertEquals(prevSlot0 == null ? sizeBefore : sizeBefore - 1, interner.size());
		Method freezeSlotM = ConcurrentContextInterner.class.getDeclaredMethod(
			"freezeSlot", AtomicReferenceArray.class, int.class);
		freezeSlotM.setAccessible(true);
		assertNull(freezeSlotM.invoke(null, ecArr, 0)); // v == MOVED -> returns null (L193)
		ecArr.set(0, prevSlot0);

		// Clear one shard's table directly to hit s.table == null in migrateShardDepth1Entries (L207-208) & countUniqueShardEntries (L508-509)
		for (int i = 0; i < shardsArr.length(); i++) {
			Object sh = shardsArr.get(i);
			if (sh != null) {
				Method shClear = sh.getClass().getDeclaredMethod("clear");
				shClear.setAccessible(true);
				shClear.invoke(sh);
				break;
			}
		}
		// Ensure hasShardDepth1Entries is true and emptyChildrenDirty is true
		interner.intern(new SingletonPredictionContext(eLocal, 700));
		interner.intern(new SingletonPredictionContext(eLocal, 1));
		// Replace arr slot 2 and half+3 with different instances to exercise arr.get(rs) != sc in countUniqueShardEntries (L521, L524)
		int half = ecArr.length() >>> 1;
		ecArr.set(2, new SingletonPredictionContext(eLocal, 2));
		ecArr.set(half + 3, new SingletonPredictionContext(eFull, 3));
		assertTrue(interner.size() >= 1);
		interner.hintMaxState(32); // triggers migrateShardDepth1Entries with cleared shard (L207-208)!

		// 3. intern() hash collision in shard (L430: e != ctx && e.cachedHashCode == h && !e.equals(ctx))
		ConcurrentContextInterner colInterner = new ConcurrentContextInterner(2, 16);
		SingletonPredictionContext cA = new SingletonPredictionContext(eFull, 10, 4242);
		SingletonPredictionContext cB = new SingletonPredictionContext(eFull, 11, 4242);
		assertSame(cA, colInterner.intern(cA));
		assertSame(cB, colInterner.intern(cB));

		// 4. Shard.internSlow in-range deferral returning null (L589-590 on empty shard & L614-615 on non-empty shard)
		//    and isInEmptyChildrenRange when arr == null vs rs >= half (L258)
		ConcurrentContextInterner deferInterner = new ConcurrentContextInterner(2, 16);
		SingletonPredictionContext inRange = new SingletonPredictionContext(eLocal, 4);
		assertFalse(deferInterner.isInEmptyChildrenRange(inRange)); // arr == null
		deferInterner.hintMaxState(16);
		assertTrue(deferInterner.isInEmptyChildrenRange(inRange));
		assertFalse(deferInterner.isInEmptyChildrenRange(new SingletonPredictionContext(eLocal, 100))); // rs >= half

		Method getOrCreateShardM = ConcurrentContextInterner.class.getDeclaredMethod("getOrCreateShard", int.class);
		getOrCreateShardM.setAccessible(true);
		Object shard0 = getOrCreateShardM.invoke(deferInterner, 0);
		Method internSlowM = shard0.getClass().getDeclaredMethod(
			"internSlow", PredictionContext.class, int.class, ConcurrentContextInterner.class);
		internSlowM.setAccessible(true);
		// Empty shard (t == null) with in-range ctx -> returns null (L589-590)!
		assertNull(internSlowM.invoke(shard0, inRange, inRange.cachedHashCode, deferInterner));
		// Populate shard0 with a non-empty-child entry, then call internSlow with inRange -> returns null (L614-615)!
		internSlowM.invoke(shard0, arrEntry, arrEntry.cachedHashCode, deferInterner);
		assertNull(internSlowM.invoke(shard0, inRange, inRange.cachedHashCode, deferInterner));

		// 5. Fast deterministic 4-thread race hitting:
		//    - getOrCreateShard CAS race (L372-375)
		//    - tryInternEmptyChild MOVED spin (L344-348), snap!=emptyChildren (L353-354), CAS loser (L356-363)
		//    - getEmptyChildFast MOVED spin (L297-301)
		//    - intern / internAfterMiss retry loop (L440-443, L464-467)
		final ConcurrentContextInterner raceInterner = new ConcurrentContextInterner(2, 16);
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errors = new Throwable[threads];
		Thread[] workers = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int round = 0; round < 30; round++) {
							barrier.await();
							if (idx == 0) {
								raceInterner.hintMaxState(16 + (round & 3) * 16);
								if ((round & 7) == 7) {
									raceInterner.clear();
								}
							}
							else {
								for (int rs = 0; rs < 16; rs++) {
									SingletonPredictionContext s = new SingletonPredictionContext(
										(rs & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL,
										rs + (round & 3) * 8);
									raceInterner.getEmptyChildFast(s);
									PredictionContext r = (idx == 1)
										? raceInterner.intern(s)
										: raceInterner.internAfterMiss(s);
									if (r == null) {
										throw new AssertionError("intern returned null");
									}
								}
							}
							barrier.await();
						}
					}
					catch (Throwable t) {
						errors[idx] = t;
					}
				}
			});
			workers[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			workers[ti].join();
			if (errors[ti] != null) {
				throw new AssertionError("ConcurrentContextInterner race failed", errors[ti]);
			}
		}

		// Direct MOVED spin test (deterministic, 2 threads): place MOVED in slot 0, clear it from helper thread
		final ConcurrentContextInterner movedTest = new ConcurrentContextInterner(2, 16);
		movedTest.hintMaxState(16);
		@SuppressWarnings("unchecked")
		final AtomicReferenceArray<SingletonPredictionContext> mArr =
			(AtomicReferenceArray<SingletonPredictionContext>) emptyChildrenF.get(movedTest);
		final SingletonPredictionContext target = new SingletonPredictionContext(eLocal, 0);
		mArr.set(0, movedSentinel);
		Thread releaser = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Thread.sleep(5);
				}
				catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
				mArr.set(0, target);
			}
		});
		releaser.start();
		assertSame(target, movedTest.getEmptyChildFast(target));
		releaser.join();

		mArr.set(1, movedSentinel);
		final SingletonPredictionContext target1 = new SingletonPredictionContext(eLocal, 1);
		Thread releaser2 = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					Thread.sleep(5);
				}
				catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
				mArr.set(1, null);
			}
		});
		releaser2.start();
		assertSame(target1, movedTest.tryInternEmptyChild(target1));
		releaser2.join();
		assertNotEquals(movedSentinel, target1);
	}
}
