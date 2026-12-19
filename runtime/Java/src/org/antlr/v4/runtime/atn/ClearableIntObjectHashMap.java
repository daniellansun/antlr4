/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;
import java.util.Objects;

/**
 * Package-private pure-Java {@code int -> V} open-addressed map extending
 * {@link OpenTableBase} at 0.75 load factor with O(1) empty {@link #clear()},
 * O(k) sparse clear, and dense-clear shrinking.
 *
 * <p>Uses {@code values[slot] == null} as the empty-slot sentinel (null values
 * are rejected via {@link Objects#requireNonNull}), allowing key {@code 0} to
 * live directly in the table with zero special-case branches, shrinking the
 * instance to 40 B, keeping {@link #indexReplace} within HotSpot's 35-byte
 * {@code MaxInlineSize}, and halving dense {@link #clear()} work.</p>
 *
 * <p>Eliminates HPPC global atomic {@code iterationSeed} contention on parallel
 * precedence-filtering paths while keeping hot {@code get}/{@code put}
 * monomorphic. Never exposed in any {@code public} or {@code protected} API.</p>
 *
 * @param <VType> non-null value type
 */
final class ClearableIntObjectHashMap<VType> extends OpenTableBase {

	private int[] keys;
	private Object[] values;

	ClearableIntObjectHashMap() {
		this(MIN_CAPACITY);
	}

	ClearableIntObjectHashMap(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.keys = new int[cap];
		this.values = new Object[cap];
		initMeta(cap, false);
	}

	private ClearableIntObjectHashMap(ClearableIntObjectHashMap<VType> src) {
		this.keys = src.keys.clone();
		this.values = src.values.clone();
		this.mask = src.mask;
		this.resizeAt = src.resizeAt;
		this.assigned = src.assigned;
		this.usedSlots = null;
		this.usedCount = -1;
	}

	ClearableIntObjectHashMap<VType> copy() {
		return new ClearableIntObjectHashMap<>(this);
	}

	int capacity() {
		return keys.length;
	}

	int size() {
		return assigned;
	}

	boolean isEmpty() {
		return assigned == 0;
	}

	int indexOf(int key) {
		final int[] k = this.keys;
		final Object[] v = this.values;
		final int m = this.mask;
		int slot = mix32(key) & m;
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

	void indexInsert(int index, int key, @NotNull VType value) {
		Objects.requireNonNull(value);
		final int slot = ~index;
		if (assigned >= resizeAt) {
			disableTracking();
			insertAndRehash(slot, key, value);
			return;
		}
		keys[slot] = key;
		values[slot] = value;
		assigned++;
		recordUsedSlot(slot);
	}

	VType get(int key) {
		int idx = indexOf(key);
		return idx >= 0 ? indexGet(idx) : null;
	}

	boolean containsKey(int key) {
		return indexOf(key) >= 0;
	}

	VType put(int key, @NotNull VType value) {
		int idx = indexOf(key);
		if (idx >= 0) {
			return indexReplace(idx, value);
		}
		indexInsert(idx, key, value);
		return null;
	}

	VType remove(int key) {
		int idx = indexOf(key);
		return idx >= 0 ? indexRemove(idx) : null;
	}

	@SuppressWarnings("unchecked")
	VType indexRemove(int index) {
		disableTracking();
		final int[] k = this.keys;
		final Object[] v = this.values;
		final int m = this.mask;
		VType prev = (VType) v[index];
		int gap = index;
		int slot = index;
		while (true) {
			slot = (slot + 1) & m;
			Object nextVal = v[slot];
			if (nextVal == null) {
				break;
			}
			int nextKey = k[slot];
			int ideal = mix32(nextKey) & m;
			if (((slot - ideal) & m) >= ((slot - gap) & m)) {
				k[gap] = nextKey;
				v[gap] = nextVal;
				gap = slot;
			}
		}
		v[gap] = null;
		assigned--;
		return prev;
	}

	private void insertAndRehash(int slot, int key, VType value) {
		final int[] oldKeys = this.keys;
		final Object[] oldValues = this.values;
		final int oldCap = oldKeys.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "ClearableIntObjectHashMap");
		if (newCap == oldCap) {
			oldKeys[slot] = key;
			oldValues[slot] = value;
			assigned++;
			resizeAt = oldCap - 1;
			return;
		}
		final int newMask = newCap - 1;
		final int[] newKeys = new int[newCap];
		final Object[] newValues = new Object[newCap];
		for (int i = 0; i < oldCap; i++) {
			Object existingVal = oldValues[i];
			if (existingVal != null) {
				int existingKey = oldKeys[i];
				int ns = mix32(existingKey) & newMask;
				while (newValues[ns] != null) {
					ns = (ns + 1) & newMask;
				}
				newKeys[ns] = existingKey;
				newValues[ns] = existingVal;
			}
		}
		int ns = mix32(key) & newMask;
		while (newValues[ns] != null) {
			ns = (ns + 1) & newMask;
		}
		newKeys[ns] = key;
		newValues[ns] = value;
		assigned++;
		this.keys = newKeys;
		this.values = newValues;
		initMeta(newCap, false);
	}

	void clear() {
		if (assigned == 0) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		final Object[] v = this.values;
		final int cap = v.length;
		if (canSparseClear(cap)) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				v[slots[i]] = null;
			}
			assigned = 0;
			usedCount = 0;
			return;
		}
		if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
			this.keys = new int[MIN_CAPACITY];
			this.values = new Object[MIN_CAPACITY];
			this.usedSlots = null;
			initMeta(MIN_CAPACITY, false);
			assigned = 0;
			return;
		}
		Arrays.fill(v, null);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}
}
