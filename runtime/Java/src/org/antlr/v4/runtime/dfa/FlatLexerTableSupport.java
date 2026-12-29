/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private specialized chunk scanners and complex-token packing helpers
 * extracted from {@link FlatLexerTable} to keep every flat-lexer collaborator
 * focused and well below 1,000 LOC.
 */
final class FlatLexerTableSupport {

	private FlatLexerTableSupport() {
	}

	/**
	 * Out-of-band 6-GPR non-plain ({@code -> skip} / {@code -> channel(c)} / slow)
	 * packer writing directly to {@code outCompact[outOff]} so bit-63 line-free
	 * records never collide with negative status sentinels.
	 *
	 * @return {@code 1} emitted, {@code 0} skipped/discarded in place,
	 *         {@code -STOP_OVERFLOW} on overflow, or {@code -STOP_SLOW} on slow bailout
	 */
	static int packNonPlain(@NotNull long[] outCompact,
							int accMeta,
							int packedParams,
							long startAndAccept,
							int limitAndEofError,
							long lineAndStart)
	{
		final int tokenStart = (int) startAndAccept;
		final int acceptPos = (int) (startAndAccept >>> 32);
		final int limit = limitAndEofError & 0x7FFFFFFF;
		final boolean allowEofSkip = limitAndEofError < 0;
		final boolean lineFree = (packedParams & FlatLexerTable.CHUNK_LINE_FREE) != 0;
		final int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		final int flags = (packedParams >>> 12) & 0x3;
		if (kind == FlatLexerTable.KIND_SKIP) {
			return ((flags & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0
					&& acceptPos > tokenStart && (acceptPos < limit || (lineFree && allowEofSkip)))
				? 0 : -FlatLexerTable.STOP_SLOW;
		}
		if (kind != FlatLexerTable.KIND_CHANNEL || (flags & FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) == 0) {
			return -FlatLexerTable.STOP_SLOW;
		}
		final int keepChannel = (packedParams & FlatLexerTable.KEEP_ENC_MASK) - 1;
		int ch = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
		if (keepChannel >= 0 && ch != keepChannel) {
			return (acceptPos > tokenStart && (acceptPos < limit || (lineFree && allowEofSkip)))
				? 0 : -FlatLexerTable.STOP_SLOW;
		}
		int type = accMeta & FlatLexerTable.META_TYPE_MASK;
		int len = acceptPos - tokenStart;
		int outOff = (packedParams >>> 23) & 0xFF;
		if (lineFree) {
			if (((tokenStart >>> 27) | (len >>> 24) | (ch >>> 2)) != 0) {
				return -FlatLexerTable.STOP_OVERFLOW;
			}
			outCompact[outOff] = FlatLexerTable.packLineFreeRecord(tokenStart, len, ((type + 1) << 2) | ch);
			return 1;
		}
		int tokenLine = (int) (lineAndStart >>> 32);
		int col = tokenStart - (int) lineAndStart;
		if (((tokenStart >>> 19) | (len >>> 8) | (ch >>> 2) | (tokenLine >>> 14) | (col >>> 10)) != 0) {
			return -FlatLexerTable.STOP_OVERFLOW;
		}
		outCompact[outOff] = FlatLexerTable.packCompactRecord(tokenStart, len, ((type + 1) << 2) | ch, tokenLine, col);
		return 1;
	}

	/**
	 * Encodes a complex start-edge result for the flat lexer.
	 *
	 * @param edge encoded start transition
	 * @param walked result of walking that edge
	 * @return the value the chunk scanner should continue with
	 */
	static long encodeComplexInput(int edge, long walked) {
		if (walked == FlatLexerTable.WALK_NON_ASCII_START) {
			return FlatLexerTable.WALK_NON_ASCII_START;
		}
		if (edge > 0) {
			if (walked == FlatLexerTable.WALK_LINE_BREAK) {
				return -(edge + FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET);
			}
			if (walked == FlatLexerTable.WALK_EXT) {
				return -(edge + FlatLexerTable.COMPLEX_EXT_OFFSET);
			}
			return walked;
		}
		if (edge < FlatLexerTable.START_PLAIN_MIN) {
			return -((-edge - FlatLexerTable.TERM_NON_PLAIN_BASE) + FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
		}
		return edge == FlatLexerTable.EDGE_MISS ? FlatLexerTable.WALK_MISS : FlatLexerTable.WALK_SLOW;
	}

	/**
	 * Outlined 6-GPR complex-token handler for {@link FlatLexerTable}'s
	 * multi-char step handler.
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
		final boolean lineFree = (packedParams & FlatLexerTable.CHUNK_LINE_FREE) != 0;
		final int limit = data.length();
		if (walkedOrEdge == FlatLexerTable.WALK_NON_ASCII_START) {
			if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
				tbl.owner.recordFlatMiss(tbl);
				return ((long) FlatLexerTable.STOP_MISS) << 16;
			}
			walkedOrEdge = FlatLexerNonAsciiWalker.walkFromStartString(
				tbl, data, limit, tokenStart, lineFree, data.charAt(tokenStart));
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_EXT_OFFSET
				&& walkedOrEdge > -FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET) {
			int startEdge = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_EXT_OFFSET);
			walkedOrEdge = FlatLexerNonAsciiWalker.walkExtendedString(
				tbl, data, limit, tokenStart + 1, startEdge, lineFree);
			if (walkedOrEdge == FlatLexerTable.WALK_LINE_BREAK) {
				walkedOrEdge = -(startEdge + FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET);
			}
		}
		final int outOff = (packedParams >>> 23) & 0xFF;
		final int tokenLine = lineFree ? 1 : interp.getLine();
		final int tokenLineStart = lineFree ? tokenStart : (tokenStart - interp.getCharPositionInLine());
		int acceptState;
		int acceptPos;
		int acceptLine = tokenLine;
		int acceptLineStart = tokenLineStart;

		if (walkedOrEdge > 0L) {
			acceptState = (int) walkedOrEdge;
			acceptPos = (int) (walkedOrEdge >>> 32);
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET) {
			acceptState = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
			acceptPos = tokenStart + 1;
			if (!lineFree) {
				int t = data.charAt(tokenStart);
				if ((t == '\n' || t == '\r') && FlatLexerLineBreakWalker.isLineBreak(data, limit, acceptPos, t)) {
					acceptLine = tokenLine + 1;
					acceptLineStart = acceptPos;
				}
			}
		}
		else if (walkedOrEdge <= -FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET) {
			int startEdge = (int) (-walkedOrEdge - FlatLexerTable.COMPLEX_LINE_BREAK_OFFSET);
			long ml = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, data, limit, tokenStart, startEdge);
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
		int np = packNonPlain(outCompact, accMeta, packedParams,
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

	private static long stopMissOrSlow(@NotNull FlatLexerTable tbl, boolean isMiss) {
		if (isMiss) {
			tbl.owner.recordFlatMiss(tbl);
			return ((long) FlatLexerTable.STOP_MISS) << 16;
		}
		return ((long) FlatLexerTable.STOP_SLOW) << 16;
	}

	static long scanPageCompressedExt(@NotNull FlatLexerTable tbl,
									  @NotNull String data,
									  @NotNull long[] outCompact,
									  int pos,
									  @NotNull LexerATNSimulator interp,
									  int pageHeader)
	{
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + FlatLexerTable.CHUNK_TOKENS, outLimit);
			long res = scanChunkCompressedExt(tbl, data, outCompact, pos, interp,
				((outOff & 0xFF) << 23) | ((chunkEnd & 0x1FF) << 14) | modeBits);
			outOff += (int) (res & 0xFFFFL);
			stopReason = (int) ((res >>> 16) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason != FlatLexerTable.STOP_FULL) {
				break;
			}
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private static long scanChunkCompressedExt(@NotNull FlatLexerTable tbl,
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
		final int keepChannel = (packedParams & FlatLexerTable.KEEP_ENC_MASK) - 1;
		final boolean skipEligible = ((packedParams >>> 12) & FlatLexerTable.FLAG_SKIP_ELIGIBLE) != 0;
		final boolean hiddenEligible = ((packedParams >>> 12) & FlatLexerTable.FLAG_HIDDEN_ELIGIBLE) != 0;
		final boolean useSkipMask = skipEligible && tbl.fastSkipLo != 0L;
		final long extMask = useSkipMask ? tbl.fastSkipLo : tbl.fastHiddenLo;
		final boolean extCrFree = useSkipMask ? tbl.isFastSkipCrFree() : tbl.isFastHiddenCrFree();

		final short[] st = tbl.startTrans;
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

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data.charAt(nextP) : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
					pos = nextP;
					t = c;
				}
				else {
					long r = FlatLexerLineBreakWalker.scanLeadingRun(data, limit, pos, extMask, extCrFree);
					if (r >= 0L) {
						pos = (int) (r & 0xFFFFFL);
						int runLd = (int) ((r >>> 40) & 0x3FFFL);
						if (runLd != 0) {
							curLine += runLd;
							lineStartPos = (int) ((r >>> 20) & 0xFFFFFL);
						}
						t = (int) (r >>> 54);
					}
				}
			}

			int nextPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			int edge;
			long walked;
			if (t >= 128) {
				if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
					tbl.owner.recordFlatMiss(tbl);
					stopReason = FlatLexerTable.STOP_MISS;
					break;
				}
				edge = 0;
				walked = FlatLexerTable.WALK_NON_ASCII_START;
			}
			else {
				edge = st[t];
				if (edge < -1 && edge >= FlatLexerTable.START_PLAIN_MIN) {
					ld = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN ? 1 : 0;
					typePlus1AndCh = (-edge - 1 - (ld != 0 ? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0)) << 2;
					nextPos = pos + 1;
					walked = 0L;
				}
				else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
					int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
					long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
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
						walked = 0L;
					}
					else if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
						tbl.owner.recordFlatMiss(tbl);
						stopReason = FlatLexerTable.STOP_MISS;
						break;
					}
					else {
						walked = FlatLexerTable.WALK_NON_ASCII_START;
					}
				}
				else {
					walked = (edge > 0 && t != '\n' && t != '\r')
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
						else if (acceptPos > pos && acceptPos < limit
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
				interp.syncFastLinePos(curLine, pos - lineStartPos);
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
			lineStartPos += (nextPos - lineStartPos) & -ld;
		}

		if (outOff != startOutOff || pos != startPos) {
			interp.syncFastLinePos(curLine, pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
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

		final short[] st = tbl.startTrans;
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
					long r = FlatLexerLineBreakWalker.scanLeadingRun(data, limit, pos, extMask, extCrFree);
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
				if (t >= 128 && (tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
					tbl.owner.recordFlatMiss(tbl);
					stopReason = FlatLexerTable.STOP_MISS;
					break;
				}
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
						long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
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
						else if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
							tbl.owner.recordFlatMiss(tbl);
							stopReason = FlatLexerTable.STOP_MISS;
							break;
						}
					}
					else {
						walked = (edge > 0 && t != '\n' && t != '\r')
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
					}
				}
				if (nextPos < 0) {
					interp.syncFastLinePos(curLine, pos - lineStartPos);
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
			interp.syncFastLinePos(curLine, pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	/**
	 * General pure eager-line chunk scanner covering remaining table/skip/hidden
	 * combinations (e.g., direct {@code byte[]} tables with extended/hidden rules
	 * or custom eligibility flags).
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

		final short[] st = tbl.startTrans;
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
					long r = FlatLexerLineBreakWalker.scanLeadingRun(data, limit, pos, extMask, extCrFree);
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
				if (t >= 128 && (tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
					tbl.owner.recordFlatMiss(tbl);
					stopReason = FlatLexerTable.STOP_MISS;
					break;
				}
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
						long sl = FlatLexerTable.scanSelfLoop(data, limit, pos + 1, sm[s << 1], sm[(s << 1) | 1]);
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
						else if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
							tbl.owner.recordFlatMiss(tbl);
							stopReason = FlatLexerTable.STOP_MISS;
							break;
						}
					}
					else {
						walked = (edge > 0 && t != '\n' && t != '\r')
							? (direct ? tbl.walkDirect(data, limit, pos + 1, edge)
								: tbl.walkCompressed(data, limit, pos + 1, edge))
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
					}
				}
				if (nextPos < 0) {
					interp.syncFastLinePos(curLine, pos - lineStartPos);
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
			interp.syncFastLinePos(curLine, pos - lineStartPos);
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}
}
