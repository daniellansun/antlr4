/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Package-private pure-Java one-shot {@code long} open-addressed hash set at
 * 0.75 load factor using {@link OpenTableBase} static helpers
 * ({@link OpenTableBase#mix64}, {@link OpenTableBase#capacityFor},
 * {@link OpenTableBase#growCapacityOrThrow}).
 *
 * <p>Detached from {@link OpenTableBase} because this table is never cleared
 * and needs no sparse {@code usedSlots} tracking, achieving an exact
 * {@code 32 B} COOPS / {@code 40 B} non-COOPS / {@code 32 B} JDK 25 COH
 * footprint. Stores key {@code 0L} via a dedicated {@code hasZero} flag so
 * {@code 0L} serves as the empty-slot sentinel in {@code keys[]}. Never
 * exposed in any {@code public} or {@code protected} API.</p>
 */
final class OpenLongHashSet {

	private long[] keys;
	int assigned;
	int mask;
	int resizeAt;
	private boolean hasZero;

	OpenLongHashSet() {
		this(12);
	}

	OpenLongHashSet(int expectedElements) {
		int cap = OpenTableBase.capacityFor(expectedElements, false, OpenTableBase.MAX_CAPACITY);
		this.keys = new long[cap];
		this.mask = cap - 1;
		this.resizeAt = OpenTableBase.resizeThreshold(cap, false);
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
		int slot = OpenTableBase.mix64(key) & m;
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
		int slot = OpenTableBase.mix64(key) & m;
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
		insertAndRehash(slot, key, OpenTableBase.MAX_CAPACITY);
	}

	void insertAndRehash(int slot, long key, int maxCap) {
		final long[] oldKeys = this.keys;
		final int oldCap = oldKeys.length;
		final int newCap = OpenTableBase.growCapacityOrThrow(oldCap, assigned, maxCap, "OpenLongHashSet");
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
		this.mask = newMask;
		this.resizeAt = OpenTableBase.resizeThreshold(newCap, false);
	}

	private static void placeNonZeroKey(long[] target, int targetMask, long key) {
		int ns = OpenTableBase.mix64(key) & targetMask;
		while (target[ns] != 0L) {
			ns = (ns + 1) & targetMask;
		}
		target[ns] = key;
	}
}
