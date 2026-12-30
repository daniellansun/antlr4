/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Structural delimiter pairing and block-anchor bitset metadata derived from a
 * {@link Vocabulary} for {@link ResilientErrorStrategy}.
 *
 * <p>Instances are cached per {@link Vocabulary} identity and {@code maxTok} in
 * a bounded 16-slot lock-free weak table so repeated parser error recovery avoids
 * rebuilding delimiter maps without pinning unloaded grammar vocabularies.</p>
 *
 * @since 4.13.2.21
 */
final class StructuralTokens {
	private static final int CACHE_SIZE = 16;
	private static final AtomicReferenceArray<CacheEntry> CACHE =
		new AtomicReferenceArray<CacheEntry>(CACHE_SIZE);

	private static final class CacheEntry {
		final WeakReference<Vocabulary> vocabRef;
		final int maxTok;
		final StructuralTokens tokens;

		CacheEntry(@NotNull Vocabulary vocab, int maxTok, @NotNull StructuralTokens tokens) {
			this.vocabRef = new WeakReference<Vocabulary>(vocab);
			this.maxTok = maxTok;
			this.tokens = tokens;
		}
	}

	private final long[] anchorBits;
	private final long[] openerBits;
	private final long[] closerBits;
	private final int[] closerForOpener;
	private final int[] openerForCloser;
	private final int maxTok;

	private StructuralTokens(long[] anchorBits, long[] openerBits, long[] closerBits,
							 int[] closerForOpener, int[] openerForCloser, int maxTok) {
		this.anchorBits = anchorBits;
		this.openerBits = openerBits;
		this.closerBits = closerBits;
		this.closerForOpener = closerForOpener;
		this.openerForCloser = openerForCloser;
		this.maxTok = maxTok;
	}

	/**
	 * Returns cached {@link StructuralTokens} for {@code (vocab, maxTokenType)},
	 * deriving and publishing a new entry atomically on a cache miss.
	 */
	@NotNull
	static StructuralTokens getCached(@NotNull Vocabulary vocab, int maxTokenType) {
		int maxTok = Math.max(0, maxTokenType);
		int h = System.identityHashCode(vocab) ^ (maxTok * 0x9E3779B9);
		h ^= (h >>> 16);
		int slot = h & (CACHE_SIZE - 1);
		CacheEntry entry = CACHE.get(slot);
		if (entry != null && entry.maxTok == maxTok && entry.vocabRef.get() == vocab) {
			return entry.tokens;
		}
		StructuralTokens built = fromVocabulary(vocab, maxTok);
		CACHE.set(slot, new CacheEntry(vocab, maxTok, built));
		return built;
	}

	/**
	 * Derives fresh structural delimiter and anchor bitsets directly from {@code vocab}.
	 */
	@NotNull
	static StructuralTokens fromVocabulary(@Nullable Vocabulary vocab, int maxTokenType) {
		int vocabMax = vocab != null ? Math.max(0, vocab.getMaxTokenType()) : 0;
		int maxTok = Math.min(Math.min(Math.max(0, maxTokenType), vocabMax), 0xFFFF);
		int words = ((maxTok + 1) >>> 6) + 1;
		long[] anchors = new long[words];
		long[] openers = new long[words];
		long[] closers = new long[words];
		int[] closerFor = new int[maxTok + 1];
		int[] openerFor = new int[maxTok + 1];
		int lParen = Token.INVALID_TYPE;
		int rParen = Token.INVALID_TYPE;
		int lBrace = Token.INVALID_TYPE;
		int rBrace = Token.INVALID_TYPE;
		int lBrack = Token.INVALID_TYPE;
		int rBrack = Token.INVALID_TYPE;
		if (vocab != null) {
			for (int t = Token.MIN_USER_TOKEN_TYPE; t <= maxTok; t++) {
				String lit = vocab.getLiteralName(t);
				if (lit == null || lit.length() < 3 || lit.charAt(0) != '\'' || lit.charAt(lit.length() - 1) != '\'') {
					continue;
				}
				int len = lit.length();
				if (len == 3) {
					char ch = lit.charAt(1);
					switch (ch) {
					case '(':
						if (lParen == Token.INVALID_TYPE) lParen = t;
						break;
					case ')':
						if (rParen == Token.INVALID_TYPE) rParen = t;
						break;
					case '{':
						if (lBrace == Token.INVALID_TYPE) lBrace = t;
						break;
					case '}':
						if (rBrace == Token.INVALID_TYPE) rBrace = t;
						break;
					case '[':
						if (lBrack == Token.INVALID_TYPE) lBrack = t;
						break;
					case ']':
						if (rBrack == Token.INVALID_TYPE) rBrack = t;
						break;
					case ';':
						anchors[t >>> 6] |= 1L << t;
						break;
					default:
						break;
					}
				}
				else if (isStructuralAnchorLiteral(lit.substring(1, len - 1))) {
					anchors[t >>> 6] |= 1L << t;
				}
			}
		}
		pairDelimiters(lParen, rParen, openers, closers, closerFor, openerFor);
		pairDelimiters(lBrace, rBrace, openers, closers, closerFor, openerFor);
		pairDelimiters(lBrack, rBrack, openers, closers, closerFor, openerFor);
		return new StructuralTokens(anchors, openers, closers, closerFor, openerFor, maxTok);
	}

	private static void pairDelimiters(int open, int close, long[] openers, long[] closers,
									   int[] closerFor, int[] openerFor) {
		if (open > 0 && close > 0) {
			openers[open >>> 6] |= 1L << open;
			closers[close >>> 6] |= 1L << close;
			closerFor[open] = close;
			openerFor[close] = open;
		}
	}

	private static boolean isStructuralAnchorLiteral(String raw) {
		return "then".equals(raw) || "else".equals(raw)
			|| "elif".equals(raw) || "elsif".equals(raw) || "elseif".equals(raw)
			|| "end".equals(raw) || "catch".equals(raw) || "finally".equals(raw)
			|| "do".equals(raw) || "fi".equals(raw) || "done".equals(raw);
	}

	/** Returns {@code true} if {@code tokenType} is a recognized block-anchor keyword or semicolon. */
	boolean isAnchor(int tokenType) {
		return tokenType >= 1 && tokenType <= maxTok
			&& (anchorBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/** Returns {@code true} if {@code tokenType} is a paired opening delimiter. */
	boolean isOpener(int tokenType) {
		return tokenType >= 1 && tokenType <= maxTok
			&& (openerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/** Returns {@code true} if {@code tokenType} is a paired closing delimiter. */
	boolean isCloser(int tokenType) {
		return tokenType >= 1 && tokenType <= maxTok
			&& (closerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/** Returns the matching closing delimiter token type for {@code openerType}, or {@link Token#INVALID_TYPE}. */
	int matchingCloser(int openerType) {
		return (openerType >= 1 && openerType <= maxTok) ? closerForOpener[openerType] : Token.INVALID_TYPE;
	}

	/** Returns the matching opening delimiter token type for {@code closerType}, or {@link Token#INVALID_TYPE}. */
	int matchingOpener(int closerType) {
		return (closerType >= 1 && closerType <= maxTok) ? openerForCloser[closerType] : Token.INVALID_TYPE;
	}
}
