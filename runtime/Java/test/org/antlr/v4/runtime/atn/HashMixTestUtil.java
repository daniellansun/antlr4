/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Test-only exact modular inverses for {@link OpenTableBase#mix32(int)} and
 * {@link OpenTableBase#mix64(long)}, enabling O(1) deterministic hash-collision,
 * wrap-around probing, and backward-shift deletion tests without brute-force loops.
 */
final class HashMixTestUtil {
	private static final int INV_PHI32 = 0x144CBC89;
	private static final long INV_PHI64 = 0xF1DE83E19937733DL;

	private HashMixTestUtil() {
	}

	/** Exact inverse of {@link OpenTableBase#mix32(int)}. */
	static int invMix32(int target) {
		return (target ^ (target >>> 16)) * INV_PHI32;
	}

	/**
	 * Exact 64-bit pre-truncation inverse of {@link OpenTableBase#mix64(long)}:
	 * for any {@code target64}, {@code OpenTableBase.mix64(invMix64(target64)) == (int) target64}.
	 */
	static long invMix64(long target64) {
		return (target64 ^ (target64 >>> 16)) * INV_PHI64;
	}

	/** Returns a distinct key hashing to {@code slot} in a power-of-two table with {@code mask}. */
	static int keyForSlot32(int slot, int mask, int ordinal) {
		int targetHash = (ordinal * (mask + 1)) | (slot & mask);
		return invMix32(targetHash);
	}

	/** Returns a distinct non-zero 64-bit key hashing to {@code slot} with {@code mask}. */
	static long keyForSlot64(int slot, int mask, long ordinal) {
		long target64 = (ordinal << 32) | ((ordinal * (mask + 1L)) & 0xFFFFFFFFL & ~(long) mask) | (slot & mask);
		long key = invMix64(target64);
		if (key == 0L) {
			key = invMix64(target64 ^ (1L << 40));
		}
		return key;
	}
}
