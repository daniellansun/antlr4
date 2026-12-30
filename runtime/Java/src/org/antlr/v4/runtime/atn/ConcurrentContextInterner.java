/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Package-private sharded flat open-addressed concurrent interner for
 * {@link PredictionContext} instances stored in {@link ATN}.
 *
 * <p><strong>PERF &amp; JMM:</strong></p>
 * <ul>
 *   <li>Direct O(1) depth-1 cache backed by a single volatile-published
 *       {@link AtomicReferenceArray} (local children in {@code [0, N)}, full
 *       children in {@code [N, 2N)}), matching the shards' exact atomic
 *       publication protocol with zero locks, zero plain-store data races, and
 *       O(1) array swap on {@link #clear()}.</li>
 *   <li>Grammar-adaptive power-of-two cache-line-aligned shards ({@code 4..128}
 *       for parser ATNs based on state count; {@code 16} for lexers) at 0.5
 *       load factor, balancing L2 cache density on small grammars with
 *       low-contention scalability on large compilers.</li>
 * </ul>
 *
 * <p>Never exposed on any {@code public} or {@code protected} API.</p>
 */
final class ConcurrentContextInterner {
	private static final int DEFAULT_SHARD_BITS = 7;
	private static final int MAX_SHARD_CAPACITY = 1 << 30;
	private static final int MAX_EMPTY_CHILDREN_CACHE = 65536;
	/**
	 * Transient migration sentinel placed in {@link #emptyChildren} slots only
	 * during cold {@link #hintMaxState(int)} resizing so lock-free readers and
	 * CAS writers linearize against concurrent shard migration without locks on
	 * steady-state hot paths.
	 */
	private static final SingletonPredictionContext MOVED =
		new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, -2);

	private final int shardMask;
	private final int shardShift;
	private final int initialShardCapacity;
	private final AtomicReferenceArray<Shard> shards;

	/**
	 * Authoritative direct-indexed depth-1 store for
	 * {@code SingletonPredictionContext(EMPTY_*, rs)}. Slots {@code [0, halfLen)}
	 * hold {@link PredictionContext#EMPTY_LOCAL} children; slots
	 * {@code [halfLen, 2*halfLen)} hold {@link PredictionContext#EMPTY_FULL}
	 * children. Published exclusively through {@link AtomicReferenceArray}
	 * lock-free CAS semantics, eliminating shard locks and shard-table
	 * allocations for depth-1 contexts.
	 */
	private volatile AtomicReferenceArray<SingletonPredictionContext> emptyChildren;
	private volatile int emptyHalfLen;
	private volatile boolean emptyChildrenDirty;
	/** Set whenever any depth-1 {@code EMPTY_LOCAL}/{@code EMPTY_FULL} singleton is stored in shards. */
	private volatile boolean hasShardDepth1Entries;

	ConcurrentContextInterner(int initialShardCapacity) {
		this(DEFAULT_SHARD_BITS, initialShardCapacity);
	}

	ConcurrentContextInterner(int shardBits, int initialShardCapacity) {
		int bits = Math.max(1, Math.min(12, shardBits));
		int count = 1 << bits;
		this.shardMask = count - 1;
		this.shardShift = 32 - bits;
		int cap = 16;
		while (cap < initialShardCapacity && cap < MAX_SHARD_CAPACITY) {
			cap <<= 1;
		}
		this.initialShardCapacity = cap;
		this.shards = new AtomicReferenceArray<>(count);
	}

	/**
	 * Creates a grammar-adaptive interner sized for an ATN's state count
	 * (small DSLs avoid 128-shard overhead; large grammars retain 128-way
	 * parallel scalability while allocating padded shards lazily on demand).
	 */
	static ConcurrentContextInterner forATN(@NotNull ATNType grammarType, int stateCount) {
		if (grammarType != ATNType.PARSER) {
			return new ConcurrentContextInterner(4, 16);
		}
		if (stateCount <= 0 || stateCount >= 2048) {
			return new ConcurrentContextInterner(7, 64);  // 128 lazy shards
		}
		if (stateCount >= 512) {
			return new ConcurrentContextInterner(5, 128); // 32 lazy shards
		}
		if (stateCount >= 128) {
			return new ConcurrentContextInterner(4, 32);  // 16 lazy shards
		}
		return new ConcurrentContextInterner(2, 16);      // 4 lazy shards
	}

	/**
	 * Lazily creates and publishes {@link ATN#contextCache}, sizing shards and
	 * the lock-free depth-1 {@code emptyChildren} cache from the ATN's state
	 * count strictly before volatile publication so {@code Tool}-side ATNs pay
	 * zero interner allocation and deserialized ATNs avoid double allocation.
	 */
	@NotNull
	static ConcurrentContextInterner initForATN(@NotNull ATN atn) {
		synchronized (atn.shadowFullDfaLock) {
			ConcurrentContextInterner cur = atn.contextCache;
			if (cur != null) {
				return cur;
			}
			ATNState[] snap = atn.statesSnapshot;
			int n = snap != null ? snap.length : atn.states.size();
			ConcurrentContextInterner created = forATN(atn.grammarType, n);
			if (n > 0) {
				created.initEmptyChildrenUnpublished(n);
			}
			atn.contextCache = created;
			return created;
		}
	}

	/**
	 * Initializes {@link #emptyChildren} on a freshly constructed, unpublished
	 * interner prior to volatile publication in {@link #initForATN(ATN)}.
	 * Must never be invoked after the interner is reachable by another thread.
	 */
	private void initEmptyChildrenUnpublished(int stateCount) {
		if (stateCount <= 0) {
			return;
		}
		int half = Math.min(stateCount, MAX_EMPTY_CHILDREN_CACHE);
		this.emptyHalfLen = half;
		this.emptyChildren = new AtomicReferenceArray<>(half << 1);
	}

	/**
	 * Sizes the fixed-length {@link AtomicReferenceArray} depth-1 store once the
	 * ATN's final state count is known (e.g., at the end of deserialization).
	 *
	 * <p>Serialized via {@code synchronized (this)} against concurrent
	 * {@link #hintMaxState(int)} and {@link #clear()} calls, and linearized
	 * against concurrent lock-free {@link #tryInternEmptyChild} and
	 * {@link Shard#internSlow} calls via transient {@link #MOVED} sentinels.</p>
	 */
	synchronized void hintMaxState(int stateCount) {
		if (stateCount <= 0) {
			return;
		}
		int half = Math.min(stateCount, MAX_EMPTY_CHILDREN_CACHE);
		AtomicReferenceArray<SingletonPredictionContext> oldArr = this.emptyChildren;
		if (oldArr != null && (oldArr.length() >>> 1) == half && !this.hasShardDepth1Entries) {
			return;
		}
		int nextLen = half << 1;
		SingletonPredictionContext[] copied = new SingletonPredictionContext[nextLen];
		boolean seeded = false;

		// 1. Freeze oldArr (CAS null -> MOVED) so no concurrent tryInternEmptyChild can
		//    publish into oldArr after we inspect a slot; copy in-range entries and spill
		//    any shrunk out-of-range entries into shards.
		if (oldArr != null) {
			int oldHalf = oldArr.length() >>> 1;
			int copyHalf = Math.min(oldHalf, half);
			for (int i = 0; i < copyHalf; i++) {
				SingletonPredictionContext v = freezeSlot(oldArr, i);
				if (v != null) {
					copied[i] = v;
					seeded = true;
				}
				SingletonPredictionContext vf = freezeSlot(oldArr, oldHalf + i);
				if (vf != null) {
					copied[half + i] = vf;
					seeded = true;
				}
			}
			for (int i = copyHalf; i < oldHalf; i++) {
				SingletonPredictionContext v = freezeSlot(oldArr, i);
				if (v != null) {
					internIntoShardUnchecked(v);
					this.hasShardDepth1Entries = true;
				}
				SingletonPredictionContext vf = freezeSlot(oldArr, oldHalf + i);
				if (vf != null) {
					internIntoShardUnchecked(vf);
					this.hasShardDepth1Entries = true;
				}
			}
		}

		// 2. Publish next pre-filled with MOVED so concurrent tryInternEmptyChild pauses
		//    briefly and any in-flight Shard.internSlow sees emptyChildren != null and
		//    defers new in-range depth-1 inserts back to tryInternEmptyChild.
		AtomicReferenceArray<SingletonPredictionContext> next = new AtomicReferenceArray<>(nextLen);
		for (int i = 0; i < nextLen; i++) {
			next.lazySet(i, MOVED);
		}
		this.emptyHalfLen = half;
		this.emptyChildren = next;

		// 3. Synchronize with each existing shard after publishing next to capture every
		//    in-range depth-1 singleton already committed to shards before step 2.
		if (migrateShardDepth1Entries(copied, half)) {
			seeded = true;
			this.hasShardDepth1Entries = true;
		}

		// 4. Write dirty flag strictly before replacing MOVED sentinels so any thread
		//    observing a cleared null slot sets emptyChildrenDirty = true strictly after this store.
		this.emptyChildrenDirty = seeded;
		for (int i = 0; i < nextLen; i++) {
			next.set(i, copied[i]);
		}
	}

	@Nullable
	private static SingletonPredictionContext freezeSlot(AtomicReferenceArray<SingletonPredictionContext> arr, int idx) {
		while (true) {
			SingletonPredictionContext v = arr.get(idx);
			if (v == null) {
				if (arr.compareAndSet(idx, null, MOVED)) {
					return null;
				}
			}
			else {
				return v == MOVED ? null : v;
			}
		}
	}

	private boolean migrateShardDepth1Entries(SingletonPredictionContext[] copied, int half) {
		boolean migrated = false;
		for (int i = 0, n = shards.length(); i < n; i++) {
			Shard s = shards.get(i);
			if (s == null) {
				continue;
			}
			synchronized (s) {
				AtomicReferenceArray<PredictionContext> t = s.table;
				if (t == null) {
					continue;
				}
				for (int j = 0, m = t.length(); j < m; j++) {
					PredictionContext e = t.get(j);
					if (e != null && e.getClass() == SingletonPredictionContext.class) {
						SingletonPredictionContext sc = (SingletonPredictionContext) e;
						int rs = sc.returnState;
						if (rs >= 0 && rs < half) {
							if (sc.parent == PredictionContext.EMPTY_LOCAL) {
								if (copied[rs] == null) {
									copied[rs] = sc;
									migrated = true;
								}
							}
							else if (sc.parent == PredictionContext.EMPTY_FULL) {
								if (copied[half + rs] == null) {
									copied[half + rs] = sc;
									migrated = true;
								}
							}
						}
					}
				}
			}
		}
		return migrated;
	}

	private static boolean isDepth1EmptySingleton(@NotNull PredictionContext ctx) {
		if (ctx.getClass() != SingletonPredictionContext.class) {
			return false;
		}
		PredictionContext p = ((SingletonPredictionContext) ctx).parent;
		return p == PredictionContext.EMPTY_LOCAL || p == PredictionContext.EMPTY_FULL;
	}

	boolean isInEmptyChildrenRange(@NotNull PredictionContext ctx) {
		if (ctx.getClass() != SingletonPredictionContext.class) {
			return false;
		}
		SingletonPredictionContext sc = (SingletonPredictionContext) ctx;
		PredictionContext p = sc.parent;
		if (p != PredictionContext.EMPTY_LOCAL && p != PredictionContext.EMPTY_FULL) {
			return false;
		}
		int rs = sc.returnState;
		if (rs < 0) {
			return false;
		}
		AtomicReferenceArray<SingletonPredictionContext> arr = this.emptyChildren;
		return arr != null && rs < (arr.length() >>> 1);
	}

	/**
	 * O(1) direct-indexed fast lookup for canonical depth-1
	 * {@code SingletonPredictionContext(EMPTY_LOCAL/EMPTY_FULL, returnState)},
	 * returning {@code null} on miss or for deeper/array/custom contexts.
	 */
	@Nullable
	PredictionContext getEmptyChildFast(@NotNull PredictionContext ctx) {
		if (ctx.getClass() != SingletonPredictionContext.class) {
			return null;
		}
		SingletonPredictionContext sc = (SingletonPredictionContext) ctx;
		int rs = sc.returnState;
		if (rs < 0) {
			return null;
		}
		PredictionContext p = sc.parent;
		final boolean isLocal;
		if (p == PredictionContext.EMPTY_LOCAL) {
			isLocal = true;
		}
		else if (p == PredictionContext.EMPTY_FULL) {
			isLocal = false;
		}
		else {
			return null;
		}
		while (true) {
			AtomicReferenceArray<SingletonPredictionContext> arr = emptyChildren;
			if (arr == null) {
				return null;
			}
			int half = arr.length() >>> 1;
			if (rs >= half) {
				return null;
			}
			SingletonPredictionContext v = arr.get(isLocal ? rs : (half + rs));
			if (v != MOVED) {
				return v;
			}
			Thread.yield();
		}
	}

	/**
	 * Authoritative lock-free CAS lookup/intern for canonical depth-1
	 * {@code SingletonPredictionContext(EMPTY_LOCAL/EMPTY_FULL, returnState)}
	 * within {@link #emptyChildren} bounds. Returns {@code null} when
	 * {@code ctx} is not an eligible in-range depth-1 singleton (or when
	 * {@link #emptyChildren} has not been sized yet).
	 */
	@Nullable
	PredictionContext tryInternEmptyChild(@NotNull PredictionContext ctx) {
		if (ctx.getClass() != SingletonPredictionContext.class) {
			return null;
		}
		final SingletonPredictionContext sc = (SingletonPredictionContext) ctx;
		final PredictionContext p = sc.parent;
		final boolean isLocal;
		if (p == PredictionContext.EMPTY_LOCAL) {
			isLocal = true;
		}
		else if (p == PredictionContext.EMPTY_FULL) {
			isLocal = false;
		}
		else {
			return null;
		}
		final int rs = sc.returnState;
		if (rs < 0) {
			return null;
		}
		while (true) {
			AtomicReferenceArray<SingletonPredictionContext> snap = emptyChildren;
			if (snap == null) {
				return null;
			}
			int half = snap.length() >>> 1;
			if (rs >= half) {
				return null;
			}
			int slot = isLocal ? rs : (half + rs);
			SingletonPredictionContext existing = snap.get(slot);
			if (existing != null) {
				if (existing != MOVED) {
					return existing;
				}
				Thread.yield();
				continue;
			}
			if (!emptyChildrenDirty) {
				emptyChildrenDirty = true;
			}
			if (snap != emptyChildren) {
				continue;
			}
			if (snap.compareAndSet(slot, null, sc)) {
				return sc;
			}
			SingletonPredictionContext winner = snap.get(slot);
			if (winner != null && winner != MOVED) {
				return winner;
			}
		}
	}

	private Shard getOrCreateShard(int shardIndex) {
		Shard s = shards.get(shardIndex);
		if (s != null) {
			return s;
		}
		Shard created = new Shard(initialShardCapacity);
		if (shards.compareAndSet(shardIndex, null, created)) {
			return created;
		}
		return shards.get(shardIndex);
	}

	@Nullable
	PredictionContext get(@NotNull PredictionContext ctx) {
		PredictionContext fast = getEmptyChildFast(ctx);
		if (fast != null) {
			return fast;
		}
		return getFromShard(ctx);
	}

	@Nullable
	PredictionContext getFromShard(@NotNull PredictionContext ctx) {
		final int h = ctx.cachedHashCode;
		final Shard s = shards.get((h >>> shardShift) & shardMask);
		if (s == null) {
			return null;
		}
		final AtomicReferenceArray<PredictionContext> t = s.table;
		if (t == null) {
			return null;
		}
		final int mask = t.length() - 1;
		int slot = (h ^ (h >>> 16)) & mask;
		while (true) {
			PredictionContext e = t.get(slot);
			if (e == null) {
				return null;
			}
			if (e == ctx || (e.cachedHashCode == h && e.equals(ctx))) {
				return e;
			}
			slot = (slot + 1) & mask;
		}
	}

	@NotNull
	PredictionContext intern(@NotNull PredictionContext ctx) {
		while (true) {
			PredictionContext fast = tryInternEmptyChild(ctx);
			if (fast != null) {
				return fast;
			}
			final int h = ctx.cachedHashCode;
			final Shard s = getOrCreateShard((h >>> shardShift) & shardMask);
			final AtomicReferenceArray<PredictionContext> t = s.table;
			if (t != null) {
				final int mask = t.length() - 1;
				int slot = (h ^ (h >>> 16)) & mask;
				while (true) {
					PredictionContext e = t.get(slot);
					if (e == null) {
						break;
					}
					if (e == ctx || (e.cachedHashCode == h && e.equals(ctx))) {
						return e;
					}
					slot = (slot + 1) & mask;
				}
			}
			if (!hasShardDepth1Entries && isDepth1EmptySingleton(ctx)) {
				hasShardDepth1Entries = true;
			}
			PredictionContext interned = s.internSlow(ctx, h, this);
			if (interned != null) {
				return interned;
			}
		}
	}

	/**
	 * Interns {@code ctx} when the caller already verified {@link #get} missed,
	 * avoiding a redundant lock-free shard scan before entering {@link Shard#internSlow}.
	 * Depth-1 {@code EMPTY_LOCAL}/{@code EMPTY_FULL} contexts still complete
	 * lock-free in {@link #emptyChildren} without touching any shard.
	 */
	@NotNull
	PredictionContext internAfterMiss(@NotNull PredictionContext ctx) {
		while (true) {
			PredictionContext fast = tryInternEmptyChild(ctx);
			if (fast != null) {
				return fast;
			}
			if (!hasShardDepth1Entries && isDepth1EmptySingleton(ctx)) {
				hasShardDepth1Entries = true;
			}
			final int h = ctx.cachedHashCode;
			PredictionContext interned = getOrCreateShard((h >>> shardShift) & shardMask).internSlow(ctx, h, this);
			if (interned != null) {
				return interned;
			}
		}
	}

	private void internIntoShardUnchecked(@NotNull PredictionContext ctx) {
		final int h = ctx.cachedHashCode;
		getOrCreateShard((h >>> shardShift) & shardMask).internSlow(ctx, h, null);
	}

	int size() {
		int total = 0;
		AtomicReferenceArray<SingletonPredictionContext> arr = emptyChildren;
		int half = 0;
		if (arr != null && emptyChildrenDirty) {
			half = arr.length() >>> 1;
			for (int i = 0, len = arr.length(); i < len; i++) {
				SingletonPredictionContext v = arr.get(i);
				if (v != null && v != MOVED) {
					total++;
				}
			}
		}
		boolean dedupShardDepth1 = hasShardDepth1Entries && arr != null && half > 0;
		for (int i = 0, n = shards.length(); i < n; i++) {
			Shard s = shards.get(i);
			if (s == null) {
				continue;
			}
			if (!dedupShardDepth1) {
				total += s.size();
			}
			else {
				total += countUniqueShardEntries(s, arr, half);
			}
		}
		return total;
	}

	private static int countUniqueShardEntries(Shard s,
											   AtomicReferenceArray<SingletonPredictionContext> arr,
											   int half) {
		AtomicReferenceArray<PredictionContext> t = s.table;
		if (t == null) {
			return 0;
		}
		int count = 0;
		for (int i = 0, len = t.length(); i < len; i++) {
			PredictionContext e = t.get(i);
			if (e == null) {
				continue;
			}
			if (e.getClass() == SingletonPredictionContext.class) {
				SingletonPredictionContext sc = (SingletonPredictionContext) e;
				int rs = sc.returnState;
				if (rs >= 0 && rs < half) {
					if (sc.parent == PredictionContext.EMPTY_LOCAL && arr.get(rs) == sc) {
						continue;
					}
					if (sc.parent == PredictionContext.EMPTY_FULL && arr.get(half + rs) == sc) {
						continue;
					}
				}
			}
			count++;
		}
		return count;
	}

	synchronized void clear() {
		for (int i = 0, n = shards.length(); i < n; i++) {
			Shard s = shards.get(i);
			if (s != null && s.table != null) {
				s.clear();
			}
		}
		hasShardDepth1Entries = false;
		if (emptyChildrenDirty) {
			// Clear dirty flag strictly before publishing the fresh array so any
			// concurrent tryInternEmptyChild seeing the new array sets dirty after this store.
			emptyChildrenDirty = false;
			int half = emptyHalfLen;
			emptyChildren = half > 0 ? new AtomicReferenceArray<>(half << 1) : null;
		}
	}

	/**
	 * Superclass isolating mutable shard fields ahead of {@link Shard}'s
	 * trailing padding longs so HotSpot field-packing cannot reorder
	 * {@code size} or {@code table} onto the next shard's 128-byte cache line.
	 * Fields are package-private (never {@code private}) so Java 8 {@code javac}
	 * emits zero synthetic {@code access$} bridges.
	 */
	private static class ShardFields {
		final int initialCapacity;
		int size;
		volatile AtomicReferenceArray<PredictionContext> table;

		ShardFields(int initialCapacity) {
			this.initialCapacity = initialCapacity;
		}
	}

	/**
	 * Cache-line-isolated shard ({@code 144 B} COOPS / {@code 152 B} non-COOPS /
	 * {@code 144 B} JDK 25 COH, {@code 0/16} adjacent 128-byte cache-line overlap
	 * across all 8-byte base alignments) preventing false sharing of monitor
	 * headers and occupancy counts during parallel DFA construction on both
	 * 64-byte x86-64 and 128-byte ARM64/spatial-prefetcher lines.
	 */
	private static final class Shard extends ShardFields {
		@SuppressWarnings("unused")
		long p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14;

		Shard(int initialCapacity) {
			super(initialCapacity);
		}

		@Nullable
		synchronized PredictionContext internSlow(PredictionContext ctx,
												  int h,
												  @Nullable ConcurrentContextInterner owner) {
			AtomicReferenceArray<PredictionContext> t = this.table;
			if (t == null) {
				if (owner != null && owner.isInEmptyChildrenRange(ctx)) {
					return null;
				}
				t = new AtomicReferenceArray<>(initialCapacity);
				int slot = (h ^ (h >>> 16)) & (initialCapacity - 1);
				t.lazySet(slot, ctx);
				this.size = 1;
				this.table = t;
				return ctx;
			}

			int len = t.length();
			int mask = len - 1;
			int slot = (h ^ (h >>> 16)) & mask;
			while (true) {
				PredictionContext e = t.get(slot);
				if (e == null) {
					break;
				}
				if (e == ctx || (e.cachedHashCode == h && e.equals(ctx))) {
					return e;
				}
				slot = (slot + 1) & mask;
			}

			if (owner != null && owner.isInEmptyChildrenRange(ctx)) {
				return null;
			}

			int nextSize = this.size + 1;
			if (nextSize >= (len >>> 1) && len < MAX_SHARD_CAPACITY) {
				int newLen = len << 1;
				int newMask = newLen - 1;
				AtomicReferenceArray<PredictionContext> next = new AtomicReferenceArray<>(newLen);
				for (int i = 0; i < len; i++) {
					PredictionContext existing = t.get(i);
					if (existing != null) {
						int eh = existing.cachedHashCode;
						int eslot = (eh ^ (eh >>> 16)) & newMask;
						while (next.get(eslot) != null) {
							eslot = (eslot + 1) & newMask;
						}
						next.lazySet(eslot, existing);
					}
				}
				int nslot = (h ^ (h >>> 16)) & newMask;
				while (next.get(nslot) != null) {
					nslot = (nslot + 1) & newMask;
				}
				next.lazySet(nslot, ctx);
				this.size = nextSize;
				this.table = next;
				return ctx;
			}

			if (nextSize >= len) {
				throw new OutOfMemoryError("ConcurrentContextInterner shard capacity exhausted");
			}
			t.lazySet(slot, ctx);
			this.size = nextSize;
			return ctx;
		}

		synchronized int size() {
			return this.size;
		}

		synchronized void clear() {
			this.table = null;
			this.size = 0;
		}
	}
}
