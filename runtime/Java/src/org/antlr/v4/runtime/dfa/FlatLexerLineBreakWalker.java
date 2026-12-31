/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private cold multi-line walker, leading-run scanners (both BMP
 * {@link String} and 8-bit Latin-1 {@code byte[]}), and cursor-array batch
 * bridge extracted from {@link FlatLexerTableSupport} and
 * {@link FlatLexerByteScanner} so each flat-lexer collaborator stays focused
 * and well under the 1,000-LOC ceiling.
 */
final class FlatLexerLineBreakWalker {

	private FlatLexerLineBreakWalker() {
	}

	/**
	 * Returns whether {@code ch} ends a line by itself.
	 *
	 * <p>{@code '\n'} is always a break. {@code '\r'} is a break only when
	 * {@code nextIdx} is at or past {@code limit}, or the character at
	 * {@code nextIdx} is not {@code '\n'}.</p>
	 *
	 * @param data input that holds the character after {@code ch}; not {@code null}
	 * @param limit exclusive end index
	 * @param nextIdx index immediately after {@code ch}
	 * @param ch character just read
	 * @return {@code true} when {@code ch} is a line break on its own
	 */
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
		tmp.syncFastLinePos(cursor[1], pos - cursor[2]);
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
	 * Forwarding overload for BMP {@link String} inputs into the unified
	 * multi-line DFA walker.
	 *
	 * @param tbl active flat lexer table
	 * @param data BMP input string
	 * @param limit exclusive end index in {@code data}
	 * @param tokenStart start index of the token in {@code data}
	 * @param startEdge positive non-terminal DFA state reached after {@code data.charAt(tokenStart)}
	 * @return packed accept coordinates ({@code >= 0L}), or {@link FlatLexerTable#WALK_MISS}
	 *         / {@link FlatLexerTable#WALK_SLOW}
	 */
	static long walkWithLineBreaks(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   int limit,
								   int tokenStart,
								   int startEdge)
	{
		return walkWithLineBreaks(tbl, data, null, limit, tokenStart, startEdge);
	}

	/**
	 * Forwarding overload for 8-bit Latin-1 {@code byte[]} inputs into the
	 * unified multi-line DFA walker.
	 *
	 * @param tbl active flat lexer table
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param tokenStart start index of the token in {@code data}
	 * @param startEdge positive non-terminal DFA state reached after {@code data[tokenStart] & 0xFF}
	 * @return packed accept coordinates ({@code >= 0L}), or {@link FlatLexerTable#WALK_MISS}
	 *         / {@link FlatLexerTable#WALK_SLOW}
	 */
	static long walkWithLineBreaks(@NotNull FlatLexerTable tbl,
								   @NotNull byte[] data,
								   int limit,
								   int tokenStart,
								   int startEdge)
	{
		return walkWithLineBreaks(tbl, null, data, limit, tokenStart, startEdge);
	}

	/**
	 * Unified cold multi-line DFA walk supporting both BMP {@link String} and
	 * 8-bit Latin-1 {@code byte[]} inputs over direct {@code byte[]} and
	 * compressed {@code short[]} transition tables with zero heap allocation.
	 *
	 * <p>Kept {@code private} so callers must enter through the type-safe
	 * {@code String} or {@code byte[]} 5-argument overloads, guaranteeing
	 * exactly one non-null input buffer.</p>
	 *
	 * @param tbl active flat lexer table
	 * @param strData BMP input string, or {@code null} when scanning {@code byteData}
	 * @param byteData Latin-1 input bytes, or {@code null} when scanning {@code strData}
	 * @param limit exclusive end index in the active input
	 * @param tokenStart start index of the token
	 * @param startEdge positive non-terminal DFA state reached after the first character
	 * @return packed {@code (lineDelta << 44) | (acceptCol << 33) | (acceptPos << 13) | acceptState}
	 *         ({@code >= 0L}), or {@link FlatLexerTable#WALK_MISS}/{@link FlatLexerTable#WALK_SLOW}
	 */
	private static long walkWithLineBreaks(@NotNull FlatLexerTable tbl,
										   @Nullable String strData,
										   @Nullable byte[] byteData,
										   int limit,
										   int tokenStart,
										   int startEdge)
	{
		final boolean isBytes = byteData != null;
		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;

		int pos = tokenStart;
		int t = isBytes ? (byteData[pos] & 0xFF) : strData.charAt(pos);
		int lineDelta = 0;
		int lineStartPos = 0;
		int acceptState = 0;
		int acceptPos = pos;
		int acceptLineDelta = 0;
		int acceptLineStart = 0;
		int s = startEdge;

		while (true) {
			pos++;
			if ((t == '\n' || t == '\r')
					&& (isBytes ? FlatLexerByteScanner.isLineBreak(byteData, limit, pos, t)
								: isLineBreak(strData, limit, pos, t))) {
				lineDelta++;
				lineStartPos = pos;
			}
			int m = metaArr[s];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long rawLo = sm[s << 1];
				long lo = rawLo & ~FlatLexerExclusionScanner.EXCLUSION_TAG_BITS;
				long hi = sm[(s << 1) | 1];
				long ex = -2L;
				if ((rawLo & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L
						&& (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0) {
					long desc = FlatLexerExclusionScanner.descriptorOf(sm, s);
					boolean crLoop = (m & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0;
					ex = isBytes
						? scanExclMultilineBytes(byteData, limit, pos, desc, crLoop)
						: scanExclMultiline(strData, limit, pos, desc, crLoop);
				}
				if (ex == -1L) {
					return FlatLexerTable.WALK_SLOW;
				}
				if (ex >= 0L) {
					pos = (int) (ex & 0xFFFFFL);
					int exLd = (int) (ex >>> 40);
					if (exLd != 0) {
						lineDelta += exLd;
						lineStartPos = (int) ((ex >>> 20) & 0xFFFFFL);
					}
					t = charAtOrEof(strData, byteData, limit, pos);
				}
				else {
					long sl = isBytes
						? FlatLexerByteScanner.scanSelfLoopMasks(byteData, limit, pos, lo, hi)
						: FlatLexerTable.scanSelfLoop(strData, limit, pos, lo, hi);
					pos = (int) sl;
					t = (int) (sl >>> 32);
					if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
							&& (t == '\n' || t == '\r')) {
						long lr = advanceLineSelfLoop(strData, byteData,
							(((long) limit) << 32) | (pos & 0xFFFFFFFFL), lo, hi, m);
						if (lr == -1L) {
							return FlatLexerTable.WALK_SLOW;
						}
						if (lr >= 0L) {
							pos = (int) (lr & 0xFFFFFL);
							lineDelta += (int) (lr >>> 40);
							lineStartPos = (int) ((lr >>> 20) & 0xFFFFFL);
							t = charAtOrEof(strData, byteData, limit, pos);
						}
					}
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
					acceptLineDelta = lineDelta;
					acceptLineStart = lineStartPos;
					// FLAG_SEALED_EXIT guarantees !lfLoop && !crLoop && raw['\r'] == EDGE_ERROR
					// && raw['\n'] == EDGE_ERROR && FLAG_EOF_ERROR; lookahead '\r' is unconsumed.
					if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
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
				t = charAtOrEof(strData, byteData, limit, pos);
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
				s = next & FlatLexerTable.STATE_ID_MASK;
				continue;
			}
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (next <= -2) {
				acceptState = -next - 1;
				pos++;
				if ((t == '\n' || t == '\r')
						&& (isBytes ? FlatLexerByteScanner.isLineBreak(byteData, limit, pos, t)
									: isLineBreak(strData, limit, pos, t))) {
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

	private static int charAtOrEof(@Nullable String strData, @Nullable byte[] byteData, int limit, int pos) {
		if (pos >= limit) {
			return IntStream.EOF;
		}
		return byteData != null ? (byteData[pos] & 0xFF) : strData.charAt(pos);
	}

	static long scanExclMultiline(@NotNull String data, int limit, int pos, long desc, boolean crLoop) {
		if ((desc & (FlatLexerExclusionScanner.DESC_NON_ASCII | FlatLexerExclusionScanner.DESC_CTRL_RANGE))
				!= FlatLexerExclusionScanner.DESC_NON_ASCII) {
			return -2L;
		}
		int stopCount = (int) (desc & 7L);
		int a = (int) ((desc >>> 8) & 0x7FL);
		int endPos;
		int stopChar;
		if (stopCount == 1 && crLoop) {
			int idx = data.indexOf(a, pos);
			endPos = (idx < 0 || idx >= limit) ? limit : idx;
			stopChar = -1;
		}
		else if (stopCount == 2 && !crLoop && a == '\r') {
			// Single linear pass: avoids O(n^2) indexOf rescans on CRLF or '\r' runs in Java 8.
			endPos = limit;
			stopChar = (int) ((desc >>> 16) & 0x7FL);
		}
		else {
			return -2L;
		}
		int lineDelta = 0;
		int lineStartPos = 0;
		for (int p = pos; p < endPos; p++) {
			char c = data.charAt(p);
			if (c == stopChar) {
				endPos = p;
				break;
			}
			if (c <= '\r') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p + 1;
				}
				else if (c == '\r') {
					if (!crLoop) {
						endPos = p;
						break;
					}
					if (p + 1 < limit && data.charAt(p + 1) == '\n') {
						p++;
					}
					lineDelta++;
					lineStartPos = p + 1;
				}
			}
		}
		if (endPos >= (1 << 20) || lineDelta >= (1 << 14)) {
			return -1L;
		}
		return (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | endPos;
	}

	/**
	 * Single-pass {@code O(n)} multiline exclusion scanner for 8-bit Latin-1
	 * {@code byte[]} inputs (5 GPRs, {@code <= 325 B}).
	 *
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos starting byte index
	 * @param desc exclusion descriptor from {@link FlatLexerExclusionScanner#descriptorOf}
	 * @param crLoop whether {@code '\r'} belongs to the state's self-loop
	 * @return packed {@code (lineDelta << 40) | (lineStartPos << 20) | endPos} ({@code >= 0L}),
	 *         {@code -1L} on coordinate overflow, or {@code -2L} if ineligible
	 */
	static long scanExclMultilineBytes(@NotNull byte[] data, int limit, int pos, long desc, boolean crLoop) {
		if ((desc & (FlatLexerExclusionScanner.DESC_NON_ASCII | FlatLexerExclusionScanner.DESC_CTRL_RANGE))
				!= FlatLexerExclusionScanner.DESC_NON_ASCII) {
			return -2L;
		}
		int stopCount = (int) (desc & 7L);
		int a = (int) ((desc >>> 8) & 0x7FL);
		int stopChar;
		if (stopCount == 1 && crLoop) {
			stopChar = a;
		}
		else if (stopCount == 2 && !crLoop && a == '\r') {
			stopChar = (int) ((desc >>> 16) & 0x7FL);
		}
		else {
			return -2L;
		}
		int endPos = limit;
		int lineDelta = 0;
		int lineStartPos = 0;
		for (int p = pos; p < limit; p++) {
			int c = data[p] & 0xFF;
			if (c == stopChar) {
				endPos = p;
				break;
			}
			if (c <= '\r') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p + 1;
				}
				else if (c == '\r') {
					if (!crLoop) {
						endPos = p;
						break;
					}
					if (p + 1 < limit && data[p + 1] == '\n') {
						p++;
					}
					lineDelta++;
					lineStartPos = p + 1;
				}
			}
		}
		if (endPos >= (1 << 20) || lineDelta >= (1 << 14)) {
			return -1L;
		}
		return (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | endPos;
	}

	private static long advanceLineSelfLoop(@Nullable String strData,
											@Nullable byte[] byteData,
											long posAndLimit,
											long lo,
											long hi,
											int meta)
	{
		final int limit = (int) (posAndLimit >>> 32);
		int pos = (int) posAndLimit;
		int lineDelta = 0;
		int lineStartPos = 0;
		int nextT = charAtOrEof(strData, byteData, limit, pos);
		while (true) {
			int step = lineSelfLoopStep(strData, byteData, limit, pos, nextT, meta);
			if (step == 0) {
				break;
			}
			pos += step;
			lineDelta++;
			lineStartPos = pos;
			long sl = byteData != null
				? FlatLexerByteScanner.scanSelfLoopMasks(byteData, limit, pos, lo, hi)
				: FlatLexerTable.scanSelfLoop(strData, limit, pos, lo, hi);
			pos = (int) sl;
			nextT = (int) (sl >>> 32);
		}
		if (lineDelta == 0) {
			return -2L;
		}
		if (pos >= (1 << 20) || lineDelta >= (1 << 14)) {
			return -1L;
		}
		return (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | pos;
	}

	private static int lineSelfLoopStep(@Nullable String strData,
										@Nullable byte[] byteData,
										int limit,
										int pos,
										int ch,
										int meta)
	{
		final boolean lfLoop = (meta & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0;
		if (ch == '\n') {
			return lfLoop ? 1 : 0;
		}
		if (ch != '\r' || (meta & FlatLexerTable.FLAG_CR_SELF_LOOP) == 0) {
			return 0;
		}
		if (charAtOrEof(strData, byteData, limit, pos + 1) == '\n') {
			return lfLoop ? 2 : 0;
		}
		return 1;
	}

	/**
	 * Line-free leading whitespace/hidden run scanner returning packed
	 * {@code (((long) nextChar) << 32) | endPos} ({@code nextChar == -1} at
	 * EOF when {@code eofError} is proven), or {@link Long#MIN_VALUE} on bailout.
	 */
	static long scanLeadingRunLineFree(@NotNull String data, int limit, int pos, long maskLo,
									   boolean crFree, boolean eofError)
	{
		int p = pos + 1;
		while (p < limit) {
			int c = data.charAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				return (c < 128 && (c != '\r' || crFree)) ? ((((long) c) << 32) | p) : Long.MIN_VALUE;
			}
			p++;
		}
		return eofError ? ((-1L << 32) | limit) : Long.MIN_VALUE;
	}

	/**
	 * Line-free leading whitespace/hidden run scanner for 8-bit Latin-1
	 * {@code byte[]} inputs.
	 *
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos start byte index of the leading run
	 * @param maskLo 64-bit ASCII mask of skipped or hidden bytes in {@code 0..63}
	 * @param crFree whether {@code '\r'} can terminate the run cleanly
	 * @param eofError whether EOF immediately terminates cleanly without slow fallback
	 * @return packed {@code (((long) nextChar) << 32) | endPos} ({@code nextChar == -1} at EOF),
	 *         or {@link Long#MIN_VALUE} on bailout
	 */
	static long scanLeadingRunLineFreeBytes(@NotNull byte[] data, int limit, int pos, long maskLo,
											boolean crFree, boolean eofError)
	{
		int p = pos + 1;
		while (p < limit) {
			int c = data[p];
			if (c < 0 || c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				return (c >= 0 && (c != '\r' || crFree)) ? ((((long) c) << 32) | p) : Long.MIN_VALUE;
			}
			p++;
		}
		return eofError ? ((-1L << 32) | limit) : Long.MIN_VALUE;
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
		int p = pos + 1;
		if (t < ' ') {
			if (t == '\n') {
				lineDelta++;
				lineStartPos = p;
			}
			else if (t == '\r') {
				int step = crLineBreakStep(data, limit, p, maskLo);
				if (step >= 0) {
					p += step;
					lineDelta++;
					lineStartPos = p;
				}
			}
		}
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
			p++;
			if (c < ' ') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p;
				}
				else if (c == '\r') {
					int step = crLineBreakStep(data, limit, p, maskLo);
					if (step >= 0) {
						p += step;
						lineDelta++;
						lineStartPos = p;
					}
				}
			}
		}
		return -1L;
	}

	/**
	 * Zero-allocation leading multi-line skip/hidden run scanner for 8-bit
	 * Latin-1 {@code byte[]} inputs.
	 *
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos start byte index of the leading run
	 * @param maskLo 64-bit ASCII mask of skipped or hidden bytes in {@code 0..63}
	 * @param crFree whether {@code '\r'} can terminate the run cleanly
	 * @return packed {@code (nextChar << 54) | (lineDelta << 40) | (lineStartPos << 20) | pos}
	 *         ({@code >= 0L}), or {@code -1L} on EOF, non-ASCII, non-CR-free {@code '\r'}, or overflow
	 */
	static long scanLeadingRunBytes(@NotNull byte[] data, int limit, int pos, long maskLo, boolean crFree) {
		int p = pos;
		int c = data[p] & 0xFF;
		int lineDelta = 0;
		int lineStartPos = 0;
		while (true) {
			p++;
			if (c <= '\r') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p;
				}
				else if (c == '\r') {
					boolean crlf = p < limit && data[p] == '\n';
					if (!crlf || ((maskLo >>> '\n') & 1L) != 0L) {
						if (crlf) {
							p++;
						}
						lineDelta++;
						lineStartPos = p;
					}
				}
			}
			if (p >= limit) {
				return -1L;
			}
			c = data[p];
			if (c < 0 || c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c >= 0 && (c != '\r' || crFree) && p < (1 << 20) && lineDelta < (1 << 14)) {
					return (((long) c) << 54) | (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | p;
				}
				return -1L;
			}
		}
	}

	private static int crLineBreakStep(@NotNull String data, int limit, int nextPos, long maskLo) {
		if (nextPos < limit && data.charAt(nextPos) == '\n') {
			return ((maskLo >>> '\n') & 1L) != 0L ? 1 : -1;
		}
		return 0;
	}
}
