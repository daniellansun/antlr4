/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * A map from a key to a list of values, preserving insertion order of keys.
 *
 * @param <K> key type
 * @param <V> value type
 */
public class MultiMap<K, V> extends LinkedHashMap<K, List<V>> {
	private static final long serialVersionUID = -4956746660057462312L;

	/**
	 * Appends {@code value} to the list stored under {@code key}.
	 * Creates that list when {@code key} is absent.
	 *
	 * @param key key to update
	 * @param value value to append
	 */
	public void map(K key, V value) {
		List<V> elementsForKey = get(key);
		if ( elementsForKey==null ) {
			elementsForKey = new ArrayList<>();
			super.put(key, elementsForKey);
		}
		elementsForKey.add(value);
	}

	/**
	 * Returns one pair for every value stored in this map.
	 *
	 * @return pairs in key-iteration order, with values in list order
	 */
	public List<Tuple2<K, V>> getPairs() {
		List<Tuple2<K, V>> pairs = new ArrayList<>();
		for (K key : keySet()) {
			for (V value : get(key)) {
				pairs.add(Tuple.create(key, value));
			}
		}
		return pairs;
	}
}
