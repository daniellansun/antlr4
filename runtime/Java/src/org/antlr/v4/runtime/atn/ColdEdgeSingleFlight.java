/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.LockSupport;

/**
 * Contention-activated, Project-Loom-safe SLL-only cold DFA edge/start-state
 * single-flight deduplicator ({@code F27-SF}), hosted lazily inside
 * {@link AtnOptRegistry} ({@code +0 B} JOL on {@link DFA}, {@link DFAState},
 * and {@link ParserATNSimulator}).
 *
 * <p><strong>Zero Single-Thread Overhead &amp; Zero {@link Thread} Leak:</strong>
 * Tracks a primitive {@code volatile long firstColdThreadId} ({@code 0L} unset,
 * {@code > 0L} single-thread ID, {@code -1L} multi-thread activated) rather
 * than a {@link Thread} reference, so terminated threads and classloaders are
 * never pinned. Single-threaded workloads bypass after one primitive
 * {@code long} compare ({@code 0} CAS, {@code 0 B} allocation). Only after a
 * second distinct thread ID arrives does a 64-slot direct-mapped
 * {@link AtomicReferenceArray} activate.</p>
 *
 * <p><strong>Loom-Safe, JMM-Verified, Deadlock-Free Protocol:</strong> Uses
 * lock-free CAS plus {@link LockSupport#parkNanos} on a Treiber waiter stack
 * (zero {@code synchronized}, zero carrier-thread pinning on JDK 21–23 virtual
 * threads, zero monitor inflation on JDK 24+, and zero
 * {@code CompletableFuture}/{@code ForkJoinPool} classloading on JDK 8). Hash
 * collisions and same-thread re-entrancy bypass immediately and compute
 * locally, guaranteeing deadlock freedom.</p>
 */
final class ColdEdgeSingleFlight {
	private static final int SLOT_COUNT = 64;
	private static final int SLOT_MASK = SLOT_COUNT - 1;
	private static final long MULTI_THREAD = -1L;
	static final long DEFAULT_WAIT_NANOS = 50_000_000L;
	private static final long SPIN_MAX_NANOS =
		Runtime.getRuntime().availableProcessors() > 1 ? 8_000L : 0L;
	private static final int SPIN_BATCH = 64;
	private static final int MAX_SPIN_BATCHES = 256;

	private static final WaiterNode DONE_SENTINEL = new WaiterNode(null);

	private static final AtomicLongFieldUpdater<ColdEdgeSingleFlight> FIRST_TID_UPDATER =
		AtomicLongFieldUpdater.newUpdater(ColdEdgeSingleFlight.class, "firstColdThreadId");

	@SuppressWarnings("rawtypes")
	private static final AtomicReferenceFieldUpdater<ColdEdgeSingleFlight, AtomicReferenceArray> SLOTS_UPDATER =
		AtomicReferenceFieldUpdater.newUpdater(ColdEdgeSingleFlight.class, AtomicReferenceArray.class, "slots");

	/** Computation callback for callers preferring single-call {@link #execute}. */
	interface EdgeComputation {
		@Nullable
		DFAState compute();
	}

	private static final class WaiterNode {
		volatile Thread thread;
		WaiterNode next;

		WaiterNode(@Nullable Thread thread) {
			this.thread = thread;
		}
	}

	/**
	 * Opaque leader handle returned by {@link #enterOrJoin} when the calling
	 * thread claimed an in-flight slot and must invoke {@link #complete} in a
	 * {@code finally} block.
	 */
	static final class InFlight {
		@NotNull
		final DFA dfa;
		@Nullable
		final DFAState fromState;
		final int symbol;
		final int clearEpoch;
		final long ownerTid;
		final int slot;
		@NotNull
		final AtomicReferenceArray<InFlight> slots;
		final AtomicReference<WaiterNode> waiters = new AtomicReference<>();
		@Nullable
		volatile DFAState result;

		InFlight(@NotNull DFA dfa, @Nullable DFAState fromState, int symbol, int clearEpoch,
				 long ownerTid, int slot, @NotNull AtomicReferenceArray<InFlight> slots)
		{
			this.dfa = dfa;
			this.fromState = fromState;
			this.symbol = symbol;
			this.clearEpoch = clearEpoch;
			this.ownerTid = ownerTid;
			this.slot = slot;
			this.slots = slots;
		}

