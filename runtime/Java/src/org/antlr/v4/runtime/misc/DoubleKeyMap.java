/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Sometimes we need to map a key to a value but key is two pieces of data.
 *  This nested hash table saves creating a single key each time we access
 *  map; avoids mem creation.
 */
public class DoubleKeyMap<Key1, Key2, Value> {
	/**
	 * Outer map from the first key to the map of second keys.
	 */
	Map<Key1, Map<Key2, Value>> data = new LinkedHashMap<>();

	/**
	 * Stores {@code v} under {@code k1} and {@code k2}.
	 *
	 * @param k1 first key
	 * @param k2 second key
	 * @param v value to store
	 * @return the previous value for that pair, or {@code null} when none was stored
	 */
	public Value put(Key1 k1, Key2 k2, Value v) {
		Map<Key2, Value> data2 = data.get(k1);
		Value prev = null;
		if ( data2==null ) {
			data2 = new LinkedHashMap<>();
			data.put(k1, data2);
		}
		else {
			prev = data2.get(k2);
		}
		data2.put(k2, v);
		return prev;
	}

	/**
	 * Returns the value stored under {@code k1} and {@code k2}.
	 *
	 * @param k1 first key
	 * @param k2 second key
	 * @return the stored value, or {@code null} when the pair is absent
	 */
	public Value get(Key1 k1, Key2 k2) {
		Map<Key2, Value> data2 = data.get(k1);
		if ( data2==null ) return null;
		return data2.get(k2);
	}

	/**
	 * Returns the map of second keys stored under {@code k1}.
	 *
	 * @param k1 first key
	 * @return the inner map, or {@code null} when {@code k1} is absent
	 */
	public Map<Key2, Value> get(Key1 k1) { return data.get(k1); }

	/**
	 * Get all values associated with primary key.
	 *
	 * @param k1 first key
	 * @return the values stored under {@code k1}, or {@code null} when {@code k1} is absent
	 */
	public Collection<Value> values(Key1 k1) {
		Map<Key2, Value> data2 = data.get(k1);
		if ( data2==null ) return null;
		return data2.values();
	}

	/**
	 * Get all primary keys.
	 *
	 * @return the first-key set
	 */
	public Set<Key1> keySet() {
		return data.keySet();
	}

	/**
	 * Get all secondary keys associated with a primary key.
	 *
	 * @param k1 first key
	 * @return the second-key set, or {@code null} when {@code k1} is absent
	 */
	public Set<Key2> keySet(Key1 k1) {
		Map<Key2, Value> data2 = data.get(k1);
		if ( data2==null ) return null;
		return data2.keySet();
	}
}
