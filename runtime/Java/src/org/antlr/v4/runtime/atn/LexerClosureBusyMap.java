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
 * Package-private pure-Java {@code ATNConfig -> byte} open-addressed busy map
 * extending {@link OpenTableBase} at 0.75 load factor for deep cyclic lexer
 * closures in {@link LexerATNSimulator}.
 *
 * <p>Uses {@code keys[slot] == null} as the empty-slot sentinel (rejecting
 * {@code null} keys via {@link Objects#requireNonNull}), with O(1) empty
 * {@link #clear()}, O(k) sparse clear, and oversized dense-clear shrinking.
 * Strictly nulls {@code keys[]} slots on {@link #clear()} so {@link ATNConfig}
 * and {@link PredictionContext} graphs are never retained across tokens. Never
 * exposed in any {@code public} or {@code protected} API.</p>
 */
final class LexerClosureBusyMap extends OpenTableBase {

	private ATNConfig[] keys;
	private byte[] values;

	LexerClosureBusyMap() {
		this(12);
	}

	LexerClosureBusyMap(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.keys = new ATNConfig[cap];
		this.values = new byte[cap];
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

	int indexOf(@NotNull ATNConfig key) {
		Objects.requireNonNull(key);
		final ATNConfig[] k = this.keys;
		final int m = this.mask;
		int slot = mix32(key.hashCode()) & m;
		while (true) {
			ATNConfig existing = k[slot];
			if (existing == null) {
				return ~slot;
			}
			if (existing == key || existing.equals(key)) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
	}

	byte indexGet(int index) {
		return values[index];
	}

	void indexReplace(int index, byte value) {
		values[index] = value;
	}

	/**
	 * Records {@code config} under {@code currentAltReachedAcceptState} if
	 * unseen or previously seen under a weaker accept flag.
	 *
	 * @return {@code true} when {@code config} was already closed under an
	 *         equally or more permissive accept flag
	 */
	boolean reuseOrMark(@NotNull ATNConfig config, boolean currentAltReachedAcceptState) {
		int idx = indexOf(config);
		if (idx < 0) {
			indexInsert(idx, config, (byte) (currentAltReachedAcceptState ? 2 : 1));
			return false;
		}
		if (values[idx] == 1) {
			return true;
		}
		if (!currentAltReachedAcceptState) {
			values[idx] = 1;
			return false;
		}
		return true;
	}

	void indexInsert(int index, @NotNull ATNConfig key, byte value) {
		Objects.requireNonNull(key);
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

	private void insertAndRehash(int slot, ATNConfig key, byte value) {
		insertAndRehash(slot, key, value, MAX_CAPACITY);
	}

	void insertAndRehash(int slot, ATNConfig key, byte value, int maxCap) {
		final ATNConfig[] oldKeys = this.keys;
		final byte[] oldValues = this.values;
		final int oldCap = oldKeys.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, maxCap, "LexerClosureBusyMap");
		if (newCap == oldCap) {
			oldKeys[slot] = key;
			oldValues[slot] = value;
			assigned++;
			resizeAt = oldCap - 1;
			return;
		}
		final int newMask = newCap - 1;
		final ATNConfig[] newKeys = new ATNConfig[newCap];
		final byte[] newValues = new byte[newCap];
		for (int i = 0; i < oldCap; i++) {
			ATNConfig existing = oldKeys[i];
			if (existing != null) {
				placeEntry(newKeys, newValues, newMask, existing, oldValues[i]);
			}
		}
		placeEntry(newKeys, newValues, newMask, key, value);
		assigned++;
		this.keys = newKeys;
		this.values = newValues;
		initMeta(newCap, false);
	}

	private static void placeEntry(ATNConfig[] targetKeys, byte[] targetValues, int targetMask, ATNConfig key, byte value) {
		int ns = mix32(key.hashCode()) & targetMask;
		while (targetKeys[ns] != null) {
			ns = (ns + 1) & targetMask;
		}
		targetKeys[ns] = key;
		targetValues[ns] = value;
	}

	void clear() {
		if (assigned == 0) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		final ATNConfig[] k = this.keys;
		final int cap = k.length;
		if (canSparseClear(cap)) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				k[slots[i]] = null;
			}
			assigned = 0;
			usedCount = 0;
			return;
		}
		if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
			this.keys = new ATNConfig[MIN_CAPACITY];
			this.values = new byte[MIN_CAPACITY];
			this.usedSlots = null;
			initMeta(MIN_CAPACITY, false);
			assigned = 0;
			return;
		}
		Arrays.fill(k, null);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}
}
