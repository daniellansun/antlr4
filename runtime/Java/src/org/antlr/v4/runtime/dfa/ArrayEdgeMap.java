/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 *
 * @author Sam Harwell
 */
public final class ArrayEdgeMap<T> extends AbstractEdgeMap<T> {
	@SuppressWarnings("rawtypes")
	private static final AtomicIntegerFieldUpdater<ArrayEdgeMap> SIZE_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(ArrayEdgeMap.class, "size");

	private final AtomicReferenceArray<T> arrayData;
	private volatile int size;

	public ArrayEdgeMap(int minIndex, int maxIndex) {
		super(minIndex, maxIndex);
		long len = (long) maxIndex - (long) minIndex + 1L;
		if (len < 0L || len > Integer.MAX_VALUE) {
			throw new IllegalArgumentException("Edge map range out of bounds: [" + minIndex + ", " + maxIndex + "]");
		}
		arrayData = new AtomicReferenceArray<>((int) len);
	}

	/**
	 * Package-private bulk promotion from an already-locked {@link HashEdgeMap}
	 * plus one additional entry. Because the new {@link ArrayEdgeMap} is not yet
	 * published, slots are initialized with {@link AtomicReferenceArray#lazySet}
	 * and {@link #size} is written once, avoiding per-entry atomic RMW barriers.
	 */
	static <T> ArrayEdgeMap<T> fromHash(HashEdgeMap<T> src, int extraKey, T extraValue) {
		ArrayEdgeMap<T> map = new ArrayEdgeMap<>(src.minIndex, src.maxIndex);
		final AtomicReferenceArray<T> dst = map.arrayData;
		final int min = map.minIndex;
		final int max = map.maxIndex;
		final int[] keys = src.getKeys();
		int count = 0;
		for (int i = 0, len = src.tableLength(); i < len; i++) {
			T value = src.slotValue(i);
			if (value != null) {
				int k = keys[i];
				if (k >= min && k <= max) {
					dst.lazySet(k - min, value);
					count++;
				}
			}
		}
		if (extraValue != null && extraKey >= min && extraKey <= max) {
			int idx = extraKey - min;
			if (dst.get(idx) == null) {
				count++;
			}
			dst.lazySet(idx, extraValue);
		}
		map.size = count;
		return map;
	}

	/** Package-private direct table accessor for {@link DFAState#setTarget}. */
	AtomicReferenceArray<T> arrayData() {
		return arrayData;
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
		if (key < minIndex || key > maxIndex) {
			return null;
		}

		return arrayData.get(key - minIndex);
	}

	@Override
	public ArrayEdgeMap<T> put(int key, T value) {
		if (key >= minIndex && key <= maxIndex) {
			int idx = key - minIndex;
			if (arrayData.get(idx) == value) {
				return this;
			}
			T existing = arrayData.getAndSet(idx, value);
			if (existing == null && value != null) {
				SIZE_UPDATER.incrementAndGet(this);
			} else if (existing != null && value == null) {
				SIZE_UPDATER.decrementAndGet(this);
			}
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
			int[] keys = other.getKeys();
			for (int i = 0, len = other.tableLength(); i < len; i++) {
				T value = other.slotValue(i);
				if (value != null) {
					put(keys[i], value);
				}
			}

			return this;
		} else if (m instanceof ArrayEdgeMap<?>) {
			ArrayEdgeMap<? extends T> other = (ArrayEdgeMap<? extends T>)m;
			int minOverlap = Math.max(minIndex, other.minIndex);
			int maxOverlap = Math.min(maxIndex, other.maxIndex);
			if (minOverlap <= maxOverlap) {
				final AtomicReferenceArray<? extends T> otherData = other.arrayData;
				final int otherMin = other.minIndex;
				for (int i = minOverlap; ; i++) {
					T value = otherData.get(i - otherMin);
					// put(key, null) clears the slot. Holes in the source must not
					// delete keys the destination already holds.
					if (value != null) {
						put(i, value);
					}
					if (i == maxOverlap) {
						break;
					}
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
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		Map<Integer, T> result = new LinkedHashMap<>();
		for (int i = 0, len = arrayData.length(); i < len; i++) {
			T element = arrayData.get(i);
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
			return new EntryIterator();
		}
	}

	private class EntryIterator implements Iterator<Map.Entry<Integer, T>> {
		/** Index of the next occupied slot, or {@code -1} when exhausted. */
		private int nextIndex;

		EntryIterator() {
			nextIndex = advance(0);
		}

		private int advance(int start) {
			int length = arrayData.length();
			for (int i = start; i < length; i++) {
				if (arrayData.get(i) != null) {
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
		public Map.Entry<Integer, T> next() {
			if (nextIndex < 0) {
				throw new NoSuchElementException();
			}

			final int index = nextIndex;
			final T currentElement = arrayData.get(index);
			nextIndex = advance(index + 1);
			return new AbstractMap.SimpleImmutableEntry<>(minIndex + index, currentElement);
		}

		@Override
		public void remove() {
			throw new UnsupportedOperationException("Not supported yet.");
		}
	}
}
