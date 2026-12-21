/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Cold-path and bridge helpers extracted from {@link FlatLexerTable} to keep
 * the hot table scanner concise and single-responsibility: cursor-array batch
 * delegation, multi-line DFA walking, LF self-loop advancement, leading
 * multi-line run scanning, and non-plain channel/skip record packing.
 */
final class FlatLexerTableSupport {

	private FlatLexerTableSupport() {
	}

	static boolean isLineBreak(@NotNull String data, int limit, int nextIdx, int ch) {
		return ch == '\n' || (ch == '\r' && (nextIdx >= limit || data.charAt(nextIdx) != '\n'));
	}

	/**
	 * Cursor-array bridge backing {@link DFA#scanFlatStringBatch}, delegating
	 * 100% of scanning to {@link FlatLexerTable#scanPage} with zero duplicated
	 * walk logic.
	 */
	static int scanBatch(@NotNull FlatLexerTable tbl,
						 @NotNull DFA owner,
						 @NotNull String data,
						 int limit,
						 @NotNull long[] outCompact,
						 int outLimit,
						 @NotNull int[] cursor)
	{
		int outOff = cursor[5];
		if (outOff >= outLimit) {
			cursor[3] = FlatLexerTable.STOP_FULL;
			return 0;
		}
		int keep = cursor[3];
		if (keep < -1 || keep > 0) {
			cursor[3] = FlatLexerTable.STOP_SLOW;
			return 0;
		}
		String src = (limit == data.length()) ? data : data.substring(0, limit);
		LexerATNSimulator tmp = new LexerATNSimulator(owner.atnStartState.atn);
		int pos = cursor[0];
		tmp.setLine(cursor[1]);
		tmp.setCharPositionInLine(pos - cursor[2]);
		int flags = cursor[4] & 3;
		int total = 0;
		int stop = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int cap = outOff + Math.min(256, outLimit - outOff);
			boolean direct = cap <= 256;
			long[] dest = direct ? outCompact : new long[cap - outOff];
			int dOff = direct ? outOff : 0;
			int dLim = direct ? cap : dest.length;
			long res = tbl.scanPage(src, dest, pos, tmp, FlatLexerTable.packPageParams(dOff, dLim, flags, keep));
			int w = (int) (res & 0xFFFFL);
			stop = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (w > 0 && !direct) {
				System.arraycopy(dest, 0, outCompact, outOff, w);
			}
			outOff += w;
			total += w;
			if (stop != FlatLexerTable.STOP_FULL) {
				break;
			}
		}
		cursor[0] = pos;
		cursor[1] = tmp.getLine();
		cursor[2] = pos - tmp.getCharPositionInLine();
		cursor[3] = stop;
		cursor[5] = outOff;
		return total;
	}

	/**
	 * Cold multi-line DFA walk supporting both direct {@code byte[]} and
	 * compressed {@code short[]} transition tables with zero heap allocation.
	 * Returns packed {@code (lineDelta << 44) | (acceptCol << 33) | (acceptPos << 13) | acceptState}
	 * ({@code >= 0L}), or {@link FlatLexerTable#WALK_MISS}/{@link FlatLexerTable#WALK_SLOW}.
	 */
	static long walkWithLineBreaks(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   int limit,
								   int tokenStart,
								   int startEdge)
	{
		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;

		int pos = tokenStart;
		int t = data.charAt(pos);
		int lineDelta = 0;
		int lineStartPos = 0;
		int acceptState = 0;
		int acceptPos = pos;
		int acceptLineDelta = 0;
		int acceptLineStart = 0;
		int s = startEdge;

		while (true) {
			pos++;
			if (t <= '\r' && isLineBreak(data, limit, pos, t)) {
				lineDelta++;
				lineStartPos = pos;
			}
			int m = metaArr[s];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long lo = sm[s << 1];
				long hi = sm[(s << 1) | 1];
				long sl = FlatLexerTable.scanSelfLoop(data, limit, pos, lo, hi);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if ((m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					long lf = advanceLfSelfLoop(data, limit, pos, lo, hi);
					if (lf < 0L) {
						return FlatLexerTable.WALK_SLOW;
					}
					pos = (int) (lf & 0xFFFFFL);
					lineDelta += (int) (lf >>> 40);
					lineStartPos = (int) ((lf >>> 20) & 0xFFFFFL);
					t = pos < limit ? data.charAt(pos) : IntStream.EOF;
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
					acceptLineDelta = lineDelta;
					acceptLineStart = lineStartPos;
					if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
						break;
					}
				}
			}
			else {
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
					acceptLineDelta = lineDelta;
					acceptLineStart = lineStartPos;
				}
				t = pos < limit ? data.charAt(pos) : IntStream.EOF;
			}

			if (t < 0) {
				if ((m & FlatLexerTable.FLAG_EOF_ERROR) == 0) {
					return FlatLexerTable.WALK_MISS;
				}
				break;
			}
			if (t >= 128) {
				return FlatLexerTable.WALK_MISS;
			}
			int next = btr != null ? btr[(s << 7) | t] : tr[(s << sh) | (cc[t] & 0xFF)];
			if (next > 0) {
				s = next;
				continue;
			}
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (next <= -2) {
				acceptState = -next - 1;
				pos++;
				if (t <= '\r' && isLineBreak(data, limit, pos, t)) {
					lineDelta++;
					lineStartPos = pos;
				}
				acceptPos = pos;
				acceptLineDelta = lineDelta;
				acceptLineStart = lineStartPos;
				break;
			}
			return FlatLexerTable.WALK_MISS;
		}

		if (acceptState == 0) {
			return FlatLexerTable.WALK_SLOW;
		}
		int acceptCol = acceptLineDelta == 0 ? 0 : (acceptPos - acceptLineStart);
		if (acceptPos >= (1 << 20) || acceptLineDelta >= (1 << 14) || acceptCol < 0 || acceptCol >= (1 << 11)) {
			return FlatLexerTable.WALK_SLOW;
		}
		return (((long) acceptLineDelta) << 44)
			| (((long) acceptCol) << 33)
			| (((long) acceptPos) << 13)
			| (acceptState & 0x1FFFL);
	}

	/**
	 * Zero-allocation multi-line LF self-loop continuation returning packed
	 * {@code (lineDelta << 40) | (lineStartPos << 20) | pos}, or {@code -1L} on
	 * range overflow.
	 */
	private static long advanceLfSelfLoop(@NotNull String data, int limit, int pos, long lo, long hi) {
		int lineDelta = 0;
		int lineStartPos;
		int nextT;
		do {
			pos++;
			lineDelta++;
			lineStartPos = pos;
			long sl = FlatLexerTable.scanSelfLoop(data, limit, pos, lo, hi);
			pos = (int) sl;
			nextT = (int) (sl >>> 32);
		} while (nextT == '\n');
		if (pos >= (1 << 20) || lineDelta >= (1 << 14)) {
			return -1L;
		}
		return (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | pos;
	}

	/**
	 * Outlined non-plain ({@code -> skip} / {@code -> channel(c)} / slow)
	 * classification: returns {@code >= 0L} compact record, {@code -2L} to
	 * skip/discard in place, {@code -3L} on compact overflow, or {@code -1L}
	 * for slow bailout.
	 */
	static long packNonPlain(int accMeta,
							 int packedParams,
							 int tokenStart,
							 int acceptPos,
							 int limit,
							 long lineAndStart)
	{
		final int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		final int flags = (packedParams >>> 12) & 0x3;
		if (kind == FlatLexerTable.KIND_SKIP) {
			return ((flags & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0 && acceptPos > tokenStart && acceptPos < limit) ? -2L : -1L;
		}
		if (kind != FlatLexerTable.KIND_CHANNEL || (flags & FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) == 0) {
			return -1L;
		}
		final int keepChannel = (packedParams & 0xFFF) - 1;
		int ch = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
		if (keepChannel >= 0 && ch != keepChannel) {
			return (acceptPos > tokenStart && acceptPos < limit) ? -2L : -1L;
		}
		int type = accMeta & FlatLexerTable.META_TYPE_MASK;
		int len = acceptPos - tokenStart;
		int tokenLine = (int) (lineAndStart >>> 32);
		int col = tokenStart - (int) lineAndStart;
		if (((tokenStart >>> 19) | (len >>> 8) | (ch >>> 2) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
			return -3L;
		}
		return (((long) tokenStart) << FlatLexerTable.COMPACT_START_SHIFT)
			| (((long) len) << FlatLexerTable.COMPACT_LEN_SHIFT)
			| (((long) (type + 1)) << FlatLexerTable.COMPACT_TYPE_SHIFT)
			| (((long) ch) << FlatLexerTable.COMPACT_CHANNEL_SHIFT)
			| (((long) tokenLine) << FlatLexerTable.COMPACT_LINE_SHIFT)
			| (col & 0x3FFL);
	}

	/**
	 * Outlined complex-token handler for {@link FlatLexerTable}'s multi-char
	 * step handler: covers multi-line {@link FlatLexerTable#WALK_LINE_BREAK}
	 * walks, non-plain ({@code -> skip} / {@code -> channel(c)}) records,
	 * 1-char non-plain terminals, and DFA misses/slow exits without inflating
	 * {@code scanChunk}'s bytecode footprint.
	 *
	 * @return {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | wroteBit}
	 */
	static long handleComplexToken(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   @NotNull long[] outCompact,
								   int outOff,
								   int tokenStart,
								   int edge,
								   long walked,
								   @NotNull LexerATNSimulator interp,
								   int packedParams)
	{
		final int limit = data.length();
		final int tokenLine = interp.getLine();
		final int tokenLineStart = tokenStart - interp.getCharPositionInLine();
		int acceptState;
		int acceptPos;
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;

		if (edge > 0) {
			if (walked > 0L) {
				acceptState = (int) walked;
				acceptPos = (int) (walked >>> 32);
			}
			else if (walked == FlatLexerTable.WALK_LINE_BREAK) {
				long ml = walkWithLineBreaks(tbl, data, limit, tokenStart, edge);
				if (ml < 0L) {
					return stopMissOrSlow(tbl, ml == FlatLexerTable.WALK_MISS);
				}
				acceptState = (int) (ml & 0x1FFFL);
				acceptPos = (int) ((ml >>> 13) & 0xFFFFFL);
				int ld = (int) (ml >>> 44);
				if (ld != 0) {
					acceptLine = tokenLine + ld;
					acceptLineStart = acceptPos - (int) ((ml >>> 33) & 0x7FFL);
				}
			}
			else {
				return stopMissOrSlow(tbl, walked == FlatLexerTable.WALK_MISS);
			}
		}
		else if (edge < FlatLexerTable.START_PLAIN_MIN) {
			int t = data.charAt(tokenStart);
			acceptState = -edge - FlatLexerTable.TERM_NON_PLAIN_BASE;
			acceptPos = tokenStart + 1;
			if ((t == '\n' || t == '\r') && isLineBreak(data, limit, acceptPos, t)) {
				acceptLine = tokenLine + 1;
				acceptLineStart = acceptPos;
			}
		}
		else {
			return stopMissOrSlow(tbl, edge == FlatLexerTable.EDGE_MISS);
		}

		int accMeta = tbl.stateMeta[acceptState];
		int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		if (kind == FlatLexerTable.KIND_PLAIN) {
			int len = acceptPos - tokenStart;
			int col = tokenStart - tokenLineStart;
			if (((tokenStart >>> 19) | (len >>> 8) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
				return ((long) FlatLexerTable.STOP_OVERFLOW) << 16;
			}
			int type = accMeta & FlatLexerTable.META_TYPE_MASK;
			outCompact[outOff] = (((long) tokenStart) << FlatLexerTable.COMPACT_START_SHIFT)
				| (((long) len) << FlatLexerTable.COMPACT_LEN_SHIFT)
				| (((long) (type + 1)) << FlatLexerTable.COMPACT_TYPE_SHIFT)
				| (((long) tokenLine) << FlatLexerTable.COMPACT_LINE_SHIFT)
				| (col & 0x3FFL);
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return (((long) acceptPos) << 32) | 1L;
		}
		long packed = packNonPlain(accMeta, packedParams,
			tokenStart, acceptPos, limit, (((long) tokenLine) << 32) | (tokenLineStart & 0xFFFFFFFFL));
		if (packed == -2L) {
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return ((long) acceptPos) << 32;
		}
		if (packed >= 0L) {
			outCompact[outOff] = packed;
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return (((long) acceptPos) << 32) | 1L;
		}
		return ((long) (packed == -3L ? FlatLexerTable.STOP_OVERFLOW : FlatLexerTable.STOP_SLOW)) << 16;
	}

	private static long stopMissOrSlow(@NotNull FlatLexerTable tbl, boolean isMiss) {
		if (isMiss) {
			tbl.owner.recordFlatMiss(tbl);
			return ((long) FlatLexerTable.STOP_MISS) << 16;
		}
		return ((long) FlatLexerTable.STOP_SLOW) << 16;
	}

	/**
	 * Zero-allocation leading multi-line skip/hidden run scanner returning
	 * packed {@code (nextChar << 54) | (lineDelta << 40) | (lineStartPos << 20) | pos}
	 * ({@code >= 0L}), or {@code -1L} when hitting EOF, non-ASCII, non-CR-free
	 * {@code '\r'}, or coordinate overflow.
	 */
	static long scanLeadingRun(@NotNull String data, int limit, int pos, long maskLo, boolean crFree) {
		int t = data.charAt(pos);
		int lineDelta = 0;
		int lineStartPos = 0;
		if (t < ' ' && isLineBreak(data, limit, pos + 1, t)) {
			lineDelta++;
			lineStartPos = pos + 1;
		}
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c < 128 && (c != '\r' || crFree)) {
					if (p >= (1 << 20) || lineDelta >= (1 << 14)) {
						return -1L;
					}
					return (((long) c) << 54) | (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | p;
				}
				return -1L;
			}
			if (c < ' ' && isLineBreak(data, limit, p + 1, c)) {
				lineDelta++;
				lineStartPos = p + 1;
			}
			p++;
		}
		return -1L;
	}
}
