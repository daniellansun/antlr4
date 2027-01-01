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
	 * Appends all remaining UTF-8 bytes from {@code utf8In} into
	 * {@code builder}, advancing {@code utf8In.position()} to
	 * {@code utf8In.limit()}.
	 *
	 * @param builder destination code-point buffer builder
	 * @param utf8In source byte buffer (heap, read-only, or direct)
	 */
	static void appendUtf8(CodePointBuffer.Builder builder, ByteBuffer utf8In) {
		int remaining = utf8In.remaining();
		if (remaining <= 0) {
			return;
		}
		if (utf8In.hasArray()) {
			byte[] arr = utf8In.array();
			int off = utf8In.arrayOffset() + utf8In.position();
			int lim = off + remaining;
			utf8In.position(utf8In.limit());
			decodeArray(builder, arr, off, lim);
			return;
		}
		// Direct or read-only ByteBuffer: fast-copy pure-ASCII chunks straight
		// into BYTE storage when idle, otherwise drain via a bounded 4 KiB buffer.
		if (builder.utf8Pending == 0 && builder.getType() == CodePointBuffer.Type.BYTE) {
			builder.ensureRemaining(remaining);
			ByteBuffer bb = builder.getByteBuffer();
			byte[] dst = bb.array();
			int dstBase = bb.arrayOffset();
			int dstPos = bb.position();
			int left = remaining;
			while (left > 0) {
				int step = Math.min(left, DIRECT_CHUNK_SIZE);
				int dstOff = dstBase + dstPos;
				utf8In.get(dst, dstOff, step);
				left -= step;
				int nonAscii = findFirstNonAscii(dst, dstOff, dstOff + step);
				if (nonAscii < 0) {
					dstPos += step;
					continue;
				}
				int asciiLen = nonAscii - dstOff;
				bb.position(dstPos + asciiLen);
				int tailLen = step - asciiLen;
				byte[] scratch = new byte[Math.max(tailLen, left > 0 ? Math.min(left, DIRECT_CHUNK_SIZE) : 0)];
				System.arraycopy(dst, nonAscii, scratch, 0, tailLen);
				decodeArray(builder, scratch, 0, tailLen);
				drainDirectTail(builder, utf8In, scratch, left);
				return;
			}
			bb.position(dstPos);
			return;
		}
		byte[] scratch = new byte[Math.min(remaining, DIRECT_CHUNK_SIZE)];
		drainDirectTail(builder, utf8In, scratch, remaining);
	}

	private static void drainDirectTail(CodePointBuffer.Builder builder,
										ByteBuffer utf8In,
										byte[] scratch,
										int left)
	{
		while (left > 0) {
			int step = Math.min(left, scratch.length);
			utf8In.get(scratch, 0, step);
			left -= step;
			decodeArray(builder, scratch, 0, step);
		}
	}

	/**
	 * Flushes any trailing incomplete UTF-8 byte sequence held in
	 * {@code builder} as a single {@code U+FFFD} replacement character and
	 * resets the pending state to idle. Idempotent when idle.
	 */
	static void finishUtf8(CodePointBuffer.Builder builder) {
		if (builder.utf8Pending != 0) {
			builder.utf8Pending = 0;
			builder.appendCodePoint(REPLACEMENT_CHAR);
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

	private static void decodeArray(CodePointBuffer.Builder builder, byte[] in, int off, int lim) {
		int i = off;
		// Complete any pending partial UTF-8 sequence carried over from a previous chunk.
		if (builder.utf8Pending != 0) {
			i = completePending(builder, in, i, lim);
			if (i >= lim) {
				return;
			}
		}

		// Bulk ASCII prefix fast path when still in compact BYTE storage.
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

		// General UTF-8 decoding loop (cap upfront growth hint to avoid false OOM on dense multi-byte chunks).
		builder.ensureRemaining(Math.min(lim - i, DIRECT_CHUNK_SIZE));
		while (i < lim) {
			int b0 = in[i] & 0xFF;
			if (b0 < 0x80) {
				// Inner ASCII burst inside mixed UTF-8 chunks.
				int start = i;
				i++;
				while (i < lim && in[i] >= 0) {
					i++;
				}
				builder.appendAsciiBytes(in, start, i - start);
				continue;
			}
			if (b0 < 0xC2) {
				// Stray continuation (0x80..0xBF) or overlong 2-byte lead (0xC0..0xC1).
				builder.appendCodePoint(REPLACEMENT_CHAR);
				i++;
				continue;
			}
			if (b0 <= 0xDF) {
				// 2-byte sequence: b0 in [0xC2..0xDF], b1 in [0x80..0xBF].
				if (i + 1 >= lim) {
					builder.utf8Pending = (1 << 24) | b0;
					return;
				}
				int b1 = in[i + 1] & 0xFF;
				if ((b1 & 0xC0) != 0x80) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i++;
					continue;
				}
				int cp = ((b0 & 0x1F) << 6) | (b1 & 0x3F);
				builder.appendCodePoint(cp);
				i += 2;
				continue;
			}
			if (b0 <= 0xEF) {
				// 3-byte sequence: b0 in [0xE0..0xEF].
				if (i + 1 >= lim) {
					builder.utf8Pending = (1 << 24) | b0;
					return;
				}
				int b1 = in[i + 1] & 0xFF;
				if (!isValidSecondByte3(b0, b1)) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i++;
					continue;
				}
				if (i + 2 >= lim) {
					builder.utf8Pending = (2 << 24) | (b1 << 8) | b0;
					return;
				}
				int b2 = in[i + 2] & 0xFF;
				if ((b2 & 0xC0) != 0x80) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i += 2;
					continue;
				}
				int cp = ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F);
				builder.appendCodePoint(cp);
				i += 3;
				continue;
			}
			if (b0 <= 0xF4) {
				// 4-byte sequence: b0 in [0xF0..0xF4].
				if (i + 1 >= lim) {
					builder.utf8Pending = (1 << 24) | b0;
					return;
				}
				int b1 = in[i + 1] & 0xFF;
				if (!isValidSecondByte4(b0, b1)) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i++;
					continue;
				}
				if (i + 2 >= lim) {
					builder.utf8Pending = (2 << 24) | (b1 << 8) | b0;
					return;
				}
				int b2 = in[i + 2] & 0xFF;
				if ((b2 & 0xC0) != 0x80) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i += 2;
					continue;
				}
				if (i + 3 >= lim) {
					builder.utf8Pending = (3 << 24) | (b2 << 16) | (b1 << 8) | b0;
					return;
				}
				int b3 = in[i + 3] & 0xFF;
				if ((b3 & 0xC0) != 0x80) {
					builder.appendCodePoint(REPLACEMENT_CHAR);
					i += 3;
					continue;
				}
				int cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F);
				builder.appendCodePoint(cp);
				i += 4;
				continue;
			}
			// Invalid lead byte 0xF5..0xFF.
			builder.appendCodePoint(REPLACEMENT_CHAR);
			i++;
		}
	}

	private static int completePending(CodePointBuffer.Builder builder, byte[] in, int i, int lim) {
		int pending = builder.utf8Pending;
		int count = (pending >>> 24) & 3;
		int b0 = pending & 0xFF;
		int b1 = (pending >>> 8) & 0xFF;
		int b2 = (pending >>> 16) & 0xFF;

		while (i < lim) {
			int next = in[i] & 0xFF;
			if (b0 <= 0xDF) {
				// Expected 2-byte sequence (count == 1).
				builder.utf8Pending = 0;
				if ((next & 0xC0) == 0x80) {
					builder.appendCodePoint(((b0 & 0x1F) << 6) | (next & 0x3F));
					return i + 1;
				}
				builder.appendCodePoint(REPLACEMENT_CHAR);
				return i;
			}
			if (b0 <= 0xEF) {
				// Expected 3-byte sequence (count == 1 or 2).
				if (count == 1) {
					if (!isValidSecondByte3(b0, next)) {
						builder.utf8Pending = 0;
						builder.appendCodePoint(REPLACEMENT_CHAR);
						return i;
					}
					b1 = next;
					count = 2;
					i++;
					if (i >= lim) {
						builder.utf8Pending = (2 << 24) | (b1 << 8) | b0;
						return i;
					}
					continue;
				}
				builder.utf8Pending = 0;
				if ((next & 0xC0) == 0x80) {
					builder.appendCodePoint(((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (next & 0x3F));
					return i + 1;
				}
				builder.appendCodePoint(REPLACEMENT_CHAR);
				return i;
			}
			// Expected 4-byte sequence (b0 in [0xF0..0xF4], count == 1, 2, or 3).
			if (count == 1) {
				if (!isValidSecondByte4(b0, next)) {
					builder.utf8Pending = 0;
					builder.appendCodePoint(REPLACEMENT_CHAR);
					return i;
				}
				b1 = next;
				count = 2;
				i++;
				if (i >= lim) {
					builder.utf8Pending = (2 << 24) | (b1 << 8) | b0;
					return i;
				}
				continue;
			}
			if (count == 2) {
				if ((next & 0xC0) != 0x80) {
					builder.utf8Pending = 0;
					builder.appendCodePoint(REPLACEMENT_CHAR);
					return i;
				}
				b2 = next;
				count = 3;
				i++;
				if (i >= lim) {
					builder.utf8Pending = (3 << 24) | (b2 << 16) | (b1 << 8) | b0;
					return i;
				}
				continue;
			}
			builder.utf8Pending = 0;
			if ((next & 0xC0) == 0x80) {
				int cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) | ((b2 & 0x3F) << 6) | (next & 0x3F);
				builder.appendCodePoint(cp);
				return i + 1;
			}
			builder.appendCodePoint(REPLACEMENT_CHAR);
			return i;
		}
		return i;
	}

	private static boolean isValidSecondByte3(int b0, int b1) {
		if (b0 == 0xE0) {
			return b1 >= 0xA0 && b1 <= 0xBF;
		}
		if (b0 == 0xED) {
			return b1 >= 0x80 && b1 <= 0x9F;
		}
		return (b1 & 0xC0) == 0x80;
	}

	private static boolean isValidSecondByte4(int b0, int b1) {
		if (b0 == 0xF0) {
			return b1 >= 0x90 && b1 <= 0xBF;
		}
		if (b0 == 0xF4) {
			return b1 >= 0x80 && b1 <= 0x8F;
		}
		return (b1 & 0xC0) == 0x80;
	}
}
