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
 * Package-private streaming Base64 + zigzag-LEB128 decoder facade and shared
 * validation helpers for opt-in Format v2 {@code -static-lexer-dfa} blobs
 * ({@code EF9}/{@code NG4}).
 *
 * <p>Decodes each 4-aligned Base64 segment independently without string
 * concatenation, validates header magic and Format v2 version byte (failing
 * closed on unsupported versions), delegates table expansion to
 * {@link StaticLexerDfaV2Decoder}, and provides shared state-meta, start-edge,
 * and unsigned/signed varint helpers.</p>
 */
final class StaticLexerDfaDecoder {

	static final byte MAGIC_0 = 0x41; // 'A'
	static final byte MAGIC_1 = 0x4C; // 'L'
	static final byte FORMAT_VERSION_V2 = 2;

	private static final int MAX_DECODED_BYTES = 8 * 1024 * 1024;
	private static final int MAX_SEGMENTS = 256;
	private static final int MAX_SINGLE_SEGMENT_BASE64_CHARS = ((MAX_DECODED_BYTES / 3) + 2) * 4;

	final byte[] buf;
	int pos;

	StaticLexerDfaDecoder(@NotNull byte[] buf) {
		this.buf = buf;
		this.pos = 0;
	}

	/**
	 * Decodes all modes from {@code source} (strictly Format v2; any other
	 * version fails closed) and publishes every mode's table (or negative
	 * sentinel) into {@code dfa}'s {@code AtnOptRegistry}.
	 *
	 * @param dfa lexer mode DFA whose owning ATN receives decoded tables
	 * @param targetMode lexer mode index requested by the caller
	 * @param source segmented Base64 blob source
	 * @return the decoded {@link FlatLexerTable} for {@code targetMode}, or
	 *         {@code null} if the mode is absent or the blob is malformed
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
		if (raw == null || raw.length < 4 || raw[0] != MAGIC_0 || raw[1] != MAGIC_1
				|| raw[2] != FORMAT_VERSION_V2) {
			publishAllAbsent(atn, dfa);
			return null;
		}
		return StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, targetMode, raw);
	}

	static void publishAllAbsent(@NotNull ATN atn, @NotNull DFA dfa) {
		int n = atn.modeToDFA != null ? atn.modeToDFA.length : 0;
		for (int m = 0; m < n; m++) {
			LexerMintermEdgeCache.publishAotLexerTable(dfa, m, null);
		}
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
		final int lineLoopFlags = FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP;
		if (nonTerminal) {
			if ((m & lineLoopFlags) != 0 && (m & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0) {
				return false;
			}
			if ((m & FlatLexerTable.FLAG_SEALED_EXIT) != 0
					&& (kind == FlatLexerTable.KIND_NONE
						|| (m & FlatLexerTable.FLAG_HAS_SELF_LOOP) == 0
						|| (m & FlatLexerTable.FLAG_EOF_ERROR) == 0
						|| (m & lineLoopFlags) != 0)) {
				return false;
			}
		}
		else if ((m & (FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | lineLoopFlags)) != 0) {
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
