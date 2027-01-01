/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Zero-allocation {@code char[2048]}-window multiline walker for
 * {@link FlatLexerCharChunkScanner} on JDK 21+ JVMs.
 *
 * <p>Reuses {@link FlatLexerCharChunkScanner}'s already-borrowed
 * {@code char[2048]} scratch buffer to walk multiline tokens (such as block
 * comments and multiline whitespace) directly over {@code char[]} without
 * per-character {@link String#charAt(int)} / {@code StringUTF16.charAt}
 * dispatch. When a token crosses the active window boundary, the buffer is
 * refilled in {@value FlatLexerCharChunkScanner#CHUNK_CHARS}-char windows in
 * strict {@code O(n)} time and {@link #FLAG_BUF_REFILLED} is stamped on the
 * packed return value so the caller unconditionally invalidates its cached
 * window coordinates.</p>
 */
final class FlatLexerCharChunkMultilineWalker {

	/**
	 * Bit 62 stamped on non-negative packed walk results whenever {@code buf}
	 * was refilled during the walk, signaling {@link FlatLexerCharChunkScanner}
	 * to invalidate its cached {@code [chunkBase, chunkEnd)} window.
	 */
	static final long FLAG_BUF_REFILLED = 1L << 62;

	private static final int EXCL_FLAG_CR_LOOP = 1;
	private static final int EXCL_FLAG_LAST_WINDOW = 2;
	private static final long EXCL_RESULT_REFILL = 1L << 40;

	private FlatLexerCharChunkMultilineWalker() {
	}

	/**
	 * Walks a multiline token starting at {@code tokenStart} over the active
	 * {@code char[]} window {@code [chunkBase, chunkEnd)}, refilling
	 * {@code buf} via {@link String#getChars(int, int, char[], int)} whenever
	 * the token spans beyond {@code chunkEnd}.
	 *
	 * <p>Strictly preserves 1-for-1 behavioral parity with
	 * {@link FlatLexerLineBreakWalker#walkWithLineBreaks(FlatLexerTable, String, int, int, int)}
	 * across LF, CRLF (including CRLF straddling exact {@code buf[2047]/buf[0]}
	 * boundaries), bare CR, non-ASCII characters, unterminated tokens at EOF,
	 * coordinate overflows, and {@link FlatLexerTable#WALK_MISS} /
	 * {@link FlatLexerTable#WALK_SLOW}.</p>
	 *
	 * @param tbl active flat lexer table
	 * @param data full BMP input string
	 * @param buf borrowed {@code char[CHUNK_CHARS]} scratch window
	 * @param winCoords packed {@code (((long) chunkBase) << 32) | (chunkEnd & 0xFFFFFFFFL)}
	 * @param tokenStart global start index of the token in {@code data}
	 * @param startEdge positive non-terminal DFA state reached after {@code data.charAt(tokenStart)}
	 * @return packed {@code [FLAG_BUF_REFILLED] | (lineDelta << 44) | (acceptCol << 33) | (acceptPos << 13) | acceptState}
	 *         ({@code >= 0L}), or {@link FlatLexerTable#WALK_MISS} / {@link FlatLexerTable#WALK_SLOW}
	 *         (on any negative return, callers must conservatively invalidate their cached window)
	 */
	static long walkWithLineBreaksChars(@NotNull FlatLexerTable tbl,
										@NotNull String data,
										@NotNull char[] buf,
										long winCoords,
										int tokenStart,
										int startEdge)
	{
		final int limit = data.length();
		int winBase = (int) (winCoords >>> 32);
		int winEnd = (int) winCoords;
		boolean refilled = false;
		if (tokenStart < winBase || tokenStart >= winEnd) {
			winBase = tokenStart;
			winEnd = Math.min(tokenStart + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
			data.getChars(winBase, winEnd, buf, 0);
			refilled = true;
		}

		final byte[] btr = tbl.directTrans;
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;

		int pos = tokenStart;
		int t = buf[pos - winBase];
		int lineDelta = 0;
		int lineStartPos = 0;
		int acceptState = 0;
		int acceptPos = pos;
		int acceptLineDelta = 0;
		int acceptLineStart = 0;
		int s = startEdge;

		while (true) {
			pos++;
			if ((t == '\n' || t == '\r') && isLineBreakChars(data, buf, winBase, winEnd, limit, pos, t)) {
				lineDelta++;
				lineStartPos = pos;
			}
			int m = metaArr[s];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long rawLo = sm[s << 1];
				long lo = rawLo & ~FlatLexerExclusionScanner.EXCLUSION_TAG_BITS;
				long hi = sm[(s << 1) | 1];
				boolean handledExcl = false;
				if ((rawLo & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) != 0L
						&& (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0) {
					long desc = FlatLexerExclusionScanner.descriptorOf(sm, s);
					int exclFlags = (m & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0 ? EXCL_FLAG_CR_LOOP : 0;
					while (true) {
						if (pos >= limit) {
							handledExcl = true;
							break;
						}
						if (pos >= winEnd) {
							winBase = pos;
							winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
							data.getChars(winBase, winEnd, buf, 0);
							refilled = true;
						}
						int wf = exclFlags | (winEnd == limit ? EXCL_FLAG_LAST_WINDOW : 0);
						long ex = scanExclMultilineChars(buf, pos - winBase, winEnd - winBase, desc, wf);
						if (ex == -2L) {
							break;
						}
						handledExcl = true;
						int endLocal = (int) (ex & 0x1FFFL);
						int exLd = (int) ((ex >>> 26) & 0x3FFFL);
						pos = winBase + endLocal;
						if (exLd != 0) {
							lineDelta += exLd;
							lineStartPos = winBase + (int) ((ex >>> 13) & 0x1FFFL);
						}
						if (pos >= (1 << 20) || lineDelta >= (1 << 14)) {
							return FlatLexerTable.WALK_SLOW;
						}
						if ((ex & EXCL_RESULT_REFILL) == 0L) {
							break;
						}
						// Crossed window end (or stopped before trailing '\r' at buf[localEnd - 1]):
						// refill from pos so next iteration sees full window starting at pos.
						winBase = pos;
						winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
						data.getChars(winBase, winEnd, buf, 0);
						refilled = true;
					}
					if (handledExcl) {
						if (pos >= limit) {
							t = IntStream.EOF;
						}
						else {
							if (pos >= winEnd) {
								winBase = pos;
								winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
								data.getChars(winBase, winEnd, buf, 0);
								refilled = true;
							}
							t = buf[pos - winBase];
						}
					}
				}
				if (!handledExcl) {
					while (true) {
						if (pos >= limit) {
							t = IntStream.EOF;
							break;
						}
						if (pos >= winEnd) {
							winBase = pos;
							winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
							data.getChars(winBase, winEnd, buf, 0);
							refilled = true;
						}
						long sl = scanSelfLoopChars(buf, winEnd - winBase, pos - winBase, lo, hi);
						pos = winBase + (int) sl;
						t = (int) (sl >>> 32);
						if (t >= 0 || pos >= limit) {
							break;
						}
					}
					if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
							&& (t == '\n' || t == '\r')) {
						while (true) {
							int step = lineSelfLoopStepChars(data, buf, winBase, winEnd, limit, pos, t, m);
							if (step == 0) {
								break;
							}
							pos += step;
							lineDelta++;
							lineStartPos = pos;
							if (pos >= (1 << 20) || lineDelta >= (1 << 14)) {
								return FlatLexerTable.WALK_SLOW;
							}
							while (true) {
								if (pos >= limit) {
									t = IntStream.EOF;
									break;
								}
								if (pos >= winEnd) {
									winBase = pos;
									winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
									data.getChars(winBase, winEnd, buf, 0);
									refilled = true;
								}
								long sl = scanSelfLoopChars(buf, winEnd - winBase, pos - winBase, lo, hi);
								pos = winBase + (int) sl;
								t = (int) (sl >>> 32);
								if (t >= 0 || pos >= limit) {
									break;
								}
							}
						}
					}
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					acceptState = s;
					acceptPos = pos;
					acceptLineDelta = lineDelta;
					acceptLineStart = lineStartPos;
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
				if (pos >= limit) {
					t = IntStream.EOF;
				}
				else {
					if (pos >= winEnd) {
						winBase = pos;
						winEnd = Math.min(pos + FlatLexerCharChunkScanner.CHUNK_CHARS, limit);
						data.getChars(winBase, winEnd, buf, 0);
						refilled = true;
					}
					t = buf[pos - winBase];
				}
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
				if ((t == '\n' || t == '\r') && isLineBreakChars(data, buf, winBase, winEnd, limit, pos, t)) {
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
		long packed = (((long) acceptLineDelta) << 44)
			| (((long) acceptCol) << 33)
			| (((long) acceptPos) << 13)
			| (acceptState & 0x1FFFL);
		return refilled ? (packed | FLAG_BUF_REFILLED) : packed;
	}

	/**
	 * Finalizes a multiline walk result (skip, channel emit, or plain/keyword
	 * emit) with exact parity to {@link FlatLexerTableSupport#handleComplexToken}.
	 *
	 * @param tbl active flat lexer table
	 * @param data full BMP input string
	 * @param outCompact compact page output buffer
	 * @param interp lexer interpreter whose line/col cursor is updated
	 * @param posAndParams packed {@code (((long) tokenStart) << 32) | ((outOff & 0xFF) << 23) | (modeBits & CHUNK_BASE_MASK)}
	 * @param ml packed non-negative multiline walk result (with {@link #FLAG_BUF_REFILLED} cleared)
	 * @return {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | wroteBit}
	 */
	static long finishLineBreakToken(@NotNull FlatLexerTable tbl,
									 @NotNull String data,
									 @NotNull long[] outCompact,
									 @NotNull LexerATNSimulator interp,
									 long posAndParams,
									 long ml)
	{
		final int tokenStart = (int) (posAndParams >>> 32);
		final int packedParams = (int) posAndParams;
		final boolean lineFree = (packedParams & FlatLexerTable.CHUNK_LINE_FREE) != 0;
		final int outOff = (packedParams >>> 23) & 0xFF;
		final int tokenLine = lineFree ? 1 : interp.getLine();
		final int tokenLineStart = lineFree ? tokenStart : (tokenStart - interp.getCharPositionInLine());

		final int acceptState = (int) (ml & 0x1FFFL);
		final int acceptPos = (int) ((ml >>> 13) & 0xFFFFFL);
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;
		int ld = (int) (ml >>> 44);
		if (ld != 0) {
			acceptLine = tokenLine + ld;
			acceptLineStart = acceptPos - (int) ((ml >>> 33) & 0x7FFL);
		}

		final int accMeta = tbl.stateMeta[acceptState];
		final int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		if (kind == FlatLexerTable.KIND_PLAIN || kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
			int len = acceptPos - tokenStart;
			int type = accMeta & FlatLexerTable.META_TYPE_MASK;
			if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
				LexerKeywordTable kwTable = tbl.resolveKeywordTable();
				if (kwTable == null) {
					return ((long) FlatLexerTable.STOP_SLOW) << 16;
				}
				type = kwTable.classify(data, tokenStart, acceptPos);
			}
			if (lineFree) {
				if (((tokenStart >>> 27) | (len >>> 24)) != 0) {
					return ((long) FlatLexerTable.STOP_OVERFLOW) << 16;
				}
				outCompact[outOff] = FlatLexerTable.packLineFreeRecord(tokenStart, len, (type + 1) << 2);
				return (((long) acceptPos) << 32) | 1L;
			}
			int col = tokenStart - tokenLineStart;
			if (((tokenStart >>> 19) | (len >>> 8) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
				return ((long) FlatLexerTable.STOP_OVERFLOW) << 16;
			}
			outCompact[outOff] = FlatLexerTable.packCompactRecord(
				tokenStart, len, (type + 1) << 2, tokenLine, col);
			interp.syncFastLinePos(acceptLine, acceptPos - acceptLineStart);
			return (((long) acceptPos) << 32) | 1L;
		}

		int limit = data.length();
		int limitAndEof = limit | ((tbl.stateMeta[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0 ? Integer.MIN_VALUE : 0);
		int res = FlatLexerTableSupport.packNonPlain(
			outCompact, accMeta, packedParams,
			(((long) acceptPos) << 32) | (tokenStart & 0xFFFFFFFFL),
			limitAndEof,
			(((long) tokenLine) << 32) | (tokenLineStart & 0xFFFFFFFFL));
		if (res < 0) {
			return ((long) (-res)) << 16;
		}
		if (!lineFree) {
			interp.syncFastLinePos(acceptLine, acceptPos - acceptLineStart);
		}
		return (((long) acceptPos) << 32) | (res & 1L);
	}

	/**
	 * Leaf single-pass {@code O(n)} multiline exclusion scanner over a
	 * {@code char[]} window ({@code <= 240 B}, 5 GPRs, {@code exc = 0}).
	 */
	static long scanExclMultilineChars(@NotNull char[] buf, int localPos, int localEnd, long desc, int flags) {
		if ((desc & (FlatLexerExclusionScanner.DESC_NON_ASCII | FlatLexerExclusionScanner.DESC_CTRL_RANGE))
				!= FlatLexerExclusionScanner.DESC_NON_ASCII) {
			return -2L;
		}
		final boolean crLoop = (flags & EXCL_FLAG_CR_LOOP) != 0;
		final boolean isLastWindow = (flags & EXCL_FLAG_LAST_WINDOW) != 0;
		final int stopCount = (int) (desc & 7L);
		final int a = (int) ((desc >>> 8) & 0x7FL);
		final int stopChar;
		if (stopCount == 1 && crLoop) {
			stopChar = a;
		}
		else if (stopCount == 2 && !crLoop && a == '\r') {
			stopChar = (int) ((desc >>> 16) & 0x7FL);
		}
		else {
			return -2L;
		}
		int lineDelta = 0;
		int lineStartLocal = 0;
		int endLocal = localEnd;
		long refill = isLastWindow ? 0L : EXCL_RESULT_REFILL;
		for (int p = localPos; p < localEnd; p++) {
			char c = buf[p];
			if (c == stopChar) {
				endLocal = p;
				refill = 0L;
				break;
			}
			if (c <= '\r') {
				if (c == '\n') {
					lineDelta++;
					lineStartLocal = p + 1;
				}
				else if (c == '\r') {
					if (!crLoop) {
						endLocal = p;
						refill = 0L;
						break;
					}
					if (p + 1 < localEnd) {
						if (buf[p + 1] == '\n') {
							p++;
						}
						lineDelta++;
						lineStartLocal = p + 1;
					}
					else if (!isLastWindow) {
						endLocal = p;
						refill = EXCL_RESULT_REFILL;
						break;
					}
					else {
						lineDelta++;
						lineStartLocal = p + 1;
					}
				}
			}
		}
		return refill | (((long) lineDelta) << 26) | (((long) lineStartLocal) << 13) | (endLocal & 0x1FFFL);
	}

	/**
	 * Leaf ASCII self-loop scanner over {@code char[]} ({@code 64 B <= 325 B},
	 * 5 GPRs, {@code exc = 0}).
	 */
	static long scanSelfLoopChars(@NotNull char[] buf, int localEnd, int localPos, long lo, long hi) {
		while (localPos < localEnd) {
			int c = buf[localPos];
			if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) c) << 32) | localPos;
			}
			localPos++;
		}
		return (-1L << 32) | localPos;
	}

	private static boolean isLineBreakChars(@NotNull String data,
											@NotNull char[] buf,
											int winBase,
											int winEnd,
											int limit,
											int nextPos,
											int ch)
	{
		if (ch == '\n') {
			return true;
		}
		if (ch != '\r') {
			return false;
		}
		if (nextPos >= limit) {
			return true;
		}
		int next = nextPos < winEnd ? buf[nextPos - winBase] : data.charAt(nextPos);
		return next != '\n';
	}

	private static int lineSelfLoopStepChars(@NotNull String data,
											 @NotNull char[] buf,
											 int winBase,
											 int winEnd,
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
		int nextPos = pos + 1;
		if (nextPos < limit) {
			int next = nextPos < winEnd ? buf[nextPos - winBase] : data.charAt(nextPos);
			if (next == '\n') {
				return lfLoop ? 2 : 0;
			}
		}
		return 1;
	}
}
