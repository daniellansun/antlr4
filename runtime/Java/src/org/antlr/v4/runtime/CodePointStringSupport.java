/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import java.lang.ref.SoftReference;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Package-private JDK 8 string-scanning and supplementary-surrogate decoding
 * helpers extracted from {@link CodePointCharStream}.
 *
 * <p>Stores scratch buffers strictly inside a JDK bootstrap
 * {@code ThreadLocal<Object[]>} wrapping a {@link SoftReference} so dynamic
 * classloaders are never pinned, and isolates the {@code Jdk8Latin1Scratch}
 * holder so JDK 9+ Compact Strings JVMs never initialize it.</p>
 */
final class CodePointStringSupport {
	static final int JDK8_LATIN1_MIN_LEN = 256;
	private static final int JDK8_LATIN1_CHUNK = 8192;

	private CodePointStringSupport() {
	}

	/**
	 * Lazy holder storing only JDK bootstrap container types in a
	 * {@link ThreadLocal} ({@code Object[1]} holding a {@link SoftReference} to
	 * {@code Object[4]} of {@code [char[], CharBuffer, ByteBuffer, CharsetEncoder]})
	 * so dynamic classloaders are never pinned and JDK 9+ Compact Strings JVMs
	 * never initialize this class.
	 */
	private static final class Jdk8Latin1Scratch {
		static final ThreadLocal<Object[]> LOCAL = new ThreadLocal<>();

		private Jdk8Latin1Scratch() {
		}

		@SuppressWarnings("unchecked")
		static Object[] acquire() {
			Object[] slot = LOCAL.get();
			if (slot == null) {
				slot = new Object[1];
				LOCAL.set(slot);
			}
			SoftReference<Object[]> ref = (SoftReference<Object[]>) slot[0];
			Object[] pack = ref != null ? ref.get() : null;
			if (pack == null) {
				char[] cbuf = new char[JDK8_LATIN1_CHUNK];
				byte[] bbuf = new byte[JDK8_LATIN1_CHUNK];
				CharsetEncoder enc = StandardCharsets.ISO_8859_1.newEncoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT);
				pack = new Object[] { cbuf, CharBuffer.wrap(cbuf), ByteBuffer.wrap(bbuf), enc };
				slot[0] = new SoftReference<>(pack);
			}
			return pack;
		}
	}

	/**
	 * JDK 8 BMP-string scan: strings {@code >= 256} chars starting with Latin-1
	 * use {@link StandardCharsets#ISO_8859_1} ({@code _encodeISOArray} C2 SIMD
	 * intrinsic) over a reusable {@link SoftReference}-backed scratch buffer;
	 * shorter or non-Latin-1 strings use a reverse 8-char unrolled scan.
	 */
	static CodePointCharStream fromStringJdk8Scan(String s, String sourceName) {
		final int len = s.length();
		if (len >= JDK8_LATIN1_MIN_LEN && s.charAt(0) < 256) {
			return fromStringJdk8Latin1Fast(s, sourceName, len);
		}
		int o0 = 0;
		int o1 = 0;
		int i = len - 1;
		for (; i >= 7; i -= 8) {
			o0 |= (s.charAt(i) | s.charAt(i - 1)) | (s.charAt(i - 2) | s.charAt(i - 3));
			o1 |= (s.charAt(i - 4) | s.charAt(i - 5)) | (s.charAt(i - 6) | s.charAt(i - 7));
		}
		int or = o0 | o1;
		for (; i >= 0; i--) {
			or |= s.charAt(i);
		}
		if ((or & 0xD800) == 0xD800) {
			return fromStringNonAscii(s, sourceName, 0, len);
		}
		return new CodePointCharStream.CodePointStringCharStream(len, sourceName, s);
	}

	private static CodePointCharStream fromStringJdk8Latin1Fast(String s, String sourceName, int len) {
		Object[] pack = Jdk8Latin1Scratch.acquire();
		char[] cbuf = (char[]) pack[0];
		CharBuffer in = (CharBuffer) pack[1];
		ByteBuffer out = (ByteBuffer) pack[2];
		CharsetEncoder enc = (CharsetEncoder) pack[3];
		for (int off = 0; off < len; off += JDK8_LATIN1_CHUNK) {
			int end = Math.min(off + JDK8_LATIN1_CHUNK, len);
			int chunkLen = end - off;
			s.getChars(off, end, cbuf, 0);
			in.clear();
			in.limit(chunkLen);
			out.clear();
			enc.reset();
			CoderResult cr = enc.encode(in, out, true);
			if (cr != CoderResult.UNDERFLOW || in.hasRemaining()) {
				return fromStringNonAscii(s, sourceName, off + in.position(), len);
			}
		}
		return new CodePointCharStream.CodePointStringCharStream(len, sourceName, s);
	}

	static CodePointCharStream fromStringNonAscii(String s, String sourceName, int start, int len) {
		for (int i = start; i < len; i++) {
			if ((s.charAt(i) & 0xFC00) == 0xD800) {
				return fromStringSurrogates(s, sourceName, i, len);
			}
		}
		return new CodePointCharStream.CodePointStringCharStream(len, sourceName, s);
	}

	private static CodePointCharStream fromStringSurrogates(String s, String sourceName, int splitIndex, int len) {
		final int[] out = new int[len];
		for (int i = 0; i < splitIndex; i++) {
			out[i] = s.charAt(i);
		}
		int outIdx = appendCodePoints(s, splitIndex, len, out, splitIndex);
		return new CodePointCharStream.CodePoint32BitCharStream(0, outIdx, sourceName, out, 0);
	}

	private static int appendCodePoints(String s, int start, int len, int[] out, int outIdx) {
		int prevHigh = -1;
		for (int i = start; i < len; i++) {
			char c = s.charAt(i);
			if (prevHigh != -1) {
				if (Character.isLowSurrogate(c)) {
					out[outIdx++] = Character.toCodePoint((char) prevHigh, c);
					prevHigh = -1;
				}
				else {
					out[outIdx++] = prevHigh;
					if (Character.isHighSurrogate(c)) {
						prevHigh = c;
					}
					else {
						out[outIdx++] = c;
						prevHigh = -1;
					}
				}
			}
			else if (Character.isHighSurrogate(c)) {
				prevHigh = c;
			}
			else {
				out[outIdx++] = c;
			}
		}
		if (prevHigh != -1) {
			out[outIdx++] = prevHigh;
		}
		return outIdx;
	}
}
