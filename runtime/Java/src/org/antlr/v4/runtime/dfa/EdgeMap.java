/* Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Integer-keyed map of DFA edge values.
 *
 * <p>A {@code null} value is not an entry on {@link ArrayEdgeMap},
 * {@link SingletonEdgeMap}, and {@link EmptyEdgeMap}. {@link #containsKey(int)}
 * is {@code true} only when {@link #get(int)} returns non-null.
 * {@link HashEdgeMap#ofDirectSingle} and {@link HashEdgeMap#ofTwo} can count
 * a null value in {@link #size()}, and {@code ofTwo} can store an
 * out-of-range key that {@link HashEdgeMap#get(int)} and
 * {@link HashEdgeMap#remove(int)} then see. Other implementations return
 * {@code null} from {@link #get(int)} outside the construction range and
 * leave the map unchanged for such a key.</p>
 *
 * <p>An update returns the map that holds the resulting edges. That object
 * may be {@code this} or a different implementation, so callers must keep
 * the returned reference.</p>
 *
 * @param <T> the edge value type
 * @author Sam Harwell
 */
public interface EdgeMap<T> {

	/**
	 * Returns the number of keys associated with a non-null value.
	 *
	 * @return the number of occupied entries
	 */
	int size();

	/**
	 * Returns whether this map holds no non-null values.
	 *
	 * @return {@code true} when {@link #size()} is {@code 0}
	 */
	boolean isEmpty();

	/**
	 * Returns whether {@code key} is associated with a non-null value.
	 *
	 * @param key edge key to test
	 * @return {@code true} when {@link #get(int)} of {@code key} is non-null
	 */
	boolean containsKey(int key);

	/**
	 * Returns the value stored for {@code key}.
	 *
	 * @param key edge key to read
	 * @return the stored value, or {@code null} when {@code key} is absent or
	 * outside this map's index range
	 */
	@Nullable
	T get(int key);

	/**
	 * Associates {@code key} with {@code value}. A null value drops
	 * {@code key} instead of storing an entry.
	 *
	 * <p>A key outside this map's index range leaves the map unchanged.
	 * Otherwise the returned map contains the updated mapping and may be
	 * {@code this} or another implementation.</p>
	 *
	 * @param key edge key to write
	 * @param value value to store, or {@code null} to drop {@code key}
	 * @return the map that holds the updated edges; never {@code null}
	 */
	@NotNull
	EdgeMap<T> put(int key, @Nullable T value);

	/**
	 * Returns a map that does not contain {@code key}.
	 *
	 * <p>Returns {@code this} when {@code key} is already absent or outside
	 * the index range. When the key was present, the result may be
	 * {@code this} with the entry cleared, or a different implementation.</p>
	 *
	 * @param key edge key to drop
	 * @return the map that holds the remaining edges; never {@code null}
	 */
	@NotNull
	EdgeMap<T> remove(int key);

	/**
	 * Adds the non-null entries of {@code m} to this map.
	 *
	 * @param m source map whose entries are written; not {@code null}
	 * @return the map that holds the combined edges; never {@code null}
	 */
	@NotNull
	EdgeMap<T> putAll(@NotNull EdgeMap<? extends T> m);

	/**
	 * Returns an empty map with this map's index range.
	 *
	 * <p>The result may be {@code this} or a new empty map. Callers must use
	 * the returned reference.</p>
	 *
	 * @return an empty map; never {@code null}
	 */
	@NotNull
	EdgeMap<T> clear();

	/**
	 * Returns the non-null entries as a {@link Map}.
	 *
	 * @return the entries, or an empty map when this map is empty; never
	 * {@code null}
	 */
	@NotNull
	Map<Integer, T> toMap();

	/**
	 * Returns the non-null entries as key and value pairs.
	 *
	 * <p>The set may be a live view or a snapshot of {@link #toMap()}; see
	 * the concrete class.</p>
	 *
	 * @return the entries; never {@code null}
	 */
	@NotNull
	Set<Map.Entry<Integer, T>> entrySet();

}
