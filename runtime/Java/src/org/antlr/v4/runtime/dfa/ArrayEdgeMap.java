/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Dense {@link AbstractEdgeMap} indexed by {@code key - minIndex}.
 *
 * <p>{@link #put(int, Object)} clones the backing array, writes one slot, and
 * returns {@code this}. {@link #clear()} always returns a new
 * {@link EmptyEdgeMap} with the same bounds and {@link #dfaBacked} mode, and
 * does not modify {@code this}, even when this map is already empty. When
 * {@link #dfaBacked} is {@code true} the array is a {@code DFAState[]}.</p>
 *
 * @param <T> the edge value type
 * @author Sam Harwell
 */
public final class ArrayEdgeMap<T> extends AbstractEdgeMap<T> {
	/**
	 * Copy-on-write dense transition table indexed by {@code key - minIndex}.
	 * When {@link #dfaBacked} is {@code true}, the concrete array type is
	 * {@code DFAState[]}, enabling {@link DFAState#fastEdges} to alias the exact
	 * same array with zero duplicate allocation and full JMM happens-before
	 * publication on all CPU architectures.
	 */
	private volatile Object[] table;
	private volatile int size;

	/**
	 * Creates an empty dense map for keys in {@code [minIndex, maxIndex]}
	 * that is not DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @throws IllegalArgumentException if the inclusive span is negative or
	 * greater than {@link Integer#MAX_VALUE}
	 */
	public ArrayEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, false);
	}

	/**
	 * Creates an empty dense map for keys in {@code [minIndex, maxIndex]}.
	 *
	 * <p>The table length is {@code maxIndex - minIndex + 1}. A DFA-backed
	 * map allocates a {@code DFAState[]}; any other map allocates an
	 * {@code Object[]}.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param dfaBacked {@code true} to allocate a {@code DFAState[]} table
	 * @throws IllegalArgumentException if the inclusive span is negative or
	 * greater than {@link Integer#MAX_VALUE}
	 */
	ArrayEdgeMap(int minIndex, int maxIndex, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		long len = (long) maxIndex - (long) minIndex + 1L;
		if (len < 0L || len > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Edge map range out of bounds: [" + minIndex + ", " + maxIndex + "]");
		}
		table = dfaBacked ? new DFAState[(int) len] : new Object[(int) len];
	}

	private ArrayEdgeMap(int minIndex, int maxIndex, Object[] table, int size, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		this.table = table;
		this.size = size;
	}

	/**
	 * Package-private bulk promotion from an already-locked {@link HashEdgeMap}
	 * plus one additional entry. Because the new {@link ArrayEdgeMap} is not yet
	 * published, slots are initialized with plain stores and {@link #size} is
	 * written once, avoiding per-entry atomic RMW barriers.
	 *
	 * <p>A null {@code extraValue}, or an {@code extraKey} outside the source
	 * range, does not add a slot. An extra key that replaces a copied value
	 * does not increase the occupied count.</p>
	 *
	 * @param src source hash map whose occupied slots are copied
	 * @param extraKey key written after the copy
	 * @param extraValue value written at {@code extraKey}, or {@code null} to
	 * skip that write
	 * @return a dense map containing the copied entries and the extra entry
	 * @throws IllegalArgumentException if the source index span is negative or
	 * greater than {@link Integer#MAX_VALUE}
	 */
	static <T> ArrayEdgeMap<T> fromHash(HashEdgeMap<T> src, int extraKey, T extraValue) {
		long lenLong = (long) src.maxIndex - (long) src.minIndex + 1L;
		if (lenLong < 0L || lenLong > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Edge map range out of bounds: [" + src.minIndex + ", " + src.maxIndex + "]");
		}
		final int len = (int) lenLong;
		final int min = src.minIndex;
		final int max = src.maxIndex;
		final int[] keys = src.getKeys();
		final Object[] srcVals = src.fastValuesSnapshot();
		final int srcLen = srcVals.length;
		final boolean dfaBacked = src.dfaBacked;
		final Object[] dst = dfaBacked ? new DFAState[len] : new Object[len];
		int count = 0;
		for (int i = 0; i < srcLen; i++) {
			Object value = srcVals[i];
			if (value != null) {
				int k = keys[i];
				if (k >= min && k <= max) {
					dst[k - min] = value;
					count++;
				}
			}
		}
		if (extraValue != null && extraKey >= min && extraKey <= max) {
			int idx = extraKey - min;
			if (dst[idx] == null) {
				count++;
			}
			dst[idx] = extraValue;
		}
		return new ArrayEdgeMap<>(min, max, dst, count, dfaBacked);
	}

	/**
	 * Returns the current backing array.
	 *
	 * <p>The result is the live table reference, not a clone. Package-private;
	 * used by tests and diagnostics.</p>
	 *
	 * @return the current table
	 */
	Object[] tableSnapshot() {
		return table;
	}

	/**
	 * Package-private zero-copy {@code DFAState[]} backing accessor for
	 * {@link DFAState#setTarget}. Throws {@link IllegalStateException} when this
	 * map is not DFA-backed.
	 *
	 * @return the live {@code DFAState[]} table
	 * @throws IllegalStateException if {@link #dfaBacked} is {@code false}
	 */
	@NotNull
	DFAState[] dfaTable() {
		if (!dfaBacked) {
			throw new IllegalStateException("ArrayEdgeMap is not DFA-backed");
		}
		return (DFAState[]) table;
	}

	/**
	 * Returns the number of non-null slots in the backing array.
	 *
	 * @return the occupied-slot count
	 */
	@Override
	public int size() {
		return size;
	}

	/**
	 * Returns {@code true} when {@link #size()} is {@code 0}.
	 *
	 * @return {@code true} when no slot holds a value
	 */
	@Override
	public boolean isEmpty() {
		return size == 0;
	}

	/**
	 * Returns {@code true} when {@link #get(int)} of {@code key} is non-null.
	 *
	 * @param key edge key to test
	 * @return {@code true} when that slot is occupied
	 */
	@Override
	public boolean containsKey(int key) {
		return get(key) != null;
	}

	/**
	 * Returns the slot at {@code key - minIndex}, or {@code null} when
	 * {@code key} is outside {@code [minIndex, maxIndex]}.
	 *
	 * <p>A null slot means the key is absent. The read does not lock.</p>
	 *
	 * @param key edge key to read
	 * @return the stored value, or {@code null}
	 */
	@Override
	@SuppressWarnings("unchecked")
	public T get(int key) {
		if (key < minIndex || key > maxIndex) {
			return null;
		}

		return (T) table[key - minIndex];
	}

	/**
	 * Writes {@code value} into the slot for {@code key} and returns
	 * {@code this}.
	 *
	 * <p>An out-of-range key returns {@code this} unchanged. The same value
	 * reference already in the slot also returns {@code this} without copying.
	 * Otherwise, under {@code synchronized (this)}, the table is cloned, the
	 * slot is replaced, and {@link #size()} gains one when a null slot becomes
	 * non-null or loses one when a non-null slot becomes null. A null
	 * {@code value} clears the slot. This method never returns a different
	 * map.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to clear the slot
	 * @return this map
	 */
	@Override
	public ArrayEdgeMap<T> put(int key, T value) {
		if (key < minIndex || key > maxIndex) {
			return this;
		}
		final int idx = key - minIndex;
		if (table[idx] == value) {
			return this;
		}
		synchronized (this) {
			return putLocked(idx, value);
		}
	}

	/**
	 * Writes {@code value} the way {@link #put(int, Object)} does, without
	 * acquiring {@code synchronized (this)}.
	 *
	 * <p>The caller must already hold this map's monitor or the owning
	 * {@link DFAState} monitor. The result is always {@code this}.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to clear the slot
	 * @return this map
	 * @since 4.13.2.25
	 */
	@Override
	ArrayEdgeMap<T> putUnderOwnerLock(int key, T value) {
		if (key < minIndex || key > maxIndex) {
			return this;
		}
		final int idx = key - minIndex;
		if (table[idx] == value) {
			return this;
		}
		return putLocked(idx, value);
	}

	private ArrayEdgeMap<T> putLocked(int idx, T value) {
		Object[] cur = table;
		Object existing = cur[idx];
		if (existing == value) {
			return this;
		}
		Object[] next = cur.clone();
		next[idx] = value;
		if (existing == null && value != null) {
			size = size + 1;
		} else if (existing != null && value == null) {
			size = size - 1;
		}
		table = next;
		return this;
	}

	/**
	 * Clears {@code key} by {@link #put(int, Object) putting} {@code null},
	 * and returns {@code this}.
	 *
	 * <p>An absent or out-of-range key leaves the table unchanged.</p>
	 *
	 * @param key edge key to clear
	 * @return this map
	 */
	@Override
	public ArrayEdgeMap<T> remove(int key) {
		return put(key, null);
	}

	/**
	 * Copies non-null entries from {@code m} into this map and returns
	 * {@code this}.
	 *
	 * <p>An empty source returns {@code this}. A {@link HashEdgeMap} or an
	 * overlapping {@link ArrayEdgeMap} is merged under
	 * {@code synchronized (this)}: each non-null in-range source value
	 * replaces the destination slot, and a hole in the source does not clear
	 * a key this map already holds. A {@link SingletonEdgeMap} is written
	 * with {@link #put(int, Object)}. A {@link SparseEdgeMap} is read under
	 * {@code synchronized (m)} and written with {@link #put(int, Object)}.
	 * Any other implementation is rejected.</p>
	 *
	 * @param m source map; not {@code null}
	 * @return this map
	 * @throws UnsupportedOperationException if {@code m} is not empty and is
	 * not a {@link HashEdgeMap}, {@link ArrayEdgeMap},
	 * {@link SingletonEdgeMap}, or {@link SparseEdgeMap}
	 */
	@Override
	@SuppressWarnings("deprecation")
	public ArrayEdgeMap<T> putAll(EdgeMap<? extends T> m) {
		if (m.isEmpty()) {
			return this;
		}

		if (m instanceof HashEdgeMap<?>) {
			HashEdgeMap<? extends T> other = (HashEdgeMap<? extends T>)m;
			synchronized (this) {
				Object[] next = table.clone();
				int count = size;
				int[] keys = other.getKeys();
				Object[] otherVals = other.fastValuesSnapshot();
				for (int i = 0, len = otherVals.length; i < len; i++) {
					Object value = otherVals[i];
					if (value != null) {
						int key = keys[i];
						if (key >= minIndex && key <= maxIndex) {
							int idx = key - minIndex;
							if (next[idx] == null) {
								count++;
							}
							next[idx] = value;
						}
					}
				}
				size = count;
				table = next;
			}
			return this;
		} else if (m instanceof ArrayEdgeMap<?>) {
			ArrayEdgeMap<? extends T> other = (ArrayEdgeMap<? extends T>)m;
			int minOverlap = Math.max(minIndex, other.minIndex);
			int maxOverlap = Math.min(maxIndex, other.maxIndex);
			if (minOverlap <= maxOverlap) {
				final Object[] otherData = other.table;
				final int otherMin = other.minIndex;
				synchronized (this) {
					Object[] next = table.clone();
					int count = size;
					for (int i = minOverlap; ; i++) {
						Object value = otherData[i - otherMin];
						// Holes in the source must not delete keys the destination already holds.
						if (value != null) {
							int idx = i - minIndex;
							if (next[idx] == null) {
								count++;
							}
							next[idx] = value;
						}
						if (i == maxOverlap) {
							break;
						}
					}
					size = count;
					table = next;
				}
			}

			return this;
		} else if (m instanceof SingletonEdgeMap<?>) {
			SingletonEdgeMap<? extends T> other = (SingletonEdgeMap<? extends T>)m;
			assert !other.isEmpty();
			return put(other.getKey(), other.getValue());
		} else if (m instanceof SparseEdgeMap<?>) {
			SparseEdgeMap<? extends T> other = (SparseEdgeMap<? extends T>)m;
			synchronized (other) {
				int[] keys = other.getKeys();
				List<? extends T> values = other.getValues();
				for (int i = 0, n = values.size(); i < n; i++) {
					put(keys[i], values.get(i));
				}
				return this;
			}
		} else {
			throw new UnsupportedOperationException(String.format("EdgeMap of type %s is not supported.", m.getClass().getName()));
		}
	}

	/**
	 * Returns a new {@link EmptyEdgeMap} with this map's bounds and
	 * {@link #dfaBacked} mode.
	 *
	 * <p>This map's table is left unchanged, including when {@link #size()}
	 * is already {@code 0}.</p>
	 *
	 * @return a new empty map
	 */
	@Override
	public EmptyEdgeMap<T> clear() {
		return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
	}

	/**
	 * Returns the non-null slots in ascending key order.
	 *
	 * <p>An empty map returns {@link Collections#emptyMap()}. Otherwise one
	 * read of the backing array is copied into a {@link LinkedHashMap}.</p>
	 *
	 * @return the occupied entries in key order
	 */
	@Override
	@SuppressWarnings("unchecked")
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		final Object[] snap = table;
		Map<Integer, T> result = new LinkedHashMap<>();
		for (int i = 0, len = snap.length; i < len; i++) {
			T element = (T) snap[i];
			if (element != null) {
				result.put(i + minIndex, element);
			}
		}

		return result;
	}

	/**
	 * Returns a set of the non-null slots.
	 *
	 * <p>{@code contains} and {@code size} read the live map.
	 * {@code iterator} walks the backing array captured when the iterator is
	 * created and skips null slots. The iterator's {@code remove} operation
	 * throws {@link UnsupportedOperationException}.</p>
	 *
	 * @return the entries of this map
	 */
	@Override
	public Set<Map.Entry<Integer, T>> entrySet() {
		return new EntrySet();
	}

	private class EntrySet extends AbstractEntrySet {
		@Override
		public Iterator<Map.Entry<Integer, T>> iterator() {
			return new EntryIterator(table);
		}
	}

	private class EntryIterator implements Iterator<Map.Entry<Integer, T>> {
		private final Object[] snap;
		/** Index of the next occupied slot, or {@code -1} when exhausted. */
		private int nextIndex;

		EntryIterator(Object[] snap) {
			this.snap = snap;
			this.nextIndex = advance(0);
		}

		private int advance(int start) {
			int length = snap.length;
			for (int i = start; i < length; i++) {
				if (snap[i] != null) {
					return i;
				}
			}
			return -1;
		}

		@Override
		public boolean hasNext() {
			return nextIndex >= 0;
		}

		@Override
		@SuppressWarnings("unchecked")
		public Map.Entry<Integer, T> next() {
			if (nextIndex < 0) {
				throw new NoSuchElementException();
			}

			final int index = nextIndex;
			final T currentElement = (T) snap[index];
			nextIndex = advance(index + 1);
			return new AbstractMap.SimpleImmutableEntry<>(minIndex + index, currentElement);
		}

		@Override
		public void remove() {
			throw new UnsupportedOperationException("Not supported yet.");
		}
	}
}
