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
 *
 * @author Sam Harwell
 */
public final class SingletonEdgeMap<T> extends AbstractEdgeMap<T> {

	private final int key;
	private final T value;
	private final DFAState dfaValue;

	public SingletonEdgeMap(int minIndex, int maxIndex, int key, T value) {
		this(minIndex, maxIndex, key, value, false);
	}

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

	public int getKey() {
		return key;
	}

	public T getValue() {
		return value;
	}

	@Override
	public int size() {
		return value != null ? 1 : 0;
	}

	@Override
	public boolean isEmpty() {
		return value == null;
	}

	@Override
	public boolean containsKey(int key) {
		return key == this.key && value != null;
	}

	@Override
	public T get(int key) {
		if (key == this.key) {
			return value;
		}

		return null;
	}

	DFAState getDfa(int key) {
		return key == this.key ? dfaValue : null;
	}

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

	@Override
	public AbstractEdgeMap<T> remove(int key) {
		if (key == this.key && this.value != null) {
			return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
		}

		return this;
	}

	@Override
	public AbstractEdgeMap<T> clear() {
		if (this.value != null) {
			return new EmptyEdgeMap<>(minIndex, maxIndex, dfaBacked);
		}

		return this;
	}

	@Override
	public Map<Integer, T> toMap() {
		if (isEmpty()) {
			return Collections.emptyMap();
		}

		return Collections.singletonMap(key, value);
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
