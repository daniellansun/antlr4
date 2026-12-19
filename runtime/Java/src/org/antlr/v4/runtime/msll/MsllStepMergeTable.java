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
 * <p>Two stacks sharing {@code (atnState, callSpine, precedenceSpine, inputIndex)}
 * with distinct {@code treeEventHead} values represent distinct parse trees and
 * are never merged. Exact structural equality is verified on every hash hit so
 * hash collisions never conflate distinct stacks.</p>
 */
final class MsllStepMergeTable {
	private final MsllEventArena arena;
	private boolean[] occupied;
	private int[] hashes;
	private int[] atnStates;
	private int[] callHeads;
	private int[] precHeads;
	private int[] inputIndices;
	private int[] eventHeads;
	private int size;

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
		this.occupied = new boolean[cap];
		this.hashes = new int[cap];
		this.atnStates = new int[cap];
		this.callHeads = new int[cap];
		this.precHeads = new int[cap];
		this.inputIndices = new int[cap];
		this.eventHeads = new int[cap];
		this.size = 0;
	}

	void clear() {
		if (size > 0) {
			Arrays.fill(occupied, false);
			size = 0;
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
		if (size * 2 >= occupied.length) {
			rehash();
		}
		int mask = occupied.length - 1;
		int slot = hash & mask;
		while (occupied[slot]) {
			if (hashes[slot] == hash
				&& atnStates[slot] == atnState
				&& inputIndices[slot] == inputIndex
				&& eventHeads[slot] == treeEventHead
				&& arena.callSpinesEqual(callHeads[slot], callHead)
				&& arena.precSpinesEqual(precHeads[slot], precHead)) {
				return false;
			}
			slot = (slot + 1) & mask;
		}
		occupied[slot] = true;
		hashes[slot] = hash;
		atnStates[slot] = atnState;
		callHeads[slot] = callHead;
		precHeads[slot] = precHead;
		inputIndices[slot] = inputIndex;
		eventHeads[slot] = treeEventHead;
		size++;
		return true;
	}

	private static final int MAX_CAPACITY = 1 << 30;

	private void rehash() {
		boolean[] oldOcc = this.occupied;
		if (oldOcc.length >= MAX_CAPACITY) {
			throw new OutOfMemoryError("MsllStepMergeTable capacity exceeded");
		}
		int[] oldHashes = this.hashes;
		int[] oldStates = this.atnStates;
		int[] oldCalls = this.callHeads;
		int[] oldPrecs = this.precHeads;
		int[] oldInputs = this.inputIndices;
		int[] oldEvents = this.eventHeads;

		int newCap = oldOcc.length << 1;
		allocate(newCap);
		int mask = newCap - 1;
		for (int i = 0; i < oldOcc.length; i++) {
			if (!oldOcc[i]) {
				continue;
			}
			int slot = oldHashes[i] & mask;
			while (occupied[slot]) {
				slot = (slot + 1) & mask;
			}
			occupied[slot] = true;
			hashes[slot] = oldHashes[i];
			atnStates[slot] = oldStates[i];
			callHeads[slot] = oldCalls[i];
			precHeads[slot] = oldPrecs[i];
			inputIndices[slot] = oldInputs[i];
			eventHeads[slot] = oldEvents[i];
			size++;
		}
	}
}
