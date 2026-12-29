/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Out-of-line ({@code > 325 B} cold boundary, {@code <= 6} GPRs) non-ASCII
 * BMP ({@code String}) and Latin-1 ({@code byte[]}) flat-lexer continuation and
 * start-state walker ({@code EF8}).
 *
 * <p>Backed by an immutable, JLS &sect;17.5 frozen {@link NonAsciiSidecar}
 * stored in {@code AtnOptRegistry.nonAsciiTables} ({@code +0 B} JOL on
 * {@link FlatLexerTable} and {@link FlatLexerState}) and validated atomically
 * via {@code sidecar.ownerToken == tbl} on every entry so concurrent rebuilds
 * or clears never observe mismatched state IDs.</p>
 */
final class FlatLexerNonAsciiWalker {

	/** Maximum minterm classes eligible for flat non-ASCII sidecar compaction. */
	static final int MAX_FLAT_NON_ASCII_MINTERMS = 512;

	private FlatLexerNonAsciiWalker() {
	}

	/**
	 * Deeply immutable, row-deduplicated non-ASCII minterm transition sidecar
	 * bound by identity to a single {@link FlatLexerTable} instance.
	 */
	static final class NonAsciiSidecar {
		@NotNull final Object ownerToken;
		@NotNull final LexerMintermEdgeCache mintermCache;
		/** Deduplicated row table of size {@code numUniqueRows * numMinterms}. */
		@NotNull final short[] hiTrans;
		/** Per non-terminal state ({@code 1..numNonTerminal}) row offset into {@link #hiTrans}. */
		@NotNull final int[] stateHiOffset;
		final int numMinterms;

		NonAsciiSidecar(@NotNull Object ownerToken,
						@NotNull LexerMintermEdgeCache mintermCache,
						@NotNull short[] hiTrans,
						@NotNull int[] stateHiOffset,
						int numMinterms)
		{
			this.ownerToken = ownerToken;
			this.mintermCache = mintermCache;
			this.hiTrans = hiTrans;
			this.stateHiOffset = stateHiOffset;
			this.numMinterms = numMinterms;
		}
	}

	/**
	 * Compacts unminimized or minimized {@code rawHi[(numNonTerminal + 1) * numMinterms]}
	 * rows by deduplicating identical rows and binds the sidecar to {@code ownerToken}.
	 */
	@NotNull
	static NonAsciiSidecar buildSidecar(@NotNull Object ownerToken,
										@NotNull LexerMintermEdgeCache mintermCache,
										@NotNull short[] rawHi,
										int numNonTerminal,
										int numMinterms)
	{
		final int[] stateHiOffset = new int[numNonTerminal + 1];
		final int[] rowHashes = new int[numNonTerminal + 1];
		final int[] uniqueRep = new int[numNonTerminal + 1];
		int uniqueCount = 0;

		for (int id = 1; id <= numNonTerminal; id++) {
			int base = id * numMinterms;
			int h = 1;
			for (int m = 0; m < numMinterms; m++) {
				h = 31 * h + rawHi[base + m];
			}
			int found = -1;
			for (int u = 0; u < uniqueCount; u++) {
				if (rowHashes[u] == h && rowsEqual(rawHi, uniqueRep[u] * numMinterms, base, numMinterms)) {
					found = u;
					break;
				}
			}
			if (found < 0) {
				found = uniqueCount;
				rowHashes[uniqueCount] = h;
				uniqueRep[uniqueCount] = id;
				uniqueCount++;
			}
			stateHiOffset[id] = found * numMinterms;
		}
		final short[] compact = new short[uniqueCount * numMinterms];
		for (int u = 0; u < uniqueCount; u++) {
			System.arraycopy(rawHi, uniqueRep[u] * numMinterms, compact, u * numMinterms, numMinterms);
		}
		return new NonAsciiSidecar(ownerToken, mintermCache, compact, stateHiOffset, numMinterms);
	}

	private static boolean rowsEqual(@NotNull short[] rawHi, int offA, int offB, int len) {
		for (int i = 0; i < len; i++) {
			if (rawHi[offA + i] != rawHi[offB + i]) {
				return false;
			}
		}
		return true;
	}

	@Nullable
	private static NonAsciiSidecar resolveSidecar(@NotNull FlatLexerTable tbl) {
		Object raw = LexerMintermEdgeCache.getNonAsciiSidecar(tbl.owner);
		if (raw instanceof NonAsciiSidecar) {
			NonAsciiSidecar sc = (NonAsciiSidecar) raw;
			if (sc.ownerToken == tbl) {
				return sc;
			}
		}
		return null;
	}

