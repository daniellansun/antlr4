/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive unit and multi-threaded stress tests for
 * {@link ColdEdgeSingleFlight} ({@code F27-SF}).
 */
public class TestColdEdgeSingleFlight {
	private static DFA newParserDfa(int decision) {
		ATN atn = new ATN(ATNType.PARSER, 64);
		BasicBlockStartState s = new BasicBlockStartState();
		s.ruleIndex = 0;
		atn.addState(s);
		atn.defineDecisionState(s);
		atn.clearDFA();
		return atn.decisionToDFA[0];
	}

	private static DFAState newState(DFA dfa, int num) {
		ATNConfigSet configs = new ATNConfigSet().clone(true);
		DFAState ds = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), configs);
		ds.stateNumber = num;
		return ds;
	}

	private static void activateMultiThread(final ColdEdgeSingleFlight sf, final DFA dfa) throws Exception {
		// First thread claims single-thread fast path
		assertNull(sf.enterOrJoin(dfa, null, 0, dfa.getClearEpoch()));
		assertFalse(sf.isMultiThreadActive());
		// Second thread activates multi-thread slots
		Thread helper = new Thread(new Runnable() {
			@Override public void run() {
				Object tok = sf.enterOrJoin(dfa, null, 0, dfa.getClearEpoch());
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) tok, null);
				}
			}
		});
		helper.start();
		helper.join(10_000L);
		assertFalse("activator thread must terminate", helper.isAlive());
		assertTrue(sf.isMultiThreadActive());
	}

	private static void awaitParkedOn(Thread waiter, Object expectedBlocker, long timeoutMs) {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		while (System.nanoTime() - deadline < 0L) {
			Object blocker = LockSupport.getBlocker(waiter);
			if (expectedBlocker == null
					? blocker instanceof ColdEdgeSingleFlight.InFlight
					: blocker == expectedBlocker) {
				return;
			}
			Thread.yield();
		}
		fail("Timed out waiting for thread " + waiter.getName()
			+ " to park on ColdEdgeSingleFlight.InFlight (state=" + waiter.getState()
			+ ", blocker=" + LockSupport.getBlocker(waiter) + ")");
	}

	@Test
	public void constructorValidationAndSingleThreadZeroAllocBypass() {
		try {
			new ColdEdgeSingleFlight(0L);
			fail("waitNanos <= 0 must throw");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}
		try {
			new ColdEdgeSingleFlight(-10L);
			fail("negative waitNanos must throw");
		}
		catch (IllegalArgumentException expected) {
			assertNotNull(expected);
		}

		ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight();
		DFA dfa = newParserDfa(0);
		final DFAState expected = newState(dfa, 1);
		final AtomicInteger calls = new AtomicInteger();
		for (int i = 0; i < 1000; i++) {
			DFAState got = sf.execute(dfa, null, i, dfa.getClearEpoch(), new ColdEdgeSingleFlight.EdgeComputation() {
				@Override public DFAState compute() {
					calls.incrementAndGet();
					return expected;
				}
			});
			assertSame(expected, got);
		}
		assertEquals(1000, calls.get());
		assertFalse("single-thread usage must never allocate multi-thread slots", sf.isMultiThreadActive());
	}

	@Test
	public void eightThreadThunderingHerdDeduplicatesToSingleLeader() throws Exception {
		// Keep waitNanos strictly larger than the 15 s awaitParkedOn budget so early followers
		// can never time out while the leader legitimately awaits slow stragglers under 2-vCPU + JaCoCo.
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(TimeUnit.SECONDS.toNanos(30));
		final DFA dfa = newParserDfa(0);
		final DFAState from = newState(dfa, 1);
		final DFAState target = newState(dfa, 2);
		activateMultiThread(sf, dfa);

		final int threads = 8;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final AtomicInteger computeCount = new AtomicInteger();
		final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
		final DFAState[] results = new DFAState[threads];
		final Thread[] workers = new Thread[threads];
		for (int i = 0; i < threads; i++) {
			final int idx = i;
			workers[i] = new Thread(new Runnable() {
				@Override public void run() {
					try {
						barrier.await(15, TimeUnit.SECONDS);
						results[idx] = sf.execute(dfa, from, 7, dfa.getClearEpoch(), new ColdEdgeSingleFlight.EdgeComputation() {
							@Override public DFAState compute() {
								computeCount.incrementAndGet();
								// Deterministically hold leadership until every follower is parked on our InFlight,
								// eliminating 2-vCPU scheduling races where a delayed thread arrives after slot release.
								Thread self = Thread.currentThread();
								for (Thread w : workers) {
									if (w != self) {
										awaitParkedOn(w, null, 15_000L);
									}
								}
								return target;
							}
						});
					}
					catch (Throwable t) {
						failure.compareAndSet(null, t);
					}
				}
			}, "sf-herd-" + i);
		}
		for (Thread w : workers) {
			w.start();
		}
		try {
			for (Thread w : workers) {
				w.join(20_000L);
				assertFalse("worker must terminate", w.isAlive());
			}
		}
		finally {
			boolean interrupted = false;
			for (Thread peer : workers) {
				if (peer != null && peer.isAlive()) peer.interrupt();
			}
			for (Thread peer : workers) {
				if (peer != null) {
					try {
						peer.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		if (failure.get() != null) {
			throw new AssertionError("Thundering herd worker failed", failure.get());
		}
		for (DFAState got : results) {
			assertSame(target, got);
		}
		assertEquals("only 1 leader must execute ATN closure across 8 racing threads", 1, computeCount.get());
	}

	@Test
	public void hashCollisionAndReEntrancyBypassWithoutDeadlock() throws Exception {
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(TimeUnit.SECONDS.toNanos(15));
		final DFA dfa1 = newParserDfa(0);
		final DFA dfa2 = newParserDfa(1);
		final DFAState s1 = newState(dfa1, 1);
		final DFAState s2 = newState(dfa1, 2);
		activateMultiThread(sf, dfa1);

		// Find a distinct symbol hashing to the exact same slot (64 buckets; < 4096 guarantees hit)
		int epoch = dfa1.getClearEpoch();
		int symA = 1;
		int slotA = ColdEdgeSingleFlight.slotIndex(dfa1, s1, symA, epoch);
		int symB = -1;
		for (int sym = 2; sym < 4096; sym++) {
			if (ColdEdgeSingleFlight.slotIndex(dfa1, s1, sym, epoch) == slotA) {
				symB = sym;
				break;
			}
		}
		assertTrue("must find colliding symbol", symB > 0);

		// Leader claims slotA for (dfa1, s1, symA, epoch)
		Object tok = sf.enterOrJoin(dfa1, s1, symA, epoch);
		assertTrue(tok instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight flight = (ColdEdgeSingleFlight.InFlight) tok;
		try {
			// 1. Same-thread re-entrancy on identical key MUST bypass immediately (null)
			assertNull(sf.enterOrJoin(dfa1, s1, symA, epoch));
			// 2. Hash collision on different symbol (from another thread!) MUST bypass immediately (null)
			final int collidingSym = symB;
			final AtomicReference<Object> otherRes = new AtomicReference<Object>("UNSET");
			Thread t = new Thread(new Runnable() {
				@Override public void run() {
					otherRes.set(sf.enterOrJoin(dfa1, s1, collidingSym, dfa1.getClearEpoch()));
				}
			});
			t.start();
			t.join(15_000L);
			assertFalse("collision thread must terminate", t.isAlive());
			assertNull("hash collision must bypass immediately", otherRes.get());

			// Key mismatch branches: different dfa, different fromState, different epoch
			assertFalse(flight.matches(dfa2, s1, symA, epoch));
			assertFalse(flight.matches(dfa1, s2, symA, epoch));
			assertFalse(flight.matches(dfa1, s1, symA, epoch + 1));
			assertTrue(flight.matches(dfa1, s1, symA, epoch));
		}
		finally {
			sf.complete(flight, s2);
		}
		// Double complete is a safe no-op
		sf.complete(flight, s2);
	}

	@Test
	public void leaderExceptionNullResultTimeoutInterruptAndEpochRaceFallBackCleanly() throws Exception {
		// Use a generous 30 s wait budget for deterministic parked-waiter tests (#1, #3, #4)
		// and a dedicated 40 ms instance strictly for the timeout test (#2) so 2-vCPU CI pauses
		// can never cause premature timeouts before deterministic signaling completes.
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(TimeUnit.SECONDS.toNanos(30));
		final ColdEdgeSingleFlight timeoutSf = new ColdEdgeSingleFlight(TimeUnit.MILLISECONDS.toNanos(40));
		final DFA dfa = newParserDfa(0);
		final DFAState from = newState(dfa, 1);
		final DFAState fallbackState = newState(dfa, 99);
		activateMultiThread(sf, dfa);
		activateMultiThread(timeoutSf, dfa);

		// 1. Leader throws RuntimeException -> waiter wakes, gets null, computes locally!
		final CountDownLatch leaderIn = new CountDownLatch(1);
		final CountDownLatch releaseThrow = new CountDownLatch(1);
		final AtomicBoolean leaderThrew = new AtomicBoolean();
		Thread leader = new Thread(new Runnable() {
			@Override public void run() {
				try {
					sf.execute(dfa, from, 10, dfa.getClearEpoch(), new ColdEdgeSingleFlight.EdgeComputation() {
						@Override public DFAState compute() {
							leaderIn.countDown();
							try {
								releaseThrow.await(15, TimeUnit.SECONDS);
							}
							catch (InterruptedException e) {
								Thread.currentThread().interrupt();
							}
							throw new IllegalStateException("boom");
						}
					});
				}
				catch (IllegalStateException expected) {
					leaderThrew.set(true);
				}
			}
		}, "sf-leader-throw");
		final AtomicReference<DFAState> waiterOut = new AtomicReference<>();
		Thread waiter = new Thread(new Runnable() {
			@Override public void run() {
				waiterOut.set(sf.execute(dfa, from, 10, dfa.getClearEpoch(), new ColdEdgeSingleFlight.EdgeComputation() {
					@Override public DFAState compute() {
						return fallbackState;
					}
				}));
			}
		}, "sf-waiter-throw");
		try {
			leader.start();
			assertTrue(leaderIn.await(15, TimeUnit.SECONDS));
			waiter.start();
			awaitParkedOn(waiter, null, 15_000L);
		}
		finally {
			releaseThrow.countDown();
			boolean interrupted = false;
			try {
				leader.join(15_000L);
			}
			catch (InterruptedException ie) {
				interrupted = true;
			}
			try {
				waiter.join(15_000L);
			}
			catch (InterruptedException ie) {
				interrupted = true;
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		assertFalse(leader.isAlive() || waiter.isAlive());
		assertTrue(leaderThrew.get());
		assertSame(fallbackState, waiterOut.get());

		// 2. Timeout fallback when leader stalls longer than waitNanos
		Object tok = timeoutSf.enterOrJoin(dfa, from, 11, dfa.getClearEpoch());
		assertTrue(tok instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight stalled = (ColdEdgeSingleFlight.InFlight) tok;
		final AtomicReference<Object> timedOut = new AtomicReference<Object>("UNSET");
		Thread tWait = new Thread(new Runnable() {
			@Override public void run() {
				timedOut.set(timeoutSf.enterOrJoin(dfa, from, 11, dfa.getClearEpoch()));
			}
		}, "sf-waiter-timeout");
		try {
			tWait.start();
			tWait.join(15_000L);
			assertFalse(tWait.isAlive());
			assertNull("timed-out waiter must fall back (null)", timedOut.get());
		}
		finally {
			timeoutSf.complete(stalled, fallbackState);
		}

		// 3. Interrupt preservation (both parked interrupt AND pre-interrupted thread)
		Object tok2 = sf.enterOrJoin(dfa, from, 12, dfa.getClearEpoch());
		assertTrue(tok2 instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight held = (ColdEdgeSingleFlight.InFlight) tok2;
		final AtomicBoolean preservedParked = new AtomicBoolean();
		final AtomicReference<Object> parkedRes = new AtomicReference<Object>("UNSET");
		Thread intParked = new Thread(new Runnable() {
			@Override public void run() {
				parkedRes.set(sf.enterOrJoin(dfa, from, 12, dfa.getClearEpoch()));
				preservedParked.set(Thread.currentThread().isInterrupted());
			}
		}, "sf-waiter-interrupt");
		try {
			intParked.start();
			awaitParkedOn(intParked, held, 15_000L);
			intParked.interrupt();
			intParked.join(15_000L);
			assertFalse(intParked.isAlive());
			assertNull(parkedRes.get());
			assertTrue("interrupt flag must be preserved after parked interruption", preservedParked.get());

			final AtomicBoolean preservedPre = new AtomicBoolean();
			final AtomicReference<Object> preRes = new AtomicReference<Object>("UNSET");
			Thread intPre = new Thread(new Runnable() {
				@Override public void run() {
					Thread.currentThread().interrupt();
					preRes.set(sf.enterOrJoin(dfa, from, 12, dfa.getClearEpoch()));
					preservedPre.set(Thread.currentThread().isInterrupted());
				}
			}, "sf-waiter-pre-interrupt");
			intPre.start();
			intPre.join(15_000L);
			assertFalse(intPre.isAlive());
			assertNull(preRes.get());
			assertTrue("interrupt flag must be preserved on pre-interrupted join", preservedPre.get());
		}
		finally {
			sf.complete(held, fallbackState);
			intParked.interrupt();
			intParked.join(5_000L);
		}

		// 4. Epoch race: dfa.clear() bumps clearEpoch before leader finishes -> waiter gets null!
		final int epochBefore = dfa.getClearEpoch();
		Object tok3 = sf.enterOrJoin(dfa, from, 13, epochBefore);
		assertTrue(tok3 instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight raced = (ColdEdgeSingleFlight.InFlight) tok3;
		final AtomicReference<Object> racedRes = new AtomicReference<Object>("UNSET");
		Thread epochWaiter = new Thread(new Runnable() {
			@Override public void run() {
				racedRes.set(sf.enterOrJoin(dfa, from, 13, epochBefore));
			}
		}, "sf-waiter-epoch");
		try {
			epochWaiter.start();
			awaitParkedOn(epochWaiter, raced, 15_000L);
			dfa.clear();
		}
		finally {
			sf.complete(raced, fallbackState);
			// Second complete() call must be a safe no-op that preserves the published result
			sf.complete(raced, null);
			epochWaiter.join(15_000L);
		}
		assertSame(fallbackState, raced.result);
		assertFalse(epochWaiter.isAlive());
		assertNull("stale-epoch result must be rejected (null)", racedRes.get());
	}

	@Test
	public void multiThreadStressWithConcurrentClearsAndCollisions() throws Exception {
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(TimeUnit.MILLISECONDS.toNanos(50));
		final DFA dfa = newParserDfa(0);
		final DFAState from = newState(dfa, 1);
		final DFAState target = newState(dfa, 2);

		ExecutorService pool = Executors.newFixedThreadPool(4);
		final CyclicBarrier start = new CyclicBarrier(4);
		List<Future<?>> futures = new ArrayList<>();
		try {
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				futures.add(pool.submit(new Runnable() {
					@Override public void run() {
						try {
							start.await(15, TimeUnit.SECONDS);
						}
						catch (Exception e) {
							throw new RuntimeException(e);
						}
						for (int i = 0; i < 600; i++) {
							int epoch = dfa.getClearEpoch();
							int sym = (i % 5);
							DFAState res = sf.execute(dfa, from, sym, epoch, new ColdEdgeSingleFlight.EdgeComputation() {
								@Override public DFAState compute() {
									return target;
								}
							});
							assertSame(target, res);
							if (tid == 0 && (i % 75) == 0) {
								dfa.clear();
							}
						}
					}
				}));
			}
			for (Future<?> f : futures) {
				f.get(30, TimeUnit.SECONDS);
			}
		}
		finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
		}
		assertTrue(sf.isMultiThreadActive());
	}

	@Test
	public void boundedSpinAvoidsParkingOnFastEdgesAndFallsThroughOnSlowEdges() throws Exception {
		final DFA dfa = newParserDfa(0);
		final DFAState from = newState(dfa, 1);
		final DFAState fastResult = newState(dfa, 2);

		// 1. Sub-spin waitNanos times out purely inside spin phase with zero WaiterNode push
		final ColdEdgeSingleFlight tinyWaitSf = new ColdEdgeSingleFlight(100L);
		activateMultiThread(tinyWaitSf, dfa);
		Object tok = tinyWaitSf.enterOrJoin(dfa, from, 40, dfa.getClearEpoch());
		assertTrue(tok instanceof ColdEdgeSingleFlight.InFlight);
		final ColdEdgeSingleFlight.InFlight held = (ColdEdgeSingleFlight.InFlight) tok;
		final AtomicReference<Object> spinTimeoutRes = new AtomicReference<Object>("UNSET");
		Thread spinTimeoutThread = new Thread(new Runnable() {
			@Override public void run() {
				spinTimeoutRes.set(tinyWaitSf.enterOrJoin(dfa, from, 40, dfa.getClearEpoch()));
			}
		});
		spinTimeoutThread.start();
		spinTimeoutThread.join(15_000L);
		assertFalse(spinTimeoutThread.isAlive());
		assertNull("sub-spin timeout must return null", spinTimeoutRes.get());
		if (Runtime.getRuntime().availableProcessors() > 1) {
			assertNull("timeout inside spin must never push a WaiterNode", held.waiters.get());
		}

		// 2. Direct spinAwait unit tests: time-budget exit, batch-cap exit, and mid-spin completion
		assertFalse(ColdEdgeSingleFlight.spinAwait(held, System.nanoTime() - 1L));
		assertFalse(ColdEdgeSingleFlight.spinAwait(held, System.nanoTime() + TimeUnit.SECONDS.toNanos(10)));
		tinyWaitSf.complete(held, fastResult);
		assertTrue(ColdEdgeSingleFlight.spinAwait(held, System.nanoTime() + TimeUnit.SECONDS.toNanos(1)));

		// 3. Fast leader completing in ~2 us wakes follower inside spin cleanly (zero-flake barrier loop)
		final ColdEdgeSingleFlight fastSf = new ColdEdgeSingleFlight(TimeUnit.MILLISECONDS.toNanos(50));
		activateMultiThread(fastSf, dfa);
		final CyclicBarrier barrier = new CyclicBarrier(2);
		final AtomicInteger fastComputations = new AtomicInteger();
		final AtomicReference<DFAState> followerOut = new AtomicReference<>();
		final AtomicReference<Throwable> followerErr = new AtomicReference<Throwable>();
		final ColdEdgeSingleFlight.EdgeComputation fastComp = new ColdEdgeSingleFlight.EdgeComputation() {
			@Override public DFAState compute() {
				fastComputations.incrementAndGet();
				long until = System.nanoTime() + 2_000L;
				while (System.nanoTime() - until < 0L) {
					// busy wait ~2 us simulating a fast cold closure
				}
				return fastResult;
			}
		};
		Thread follower = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int round = 0; round < 50; round++) {
						barrier.await(15, TimeUnit.SECONDS);
						followerOut.set(fastSf.execute(dfa, from, 41 + round, dfa.getClearEpoch(), fastComp));
					}
				}
				catch (Throwable t) {
					followerErr.compareAndSet(null, t);
				}
			}
		}, "sf-spin-follower");
		follower.start();
		boolean completed = false;
		boolean followerHung = false;
		try {
			for (int round = 0; round < 50; round++) {
				barrier.await(15, TimeUnit.SECONDS);
				DFAState res = fastSf.execute(dfa, from, 41 + round, dfa.getClearEpoch(), fastComp);
				assertSame(fastResult, res);
			}
			completed = true;
		}
		finally {
			boolean interrupted = false;
			if (!completed && follower.isAlive()) {
				follower.interrupt();
			}
			try {
				follower.join(completed ? 15_000L : 5_000L);
			}
			catch (InterruptedException ie) {
				interrupted = true;
			}
			if (follower.isAlive()) {
				followerHung = true;
				follower.interrupt();
				try {
					follower.join(5_000L);
				}
				catch (InterruptedException ie) {
					interrupted = true;
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
		assertFalse("spin follower hung", followerHung || follower.isAlive());
		if (followerErr.get() != null) {
			throw new AssertionError("Spin follower failed", followerErr.get());
		}
		assertSame(fastResult, followerOut.get());
		assertTrue("at least one round must execute computation", fastComputations.get() >= 50);
	}

	@Test(timeout = 30000)
	@SuppressWarnings("unchecked")
	public void lockStepSlotCollisionCompleteRaceAndZeroSpinAwait() throws Exception {
		final DFA dfa = newParserDfa(0);
		final DFAState from = newState(dfa, 1);
		final DFAState resState = newState(dfa, 2);
		final int epoch = dfa.getClearEpoch();

		// 1. awaitResult with spinBudget == 0L (L251 false via waitNanos == 0L)
		final ColdEdgeSingleFlight zeroWaitSf = new ColdEdgeSingleFlight(1L);
		ReflectTestSupport.setField(zeroWaitSf, "waitNanos", Long.valueOf(0L));
		activateMultiThread(zeroWaitSf, dfa);
		AtomicReferenceArray<ColdEdgeSingleFlight.InFlight> realSlots =
			(AtomicReferenceArray<ColdEdgeSingleFlight.InFlight>) ReflectTestSupport.getField(zeroWaitSf, "slots");
		ColdEdgeSingleFlight.InFlight uncompleted =
			new ColdEdgeSingleFlight.InFlight(dfa, from, 91, epoch, -99L, 0, realSlots);
		assertNull(ReflectTestSupport.invoke(zeroWaitSf, "awaitResult",
			new Class<?>[] { ColdEdgeSingleFlight.InFlight.class, DFA.class, int.class }, uncompleted, dfa, epoch));

		// 2. Lock-step 2-thread slot-collision enterOrJoin race (L201/L204) and complete() race (L225-226)
		final ColdEdgeSingleFlight sf = new ColdEdgeSingleFlight(TimeUnit.MILLISECONDS.toNanos(50));
		activateMultiThread(sf, dfa);
		final int symA = 10;
		final int targetSlot = ColdEdgeSingleFlight.slotIndex(dfa, from, symA, epoch);
		int symB = symA + 1;
		while (ColdEdgeSingleFlight.slotIndex(dfa, from, symB, epoch) != targetSlot) {
			symB++;
		}
		final int collidingSymB = symB;
		final int rounds = 512;
		final AtomicInteger step = new AtomicInteger(-1);
		final AtomicInteger ready = new AtomicInteger(0);
		final AtomicBoolean stop = new AtomicBoolean(false);
		final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
		final ColdEdgeSingleFlight.InFlight[] compFlights = new ColdEdgeSingleFlight.InFlight[rounds];
		@SuppressWarnings("unchecked")
		final AtomicReferenceArray<ColdEdgeSingleFlight.InFlight> sfSlots =
			(AtomicReferenceArray<ColdEdgeSingleFlight.InFlight>) ReflectTestSupport.getField(sf, "slots");
		for (int r = 0; r < rounds; r++) {
			compFlights[r] = new ColdEdgeSingleFlight.InFlight(dfa, from, 500 + r, epoch, -99L, targetSlot, sfSlots);
		}
		Thread peer = new Thread(new Runnable() {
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
						Object tok = sf.enterOrJoin(dfa, from, collidingSymB, epoch);
						if (tok instanceof ColdEdgeSingleFlight.InFlight) {
							sf.complete((ColdEdgeSingleFlight.InFlight) tok, resState);
						}
						sf.complete(compFlights[r], resState);
					}
				}
				catch (Throwable t) {
					err.compareAndSet(null, t);
				}
			}
		});
		peer.start();
		boolean hung = false;
		try {
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			for (int r = 0; r < rounds; r++) {
				while (ready.get() < r + 1 && System.nanoTime() - dl < 0L && err.get() == null) {
					Thread.yield();
				}
				if (ready.get() < r + 1) {
					fail("timed out waiting for lock-step peer at round " + r + " (err=" + err.get() + ")");
				}
				step.set(r);
				Object tok = sf.enterOrJoin(dfa, from, symA, epoch);
				if (tok instanceof ColdEdgeSingleFlight.InFlight) {
					sf.complete((ColdEdgeSingleFlight.InFlight) tok, resState);
				}
				sf.complete(compFlights[r], resState);
			}
			peer.join(15_000L);
		}
		finally {
			stop.set(true);
			hung = peer.isAlive();
			if (hung) {
				peer.interrupt();
				try {
					peer.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("lock-step single-flight peer hung", hung);
		if (err.get() != null) throw new AssertionError(err.get());

		// 3. First-thread CAS race on ensureMultiThreadSlots (L324) across 64 fresh instances
		final ColdEdgeSingleFlight[] fresh = new ColdEdgeSingleFlight[64];
		for (int i = 0; i < fresh.length; i++) {
			fresh[i] = new ColdEdgeSingleFlight(TimeUnit.MILLISECONDS.toNanos(20));
		}
		step.set(-1);
		ready.set(0);
		final AtomicBoolean stopTid = new AtomicBoolean(false);
		Thread tidPeer = new Thread(new Runnable() {
			@Override public void run() {
				try {
					for (int i = 0; i < fresh.length; i++) {
						ready.incrementAndGet();
						while (step.get() < i && !stopTid.get() && err.get() == null
								&& !Thread.currentThread().isInterrupted()) {
							Thread.yield();
						}
						if (stopTid.get() || err.get() != null || Thread.currentThread().isInterrupted()) {
							return;
						}
						Object t = fresh[i].enterOrJoin(dfa, from, 1, epoch);
						if (t instanceof ColdEdgeSingleFlight.InFlight) {
							fresh[i].complete((ColdEdgeSingleFlight.InFlight) t, resState);
						}
					}
				}
				catch (Throwable t) {
					err.compareAndSet(null, t);
				}
			}
		});
		tidPeer.start();
		boolean tidHung = false;
		try {
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			for (int i = 0; i < fresh.length; i++) {
				while (ready.get() < i + 1 && System.nanoTime() - dl < 0L && err.get() == null) {
					Thread.yield();
				}
				if (ready.get() < i + 1) {
					fail("timed out waiting for tid CAS peer at round " + i + " (err=" + err.get() + ")");
				}
				step.set(i);
				Object t = fresh[i].enterOrJoin(dfa, from, 2, epoch);
				if (t instanceof ColdEdgeSingleFlight.InFlight) {
					fresh[i].complete((ColdEdgeSingleFlight.InFlight) t, resState);
				}
			}
			tidPeer.join(15_000L);
		}
		finally {
			stopTid.set(true);
			tidHung = tidPeer.isAlive();
			if (tidHung) {
				tidPeer.interrupt();
				try {
					tidPeer.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertFalse("tid CAS racer hung", tidHung);
		if (err.get() != null) throw new AssertionError(err.get());
	}
}
