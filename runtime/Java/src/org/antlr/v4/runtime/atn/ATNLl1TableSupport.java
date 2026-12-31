/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Package-private LL(1), precedence-LL(1), and {@link ATNStaticSummary}
 * cache-management helpers extracted from {@link ATNCacheSupport}.
 *
 * <p>Handles copy-on-write {@link ATN.PrecedenceTable} publication with
 * Dekker-style structural-epoch verification against concurrent
 * {@link ATN#invalidateClosureTables()}, dense LL(1) table initialization and
 * overflow writes, static-LL(1) seeding, and SWAR token-bitset materialization.</p>
 */
final class ATNLl1TableSupport {

	private ATNLl1TableSupport() {
	}

	/**
	 * Publishes {@code tables} to {@link ATN#precedenceLL1} while holding
	 * {@link ATN#precedenceLL1Lock}, verifying {@link ATN#structuralEpoch()}
	 * both before and after publication (Dekker ordering against concurrent
	 * {@link ATN#invalidateClosureTables()}).
	 */
	static void publishPrecedenceLocked(@NotNull ATN atn,
										@Nullable ATN.PrecedenceTable[] tables,
										int epoch,
										boolean clearOnMismatch)
	{
		if (atn.structuralEpoch() == epoch) {
			atn.precedenceLL1 = tables;
			if (atn.structuralEpoch() != epoch) {
				atn.precedenceLL1 = null;
			}
		}
		else if (clearOnMismatch) {
			atn.precedenceLL1 = null;
		}
	}

	/**
	 * Merges immutable static precedence templates from {@code summary} into
	 * {@link ATN#precedenceLL1} under {@link ATN#precedenceLL1Lock}. Uses
	 * zero-copy publication when {@link ATN#precedenceLL1} is empty, merges
	 * into any already-learned dynamic table without mutating shared templates
	 * or losing prior dynamic writes, and verifies {@link ATN#structuralEpoch()}
	 * both before and after publishing so a concurrent invalidation never
	 * leaves stale templates published.
	 */
	static void mergePrecedenceFromSummary(@NotNull ATN atn, @NotNull ATNStaticSummary summary) {
		int epoch = atn.structuralEpoch();
		if (summary.structuralEpoch != epoch) {
			return;
		}
		ATN.PrecedenceTable[] precShared = summary.sharedPrecedenceTemplates();
		if (precShared == null || atn.precedenceLL1 == precShared) {
			return;
		}
		synchronized (atn.precedenceLL1Lock) {
			if (atn.structuralEpoch() != epoch) {
				return;
			}
			ATN.PrecedenceTable[] cur = atn.precedenceLL1;
			if (cur == null) {
				publishPrecedenceLocked(atn, precShared, epoch, false);
				return;
			}
			if (cur == precShared) {
				return;
			}
			int len = Math.max(cur.length, precShared.length);
			ATN.PrecedenceTable[] merged = null;
			for (int d = 0; d < precShared.length; d++) {
				ATN.PrecedenceTable seed = precShared[d];
				if (seed == null) {
					continue;
				}
				ATN.PrecedenceTable existing = d < cur.length ? cur[d] : null;
				if (existing == seed) {
					continue;
				}
				if (merged == null) {
					merged = new ATN.PrecedenceTable[len];
					System.arraycopy(cur, 0, merged, 0, cur.length);
				}
				if (existing == null || existing.stride != seed.stride) {
					merged[d] = seed;
				}
				else {
					int rows = Math.max(existing.rows, seed.rows);
					byte[] nextData = new byte[rows * seed.stride];
					System.arraycopy(existing.data, 0, nextData, 0, existing.data.length);
					for (int i = 0; i < seed.data.length; i++) {
						if (nextData[i] == 0 && seed.data[i] != 0) {
							nextData[i] = seed.data[i];
						}
					}
					merged[d] = new ATN.PrecedenceTable(nextData, seed.stride, rows, false);
				}
			}
			if (merged != null) {
				publishPrecedenceLocked(atn, merged, epoch, false);
			}
		}
	}

	/**
	 * Records a dynamically learned precedence-LL(1) entry under
	 * {@link ATN#precedenceLL1Lock}, performing copy-on-write cloning whenever
	 * the current slot carries {@link ATN.PrecedenceTable#sharedTemplate} so
	 * {@link ATNStaticSummary} templates remain deeply immutable regardless of
	 * {@link ATN#staticSummary} lifecycle and lock-free readers never see torn
	 * or structurally stale updates.
	 */
	static void cachePrecedenceAlt(@NotNull ATN atn, int decision, int precedence, int token, int alt) {
		if (decision < 0 || precedence < 0 || precedence > ATN.MAX_PRECEDENCE_LL1 || token < 0) {
			return;
		}
		if (alt <= 0 || alt > ATN.MAX_LL1_DENSE_ALT) {
			return;
		}
		int epoch = atn.structuralEpoch();
		ATN.Ll1Table ll1 = atn.ll1Table;
		int stride = ll1 != null ? ll1.stride : 0;
		if (stride <= 0 || stride > ATN.MAX_PRECEDENCE_LL1_STRIDE || token >= stride) {
			return;
		}
		ATN.PrecedenceTable[] curTables = atn.precedenceLL1;
		if (curTables != null && decision < curTables.length) {
			ATN.PrecedenceTable cur = curTables[decision];
			if (cur != null && cur.stride == stride && precedence < cur.rows
					&& cur.data[precedence * stride + token] != 0) {
				return;
			}
		}
		synchronized (atn.precedenceLL1Lock) {
			if (atn.structuralEpoch() != epoch) {
				return;
			}
			ATN.PrecedenceTable[] tables = atn.precedenceLL1;
			ATN.PrecedenceTable table = (tables != null && decision < tables.length) ? tables[decision] : null;
			int idx = precedence * stride + token;
			boolean fitsTable = table != null && table.stride == stride && precedence < table.rows;
			if (fitsTable) {
				if (table.data[idx] != 0) {
					return;
				}
				if (!table.sharedTemplate) {
					table.data[idx] = (byte) alt;
					if (atn.structuralEpoch() != epoch) {
						atn.precedenceLL1 = null;
					}
					return;
				}
			}
			final ATN.PrecedenceTable nextTable;
			if (fitsTable) {
				byte[] nextData = table.data.clone();
				nextData[idx] = (byte) alt;
				nextTable = new ATN.PrecedenceTable(nextData, stride, table.rows, false);
			}
			else {
				int targetRows = ATN.INITIAL_PRECEDENCE_ROWS;
				while (targetRows <= precedence) {
					targetRows <<= 1;
				}
				if (targetRows > ATN.MAX_PRECEDENCE_LL1 + 1) {
					targetRows = ATN.MAX_PRECEDENCE_LL1 + 1;
				}
				byte[] nextData = new byte[targetRows * stride];
				if (table != null && table.stride == stride) {
					System.arraycopy(table.data, 0, nextData, 0, table.data.length);
				}
				nextData[idx] = (byte) alt;
				nextTable = new ATN.PrecedenceTable(nextData, stride, targetRows, false);
			}
			int width = atn.decisionToDFA == null ? 0 : atn.decisionToDFA.length;
			ATN.PrecedenceTable[] nextTables;
			if (tables == null || decision >= tables.length) {
				int n = Math.max(decision + 1, width);
				nextTables = new ATN.PrecedenceTable[n];
				if (tables != null) {
					System.arraycopy(tables, 0, nextTables, 0, tables.length);
				}
			}
			else {
				nextTables = tables.clone();
			}
			nextTables[decision] = nextTable;
			publishPrecedenceLocked(atn, nextTables, epoch, false);
		}
	}

	static void learnLl1Alt(@NotNull ATN atn, int decision, int token, int alt) {
		if (decision < 0 || token < 0 || alt <= 0) {
			return;
		}
		if (alt <= ATN.MAX_LL1_DENSE_ALT) {
			ATN.Ll1Table cur = atn.ll1Table;
			if (cur != null && decision < cur.decisionCount && token < cur.stride) {
				int idx = decision * cur.stride + token;
				if (idx >= 0 && idx < cur.dense.length && cur.dense[idx] != 0) {
					return;
				}
			}
			synchronized (atn.ll1Lock) {
				ATN.Ll1Table table = atn.ll1Table;
				if (table != null && decision < table.decisionCount && token < table.stride) {
					int idx = decision * table.stride + token;
					if (idx >= 0 && idx < table.dense.length) {
						if (table.dense[idx] == 0) {
							ConcurrentHashMap<Long, Integer> overflow = atn.ll1Overflow;
							if (overflow == null || !overflow.containsKey(Long.valueOf(packLl1Key(decision, token)))) {
								table.dense[idx] = (byte) alt;
							}
						}
						return;
					}
				}
				putLl1OverflowIfAbsentLocked(atn, decision, token, alt);
			}
		}
		else {
			synchronized (atn.ll1Lock) {
				putLl1OverflowIfAbsentLocked(atn, decision, token, alt);
			}
		}
	}

	static long packLl1Key(int decision, int token) {
		return (((long) decision) << 32) | (token & 0xFFFFFFFFL);
	}

	static int getLl1Overflow(@NotNull ATN atn, int decision, int token) {
		ConcurrentHashMap<Long, Integer> overflow = atn.ll1Overflow;
		if (overflow == null) {
			return ATN.INVALID_ALT_NUMBER;
		}
		Integer v = overflow.get(Long.valueOf(packLl1Key(decision, token)));
		int alt;
		return (v != null && (alt = v.intValue()) > 0) ? alt : ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Cold miss path of {@link ATN#getStaticSummary()}: rebuilds and publishes
	 * the summary under {@code ll1Lock} when it is absent or stale.
	 *
	 * @param atn the ATN
	 * @return the current summary, or {@code null} for non-parser ATNs, ATNs
	 *         exceeding static-summary memory budgets, or when a concurrent
	 *         structural mutation invalidated the rebuilt summary
	 */
	@Nullable
	static ATNStaticSummary computeStaticSummarySlow(@NotNull ATN atn) {
		if (!StaticLL1Analyzer.isWithinBudget(atn)) {
			return null;
		}
		synchronized (atn.ll1Lock) {
			ATNStaticSummary summary = atn.staticSummary;
			if (summary != null && summary.structuralEpoch == atn.structuralEpoch()) {
				return summary;
			}
			summary = StaticLL1Analyzer.buildSummary(atn);
			if (summary != null && summary.structuralEpoch == atn.structuralEpoch()) {
				atn.staticSummary = summary;
				return summary;
			}
			return null;
		}
	}

	/** Cold write to {@link ATN#ll1Overflow} when a key/alt does not fit in {@link ATN#ll1Table}. */
	static void putLl1Overflow(@NotNull ATN atn, int decision, int token, int alt) {
		if (alt <= 0) {
			return;
		}
		synchronized (atn.ll1Lock) {
			ConcurrentHashMap<Long, Integer> overflow = atn.ll1Overflow;
			if (overflow == null) {
				overflow = new ConcurrentHashMap<>();
				atn.ll1Overflow = overflow;
			}
			overflow.put(Long.valueOf(packLl1Key(decision, token)), Integer.valueOf(alt));
		}
	}

	private static void putLl1OverflowIfAbsentLocked(@NotNull ATN atn, int decision, int token, int alt) {
		ConcurrentHashMap<Long, Integer> overflow = atn.ll1Overflow;
		if (overflow == null) {
			overflow = new ConcurrentHashMap<>();
			atn.ll1Overflow = overflow;
		}
		overflow.putIfAbsent(Long.valueOf(packLl1Key(decision, token)), Integer.valueOf(alt));
	}

	static void ensureLl1Dense(@NotNull ATN atn, int decisionCount, boolean clearShadow) {
		long strideL = atn.maxTokenType >= 0 ? (long) atn.maxTokenType + 1L : 1L;
		int stride = strideL <= Integer.MAX_VALUE ? (int) strideL : 0;
		int need = 0;
		if (decisionCount > 0 && strideL <= ATN.MAX_LL1_DENSE_SLOTS) {
			long needL = (long) decisionCount * strideL;
			if (needL > 0L && needL <= ATN.MAX_LL1_DENSE_SLOTS) {
				need = (int) needL;
			}
		}
		if (clearShadow) {
			synchronized (atn.shadowFullDfaLock) {
				atn.shadowFullDfas = null;
			}
		}
		synchronized (atn.ll1Lock) {
			atn.staticLl1Seeded = false;
			ConcurrentHashMap<Long, Integer> overflow = atn.ll1Overflow;
			if (overflow != null) {
				overflow.clear();
			}
			int rows = need > 0 ? decisionCount : 0;
			byte[] nextDense = need == 0 ? ATN.EMPTY_LL1_DENSE : new byte[need];
			atn.ll1Table = new ATN.Ll1Table(nextDense, stride, rows);
		}
	}

	/**
	 * Cold static-LL(1) seed merge extracted from {@link ATN#ensureStaticLl1Seeded()}.
	 */
	static void ensureStaticLl1Seeded(@NotNull ATN atn) {
		synchronized (atn.ll1Lock) {
			if (atn.staticLl1Seeded) {
				return;
			}
			ATNStaticSummary summary = !atn.states.isEmpty() && atn.ruleToStartState != null ? atn.getStaticSummary() : null;
			ATN.Ll1Table cur = atn.ll1Table;
			if (summary != null && cur != null && summary.matchesLl1Dimensions(cur.dense, cur.stride)) {
				mergePrecedenceFromSummary(atn, summary);
				byte[] merged = summary.mergeLl1TemplateCopy(cur.dense, cur.stride, atn.ll1Overflow);
				atn.ll1Table = new ATN.Ll1Table(merged, cur.stride, cur.decisionCount);
			}
			atn.staticLl1Seeded = true;
		}
	}

	/**
	 * Materializes a read-only {@link IntervalSet} from a canonical
	 * {@link ATNStaticSummary} token bitset slice using SWAR contiguous-run
	 * extraction ({@code w1 = w | (w - 1L); w = w1 & (w1 + 1L)}) with cross-word
	 * run coalescing, emitting intervals in strictly ascending order so every
	 * {@link IntervalSet#add(int, int)} hits the O(1) tail fast path.
	 *
	 * <p>Bit {@code 0} (epsilon) is masked out; {@code eofBit} is mapped to
	 * {@link Token#EOF} ({@code -1}) via an independent check so
	 * {@code eofWord == 0} ({@code maxTokenType <= 62}) is always handled
	 * accurately.</p>
	 */
	@NotNull
	static IntervalSet materializeTokenIntervalSet(@NotNull long[] bits, int base, int wordStride, int eofBit) {
		if (wordStride <= 0) {
			return IntervalSet.EMPTY_SET;
		}
		final int eofWord = eofBit >= 0 ? (eofBit >>> 6) : -1;
		final long eofMask = eofBit >= 0 ? (1L << eofBit) : 0L;
		final boolean hasEof = eofWord >= 0 && eofWord < wordStride && (bits[base + eofWord] & eofMask) != 0L;

		IntervalSet set = null;
		if (hasEof) {
			set = new IntervalSet();
			set.add(Token.EOF);
		}

		int runStart = -1;
		int runEnd = -2;
		for (int wordIdx = 0; wordIdx < wordStride; wordIdx++) {
			long w = bits[base + wordIdx];
			if (wordIdx == 0) {
				w &= ~1L;
			}
			if (wordIdx == eofWord) {
				w &= ~eofMask;
			}
			if (w == 0L) {
				continue;
			}
			final int wordBase = wordIdx << 6;
			while (w != 0L) {
				int lo = Long.numberOfTrailingZeros(w);
				long w1 = w | (w - 1L);
				int hi;
				if (w1 == -1L) {
					hi = 63;
					w = 0L;
				}
				else {
					long next = w1 + 1L;
					hi = Long.numberOfTrailingZeros(next) - 1;
					w = w1 & next;
				}
				int a = wordBase + lo;
				int b = wordBase + hi;
				if (runStart < 0) {
					runStart = a;
					runEnd = b;
				}
				else if (a == runEnd + 1) {
					runEnd = b;
				}
				else {
					if (set == null) {
						set = new IntervalSet();
					}
					set.add(runStart, runEnd);
					runStart = a;
					runEnd = b;
				}
			}
		}

		if (runStart >= 0) {
			if (set == null) {
				set = new IntervalSet();
			}
			set.add(runStart, runEnd);
		}
		if (set == null) {
			return IntervalSet.EMPTY_SET;
		}
		set.setReadonly(true);
		return set;
	}
}