		boolean matches(@NotNull DFA dfa, @Nullable DFAState fromState, int symbol, int clearEpoch) {
			return this.dfa == dfa
				&& this.fromState == fromState
				&& this.symbol == symbol
				&& this.clearEpoch == clearEpoch;
		}
	}

	private volatile long firstColdThreadId;
	@Nullable
	private volatile AtomicReferenceArray<InFlight> slots;
	private final long waitNanos;

	ColdEdgeSingleFlight() {
		this(DEFAULT_WAIT_NANOS);
	}

	ColdEdgeSingleFlight(long waitNanos) {
		if (waitNanos <= 0L) {
			throw new IllegalArgumentException("waitNanos must be > 0: " + waitNanos);
		}
		this.waitNanos = waitNanos;
	}

	boolean isMultiThreadActive() {
		return slots != null;
	}

	/**
	 * Convenience entry executing {@code computation} with single-flight
	 * deduplication when multi-threaded contention is active.
	 */
	@Nullable
	DFAState execute(@NotNull DFA dfa, @Nullable DFAState fromState, int symbol, int clearEpoch,
					 @NotNull EdgeComputation computation)
	{
		Object token = enterOrJoin(dfa, fromState, symbol, clearEpoch);
		if (token == null) {
			return computation.compute();
		}
		if (token instanceof DFAState) {
			return (DFAState) token;
		}
		InFlight flight = (InFlight) token;
		DFAState res = null;
		try {
			res = computation.compute();
			return res;
		}
		finally {
			complete(flight, res);
		}
	}

	/**
	 * Attempts to join an in-flight computation or claim leadership for the
	 * exact key {@code (dfa, fromState, symbol, clearEpoch)}.
	 *
	 * <p>Zero-closure two-phase protocol for hot simulators (avoids
	 * {@code invokedynamic} and closure allocation on single-threaded runs):</p>
	 * <ul>
	 *   <li>Returns {@code null} to bypass (single-thread fast path, hash
	 *       collision, re-entrancy, timeout, interrupt, epoch shift, or leader
	 *       failure): caller computes locally with no cleanup.</li>
	 *   <li>Returns a {@link DFAState} on successful follower join: caller
	 *       uses the deduplicated state immediately.</li>
	 *   <li>Returns an {@link InFlight} leader handle: caller computes the
	 *       state and MUST invoke {@link #complete(InFlight, DFAState)} in a
	 *       {@code finally} block.</li>
	 * </ul>
	 */
	@Nullable
	Object enterOrJoin(@NotNull DFA dfa, @Nullable DFAState fromState, int symbol, int clearEpoch) {
		long tid = currentThreadId();
		AtomicReferenceArray<InFlight> table = ensureMultiThreadSlots(tid);
		if (table == null) {
			return null;
		}
		int slot = slotIndex(dfa, fromState, symbol, clearEpoch);
		InFlight existing = table.get(slot);
		if (existing != null) {
			if (!existing.matches(dfa, fromState, symbol, clearEpoch) || existing.ownerTid == tid) {
				return null;
			}
			return awaitResult(existing, dfa, clearEpoch);
		}
		InFlight mine = new InFlight(dfa, fromState, symbol, clearEpoch, tid, slot, table);
		if (table.compareAndSet(slot, null, mine)) {
			return mine;
		}
		// Lost slot-claim race: join the winning leader if the key matches cleanly.
		existing = table.get(slot);
		if (existing != null && existing.matches(dfa, fromState, symbol, clearEpoch)) {
			return awaitResult(existing, dfa, clearEpoch);
		}
		return null;
	}

	/**
	 * Publishes {@code result} (or {@code null} on failure) and wakes every
	 * waiting thread using the exact JMM release/acquire ordering:
	 * <ol>
	 *   <li>Store {@code flight.result = result};</li>
	 *   <li>Atomically swap {@code flight.waiters.getAndSet(DONE_SENTINEL)};</li>
	 *   <li>Release slot via {@code slots.compareAndSet(slot, flight, null)};</li>
	 *   <li>Walk waiters, clearing {@code thread}/{@code next} links and
	 *       unparking each waiter.</li>
	 * </ol>
	 */
	void complete(@NotNull InFlight flight, @Nullable DFAState result) {
		if (flight.waiters.get() == DONE_SENTINEL) {
			return;
		}
		flight.result = result;
		WaiterNode head = flight.waiters.getAndSet(DONE_SENTINEL);
		flight.slots.compareAndSet(flight.slot, flight, null);
		if (head == DONE_SENTINEL) {
			return;
		}
		for (WaiterNode node = head; node != null; ) {
			WaiterNode next = node.next;
			Thread t = node.thread;
			node.thread = null;
			node.next = null;
			if (t != null) {
				LockSupport.unpark(t);
			}
			node = next;
		}
	}

