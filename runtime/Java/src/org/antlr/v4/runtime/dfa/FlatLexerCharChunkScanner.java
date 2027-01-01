/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.RuntimeTreeSupport;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.misc.NotNull;

import java.lang.ref.SoftReference;

/**
 * L1d-resident {@code char[2048]} chunked page scanner for compressed
 * {@link FlatLexerTable} lexing on JDK 21+ JVMs.
 *
 * <p>On JDK 21+ (and especially JDK 25 where {@code StringUTF16.charAt} is
 * loaded at boot), per-character {@link String#charAt(int)} inside large flat
 * lexer chunk loops emits repeated {@code isLatin1} guards, range checks, and
 * cold {@code StringUTF16.charAt} call sites that push compiled x86-64 code
 * well past L1i capacity. On JDK 8 (UTF-16 {@code char[]}-backed strings) and
 * JDK 17 (where {@code StringUTF16.charAt} is not loaded at boot), direct
 * {@link String#charAt(int)} scanning avoids {@link String#getChars} inflate
 * overhead, so automatic dispatch is gated strictly to JDK 21+ via
 * {@link #USE_CHAR_CHUNK}. Inflating each {@code <= 2048}-char window once via
 * {@link String#getChars(int, int, char[], int)} (HotSpot AVX2
 * {@code StringLatin1.inflate} intrinsic) into a Loom-guarded,
 * ClassLoader-safe {@code ThreadLocal<Object[]>} {@link SoftReference} scratch
 * buffer removes every {@link String} load from the hot inner loops.</p>
 *
 * <p><strong>Chunk-boundary soundness:</strong> On any non-final chunk
 * ({@code chunkEnd < data.length()}), reaching {@code p == chunkLen} is never
 * treated as {@link IntStream#EOF}; the scanner aborts the partial token
 * without evaluating {@link FlatLexerTable#FLAG_EOF_ERROR} or
 * {@link FlatLexerTable#FLAG_SEALED_EXIT}, refills from {@code tokenStart}
 * (when {@code tokenStart > chunkBase}), or delegates overlong
 * ({@code tokenStart == chunkBase}) tokens to the full-{@link String} scanner.</p>
 */
final class FlatLexerCharChunkScanner {

	/**
	 * Minimum JVM feature release where {@code StringUTF16.charAt} boot loading
	 * makes chunked {@code char[2048]} inflation faster than direct
	 * {@link String#charAt(int)} scanning.
	 */
	static final int MIN_CHAR_CHUNK_JVM_FEATURE = 21;

	static final boolean USE_CHAR_CHUNK =
		isCharChunkPreferred(System.getProperty("java.specification.version"));

	/** Chunk size in UTF-16 chars ({@code 4 KiB} L1d-resident, covers ~1 full 256-token page). */
	static final int CHUNK_CHARS = 2048;

	private static final int STOP_REFILL = 5;
	private static final int STOP_LINE_BREAK = 6;
	private static final int STOP_OVERLONG_TOKEN = 7;
	private static final int STOP_COMPLEX_NON_ASCII = 8;
	private static final int STOP_COMPLEX_EXT = 9;
	private static final int STOP_COMPLEX_TERM = 10;
	private static final long WALK_CHUNK_BOUNDARY = -6L;
	private static final long LEAD_NOT_ELIGIBLE = -1L;
	private static final long LEAD_WINDOW_END = -2L;
	private static final long LEAD_LF_NOT_ELIGIBLE = Long.MIN_VALUE;
	private static final long LEAD_LF_WINDOW_END = Long.MIN_VALUE + 1L;

	static boolean isCharChunkPreferred(String specVersion) {
		return parseJvmFeatureVersion(specVersion) >= MIN_CHAR_CHUNK_JVM_FEATURE;
	}

