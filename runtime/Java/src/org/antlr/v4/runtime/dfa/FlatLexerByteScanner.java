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
		final long lo = sm[idx];
		final long hi = sm[idx | 1];
		while (pos < limit) {
			int c = data[pos];
			if (c < 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) (c & 0xFF)) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}

	private static long walkDirect(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
		final byte[] btr = tbl.directTrans;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		int acceptState = 0;
		int acceptPos = pos;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoop(data, limit, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return (((long) pos) << 32) | s;
				}
			}
			else {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkNonAscii(m, t, acceptState, acceptPos);
			}
			int next = btr[(s << 7) | t];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (t == '\n' || t == '\r') {
				return FlatLexerTable.WALK_LINE_BREAK;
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

	private static long finishWalkNonAscii(int m, int t, int acceptState, int acceptPos) {
		if (t < 0 && (m & FlatLexerTable.FLAG_EOF_ERROR) != 0) {
			return acceptState != 0 ? ((((long) acceptPos) << 32) | acceptState) : FlatLexerTable.WALK_SLOW;
		}
		return FlatLexerTable.WALK_MISS;
	}

	private static long walkCompressed(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		int acceptState = 0;
		int acceptPos = pos;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoop(data, limit, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return (((long) pos) << 32) | s;
				}
			}
			else {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				acceptState = s;
				acceptPos = pos;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkNonAscii(m, t, acceptState, acceptPos);
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (t == '\n' || t == '\r') {
				return FlatLexerTable.WALK_LINE_BREAK;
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

	private static long advanceLineSelfLoop(@NotNull byte[] data, int limit, int pos, @NotNull long[] sm, int s, int m) {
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
			long sl = scanSelfLoop(data, limit, pos, sm, s);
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
				long sl = scanSelfLoop(data, limit, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
						&& (t == '\n' || t == '\r')) {
					long lf = advanceLineSelfLoop(data, limit, pos, sm, s, m);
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
				s = next;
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
	 * Outlined 6-GPR complex-token handler returning:
	 * <ul>
	 *   <li>{@code >= 0L}: compact 64-bit token record to append to {@code outCompact}
	 *       (next {@code pos = start + len})</li>
	 *   <li>{@code <= -16L}: token skipped in place at {@code acceptPos = (int) (-res - 16L)}</li>
	 *   <li>{@code -15L..-1L}: stop reason {@code (int) (-res)}</li>
	 * </ul>
	 */
	private static long handleComplexToken(@NotNull FlatLexerTable tbl,
										   @NotNull byte[] data,
										   long posAndLimit,
										   @NotNull LexerATNSimulator interp,
										   int baseParams,
										   long walkedOrEdge)
	{
		final int tokenStart = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int tokenLine = interp.getLine();
		final int tokenLineStart = tokenStart - interp.getCharPositionInLine();
		int acceptState;
		int acceptPos;
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;

		if (walkedOrEdge > 0L) {
			acceptState = (int) (walkedOrEdge & 0xFFFFL);
			acceptPos = (int) (walkedOrEdge >>> 32);
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET) {
			int t = data[tokenStart] & 0xFF;
			acceptState = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
			acceptPos = tokenStart + 1;
			if ((t == '\n' || t == '\r') && isLineBreak(data, limit, acceptPos, t)) {
				acceptLine = tokenLine + 1;
				acceptLineStart = acceptPos;
			}
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET) {
			int startEdge = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET);
			long ml = walkWithLineBreaks(tbl, data, limit, tokenStart, startEdge);
			if (ml < 0L) {
				if (ml == FlatLexerTable.WALK_MISS) {
					tbl.owner.recordFlatMiss(tbl);
					return -FlatLexerTable.STOP_MISS;
				}
				return -FlatLexerTable.STOP_SLOW;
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
				return -FlatLexerTable.STOP_MISS;
			}
			return -FlatLexerTable.STOP_SLOW;
		}

		int accMeta = tbl.stateMeta[acceptState];
		int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		if (kind == FlatLexerTable.KIND_PLAIN || kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
			int len = acceptPos - tokenStart;
			int col = tokenStart - tokenLineStart;
			if (((tokenStart >>> 19) | (len >>> 8) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
				return -FlatLexerTable.STOP_OVERFLOW;
			}
			int type = accMeta & FlatLexerTable.META_TYPE_MASK;
			if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
				LexerKeywordTable kwTable = tbl.resolveKeywordTable();
				if (kwTable == null) {
					return -FlatLexerTable.STOP_SLOW;
				}
				type = kwTable.classify(data, tokenStart, acceptPos);
			}
			long rec = FlatLexerTable.packCompactRecord(tokenStart, len, (type + 1) << 2, tokenLine, col);
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return rec;
		}
		long packed = FlatLexerTableSupport.packNonPlain(accMeta, baseParams,
			tokenStart, acceptPos, limit, (((long) tokenLine) << 32) | (tokenLineStart & 0xFFFFFFFFL));
		if (packed == -2L) {
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return -(long) acceptPos - 16L;
		}
		if (packed >= 0L) {
			interp.setLine(acceptLine);
			interp.setCharPositionInLine(acceptPos - acceptLineStart);
			return packed;
		}
		return packed == -3L ? -FlatLexerTable.STOP_OVERFLOW : -FlatLexerTable.STOP_SLOW;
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
		final int flags = (packedParams >>> 12) & 0x3;
		final int fm = tbl.resolveFastModeByte(flags, keepEnc);
		final int startLine = interp.getLine();
		final int safeBit = (pos >= 0 && startLine >= 0 && limit < (1 << 19) && (startLine + (limit - pos)) < (1 << 14))
			? FlatLexerTable.CHUNK_SAFE_COORDS
			: 0;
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

		int curLine = interp.getLine();
		int lineStartPos = pos - interp.getCharPositionInLine();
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
				if (t >= 128) {
					stopReason = FlatLexerTable.STOP_MISS;
					break;
				}
				int edge = st[t];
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
					if (nextC >= 128) {
						tbl.owner.recordFlatMiss(tbl);
						stopReason = FlatLexerTable.STOP_MISS;
						break;
					}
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
				else {
					long walked;
					if (edge > 0 && t != '\n' && t != '\r') {
						walked = direct
							? walkDirect(tbl, data, limit, pos + 1, edge)
							: walkCompressed(tbl, data, limit, pos + 1, edge);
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
						else if (acceptPos > pos && acceptPos < limit
								&& ((kind == FlatLexerTable.KIND_SKIP && skipEligible)
									|| (kind == FlatLexerTable.KIND_CHANNEL && hiddenEligible && keepChannel >= 0
										&& ((accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK) != keepChannel))) {
							pos = acceptPos;
							continue;
						}
					}
					if (nextPos < 0) {
						interp.setLine(curLine);
						interp.setCharPositionInLine(pos - lineStartPos);
						long complex = handleComplexToken(
							tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), interp,
							packedParams & FlatLexerTable.CHUNK_BASE_MASK,
							FlatLexerTableSupport.encodeComplexInput(edge, walked));
						if (complex >= 0L) {
							outCompact[outOff++] = complex;
							pos = (int) (complex >>> FlatLexerTable.COMPACT_START_SHIFT)
								+ (int) ((complex >>> 36) & 0xFFL);
						}
						else if (complex <= -16L) {
							pos = (int) (-complex - 16L);
						}
						else {
							stopReason = (int) (-complex);
							break;
						}
						curLine = interp.getLine();
						lineStartPos = pos - interp.getCharPositionInLine();
						continue;
					}
				}
			}

			int len = nextPos - pos;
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

		if (outOff != startOutOff || pos != startPos) {
			interp.setLine(curLine);
			interp.setCharPositionInLine(pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}
}
