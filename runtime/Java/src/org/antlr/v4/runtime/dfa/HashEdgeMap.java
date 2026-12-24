/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Sparse open-addressed edge map used while a DFA state has only a few outgoing
 * edges. Uses bounded 4-slot linear probing to absorb hash collisions without
 * premature resizing or {@link ArrayEdgeMap} promotion, while keeping primary
 * slot lookups branch-free and identity-indexed maps ({@code isDirectIndex()})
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
 * publishes a fresh map). In both hashed ({@code !directIndex}) and
 * identity-indexed ({@code directIndex}) modes, {@link #put} writes
 * {@code keys[slot]} and publishes a copy-on-write {@code volatile}
 * {@code Object[] fastValues} snapshot (typed as {@code DFAState[]} in direct
 * mode for {@link DFAState} targets so {@link DFAState#fastEdges} and
 * {@link DFAState#directValues} alias it directly with zero duplication),
 * giving lock-free readers a single volatile load plus a plain array load with
 * full JMM happens-before on all CPUs.</p>
 *
 * @author Sam Harwell
 */
public final class HashEdgeMap<T> extends AbstractEdgeMap<T> {
	/** Initial open-addressed table length (power of two). */
	private static final int DEFAULT_MAX_SIZE = 8;

	/** Maximum linear-probe window before doubling table capacity. */
	private static final int MAX_PROBE = 4;

	/**
	 * Compact parser vocabulary range threshold below which {@link ArrayEdgeMap}
	 * promotion triggers as soon as resizing would allocate a 32-slot hash table
	 * (or a 16-slot table with {@code >= 5} entries), skipping intermediate
	 * {@code HashEdgeMap[32]}/{@code HashEdgeMap[64]} allocations and unlocking
	 * single-load {@link DFAState#fastEdges} dispatch on hot parser DFA states.
	 */
	static final long COMPACT_RANGE_PROMOTION_LIMIT = 256L;

	/**
	 * Symbol-range threshold above which {@link ArrayEdgeMap} promotion requires
	 * {@code size >= range / 4} (or table length reaching {@code range}),
	 * preventing a pair of colliding wide Unicode code points from allocating a
	 * multi-megabyte dense array.
	 */
	private static final long SMALL_RANGE_PROMOTION_LIMIT = 4096L;

	private final int[] keys;
	/**
	 * Copy-on-write value array for both hashed and direct-indexed modes.
	 * Published via volatile write under {@code synchronized (this)} after
	 * writing {@code keys[slot]}, giving lock-free readers a single volatile
	 * reference load plus a plain array load with full JMM happens-before on
	 * all CPUs and zero {@code AtomicReferenceArray} indirection.
	 */
	private volatile Object[] fastValues;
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

	/**
	 * When {@code true}, {@code !directIndex && isSmallRange(minIndex, maxIndex)},
	 * meaning {@code probeLimit == 1} and all entries reside strictly at
	 * {@code key & (vals.length - 1)} with zero secondary linear probing.
	 * Packed into the alignment padding beside {@link #directIndex}.
	 */
	private final boolean singleProbe;

	public HashEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, DEFAULT_MAX_SIZE, false);
	}

	public HashEdgeMap(int minIndex, int maxIndex, int maxSparseSize) {
		this(minIndex, maxIndex, maxSparseSize, false);
	}

	HashEdgeMap(int minIndex, int maxIndex, int maxSparseSize, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		int cap = normalizePowerOfTwo(maxSparseSize);
		this.keys = new int[cap];
		this.fastValues = dfaBacked ? new DFAState[cap] : new Object[cap];
		this.directIndex = false;
		this.singleProbe = isSmallRange(minIndex, maxIndex);
	}

	private HashEdgeMap(int minIndex, int maxIndex, int[] keys, Object[] fastValues,
						int size, boolean directIndex, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		this.keys = keys;
		this.fastValues = fastValues;
		this.size = size;
		this.directIndex = directIndex;
		this.singleProbe = !directIndex && isSmallRange(minIndex, maxIndex);
	}

	/**
	 * Direct-indexed single-entry constructor for compact zero-based
	 * {@link DFAState}-backed maps (such as {@link DFA} precedence start
	 * states, {@code minIndex == 0 && maxIndex <= 0xFFFF}), immediately
	 * populating {@link DFAState#fastEdges} for O(1) lookup.
	 */
	static HashEdgeMap<DFAState> ofDirectSingle(int minIndex, int maxIndex, int key, @Nullable DFAState value, int cap) {
		int[] ks = new int[cap];
		Object[] vs = new DFAState[cap];
		ks[key] = key;
		vs[key] = value;
		return new HashEdgeMap<>(minIndex, maxIndex, ks, vs, 1, true, true);
	}

	/**
	 * Fast unpublished 2-entry promotion from {@link SingletonEdgeMap#put},
	 * avoiding intermediate lock acquisition and array cloning on the common
	 * non-colliding case.
	 */
	static <T> AbstractEdgeMap<T> ofTwo(int minIndex, int maxIndex, int k1, T v1, int k2, T v2) {
		return ofTwo(minIndex, maxIndex, k1, v1, k2, v2, false);
	}

	static <T> AbstractEdgeMap<T> ofTwo(int minIndex, int maxIndex, int k1, T v1, int k2, T v2, boolean dfaBacked) {
		if (dfaBacked && ((v1 != null && !(v1 instanceof DFAState)) || (v2 != null && !(v2 instanceof DFAState)))) {
			throw new ClassCastException("Non-DFAState value in dfaBacked edge map");
		}
		final int mask = DEFAULT_MAX_SIZE - 1;
		int s1 = k1 & mask;
		int s2 = k2 & mask;
		if (s1 != s2) {
			int[] ks = new int[DEFAULT_MAX_SIZE];
			Object[] vs = dfaBacked ? new DFAState[DEFAULT_MAX_SIZE] : new Object[DEFAULT_MAX_SIZE];
			ks[s1] = k1;
			vs[s1] = v1;
			ks[s2] = k2;
			vs[s2] = v2;
			return new HashEdgeMap<>(minIndex, maxIndex, ks, vs, 2, false, dfaBacked);
		}
		AbstractEdgeMap<T> result = new HashEdgeMap<>(minIndex, maxIndex, DEFAULT_MAX_SIZE, dfaBacked);
		result = result.putUnderOwnerLock(k1, v1);
		return result.putUnderOwnerLock(k2, v2);
	}

	static int normalizePowerOfTwo(int n) {
		if (n <= 1) {
			return 1;
		}
		if (n > (1 << 30)) {
			return 1 << 30;
		}
		return 1 << -Integer.numberOfLeadingZeros(n - 1);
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
	 * monitor or the owning {@link DFAState} monitor. Returns {@code null} if
	 * the bounded probe window overflows at {@code capacity}.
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
		final Object[] srcFast = src.fastValues;
		final int len = srcFast.length;
		final int[] srcKeys = src.keys;
		final boolean dfaBacked = src.dfaBacked;
		final int[] dstKeys = new int[capacity];
		final Object[] dstVals = dfaBacked ? new DFAState[capacity] : new Object[capacity];
		final int mask = capacity - 1;
		final int probeLimit = probeLimitFor(src.minIndex, src.maxIndex, capacity);
		boolean allFit = allowDirect && src.minIndex >= 0;
		int occupied = 0;

		for (int i = 0; i < len; i++) {
			T value = (T) srcFast[i];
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

		return new HashEdgeMap<>(src.minIndex, src.maxIndex, dstKeys, dstVals, occupied, allFit, dfaBacked);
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

	/** Identity-indexed layout. Package-private; not part of the public API. */
	boolean isDirectIndex() {
		return directIndex;
	}

	/** Table length. Package-private; used by tests and {@link ArrayEdgeMap}. */
	int tableLength() {
		return fastValues.length;
	}

	/** Single volatile snapshot of {@link #fastValues} for lock-free bulk readers. */
	Object[] fastValuesSnapshot() {
		return fastValues;
	}

	/** Package-private slot reader for tests and diagnostics. */
	@SuppressWarnings("unchecked")
	T slotValue(int i) {
		return (T) fastValues[i];
	}

	/**
	 * Backing snapshot array for an identity-indexed map, or {@code null} when
	 * this map is hashed. Slot {@code i} holds key {@code i}. Package-private.
	 */
	Object[] directTable() {
		return directIndex ? fastValues : null;
	}

	/**
	 * Zero-copy {@code DFAState[]} backing array for an identity-indexed
	 * {@link DFAState} map. Throws {@link IllegalStateException} when this map
	 * is not both DFA-backed and identity-indexed. Package-private.
	 */
	@NotNull
	DFAState[] directDfaTable() {
		if (!dfaBacked || !directIndex) {
			throw new IllegalStateException("HashEdgeMap is not a direct-indexed DFA edge map");
		}
		return (DFAState[]) fastValues;
	}

	/**
	 * Identity lookup. Valid only when {@link #isDirectIndex()} is true.
	 * Keys outside {@code [0, tableLength)} miss. Does not read the key word,
	 * so a hashed map must not be queried through this method.
	 */
	@SuppressWarnings("unchecked")
	final T getDirect(int key) {
		final Object[] vals = fastValues;
		if (key >= 0 && key < vals.length) {
			return (T) vals[key];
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
	public T get(int key) {
		// Keep both get(int) (23 B) and getSingleProbe(int) (28 B) strictly
		// within HotSpot's 35-byte MaxInlineSize so parser DFA lookups
		// (singleProbe == true) inline unconditionally into SLL loops even when
		// intermediate lookup helpers lack a standalone Tier-3 MDO.
		return singleProbe ? getSingleProbe(key) : getGeneral(fastValues, key);
	}

	@SuppressWarnings("unchecked")
	private T getSingleProbe(int key) {
		final Object[] vals = fastValues;
		final int slot = key & (vals.length - 1);
		return keys[slot] == key ? (T) vals[slot] : null;
	}

	@SuppressWarnings("unchecked")
	private T getGeneral(Object[] vals, int key) {
		if (directIndex) {
			return (key >= 0 && key < vals.length) ? (T) vals[key] : null;
		}
		final int bucket = key & (vals.length - 1);
		final T value = (T) vals[bucket];
		if (value == null) {
			return null;
		}
		return keys[bucket] == key ? value : getProbe(vals, key);
	}

	@SuppressWarnings("unchecked")
	private T getProbe(Object[] vals, int key) {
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
			return putLocked(key, value);
		}
	}

	@Override
	AbstractEdgeMap<T> putUnderOwnerLock(int key, T value) {
		if (key < minIndex || key > maxIndex) {
			return this;
		}

		if (value == null) {
			return removeLocked(key);
		}

		return putLocked(key, value);
	}

	private AbstractEdgeMap<T> putLocked(int key, T value) {
		final Object[] vals = fastValues;
		final int len = vals.length;
		if (directIndex) {
			if (key < 0 || key >= len) {
				if (minIndex == 0 && maxIndex < COMPACT_RANGE_PROMOTION_LIMIT && key >= 0) {
					if (key < 32 && len < 32 && maxIndex >= 32 && size < 5) {
						HashEdgeMap<T> grown = tryBuildCopy(this, 32, true, false, 0, true, key, value);
						if (grown != null) {
							return grown;
						}
					}
					return ArrayEdgeMap.fromHash(this, key, value);
				}
				HashEdgeMap<T> demoted = tryBuildCopy(this, len, false, false, 0, true, key, value);
				if (demoted != null) {
					return demoted;
				}
				return resizeAndPut(len, false, key, value);
			}
			Object currentValue = vals[key];
			if (currentValue != value) {
				if (currentValue == null) {
					keys[key] = key;
				}
				Object[] next = vals.clone();
				next[key] = value;
				if (currentValue == null) {
					size = size + 1;
				}
				fastValues = next;
			}
			return this;
		}

		final int mask = len - 1;
		final int base = key & mask;
		final int limit = singleProbe ? 1 : Math.min(MAX_PROBE, len);
		for (int step = 0; step < limit; step++) {
			int slot = (base + step) & mask;
			Object currentValue = vals[slot];
			if (currentValue == null) {
				// Write key before COW volatile publication of fastValues.
				keys[slot] = key;
				Object[] next = vals.clone();
				next[slot] = value;
				size = size + 1;
				fastValues = next;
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
		if (range <= COMPACT_RANGE_PROMOTION_LIMIT) {
			return nextCap >= 32L || (nextCap >= 16L && currentSize >= 5) || nextCap >= (range >>> 1);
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
			return removeLocked(key);
		}
	}

	private HashEdgeMap<T> removeLocked(int key) {
		if (get(key) == null) {
			return this;
		}

		int cap = tableLength();
		while (true) {
			HashEdgeMap<T> result = tryBuildCopy(this, cap, true, true, key, false, 0, null);
			if (result != null) {
				return result;
			}
			if (cap >= (1 << 30)) {
				throw new OutOfMemoryError("HashEdgeMap capacity exceeded maximum size");
			}
			cap <<= 1;
		}
	}

	@Override
	public AbstractEdgeMap<T> clear() {
		if (isEmpty()) {
			return this;
		}

		return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
	}

	@Override
	@SuppressWarnings("unchecked")
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		// TreeMap: sorted keys for stable DFASerializer / diagnostic dumps.
		// Lock-free single volatile snapshot of fastValues establishes JMM
		// happens-before with keys[i] writes under both synchronized(this) and
		// owner-locked putUnderOwnerLock mutations.
		final Object[] snap = fastValues;
		final int[] ks = keys;
		Map<Integer, T> result = new TreeMap<>();
		for (int i = 0, len = snap.length; i < len; i++) {
			T value = (T) snap[i];
			if (value != null) {
				result.put(ks[i], value);
			}
		}

		return result;
	}

	@Override
	public Set<Map.Entry<Integer, T>> entrySet() {
		return toMap().entrySet();
	}
}
