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

	static boolean isLineBreak(@NotNull byte[] data, int limit, int nextIdx, int ch) {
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

	/**
	 * Exclusion-aware 2-level leaf self-loop scanner for pure eager-line
	 * {@link #walkDirect} and {@link #walkCompressed} on 8-bit Latin-1
	 * {@code byte[]} inputs (5 GPRs, {@code <= 220 B}).
	 *
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos starting byte index
	 * @param sm flat self-loop mask table (two {@code long}s per state)
	 * @param s active DFA state id
	 * @return packed {@code (nextChar << 32) | nextPos} with {@code nextChar == -1} at EOF
	 */
	private static long scanSelfLoopEagerBytes(@NotNull byte[] data,
											   int limit,
											   int pos,
											   @NotNull long[] sm,
											   int s)
	{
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
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), false);
				}
				return (((long) (c & 0xFF)) << 32) | pos;
			}
			if ((((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		if (pos < limit) {
			return FlatLexerExclusionScanner.scanBytes(
				data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), false);
		}
		return (-1L << 32) | pos;
	}

	/**
	 * 6-GPR EOF / non-ASCII continuation tail shared by eager and line-free
	 * Latin-1 byte DFA walkers ({@code sAndLineFree < 0} encodes line-free mode,
	 * matching {@link FlatLexerNonAsciiWalker#continueByteWalk} 1-for-1).
	 *
	 * @param tbl active flat lexer table
	 * @param data Latin-1 input bytes
	 * @param posAndLimit packed {@code (((long) limit) << 32) | (pos & 0xFFFFFFFFL)}
	 * @param sAndLineFree active state id, with sign bit set for line-free mode
	 * @param accept last packed {@code (acceptPos << 32) | acceptState}, or {@code 0L}
	 * @param t lookahead code point ({@code < 0} for EOF or {@code >= 128} for non-ASCII)
	 * @return packed {@code (acceptPos << 32) | acceptState} or negative walk sentinel
	 */
	static long finishWalkBytes(@NotNull FlatLexerTable tbl,
								@NotNull byte[] data,
								long posAndLimit,
								int sAndLineFree,
								long accept,
								int t)
	{
		if (t < 0) {
			if ((tbl.stateMeta[sAndLineFree & FlatLexerTable.STATE_ID_MASK] & FlatLexerTable.FLAG_EOF_ERROR) != 0) {
				return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
			}
			return FlatLexerTable.WALK_MISS;
		}
		if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) != 0) {
			return FlatLexerNonAsciiWalker.continueByteWalk(tbl, data, posAndLimit, sAndLineFree, accept, t);
		}
		return FlatLexerTable.WALK_MISS;
	}

	/**
	 * Direct 128-wide {@code byte[]} pure eager-line multi-char DFA walk for
	 * small lexers on Latin-1 {@code byte[]} streams (5 GPRs,
	 * {@code <= 325 B FreqInlineSize}, unconditional newline bailout).
	 *
	 * @param tbl active flat lexer table with non-null {@link FlatLexerTable#directTrans}
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos byte index after the start character
	 * @param s initial non-terminal DFA state id
	 * @return packed {@code (acceptPos << 32) | acceptState} or negative walk sentinel
	 */
	static long walkDirect(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
		final byte[] btr = tbl.directTrans;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		long accept = 0L;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoopEagerBytes(data, limit, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
				// FLAG_SEALED_EXIT guarantees !lfLoop && !crLoop && raw['\r'] == EDGE_ERROR
				// && raw['\n'] == EDGE_ERROR && FLAG_EOF_ERROR; lookahead '\r' is unconsumed.
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return accept;
				}
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkBytes(tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), s, accept, t);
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
			return next < -1 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
	}

	/**
	 * Equivalence-class compressed {@code short[]} pure eager-line multi-char
	 * DFA walk for larger lexers on Latin-1 {@code byte[]} streams (5 GPRs,
	 * {@code <= 325 B FreqInlineSize}, unconditional newline bailout).
	 *
	 * @param tbl active flat lexer table with compressed {@link FlatLexerTable#trans}
	 * @param data Latin-1 input bytes
	 * @param limit exclusive end index in {@code data}
	 * @param pos byte index after the start character
	 * @param s initial non-terminal DFA state id
	 * @return packed {@code (acceptPos << 32) | acceptState} or negative walk sentinel
	 */
	static long walkCompressed(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
		final byte[] cc = tbl.charClass;
		final short[] tr = tbl.trans;
		final int sh = tbl.classShift;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		long accept = 0L;
		s |= FlatLexerTable.NEEDS_META_BIT;
		while (true) {
			int t = -2;
			if ((s & FlatLexerTable.NEEDS_META_BIT) != 0) {
				s &= FlatLexerTable.STATE_ID_MASK;
				int m = metaArr[s];
				if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
					long sl = scanSelfLoopEagerBytes(data, limit, pos, sm, s);
					pos = (int) sl;
					t = (int) (sl >>> 32);
				}
				if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
					accept = (((long) pos) << 32) | s;
					if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t >= -1 && t < 128) {
						return accept;
					}
				}
			}
			if (t == -2) {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkBytes(tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), s, accept, t);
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
			return next < -1 ? ((((long) (pos + 1)) << 32) | (-next - 1)) : FlatLexerTable.WALK_MISS;
		}
		return accept != 0L ? accept : FlatLexerTable.WALK_SLOW;
	}

	/**
	 * Out-of-band complex-token handler writing directly to
	 * {@code outCompact[outOff]}.
	 *
	 * @param tbl active flat lexer table
	 * @param data Latin-1 input bytes
	 * @param outCompact destination compact token record page
	 * @param interp lexer simulator whose line/column state is updated on exit
	 * @param posAndLimit packed {@code (((long) limit) << 32) | (tokenStart & 0xFFFFFFFFL)}
	 * @param packedParams packed output index and chunk mode flags (sign bit = line-free)
	 * @param walkedOrEdge encoded walk result or start-edge descriptor from
	 *        {@link FlatLexerTableSupport#encodeComplexInput}
	 * @return packed {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | wroteBit}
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
			long ml = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, null, data, limit, tokenStart, startEdge);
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
	 * an 8-bit Latin-1 {@code byte[]} stream into {@code outCompact}. Delegates
	 * line-free ({@code EF3}, {@code packedParams < 0}) pages directly to
	 * {@link FlatLexerByteLineFreeScanner#scanPage} so eager-line chunk loops
	 * retain zero line-free branch overhead and stay within C2 inline budgets.
	 *
	 * @param tbl active flat lexer table
	 * @param data Latin-1 input bytes
	 * @param posAndLimit packed {@code (((long) limit) << 32) | (pos & 0xFFFFFFFFL)}
	 * @param outCompact destination compact token record page
	 * @param interp lexer simulator whose line/column state is updated on exit
	 * @param packedParams packed page parameters from {@link FlatLexerTable#packPageParams}
	 *        (sign bit selects line-free mode)
	 * @return packed {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | count}
	 */
	static long scanPage(@NotNull FlatLexerTable tbl,
						 @NotNull byte[] data,
						 long posAndLimit,
						 @NotNull long[] outCompact,
						 @NotNull LexerATNSimulator interp,
						 int packedParams)
	{
		if (packedParams < 0) {
			return FlatLexerByteLineFreeScanner.scanPage(tbl, data, posAndLimit, outCompact, interp, packedParams);
		}
		final int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int keepEnc = packedParams & 0xFFF;
		if (keepEnc > 1) {
			return (((long) pos) << 32) | (((long) FlatLexerTable.STOP_SLOW) << 16);
		}
		final int flags = (packedParams >>> 12) & 0x3;
		final int fm = tbl.resolveFastModeByte(flags, keepEnc);
		final int startLine = interp.getLine();
		final int safeBit = (pos >= 0 && pos <= limit && startLine >= 0 && startLine < (1 << 14)
				&& limit < (1 << 19) && (limit - pos) < ((1 << 14) - startLine))
			? FlatLexerTable.CHUNK_SAFE_COORDS
			: 0;
		final int pageHeader = (packedParams & 0x7FFFF000)
			| keepEnc
			| safeBit
			| ((fm & 0x7) << 8);
		final int dispatch = fm >>> FlatLexerTable.FM_DISPATCH_SHIFT;
		if (dispatch == 1) {
			return scanPageDirectSpaceTab(tbl, data, posAndLimit, outCompact, interp, pageHeader);
		}
		if (dispatch == 2) {
			return FlatLexerByteTableSupport.scanPageCompressedExt(
				tbl, data, posAndLimit, outCompact, interp, pageHeader);
		}
		return FlatLexerByteTableSupport.scanPageGeneral(tbl, data, posAndLimit, outCompact, interp, pageHeader);
	}

	private static long scanPageDirectSpaceTab(@NotNull FlatLexerTable tbl,
											   @NotNull byte[] data,
											   long posAndLimit,
											   @NotNull long[] outCompact,
											   @NotNull LexerATNSimulator interp,
											   int pageHeader)
	{
		int pos = (int) posAndLimit;
		final long limitHi = posAndLimit & 0xFFFFFFFF00000000L;
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + FlatLexerTable.CHUNK_TOKENS_DIRECT, outLimit);
			long res = scanChunkDirectSpaceTab(tbl, data, limitHi | (pos & 0xFFFFFFFFL), outCompact, interp,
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

	/**
	 * Specialized pure eager-line chunk scanner for compact direct
	 * {@code byte[]} lexers with horizontal space/tab skipping on Latin-1
	 * {@code byte[]} input: omits line-free, extended-skip, hidden-emit,
	 * and compressed-table branches.
	 *
	 * @param tbl active flat lexer table
	 * @param data Latin-1 input bytes
	 * @param posAndLimit packed {@code (((long) limit) << 32) | (pos & 0xFFFFFFFFL)}
	 * @param outCompact destination compact token record page
	 * @param interp lexer simulator whose line/column state is updated on exit
	 * @param packedParams packed chunk output range, safe-coordinate bit, and mode flags
	 * @return packed {@code (nextPos << 32) | ((stopReason & 0xF) << 16) | count}
	 */
	private static long scanChunkDirectSpaceTab(@NotNull FlatLexerTable tbl,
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
			int t = pendingT >= 0 ? pendingT : (data[pos] & 0xFF);
			pendingT = -1;
			if (t == ' ' || t == '\t') {
				long sr = skipSpaceTab(data, limit, pos);
				if (sr >= 0L) {
					pos = (int) sr;
					t = (int) (sr >>> 32);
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
						? walkDirect(tbl, data, limit, pos + 1, edge)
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
						else if (kind == FlatLexerTable.KIND_SKIP && acceptPos > pos && acceptPos < limit) {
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
}