	/**
	 * Continues an active BMP {@link String} walk that encountered non-ASCII
	 * character {@code t >= 128} at {@code pos} in state {@code s}.
	 *
	 * @param tbl owning flat lexer table
	 * @param data BMP input string
	 * @param posAndLimit packed {@code (((long) limit) << 32) | (pos & 0xFFFFFFFFL)}
	 * @param sAndLineFree {@code (s & STATE_ID_MASK) | (lineFree ? Integer.MIN_VALUE : 0)}
	 * @param acceptPacked {@code (((long) acceptPos) << 32) | (acceptState & 0xFFFFFFFFL)}
	 * @param t first non-ASCII BMP char ({@code >= 128})
	 * @return standard {@link FlatLexerTable#walkDirect} encoded walk result
	 */
	static long continueStringWalk(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   long posAndLimit,
								   int sAndLineFree,
								   long acceptPacked,
								   int t)
	{
		if ((t & 0xF800) == 0xD800) {
			return FlatLexerTable.WALK_SLOW;
		}
		NonAsciiSidecar sc = resolveSidecar(tbl);
		if (sc == null) {
			return FlatLexerTable.WALK_MISS;
		}
		return walkStringLoop(tbl, sc, data, posAndLimit,
			(((long) sAndLineFree) << 32) | (t & 0xFFFFFFFFL), acceptPacked);
	}

	/**
	 * Starts a BMP {@link String} token walk from start state {@code 1} when the
	 * first character at {@code pos} is non-ASCII ({@code t >= 128}).
	 */
	static long walkFromStartString(@NotNull FlatLexerTable tbl,
									@NotNull String data,
									int limit,
									int pos,
									boolean lineFree,
									int t)
	{
		if ((t & 0xF800) == 0xD800) {
			return FlatLexerTable.WALK_SLOW;
		}
		NonAsciiSidecar sc = resolveSidecar(tbl);
		if (sc == null) {
			return FlatLexerTable.WALK_MISS;
		}
		int sAndLineFree = 1 | (lineFree ? Integer.MIN_VALUE : 0);
		return walkStringLoop(tbl, sc, data,
			(((long) limit) << 32) | (pos & 0xFFFFFFFFL),
			(((long) sAndLineFree) << 32) | (t & 0xFFFFFFFFL),
			((long) pos) << 32);
	}

