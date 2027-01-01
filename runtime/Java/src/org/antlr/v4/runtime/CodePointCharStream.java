/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;

import java.nio.charset.StandardCharsets;

/**
 * Alternative to {@link ANTLRInputStream} which treats the input
 * as a series of Unicode code points, instead of a series of UTF-16
 * code units.
 *
 * Use this if you need to parse input which potentially contains
 * Unicode values {@code > U+FFFF}.
 */
public abstract class CodePointCharStream implements UnicodeCharStream, CharStream {
	/**
	 * Number of code points in this stream.
	 */
	protected final int size;

	/**
	 * Source name returned by {@link #getSourceName()}, or {@code null} when unknown.
	 */
	protected final String name;

	// To avoid lots of virtual method calls, we directly access
	// the state of the underlying code points in the
	// CodePointBuffer.
	/**
	 * Index of the next code point returned by {@code LA(1)}.
	 */
	protected int position;

	// Use the factory method {@link #fromBuffer(CodePointBuffer)} to
	// construct instances of this type.
	CodePointCharStream(int remaining, String name) {
		this.size = remaining;
		this.name = name;
	}

	CodePointCharStream(int position, int remaining, String name) {
		// TODO
		assert position == 0;
		this.size = remaining;
		this.name = name;
		this.position = 0;
	}

	// Visible for testing.
	abstract Object getInternalStorage();

	static final String[] ASCII_STRINGS = new String[128];
	private static final String CRLF = "\r\n";

	static {
		for (int i = 0; i < ASCII_STRINGS.length; i++) {
			ASCII_STRINGS[i] = String.valueOf((char) i);
		}
	}

	/**
	 * Package-private polymorphic entry into {@link CodePointLexerRunner} so
	 * switching between BMP and supplementary inputs never triggers repeated
	 * C2 class-check uncommon-trap deoptimizations in {@code match()}.
	 */
	int matchFast(Lexer recog, org.antlr.v4.runtime.atn.LexerATNSimulator interp, int keepChannel, org.antlr.v4.runtime.dfa.DFAState ds0) {
		return CodePointLexerRunner.execBuffered(recog, this, interp, keepChannel, ds0);
	}

	/**
	 * Returns the UTF-16 encoded text spanning the inclusive code-point range
	 * {@code [start..stop]}, avoiding an intermediate {@link Interval}
	 * allocation on hot token and lexer paths.
	 * @param start inclusive start code-point index
	 * @param stop inclusive stop code-point index
	 * @return the UTF-16 text
	 * @since 4.13.2.19
	 */
	public abstract String getText(int start, int stop);

	/**
	 * Overflow-safe slice length for {@link #getText(int, int)}: computes
	 * {@code min((long) stop - start + 1, size - startIdx)} without 32-bit
	 * wraparound when {@code stop} is near {@link Integer#MIN_VALUE} or
	 * {@link Integer#MAX_VALUE}.
	 */
	static int computeTextLength(int start, int stop, int startIdx, int size) {
		long rawLen = (long) stop - (long) start + 1L;
		long avail = (long) size - (long) startIdx;
		long clamped = rawLen < avail ? rawLen : avail;
		if (clamped < 0L || clamped > Integer.MAX_VALUE) {
			return -1;
		}
		return (int) clamped;
	}

	static boolean isCompactStringsSpecVersion(String specVersion) {
		return !"1.8".equals(specVersion);
	}

	static final boolean COMPACT_STRINGS_JVM =
		isCompactStringsSpecVersion(System.getProperty("java.specification.version"));

	/**
	 * Direct {@link String} factory that wraps BMP strings (no high surrogates)
	 * directly without copying into a {@code byte[]} or {@code char[]} buffer,
	 * eliminating per-file buffer allocation on both Latin-1 and BMP inputs while
	 * falling back directly to a single 32-bit {@code int[]} pass when a
	 * supplementary code point (high surrogate) is present.
	 */
	static CodePointCharStream fromString(String s, String sourceName) {
		return COMPACT_STRINGS_JVM
			? fromStringCompact(s, sourceName)
			: CodePointStringSupport.fromStringJdk8Scan(s, sourceName);
	}

