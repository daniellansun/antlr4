/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Unified open-addressed cycle/deduplication set for {@link EpsilonClosure},
 * extending {@link OpenTableBase} so all hashing, load-factor sizing, OOM
 * sentinel guards, sparse O(k) clear, and dense shrink policy live in one place.
 *
 * <p>Replaces both the former private {@code TrackedLongHashSet} (rule-stop
 * {@code EMPTY_LOCAL + SemanticContext.NONE} deduplication) and the 6-slot
 * {@code intraRuleBusyByRegime} {@link OpenAddressedHashSet} array without
 * allocating throwaway {@link ATNConfig} objects.</p>
 *
 * <p>Package-private; never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class ClosureVisitedSet extends OpenTableBase {
	/** Bit-63 sentinel making every valid packed key strictly non-zero. */
	private static final long NON_ZERO_BIT = 1L << 63;

	/** Entry kind tags packed in bits 29..30 of a key. */
	static final int KIND_INTRA_RULE = 0;
	static final int KIND_RULE_STOP_TARGET = 1;
	static final int KIND_RULE_STOP_ENTRY = 2;

	private long[] fastKeys;

	// Lazily allocated secondary table for non-(EMPTY_LOCAL, NONE) intra-rule cycle keys.
	private long[] ctxTags;
	private PredictionContext[] ctxParents;
	private SemanticContext[] ctxSems;
	private int ctxMask;
	private int ctxResizeAt;
	private int ctxSize;

	ClosureVisitedSet(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.fastKeys = new long[cap];
		initMeta(cap, false);
	}

	/**
	 * Packs {@code (stateNumber, alt, flags, kind)} into a strictly non-zero
	 * 64-bit key.
	 */
	static long packKey(int stateNumber, int alt, int flags, int kind) {
		return NON_ZERO_BIT
			| (((long) stateNumber & 0xFFFFFFFFL) << 31)
			| (((long) (kind & 3)) << 29)
			| (((long) (flags & 0x1F)) << 24)
			| (alt & 0xFFFFFFL);
	}

	static int packRuleStopFlags(boolean suppressPrec, boolean collectPredicates) {
		return (suppressPrec ? 1 : 0) | (collectPredicates ? 2 : 0);
	}

	static int packIntraRuleFlags(boolean suppressPrec, boolean collectPredicates, int depth, boolean reachesOuter) {
		int depthClass = depth < 0 ? 0 : (depth == 0 ? 1 : 2);
		return (suppressPrec ? 1 : 0)
			| (collectPredicates ? 2 : 0)
			| (depthClass << 2)
			| (reachesOuter ? 16 : 0);
	}

	/**
	 * Inserts a strictly non-zero packed key for an
	 * {@code (EMPTY_LOCAL, SemanticContext.NONE)} visit.
	 *
	 * @return {@code true} if newly inserted; {@code false} if already present
	 */
	boolean addFast(long key) {
		final long[] k = this.fastKeys;
		final int m = this.mask;
		int slot = mix64(key) & m;
		long existing;
		while ((existing = k[slot]) != 0L) {
			if (existing == key) {
				return false;
			}
			slot = (slot + 1) & m;
		}
		if (assigned >= resizeAt) {
			disableTracking();
			insertFastAndRehash(slot, key);
			return true;
		}
		k[slot] = key;
		assigned++;
		recordUsedSlot(slot);
		return true;
	}

	private void insertFastAndRehash(int slot, long key) {
		final long[] oldKeys = this.fastKeys;
		final int oldCap = oldKeys.length;
		final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "ClosureVisitedSet");
		if (newCap == oldCap) {
			oldKeys[slot] = key;
			assigned++;
			return;
		}
		final int newMask = newCap - 1;
		final long[] newKeys = new long[newCap];
		for (int i = 0; i < oldCap; i++) {
			long existing = oldKeys[i];
			if (existing != 0L) {
				int ns = mix64(existing) & newMask;
				while (newKeys[ns] != 0L) {
					ns = (ns + 1) & newMask;
				}
				newKeys[ns] = existing;
			}
		}
		int ns = mix64(key) & newMask;
		while (newKeys[ns] != 0L) {
			ns = (ns + 1) & newMask;
		}
		newKeys[ns] = key;
		assigned++;
		this.fastKeys = newKeys;
		initMeta(newCap, false);
	}

	/**
	 * Inserts a cycle-guard key carrying an arbitrary {@link PredictionContext}
	 * and {@link SemanticContext} without allocating an {@link ATNConfig}.
	 *
	 * @return {@code true} if newly inserted; {@code false} if already present
	 */
	boolean addWithContext(long tag, @NotNull PredictionContext ctx, @NotNull SemanticContext sem) {
		if (ctx == PredictionContext.EMPTY_LOCAL && sem == SemanticContext.NONE) {
			return addFast(tag);
		}
		long[] tags = this.ctxTags;
		if (tags == null) {
			int cap = MIN_CAPACITY;
			tags = new long[cap];
			this.ctxTags = tags;
			this.ctxParents = new PredictionContext[cap];
			this.ctxSems = new SemanticContext[cap];
			this.ctxMask = cap - 1;
			this.ctxResizeAt = resizeThreshold(cap, false);
			this.ctxSize = 0;
		}
		final int m = this.ctxMask;
		final PredictionContext[] ps = this.ctxParents;
		final SemanticContext[] ss = this.ctxSems;
		int slot = mixWithContext(tag, ctx, sem) & m;
		long existing;
		while ((existing = tags[slot]) != 0L) {
			if (existing == tag
				&& (ps[slot] == ctx || ps[slot].equals(ctx))
				&& (ss[slot] == sem || ss[slot].equals(sem))) {
				return false;
			}
			slot = (slot + 1) & m;
		}
		if (ctxSize >= ctxResizeAt) {
			insertCtxAndRehash(slot, tag, ctx, sem);
			return true;
		}
		tags[slot] = tag;
		ps[slot] = ctx;
		ss[slot] = sem;
		ctxSize++;
		return true;
	}

	private static int mixWithContext(long tag, @NotNull PredictionContext ctx, @NotNull SemanticContext sem) {
		int h = mix64(tag) ^ (ctx.hashCode() * 0x9E3779B9) ^ sem.hashCode();
		return h ^ (h >>> 16);
	}

	private void insertCtxAndRehash(int slot, long tag, PredictionContext ctx, SemanticContext sem) {
		final long[] oldTags = this.ctxTags;
		final PredictionContext[] oldPs = this.ctxParents;
		final SemanticContext[] oldSs = this.ctxSems;
		final int oldCap = oldTags.length;
		final int newCap = growCapacityOrThrow(oldCap, ctxSize, MAX_CAPACITY, "ClosureVisitedSet");
		if (newCap == oldCap) {
			oldTags[slot] = tag;
			oldPs[slot] = ctx;
			oldSs[slot] = sem;
			ctxSize++;
			return;
		}
		final int newMask = newCap - 1;
		final long[] newTags = new long[newCap];
		final PredictionContext[] newPs = new PredictionContext[newCap];
		final SemanticContext[] newSs = new SemanticContext[newCap];
		for (int i = 0; i < oldCap; i++) {
			long t = oldTags[i];
			if (t != 0L) {
				PredictionContext p = oldPs[i];
				SemanticContext s = oldSs[i];
				int ns = mixWithContext(t, p, s) & newMask;
				while (newTags[ns] != 0L) {
					ns = (ns + 1) & newMask;
				}
				newTags[ns] = t;
				newPs[ns] = p;
				newSs[ns] = s;
			}
		}
		int ns = mixWithContext(tag, ctx, sem) & newMask;
		while (newTags[ns] != 0L) {
			ns = (ns + 1) & newMask;
		}
		newTags[ns] = tag;
		newPs[ns] = ctx;
		newSs[ns] = sem;
		ctxSize++;
		this.ctxTags = newTags;
		this.ctxParents = newPs;
		this.ctxSems = newSs;
		this.ctxMask = newMask;
		this.ctxResizeAt = resizeThreshold(newCap, false);
	}

	boolean isOversized(int maxCap) {
		return fastKeys.length > maxCap || (ctxTags != null && ctxTags.length > maxCap);
	}

	void clear() {
		if (assigned > 0) {
			final int cap = fastKeys.length;
			if (canSparseClear(cap)) {
				final long[] k = this.fastKeys;
				final int[] slots = this.usedSlots;
				for (int i = 0, uc = this.usedCount; i < uc; i++) {
					k[slots[i]] = 0L;
				}
				assigned = 0;
				usedCount = 0;
			}
			else if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
				this.fastKeys = new long[DEFAULT_MAX_RETAINED_CAPACITY];
				initMeta(DEFAULT_MAX_RETAINED_CAPACITY, false);
				finishDenseClear(DEFAULT_MAX_RETAINED_CAPACITY, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
			}
			else {
				Arrays.fill(fastKeys, 0L);
				finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
			}
		}
		else if (usedSlots != null) {
			usedCount = 0;
		}

		if (ctxSize > 0) {
			if (ctxTags.length > DEFAULT_MAX_RETAINED_CAPACITY) {
				ctxTags = null;
				ctxParents = null;
				ctxSems = null;
				ctxMask = 0;
				ctxResizeAt = 0;
			}
			else {
				Arrays.fill(ctxTags, 0L);
				Arrays.fill(ctxParents, null);
				Arrays.fill(ctxSems, null);
			}
			ctxSize = 0;
		}
	}
}
