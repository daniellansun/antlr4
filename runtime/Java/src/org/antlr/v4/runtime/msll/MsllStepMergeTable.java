/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Package-private pure-Java open-addressed deduplication table for
 * {@link MSLLParserInterpreter} merging two active stacks strictly when all
 * five derivation components are equal:
 * {@code (atnState, callSpine, precedenceSpine, inputIndex, treeEventHead)}.
 *
 * <p>Uses a cache-compact 2-array hot/cold split ({@code 40 B} COOPS):
 * {@code meta[]} interleaves {@code [stamp, hash]} (8 slots per 64-byte cache
 * line, avoiding payload cache lines on misses and hash mismatches), and
 * {@code payload[]} interleaves the 5 {@code int} derivation fields (20 B/slot)
 * touched only on hash hit. {@link #clear()} is O(1) via 32-bit generation
 * stamping (zeroing {@code meta[]} only on 2^32 - 1 rollover), and
 * {@link #clearAndTrim(int, int)} reclaims oversized tables at parse end.</p>
 *
 * <p>Two stacks sharing {@code (atnState, callSpine, precedenceSpine, inputIndex)}
 * with distinct {@code treeEventHead} values represent distinct parse trees and
 * are never merged. Exact structural equality is verified on every hash hit so
 * hash collisions never conflate distinct stacks.</p>
 */
final class MsllStepMergeTable {
	/**
	 * Maximum power-of-two slot capacity such that {@code MAX_CAPACITY * 5}
	 * ({@code 671,088,640}) fits strictly within signed 32-bit {@code int}.
	 */
	static final int MAX_CAPACITY = 1 << 27;

	private static final int PAYLOAD_STRIDE = 5;

	private final MsllEventArena arena;
	private int[] meta;
	private int[] payload;
	private int mask;
	private int resizeAt;
	private int size;
	private int stamp;

	MsllStepMergeTable(@NotNull MsllEventArena arena, int initialCapacity) {
		this.arena = arena;
		allocate(normalizeCapacity(initialCapacity));
	}

	static int normalizeCapacity(int initialCapacity) {
		if (initialCapacity <= 16) {
			return 16;
		}
		if (initialCapacity >= MAX_CAPACITY) {
			return MAX_CAPACITY;
		}
		return 1 << (32 - Integer.numberOfLeadingZeros(initialCapacity - 1));
	}

	private void allocate(int cap) {
		this.meta = new int[cap << 1];
		this.payload = new int[cap * PAYLOAD_STRIDE];
		this.mask = cap - 1;
		this.resizeAt = cap >>> 1;
		this.size = 0;
		this.stamp = 1;
	}

	int capacity() {
		return mask + 1;
	}

	void clear() {
		if (size > 0) {
			size = 0;
			int next = stamp + 1;
			if (next == 0) {
				Arrays.fill(meta, 0);
				next = 1;
			}
			stamp = next;
		}
	}

	/**
	 * Clears the table and shrinks backing arrays back to {@code targetCapacity}
	 * whenever retained capacity exceeds {@code maxRetainedCap} (checked even
	 * when {@code size == 0} so a prior peak followed by {@link #clear()} is
	 * still reclaimed at parse end).
	 */
	void clearAndTrim(int maxRetainedCap, int targetCapacity) {
		if (capacity() > maxRetainedCap) {
			allocate(normalizeCapacity(Math.min(targetCapacity, maxRetainedCap)));
		}
		else {
			clear();
		}
	}

	int size() {
		return size;
	}

	static int mixKeyHash(int atnState, int callSpineHash, int precSpineHash, int inputIndex, int treeEventHead) {
		int h = atnState * 0x9E3779B9;
		h ^= callSpineHash * 0x85EBCA6B;
		h = Integer.rotateLeft(h, 13) * 5 + 0xE6546B64;
		h ^= precSpineHash * 0xC2B2AE35;
		h = Integer.rotateLeft(h, 15) * 5 + 0x1B873593;
		h ^= inputIndex * 0x9E3779B9;
		h = Integer.rotateLeft(h, 13) * 5 + 0x27D4EB2D;
		h ^= treeEventHead * 0x85EBCA6B;
		h ^= (h >>> 16);
		return h;
	}

	/**
	 * Inserts the exact 5-component stack key if absent.
	 *
	 * @return {@code true} if the key was inserted (distinct derivation);
	 *         {@code false} if an equal 5-component key was already present (duplicate merged)
	 */
	boolean addIfAbsent(int atnState,
						int callHead,
						int precHead,
						int inputIndex,
						int treeEventHead)
	{
		int hash = mixKeyHash(
			atnState, arena.callSpineHash(callHead), arena.precSpineHash(precHead), inputIndex, treeEventHead);
		return addIfAbsentWithHash(hash, atnState, callHead, precHead, inputIndex, treeEventHead);
	}

	/**
	 * Package-private entry accepting an explicit hash (used by {@link #addIfAbsent}
	 * and by unit tests verifying collision resistance).
	 */
	boolean addIfAbsentWithHash(int hash,
								int atnState,
								int callHead,
								int precHead,
								int inputIndex,
								int treeEventHead)
	{
		int[] m = this.meta;
		int[] p = this.payload;
		int msk = this.mask;
		int curStamp = this.stamp;
		int slot = hash & msk;
		while (true) {
			int mo = slot << 1;
			if (m[mo] != curStamp) {
				break;
			}
			if (m[mo + 1] == hash) {
				int po = slot * PAYLOAD_STRIDE;
				if (p[po] == atnState
					&& p[po + 3] == inputIndex
					&& p[po + 4] == treeEventHead
					&& arena.callSpinesEqual(p[po + 1], callHead)
					&& arena.precSpinesEqual(p[po + 2], precHead)) {
					return false;
				}
			}
			slot = (slot + 1) & msk;
		}
		if (size >= resizeAt) {
			if (rehash()) {
				m = this.meta;
				p = this.payload;
				msk = this.mask;
				curStamp = this.stamp;
				slot = hash & msk;
				while (m[slot << 1] == curStamp) {
					slot = (slot + 1) & msk;
				}
			}
		}
		int mo = slot << 1;
		m[mo] = curStamp;
		m[mo + 1] = hash;
		int po = slot * PAYLOAD_STRIDE;
		p[po] = atnState;
		p[po + 1] = callHead;
		p[po + 2] = precHead;
		p[po + 3] = inputIndex;
		p[po + 4] = treeEventHead;
		size++;
		return true;
	}

	/**
	 * Grows the table before inserting a new key.
	 *
	 * @return {@code true} if backing arrays were reallocated (caller must
	 *         re-probe with the refreshed {@link #stamp}); {@code false} when
	 *         already at {@link #MAX_CAPACITY} with spare sentinel slots left
	 */
	private boolean rehash() {
		int oldCap = capacity();
		if (oldCap >= MAX_CAPACITY) {
			if (size + 1 >= oldCap) {
				throw new OutOfMemoryError("MsllStepMergeTable capacity exceeded");
			}
			resizeAt = oldCap - 1;
			return false;
		}
		int[] oldMeta = this.meta;
		int[] oldPayload = this.payload;
		int oldStamp = this.stamp;

		int newCap = oldCap << 1;
		int[] newMeta = new int[newCap << 1];
		int[] newPayload = new int[newCap * PAYLOAD_STRIDE];
		int newMask = newCap - 1;
		for (int i = 0; i < oldCap; i++) {
			int oldMo = i << 1;
			if (oldMeta[oldMo] != oldStamp) {
				continue;
			}
			int h = oldMeta[oldMo + 1];
			int slot = h & newMask;
			while (newMeta[slot << 1] == 1) {
				slot = (slot + 1) & newMask;
			}
			int newMo = slot << 1;
			newMeta[newMo] = 1;
			newMeta[newMo + 1] = h;
			int oldPo = i * PAYLOAD_STRIDE;
			int newPo = slot * PAYLOAD_STRIDE;
			newPayload[newPo] = oldPayload[oldPo];
			newPayload[newPo + 1] = oldPayload[oldPo + 1];
			newPayload[newPo + 2] = oldPayload[oldPo + 2];
			newPayload[newPo + 3] = oldPayload[oldPo + 3];
			newPayload[newPo + 4] = oldPayload[oldPo + 4];
		}
		this.meta = newMeta;
		this.payload = newPayload;
		this.mask = newMask;
		this.resizeAt = newCap >>> 1;
		this.stamp = 1;
		return true;
	}
}
