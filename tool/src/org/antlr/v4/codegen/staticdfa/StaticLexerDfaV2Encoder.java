/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Clean-room tool-side Format v2 encoder for opt-in {@code -static-lexer-dfa}
 * tables ({@code NG4}).
 *
 * <p>Applies column compression, identical-row deduplication, and RLE encoding
 * to both {@code useDirect} and compressed lexer modes (typically shrinking
 * generated Base64 blobs by 55–75%), computes build-time BMP non-ASCII
 * self-loop proofs and {@code EF2} exclusion descriptors (including {@code NG3}
 * {@code DESC_CTRL_RANGE}), and optionally embeds row-deduplicated {@code EF8}
 * non-ASCII minterm rows when {@code numMinterms <= 128} and the total mode
 * payload remains within {@link StaticDfaEncoder#MAX_BLOB_BYTES}.</p>
 */
final class StaticLexerDfaV2Encoder {

	static final int FORMAT_VERSION_V2 = 2;
	private static final int ALPHA = 128;
	private static final int MAX_EF8_MINTERMS = 128;
	private static final int BMP_MAX = 0xFFFF;
	private static final int MAX_CODE_POINT = Character.MAX_CODE_POINT;

	// Constants kept in exact lockstep with FlatLexerExclusionScanner / FlatLexerTable
	private static final long DESC_NON_ASCII = 1L << 3;
	private static final long DESC_STOPS_ON_CRLF = 1L << 4;
	private static final long DESC_CTRL_RANGE = 1L << 5;
	private static final int DESC_LOW_STOP_MAX_SHIFT = 40;
	private static final int MAX_LOW_STOP_MAX = 32;
	private static final int FLAG_CR_SELF_LOOP = 1 << 19;
	private static final int FLAG_HAS_SELF_LOOP = 1 << 28;
	private static final int FLAG_LF_SELF_LOOP = 1 << 29;
	private static final int START_SELF_LOOP_BASE = 4096;

	private StaticLexerDfaV2Encoder() {
	}

	static final class PreMinNonAscii {
		final int[] boundaries; // null if all non-ASCII are error
		final boolean[] bmpSelfLoop; // indexed 1..numNonTerm
		final short[] hiRaw; // null if !emitEf8; size (numNonTerm + 1) * numMinterms
		final int numMinterms;
		final boolean hasNonAsciiTransitions;

		PreMinNonAscii(int[] boundaries, boolean[] bmpSelfLoop, short[] hiRaw, int numMinterms, boolean hasNonAsciiTransitions) {
			this.boundaries = boundaries;
			this.bmpSelfLoop = bmpSelfLoop;
			this.hiRaw = hiRaw;
			this.numMinterms = numMinterms;
			this.hasNonAsciiTransitions = hasNonAsciiTransitions;
		}
	}

	/**
	 * Computes pre-minimization BMP non-ASCII self-loop proofs and optional
	 * {@code EF8} minterm rows, folding collision-free non-ASCII signatures
	 * into {@code actionSigs} so Hopcroft minimization never merges states with
	 * distinct non-ASCII behavior.
	 */
	static PreMinNonAscii prepareNonAscii(ATN atn,
										  int mode,
										  ATNConfigSet[] nonTermConfigs,
										  boolean[] nonAsciiAllErr,
										  int[] actionSigs,
										  int numNonTerm,
										  Map<ATNConfigSet, Integer> configToRemappedId)
	{
		boolean anyNonAscii = false;
		for (int s = 1; s <= numNonTerm; s++) {
			if (!nonAsciiAllErr[s]) {
				anyNonAscii = true;
				break;
			}
		}
		if (!anyNonAscii) {
			return new PreMinNonAscii(null, null, null, 0, false);
		}
		int[] boundaries = computeNonAsciiMintermBoundaries(atn, mode);
		if (boundaries == null || boundaries.length == 0) {
			return new PreMinNonAscii(null, null, null, 0, false);
		}
		int numMinterms = boundaries.length;
		boolean emitEf8 = numMinterms <= MAX_EF8_MINTERMS;
		boolean[] bmpSelfLoop = new boolean[numNonTerm + 1];
		short[] hiRaw = emitEf8 ? new short[(numNonTerm + 1) * numMinterms] : null;

		Map<String, Integer> sigPool = new HashMap<String, Integer>(numNonTerm * 2);
		StaticLexerDfaBuilder.ClosureBudget budget = new StaticLexerDfaBuilder.ClosureBudget();
		for (int s = 1; s <= numNonTerm; s++) {
			if (nonAsciiAllErr[s]) {
				continue;
			}
			ATNConfigSet cfgs = nonTermConfigs[s];
			boolean allBmpSelf = true;
			boolean sawBmp = false;
			int base = emitEf8 ? s * numMinterms : 0;
			for (int k = 0; k < numMinterms; k++) {
				int rep = boundaries[k];
				boolean inBmp = rep <= BMP_MAX;
				if (!emitEf8 && !inBmp) {
					break;
				}
				budget.steps = 0;
				budget.escaped = false;
				ATNConfigSet reach = StaticLexerDfaBuilder.computeReachableForV2(atn, cfgs, rep, budget);
				short edge;
				if (budget.escaped) {
					edge = -1; // EDGE_MISS
				}
				else if (reach == null || reach.isEmpty()) {
					edge = 0; // EDGE_ERROR
				}
				else {
					Integer tidObj = configToRemappedId.get(reach);
					if (tidObj == null) {
						edge = -1; // EDGE_MISS (target only reachable via non-ASCII)
					}
					else {
						int tid = tidObj.intValue();
						edge = tid > numNonTerm ? (short) -(tid + 1) : (short) tid;
					}
				}
				if (inBmp) {
					sawBmp = true;
					if (edge != s) {
						allBmpSelf = false;
					}
				}
				if (emitEf8) {
					hiRaw[base + k] = edge;
				}
			}
			bmpSelfLoop[s] = sawBmp && allBmpSelf;
			// Combine original actionSig with bmpSelfLoop and exact hiRaw row to prevent unsound merging
			StringBuilder key = new StringBuilder(32);
			key.append(actionSigs[s]).append(':').append(bmpSelfLoop[s] ? '1' : '0');
			if (emitEf8) {
				for (int k = 0; k < numMinterms; k++) {
					key.append(',').append(hiRaw[base + k]);
				}
			}
			String ks = key.toString();
			Integer combined = sigPool.get(ks);
			if (combined == null) {
				combined = Integer.valueOf(sigPool.size() + 100_000);
				sigPool.put(ks, combined);
			}
			actionSigs[s] = combined.intValue();
		}
		return new PreMinNonAscii(boundaries, bmpSelfLoop, hiRaw, numMinterms, true);
	}

	/**
	 * Encodes one minimized lexer mode into a Format v2 binary payload with
	 * column compression, row deduplication, RLE, build-time {@code EF2}
	 * descriptors, and optional {@code EF8} minterm rows.
	 */
	static byte[] encodeModePayload(short[] raw,
									int[] meta,
									long[] selfMasks,
									short[] startTrans,
									int numNonTerm,
									int total,
									boolean fastSkipCrFree,
									boolean fastSkipSpaceTabOnly,
									boolean fastHiddenCrFree,
									int fastHiddenChannel,
									int fastHiddenEmitWord,
									long fastSkipLo,
									long fastHiddenLo,
									boolean useDirect,
									PreMinNonAscii preNonAscii,
									int[] minStateRemap,
									int origNumNonTerm)
	{
		// Map pre-minimization BMP self-loop proofs & EF8 rows onto minimized state IDs
		boolean[] minBmpSelf = null;
		if (preNonAscii != null && preNonAscii.bmpSelfLoop != null) {
			minBmpSelf = new boolean[numNonTerm + 1];
			Arrays.fill(minBmpSelf, true);
			boolean[] touched = new boolean[numNonTerm + 1];
			for (int oldS = 1; oldS <= origNumNonTerm; oldS++) {
				int newS = minStateRemap[oldS];
				if (newS >= 1 && newS <= numNonTerm) {
					touched[newS] = true;
					if (!preNonAscii.bmpSelfLoop[oldS]) {
						minBmpSelf[newS] = false;
					}
				}
			}
			for (int s = 1; s <= numNonTerm; s++) {
				if (!touched[s]) {
					minBmpSelf[s] = false;
				}
			}
		}

		// Compute build-time EF2 exclusion descriptors (including NG3 DESC_CTRL_RANGE)
		int[] ef2States = new int[numNonTerm];
		long[] ef2Descs = new long[numNonTerm];
		int ef2Count = 0;
		boolean[] isEf2Tagged = new boolean[numNonTerm + 1];
		for (int s = 1; s <= numNonTerm; s++) {
			int m = meta[s];
			if ((m & FLAG_HAS_SELF_LOOP) == 0) {
				continue;
			}
			boolean lfLoop = (m & FLAG_LF_SELF_LOOP) != 0;
			boolean crLoop = (m & FLAG_CR_SELF_LOOP) != 0;
			long fullLo = selfMasks[s << 1]
				| (lfLoop ? (1L << '\n') : 0L)
				| (crLoop ? (1L << '\r') : 0L);
			long baseDesc = extractExclusionStops(fullLo, selfMasks[(s << 1) | 1]);
			if (baseDesc == 0L) {
				continue;
			}
			boolean nonAscii = minBmpSelf != null && minBmpSelf[s];
			long desc = baseDesc
				| (nonAscii ? DESC_NON_ASCII : 0L)
				| ((!lfLoop && !crLoop) ? DESC_STOPS_ON_CRLF : 0L);
			ef2States[ef2Count] = s;
			ef2Descs[ef2Count] = desc;
			ef2Count++;
			isEf2Tagged[s] = true;
		}
		// Keep startTrans consistent with StaticLexerDfaDecoder.isValidStartEdge:
		// exclusion-tagged states must not use START_SELF_LOOP_BASE.
		if (ef2Count > 0) {
			for (int c = 0; c < ALPHA; c++) {
				int v = startTrans[c];
				if (v > START_SELF_LOOP_BASE) {
					int s = v - START_SELF_LOOP_BASE;
					if (s >= 1 && s <= numNonTerm && isEf2Tagged[s]) {
						startTrans[c] = (short) s;
					}
				}
			}
		}

		// Column compression + row deduplication for BOTH useDirect and compressed modes
		byte[] cClass = new byte[ALPHA];
		int[] repChar = new int[ALPHA];
		int numClasses = compressColumns(raw, numNonTerm, cClass, repChar);
		int shift = 0;
		while ((1 << shift) < numClasses) {
			shift++;
		}
		short[] comp = new short[numNonTerm * numClasses];
		for (int s = 1; s <= numNonTerm; s++) {
			int src = s << 7;
			int dst = (s - 1) * numClasses;
			for (int cls = 0; cls < numClasses; cls++) {
				comp[dst + cls] = raw[src | repChar[cls]];
			}
		}
		RowDedup asciiDedup = deduplicateRows(comp, numNonTerm, numClasses);

		StaticDfaEncoder enc = new StaticDfaEncoder(1024);
		enc.writeUInt(numNonTerm);
		enc.writeUInt(total);
		int flagsByte = (fastSkipCrFree ? 1 : 0) | (fastSkipSpaceTabOnly ? 2 : 0) | (fastHiddenCrFree ? 4 : 0);
		enc.writeByte(flagsByte);
		enc.writeSInt(fastHiddenChannel);
		enc.writeUInt(fastHiddenEmitWord);
		enc.writeULong(fastSkipLo);
		enc.writeULong(fastHiddenLo);
		for (int s = 1; s <= total; s++) {
			enc.writeUInt(meta[s]);
		}
		for (int s = 1; s <= numNonTerm; s++) {
			if ((meta[s] & FLAG_HAS_SELF_LOOP) != 0) {
				enc.writeULong(selfMasks[s << 1]);
				enc.writeULong(selfMasks[(s << 1) | 1]);
			}
		}
		enc.writeUInt(ef2Count);
		for (int k = 0; k < ef2Count; k++) {
			enc.writeUInt(ef2States[k]);
			enc.writeULong(ef2Descs[k]);
		}
		enc.writeRleShorts(startTrans, 0, ALPHA);

		enc.writeByte(useDirect ? 1 : 0);
		enc.writeUInt(shift);
		enc.writeUInt(numClasses);
		enc.writeRleBytes(cClass, 0, ALPHA);
		enc.writeUInt(asciiDedup.numUniqueRows);
		enc.writeRleShorts(asciiDedup.rowOffset, 0, numNonTerm);
		enc.writeRleShorts(asciiDedup.uniqueRows, 0, asciiDedup.numUniqueRows * numClasses);

		// Optional EF8 non-ASCII minterm rows if <= 128 minterms and fits MAX_BLOB_BYTES
		byte[] ef8Bytes = buildOptionalEf8Section(preNonAscii, minStateRemap, origNumNonTerm, numNonTerm);
		if (ef8Bytes != null && enc.size() + 1 + ef8Bytes.length <= StaticDfaEncoder.MAX_BLOB_BYTES) {
			enc.writeByte(1);
			enc.writeBytes(ef8Bytes, 0, ef8Bytes.length);
		}
		else {
			enc.writeByte(0);
		}
		return enc.toByteArray();
	}

	private static byte[] buildOptionalEf8Section(PreMinNonAscii preNonAscii,
												  int[] minStateRemap,
												  int origNumNonTerm,
												  int numNonTerm)
	{
		if (preNonAscii == null || preNonAscii.hiRaw == null || preNonAscii.boundaries == null
				|| preNonAscii.numMinterms < 1 || preNonAscii.numMinterms > MAX_EF8_MINTERMS) {
			return null;
		}
		int numMinterms = preNonAscii.numMinterms;
		short[] minHi = new short[numNonTerm * numMinterms];
		boolean[] populated = new boolean[numNonTerm + 1];
		boolean anyNonZero = false;
		for (int oldS = 1; oldS <= origNumNonTerm; oldS++) {
			int newS = minStateRemap[oldS];
			if (newS < 1 || newS > numNonTerm || populated[newS]) {
				continue;
			}
			populated[newS] = true;
			int src = oldS * numMinterms;
			int dst = (newS - 1) * numMinterms;
			for (int k = 0; k < numMinterms; k++) {
				short e = preNonAscii.hiRaw[src + k];
				short mapped;
				if (e > 0) {
					mapped = (short) minStateRemap[e];
				}
				else if (e <= -2) {
					int oldT = -e - 1;
					mapped = (short) -(minStateRemap[oldT] + 1);
				}
				else {
					mapped = e;
				}
				minHi[dst + k] = mapped;
				if (mapped != 0) {
					anyNonZero = true;
				}
			}
		}
		if (!anyNonZero) {
			return null;
		}
		RowDedup dedup = deduplicateRows(minHi, numNonTerm, numMinterms);
		StaticDfaEncoder enc = new StaticDfaEncoder(256);
		enc.writeUInt(numMinterms);
		int[] b = preNonAscii.boundaries;
		enc.writeUInt(b[0]);
		for (int k = 1; k < numMinterms; k++) {
			enc.writeUInt(b[k] - b[k - 1]);
		}
		enc.writeUInt(dedup.numUniqueRows);
		enc.writeRleShorts(dedup.rowOffset, 0, numNonTerm);
		enc.writeRleShorts(dedup.uniqueRows, 0, dedup.numUniqueRows * numMinterms);
		return enc.toByteArray();
	}

	private static final class RowDedup {
		final int numUniqueRows;
		final short[] rowOffset;
		final short[] uniqueRows;

		RowDedup(int numUniqueRows, short[] rowOffset, short[] uniqueRows) {
			this.numUniqueRows = numUniqueRows;
			this.rowOffset = rowOffset;
			this.uniqueRows = uniqueRows;
		}
	}

	private static RowDedup deduplicateRows(short[] matrix, int numRows, int rowWidth) {
		short[] rowOffset = new short[numRows];
		int[] uniqueRep = new int[numRows];
		int[] rowHash = new int[numRows];
		int uniqueCount = 0;
		for (int r = 0; r < numRows; r++) {
			int base = r * rowWidth;
			int h = 1;
			for (int c = 0; c < rowWidth; c++) {
				h = 31 * h + matrix[base + c];
			}
			int found = -1;
			for (int u = 0; u < uniqueCount; u++) {
				if (rowHash[u] == h && rowsEqual(matrix, uniqueRep[u] * rowWidth, base, rowWidth)) {
					found = u;
					break;
				}
			}
			if (found < 0) {
				found = uniqueCount;
				uniqueRep[uniqueCount] = r;
				rowHash[uniqueCount] = h;
				uniqueCount++;
			}
			rowOffset[r] = (short) found;
		}
		short[] uniqueRows = new short[uniqueCount * rowWidth];
		for (int u = 0; u < uniqueCount; u++) {
			System.arraycopy(matrix, uniqueRep[u] * rowWidth, uniqueRows, u * rowWidth, rowWidth);
		}
		return new RowDedup(uniqueCount, rowOffset, uniqueRows);
	}

	private static boolean rowsEqual(short[] matrix, int offA, int offB, int len) {
		for (int i = 0; i < len; i++) {
			if (matrix[offA + i] != matrix[offB + i]) {
				return false;
			}
		}
		return true;
	}

	private static int[] computeNonAsciiMintermBoundaries(ATN atn, int mode) {
		TokensStartState start = atn.modeToStartState.get(mode);
		if (start == null) {
			return null;
		}
		BitSet visited = new BitSet(atn.states.size());
		ArrayDeque<ATNState> work = new ArrayDeque<ATNState>(64);
		visited.set(start.stateNumber);
		work.add(start);
		int[] pts = new int[64];
		int ptCount = 0;
		pts[ptCount++] = 128;
		pts[ptCount++] = MAX_CODE_POINT + 1;
		while (!work.isEmpty()) {
			ATNState s = work.poll();
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				ATNState tgt = t.target;
				if (tgt != null && !visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					work.add(tgt);
				}
				if (t.isEpsilon()) {
					continue;
				}
				IntervalSet label = t.label();
				if (label == null) {
					continue;
				}
				List<Interval> intervals = label.getIntervals();
				for (int j = 0, m = intervals.size(); j < m; j++) {
					Interval iv = intervals.get(j);
					if (iv.b < 128 || iv.a > MAX_CODE_POINT) {
						continue;
					}
					int lo = Math.max(128, iv.a);
					int hiExcl = Math.min(MAX_CODE_POINT, iv.b) + 1;
					if (ptCount + 2 > pts.length) {
						pts = Arrays.copyOf(pts, pts.length << 1);
					}
					pts[ptCount++] = lo;
					pts[ptCount++] = hiExcl;
				}
			}
		}
		Arrays.sort(pts, 0, ptCount);
		int unique = 0;
		for (int i = 0; i < ptCount; i++) {
			if (pts[i] <= MAX_CODE_POINT && (unique == 0 || pts[i] != pts[unique - 1])) {
				pts[unique++] = pts[i];
			}
		}
		return Arrays.copyOf(pts, unique);
	}

	private static long extractExclusionStops(long fullLo, long hi) {
		long stopLo = ~fullLo;
		long stopHi = ~hi;
		int stopCount = Long.bitCount(stopLo) + Long.bitCount(stopHi);
		if (stopCount < 1) {
			return 0L;
		}
		boolean ctrlRange = false;
		int lowStopMax = 0;
		if (stopCount > 4) {
			int runLen = Long.numberOfTrailingZeros(~stopLo);
			if (runLen == 0) {
				return 0L;
			}
			if (runLen > MAX_LOW_STOP_MAX + 1) {
				runLen = MAX_LOW_STOP_MAX + 1;
			}
			long remLo = stopLo & ~((1L << runLen) - 1L);
			int remCount = Long.bitCount(remLo) + Long.bitCount(stopHi);
			if (remCount == 0 && runLen >= 2) {
				runLen--;
				remLo = 1L << runLen;
				remCount = 1;
			}
			if (remCount < 1 || remCount > 4) {
				return 0L;
			}
			stopLo = remLo;
			stopCount = remCount;
			ctrlRange = true;
			lowStopMax = runLen - 1;
		}
		int a = 0, b = 0, c = 0, d = 0, k = 0;
		while (stopLo != 0L) {
			int ch = Long.numberOfTrailingZeros(stopLo);
			stopLo &= stopLo - 1L;
			if (k == 0) a = ch;
			else if (k == 1) b = ch;
			else if (k == 2) c = ch;
			else d = ch;
			k++;
		}
		while (stopHi != 0L) {
			int ch = 64 + Long.numberOfTrailingZeros(stopHi);
			stopHi &= stopHi - 1L;
			if (k == 0) a = ch;
			else if (k == 1) b = ch;
			else if (k == 2) c = ch;
			else d = ch;
			k++;
		}
		if (stopCount < 2) b = a;
		if (stopCount < 3) c = a;
		if (stopCount < 4) d = a;
		return stopCount
			| (ctrlRange ? (DESC_CTRL_RANGE | (((long) lowStopMax) << DESC_LOW_STOP_MAX_SHIFT)) : 0L)
			| (((long) a) << 8)
			| (((long) b) << 16)
			| (((long) c) << 24)
			| (((long) d) << 32);
	}

	private static int compressColumns(short[] raw, int numNonTerm, byte[] cClass, int[] repChar) {
		int[] colHash = new int[ALPHA];
		Arrays.fill(colHash, 1);
		for (int s = 1; s <= numNonTerm; s++) {
			int row = s << 7;
			for (int c = 0; c < ALPHA; c++) {
				colHash[c] = 31 * colHash[c] + raw[row | c];
			}
		}
		int numClasses = 0;
		for (int c = 0; c < ALPHA; c++) {
			int h = colHash[c];
			int found = -1;
			for (int cls = 0; cls < numClasses; cls++) {
				int rep = repChar[cls];
				if (colHash[rep] == h && rawColsEqual(raw, numNonTerm, rep, c)) {
					found = cls;
					break;
				}
			}
			if (found < 0) {
				found = numClasses;
				repChar[numClasses++] = c;
			}
			cClass[c] = (byte) found;
		}
		return numClasses;
	}

	private static boolean rawColsEqual(short[] raw, int numNonTerm, int c1, int c2) {
		for (int s = 1; s <= numNonTerm; s++) {
			int row = s << 7;
			if (raw[row | c1] != raw[row | c2]) return false;
		}
		return true;
	}
}