	/**
	 * Package-private {@link String} factory ({@code <= 35 B} HotSpot
	 * {@code MaxInlineSize}) dispatching between JDK 9+ C2 intrinsic
	 * {@link String#codePointCount(int, int)} on Compact Strings and JDK 8
	 * SIMD / scalar scan.
	 */
	static CodePointCharStream fromString(String s, String sourceName, boolean useCompactStringFastPath) {
		return useCompactStringFastPath
			? fromStringCompact(s, sourceName)
			: CodePointStringSupport.fromStringJdk8Scan(s, sourceName);
	}

	private static CodePointCharStream fromStringCompact(String s, String sourceName) {
		final int len = s.length();
		if (s.codePointCount(0, len) == len) {
			return new CodePointStringCharStream(len, sourceName, s);
		}
		return CodePointStringSupport.fromStringNonAscii(s, sourceName, 0, len);
	}

	/**
	 * Constructs a {@link CodePointCharStream} which provides access
	 * to the Unicode code points stored in {@code codePointBuffer}.
	 * @param codePointBuffer buffer to wrap
	 * @return a stream named {@link IntStream#UNKNOWN_SOURCE_NAME}
	 */
	public static CodePointCharStream fromBuffer(CodePointBuffer codePointBuffer) {
		return fromBuffer(codePointBuffer, UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Constructs a named {@link CodePointCharStream} which provides access
	 * to the Unicode code points stored in {@code codePointBuffer}.
	 * @param codePointBuffer buffer to wrap
	 * @param name source name stored on the stream
	 * @return the stream
	 */
	public static CodePointCharStream fromBuffer(CodePointBuffer codePointBuffer, String name) {
		// Java lacks generics on primitive types.
		//
		// To avoid lots of calls to virtual methods in the
		// very hot codepath of LA() below, we construct one
		// of three concrete subclasses.
		//
		// The concrete subclasses directly access the code
		// points stored in the underlying array (byte[],
		// char[], or int[]), so we can avoid lots of virtual
		// method calls to ByteBuffer.get(offset).
		switch (codePointBuffer.getType()) {
			case BYTE:
				return new CodePoint8BitCharStream(
						codePointBuffer.position(),
						codePointBuffer.remaining(),
						name,
						codePointBuffer.byteArray(),
						codePointBuffer.arrayOffset());
			case CHAR:
				return new CodePoint16BitCharStream(
						codePointBuffer.position(),
						codePointBuffer.remaining(),
						name,
						codePointBuffer.charArray(),
						codePointBuffer.arrayOffset());
			case INT:
				return new CodePoint32BitCharStream(
						codePointBuffer.position(),
						codePointBuffer.remaining(),
						name,
						codePointBuffer.intArray(),
						codePointBuffer.arrayOffset());
		}
		throw new UnsupportedOperationException("Not reached");
	}

	@Override
	/**
	 * Advances one code point.
	 * @throws IllegalStateException when the stream is already at EOF
	 */
	public final void consume() {
		if (size - position == 0) {
			rejectConsumeEof();
		}
		position = position + 1;
	}

	private void rejectConsumeEof() {
		assert LA(1) == IntStream.EOF;
		throw new IllegalStateException("cannot consume EOF");
	}

	@Override
	/**
	 * Returns the index of the next code point.
	 * @return {@link #position}
	 */
	public final int index() {
		return position;
	}

	@Override
	/**
	 * Returns the number of code points.
	 * @return {@link #size}
	 */
	public final int size() {
		return size;
	}

	/**
	 * mark/release do nothing; we have entire buffer.
	 * @return -1
	 */
	@Override
	public final int mark() {
		return -1;
	}

	@Override
	/**
	 * Does nothing. The whole buffer is already loaded.
	 * @param marker marker returned by {@link #mark()}
	 */
	public final void release(int marker) {
	}

	@Override
	/**
	 * Sets {@link #position} to {@code index}, clamped to {@link #size}.
	 * @param index code-point index
	 * @throws IllegalArgumentException when {@code index} is negative
	 */
	public final void seek(int index) {
		// The negative throw lives in another method so this one stays a
		// leaf. accept() calls seek once per token; an exception edge here
		// stops the JIT from inlining it into that path.
		if (index >= 0) {
			position = index > size ? size : index;
			return;
		}
		rejectNegativeSeek(index);
	}

	private static void rejectNegativeSeek(int index) {
		throw new IllegalArgumentException("cannot seek to negative index " + index);
	}

	@Override
	/**
	 * Returns {@link #name}, or {@link IntStream#UNKNOWN_SOURCE_NAME} when the name is missing.
	 * @return the source name
	 */
	public final String getSourceName() {
		if (name == null || name.isEmpty()) {
			return UNKNOWN_SOURCE_NAME;
		}

		return name;
	}

	@Override
	/**
	 * Returns the UTF-16 text of every code point.
	 * @return the stream text
	 */
	public final String toString() {
		return getText(0, size - 1);
	}

	@Override
	/**
	 * Returns {@code true}. This stream exposes Unicode code points.
	 * @return {@code true}
	 */
	public final boolean supportsUnicodeCodePoints() {
		return true;
	}

	/**
	 * Return the UTF-16 encoded string for the given interval.
	 * @param interval inclusive code-point indexes
	 * @return the text of that interval
	 */
	@Override
	public final String getText(Interval interval) {
		return getText(interval.a, interval.b);
	}

	/** Package-private random-access code point load for cold {@link #laSlow} and {@link CodePointLexerRunner}. */
	abstract int codePointAt(int index);

	/**
	 * Zero-allocation read-only comparison: returns {@code true} iff
	 * {@code start >= 0}, the range {@code [start, start + expected.length())}
	 * lies within this stream, and every code point in that range equals the
	 * UTF-16 code unit of {@code expected} at the same offset.
	 *
	 * <p>When this returns {@code true}, {@code expected} is exactly equal to
	 * {@code getText(start, start + expected.length() - 1)}.</p>
	 *
	 * @param start the code-point index of the first character to compare
	 * @param expected the candidate text, compared one UTF-16 unit per code point
	 * @return {@code true} if the input matches {@code expected} exactly
	 */
	abstract boolean matchesExact(int start, String expected);

	/**
	 * Computes a 32-bit hash directly over the inclusive code-point slice
	 * {@code [start..stop]} when every code point is BMP ({@code 0..0xFFFF}),
	 * returning {@code hash & 0xFFFFFFFFL}, or {@code -1L} if any code point
	 * is outside the BMP. Caller guarantees {@code 0 <= start <= stop < size}.
	 */
	abstract long hashBmpSlice(int start, int stop);

	/**
	 * Advances {@code pos} while {@code pos < limit} and the code point at
	 * {@code pos} is an ASCII character whose bit is set in {@code (lo, hi)}.
	 */
	abstract int scanAsciiSelfLoop(int pos, int limit, long lo, long hi);

	static long packLeadingMaskResult(int c, int p, int lineDelta, int lineStartPos) {
		int indent = lineDelta == 0 ? 0 : (p - lineStartPos);
		if (((p >>> 28) | ((lineDelta | indent) >>> 14)) == 0) {
			return (((long) c) << 56) | (((long) indent) << 42) | (((long) lineDelta) << 28) | p;
		}
		return -1L;
	}

	/**
	 * Scans a leading run of low-ASCII ({@code 0..63}) characters matching
	 * {@code maskLo} starting at {@code pos}, fusing {@code \r\n} pairs in a
	 * single step whenever {@code '\n'} is also in {@code maskLo}.
	 *
	 * <p>Returns packed
	 * {@code (nextChar << 56) | (indent << 42) | (lineDelta << 28) | nextPos}
	 * ({@code >= 0L}, where {@code indent = nextPos - lineStartPos} is valid
	 * whenever {@code lineDelta > 0}) when terminated by an ASCII character
	 * {@code < 128} satisfying {@code nextChar != '\r' || crFree} within
	 * packed bounds, or {@code -1L} to fall back to the general DFA loop.</p>
	 *
	 * @param pos starting code-point index (caller verified {@code codePointAt(pos)} matches {@code maskLo})
	 * @param maskLo low-ASCII ({@code 0..63}) bitmask of skippable characters
	 * @param crFree {@code true} if terminating {@code '\r'} does not compete with the skip rule
	 * @return packed {@code (nextChar, indent, lineDelta, nextPos)} ({@code >= 0L}), or {@code -1L}
	 */
	long scanLeadingMask(int pos, long maskLo, boolean crFree) {
		final int limit = this.size;
		int p = pos;
		int c = codePointAt(p);
		int lineDelta = 0;
		int lineStartPos = 0;
		while (true) {
			p++;
			if (c <= '\r') {
				if (c == '\n') {
					lineDelta++;
					lineStartPos = p;
				}
				else if (c == '\r') {
					boolean crlf = p < limit && codePointAt(p) == '\n';
					if (!crlf || ((maskLo >>> '\n') & 1L) != 0L) {
						if (crlf) {
							p++;
						}
						lineDelta++;
						lineStartPos = p;
					}
				}
			}
			if (p >= limit) {
				return -1L;
			}
			c = codePointAt(p);
			if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
				return (c < 128 && (c != '\r' || crFree))
					? packLeadingMaskResult(c, p, lineDelta, lineStartPos)
					: -1L;
			}
		}
	}

	boolean supportsFlatScan() {
		return false;
	}

	final int laSlow(int i) {
		if (i < 0) {
			long offset = (long) position + i;
			return offset < 0L ? IntStream.EOF : codePointAt((int) offset);
		}
		if (i == 0) {
			return 0;
		}
		long offset = (long) position + i - 1L;
		return offset >= size ? IntStream.EOF : codePointAt((int) offset);
	}

	// Zero-copy BMP String-backed storage (no high surrogates).
	static final class CodePointStringCharStream extends CodePointCharStream {
		final String str;

		CodePointStringCharStream(int remaining, String name, String str) {
			super(remaining, name);
			this.str = str;
		}

		@Override
		boolean supportsFlatScan() {
			return true;
		}

		@Override
		/**
		 * Returns the UTF-16 text of code points {@code start} through {@code stop}.
		 * @param start inclusive start index
		 * @param stop inclusive stop index
		 * @return the text
		 * @throws StringIndexOutOfBoundsException when the computed slice is outside the string
		 */
		public String getText(int start, int stop) {
			int startIdx = Math.min(start, size);
			int len = computeTextLength(start, stop, startIdx, size);
			if (startIdx < 0 || len < 0 || startIdx > size - len) {
				throw new StringIndexOutOfBoundsException("start=" + startIdx + ", len=" + len);
			}
			if (len == 0) {
				return "";
			}
			if (len == 1) {
				char c = str.charAt(startIdx);
				return c < 128 ? ASCII_STRINGS[c] : str.substring(startIdx, startIdx + 1);
			}
			if (len == 2 && str.charAt(startIdx) == '\r' && str.charAt(startIdx + 1) == '\n') {
				return CRLF;
			}
			return str.substring(startIdx, startIdx + len);
		}

		@Override
		/**
		 * Returns the code unit at lookahead {@code i}. {@code 1} is the current position.
		 * @param i lookahead offset
		 * @return the code unit, or {@link IntStream#EOF}
		 */
		public int LA(int i) {
			if (i == 1) {
				int p = position;
				return p < size ? str.charAt(p) : IntStream.EOF;
			}
			return laSlow(i);
		}

		@Override
		int codePointAt(int index) {
			return str.charAt(index);
		}

		@Override
		int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
			final String s = this.str;
			while (pos < limit) {
				int c = s.charAt(pos);
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					break;
				}
				pos++;
			}
			return pos;
		}

