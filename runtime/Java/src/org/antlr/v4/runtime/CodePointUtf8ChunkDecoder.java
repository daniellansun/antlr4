/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import java.nio.ByteBuffer;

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
	private static final int DIRECT_CHUNK_SIZE = 4096;

	private CodePointUtf8ChunkDecoder() {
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
		int remaining = buffer.remaining();
		byte[] arr = buffer.array();
		int off = buffer.arrayOffset() + buffer.position();
		if (findFirstNonAscii(arr, off, off + remaining) >= 0) {
			return null;
		}
		byte[] copy = new byte[remaining];
		System.arraycopy(arr, off, copy, 0, remaining);
		buffer.position(buffer.limit());
		return CodePointBuffer.withBytes(ByteBuffer.wrap(copy));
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
			int off = utf8In.arrayOffset() + startPos;
			decodeArray(builder, utf8In, arr, off, off + remaining, startPos);
			return;
		}
		appendUtf8Direct(builder, utf8In, remaining, startPos);
	}

	private static void appendUtf8Direct(CodePointBuffer.Builder builder,
										 ByteBuffer utf8In,
										 int remaining,
										 int startPos)
	{
		// Direct or read-only ByteBuffer: fast-copy pure-ASCII chunks straight
		// into BYTE storage when idle (exc = 0 hot loop), committing exact
		// positions before delegating any non-ASCII tail so OOM never loses bytes.
		if (builder.utf8Pending == 0 && builder.getType() == CodePointBuffer.Type.BYTE) {
			builder.ensureRemaining(remaining);
			ByteBuffer bb = builder.getByteBuffer();
			byte[] dst = bb.array();
			int dstBase = bb.arrayOffset();
			int dstPos = bb.position();
			int consumedPos = startPos;
			int left = remaining;
			while (left > 0) {
				int step = Math.min(left, DIRECT_CHUNK_SIZE);
				int dstOff = dstBase + dstPos;
				utf8In.get(dst, dstOff, step);
				left -= step;
				int nonAscii = findFirstNonAscii(dst, dstOff, dstOff + step);
				if (nonAscii < 0) {
					dstPos += step;
					consumedPos += step;
					continue;
				}
				int asciiLen = nonAscii - dstOff;
				dstPos += asciiLen;
				consumedPos += asciiLen;
				bb.position(dstPos);
				utf8In.position(consumedPos);
				appendUtf8DirectTail(builder, utf8In, dst, nonAscii, step - asciiLen, left, consumedPos);
				return;
			}
			bb.position(dstPos);
			return;
		}
		byte[] scratch = new byte[Math.min(remaining, DIRECT_CHUNK_SIZE)];
		drainDirectTail(builder, utf8In, scratch, remaining, startPos);
	}

	private static void appendUtf8DirectTail(CodePointBuffer.Builder builder,
											 ByteBuffer utf8In,
											 byte[] dst,
											 int nonAsciiOff,
											 int tailLen,
											 int left,
											 int consumedPos)
	{
		byte[] scratch = new byte[Math.max(tailLen, left > 0 ? Math.min(left, DIRECT_CHUNK_SIZE) : 0)];
		System.arraycopy(dst, nonAsciiOff, scratch, 0, tailLen);
		decodeArray(builder, utf8In, scratch, 0, tailLen, consumedPos);
		drainDirectTail(builder, utf8In, scratch, left, consumedPos + tailLen);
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

	static int findFirstNonAscii(byte[] buf, int from, int to) {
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
	 * Unified RFC 3629 maximal-subpart UTF-8 decoder with bulk ASCII and
	 * single-iteration 2/3/4-byte fast paths. Cross-chunk continuations and
	 * malformed/truncated sequences delegate to {@link #drainPending} so the
	 * hot loop keeps zero pending state while maintaining strict byte-exact
	 * failure atomicity on {@code utf8In.position()} and
	 * {@code builder.utf8Pending}.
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
		boolean commitOnExit = true;
		try {
			if (builder.utf8Pending != 0) {
				commitOnExit = false;
				i = drainPending(builder, utf8In, in, i, lim, basePos);
				commitOnExit = true;
				if (i >= lim) {
					return;
				}
			}
			// Bulk ASCII prefix fast path when idle and still in compact BYTE storage.
			if (builder.getType() == CodePointBuffer.Type.BYTE) {
				int nonAscii = findFirstNonAscii(in, i, lim);
				int asciiEnd = nonAscii < 0 ? lim : nonAscii;
				int asciiLen = asciiEnd - i;
				if (asciiLen > 0) {
					builder.appendAsciiBytes(in, i, asciiLen);
					i = asciiEnd;
					if (i >= lim) {
						return;
					}
				}
			}

			// Cap upfront growth hint to avoid false OOM on dense multi-byte chunks.
			builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
			while (i < lim) {
				int b0 = in[i] & 0xFF;
				if (b0 < 0x80) {
					int start = i;
					int end = i + 1;
					while (end < lim && in[end] >= 0) {
						end++;
					}
					builder.appendAsciiBytes(in, start, end - start);
					i = end;
					continue;
				}
				if (b0 < 0xC2 || b0 > 0xF4) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i++;
					continue;
				}
				if (b0 <= 0xDF) {
					if (i + 1 < lim) {
						int b1 = in[i + 1] & 0xFF;
						if ((b1 & 0xC0) == 0x80) {
							builder.appendCodePoint(((b0 & 0x1F) << 6) | (b1 & 0x3F));
							i += 2;
							continue;
						}
					}
					builder.utf8Pending = (1 << 24) | (b0 & 0x1F);
					commitOnExit = false;
					i = drainPending(builder, utf8In, in, i + 1, lim, basePos);
					commitOnExit = true;
					continue;
				}
				if (b0 <= 0xEF) {
					int bounds = secondByteBounds(b0);
					if (i + 2 < lim) {
						int b1 = in[i + 1] & 0xFF;
						int b2 = in[i + 2] & 0xFF;
						if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF) && (b2 & 0xC0) == 0x80) {
							builder.appendCodePoint(((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F));
							i += 3;
							continue;
						}
					}
					builder.utf8Pending = (2 << 24) | (boundsSelector(b0) << 21) | (b0 & 0x0F);
					commitOnExit = false;
					i = drainPending(builder, utf8In, in, i + 1, lim, basePos);
					commitOnExit = true;
					continue;
				}
				int bounds = secondByteBounds(b0);
				if (i + 3 < lim) {
					int b1 = in[i + 1] & 0xFF;
					int b2 = in[i + 2] & 0xFF;
					int b3 = in[i + 3] & 0xFF;
					if (b1 >= (bounds >>> 8) && b1 <= (bounds & 0xFF)
							&& (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
						builder.appendCodePoint(((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12)
							| ((b2 & 0x3F) << 6) | (b3 & 0x3F));
						i += 4;
						continue;
					}
				}
				builder.utf8Pending = (3 << 24) | (boundsSelector(b0) << 21) | (b0 & 0x07);
				commitOnExit = false;
				i = drainPending(builder, utf8In, in, i + 1, lim, basePos);
				commitOnExit = true;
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
