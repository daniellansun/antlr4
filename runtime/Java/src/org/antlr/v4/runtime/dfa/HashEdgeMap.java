/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Sparse open-addressed edge map used while a DFA state has only a few outgoing
 * edges. Uses bounded 4-slot linear probing to absorb hash collisions without
 * premature resizing or {@link ArrayEdgeMap} promotion, while keeping primary
 * slot lookups branch-free and identity-indexed lexer maps ({@code isDirectIndex()})
 * free of displacement.
 *
 * <p>PERF: {@link #isEmpty()} / {@link #size()} are O(1) via a {@code volatile}
 * occupancy counter updated solely under {@code synchronized (this)} (avoiding
 * an extra {@code AtomicInteger} heap object per state). {@link #toMap()}
 * remains a cold diagnostic path (sorted {@link TreeMap} for stable
 * {@link DFASerializer} output); hot emptiness checks must use {@link #isEmpty()}
 * directly.</p>
 *
 * <p>Thread safety / JMM: entries are never deleted in place ({@link #remove}
 * publishes a fresh map). In hashed mode ({@code !directIndex}), {@link #put}
 * writes {@code keys[slot]} and publishes a copy-on-write {@code volatile}
 * {@code Object[] fastValues} snapshot so lock-free {@link #get} readers
 * acquire-load {@code fastValues} first and observe full happens-before ordering
 * for both {@code keys[slot]} and the target on all architectures (including
 * ARM64/POWER). In identity-indexed mode ({@code directIndex}), {@link #put}
 * publishes targets via {@link AtomicReferenceArray#lazySet} and readers
 * acquire-load through {@link AtomicReferenceArray#get}.</p>
 *
 * @author Sam Harwell
 */
public final class HashEdgeMap<T> extends AbstractEdgeMap<T> {
	/** Initial open-addressed table length (power of two). */
	private static final int DEFAULT_MAX_SIZE = 8;

	/** Maximum linear-probe window before doubling table capacity. */
	private static final int MAX_PROBE = 4;

	/**
	 * Symbol-range threshold above which {@link ArrayEdgeMap} promotion requires
	 * {@code size >= range / 4} (or table length reaching {@code range}),
	 * preventing a pair of colliding wide Unicode code points from allocating a
	 * multi-megabyte dense array.
	 */
	private static final long SMALL_RANGE_PROMOTION_LIMIT = 4096L;

	private final int[] keys;
	/**
	 * Copy-on-write value array for hashed maps ({@code !directIndex}), or
	 * {@code null} when {@link #directIndex} is {@code true}. Published via
	 * volatile write under {@code synchronized (this)} after writing
	 * {@code keys[slot]}, giving lock-free readers a single volatile reference
	 * load plus a plain array load with full JMM happens-before on all CPUs
	 * and zero {@link AtomicReferenceArray} indirection.
	 */
	private volatile Object[] fastValues;
	/**
	 * Identity-indexed value array when {@link #directIndex} is {@code true}
	 * (exposed package-privately via {@link #directArray()}), or {@code null}
	 * for hashed maps.
	 */
	private final AtomicReferenceArray<T> values;
	/**
	 * Number of non-null slots. Written only inside {@code synchronized (this)}
	 * or during unpublished construction; read lock-free via {@code volatile}.
	 */
	private volatile int size;

	/**
	 * When {@code true}, slot {@code i} holds key {@code i} and {@link #getDirect}
	 * is a direct indexed load. Final: an out-of-range {@link #put} publishes a new
	 * hashed map rather than flipping this flag. Public constructors stay hashed
	 * so the first inserts mutate in place. Parser maps ({@code minIndex < 0},
	 * EOF is a key) never set this.
	 */
	private final boolean directIndex;

	public HashEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, DEFAULT_MAX_SIZE);
	}

	public HashEdgeMap(int minIndex, int maxIndex, int maxSparseSize) {
		super(minIndex, maxIndex);
		int cap = normalizePowerOfTwo(maxSparseSize);
		this.keys = new int[cap];
		this.fastValues = new Object[cap];
		this.values = null;
		this.directIndex = false;
	}

	private HashEdgeMap(int minIndex, int maxIndex, int[] keys, Object[] fastValues, int size) {
		super(minIndex, maxIndex);
		this.keys = keys;
		this.fastValues = fastValues;
		this.values = null;
		this.size = size;
		this.directIndex = false;
	}

	private HashEdgeMap(int minIndex, int maxIndex, int[] keys, AtomicReferenceArray<T> values, int size, boolean directIndex) {
		super(minIndex, maxIndex);
		this.keys = keys;
		this.fastValues = null;
		this.values = values;
		this.size = size;
		this.directIndex = directIndex;
	}

	/**
	 * Fast unpublished 2-entry promotion from {@link SingletonEdgeMap#put},
	 * avoiding intermediate lock acquisition and array cloning on the common
	 * non-colliding case.
	 */
	static <T> AbstractEdgeMap<T> ofTwo(int minIndex, int maxIndex, int k1, T v1, int k2, T v2) {
		final int mask = DEFAULT_MAX_SIZE - 1;
		int s1 = k1 & mask;
		int s2 = k2 & mask;
		if (s1 != s2) {
			int[] ks = new int[DEFAULT_MAX_SIZE];
			Object[] vs = new Object[DEFAULT_MAX_SIZE];
			ks[s1] = k1;
			vs[s1] = v1;
			ks[s2] = k2;
			vs[s2] = v2;
			return new HashEdgeMap<>(minIndex, maxIndex, ks, vs, 2);
		}
		AbstractEdgeMap<T> result = new HashEdgeMap<>(minIndex, maxIndex);
		result = result.put(k1, v1);
		return result.put(k2, v2);
	}

	private static int normalizePowerOfTwo(int n) {
		if (n <= 1) {
			return 1;
		}
		if ((n & (n - 1)) == 0) {
			return n;
		}
		int highest = Integer.highestOneBit(n);
		return highest < (1 << 30) ? (highest << 1) : (1 << 30);
	}

	private static boolean isSmallRange(int minIndex, int maxIndex) {
		return ((long) maxIndex - (long) minIndex + 1L) <= SMALL_RANGE_PROMOTION_LIMIT;
	}

	private static int probeLimitFor(int minIndex, int maxIndex, int capacity) {
		return isSmallRange(minIndex, maxIndex) ? 1 : Math.min(MAX_PROBE, capacity);
	}

	/**
	 * Attempts to build a fresh table of {@code capacity} containing every entry
	 * from {@code src} (optionally excluding {@code excludeKey} and optionally
	 * inserting {@code extraKey -> extraValue}). Caller must hold {@code src}'s
	 * monitor. Returns {@code null} if the bounded probe window overflows at
	 * {@code capacity}.
	 */
	@SuppressWarnings("unchecked")
	private static <T> HashEdgeMap<T> tryBuildCopy(@NotNull HashEdgeMap<T> src,
												   int capacity,
												   boolean allowDirect,
												   boolean hasExclude,
												   int excludeKey,
												   boolean hasExtra,
												   int extraKey,
												   T extraValue) {
		final int[] dstKeys = new int[capacity];
		final Object[] dstVals = new Object[capacity];
		final int mask = capacity - 1;
		final int probeLimit = probeLimitFor(src.minIndex, src.maxIndex, capacity);
		boolean allFit = allowDirect && src.minIndex >= 0;
		int occupied = 0;

		final Object[] srcFast = src.fastValues;
		final AtomicReferenceArray<T> srcAtomic = src.values;
		final int len = srcFast != null ? srcFast.length : srcAtomic.length();
		final int[] srcKeys = src.keys;
		for (int i = 0; i < len; i++) {
			T value = srcFast != null ? (T) srcFast[i] : srcAtomic.get(i);
			if (value == null) {
				continue;
			}
			int key = srcKeys[i];
			if (hasExclude && key == excludeKey) {
				continue;
			}
			if (allFit && (key < 0 || key >= capacity)) {
				allFit = false;
			}
			if (!insertUnpublished(dstKeys, dstVals, mask, probeLimit, key, value)) {
				return null;
			}
			occupied++;
		}

		if (hasExtra) {
			if (allFit && (extraKey < 0 || extraKey >= capacity)) {
				allFit = false;
			}
			int inserted = insertOrReplaceUnpublished(dstKeys, dstVals, mask, probeLimit, extraKey, extraValue);
			if (inserted < 0) {
				return null;
			}
			occupied += inserted;
		}

		if (allFit) {
			AtomicReferenceArray<T> atomicVals = new AtomicReferenceArray<>(capacity);
			for (int i = 0; i < capacity; i++) {
				T v = (T) dstVals[i];
				if (v != null) {
					atomicVals.lazySet(i, v);
				}
			}
			return new HashEdgeMap<>(src.minIndex, src.maxIndex, dstKeys, atomicVals, occupied, true);
		}
		return new HashEdgeMap<>(src.minIndex, src.maxIndex, dstKeys, dstVals, occupied);
	}

	private static boolean insertUnpublished(int[] dstKeys, Object[] dstVals,
											 int mask, int probeLimit, int key, Object value) {
		int base = key & mask;
		for (int step = 0; step < probeLimit; step++) {
			int slot = (base + step) & mask;
			if (dstVals[slot] == null) {
				dstKeys[slot] = key;
				dstVals[slot] = value;
				return true;
			}
		}
		return false;
	}

	/** Returns 1 if newly inserted, 0 if replaced, or -1 on probe overflow. */
	private static int insertOrReplaceUnpublished(int[] dstKeys, Object[] dstVals,
												  int mask, int probeLimit, int key, Object value) {
		int base = key & mask;
		for (int step = 0; step < probeLimit; step++) {
			int slot = (base + step) & mask;
			Object cur = dstVals[slot];
			if (cur == null) {
				dstKeys[slot] = key;
				dstVals[slot] = value;
				return 1;
			}
			if (dstKeys[slot] == key) {
				dstVals[slot] = value;
				return 0;
			}
		}
		return -1;
	}

	/** Identity-indexed lexer layout. Package-private; not part of the public API. */
	boolean isDirectIndex() {
		return directIndex;
	}

	/** Table length. Package-private; used by tests and {@link ArrayEdgeMap}. */
	int tableLength() {
		Object[] fv = fastValues;
		return fv != null ? fv.length : values.length();
	}

	/** Package-private slot reader for {@link ArrayEdgeMap#fromHash} and {@link ArrayEdgeMap#putAll}. */
	@SuppressWarnings("unchecked")
	T slotValue(int i) {
		Object[] fv = fastValues;
		return fv != null ? (T) fv[i] : values.get(i);
	}

	/**
	 * Values array for an identity-indexed map, or {@code null} when this map
	 * is hashed. Slot {@code i} holds key {@code i}. Package-private.
	 */
	AtomicReferenceArray<T> directArray() {
		return directIndex ? values : null;
	}

	/**
	 * Identity lookup. Valid only when {@link #isDirectIndex()} is true.
	 * Keys outside {@code [0, tableLength)} miss. Does not read the key word,
	 * so a hashed map must not be queried through this method.
	 */
	final T getDirect(int key) {
		final AtomicReferenceArray<T> vals = values;
		if (key >= 0 && key < vals.length()) {
			return vals.get(key);
		}
		return null;
	}

	@NotNull
	/*package*/ int[] getKeys() {
		return keys;
	}

	@Override
	public int size() {
		return size;
	}

	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	@Override
	public boolean containsKey(int key) {
		return get(key) != null;
	}

	@Override
	@SuppressWarnings("unchecked")
	public T get(int key) {
		// Hot path: single volatile reference load + plain array load (zero
		// AtomicReferenceArray/checkedByteOffset overhead). Acquiring fastValues
		// establishes happens-before for keys[bucket] and the target DFAState.
		final Object[] vals = fastValues;
		if (vals != null) {
			final int bucket = key & (vals.length - 1);
			final T value = (T) vals[bucket];
			if (value == null) {
				return null;
			}
			return keys[bucket] == key ? value : getProbe(vals, key);
		}
		return getDirect(key);
	}

	@SuppressWarnings("unchecked")
	private T getProbe(Object[] vals, int key) {
		if (isSmallRange(minIndex, maxIndex)) {
			return null;
		}
		final int[] ks = keys;
		final int len = vals.length;
		final int mask = len - 1;
		final int bucket = key & mask;
		final int limit = Math.min(MAX_PROBE, len);
		for (int step = 1; step < limit; step++) {
			int slot = (bucket + step) & mask;
			T v = (T) vals[slot];
			if (v == null) {
				return null;
			}
			if (ks[slot] == key) {
				return v;
			}
		}
		return null;
	}

	@Override
	public AbstractEdgeMap<T> put(int key, T value) {
		if (key < minIndex || key > maxIndex) {
			return this;
		}

		if (value == null) {
			return remove(key);
		}

		synchronized (this) {
			if (directIndex) {
				final AtomicReferenceArray<T> atomicVals = values;
				final int len = atomicVals.length();
				if (key < 0 || key >= len) {
					HashEdgeMap<T> demoted = tryBuildCopy(this, len, false, false, 0, true, key, value);
					if (demoted != null) {
						return demoted;
					}
					return resizeAndPut(len, false, key, value);
				}
				T currentValue = atomicVals.get(key);
				if (currentValue == null) {
					keys[key] = key;
					atomicVals.lazySet(key, value);
					size = size + 1;
				}
				else if (currentValue != value) {
					atomicVals.lazySet(key, value);
				}
				return this;
			}

			final Object[] vals = fastValues;
			final int len = vals.length;
			final int mask = len - 1;
			final int base = key & mask;
			final int limit = probeLimitFor(minIndex, maxIndex, len);
			for (int step = 0; step < limit; step++) {
				int slot = (base + step) & mask;
				Object currentValue = vals[slot];
				if (currentValue == null) {
					// Write key before COW volatile publication of fastValues.
					keys[slot] = key;
					Object[] next = vals.clone();
					next[slot] = value;
					fastValues = next;
					size = size + 1;
					return this;
				}
				if (keys[slot] == key) {
					if (currentValue != value) {
						Object[] next = vals.clone();
						next[slot] = value;
						fastValues = next;
					}
					return this;
				}
			}

			return resizeAndPut(len, true, key, value);
		}
	}

	private AbstractEdgeMap<T> resizeAndPut(int currentLen, boolean allowDirect, int key, T value) {
		final long range = (long) maxIndex - (long) minIndex + 1L;
		final int curSize = size;
		long nextCap = (long) currentLen << 1;
		while (true) {
			if (shouldPromoteToArray(range, nextCap, curSize)) {
				return ArrayEdgeMap.fromHash(this, key, value);
			}
			if (nextCap > (1L << 30)) {
				throw new OutOfMemoryError("HashEdgeMap capacity overflow");
			}
			HashEdgeMap<T> resized = tryBuildCopy(this, (int) nextCap, allowDirect, false, 0, true, key, value);
			if (resized != null) {
				return resized;
			}
			nextCap <<= 1;
		}
	}

	private static boolean shouldPromoteToArray(long range, long nextCap, int currentSize) {
		if (nextCap > (1L << 30)) {
			return range <= Integer.MAX_VALUE;
		}
		if (range <= SMALL_RANGE_PROMOTION_LIMIT) {
			return nextCap >= (range >>> 1);
		}
		return nextCap >= range || currentSize >= (range >>> 2);
	}

	@Override
	public HashEdgeMap<T> remove(int key) {
		if (get(key) == null) {
			return this;
		}

		synchronized (this) {
			int cap = tableLength();
			while (true) {
				HashEdgeMap<T> result = tryBuildCopy(this, cap, true, true, key, false, 0, null);
				if (result != null) {
					return result;
				}
				cap <<= 1;
			}
		}
	}

	@Override
	public AbstractEdgeMap<T> clear() {
		if (isEmpty()) {
			return this;
		}

		return new EmptyEdgeMap<>(minIndex, maxIndex);
	}

	@Override
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		// TreeMap: sorted keys for stable DFASerializer / diagnostic dumps.
		// This path is cold — never call toMap() from adaptivePredict hot paths
		// (use isEmpty()/size() instead; see DFA.isEmpty).
		synchronized (this) {
			Map<Integer, T> result = new TreeMap<>();
			for (int i = 0, len = tableLength(); i < len; i++) {
				T value = slotValue(i);
				if (value != null) {
					result.put(keys[i], value);
				}
			}

			return result;
		}
	}

	@Override
	public Set<Map.Entry<Integer, T>> entrySet() {
		return toMap().entrySet();
	}
}