	static int parseJvmFeatureVersion(String specVersion) {
		if (specVersion == null || specVersion.isEmpty()) {
			return 8;
		}
		int idx = specVersion.startsWith("1.") ? 2 : 0;
		int len = specVersion.length();
		int val = 0;
		int digits = 0;
		while (idx < len) {
			char c = specVersion.charAt(idx);
			if (c < '0' || c > '9') {
				break;
			}
			val = val * 10 + (c - '0');
			digits++;
			if (digits > 6) {
				return 8;
			}
			idx++;
		}
		return digits > 0 ? val : 8;
	}

	/**
	 * Per-platform-thread 1-element bootstrap {@code Object[]} slot holding
	 * {@code SoftReference<char[]>} at index {@code 0}. Uses only bootstrap JDK
	 * types ({@code Object[]}, {@code SoftReference}, {@code char[]}) to avoid
	 * pinning child {@link ClassLoader}s, detaches on borrow for re-entrancy
	 * safety, and is never touched by JDK 21+ virtual threads.
	 */
	private static final ThreadLocal<Object[]> CHAR_CHUNK_POOL = new ThreadLocal<Object[]>() {
		@Override
		protected Object[] initialValue() {
			return new Object[1];
		}
	};

	private FlatLexerCharChunkScanner() {
	}

	static long scanPageCompressedExt(@NotNull FlatLexerTable tbl, @NotNull String data, @NotNull long[] outCompact,
									  int pos, @NotNull LexerATNSimulator interp, int pageHeader)
	{
		if (RuntimeTreeSupport.isCurrentThreadVirtual()) {
			return FlatLexerTableSupport.scanPageCompressedExt(tbl, data, outCompact, pos, interp, pageHeader);
		}
		return scanPageWithScratch(tbl, data, outCompact, pos, interp, pageHeader, false);
	}

	static long scanPageLineFreeCompressedExt(@NotNull FlatLexerTable tbl, @NotNull String data, @NotNull long[] outCompact,
											  int pos, @NotNull LexerATNSimulator interp, int pageHeader)
	{
		if (RuntimeTreeSupport.isCurrentThreadVirtual()) {
			return FlatLexerLineFreeScanner.scanPageCompressedExtDirect(tbl, data, outCompact, pos, interp, pageHeader);
		}
		return scanPageWithScratch(tbl, data, outCompact, pos, interp, pageHeader, true);
	}

	private static long scanPageWithScratch(@NotNull FlatLexerTable tbl, @NotNull String data, @NotNull long[] outCompact,
											int pos, @NotNull LexerATNSimulator interp, int pageHeader, boolean lineFree)
	{
		Object[] slot = CHAR_CHUNK_POOL.get();
		@SuppressWarnings("unchecked")
		SoftReference<char[]> ref = (SoftReference<char[]>) slot[0];
		char[] buf = ref != null ? ref.get() : null;
		if (buf == null) {
			buf = new char[CHUNK_CHARS];
			ref = new SoftReference<char[]>(buf);
		}
		slot[0] = null;
		try {
			return scanPageLoop(tbl, data, buf, outCompact, pos, interp, pageHeader, lineFree);
		}
		finally {
			slot[0] = ref;
		}
	}

