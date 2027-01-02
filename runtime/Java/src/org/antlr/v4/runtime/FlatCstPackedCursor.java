/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private active packed-page cursor helper for
 * {@link FlatCstParserSupport} and {@link org.antlr.v4.runtime.tree.flat.FlatCstBuilder}.
 *
 * <p>Caches the active compact 8-byte {@code long[256]} page inside
 * {@link FlatCstParserSupport.SessionState} (zero extra allocation per parse,
 * {@code +0 B} JOL on {@link Parser}, {@link CommonTokenStream},
 * {@link TokenList}, and {@link ParserRuleContext}). Every hot read validates
 * index bounds, {@code list.packedSize}, {@code list.modCountFast()}, and
 * {@code list.chunks == null} (plus {@code cachedLT1 == null &&
 * cachedLTMinus1 == null} on advance), automatically detecting any external
 * {@code seek}, {@code reset}, page promotion, materialization, or mutation
 * while collapsing 4 dependent pointer chases into one direct array load.</p>
 */
final class FlatCstPackedCursor {

	private FlatCstPackedCursor() {
	}

	static void invalidate(@Nullable FlatCstParserSupport.SessionState state) {
		if (state != null) {
			state.curPageA = null;
			state.curPageLimit = 0;
		}
	}

	static void clear(@NotNull FlatCstParserSupport.SessionState state) {
		state.cursorList = null;
		state.curPageA = null;
		state.curPageLimit = 0;
	}

	@Nullable
	private static long[] pageOrNull(@NotNull FlatCstParserSupport.SessionState state, int cur, int reqEnd) {
		long[] pa = state.curPageA;
		if (pa != null && cur >= state.curPageBase && reqEnd < state.curPageLimit) {
			TokenList list = state.cursorList;
			if (list.packedSize == state.curPackedSize
					&& list.modCountFast() == state.curModCount
					&& list.chunks == null) {
				return pa;
			}
		}
		return null;
	}

