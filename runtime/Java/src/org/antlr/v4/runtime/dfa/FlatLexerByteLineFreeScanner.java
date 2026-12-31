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
 * Dedicated pure line-free ({@code EF3}) 8-bit Latin-1 {@code byte[]} page,
 * chunk, and multi-char DFA walkers split out from
 * {@link FlatLexerByteScanner}.
 *
 * <p>Mirroring {@link FlatLexerLineFreeScanner} on the {@link String} path,
 * isolating line-free scanning keeps every eager-line byte hot loop free of
 * {@code lineFree} branches (preserving HotSpot C2 {@code FreqInlineSize}
 * {@code <= 325 B} and 6-GPR budgets) while stripping {@code curLine},
 * {@code lineStartPos}, {@code col}, and
 * {@link LexerATNSimulator#syncFastLinePos} calls from line-free scanning.</p>
 */
final class FlatLexerByteLineFreeScanner {

	private FlatLexerByteLineFreeScanner() {
	}

	private static long scanSelfLoopLineFreeBytes(@NotNull byte[] data,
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
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), true);
				}
				return (((long) (c & 0xFF)) << 32) | pos;
			}
			if ((((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
				if ((c == '\n' || c == '\r') && ((((int) sm[idx]) & (1 << '\n')) != 0)) {
					return FlatLexerExclusionScanner.scanBytes(
						data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), true);
				}
				return (((long) c) << 32) | pos;
			}
			pos++;
		}
		if (pos < limit) {
			return FlatLexerExclusionScanner.scanBytes(
				data, limit, pos, FlatLexerExclusionScanner.descriptorOf(sm, s), true);
		}
		return (-1L << 32) | pos;
	}

	private static long walkDirect(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
		final byte[] btr = tbl.directTrans;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		long accept = 0L;
		while (true) {
			int m = metaArr[s];
			int t;
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long sl = scanSelfLoopLineFreeBytes(data, limit, pos, sm, s);
				pos = (int) sl;
				t = (int) (sl >>> 32);
			}
			else {
				t = pos < limit ? (data[pos] & 0xFF) : IntStream.EOF;
			}
			if ((m & (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT)) != 0) {
				accept = (((long) pos) << 32) | s;
				// FLAG_SEALED_EXIT guarantees !lfLoop && !crLoop && raw['\r'] == EDGE_ERROR
				// && raw['\n'] == EDGE_ERROR && FLAG_EOF_ERROR.
				if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0 && t < 128) {
					return accept;
				}
			}
			if ((t & ~0x7F) != 0) {
				return FlatLexerByteScanner.finishWalkBytes(
					tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), s | Integer.MIN_VALUE, accept, t);
			}
			int next = btr[(s << 7) | t];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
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

	private static long walkCompressed(@NotNull FlatLexerTable tbl, @NotNull byte[] data, int limit, int pos, int s) {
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
					long sl = scanSelfLoopLineFreeBytes(data, limit, pos, sm, s);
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
				return FlatLexerByteScanner.finishWalkBytes(
					tbl, data, (((long) limit) << 32) | (pos & 0xFFFFFFFFL), s | Integer.MIN_VALUE, accept, t);
			}
			int next = tr[(s << sh) | (cc[t] & 0xFF)];
			if (next == FlatLexerTable.EDGE_ERROR) {
				break;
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

	static long scanPage(@NotNull FlatLexerTable tbl,
						 @NotNull byte[] data,
						 long posAndLimit,
						 @NotNull long[] outCompact,
						 @NotNull LexerATNSimulator interp,
						 int packedParams)
	{
		final int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
		final int keepEnc = packedParams & 0xFFF;
		if (keepEnc > 1) {
			return (((long) pos) << 32) | (((long) FlatLexerTable.STOP_SLOW) << 16);
		}
		final int flags = (packedParams >>> 12) & 0x3;
		final int fm = tbl.resolveFastModeByte(flags, keepEnc);
		final int safeBit = (pos >= 0 && pos <= limit && limit < (1 << 24))
			? (FlatLexerTable.CHUNK_SAFE_COORDS | FlatLexerTable.CHUNK_LINE_FREE)
			: FlatLexerTable.CHUNK_LINE_FREE;
		final int pageHeader = (packedParams & 0x7FFFF000)
			| keepEnc
			| safeBit
			| ((fm & 0x7) << 8);
		final int dispatch = fm >>> FlatLexerTable.FM_DISPATCH_SHIFT;
		if (dispatch == 1) {
			return scanPageDirectSpaceTab(tbl, data, posAndLimit, outCompact, interp, pageHeader);
		}
		if (dispatch == 2) {
			return scanPageCompressedExt(tbl, data, posAndLimit, outCompact, interp, pageHeader);
		}
		return scanPageGeneral(tbl, data, posAndLimit, outCompact, interp, pageHeader);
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

	private static long scanChunkDirectSpaceTab(@NotNull FlatLexerTable tbl,
												@NotNull byte[] data,
												long posAndLimit,
												@NotNull long[] outCompact,
												@NotNull LexerATNSimulator interp,
												int packedParams)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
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
		final boolean eofErr = (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0;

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
				long sr = FlatLexerByteScanner.skipSpaceTab(data, limit, pos);
				if (sr >= 0L) {
					pos = (int) sr;
					t = (int) (sr >>> 32);
				}
			}
			int nextPos = -1;
			int typePlus1AndCh = 0;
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
					int lfOff = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN
						? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0;
					typePlus1AndCh = (-edge - 1 - lfOff) << 2;
					nextPos = pos + 1;
					walked = 0L;
				}
				else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
					int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
					long sl = FlatLexerByteScanner.scanSelfLoop(data, limit, pos + 1, sm, s);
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
					walked = edge > 0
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
						else if (kind == FlatLexerTable.KIND_SKIP && acceptPos > pos
								&& (acceptPos < limit || eofErr)) {
							pos = acceptPos;
							continue;
						}
					}
				}
			}
			if (nextPos < 0) {
				long complex = FlatLexerByteScanner.handleComplexToken(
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
				continue;
			}
			int len = nextPos - pos;
			if (!safeCoords && ((pos >>> 27) | (len >>> 24)) != 0) {
				stopReason = FlatLexerTable.STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = FlatLexerTable.packLineFreeRecord(pos, len, typePlus1AndCh);
			pos = nextPos;
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private static long scanPageCompressedExt(@NotNull FlatLexerTable tbl,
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
			int chunkEnd = Math.min(outOff + FlatLexerTable.CHUNK_TOKENS, outLimit);
			long res = scanChunkCompressedExt(tbl, data, limitHi | (pos & 0xFFFFFFFFL), outCompact, interp,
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
											   @NotNull byte[] data,
											   long posAndLimit,
											   @NotNull long[] outCompact,
											   @NotNull LexerATNSimulator interp,
											   int packedParams)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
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
		final boolean eofErr = (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0;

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

			if (t < 64 && ((extMask >>> t) & 1L) != 0L) {
				int nextP = pos + 1;
				int c = (t >= ' ' && nextP < limit) ? data[nextP] : -1;
				if (c >= 0 && (c >= 64 || ((extMask >>> c) & 1L) == 0L) && (c != '\r' || extCrFree)) {
					pos = nextP;
					t = c;
				}
				else {
					long r = FlatLexerLineBreakWalker.scanLeadingRunLineFreeBytes(
						data, limit, pos, extMask, extCrFree, eofErr);
					if (r != Long.MIN_VALUE) {
						pos = (int) r;
						t = (int) (r >>> 32);
						if (t < 0) {
							stopReason = FlatLexerTable.STOP_EOF;
							break;
						}
					}
				}
			}

			int nextPos = -1;
			int typePlus1AndCh = 0;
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
					int lfOff = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN
						? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0;
					typePlus1AndCh = (-edge - 1 - lfOff) << 2;
					nextPos = pos + 1;
					walked = 0L;
				}
				else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
					int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
					long sl = FlatLexerByteScanner.scanSelfLoop(data, limit, pos + 1, sm, s);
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
					walked = edge > 0
						? walkCompressed(tbl, data, limit, pos + 1, edge)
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
						else if (acceptPos > pos && (acceptPos < limit || eofErr)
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
				long complex = FlatLexerByteScanner.handleComplexToken(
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
				continue;
			}
			int len = nextPos - pos;
			if (!safeCoords && ((pos >>> 27) | (len >>> 24)) != 0) {
				stopReason = FlatLexerTable.STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = FlatLexerTable.packLineFreeRecord(pos, len, typePlus1AndCh);
			pos = nextPos;
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}

	private static long scanPageGeneral(@NotNull FlatLexerTable tbl,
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
		final int chunkStep = tbl.directTrans != null
			? FlatLexerTable.CHUNK_TOKENS_DIRECT
			: FlatLexerTable.CHUNK_TOKENS;
		int outOff = startOutOff;
		int stopReason = FlatLexerTable.STOP_FULL;
		while (outOff < outLimit) {
			int chunkEnd = Math.min(outOff + chunkStep, outLimit);
			long res = scanChunkGeneral(tbl, data, limitHi | (pos & 0xFFFFFFFFL), outCompact, interp,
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

	private static long scanChunkGeneral(@NotNull FlatLexerTable tbl,
										 @NotNull byte[] data,
										 long posAndLimit,
										 @NotNull long[] outCompact,
										 @NotNull LexerATNSimulator interp,
										 int packedParams)
	{
		int pos = (int) posAndLimit;
		final int limit = (int) (posAndLimit >>> 32);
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

		final short[] st = tbl.startTrans;
		final int[] metaArr = tbl.stateMeta;
		final long[] sm = tbl.selfMasks;
		final LexerKeywordTable kwTable = tbl.resolveKeywordTable();
		if (kwTable == null && tbl.hasKeywords()) {
			return (((long) pos) << 32) | (((long) FlatLexerTable.STOP_SLOW) << 16);
		}
		final boolean eofErr = (metaArr[1] & FlatLexerTable.FLAG_EOF_ERROR) != 0;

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

			if (leadingSpaceTabOnly) {
				if (t == ' ' || t == '\t') {
					long sr = FlatLexerByteScanner.skipSpaceTab(data, limit, pos);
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
					long r = FlatLexerLineBreakWalker.scanLeadingRunLineFreeBytes(
						data, limit, pos, extMask, extCrFree, eofErr);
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
			}

			if (nextPos < 0) {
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
						int lfOff = edge < FlatLexerTable.START_PLAIN_HORIZ_MIN
							? (FlatLexerTable.START_PLAIN_LF_BASE - 2) : 0;
						typePlus1AndCh = (-edge - 1 - lfOff) << 2;
						nextPos = pos + 1;
						walked = 0L;
					}
					else if (edge > FlatLexerTable.START_SELF_LOOP_BASE) {
						int s = edge - FlatLexerTable.START_SELF_LOOP_BASE;
						long sl = FlatLexerByteScanner.scanSelfLoop(data, limit, pos + 1, sm, s);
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
						walked = edge > 0
							? (direct ? walkDirect(tbl, data, limit, pos + 1, edge)
								: walkCompressed(tbl, data, limit, pos + 1, edge))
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
							else if (acceptPos > pos && (acceptPos < limit || eofErr)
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
					long complex = FlatLexerByteScanner.handleComplexToken(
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
					continue;
				}
			}

			int len = nextPos - pos;
			if (!safeCoords && ((pos >>> 27) | (len >>> 24)) != 0) {
				stopReason = FlatLexerTable.STOP_OVERFLOW;
				break;
			}
			outCompact[outOff++] = FlatLexerTable.packLineFreeRecord(pos, len, typePlus1AndCh);
			pos = nextPos;
		}
		return (((long) pos) << 32) | (((long) (stopReason & 0xF)) << 16) | ((outOff - startOutOff) & 0xFFFFL);
	}
}
