/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-ATN Symbolic Finite Automaton (SFA) Unicode minterm partition for a
 * single lexer mode ({@code F01a}).
 *
 * <p>Stores BMP ({@code 0..0xFFFF}) equivalence classes in a deduplicated
 * 2-level page table ({@code char[256] bmpPageBase} plus flat {@code byte[]} or
 * {@code short[]} pages) and supplementary-plane ({@code 0x10000..0x10FFFF})
 * classes in coalesced sorted {@code (lo, hi, classId)} triples. Built lazily
 * on the first non-ASCII code point by {@link LexerModeMintermsBuilder} so
 * pure-ASCII workloads incur zero build time and zero heap.</p>
 *
 * <p>Package-private internal runtime support; survives {@link ATN#clearDFA()}
 * inside {@link AtnOptRegistry} and is dropped on
 * {@link ATN#invalidateClosureTables()}.</p>
 */
final class LexerModeMinterms {

	static final int MAX_CODE_POINT = Lexer.MAX_CHAR_VALUE;
	static final int MAX_MINTERMS = 65535;
	static final int BMP_LIMIT = 0x10000;
	static final int BMP_PAGES = 256;
	static final int PAGE_SIZE = 256;

	final int mintermCount;
	final int uniqueBmpPageCount;

	/** Maps BMP high byte {@code (cp >>> 8)} to {@code (uniquePageIdx << 8)} ({@code 0..65280}). */
	@NotNull
	final char[] bmpPageBase;

	/** Packed unsigned byte BMP pages when {@code mintermCount <= 256}; {@code null} otherwise. */
	@Nullable
	final byte[] bmpPagesByte;

	/** Packed unsigned short BMP pages when {@code mintermCount > 256}; {@code null} otherwise. */
	@Nullable
	final short[] bmpPagesShort;

	/**
	 * Single minterm class when all SMP code points {@code [0x10000..0x10FFFF]}
	 * share one equivalence class; {@code -1} when {@link #smpIntervals} must
	 * be binary-searched.
	 */
	final int smpSingleClass;

	/** Coalesced sorted {@code (lo, hi, classId)} triples covering {@code [0x10000..0x10FFFF]}. */
	@NotNull
	final int[] smpIntervals;

	LexerModeMinterms(int mintermCount,
					  int uniqueBmpPageCount,
					  @NotNull char[] bmpPageBase,
					  @Nullable byte[] bmpPagesByte,
					  @Nullable short[] bmpPagesShort,
					  int smpSingleClass,
					  @NotNull int[] smpIntervals)
	{
		this.mintermCount = mintermCount;
		this.uniqueBmpPageCount = uniqueBmpPageCount;
		this.bmpPageBase = bmpPageBase;
		this.bmpPagesByte = bmpPagesByte;
		this.bmpPagesShort = bmpPagesShort;
		this.smpSingleClass = smpSingleClass;
		this.smpIntervals = smpIntervals;
	}

	/**
	 * Builds an immutable {@link LexerModeMinterms} partition directly from
	 * validated strictly-ascending AOT v2 non-ASCII boundaries
	 * ({@code boundaries[0] == 128}, {@code 1 <= boundaries.length <= 128},
	 * {@code boundaries[k] <= MAX_CODE_POINT}).
	 */
	@NotNull
	static LexerModeMinterms fromAotBoundaries(@NotNull int[] boundaries) {
		final int mCount = boundaries.length;
		final char[] pageBase = new char[BMP_PAGES];
		final byte[] scratchPages = new byte[BMP_PAGES * PAGE_SIZE];
		int uniquePages = 0;
		final byte[] pageBuf = new byte[PAGE_SIZE];
		int bIdx = 0;
		for (int p = 0; p < BMP_PAGES; p++) {
			int cpBase = p << 8;
			for (int off = 0; off < PAGE_SIZE; off++) {
				int cp = cpBase | off;
				if (cp < 128) {
					pageBuf[off] = 0;
				}
				else {
					while (bIdx + 1 < mCount && boundaries[bIdx + 1] <= cp) {
						bIdx++;
					}
					pageBuf[off] = (byte) bIdx;
				}
			}
			int found = -1;
			for (int u = 0; u < uniquePages; u++) {
				int uBase = u << 8;
				boolean eq = true;
				for (int off = 0; off < PAGE_SIZE; off++) {
					if (scratchPages[uBase | off] != pageBuf[off]) {
						eq = false;
						break;
					}
				}
				if (eq) {
					found = u;
					break;
				}
			}
			if (found < 0) {
				found = uniquePages++;
				System.arraycopy(pageBuf, 0, scratchPages, found << 8, PAGE_SIZE);
			}
			pageBase[p] = (char) (found << 8);
		}
		final byte[] bmpBytes = java.util.Arrays.copyOf(scratchPages, uniquePages << 8);
		while (bIdx + 1 < mCount && boundaries[bIdx + 1] <= BMP_LIMIT) {
			bIdx++;
		}
		if (bIdx == mCount - 1) {
			return new LexerModeMinterms(mCount, uniquePages, pageBase, bmpBytes, null, bIdx, new int[0]);
		}
		int smpStart = bIdx;
		int count = mCount - smpStart;
		int[] smp = new int[count * 3];
		for (int k = 0; k < count; k++) {
			int idx = smpStart + k;
			int lo = Math.max(BMP_LIMIT, boundaries[idx]);
			int hi = (idx + 1 < mCount) ? boundaries[idx + 1] - 1 : MAX_CODE_POINT;
			smp[k * 3] = lo;
			smp[k * 3 + 1] = hi;
			smp[k * 3 + 2] = idx;
		}
		return new LexerModeMinterms(mCount, uniquePages, pageBase, bmpBytes, null, -1, smp);
	}

	/**
	 * Returns the cached minterm partition for lexer {@code mode}, computing
	 * and publishing it lazily inside {@link AtnOptRegistry} on first access.
	 */
	@Nullable
	static LexerModeMinterms get(@NotNull ATN atn, int mode) {
		AtnOptRegistry reg = atn.getOptRegistry();
		Object slot = reg.getModeMintermsSlot(mode);
		if (slot == null) {
			return getSlow(atn, reg, mode);
		}
		return slot == AtnOptRegistry.NO_MINTERMS ? null : (LexerModeMinterms) slot;
	}

	@Nullable
	private static LexerModeMinterms getSlow(@NotNull ATN atn, @NotNull AtnOptRegistry reg, int mode) {
		if (atn.grammarType != ATNType.LEXER || mode < 0 || mode >= atn.modeToStartState.size()) {
			return null;
		}
		Object existing = reg.getModeMintermsSlot(mode);
		if (existing != null) {
			return existing == AtnOptRegistry.NO_MINTERMS ? null : (LexerModeMinterms) existing;
		}
		LexerModeMinterms built = LexerModeMintermsBuilder.build(atn, mode);
		Object canonical = reg.publishModeMinterms(mode, built);
		return canonical == AtnOptRegistry.NO_MINTERMS ? null : (LexerModeMinterms) canonical;
	}

	/**
	 * Returns the minterm equivalence class ID in {@code [0, mintermCount)} for
	 * code point {@code cp}, or {@code -1} if {@code cp} is out of Unicode
	 * range ({@code cp < 0 || cp > 0x10FFFF}).
	 */
	int mintermOf(int cp) {
		byte[] bp = bmpPagesByte;
		if ((cp >>> 16) == 0 && bp != null) {
			return bp[bmpPageBase[cp >>> 8] | (cp & 0xFF)] & 0xFF;
		}
		return mintermOfSlow(cp);
	}

	private int mintermOfSlow(int cp) {
		if (cp < 0 || cp > MAX_CODE_POINT) {
			return -1;
		}
		if (cp < BMP_LIMIT) {
			return bmpPagesShort[bmpPageBase[cp >>> 8] | (cp & 0xFF)] & 0xFFFF;
		}
		if (smpSingleClass >= 0) {
			return smpSingleClass;
		}
		int[] ivs = smpIntervals;
		int lo = 0;
		int hi = (ivs.length / 3) - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			int base = mid * 3;
			if (cp < ivs[base]) {
				hi = mid - 1;
			}
			else if (cp > ivs[base + 1]) {
				lo = mid + 1;
			}
			else {
				return ivs[base + 2];
			}
		}
		return -1;
	}

	@Nullable
	static LexerMintermEdgeCache getOrCreateEdgeCache(@NotNull ATN atn, int mode, @NotNull DFA dfa,
													  @Nullable DFAState anchor, int epoch)
	{
		AtnOptRegistry reg = atn.getOptRegistry();
		LexerMintermEdgeCache existing = reg.getMintermEdgeCache(mode, dfa, anchor, epoch);
		if (existing != null) {
			return existing;
		}
		LexerModeMinterms minterms = get(atn, mode);
		return minterms != null ? reg.publishMintermEdgeCache(mode, dfa, anchor, epoch, minterms) : null;
	}

	@Nullable
	static DFAState lookupEdge(@NotNull LexerATNSimulator sim, @NotNull DFAState s, int t) {
		int mode = sim.mode;
		if (mode < 0 || mode >= sim.atn.modeToDFA.length) {
			return null;
		}
		DFA dfa = sim.atn.modeToDFA[mode];
		if (dfa == null) {
			return null;
		}
		LexerMintermEdgeCache cache = sim.atn.getOptRegistry()
			.getMintermEdgeCache(mode, dfa, dfa.s0.get(), dfa.getClearEpoch());
		return cache != null ? cache.get(s, t) : null;
	}

	static boolean recordEdge(@NotNull LexerATNSimulator sim, @NotNull DFAState p, int t, @NotNull DFAState q) {
		if (t < 128 || t > MAX_CODE_POINT || p.stateNumber < 0 || p.stateNumber == Integer.MAX_VALUE) {
			return false;
		}
		int mode = sim.mode;
		if (mode < 0 || mode >= sim.atn.modeToDFA.length) {
			return false;
		}
		DFA dfa = sim.atn.modeToDFA[mode];
		if (dfa == null) {
			return false;
		}
		LexerMintermEdgeCache cache = getOrCreateEdgeCache(sim.atn, mode, dfa, dfa.s0.get(), dfa.getClearEpoch());
		if (cache == null) {
			return false;
		}
		int status = cache.putStatus(p, t, q);
		if (status == LexerMintermEdgeCache.PUT_INSERTED) {
			dfa.onLexerAsciiEdgeAdded();
		}
		return status != LexerMintermEdgeCache.PUT_FAILED;
	}

	static final class SparseKey {
		final DFAState state;
		final int minterm;
		final int hash;

		SparseKey(@NotNull DFAState state, int minterm) {
			this.state = state;
			this.minterm = minterm;
			this.hash = System.identityHashCode(state) * 31 + minterm;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof SparseKey)) {
				return false;
			}
			SparseKey other = (SparseKey) o;
			return this.state == other.state && this.minterm == other.minterm;
		}
	}

	static boolean putSparseEdge(@NotNull LexerMintermEdgeCache cache, @NotNull DFAState s, int m, @NotNull DFAState target) {
		return putSparseEdgeStatus(cache, s, m, target) != LexerMintermEdgeCache.PUT_FAILED;
	}

	static int putSparseEdgeStatus(@NotNull LexerMintermEdgeCache cache, @NotNull DFAState s, int m, @NotNull DFAState target) {
		if (cache.dfa.getClearEpoch() != cache.clearEpoch || cache.dfa.s0.get() != cache.dfaS0 || cache.dfa.states.get(s) != s) {
			return LexerMintermEdgeCache.PUT_FAILED;
		}
		ConcurrentHashMap<SparseKey, DFAState> sp = cache.sparse;
		if (sp == null) {
			synchronized (cache) {
				if (cache.dfa.getClearEpoch() != cache.clearEpoch || cache.dfa.s0.get() != cache.dfaS0) {
					return LexerMintermEdgeCache.PUT_FAILED;
				}
				sp = cache.sparse;
				if (sp == null) {
					sp = new ConcurrentHashMap<SparseKey, DFAState>();
					cache.sparse = sp;
				}
			}
		}
		SparseKey key = new SparseKey(s, m);
		if (sp.containsKey(key)) {
			return LexerMintermEdgeCache.PUT_EXISTING;
		}
		if (sp.size() < LexerMintermEdgeCache.MAX_SPARSE_ENTRIES) {
			return sp.putIfAbsent(key, target) == null
				? LexerMintermEdgeCache.PUT_INSERTED
				: LexerMintermEdgeCache.PUT_EXISTING;
		}
		return LexerMintermEdgeCache.PUT_FAILED;
	}
}
