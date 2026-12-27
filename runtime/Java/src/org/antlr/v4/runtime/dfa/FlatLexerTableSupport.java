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
 * Cold-path and bridge helpers extracted from {@link FlatLexerTable} to keep
 * the hot table scanner concise and single-responsibility: cursor-array batch
 * delegation, multi-line DFA walking, LF self-loop advancement, leading
 * multi-line run scanning, and non-plain channel/skip record packing.
 */
final class FlatLexerTableSupport {

	private FlatLexerTableSupport() {
	}

	/**
	 * Returns whether {@code ch} ends a line by itself.
	 *
	 * <p>{@code '\n'} is always a break. {@code '\r'} is a break only when
	 * {@code nextIdx} is at or past {@code limit}, or the character at
	 * {@code nextIdx} is not {@code '\n'}.</p>
	 *
	 * @param data input that holds the character after {@code ch}; not
	 * {@code null}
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
			if ((t == '\n' || t == '\r') && isLineBreak(data, limit, pos, t)) {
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
				if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
						&& (t == '\n' || t == '\r')) {
					long lr = advanceLineSelfLoop(data, limit, pos, lo, hi, m);
					if (lr == -1L) {
						return FlatLexerTable.WALK_SLOW;
					}
					if (lr >= 0L) {
						pos = (int) (lr & 0xFFFFFL);
						lineDelta += (int) (lr >>> 40);
						lineStartPos = (int) ((lr >>> 20) & 0xFFFFFL);
						t = pos < limit ? data.charAt(pos) : IntStream.EOF;
					}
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

	/**
	 * Unified 6-GPR zero-allocation multi-line LF/CR/CRLF self-loop continuation.
	 * Returns packed {@code (lineDelta << 40) | (lineStartPos << 20) | pos},
	 * {@code -2L} if no line break could be consumed, or {@code -1L} on overflow.
	 *
	 * @param data input positioned at the first line-break character; not
	 * {@code null}
	 * @param limit exclusive end index
	 * @param pos index of that character
	 * @param lo low ASCII self-loop mask resumed after each break
	 * @param hi high ASCII self-loop mask resumed after each break
	 * @param meta state flags selecting LF and CR self-loops
	 * @return the packed cursor, {@code -2} when no break is consumed, or
	 * {@code -1} on coordinate overflow
	 * @since 4.13.2.25
	 */
	private static long advanceLineSelfLoop(@NotNull String data, int limit, int pos, long lo, long hi, int meta) {
		final boolean lfLoop = (meta & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0;
		final boolean crLoop = (meta & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0;
		int lineDelta = 0;
		int lineStartPos = 0;
		int nextT = data.charAt(pos);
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
				if (pos + 1 < limit && data.charAt(pos + 1) == '\n') {
					if (!lfLoop) {
						break;
					}
					pos += 2;
				}
				else {
					pos++;
				}
				lineDelta++;
				lineStartPos = pos;
			}
			else {
				break;
			}
			long sl = FlatLexerTable.scanSelfLoop(data, limit, pos, lo, hi);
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
		final int keepChannel = (packedParams & FlatLexerTable.KEEP_ENC_MASK) - 1;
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
		return FlatLexerTable.packCompactRecord(tokenStart, len, ((type + 1) << 2) | ch, tokenLine, col);
	}

	/**
	 * Encodes a complex start-edge result for the flat lexer.
	 *
	 * <p>A positive {@code edge} returns {@code walked} unchanged, unless
	 * {@code walked} is {@link FlatLexerTable#WALK_LINE_BREAK}, in which
	 * case the edge is returned as a negative line-break code. An
	 * {@code edge} below {@link FlatLexerTable#START_PLAIN_MIN} is rebased
	 * as a non-plain terminal. Any other edge returns
	 * {@link FlatLexerTable#WALK_MISS} for
	 * {@link FlatLexerTable#EDGE_MISS} and
	 * {@link FlatLexerTable#WALK_SLOW} otherwise.</p>
	 *
	 * @param edge encoded start transition
	 * @param walked result of walking that edge
	 * @return the value the chunk scanner should continue with
	 */
	static long encodeComplexInput(int edge, long walked) {
		if (edge > 0) {
			return walked == FlatLexerTable.WALK_LINE_BREAK
				? -(edge + FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET)
				: walked;
		}
		if (edge < FlatLexerTable.START_PLAIN_MIN) {
			return -((-edge - FlatLexerTable.TERM_NON_PLAIN_BASE) + FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
		}
		return edge == FlatLexerTable.EDGE_MISS ? FlatLexerTable.WALK_MISS : FlatLexerTable.WALK_SLOW;
	}

	/**
	 * Outlined 6-GPR complex-token handler for {@link FlatLexerTable}'s
	 * multi-char step handler: covers multi-line {@link FlatLexerTable#WALK_LINE_BREAK}
	 * walks, non-plain ({@code -> skip} / {@code -> channel(c)}) records,
	 * 1-char non-plain terminals, and DFA misses/slow exits without inflating
	 * {@code scanChunk}'s bytecode footprint or spilling call arguments to the stack.
	 *
	 * @return {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | wroteBit}
	 */
	static long handleComplexToken(@NotNull FlatLexerTable tbl,
								   @NotNull String data,
								   @NotNull long[] outCompact,
								   @NotNull LexerATNSimulator interp,
								   long posAndParams,
								   long walkedOrEdge)
	{
		final int tokenStart = (int) (posAndParams >>> 32);
		final int packedParams = (int) posAndParams;
		final int outOff = (packedParams >>> 23) & 0xFF;
		final int limit = data.length();
		final int tokenLine = interp.getLine();
		final int tokenLineStart = tokenStart - interp.getCharPositionInLine();
		int acceptState;
		int acceptPos;
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;

		if (walkedOrEdge > 0L) {
			acceptState = (int) walkedOrEdge;
			acceptPos = (int) (walkedOrEdge >>> 32);
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET) {
			int t = data.charAt(tokenStart);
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
			return stopMissOrSlow(tbl, walkedOrEdge == FlatLexerTable.WALK_MISS);
		}

		int accMeta = tbl.stateMeta[acceptState];
		int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		if (kind == FlatLexerTable.KIND_PLAIN || kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
			int len = acceptPos - tokenStart;
			int col = tokenStart - tokenLineStart;
			if (((tokenStart >>> 19) | (len >>> 8) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
				return ((long) FlatLexerTable.STOP_OVERFLOW) << 16;
			}
			int type = accMeta & FlatLexerTable.META_TYPE_MASK;
			if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD) {
				LexerKeywordTable kwTable = tbl.resolveKeywordTable();
				if (kwTable == null) {
					return ((long) FlatLexerTable.STOP_SLOW) << 16;
				}
				type = kwTable.classify(data, tokenStart, acceptPos);
			}
			outCompact[outOff] = FlatLexerTable.packCompactRecord(tokenStart, len, (type + 1) << 2, tokenLine, col);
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
	 * Hoisted page loop for non-specialized combinations and compressed
	 * hidden-channel emission ({@link FlatLexerTable#CHUNK_EMIT_HIDDEN}),
	 * keeping {@link FlatLexerTable#scanPage} minimal.
	 */
	static long scanPageGeneral(@NotNull FlatLexerTable tbl,
								@NotNull String data,
								@NotNull long[] outCompact,
								int pos,
								@NotNull LexerATNSimulator interp,
								int pageHeader)
	{
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		final boolean compressedEmitHidden = tbl.directTrans == null
			&& (modeBits & FlatLexerTable.CHUNK_EMIT_HIDDEN) != 0;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + FlatLexerTable.CHUNK_TOKENS, outLimit);
			int chunkParams = ((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits;
			long res = compressedEmitHidden
				? scanChunkCompressedEmitHidden(tbl, data, outCompact, pos, interp, chunkParams)
				: scanChunkGeneral(tbl, data, outCompact, pos, interp, chunkParams);
			outOff += (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason != FlatLexerTable.STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	/**
	 * Lean specialized chunk scanner for compressed {@code short[]} lexers
	 * retaining all hidden-channel tokens ({@code keepChannel == -1},
	 * {@link FlatLexerTable#CHUNK_EMIT_HIDDEN}): omits direct-table,
	 * space/tab-only, and skip-discard branches so HotSpot C2 compiles
	 * {@code hidden_lex_keep} cleanly without dual {@code walkDirect}/
	 * {@code walkCompressed} bloat.
	 */
	private static long scanChunkCompressedEmitHidden(@NotNull FlatLexerTable tbl,
													  @NotNull String data,
													  @NotNull long[] outCompact,
													  int pos,
													  @NotNull LexerATNSimulator interp,
													  int packedParams)
	{
		final int limit = data.length();
		final int startPos = pos;
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final boolean safeCoords = packedParams < 0;
		final long extMask = tbl.fastHiddenLo;
		final boolean extCrFree = tbl.isFastHiddenCrFree();
		final int hiddenEmitWord = tbl.fastHiddenEmitWord;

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
			int t = pendingT >= 0 ? pendingT : data.charAt(pos);
			pendingT = -1;
			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int newLineStart = lineStartPos;

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data.charAt(nextP) : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
					nextPos = nextP;
					typePlus1AndCh = hiddenEmitWord;
					pendingT = c;
				}
				else {
					long r = scanLeadingRun(data, limit, pos, extMask, extCrFree);
					if (r >= 0L) {
						nextPos = (int) (r & 0xFFFFFL);
						typePlus1AndCh = hiddenEmitWord;
						ld = (int) ((r >>> 40) & 0x3FFFL);
						newLineStart = (int) ((r >>> 20) & 0xFFFFFL);
						pendingT = (int) (r >>> 54);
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
					long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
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
					long walked = (edge > 0 && t != '\n' && t != '\r')
						? tbl.walkCompressed(data, limit, pos + 1, edge)
						: FlatLexerTable.WALK_LINE_BREAK;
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
						else if (kind == FlatLexerTable.KIND_CHANNEL) {
							int ch = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
							if (ch <= 3) {
								nextPos = acceptPos;
								typePlus1AndCh = (((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2) | ch;
							}
						}
					}
					if (nextPos < 0) {
						interp.setLine(curLine);
						interp.setCharPositionInLine(pos - lineStartPos);
						long complex = handleComplexToken(
							tbl, data, outCompact, interp,
							(((long) pos) << 32) | ((outOff & 0xFF) << 23) | (packedParams & FlatLexerTable.CHUNK_BASE_MASK),
							encodeComplexInput(edge, walked));
						int complexStop = (int) ((complex >>> 16) & 0xFL);
						if (complexStop != FlatLexerTable.STOP_FULL) {
							stopReason = complexStop;
							break;
						}
						outOff += (int) (complex & 1L);
						pos = (int) (complex >>> 32);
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
			outCompact[outOff++] = (((long) pos) << FlatLexerTable.COMPACT_START_SHIFT)
				| (((long) len) << FlatLexerTable.COMPACT_LEN_SHIFT)
				| (((long) typePlus1AndCh) << FlatLexerTable.COMPACT_CHANNEL_SHIFT)
				| (((long) curLine) << FlatLexerTable.COMPACT_LINE_SHIFT)
				| (col & 0x3FFL);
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

	/**
	 * General chunk scanner covering remaining table/skip/hidden combinations
	 * (e.g., direct {@code byte[]} tables with extended/hidden rules or custom
	 * eligibility flags).
	 */
	static long scanChunkGeneral(@NotNull FlatLexerTable tbl,
								 @NotNull String data,
								 @NotNull long[] outCompact,
								 int pos,
								 @NotNull LexerATNSimulator interp,
								 int packedParams)
	{
		final int limit = data.length();
		final int startPos = pos;
		final int startOutOff = (packedParams >>> 23) & 0xFF;
		final int outLimit = (packedParams >>> 14) & 0x1FF;
		final boolean safeCoords = packedParams < 0;
		final boolean leadingSpaceTabOnly = (packedParams & FlatLexerTable.CHUNK_LEADING_SPACE_TAB) != 0;
		final boolean hasExt = (packedParams & FlatLexerTable.CHUNK_HAS_EXT) != 0;
		final boolean emitHidden = (packedParams & FlatLexerTable.CHUNK_EMIT_HIDDEN) != 0;
		final boolean skipEligible = ((packedParams >>> 12) & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0;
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
			int t = pendingT >= 0 ? pendingT : data.charAt(pos);
			pendingT = -1;
			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int newLineStart = lineStartPos;

			if (leadingSpaceTabOnly) {
				if (t == ' ' || t == '\t') {
					long sr = FlatLexerTable.skipSpaceTab(data, limit, pos);
					if (sr >= 0L) {
						pos = (int) sr;
						t = (int) (sr >>> 32);
					}
				}
			}
			else if ((hasExt || emitHidden) && t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data.charAt(nextP) : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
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
					long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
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
					long walked = (edge > 0 && t != '\n' && t != '\r')
						? tbl.walkFast(direct, data, limit, pos + 1, edge)
						: FlatLexerTable.WALK_LINE_BREAK;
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
						else if (kind == FlatLexerTable.KIND_SKIP && skipEligible && acceptPos > pos && acceptPos < limit) {
							pos = acceptPos;
							continue;
						}
					}
					if (nextPos < 0) {
						interp.setLine(curLine);
						interp.setCharPositionInLine(pos - lineStartPos);
						long complex = handleComplexToken(
							tbl, data, outCompact, interp,
							(((long) pos) << 32) | ((outOff & 0xFF) << 23) | (packedParams & FlatLexerTable.CHUNK_BASE_MASK),
							encodeComplexInput(edge, walked));
						int complexStop = (int) ((complex >>> 16) & 0xFL);
						if (complexStop != FlatLexerTable.STOP_FULL) {
							stopReason = complexStop;
							break;
						}
						outOff += (int) (complex & 1L);
						pos = (int) (complex >>> 32);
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

	/**
	 * Zero-allocation leading multi-line skip/hidden run scanner returning
	 * packed {@code (nextChar << 54) | (lineDelta << 40) | (lineStartPos << 20) | pos}
	 * ({@code >= 0L}), or {@code -1L} when hitting EOF, non-ASCII, non-CR-free
	 * {@code '\r'}, or coordinate overflow.
	 *
	 * @param data input to scan; not {@code null}
	 * @param limit exclusive end index
	 * @param pos index of the first character of the run
	 * @param maskLo bits of characters below 64 that continue the run
	 * @param crFree {@code true} when a stopping {@code '\r'} may be
	 * returned instead of {@code -1}
	 * @return the packed run, or {@code -1} as described above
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
	 * Classifies a {@code '\r'} already consumed at {@code nextPos - 1} inside
	 * {@link #scanLeadingRun}: returns {@code 1} when paired with an in-mask
	 * {@code '\n'} (CRLF, consume {@code '\n'} too), {@code 0} for standalone
	 * {@code '\r'}, or {@code -1} when followed by an out-of-mask {@code '\n'}
	 * (defer line increment to the {@code '\n'} token).
	 *
	 * @param data input containing the character after the carriage return;
	 * not {@code null}
	 * @param limit exclusive end index
	 * @param nextPos index of the character after {@code '\r'}
	 * @param maskLo leading-run mask tested for {@code '\n'}
	 * @return {@code 1}, {@code 0}, or {@code -1} as described above
	 * @since 4.13.2.25
	 */
	private static int crLineBreakStep(@NotNull String data, int limit, int nextPos, long maskLo) {
		if (nextPos < limit && data.charAt(nextPos) == '\n') {
			return ((maskLo >>> '\n') & 1L) != 0L ? 1 : -1;
		}
		return 0;
	}
}
