/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Objects;

/**
 * Package-private pure-Java {@code long -> V} open-addressed hash map extending
 * {@link OpenTableBase} at 0.75 load factor using 64-bit golden-ratio mixing
 * ({@link OpenTableBase#mix64}).
 *
 * <p>Uses {@code values[slot] == null} as the empty-slot sentinel (rejecting
 * {@code null} values via {@link Objects#requireNonNull}), so key {@code 0L}
 * lives directly in the table with zero special-case branches and an exact 40 B
 * COOPS instance size. Exposes package-private backing arrays for
 * zero-allocation scans without cursor wrappers. Never exposed in any
 * {@code public} or {@code protected} API.</p>
 *
 * @param <VType> non-null value type
 */
final class OpenLongObjectMap<VType> extends OpenTableBase {

	private long[] keys;
	private Object[] values;

	OpenLongObjectMap() {
		this(12);
	}

	OpenLongObjectMap(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.keys = new long[cap];
		this.values = new Object[cap];
		initMeta(cap, false);
	}

	int size() {
		return assigned;
	}

	boolean isEmpty() {
		return assigned == 0;
	}

	int capacity() {
		return keys.length;
	}

	long[] keysArray() {
		return keys;
	}

	Object[] valuesArray() {
		return values;
	}

	int indexOf(long key) {
		final long[] k = this.keys;
		final Object[] v = this.values;
		final int m = this.mask;
		int slot = mix64(key) & m;
		while (v[slot] != null) {
			if (k[slot] == key) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
		return ~slot;
	}

	@SuppressWarnings("unchecked")
	VType indexGet(int index) {
		return (VType) values[index];
	}

	@SuppressWarnings("unchecked")
	VType indexReplace(int index, @NotNull VType newValue) {
		Object[] v = this.values;
		VType prev = (VType) v[index];
		v[index] = Objects.requireNonNull(newValue);
		return prev;
	}

	void indexInsert(int index, long key, @NotNull VType value) {
		Objects.requireNonNull(value);
		final int slot = ~index;
		if (assigned >= resizeAt) {
			insertAndRehash(slot, key, value);
			return;
		}
		keys[slot] = key;
		values[slot] = value;
		assigned++;
	}

	private void insertAndRehash(int slot, long key, VType value) {
		insertAndRehash(slot, key, value, MAX_CAPACITY);
	}

	void insertAndRehash(int slot, long key, VType value, int maxCap) {
		final long[] oldKeys = this.keys;
		final Object[] oldValues = this.values;
		final int oldCap = oldKeys.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, maxCap, "OpenLongObjectMap");
		if (newCap == oldCap) {
			oldKeys[slot] = key;
			oldValues[slot] = value;
			assigned++;
			resizeAt = oldCap - 1;
			return;
		}
		final int newMask = newCap - 1;
		final long[] newKeys = new long[newCap];
		final Object[] newValues = new Object[newCap];
		for (int i = 0; i < oldCap; i++) {
			Object existingVal = oldValues[i];
			if (existingVal != null) {
				placeEntry(newKeys, newValues, newMask, oldKeys[i], existingVal);
			}
		}
		placeEntry(newKeys, newValues, newMask, key, value);
		assigned++;
		this.keys = newKeys;
		this.values = newValues;
		initMeta(newCap, false);
	}

	private static void placeEntry(long[] targetKeys, Object[] targetValues, int targetMask, long key, Object value) {
		int ns = mix64(key) & targetMask;
		while (targetValues[ns] != null) {
			ns = (ns + 1) & targetMask;
		}
		targetKeys[ns] = key;
		targetValues[ns] = value;
	}
}