	/**
	 * Out-of-line extended BMP {@link String} walk invoked when
	 * {@link FlatLexerTable#walkDirect} or {@link FlatLexerTable#walkCompressed}
	 * returns {@link FlatLexerTable#WALK_EXT} (exclusion self-loop longer than
	 * {@link FlatLexerExclusionScanner#PEEL_LEN} or non-ASCII continuation),
	 * keeping the hot walkers free of out-of-line calls and below HotSpot C2's
	 * {@code InlineSmallCode} ceiling.
	 */
	static long walkExtendedString(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   int limit,
								   int pos,
								   int s,
								   boolean lineFree)
	{
		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		long accept = 0L;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				int idx = s << 1;
				long lo = sm[idx];
				long sl = (lo & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L
					? FlatLexerExclusionScanner.scanString(
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), lineFree)
					: FlatLexerTable.scanSelfLoop(data, limit, pos, lo, sm[idx | 1]);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return accept;
				}
			}
			if ((t & ~0x7F) != 0) {
				if (t < 0) {
					return (m & FlatLexerTable.FLAG_EOF_ERROR) != 0
						? (accept != 0L ? accept : FlatLexerTable.WALK_SLOW)
						: FlatLexerTable.WALK_MISS;
				}
				return (tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0
					? continueStringWalk(tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL),
						s | (lineFree ? Integer.MIN_VALUE : 0), accept, t)
					: FlatLexerTable.WALK_MISS;
			}
			int next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (!lineFree && (t == '\n' || t == '\r')) {
				return FlatLexerTable.WALK_LINE_BREAK;
			}
			if (next > 0) {
				s = next & FlatLexerTable.STATE_ID_MASK;
				pos++;
				continue;
			}
			return next < -1 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
	}

	private static long walkStringLoop(@NotNull FlatLexerTable tbl,
									   @NotNull NonAsciiSidecar sc,
									   @NotNull String data,
									   long posAndLimit,
									   long stateAndChar,
									   long acceptPacked)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int sAndLineFree = (int) (stateAndChar >>> 32);
		int t = (int) stateAndChar;
		final boolean lineFree = sAndLineFree < 0;
		int s = sAndLineFree & FlatLexerTable.STATE_ID_MASK;
		int acceptState = (int) acceptPacked;
		int acceptPos = (int) (acceptPacked >>> 32);
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final LexerMintermEdgeCache cache = sc.mintermCache;
		final short[] hiTrans = sc.hiTrans;
		final int[] stateHiOff = sc.stateHiOffset;
		final int numMinterms = sc.numMinterms;
		boolean firstStep = true;

		while (true) {
			if (!firstStep) {
				int m = metaArr[s];
				if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
					int idx = s << 1;
					long lo = sm[idx];
					long hi = sm[idx | 1];
					long sl = (lo & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L
						? FlatLexerExclusionScanner.scanString(data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), lineFree)
						: FlatLexerTable.scanSelfLoop(data, limit, pos, lo, hi);
					pos = (int) sl;
					t = (int) (sl >>> 32);
					if (!lineFree && (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
						return FlatLexerTable.WALK_SLOW;
					}
				}
				else {
					t = pos < limit ? data.charAt(pos) : IntStream.EOF;
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
				}
			}
			firstStep = false;

			if (t < 0) {
				if ((metaArr[s] & FlatLexerTable.FLAG_EOF_ERROR) != 0) {
					return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : FlatLexerTable.WALK_SLOW;
				}
				return FlatLexerTable.WALK_MISS;
			}
			int next;
			if (t < 128) {
				if (!lineFree && (t == '\n' || t == '\r')) {
					next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
					if (next == FlatLexerTable.EDGE_ERROR) {
						break;
					}
					return FlatLexerTable.WALK_SLOW;
				}
				next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
				if (next > 0) {
					next &= FlatLexerTable.STATE_ID_MASK;
				}
			}
			else {
				if ((t & 0xF800) == 0xD800) {
					return FlatLexerTable.WALK_SLOW;
				}
				int mid = cache.mintermOfBmp(t);
				if (mid < 0 || mid >= numMinterms || s >= stateHiOff.length) {
					return FlatLexerTable.WALK_MISS;
				}
				next = hiTrans[stateHiOff[s] + mid];
			}
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next <= -2 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : FlatLexerTable.WALK_SLOW;
	}

	/**
	 * Continues an active Latin-1 {@code byte[]} walk that encountered byte
	 * {@code t >= 128} at {@code pos} in state {@code s}.
	 */
	static long continueByteWalk(@NotNull FlatLexerTable tbl,
								 @NotNull byte[] data,
								 long posAndLimit,
								 int sAndLineFree,
								 long acceptPacked,
								 int t)
	{
		NonAsciiSidecar sc = resolveSidecar(tbl);
		if (sc == null) {
			return FlatLexerTable.WALK_MISS;
		}
		return walkByteLoop(tbl, sc, data, posAndLimit,
			(((long) sAndLineFree) << 32) | (t & 0xFFFFFFFFL), acceptPacked);
	}

	/**
	 * Starts a Latin-1 {@code byte[]} token walk from start state {@code 1}
	 * when the first byte at {@code pos} is {@code >= 128}.
	 */
	static long walkFromStartBytes(@NotNull FlatLexerTable tbl,
								   @NotNull byte[] data,
								   int limit,
								   int pos,
								   boolean lineFree,
								   int t)
	{
		NonAsciiSidecar sc = resolveSidecar(tbl);
		if (sc == null) {
			return FlatLexerTable.WALK_MISS;
		}
		int sAndLineFree = 1 | (lineFree ? Integer.MIN_VALUE : 0);
		return walkByteLoop(tbl, sc, data,
			(((long) limit) << 32) | (pos & 0xFFFFFFFFL),
			(((long) sAndLineFree) << 32) | (t & 0xFFFFFFFFL),
			((long) pos) << 32);
	}

	private static long walkByteLoop(@NotNull FlatLexerTable tbl,
									 @NotNull NonAsciiSidecar sc,
									 @NotNull byte[] data,
									 long posAndLimit,
									 long stateAndChar,
									 long acceptPacked)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int sAndLineFree = (int) (stateAndChar >>> 32);
		int t = (int) stateAndChar;
		final boolean lineFree = sAndLineFree < 0;
		int s = sAndLineFree & FlatLexerTable.STATE_ID_MASK;
		int acceptState = (int) acceptPacked;
		int acceptPos = (int) (acceptPacked >>> 32);
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final LexerMintermEdgeCache cache = sc.mintermCache;
		final short[] hiTrans = sc.hiTrans;
		final int[] stateHiOff = sc.stateHiOffset;
		final int numMinterms = sc.numMinterms;
		boolean firstStep = true;

		while (true) {
			if (!firstStep) {
				int m = metaArr[s];
				if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
					int idx = s << 1;
					long lo = sm[idx];
					long hi = sm[idx | 1];
					long sl = (lo & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L
						? FlatLexerExclusionScanner.scanBytes(data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), lineFree)
						: FlatLexerByteScanner.scanSelfLoopMasks(data, limit, pos, lo, hi);
					pos = (int) sl;
					t = (int) (sl >>> 32);
					if (!lineFree && (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
						return FlatLexerTable.WALK_SLOW;
					}
				}
				else {
					t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
				}
			}
			firstStep = false;

			if (t < 0) {
				if ((metaArr[s] & FlatLexerTable.FLAG_EOF_ERROR) != 0) {
					return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : FlatLexerTable.WALK_SLOW;
				}
				return FlatLexerTable.WALK_MISS;
			}
			int next;
			if (t < 128) {
				if (!lineFree && (t == '\n' || t == '\r')) {
					next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
					if (next == FlatLexerTable.EDGE_ERROR) {
						break;
					}
					return FlatLexerTable.WALK_SLOW;
				}
				next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
				if (next > 0) {
					next &= FlatLexerTable.STATE_ID_MASK;
				}
			}
			else {
				int mid = cache.mintermOfBmp(t);
				if (mid < 0 || mid >= numMinterms || s >= stateHiOff.length) {
					return FlatLexerTable.WALK_MISS;
				}
				next = hiTrans[stateHiOff[s] + mid];
			}
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next <= -2 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : FlatLexerTable.WALK_SLOW;
	}
}
