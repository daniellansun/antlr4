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

	private final int shardMask;
	private final int shardShift;
	private final Shard[] shards;

	/**
	 * Direct-indexed depth-1 cache for {@code SingletonPredictionContext(EMPTY_*, rs)}.
	 * Slots {@code [0, halfLen)} hold {@link PredictionContext#EMPTY_LOCAL} children;
	 * slots {@code [halfLen, 2*halfLen)} hold {@link PredictionContext#EMPTY_FULL} children.
	 * Published exclusively through {@link AtomicReferenceArray} volatile semantics.
	 */
	private volatile AtomicReferenceArray<SingletonPredictionContext> emptyChildren;
	private volatile int emptyHalfLen;
	private volatile boolean emptyChildrenDirty;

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
		Shard[] s = new Shard[count];
		for (int i = 0; i < count; i++) {
			s[i] = new Shard(cap);
		}
		this.shards = s;
	}

	/**
	 * Creates a grammar-adaptive interner sized for an ATN's state count
	 * (small DSLs avoid 128-shard cold memory overhead; large grammars retain
	 * 128-way parallel scalability).
	 */
	static ConcurrentContextInterner forATN(@NotNull ATNType grammarType, int stateCount) {
		if (grammarType != ATNType.PARSER) {
			return new ConcurrentContextInterner(4, 16);
		}
		if (stateCount <= 0 || stateCount >= 1500) {
			return new ConcurrentContextInterner(7, 256); // 128 shards
		}
		if (stateCount >= 512) {
			return new ConcurrentContextInterner(6, 128); // 64 shards
		}
		if (stateCount >= 128) {
			return new ConcurrentContextInterner(4, 64);  // 16 shards
		}
		return new ConcurrentContextInterner(2, 32);      // 4 shards
	}

	/**
	 * Sizes the fixed-length {@link AtomicReferenceArray} depth-1 cache once the
	 * ATN's final state count is known (e.g., at the end of deserialization).
	 */
	void hintMaxState(int stateCount) {
		if (stateCount <= 0) {
			return;
		}
		int half = Math.min(stateCount, MAX_EMPTY_CHILDREN_CACHE);
		this.emptyChildrenDirty = false;
		this.emptyHalfLen = half;
		this.emptyChildren = new AtomicReferenceArray<>(half << 1);
	}

	/**
	 * O(1) direct-indexed fast lookup for canonical depth-1
	 * {@code SingletonPredictionContext(EMPTY_LOCAL/EMPTY_FULL, returnState)},
	 * returning {@code null} on miss or for deeper/array/custom contexts.
	 */
	@Nullable
	PredictionContext getEmptyChildFast(@NotNull PredictionContext ctx) {
		if (ctx.getClass() == SingletonPredictionContext.class) {
			AtomicReferenceArray<SingletonPredictionContext> arr = emptyChildren;
			if (arr != null) {
				SingletonPredictionContext sc = (SingletonPredictionContext) ctx;
				int rs = sc.returnState;
				int half = arr.length() >>> 1;
				if (rs >= 0 && rs < half) {
					PredictionContext p = sc.parent;
					if (p == PredictionContext.EMPTY_LOCAL) {
						return arr.get(rs);
					}
					if (p == PredictionContext.EMPTY_FULL) {
						return arr.get(half + rs);
					}
				}
			}
		}
		return null;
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
		final AtomicReferenceArray<PredictionContext> t = shards[(h >>> shardShift) & shardMask].table;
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
		PredictionContext fast = getEmptyChildFast(ctx);
		if (fast != null) {
			return fast;
		}
		final AtomicReferenceArray<SingletonPredictionContext> snap = emptyChildren;
		final int h = ctx.cachedHashCode;
		final Shard s = shards[(h >>> shardShift) & shardMask];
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
					recordIfEmptyChild(e, snap);
					return e;
				}
				slot = (slot + 1) & mask;
			}
		}
		PredictionContext canonical = s.internSlow(ctx, h);
		recordIfEmptyChild(canonical, snap);
		return canonical;
	}

	/**
	 * Interns {@code ctx} when the caller already verified {@link #get} missed,
	 * avoiding a redundant lock-free scan before entering {@link Shard#internSlow}.
	 */
	@NotNull
	PredictionContext internAfterMiss(@NotNull PredictionContext ctx) {
		final AtomicReferenceArray<SingletonPredictionContext> snap = emptyChildren;
		final int h = ctx.cachedHashCode;
		PredictionContext canonical = shards[(h >>> shardShift) & shardMask].internSlow(ctx, h);
		recordIfEmptyChild(canonical, snap);
		return canonical;
	}

	private void recordIfEmptyChild(PredictionContext canonical,
									@Nullable AtomicReferenceArray<SingletonPredictionContext> snap) {
		if (snap == null || snap != emptyChildren || canonical.getClass() != SingletonPredictionContext.class) {
			return;
		}
		SingletonPredictionContext sc = (SingletonPredictionContext) canonical;
		int rs = sc.returnState;
		int half = snap.length() >>> 1;
		if (rs < 0 || rs >= half) {
			return;
		}
		int slot;
		if (sc.parent == PredictionContext.EMPTY_LOCAL) {
			slot = rs;
		}
		else if (sc.parent == PredictionContext.EMPTY_FULL) {
			slot = half + rs;
		}
		else {
			return;
		}
		if (snap.get(slot) == null) {
			if (!emptyChildrenDirty) {
				emptyChildrenDirty = true;
			}
			if (snap == emptyChildren) {
				snap.compareAndSet(slot, null, sc);
			}
		}
	}

	int size() {
		int total = 0;
		for (int i = 0, n = shards.length; i < n; i++) {
			total += shards[i].size();
		}
		return total;
	}

	void clear() {
		for (int i = 0, n = shards.length; i < n; i++) {
			Shard s = shards[i];
			if (s.table != null) {
				s.clear();
			}
		}
		if (emptyChildrenDirty) {
			// Clear dirty flag strictly before publishing the fresh array so any
			// concurrent recordIfEmptyChild seeing the new array sets dirty after this store.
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

		synchronized PredictionContext internSlow(PredictionContext ctx, int h) {
			AtomicReferenceArray<PredictionContext> t = this.table;
			if (t == null) {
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
