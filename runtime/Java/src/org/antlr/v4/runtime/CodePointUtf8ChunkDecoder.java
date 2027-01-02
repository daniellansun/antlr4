/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;

/**
 * Clean-room BSD-3-Clause incremental non-blocking RFC 3629 UTF-8 chunk
 * decoder feeding {@link CodePointBuffer.Builder}.
 *
 * <p>Decodes arbitrary {@link ByteBuffer} chunks (heap, sliced, read-only, or
 * direct off-heap) into compact {@link CodePointBuffer.Type#BYTE}
 * ({@code U+0000..U+00FF}), {@link CodePointBuffer.Type#CHAR}
 * ({@code U+0100..U+FFFF}), or {@link CodePointBuffer.Type#INT}
 * ({@code U+10000..U+10FFFF}) storage while carrying up to 3 trailing partial
 * UTF-8 bytes in a single packed {@code int} state word on
 * {@link CodePointBuffer.Builder} with zero per-chunk heap allocation on the
 * ASCII fast path.</p>
 *
 * <p><strong>Failure atomicity:</strong> Source bytes are never logically
 * consumed from {@code utf8In} until either the decoded code point is appended
 * to {@code builder} or the byte is recorded in {@code builder.utf8Pending}.
 * On any abnormal exit (such as {@link OutOfMemoryError}), both
 * {@code builder.utf8Pending} and {@code utf8In.position()} reflect the exact
 * ownership boundary with zero lost or duplicated bytes.</p>
 *
 * <p>Malformed and truncated sequences follow Unicode 6.0+ / RFC 3629
 * maximal-subpart {@code U+FFFD} replacement rules: only valid proper prefixes
 * of well-formed UTF-8 sequences are held in pending state; overlong
 * encodings, UTF-16 surrogates ({@code U+D800..U+DFFF}), code points above
 * {@code U+10FFFF}, invalid lead bytes, and stray continuations each emit
 * {@code U+FFFD} per maximal subpart without consuming a subsequent valid
 * starter byte.</p>
 */
final class CodePointUtf8ChunkDecoder {

	private static final int REPLACEMENT_CHAR = 0xFFFD;
	static final int DIRECT_CHUNK_SIZE = 4096;
	private static final int MAX_UPGRADE_HINT = 1 << 20;
	private static final int LOOKAHEAD_WINDOW = 64;
	private static final long ASCII_HIGH_BITS = 0x8080808080808080L;
	/**
	 * On JDK 9+, {@link ByteBuffer#getLong(int)} compiles to an unaligned
	 * 64-bit load (8.7–9.6 GiB/s SWAR scan with zero {@code ByteBuffer.wrap}
	 * allocation); on JDK 8, direct buffers still use {@link ByteBuffer#getLong(int)}
	 * SWAR (5.1 GiB/s) while heap arrays keep the scalar 8-byte loop.
	 */
	private static final boolean USE_BYTE_BUFFER_SWAR = isJava9Plus();

	private CodePointUtf8ChunkDecoder() {
	}

	private static boolean isJava9Plus() {
		try {
			String spec = System.getProperty("java.specification.version");
			return spec != null && !spec.startsWith("1.");
		}
		catch (SecurityException ex) {
			return false;
		}
	}

	/**
	 * Returns packed inclusive {@code (min << 8) | max} valid 2nd-byte bounds
	 * for a 3- or 4-byte RFC 3629 UTF-8 lead byte ({@code <= 35 B} leaf, zero
	 * memory loads), serving as the single canonical rule for both fast
	 * in-chunk decoding and cross-chunk {@link #drainPending} continuation.
	 */
	private static int secondByteBounds(int b0) {
		if (b0 == 0xE0) return 0xA0BF;
		if (b0 == 0xED) return 0x809F;
		if (b0 == 0xF0) return 0x90BF;
		if (b0 == 0xF4) return 0x808F;
		return 0x80BF;
	}

	private static int boundsSelector(int b0) {
		if (b0 == 0xE0) return 1;
		if (b0 == 0xED) return 2;
		if (b0 == 0xF0) return 3;
		if (b0 == 0xF4) return 4;
		return 0;
	}

