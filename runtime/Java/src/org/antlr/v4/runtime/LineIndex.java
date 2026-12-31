/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Lazily constructed per-stream line-start offset index backing bit-63
 * line-free packed tokens in {@link TokenList}.
 *
 * <p>Allocated at most once per {@link TokenList} only when a packed line-free
 * token is materialized or a non-EOF slow fallback needs exact coordinates.
 * Matches {@link org.antlr.v4.runtime.atn.LexerATNSimulator#consume(CharStream, int)}
 * line-break semantics exactly: every {@code '\n'} starts a new line at
 * {@code i + 1}, and a {@code '\r'} starts a new line at {@code i + 1} iff it
 * is not immediately followed by {@code '\n'} (so {@code "\r\n"} increments
 * line once after {@code '\n'}, leaving {@code '\r'} and {@code '\n'} on the
 * preceding line).</p>
 *
 * <p>Uses {@link String#indexOf(int, int)} (SIMD-accelerated on JDK 17/25) for
 * {@link CodePointCharStream.CodePointStringCharStream}, tight {@code size}-bounded
 * byte scanning for {@link CodePointCharStream.CodePoint8BitCharStream}, and a
 * 1-entry monotonic cursor with binary-search fallback for {@code O(1)}
 * amortized sequential token materialization.</p>
 */
final class LineIndex {

	private static final int INITIAL_CAPACITY = 64;

	private final int[] lineStarts;
	private final int lineCount;
	private int lastLineIdx;

	private LineIndex(@NotNull int[] lineStarts, int lineCount) {
		this.lineStarts = lineStarts;
		this.lineCount = lineCount;
	}

	/**
	 * Builds a {@link LineIndex} over the full code-point contents of
	 * {@code stream}.
	 *
	 * @param stream source character stream
	 * @return newly constructed line-start index
	 */
	@NotNull
	static LineIndex build(@NotNull CharStream stream) {
		if (stream instanceof CodePointCharStream.CodePointStringCharStream) {
			CodePointCharStream.CodePointStringCharStream cs =
				(CodePointCharStream.CodePointStringCharStream) stream;
			return buildFromString(cs.str, cs.size);
		}
		if (stream instanceof CodePointCharStream.CodePoint8BitCharStream) {
			CodePointCharStream.CodePoint8BitCharStream bs =
				(CodePointCharStream.CodePoint8BitCharStream) stream;
			return buildFromBytes(bs.byteArray, bs.size);
		}
		if (stream instanceof CodePointCharStream) {
			return buildFromCodePoints((CodePointCharStream) stream);
		}
		return buildFromGenericStream(stream);
	}

	@NotNull
	private static LineIndex buildFromString(@NotNull String str, int limit) {
		int[] starts = new int[initialCapacityFor(limit)];
		int count = 1;
		int nextCr = str.indexOf('\r');
		if (nextCr < 0 || nextCr >= limit) {
			int p = str.indexOf('\n');
			while (p >= 0 && p < limit) {
				if (count == starts.length) {
					starts = growStarts(starts);
				}
				starts[count++] = p + 1;
				int next = p + 1;
				p = next < limit ? str.indexOf('\n', next) : -1;
			}
			return new LineIndex(starts, count);
		}
		int nextLf = str.indexOf('\n');
		if (nextLf >= limit) {
			nextLf = -1;
		}
		while (nextLf >= 0 || nextCr >= 0) {
			if (count == starts.length) {
				starts = growStarts(starts);
			}
			if (nextLf >= 0 && (nextCr < 0 || nextLf < nextCr)) {
				starts[count++] = nextLf + 1;
				int next = nextLf + 1;
				nextLf = next < limit ? str.indexOf('\n', next) : -1;
				if (nextLf >= limit) {
					nextLf = -1;
				}
			}
			else if (nextCr + 1 == nextLf) {
				starts[count++] = nextLf + 1;
				int next = nextLf + 1;
				nextLf = next < limit ? str.indexOf('\n', next) : -1;
				nextCr = next < limit ? str.indexOf('\r', next) : -1;
				if (nextLf >= limit) {
					nextLf = -1;
				}
				if (nextCr >= limit) {
					nextCr = -1;
				}
			}
			else {
				starts[count++] = nextCr + 1;
				int next = nextCr + 1;
				nextCr = next < limit ? str.indexOf('\r', next) : -1;
				if (nextCr >= limit) {
					nextCr = -1;
				}
			}
		}
		return new LineIndex(starts, count);
	}

	@NotNull
	private static LineIndex buildFromBytes(@NotNull byte[] data, int limit) {
		int[] starts = new int[initialCapacityFor(limit)];
		int count = 1;
		for (int i = 0; i < limit; i++) {
			byte b = data[i];
			if (b == '\n') {
				if (count == starts.length) {
					starts = growStarts(starts);
				}
				starts[count++] = i + 1;
			}
			else if (b == '\r') {
				if (i + 1 < limit && data[i + 1] == '\n') {
					i++;
				}
				if (count == starts.length) {
					starts = growStarts(starts);
				}
				starts[count++] = i + 1;
			}
		}
		return new LineIndex(starts, count);
	}

	@NotNull
	private static LineIndex buildFromCodePoints(@NotNull CodePointCharStream stream) {
		final int limit = stream.size;
		int[] starts = new int[initialCapacityFor(limit)];
		int count = 1;
		for (int i = 0; i < limit; i++) {
			int c = stream.codePointAt(i);
			if (c == '\n') {
				if (count == starts.length) {
					starts = growStarts(starts);
				}
				starts[count++] = i + 1;
			}
			else if (c == '\r') {
				if (i + 1 < limit && stream.codePointAt(i + 1) == '\n') {
					i++;
				}
				if (count == starts.length) {
					starts = growStarts(starts);
				}
				starts[count++] = i + 1;
			}
		}
		return new LineIndex(starts, count);
	}

	@NotNull
	private static LineIndex buildFromGenericStream(@NotNull CharStream stream) {
		final int limit = stream.size();
		if (limit <= 0) {
			return new LineIndex(new int[] { 0 }, 1);
		}
		int[] starts = new int[initialCapacityFor(limit)];
		int count = 1;
		final int savedIndex = stream.index();
		final int mark = stream.mark();
		try {
			stream.seek(0);
			for (int i = 0; i < limit; i++) {
				int c = stream.LA(1);
				if (c == IntStream.EOF) {
					break;
				}
				stream.consume();
				if (c == '\n') {
					if (count == starts.length) {
						starts = growStarts(starts);
					}
					starts[count++] = i + 1;
				}
				else if (c == '\r') {
					if (i + 1 < limit && stream.LA(1) == '\n') {
						stream.consume();
						i++;
					}
					if (count == starts.length) {
						starts = growStarts(starts);
					}
					starts[count++] = i + 1;
				}
			}
		}
		finally {
			stream.seek(savedIndex);
			stream.release(mark);
		}
		return new LineIndex(starts, count);
	}

	private static int[] growStarts(int[] starts) {
		int len = starts.length;
		int next = len >= (Integer.MAX_VALUE >>> 1) ? Integer.MAX_VALUE : (len << 1);
		if (next <= len) {
			throw new OutOfMemoryError("LineIndex capacity overflow");
		}
		return Arrays.copyOf(starts, next);
	}

	private static int initialCapacityFor(int limit) {
		int est = (limit >>> 5) + 8;
		if (est <= INITIAL_CAPACITY) {
			return INITIAL_CAPACITY;
		}
		return Math.min(est, 16384);
	}

	/**
	 * Resolves the 1-based line number and 0-based column for {@code charIndex},
	 * packed as {@code (((long) line) << 32) | (charPositionInLine & 0xFFFFFFFFL)}.
	 *
	 * @param charIndex 0-based character index in the stream
	 * @return packed {@code (line, charPositionInLine)} coordinate
	 */
	long lineAndCharPos(int charIndex) {
		if (charIndex <= 0) {
			return 1L << 32;
		}
		final int[] starts = this.lineStarts;
		final int n = this.lineCount;
		int idx = this.lastLineIdx;
		int lo = 0;
		int hi = n - 1;
		if (charIndex >= starts[idx]) {
			int next = idx + 1;
			if (next >= n || charIndex < starts[next]) {
				return (((long) (idx + 1)) << 32) | ((charIndex - starts[idx]) & 0xFFFFFFFFL);
			}
			int afterNext = next + 1;
			if (afterNext >= n || charIndex < starts[afterNext]) {
				this.lastLineIdx = next;
				return (((long) (next + 1)) << 32) | ((charIndex - starts[next]) & 0xFFFFFFFFL);
			}
			lo = afterNext;
		}
		else {
			hi = idx - 1;
		}
		while (lo < hi) {
			int mid = (lo + hi + 1) >>> 1;
			if (starts[mid] <= charIndex) {
				lo = mid;
			}
			else {
				hi = mid - 1;
			}
		}
		this.lastLineIdx = lo;
		return (((long) (lo + 1)) << 32) | ((charIndex - starts[lo]) & 0xFFFFFFFFL);
	}

	/**
	 * Thread-safe stateless variant of {@link #lineAndCharPos(int)} performing
	 * a pure binary search over immutable {@link #lineStarts} without mutating
	 * {@link #lastLineIdx}.
	 *
	 * @param charIndex 0-based character index in the stream
	 * @return packed {@code (line, charPositionInLine)} coordinate
	 */
	long lineAndCharPosStateless(int charIndex) {
		if (charIndex <= 0) {
			return 1L << 32;
		}
		final int[] starts = this.lineStarts;
		int lo = 0;
		int hi = this.lineCount - 1;
		while (lo < hi) {
			int mid = (lo + hi + 1) >>> 1;
			if (starts[mid] <= charIndex) {
				lo = mid;
			}
			else {
				hi = mid - 1;
			}
		}
		return (((long) (lo + 1)) << 32) | ((charIndex - starts[lo]) & 0xFFFFFFFFL);
	}
}
