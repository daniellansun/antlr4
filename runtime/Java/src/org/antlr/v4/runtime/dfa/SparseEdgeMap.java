/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sorted sparse {@link AbstractEdgeMap} with a fixed key-array capacity.
 *
 * <p>Occupied keys stay in ascending order, parallel to {@link #getValues()}.
 * {@link #put(int, Object)} updates this map when it replaces a value or
 * appends a key that still fits. Any other insert returns a larger
 * {@code SparseEdgeMap} or an {@link ArrayEdgeMap}. A null value is removed
 * rather than stored.</p>
 *
 * @param <T> the edge value type
 * @deprecated Use {@link HashEdgeMap} instead.
 * @author Sam Harwell
 */
@Deprecated
public final class SparseEdgeMap<T> extends AbstractEdgeMap<T> {
	private static final int DEFAULT_MAX_SIZE = 5;

	private final int[] keys;
	private final List<T> values;

	/**
	 * Creates an empty map that holds at most 5 entries before it grows or
	 * is promoted, and that is not DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 */
	public SparseEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, DEFAULT_MAX_SIZE, false);
	}

	/**
	 * Creates an empty map whose key array has length {@code maxSparseSize},
	 * and that is not DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param maxSparseSize length of the key array; must be non-negative
	 * @throws NegativeArraySizeException if {@code maxSparseSize} is negative
	 */
	public SparseEdgeMap(int minIndex, int maxIndex, int maxSparseSize) {
		this(minIndex, maxIndex, maxSparseSize, false);
	}

	/**
	 * Creates an empty map whose key array has length {@code maxSparseSize}.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param maxSparseSize length of the key array; must be non-negative
	 * @param dfaBacked {@code true} when promoted maps should keep DFA-state
	 * edges
	 * @throws NegativeArraySizeException if {@code maxSparseSize} is negative
	 */
	SparseEdgeMap(int minIndex, int maxIndex, int maxSparseSize, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		this.keys = new int[maxSparseSize];
		this.values = new ArrayList<>(maxSparseSize);
	}

	private SparseEdgeMap(@NotNull SparseEdgeMap<T> map, int maxSparseSize) {
		super(map.minIndex, map.maxIndex, map.dfaBacked);
		synchronized (map) {
			if (maxSparseSize < map.values.size()) {
				throw new IllegalArgumentException();
			}

			keys = Arrays.copyOf(map.keys, maxSparseSize);
			values = new ArrayList<>(maxSparseSize);
			values.addAll(map.values);
		}
	}

	/**
	 * Returns the backing key array, not a copy.
	 *
	 * <p>Only the prefix {@code [0, }{@link #size()}{@code )} is occupied, in
	 * ascending order. The array length is {@link #getMaxSparseSize()}.</p>
	 *
	 * @return the key array used by this map
	 */
	public final int[] getKeys() {
		return keys;
	}

	/**
	 * Returns the backing value list, not a copy.
	 *
	 * <p>{@code getValues().get(i)} is the value for {@link #getKeys()}{@code [i]}.
	 * The list's size is {@link #size()}.</p>
	 *
	 * @return the values stored in this map
	 */
	public final List<T> getValues() {
		return values;
	}

	/**
	 * Returns the length of {@link #getKeys()}, which is the most entries
	 * this instance will append before {@link #put(int, Object)} returns a
	 * different map.
	 *
	 * @return the key-array length
	 */
	public final int getMaxSparseSize() {
		return keys.length;
	}

	/**
	 * Returns the number of values in {@link #getValues()}.
	 *
	 * @return the number of occupied entries
	 */
	@Override
	public int size() {
		return values.size();
	}

	/**
	 * Returns {@code true} when {@link #getValues()} is empty.
	 *
	 * @return {@code true} when this map stores no values
	 */
	@Override
	public boolean isEmpty() {
		return values.isEmpty();
	}

	/**
	 * Returns {@code true} when {@link #get(int)} of {@code key} is non-null.
	 *
	 * @param key edge key to test
	 * @return {@code true} when that entry is occupied
	 */
	@Override
	public boolean containsKey(int key) {
		return get(key) != null;
	}

	/**
	 * Returns the value for {@code key}, or {@code null} when it is absent.
	 *
	 * <p>The lookup binary-searches the occupied key prefix and does not
	 * lock. {@link #put(int, Object)} only appends a key on this instance or
	 * returns a different map, so the prefix searched here stays sorted.</p>
	 *
	 * @param key edge key to read
	 * @return the stored value, or {@code null}
	 */
	@Override
	public T get(int key) {
		// Special property of this collection: values are only even added to
		// the end, else a new object is returned from put(). Therefore no lock
		// is required in this method.
		int index = Arrays.binarySearch(keys, 0, size(), key);
		if (index < 0) {
			return null;
		}

		return values.get(index);
	}

	/**
	 * Stores {@code value} at {@code key}, or removes {@code key} when
	 * {@code value} is {@code null}.
	 *
	 * <p>An out-of-range key returns {@code this}. A null value returns
	 * {@link #remove(int)}. While holding {@code synchronized (this)}, an
	 * existing key is replaced in place and an append that still fits is
	 * written at the end of the occupied prefix; both return {@code this}.
	 * An insert that does not fit returns a new {@code SparseEdgeMap} with a
	 * larger key array, or an {@link ArrayEdgeMap} when the desired capacity
	 * is at least half the inclusive key span
	 * ({@code maxIndex - minIndex + 1}, computed in 32-bit arithmetic).</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return this map, a larger sparse map, or a dense map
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
			int index = Arrays.binarySearch(keys, 0, size(), key);
			if (index >= 0) {
				// replace existing entry
				values.set(index, value);
				return this;
			}

			assert index < 0 && value != null;
			int insertIndex = -index - 1;
			if (size() < getMaxSparseSize() && insertIndex == size()) {
				// stay sparse and add new entry
				keys[insertIndex] = key;
				values.add(value);
				return this;
			}

			int desiredSize = size() >= getMaxSparseSize() ? getMaxSparseSize() * 2 : getMaxSparseSize();
			int space = maxIndex - minIndex + 1;
			// SparseEdgeMap only uses less memory than ArrayEdgeMap up to half the size of the symbol space
			if (desiredSize >= space / 2) {
				ArrayEdgeMap<T> arrayMap = new ArrayEdgeMap<>(minIndex, maxIndex, dfaBacked);
				arrayMap = arrayMap.putAll(this);
				arrayMap.put(key, value);
				return arrayMap;
			}
			else {
				SparseEdgeMap<T> resized = new SparseEdgeMap<>(this, desiredSize);
				System.arraycopy(resized.keys, insertIndex, resized.keys, insertIndex + 1, size() - insertIndex);
				resized.keys[insertIndex] = key;
				resized.values.add(insertIndex, value);
				return resized;
			}
		}
	}

	/**
	 * Returns a new sparse map that omits {@code key}.
	 *
	 * <p>Returns {@code this} when {@code key} is absent. Otherwise copies
	 * this map, under {@code synchronized (this)}, into a map with the same
	 * maximum size, bounds, and {@link #dfaBacked} mode, then drops the
	 * matching slot. This instance is not modified.</p>
	 *
	 * @param key edge key to drop
	 * @return this map when {@code key} is absent, otherwise a copy without it
	 */
	@Override
	public SparseEdgeMap<T> remove(int key) {
		synchronized (this) {
			int index = Arrays.binarySearch(keys, 0, size(), key);
			if (index < 0) {
				return this;
			}

			SparseEdgeMap<T> result = new SparseEdgeMap<>(this, getMaxSparseSize());
			System.arraycopy(result.keys, index + 1, result.keys, index, size() - index - 1);
			result.values.remove(index);
			return result;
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
	 * Returns the occupied entries in ascending key order.
	 *
	 * <p>An empty map returns {@link Collections#emptyMap()}. Otherwise the
	 * pairs are copied into a {@link LinkedHashMap} while holding
	 * {@code synchronized (this)}.</p>
	 *
	 * @return the entries in key order
	 */
	@Override
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		synchronized (this) {
			Map<Integer, T> result = new LinkedHashMap<>();
			for (int i = 0; i < size(); i++) {
				result.put(keys[i], values.get(i));
			}

			return result;
		}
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