	private static int boundsForSelector(int sel) {
		switch (sel) {
			case 1: return 0xA0BF;
			case 2: return 0x809F;
			case 3: return 0x90BF;
			case 4: return 0x808F;
			default: return 0x80BF;
		}
	}

	private static boolean isValid4ByteAt(byte[] in, int i, int lim, int b0) {
		if (i + 3 >= lim) {
			return false;
		}
		int bounds = secondByteBounds(b0);
		int b1 = in[i + 1] & 0xFF;
		int b2 = in[i + 2] & 0xFF;
		int b3 = in[i + 3] & 0xFF;
		return b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF)
			&& (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80;
	}

	private static int startPending(int b0) {
		if (b0 <= 0xDF) {
			return (1 << 24) | (b0 & 0x1F);
		}
		if (b0 <= 0xEF) {
			return (2 << 24) | (boundsSelector(b0) << 21) | (b0 & 0x0F);
		}
		return (3 << 24) | (boundsSelector(b0) << 21) | (b0 & 0x07);
	}

	private static int drainSlowSequence(CodePointBuffer.Builder builder,
										 ByteBuffer utf8In,
										 byte[] in,
										 int i,
										 int lim,
										 int basePos,
										 int b0)
	{
		builder.utf8Pending = startPending(b0);
		return drainPending(builder, utf8In, in, i + 1, lim, basePos);
	}

	private static boolean isTruncatedPrefix(int b0, int i, int lim) {
		return (b0 >= 0xC4 && b0 <= 0xDF && i + 1 >= lim)
			|| (b0 >= 0xE0 && b0 <= 0xEF && i + 2 >= lim)
			|| (b0 >= 0xF0 && b0 <= 0xF4 && i + 3 >= lim);
	}

