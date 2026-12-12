/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import java.util.Arrays;

/**
 * Package-private pure-Java {@code int -> V} open-addressed map extending
 * {@link OpenTableBase} at 0.75 load factor with O(1) empty {@link #clear()},
 * O(k) sparse clear, and dense-clear shrinking.
 *
 * <p>Eliminates HPPC global atomic {@code iterationSeed} contention on parallel
 * precedence-filtering paths while keeping hot {@code get}/{@code put}
 * monomorphic. Never exposed in any {@code public} or {@code protected} API.</p>
 *
 * @param <VType> value type
 */
final class ClearableIntObjectHashMap<VType> extends OpenTableBase {

	private int[] keys;
	private Object[] values;
	private boolean hasEmptyKey;
	private Object emptyValue;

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
		this.hasEmptyKey = src.hasEmptyKey;
		this.emptyValue = src.emptyValue;
		this.usedSlots = null;
		this.usedCount = -1;
	}

	ClearableIntObjectHashMap<VType> copy() {
		return new ClearableIntObjectHashMap<>(this);
	}

	int size() {
		return assigned + (hasEmptyKey ? 1 : 0);
	}

	boolean isEmpty() {
		return assigned == 0 && !hasEmptyKey;
	}

	int indexOf(int key) {
		final int[] k = this.keys;
		if (key == 0) {
			return hasEmptyKey ? k.length : ~k.length;
		}
		final int m = this.mask;
		int slot = mix32(key) & m;
		int existing;
		while ((existing = k[slot]) != 0) {
			if (existing == key) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
		return ~slot;
	}

	@SuppressWarnings("unchecked")
	VType indexGet(int index) {
		return (VType) (index == keys.length ? emptyValue : values[index]);
	}

	@SuppressWarnings("unchecked")
	VType indexReplace(int index, VType newValue) {
		if (index == keys.length) {
			VType prev = (VType) emptyValue;
			emptyValue = newValue;
			return prev;
		}
		VType prev = (VType) values[index];
		values[index] = newValue;
		return prev;
	}

	void indexInsert(int index, int key, VType value) {
		final int slot = ~index;
		if (key == 0) {
			hasEmptyKey = true;
			emptyValue = value;
			return;
		}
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

	@SuppressWarnings("unchecked")
	VType get(int key) {
		int idx = indexOf(key);
		return idx >= 0 ? indexGet(idx) : null;
	}

	boolean containsKey(int key) {
		return indexOf(key) >= 0;
	}

	VType put(int key, VType value) {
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
		final int[] k = this.keys;
		if (index == k.length) {
			VType prev = (VType) emptyValue;
			hasEmptyKey = false;
			emptyValue = null;
			return prev;
		}
		disableTracking();
		final Object[] v = this.values;
		final int m = this.mask;
		VType prev = (VType) v[index];
		int gap = index;
		int slot = index;
		while (true) {
			slot = (slot + 1) & m;
			int nextKey = k[slot];
			if (nextKey == 0) {
				break;
			}
			int ideal = mix32(nextKey) & m;
			if (((slot - ideal) & m) >= ((slot - gap) & m)) {
				k[gap] = nextKey;
				v[gap] = v[slot];
				gap = slot;
			}
		}
		k[gap] = 0;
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
			return;
		}
		final int newMask = newCap - 1;
		final int[] newKeys = new int[newCap];
		final Object[] newValues = new Object[newCap];
		for (int i = 0; i < oldCap; i++) {
			int existing = oldKeys[i];
			if (existing != 0) {
				int ns = mix32(existing) & newMask;
				while (newKeys[ns] != 0) {
					ns = (ns + 1) & newMask;
				}
				newKeys[ns] = existing;
				newValues[ns] = oldValues[i];
			}
		}
		int ns = mix32(key) & newMask;
		while (newKeys[ns] != 0) {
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
		if (assigned == 0 && !hasEmptyKey) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		hasEmptyKey = false;
		emptyValue = null;
		final int[] k = this.keys;
		final Object[] v = this.values;
		final int cap = k.length;
		if (canSparseClear(cap)) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				int s = slots[i];
				k[s] = 0;
				v[s] = null;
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
		Arrays.fill(k, 0);
		Arrays.fill(v, null);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}
}
