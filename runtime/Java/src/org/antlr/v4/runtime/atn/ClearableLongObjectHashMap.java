/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import com.carrotsearch.hppc.LongObjectHashMap;

/**
 * Package-private {@code long → V} open-addressed map with O(1) empty
 * {@link #clear()}, used as the ATN config merge index.
 *
 * <p>
 * <strong>API boundary:</strong> This type is package-private and never appears
 * in any {@code public} or {@code protected} signature. External callers only
 * touch {@link ATNConfigSet}'s JDK {@link java.util.Set} surface. Extending
 * HPPC here is intentional: the merge index is on the prediction hot path
 * ({@code indexOf}/{@code indexGet}/{@code indexInsert}), so monomorphic
 * inheritance avoids an extra wrapper frame while HPPC remains a non-exported
 * implementation detail.</p>
 *
 * <p>
 * HPPC's default {@link LongObjectHashMap#clear()} always
 * {@link java.util.Arrays#fill fills} the entire tables (O(capacity)), even
 * when empty. Retained config sets clear on every obtain/release; empty clear
 * is a pure no-op here. Non-empty clear keeps bulk fill (right at high
 * occupancy).</p>
 *
 * @param <VType> value type stored in the map
 */
final class ClearableLongObjectHashMap<VType> extends LongObjectHashMap<VType> {

	/** Maximum slots tracked for O(k) sparse clear before falling back to bulk fill. */
	private static final int MAX_SPARSE_TRACK = 64;

	/** Minimum table length at which sparse slot tracking beats bulk Arrays.fill. */
	private static final int MIN_TRACK_TABLE_LEN = 64;

	/** Recorded non-empty-key slots written since the last clear, or {@code null} for small tables. */
	private int[] touchedSlots;

	/**
	 * Number of valid entries in {@link #touchedSlots}, or {@code -1} when
	 * tracking is disabled (small table, overflowed, or invalidated by clone/put/remove).
	 * Initialized by {@link #allocateBuffers(int)} invoked from {@code super(...)};
	 * must NOT have a field initializer here or it would overwrite the value set
	 * during superclass construction.
	 * Invariant: {@code trackedCount >= 0} implies {@code touchedSlots != null}.
	 */
	private int trackedCount;

	ClearableLongObjectHashMap() {
		super();
	}

	/**
	 * @param expectedElements expected entry count used as a capacity hint
	 */
	ClearableLongObjectHashMap(int expectedElements) {
		super(expectedElements);
	}

	@SuppressWarnings("unchecked")
	ClearableLongObjectHashMap<VType> copy() {
		ClearableLongObjectHashMap<VType> cloned = (ClearableLongObjectHashMap<VType>) super.clone();
		cloned.touchedSlots = null;
		cloned.trackedCount = -1;
		return cloned;
	}

	@Override
	protected void allocateBuffers(int arraySize) {
		super.allocateBuffers(arraySize);
		if (arraySize >= MIN_TRACK_TABLE_LEN) {
			if (touchedSlots == null) {
				touchedSlots = new int[MAX_SPARSE_TRACK];
			}
			trackedCount = isEmpty() ? 0 : -1;
		}
		else {
			trackedCount = -1;
		}
	}

	@Override
	protected int hashKey(long key) {
		int h = ((int) (key >>> 24)) * 0x9E3779B9 ^ (int) key ^ (int) (key >>> 48);
		return h ^ (h >>> 16);
	}

	@Override
	public void indexInsert(int index, long key, VType value) {
		if (key != 0L && assigned != resizeAt) {
			final int slot = ~index;
			this.keys[slot] = key;
			this.values[slot] = value;
			assigned++;
			int tc = trackedCount;
			if (tc >= 0) {
				if (tc < MAX_SPARSE_TRACK) {
					touchedSlots[tc] = slot;
					trackedCount = tc + 1;
				}
				else {
					trackedCount = -1;
				}
			}
			return;
		}
		trackedCount = -1;
		super.indexInsert(index, key, value);
	}

	@Override
	public VType put(long key, VType value) {
		trackedCount = -1;
		return super.put(key, value);
	}

	@Override
	public VType remove(long key) {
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
	 * arrays. Sparse large tables zero only the tracked slots in O(k) without
	 * Knuth backward-shift probing.
	 */
	@Override
	public void clear() {
		if (isEmpty()) {
			if (touchedSlots != null) {
				trackedCount = 0;
			}
			return;
		}
		int tc = trackedCount;
		if (tc >= 0 && (long) tc * ATNConfigSet.SPARSE_CLEAR_CAPACITY_FACTOR < keys.length) {
			final long[] k = this.keys;
			final Object[] v = this.values;
			final int[] slots = touchedSlots;
			for (int i = 0; i < tc; i++) {
				int s = slots[i];
				k[s] = 0L;
				v[s] = null;
			}
			assigned = 0;
			trackedCount = 0;
			return;
		}
		super.clear();
		if (keys.length >= MIN_TRACK_TABLE_LEN) {
			if (touchedSlots == null) {
				touchedSlots = new int[MAX_SPARSE_TRACK];
			}
			trackedCount = 0;
		}
		else {
			trackedCount = -1;
		}
	}

	/**
	 * Open-addressed table length (including the dedicated empty-key slot).
	 */
	int tableLength() {
		return keys.length;
	}
}