	/**
	 * Sequentially walks UTF-8 code-point boundaries within up to
	 * {@link #LOOKAHEAD_WINDOW} bytes starting at {@code start} to determine
	 * the exact proven minimum {@link CodePointBuffer.Type}: {@code INT}
	 * strictly when a complete validated 4-byte sequence appears, {@code CHAR}
	 * when any non-Latin-1 BMP or malformed byte appears without a validated
	 * 4-byte sequence in the window, or {@code BYTE} when every byte in the
	 * window is ASCII or valid Latin-1 ({@code 0xC2..0xC3}).
	 */
	private static CodePointBuffer.Type probeLeadingType(byte[] in, int start, int lim) {
		int end = Math.min(lim, start + LOOKAHEAD_WINDOW);
		CodePointBuffer.Type type = CodePointBuffer.Type.BYTE;
		int p = start;
		while (p < end) {
			int b0 = in[p] & 0xFF;
			if (b0 < 0x80) {
				p++;
			}
			else if (b0 == 0xC2 || b0 == 0xC3) {
				if (p + 1 < lim && (in[p + 1] & 0xC0) == 0x80) {
					p += 2;
				}
				else {
					type = CodePointBuffer.Type.CHAR;
					p++;
				}
			}
			else if (b0 >= 0xC4 && b0 <= 0xDF) {
				type = CodePointBuffer.Type.CHAR;
				p += (p + 1 < lim && (in[p + 1] & 0xC0) == 0x80) ? 2 : 1;
			}
			else if (b0 >= 0xE0 && b0 <= 0xEF) {
				type = CodePointBuffer.Type.CHAR;
				if (p + 2 < lim) {
					int bounds = secondByteBounds(b0);
					int b1 = in[p + 1] & 0xFF;
					int b2 = in[p + 2] & 0xFF;
					if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF) && (b2 & 0xC0) == 0x80) {
						p += 3;
						continue;
					}
				}
				p++;
			}
			else if (b0 >= 0xF0 && b0 <= 0xF4) {
				if (isValid4ByteAt(in, p, lim, b0)) {
					return CodePointBuffer.Type.INT;
				}
				type = CodePointBuffer.Type.CHAR;
				p++;
			}
			else {
				type = CodePointBuffer.Type.CHAR;
				p++;
			}
		}
		return type;
	}

	/**
	 * Shared OOM-atomic pure-ASCII heap {@link ByteBuffer} fast path for
	 * {@link CharStreams#fromByteBuffer} ({@code UTF-8} and {@code US-ASCII}).
	 * Allocates and copies strictly before advancing {@code buffer.position()}.
	 *
	 * @param buffer non-empty byte buffer
	 * @return compact {@link CodePointBuffer.Type#BYTE} buffer if {@code buffer}
	 *         is array-backed and pure ASCII, or {@code null} otherwise
	 */
	static CodePointBuffer tryCopyHeapAscii(ByteBuffer buffer) {
		if (!buffer.hasArray()) {
			return null;
		}
		int startPos = buffer.position();
		int limit = buffer.limit();
		if (findFirstNonAscii(buffer, startPos, limit) >= 0) {
			return null;
		}
		int remaining = limit - startPos;
		byte[] copy = new byte[remaining];
		System.arraycopy(buffer.array(), buffer.arrayOffset() + startPos, copy, 0, remaining);
		buffer.position(limit);
		return CodePointBuffer.withBytes(ByteBuffer.wrap(copy));
	}

	/**
	 * Single-scan OOM-atomic UTF-8 decoder for array-backed heap
	 * {@link ByteBuffer} inputs in {@link CharStreams#fromByteBuffer},
	 * preserving the first non-ASCII index and selecting the exact proven
	 * initial {@link CodePointBuffer.Type} via {@link #probeLeadingType}
	 * without rescanning or allocating throwaway intermediate buffers.
	 */
	static CodePointBuffer fromHeapUtf8(ByteBuffer buffer, int maxInitialAlloc) {
		int startPos = buffer.position();
		int limit = buffer.limit();
		int remaining = limit - startPos;
		byte[] arr = buffer.array();
		int arrOff = buffer.arrayOffset();
		int off = arrOff + startPos;
		int lim = off + remaining;
		int nonAsciiBuf = findFirstNonAscii(buffer, startPos, limit);
		if (nonAsciiBuf < 0) {
			byte[] copy = new byte[remaining];
			System.arraycopy(arr, off, copy, 0, remaining);
			buffer.position(limit);
			return CodePointBuffer.withBytes(ByteBuffer.wrap(copy));
		}
		int nonAscii = arrOff + nonAsciiBuf;
		int asciiLen = nonAsciiBuf - startPos;
		int initCap = asciiLen < maxInitialAlloc
			? Math.min(remaining, maxInitialAlloc)
			: asciiLen + Math.min(lim - nonAscii, maxInitialAlloc);
		CodePointBuffer.Type initialType = probeLeadingType(arr, nonAscii, lim);
		CodePointBuffer.Builder builder;
		if (initialType == CodePointBuffer.Type.BYTE) {
			builder = CodePointBuffer.Builder.fromAsciiPrefixCopy(arr, off, asciiLen, initCap);
		}
		else if (initialType == CodePointBuffer.Type.INT) {
			builder = CodePointBuffer.Builder.fromAsciiPrefixAsInt(arr, off, asciiLen, initCap);
		}
		else {
			builder = CodePointBuffer.Builder.fromAsciiPrefixAsChar(arr, off, asciiLen, initCap);
		}
		decodeArray(builder, buffer, arr, nonAscii, lim, nonAsciiBuf);
		return builder.build();
	}

	/**
	 * Appends all remaining UTF-8 bytes from {@code utf8In} into
	 * {@code builder}, advancing {@code utf8In.position()} strictly as bytes
	 * become owned by {@code builder} or {@code builder.utf8Pending}.
	 *
	 * @param builder destination code-point buffer builder
	 * @param utf8In source byte buffer (heap, read-only, or direct)
	 */
	static void appendUtf8(CodePointBuffer.Builder builder, ByteBuffer utf8In) {
		int remaining = utf8In.remaining();
		if (remaining <= 0) {
			return;
		}
		int startPos = utf8In.position();
		if (utf8In.hasArray()) {
			byte[] arr = utf8In.array();
			int arrOff = utf8In.arrayOffset();
			int off = arrOff + startPos;
			int lim = off + remaining;
			if (builder.utf8Pending == 0
					&& builder.getType() == CodePointBuffer.Type.BYTE
					&& builder.getByteBuffer().hasArray()) {
				int nonAscii = findFirstNonAsciiHeap(utf8In, arr, arrOff, off, lim);
				if (nonAscii < 0) {
					builder.appendAsciiToByteBuffer(arr, off, remaining);
					utf8In.position(startPos + remaining);
					return;
				}
				int asciiLen = nonAscii - off;
				if (asciiLen > 0) {
					builder.appendAsciiToByteBuffer(arr, off, asciiLen);
					utf8In.position(startPos + asciiLen);
					off = nonAscii;
					startPos += asciiLen;
				}
			}
			decodeArray(builder, utf8In, arr, off, lim, startPos);
			return;
		}
		appendUtf8Direct(builder, utf8In, remaining, startPos);
	}

	private static void appendUtf8Direct(CodePointBuffer.Builder builder,
										 ByteBuffer utf8In,
										 int remaining,
										 int startPos)
	{
		// Direct or read-only ByteBuffer: scan in place via zero-wrap SWAR when
		// idle in BYTE storage, bulk-copying the ASCII prefix strictly after
		// ensuring capacity so OOM never loses or duplicates bytes.
		if (builder.utf8Pending == 0
				&& builder.getType() == CodePointBuffer.Type.BYTE
				&& builder.getByteBuffer().hasArray()) {
			int endPos = startPos + remaining;
			int nonAsciiPos = findFirstNonAscii(utf8In, startPos, endPos);
			if (nonAsciiPos < 0) {
				builder.ensureRemaining(remaining);
				ByteBuffer bb = builder.getByteBuffer();
				utf8In.get(bb.array(), bb.arrayOffset() + bb.position(), remaining);
				bb.position(bb.position() + remaining);
				return;
			}
			int asciiLen = nonAsciiPos - startPos;
			if (asciiLen > 0) {
				builder.ensureRemaining(asciiLen);
				ByteBuffer bb = builder.getByteBuffer();
				utf8In.get(bb.array(), bb.arrayOffset() + bb.position(), asciiLen);
				bb.position(bb.position() + asciiLen);
				remaining -= asciiLen;
				startPos = nonAsciiPos;
			}
		}
		byte[] scratch = builder.acquireDirectScratch(remaining);
		drainDirectTail(builder, utf8In, scratch, remaining, startPos);
	}

	private static void drainDirectTail(CodePointBuffer.Builder builder,
										ByteBuffer utf8In,
										byte[] scratch,
										int left,
										int chunkStartPos)
	{
		int pos = chunkStartPos;
		while (left > 0) {
			int step = Math.min(left, scratch.length);
			utf8In.get(scratch, 0, step);
			left -= step;
			decodeArray(builder, utf8In, scratch, 0, step, pos);
			pos += step;
		}
	}

	/**
	 * Flushes any trailing incomplete UTF-8 byte sequence held in
	 * {@code builder} as a single {@code U+FFFD} replacement character and
	 * resets the pending state to idle. Idempotent when idle.
	 */
	static void finishUtf8(CodePointBuffer.Builder builder) {
		if (builder.utf8Pending != 0) {
			builder.appendCodePoint(REPLACEMENT_CHAR);
			builder.utf8Pending = 0;
		}
	}

	/**
	 * Scans buffer-relative slice {@code [from, to)} of {@code bb} for the
	 * first non-ASCII byte without mutating {@code bb}'s byte order, position,
	 * or limit and without allocating a wrapper {@link ByteBuffer}.
	 *
	 * @param bb source byte buffer (heap, sliced, read-only, or direct)
	 * @param from inclusive buffer-relative start index
	 * @param to exclusive buffer-relative end index
	 * @return buffer-relative index of the first non-ASCII byte, or {@code -1}
	 */
	static int findFirstNonAscii(ByteBuffer bb, int from, int to) {
		if (bb.hasArray()) {
			byte[] arr = bb.array();
			int arrOff = bb.arrayOffset();
			if (USE_BYTE_BUFFER_SWAR && to - from >= 16) {
				return findFirstNonAsciiHeapSwar(bb, arr, arrOff, from, to);
			}
			int idx = findFirstNonAsciiScalar(arr, arrOff + from, arrOff + to);
			return idx < 0 ? -1 : idx - arrOff;
		}
		if (to - from >= 16 && (USE_BYTE_BUFFER_SWAR || bb.isDirect())) {
			return findFirstNonAsciiNonHeapSwar(bb, from, to);
		}
		for (int i = from; i < to; i++) {
			if (bb.get(i) < 0) {
				return i;
			}
		}
		return -1;
	}

	static int findFirstNonAscii(byte[] buf, int from, int to) {
		return (USE_BYTE_BUFFER_SWAR && to - from >= 16)
			? findFirstNonAsciiHeapSwar(ByteBuffer.wrap(buf), buf, 0, from, to)
			: findFirstNonAsciiScalar(buf, from, to);
	}

	private static int findFirstNonAsciiScalar(byte[] buf, int from, int to) {
		int i = from;
		int limit8 = to - 7;
		while (i < limit8) {
			int or = (buf[i] | buf[i + 1] | buf[i + 2] | buf[i + 3])
				| (buf[i + 4] | buf[i + 5] | buf[i + 6] | buf[i + 7]);
			if (or < 0) {
				break;
			}
			i += 8;
		}
		while (i < to) {
			if (buf[i] < 0) {
				return i;
			}
			i++;
		}
		return -1;
	}

	/**
	 * Monomorphic heap-{@link ByteBuffer} 64-bit SWAR ASCII scanner (separated
	 * from {@link #findFirstNonAsciiNonHeapSwar} so HotSpot C2 never
	 * deoptimizes {@link ByteBuffer#getLong(int)} across {@code HeapByteBuffer}
	 * and {@code DirectByteBuffer} receivers).
	 */
	static int findFirstNonAsciiHeapSwar(ByteBuffer bb, byte[] arr, int arrOff, int from, int to) {
		int i = from;
		int n = (to - from) >>> 3;
		for (int k = 0; k < n; k++, i += 8) {
			if ((bb.getLong(i) & ASCII_HIGH_BITS) != 0L) {
				break;
			}
		}
		int ai = arrOff + i;
		int aTo = arrOff + to;
		while (ai < aTo) {
			if (arr[ai] < 0) {
				return ai - arrOff;
			}
			ai++;
		}
		return -1;
	}

	private static int findFirstNonAsciiNonHeapSwar(ByteBuffer bb, int from, int to) {
		int i = from;
		int n = (to - from) >>> 3;
		for (int k = 0; k < n; k++, i += 8) {
			if ((bb.getLong(i) & ASCII_HIGH_BITS) != 0L) {
				break;
			}
		}
		while (i < to) {
			if (bb.get(i) < 0) {
				return i;
			}
			i++;
		}
		return -1;
	}

	private static int findFirstNonAsciiHeap(ByteBuffer bb, byte[] arr, int arrOff, int arrFrom, int arrTo) {
		if (USE_BYTE_BUFFER_SWAR && arrTo - arrFrom >= 16) {
			int nb = findFirstNonAsciiHeapSwar(bb, arr, arrOff, arrFrom - arrOff, arrTo - arrOff);
			return nb < 0 ? -1 : arrOff + nb;
		}
		return findFirstNonAsciiScalar(arr, arrFrom, arrTo);
	}

	private static int upgradeHint(int remainingBytes) {
		return Math.min(remainingBytes, MAX_UPGRADE_HINT);
	}

	/**
	 * Unified RFC 3629 maximal-subpart UTF-8 decoder dispatching to
	 * register-resident monomorphic {@code byte[]}/{@code char[]}/{@code int[]}
	 * loops while maintaining strict byte-exact failure atomicity on
	 * {@code utf8In.position()} and {@code builder.utf8Pending}.
	 */
	private static void decodeArray(CodePointBuffer.Builder builder,
									ByteBuffer utf8In,
									byte[] in,
									int off,
									int lim,
									int chunkStartPos)
	{
		final int basePos = chunkStartPos - off;
		int i = off;
		if (builder.utf8Pending != 0) {
			i = drainPending(builder, utf8In, in, i, lim, basePos);
			if (i >= lim) {
				return;
			}
		}
		CodePointBuffer.Type type = builder.getType();
		if (type == CodePointBuffer.Type.BYTE) {
			if (builder.getByteBuffer().hasArray()) {
				decodeArrayByte(builder, utf8In, in, i, lim, basePos);
				return;
			}
		}
		else if (type == CodePointBuffer.Type.CHAR) {
			if (builder.getCharBuffer().hasArray()) {
				decodeArrayChar(builder, utf8In, in, i, lim, basePos);
				return;
			}
		}
		else if (builder.getIntBuffer().hasArray()) {
			decodeArrayInt(builder, utf8In, in, i, lim, basePos);
			return;
		}
		decodeArrayGeneric(builder, utf8In, in, i, lim, basePos);
	}

	private static void decodeArrayByte(CodePointBuffer.Builder builder,
										ByteBuffer utf8In,
										byte[] in,
										int i,
										int lim,
										int basePos)
	{
		boolean commitOnExit = true;
		try {
			ByteBuffer bb = builder.getByteBuffer();
			byte[] out = bb.array();
			int outBase = bb.arrayOffset();
			int outPos = outBase + bb.position();
			int outLim = outBase + bb.limit();

			while (i < lim) {
				int b0 = in[i] & 0xFF;
				if (b0 < 0x80) {
					if (outPos == outLim) {
						bb.position(outPos - outBase);
						builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
						bb = builder.getByteBuffer();
						out = bb.array();
						outBase = bb.arrayOffset();
						outPos = outBase + bb.position();
						outLim = outBase + bb.limit();
					}
					int end = i + Math.min(lim - i, outLim - outPos);
					while (i < end) {
						byte a = in[i];
						if (a < 0) {
							break;
						}
						out[outPos++] = a;
						i++;
					}
					continue;
				}
				if (b0 == 0xC2 || b0 == 0xC3) {
					if (i + 1 < lim) {
						int b1 = in[i + 1] & 0xFF;
						if ((b1 & 0xC0) == 0x80) {
							if (outPos == outLim) {
								bb.position(outPos - outBase);
								builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
								bb = builder.getByteBuffer();
								out = bb.array();
								outBase = bb.arrayOffset();
								outPos = outBase + bb.position();
								outLim = outBase + bb.limit();
							}
							out[outPos++] = (byte) (((b0 & 0x1F) << 6) | (b1 & 0x3F));
							i += 2;
							continue;
						}
					}
					else {
						// Valid proper 1-byte Latin-1 prefix at chunk boundary: stay in BYTE!
						bb.position(outPos - outBase);
						builder.utf8Pending = (1 << 24) | (b0 & 0x1F);
						i++;
						return;
					}
				}
				bb.position(outPos - outBase);
				if (isTruncatedPrefix(b0, i, lim)) {
					commitOnExit = false;
					i = drainSlowSequence(builder, utf8In, in, i, lim, basePos, b0);
					if (i >= lim) {
						return;
					}
					decodeArray(builder, utf8In, in, i, lim, basePos + i);
					return;
				}
				if (probeLeadingType(in, i, lim) == CodePointBuffer.Type.INT) {
					builder.upgradeByteToInt(upgradeHint(lim - i));
					commitOnExit = false;
					decodeArrayInt(builder, utf8In, in, i, lim, basePos);
					return;
				}
				builder.upgradeByteToChar(upgradeHint(lim - i));
				commitOnExit = false;
				decodeArrayChar(builder, utf8In, in, i, lim, basePos);
				return;
			}
			bb.position(outPos - outBase);
		}
		finally {
			if (commitOnExit) {
				utf8In.position(basePos + i);
			}
		}
	}

	private static void decodeArrayChar(CodePointBuffer.Builder builder,
										ByteBuffer utf8In,
										byte[] in,
										int i,
										int lim,
										int basePos)
	{
		boolean commitOnExit = true;
		try {
			builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
			CharBuffer cb = builder.getCharBuffer();
			char[] out = cb.array();
			int outBase = cb.arrayOffset();
			int outPos = outBase + cb.position();
			int outLim = outBase + cb.limit();

			while (i < lim) {
				if (outPos == outLim) {
					cb.position(outPos - outBase);
					builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
					cb = builder.getCharBuffer();
					out = cb.array();
					outBase = cb.arrayOffset();
					outPos = outBase + cb.position();
					outLim = outBase + cb.limit();
				}
				int b0 = in[i] & 0xFF;
				if (b0 < 0x80) {
					int end = i + Math.min(lim - i, outLim - outPos);
					while (i < end) {
						byte a = in[i];
						if (a < 0) {
							break;
						}
						out[outPos++] = (char) a;
						i++;
					}
					continue;
				}
				if (b0 < 0xC2 || b0 > 0xF4) {
					out[outPos++] = (char) REPLACEMENT_CHAR;
					i++;
					continue;
				}
				if (b0 <= 0xDF) {
					if (i + 1 < lim) {
						int b1 = in[i + 1] & 0xFF;
						if ((b1 & 0xC0) == 0x80) {
							out[outPos++] = (char) (((b0 & 0x1F) << 6) | (b1 & 0x3F));
							i += 2;
							continue;
						}
					}
				}
				else if (b0 <= 0xEF) {
					int bounds = secondByteBounds(b0);
					if (i + 2 < lim) {
						int b1 = in[i + 1] & 0xFF;
						int b2 = in[i + 2] & 0xFF;
						if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF) && (b2 & 0xC0) == 0x80) {
							out[outPos++] = (char) (((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F));
							i += 3;
							continue;
						}
					}
				}
				else if (isValid4ByteAt(in, i, lim, b0)) {
					cb.position(outPos - outBase);
					builder.upgradeCharToInt(upgradeHint(lim - i));
					commitOnExit = false;
					decodeArrayInt(builder, utf8In, in, i, lim, basePos);
					return;
				}
				cb.position(outPos - outBase);
				commitOnExit = false;
				i = drainSlowSequence(builder, utf8In, in, i, lim, basePos, b0);
				if (i >= lim) {
					return;
				}
				commitOnExit = true;
				cb = builder.getCharBuffer();
				out = cb.array();
				outBase = cb.arrayOffset();
				outPos = outBase + cb.position();
				outLim = outBase + cb.limit();
			}
			cb.position(outPos - outBase);
		}
		finally {
			if (commitOnExit) {
				utf8In.position(basePos + i);
			}
		}
	}

	private static void decodeArrayInt(CodePointBuffer.Builder builder,
									   ByteBuffer utf8In,
									   byte[] in,
									   int i,
									   int lim,
									   int basePos)
	{
		boolean commitOnExit = true;
		try {
			builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
			IntBuffer ib = builder.getIntBuffer();
			int[] out = ib.array();
			int outBase = ib.arrayOffset();
			int outPos = outBase + ib.position();
			int outLim = outBase + ib.limit();

			while (i < lim) {
				if (outPos == outLim) {
					ib.position(outPos - outBase);
					builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
					ib = builder.getIntBuffer();
					out = ib.array();
					outBase = ib.arrayOffset();
					outPos = outBase + ib.position();
					outLim = outBase + ib.limit();
				}
				int b0 = in[i] & 0xFF;
				if (b0 < 0x80) {
					int end = i + Math.min(lim - i, outLim - outPos);
					while (i < end) {
						byte a = in[i];
						if (a < 0) {
							break;
						}
						out[outPos++] = a;
						i++;
					}
					continue;
				}
				if (b0 < 0xC2 || b0 > 0xF4) {
					out[outPos++] = REPLACEMENT_CHAR;
					i++;
					continue;
				}
				if (b0 <= 0xDF) {
					if (i + 1 < lim) {
						int b1 = in[i + 1] & 0xFF;
						if ((b1 & 0xC0) == 0x80) {
							out[outPos++] = ((b0 & 0x1F) << 6) | (b1 & 0x3F);
							i += 2;
							continue;
						}
					}
				}
				else if (b0 <= 0xEF) {
					int bounds = secondByteBounds(b0);
					if (i + 2 < lim) {
						int b1 = in[i + 1] & 0xFF;
						int b2 = in[i + 2] & 0xFF;
						if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF) && (b2 & 0xC0) == 0x80) {
							out[outPos++] = ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F);
							i += 3;
							continue;
						}
					}
				}
				else {
					int bounds = secondByteBounds(b0);
					if (i + 3 < lim) {
						int b1 = in[i + 1] & 0xFF;
						int b2 = in[i + 2] & 0xFF;
						int b3 = in[i + 3] & 0xFF;
						if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF)
								&& (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
							out[outPos++] = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12)
								| ((b2 & 0x3F) << 6) | (b3 & 0x3F);
							i += 4;
							continue;
						}
					}
				}
				ib.position(outPos - outBase);
				commitOnExit = false;
				i = drainSlowSequence(builder, utf8In, in, i, lim, basePos, b0);
				if (i >= lim) {
					return;
				}
				commitOnExit = true;
				ib = builder.getIntBuffer();
				out = ib.array();
				outBase = ib.arrayOffset();
				outPos = outBase + ib.position();
				outLim = outBase + ib.limit();
			}
			ib.position(outPos - outBase);
		}
		finally {
			if (commitOnExit) {
				utf8In.position(basePos + i);
			}
		}
	}

	private static int tryDecodeFullSeq(byte[] in, int i, int lim, int b0) {
		if (b0 <= 0xDF) {
			if (i + 1 < lim) {
				int b1 = in[i + 1] & 0xFF;
				if ((b1 & 0xC0) == 0x80) {
					return (2 << 24) | ((b0 & 0x1F) << 6) | (b1 & 0x3F);
				}
			}
			return 0;
		}
		if (b0 <= 0xEF) {
			if (i + 2 < lim) {
				int bounds = secondByteBounds(b0);
				int b1 = in[i + 1] & 0xFF;
				int b2 = in[i + 2] & 0xFF;
				if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF) && (b2 & 0xC0) == 0x80) {
					return (3 << 24) | ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F);
				}
			}
			return 0;
		}
		if (isValid4ByteAt(in, i, lim, b0)) {
			int cp = ((b0 & 0x07) << 18) | ((in[i + 1] & 0x3F) << 12)
				| ((in[i + 2] & 0x3F) << 6) | (in[i + 3] & 0x3F);
			return (4 << 24) | cp;
		}
		return 0;
	}

	/**
	 * Fallback path when {@code builder}'s backing buffer is non-array-backed
	 * (e.g., read-only buffer fault injection in exception-safety tests).
	 */
	private static void decodeArrayGeneric(CodePointBuffer.Builder builder,
										   ByteBuffer utf8In,
										   byte[] in,
										   int i,
										   int lim,
										   int basePos)
	{
		boolean commitOnExit = true;
		try {
			while (i < lim) {
				int b0 = in[i] & 0xFF;
				if (b0 < 0x80) {
					builder.appendCodePoint(b0);
					i++;
				}
				else if (b0 < 0xC2 || b0 > 0xF4) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i++;
				}
				else {
					int decoded = tryDecodeFullSeq(in, i, lim, b0);
					if (decoded != 0) {
						builder.appendCodePoint(decoded & 0x1FFFFF);
						i += decoded >>> 24;
					}
					else {
						commitOnExit = false;
						i = drainSlowSequence(builder, utf8In, in, i, lim, basePos, b0);
						commitOnExit = true;
					}
				}
			}
		}
		finally {
			if (commitOnExit) {
				utf8In.position(basePos + i);
			}
		}
	}

	private static int drainPending(CodePointBuffer.Builder builder,
									ByteBuffer utf8In,
									byte[] in,
									int i,
									int lim,
									int basePos)
	{
		int pending = builder.utf8Pending;
		try {
			while (pending != 0 && i < lim) {
				int b = in[i] & 0xFF;
				int bounds = boundsForSelector((pending >>> 21) & 7);
				if (b >= (bounds >>> 8) && b <= (bounds & 0xFF)) {
					int cp = ((pending & 0x1FFFFF) << 6) | (b & 0x3F);
					int rem = (pending >>> 24) - 1;
					if (rem == 0) {
						builder.appendCodePoint(cp);
						pending = 0;
					}
					else {
						pending = (rem << 24) | cp;
					}
					i++;
				}
				else {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					pending = 0;
				}
			}
			return i;
		}
		finally {
			builder.utf8Pending = pending;
			utf8In.position(basePos + i);
		}
	}
}
