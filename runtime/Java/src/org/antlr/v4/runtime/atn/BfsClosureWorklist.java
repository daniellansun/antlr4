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
 * Retained double-buffered BFS worklist and zero-allocation DAG-aware
 * fresh-return cycle guard for {@link EpsilonClosure} under
 * {@code !collectPredicates}.
 *
 * <p>Uses a tiny stamped per-closure return-state wave tracker
 * ({@link #recordQueuedReturnState} / {@link #isFreshReturnCycleGated}) so
 * {@code isFreshReturnCycle} short-circuits in O(1) whenever no
 * {@code returnState} has been queued across two distinct waves (eliminating
 * all context-depth traversal on non-left-recursive closures). When a repeated
 * return state does occur, two reusable stamped open-addressed identity tables
 * ({@link ContextIntTable}) with O(k) sparse key clearing avoid all per-query
 * heap allocations while remaining 100% exact across merged
 * {@link ArrayPredictionContext} DAGs.</p>
 *
 * <p>Package-private; never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class BfsClosureWorklist {
	private static final int RS_INITIAL_CAP = 32;
	private static final int RS_MAX_RETAINED_CAP = 1024;

	@Nullable
	private ATNConfigSet bufferA;
	@Nullable
	private ATNConfigSet bufferB;
	private int maxSourceCtxDepth = -1;

	// Stamped per-closure tracker of non-tail returnStates queued into `next` across waves.
	// Packs `(lastWave << 1) | seenInTwoDistinctWaves` into rsInfo; O(1) epoch reset via rsStamp++.
	@Nullable int[] rsKeys;
	@Nullable int[] rsInfo;
	@Nullable int[] rsStamps;
	int rsMask;
	int rsThreshold;
	int rsUsed;
	int rsStamp;
	boolean anyRepeatedReturnState;

	/** Depth cache stamped once per {@link #resetCallState()} across all waves of a single closure. */
	final ContextIntTable depthTable = new ContextIntTable();
	/** Hit-count cache stamped per {@link #isFreshReturnCycle} DAG query. */
	final ContextIntTable hitsTable = new ContextIntTable();

	/**
	 * Reusable stamped open-addressed identity map {@code PredictionContext -> int}
	 * (power-of-two capacity, 0.5 max load factor, zero boxing, O(1) epoch reset,
	 * and O(k) sparse key clearing on {@link #clearAndTrim()}).
	 */
	static final class ContextIntTable {
		static final int INITIAL_CAP = 32;
		static final int MAX_RETAINED_CAP = 1024;
		static final int MAX_SPARSE_TRACK = 64;
		static final int NOT_FOUND = -1;

		@Nullable PredictionContext[] keys;
		@Nullable int[] vals;
		@Nullable int[] stamps;
		@Nullable int[] usedSlots;
		int mask;
		int threshold;
		int usedCount;
		int trackedCount;
		int stamp;
		boolean dirty;

		private static int mixIdentity(@NotNull Object key) {
			int h = System.identityHashCode(key);
			return h ^ (h >>> 16);
		}

		private void alloc(int cap) {
			keys = new PredictionContext[cap];
			vals = new int[cap];
			stamps = new int[cap];
			mask = cap - 1;
			threshold = cap >>> 1;
			usedCount = 0;
			trackedCount = 0;
			if (stamp == 0) {
				stamp = 1;
			}
		}

		void advanceStamp() {
			usedCount = 0;
			if (stamps == null) {
				return;
			}
			int next = stamp + 1;
			if (next == 0) {
				Arrays.fill(stamps, 0);
				next = 1;
			}
			stamp = next;
		}

		int get(@NotNull PredictionContext key) {
			final PredictionContext[] kArr = keys;
			if (kArr == null) {
				return NOT_FOUND;
			}
			final int curStamp = stamp;
			final int[] sArr = stamps;
			final int m = mask;
			int slot = mixIdentity(key) & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					return vals[slot];
				}
				slot = (slot + 1) & m;
			}
			return NOT_FOUND;
		}

		void put(@NotNull PredictionContext key, int val) {
			if (keys == null) {
				alloc(INITIAL_CAP);
			}
			else if (usedCount >= threshold) {
				rehash();
			}
			final int curStamp = stamp;
			final PredictionContext[] kArr = keys;
			final int[] sArr = stamps;
			final int m = mask;
			int slot = mixIdentity(key) & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					vals[slot] = val;
					return;
				}
				slot = (slot + 1) & m;
			}
			if (kArr[slot] == null) {
				recordDirtySlot(slot);
			}
			kArr[slot] = key;
			vals[slot] = val;
			sArr[slot] = curStamp;
			usedCount++;
			dirty = true;
		}

		private void recordDirtySlot(int slot) {
			int tc = trackedCount;
			if (tc >= 0) {
				if (tc < MAX_SPARSE_TRACK) {
					int[] slots = usedSlots;
					if (slots == null) {
						slots = new int[MAX_SPARSE_TRACK];
						usedSlots = slots;
					}
					slots[tc] = slot;
					trackedCount = tc + 1;
				}
				else {
					trackedCount = -1;
				}
			}
		}

		private void rehash() {
			final PredictionContext[] oldKeys = keys;
			if (oldKeys.length >= OpenTableBase.MAX_CAPACITY) {
				throw new OutOfMemoryError("BfsClosureWorklist.ContextIntTable capacity exceeded");
			}
			final int[] oldVals = vals;
			final int[] oldStamps = stamps;
			final int oldStamp = stamp;
			final int newCap = oldKeys.length << 1;
			final PredictionContext[] newKeys = new PredictionContext[newCap];
			final int[] newVals = new int[newCap];
			final int[] newStamps = new int[newCap];
			final int newMask = newCap - 1;
			int copied = 0;
			for (int i = 0, n = oldKeys.length; i < n; i++) {
				if (oldStamps[i] == oldStamp) {
					PredictionContext k = oldKeys[i];
					int slot = mixIdentity(k) & newMask;
					while (newStamps[slot] == 1) {
						slot = (slot + 1) & newMask;
					}
					newKeys[slot] = k;
					newVals[slot] = oldVals[i];
					newStamps[slot] = 1;
					copied++;
				}
			}
			keys = newKeys;
			vals = newVals;
			stamps = newStamps;
			mask = newMask;
			threshold = newCap >>> 1;
			usedCount = copied;
			trackedCount = -1;
			stamp = 1;
		}

		void clearAndTrim() {
			usedCount = 0;
			if (!dirty) {
				trackedCount = 0;
				return;
			}
			dirty = false;
			if (keys.length > MAX_RETAINED_CAP) {
				keys = null;
				vals = null;
				stamps = null;
				usedSlots = null;
				mask = 0;
				threshold = 0;
				trackedCount = 0;
				stamp = 0;
			}
			else {
				if (trackedCount >= 0 && usedSlots != null) {
					final PredictionContext[] kArr = keys;
					final int[] slots = usedSlots;
					for (int i = 0, tc = trackedCount; i < tc; i++) {
						kArr[slots[i]] = null;
					}
				}
				else {
					Arrays.fill(keys, null);
				}
				trackedCount = 0;
				advanceStamp();
			}
		}

		boolean isOversized(int maxCap) {
			return keys != null && keys.length > maxCap;
		}
	}

	private static int mixInt(int x) {
		int h = x * 0x9E3779B9;
		return h ^ (h >>> 16);
	}

	private void allocRsTable(int cap) {
		rsKeys = new int[cap];
		rsInfo = new int[cap];
		rsStamps = new int[cap];
		rsMask = cap - 1;
		rsThreshold = cap >>> 1;
		rsUsed = 0;
		if (rsStamp == 0) {
			rsStamp = 1;
		}
	}

	private void advanceRsStamp() {
		rsUsed = 0;
		anyRepeatedReturnState = false;
		if (rsStamps == null) {
			return;
		}
		if (rsKeys.length > RS_MAX_RETAINED_CAP) {
			rsKeys = null;
			rsInfo = null;
			rsStamps = null;
			rsMask = 0;
			rsThreshold = 0;
			rsStamp = 0;
			return;
		}
		int next = rsStamp + 1;
		if (next == 0) {
			Arrays.fill(rsStamps, 0);
			next = 1;
		}
		rsStamp = next;
	}

	private void rehashRsTable() {
		final int[] oldKeys = rsKeys;
		if (oldKeys.length >= OpenTableBase.MAX_CAPACITY) {
			throw new OutOfMemoryError("BfsClosureWorklist return-state table capacity exceeded");
		}
		final int[] oldInfo = rsInfo;
		final int[] oldStamps = rsStamps;
		final int curStamp = rsStamp;
		final int newCap = oldKeys.length << 1;
		final int[] newKeys = new int[newCap];
		final int[] newInfo = new int[newCap];
		final int[] newStamps = new int[newCap];
		final int newMask = newCap - 1;
		int copied = 0;
		for (int i = 0, n = oldKeys.length; i < n; i++) {
			if (oldStamps[i] == curStamp) {
				int k = oldKeys[i];
				int slot = mixInt(k) & newMask;
				while (newStamps[slot] == 1) {
					slot = (slot + 1) & newMask;
				}
				newKeys[slot] = k;
				newInfo[slot] = oldInfo[i];
				newStamps[slot] = 1;
				copied++;
			}
		}
		rsKeys = newKeys;
		rsInfo = newInfo;
		rsStamps = newStamps;
		rsMask = newMask;
		rsThreshold = newCap >>> 1;
		rsUsed = copied;
		rsStamp = 1;
	}

	/**
	 * Records that a non-tail rule push with {@code returnState} was queued into
	 * the next BFS wave during {@code wave}. Sets {@link #anyRepeatedReturnState}
	 * as soon as any {@code returnState} is queued across two distinct waves.
	 */
	void recordQueuedReturnState(int returnState, int wave) {
		int[] stamps = rsStamps;
		if (stamps == null) {
			allocRsTable(RS_INITIAL_CAP);
			stamps = rsStamps;
		}
		else if (rsUsed >= rsThreshold) {
			rehashRsTable();
			stamps = rsStamps;
		}
		final int curStamp = rsStamp;
		final int m = rsMask;
		final int[] keys = rsKeys;
		int slot = mixInt(returnState) & m;
		while (stamps[slot] == curStamp) {
			if (keys[slot] == returnState) {
				int info = rsInfo[slot];
				if ((info & 1) == 0 && (info >>> 1) != wave) {
					rsInfo[slot] = (wave << 1) | 1;
					anyRepeatedReturnState = true;
				}
				return;
			}
			slot = (slot + 1) & m;
		}
		keys[slot] = returnState;
		rsInfo[slot] = wave << 1;
		stamps[slot] = curStamp;
		rsUsed++;
	}

	private boolean wasReturnStateRepeated(int returnState) {
		final int[] stamps = rsStamps;
		if (stamps == null) {
			return false;
		}
		final int curStamp = rsStamp;
		final int m = rsMask;
		final int[] keys = rsKeys;
		int slot = mixInt(returnState) & m;
		while (stamps[slot] == curStamp) {
			if (keys[slot] == returnState) {
				return (rsInfo[slot] & 1) != 0;
			}
			slot = (slot + 1) & m;
		}
		return false;
	}

	/**
	 * O(1)-gated entry point used by {@link EpsilonClosure} during BFS waves:
	 * a configuration at wave {@code w >= 2} can contain {@code >= 2} fresh
	 * occurrences of {@code returnState} strictly above wave 0 only if
	 * {@code returnState} was already queued into {@code next} in at least two
	 * distinct waves. Short-circuits in a single boolean read on all
	 * non-left-recursive closures without computing context depths.
	 */
	boolean isFreshReturnCycleGated(@Nullable ATNConfigSet sourceConfigs,
									@NotNull PredictionContext ctx,
									int returnState)
	{
		if (!anyRepeatedReturnState || !wasReturnStateRepeated(returnState)) {
			return false;
		}
		return isFreshReturnCycle(sourceConfigs, ctx, returnState);
	}

	void runWaves(@NotNull EpsilonClosure ec,
				  @NotNull ParserATNSimulator sim,
				  @NotNull ATNConfigSet sourceConfigs,
				  @NotNull ATNConfigSet configs,
				  @Nullable ATNStaticSummary summary,
				  boolean hasMoreContext,
				  @NotNull PredictionContextCache contextCache,
				  boolean treatEofAsEpsilon,
				  boolean direct)
	{
		final int hint = ATNConfigSet.scratchCapacity(sourceConfigs.size());
		ATNConfigSet current = sourceConfigs;
		ATNConfigSet next = prepareFirstNext(hint);
		boolean nextIsBufferA = true;
		int wave = 0;

		while (true) {
			ec.curIntermediate = next;
			ec.curBfsWave = wave;
			if (direct) {
				final ATNConfig[] arr = current.elementsArray();
				for (int i = 0, n = current.size(); i < n; i++) {
					ATNConfig cfg = arr[i];
					ATNState st = cfg.getState();
					PredictionContext ctx = cfg.getContext();
					if (!treatEofAsEpsilon) {
						if (st.pureLeaf) {
							configs.addTransformed(st, cfg, ctx, contextCache);
							continue;
						}
						if (summary != null && st.stateType != ATNState.RULE_STOP) {
							ATNStaticSummary.NoPredEpsilonSummary pec = ec.resolveEpochValidSummary(summary, st);
							if (pec != null && pec.epoch == sim.atn.structuralEpoch()) {
								ATNState singleAdd = pec.singleAdd;
								if (singleAdd != null) {
									configs.addTransformed(singleAdd, cfg, ctx, contextCache);
								}
								else {
									ATNState tailStop = ec.applyNoPredSummary(pec, ctx, cfg, 0);
									if (tailStop != null) {
										ec.walk(tailStop, ctx, cfg, 0, false);
									}
								}
								continue;
							}
						}
					}
					ec.walk(st, ctx, cfg, 0, false);
				}
			}
			else {
				for (int i = 0, n = current.size(); i < n; i++) {
					sim.closure(current.get(i), configs, next, ec.retainedBusy(), false, hasMoreContext, contextCache, 0, treatEofAsEpsilon);
				}
			}

			if (next.isEmpty()) {
				break;
			}
			wave++;
			current = next;
			next = swapNext(nextIsBufferA, hint);
			nextIsBufferA = !nextIsBufferA;
		}
	}

	@NotNull
	private ATNConfigSet prepareFirstNext(int hint) {
		if (bufferA == null) {
			bufferA = new ATNConfigSet(hint);
		}
		else {
			bufferA.clear();
		}
		return bufferA;
	}

	@NotNull
	private ATNConfigSet swapNext(boolean currentNextIsBufferA, int hint) {
		if (currentNextIsBufferA) {
			if (bufferB == null) {
				bufferB = new ATNConfigSet(hint);
			}
			else {
				bufferB.clear();
			}
			return bufferB;
		}
		bufferA.clear();
		return bufferA;
	}

	void resetCallState() {
		maxSourceCtxDepth = -1;
		advanceRsStamp();
		depthTable.advanceStamp();
	}

	void clearBuffers() {
		maxSourceCtxDepth = -1;
		advanceRsStamp();
		depthTable.clearAndTrim();
		hitsTable.clearAndTrim();
		if (bufferA != null) {
			bufferA.clear();
		}
		if (bufferB != null) {
			bufferB.clear();
		}
	}

	boolean isOversized(int maxCap) {
		return (bufferA != null && bufferA.isOversized(maxCap))
			|| (bufferB != null && bufferB.isOversized(maxCap))
			|| (rsKeys != null && rsKeys.length > maxCap)
			|| depthTable.isOversized(maxCap)
			|| hitsTable.isOversized(maxCap);
	}

	boolean hasIntermediateBuffers() {
		return bufferA != null;
	}

	@Nullable
	ATNConfigSet retainedBufferA() {
		return bufferA;
	}

	@Nullable
	ATNConfigSet retainedBufferB() {
		return bufferB;
	}

	boolean isRetainedBufferAEmpty() {
		return bufferA == null || bufferA.isEmpty();
	}

	/**
	 * Returns {@code true} iff pushing {@code returnState} onto {@code ctx}
	 * would create a third fresh occurrence of {@code returnState} strictly
	 * above the maximum depth present in {@code sourceConfigs} at wave 0.
	 *
	 * <p>Handles both {@link SingletonPredictionContext} chains and merged
	 * {@link ArrayPredictionContext} DAGs with zero per-query allocation,
	 * guaranteeing termination on direct, indirect, and mutual left-recursive
	 * ATNs without dropping second-entry nullable follows.</p>
	 */
	boolean isFreshReturnCycle(@Nullable ATNConfigSet sourceConfigs,
							   @NotNull PredictionContext ctx,
							   int returnState)
	{
		if (ctx.isEmpty()) {
			return false;
		}
		int maxSrc = maxSourceCtxDepth;
		if (maxSrc < 0) {
			maxSrc = computeMaxSourceContextDepth(sourceConfigs);
			maxSourceCtxDepth = maxSrc;
		}

		// Zero-allocation fast path for SingletonPredictionContext prefixes.
		int prefixLen = 0;
		PredictionContext cur = ctx;
		while (cur instanceof SingletonPredictionContext) {
			prefixLen++;
			cur = ((SingletonPredictionContext) cur).parent;
		}
		if (cur == null || cur.isEmpty()) {
			int fresh = prefixLen - maxSrc;
			if (fresh < 2) {
				return false;
			}
			int hits = 0;
			PredictionContext scan = ctx;
			for (int i = 0; i < fresh; i++) {
				SingletonPredictionContext spc = (SingletonPredictionContext) scan;
				if (spc.returnState == returnState && ++hits >= 2) {
					return true;
				}
				scan = spc.parent;
			}
			return false;
		}

		// General DAG path when an ArrayPredictionContext is reachable:
		// reuse depthTable across the entire closure and short-circuit before touching hitsTable.
		int tailDepth = computeNodeDepth(cur);
		int fresh = prefixLen + tailDepth - maxSrc;
		if (fresh < 2) {
			return false;
		}
		int prefixFresh = prefixLen < fresh ? prefixLen : fresh;
		int prefixHits = 0;
		if (prefixFresh > 0) {
			PredictionContext scan = ctx;
			for (int i = 0; i < prefixFresh; i++) {
				SingletonPredictionContext spc = (SingletonPredictionContext) scan;
				if (spc.returnState == returnState && ++prefixHits >= 2) {
					return true;
				}
				scan = spc.parent;
			}
		}
		if (tailDepth <= maxSrc) {
			return false;
		}
		hitsTable.advanceStamp();
		return prefixHits + computeMaxFreshHits(cur, returnState, maxSrc) >= 2;
	}

	private int computeMaxSourceContextDepth(@Nullable ATNConfigSet source) {
		if (source == null) {
			return 0;
		}
		int max = 0;
		PredictionContext prev = null;
		ATNConfig[] arr = source.elementsArray();
		for (int i = 0, n = source.size(); i < n; i++) {
			PredictionContext c = arr[i].getContext();
			if (c == null || c == prev || c.isEmpty()) {
				continue;
			}
			prev = c;
			int d = 0;
			PredictionContext scan = c;
			while (scan instanceof SingletonPredictionContext) {
				d++;
				scan = ((SingletonPredictionContext) scan).parent;
			}
			if (scan != null && !scan.isEmpty()) {
				d += computeNodeDepth(scan);
			}
			if (d > max) {
				max = d;
			}
		}
		return max;
	}

	private int computeNodeDepth(@Nullable PredictionContext ctx) {
		if (ctx == null || ctx.isEmpty()) {
			return 0;
		}
		int cached = depthTable.get(ctx);
		if (cached != ContextIntTable.NOT_FOUND) {
			return cached;
		}
		// Peel consecutive SingletonPredictionContext links iteratively to stay O(1) stack on deep chains.
		int prefix = 0;
		PredictionContext tail = ctx;
		while (tail instanceof SingletonPredictionContext) {
			int tailCached = depthTable.get(tail);
			if (tailCached != ContextIntTable.NOT_FOUND) {
				int res = prefix + tailCached;
				depthTable.put(ctx, res);
				return res;
			}
			prefix++;
			tail = ((SingletonPredictionContext) tail).parent;
		}
		int tailDepth = 0;
		if (tail instanceof ArrayPredictionContext) {
			int arrCached = depthTable.get(tail);
			if (arrCached != ContextIntTable.NOT_FOUND) {
				tailDepth = arrCached;
			}
			else {
				ArrayPredictionContext apc = (ArrayPredictionContext) tail;
				int maxChild = 0;
				int[] rss = apc.returnStates;
				PredictionContext[] parents = apc.parents;
				for (int i = 0; i < rss.length; i++) {
					if (rss[i] == PredictionContext.EMPTY_FULL_STATE_KEY) {
						continue;
					}
					int cd = 1 + computeNodeDepth(parents[i]);
					if (cd > maxChild) {
						maxChild = cd;
					}
				}
				tailDepth = maxChild;
				depthTable.put(tail, tailDepth);
			}
		}
		int total = prefix + tailDepth;
		depthTable.put(ctx, total);
		return total;
	}

	private int computeMaxFreshHits(@Nullable PredictionContext ctx, int returnState, int maxSrc) {
		if (ctx == null || ctx.isEmpty()) {
			return 0;
		}
		int d = computeNodeDepth(ctx);
		if (d <= maxSrc) {
			return 0;
		}
		int cached = hitsTable.get(ctx);
		if (cached != ContextIntTable.NOT_FOUND) {
			return cached;
		}

		// Iteratively peel singleton links strictly above maxSrc.
		int hits = 0;
		PredictionContext cur = ctx;
		int curDepth = d;
		while (cur instanceof SingletonPredictionContext && curDepth > maxSrc) {
			int curCached = hitsTable.get(cur);
			if (curCached != ContextIntTable.NOT_FOUND) {
				int res = hits + curCached;
				if (res > 2) {
					res = 2;
				}
				hitsTable.put(ctx, res);
				return res;
			}
			SingletonPredictionContext spc = (SingletonPredictionContext) cur;
			if (spc.returnState == returnState && ++hits >= 2) {
				hitsTable.put(ctx, 2);
				return 2;
			}
			cur = spc.parent;
			curDepth--;
		}

		int tailHits = (cur instanceof ArrayPredictionContext && curDepth > maxSrc)
			? computeArrayFreshHits((ArrayPredictionContext) cur, returnState, maxSrc)
			: 0;

		int total = hits + tailHits;
		if (total > 2) {
			total = 2;
		}
		hitsTable.put(ctx, total);
		return total;
	}

	private int computeArrayFreshHits(@NotNull ArrayPredictionContext apc, int returnState, int maxSrc) {
		int arrCached = hitsTable.get(apc);
		if (arrCached != ContextIntTable.NOT_FOUND) {
			return arrCached;
		}
		int[] rss = apc.returnStates;
		PredictionContext[] parents = apc.parents;
		int best = 0;
		for (int i = 0; i < rss.length; i++) {
			if (rss[i] == PredictionContext.EMPTY_FULL_STATE_KEY) {
				continue;
			}
			PredictionContext parent = parents[i];
			int branchDepth = 1 + computeNodeDepth(parent);
			if (branchDepth <= maxSrc) {
				continue;
			}
			int h = (rss[i] == returnState ? 1 : 0)
				+ computeMaxFreshHits(parent, returnState, maxSrc);
			if (h > best) {
				best = h;
				if (best >= 2) {
					best = 2;
					break;
				}
			}
		}
		hitsTable.put(apc, best);
		return best;
	}
}
