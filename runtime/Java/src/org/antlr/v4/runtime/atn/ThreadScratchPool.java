/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.SoftReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Dual-tier bounded scratch pool for {@link ParserATNSimulator} ATN-simulation
 * buffers, supporting both platform threads (zero-regression {@link ThreadLocal}
 * fast path) and JDK 21+ Project Loom virtual threads (bounded lock-free striped
 * {@link AtomicReferenceArray} of {@link SoftReference}s).
 *
 * <p><strong>Memory &amp; Loom invariants:</strong></p>
 * <ul>
 *   <li>On JDK 8–20 and plain platform {@link Thread} instances on JDK 21+,
 *       {@link #isCurrentThreadVirtual()} returns {@code false} without loading
 *       {@link VirtualThreadDetector} or {@link VirtualPoolHolder}, avoiding
 *       cold {@code LambdaForm} class generation and stripe allocation.</li>
 *   <li>On JDK 21+ virtual threads, {@link #THREAD_SCRATCH} is never touched,
 *       preventing {@code 10k–100k} parked virtual threads from pinning
 *       per-thread scratch buffers while achieving high reuse across
 *       1-virtual-thread-per-request workloads (at most {@code 128} pooled
 *       entries globally).</li>
 *   <li><strong>JMM &amp; ownership contract:</strong> {@link ThreadScratch#clearAndTrim()}
 *       always executes strictly <em>before</em> CAS-publishing
 *       {@link ThreadScratch#selfRef} into an empty or GC-cleared slot, and
 *       checkout captures a strong local reference <em>before</em> claiming
 *       exclusive ownership via {@code compareAndSet(slot, ref, null)}.</li>
 * </ul>
 *
 * <p>Package-private; never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class ThreadScratchPool {
	static final byte MODE_NONE = 0;
	static final byte MODE_PLATFORM = 1;
	static final byte MODE_VIRTUAL = 2;

	private static final int PROBE_LIMIT = 4;
	private static final int MIN_VIRTUAL_POOL_SIZE = 16;
	private static final int MAX_VIRTUAL_POOL_SIZE = 128;
	/** 32 references (128 B under COOPS / 256 B non-COOPS) per virtual-thread stripe for 128-byte cache-line isolation. */
	private static final int VIRTUAL_STRIPE_STRIDE = 32;
	/** 32 leading reference slots isolating logical slot 0 from the array header's 128-byte cache line. */
	private static final int LEADING_PAD = 32;

	private static final int MAX_POOLED_SCRATCH_CAPACITY = ParserATNSimulator.MAX_POOLED_SCRATCH_CAPACITY;
	private static final int MAX_POOLED_CONTEXT_CACHE_CAPACITY = 16384;

	/**
	 * Per-platform-thread 1-element bootstrap {@code Object[]} slot holding
	 * {@code SoftReference<ThreadScratch>} at index {@code 0}. Using a
	 * bootstrap-loaded {@code Object[]} avoids retaining this runtime's
	 * {@link ClassLoader} via {@code ThreadLocalMap.Entry.value} while keeping
	 * checkout/release to one {@link ThreadLocal#get()} with zero
	 * {@code ThreadLocal.set()} hash probes.
	 */
	private static final ThreadLocal<Object[]> THREAD_SCRATCH = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	private ThreadScratchPool() {
	}

	/**
	 * Lazy holder isolating {@link MethodHandles} lookup for JDK 21+
	 * {@code Thread.isVirtual()} so platform-thread workloads running plain
	 * {@link Thread} instances never trigger {@code LambdaForm} class
	 * generation during cold startup.
	 */
	private static final class VirtualThreadDetector {
		@Nullable
		static final MethodHandle IS_VIRTUAL_MH = resolveIsVirtualHandle();

		@Nullable
		private static MethodHandle resolveIsVirtualHandle() {
			try {
				return MethodHandles.publicLookup().findVirtual(
					Thread.class, "isVirtual", MethodType.methodType(boolean.class));
			}
			catch (NoSuchMethodException | IllegalAccessException e) {
				return null;
			}
		}
	}

	static boolean isCurrentThreadVirtual() {
		Thread current = Thread.currentThread();
		if (current.getClass() == Thread.class) {
			return false;
		}
		MethodHandle mh = VirtualThreadDetector.IS_VIRTUAL_MH;
		if (mh == null) {
			return false;
		}
		try {
			return (boolean) mh.invokeExact(current);
		}
		catch (Throwable t) {
			return false;
		}
	}

	static int computeVirtualPoolSize(int processors) {
		if (processors <= (MIN_VIRTUAL_POOL_SIZE >>> 1)) {
			return MIN_VIRTUAL_POOL_SIZE;
		}
		if (processors >= (MAX_VIRTUAL_POOL_SIZE >>> 1)) {
			return MAX_VIRTUAL_POOL_SIZE;
		}
		int doubled = processors << 1;
		return 1 << (32 - Integer.numberOfLeadingZeros(doubled - 1));
	}

	/** Lazy holder avoiding stripe-array allocation on JDK 8–20 and platform-thread-only JVMs. */
	private static final class VirtualPoolHolder {
		static final int LOGICAL_SLOTS = computeVirtualPoolSize(Runtime.getRuntime().availableProcessors());
		static final AtomicReferenceArray<SoftReference<ThreadScratch>> SLOTS =
			new AtomicReferenceArray<>(LEADING_PAD + LOGICAL_SLOTS * VIRTUAL_STRIPE_STRIDE);
	}

	@NotNull
	@SuppressWarnings("unchecked")
	static ThreadScratch acquirePlatform() {
		Object[] slot = THREAD_SCRATCH.get();
		SoftReference<ThreadScratch> ref = (SoftReference<ThreadScratch>) slot[0];
		ThreadScratch ts = ref != null ? ref.get() : null;
		if (ts != null) {
			slot[0] = null;
			return ts;
		}
		return new ThreadScratch();
	}

	static void releasePlatform(@NotNull ThreadScratch ts) {
		ts.clearAndTrim();
		THREAD_SCRATCH.get()[0] = ts.selfRef;
	}

	@NotNull
	static ThreadScratch acquireVirtual() {
		return acquireFromStripes(VirtualPoolHolder.SLOTS, VIRTUAL_STRIPE_STRIDE, LEADING_PAD);
	}

	static void releaseVirtual(@NotNull ThreadScratch ts) {
		releaseToStripes(VirtualPoolHolder.SLOTS, ts, VIRTUAL_STRIPE_STRIDE, LEADING_PAD);
	}

	@NotNull
	static ThreadScratch acquireFromStripes(@NotNull AtomicReferenceArray<SoftReference<ThreadScratch>> pool) {
		return acquireFromStripes(pool, 1, 0);
	}

	@NotNull
	static ThreadScratch acquireFromStripes(@NotNull AtomicReferenceArray<SoftReference<ThreadScratch>> pool,
											int stride,
											int leadingPad) {
		final int logicalCount = (pool.length() - leadingPad) / stride;
		final int mask = logicalCount - 1;
		final int start = OpenTableBase.mix32(System.identityHashCode(Thread.currentThread())) & mask;
		for (int i = 0; i < PROBE_LIMIT; i++) {
			int slot = leadingPad + (((start + i) & mask) * stride);
			SoftReference<ThreadScratch> ref = pool.get(slot);
			if (ref == null) {
				continue;
			}
			ThreadScratch ts = ref.get();
			if (ts == null) {
				// Evict dead SoftReference so returners never spin on cleared entries.
				pool.compareAndSet(slot, ref, null);
				continue;
			}
			if (pool.compareAndSet(slot, ref, null)) {
				return ts;
			}
		}
		return new ThreadScratch();
	}

	static void releaseToStripes(@NotNull AtomicReferenceArray<SoftReference<ThreadScratch>> pool,
								 @NotNull ThreadScratch ts) {
		releaseToStripes(pool, ts, 1, 0);
	}

	static void releaseToStripes(@NotNull AtomicReferenceArray<SoftReference<ThreadScratch>> pool,
								 @NotNull ThreadScratch ts,
								 int stride,
								 int leadingPad) {
		// clearAndTrim() strictly happens-before volatile CAS publication of selfRef.
		ts.clearAndTrim();
		final int logicalCount = (pool.length() - leadingPad) / stride;
		final int mask = logicalCount - 1;
		final int start = OpenTableBase.mix32(System.identityHashCode(Thread.currentThread())) & mask;
		final SoftReference<ThreadScratch> selfRef = ts.selfRef;
		for (int i = 0; i < PROBE_LIMIT; i++) {
			int slot = leadingPad + (((start + i) & mask) * stride);
			SoftReference<ThreadScratch> existing = pool.get(slot);
			if ((existing == null || existing.get() == null)
				&& pool.compareAndSet(slot, existing, selfRef)) {
				return;
			}
		}
		// All probed slots hold live pooled scratches; drop ts for GC.
	}

	/**
	 * Stateless ATN-simulation scratch bundle checked out for a single cold
	 * prediction session and cleared/trimmed before returning to the pool.
	 */
	static final class ThreadScratch {
		static final int DIRTY_EC = 1;
		static final int DIRTY_RC = 1 << 1;
		static final int DIRTY_CTX = 1 << 2;
		static final int DIRTY_OPT = 1 << 3;
		static final int DIRTY_CD = 1 << 4;
		static final int DIRTY_START = 1 << 5;
		static final int DIRTY_PREC = 1 << 6;
		static final int DIRTY_PREC_ALT1 = 1 << 7;
		static final int DIRTY_PRED_MEMO = 1 << 8;
		static final int DIRTY_START_RET = 1 << 9;
		static final int DIRTY_SHADOW_EXPAND = 1 << 10;

		final SoftReference<ThreadScratch> selfRef = new SoftReference<>(this);
		int dirtyMask;
		@Nullable EpsilonClosure epsilonClosure;
		@Nullable ReachComputation reachComputation;
		@Nullable PredictionContextCache contextCache;
		@Nullable ContextIdentityMap optimizeVisited;
		@Nullable ConflictDetector conflictDetector;
		@Nullable RetainedConfigSet startConfigs;
		@Nullable RetainedConfigSet precedenceConfigs;
		@Nullable ClearableIntObjectHashMap<PredictionContext> precedenceAlt1;
		@Nullable ParserATNSimulator.PurePredicateMemo predMemoRoot;
		@Nullable ParserATNSimulator.PurePredicateMemo activePredMemo;
		@Nullable int[] startReturnStates;
		@Nullable ShadowFullDFA.ExpandScratch shadowExpand;

		@NotNull
		EpsilonClosure epsilonClosure(@NotNull ParserATNSimulator sim) {
			EpsilonClosure ec = epsilonClosure;
			if (ec == null) {
				ec = new EpsilonClosure(sim);
				epsilonClosure = ec;
			}
			else {
				ec.rebind(sim);
			}
			dirtyMask |= DIRTY_EC;
			return ec;
		}

		@NotNull
		ReachComputation reachComputation(@NotNull ParserATNSimulator sim) {
			ReachComputation rc = reachComputation;
			if (rc == null) {
				rc = new ReachComputation(sim);
				reachComputation = rc;
			}
			else {
				rc.rebind(sim);
			}
			dirtyMask |= DIRTY_RC;
			return rc;
		}

		@NotNull
		PredictionContextCache contextCache() {
			PredictionContextCache c = contextCache;
			if (c == null) {
				c = new PredictionContextCache();
				contextCache = c;
			}
			dirtyMask |= DIRTY_CTX;
			return c;
		}

		@NotNull
		ConflictDetector conflictDetector() {
			dirtyMask |= DIRTY_CD;
			ConflictDetector cd = conflictDetector;
			if (cd == null) {
				cd = new ConflictDetector();
				conflictDetector = cd;
			}
			return cd;
		}

		@NotNull
		ParserATNSimulator.PurePredicateMemo pushPredMemoFrame(int startIndex) {
			ParserATNSimulator.PurePredicateMemo cur = activePredMemo;
			ParserATNSimulator.PurePredicateMemo frame;
			if (cur == null) {
				frame = predMemoRoot;
				if (frame == null) {
					frame = new ParserATNSimulator.PurePredicateMemo();
					predMemoRoot = frame;
				}
				frame.parent = null;
			}
			else {
				frame = cur.child;
				if (frame == null) {
					frame = new ParserATNSimulator.PurePredicateMemo();
					cur.child = frame;
				}
				frame.parent = cur;
			}
			dirtyMask |= DIRTY_PRED_MEMO;
			frame.resetForFrame(startIndex);
			activePredMemo = frame;
			return frame;
		}

		void popPredMemoFrame(@NotNull ParserATNSimulator.PurePredicateMemo frame) {
			ParserATNSimulator.PurePredicateMemo parent = frame.parent;
			frame.clear();
			frame.parent = null;
			activePredMemo = parent;
		}

		@Nullable
		ParserATNSimulator.PurePredicateMemo currentPredMemo(int startIndex) {
			ParserATNSimulator.PurePredicateMemo cur = activePredMemo;
			return (cur != null && cur.startIndex == startIndex) ? cur : null;
		}

		/**
		 * Clears and trims all dirty scratch structures prior to pool
		 * publication (strictly happens-before CAS/ThreadLocal release).
		 * Intentionally kept strictly above HotSpot C2's {@code FreqInlineSize}
		 * ({@code > 325 B}) so {@link #releasePlatform} / {@link #releaseVirtual}
		 * callers stay well below {@code InlineSmallCode}.
		 */
		void clearAndTrim() {
			final int mask = dirtyMask;
			if (mask == 0) {
				return;
			}
			dirtyMask = 0;
			if ((mask & DIRTY_EC) != 0 && epsilonClosure != null) {
				epsilonClosure.unbind();
				if (epsilonClosure.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
					epsilonClosure = null;
				}
			}
			if ((mask & DIRTY_RC) != 0 && reachComputation != null) {
				reachComputation.unbind();
			}
			if ((mask & DIRTY_CD) != 0 && conflictDetector != null && conflictDetector.isOversized()) {
				conflictDetector = null;
			}
			if ((mask & DIRTY_CTX) != 0 && contextCache != null) {
				if (contextCache.isOversized(MAX_POOLED_CONTEXT_CACHE_CAPACITY)) {
					contextCache = null;
				}
				else {
					contextCache.clear();
				}
			}
			if ((mask & DIRTY_OPT) != 0 && optimizeVisited != null) {
				if (optimizeVisited.capacity() > MAX_POOLED_SCRATCH_CAPACITY) {
					optimizeVisited = null;
				}
				else {
					optimizeVisited.clear();
				}
			}
			if ((mask & DIRTY_PREC_ALT1) != 0 && precedenceAlt1 != null) {
				if (precedenceAlt1.capacity() > MAX_POOLED_SCRATCH_CAPACITY) {
					precedenceAlt1 = null;
				}
				else {
					precedenceAlt1.clear();
				}
			}
			if ((mask & DIRTY_START) != 0 && startConfigs != null) {
				startConfigs.releaseAndTrim(MAX_POOLED_SCRATCH_CAPACITY);
			}
			if ((mask & DIRTY_PREC) != 0 && precedenceConfigs != null) {
				precedenceConfigs.releaseAndTrim(MAX_POOLED_SCRATCH_CAPACITY);
			}
			if ((mask & DIRTY_PRED_MEMO) != 0) {
				if (predMemoRoot != null) {
					predMemoRoot.clear();
					predMemoRoot.parent = null;
					predMemoRoot.child = null;
				}
				activePredMemo = null;
			}
			if ((mask & DIRTY_START_RET) != 0
				&& startReturnStates != null
				&& startReturnStates.length > MAX_POOLED_SCRATCH_CAPACITY) {
				startReturnStates = null;
			}
			if ((mask & DIRTY_SHADOW_EXPAND) != 0 && shadowExpand != null) {
				if (shadowExpand.isOversized(MAX_POOLED_SCRATCH_CAPACITY)) {
					shadowExpand = null;
				}
				else {
					shadowExpand.trim(MAX_POOLED_SCRATCH_CAPACITY);
				}
			}
		}
	}
}
