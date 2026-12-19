/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Package-private pure-Java {@code long} open-addressed hash set extending
 * {@link OpenTableBase} at 0.75 load factor using 64-bit golden-ratio mixing
 * ({@link OpenTableBase#mix64}).
 *
 * <p>Stores key {@code 0L} via a dedicated {@code hasZero} flag (fitting at
 * {@code +0 B} inside a 40 B COOPS instance), allowing arbitrary 64-bit keys
 * while using {@code 0L} as the empty-slot sentinel in {@code keys[]}. Never
 * exposed in any {@code public} or {@code protected} API.</p>
 */
final class OpenLongHashSet extends OpenTableBase {

	private long[] keys;
	private boolean hasZero;

	OpenLongHashSet() {
		this(12);
	}

	OpenLongHashSet(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.keys = new long[cap];
		initMeta(cap, false);
	}

	int size() {
		return assigned + (hasZero ? 1 : 0);
	}

	boolean isEmpty() {
		return assigned == 0 && !hasZero;
	}

	int capacity() {
		return keys.length;
	}

	boolean contains(long key) {
		if (key == 0L) {
			return hasZero;
		}
		final long[] k = this.keys;
		final int m = this.mask;
		int slot = mix64(key) & m;
		while (true) {
			long existing = k[slot];
			if (existing == 0L) {
				return false;
			}
			if (existing == key) {
				return true;
			}
			slot = (slot + 1) & m;
		}
	}

	boolean add(long key) {
		if (key == 0L) {
			if (hasZero) {
				return false;
			}
			hasZero = true;
			return true;
		}
		final long[] k = this.keys;
		final int m = this.mask;
		int slot = mix64(key) & m;
		while (true) {
			long existing = k[slot];
			if (existing == 0L) {
				break;
			}
			if (existing == key) {
				return false;
			}
			slot = (slot + 1) & m;
		}
		if (assigned >= resizeAt) {
			insertAndRehash(slot, key);
			return true;
		}
		k[slot] = key;
		assigned++;
		return true;
	}

	private void insertAndRehash(int slot, long key) {
		insertAndRehash(slot, key, MAX_CAPACITY);
	}

	void insertAndRehash(int slot, long key, int maxCap) {
		final long[] oldKeys = this.keys;
		final int oldCap = oldKeys.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, maxCap, "OpenLongHashSet");
		if (newCap == oldCap) {
			oldKeys[slot] = key;
			assigned++;
			resizeAt = oldCap - 1;
			return;
		}
		final int newMask = newCap - 1;
		final long[] newKeys = new long[newCap];
		for (int i = 0; i < oldCap; i++) {
			long existing = oldKeys[i];
			if (existing != 0L) {
				placeNonZeroKey(newKeys, newMask, existing);
			}
		}
		placeNonZeroKey(newKeys, newMask, key);
		assigned++;
		this.keys = newKeys;
		initMeta(newCap, false);
	}

	private static void placeNonZeroKey(long[] target, int targetMask, long key) {
		int ns = mix64(key) & targetMask;
		while (target[ns] != 0L) {
			ns = (ns + 1) & targetMask;
		}
		target[ns] = key;
	}
}
