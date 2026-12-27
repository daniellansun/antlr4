/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.misc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** I need the get-element-i functionality so I'm subclassing
 *  LinkedHashMap.
 */
public class OrderedHashMap<K,V> extends LinkedHashMap<K,V> {
	private static final long serialVersionUID = -4127551298268351889L;

	/** Track the elements as they are added to the set */
	protected List<K> elements = new ArrayList<K>();

	/**
	 * Returns the key inserted at index {@code i}.
	 *
	 * @param i zero-based index
	 * @return the key inserted at index {@code i}
	 */
	public K getKey(int i) { return elements.get(i); }

	/**
	 * Returns the value inserted at index {@code i}.
	 *
	 * @param i zero-based index
	 * @return the value inserted at index {@code i}
	 */
	public V getElement(int i) { return get(elements.get(i)); }

	/**
	 * Stores {@code value} under {@code key} and appends {@code key} when it is new.
	 *
	 * @param key key to look up
	 * @param value value to store
	 * @return the resulting {@code V}
	 */
	@Override
	public V put(K key, V value) {
		int prevSize = size();
		V prev = super.put(key, value);
		if (size() != prevSize) {
			elements.add(key);
		}
		return prev;
	}

	/**
	 * Stores {@code value} under {@code key} when that key is absent, and records a new key.
	 *
	 * @param key key to look up
	 * @param value value to store
	 * @return the resulting {@code V}
	 * @since 4.13.2.25
	 */
	@Override
	public V putIfAbsent(K key, V value) {
		int prevSize = size();
		V prev = super.putIfAbsent(key, value);
		if (size() != prevSize) {
			elements.add(key);
		}
		return prev;
	}

	/**
	 * Inserts every entry of {@code m} in iteration order.
	 *
	 * @param m map whose entries are copied
	 */
	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		for (Map.Entry<? extends K, ? extends V> entry : m.entrySet()) {
			put(entry.getKey(), entry.getValue());
		}
	}

	/**
	 * Removes {@code key} and drops it from the insertion order.
	 *
	 * @param key key to look up
	 * @return the resulting {@code V}
	 */
	@Override
	public V remove(Object key) {
		int prevSize = size();
		V prev = super.remove(key);
		if (size() != prevSize) {
			elements.remove(key);
		}
		return prev;
	}

	/**
	 * Removes every key and forgets the insertion order.
	 */
	@Override
	public void clear() {
		elements.clear();
		super.clear();
	}
}
