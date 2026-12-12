/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Keyless open-addressed {@link ATNConfig} merge index backed by a single
 * {@code ATNConfig[]} array at 0.5 load factor ({@code 4 B/slot} under
 * CompressedOops, {@code 8 B/entry} versus {@code 16 B/entry} for a separate
 * {@code long[]} + {@code Object[]} map).
 *
 * <p>For standard {@link ATNConfigSet} instances, probes compare
 * {@code (state.stateNumber, alt)} directly against fields already resident on
 * each stored {@link ATNConfig}. For subclasses overriding
 * {@link ATNConfigSet#getKey(ATNConfig)} (such as {@link OrderedATNConfigSet}),
 * probes delegate key extraction to the owning set while sharing the exact same
 * single-array layout.</p>
 *
 * <p>Package-private; never exposed in any {@code public} or {@code protected}
 * API.</p>
 */
final class ConfigMergeTable extends OpenTableBase {

	private ATNConfig[] table;

	ConfigMergeTable() {
		this(MIN_CAPACITY);
	}

	ConfigMergeTable(int expectedElements) {
		int cap = capacityFor(expectedElements, true, MAX_CAPACITY);
		this.table = new ATNConfig[cap];
		initMeta(cap, true);
	}

	private ConfigMergeTable(ConfigMergeTable src) {
		this.table = src.table.clone();
		this.mask = src.mask;
		this.resizeAt = src.resizeAt;
		this.assigned = src.assigned;
		this.usedSlots = null;
		this.usedCount = -1;
	}

	ConfigMergeTable copy() {
		return new ConfigMergeTable(this);
	}

	int capacity() {
		return table.length;
	}

	int size() {
		return assigned;
	}

	boolean isEmpty() {
		return assigned == 0;
	}

	/**
	 * Single-probe lookup for standard {@link ATNConfigSet} keyed by
	 * {@code (state, alt)}. Compares {@link ATNState} identity first so
	 * probe collisions avoid dereferencing {@code es.stateNumber}.
	 */
	int indexOfDirect(ATNState state, int stateNumber, int alt) {
		final ATNConfig[] t = this.table;
		final int m = this.mask;
		int slot = mixStateAlt(stateNumber, alt) & m;
		ATNConfig existing;
		while ((existing = t[slot]) != null) {
			if (existing.getAlt() == alt) {
				ATNState es = existing.getState();
				if (es == state || es.stateNumber == stateNumber) {
					return slot;
				}
			}
			slot = (slot + 1) & m;
		}
		return ~slot;
	}

	/**
	 * Single-probe lookup by {@code (stateNumber, alt)} when no {@link ATNState}
	 * reference is held.
	 */
	int indexOfStateAlt(int stateNumber, int alt) {
		final ATNConfig[] t = this.table;
		final int m = this.mask;
		int slot = mixStateAlt(stateNumber, alt) & m;
		ATNConfig existing;
		while ((existing = t[slot]) != null) {
			if (existing.getAlt() == alt && existing.getState().stateNumber == stateNumber) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
		return ~slot;
	}

	/**
	 * Single-probe lookup for {@link ATNConfigSet} subclasses overriding
	 * {@link ATNConfigSet#getKey(ATNConfig)}.
	 */
	int indexOfCustom(long key, ATNConfigSet owner) {
		final ATNConfig[] t = this.table;
		final int m = this.mask;
		int slot = mix64(key) & m;
		ATNConfig existing;
		while ((existing = t[slot]) != null) {
			if (owner.getKey(existing) == key) {
				return slot;
			}
			slot = (slot + 1) & m;
		}
		return ~slot;
	}

	ATNConfig indexGet(int index) {
		return table[index];
	}

	void indexReplace(int index, ATNConfig value) {
		table[index] = value;
	}

	void indexInsert(int negIndex, ATNConfig value, @Nullable ATNConfigSet customOwner) {
		final int slot = ~negIndex;
		if (assigned >= resizeAt) {
			disableTracking();
			insertAndRehash(slot, value, customOwner);
			return;
		}
		table[slot] = value;
		assigned++;
		recordUsedSlot(slot);
	}

	/**
	 * Removes the entry at {@code slot} using backward-shift deletion to keep
	 * linear-probe chains intact without tombstones.
	 */
	void indexRemove(int slot, @Nullable ATNConfigSet customOwner) {
		disableTracking();
		final ATNConfig[] t = this.table;
		final int m = this.mask;
		int gap = slot;
		while (true) {
			slot = (slot + 1) & m;
			ATNConfig next = t[slot];
			if (next == null) {
				break;
			}
			int ideal = hashOf(next, customOwner) & m;
			if (((slot - ideal) & m) >= ((slot - gap) & m)) {
				t[gap] = next;
				gap = slot;
			}
		}
		t[gap] = null;
		assigned--;
	}

	private static int hashOf(ATNConfig cfg, @Nullable ATNConfigSet customOwner) {
		return customOwner == null
			? mixStateAlt(cfg.getState().stateNumber, cfg.getAlt())
			: mix64(customOwner.getKey(cfg));
	}

	private void insertAndRehash(int slot, ATNConfig value, @Nullable ATNConfigSet customOwner) {
		final ATNConfig[] oldTable = this.table;
		final int oldCap = oldTable.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "ConfigMergeTable");
		if (newCap == oldCap) {
			oldTable[slot] = value;
			assigned++;
			return;
		}
		final int newMask = newCap - 1;
		final ATNConfig[] newTable = new ATNConfig[newCap];
		for (int i = 0; i < oldCap; i++) {
			ATNConfig existing = oldTable[i];
			if (existing != null) {
				int ns = hashOf(existing, customOwner) & newMask;
				while (newTable[ns] != null) {
					ns = (ns + 1) & newMask;
				}
				newTable[ns] = existing;
			}
		}
		int ns = hashOf(value, customOwner) & newMask;
		while (newTable[ns] != null) {
			ns = (ns + 1) & newMask;
		}
		newTable[ns] = value;
		assigned++;
		this.table = newTable;
		initMeta(newCap, true);
	}

	/**
	 * O(1) when empty, O(k) sparse clear when tracked occupancy is low, and
	 * shrinks back to {@link #MIN_CAPACITY} on dense clear above
	 * {@link #DEFAULT_MAX_RETAINED_CAPACITY}.
	 */
	void clear() {
		if (assigned == 0) {
			if (usedSlots != null) {
				usedCount = 0;
			}
			return;
		}
		final ATNConfig[] t = this.table;
		final int cap = t.length;
		if (canSparseClear(cap)) {
			final int[] slots = usedSlots;
			for (int i = 0, n = usedCount; i < n; i++) {
				t[slots[i]] = null;
			}
			assigned = 0;
			usedCount = 0;
			return;
		}
		clearDense(t, cap);
	}

	private void clearDense(ATNConfig[] t, int cap) {
		if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
			this.table = new ATNConfig[MIN_CAPACITY];
			this.usedSlots = null;
			initMeta(MIN_CAPACITY, true);
			assigned = 0;
			return;
		}
		Arrays.fill(t, null);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}
}
