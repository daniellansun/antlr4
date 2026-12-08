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
 * <p><strong>PERF:</strong> Replaces {@link java.util.concurrent.ConcurrentHashMap}
 * for {@link ATN}'s private context cache:</p>
 * <ul>
 *   <li>Eliminates ~500K {@code ConcurrentHashMap$Node} wrapper allocations
 *       (~16-25 MiB of live Old-Gen heap during cold DFA builds), substantially
 *       reducing G1GC evacuation pause time and allocation rate.</li>
 *   <li>Uses 128 cache-line-aligned shards for parser ATNs (16 for lexers),
 *       keeping every shard's backing {@link AtomicReferenceArray} small
 *       (&lt;= 256 KiB even at 2M entries, avoiding G1GC humongous allocations)
 *       while preserving G1GC card-table locality and cutting multi-thread
 *       shard contention and resize hold time.</li>
 *   <li>Provides lock-free {@link #get} with single-array linear probing,
 *       non-volatile shard occupancy counts (avoiding per-insert {@code StoreLoad}
 *       fences on x86-64), and O(shards) {@link #clear()}.</li>
 * </ul>
 *
 * <p>Thread safety: each shard's {@link AtomicReferenceArray} is append-only
 * until replaced on resize or {@link #clear()}. Writers hold the shard monitor,
 * publish entries via {@link AtomicReferenceArray#lazySet} (StoreStore release),
 * and publish resized tables via a {@code volatile} field write after copying.
 * Readers perform volatile {@link AtomicReferenceArray#get} loads and always
 * terminate because load factor is strictly bounded below 0.5.</p>
 *
 * <p>Never exposed on any {@code public} or {@code protected} API.</p>
 */
final class ConcurrentContextInterner {
	private static final int DEFAULT_SHARD_BITS = 8;
	private static final int MAX_SHARD_CAPACITY = 1 << 30;

	private final int shardMask;
	private final int shardShift;
	private final Shard[] shards;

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

	@Nullable
	PredictionContext get(@NotNull PredictionContext ctx) {
		final int h = ctx.hashCode();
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
			if (e == ctx || (e.hashCode() == h && e.equals(ctx))) {
				return e;
			}
			slot = (slot + 1) & mask;
		}
	}

	@NotNull
	PredictionContext intern(@NotNull PredictionContext ctx) {
		final int h = ctx.hashCode();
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
				if (e == ctx || (e.hashCode() == h && e.equals(ctx))) {
					return e;
				}
				slot = (slot + 1) & mask;
			}
		}
		return s.internSlow(ctx, h);
	}

	/**
	 * Interns {@code ctx} when the caller already verified {@link #get} missed,
	 * avoiding a redundant lock-free scan before entering {@link Shard#internSlow}.
	 */
	@NotNull
	PredictionContext internAfterMiss(@NotNull PredictionContext ctx) {
		final int h = ctx.hashCode();
		return shards[(h >>> shardShift) & shardMask].internSlow(ctx, h);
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
			shards[i].clear();
		}
	}

	/**
	 * 64-byte cache-line-aligned shard (12 B header + 4 B initialCapacity +
	 * 4 B size + 4 B table ref + 40 B trailing padding = 64 B under compressed
	 * OOPs), preventing false sharing of monitor headers and occupancy counts
	 * across adjacent shards during parallel DFA construction.
	 */
	private static final class Shard {
		private final int initialCapacity;
		private int size;
		volatile AtomicReferenceArray<PredictionContext> table;
		@SuppressWarnings("unused")
		long p0, p1, p2, p3, p4;

		Shard(int initialCapacity) {
			this.initialCapacity = initialCapacity;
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
				if (e == ctx || (e.hashCode() == h && e.equals(ctx))) {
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
						int eh = existing.hashCode();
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
