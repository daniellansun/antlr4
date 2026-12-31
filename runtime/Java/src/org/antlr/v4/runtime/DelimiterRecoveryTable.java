/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Immutable structural delimiter, anchor, panic-stop, and edit-cost table used
 * by {@link ResilientErrorStrategy} and {@link BoundedRepairErrorStrategy}.
 *
 * <p>Generalizes the built-in {@code ()}, {@code {}}, {@code []} pairs and
 * semicolon/keyword anchors into arbitrary language-specific delimiters (such
 * as {@code begin}/{@code end}, {@code do}/{@code done}, or
 * {@code INDENT}/{@code DEDENT}), panic-stop anchors that halt balanced
 * panic resynchronization at nesting depth 0, and strictly positive per-token
 * insert/delete costs for bounded minimum-cost repair search.</p>
 *
 * @since 4.13.2.25
 */
public final class DelimiterRecoveryTable {
	/** Hard cap matching {@link StructuralTokens} vocabulary scanning. */
	private static final int MAX_SUPPORTED_TOKEN_TYPE = 0xFFFF;
	/** Maximum allowed per-token or default edit cost to avoid integer overflow in search sums. */
	public static final int MAX_EDIT_COST = 1_000_000;
	private static final int CACHE_SIZE = 16;
	private static final AtomicReferenceArray<CacheEntry> CACHE =
		new AtomicReferenceArray<CacheEntry>(CACHE_SIZE);

	private static final class CacheEntry {
		final WeakReference<Vocabulary> vocabRef;
		final int maxTok;
		final DelimiterRecoveryTable table;

		CacheEntry(@NotNull Vocabulary vocab, int maxTok, @NotNull DelimiterRecoveryTable table) {
			this.vocabRef = new WeakReference<Vocabulary>(vocab);
			this.maxTok = maxTok;
			this.table = table;
		}
	}

	private final long[] openerBits;
	private final long[] closerBits;
	private final long[] anchorBits;
	private final long[] panicStopBits;
	private final int[] closerForOpener;
	private final int[] openerForCloser;
	@Nullable
	private final int[] insertCosts;
	@Nullable
	private final int[] deleteCosts;
	private final int defaultInsertCost;
	private final int defaultDeleteCost;
	private final int maxTok;

	private DelimiterRecoveryTable(long[] openerBits,
								   long[] closerBits,
								   long[] anchorBits,
								   long[] panicStopBits,
								   int[] closerForOpener,
								   int[] openerForCloser,
								   @Nullable int[] insertCosts,
								   @Nullable int[] deleteCosts,
								   int defaultInsertCost,
								   int defaultDeleteCost,
								   int maxTok)
	{
		this.openerBits = openerBits;
		this.closerBits = closerBits;
		this.anchorBits = anchorBits;
		this.panicStopBits = panicStopBits;
		this.closerForOpener = closerForOpener;
		this.openerForCloser = openerForCloser;
		this.insertCosts = insertCosts;
		this.deleteCosts = deleteCosts;
		this.defaultInsertCost = defaultInsertCost;
		this.defaultDeleteCost = defaultDeleteCost;
		this.maxTok = maxTok;
	}

	/**
	 * Creates a fresh mutable builder for constructing a custom
	 * {@link DelimiterRecoveryTable}.
	 *
	 * @return new builder instance
	 */
	@NotNull
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns a cached {@link DelimiterRecoveryTable} derived from {@code vocab}
	 * and {@code maxTokenType}.
	 *
	 * @param vocab grammar token vocabulary
	 * @param maxTokenType maximum token type in the grammar ATN
	 * @return cached or freshly derived table
	 */
	@NotNull
	static DelimiterRecoveryTable getCached(@Nullable Vocabulary vocab, int maxTokenType) {
		int maxTok = Math.max(0, maxTokenType);
		if (vocab == null) {
			return fromVocabulary(null, maxTok);
		}
		int h = System.identityHashCode(vocab) ^ (maxTok * 0x9E3779B9);
		h ^= (h >>> 16);
		int slot = h & (CACHE_SIZE - 1);
		CacheEntry entry = CACHE.get(slot);
		if (entry != null && entry.maxTok == maxTok && entry.vocabRef.get() == vocab) {
			return entry.table;
		}
		DelimiterRecoveryTable built = fromVocabulary(vocab, maxTok);
		CACHE.set(slot, new CacheEntry(vocab, maxTok, built));
		return built;
	}

