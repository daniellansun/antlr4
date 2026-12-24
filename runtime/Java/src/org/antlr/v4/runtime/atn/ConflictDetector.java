/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.BitSet;

/**
 * Package-private O(n) zero-sort conflict detector for {@link ATNConfigSet}.
 *
 * <p>
 * Implements Sam Harwell's exact conflict definition: a configuration set
 * {@code C} (with {@code |C| > 1} and no unique alternative) is conflicted iff
 * every represented {@link ATNState#getNonStopStateNumber() non-stop state}
 * {@code s} contains at least one configuration predicting {@code minAlt} and
 * for every {@code (s, a)} with {@code a != minAlt}, the joined context
 * {@code M = join(contexts(s, minAlt))} subsumes every context {@code c} of
 * {@code (s, a)} (by the join-semilattice axiom
 * {@code M join (A join B) = M <=> M join A = M && M join B = M}).</p>
 *
 * <p>
 * <strong>PERF:</strong> Fast-paths 2-config sets with zero table touches,
 * reads {@link ATNConfigSet#elementsArray()} directly, tests context
 * subsumption via zero-allocation read-only {@link PredictionContext#subsumes}
 * before ever allocating joins, and skips exactness verification when
 * {@code computeExact} is {@code false} (transient full-context LL without
 * ambiguity reporting or {@link PredictionMode#LL_EXACT_AMBIG_DETECTION}).</p>
 *
 * <p>
 * <strong>Ownership:</strong> Owned per {@link ParserATNSimulator} or rented
 * from a bounded thread-local pool for a single prediction. Scratch arrays are
 * lazily allocated and sparsely cleared in {@code finally} so no
 * {@link PredictionContext} references are retained across calls.</p>
 *
 * <p>Not part of any {@code public} or {@code protected} API.</p>
 */
final class ConflictDetector {

	private static final int INITIAL_CAPACITY = 32;

	private int[] stateKeys;
	private PredictionContext[] minAltCtx;
	private long[] stateAltMask;
	private int[] usedSlots;

	/**
	 * Convenience one-shot entry point for same-package tests (allocates a
	 * fresh detector instance so concurrent tests never share mutable scratch).
	 */
	@Nullable
	static ConflictInfo detectOnce(@NotNull ATNConfigSet configset,
								   @Nullable PredictionContextCache contextCache)
	{
		return new ConflictDetector().detect(configset, contextCache, true);
	}

	boolean isOversized() {
		return stateKeys != null && stateKeys.length > 4096;
	}

	private void ensureTable(int requiredSlots) {
		int cap = INITIAL_CAPACITY;
		while (cap < requiredSlots && cap < (1 << 30)) {
			cap <<= 1;
		}
		if (stateKeys == null || stateKeys.length < cap) {
			stateKeys = new int[cap];
			minAltCtx = new PredictionContext[cap];
			stateAltMask = new long[cap];
			usedSlots = new int[cap];
		}
	}

	@Nullable
	ConflictInfo detect(@NotNull ATNConfigSet configset,
						@Nullable PredictionContextCache contextCache)
	{
		return detect(configset, contextCache, true);
	}

	/**
	 * Detects whether {@code configset} represents an ATN conflict.
	 *
	 * @param configset the configuration set to inspect
	 * @param contextCache prediction-context cache (or {@code null} for uncached)
	 * @param computeExact whether {@link ConflictInfo#isExact()} must be computed
	 * @return a {@link ConflictInfo} if conflicted, or {@code null} otherwise
	 */
	@Nullable
	ConflictInfo detect(@NotNull ATNConfigSet configset,
						@Nullable PredictionContextCache contextCache,
						boolean computeExact)
	{
		final int configCnt = configset.size();
		if (configset.getUniqueAlt() != ATN.INVALID_ALT_NUMBER || configCnt <= 1) {
			return null;
		}

		final ATNConfig[] arr = configset.elementsArray();
		if (configCnt == 2) {
			return detectTwo(arr[0], arr[1], configset, contextCache, computeExact);
		}

		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}

