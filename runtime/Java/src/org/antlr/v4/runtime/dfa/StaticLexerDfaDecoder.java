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

import java.io.ByteArrayOutputStream;
import java.util.Base64;

/**
 * Package-private streaming Base64 + zigzag-LEB128 decoder for opt-in
 * {@code -static-lexer-dfa} blobs ({@code EF9}).
 *
 * <p>Decodes each 4-aligned Base64 segment independently without string
 * concatenation, validates all bounds and state ranges defensively, stamps
 * {@link FlatLexerTable#TFLAG_AOT} and {@link FlatLexerTable#NEEDS_META_BIT},
 * and binds the resulting immutable {@link FlatLexerTable} to the non-null
 * {@link FlatLexerTable#AOT_START_STATE} sentinel so it never collides with
 * dynamic build markers ({@code startState == null}) and survives
 * {@link ATN#clearDFA()} cleanly.</p>
 */
final class StaticLexerDfaDecoder {

	static final byte MAGIC_0 = 0x41; // 'A'
	static final byte MAGIC_1 = 0x4C; // 'L'
	static final byte FORMAT_VERSION = 1;
	static final byte FORMAT_VERSION_V2 = 2;

	private static final int MAX_DECODED_BYTES = 8 * 1024 * 1024;
	private static final long MAX_EXPANDED_TABLE_BYTES = 16L * 1024L * 1024L;
	private static final int MAX_SEGMENTS = 256;
	private static final int MAX_SINGLE_SEGMENT_BASE64_CHARS = ((MAX_DECODED_BYTES / 3) + 2) * 4;

	final byte[] buf;
	int pos;
	private long expandedBytes;

	StaticLexerDfaDecoder(@NotNull byte[] buf) {
		this.buf = buf;
		this.pos = 0;
	}

	private boolean reserveExpanded(long bytes) {
		if (bytes < 0L || bytes > MAX_EXPANDED_TABLE_BYTES - expandedBytes) {
			return false;
		}
		expandedBytes += bytes;
		return true;
	}