	private static long scanPageLoop(@NotNull FlatLexerTable tbl, @NotNull String data, @NotNull char[] buf,
									 @NotNull long[] outCompact, int pos, @NotNull LexerATNSimulator interp,
									 int pageHeader, boolean lineFree)
	{
		final int limit = data.length();
		final int startOutOff = (pageHeader >>> 23) & 0xFF;
		final int outLimit = (pageHeader >>> 14) & 0x1FF;
		final int modeBits = pageHeader & 0x80003FFF;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		int chunkBase = -1;
		int chunkEnd = -1;
		int chunkLen = 0;

		while (outOff < outLimit) {
			if (pos >= limit) {
				stopReason = FlatLexerTable.STOP_EOF;
				break;
			}
			if (pos < chunkBase || pos >= chunkEnd) {
				chunkBase = pos;
				chunkEnd = Math.min(chunkBase + CHUNK_CHARS, limit);
				chunkLen = chunkEnd - chunkBase;
				data.getChars(chunkBase, chunkEnd, buf, 0);
			}
			int chunkOutEnd = Math.min(outOff + FlatLexerTable.CHUNK_TOKENS, outLimit);
			long bufCoords = (chunkEnd == limit ? Long.MIN_VALUE : 0L)
				| (((long) chunkBase) << 32)
				| (((long) chunkLen) << 16)
				| (pos - chunkBase);
			int chunkParams = ((outOff & 0xFF) << 23) | ((chunkOutEnd & 0x1FF) << 14) | modeBits;
			long res = lineFree
				? scanChunkLineFree(tbl, buf, outCompact, interp, bufCoords, chunkParams)
				: scanChunkEager(tbl, buf, outCompact, interp, bufCoords, chunkParams);
			outOff += (int) (res & 0xFFL);
			stopReason = (int) ((res >>> 8) & 0xFL);
			pos = (int) (res >>> 32);
			if (stopReason == FlatLexerTable.STOP_FULL) {
				continue;
			}
			if (stopReason == STOP_REFILL) {
				chunkBase = -1;
				chunkEnd = -1;
				stopReason = FlatLexerTable.STOP_FULL;
				continue;
			}
			if (stopReason == STOP_LINE_BREAK || stopReason >= STOP_COMPLEX_NON_ASCII) {
				int complexEdge = (int) ((res >>> 12) & 0x1FFFL);
				long posAndParams = (((long) pos) << 32) | ((outOff & 0xFF) << 23)
					| (modeBits & FlatLexerTable.CHUNK_BASE_MASK);
				long complex;
				if (stopReason == STOP_LINE_BREAK) {
					long ml = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
						tbl, data, buf, (((long) chunkBase) << 32) | (chunkEnd & 0xFFFFFFFFL), pos, complexEdge);
					if (ml < 0L) {
						stopReason = stopForFailedWalk(tbl, ml);
						break;
					}
					if ((ml & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) != 0L) {
						chunkBase = -1;
						chunkEnd = -1;
						ml &= ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED;
					}
					complex = FlatLexerCharChunkMultilineWalker.finishLineBreakToken(
						tbl, data, outCompact, interp, posAndParams, ml);
				}
				else {
					complex = FlatLexerTableSupport.handleComplexToken(
						tbl, data, outCompact, interp, posAndParams, decodeComplexWalkArg(stopReason, complexEdge));
				}
				int complexStop = (int) ((complex >>> 16) & 0xFL);
				if (complexStop != FlatLexerTable.STOP_FULL) {
					stopReason = complexStop;
					break;
				}
				outOff += (int) (complex & 1L);
				pos = (int) (complex >>> 32);
				stopReason = FlatLexerTable.STOP_FULL;
				continue;
			}
			if (stopReason == STOP_OVERLONG_TOKEN) {
				int prevPos = pos;
				int prevOut = outOff;
				int oneParams = ((outOff & 0xFF) << 23) | (((outOff + 1) & 0x1FF) << 14) | modeBits;
				long fb = lineFree
					? FlatLexerLineFreeScanner.scanChunkCompressedExt(tbl, data, outCompact, pos, interp, oneParams)
					: FlatLexerTableSupport.scanChunkCompressedExt(tbl, data, outCompact, pos, interp, oneParams);
				outOff += (int) (fb & 0xFFFFL);
				stopReason = (int) ((fb >>> 16) & 0xFL);
				pos = (int) (fb >>> 32);
				if (stopReason != FlatLexerTable.STOP_FULL) {
					break;
				}
				if (pos <= prevPos && outOff <= prevOut) {
					stopReason = FlatLexerTable.STOP_SLOW;
					break;
				}
				continue;
			}
			break;
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private static long decodeComplexWalkArg(int stopReason, int complexEdge) {
		if (stopReason == STOP_COMPLEX_NON_ASCII) {
			return FlatLexerTable.WALK_NON_ASCII_START;
		}
		return stopReason == STOP_COMPLEX_EXT
			? -(complexEdge + FlatLexerTable.COMPLEX_EXT_OFFSET)
			: -(complexEdge + FlatLexerTable.COMPLEX_NON_PLAIN_TERM_OFFSET);
	}

	private static int recordMissOrComplexNonAscii(@NotNull FlatLexerTable tbl) {
		if ((tbl.tableFlags & FlatLexerTable.TFLAG_HAS_NON_ASCII) == 0) {
			tbl.owner.recordFlatMiss(tbl);
			return FlatLexerTable.STOP_MISS;
		}
		return STOP_COMPLEX_NON_ASCII;
	}

	private static int stopForFailedWalk(@NotNull FlatLexerTable tbl, long walked) {
		if (walked == FlatLexerTable.WALK_EXT) {
			return STOP_COMPLEX_EXT;
		}
		if (walked == FlatLexerTable.WALK_MISS) {
			tbl.owner.recordFlatMiss(tbl);
			return FlatLexerTable.STOP_MISS;
		}
		return FlatLexerTable.STOP_SLOW;
	}

	private static int resolveNonPlainWalked(int accMeta, int kind, boolean skipEligible, boolean hiddenEligible,
											 int keepChannel, boolean canDiscard)
	{
		if (kind == FlatLexerTable.KIND_SKIP) {
			return (skipEligible && canDiscard) ? -1 : -FlatLexerTable.STOP_SLOW;
		}
		if (kind == FlatLexerTable.KIND_CHANNEL && hiddenEligible) {
			int ch = (accMeta >>> FlatLexerTable.META_CHANNEL_SHIFT) & FlatLexerTable.META_CHANNEL_MASK;
			if (keepChannel >= 0 && ch != keepChannel) {
				return canDiscard ? -1 : -FlatLexerTable.STOP_SLOW;
			}
			if ((ch >>> 2) != 0) {
				return -FlatLexerTable.STOP_OVERFLOW;
			}
			return (((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2) | ch;
		}
		return -FlatLexerTable.STOP_SLOW;
	}

	private static long packChunkResult(int finalGlobalPos, int complexEdge, int stopReason, int count) {
		return (((long) finalGlobalPos) << 32)
			| (((long) (complexEdge & 0x1FFF)) << 12)
			| (((long) (stopReason & 0xF)) << 8)
			| (count & 0xFFL);
	}

	private static long scanChunkEager(@NotNull FlatLexerTable tbl, @NotNull char[] buf, @NotNull long[] outCompact,
									   @NotNull LexerATNSimulator interp, long bufCoords, int packedParams)
	{
		final boolean isFinalChunk = bufCoords < 0L;
		final int chunkBase = (int) ((bufCoords >>> 32) & 0x7FFFFFFFL);
		final int chunkLen = (int) ((bufCoords >>> 16) & 0xFFFFL);
		int p = (int) (bufCoords & 0xFFFFL);
		final int startLocalPos = p;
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
			return packChunkResult(chunkBase + p, 0, FlatLexerTable.STOP_SLOW, 0);
		}

		int curLine = interp.getLine();
		int lineStartPos = (chunkBase + p) - interp.getCharPositionInLine();
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		int complexEdge = 0;
		int pendingT = -1;

		while (outOff < outLimit) {
			if (p >= chunkLen) {
				stopReason = isFinalChunk ? FlatLexerTable.STOP_EOF : STOP_REFILL;
				break;
			}
			int t = pendingT >= 0 ? pendingT : buf[p];
			pendingT = -1;

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = p + 1;
				int c = (t >= ' ' && nextP < chunkLen) ? buf[nextP] : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
					p = nextP;
					t = c;
				}
				else {
					long r = scanLeadingRunChars(buf, chunkLen, p, extMask, extCrFree);
					if (r >= 0L) {
						int nextLocal = (int) (r & 0xFFFFFL);
						if ((chunkBase + nextLocal) < (1 << 20)) {
							p = nextLocal;
							int runLd = (int) ((r >>> 40) & 0x3FFFL);
							if (runLd != 0) {
								curLine += runLd;
								lineStartPos = chunkBase + (int) ((r >>> 20) & 0xFFFFFL);
							}
							t = (int) (r >>> 54);
						}
					}
					else if (r == LEAD_WINDOW_END && !isFinalChunk) {
						stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
						break;
					}
				}
			}

			int nextLocalPos = -1;
			int typePlus1AndCh = 0;
			int ld = 0;
			if (t >= 128) {
				stopReason = recordMissOrComplexNonAscii(tbl);
				break;
			}
			int edge = st[t];
			if (edge < -1 && edge >= FlatLexerTable.START_PLAIN_MIN) {
				ld = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN ? 1 : 0;
				typePlus1AndCh = (-edge - 1 - (ld != 0 ? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0)) << 2;
				nextLocalPos = p + 1;
			}
			else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
				int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
				long sl = scanSelfLoopChars(buf, chunkLen, p + 1, sm[s << 1], sm[(s << 1) | 1]);
				int nextC = (int) (sl >>> 32);
				if (nextC < 0 && !isFinalChunk) {
					stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
					break;
				}
				if (nextC < 128) {
					nextLocalPos = (int) sl;
					int sMeta = metaArr[s];
					int type = sMeta & FlatLexerTable.META_TYPE_MASK;
					if (kwTable != null
							&& ((sMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK)
								== FlatLexerTable.KIND_PLAIN_KEYWORD) {
						type = kwTable.classify(buf, p, nextLocalPos);
					}
					typePlus1AndCh = (type + 1) << 2;
					pendingT = nextC;
				}
				else {
					stopReason = recordMissOrComplexNonAscii(tbl);
					break;
				}
			}
			else if (edge < FlatLexerTable.START_PLAIN_MIN) {
				stopReason = STOP_COMPLEX_TERM;
				complexEdge = -edge - FlatLexerTable.TERM_NON_PLAIN_BASE;
				break;
			}
			else if (edge <= 0) {
				stopReason = stopForFailedWalk(tbl, edge == FlatLexerTable.EDGE_MISS
					? FlatLexerTable.WALK_MISS : FlatLexerTable.WALK_SLOW);
				break;
			}
			else {
				long walked = (t != '\n' && t != '\r')
					? walkCompressedChars(tbl, buf, chunkLen, p + 1, edge, isFinalChunk)
					: FlatLexerTable.WALK_LINE_BREAK;
				if (walked == WALK_CHUNK_BOUNDARY) {
					stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
					break;
				}
				if (walked == FlatLexerTable.WALK_LINE_BREAK) {
					stopReason = STOP_LINE_BREAK;
					complexEdge = edge;
					break;
				}
				if (walked > 0L) {
					int accMeta = metaArr[(int) walked];
					int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
					int acceptLocal = (int) (walked >>> 32);
					if (kind == FlatLexerTable.KIND_PLAIN) {
						nextLocalPos = acceptLocal;
						typePlus1AndCh = ((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2;
					}
					else if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD && kwTable != null) {
						nextLocalPos = acceptLocal;
						typePlus1AndCh = (kwTable.classify(buf, p, acceptLocal) + 1) << 2;
					}
					else {
						int np = resolveNonPlainWalked(accMeta, kind, skipEligible, hiddenEligible,
							keepChannel, acceptLocal > p && (!isFinalChunk || acceptLocal < chunkLen));
						if (np == -1) {
							p = acceptLocal;
							continue;
						}
						if (np < 0) {
							stopReason = -np;
							break;
						}
						nextLocalPos = acceptLocal;
						typePlus1AndCh = np;
					}
				}
				else {
					stopReason = stopForFailedWalk(tbl, walked);
					complexEdge = edge;
					break;
				}
			}

			int globalPos = chunkBase + p;
			int len = nextLocalPos - p;
			int col = globalPos - lineStartPos;
			if (safeCoords ? (((len >>> 8) | (col >>> 10)) != 0)
					: (((globalPos >>> 19) | (len >>> 8) | (curLine >>> 14) | (col >>> 10)) != 0)) {
				stopReason = FlatLexerTable.STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = FlatLexerTable.packCompactRecord(globalPos, len, typePlus1AndCh, curLine, col);
			p = nextLocalPos;
			curLine += ld;
			int nextGlobalPos = chunkBase + nextLocalPos;
			lineStartPos += (nextGlobalPos - lineStartPos) & -ld;
		}

		int finalGlobalPos = chunkBase + p;
		if (outOff != startOutOff || p != startLocalPos) {
			interp.syncFastLinePos(curLine, finalGlobalPos - lineStartPos);
		}
		return packChunkResult(finalGlobalPos, complexEdge, stopReason, outOff - startOutOff);
	}

	private static long scanChunkLineFree(@NotNull FlatLexerTable tbl, @NotNull char[] buf, @NotNull long[] outCompact,
										  @NotNull LexerATNSimulator interp, long bufCoords, int packedParams)
	{
		final boolean isFinalChunk = bufCoords < 0L;
		final int chunkBase = (int) ((bufCoords >>> 32) & 0x7FFFFFFFL);
		final int chunkLen = (int) ((bufCoords >>> 16) & 0xFFFFL);
		int p = (int) (bufCoords & 0xFFFFL);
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
			return packChunkResult(chunkBase + p, 0, FlatLexerTable.STOP_SLOW, 0);
		}
		final boolean eofErr = (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0;

		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		int complexEdge = 0;
		int pendingT = -1;

		while (outOff < outLimit) {
			if (p >= chunkLen) {
				stopReason = isFinalChunk ? FlatLexerTable.STOP_EOF : STOP_REFILL;
				break;
			}
			int t = pendingT >= 0 ? pendingT : buf[p];
			pendingT = -1;

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = p + 1;
				int c = (t >= ' ' && nextP < chunkLen) ? buf[nextP] : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && c < 128 && (c != '\r' || extCrFree)) {
					p = nextP;
					t = c;
				}
				else {
					long r = scanLeadingRunLineFreeChars(buf, chunkLen, p, extMask, extCrFree, eofErr && isFinalChunk);
					if (r != LEAD_LF_NOT_ELIGIBLE && r != LEAD_LF_WINDOW_END) {
						p = (int) r;
						t = (int) (r >>> 32);
						if (t < 0) {
							stopReason = FlatLexerTable.STOP_EOF;
							break;
						}
					}
					else if (r == LEAD_LF_WINDOW_END && !isFinalChunk) {
						stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
						break;
					}
				}
			}

			int nextLocalPos = -1;
			int typePlus1AndCh = 0;
			if (t >= 128) {
				stopReason = recordMissOrComplexNonAscii(tbl);
				break;
			}
			int edge = st[t];
			if (edge < -1 && edge >= FlatLexerTable.START_PLAIN_MIN) {
				int lfOff = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN
					? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0;
				typePlus1AndCh = (-edge - 1 - lfOff) << 2;
				nextLocalPos = p + 1;
			}
			else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
				int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
				long sl = scanSelfLoopChars(buf, chunkLen, p + 1, sm[s << 1], sm[(s << 1) | 1]);
				int nextC = (int) (sl >>> 32);
				if (nextC < 0 && !isFinalChunk) {
					stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
					break;
				}
				if (nextC < 128) {
					nextLocalPos = (int) sl;
					int sMeta = metaArr[s];
					int type = sMeta & FlatLexerTable.META_TYPE_MASK;
					if (kwTable != null
							&& ((sMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK)
								== FlatLexerTable.KIND_PLAIN_KEYWORD) {
						type = kwTable.classify(buf, p, nextLocalPos);
					}
					typePlus1AndCh = (type + 1) << 2;
					pendingT = nextC;
				}
				else {
					stopReason = recordMissOrComplexNonAscii(tbl);
					break;
				}
			}
			else if (edge < FlatLexerTable.START_PLAIN_MIN) {
				stopReason = STOP_COMPLEX_TERM;
				complexEdge = -edge - FlatLexerTable.TERM_NON_PLAIN_BASE;
				break;
			}
			else if (edge <= 0) {
				stopReason = stopForFailedWalk(tbl, edge == FlatLexerTable.EDGE_MISS
					? FlatLexerTable.WALK_MISS : FlatLexerTable.WALK_SLOW);
				break;
			}
			else {
				long walked = walkCompressedLineFreeChars(tbl, buf, chunkLen, p + 1, edge, isFinalChunk);
				if (walked == WALK_CHUNK_BOUNDARY) {
					stopReason = p > 0 ? STOP_REFILL : STOP_OVERLONG_TOKEN;
					break;
				}
				if (walked == FlatLexerTable.WALK_LINE_BREAK) {
					stopReason = STOP_LINE_BREAK;
					complexEdge = edge;
					break;
				}
				if (walked > 0L) {
					int accMeta = metaArr[(int) walked];
					int kind = (accMeta >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
					int acceptLocal = (int) (walked >>> 32);
					if (kind == FlatLexerTable.KIND_PLAIN) {
						nextLocalPos = acceptLocal;
						typePlus1AndCh = ((accMeta & FlatLexerTable.META_TYPE_MASK) + 1) << 2;
					}
					else if (kind == FlatLexerTable.KIND_PLAIN_KEYWORD && kwTable != null) {
						nextLocalPos = acceptLocal;
						typePlus1AndCh = (kwTable.classify(buf, p, acceptLocal) + 1) << 2;
					}
					else {
						int np = resolveNonPlainWalked(accMeta, kind, skipEligible, hiddenEligible,
							keepChannel, acceptLocal > p && (!isFinalChunk || acceptLocal < chunkLen || eofErr));
						if (np == -1) {
							p = acceptLocal;
							continue;
						}
						if (np < 0) {
							stopReason = -np;
							break;
						}
						nextLocalPos = acceptLocal;
						typePlus1AndCh = np;
					}
				}
				else {
					stopReason = stopForFailedWalk(tbl, walked);
					complexEdge = edge;
					break;
				}
			}

			int globalPos = chunkBase + p;
			int len = nextLocalPos - p;
			if (!safeCoords && ((globalPos >>> 27) | (len >>> 24)) != 0) {
				stopReason = FlatLexerTable.STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = FlatLexerTable.packLineFreeRecord(globalPos, len, typePlus1AndCh);
			p = nextLocalPos;
		}
		return packChunkResult(chunkBase + p, complexEdge, stopReason, outOff - startOutOff);
	}

	/**
	 * Package-private leaf ASCII self-loop scanner over {@code char[]}
	 * ({@code 64 B <= 325 B}, 5 GPRs, {@code exc = 0}), shared with
	 * {@link FlatLexerCharChunkMultilineWalker}.
	 */
	static long scanSelfLoopChars(@NotNull char[] buf, int chunkLen, int pos, long lo, long hi) {
		while (pos < chunkLen) {
			int c = buf[pos];
			if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}

	private static long scanSelfLoopEagerChars(@NotNull char[] buf, int chunkLen, int pos, @NotNull long[] sm, int s) {
		int idx = s << 1;
		long lo = sm[idx] & ~FlatLexerExclusionScanner.EXCLUSION_TAG_BITS;
		long hi = sm[idx | 1];
		while (pos < chunkLen) {
			int c = buf[pos];
			if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}

	private static long finishWalkChars(@NotNull FlatLexerTable tbl, int s, int t, long accept) {
		if (t >= 128 && (((int) tbl.selfMasks[s << 1]) & ((int) FlatLexerExclusionScanner.EXCLUSION_TAG_BIT)) != 0) {
			return FlatLexerTable.WALK_EXT;
		}
		return tbl.finishWalkEofOrNonAscii(s, accept, t);
	}

	private static long walkCompressedChars(@NotNull FlatLexerTable tbl, @NotNull char[] buf, int chunkLen,
											int pos, int s, boolean isFinalChunk)
	{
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
				long sl = scanSelfLoopEagerChars(buf, chunkLen, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if (t < 0 && !isFinalChunk) {
					return WALK_CHUNK_BOUNDARY;
				}
				if ((m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0 && t == '\n') {
					return FlatLexerTable.WALK_LINE_BREAK;
				}
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128 && t != '\r') {
					return (((long) pos) << 32) | s;
				}
			}
			else if (pos < chunkLen) {
				t = buf[pos];
			}
			else {
				if (!isFinalChunk) {
					return WALK_CHUNK_BOUNDARY;
				}
				t = IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkChars(tbl, s, t, accept);
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
			}
			if (t == '\n' || t == '\r') {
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

	private static long walkCompressedLineFreeChars(@NotNull FlatLexerTable tbl, @NotNull char[] buf, int chunkLen,
													int pos, int s, boolean isFinalChunk)
	{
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
				long sl = scanSelfLoopEagerChars(buf, chunkLen, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
				if (t < 0 && !isFinalChunk) {
					return WALK_CHUNK_BOUNDARY;
				}
				if ((m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0
						&& (t == '\n' || t == '\r')) {
					return FlatLexerTable.WALK_LINE_BREAK;
				}
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return (((long) pos) << 32) | s;
				}
			}
			else if (pos < chunkLen) {
				t = buf[pos];
			}
			else {
				if (!isFinalChunk) {
					return WALK_CHUNK_BOUNDARY;
				}
				t = IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
			}
			if ((t & ~0x7F) != 0) {
				return finishWalkChars(tbl, s, t, accept);
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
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

	private static long scanLeadingRunChars(@NotNull char[] buf, int chunkLen, int pos, long maskLo, boolean crFree) {
		int t = buf[pos];
		int lineDelta = 0;
		int lineStartPos = 0;
		int p = pos + 1;
		if (t < ' ') {
			if (t == '\n') {
				lineDelta++;
				lineStartPos = p;
			}
			else if (t == '\r') {
				int step = crLineBreakStepChars(buf, chunkLen, p, maskLo);
				if (step >= 0) {
					p += step;
					lineDelta++;
					lineStartPos = p;
				}
			}
		}
		while (p < chunkLen) {
			int c = buf[p];
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				if (c < 128 && (c != '\r' || crFree) && lineDelta < (1 << 14)) {
					return (((long) c) << 54) | (((long) lineDelta) << 40) | (((long) lineStartPos) << 20) | p;
				}
				return LEAD_NOT_ELIGIBLE;
			}
			p++;
			if (c < ' ') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p;
				}
				else if (c == '\r') {
					int step = crLineBreakStepChars(buf, chunkLen, p, maskLo);
					if (step >= 0) {
						p += step;
						lineDelta++;
						lineStartPos = p;
					}
				}
			}
		}
		return LEAD_WINDOW_END;
	}

	private static int crLineBreakStepChars(@NotNull char[] buf, int chunkLen, int nextPos, long maskLo) {
		if (nextPos < chunkLen && buf[nextPos] == '\n') {
			return ((maskLo >>> '\n') & 1L) != 0L ? 1 : -1;
		}
		return 0;
	}

	private static long scanLeadingRunLineFreeChars(@NotNull char[] buf, int chunkLen, int pos,
													long maskLo, boolean crFree, boolean eofError)
	{
		int p = pos + 1;
		while (p < chunkLen) {
			int c = buf[p];
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				return (c < 128 && (c != '\r' || crFree)) ? ((((long) c) << 32) | p) : LEAD_LF_NOT_ELIGIBLE;
			}
			p++;
		}
		return eofError ? ((-1L << 32) | chunkLen) : LEAD_LF_WINDOW_END;
	}
}
