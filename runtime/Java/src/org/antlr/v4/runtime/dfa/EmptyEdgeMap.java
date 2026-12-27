/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * {@link AbstractEdgeMap} that contains no entries.
 *
 * <p>{@link #put(int, Object)} of a non-null in-range value returns a
 * {@link SingletonEdgeMap} with the same bounds and {@link #dfaBacked} mode.
 * A null value, an out-of-range key, {@link #remove(int)}, and
 * {@link #clear()} all return {@code this}.</p>
 *
 * @param <T> the edge value type
 * @author Sam Harwell
 */
public final class EmptyEdgeMap<T> extends AbstractEdgeMap<T> {

	/**
	 * Creates an empty map for keys in {@code [minIndex, maxIndex]} that is
	 * not DFA-backed.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 */
	public EmptyEdgeMap(int minIndex, int maxIndex) {
		this(minIndex, maxIndex, false);
	}

	/**
	 * Creates an empty map for keys in {@code [minIndex, maxIndex]}.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @param dfaBacked {@code true} when a later non-empty map should keep
	 * DFA-state edges
	 */
	EmptyEdgeMap(int minIndex, int maxIndex, boolean dfaBacked) {
		super(minIndex, maxIndex, dfaBacked);
	}

	/**
	 * Returns an empty DFA-backed map for keys in
	 * {@code [minIndex, maxIndex]}.
	 *
	 * @param minIndex inclusive minimum key
	 * @param maxIndex inclusive maximum key
	 * @return an empty map whose {@link #dfaBacked} flag is {@code true}
	 */
	static EmptyEdgeMap<DFAState> forDfa(int minIndex, int maxIndex) {
		return new EmptyEdgeMap<>(minIndex, maxIndex, true);
	}

	/**
	 * Returns this map when it is already DFA-backed; otherwise a new
	 * DFA-backed empty map with the same bounds.
	 *
	 * @return a DFA-backed empty map
	 */
	@SuppressWarnings("unchecked")
	EmptyEdgeMap<DFAState> asDfaBacked() {
		return dfaBacked ? (EmptyEdgeMap<DFAState>) this : forDfa(minIndex, maxIndex);
	}

	/**
	 * Returns a {@link SingletonEdgeMap} for a non-null in-range
	 * {@code value}, and {@code this} otherwise.
	 *
	 * <p>The singleton keeps this map's index bounds and {@link #dfaBacked}
	 * mode. This map is not modified.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to leave this map empty
	 * @return {@code this}, or a one-entry map when {@code value} is stored
	 */
	@Override
	public AbstractEdgeMap<T> put(int key, T value) {
		if (value == null || key < minIndex || key > maxIndex) {
			// remains empty
			return this;
		}

		return new SingletonEdgeMap<>(minIndex, maxIndex, key, value, dfaBacked);
	}

	/**
	 * Returns {@code this}, which is already empty.
	 *
	 * @return this map
	 */
	@Override
	public AbstractEdgeMap<T> clear() {
		return this;
	}

	/**
	 * Returns {@code this}. An empty map has no entry to remove.
	 *
	 * @param key edge key to drop; ignored
	 * @return this map
	 */
	@Override
	public AbstractEdgeMap<T> remove(int key) {
		return this;
	}

	/**
	 * Returns {@code 0}. This map never contains an entry.
	 *
	 * @return {@code 0}
	 */
	@Override
	public int size() {
		return 0;
	}

	/**
	 * Returns {@code true}. This map has no entries.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEmpty() {
		return true;
	}

	/**
	 * Returns {@code false}. No key is present.
	 *
	 * @param key edge key to test; ignored
	 * @return {@code false}
	 */
	@Override
	public boolean containsKey(int key) {
		return false;
	}

	/**
	 * Returns {@code null}. This map stores no values.
	 *
	 * @param key edge key to read; ignored
	 * @return {@code null}
	 */
	@Override
	public T get(int key) {
		return null;
	}

	/**
	 * Returns {@link Collections#emptyMap()}.
	 *
	 * @return an empty map
	 */
	@Override
	public Map<Integer, T> toMap() {
		return Collections.emptyMap();
	}

	/**
	 * Returns the entry set of {@link Collections#emptyMap()}.
	 *
	 * @return an empty entry set
	 */
	@Override
	public Set<Map.Entry<Integer, T>> entrySet() {
		return Collections.<Integer, T>emptyMap().entrySet();
	}
}