	static int fastLa1(@NotNull CommonTokenStream cts, @NotNull FlatCstParserSupport.SessionState state) {
		int cur = cts.p;
		long[] pa = pageOrNull(state, cur, cur);
		if (pa != null) {
			return ((int) ((pa[cur - state.curPageBase] >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
		}
		return refreshAndLa1(cts, state);
	}

	static int tryMatchPacked(@NotNull Parser parser,
							  @NotNull CommonTokenStream cts,
							  @NotNull FlatCstParserSupport.SessionState state,
							  int ttype)
	{
		if (ttype <= 0 || parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		long[] pa = (cts.cachedLT1 == null && cts.cachedLTMinus1 == null)
			? pageOrNull(state, cur, cur + 1)
			: null;
		if (pa != null) {
			int base = state.curPageBase;
			int off = cur - base;
			if ((((int) ((pa[off] >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) != ttype) {
				return -1;
			}
			int ch = cts.channel;
			int limitOff = state.curPageLimit - base;
			for (int nextOff = off + 1; nextOff < limitOff; nextOff++) {
				long m = pa[nextOff];
				if (((int) ((m >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == ch
						|| (((int) ((m >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) == Token.EOF) {
					cts.p = base + nextOff;
					return cur;
				}
			}
		}
		return refreshAndTryMatch(cts, state, ttype);
	}

	static int tryConsumePacked(@NotNull Parser parser,
								@NotNull CommonTokenStream cts,
								@NotNull FlatCstParserSupport.SessionState state)
	{
		if (parser._errHandler != parser.fastNoReportMatchHandler || parser.errorRecoveryMode) {
			return -1;
		}
		int cur = cts.p;
		long[] pa = (cts.cachedLT1 == null && cts.cachedLTMinus1 == null)
			? pageOrNull(state, cur, cur + 1)
			: null;
		if (pa != null) {
			int base = state.curPageBase;
			int ch = cts.channel;
			int limitOff = state.curPageLimit - base;
			for (int nextOff = cur - base + 1; nextOff < limitOff; nextOff++) {
				long m = pa[nextOff];
				if (((int) ((m >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == ch
						|| (((int) ((m >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) == Token.EOF) {
					cts.p = base + nextOff;
					return cur;
				}
			}
		}
		return refreshAndTryConsume(cts, state);
	}

	private static void bindCompactPage(@NotNull FlatCstParserSupport.SessionState state,
										@NotNull TokenList list,
										int page,
										@NotNull long[] pageA,
										int sz)
	{
		int base = page << TokenList.PACKED_SHIFT;
		int limit = base + TokenList.PACKED_SIZE;
		state.cursorList = list;
		state.curPageA = pageA;
		state.curPageBase = base;
		state.curPageLimit = limit < sz ? limit : sz;
		state.curPackedSize = sz;
		state.curModCount = list.modCountFast();
	}

	private static boolean bindPage(@NotNull FlatCstParserSupport.SessionState state,
									@NotNull TokenList list,
									int cur)
	{
		int sz = list.size;
		if (cur >= 0 && cur < sz
				&& list.packedMode && list.chunks == null
				&& list.packedDeltaChunks == null && sz == list.packedSize) {
			int page = cur >>> TokenList.PACKED_SHIFT;
			if (list.packedMetaB[page] == null) {
				bindCompactPage(state, list, page, list.packedMetaA[page], sz);
				return true;
			}
		}
		state.curPageA = null;
		state.curPageLimit = 0;
		return false;
	}

	private static int refreshAndLa1(@NotNull CommonTokenStream cts,
									 @NotNull FlatCstParserSupport.SessionState state)
	{
		int idx = cts.p;
		TokenList list = cts.fastTokens;
		if (idx < 0 || idx >= list.size) {
			int la = FlatCstRecoverySupport.la1Slow(cts, cts);
			bindPage(state, list, cts.p);
			return la;
		}
		if (bindPage(state, list, idx)) {
			return ((int) ((state.curPageA[idx - state.curPageBase] >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1;
		}
		return list.typeAtFast(idx);
	}

	private static int refreshAndTryMatch(@NotNull CommonTokenStream cts,
										  @NotNull FlatCstParserSupport.SessionState state,
										  int ttype)
	{
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			invalidate(state);
			return -1;
		}
		int next = cur + 1;
		if (list.packedMode && list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
			int curPage = cur >>> TokenList.PACKED_SHIFT;
			if (list.packedMetaB[curPage] == null) {
				long[] curPa = list.packedMetaA[curPage];
				if ((((int) ((curPa[cur & TokenList.PACKED_MASK] >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) != ttype) {
					return -1;
				}
				if (next < sz && cts.cachedLT1 == null && cts.cachedLTMinus1 == null) {
					int nextPage = next >>> TokenList.PACKED_SHIFT;
					if (list.packedMetaB[nextPage] == null) {
						long[] nextPa = nextPage == curPage ? curPa : list.packedMetaA[nextPage];
						long nextM = nextPa[next & TokenList.PACKED_MASK];
						if (((int) ((nextM >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == cts.channel
								|| (((int) ((nextM >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) == Token.EOF) {
							cts.p = next;
							bindCompactPage(state, list, nextPage, nextPa, sz);
							return cur;
						}
					}
				}
				int res = FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, next, cts.channel, 0);
				bindPage(state, list, cts.p);
				return res;
			}
		}
		int res = FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, next, cts.channel, ttype);
		bindPage(state, list, cts.p);
		return res;
	}

	private static int refreshAndTryConsume(@NotNull CommonTokenStream cts,
											@NotNull FlatCstParserSupport.SessionState state)
	{
		int cur = cts.p;
		TokenList list = cts.fastTokens;
		int sz = list.size;
		if ((cur & ~0x3FFFFFFF) != 0 || cur >= sz) {
			invalidate(state);
			return -1;
		}
		int next = cur + 1;
		if (next < sz && cts.cachedLT1 == null && cts.cachedLTMinus1 == null
				&& list.packedMode && list.chunks == null && list.packedDeltaChunks == null && sz == list.packedSize) {
			int nextPage = next >>> TokenList.PACKED_SHIFT;
			if (list.packedMetaB[nextPage] == null) {
				long[] nextPa = list.packedMetaA[nextPage];
				long nextM = nextPa[next & TokenList.PACKED_MASK];
				if (((int) ((nextM >>> TokenList.COMPACT_CHANNEL_SHIFT) & 0x3L)) == cts.channel
						|| (((int) ((nextM >>> TokenList.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1) == Token.EOF) {
					cts.p = next;
					bindCompactPage(state, list, nextPage, nextPa, sz);
					return cur;
				}
			}
		}
		int res = FlatCstRecoverySupport.advancePackedSlow(cts, list, cur, next, cts.channel, 0);
		bindPage(state, list, cts.p);
		return res;
	}
}
