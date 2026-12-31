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
 * Package-private zero-cursor page-batched flat ASCII lexer scanner for 8-bit
 * Latin-1 {@code byte[]} streams ({@code CodePoint8BitCharStream}), sharing the
 * immutable {@link FlatLexerTable} built for {@link DFA} with zero extra fields
 * or table duplication.
 *
 * <p>Signed-byte loads ({@code int c = data[pos]}) classify non-ASCII bytes
 * ({@code >= 128}) in a single sign test ({@code c < 0}) without masking inside
 * the inner self-loop or transition loops.</p>
 *
 * @since 4.13.2.25
 */
final class FlatLexerByteScanner {

	private FlatLexerByteScanner() {
	}

	private static boolean isLineBreak(@NotNull byte[] data, int limit, int nextIdx, int ch) {
		return ch == '\n' || (ch == '\r' && (nextIdx >= limit || data[nextIdx] != '\n'));
	}

	/**
	 * Scans the space and tab run that begins at {@code pos + 1}.
	 *
	 * <p>{@code pos} itself is not tested. An ASCII stopping byte returns
	 * {@code (nextChar << 32) | nextPos}. The end of {@code data} or a
	 * negative byte returns {@code -1}.</p>
	 *
	 * @param data Latin-1 bytes; not {@code null}
	 * @param limit exclusive end index
	 * @param pos index immediately before the run
	 * @return the packed stopping byte and index, or {@code -1}
	 */
	static long skipSpaceTab(@NotNull byte[] data, int limit, int pos) {
		int p = pos + 1;
		while (p < limit) {
			int c = data[p];
			if (c != ' ' && c != '\t') {
				return c >= 0 ? ((((long) c) << 32) | p) : -1L;
			}
			p++;
		}
		return -1L;
	}

	/**
	 * Scans the ASCII self-loop of state {@code s}.
	 *
	 * <p>The mask words are {@code sm[s * 2]} and {@code sm[s * 2 + 1]}.
	 * A negative byte or a clear mask bit stops the scan and returns
	 * {@code ((c & 0xFF) << 32) | pos}. Reaching {@code limit} returns
	 * {@code (-1 << 32) | pos}.</p>
	 *
	 * @param data Latin-1 bytes; not {@code null}
	 * @param limit exclusive end index
	 * @param pos first index to test
	 * @param sm self-loop masks, two longs per state; not {@code null}
	 * @param s state whose mask pair is read
	 * @return the packed stopping byte and index
	 */
	static long scanSelfLoop(@NotNull byte[] data, int limit, int pos, @NotNull long[] sm, int s) {
		final int idx = s << 1;
		return scanSelfLoopMasks(data, limit, pos, sm[idx], sm[idx | 1]);
	}

	static long scanSelfLoopMasks(@NotNull byte[] data, int limit, int pos, long lo, long hi) {
		while (pos < limit) {
			int c = data[pos];
			if (c < 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) (c & 0xFF)) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}