		@Override
		long scanLeadingMask(int pos, long maskLo, boolean crFree) {
			final String s = this.str;
			final int limit = this.size;
			int p = pos;
			int c = s.charAt(p);
			int lineDelta = 0;
			int lineStartPos = 0;
			while (true) {
				p++;
				if (c <= '\r') {
					if (c == '\n') {
						lineDelta++;
						lineStartPos = p;
					}
					else if (c == '\r') {
						boolean crlf = p < limit && s.charAt(p) == '\n';
						if (!crlf || ((maskLo >>> '\n') & 1L) != 0L) {
							if (crlf) {
								p++;
							}
							lineDelta++;
							lineStartPos = p;
						}
					}
				}
				if (p >= limit) {
					return -1L;
				}
				c = s.charAt(p);
				if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
					return (c < 128 && (c != '\r' || crFree))
						? packLeadingMaskResult(c, p, lineDelta, lineStartPos)
						: -1L;
				}
			}
		}

		@Override
		int matchFast(Lexer recog, org.antlr.v4.runtime.atn.LexerATNSimulator interp, int keepChannel, org.antlr.v4.runtime.dfa.DFAState ds0) {
			return CodePointLexerRunner.execString(recog, this, str, interp, keepChannel, ds0);
		}

		@Override
		boolean matchesExact(int start, String expected) {
			return str.regionMatches(start, expected, 0, expected.length());
		}

		@Override
		long hashBmpSlice(int start, int stop) {
			final String s = this.str;
			int h = 0;
			for (int i = start; i <= stop; i++) {
				h = 31 * h + s.charAt(i);
			}
			return h & 0xFFFFFFFFL;
		}

		@Override
		Object getInternalStorage() {
			final int len = size;
			boolean nonLatin1 = false;
			for (int i = 0; i < len; i++) {
				char c = str.charAt(i);
				if ((c & 0xFC00) == 0xD800) {
					int[] cp = new int[len];
					for (int j = 0; j < len; j++) {
						cp[j] = str.charAt(j);
					}
					return cp;
				}
				if ((c & 0xFF00) != 0) {
					nonLatin1 = true;
				}
			}
			if (nonLatin1) {
				return str.toCharArray();
			}
			byte[] bytes = new byte[len];
			for (int i = 0; i < len; i++) {
				bytes[i] = (byte) str.charAt(i);
			}
			return bytes;
		}
	}

	// 8-bit storage for code points <= U+00FF.
	static final class CodePoint8BitCharStream extends CodePointCharStream {
		final byte[] byteArray;

		CodePoint8BitCharStream(int position, int remaining, String name, byte[] byteArray, int arrayOffset) {
			super(position, remaining, name);
			assert arrayOffset == 0;
			this.byteArray = byteArray;
		}

		@Override
		boolean supportsFlatScan() {
			return true;
		}

		@Override
		/**
		 * Returns the Latin-1 text of code points {@code start} through {@code stop}.
		 * @param start inclusive start index
		 * @param stop inclusive stop index
		 * @return the text
		 * @throws StringIndexOutOfBoundsException when the computed slice is outside the array
		 */
		public String getText(int start, int stop) {
			int startIdx = Math.min(start, size);
			int len = computeTextLength(start, stop, startIdx, size);
			if (startIdx < 0 || len < 0 || startIdx > byteArray.length - len) {
				throw new StringIndexOutOfBoundsException("start=" + startIdx + ", len=" + len);
			}
			if (len == 0) {
				return "";
			}
			if (len == 1) {
				int b = byteArray[startIdx] & 0xFF;
				return b < 128 ? ASCII_STRINGS[b] : String.valueOf((char) b);
			}
			if (len == 2 && byteArray[startIdx] == '\r' && byteArray[startIdx + 1] == '\n') {
				return CRLF;
			}
			if (COMPACT_STRINGS_JVM) {
				return new String(byteArray, startIdx, len, StandardCharsets.ISO_8859_1);
			}
			// Direct Latin-1 widening avoids JDK 8 ISO_8859_1$Decoder allocation
			// in String(byte[], int, int, Charset).
			char[] chars = new char[len];
			for (int i = 0; i < len; i++) {
				chars[i] = (char) (byteArray[startIdx + i] & 0xFF);
			}
			return new String(chars);
		}

		@Override
		/**
		 * Returns the code point at lookahead {@code i}, masked to 8 bits for {@code LA(1)}.
		 * @param i lookahead offset
		 * @return the code point, or {@link IntStream#EOF}
		 */
		public int LA(int i) {
			// PERF: Keep LA(1) compact for HotSpot inlining; outline non-1 lookahead.
			if (i == 1) {
				int p = position;
				return p < size ? byteArray[p] & 0xFF : IntStream.EOF;
			}
			return laSlow(i);
		}

		@Override
		int codePointAt(int index) {
			return byteArray[index] & 0xFF;
		}

		@Override
		int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
			final byte[] arr = this.byteArray;
			while (pos < limit) {
				int c = arr[pos];
				if (c < 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					break;
				}
				pos++;
			}
			return pos;
		}

		@Override
		long scanLeadingMask(int pos, long maskLo, boolean crFree) {
			final byte[] arr = this.byteArray;
			final int limit = this.size;
			int p = pos;
			int c = arr[p] & 0xFF;
			int lineDelta = 0;
			int lineStartPos = 0;
			while (true) {
				p++;
				if (c <= '\r') {
					if (c == '\n') {
						lineDelta++;
						lineStartPos = p;
					}
					else if (c == '\r') {
						boolean crlf = p < limit && arr[p] == '\n';
						if (!crlf || ((maskLo >>> '\n') & 1L) != 0L) {
							if (crlf) {
								p++;
							}
							lineDelta++;
							lineStartPos = p;
						}
					}
				}
				if (p >= limit) {
					return -1L;
				}
				c = arr[p] & 0xFF;
				if (c >= 64 || ((maskLo >>> c) & 1L) == 0L) {
					return (c < 128 && (c != '\r' || crFree))
						? packLeadingMaskResult(c, p, lineDelta, lineStartPos)
						: -1L;
				}
			}
		}

		@Override
		boolean matchesExact(int start, String expected) {
			int len = expected.length();
			if (start < 0 || len > size - start) {
				return false;
			}
			final byte[] arr = this.byteArray;
			for (int i = 0; i < len; i++) {
				if ((arr[start + i] & 0xFF) != expected.charAt(i)) {
					return false;
				}
			}
			return true;
		}

		@Override
		long hashBmpSlice(int start, int stop) {
			final byte[] arr = this.byteArray;
			int h = 0;
			for (int i = start; i <= stop; i++) {
				h = 31 * h + (arr[i] & 0xFF);
			}
			return h & 0xFFFFFFFFL;
		}

		@Override
		Object getInternalStorage() {
			return byteArray;
		}
	}

	// 16-bit internal storage for code points between U+0100 and U+FFFF.
	static final class CodePoint16BitCharStream extends CodePointCharStream {
		final char[] charArray;

		CodePoint16BitCharStream(int position, int remaining, String name, char[] charArray, int arrayOffset) {
			super(position, remaining, name);
			this.charArray = charArray;
			assert arrayOffset == 0;
		}

		@Override
		/**
		 * Returns the UTF-16 text of code points {@code start} through {@code stop}.
		 * This storage has no surrogate pairs.
		 * @param start inclusive start index
		 * @param stop inclusive stop index
		 * @return the text
		 */
		public String getText(int start, int stop) {
			int startIdx = Math.min(start, size);
			int len = computeTextLength(start, stop, startIdx, size);
			if (startIdx >= 0 && len >= 0 && startIdx <= charArray.length - len) {
				if (len == 0) {
					return "";
				}
				if (len == 1) {
					char c = charArray[startIdx];
					if (c < 128) {
						return ASCII_STRINGS[c];
					}
				}
				else if (len == 2 && charArray[startIdx] == '\r' && charArray[startIdx + 1] == '\n') {
					return CRLF;
				}
			}

			// No surrogates exist in this array (supplementary code points use 32-bit storage).
			return new String(charArray, startIdx, len);
		}

		@Override
		/**
		 * Returns the code unit at lookahead {@code i}. {@code 1} is the current position.
		 * @param i lookahead offset
		 * @return the code unit, or {@link IntStream#EOF}
		 */
		public int LA(int i) {
			if (i == 1) {
				int p = position;
				return p < size ? charArray[p] : IntStream.EOF;
			}
			return laSlow(i);
		}

		@Override
		int codePointAt(int index) {
			return charArray[index];
		}

		@Override
		int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
			final char[] arr = this.charArray;
			while (pos < limit) {
				int c = arr[pos];
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					break;
				}
				pos++;
			}
			return pos;
		}

		@Override
		boolean matchesExact(int start, String expected) {
			int len = expected.length();
			if (start < 0 || len > size - start) {
				return false;
			}
			final char[] arr = this.charArray;
			for (int i = 0; i < len; i++) {
				if (arr[start + i] != expected.charAt(i)) {
					return false;
				}
			}
			return true;
		}

		@Override
		long hashBmpSlice(int start, int stop) {
			final char[] arr = this.charArray;
			int h = 0;
			for (int i = start; i <= stop; i++) {
				h = 31 * h + arr[i];
			}
			return h & 0xFFFFFFFFL;
		}

		@Override
		Object getInternalStorage() {
			return charArray;
		}
	}

	// 32-bit internal storage for code points between U+10000 and U+10FFFF.
	static final class CodePoint32BitCharStream extends CodePointCharStream {
		final int[] intArray;

		CodePoint32BitCharStream(int position, int remaining, String name, int[] intArray, int arrayOffset) {
			super(position, remaining, name);
			this.intArray = intArray;
			assert arrayOffset == 0;
		}

		@Override
		/**
		 * Returns the UTF-16 text of code points {@code start} through {@code stop}.
		 * @param start inclusive start index
		 * @param stop inclusive stop index
		 * @return the text
		 */
		public String getText(int start, int stop) {
			int startIdx = Math.min(start, size);
			int len = computeTextLength(start, stop, startIdx, size);

			// Note that we pass the int[] code points to the String constructor --
			// this is supported, and the constructor will convert to UTF-16 internally.
			return new String(intArray, startIdx, len);
		}

		@Override
		/**
		 * Returns the code point at lookahead {@code i}. {@code 1} is the current position.
		 * @param i lookahead offset
		 * @return the code point, or {@link IntStream#EOF}
		 */
		public int LA(int i) {
			if (i == 1) {
				return position < size ? intArray[position] : IntStream.EOF;
			}
			return laSlow(i);
		}

		@Override
		int codePointAt(int index) {
			return intArray[index];
		}

		@Override
		int scanAsciiSelfLoop(int pos, int limit, long lo, long hi) {
			final int[] arr = this.intArray;
			while (pos < limit) {
				int c = arr[pos];
				if ((c & ~0x7F) != 0 || (((c < 64 ? lo : hi) >>> c) & 1L) == 0L) {
					break;
				}
				pos++;
			}
			return pos;
		}

		@Override
		boolean matchesExact(int start, String expected) {
			if (start < 0 || start > size) {
				return false;
			}
			final int[] arr = this.intArray;
			final int utf16Len = expected.length();
			int pos = start;
			int i = 0;
			while (i < utf16Len) {
				if (pos >= size) {
					return false;
				}
				int cp = Character.codePointAt(expected, i);
				if (arr[pos++] != cp) {
					return false;
				}
				i += Character.charCount(cp);
			}
			return true;
		}

		@Override
		long hashBmpSlice(int start, int stop) {
			final int[] arr = this.intArray;
			int h = 0;
			for (int i = start; i <= stop; i++) {
				int c = arr[i];
				if ((c & ~0xFFFF) != 0) {
					return -1L;
				}
				h = 31 * h + c;
			}
			return h & 0xFFFFFFFFL;
		}

		@Override
		Object getInternalStorage() {
			return intArray;
		}
	}
}
