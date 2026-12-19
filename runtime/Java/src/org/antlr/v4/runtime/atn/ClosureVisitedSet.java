/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Unified open-addressed cycle/deduplication set for {@link EpsilonClosure},
 * extending {@link OpenTableBase} so all hashing, load-factor sizing, OOM
 * sentinel guards, sparse O(k) clear, and dense shrink policy live in one place.
 *
 * <p>Handles both {@code (EMPTY_LOCAL, SemanticContext.NONE)} keys in
 * {@code fastKeys} and arbitrary {@code (PredictionContext, SemanticContext)}
 * keys in {@code ctxTags}/{@code ctxParents}/lazy {@code ctxSems}, with
 * slot-tracked O(k) sparse clearing on both tables.</p>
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
	static final int KIND_RULE_PUSH = 3;

	private long[] fastKeys;

	// Lazily allocated secondary OpenTableBase tables for non-(EMPTY_LOCAL, NONE) keys
	// and non-tail BFS return-state wave tracking.
	@Nullable CtxVisitedTable ctxTable;
	@Nullable ReturnStateTable rsTable;
	boolean anyRepeatedReturnState;

	ClosureVisitedSet(int expectedElements) {
		int cap = capacityFor(expectedElements, false, MAX_CAPACITY);
		this.fastKeys = new long[cap];
		initMeta(cap, false);
		finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
	}

	/**
	 * Packs {@code (stateNumber, alt, flags, kind)} into a strictly non-zero
	 * 64-bit key.
	 */
	static long packKey(int stateNumber, int alt, int flags, int kind) {
		return NON_ZERO_BIT
			| (((long) stateNumber) << 31)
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
			resizeAt = oldCap - 1;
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
	 * Inserts a cycle-guard or rule-push key carrying an arbitrary
	 * {@link PredictionContext} and {@link SemanticContext} without allocating
	 * an {@link ATNConfig}.
	 *
	 * @return {@code true} if newly inserted; {@code false} if already present
	 */
	boolean addWithContext(long tag, @NotNull PredictionContext ctx, @NotNull SemanticContext sem) {
		final boolean isNoneSem = (sem == SemanticContext.NONE);
		if (ctx == PredictionContext.EMPTY_LOCAL && isNoneSem) {
			return addFast(tag);
		}
		CtxVisitedTable ct = this.ctxTable;
		if (ct == null) {
			ct = new CtxVisitedTable();
			this.ctxTable = ct;
		}
		return ct.add(tag, ctx, sem, isNoneSem);
	}

	void resetReturnStates() {
		anyRepeatedReturnState = false;
		if (rsTable != null) {
			rsTable.reset();
		}
	}

	/**
	 * Records that a non-tail rule push with {@code returnState} was queued into
	 * the next BFS wave during {@code wave}. Sets {@link #anyRepeatedReturnState}
	 * as soon as any {@code returnState} is queued across two distinct waves.
	 */
	void recordQueuedReturnState(int returnState, int wave) {
		ReturnStateTable rt = rsTable;
		if (rt == null) {
			rt = ensureReturnStateTable();
		}
		if (rt.record(returnState, wave)) {
			anyRepeatedReturnState = true;
		}
	}

	private ReturnStateTable ensureReturnStateTable() {
		ReturnStateTable rt = new ReturnStateTable();
		rsTable = rt;
		return rt;
	}

	boolean wasReturnStateRepeated(int returnState) {
		ReturnStateTable rt = rsTable;
		return rt != null && rt.wasRepeated(returnState);
	}

	boolean isOversized(int maxCap) {
		return fastKeys.length > maxCap
			|| (ctxTable != null && ctxTable.tags.length > maxCap)
			|| (rsTable != null && rsTable.keys.length > maxCap);
	}

	void clear() {
		if (shouldShrinkOnDenseClear(fastKeys.length, DEFAULT_MAX_RETAINED_CAPACITY)) {
			this.fastKeys = new long[DEFAULT_MAX_RETAINED_CAPACITY];
			initMeta(DEFAULT_MAX_RETAINED_CAPACITY, false);
			finishDenseClear(DEFAULT_MAX_RETAINED_CAPACITY, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
		}
		else if (this.assigned > 0) {
			if (canSparseClear(fastKeys.length)) {
				final long[] k = this.fastKeys;
				final int[] slots = this.usedSlots;
				for (int i = 0, n = this.usedCount; i < n; i++) {
					k[slots[i]] = 0L;
				}
				this.assigned = 0;
				this.usedCount = 0;
			}
			else {
				Arrays.fill(fastKeys, 0L);
				finishDenseClear(fastKeys.length, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
			}
		}
		anyRepeatedReturnState = false;
		if (rsTable != null) {
			if (shouldShrinkOnDenseClear(rsTable.keys.length, DEFAULT_MAX_RETAINED_CAPACITY)) {
				rsTable = null;
			}
			else {
				rsTable.reset();
			}
		}
		if (ctxTable != null && ctxTable.clearAndShouldDrop()) {
			ctxTable = null;
		}
	}

	/** Secondary {@link OpenTableBase} table storing {@code (tag, ctx, sem)} keys. */
	static final class CtxVisitedTable extends OpenTableBase {
		private static final int CTX_SPARSE_TRACK = 256;
		long[] tags;
		PredictionContext[] parents;
		@Nullable SemanticContext[] sems;
		boolean hasNonNoneSem;

		CtxVisitedTable() {
			this.tags = new long[MIN_CAPACITY];
			this.parents = new PredictionContext[MIN_CAPACITY];
			initMeta(MIN_CAPACITY, false);
			finishDenseClear(MIN_CAPACITY, MIN_CAPACITY, 32);
		}

		private static int mixWithContext(long tag, @NotNull PredictionContext ctx, int semHash) {
			int h = mix64(tag) ^ (ctx.cachedHashCode * 0x9E3779B9) ^ semHash;
			return h ^ (h >>> 16);
		}

		private static boolean matchesEntry(@NotNull PredictionContext ec, @NotNull PredictionContext ctx,
											@Nullable SemanticContext[] ss, int slot,
											@NotNull SemanticContext sem, boolean isNoneSem) {
			if (ec != ctx && (ec.cachedHashCode != ctx.cachedHashCode || !ec.equals(ctx))) {
				return false;
			}
			if (isNoneSem) {
				return ss == null || ss[slot] == null;
			}
			SemanticContext es = ss != null ? ss[slot] : null;
			return es == sem || (es != null && es.equals(sem));
		}

		private static void placeEntry(long[] dstTags, PredictionContext[] dstPs, @Nullable SemanticContext[] dstSs,
									   int dstMask, long tag, @NotNull PredictionContext ctx,
									   @Nullable SemanticContext sem) {
			int sh = sem == null ? 1 : sem.hashCode();
			int ns = mixWithContext(tag, ctx, sh) & dstMask;
			while (dstTags[ns] != 0L) {
				ns = (ns + 1) & dstMask;
			}
			dstTags[ns] = tag;
			dstPs[ns] = ctx;
			if (sem != null) {
				dstSs[ns] = sem;
			}
		}

		boolean add(long tag, @NotNull PredictionContext ctx, @NotNull SemanticContext sem, boolean isNoneSem) {
			final int m = this.mask;
			final long[] tags = this.tags;
			final PredictionContext[] ps = this.parents;
			SemanticContext[] ss = this.sems;
			int slot = mixWithContext(tag, ctx, isNoneSem ? 1 : sem.hashCode()) & m;
			long existing;
			while ((existing = tags[slot]) != 0L) {
				if (existing == tag && matchesEntry(ps[slot], ctx, ss, slot, sem, isNoneSem)) {
					return false;
				}
				slot = (slot + 1) & m;
			}
			if (assigned >= resizeAt) {
				rehash(slot, tag, ctx, sem, isNoneSem);
				return true;
			}
			tags[slot] = tag;
			ps[slot] = ctx;
			if (!isNoneSem) {
				if (ss == null) {
					ss = new SemanticContext[tags.length];
					this.sems = ss;
				}
				ss[slot] = sem;
				this.hasNonNoneSem = true;
			}
			assigned++;
			recordUsedSlotGrowable(slot, CTX_SPARSE_TRACK);
			return true;
		}

		private void rehash(int slot, long tag, @NotNull PredictionContext ctx, @NotNull SemanticContext sem, boolean isNoneSem) {
			disableTracking();
			final long[] oldTags = this.tags;
			final PredictionContext[] oldPs = this.parents;
			final SemanticContext[] oldSs = this.sems;
			final int oldCap = oldTags.length;
			final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "ClosureVisitedSet.CtxVisitedTable");
			if (newCap == oldCap) {
				oldTags[slot] = tag;
				oldPs[slot] = ctx;
				if (!isNoneSem) {
					SemanticContext[] ss = oldSs != null ? oldSs : (this.sems = new SemanticContext[oldCap]);
					ss[slot] = sem;
					this.hasNonNoneSem = true;
				}
				assigned++;
				resizeAt = oldCap - 1;
				return;
			}
			final int newMask = newCap - 1;
			final long[] newTags = new long[newCap];
			final PredictionContext[] newPs = new PredictionContext[newCap];
			final boolean needSems = this.hasNonNoneSem || !isNoneSem;
			final SemanticContext[] newSs = needSems ? new SemanticContext[newCap] : null;
			for (int i = 0; i < oldCap; i++) {
				long t = oldTags[i];
				if (t != 0L) {
					placeEntry(newTags, newPs, newSs, newMask, t, oldPs[i], oldSs != null ? oldSs[i] : null);
				}
			}
			placeEntry(newTags, newPs, newSs, newMask, tag, ctx, isNoneSem ? null : sem);
			if (!isNoneSem) {
				this.hasNonNoneSem = true;
			}
			this.tags = newTags;
			this.parents = newPs;
			this.sems = newSs;
			initMeta(newCap, false);
			assigned++;
		}

		boolean clearAndShouldDrop() {
			if (assigned == 0) {
				return false;
			}
			final int cap = tags.length;
			if (canSparseClearFactor(cap, cap >= MIN_TRACK_TABLE_LEN ? 2 : SPARSE_CLEAR_CAPACITY_FACTOR)) {
				final long[] ts = this.tags;
				final PredictionContext[] ps = this.parents;
				final int[] slots = this.usedSlots;
				if (hasNonNoneSem) {
					final SemanticContext[] ss = this.sems;
					for (int i = 0, uc = this.usedCount; i < uc; i++) {
						int s = slots[i];
						ts[s] = 0L;
						ps[s] = null;
						ss[s] = null;
					}
					hasNonNoneSem = false;
				}
				else {
					for (int i = 0, uc = this.usedCount; i < uc; i++) {
						int s = slots[i];
						ts[s] = 0L;
						ps[s] = null;
					}
				}
				usedCount = 0;
				assigned = 0;
				return false;
			}
			if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
				return true;
			}
			Arrays.fill(tags, 0L);
			Arrays.fill(parents, null);
			if (hasNonNoneSem) {
				Arrays.fill(sems, null);
				hasNonNoneSem = false;
			}
			finishDenseClear(cap, MIN_CAPACITY, 32);
			return false;
		}
	}

	/** Stamped table tracking non-tail return states across BFS waves (40 B JOL; no sparse-slot fields). */
	static final class ReturnStateTable {
		private static final int INITIAL_CAP = 32;
		int[] keys;
		int[] info;
		int[] stamps;
		int assigned;
		int mask;
		int resizeAt;
		int stamp;

		ReturnStateTable() {
			this.keys = new int[INITIAL_CAP];
			this.info = new int[INITIAL_CAP];
			this.stamps = new int[INITIAL_CAP];
			this.mask = INITIAL_CAP - 1;
			this.resizeAt = OpenTableBase.resizeThreshold(INITIAL_CAP, true);
			this.stamp = 1;
		}

		void reset() {
			if (assigned > 0) {
				assigned = 0;
				stamp = OpenTableBase.nextStamp(stamp, stamps);
			}
		}

		private void insertAndRehash(int slot, int returnState, int wave) {
			final int[] oldKeys = keys;
			final int oldCap = oldKeys.length;
			final int newCap = OpenTableBase.growCapacityOrThrow(
				oldCap, assigned, OpenTableBase.MAX_CAPACITY, "ClosureVisitedSet.ReturnStateTable");
			if (newCap == oldCap) {
				oldKeys[slot] = returnState;
				info[slot] = wave << 1;
				stamps[slot] = stamp;
				assigned++;
				resizeAt = oldCap - 1;
				return;
			}
			final int[] oldInfo = info;
			final int[] oldStamps = stamps;
			final int curStamp = stamp;
			final int[] newKeys = new int[newCap];
			final int[] newInfo = new int[newCap];
			final int[] newStamps = new int[newCap];
			final int newMask = newCap - 1;
			int copied = 0;
			for (int i = 0; i < oldCap; i++) {
				if (oldStamps[i] == curStamp) {
					int k = oldKeys[i];
					int ns = OpenTableBase.mix32(k) & newMask;
					while (newStamps[ns] == 1) {
						ns = (ns + 1) & newMask;
					}
					newKeys[ns] = k;
					newInfo[ns] = oldInfo[i];
					newStamps[ns] = 1;
					copied++;
				}
			}
			int ns = OpenTableBase.mix32(returnState) & newMask;
			while (newStamps[ns] == 1) {
				ns = (ns + 1) & newMask;
			}
			newKeys[ns] = returnState;
			newInfo[ns] = wave << 1;
			newStamps[ns] = 1;
			keys = newKeys;
			info = newInfo;
			stamps = newStamps;
			mask = newMask;
			resizeAt = OpenTableBase.resizeThreshold(newCap, true);
			assigned = copied + 1;
			stamp = 1;
		}

		boolean record(int returnState, int wave) {
			final int curStamp = stamp;
			final int m = mask;
			final int[] ks = keys;
			final int[] sts = stamps;
			int slot = OpenTableBase.mix32(returnState) & m;
			while (sts[slot] == curStamp) {
				if (ks[slot] == returnState) {
					int curInfo = info[slot];
					if ((curInfo & 1) == 0 && (curInfo >>> 1) != wave) {
						info[slot] = (wave << 1) | 1;
						return true;
					}
					return false;
				}
				slot = (slot + 1) & m;
			}
			if (assigned >= resizeAt) {
				insertAndRehash(slot, returnState, wave);
				return false;
			}
			ks[slot] = returnState;
			info[slot] = wave << 1;
			sts[slot] = curStamp;
			assigned++;
			return false;
		}

		boolean wasRepeated(int returnState) {
			final int curStamp = stamp;
			final int m = mask;
			final int[] ks = keys;
			final int[] sts = stamps;
			int slot = OpenTableBase.mix32(returnState) & m;
			while (sts[slot] == curStamp) {
				if (ks[slot] == returnState) {
					return (info[slot] & 1) != 0;
				}
				slot = (slot + 1) & m;
			}
			return false;
		}
	}
}