		// Pass 0: find global minimum alternative across all configs.
		int minAlt = Integer.MAX_VALUE;
		for (int i = 0; i < configCnt; i++) {
			int alt = arr[i].getAlt();
			if (alt < minAlt) {
				minAlt = alt;
				if (minAlt == 1) {
					break;
				}
			}
		}

		// Open-addressed table sized for <= 0.5 load factor (worst case: every
		// config has a distinct non-stop state).
		final int required = configCnt <= (1 << 29) ? (configCnt << 1) : configCnt;
		ensureTable(required);

		final int[] keys = stateKeys;
		final PredictionContext[] minCtxs = minAltCtx;
		final long[] altMasks = stateAltMask;
		final int[] slots = usedSlots;
		final int mask = keys.length - 1;
		final boolean minAltInMask = (minAlt & ~63) == 0;
		final long minAltBit = minAltInMask ? (1L << minAlt) : 0L;

		int stateCount = 0;
		int firstOtherIdx = -1;
		boolean sawStopState = false;
		boolean overflowAlt = !minAltInMask;

		try {
			// Pass 1: insert ONLY alt == minAlt configs so every occupied slot
			// strictly satisfies minCtxs[slot] != null (empty-slot sentinel).
			for (int i = 0; i < configCnt; i++) {
				ATNConfig c = arr[i];
				if (c.getAlt() != minAlt) {
					if (firstOtherIdx < 0) {
						firstOtherIdx = i;
					}
					continue;
				}
				int stateKey = c.getState().getNonStopStateNumber();
				if (stateKey == -1) {
					sawStopState = true;
				}
				PredictionContext cCtx = c.getContext();
				int slot = OpenTableBase.mix32(stateKey) & mask;
				while (true) {
					PredictionContext existing = minCtxs[slot];
					if (existing == null) {
						keys[slot] = stateKey;
						minCtxs[slot] = cCtx;
						altMasks[slot] = minAltBit;
						slots[stateCount++] = slot;
						break;
					}
					if (keys[slot] == stateKey) {
						if (existing != cCtx) {
							minCtxs[slot] = contextCache.join(existing, cCtx);
						}
						break;
					}
					slot = (slot + 1) & mask;
				}
			}

			if (stateCount == 0 || firstOtherIdx < 0) {
				return null;
			}

			// Production addDFAState always passes a writable base ATNConfigSet;
			// read-only sets and custom subclasses (e.g. OrderedATNConfigSet) may
			// retain duplicate (nonStopState, alt) entries outside unmerged.
			final boolean hasDuplicates = computeExact && (configset.isReadOnly()
				|| configset.getClass() != ATNConfigSet.class
				|| configset.hasUnmerged()
				|| sawStopState);
			boolean exact = computeExact && !configset.getDipsIntoOuterContext();
			boolean needsExactVerify = false;

			// Pass 2: check all alt != minAlt configs for missing minAlt states,
			// context subsumption, per-state alt bitmasks, and exactness.
			for (int i = firstOtherIdx; i < configCnt; i++) {
				ATNConfig c = arr[i];
				int alt = c.getAlt();
				if (alt == minAlt) {
					continue;
				}
				int stateKey = c.getState().getNonStopStateNumber();
				int slot = OpenTableBase.mix32(stateKey) & mask;
				PredictionContext minCtx;
				while (true) {
					minCtx = minCtxs[slot];
					if (minCtx == null) {
						// State lacks minAlt -> cannot be conflicted.
						return null;
					}
					if (keys[slot] == stateKey) {
						break;
					}
					slot = (slot + 1) & mask;
				}

				if ((alt & ~63) == 0) {
					altMasks[slot] |= (1L << alt);
				}
				else {
					overflowAlt = true;
				}

				PredictionContext cCtx = c.getContext();
				if (cCtx != minCtx) {
					if (minCtx != PredictionContext.EMPTY_LOCAL) {
						int sub = PredictionContext.subsumes(minCtx, cCtx);
						if (sub == 0) {
							return null;
						}
						if (sub < 0) {
							PredictionContext joined = contextCache.join(minCtx, cCtx);
							if (joined != minCtx
								&& (joined.hashCode() != minCtx.hashCode() || !minCtx.equals(joined))) {
								return null;
							}
						}
					}
					if (exact) {
						if (!hasDuplicates) {
							if (minCtx.hashCode() != cCtx.hashCode() || !minCtx.equals(cCtx)) {
								exact = false;
							}
						}
						else {
							needsExactVerify = true;
						}
					}
				}
			}

			// Check represented-alternatives equality across ALL states (including
			// the last state, fixing the latent omission in prior sorting walks).
			if (exact && !overflowAlt) {
				final long expectedMask = altMasks[slots[0]];
				for (int k = 1; k < stateCount; k++) {
					if (altMasks[slots[k]] != expectedMask) {
						exact = false;
						break;
					}
				}
			}

			// Build conflicted alternatives BitSet only now that conflict is confirmed.
			BitSet alts = new BitSet();
			if (!overflowAlt) {
				long unionMask = 0L;
				for (int k = 0; k < stateCount; k++) {
					unionMask |= altMasks[slots[k]];
				}
				while (unionMask != 0L) {
					int bit = Long.numberOfTrailingZeros(unionMask);
					alts.set(bit);
					unionMask &= (unionMask - 1L);
				}
			}
			else {
				for (int i = 0; i < configCnt; i++) {
					alts.set(arr[i].getAlt());
				}
			}

			if (exact && (overflowAlt || needsExactVerify)) {
				exact = verifyExactSlow(arr, configCnt, contextCache, minAlt, firstOtherIdx, stateCount, mask, overflowAlt);
			}

			return new ConflictInfo(alts, exact);
		}
		finally {
			for (int k = 0; k < stateCount; k++) {
				minCtxs[slots[k]] = null;
			}
		}
	}

	/**
	 * Zero-table fast path for 2-config sets: exits in a few instructions when
	 * the two configs reside in distinct non-stop states or fail zero-alloc
	 * {@link PredictionContext#subsumes}.
	 */
	@Nullable
	private static ConflictInfo detectTwo(@NotNull ATNConfig c0,
										  @NotNull ATNConfig c1,
										  @NotNull ATNConfigSet configset,
										  @Nullable PredictionContextCache contextCache,
										  boolean computeExact)
	{
		final int a0 = c0.getAlt();
		final int a1 = c1.getAlt();
		if (a0 == a1) {
			return null;
		}
		if (c0.getState().getNonStopStateNumber() != c1.getState().getNonStopStateNumber()) {
			return null;
		}
		final PredictionContext minCtx;
		final PredictionContext otherCtx;
		if (a0 < a1) {
			minCtx = c0.getContext();
			otherCtx = c1.getContext();
		}
		else {
			minCtx = c1.getContext();
			otherCtx = c0.getContext();
		}
		boolean exact = computeExact && !configset.getDipsIntoOuterContext();
		if (minCtx != otherCtx) {
			if (minCtx != PredictionContext.EMPTY_LOCAL) {
				int sub = PredictionContext.subsumes(minCtx, otherCtx);
				if (sub == 0) {
					return null;
				}
				if (sub < 0) {
					PredictionContextCache cache = contextCache != null ? contextCache : PredictionContextCache.UNCACHED;
					PredictionContext joined = cache.join(minCtx, otherCtx);
					if (joined != minCtx
						&& (joined.hashCode() != minCtx.hashCode() || !minCtx.equals(joined))) {
						return null;
					}
				}
			}
			if (exact && (minCtx.hashCode() != otherCtx.hashCode() || !minCtx.equals(otherCtx))) {
				exact = false;
			}
		}
		BitSet alts = new BitSet();
		alts.set(a0);
		alts.set(a1);
		return new ConflictInfo(alts, exact);
	}

	/**
	 * Cold exactness verifier used only when {@code alt >= 64}
	 * or when multiple configs share a {@code (nonStopState, alt)} pair (stop
	 * states, custom subclasses, or unmerged semantic-context configs). Joins all contexts per
	 * {@code (slot, alt)} and verifies both identical represented alt sets
	 * across every state (when {@code overflowAlt}) and exact joined-context
	 * equality with {@code minAlt}.
	 */
	private boolean verifyExactSlow(@NotNull ATNConfig[] arr,
									int configCnt,
									@NotNull PredictionContextCache contextCache,
									int minAlt,
									int firstOtherIdx,
									int stateCount,
									int mask,
									boolean overflowAlt)
	{
		final int[] keys = stateKeys;
		final PredictionContext[] minCtxs = minAltCtx;
		final int[] slots = usedSlots;

		OpenLongObjectMap<PredictionContext> joinedBySlotAlt = new OpenLongObjectMap<>(configCnt);
		BitSet[] stateAlts = null;
		ClearableIntObjectHashMap<BitSet> slotToAlts = null;
		if (overflowAlt && stateCount > 1) {
			stateAlts = new BitSet[stateCount];
			slotToAlts = new ClearableIntObjectHashMap<>(stateCount);
			for (int k = 0; k < stateCount; k++) {
				BitSet bs = new BitSet();
				bs.set(minAlt);
				stateAlts[k] = bs;
				slotToAlts.put(slots[k], bs);
			}
		}

		for (int i = firstOtherIdx; i < configCnt; i++) {
			ATNConfig c = arr[i];
			int alt = c.getAlt();
			if (alt == minAlt) {
				continue;
			}
			recordNonMinAltConfig(keys, mask, c, alt, slotToAlts, joinedBySlotAlt, contextCache);
		}

		if (stateAlts != null && !allStateAltsEqual(stateAlts, stateCount)) {
			return false;
		}
		return allJoinedEqualMinAlt(joinedBySlotAlt, minCtxs);
	}

	private static void recordNonMinAltConfig(
		int[] keys,
		int mask,
		ATNConfig c,
		int alt,
		ClearableIntObjectHashMap<BitSet> slotToAlts,
		OpenLongObjectMap<PredictionContext> joinedBySlotAlt,
		PredictionContextCache contextCache)
	{
		int stateKey = c.getState().getNonStopStateNumber();
		int slot = OpenTableBase.mix32(stateKey) & mask;
		while (keys[slot] != stateKey) {
			slot = (slot + 1) & mask;
		}
		if (slotToAlts != null && alt >= 0) {
			slotToAlts.get(slot).set(alt);
		}
		long pairKey = (((long) slot) << 32) | (alt & 0xFFFFFFFFL);
		int mapIdx = joinedBySlotAlt.indexOf(pairKey);
		PredictionContext cCtx = c.getContext();
		if (mapIdx < 0) {
			joinedBySlotAlt.indexInsert(mapIdx, pairKey, cCtx);
		}
		else {
			PredictionContext prev = joinedBySlotAlt.indexGet(mapIdx);
			if (prev != cCtx) {
				joinedBySlotAlt.indexReplace(mapIdx, contextCache.join(prev, cCtx));
			}
		}
	}

	private static boolean allStateAltsEqual(BitSet[] stateAlts, int stateCount) {
		BitSet expected = stateAlts[0];
		for (int k = 1; k < stateCount; k++) {
			if (!expected.equals(stateAlts[k])) {
				return false;
			}
		}
		return true;
	}

	private static boolean allJoinedEqualMinAlt(
		OpenLongObjectMap<PredictionContext> joinedBySlotAlt,
		PredictionContext[] minCtxs)
	{
		final long[] mapKeys = joinedBySlotAlt.keysArray();
		final Object[] mapValues = joinedBySlotAlt.valuesArray();
		for (int i = 0, len = mapValues.length, rem = joinedBySlotAlt.size(); rem > 0 && i < len; i++) {
			PredictionContext joinedAltCtx = (PredictionContext) mapValues[i];
			if (joinedAltCtx == null) {
				continue;
			}
			rem--;
			int slot = (int) (mapKeys[i] >>> 32);
			PredictionContext minCtx = minCtxs[slot];
			if (minCtx != joinedAltCtx
				&& (minCtx.hashCode() != joinedAltCtx.hashCode() || !minCtx.equals(joinedAltCtx))) {
				return false;
			}
		}
		return true;
	}
}
