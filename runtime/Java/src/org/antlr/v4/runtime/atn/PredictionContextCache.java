/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Used to cache {@link PredictionContext} objects. It is used for the shared
 * context cache associated with contexts in DFA states. This cache can be used
 * for both lexers and parsers.
 *
 * <p>
 * Cache instances created with {@link #PredictionContextCache()} are intended
 * for single-threaded use during a prediction operation. Concurrent access from
 * multiple threads is not supported (the shared {@link #UNCACHED} instance is
 * safe because caching is disabled and no mutable state is retained).</p>
 *
 * <p>
 * PERF: Backed by two monomorphic open-addressed tables
 * ({@code ContextInternSet} and {@code JoinContextMap}) at 0.5 load factor with
 * sparse O(size) {@link #clear()}. Built-in {@link PredictionContext}
 * implementations resolve {@link #getChild}, pair joins, and array joins
 * directly inside {@code ContextInternSet} with zero wrapper or candidate
 * allocations on hit, halving hash probes and eliminating a duplicate child
 * table.</p>
 *
 * <p>
 * {@link #join} may re-enter itself recursively via
 * {@link PredictionContext#join}; {@code JoinContextMap} performs its lookup
 * before recursing and inserts only after the recursive join returns.</p>
 *
 * @author Sam Harwell
 */
public class PredictionContextCache {
	/**
	 * Cache that does not store contexts. Its methods compute a result and retain nothing.
	 */
	public static final PredictionContextCache UNCACHED = new PredictionContextCache(false);

	/** Initial power-of-two slot count for each table. */
	private static final int INITIAL_CAPACITY = 64;

	/** Initial sparse-slot log capacity; grows lazily up to {@link #SPARSE_TRACK_LIMIT}. */
	private static final int INITIAL_SPARSE_TRACK = 128;

	/** Maximum occupied slots tracked for O(size) sparse clear. */
	private static final int SPARSE_TRACK_LIMIT = 4096;

	/** Shrink oversized tables back to {@link #INITIAL_CAPACITY} on clear whenever capacity exceeds this threshold. */
	private static final int MAX_RETAINED_CAPACITY = 16384;

	private final ContextInternSet contexts;
	private final JoinContextMap joinContexts;
	/** Lazily allocated fallback for custom user {@link PredictionContext} subclasses overriding {@code getChild}. */
	private Map<PredictionContextAndInt, PredictionContext> customChildContexts;

	private final boolean enableCache;

	/**
	 * Creates a cache that stores contexts. Use it from one thread.
	 */
	public PredictionContextCache() {
		this(true);
	}

	private PredictionContextCache(boolean enableCache) {
		this.enableCache = enableCache;
		if (enableCache) {
			this.contexts = new ContextInternSet();
			this.joinContexts = new JoinContextMap();
		}
		else {
			// UNCACHED: no tables — methods return before touching them.
			this.contexts = null;
			this.joinContexts = null;
		}
	}

	/**
	 * Returns whether this cache stores contexts. The shared {@link #UNCACHED}
	 * instance always returns {@code false}.
	 *
	 * <p>Package-private: production code branches on {@link #UNCACHED}
	 * identity or simply calls the cache methods; tests may inspect this
	 * flag.</p>
	 */
	final boolean isEnableCache() {
		return enableCache;
	}

	/**
	 * Returns the interned form of {@code context}. Empty contexts and a disabled cache are returned unchanged.
	 *
	 * @param context context to intern, or {@code null}
	 * @return the cached context, or {@code context} when caching does not apply
	 */
	public PredictionContext getAsCached(PredictionContext context) {
		if (!enableCache || context == null || context.isEmpty()) {
			return context;
		}

		return contexts.getOrAdd(context);
	}

	/**
	 * Zero-allocation intern probe for a {@link SingletonPredictionContext}
	 * produced by {@link PredictionContext#join}.
	 */
	final PredictionContext getAsCachedSingleton(PredictionContext parent, int returnState) {
		if (!enableCache) {
			return parent.getChild(returnState);
		}
		return contexts.getOrAddChild(parent, returnState);
	}

	/**
	 * Zero-allocation intern probe for a 2-element {@link ArrayPredictionContext}
	 * produced by {@link PredictionContext#join} (callers must ensure {@code r0 < r1}).
	 */
	final PredictionContext getAsCachedPair(PredictionContext p0, int r0, PredictionContext p1, int r1) {
		if (!enableCache) {
			return new ArrayPredictionContext(
				new PredictionContext[] { p0, p1 },
				new int[] { r0, r1 },
				PredictionContext.calculateHashCodePair(p0, r0, p1, r1));
		}
		return contexts.getOrAddPair(p0, r0, p1, r1);
	}

	/**
	 * Zero-allocation intern probe for an {@link ArrayPredictionContext} prefix
	 * {@code [0..count)} produced by {@link PredictionContext#join}, avoiding
	 * {@code Arrays.copyOf} and object allocation on cache hits.
	 */
	final PredictionContext getAsCachedArray(PredictionContext[] parents, int[] returnStates, int count) {
		if (!enableCache) {
			PredictionContext[] p = count < parents.length ? Arrays.copyOf(parents, count) : parents;
			int[] r = count < returnStates.length ? Arrays.copyOf(returnStates, count) : returnStates;
			return new ArrayPredictionContext(p, r);
		}
		return contexts.getOrAddArray(parents, returnStates, count);
	}

	/**
	 * Zero-allocation intern probe for an exact-length {@link ArrayPredictionContext}
	 * produced by {@link PredictionContext#join} where
	 * {@code parents.length == returnStates.length}.
	 */
	final PredictionContext getAsCachedExactArray(PredictionContext[] parents, int[] returnStates) {
		if (!enableCache) {
			return new ArrayPredictionContext(parents, returnStates);
		}
		return contexts.getOrAddExactArray(parents, returnStates);
	}

	/**
	 * Zero-allocation intern probe for inserting {@code (sp, r)} at {@code ins}
	 * into {@code (aps, rs)} when caching is enabled: avoids allocating
	 * {@code nextParents}/{@code nextStates} on cache hits.
	 */
	final PredictionContext getAsCachedArrayInsertCached(PredictionContext[] aps, int[] rs, int ins, PredictionContext sp, int r) {
		return contexts.getOrAddArrayInsert(aps, rs, ins, sp, r);
	}

	/**
	 * Zero-allocation intern probe for replacing {@code aps[idx]} with {@code merged}
	 * preserving {@code rs}: avoids {@code aps.clone()} on cache hits.
	 */
	final PredictionContext getAsCachedArrayReplace(PredictionContext[] aps, int[] rs, int idx, PredictionContext merged) {
		if (!enableCache) {
			PredictionContext[] nextParents = aps.clone();
			nextParents[idx] = merged;
			return new ArrayPredictionContext(nextParents, rs);
		}
		return contexts.getOrAddArrayReplace(aps, rs, idx, merged);
	}

	static ArrayPredictionContext buildInsertedArrayLarge(PredictionContext[] aps, int[] rs, int ins,
														  PredictionContext sp, int r, int hash) {
		final int len = rs.length;
		final PredictionContext[] nextParents = new PredictionContext[len + 1];
		final int[] nextStates = new int[len + 1];
		System.arraycopy(aps, 0, nextParents, 0, ins);
		System.arraycopy(rs, 0, nextStates, 0, ins);
		nextParents[ins] = sp;
		nextStates[ins] = r;
		System.arraycopy(aps, ins, nextParents, ins + 1, len - ins);
		System.arraycopy(rs, ins, nextStates, ins + 1, len - ins);
		return new ArrayPredictionContext(nextParents, nextStates, hash);
	}

	/**
	 * Drops every cached entry so this instance can be retained across
	 * predictions on a single simulator thread. No-op for {@link #UNCACHED}.
	 *
	 * <p>Package-private: only the ATN simulators recycle a retained cache.</p>
	 */
	final void clear() {
		if (!enableCache) {
			return;
		}
		contexts.clear();
		joinContexts.clear();
		if (customChildContexts != null) {
			customChildContexts.clear();
		}
	}

	/**
	 * Returns {@code true} if either backing open-addressed table exceeds
	 * {@code maxCapacity}, used to bound pooled thread-local scratch memory.
	 */
	final boolean isOversized(int maxCapacity) {
		return enableCache && (contexts.table.length > maxCapacity || joinContexts.capacity() > maxCapacity);
	}

	/**
	 * Returns the interned child of {@code context} at {@code invokingState}.
	 * A disabled cache calls {@link PredictionContext#getChild(int)} directly.
	 *
	 * @param context parent context
	 * @param invokingState return state of the new edge
	 * @return the interned child
	 */
	public PredictionContext getChild(PredictionContext context, int invokingState) {
		if (!enableCache) {
			return context.getChild(invokingState);
		}

		if (context instanceof SingletonPredictionContext
			|| context instanceof ArrayPredictionContext
			|| context instanceof EmptyPredictionContext) {
			return contexts.getOrAddChild(context, invokingState);
		}
		return getCustomChild(context, invokingState);
	}

	private PredictionContext getCustomChild(PredictionContext context, int invokingState) {
		if (customChildContexts == null) {
			customChildContexts = new HashMap<>();
		}
		PredictionContextAndInt key = new PredictionContextAndInt(context, invokingState);
		PredictionContext result = customChildContexts.get(key);
		if (result == null) {
			result = getAsCached(context.getChild(invokingState));
			customChildContexts.put(key, result);
		}
		return result;
	}

	/**
	 * Returns the interned join of {@code x} and {@code y}. A disabled cache calls {@code PredictionContext.join(x, y, this)}.
	 *
	 * @param x first context
	 * @param y second context
	 * @return the joined context
	 */
	public PredictionContext join(PredictionContext x, PredictionContext y) {
		if (!enableCache) {
			return PredictionContext.join(x, y, this);
		}
		if (x == y) {
			return getAsCached(x);
		}
		if (x instanceof EmptyPredictionContext || y instanceof EmptyPredictionContext) {
			return joinEmptyCached(x, y);
		}
		int hash = JoinContextMap.pairHash(x, y);
		PredictionContext result = joinContexts.get(x, y, hash);
		return result != null ? result : joinCachedMiss(x, y, hash);
	}

	private PredictionContext joinEmptyCached(PredictionContext x, PredictionContext y) {
		if (x == PredictionContext.EMPTY_LOCAL || y == PredictionContext.EMPTY_LOCAL) {
			return PredictionContext.EMPTY_LOCAL;
		}
		if (x == PredictionContext.EMPTY_FULL && y != null && y.hasEmpty()) {
			return getAsCached(y);
		}
		if (y == PredictionContext.EMPTY_FULL && x != null && x.hasEmpty()) {
			return getAsCached(x);
		}
		int hash = JoinContextMap.pairHash(x, y);
		PredictionContext result = joinContexts.get(x, y, hash);
		return result != null ? result : joinCachedMiss(x, y, hash);
	}

	private PredictionContext joinCachedMiss(PredictionContext x, PredictionContext y, int hash) {
		PredictionContext result = getAsCached(PredictionContext.join(x, y, this));
		joinContexts.put(x, y, hash, result);
		return result;
	}

	// -------------------------------------------------------------------------
	// Monomorphic zero-key-allocation open-addressed tables extending package
	// OpenTableBase for shared sparse-clear / shrink / OOM-guard bookkeeping.
	// -------------------------------------------------------------------------

	static int mix(int h) {
		return h ^ (h >>> 16);
	}

	/**
	 * Monomorphic intern set for {@link PredictionContext} (single array,
	 * load factor 0.5, O(size) sparse clear).
	 */
	private static final class ContextInternSet extends OpenTableBase {
		PredictionContext[] table = new PredictionContext[INITIAL_CAPACITY];

		ContextInternSet() {
			this.resizeAt = INITIAL_CAPACITY >>> 1;
			this.usedSlots = new int[INITIAL_SPARSE_TRACK];
			this.usedCount = 0;
		}

		private PredictionContext insertAt(PredictionContext[] t, int slot, PredictionContext created) {
			if (assigned >= resizeAt) {
				return insertAndRehash(slot, created);
			}
			t[slot] = created;
			recordAssignedSlotGrowableDefault(slot);
			return created;
		}

		private void recordAssignedSlotGrowableDefault(int slot) {
			assigned++;
			recordUsedSlotGrowable(slot, SPARSE_TRACK_LIMIT);
		}

		PredictionContext getOrAdd(PredictionContext ctx) {
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = ctx.cachedHashCode;
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					return insertAt(t, slot, ctx);
				}
				if (existing == ctx || (existing.cachedHashCode == h && existing.equals(ctx))) {
					return existing;
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for {@code (parent, returnState)} when
		 * {@code parent} is a built-in {@link PredictionContext} implementation
		 * (whose {@code getChild} always allocates {@link SingletonPredictionContext}).
		 */
		PredictionContext getOrAddChild(PredictionContext parent, int returnState) {
			if (!(parent instanceof SingletonPredictionContext
				|| parent instanceof ArrayPredictionContext
				|| parent instanceof EmptyPredictionContext)) {
				return getOrAdd(parent.getChild(returnState));
			}
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = PredictionContext.calculateHashCode(parent, returnState);
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					return insertAt(t, slot, new SingletonPredictionContext(parent, returnState, h));
				}
				if (existing.cachedHashCode == h && existing instanceof SingletonPredictionContext) {
					SingletonPredictionContext spc = (SingletonPredictionContext) existing;
					if (spc.returnState == returnState
						&& (spc.parent == parent
							|| (spc.parent.cachedHashCode == parent.cachedHashCode && spc.parent.equals(parent)))) {
						return existing;
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for a 2-element {@link ArrayPredictionContext}.
		 */
		PredictionContext getOrAddPair(PredictionContext p0, int r0, PredictionContext p1, int r1) {
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = PredictionContext.calculateHashCodePair(p0, r0, p1, r1);
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					return insertAt(t, slot, new ArrayPredictionContext(
						new PredictionContext[] { p0, p1 }, new int[] { r0, r1 }, h));
				}
				if (existing.cachedHashCode == h && existing instanceof ArrayPredictionContext) {
					ArrayPredictionContext apc = (ArrayPredictionContext) existing;
					int[] rs = apc.returnStates;
					if (rs.length == 2 && rs[0] == r0 && rs[1] == r1) {
						PredictionContext[] ps = apc.parents;
						if ((ps[0] == p0 || (ps[0].cachedHashCode == p0.cachedHashCode && ps[0].equals(p0)))
							&& (ps[1] == p1 || (ps[1].cachedHashCode == p1.cachedHashCode && ps[1].equals(p1)))) {
							return existing;
						}
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for an {@link ArrayPredictionContext} prefix
		 * {@code (parents[0..count), returnStates[0..count))}.
		 */
		PredictionContext getOrAddArray(PredictionContext[] parents, int[] returnStates, int count) {
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = PredictionContext.calculateHashCode(parents, returnStates, count);
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					PredictionContext[] p = count < parents.length ? Arrays.copyOf(parents, count) : parents;
					int[] r = count < returnStates.length ? Arrays.copyOf(returnStates, count) : returnStates;
					return insertAt(t, slot, new ArrayPredictionContext(p, r, h));
				}
				if (existing.cachedHashCode == h && existing instanceof ArrayPredictionContext) {
					ArrayPredictionContext apc = (ArrayPredictionContext) existing;
					if (apc.matchesParts(parents, returnStates, count)) {
						return existing;
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for an exact-length {@link ArrayPredictionContext}.
		 */
		PredictionContext getOrAddExactArray(PredictionContext[] parents, int[] returnStates) {
			final int count = returnStates.length;
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = PredictionContext.calculateHashCode(parents, returnStates, count);
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					return insertAt(t, slot, new ArrayPredictionContext(parents, returnStates, h));
				}
				if (existing.cachedHashCode == h && existing instanceof ArrayPredictionContext) {
					ArrayPredictionContext apc = (ArrayPredictionContext) existing;
					if (apc.matchesParts(parents, returnStates, count)) {
						return existing;
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for virtual insertion of {@code (sp, r)}
		 * at {@code ins} into {@code (aps, rs)}; allocates arrays only on miss.
		 *
		 * <p>PERF: Intentionally sized above HotSpot C2's {@code FreqInlineSize}
		 * ({@code > 325 B}) so it compiles as its own tight C2 root and never
		 * inflates {@link PredictionContext#joinArrayAndSingleton} past
		 * {@code InlineSmallCode}.</p>
		 */
		PredictionContext getOrAddArrayInsert(PredictionContext[] aps, int[] rs, int ins, PredictionContext sp, int r) {
			final int len = rs.length;
			int h = org.antlr.v4.runtime.misc.MurmurHash.initialize(1);
			for (int i = 0; i < ins; i++) {
				PredictionContext p = aps[i];
				h = org.antlr.v4.runtime.misc.MurmurHash.update(h, p != null ? p.cachedHashCode : 0);
			}
			h = org.antlr.v4.runtime.misc.MurmurHash.update(h, sp != null ? sp.cachedHashCode : 0);
			for (int i = ins; i < len; i++) {
				PredictionContext p = aps[i];
				h = org.antlr.v4.runtime.misc.MurmurHash.update(h, p != null ? p.cachedHashCode : 0);
			}
			for (int i = 0; i < ins; i++) {
				h = org.antlr.v4.runtime.misc.MurmurHash.update(h, rs[i]);
			}
			h = org.antlr.v4.runtime.misc.MurmurHash.update(h, r);
			for (int i = ins; i < len; i++) {
				h = org.antlr.v4.runtime.misc.MurmurHash.update(h, rs[i]);
			}
			h = org.antlr.v4.runtime.misc.MurmurHash.finish(h, (len + 1) << 1);

			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					final ArrayPredictionContext created;
					if (len > 4) {
						created = buildInsertedArrayLarge(aps, rs, ins, sp, r, h);
					}
					else {
						final PredictionContext[] nextParents = new PredictionContext[len + 1];
						final int[] nextStates = new int[len + 1];
						for (int i = 0; i < ins; i++) {
							nextParents[i] = aps[i];
							nextStates[i] = rs[i];
						}
						nextParents[ins] = sp;
						nextStates[ins] = r;
						for (int i = ins; i < len; i++) {
							nextParents[i + 1] = aps[i];
							nextStates[i + 1] = rs[i];
						}
						created = new ArrayPredictionContext(nextParents, nextStates, h);
					}
					return insertAt(t, slot, created);
				}
				if (existing.cachedHashCode == h && existing instanceof ArrayPredictionContext) {
					ArrayPredictionContext apc = (ArrayPredictionContext) existing;
					if (apc.matchesInsert(aps, rs, ins, sp, r)) {
						return existing;
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		/**
		 * Zero-allocation intern probe for virtual replacement of {@code aps[idx]}
		 * with {@code merged}; clones {@code aps} only on miss.
		 */
		PredictionContext getOrAddArrayReplace(PredictionContext[] aps, int[] rs, int idx, PredictionContext merged) {
			final PredictionContext[] t = table;
			final int mask = t.length - 1;
			final int h = PredictionContext.calculateHashCodeReplace(aps, rs, idx, merged);
			int slot = mix(h) & mask;
			while (true) {
				PredictionContext existing = t[slot];
				if (existing == null) {
					PredictionContext[] nextParents = aps.clone();
					nextParents[idx] = merged;
					return insertAt(t, slot, new ArrayPredictionContext(nextParents, rs, h));
				}
				if (existing.cachedHashCode == h && existing instanceof ArrayPredictionContext) {
					ArrayPredictionContext apc = (ArrayPredictionContext) existing;
					if (apc.matchesReplace(aps, rs, idx, merged)) {
						return existing;
					}
				}
				slot = (slot + 1) & mask;
			}
		}

		private PredictionContext insertAndRehash(int slot, PredictionContext created) {
			disableTracking();
			final PredictionContext[] old = table;
			final int newLen = growCapacityOrThrow(old.length, assigned, MAX_CAPACITY, "PredictionContextCache ContextInternSet");
			if (newLen == old.length) {
				old[slot] = created;
				assigned++;
				resizeAt = old.length - 1;
				return created;
			}
			final int newMask = newLen - 1;
			final PredictionContext[] next = new PredictionContext[newLen];
			for (int i = 0; i < old.length; i++) {
				PredictionContext ctx = old[i];
				if (ctx != null) {
					int ns = mix(ctx.cachedHashCode) & newMask;
					while (next[ns] != null) {
						ns = (ns + 1) & newMask;
					}
					next[ns] = ctx;
				}
			}
			int ns = mix(created.cachedHashCode) & newMask;
			while (next[ns] != null) {
				ns = (ns + 1) & newMask;
			}
			next[ns] = created;
			assigned++;
			table = next;
			initMeta(newLen, true);
			return created;
		}

		void clear() {
			if (assigned == 0) {
				return;
			}
			final PredictionContext[] t = table;
			final int cap = t.length;
			boolean shrunk = false;
			if (cap > MAX_RETAINED_CAPACITY) {
				table = new PredictionContext[INITIAL_CAPACITY];
				shrunk = true;
			}
			else if (usedCount >= 0 && usedCount <= (cap >>> 2)) {
				final int[] slots = usedSlots;
				for (int i = 0, n = usedCount; i < n; i++) {
					t[slots[i]] = null;
				}
			}
			else {
				Arrays.fill(t, null);
			}
			if (shrunk) {
				resizeAt = INITIAL_CAPACITY >>> 1;
				if (usedSlots.length > INITIAL_SPARSE_TRACK) {
					usedSlots = new int[INITIAL_SPARSE_TRACK];
				}
			}
			assigned = 0;
			usedCount = 0;
		}
	}

	/**
	 * Monomorphic zero-wrapper commutative identity map for
	 * {@code (PredictionContext x, PredictionContext y) -> PredictionContext}.
	 * Uses pointer identity exclusively (zero {@code equals()} dispatch) with
	 * power-of-two stride-4 {@code (left, right, value, pad)} entries so each
	 * entry stays within a single cache line and indexing uses a single
	 * {@code (hash << 2) & mask} operation without a separate {@code capacity}
	 * field.
	 */
	private static final class JoinContextMap extends OpenTableBase {
		private static final int MAX_JOIN_CAPACITY = 1 << 28;
		private PredictionContext[] entries = new PredictionContext[INITIAL_CAPACITY << 2];

		JoinContextMap() {
			this.resizeAt = INITIAL_CAPACITY >>> 1;
			this.usedSlots = new int[INITIAL_SPARSE_TRACK];
			this.usedCount = 0;
		}

		int capacity() {
			return entries.length >>> 2;
		}

		static int pairHash(PredictionContext x, PredictionContext y) {
			int hx = x.cachedHashCode;
			int hy = y.cachedHashCode;
			return mix((hx ^ hy) + ((hx + hy) * 0x9E3779B9));
		}

		PredictionContext get(PredictionContext x, PredictionContext y, int hash) {
			final PredictionContext[] e = entries;
			final int mask = e.length - 4;
			final int base = (hash << 2) & mask;
			final PredictionContext lx = e[base];
			if (lx == x && e[base + 1] == y) {
				return e[base + 2];
			}
			if (lx == null) {
				return null;
			}
			if (lx == y && e[base + 1] == x) {
				return e[base + 2];
			}
			return getProbe(e, mask, base, x, y);
		}

		private static PredictionContext getProbe(PredictionContext[] e, int mask, int base,
												  PredictionContext x, PredictionContext y) {
			while (true) {
				base = (base + 4) & mask;
				PredictionContext lx = e[base];
				if (lx == x && e[base + 1] == y) {
					return e[base + 2];
				}
				if (lx == null) {
					return null;
				}
				if (lx == y && e[base + 1] == x) {
					return e[base + 2];
				}
			}
		}

		void put(PredictionContext x, PredictionContext y, int hash, PredictionContext result) {
			final PredictionContext[] e = entries;
			final int mask = e.length - 4;
			int base = (hash << 2) & mask;
			while (true) {
				PredictionContext val = e[base + 2];
				if (val == null) {
					if (assigned >= resizeAt) {
						insertAndRehash(base, x, y, hash, result);
						return;
					}
					e[base] = x;
					e[base + 1] = y;
					e[base + 2] = result;
					assigned++;
					recordUsedSlotGrowable(base, SPARSE_TRACK_LIMIT);
					return;
				}
				PredictionContext lx = e[base];
				PredictionContext rx = e[base + 1];
				if ((lx == x && rx == y) || (lx == y && rx == x)) {
					e[base + 2] = result;
					return;
				}
				base = (base + 4) & mask;
			}
		}

		private void insertAndRehash(int base, PredictionContext x, PredictionContext y,
									 int hash, PredictionContext result) {
			disableTracking();
			final PredictionContext[] old = entries;
			final int oldCap = old.length >>> 2;
			final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_JOIN_CAPACITY, "PredictionContextCache JoinContextMap");
			if (newCap == oldCap) {
				old[base] = x;
				old[base + 1] = y;
				old[base + 2] = result;
				assigned++;
				resizeAt = oldCap - 1;
				return;
			}
			final int newMask = (newCap << 2) - 4;
			final PredictionContext[] next = new PredictionContext[newCap << 2];
			for (int oldBase = 0; oldBase < old.length; oldBase += 4) {
				PredictionContext val = old[oldBase + 2];
				if (val != null) {
					PredictionContext lx = old[oldBase];
					PredictionContext rx = old[oldBase + 1];
					int nextBase = (pairHash(lx, rx) << 2) & newMask;
					while (next[nextBase + 2] != null) {
						nextBase = (nextBase + 4) & newMask;
					}
					next[nextBase] = lx;
					next[nextBase + 1] = rx;
					next[nextBase + 2] = val;
				}
			}
			int nextBase = (hash << 2) & newMask;
			while (next[nextBase + 2] != null) {
				nextBase = (nextBase + 4) & newMask;
			}
			next[nextBase] = x;
			next[nextBase + 1] = y;
			next[nextBase + 2] = result;
			assigned++;
			entries = next;
			initMeta(newCap, true);
		}

		void clear() {
			if (assigned == 0) {
				return;
			}
			final PredictionContext[] e = entries;
			final int cap = e.length >>> 2;
			boolean shrunk = false;
			if (cap > MAX_RETAINED_CAPACITY) {
				entries = new PredictionContext[INITIAL_CAPACITY << 2];
				shrunk = true;
			}
			else if (usedCount >= 0 && usedCount <= (cap >>> 2)) {
				final int[] bases = usedSlots;
				for (int i = 0, n = usedCount; i < n; i++) {
					int base = bases[i];
					e[base] = null;
					e[base + 1] = null;
					e[base + 2] = null;
				}
			}
			else {
				Arrays.fill(e, null);
			}
			if (shrunk) {
				resizeAt = INITIAL_CAPACITY >>> 1;
				if (usedSlots.length > INITIAL_SPARSE_TRACK) {
					usedSlots = new int[INITIAL_SPARSE_TRACK];
				}
			}
			assigned = 0;
			usedCount = 0;
		}
	}

	// -------------------------------------------------------------------------
	// Protected key classes preserved for backward API compatibility.
	// -------------------------------------------------------------------------

	/**
	 * Immutable map key for ({@link PredictionContext}, {@code int}).
	 * Preserved as a {@code protected} API type for subclasses and tests.
	 */
	protected static final class PredictionContextAndInt {
		private final PredictionContext obj;
		private final int value;

		/**
		 * Creates a key for {@code obj} and {@code value}.
		 *
		 * @param obj context half of the key
		 * @param value integer half of the key
		 */
		public PredictionContextAndInt(PredictionContext obj, int value) {
			this.obj = obj;
			this.value = value;
		}

		/**
		 * Compares the integer and the context by {@link Objects#equals}.
		 *
		 * @param o object to compare
		 * @return {@code true} when both halves match
		 */
		@Override
		public boolean equals(Object o) {
			if (o == this) {
				return true;
			}
			if (!(o instanceof PredictionContextAndInt)) {
				return false;
			}
			PredictionContextAndInt other = (PredictionContextAndInt) o;
			return value == other.value && Objects.equals(obj, other.obj);
		}

		/**
		 * Mixes the context hash with {@code value}.
		 *
		 * @return the key hash code
		 */
		@Override
		public int hashCode() {
			int ctxHash = obj != null ? obj.hashCode() : 0;
			return (ctxHash * 0x9E3779B9) ^ value;
		}
	}

	/**
	 * Immutable identity-based commutative key for a pair of
	 * {@link PredictionContext} instances. Preserved for backward compatibility.
	 */
	protected static final class IdentityCommutativePredictionContextOperands {
		private final PredictionContext x;
		private final PredictionContext y;

		/**
		 * Creates a commutative pair. Order of {@code x} and {@code y} does not affect equality.
		 *
		 * @param x first context
		 * @param y second context
		 */
		public IdentityCommutativePredictionContextOperands(PredictionContext x, PredictionContext y) {
			this.x = x;
			this.y = y;
		}

		/**
		 * Returns the first context stored in this pair.
		 *
		 * @return the first context
		 */
		public PredictionContext getX() {
			return x;
		}

		/**
		 * Returns the second context stored in this pair.
		 *
		 * @return the second context
		 */
		public PredictionContext getY() {
			return y;
		}

		/**
		 * Compares by identity. The pair is commutative, so swapped operands are equal.
		 *
		 * @param o object to compare
		 * @return {@code true} when both contexts are the same objects in either order
		 */
		@Override
		public boolean equals(Object o) {
			if (o == this) {
				return true;
			}
			if (!(o instanceof IdentityCommutativePredictionContextOperands)) {
				return false;
			}
			IdentityCommutativePredictionContextOperands other = (IdentityCommutativePredictionContextOperands) o;
			return (x == other.x && y == other.y) || (x == other.y && y == other.x);
		}

		/**
		 * Returns a commutative mix of the two context hash codes.
		 *
		 * @return the pair hash code
		 */
		@Override
		public int hashCode() {
			int hx = x != null ? x.hashCode() : 0;
			int hy = y != null ? y.hashCode() : 0;
			// Commutative in (hx, hy) and non-zero when hx == hy != 0,
			// avoiding bucket-0 clustering on equal-hash operand pairs.
			return (hx ^ hy) + ((hx + hy) * 0x9E3779B9);
		}
	}
}
