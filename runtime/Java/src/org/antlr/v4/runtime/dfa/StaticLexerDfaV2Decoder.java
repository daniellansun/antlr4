/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private Format v2 decoder for opt-in {@code -static-lexer-dfa} blobs
 * ({@code NG4}).
 *
 * <p>Decodes column-compressed, row-deduplicated, RLE-packed transition tables
 * (expanding {@code useDirect == 1} tables back to {@code byte[] directTrans}
 * to preserve {@link FlatLexerTable#walkDirect}'s single-load fast path),
 * build-time {@code EF2} exclusion descriptors (including {@code NG3}
 * {@link FlatLexerExclusionScanner#DESC_CTRL_RANGE}), and optional
 * row-deduplicated {@code EF8} non-ASCII minterm sidecars while enforcing the
 * cumulative {@value #MAX_EXPANDED_TABLE_BYTES}-byte decompression-bomb budget
 * and strict structural self-consistency checks before allocating arrays.</p>
 */
final class StaticLexerDfaV2Decoder {

	static final long MAX_EXPANDED_TABLE_BYTES = 16L * 1024L * 1024L;
	static final int MAX_EF8_MINTERMS = 128;

	private static final long ALLOWED_EF2_MASK = 7L
		| FlatLexerExclusionScanner.DESC_NON_ASCII
		| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF
		| FlatLexerExclusionScanner.DESC_CTRL_RANGE
		| 0x0000FFFFFFFF00L
		| (0xFFL << FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT);

	private final StaticLexerDfaDecoder dec;
	private long expandedBytes;

	private StaticLexerDfaV2Decoder(@NotNull StaticLexerDfaDecoder dec) {
		this.dec = dec;
		this.expandedBytes = 0L;
	}

	@Nullable
	static FlatLexerTable decodeAndPublishAllV2(@NotNull DFA dfa,
												@NotNull ATN atn,
												int targetMode,
												@NotNull byte[] raw)
	{
		StaticLexerDfaDecoder base = new StaticLexerDfaDecoder(raw);
		base.pos = 3;
		int numModes = base.readUInt();
		int actualModes = atn.modeToDFA.length;
		if (numModes < 0 || numModes > actualModes || base.pos > raw.length) {
			StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
			return null;
		}
		StaticLexerDfaV2Decoder v2 = new StaticLexerDfaV2Decoder(base);
		FlatLexerTable[] decoded = new FlatLexerTable[actualModes];
		FlatLexerNonAsciiWalker.NonAsciiSidecar[] sidecars = new FlatLexerNonAsciiWalker.NonAsciiSidecar[actualModes];
		for (int m = 0; m < numModes; m++) {
			int present = base.readByte();
			if (present < 0) {
				StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
				return null;
			}
			if (present == 0) {
				continue;
			}
			if (present != 1) {
				StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
				return null;
			}
			DFA modeDfa = atn.modeToDFA[m];
			if (modeDfa == null) {
				StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
				return null;
			}
			FlatLexerTable tbl = v2.decodeModeTable(modeDfa, atn, sidecars, m);
			if (tbl == null) {
				StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
				return null;
			}
			decoded[m] = tbl;
		}
		if (base.pos != raw.length) {
			StaticLexerDfaDecoder.publishAllAbsent(atn, dfa);
			return null;
		}
		FlatLexerTable result = null;
		for (int m = 0; m < actualModes; m++) {
			Object canonical = LexerMintermEdgeCache.publishAotLexerTableAndSidecar(dfa, m, decoded[m], sidecars[m]);
			if (m == targetMode && canonical instanceof FlatLexerTable) {
				result = (FlatLexerTable) canonical;
			}
		}
		return result;
	}

	private boolean reserveExpanded(long bytes) {
		if (bytes < 0L || bytes > MAX_EXPANDED_TABLE_BYTES - expandedBytes) {
			return false;
		}
		expandedBytes += bytes;
		return true;
	}

	@Nullable
	private FlatLexerTable decodeModeTable(@NotNull DFA owner,
										   @NotNull ATN atn,
										   @NotNull FlatLexerNonAsciiWalker.NonAsciiSidecar[] sidecarsOut,
										   int modeIndex)
	{
		int numNonTerminal = dec.readUInt();
		int numStates = dec.readUInt();
		if (numNonTerminal < 1 || numNonTerminal > FlatLexerTable.MAX_FLAT_STATES
				|| numStates < numNonTerminal || numStates > FlatLexerTable.MAX_FLAT_STATES) {
			return null;
		}
		int flagsRaw = dec.readByte();
		if (flagsRaw < 0 || (flagsRaw & ~7) != 0) {
			return null;
		}
		boolean skipCrFree = (flagsRaw & 1) != 0;
		boolean skipSpaceTabOnly = (flagsRaw & 2) != 0;
		boolean hiddenCrFree = (flagsRaw & 4) != 0;
		int fastHiddenChannel = dec.readSInt();
		int fastHiddenEmitWord = dec.readUInt();
		long fastSkipLo = dec.readULong();
		long fastHiddenLo = dec.readULong();
		if (dec.pos > dec.buf.length) {
			return null;
		}
		final int maxType = Math.min(FlatLexerTableBuilder.MAX_COMPACT_PLAIN_TYPE, atn.maxTokenType);
		if (fastHiddenEmitWord != 0) {
			int hType = (fastHiddenEmitWord >>> 2) - 1;
			if ((fastHiddenEmitWord & ~0xFFF) != 0 || hType < 1 || hType > maxType) {
				return null;
			}
		}
		if (fastHiddenLo != 0L && (fastHiddenChannel < 0 || fastHiddenChannel > 3
				|| (fastHiddenEmitWord != 0 && (fastHiddenEmitWord & 3) != fastHiddenChannel))) {
			return null;
		}
		if (!reserveExpanded(((long) numStates + 1L) * 4L + 256L)) {
			return null;
		}
		int[] stateMeta = decodeStateMeta(numStates, numNonTerminal, maxType);
		if (stateMeta == null) {
			return null;
		}
		long[] selfMasks = decodeSelfMasksAndEf2(numNonTerminal, stateMeta);
		if (selfMasks == null) {
			return null;
		}

		short[] startTrans = readRleShorts(128);
		if (startTrans == null) {
			return null;
		}
		for (int c = 0; c < 128; c++) {
			if (!StaticLexerDfaDecoder.isValidStartEdge(startTrans[c], numNonTerminal, numStates, maxType, stateMeta, selfMasks)) {
				return null;
			}
		}

		int useDirect = dec.readByte();
		if (useDirect != 0 && useDirect != 1) {
			return null;
		}
		if (useDirect == 1 && (numNonTerminal > 126 || numStates > 126)) {
			return null;
		}
		int classShift = dec.readUInt();
		int numClasses = dec.readUInt();
		if (dec.pos > dec.buf.length || classShift < 0 || classShift > 7
				|| numClasses < 1 || numClasses > (1 << classShift)) {
			return null;
		}
		byte[] cClass = readRleBytes(128, numClasses);
		if (cClass == null) {
			return null;
		}
		int numUniqueRows = dec.readUInt();
		if (dec.pos > dec.buf.length || numUniqueRows < 1 || numUniqueRows > numNonTerminal) {
			return null;
		}
		long expandedTransBytes = useDirect == 1
			? ((long) (numNonTerminal + 1) << 7)
			: (128L + (((long) (numNonTerminal + 1) << classShift) * 2L));
		if (!reserveExpanded(expandedTransBytes)) {
			return null;
		}
		short[] rowOffset = readRleShorts(numNonTerminal);
		if (rowOffset == null) {
			return null;
		}
		for (int i = 0; i < numNonTerminal; i++) {
			int ro = rowOffset[i];
			if (ro < 0 || ro >= numUniqueRows) {
				return null;
			}
		}
		int uniqueCells = numUniqueRows * numClasses;
		if (uniqueCells / numClasses != numUniqueRows) {
			return null;
		}
		short[] uniqueRows = readRleShorts(uniqueCells);
		if (uniqueRows == null) {
			return null;
		}
		for (int i = 0; i < uniqueCells; i++) {
			int edge = uniqueRows[i];
			if (useDirect == 1 && (edge < Byte.MIN_VALUE || edge > Byte.MAX_VALUE)) {
				return null;
			}
			if (!isValidTransEdge(edge, numNonTerminal, numStates)) {
				return null;
			}
		}

		byte[] directTrans = null;
		byte[] charClass = null;
		short[] trans = null;
		if (useDirect == 1) {
			directTrans = new byte[(numNonTerminal + 1) << 7];
			for (int s = 1; s <= numNonTerminal; s++) {
				int dstRow = s << 7;
				int srcRow = rowOffset[s - 1] * numClasses;
				for (int c = 0; c < 128; c++) {
					directTrans[dstRow | c] = (byte) uniqueRows[srcRow + (cClass[c] & 0xFF)];
				}
			}
			classShift = 0;
		}
		else {
			charClass = cClass;
			final int needsMetaMask = FlatLexerTable.FLAG_HAS_SELF_LOOP
				| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT);
			trans = new short[(numNonTerminal + 1) << classShift];
			for (int s = 1; s <= numNonTerminal; s++) {
				int dstRow = s << classShift;
				int srcRow = rowOffset[s - 1] * numClasses;
				for (int cls = 0; cls < numClasses; cls++) {
					int edge = uniqueRows[srcRow + cls];
					if (edge > 0 && (stateMeta[edge] & needsMetaMask) != 0) {
						edge |= FlatLexerTable.NEEDS_META_BIT;
					}
					trans[dstRow | cls] = (short) edge;
				}
			}
		}

		int hasEf8 = dec.readByte();
		if (hasEf8 != 0 && hasEf8 != 1) {
			return null;
		}
		Ef8Decoded ef8 = null;
		if (hasEf8 == 1) {
			ef8 = decodeEf8Data(numNonTerminal, numStates);
			if (ef8 == null) {
				return null;
			}
		}

		byte tableFlags = (byte) (FlatLexerTable.TFLAG_AOT | (hasEf8 == 1 ? FlatLexerTable.TFLAG_HAS_NON_ASCII : 0));
		FlatLexerTable table = new FlatLexerTable(
			owner, FlatLexerTable.AOT_START_STATE, 0, numStates, 0,
			startTrans, directTrans, charClass, classShift, trans, stateMeta, selfMasks,
			fastSkipLo, skipCrFree, skipSpaceTabOnly,
			fastHiddenLo, fastHiddenChannel, hiddenCrFree, fastHiddenEmitWord,
			tableFlags);
		if (ef8 != null) {
			LexerMintermEdgeCache cache = LexerMintermEdgeCache.createAotMintermCache(owner, ef8.boundaries);
			sidecarsOut[modeIndex] = new FlatLexerNonAsciiWalker.NonAsciiSidecar(
				table, cache, ef8.hiTrans, ef8.stateOff, ef8.numMinterms);
		}
		return table;
	}

	private static final class Ef8Decoded {
		final int[] boundaries;
		final short[] hiTrans;
		final int[] stateOff;
		final int numMinterms;

		Ef8Decoded(int[] boundaries, short[] hiTrans, int[] stateOff, int numMinterms) {
			this.boundaries = boundaries;
			this.hiTrans = hiTrans;
			this.stateOff = stateOff;
			this.numMinterms = numMinterms;
		}
	}

	@Nullable
	private int[] decodeStateMeta(int numStates, int numNonTerminal, int maxType) {
		int[] stateMeta = new int[numStates + 1];
		for (int s = 1; s <= numStates; s++) {
			int m = dec.readUInt();
			if (dec.pos > dec.buf.length || !StaticLexerDfaDecoder.isValidStateMeta(m, s <= numNonTerminal, maxType)) {
				return null;
			}
			stateMeta[s] = m;
		}
		return stateMeta;
	}

	@Nullable
	private long[] decodeSelfMasksAndEf2(int numNonTerminal, @NotNull int[] stateMeta) {
		long baseSelfMasksBytes = ((long) (numNonTerminal + 1) << 1) * 8L;
		if (!reserveExpanded(baseSelfMasksBytes)) {
			return null;
		}
		long[] selfMasks = new long[(numNonTerminal + 1) << 1];
		final long forbiddenLoMask = (1L << '\n') | (1L << '\r');
		for (int s = 1; s <= numNonTerminal; s++) {
			if ((stateMeta[s] & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long lo = dec.readULong();
				long hi = dec.readULong();
				if (dec.pos > dec.buf.length || (lo & forbiddenLoMask) != 0L) {
					return null;
				}
				selfMasks[s << 1] = lo;
				selfMasks[(s << 1) | 1] = hi;
			}
		}
		int ef2Count = dec.readUInt();
		if (dec.pos > dec.buf.length || ef2Count < 0 || ef2Count > numNonTerminal) {
			return null;
		}
		if (ef2Count == 0) {
			return selfMasks;
		}
		if (!reserveExpanded((long) (numNonTerminal + 1) * 8L)) {
			return null;
		}
		selfMasks = Arrays.copyOf(selfMasks, ((numNonTerminal + 1) << 1) + numNonTerminal + 1);
		int prevState = 0;
		for (int k = 0; k < ef2Count; k++) {
			int s = dec.readUInt();
			long desc = dec.readULong();
			if (dec.pos > dec.buf.length || s <= prevState || s > numNonTerminal) {
				return null;
			}
			prevState = s;
			if (!isValidEf2Descriptor(desc, stateMeta[s], selfMasks[s << 1], selfMasks[(s << 1) | 1])) {
				return null;
			}
			selfMasks[s << 1] |= FlatLexerExclusionScanner.EXCLUSION_TAG_BIT
				| ((desc & FlatLexerExclusionScanner.DESC_CTRL_RANGE) != 0L
					? FlatLexerExclusionScanner.EXCLUSION_CTRL_RANGE_TAG_BIT : 0L);
			selfMasks[selfMasks.length - 1 - s] = desc;
		}
		return selfMasks;
	}

	@Nullable
	private Ef8Decoded decodeEf8Data(int numNonTerminal, int numStates) {
		int ef8NumMinterms = dec.readUInt();
		if (dec.pos > dec.buf.length || ef8NumMinterms < 1 || ef8NumMinterms > MAX_EF8_MINTERMS) {
			return null;
		}
		int[] ef8Boundaries = new int[ef8NumMinterms];
		int first = dec.readUInt();
		if (dec.pos > dec.buf.length || first != 128) {
			return null;
		}
		ef8Boundaries[0] = first;
		int prev = first;
		for (int k = 1; k < ef8NumMinterms; k++) {
			int delta = dec.readUInt();
			if (dec.pos > dec.buf.length || delta < 1 || delta > Character.MAX_CODE_POINT - prev) {
				return null;
			}
			prev += delta;
			ef8Boundaries[k] = prev;
		}
		int ef8UniqueRows = dec.readUInt();
		if (dec.pos > dec.buf.length || ef8UniqueRows < 1 || ef8UniqueRows > numNonTerminal) {
			return null;
		}
		long ef8Bytes = (long) ef8UniqueRows * ef8NumMinterms * 2L
			+ (long) (numNonTerminal + 1) * 4L + 4096L;
		if (!reserveExpanded(ef8Bytes)) {
			return null;
		}
		short[] ef8RowOff = readRleShorts(numNonTerminal);
		if (ef8RowOff == null) {
			return null;
		}
		int[] ef8StateOff = new int[numNonTerminal + 1];
		for (int s = 1; s <= numNonTerminal; s++) {
			int ro = ef8RowOff[s - 1];
			if (ro < 0 || ro >= ef8UniqueRows) {
				return null;
			}
			ef8StateOff[s] = ro * ef8NumMinterms;
		}
		short[] ef8HiTrans = readRleShorts(ef8UniqueRows * ef8NumMinterms);
		if (ef8HiTrans == null) {
			return null;
		}
		for (int i = 0; i < ef8HiTrans.length; i++) {
			if (!isValidTransEdge(ef8HiTrans[i], numNonTerminal, numStates)) {
				return null;
			}
		}
		return new Ef8Decoded(ef8Boundaries, ef8HiTrans, ef8StateOff, ef8NumMinterms);
	}

	private static boolean isValidEf2Descriptor(long desc, int meta, long lo, long hi) {
		if ((meta & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0 || (desc & ~ALLOWED_EF2_MASK) != 0L) {
			return false;
		}
		int stopCount = (int) (desc & 7L);
		if (stopCount < 1 || stopCount > 4) {
			return false;
		}
		boolean ctrlRange = (desc & FlatLexerExclusionScanner.DESC_CTRL_RANGE) != 0L;
		int lowStopMax = (int) ((desc >>> FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT) & 0xFFL);
		if (ctrlRange) {
			if (lowStopMax > FlatLexerExclusionScanner.MAX_LOW_STOP_MAX) {
				return false;
			}
		}
		else if (lowStopMax != 0) {
			return false;
		}
		for (int shift = 8; shift <= 32; shift += 8) {
			if (((desc >>> shift) & 0xFFL) >= 128L) {
				return false;
			}
		}
		boolean lfLoop = (meta & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0;
		boolean crLoop = (meta & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0;
		boolean expectedStopsCrlf = !lfLoop && !crLoop;
		if (((desc & FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF) != 0L) != expectedStopsCrlf) {
			return false;
		}
		long fullLo = lo | (lfLoop ? (1L << '\n') : 0L) | (crLoop ? (1L << '\r') : 0L);
		long expectedBase = FlatLexerExclusionScanner.extractExclusionStops(fullLo, hi);
		long actualBase = desc & ~(FlatLexerExclusionScanner.DESC_NON_ASCII
			| FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF);
		return expectedBase != 0L && expectedBase == actualBase;
	}

	private static boolean isValidTransEdge(int edge, int numNonTerminal, int numStates) {
		if (edge == FlatLexerTable.EDGE_ERROR || edge == FlatLexerTable.EDGE_MISS) {
			return true;
		}
		if (edge > 0) {
			return edge <= numNonTerminal;
		}
		int tId = -edge - 1;
		return tId >= 1 && tId <= numStates;
	}

	@Nullable
	private byte[] readRleBytes(int len, int maxExclusive) {
		byte[] out = new byte[len];
		int i = 0;
		while (i < len) {
			int hdr = dec.readUInt();
			if (hdr < 0 || dec.pos > dec.buf.length) {
				return null;
			}
			int count = (hdr >>> 1) + 1;
			if (count <= 0 || count > len - i) {
				return null;
			}
			if ((hdr & 1) == 0) {
				int v = dec.readByte();
				if (v < 0 || v >= maxExclusive) {
					return null;
				}
				Arrays.fill(out, i, i + count, (byte) v);
				i += count;
			}
			else {
				if (count > dec.buf.length - dec.pos) {
					return null;
				}
				for (int k = 0; k < count; k++) {
					int v = dec.buf[dec.pos++] & 0xFF;
					if (v >= maxExclusive) {
						return null;
					}
					out[i++] = (byte) v;
				}
			}
		}
		return out;
	}

	@Nullable
	private short[] readRleShorts(int len) {
		short[] out = new short[len];
		int i = 0;
		while (i < len) {
			int hdr = dec.readUInt();
			if (hdr < 0 || dec.pos > dec.buf.length) {
				return null;
			}
			int count = (hdr >>> 1) + 1;
			if (count <= 0 || count > len - i) {
				return null;
			}
			if ((hdr & 1) == 0) {
				int v = dec.readSInt();
				if (dec.pos > dec.buf.length || v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
					return null;
				}
				Arrays.fill(out, i, i + count, (short) v);
				i += count;
			}
			else {
				for (int k = 0; k < count; k++) {
					int v = dec.readSInt();
					if (dec.pos > dec.buf.length || v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
						return null;
					}
					out[i++] = (short) v;
				}
			}
		}
		return out;
	}
}
