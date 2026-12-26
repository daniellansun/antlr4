/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import java.util.Arrays;

/**
 * Opt-in, per-parse cache that hands out shared {@link String} instances for
 * short, repeated token texts such as identifiers, so AST builders and visitors
 * that call {@code getText()} on every terminal stop allocating a fresh copy
 * per occurrence.
 *
 * <p>The cache is a bounded, power-of-two, two-way set-associative
 * {@code String[]} table. A lookup hashes the token's code points straight out
 * of the {@link CodePointCharStream} storage and confirms a candidate with a
 * read-only exact comparison, so a hit allocates nothing and a returned
 * string is always {@link String#equals equal} to the text the token would
 * report itself. Texts longer than {@link #getMaxLength()} code points, texts
 * containing supplementary code points, and tokens that do not index into a
 * {@link CodePointCharStream} bypass the table.</p>
 *
 * <p>This class is a standalone helper. It is never installed as a
 * {@link TokenFactory} (installing one would disable the lexer's
 * {@link CommonTokenFactory#DEFAULT} fast paths), and it costs nothing while
 * lexing or parsing. Instances are <em>not</em> thread-safe: create one per
 * parse or per thread and let it be garbage collected with the parse
 * results.</p>
 *
 * @since 4.13.2.25
 */
public final class TokenTextCache {
	/**
	 * Default number of table slots ({@value}).
	 *
	 * @since 4.13.2.25
	 */
	public static final int DEFAULT_CAPACITY = 1024;

	/**
	 * Default and maximum cached text length in code points ({@value}).
	 *
	 * @since 4.13.2.25
	 */
	public static final int MAX_LENGTH = 32;

	/** Smallest table size accepted by {@link #TokenTextCache(int, int)}. */
	static final int MIN_CAPACITY = 512;

	/** Largest table size accepted by {@link #TokenTextCache(int, int)}. */
	static final int MAX_CAPACITY = 2048;

	/** Fibonacci hashing multiplier (2^32 divided by the golden ratio). */
	private static final int HASH_MULTIPLIER = 0x9E3779B9;

	/**
	 * Slots are paired into two-way buckets: {@code table[2b]} holds the most
	 * recently used text of bucket {@code b} and {@code table[2b + 1]} the
	 * other one.
	 */
	private final String[] table;
	private final int bucketShift;
	private final int maxLength;

	/**
	 * Creates a cache with {@link #DEFAULT_CAPACITY} slots that caches texts of
	 * up to {@link #MAX_LENGTH} code points.
	 *
	 * @since 4.13.2.25
	 */
	public TokenTextCache() {
		this(DEFAULT_CAPACITY, MAX_LENGTH);
	}

	/**
	 * Creates a cache with the given table size and text-length limit.
	 *
	 * @param capacity requested number of slots, rounded up to a power of two
	 * and clamped to {@code 512..2048}
	 * @param maxLength longest text (in code points) to cache, clamped to
	 * {@code 1..}{@value #MAX_LENGTH}
	 * @throws IllegalArgumentException if {@code capacity} or
	 * {@code maxLength} is not positive
	 * @since 4.13.2.25
	 */
	public TokenTextCache(int capacity, int maxLength) {
		if (capacity <= 0) {
			throw new IllegalArgumentException("capacity must be positive: " + capacity);
		}
		if (maxLength <= 0) {
			throw new IllegalArgumentException("maxLength must be positive: " + maxLength);
		}
		int slots = Math.min(MAX_CAPACITY, Math.max(MIN_CAPACITY, capacity));
		slots = Integer.highestOneBit(slots - 1) << 1;
		this.table = new String[slots];
		this.bucketShift = 32 - Integer.numberOfTrailingZeros(slots >>> 1);
		this.maxLength = Math.min(maxLength, MAX_LENGTH);
	}

	/**
	 * Returns the number of slots in the table.
	 *
	 * @return the table capacity (a power of two in {@code 512..2048})
	 * @since 4.13.2.25
	 */
	public int getCapacity() {
		return table.length;
	}

