/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 *
 * @author Sam Harwell
 */
public final class ArrayEdgeMap<T> extends AbstractEdgeMap<T> {
	/**
	 * Copy-on-write dense transition table indexed by {@code key - minIndex}.
	 * When promoted from {@link HashEdgeMap} for {@link DFAState} targets, the
	 * concrete array type is {@code DFAState[]}, enabling {@link DFAState#fastEdges}
	 * to alias the exact same array with zero duplicate allocation and full JMM
	 * happens-before publication on all CPU architectures.
	 */
	private volatile Object[] table;
	private volatile int size;

	public ArrayEdgeMap(int minIndex, int maxIndex) {
		super(minIndex, maxIndex);
		long len = (long) maxIndex - (long) minIndex + 1L;
		if (len < 0L || len > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Edge map range out of bounds: [" + minIndex + ", " + maxIndex + "]");
		}
		table = new Object[(int) len];
	}

	private ArrayEdgeMap(int minIndex, int maxIndex, Object[] table, int size) {
		super(minIndex, maxIndex);
		this.table = table;
		this.size = size;
	}

	private static Object[] cloneForValue(Object[] cur, Object value) {
		if (value != null && !(value instanceof DFAState) && cur instanceof DFAState[]) {
			return Arrays.copyOf(cur, cur.length, Object[].class);
		}
		return cur.clone();
	}

	/**
	 * Package-private bulk promotion from an already-locked {@link HashEdgeMap}
	 * plus one additional entry. Because the new {@link ArrayEdgeMap} is not yet
	 * published, slots are initialized with plain stores and {@link #size} is
	 * written once, avoiding per-entry atomic RMW barriers. When values are
	 * {@link DFAState} instances, backs the map with a {@code DFAState[]} so
	 * {@link DFAState#fastEdges} can share it directly with zero duplication.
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
		final int srcLen = src.tableLength();
		boolean dfaBacked = extraValue instanceof DFAState;
		if (!dfaBacked && extraValue == null) {
			for (int i = 0; i < srcLen; i++) {
				T value = src.slotValue(i);
				if (value != null) {
					dfaBacked = value instanceof DFAState;
					break;
				}
			}
		}
		Object[] dst = dfaBacked ? new DFAState[len] : new Object[len];
		int count = 0;
		for (int i = 0; i < srcLen; i++) {
			T value = src.slotValue(i);
			if (value != null) {
				int k = keys[i];
				if (k >= min && k <= max) {
					if (dfaBacked && !(value instanceof DFAState)) {
						dst = Arrays.copyOf(dst, len, Object[].class);
						dfaBacked = false;
					}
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
			if (dfaBacked && !(extraValue instanceof DFAState)) {
				dst = Arrays.copyOf(dst, len, Object[].class);
			}
			dst[idx] = extraValue;
		}
		return new ArrayEdgeMap<>(min, max, dst, count);
	}

	/** Package-private snapshot accessor for tests and diagnostics. */
	Object[] tableSnapshot() {
		return table;
	}

	/**
	 * Package-private zero-copy {@code DFAState[]} backing accessor for
	 * {@link DFAState#setTarget}, or {@code null} when backed by {@code Object[]}.
	 */
	DFAState[] dfaTable() {
		Object[] cur = table;
		return cur instanceof DFAState[] ? (DFAState[]) cur : null;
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
		if (key < minIndex || key > maxIndex) {
			return null;
		}

		return (T) table[key - minIndex];
	}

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
			Object[] cur = table;
			Object existing = cur[idx];
			if (existing == value) {
				return this;
			}
			// Object[].clone() preserves DFAState[] runtime component type;
			// widen to Object[] if a heterogeneous non-DFAState value is stored.
			Object[] next = cloneForValue(cur, value);
			next[idx] = value;
			if (existing == null && value != null) {
				size = size + 1;
			} else if (existing != null && value == null) {
				size = size - 1;
			}
			table = next;
		}
		return this;
	}

	@Override
	public ArrayEdgeMap<T> remove(int key) {
		return put(key, null);
	}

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
				boolean dfaBacked = next instanceof DFAState[];
				int count = size;
				int[] keys = other.getKeys();
				for (int i = 0, len = other.tableLength(); i < len; i++) {
					T value = other.slotValue(i);
					if (value != null) {
						int key = keys[i];
						if (key >= minIndex && key <= maxIndex) {
							if (dfaBacked && !(value instanceof DFAState)) {
								next = Arrays.copyOf(next, next.length, Object[].class);
								dfaBacked = false;
							}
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
					boolean dfaBacked = next instanceof DFAState[];
					int count = size;
					for (int i = minOverlap; ; i++) {
						Object value = otherData[i - otherMin];
						// Holes in the source must not delete keys the destination already holds.
						if (value != null) {
							if (dfaBacked && !(value instanceof DFAState)) {
								next = Arrays.copyOf(next, next.length, Object[].class);
								dfaBacked = false;
							}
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

	@Override
	public EmptyEdgeMap<T> clear() {
		return new EmptyEdgeMap<>(minIndex, maxIndex);
	}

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
