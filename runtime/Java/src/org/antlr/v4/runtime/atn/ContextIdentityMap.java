/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import java.util.Arrays;

/**
 * Package-private monomorphic identity map for {@link PredictionContext} DAG
 * traversals ({@link ArrayPredictionContext#appendContext},
 * {@link PredictionContext#getCachedContextInternal},
 * {@link ATNConfigSet#optimizeConfigs}) sharing {@link OpenTableBase}.
 *
 * <p>Flat stride-2 interleaved {@code PredictionContext[]} table at 0.5 load
 * factor using the precomputed immutable {@link PredictionContext#hashCode()}
 * with O(k) sparse {@link #clear()} and dense-clear shrinking. Never exposed
 * in any {@code public} or {@code protected} API.</p>
 */
final class ContextIdentityMap extends OpenTableBase {
	private static final int MAX_MAP_CAPACITY = 1 << 29;

	/** Interleaved {@code [key0, val0, key1, val1, ...]} array of length {@code 2 * capacity}. */
	private PredictionContext[] entries;

	ContextIdentityMap(int expectedElements) {
		int cap = capacityFor(expectedElements, true, MAX_MAP_CAPACITY);
		this.entries = new PredictionContext[cap << 1];
		initMeta(cap, true);
	}

	int capacity() {
		return mask + 1;
	}

	int size() {
		return assigned;
	}

	boolean isEmpty() {
		return assigned == 0;
	}

	PredictionContext get(PredictionContext key) {
		final PredictionContext[] e = entries;
		final int m = mask;
		int slot = mix32(key.hashCode()) & m;
		while (true) {
			int base = slot << 1;
			PredictionContext k = e[base];
			if (k == key) {
				return e[base | 1];
			}
			if (k == null) {
				return null;
			}
			slot = (slot + 1) & m;
		}
	}

	PredictionContext put(PredictionContext key, PredictionContext value) {
		final PredictionContext[] e = entries;
		final int m = mask;
		int slot = mix32(key.hashCode()) & m;
		while (true) {
			int base = slot << 1;
			PredictionContext k = e[base];
			if (k == null) {
				if (assigned >= resizeAt) {
					disableTracking();
					insertAndRehash(base, key, value);
					return null;
				}
				e[base] = key;
				e[base | 1] = value;
				assigned++;
				recordUsedSlot(base);
				return null;
			}
			if (k == key) {
				PredictionContext prev = e[base | 1];
				e[base | 1] = value;
				return prev;
			}
			slot = (slot + 1) & m;
		}
	}

	private void insertAndRehash(int base, PredictionContext key, PredictionContext value) {
		final PredictionContext[] old = entries;
		final int oldCap = mask + 1;
		final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_MAP_CAPACITY, "ContextIdentityMap");
		if (newCap == oldCap) {
			old[base] = key;
			old[base | 1] = value;
			assigned++;
			resizeAt = oldCap - 1;
			return;
		}
		final int newMask = newCap - 1;
		final PredictionContext[] next = new PredictionContext[newCap << 1];
		for (int i = 0; i < oldCap; i++) {
			int oldBase = i << 1;
			PredictionContext k = old[oldBase];
			if (k != null) {
				int slot = mix32(k.hashCode()) & newMask;
				while (next[slot << 1] != null) {
					slot = (slot + 1) & newMask;
				}
				int newBase = slot << 1;
				next[newBase] = k;
				next[newBase | 1] = old[oldBase | 1];
			}
		}
		int slot = mix32(key.hashCode()) & newMask;
		while (next[slot << 1] != null) {
			slot = (slot + 1) & newMask;
		}
		int newBase = slot << 1;
		next[newBase] = key;
		next[newBase | 1] = value;
		assigned++;
		entries = next;
		initMeta(newCap, true);
	}

	void clear() {
		if (assigned == 0) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		final PredictionContext[] e = entries;
		final int cap = mask + 1;
		if (canSparseClear(cap)) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				int base = slots[i];
				e[base] = null;
				e[base | 1] = null;
			}
			assigned = 0;
			usedCount = 0;
			return;
		}
		if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
			entries = new PredictionContext[MIN_CAPACITY << 1];
			usedSlots = null;
			initMeta(MIN_CAPACITY, true);
			assigned = 0;
			return;
		}
		Arrays.fill(e, null);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}
}
