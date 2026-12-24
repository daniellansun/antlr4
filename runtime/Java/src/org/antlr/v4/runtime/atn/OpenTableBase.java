/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import java.util.Arrays;

/**
 * Shared package-private base for monomorphic open-addressed hash tables in
 * {@code org.antlr.v4.runtime.atn}.
 *
 * <p>Unifies deterministic bit-mixing (zero global atomic seed contention),
 * power-of-two capacity sizing, maximum-capacity sentinel OOM guards,
 * slot-tracked O(k) sparse {@code clear()}, and oversized-table shrinking on
 * dense clear across {@link ConfigMergeTable}, {@link ClearableIntObjectHashMap},
 * {@link OpenAddressedHashSet}, {@link ContextIdentityMap},
 * {@link ClosureVisitedSet}, {@link FreshReturnTracker.StampedConfigTable},
 * {@link PredictionContextCache}, and {@link LexerClosureBusyMap}; one-shot
 * tables ({@link OpenLongHashSet} and {@link OpenLongObjectMap}) invoke the
 * static sizing, mixing, and growth helpers directly without inheriting unused
 * sparse-clear fields.</p>
 *
 * <p>All helper methods are {@code final} or {@code static} so HotSpot C2
 * inlines them with zero virtual dispatch. Never exposed in any {@code public}
 * or {@code protected} API.</p>
 */
abstract class OpenTableBase {
	static final int MIN_CAPACITY = 16;
	static final int MAX_CAPACITY = 1 << 30;
	static final int DEFAULT_SPARSE_TRACK = 64;
	static final int MIN_TRACK_TABLE_LEN = 64;
	static final int DEFAULT_MAX_RETAINED_CAPACITY = 1024;
	static final int SPARSE_CLEAR_CAPACITY_FACTOR = 4;

	/** Deterministic golden-ratio 32-bit mixer (zero shared atomic seed). */
	static int mix32(int h) {
		h *= 0x9E3779B9;
		return h ^ (h >>> 16);
	}

	/** Deterministic mixer for packed {@code (stateNumber, alt)} keys. */
	static int mixStateAlt(int stateNumber, int alt) {
		int h = (stateNumber * 0x9E3779B9) ^ (alt * 0x85EBCA6B);
		return h ^ (h >>> 16);
	}

	/** Deterministic 64-bit golden-ratio avalanche mixer covering all 64 key bits. */
	static int mix64(long key) {
		long h = key * 0x9E3779B97F4A7C15L;
		h ^= h >>> 32;
		return (int) (h ^ (h >>> 16));
	}

	/**
	 * Computes the smallest power-of-two capacity {@code >= MIN_CAPACITY}
	 * (clamped at {@code maxCap}) satisfying the requested load factor.
	 */
	static int capacityFor(int expectedElements, boolean halfLoad, int maxCap) {
		if (expectedElements <= 0) {
			return MIN_CAPACITY;
		}
		long minCap = halfLoad
			? ((long) expectedElements << 1)
			: (((long) expectedElements * 4L) + 2L) / 3L;
		if (minCap <= MIN_CAPACITY) {
			return MIN_CAPACITY;
		}
		if (minCap >= maxCap) {
			return maxCap;
		}
		return 1 << (32 - Integer.numberOfLeadingZeros((int) minCap - 1));
	}

	/** Returns the resize threshold for a power-of-two capacity. */
	static int resizeThreshold(int capacity, boolean halfLoad) {
		return halfLoad ? (capacity >>> 1) : (capacity - (capacity >>> 2));
	}

	/**
	 * Validates capacity growth when already at {@code maxCap}, ensuring at
	 * least one empty sentinel slot always remains to terminate linear probing.
	 */
	static int growCapacityOrThrow(int oldCap, int assigned, int maxCap, String name) {
		if (oldCap >= maxCap) {
			if (assigned + 1 >= oldCap) {
				throw new OutOfMemoryError(name + " capacity exhausted");
			}
			return oldCap;
		}
		return oldCap << 1;
	}

	int assigned;
	int mask;
	int resizeAt;
	int[] usedSlots;
	int usedCount = -1;

	/** Initializes power-of-two mask and resize threshold; disables tracking until first clear. */
	final void initMeta(int capacity, boolean halfLoad) {
		this.mask = capacity - 1;
		this.resizeAt = resizeThreshold(capacity, halfLoad);
		this.usedCount = -1;
	}

	/** Records an inserted slot for O(k) sparse clear when tracking is active. */
	final void recordUsedSlot(int slot) {
		int uc = usedCount;
		if (uc >= 0) {
			recordUsedSlotActive(slot, uc);
		}
	}

	private void recordUsedSlotActive(int slot, int uc) {
		int[] slots = usedSlots;
		if (uc < slots.length) {
			slots[uc] = slot;
			usedCount = uc + 1;
		}
		else {
			usedCount = -1;
		}
	}

	/** Records an inserted slot, growing {@link #usedSlots} lazily up to {@code maxTrack}. */
	final void recordUsedSlotGrowable(int slot, int maxTrack) {
		int uc = usedCount;
		if (uc >= 0) {
			int[] slots = usedSlots;
			if (uc < slots.length) {
				slots[uc] = slot;
				usedCount = uc + 1;
			}
			else if (uc < maxTrack) {
				slots = Arrays.copyOf(slots, Math.min(maxTrack, slots.length << 1));
				usedSlots = slots;
				slots[uc] = slot;
				usedCount = uc + 1;
			}
			else {
				usedCount = -1;
			}
		}
	}

	/** Disables sparse tracking (after rehash or structural removal). */
	final void disableTracking() {
		usedCount = -1;
	}

	/** Returns {@code true} when tracked-slot clearing touches fewer slots than bulk fill. */
	final boolean canSparseClear(int capacity) {
		return usedCount >= 0
			&& (long) usedCount * SPARSE_CLEAR_CAPACITY_FACTOR < capacity;
	}

	/**
	 * Returns {@code true} when tracked-slot count satisfies
	 * {@code usedCount * factor <= capacity} for custom sparse-clear density ratios.
	 */
	final boolean canSparseClearFactor(int capacity, int factor) {
		return usedCount >= 0 && (long) usedCount * factor <= capacity;
	}

	/**
	 * Advances a 32-bit generation stamp for stamped open-addressed tables,
	 * bulk-zeroing {@code stamps} and wrapping to {@code 1} on 32-bit overflow.
	 */
	static int nextStamp(int currentStamp, int[] stamps) {
		int next = currentStamp + 1;
		if (next == 0) {
			Arrays.fill(stamps, 0);
			return 1;
		}
		return next;
	}

	/** Returns {@code true} when a dense clear should shrink an oversized backing array. */
	final boolean shouldShrinkOnDenseClear(int capacity, int maxRetained) {
		return capacity > maxRetained;
	}

	/** Resets count and arms sparse tracking for the next lifecycle if the table is large enough. */
	final void finishDenseClear(int capacity, int minTrackLen, int trackCap) {
		assigned = 0;
		if (capacity >= minTrackLen) {
			if (usedSlots == null) {
				usedSlots = new int[trackCap];
			}
			usedCount = 0;
		}
		else {
			usedCount = -1;
		}
	}
}