	/**
	 * Decodes all modes from {@code source} and publishes every mode's table (or
	 * negative sentinel) into {@code dfa}'s {@code AtnOptRegistry}, returning the
	 * {@link FlatLexerTable} for {@code targetMode} or {@code null} if ineligible
	 * or malformed.
	 */
	@Nullable
	static FlatLexerTable decodeAndPublishAll(@NotNull DFA dfa,
											  int targetMode,
											  @NotNull StaticLexerDfaSupport.BlobSource source)
	{
		ATN atn = dfa.atnStartState != null ? dfa.atnStartState.atn : null;
		if (atn == null || atn.modeToDFA == null) {
			return null;
		}
		byte[] raw = decodeBase64Segments(source);
		if (raw == null || raw.length < 4 || raw[0] != MAGIC_0 || raw[1] != MAGIC_1) {
			publishAllAbsent(atn, dfa);
			return null;
		}
		byte ver = raw[2];
		if (ver == FORMAT_VERSION_V2) {
			return StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, targetMode, raw);
		}
		if (ver != FORMAT_VERSION) {
			publishAllAbsent(atn, dfa);
			return null;
		}
		StaticLexerDfaDecoder dec = new StaticLexerDfaDecoder(raw);
		dec.pos = 3;
		int numModes = dec.readUInt();
		int actualModes = atn.modeToDFA.length;
		if (numModes < 0 || numModes > actualModes || dec.pos > raw.length) {
			publishAllAbsent(atn, dfa);
			return null;
		}
		FlatLexerTable[] decoded = new FlatLexerTable[actualModes];
		for (int m = 0; m < numModes; m++) {
			int present = dec.readByte();
			if (present < 0) {
				publishAllAbsent(atn, dfa);
				return null;
			}
			if (present == 0) {
				continue;
			}
			if (present != 1) {
				publishAllAbsent(atn, dfa);
				return null;
			}
			DFA modeDfa = atn.modeToDFA[m];
			if (modeDfa == null) {
				publishAllAbsent(atn, dfa);
				return null;
			}
			FlatLexerTable tbl = dec.decodeModeTable(modeDfa, atn);
			if (tbl == null) {
				publishAllAbsent(atn, dfa);
				return null;
			}
			decoded[m] = tbl;
		}
		if (dec.pos != raw.length) {
			publishAllAbsent(atn, dfa);
			return null;
		}
		FlatLexerTable result = null;
		for (int m = 0; m < actualModes; m++) {
			Object canonical = LexerMintermEdgeCache.publishAotLexerTable(dfa, m, decoded[m]);
			if (m == targetMode && canonical instanceof FlatLexerTable) {
				result = (FlatLexerTable) canonical;
			}
		}
		return result;
	}

	static void publishAllAbsent(@NotNull ATN atn, @NotNull DFA dfa) {
		int n = atn.modeToDFA != null ? atn.modeToDFA.length : 0;
		for (int m = 0; m < n; m++) {
			LexerMintermEdgeCache.publishAotLexerTable(dfa, m, null);
		}
	}

	@Nullable
	private FlatLexerTable decodeModeTable(@NotNull DFA owner, @NotNull ATN atn) {
		int numNonTerminal = readUInt();
		int numStates = readUInt();
		if (numNonTerminal < 1 || numNonTerminal > FlatLexerTable.MAX_FLAT_STATES
				|| numStates < numNonTerminal || numStates > FlatLexerTable.MAX_FLAT_STATES) {
			return null;
		}
		int flagsRaw = readByte();
		if (flagsRaw < 0 || (flagsRaw & ~7) != 0) {
			return null;
		}
		boolean skipCrFree = (flagsRaw & 1) != 0;
		boolean skipSpaceTabOnly = (flagsRaw & 2) != 0;
		boolean hiddenCrFree = (flagsRaw & 4) != 0;
		int fastHiddenChannel = readSInt();
		int fastHiddenEmitWord = readUInt();
		long fastSkipLo = readULong();
		long fastHiddenLo = readULong();
		if (pos > buf.length) {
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
		if (!reserveExpanded(((long) numStates + 1L) * 4L + ((long) (numNonTerminal + 1) << 1) * 8L + 256L)) {
			return null;
		}
		int[] stateMeta = new int[numStates + 1];
		for (int s = 1; s <= numStates; s++) {
			int m = readUInt();
			if (pos > buf.length || !isValidStateMeta(m, s <= numNonTerminal, maxType)) {
				return null;
			}
			stateMeta[s] = m;
		}

		long[] selfMasks = new long[(numNonTerminal + 1) << 1];
		final long forbiddenLoMask = (1L << '\n') | (1L << '\r');
		for (int s = 1; s <= numNonTerminal; s++) {
			if ((stateMeta[s] & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0) {
				long lo = readULong();
				long hi = readULong();
				if (pos > buf.length || (lo & forbiddenLoMask) != 0L) {
					return null;
				}
				selfMasks[s << 1] = lo;
				selfMasks[(s << 1) | 1] = hi;
			}
		}

		short[] startTrans = new short[128];
		for (int c = 0; c < 128; c++) {
			int v = readSInt();
			if (pos > buf.length || !isValidStartEdge(v, numNonTerminal, numStates, maxType, stateMeta, selfMasks)) {
				return null;
			}
			startTrans[c] = (short) v;
		}

		int isDirect = readByte();
		byte[] directTrans = null;
		byte[] charClass = null;
		short[] trans = null;
		int classShift = 0;
		if (isDirect == 1) {
			if (numNonTerminal > 126 || numStates > 126) {
				return null;
			}
			int total = (numNonTerminal + 1) << 7;
			int payloadLen = numNonTerminal << 7;
			if (payloadLen > buf.length - pos || !reserveExpanded(total)) {
				return null;
			}
			directTrans = new byte[total];
			System.arraycopy(buf, pos, directTrans, 128, payloadLen);
			pos += payloadLen;
			for (int i = 128; i < total; i++) {
				int b = directTrans[i];
				if (b > 0) {
					if (b > numNonTerminal) {
						return null;
					}
				}
				else if (b <= -2) {
					int tId = -b - 1;
					if (tId < 1 || tId > numStates) {
						return null;
					}
				}
			}
		}
		else if (isDirect == 0) {
			classShift = readUInt();
			int numClasses = readUInt();
			if (classShift < 0 || classShift > 7 || numClasses < 1 || numClasses > (1 << classShift)
					|| (classShift > 0 && numClasses <= (1 << (classShift - 1)))) {
				return null;
			}
			if (128 > buf.length - pos
					|| !reserveExpanded(128L + (((long) (numNonTerminal + 1) << classShift) * 2L))) {
				return null;
			}
			charClass = new byte[128];
			for (int c = 0; c < 128; c++) {
				int cls = buf[pos++] & 0xFF;
				if (cls >= numClasses) {
					return null;
				}
				charClass[c] = (byte) cls;
			}
			final int needsMetaMask = FlatLexerTable.FLAG_HAS_SELF_LOOP
				| (FlatLexerTable.META_KIND_MASK << FlatLexerTable.META_KIND_SHIFT);
			trans = new short[(numNonTerminal + 1) << classShift];
			for (int s = 1; s <= numNonTerminal; s++) {
				int row = s << classShift;
				for (int cls = 0; cls < numClasses; cls++) {
					int edge = readSInt();
					if (pos > buf.length || edge < Short.MIN_VALUE || edge > Short.MAX_VALUE) {
						return null;
					}
					if (edge > 0) {
						if (edge > numNonTerminal) {
							return null;
						}
						if ((stateMeta[edge] & needsMetaMask) != 0) {
							edge |= FlatLexerTable.NEEDS_META_BIT;
						}
					}
					else if (edge <= -2) {
						int tId = -edge - 1;
						if (tId < 1 || tId > numStates) {
							return null;
						}
					}
					trans[row | cls] = (short) edge;
				}
			}
		}
		else {
			return null;
		}

		return new FlatLexerTable(
			owner, FlatLexerTable.AOT_START_STATE, 0, numStates, 0,
			startTrans, directTrans, charClass, classShift, trans, stateMeta, selfMasks,
			fastSkipLo, skipCrFree, skipSpaceTabOnly,
			fastHiddenLo, fastHiddenChannel, hiddenCrFree, fastHiddenEmitWord,
			FlatLexerTable.TFLAG_AOT);
	}

	static boolean isValidStateMeta(int m, boolean nonTerminal, int maxType) {
		int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
		if (kind > FlatLexerTable.KIND_PLAIN_KEYWORD) {
			return false;
		}
		if (kind == FlatLexerTable.KIND_PLAIN
				|| kind == FlatLexerTable.KIND_PLAIN_KEYWORD
				|| kind == FlatLexerTable.KIND_CHANNEL) {
			int type = m & FlatLexerTable.META_TYPE_MASK;
			if (type < 1 || type > maxType) {
				return false;
			}
		}
		if (nonTerminal) {
			if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0
					&& ((m & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0
						|| (m & FlatLexerTable.FLAG_EOF_ERROR) == 0
						|| (m & (FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP)) != 0)) {
				return false;
			}
		}
		else if ((m & (FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT)) != 0) {
			return false;
		}
		return true;
	}

	static boolean isValidStartEdge(int v,
									int numNonTerminal,
									int numStates,
									int maxType,
									@NotNull int[] stateMeta,
									@NotNull long[] selfMasks)
	{
		if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
			return false;
		}
		if (v == FlatLexerTable.EDGE_ERROR || v == FlatLexerTable.EDGE_MISS) {
			return true;
		}
		if (v > 0) {
			if (v > FlatLexerTable.START_SELF_LOOP_BASE) {
				int s = v - FlatLexerTable.START_SELF_LOOP_BASE;
				if (s < 1 || s > numNonTerminal) {
					return false;
				}
				int m = stateMeta[s];
				int kind = (m >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK;
				return (kind == FlatLexerTable.KIND_PLAIN || kind == FlatLexerTable.KIND_PLAIN_KEYWORD)
					&& (m & FlatLexerTable.FLAG_HAS_SELF_LOOP) != 0
					&& (m & FlatLexerTable.FLAG_SEALED_EXIT) != 0
					&& (m & FlatLexerTable.FLAG_EOF_ERROR) != 0
					&& (selfMasks[s << 1] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT) == 0L;
			}
			return v <= numNonTerminal;
		}
		// v <= -2
		if (v >= FlatLexerTable.START_PLAIN_HORIZ_MIN) {
			int type = -v - 2;
			return type >= 1 && type <= maxType;
		}
		if (v >= FlatLexerTable.START_PLAIN_MIN) {
			int type = -v - FlatLexerTable.START_PLAIN_LF_BASE;
			return type >= 1 && type <= maxType;
		}
		int tId = -v - FlatLexerTable.TERM_NON_PLAIN_BASE;
		return tId >= 1 && tId <= numStates;
	}

	@Nullable
	static byte[] decodeBase64Segments(@NotNull StaticLexerDfaSupport.BlobSource source) {
		int count = source.getSegmentCount();
		if (count <= 0 || count > MAX_SEGMENTS) {
			return null;
		}
		Base64.Decoder decoder = Base64.getDecoder();
		try {
			if (count == 1) {
				String seg = source.getSegment(0);
				if (seg == null || seg.length() > MAX_SINGLE_SEGMENT_BASE64_CHARS) {
					return null;
				}
				byte[] single = decoder.decode(seg);
				return single.length <= MAX_DECODED_BYTES ? single : null;
			}
			int initCap = (int) Math.min((long) count * 49152L, 262144L);
			ByteArrayOutputStream out = new ByteArrayOutputStream(initCap);
			int total = 0;
			for (int i = 0; i < count; i++) {
				String seg = source.getSegment(i);
				if (seg == null || seg.length() > MAX_SINGLE_SEGMENT_BASE64_CHARS) {
					return null;
				}
				byte[] chunk = decoder.decode(seg);
				if (chunk.length > MAX_DECODED_BYTES - total) {
					return null;
				}
				total += chunk.length;
				out.write(chunk, 0, chunk.length);
			}
			return out.toByteArray();
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	int readByte() {
		return pos < buf.length ? (buf[pos++] & 0xFF) : -1;
	}

	int readUInt() {
		int result = 0;
		int shift = 0;
		while (shift < 35) {
			if (pos >= buf.length) {
				pos = buf.length + 1;
				return -1;
			}
			int b = buf[pos++] & 0xFF;
			result |= (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return result;
			}
			shift += 7;
		}
		pos = buf.length + 1;
		return -1;
	}

	int readSInt() {
		int u = readUInt();
		return (u >>> 1) ^ -(u & 1);
	}

	long readULong() {
		long result = 0L;
		int shift = 0;
		while (shift < 70) {
			if (pos >= buf.length) {
				pos = buf.length + 1;
				return 0L;
			}
			int b = buf[pos++] & 0xFF;
			result |= (long) (b & 0x7F) << shift;
			if ((b & 0x80) == 0) {
				return result;
			}
			shift += 7;
		}
		pos = buf.length + 1;
		return 0L;
	}
}