	private static long scanSelfLoopOrExclBytes(@NotNull FlatLexerTable tbl, @NotNull byte[] data,
												int limit, int pos, int s, boolean lineFree)
	{
		final long[] sm = tbl.selfMasks;
		final int idx = s << 1;
		long lo = sm[idx];
		final long hi = sm[idx | 1];
		int lim = limit;
		if ((((int) lo) & (1 << '\n')) != 0) {
			boolean noCtrl = (((int) lo) & (1 << '\r')) == 0;
			lo &= ~FlatLexerExclusionScanner.EXCLUSION_TAG_BITS;
			if (limit - pos > FlatLexerExclusionScanner.PEEL_LEN && noCtrl) {
				lim = pos + FlatLexerExclusionScanner.PEEL_LEN;
			}
		}
		while (pos < lim) {
			int c = data[pos];
			if (c < 0) {
				if ((((int) sm[idx]) & (1 << '\n')) != 0) {
					return FlatLexerExclusionScanner.scanBytes(
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), lineFree);
				}
				return (((long) (c & 0xFF)) << 32) | pos;
			}
			if ((((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				if (lineFree && (c == '\n' || c == '\r') && ((((int) sm[idx]) & (1 << '\n')) != 0)) {
					return FlatLexerExclusionScanner.scanBytes(
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), true);
				}
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		if (pos < limit) {
			return FlatLexerExclusionScanner.scanBytes(
				data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), lineFree);
		}
		return (-1L << 32) | pos;
	}

	private static long walkDirect(@NotNull FlatLexerTable tbl, @NotNull byte[] data,
								   int limit, int pos, int s, boolean lineFree)
	{
		final byte[] btr = tbl.directTrans;
		final int[] metaArr = tbl.stateMeta;
		long accept = 0L;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoopOrExclBytes(tbl, data, limit, pos, s, lineFree);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return accept;
				}
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkBytes(tbl, data, limit, pos, s, accept, t, lineFree);
			}
			int next = btr[(s << 7) | t];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (!lineFree && (t == '\n' || t == '\r')) {
				return FlatLexerTable.WALK_LINE_BREAK;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next < -1 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
	}

	private static long finishWalkBytes(@NotNull FlatLexerTable tbl, @NotNull byte[] data,
										int limit, int pos, int s,
										long accept, int t, boolean lineFree)
	{
		if (t < 0) {
			if ((tbl.stateMeta[s] & FlatLexerTable.FLAG_EOF_ERROR) != 0) {
				return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
			}
			return FlatLexerTable.WALK_MISS;
		}
		if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0) {
			return FlatLexerNonAsciiWalker.continueByteWalk(tbl, data,
				(((long) limit) << 32) | (pos & 0xFFFFFFFFL),
				s | (lineFree ? Integer.MIN_VALUE : 0),
				accept, t);
		}
		return FlatLexerTable.WALK_MISS;
	}

	private static long walkCompressed(@NotNull FlatLexerTable tbl, @NotNull byte[] data,
									   int limit, int pos, int s, boolean lineFree)
	{
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		long accept = 0L;
		s |= FlatLexerTable.NEEDS_META_BIT;
		while (true) {
			int t = -2;
			if ((s & FlatLexerTable.NEEDS_META_BIT) != 0) {
				s &= FlatLexerTable.STATE_ID_MASK;
				int m = metaArr[s];
				if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
					long sl = scanSelfLoopOrExclBytes(tbl, data, limit, pos, s, lineFree);
					pos = (int) sl;
					t = (int) (sl >>> 32);
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					accept = (((long) pos) << 32) | s;
					if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
						return accept;
					}
				}
			}
			if (t == -2) {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkBytes(tbl, data, limit, pos, s, accept, t, lineFree);
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (!lineFree && (t == '\n' || t == '\r')) {
				return FlatLexerTable.WALK_LINE_BREAK;
			}
			if (next > 0) {
				s = next;
				pos++;
				continue;
			}
			return next < -1 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
	}

