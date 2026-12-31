/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private prefix-peeled 1–4-stop exclusion self-loop scanner and
 * bit-10 descriptor encoder/decoder ({@code EF2}) for {@link FlatLexerTable}
 * and {@link FlatLexerByteScanner}.
 *
 * <p>Zero-JOL tagging: because bit 10 ({@code 1L << '\n'}) is never set in
 * eager-line positive {@code selfMasks[s << 1]} bitmaps, exclusion states are
 * tagged post-minimization by setting bit 10 in {@code selfMasks[s << 1]},
 * preserving the untouched high-ASCII mask in {@code selfMasks[(s << 1) | 1]}
 * for zero-{@code reconstructHi} inline prefix peels and multiline walks, and
 * storing each 40-bit exclusion descriptor in the tail slot
 * {@code selfMasks[selfMasks.length - 1 - s]} (accessed via
 * {@link #descriptorOf}):</p>
 * <ul>
 *   <li>bits {@code 0..2}: {@code stopCount} in {@code [1..4]}</li>
 *   <li>bit {@code 3}: {@link #DESC_NON_ASCII} ({@code 1} iff DFA-level BMP
 *       {@code [128..0xFFFF]} self-loop proof succeeded)</li>
 *   <li>bit {@code 4}: {@link #DESC_STOPS_ON_CRLF} ({@code 1} iff neither
 *       {@code '\n'} nor {@code '\r'} self-loops on this state)</li>
 *   <li>bits {@code 8..15}, {@code 16..23}, {@code 24..31}, {@code 32..39}:
 *       stopping ASCII bytes {@code a, b, c, d} (unused slots replicate {@code a})</li>
 * </ul>
 */
final class FlatLexerExclusionScanner {

	/** Bit 10 ({@code 1L << '\n'}) marking an exclusion-tagged state in {@code selfMasks[s << 1]}. */
	static final long EXCLUSION_TAG_BIT = 1L << '\n';

	/**
	 * Bit 13 ({@code 1L << '\r'}) mirroring {@link #DESC_CTRL_RANGE} inside
	 * {@code selfMasks[s << 1]} (bit 13 is always {@code 0} in eager positive
	 * self-loop masks), letting hot peel guards skip {@code PEEL_LEN} clamping
	 * in 1 register test without loading the tail descriptor.
	 */
	static final long EXCLUSION_CTRL_RANGE_TAG_BIT = 1L << '\r';

	/** Combined exclusion tag bits stored in {@code selfMasks[s << 1]}. */
	static final long EXCLUSION_TAG_BITS = EXCLUSION_TAG_BIT | EXCLUSION_CTRL_RANGE_TAG_BIT;

	/** Descriptor bit 3: state provably self-loops on every BMP non-ASCII code point {@code [128..0xFFFF]}. */
	static final long DESC_NON_ASCII = 1L << 3;

	/** Descriptor bit 4: both {@code '\n'} and {@code '\r'} are already among the 1–4 stop bytes. */
	static final long DESC_STOPS_ON_CRLF = 1L << 4;

	/** Descriptor bit 5: contiguous low control bytes {@code [0..lowStopMax]} are also stopping characters ({@code NG3}). */
	static final long DESC_CTRL_RANGE = 1L << 5;

	/** Bit shift of inclusive {@code lowStopMax} ({@code 0..32}) stored in bits {@code 40..47} when {@link #DESC_CTRL_RANGE} is set. */
	static final int DESC_LOW_STOP_MAX_SHIFT = 40;

	/** Maximum inclusive low control byte supported by {@link #DESC_CTRL_RANGE} (keeps {@code lowStopMax + 1 <= 33 < 64}). */
	static final int MAX_LOW_STOP_MAX = 32;

	/** Scalar prefix threshold peeled inline before out-of-line exclusion / {@link String#indexOf(int, int)} dispatch. */
	static final int PEEL_LEN = 24;

	private FlatLexerExclusionScanner() {
	}

	/**
	 * Returns the exclusion descriptor for an exclusion-tagged state {@code s}
	 * stored in the tail region of {@code selfMasks} while leaving
	 * {@code selfMasks[(s << 1) | 1]} as the untouched high-ASCII self-loop mask.
	 *
	 * @param selfMasks table's {@code selfMasks} array (expanded when any state is tagged)
	 * @param s non-terminal state ID ({@code >= 1})
	 * @return 48-bit exclusion descriptor for state {@code s}
	 */
	static long descriptorOf(@NotNull long[] selfMasks, int s) {
		return selfMasks[selfMasks.length - 1 - s];
	}

	/**
	 * Reconstructs the exact eager-line positive high-ASCII ({@code 64..127})
	 * self-loop bitmap from an exclusion descriptor in 4 branchless shifts.
	 *
	 * @param desc exclusion descriptor
	 * @return high-ASCII self-loop mask for characters {@code 64..127}
	 */
	static long reconstructHi(long desc) {
		long hi = ~0L;
		for (int shift = 8; shift <= 32; shift += 8) {
			int ch = (int) ((desc >>> shift) & 0x7FL);
			hi &= ~(((long) (ch >>> 6)) << ch);
		}
		return hi;
	}

	/**
	 * Extracts the canonical {@code 1..4} stopping bytes (plus optional
	 * contiguous low control range {@code [0..lowStopMax]} with
	 * {@code lowStopMax <= 32}) from a state's full 128-bit ASCII self-loop
	 * complement. Shared by both {@link #proveNonAsciiSelfLoops} and
	 * {@link #tagExclusionStates} so JSON/HTTP/CSV control-range string rules
	 * receive both {@link #DESC_CTRL_RANGE} and {@link #DESC_NON_ASCII}.
	 *
	 * @param fullLo low-ASCII ({@code 0..63}) self-loop mask including LF/CR bits
	 * @param hi high-ASCII ({@code 64..127}) self-loop mask
	 * @return partial descriptor carrying {@code stopCount}, optional
	 *         {@link #DESC_CTRL_RANGE} + {@code lowStopMax}, and packed stop
	 *         bytes {@code a..d}; or {@code 0L} when ineligible
	 */
	static long extractExclusionStops(long fullLo, long hi) {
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
				// Keep the top byte of the contiguous low run as explicit stop 'a' so stopCount == 1.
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
		int a = 0;
		int b = 0;
		int c = 0;
		int d = 0;
		int k = 0;
		while (stopLo != 0L) {
			int ch = Long.numberOfTrailingZeros(stopLo);
			stopLo &= stopLo - 1L;
			if (k == 0) { a = ch; }
			else if (k == 1) { b = ch; }
			else if (k == 2) { c = ch; }
			else { d = ch; }
			k++;
		}
		while (stopHi != 0L) {
			int ch = 64 + Long.numberOfTrailingZeros(stopHi);
			stopHi &= stopHi - 1L;
			if (k == 0) { a = ch; }
			else if (k == 1) { b = ch; }
			else if (k == 2) { c = ch; }
			else { d = ch; }
			k++;
		}
		if (stopCount < 2) { b = a; }
		if (stopCount < 3) { c = a; }
		if (stopCount < 4) { d = a; }
		return stopCount
			| (ctrlRange ? (DESC_CTRL_RANGE | (((long) lowStopMax) << DESC_LOW_STOP_MAX_SHIFT)) : 0L)
			| (((long) a) << 8)
			| (((long) b) << 16)
			| (((long) c) << 24)
			| (((long) d) << 32);
	}

	/**
	 * Computes DFA-level BMP non-ASCII ({@code [128..0xFFFF]}) self-loop proofs
	 * strictly for candidate non-terminal states accepted by
	 * {@link #extractExclusionStops}.
	 *
	 * @param dfa owning lexer mode DFA
	 * @param nonTermStates non-terminal DFA states indexed {@code 1..numNonTerminal}
	 * @param numNonTerminal number of non-terminal states
	 * @param meta per-state metadata array
	 * @param selfMasks unminimized self-loop masks
	 * @return per-state boolean array (indexed {@code 1..numNonTerminal}), or {@code null} if none proved
	 */
	@Nullable
	static boolean[] proveNonAsciiSelfLoops(@NotNull DFA dfa,
											@NotNull DFAState[] nonTermStates,
											int numNonTerminal,
											@NotNull int[] meta,
											@NotNull long[] selfMasks)
	{
		boolean[] result = null;
		for (int id = 1; id <= numNonTerminal; id++) {
			int m = meta[id];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0) {
				continue;
			}
			long fullLo = selfMasks[id << 1]
				| ((m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0 ? (1L << '\n') : 0L)
				| ((m & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0 ? (1L << '\r') : 0L);
			long hi = selfMasks[(id << 1) | 1];
			if (extractExclusionStops(fullLo, hi) == 0L) {
				continue;
			}
			DFAState s = nonTermStates[id];
			if (s != null && LexerMintermEdgeCache.isBmpNonAsciiSelfLoop(dfa, s)) {
				if (result == null) {
					result = new boolean[numNonTerminal + 1];
				}
				result[id] = true;
			}
		}
		return result;
	}

	/**
	 * Tags all post-minimization non-terminal states accepted by
	 * {@link #extractExclusionStops} using bit 10 of {@code selfMasks[id << 1]}
	 * while preserving the exact original high-ASCII mask in
	 * {@code selfMasks[(id << 1) | 1]} and storing each 48-bit descriptor at
	 * {@code result[result.length - 1 - id]}.
	 *
	 * @param numNonTerminal number of minimized non-terminal states
	 * @param meta minimized per-state metadata
	 * @param selfMasks minimized self-loop mask array ({@code (numNonTerminal + 1) << 1} longs)
	 * @param nonAsciiSelfLoops optional post-minimization BMP self-loop proofs
	 * @return unchanged {@code selfMasks} if no state is tagged, or expanded array with tail descriptors
	 */
	@NotNull
	static long[] tagExclusionStates(int numNonTerminal,
									 @NotNull int[] meta,
									 @NotNull long[] selfMasks,
									 @Nullable boolean[] nonAsciiSelfLoops)
	{
		long[] out = selfMasks;
		final int baseLen = (numNonTerminal + 1) << 1;
		for (int id = 1; id <= numNonTerminal; id++) {
			int m = meta[id];
			if ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0) {
				continue;
			}
			long lo = out[id << 1];
			long hi = out[(id << 1) | 1];
			boolean lfLoop = (m & FlatLexerTable.FLAG_LF_SELF_LOOP) != 0;
			boolean crLoop = (m & FlatLexerTable.FLAG_CR_SELF_LOOP) != 0;
			long fullLo = lo | (lfLoop ? (1L << '\n') : 0L) | (crLoop ? (1L << '\r') : 0L);
			long baseDesc = extractExclusionStops(fullLo, hi);
			if (baseDesc == 0L) {
				continue;
			}
			boolean nonAscii = nonAsciiSelfLoops != null && id < nonAsciiSelfLoops.length && nonAsciiSelfLoops[id];
			long desc = baseDesc
				| (nonAscii ? DESC_NON_ASCII : 0L)
				| ((!lfLoop && !crLoop) ? DESC_STOPS_ON_CRLF : 0L);
			if (out == selfMasks) {
				out = Arrays.copyOf(selfMasks, baseLen + numNonTerminal + 1);
			}
			out[id << 1] = lo | EXCLUSION_TAG_BIT
				| ((desc & DESC_CTRL_RANGE) != 0L ? EXCLUSION_CTRL_RANGE_TAG_BIT : 0L);
			out[out.length - 1 - id] = desc;
		}
		return out;
	}

	/**
	 * Out-of-line ({@code > 325 B}) exclusion self-loop scanner on BMP
	 * {@link String} input invoked strictly after inline prefix peeling exceeds
	 * {@link #PEEL_LEN} characters (or encounters non-ASCII / line-free CRLF).
	 *
	 * @param data BMP input string
	 * @param limit exclusive end index
	 * @param pos starting index
	 * @param desc 48-bit exclusion descriptor from {@link #descriptorOf}
	 * @param lineFree {@code true} in line-free mode
	 * @return packed {@code (((long) nextChar) << 32) | nextPos} ({@code nextChar == -1} at EOF)
	 */
	static long scanString(@NotNull String data, int limit, int pos, long desc, boolean lineFree) {
		final int stopCount = (int) (desc & 7L);
		final boolean nonAscii = (desc & DESC_NON_ASCII) != 0L;
		final boolean hasCtrlRange = (desc & DESC_CTRL_RANGE) != 0L;
		final int a = (int) ((desc >>> 8) & 0x7FL);
		if (stopCount == 1 && !hasCtrlRange && (lineFree || (desc & DESC_STOPS_ON_CRLF) != 0L)) {
			if (nonAscii) {
				int idx = data.indexOf(a, pos);
				return (idx < 0 || idx >= limit)
					? ((-1L << 32) | limit)
					: ((((long) a) << 32) | idx);
			}
			while (pos < limit) {
				int ch = data.charAt(pos);
				if (ch == a || ch >= 128) {
					return (((long) ch) << 32) | pos;
				}
				pos++;
			}
			return (-1L << 32) | pos;
		}
		final int b = (int) ((desc >>> 16) & 0x7FL);
		final int c = (int) ((desc >>> 24) & 0x7FL);
		final int d = (int) ((desc >>> 32) & 0x7FL);
		long stopLo = lineFree ? 0L : ((1L << '\n') | (1L << '\r'));
		if (hasCtrlRange) {
			int lowStopMax = (int) ((desc >>> DESC_LOW_STOP_MAX_SHIFT) & 0xFFL);
			stopLo |= (1L << (lowStopMax + 1)) - 1L;
		}
		long stopHi = 0L;
		if (a < 64) { stopLo |= 1L << a; } else { stopHi |= 1L << (a - 64); }
		if (b < 64) { stopLo |= 1L << b; } else { stopHi |= 1L << (b - 64); }
		if (c < 64) { stopLo |= 1L << c; } else { stopHi |= 1L << (c - 64); }
		if (d < 64) { stopLo |= 1L << d; } else { stopHi |= 1L << (d - 64); }
		if (nonAscii) {
			final int maxStop = stopHi == 0L
				? (63 - Long.numberOfLeadingZeros(stopLo))
				: (127 - Long.numberOfLeadingZeros(stopHi));
			for (; pos < limit; pos++) {
				int ch = data.charAt(pos);
				if (ch <= maxStop && (((ch < 64 ? stopLo : stopHi) >>> ch) & 1L) != 0L) {
					return (((long) ch) << 32) | pos;
				}
			}
			return (-1L << 32) | pos;
		}
		for (; pos < limit; pos++) {
			int ch = data.charAt(pos);
			if ((ch & ~0x7F) != 0 || (((ch < 64 ? stopLo : stopHi) >>> ch) & 1L) != 0L) {
				return (((long) ch) << 32) | pos;
			}
		}
		return (-1L << 32) | pos;
	}

	/**
	 * Out-of-line ({@code > 325 B}) exclusion self-loop scanner on 8-bit Latin-1
	 * {@code byte[]} input with dedicated 4-way unrolled {@code stopHi == 0L} and
	 * {@code stopHi != 0L} loops and {@link #DESC_CTRL_RANGE} mask support.
	 *
	 * @param data Latin-1 byte array
	 * @param limit exclusive end index
	 * @param pos starting index
	 * @param desc 48-bit exclusion descriptor from {@link #descriptorOf}
	 * @param lineFree {@code true} in line-free mode
	 * @return packed {@code (((long) nextByte) << 32) | nextPos} ({@code nextByte == -1} at EOF)
	 */
	static long scanBytes(@NotNull byte[] data, int limit, int pos, long desc, boolean lineFree) {
		final boolean nonAscii = (desc & DESC_NON_ASCII) != 0L;
		final int a = (int) ((desc >>> 8) & 0x7FL);
		final int b = (int) ((desc >>> 16) & 0x7FL);
		final int c = (int) ((desc >>> 24) & 0x7FL);
		final int d = (int) ((desc >>> 32) & 0x7FL);
		long stopLo = lineFree ? 0L : ((1L << '\n') | (1L << '\r'));
		if ((desc & DESC_CTRL_RANGE) != 0L) {
			int lowStopMax = (int) ((desc >>> DESC_LOW_STOP_MAX_SHIFT) & 0xFFL);
			stopLo |= (1L << (lowStopMax + 1)) - 1L;
		}
		long stopHi = 0L;
		if (a < 64) { stopLo |= 1L << a; } else { stopHi |= 1L << (a - 64); }
		if (b < 64) { stopLo |= 1L << b; } else { stopHi |= 1L << (b - 64); }
		if (c < 64) { stopLo |= 1L << c; } else { stopHi |= 1L << (c - 64); }
		if (d < 64) { stopLo |= 1L << d; } else { stopHi |= 1L << (d - 64); }
		if (nonAscii) {
			if (stopHi == 0L) {
				final int maxStop = 63 - Long.numberOfLeadingZeros(stopLo);
				int lim4 = limit - 3;
				while (pos < lim4) {
					int b0 = data[pos] & 0xFF;
					if (b0 <= maxStop && ((stopLo >>> b0) & 1L) != 0L) { return (((long) b0) << 32) | pos; }
					int b1 = data[pos + 1] & 0xFF;
					if (b1 <= maxStop && ((stopLo >>> b1) & 1L) != 0L) { return (((long) b1) << 32) | (pos + 1); }
					int b2 = data[pos + 2] & 0xFF;
					if (b2 <= maxStop && ((stopLo >>> b2) & 1L) != 0L) { return (((long) b2) << 32) | (pos + 2); }
					int b3 = data[pos + 3] & 0xFF;
					if (b3 <= maxStop && ((stopLo >>> b3) & 1L) != 0L) { return (((long) b3) << 32) | (pos + 3); }
					pos += 4;
				}
				while (pos < limit) {
					int ch = data[pos] & 0xFF;
					if (ch <= maxStop && ((stopLo >>> ch) & 1L) != 0L) {
						return (((long) ch) << 32) | pos;
					}
					pos++;
				}
				return (-1L << 32) | pos;
			}
			final int maxStop = 127 - Long.numberOfLeadingZeros(stopHi);
			int lim4 = limit - 3;
			while (pos < lim4) {
				int b0 = data[pos] & 0xFF;
				if (b0 <= maxStop && (((b0 < 64 ? stopLo : stopHi) >>> b0) & 1L) != 0L) { return (((long) b0) << 32) | pos; }
				int b1 = data[pos + 1] & 0xFF;
				if (b1 <= maxStop && (((b1 < 64 ? stopLo : stopHi) >>> b1) & 1L) != 0L) { return (((long) b1) << 32) | (pos + 1); }
				int b2 = data[pos + 2] & 0xFF;
				if (b2 <= maxStop && (((b2 < 64 ? stopLo : stopHi) >>> b2) & 1L) != 0L) { return (((long) b2) << 32) | (pos + 2); }
				int b3 = data[pos + 3] & 0xFF;
				if (b3 <= maxStop && (((b3 < 64 ? stopLo : stopHi) >>> b3) & 1L) != 0L) { return (((long) b3) << 32) | (pos + 3); }
				pos += 4;
			}
			while (pos < limit) {
				int ch = data[pos] & 0xFF;
				if (ch <= maxStop && (((ch < 64 ? stopLo : stopHi) >>> ch) & 1L) != 0L) {
					return (((long) ch) << 32) | pos;
				}
				pos++;
			}
			return (-1L << 32) | pos;
		}
		while (pos < limit) {
			int ch = data[pos];
			if (ch < 0 || (((ch < 64 ? stopLo : stopHi) >>> ch) & 1L) != 0L) {
				return (((long) (ch & 0xFF)) << 32) | pos;
			}
			pos++;
		}
		return (-1L << 32) | pos;
	}
}
