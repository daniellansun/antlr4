/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.IntObjectHashMap;

/**
 * Package-private {@code int → V} map with O(1) empty {@link #clear()}.
 *
 * <p>
 * <strong>API boundary:</strong> Package-private only — used as a private field
 * on {@link ParserATNSimulator} for the retained precedence-filter alt-1 index.
 * Never appears in any {@code public} or {@code protected} signature. Extends
 * HPPC so hot {@code put}/{@code get} stay monomorphic without a wrapper
 * frame; HPPC is not part of the published API.</p>
 *
 * <p>HPPC's stock {@link IntObjectHashMap#clear()} always bulk-fills the table.
 * Retained scratch clears every filter invocation; empty clear is a no-op.</p>
 *
 * @param <VType> value type
 */
final class ClearableIntObjectHashMap<VType> extends IntObjectHashMap<VType> {

	private static final int MAX_SPARSE_TRACK = 64;
	private static final int MIN_TRACK_TABLE_LEN = 64;

	private int[] trackedKeys;
	private int[] touchedSlots;
	private int trackedCount;

	ClearableIntObjectHashMap() {
		super();
	}

	/**
	 * @param expectedElements capacity hint
	 */
	ClearableIntObjectHashMap(int expectedElements) {
		super(expectedElements);
	}

	@SuppressWarnings("unchecked")
	ClearableIntObjectHashMap<VType> copy() {
		ClearableIntObjectHashMap<VType> cloned = (ClearableIntObjectHashMap<VType>) super.clone();
		cloned.touchedSlots = null;
		cloned.trackedCount = -1;
		return cloned;
	}

	@Override
	protected void allocateBuffers(int arraySize) {
		super.allocateBuffers(arraySize);
		trackedKeys = this.keys;
		trackedCount = isEmpty() ? 0 : -1;
		if (arraySize >= MIN_TRACK_TABLE_LEN && touchedSlots == null) {
			touchedSlots = new int[MAX_SPARSE_TRACK];
		}
	}

	@Override
	public VType put(int key, VType value) {
		int idx = indexOf(key);
		if (idx >= 0) {
			return indexReplace(idx, value);
		}
		indexInsert(idx, key, value);
		return null;
	}

	@Override
	public void indexInsert(int index, int key, VType value) {
		int tc = trackedCount;
		int[] slots = touchedSlots;
		if (tc >= 0 && slots != null && trackedKeys == this.keys && key != 0) {
			if (tc < slots.length && assigned != resizeAt) {
				slots[tc] = ~index;
				trackedCount = tc + 1;
			}
			else {
				trackedCount = -1;
			}
		}
		super.indexInsert(index, key, value);
	}

	@Override
	public VType remove(int key) {
		trackedCount = -1;
		return super.remove(key);
	}

	@Override
	public VType indexRemove(int index) {
		trackedCount = -1;
		return super.indexRemove(index);
	}

	/**
	 * Clears all entries. Already-empty maps return without touching backing
	 * arrays. Sparse large tables zero only tracked slots in O(k).
	 */
	@Override
	public void clear() {
		if (isEmpty()) {
			trackedCount = 0;
			return;
		}
		int tc = trackedCount;
		int[] slots = touchedSlots;
		if (tc >= 0 && slots != null && trackedKeys == this.keys
			&& (long) tc * ATNConfigSet.SPARSE_CLEAR_CAPACITY_FACTOR < keys.length) {
			final int[] k = this.keys;
			final Object[] v = this.values;
			for (int i = 0; i < tc; i++) {
				int s = slots[i];
				k[s] = 0;
				v[s] = null;
			}
			if (hasEmptyKey) {
				v[mask + 1] = null;
				hasEmptyKey = false;
			}
			assigned = 0;
			trackedCount = 0;
			return;
		}
		super.clear();
		trackedCount = 0;
	}
}
