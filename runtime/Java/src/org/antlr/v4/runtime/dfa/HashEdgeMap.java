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
 * @param <T> the edge value type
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

	/**
	 * Creates an empty hashed map with a table length of 8 that is not
	 * DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 */
	public HashEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, DEFAULT_MAX_SIZE, false);
	}

	/**
	 * Creates an empty hashed map that is not DFA-backed.
	 *
	 * <p>The table length is {@code 1} when {@code maxSparseSize <= 1},
	 * {@code 1 << 30} when {@code maxSparseSize} exceeds that value, and
	 * otherwise the smallest power of two greater than or equal to
	 * {@code maxSparseSize}.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param maxSparseSize requested table length before rounding
	 */
	public HashEdgeMap(int minIndex, int maxIndex, int maxSparseSize) {
		this(minIndex, maxIndex, maxSparseSize, false);
	}

	/**
	 * Creates an empty hashed map.
	 *
	 * <p>The map is not identity-indexed. A single probe slot is used when
	 * the inclusive key span is at most 4096. A DFA-backed map allocates a
	 * {@code DFAState[]} value table. {@code maxSparseSize} is rounded the
	 * same way as {@link #HashEdgeMap(int, int, int)}.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param maxSparseSize requested table length before power-of-two rounding
	 * @param dfaBacked {@code true} to allocate a {@code DFAState[]} table
	 */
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
	 *
	 * <p>{@code key} is used as the slot index and is not checked against
	 * {@code [minIndex, maxIndex]}. The map is DFA-backed, identity-indexed,
	 * and reports {@link #size()} {@code 1} even when {@code value} is
	 * {@code null}.</p>
	 *
	 * @param minIndex inclusive minimum key recorded on the map
	 * @param maxIndex inclusive maximum key recorded on the map
	 * @param key slot written in both the key and value arrays
	 * @param value value stored at that slot; may be {@code null}
	 * @param cap length of both arrays
	 * @return a one-slot identity-indexed map
	 * @throws ArrayIndexOutOfBoundsException if {@code key} is outside
	 * {@code [0, cap)}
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
	 *
	 * <p>Calls {@link #ofTwo(int, int, int, Object, int, Object, boolean)}
	 * with {@code dfaBacked} {@code false}.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param k1 first key
	 * @param v1 first value
	 * @param k2 second key
	 * @param v2 second value
	 * @return the map holding the two entries
	 */
	static <T> AbstractEdgeMap<T> ofTwo(int minIndex, int maxIndex, int k1, T v1, int k2, T v2) {
		return ofTwo(minIndex, maxIndex, k1, v1, k2, v2, false);
	}

	/**
	 * Builds an unpublished map holding {@code k1 -> v1} and
	 * {@code k2 -> v2}.
	 *
	 * <p>When the keys land in different slots of an 8-element table, both
	 * pairs are stored as given and the size is {@code 2}, even if a key is
	 * outside the index range or a value is {@code null}. When the slots
	 * collide, both pairs are inserted with
	 * {@link #putUnderOwnerLock(int, Object)}, which drops an out-of-range
	 * key and may resize or promote the map.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param k1 first key
	 * @param v1 first value
	 * @param k2 second key
	 * @param v2 second value
	 * @param dfaBacked {@code true} to require each non-null value to be a
	 * {@link DFAState} and to allocate a {@code DFAState[]} table
	 * @return the map holding the entries that were stored
	 * @throws ClassCastException if {@code dfaBacked} is {@code true} and
	 * either non-null value is not a {@link DFAState}
	 */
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

	/**
	 * Rounds a requested table length up to a power of two.
	 *
	 * @param n requested length
	 * @return {@code 1} when {@code n <= 1}, {@code 1 << 30} when {@code n}
	 * exceeds that shift, otherwise the smallest power of two greater than
	 * or equal to {@code n}
	 */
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
	 *
	 * @param src map being copied
	 * @param capacity length of the new table
	 * @param allowDirect {@code true} to keep identity indexing when
	 * {@code src.minIndex >= 0} and every retained key fits in
	 * {@code [0, capacity)}
	 * @param hasExclude {@code true} to omit {@code excludeKey}
	 * @param excludeKey key skipped when {@code hasExclude} is {@code true}
	 * @param hasExtra {@code true} to write one extra entry
	 * @param extraKey key written when {@code hasExtra} is {@code true}
	 * @param extraValue value written for {@code extraKey}
	 * @return the new map, or {@code null} when the probe window overflows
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

	/**
	 * Inserts or replaces {@code key} in an unpublished table.
	 *
	 * @param dstKeys key array being filled
	 * @param dstVals value array being filled
	 * @param mask bit mask for the table length, {@code dstVals.length - 1}
	 * @param probeLimit number of slots to test, including the home slot
	 * @param key key to insert or replace
	 * @param value value to store
	 * @return {@code 1} if newly inserted, {@code 0} if an existing key was
	 * replaced, or {@code -1} when the probe window overflows
	 */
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

	/**
	 * Returns whether this map is identity-indexed.
	 *
	 * <p>Slot {@code i} then holds key {@code i}. Package-private; not part
	 * of the public API.</p>
	 *
	 * @return {@code true} when {@link #getDirect(int)} is valid
	 */
	boolean isDirectIndex() {
		return directIndex;
	}

	/**
	 * Returns the value-table length.
	 *
	 * <p>Package-private; used by tests and {@link ArrayEdgeMap}.</p>
	 *
	 * @return the current value-array length
	 */
	int tableLength() {
		return fastValues.length;
	}

	/**
	 * Returns the current value array.
	 *
	 * <p>Single volatile snapshot of {@link #fastValues} for lock-free bulk
	 * readers. The result is that array reference, not a clone.</p>
	 *
	 * @return the current value array
	 * @since 4.13.2.25
	 */
	Object[] fastValuesSnapshot() {
		return fastValues;
	}

	/**
	 * Returns the value at slot {@code i} of the current value array.
	 *
	 * <p>Package-private; used by tests and diagnostics.</p>
	 *
	 * @param i slot index in the current value array
	 * @return the value at that slot, or {@code null} when it is empty
	 */
	@SuppressWarnings("unchecked")
	T slotValue(int i) {
		return (T) fastValues[i];
	}

	/**
	 * Backing snapshot array for an identity-indexed map, or {@code null} when
	 * this map is hashed. Slot {@code i} holds key {@code i}. Package-private.
	 *
	 * @return the value array when {@link #isDirectIndex()} is {@code true};
	 * otherwise {@code null}
	 */
	Object[] directTable() {
		return directIndex ? fastValues : null;
	}

	/**
	 * Zero-copy {@code DFAState[]} backing array for an identity-indexed
	 * {@link DFAState} map. Throws {@link IllegalStateException} when this map
	 * is not both DFA-backed and identity-indexed. Package-private.
	 *
	 * @return the live {@code DFAState[]} value array
	 * @throws IllegalStateException if this map is not both DFA-backed and
	 * identity-indexed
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
	 *
	 * @param key slot and key to load
	 * @return the value at that slot, or {@code null} when {@code key} is
	 * outside the table
	 */
	@SuppressWarnings("unchecked")
	final T getDirect(int key) {
		final Object[] vals = fastValues;
		if (key >= 0 && key < vals.length) {
			return (T) vals[key];
		}
		return null;
	}

	/**
	 * Returns the backing key array, not a copy.
	 *
	 * <p>In a hashed map, {@code keys[i]} is meaningful when slot {@code i}
	 * of the value array is non-null. In an identity-indexed map, slot
	 * {@code i} holds key {@code i}.</p>
	 *
	 * @return the key array
	 */
	@NotNull
	/*package*/ int[] getKeys() {
		return keys;
	}

	/**
	 * Returns the {@code size} field. {@code ofDirectSingle} and {@code ofTwo}
	 * set that field even when a stored value is null.
	 *
	 * @return the {@code size} field
	 */
	@Override
	public int size() {
		return size;
	}

	/**
	 * Returns {@code true} when {@link #size()} is {@code 0}.
	 *
	 * @return {@code true} when the {@code size} field is {@code 0}
	 */
	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	/**
	 * Returns {@code true} when {@link #get(int)} of {@code key} is non-null.
	 *
	 * @param key edge key to test
	 * @return {@code true} when that key is occupied
	 */
	@Override
	public boolean containsKey(int key) {
		return get(key) != null;
	}

	/**
	 * Returns the value stored for {@code key}, or {@code null} when it is
	 * absent.
	 *
	 * <p>A single-probe map tests only the home slot and requires the stored
	 * key word to match. An identity-indexed map loads slot {@code key} when
	 * it lies inside the table. Otherwise the home slot is tested and then
	 * further slots up to the probe limit. Keys outside the index range are
	 * not rejected here; a key that was never stored misses.</p>
	 *
	 * @param key edge key to read
	 * @return the stored value, or {@code null}
	 */
	@Override
	public T get(int key) {
		// Keep both get(int) (23 B) and getSingleProbe(int) (28 B) strictly
		// within HotSpot's 35-byte MaxInlineSize so parser DFA lookups
		// (singleProbe == true) inline unconditionally into SLL loops even when
		// intermediate lookup helpers lack a standalone Tier-3 MDO.
		return singleProbe ? getSingleProbe(key) : getGeneral(fastValues, key);
	}

	/**
	 * Typed {@link DFAState} read counterpart to {@link #get(int)} avoiding an
	 * extra caller {@code checkcast} so {@code DFAStateEdgeSupport.lookupEdgeHashOrSlow}
	 * stays strictly under HotSpot's 35-byte {@code MaxInlineSize}.
	 */
	final DFAState getDfa(int key) {
		return (DFAState) (singleProbe ? getSingleProbe(key) : getGeneral(fastValues, key));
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

	/**
	 * Stores {@code value} at {@code key}, or removes {@code key} when
	 * {@code value} is {@code null}.
	 *
	 * <p>An out-of-range key returns {@code this}. A null value returns
	 * {@link #remove(int)}. Otherwise, under {@code synchronized (this)}, an
	 * empty probe slot or an existing key replaces the value array, unless
	 * the stored reference is already {@code value}, in which case this map
	 * is returned unchanged. An identity-indexed map updates slot
	 * {@code key} the same way when the key fits in the table. When the
	 * probe window or the identity table cannot hold the key, the result is
	 * a rebuilt {@code HashEdgeMap} or an {@link ArrayEdgeMap} produced by
	 * {@link ArrayEdgeMap#fromHash(HashEdgeMap, int, Object)}.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return this map, a rebuilt hash map, or a dense map
	 * @throws OutOfMemoryError if a rebuilt table would exceed {@code 1 << 30}
	 * slots and the key range does not fit in an {@link ArrayEdgeMap}
	 */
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

	/**
	 * Stores {@code value} at {@code key} without acquiring
	 * {@code synchronized (this)}.
	 *
	 * <p>The caller must already hold this map's monitor or the owning
	 * {@link DFAState} monitor. A null value removes {@code key} on that
	 * same path. The result matches {@link #put(int, Object)}: {@code this},
	 * a rebuilt {@code HashEdgeMap}, or an {@link ArrayEdgeMap}.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return the map that holds the updated edges
	 * @throws OutOfMemoryError if a rebuilt table would exceed {@code 1 << 30}
	 * slots and the key range does not fit in an {@link ArrayEdgeMap}
	 * @since 4.13.2.25
	 */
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

	/**
	 * Returns a new {@code HashEdgeMap} that omits {@code key}.
	 *
	 * <p>Returns {@code this} when {@link #get(int)} is {@code null}. A
	 * present key is not cleared in place: under {@code synchronized (this)}
	 * a replacement map is built without that entry, with the same bounds
	 * and {@link #dfaBacked} mode. Removing the last entry still returns a
	 * {@code HashEdgeMap}, not an {@link EmptyEdgeMap}.</p>
	 *
	 * @param key edge key to drop
	 * @return this map when {@code key} is absent, otherwise a map without it
	 * @throws OutOfMemoryError if the probe window still overflows at a table
	 * of {@code 1 << 30} slots
	 */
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

	/**
	 * Returns {@code this} when {@link #isEmpty()} is {@code true}; otherwise
	 * a new {@link EmptyEdgeMap} with the same bounds and {@link #dfaBacked}
	 * mode.
	 *
	 * @return an empty map
	 */
	@Override
	public AbstractEdgeMap<T> clear() {
		if (isEmpty()) {
			return this;
		}

		return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
	}

	/**
	 * Returns the non-null entries in ascending key order.
	 *
	 * <p>An empty map returns {@link java.util.Collections#emptyMap()}.
	 * Otherwise one read of the value array is copied into a
	 * {@link java.util.TreeMap}, using the key word stored in the same slot,
	 * so diagnostic dumps stay sorted.</p>
	 *
	 * @return the occupied entries sorted by key
	 */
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

	/**
	 * Returns {@link #toMap()}'s entry set, a snapshot rather than a live
	 * view of this map.
	 *
	 * @return the entries present when {@link #toMap()} was called
	 */
	@Override
	public Set<Map.Entry<Integer, T>> entrySet() {
		return toMap().entrySet();
	}
}