	private static long advanceLineSelfLoop(@NotNull byte[] data, int limit, int pos, long lo, long hi, int m) {
		final boolean lfLoop = (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0;
		final boolean crLoop = (m & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0;
		int lineDelta = 0;
		int lineStartPos = 0;
		int nextT = data[pos] & 0xFF;
		while (true) {
			if (nextT == '\n') {
				if (!lfLoop) {
					break;
				}
				pos++;
				lineDelta++;
				lineStartPos = pos;
			}
			else if (nextT == '\r') {
				if (!crLoop) {
					break;
				}
				if (pos + 1 < limit && data[pos + 1] == '\n') {
					if (!lfLoop) {
						break;
					}
					pos += 2;
					lineDelta++;
					lineStartPos = pos;
				}
				else {
					pos++;
					lineDelta++;
					lineStartPos = pos;
				}
			}
			else {
				break;
			}
			long sl = scanSelfLoopMasks(data, limit, pos, lo, hi);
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

	private static long walkWithLineBreaks(@NotNull FlatLexerTable tbl,
										   @NotNull byte[] data,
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
		int t = data[pos] & 0xFF;
		int lineDelta = 0;
		int lineStartPos = 0;
		int acceptState = 0;
		int acceptPos = pos;
		int acceptLineDelta = 0;
		int acceptLineStart = 0;
		int s = startEdge;

		while (true) {
			pos++;
			if ((t == '\n' || t == '\r') && isLineBreak(data, limit, pos, t)) {
				lineDelta++;
				lineStartPos = pos;
			}
			int m = metaArr[s];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long lo = sm[s << 1] & ~FlatLexerExclusionScanner.EXCLUSION_TAG_BITS;
				long hi = sm[(s << 1) | 1];
				long sl = scanSelfLoopMasks(data, limit, pos, lo, hi);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
						&& (t == '\n' || t == '\r')) {
					long lf = advanceLineSelfLoop(data, limit, pos, lo, hi, m);
					if (lf == -1L) {
						return FlatLexerTable.WALK_SLOW;
					}
					if (lf >= 0L) {
						pos = (int) (lf & 0xFFFFFL);
						lineDelta += (int) (lf >>> 40);
						lineStartPos = (int) ((lf >>> 20) & 0xFFFFFL);
						t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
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
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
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
				if ((t == '\n' || t == '\r') && isLineBreak(data, limit, pos, t)) {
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

	private static long scanLeadingRunLineFree(@NotNull byte[] data, int limit, int pos, long maskLo,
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

	private static long scanLeadingRun(@NotNull byte[] data, int limit, int pos, long maskLo, boolean crFree) {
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

	/**
	 * Out-of-band complex-token handler writing directly to
	 * {@code outCompact[outOff]} and returning
	 * {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | wroteBit}.
	 */
	static long handleComplexToken(@NotNull FlatLexerTable tbl,
										   @NotNull byte[] data,
										   @NotNull long[] outCompact,
										   @NotNull LexerATNSimulator interp,
										   long posAndLimit,
										   int packedParams,
										   long walkedOrEdge)
	{
		final int tokenStart = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final boolean lineFree = (packedParams & FlatLexerTable.CHUNK_LINE_FREE) != 0;
		if (walkedOrEdge == FlatLexerTable.WALK_NON_ASCII_START) {
			if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
				tbl.owner.recordFlatMiss(tbl);
				return ((long) FlatLexerTable.STOP_MISS) << 16;
			}
			walkedOrEdge = FlatLexerNonAsciiWalker.walkFromStartBytes(
				tbl, data, limit, tokenStart, lineFree, data[tokenStart] & 0xFF);
		}
		final int outOff = (packedParams >>> 23) & 0xFF;
		final int tokenLine = lineFree ? 1 : interp.getLine();
		final int tokenLineStart = lineFree ? tokenStart : (tokenStart - interp.getCharPositionInLine());
		int acceptState;
		int acceptPos;
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;

		if (walkedOrEdge > 0L) {
			acceptState = (int) (walkedOrEdge & 0xFFFFL);
			acceptPos = (int) (walkedOrEdge >>> 32);
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET) {
			acceptState = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
			acceptPos = tokenStart + 1;
			if (!lineFree) {
				int t = data[tokenStart] & 0xFF;
				if ((t == '\n' || t == '\r') && isLineBreak(data, limit, acceptPos, t)) {
					acceptLine = tokenLine + 1;
					acceptLineStart = acceptPos;
				}
			}
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET) {
			int startEdge = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET);
			long ml = walkWithLineBreaks(tbl, data, limit, tokenStart, startEdge);
			if (ml < 0L) {
				if (ml == FlatLexerTable.WALK_MISS) {
					tbl.owner.recordFlatMiss(tbl);
					return ((long) FlatLexerTable.STOP_MISS) << 16;
				}
				return ((long) FlatLexerTable.STOP_SLOW) << 16;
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
			if (walkedOrEdge == FlatLexerTable.WALK_MISS) {
				tbl.owner.recordFlatMiss(tbl);
				return ((long) FlatLexerTable.STOP_MISS) << 16;
			}
			return ((long) FlatLexerTable.STOP_SLOW) << 16;
		}

		int accMeta = tbl.stateMeta[acceptState];
		int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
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
			outCompact[outOff] = FlatLexerTable.packCompactRecord(tokenStart, len, (type + 1) << 2, tokenLine, col);
			interp.syncFastLinePos(acceptLine, acceptPos - acceptLineStart);
			return (((long) acceptPos) << 32) | 1L;
		}
		int limitAndEof = limit | ((tbl.stateMeta[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0 ? Integer.MIN_VALUE : 0);
		int np = FlatLexerTableSupport.packNonPlain(outCompact, accMeta, packedParams,
			(((long) acceptPos) << 32) | (tokenStart & 0xFFFFFFFFL),
			limitAndEof,
			(((long) tokenLine) << 32) | (tokenLineStart & 0xFFFFFFFFL));
		if (np >= 0) {
			if (!lineFree) {
				interp.syncFastLinePos(acceptLine, acceptPos - acceptLineStart);
			}
			return (((long) acceptPos) << 32) | np;
		}
		return ((long) (-np)) << 16;
	}

	/**
	 * Zero-cursor 6-GPR batch page scanner filling compact 64-bit records from
	 * an 8-bit Latin-1 {@code byte[]} stream into {@code outCompact}.
	 */
	static long scanPage(@NotNull FlatLexerTable tbl,
						 @NotNull byte[] data,
						 long posAndLimit,
						 @NotNull long[] outCompact,
						 @NotNull LexerATNSimulator interp,
						 int packedParams)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int keepEnc = packedParams & 0xFFF;
		if (keepEnc > 1) {
			return (((long) pos) << 32) | (((long) FlatLexerTable.STOP_SLOW) << 16);
		}
		final boolean lineFree = packedParams < 0;
		final int flags = (packedParams >>> 12) & 0x3;
		final int fm = tbl.resolveFastModeByte(flags, keepEnc);
		final int safeBit;
		if (lineFree) {
			safeBit = (pos >= 0 && pos <= limit && limit < (1 << 24))
				? (FlatLexerTable.CHUNK_SAFE_COORDS | FlatLexerTable.CHUNK_LINE_FREE)
				: FlatLexerTable.CHUNK_LINE_FREE;
		}
		else {
			int startLine = interp.getLine();
			safeBit = (pos >= 0 && pos <= limit && startLine >= 0 && startLine < (1 << 14)
					&& limit < (1 << 19) && (limit - pos) < ((1 << 14) - startLine))
				? FlatLexerTable.CHUNK_SAFE_COORDS
				: 0;
		}
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final int modeBits = (packedParams & 0x3000) | keepEnc | safeBit | ((fm & 0x7) << 8);
		final int chunkStep = tbl.directTrans != null ? FlatLexerTable.CHUNK_TOKENS_DIRECT : FlatLexerTable.CHUNK_TOKENS;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + chunkStep, outLimit);
			int chunkParams = ((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits;
			long res = scanChunk(tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), outCompact, interp, chunkParams);
			outOff += (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason != FlatLexerTable.STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private static long scanChunk(@NotNull FlatLexerTable tbl,
								  @NotNull byte[] data,
								  long posAndLimit,
								  @NotNull long[] outCompact,
								  @NotNull LexerATNSimulator interp,
								  int packedParams)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int startPos = pos;
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final boolean safeCoords = packedParams < 0;
		final boolean lineFree = (packedParams & FlatLexerTable.CHUNK_LINE_FREE) != 0;
		final boolean leadingSpaceTabOnly = (packedParams & FlatLexerTable.CHUNK_LEADING_SPACE_TAB) != 0;
		final boolean hasExt = (packedParams & FlatLexerTable.CHUNK_HAS_EXT) != 0;
		final boolean emitHidden = (packedParams & FlatLexerTable.CHUNK_EMIT_HIDDEN) != 0;
		final int keepChannel = (packedParams & FlatLexerTable.KEEP_ENC_MASK) - 1;
		final boolean skipEligible = ((packedParams >>> 12) & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = ((packedParams >>> 12) & FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) != 0;
		final boolean useSkipMask = hasExt && skipEligible && tbl.fastSkipLo != 0L;
		final long extMask = useSkipMask ? tbl.fastSkipLo : ((hasExt || emitHidden) ? tbl.fastHiddenLo : 0L);
		final boolean extCrFree = useSkipMask ? tbl.isFastSkipCrFree() : tbl.isFastHiddenCrFree();
		final boolean direct = tbl.directTrans != null;

		final short[] st = tbl.startTransTable();
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		final LexerKeywordTable kwTable = tbl.resolveKeywordTable();
		if (kwTable == null && tbl.hasKeywords()) {
			return (((long) pos) << 32) | (((long) FlatLexerTable.STOP_SLOW) << 16);
		}

		int curLine = lineFree ? 1 : interp.getLine();
		int lineStartPos = lineFree ? pos : (pos - interp.getCharPositionInLine());
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		int pendingT = -1;

		while (outOff < outLimit) {
			if (pos >= limit) {
				stopReason = FlatLexerTable.STOP_EOF;
				break;
			}
			int t = pendingT >= 0 ? pendingT : (data[pos] & 0xFF);
			pendingT = -1;
			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int newLineStart = lineStartPos;

			if (leadingSpaceTabOnly) {
				if (t == ' ' || t == '\t') {
					long sr = skipSpaceTab(data, limit, pos);
					if (sr >= 0L) {
						pos = (int) sr;
						t = (int) (sr >>> 32);
					}
				}
			}
			else if ((hasExt || emitHidden) && t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data[nextP] : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && (c != '\r' || extCrFree)) {
					if (emitHidden) {
						nextPos = nextP;
						typePlus1AndCh = tbl.fastHiddenEmitWord;
						pendingT = c;
					}
					else {
						pos = nextP;
						t = c;
					}
				}
				else if (lineFree) {
					long r = scanLeadingRunLineFree(
						data, limit, pos, extMask, extCrFree, (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0);
					if (r != Long.MIN_VALUE) {
						int endPos = (int) r;
						int nextC = (int) (r >>> 32);
						if (emitHidden) {
							nextPos = endPos;
							typePlus1AndCh = tbl.fastHiddenEmitWord;
							pendingT = nextC;
						}
						else {
							pos = endPos;
							if (nextC < 0) {
								stopReason = FlatLexerTable.STOP_EOF;
								break;
							}
							t = nextC;
						}
					}
				}
				else {
					long r = scanLeadingRun(data, limit, pos, extMask, extCrFree);
					if (r >= 0L) {
						int endPos = (int) (r & 0xFFFFFL);
						int runLd = (int) ((r >>> 40) & 0x3FFFL);
						int runLineStart = (int) ((r >>> 20) & 0xFFFFFL);
						int nextC = (int) (r >>> 54);
						if (emitHidden) {
							nextPos = endPos;
							typePlus1AndCh = tbl.fastHiddenEmitWord;
							ld = runLd;
							newLineStart = runLineStart;
							pendingT = nextC;
						}
						else {
							pos = endPos;
							if (runLd != 0) {
								curLine += runLd;
								lineStartPos = runLineStart;
							}
							t = nextC;
						}
					}
				}
			}

			if (nextPos < 0) {
				int edge = 0;
				long walked = FlatLexerTable.WALK_NON_ASCII_START;
				if (t < 128) {
					edge = st[t];
					if (edge < -1 && edge >= FlatLexerTable.START_PLAIN_MIN) {
						ld = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN ? 1 : 0;
						typePlus1AndCh = (-edge - 1 - (ld != 0 ? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0)) << 2;
						nextPos = pos + 1;
						newLineStart = nextPos;
					}
					else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
						int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
						long sl = scanSelfLoop(data, limit, pos + 1, sm, s);
						int nextC = (int) (sl >>> 32);
						if (nextC < 128) {
							nextPos = (int) sl;
							int sMeta = metaArr[s];
							int type = sMeta & FlatLexerTable.META_TYPE_MASK;
							if (kwTable != null
									&& ((sMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK)
										== FlatLexerTable.KIND_PLAIN_KEYWORD) {
								type = kwTable.classify(data, pos, nextPos);
							}
							typePlus1AndCh = (type + 1) << 2;
							pendingT = nextC;
						}
					}
					else {
						if (edge > 0 && (lineFree || (t != '\n' && t != '\r'))) {
							walked = direct
								? walkDirect(tbl, data, limit, pos + 1, edge, lineFree)
								: walkCompressed(tbl, data, limit, pos + 1, edge, lineFree);
						}
						else {
							walked = FlatLexerTable.WALK_LINE_BREAK;
						}
						if (walked > 0L) {
							int accMeta = metaArr[(int) walked];
							int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
							int acceptPos = (int) (walked >>> 32);
							if (kind == FlatLexerTable.KIND_PLAIN) {
								nextPos = acceptPos;
								typePlus1AndCh = ((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2;
							}
							else if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD && kwTable != null) {
								nextPos = acceptPos;
								typePlus1AndCh = (kwTable.classify(data, pos, acceptPos) + 1) << 2;
							}
							else if (kind == FlatLexerTable.KIND_CHANNEL && emitHidden) {
								int ch = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
								if (ch <= 3) {
									nextPos = acceptPos;
									typePlus1AndCh = (((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2) | ch;
								}
							}
							else if (acceptPos > pos && (acceptPos < limit || (lineFree && (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0))
									&& ((kind == FlatLexerTable.KIND_SKIP && skipEligible)
										|| (kind == FlatLexerTable.KIND_CHANNEL && hiddenEligible && keepChannel >= 0
											&& ((accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK) != keepChannel))) {
								pos = acceptPos;
								continue;
							}
						}
					}
				}
				if (nextPos < 0) {
					if (!lineFree) {
						interp.syncFastLinePos(curLine, pos - lineStartPos);
					}
					long complex = handleComplexToken(
						tbl, data, outCompact, interp,
						(((long) limit) << 32) | (pos & 0xFFFFFFFFL),
						((outOff & 0xFF) << 23) | (packedParams & FlatLexerTable.CHUNK_BASE_MASK),
						FlatLexerTableSupport.encodeComplexInput(edge, walked));
					int complexStop = (int) ((complex >>> 16) & 0xFL);
					if (complexStop != FlatLexerTable.STOP_FULL) {
						stopReason = complexStop;
						break;
					}
					outOff += (int) (complex & 1L);
					pos = (int) (complex >>> 32);
					if (!lineFree) {
						curLine = interp.getLine();
						lineStartPos = pos - interp.getCharPositionInLine();
					}
					continue;
				}
			}

			int len = nextPos - pos;
			if (lineFree) {
				if (!safeCoords && ((pos >>> 27) | (len >>> 24)) != 0) {
					stopReason = FlatLexerTable.STOP_OVERFLOW;
					break;
				}
				outCompact[outOff++] = FlatLexerTable.packLineFreeRecord(pos, len, typePlus1AndCh);
				pos = nextPos;
			}
			else {
				int col = pos - lineStartPos;
				if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
						: (((pos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0)) {
					stopReason = FlatLexerTable.STOP_OVERFLOW;
					break;
				}
				outCompact[outOff++] = FlatLexerTable.packCompactRecord(pos, len, typePlus1AndCh, curLine, col);
				pos = nextPos;
				curLine += ld;
				int nz = -((ld | -ld) >>> 31);
				lineStartPos += (newLineStart - lineStartPos) & nz;
			}
		}

		if (!lineFree && (outOff != startOutOff || pos != startPos)) {
			interp.syncFastLinePos(curLine, pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}
}