	@Nullable
	private DFAState awaitResult(@NotNull InFlight flight, @NotNull DFA dfa, int clearEpoch) {
		if (flight.waiters.get() == DONE_SENTINEL) {
			return readCompletedResult(flight, dfa, clearEpoch);
		}
		if (Thread.currentThread().isInterrupted()) {
			return null;
		}
		long startNanos = System.nanoTime();
		long deadline = startNanos + waitNanos;
		long spinBudget = Math.min(SPIN_MAX_NANOS, waitNanos);
		if (spinBudget > 0L && spinAwait(flight, startNanos + spinBudget)) {
			return readCompletedResult(flight, dfa, clearEpoch);
		}
		if (Thread.currentThread().isInterrupted() || deadline - System.nanoTime() <= 0L) {
			return null;
		}
		WaiterNode node = new WaiterNode(Thread.currentThread());
		while (true) {
			WaiterNode prev = flight.waiters.get();
			if (prev == DONE_SENTINEL) {
				return readCompletedResult(flight, dfa, clearEpoch);
			}
			node.next = prev;
			if (flight.waiters.compareAndSet(prev, node)) {
				break;
			}
		}
		boolean interrupted = false;
		try {
			while (flight.waiters.get() != DONE_SENTINEL) {
				long rem = deadline - System.nanoTime();
				if (rem <= 0L) {
					break;
				}
				LockSupport.parkNanos(flight, rem);
				if (Thread.interrupted()) {
					interrupted = true;
					break;
				}
			}
		}
		finally {
			node.thread = null;
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
		return flight.waiters.get() == DONE_SENTINEL ? readCompletedResult(flight, dfa, clearEpoch) : null;
	}

	/**
	 * Bounded read-only spin polling {@code flight.waiters} for
	 * {@link #DONE_SENTINEL} before allocating a {@link WaiterNode} or parking
	 * in kernel {@code futex}. Avoids kernel sleep/wakeup overhead on fast
	 * sub-10-microsecond cold edges with zero allocations and zero CAS writes.
	 */
	static boolean spinAwait(@NotNull InFlight flight, long spinUntilNanos) {
		for (int batch = 0; batch < MAX_SPIN_BATCHES; batch++) {
			for (int i = 0; i < SPIN_BATCH; i++) {
				if (flight.waiters.get() == DONE_SENTINEL) {
					return true;
				}
			}
			if (System.nanoTime() - spinUntilNanos >= 0L) {
				return flight.waiters.get() == DONE_SENTINEL;
			}
		}
		return flight.waiters.get() == DONE_SENTINEL;
	}

	@Nullable
	private static DFAState readCompletedResult(@NotNull InFlight flight, @NotNull DFA dfa, int clearEpoch) {
		DFAState res = flight.result;
		return (res != null && dfa.getClearEpoch() == clearEpoch) ? res : null;
	}

	@Nullable
	private AtomicReferenceArray<InFlight> ensureMultiThreadSlots(long tid) {
		long first = firstColdThreadId;
		if (first == tid) {
			return null;
		}
		if (first != MULTI_THREAD) {
			if (first == 0L && FIRST_TID_UPDATER.compareAndSet(this, 0L, tid)) {
				return null;
			}
			firstColdThreadId = MULTI_THREAD;
		}
		AtomicReferenceArray<InFlight> table = slots;
		if (table == null) {
			AtomicReferenceArray<InFlight> created = new AtomicReferenceArray<>(SLOT_COUNT << 4);
			table = SLOTS_UPDATER.compareAndSet(this, null, created) ? created : slots;
		}
		return table;
	}

	static int slotIndex(@NotNull DFA dfa, @Nullable DFAState fromState, int symbol, int clearEpoch) {
		int h = System.identityHashCode(dfa);
		h = 31 * h + System.identityHashCode(fromState);
		h = 31 * h + symbol;
		h = 31 * h + clearEpoch;
		h ^= (h >>> 16);
		h *= 0x85EBCA6B;
		h ^= (h >>> 13);
		return (h & SLOT_MASK) << 4;
	}

	@SuppressWarnings("deprecation")
	private static long currentThreadId() {
		return Thread.currentThread().getId();
	}
}
