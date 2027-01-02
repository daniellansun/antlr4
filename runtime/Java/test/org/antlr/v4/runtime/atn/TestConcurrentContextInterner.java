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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import static org.junit.Assert.fail;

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

	@Test(timeout = 30000)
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

		// Deterministic MOVED spin on getEmptyChildFast and tryInternEmptyChild (zero Thread.sleep)
		final ConcurrentContextInterner movedTest = new ConcurrentContextInterner(2, 16);
		movedTest.hintMaxState(16);
		final AtomicReferenceArray<SingletonPredictionContext> mArr =
			(AtomicReferenceArray<SingletonPredictionContext>) getField(movedTest, "emptyChildren");
		final CyclicBarrier mBar = new CyclicBarrier(2);
		final AtomicReference<Throwable> mErr = new AtomicReference<Throwable>();
		final SingletonPredictionContext[] targets = new SingletonPredictionContext[16];
		for (int i = 0; i < 16; i++) {
			targets[i] = new SingletonPredictionContext(eLocal, i);
		}
		Thread releaser = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < 16; i++) {
						mBar.await(15, TimeUnit.SECONDS);
						long until = System.nanoTime() + 50_000L;
						while (System.nanoTime() - until < 0L && !Thread.currentThread().isInterrupted()) {
							Thread.yield();
						}
						mArr.set(i, (i & 1) == 0 ? targets[i] : null);
						mBar.await(15, TimeUnit.SECONDS);
					}
				}
				catch (Throwable t) {
					mErr.compareAndSet(null, t);
				}
			}
		});
		releaser.start();
		boolean relHung = false;
		try {
			for (int i = 0; i < 16; i++) {
				mArr.set(i, movedSentinel);
				mBar.await(15, TimeUnit.SECONDS);
				if ((i & 1) == 0) {
					assertSame(targets[i], movedTest.getEmptyChildFast(targets[i]));
				}
				else {
					assertSame(targets[i], movedTest.tryInternEmptyChild(targets[i]));
				}
				mBar.await(15, TimeUnit.SECONDS);
			}
			releaser.join(15_000L);
		}
		finally {
			if (releaser.isAlive()) {
				relHung = true;
				releaser.interrupt();
				try {
					releaser.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("MOVED releaser hung", relHung);
		if (mErr.get() != null) throw new AssertionError(mErr.get());
		assertNotEquals(movedSentinel, targets[1]);
	}

	@Test(timeout = 30000)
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

	@Test(timeout = 30000)
	public void lockStepDepth1CasContentionAndResizeDeferral() throws Exception {
		// Tight spin-synced 4-thread lock-step CAS contention on every depth-1 slot (L394 false -> L397-399)
		// plus concurrent hintMaxState resize/clear (L226/L233, L391-392, L398/L401, L478/L481).
		final int rounds = 256;
		final ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		interner.hintMaxState(rounds);
		final SingletonPredictionContext[][] cands = new SingletonPredictionContext[3][rounds];
		for (int t = 0; t < 3; t++) {
			for (int r = 0; r < rounds; r++) {
				cands[t][r] = new SingletonPredictionContext(
					(r & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL, r);
			}
		}
		final PredictionContext[][] out = new PredictionContext[3][rounds];
		final java.util.concurrent.atomic.AtomicInteger step = new java.util.concurrent.atomic.AtomicInteger(-1);
		final java.util.concurrent.atomic.AtomicInteger ready = new java.util.concurrent.atomic.AtomicInteger(0);
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final Thread[] workers = new Thread[4];
		for (int ti = 0; ti < 3; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(new Runnable() {
				@Override public void run() {
					try {
						for (int r = 0; r < rounds; r++) {
							ready.incrementAndGet();
							while (step.get() < r && !stop.get() && err.get() == null
									&& !Thread.currentThread().isInterrupted()) {
								Thread.yield();
							}
							if (stop.get() || err.get() != null || Thread.currentThread().isInterrupted()) {
								return;
							}
							out[idx][r] = interner.tryInternEmptyChild(cands[idx][r]);
						}
					}
					catch (Throwable t) {
						err.compareAndSet(null, t);
					}
				}
			});
		}
		workers[3] = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int r = 0; r < rounds; r++) {
						ready.incrementAndGet();
						while (step.get() < r && !stop.get() && err.get() == null
								&& !Thread.currentThread().isInterrupted()) {
							Thread.yield();
						}
						if (stop.get() || err.get() != null || Thread.currentThread().isInterrupted()) {
							return;
						}
						interner.hintMaxState(rounds + ((r & 1) == 0 ? 16 : 0));
					}
				}
				catch (Throwable t) {
					err.compareAndSet(null, t);
				}
			}
		});
		for (Thread w : workers) w.start();
		boolean hung = false;
		try {
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			for (int r = 0; r < rounds; r++) {
				int targetReady = (r + 1) * 4;
				while (ready.get() < targetReady && System.nanoTime() - dl < 0L && err.get() == null) {
					Thread.yield();
				}
				if (ready.get() < targetReady) {
					fail("timed out waiting for lock-step workers at round " + r + " (err=" + err.get() + ")");
				}
				step.set(r);
			}
			for (Thread w : workers) w.join(15_000L);
		}
		finally {
			stop.set(true);
			for (Thread w : workers) {
				if (w.isAlive()) {
					hung = true;
				}
			}
			if (hung) {
				for (Thread w : workers) {
					if (w.isAlive()) {
						w.interrupt();
					}
				}
				boolean interrupted = false;
				for (Thread w : workers) {
					if (w.isAlive()) {
						try {
							w.join(5_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
					}
				}
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("lock-step depth-1 worker hung", hung);
		if (err.get() != null) throw new AssertionError(err.get());
		for (int r = 0; r < rounds; r++) {
			assertNotNull(out[0][r]);
			assertSame(out[0][r], out[1][r]);
			assertSame(out[0][r], out[2][r]);
		}
	}

	@Test(timeout = 30000)
	public void depth1CasContentionNegativeReturnStatesAndUnpublishedZeroInit() throws Exception {
		// 1. initEmptyChildrenUnpublished(0) guard + negative returnState in shard during hintMaxState/size + identity hit in intern()
		ConcurrentContextInterner interner = new ConcurrentContextInterner(2, 16);
		invoke(interner, "initEmptyChildrenUnpublished", new Class<?>[] { int.class }, 0);
		assertNull(getField(interner, "emptyChildren"));

		SingletonPredictionContext negLocal = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -2);
		SingletonPredictionContext negFull = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, -3);
		assertSame(negLocal, interner.intern(negLocal));
		assertSame(negLocal, interner.intern(negLocal)); // exact identity hit e == ctx in intern()
		assertSame(negFull, interner.intern(negFull));
		interner.hintMaxState(16); // exercises rs < 0 in migrateShardDepth1Entries
		interner.intern(new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1));
		assertEquals(3, interner.size()); // exercises rs < 0 in countUniqueShardEntries

		// clear() when emptyChildrenDirty == true and emptyHalfLen == 0 sets emptyChildren = null
		ConcurrentContextInterner dirtyZero = new ConcurrentContextInterner(2, 16);
		ReflectTestSupport.setField(dirtyZero, "emptyChildrenDirty", Boolean.TRUE);
		ReflectTestSupport.setField(dirtyZero, "emptyHalfLen", Integer.valueOf(0));
		dirtyZero.clear();
		assertNull(getField(dirtyZero, "emptyChildren"));

		// 2. High-contention 4-thread lock-step sweep over 2048 depth-1 slots + concurrent hintMaxState resize:
		//    hits tryInternEmptyChild CAS loser & winner return (L394, L397-401), snap != emptyChildren (L391-392),
		//    and freezeSlot CAS retry (L226-233)!
		final ConcurrentContextInterner d1Race = new ConcurrentContextInterner(2, 16);
		final int slots = 2048;
		d1Race.hintMaxState(slots);
		final CyclicBarrier barrier = new CyclicBarrier(5);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final PredictionContext[][] results = new PredictionContext[4][slots];
		final Thread[] threads = new Thread[5];
		for (int ti = 0; ti < 4; ti++) {
			final int idx = ti;
			threads[ti] = new Thread(() -> {
				try {
					SingletonPredictionContext[] cands = new SingletonPredictionContext[slots];
					for (int r = 0; r < slots; r++) {
						cands[r] = new SingletonPredictionContext(
							(r & 1) == 0 ? PredictionContext.EMPTY_LOCAL : PredictionContext.EMPTY_FULL, r);
					}
					barrier.await(15, TimeUnit.SECONDS);
					for (int r = 0; r < slots; r++) {
						results[idx][r] = d1Race.tryInternEmptyChild(cands[r]);
					}
				}
				catch (Throwable t) {
					err.compareAndSet(null, t);
					for (Thread peer : threads) {
						if (peer != null && peer != Thread.currentThread()) {
							peer.interrupt();
						}
					}
				}
			});
		}
		threads[4] = new Thread(() -> {
			try {
				barrier.await(15, TimeUnit.SECONDS);
				for (int k = 0; k < 24; k++) {
					d1Race.hintMaxState(slots + ((k & 1) == 0 ? 16 : 0));
				}
			}
			catch (Throwable t) {
				err.compareAndSet(null, t);
				for (Thread peer : threads) {
					if (peer != null && peer != Thread.currentThread()) {
						peer.interrupt();
					}
				}
			}
		});
		for (Thread t : threads) {
			t.start();
		}
		boolean anyHung = false;
		try {
			for (Thread t : threads) {
				t.join(15_000L);
			}
		}
		finally {
			for (Thread t : threads) {
				if (t.isAlive()) {
					anyHung = true;
				}
			}
			if (anyHung) {
				for (Thread t : threads) {
					if (t.isAlive()) {
						t.interrupt();
					}
				}
				boolean interrupted = false;
				for (Thread t : threads) {
					if (t.isAlive()) {
						try {
							t.join(5_000L);
						}
						catch (InterruptedException ie) {
							interrupted = true;
						}
					}
				}
				if (interrupted) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("depth-1 CAS race thread hung", anyHung);
		if (err.get() != null) {
			throw new AssertionError("depth-1 CAS race failed", err.get());
		}
		for (int r = 0; r < slots; r++) {
			assertNotNull(results[0][r]);
			for (int ti = 1; ti < 4; ti++) {
				assertSame("Depth-1 canonical mismatch at slot " + r, results[0][r], results[ti][r]);
			}
		}
	}
}