	/**
	 * Returns the longest text, in code points, this cache stores.
	 *
	 * @return the maximum cached text length
	 * @since 4.13.2.25
	 */
	public int getMaxLength() {
		return maxLength;
	}

	/**
	 * Removes every cached text.
	 *
	 * @since 4.13.2.25
	 */
	public void clear() {
		Arrays.fill(table, null);
	}

	/**
	 * Returns the text of {@code token}, reusing a cached instance when
	 * possible.
	 *
	 * <p>The result always equals {@code token.getText()}. Explicit token text
	 * (from {@link WritableToken#setText}) is returned as-is. Text of a plain
	 * {@link CommonToken} indexing into a {@link CodePointCharStream} is served
	 * from the ATN-proved fixed literal or the cache. Every other token is
	 * delegated to {@link Token#getText()}.</p>
	 *
	 * @param token the token, or {@code null}
	 * @return the token text, or {@code null} if {@code token} is {@code null}
	 * or has no text
	 * @since 4.13.2.25
	 */
	public String getText(Token token) {
		if (token == null) {
			return null;
		}
		if (token.getClass() == CommonToken.class) {
			CommonToken ct = (CommonToken) token;
			if (ct.text != null) {
				return ct.text;
			}
			CharStream input = ct.getInputStream();
			if (input instanceof CodePointCharStream) {
				CodePointCharStream cs = (CodePointCharStream) input;
				int start = ct.start;
				int stop = ct.stop;
				if (start >= 0 && stop >= start && stop < cs.size) {
					String literal = CommonToken.fixedLiteral(ct.getTokenSource(), ct.type, cs, start, stop);
					return literal != null ? literal : getText(cs, start, stop);
				}
			}
		}
		return token.getText();
	}

	/**
	 * Returns {@code input.getText(start, stop)}, reusing a cached instance
	 * when the same text was returned before.
	 *
	 * <p>Ranges that are empty, out of bounds, longer than
	 * {@link #getMaxLength()} code points, or that contain a supplementary
	 * code point are delegated to {@link CodePointCharStream#getText(int, int)}
	 * unchanged (including its exceptions).</p>
	 *
	 * @param input the character stream
	 * @param start the first code-point index (inclusive)
	 * @param stop the last code-point index (inclusive)
	 * @return the text of the range
	 * @since 4.13.2.25
	 */
	public String getText(CodePointCharStream input, int start, int stop) {
		if (start < 0 || stop < start || stop >= input.size || stop - start >= maxLength) {
			return input.getText(start, stop);
		}
		if (start == stop) {
			int c = input.codePointAt(start);
			if ((c & ~0x7F) == 0) {
				return CodePointCharStream.ASCII_STRINGS[c];
			}
			if ((c & ~0xFFFF) != 0) {
				return input.getText(start, stop);
			}
			return lookup(input, start, stop, c);
		}
		long h = input.hashBmpSlice(start, stop);
		if (h < 0L) {
			return input.getText(start, stop);
		}
		return lookup(input, start, stop, (int) h);
	}

	/**
	 * Probes the two-way bucket for {@code hash}, promoting a hit to the most
	 * recently used slot, or inserts a freshly sliced text and evicts the
	 * least recently used one.
	 */
	private String lookup(CodePointCharStream input, int start, int stop, int hash) {
		final String[] t = table;
		final int len = stop - start + 1;
		final int slot = ((hash * HASH_MULTIPLIER) >>> bucketShift) << 1;
		String first = t[slot];
		if (first != null && first.length() == len && input.matchesExact(start, first)) {
			return first;
		}
		String second = t[slot + 1];
		if (second != null && second.length() == len && input.matchesExact(start, second)) {
			t[slot + 1] = first;
			t[slot] = second;
			return second;
		}
		String text = input.getText(start, stop);
		t[slot + 1] = first;
		t[slot] = text;
		return text;
	}
}
