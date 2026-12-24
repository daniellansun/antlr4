/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import java.util.AbstractSet;
import java.util.Map;
import java.util.Objects;

/**
 *
 * @author Sam Harwell
 */
public abstract class AbstractEdgeMap<T> implements EdgeMap<T> {

	protected final int minIndex;
	protected final int maxIndex;
	final boolean dfaBacked;

	public AbstractEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, false);
	}

	AbstractEdgeMap(int minIndex, int maxIndex, boolean dfaBacked) {
		// the allowed range (with minIndex and maxIndex inclusive) should be less than 2^32
		assert (long) maxIndex - (long) minIndex + 1L >= 0L;
		this.minIndex = minIndex;
		this.maxIndex = maxIndex;
		this.dfaBacked = dfaBacked;
	}

	@Override
	public abstract AbstractEdgeMap<T> put(int key, T value);

	/**
	 * Package-private entry invoked strictly while holding the owning
	 * {@link DFAState} monitor, allowing mutable edge maps private to that
	 * state to skip redundant nested {@code synchronized (this)} locks.
	 */
	AbstractEdgeMap<T> putUnderOwnerLock(int key, T value) {
		return put(key, value);
	}

	@Override
	public AbstractEdgeMap<T> putAll(EdgeMap<? extends T> m) {
		AbstractEdgeMap<T> result = this;
		for (Map.Entry<Integer, ? extends T> entry : m.entrySet()) {
			result = result.put(entry.getKey(), entry.getValue());
		}

		return result;
	}

	@Override
	public abstract AbstractEdgeMap<T> clear();

	@Override
	public abstract AbstractEdgeMap<T> remove(int key);

	protected abstract class AbstractEntrySet extends AbstractSet<Map.Entry<Integer, T>> {
		@Override
		public boolean contains(Object o) {
			if (!(o instanceof Map.Entry)) {
				return false;
			}

			Map.Entry<?, ?> entry = (Map.Entry<?, ?>)o;
			if (entry.getKey() instanceof Integer) {
				int key = (Integer)entry.getKey();
				Object value = entry.getValue();
				T existing = get(key);
				return Objects.equals(existing, value);
			}

			return false;
		}

		@Override
		public int size() {
			return AbstractEdgeMap.this.size();
		}
	}

}
