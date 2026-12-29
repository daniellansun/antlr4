/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.getStaticField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Single-threaded, edge-path, migration, and multi-threaded concurrency tests
 * for {@link ConcurrentContextInterner}.
 */
public class TestConcurrentContextInterner {

	@Test
	public void singleThreadedResizeCollisionsClearAndSizeTiers() {
		ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		assertEquals(0, interner.size());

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

		// Constructor clamping and all forATN size tiers
		ConcurrentContextInterner clampedMax = new ConcurrentContextInterner(1, Integer.MAX_VALUE);
		assertEquals(0, clampedMax.size());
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

		// Hash collision in shard (same cachedHashCode, unequal keys)
		ConcurrentContextInterner colInterner = new ConcurrentContextInterner(2, 16);
		SingletonPredictionContext cA = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 10, 4242);
		SingletonPredictionContext cB = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11, 4242);
		assertSame(cA, colInterner.intern(cA));
		assertSame(cB, colInterner.intern(cB));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void depth1MigrationFreezeSlotDeferralAndMovedSpin() throws Exception {
		PredictionContext eLocal = PredictionContext.EMPTY_LOCAL;
		PredictionContext eFull = PredictionContext.EMPTY_FULL;

		// Seed depth-1 (local, full, out-of-range) and non-singleton entries before hintMaxState
		ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		ArrayPredictionContext arrEntry = new ArrayPredictionContext(new PredictionContext[] { eFull, eFull }, new int[] { 1, 2 });
		interner.intern(new SingletonPredictionContext(eLocal, 2));
		interner.intern(new SingletonPredictionContext(eFull, 3));
		interner.intern(new SingletonPredictionContext(eLocal, 500));
		interner.intern(arrEntry);

		interner.hintMaxState(16);
		// Second hintMaxState with same half while hasShardDepth1Entries is true
		interner.intern(new SingletonPredictionContext(eFull, 600));
		interner.hintMaxState(16);

		// Deterministic size() with hasShardDepth1Entries && emptyChildren != null && emptyChildrenDirty == false (half == 0)
		ConcurrentContextInterner cleanEc = new ConcurrentContextInterner(2, 16);
		cleanEc.hintMaxState(16);
		cleanEc.intern(new SingletonPredictionContext(eFull, 500));
		assertEquals(1, cleanEc.size());

		AtomicReferenceArray<Object> shardsArr = (AtomicReferenceArray<Object>) getField(interner, "shards");
		AtomicReferenceArray<SingletonPredictionContext> ecArr =
			(AtomicReferenceArray<SingletonPredictionContext>) getField(interner, "emptyChildren");
		SingletonPredictionContext movedSentinel =
			(SingletonPredictionContext) getStaticField(ConcurrentContextInterner.class, "MOVED");

		// MOVED sentinel in emptyChildren -> size() & freezeSlot returning null
		SingletonPredictionContext prev0 = ecArr.get(0);
		int sizeBefore = interner.size();
		ecArr.set(0, movedSentinel);
		assertEquals(prev0 == null ? sizeBefore : sizeBefore - 1, interner.size());
		assertNull(invokeStatic(ConcurrentContextInterner.class, "freezeSlot",
			new Class<?>[] { AtomicReferenceArray.class, int.class }, ecArr, 0));
		ecArr.set(0, prev0);

		// Cleared shard (table == null) + distinct arr entries for countUniqueShardEntries & migration
		for (int i = 0; i < shardsArr.length(); i++) {
			Object sh = shardsArr.get(i);
			if (sh != null) {
				invoke(sh, "clear", new Class<?>[0]);
				break;
			}
		}
		interner.intern(new SingletonPredictionContext(eLocal, 700));
		interner.intern(new SingletonPredictionContext(eLocal, 1));
		int half = ecArr.length() >>> 1;
		ecArr.set(2, new SingletonPredictionContext(eLocal, 2));
		ecArr.set(half + 3, new SingletonPredictionContext(eFull, 3));
		assertTrue(interner.size() >= 1);
		interner.hintMaxState(32);

		// isInEmptyChildrenRange & Shard.internSlow in-range deferral (empty & non-empty shard)
		ConcurrentContextInterner defer = new ConcurrentContextInterner(2, 16);
		SingletonPredictionContext inRange = new SingletonPredictionContext(eLocal, 4);
		assertFalse(defer.isInEmptyChildrenRange(inRange));
		defer.hintMaxState(16);
		assertTrue(defer.isInEmptyChildrenRange(inRange));
		assertFalse(defer.isInEmptyChildrenRange(new SingletonPredictionContext(eLocal, 100)));

		Object shard0 = invoke(defer, "getOrCreateShard", new Class<?>[] { int.class }, 0);
		Class<?>[] slowSig = new Class<?>[] { PredictionContext.class, int.class, ConcurrentContextInterner.class };
		assertNull(invoke(shard0, "internSlow", slowSig, inRange, inRange.cachedHashCode, defer));
		invoke(shard0, "internSlow", slowSig, arrEntry, arrEntry.cachedHashCode, defer);
		assertNull(invoke(shard0, "internSlow", slowSig, inRange, inRange.cachedHashCode, defer));
		Object shard1 = invoke(defer, "getOrCreateShard", new Class<?>[] { int.class }, 1);
		assertSame(arrEntry, invoke(shard1, "internSlow", slowSig, arrEntry, arrEntry.cachedHashCode, null));

		// Deterministic 2-thread MOVED spin on getEmptyChildFast and tryInternEmptyChild
		final ConcurrentContextInterner movedTest = new ConcurrentContextInterner(2, 16);
		movedTest.hintMaxState(16);
		final AtomicReferenceArray<SingletonPredictionContext> mArr =
			(AtomicReferenceArray<SingletonPredictionContext>) getField(movedTest, "emptyChildren");
		final SingletonPredictionContext target0 = new SingletonPredictionContext(eLocal, 0);
		mArr.set(0, movedSentinel);
		Thread rel0 = new Thread(() -> {
			sleepQuietly(5);
			mArr.set(0, target0);
		});
		rel0.start();
		assertSame(target0, movedTest.getEmptyChildFast(target0));
		rel0.join(10_000L);
		assertFalse(rel0.isAlive());

		mArr.set(1, movedSentinel);
		final SingletonPredictionContext target1 = new SingletonPredictionContext(eLocal, 1);
		Thread rel1 = new Thread(() -> {
			sleepQuietly(5);
			mArr.set(1, null);
		});
		rel1.start();
		assertSame(target1, movedTest.tryInternEmptyChild(target1));
		rel1.join(10_000L);
		assertFalse(rel1.isAlive());
		assertNotEquals(movedSentinel, target1);
	}

	@Test
	public void multiThreadedCanonicalUniquenessAnd300RoundBarrierTorture() throws Exception {
		// 1. 4-thread x 1000-key canonical uniqueness stress
		final ConcurrentContextInterner shared = new ConcurrentContextInterner(4, 16);
		final int keys = 1000;
		ExecutorService pool = Executors.newFixedThreadPool(4);
		boolean poolTerminated = false;
		try {
			List<Callable<PredictionContext[]>> tasks = new ArrayList<Callable<PredictionContext[]>>();
			for (int t = 0; t < 4; t++) {
				tasks.add(() -> {
					PredictionContext[] out = new PredictionContext[keys];
					for (int i = 0; i < keys; i++) {
						PredictionContext cand = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, i + 100);
						PredictionContext got = shared.get(cand);
						out[i] = got != null ? got : shared.intern(cand);
					}
					return out;
				});
			}
			List<Future<PredictionContext[]>> futs = pool.invokeAll(tasks, 30, java.util.concurrent.TimeUnit.SECONDS);
			PredictionContext[] ref = futs.get(0).get(30, java.util.concurrent.TimeUnit.SECONDS);
			for (int t = 1; t < 4; t++) {
				PredictionContext[] cur = futs.get(t).get(30, java.util.concurrent.TimeUnit.SECONDS);
				for (int i = 0; i < keys; i++) {
					assertSame("Canonical mismatch for key " + i, ref[i], cur[i]);
				}
			}
			assertEquals(keys, shared.size());

			// 2. 4-thread x 300-round CyclicBarrier canonical uniqueness torture with periodic clear()
			final ConcurrentContextInterner interner = ConcurrentContextInterner.forATN(ATNType.PARSER, 1284);
			interner.hintMaxState(1284);
			final SingletonPredictionContext depth1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7);
			interner.intern(depth1);

			for (int round = 0; round < 300; round++) {
				if (round > 0 && (round % 50) == 0) {
					interner.clear();
					interner.intern(depth1);
				}
				final int r = round;
				final CyclicBarrier barrier = new CyclicBarrier(4);
				List<Future<PredictionContext>> roundFuts = new ArrayList<Future<PredictionContext>>(4);
				for (int t = 0; t < 4; t++) {
					final int tid = t;
					roundFuts.add(pool.submit(() -> {
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						SingletonPredictionContext cand = new SingletonPredictionContext(depth1, 100 + r);
						return (tid & 1) == 0 ? interner.intern(cand) : interner.internAfterMiss(cand);
					}));
				}
				Set<PredictionContext> distinct = Collections.newSetFromMap(new IdentityHashMap<PredictionContext, Boolean>());
				for (Future<PredictionContext> f : roundFuts) {
					distinct.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
				}
				assertEquals("Round " + round + " produced duplicate canonical instances", 1, distinct.size());
			}
		} finally {
			pool.shutdownNow();
			try {
				poolTerminated = pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);
			}
			catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
			}
		}
		assertTrue("pool failed to terminate", poolTerminated);

		// 3. 4-thread x 30-round barrier race across hintMaxState/clear/getEmptyChildFast/intern/internAfterMiss
		final ConcurrentContextInterner raceInterner = new ConcurrentContextInterner(2, 16);
		final CyclicBarrier barrier = new CyclicBarrier(4);
		final Throwable[] errors = new Throwable[4];
		Thread[] workers = new Thread[4];
		for (int ti = 0; ti < 4; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(() -> {
				try {
					for (int round = 0; round < 30; round++) {
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						if (idx == 0) {
							raceInterner.hintMaxState(16 + (round & 3) * 16);
							if ((round & 7) == 7) {
								raceInterner.clear();
							}
						} else {
							for (int rs = 0; rs < 16; rs++) {
								SingletonPredictionContext s = new SingletonPredictionContext(
									(rs & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL,
									rs + (round & 3) * 8);
								raceInterner.getEmptyChildFast(s);
								PredictionContext r = idx == 1 ? raceInterner.intern(s) : raceInterner.internAfterMiss(s);
								if (r == null) {
									throw new AssertionError("intern returned null");
								}
							}
						}
						barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
					}
				} catch (Throwable t) {
					errors[idx] = t;
				}
			});
			workers[ti].start();
		}
		try {
			for (int ti = 0; ti < 4; ti++) {
				workers[ti].join(15_000L);
				assertFalse("ConcurrentContextInterner race thread hung", workers[ti].isAlive());
				if (errors[ti] != null) {
					throw new AssertionError("ConcurrentContextInterner race failed", errors[ti]);
				}
			}
		} finally {
			boolean interrupted = false;
			for (Thread t : workers) {
				if (t != null && t.isAlive()) t.interrupt();
			}
			for (Thread t : workers) {
				if (t != null) {
					try {
						t.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private static void sleepQuietly(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException ignored) {
			Thread.currentThread().interrupt();
		}
	}
}
