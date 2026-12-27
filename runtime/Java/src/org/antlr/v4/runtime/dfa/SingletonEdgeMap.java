/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * {@link AbstractEdgeMap} that stores at most one key and value.
 *
 * <p>A constructor key outside {@code [minIndex, maxIndex]} yields an empty
 * map: the stored key becomes {@code 0} and the value becomes {@code null}.
 * {@link #put(int, Object)} of a second distinct non-null value returns the
 * map produced by {@link HashEdgeMap#ofTwo(int, int, int, Object, int, Object, boolean)}.
 * A null value does not occupy an entry. Identity of a stored value is
 * reference equality, not {@link Object#equals(Object)}.</p>
 *
 * @param <T> the edge value type
 * @author Sam Harwell
 */
public final class SingletonEdgeMap<T> extends AbstractEdgeMap<T> {

	private final int key;
	private final T value;
	private final DFAState dfaValue;

	/**
	 * Creates a one-entry map that is not DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param key candidate edge key; an out-of-range key produces an empty map
	 * @param value value for {@code key}, or {@code null} for an empty map
	 */
	public SingletonEdgeMap(int minIndex, int maxIndex, int key, T value) {
		this(minIndex, maxIndex, key, value, false);
	}

	/**
	 * Creates a one-entry map.
	 *
	 * <p>When {@code dfaBacked} is {@code true} and {@code value} is non-null
	 * and not a {@link DFAState}, throws {@link ClassCastException} before
	 * the range check. An out-of-range {@code key} is replaced with an empty
	 * map ({@code key} {@code 0} and a null value). A {@link DFAState} value
	 * is also retained for {@link #getDfa(int)} when the map is not
	 * DFA-backed.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param key candidate edge key
	 * @param value value for {@code key}, or {@code null}
	 * @param dfaBacked {@code true} to require a {@link DFAState} value
	 * @throws ClassCastException if {@code dfaBacked} is {@code true} and
	 * {@code value} is non-null and not a {@link DFAState}
	 */
	SingletonEdgeMap(int minIndex, int maxIndex, int key, T value, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
		if (dfaBacked && value != null && !(value instanceof DFAState)) {
			throw new ClassCastException(value.getClass().getName() + " cannot be cast to " + DFAState.class.getName());
		}
		if (key >= minIndex && key <= maxIndex) {
			this.key = key;
			this.value = value;
			this.dfaValue = value instanceof DFAState ? (DFAState) value : null;
		} else {
			this.key = 0;
			this.value = null;
			this.dfaValue = null;
		}
	}

	/**
	 * Returns the stored key.
	 *
	 * <p>The result is {@code 0} when the constructor key was outside the
	 * index range, even if {@code 0} was not the argument. An in-range key
	 * is returned even when {@link #getValue()} is {@code null}.</p>
	 *
	 * @return the stored key
	 */
	public int getKey() {
		return key;
	}

	/**
	 * Returns the single value, or {@code null} when this map is empty.
	 *
	 * @return the stored value, or {@code null}
	 */
	public T getValue() {
		return value;
	}

	/**
	 * Returns {@code 1} when {@link #getValue()} is non-null, otherwise
	 * {@code 0}.
	 *
	 * @return the number of occupied entries
	 */
	@Override
	public int size() {
		return value != null ? 1 : 0;
	}

	/**
	 * Returns {@code true} when {@link #getValue()} is {@code null}.
	 *
	 * @return {@code true} when this map stores no value
	 */
	@Override
	public boolean isEmpty() {
		return value == null;
	}

	/**
	 * Returns {@code true} when {@code key} is the stored key and the value
	 * is non-null.
	 *
	 * @param key edge key to test
	 * @return {@code true} when that entry is occupied
	 */
	@Override
	public boolean containsKey(int key) {
		return key == this.key && value != null;
	}

	/**
	 * Returns the stored value when {@code key} equals the stored key.
	 *
	 * <p>Any other key returns {@code null}. The index range is not consulted
	 * again; an empty map created from an out-of-range constructor key has
	 * stored key {@code 0} and a null value, so every lookup misses.</p>
	 *
	 * @param key edge key to read
	 * @return the stored value, or {@code null}
	 */
	@Override
	public T get(int key) {
		if (key == this.key) {
			return value;
		}

		return null;
	}

	/**
	 * Returns the stored {@link DFAState} when {@code key} equals the stored
	 * key and the value is a {@link DFAState}; otherwise {@code null}.
	 *
	 * @param key edge key to read
	 * @return the DFA target, or {@code null}
	 */
	DFAState getDfa(int key) {
		return key == this.key ? dfaValue : null;
	}

	/**
	 * Returns this map, a replacement singleton, or a two-entry map.
	 *
	 * <p>An out-of-range {@code key} returns {@code this}. The same stored
	 * key and the same value reference also return {@code this}, including an
	 * empty map asked to store {@code null} at its stored key. A different
	 * reference at that key, or another in-range key while the stored value
	 * is null, returns a new {@code SingletonEdgeMap}. A different in-range
	 * key with a non-null {@code value}, while this map already holds a
	 * value, returns {@link HashEdgeMap#ofTwo(int, int, int, Object, int, Object, boolean)}.
	 * A null {@code value} for a different key, while this map holds a
	 * value, returns {@code this}.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return the map that holds the updated edges
	 */
	@Override
	public AbstractEdgeMap<T> put(int key, T value) {
		if (key < minIndex || key > maxIndex) {
			return this;
		}

		if (key == this.key && value == this.value) {
			return this;
		}
		if (key == this.key || this.value == null) {
			return new SingletonEdgeMap<>(minIndex, maxIndex, key, value, dfaBacked);
		} else if (value != null) {
			return HashEdgeMap.ofTwo(minIndex, maxIndex, this.key, this.value, key, value, dfaBacked);
		} else {
			return this;
		}
	}

	/**
	 * Returns a new {@link EmptyEdgeMap} when {@code key} is the stored key
	 * and the value is non-null.
	 *
	 * <p>The empty map keeps this map's bounds and {@link #dfaBacked} mode.
	 * Every other key returns {@code this}. This is not the same as
	 * {@link #put(int, Object)} of {@code null}, which leaves a singleton
	 * whose value is null.</p>
	 *
	 * @param key edge key to drop
	 * @return an empty map, or {@code this} when {@code key} was not occupied
	 */
	@Override
	public AbstractEdgeMap<T> remove(int key) {
		if (key == this.key && this.value != null) {
			return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
		}

		return this;
	}

	/**
	 * Returns a new {@link EmptyEdgeMap} when the value is non-null;
	 * otherwise {@code this}.
	 *
	 * <p>The empty map keeps this map's bounds and {@link #dfaBacked}
	 * mode.</p>
	 *
	 * @return an empty map
	 */
	@Override
	public AbstractEdgeMap<T> clear() {
		if (this.value != null) {
			return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
		}

		return this;
	}

	/**
	 * Returns {@link Collections#emptyMap()} when {@link #isEmpty()} is
	 * {@code true}; otherwise a singleton map of the stored key and value.
	 *
	 * @return the sole entry, or an empty map
	 */
	@Override
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		return Collections.singletonMap(key, value);
	}

	/**
	 * Returns a set containing the single occupied entry, or an empty set
	 * when {@link #isEmpty()} is {@code true}.
	 *
	 * <p>The iterator's {@code remove} operation throws
	 * {@link UnsupportedOperationException}.</p>
	 *
	 * @return the entries in this map
	 */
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
		private int current;

		@Override
		public boolean hasNext() {
			return current < size();
		}

		@Override
		public Map.Entry<Integer, T> next() {
			if (current >= size()) {
				throw new NoSuchElementException();
			}

			current++;
			return new AbstractMap.SimpleImmutableEntry<>(key, value);
		}

		@Override
		public void remove() {
			throw new UnsupportedOperationException("Not supported yet.");
		}
	}
}
