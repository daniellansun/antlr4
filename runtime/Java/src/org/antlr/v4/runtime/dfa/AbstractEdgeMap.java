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
 * {@link EdgeMap} that stores an inclusive key range and whether values are
 * {@link DFAState} targets.
 *
 * <p>Subclasses implement {@link #put(int, Object)}, {@link #remove(int)},
 * and {@link #clear()}. {@link #putAll(EdgeMap)} writes each source entry
 * through {@link #put(int, Object)} unless a subclass replaces that
 * behavior.</p>
 *
 * @param <T> the edge value type
 * @author Sam Harwell
 */
public abstract class AbstractEdgeMap<T> implements EdgeMap<T> {

	/**
	 * Inclusive lower bound of keys this map accepts.
	 */
	protected final int minIndex;

	/**
	 * Inclusive upper bound of keys this map accepts.
	 */
	protected final int maxIndex;

	/**
	 * When {@code true}, values are {@link DFAState} targets and a concrete
	 * map may store them in a {@code DFAState[]} array.
	 */
	final boolean dfaBacked;

	/**
	 * Creates a map for keys in {@code [minIndex, maxIndex]} that is not
	 * DFA-backed.
	 *
	 * <p>Delegates to {@link #AbstractEdgeMap(int, int, boolean)} with
	 * {@code dfaBacked} {@code false}, which asserts that the inclusive span
	 * is non-negative.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 */
	public AbstractEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, false);
	}

	/**
	 * Creates a map for keys in {@code [minIndex, maxIndex]}.
	 *
	 * <p>Asserts that the inclusive span is non-negative in 64-bit
	 * arithmetic, that is {@code maxIndex >= minIndex - 1}. The assertion
	 * does not reject a span of {@code 2^32}.</p>
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param dfaBacked {@code true} when values are {@link DFAState} targets
	 */
	AbstractEdgeMap(int minIndex, int maxIndex, boolean dfaBacked) {
		// the allowed range (with minIndex and maxIndex inclusive) should be less than 2^32
		assert (long) maxIndex - (long) minIndex + 1L >= 0L;
		this.minIndex = minIndex;
		this.maxIndex = maxIndex;
		this.dfaBacked = dfaBacked;
	}

	/**
	 * Stores {@code value} at {@code key}, or drops {@code key} when
	 * {@code value} is {@code null}.
	 *
	 * <p>Returns {@code this} when {@code key} is outside
	 * {@code [}{@link #minIndex}{@code , }{@link #maxIndex}{@code ]}.
	 * Otherwise returns the {@link AbstractEdgeMap} that holds the updated
	 * edges. Subclasses decide whether that object is {@code this} or a
	 * different implementation.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return the map that holds the updated edges
	 */
	@Override
	public abstract AbstractEdgeMap<T> put(int key, T value);

	/**
	 * Package-private entry invoked strictly while holding the owning
	 * {@link DFAState} monitor, allowing mutable edge maps private to that
	 * state to skip redundant nested {@code synchronized (this)} locks.
	 *
	 * <p>This implementation calls {@link #put(int, Object)}.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return the map that holds the updated edges
	 * @since 4.13.2.25
	 */
	AbstractEdgeMap<T> putUnderOwnerLock(int key, T value) {
		return put(key, value);
	}

	/**
	 * Puts each entry of {@code m}, in entry-set order, through
	 * {@link #put(int, Object)}, keeping the map returned by each call.
	 *
	 * @param m source map; not {@code null}
	 * @return the map that holds the combined edges
	 */
	@Override
	public AbstractEdgeMap<T> putAll(EdgeMap<? extends T> m) {
		AbstractEdgeMap<T> result = this;
		for (Map.Entry<Integer, ? extends T> entry : m.entrySet()) {
			result = result.put(entry.getKey(), entry.getValue());
		}

		return result;
	}

	/**
	 * Returns an empty map with the same index bounds and
	 * {@link #dfaBacked} mode.
	 *
	 * @return an empty map, which may be {@code this}
	 */
	@Override
	public abstract AbstractEdgeMap<T> clear();

	/**
	 * Returns a map that does not contain {@code key}, preserving the index
	 * bounds and {@link #dfaBacked} mode.
	 *
	 * @param key edge key to drop
	 * @return the remaining edges; {@code this} when {@code key} is already
	 * absent
	 */
	@Override
	public abstract AbstractEdgeMap<T> remove(int key);

	/**
	 * Shared {@link #entrySet()} base.
	 *
	 * <p>{@code contains} and {@code size} read the enclosing map. Subclasses
	 * supply the iterator.</p>
	 */
	protected abstract class AbstractEntrySet extends AbstractSet<Map.Entry<Integer, T>> {
		/**
		 * Returns whether {@code o} is an entry with an {@link Integer} key
		 * whose value equals the enclosing map's {@code get} for that key.
		 *
		 * <p>Comparison uses {@link Objects#equals(Object, Object)}. An entry
		 * whose value is {@code null} therefore matches a key that is
		 * absent. Any other object, including an entry whose key is not an
		 * {@link Integer}, returns {@code false}.</p>
		 *
		 * @param o candidate entry
		 * @return {@code true} when {@code o} matches the value stored for
		 * its key
		 */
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

		/**
		 * Returns the enclosing map's {@link AbstractEdgeMap#size()}.
		 *
		 * @return {@link AbstractEdgeMap#size()} of the enclosing map
		 */
		@Override
		public int size() {
			return AbstractEdgeMap.this.size();
		}
	}

}