	/**
	 * Derives a default {@link DelimiterRecoveryTable} from standard literal
	 * delimiters ({@code ()}, {@code {}}, {@code []}) and block-anchor keywords
	 * present in {@code vocab}.
	 *
	 * @param vocab grammar token vocabulary, or {@code null}
	 * @param maxTokenType maximum token type in the grammar
	 * @return immutable derived recovery table
	 */
	@NotNull
	public static DelimiterRecoveryTable fromVocabulary(@Nullable Vocabulary vocab, int maxTokenType) {
		StructuralTokens st = StructuralTokens.fromVocabulary(vocab, maxTokenType);
		int vocabMax = vocab != null ? Math.max(0, vocab.getMaxTokenType()) : 0;
		int maxTok = Math.min(Math.min(Math.max(0, maxTokenType), vocabMax), MAX_SUPPORTED_TOKEN_TYPE);
		Builder b = new Builder();
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= maxTok; t++) {
			if (st.isOpener(t)) {
				int closer = st.matchingCloser(t);
				if (closer >= Token.MIN_USER_TOKEN_TYPE && closer != t) {
					b.pair(t, closer);
				}
			}
			if (st.isAnchor(t)) {
				b.anchor(t);
			}
		}
		return b.build();
	}

	/**
	 * Returns {@code true} if {@code tokenType} is a registered opening delimiter.
	 *
	 * @param tokenType token type to query
	 * @return {@code true} when registered as an opener
	 */
	public boolean isOpener(int tokenType) {
		return tokenType >= Token.MIN_USER_TOKEN_TYPE && tokenType <= maxTok
			&& (openerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/**
	 * Returns {@code true} if {@code tokenType} is a registered closing delimiter.
	 *
	 * @param tokenType token type to query
	 * @return {@code true} when registered as a closer
	 */
	public boolean isCloser(int tokenType) {
		return tokenType >= Token.MIN_USER_TOKEN_TYPE && tokenType <= maxTok
			&& (closerBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/**
	 * Returns the matching closing delimiter for {@code openerType}, or
	 * {@link Token#INVALID_TYPE} if {@code openerType} is not a registered opener.
	 *
	 * @param openerType opening delimiter token type
	 * @return matching closer token type, or {@link Token#INVALID_TYPE}
	 */
	public int matchingCloser(int openerType) {
		return (openerType >= Token.MIN_USER_TOKEN_TYPE && openerType <= maxTok)
			? closerForOpener[openerType] : Token.INVALID_TYPE;
	}

	/**
	 * Returns the matching opening delimiter for {@code closerType}, or
	 * {@link Token#INVALID_TYPE} if {@code closerType} is not a registered closer.
	 *
	 * @param closerType closing delimiter token type
	 * @return matching opener token type, or {@link Token#INVALID_TYPE}
	 */
	public int matchingOpener(int closerType) {
		return (closerType >= Token.MIN_USER_TOKEN_TYPE && closerType <= maxTok)
			? openerForCloser[closerType] : Token.INVALID_TYPE;
	}

	/**
	 * Returns {@code true} if {@code tokenType} is a protected structural anchor
	 * that should not be casually deleted during inline recovery.
	 *
	 * @param tokenType token type to query
	 * @return {@code true} when registered as an anchor
	 */
	public boolean isAnchor(int tokenType) {
		return tokenType >= Token.MIN_USER_TOKEN_TYPE && tokenType <= maxTok
			&& (anchorBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/**
	 * Returns {@code true} if {@code tokenType} is a panic-stop anchor that halts
	 * balanced {@code consumeUntil} at delimiter depth 0 and is never deleted
	 * by bounded repair search.
	 *
	 * @param tokenType token type to query
	 * @return {@code true} when registered as a panic-stop anchor
	 */
	public boolean isPanicStopAnchor(int tokenType) {
		return tokenType >= Token.MIN_USER_TOKEN_TYPE && tokenType <= maxTok
			&& (panicStopBits[tokenType >>> 6] & (1L << tokenType)) != 0L;
	}

	/**
	 * Returns the strictly positive insertion cost for {@code tokenType}, or
	 * {@link Integer#MAX_VALUE} if {@code tokenType} is not a valid user token.
	 *
	 * @param tokenType token type to insert
	 * @return insertion cost ({@code >= 1}), or {@link Integer#MAX_VALUE} if forbidden
	 */
	public int insertCost(int tokenType) {
		if (tokenType < Token.MIN_USER_TOKEN_TYPE) {
			return Integer.MAX_VALUE;
		}
		if (insertCosts != null && tokenType <= maxTok) {
			int c = insertCosts[tokenType];
			if (c > 0) {
				return c;
			}
		}
		return defaultInsertCost;
	}

	/**
	 * Returns the strictly positive deletion cost for {@code tokenType}, or
	 * {@link Integer#MAX_VALUE} if {@code tokenType} is not deletable.
	 *
	 * @param tokenType token type to delete
	 * @return deletion cost ({@code >= 1}), or {@link Integer#MAX_VALUE} if forbidden
	 */
	public int deleteCost(int tokenType) {
		if (tokenType < Token.MIN_USER_TOKEN_TYPE || isPanicStopAnchor(tokenType)) {
			return Integer.MAX_VALUE;
		}
		if (deleteCosts != null && tokenType <= maxTok) {
			int c = deleteCosts[tokenType];
			if (c > 0) {
				return c;
			}
		}
		return defaultDeleteCost;
	}

	/**
	 * Returns the default insertion cost applied to tokens without an explicit override.
	 *
	 * @return default insertion cost ({@code >= 1})
	 */
	public int getDefaultInsertCost() {
		return defaultInsertCost;
	}

	/**
	 * Returns the default deletion cost applied to tokens without an explicit override.
	 *
	 * @return default deletion cost ({@code >= 1})
	 */
	public int getDefaultDeleteCost() {
		return defaultDeleteCost;
	}

	/**
	 * Returns the maximum token type configured in this table.
	 *
	 * @return maximum configured token type
	 */
	public int getMaxTokenType() {
		return maxTok;
	}

	/**
	 * Mutable builder for {@link DelimiterRecoveryTable}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class Builder {
		private int maxTok;
		private int[] pairOpens = new int[8];
		private int[] pairCloses = new int[8];
		private int pairCount;
		private int[] anchors = new int[16];
		private int anchorCount;
		private int[] panicStops = new int[8];
		private int panicStopCount;
		private int[] costTokens = new int[8];
		private int[] costInserts = new int[8];
		private int[] costDeletes = new int[8];
		private int costCount;
		private int defaultInsertCost = 1;
		private int defaultDeleteCost = 1;

		Builder() {
		}

		/**
		 * Copies all default delimiters and anchors discovered in {@code vocab}
		 * into this builder so callers can layer language-specific additions on top.
		 *
		 * @param vocab grammar token vocabulary
		 * @param maxTokenType maximum token type in the grammar
		 * @return this builder
		 */
		@NotNull
		public Builder addFromVocabulary(@Nullable Vocabulary vocab, int maxTokenType) {
			StructuralTokens st = StructuralTokens.fromVocabulary(vocab, maxTokenType);
			int vocabMax = vocab != null ? Math.max(0, vocab.getMaxTokenType()) : 0;
			int lim = Math.min(Math.min(Math.max(0, maxTokenType), vocabMax), MAX_SUPPORTED_TOKEN_TYPE);
			for (int t = Token.MIN_USER_TOKEN_TYPE; t <= lim; t++) {
				if (st.isOpener(t)) {
					int closer = st.matchingCloser(t);
					if (closer >= Token.MIN_USER_TOKEN_TYPE && closer != t) {
						pair(t, closer);
					}
				}
				if (st.isAnchor(t)) {
					anchor(t);
				}
			}
			return this;
		}

		/**
		 * Registers a balanced opening/closing delimiter pair.
		 *
		 * @param openTok opening delimiter token type ({@code >= 1})
		 * @param closeTok closing delimiter token type ({@code >= 1}, {@code != openTok})
		 * @return this builder
		 * @throws IllegalArgumentException if either token is invalid or {@code openTok == closeTok}
		 */
		@NotNull
		public Builder pair(int openTok, int closeTok) {
			validateUserToken(openTok, "openTok");
			validateUserToken(closeTok, "closeTok");
			if (openTok == closeTok) {
				throw new IllegalArgumentException("openTok and closeTok must differ: " + openTok);
			}
			if (pairCount == pairOpens.length) {
				int nextCap = pairOpens.length << 1;
				pairOpens = Arrays.copyOf(pairOpens, nextCap);
				pairCloses = Arrays.copyOf(pairCloses, nextCap);
			}
			pairOpens[pairCount] = openTok;
			pairCloses[pairCount] = closeTok;
			pairCount++;
			trackMax(openTok);
			trackMax(closeTok);
			return this;
		}

		/**
		 * Registers a protected structural anchor token.
		 *
		 * @param tok anchor token type ({@code >= 1})
		 * @return this builder
		 * @throws IllegalArgumentException if {@code tok} is invalid or {@link Token#EOF}
		 */
		@NotNull
		public Builder anchor(int tok) {
			validateUserToken(tok, "tok");
			if (anchorCount == anchors.length) {
				anchors = Arrays.copyOf(anchors, anchors.length << 1);
			}
			anchors[anchorCount++] = tok;
			trackMax(tok);
			return this;
		}

		/**
		 * Registers a panic-stop anchor token (also implies {@link #anchor(int)}).
		 *
		 * @param tok panic-stop anchor token type ({@code >= 1})
		 * @return this builder
		 * @throws IllegalArgumentException if {@code tok} is invalid or {@link Token#EOF}
		 */
		@NotNull
		public Builder panicStopAnchor(int tok) {
			validateUserToken(tok, "tok");
			anchor(tok);
			if (panicStopCount == panicStops.length) {
				panicStops = Arrays.copyOf(panicStops, panicStops.length << 1);
			}
			panicStops[panicStopCount++] = tok;
			trackMax(tok);
			return this;
		}

		/**
		 * Assigns explicit positive insertion and deletion costs for {@code tok}.
		 *
		 * @param tok user token type ({@code >= 1})
		 * @param insertCost positive insertion cost in {@code [1, MAX_EDIT_COST]}
		 * @param deleteCost positive deletion cost in {@code [1, MAX_EDIT_COST]}
		 * @return this builder
		 * @throws IllegalArgumentException if {@code tok} is invalid or any cost is outside {@code [1, MAX_EDIT_COST]}
		 */
		@NotNull
		public Builder editCost(int tok, int insertCost, int deleteCost) {
			validateUserToken(tok, "tok");
			if (insertCost < 1 || insertCost > MAX_EDIT_COST) {
				throw new IllegalArgumentException(
					"insertCost must be in [1, " + MAX_EDIT_COST + "]: " + insertCost);
			}
			if (deleteCost < 1 || deleteCost > MAX_EDIT_COST) {
				throw new IllegalArgumentException(
					"deleteCost must be in [1, " + MAX_EDIT_COST + "]: " + deleteCost);
			}
			if (costCount == costTokens.length) {
				int nextCap = costTokens.length << 1;
				costTokens = Arrays.copyOf(costTokens, nextCap);
				costInserts = Arrays.copyOf(costInserts, nextCap);
				costDeletes = Arrays.copyOf(costDeletes, nextCap);
			}
			costTokens[costCount] = tok;
			costInserts[costCount] = insertCost;
			costDeletes[costCount] = deleteCost;
			costCount++;
			trackMax(tok);
			return this;
		}

		/**
		 * Sets the default insertion cost for tokens without an explicit override.
		 *
		 * @param cost default insertion cost in {@code [1, MAX_EDIT_COST]}
		 * @return this builder
		 * @throws IllegalArgumentException if {@code cost} is outside {@code [1, MAX_EDIT_COST]}
		 */
		@NotNull
		public Builder defaultInsertCost(int cost) {
			if (cost < 1 || cost > MAX_EDIT_COST) {
				throw new IllegalArgumentException(
					"defaultInsertCost must be in [1, " + MAX_EDIT_COST + "]: " + cost);
			}
			this.defaultInsertCost = cost;
			return this;
		}

		/**
		 * Sets the default deletion cost for tokens without an explicit override.
		 *
		 * @param cost default deletion cost in {@code [1, MAX_EDIT_COST]}
		 * @return this builder
		 * @throws IllegalArgumentException if {@code cost} is outside {@code [1, MAX_EDIT_COST]}
		 */
		@NotNull
		public Builder defaultDeleteCost(int cost) {
			if (cost < 1 || cost > MAX_EDIT_COST) {
				throw new IllegalArgumentException(
					"defaultDeleteCost must be in [1, " + MAX_EDIT_COST + "]: " + cost);
			}
			this.defaultDeleteCost = cost;
			return this;
		}

		/**
		 * Builds an immutable {@link DelimiterRecoveryTable}.
		 *
		 * @return immutable table instance
		 */
		@NotNull
		public DelimiterRecoveryTable build() {
			int lim = maxTok;
			int words = ((lim + 1) >>> 6) + 1;
			long[] oBits = new long[words];
			long[] cBits = new long[words];
			long[] aBits = new long[words];
			long[] pBits = new long[words];
			int[] closerFor = new int[lim + 1];
			int[] openerFor = new int[lim + 1];
			for (int i = 0; i < pairCount; i++) {
				int open = pairOpens[i];
				int close = pairCloses[i];
				oBits[open >>> 6] |= 1L << open;
				cBits[close >>> 6] |= 1L << close;
				closerFor[open] = close;
				openerFor[close] = open;
			}
			for (int i = 0; i < anchorCount; i++) {
				int tok = anchors[i];
				aBits[tok >>> 6] |= 1L << tok;
			}
			for (int i = 0; i < panicStopCount; i++) {
				int tok = panicStops[i];
				pBits[tok >>> 6] |= 1L << tok;
			}
			int[] ins = null;
			int[] del = null;
			if (costCount > 0) {
				ins = new int[lim + 1];
				del = new int[lim + 1];
				for (int i = 0; i < costCount; i++) {
					int tok = costTokens[i];
					ins[tok] = costInserts[i];
					del[tok] = costDeletes[i];
				}
			}
			return new DelimiterRecoveryTable(
				oBits, cBits, aBits, pBits, closerFor, openerFor,
				ins, del, defaultInsertCost, defaultDeleteCost, lim);
		}

		private void trackMax(int tok) {
			if (tok > maxTok) {
				maxTok = tok;
			}
		}

		private static void validateUserToken(int tok, String name) {
			if (tok < Token.MIN_USER_TOKEN_TYPE || tok > MAX_SUPPORTED_TOKEN_TYPE) {
				throw new IllegalArgumentException(
					name + " must be in [" + Token.MIN_USER_TOKEN_TYPE + ", " + MAX_SUPPORTED_TOKEN_TYPE + "]: " + tok);
			}
		}
	}
}
