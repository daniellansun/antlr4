/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private zero-boxing identity-keyed {@code Object -> int} open-addressed
 * hash map ({@code 32 B} COOPS shallow layout) used by {@link FlatLexerTableBuilder}
 * to number reachable {@link DFAState}s without {@link Integer} boxing or
 * double lookups ({@code 0} denotes absence).
 */
final class IdentityObjectIntMap {

	private static final int MIN_CAPACITY = 16;
	private static final int MAX_CAPACITY = 1 << 30;

	private Object[] keys;
	private int[] values;
	private int mask;
	private int resizeAt;
	private int size;

	IdentityObjectIntMap(int expectedEntries) {
		int cap = tableCapacity(expectedEntries);
		this.keys = new Object[cap];
		this.values = new int[cap];
		this.mask = cap - 1;
		this.resizeAt = cap >>> 1;
	}

	static int tableCapacity(int expectedEntries) {
		if (expectedEntries <= (MIN_CAPACITY >>> 1)) {
			return MIN_CAPACITY;
		}
		if (expectedEntries >= (MAX_CAPACITY >>> 1)) {
			return MAX_CAPACITY;
		}
		int doubled = expectedEntries << 1;
		return 1 << (32 - Integer.numberOfLeadingZeros(doubled - 1));
	}

	private static int mix(int h) {
		h ^= h >>> 16;
		h *= 0x85EBCA6B;
		h ^= h >>> 13;
		return h;
	}

	int size() {
		return size;
	}

	/**
	 * Returns the positive value mapped to {@code key} by reference identity,
	 * or {@code 0} if absent.
	 */
	int get(@NotNull Object key) {
		final Object[] ks = this.keys;
		final int m = this.mask;
		int slot = mix(System.identityHashCode(key)) & m;
		while (true) {
			Object existing = ks[slot];
			if (existing == null) {
				return 0;
			}
			if (existing == key) {
				return values[slot];
			}
			slot = (slot + 1) & m;
		}
	}

	/**
	 * Single-probe identity insert-if-absent. Returns {@code true} iff
	 * {@code key} was absent and inserted with {@code value}; {@code false} if
	 * already present.
	 */
	boolean putIfAbsent(@NotNull Object key, int value) {
		Object[] ks = this.keys;
		int m = this.mask;
		int hash = mix(System.identityHashCode(key));
		int slot = hash & m;
		while (true) {
			Object existing = ks[slot];
			if (existing == null) {
				break;
			}
			if (existing == key) {
				return false;
			}
			slot = (slot + 1) & m;
		}
		if (size >= resizeAt) {
			rehash();
			ks = this.keys;
			m = this.mask;
			slot = hash & m;
			while (ks[slot] != null) {
				slot = (slot + 1) & m;
			}
		}
		ks[slot] = key;
		this.values[slot] = value;
		size++;
		return true;
	}

	private void rehash() {
		Object[] oldKeys = this.keys;
		int[] oldVals = this.values;
		int oldCap = oldKeys.length;
		if (oldCap >= MAX_CAPACITY) {
			if (size >= oldCap - 1) {
				throw new OutOfMemoryError("IdentityObjectIntMap capacity overflow");
			}
			resizeAt = oldCap - 1;
			return;
		}
		int newCap = oldCap << 1;
		int newMask = newCap - 1;
		Object[] newKeys = new Object[newCap];
		int[] newVals = new int[newCap];
		for (int i = 0; i < oldCap; i++) {
			Object k = oldKeys[i];
			if (k != null) {
				int slot = mix(System.identityHashCode(k)) & newMask;
				while (newKeys[slot] != null) {
					slot = (slot + 1) & newMask;
				}
				newKeys[slot] = k;
				newVals[slot] = oldVals[i];
			}
		}
		this.keys = newKeys;
		this.values = newVals;
		this.mask = newMask;
		this.resizeAt = newCap >>> 1;
	}
}
