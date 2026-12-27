/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Collection;
import java.util.Map;

/**
 * Closed allow-list matcher and canonicalizer governing whether a
 * context-independent semantic predicate may be deduplicated across a
 * decision's SLL-to-LL failover and (under strict action/listener-free guards)
 * across decisions at the same token index inside {@link ParserATNSimulator}.
 *
 * <p>After skipping ASCII whitespace and ordinary {@code //} and
 * {@code /* ... *}{@code /} comments, only the following closed grammar is
 * accepted:</p>
 * <ul>
 *   <li>boolean literals ({@code true}, {@code false}) combined with
 *       {@code &&}, {@code ||}, {@code !}, and parentheses;</li>
 *   <li>{@code _input.LA(<decimal int>)} and
 *       {@code _input.LT(<decimal int>).getType()} compared with {@code ==} or
 *       {@code !=} (in either operand order) to a decimal integer,
 *       {@code Token.EOF}, {@code IntStream.EOF}, or a resolved grammar token
 *       constant (unqualified or qualified by an allowed grammar/vocab
 *       qualifier);</li>
 *   <li>{@code _input.LT(<decimal int>).getChannel()} compared with {@code ==}
 *       or {@code !=} (in either operand order) to a decimal integer,
 *       {@code Token.DEFAULT_CHANNEL}, {@code Token.HIDDEN_CHANNEL},
 *       {@code Lexer.DEFAULT_TOKEN_CHANNEL}, {@code Lexer.HIDDEN}, or a
 *       resolved grammar channel constant qualified by an allowed lexer
 *       qualifier;</li>
 *   <li>{@code _input.LT(<decimal int>).getText().equals("<lit>")} and
 *       {@code "<lit>".equals(_input.LT(<decimal int>).getText())}.</li>
 * </ul>
 *
 * <p>Token and channel symbol domains are strictly disjoint. Canonicalization
 * strips whitespace/comments, substitutes resolved integer constants, and
 * normalizes commutative {@code ==}/{@code !=} while keeping
 * {@code _input.LA(k)} distinct from {@code _input.LT(k).getType()} and
 * {@code _input.LT(k).getText().equals("lit")} distinct from
 * {@code "lit".equals(_input.LT(k).getText())} to preserve exact null/NPE
 * semantics.</p>
 *
 * <p>Everything else (arbitrary calls, assignments, increments, unresolved
 * symbolic constants, field reads, char literals, JLS &sect;3.3 Unicode
 * escapes, unterminated comments/strings, or deep nesting) returns
 * {@code false}.</p>
 *
 * <p>Exposes zero HPPC or internal array types on any {@code public} or
 * {@code protected} API.</p>
 *
 * @since 4.13.2.21
 */
public final class PredicateAllowListMatcher {
	private PredicateAllowListMatcher() {
	}

	/**
	 * Package-private resolver mapping grammar token and channel symbols to
	 * their verified constant integer values (or {@code null} when rejected).
	 */
	interface SymbolResolver {
		@Nullable
		Integer resolveToken(@Nullable String qualifier, @NotNull String name);

		@Nullable
		Integer resolveChannel(@Nullable String qualifier, @NotNull String name);
	}

	/**
	 * Returns {@code true} iff {@code predicateText} matches the closed
	 * deduplication allow-list without grammar-specific token or channel maps.
	 *
	 * @param predicateText Java semantic predicate source fragment (with or
	 *                      without enclosing {@code {...}?} / {@code {...}})
	 * @return {@code true} if safe for cross-stage deduplication
	 */
	public static boolean isAllowListed(@Nullable String predicateText) {
		return canonicalize(predicateText, null) != null;
	}

	/**
	 * Returns {@code true} iff {@code predicateText} matches the closed
	 * deduplication allow-list after resolving token constants from
	 * {@code tokenTypes}, channel constants from {@code channelValues}, and
	 * qualified references whose qualifier is contained in
	 * {@code allowedQualifiers}.
	 *
	 * @param predicateText Java semantic predicate source fragment (with or
	 *                      without enclosing {@code {...}?} / {@code {...}})
	 * @param tokenTypes optional map of symbolic token names to token types
	 * @param channelValues optional map of custom channel names to channel numbers
	 * @param allowedQualifiers optional collection of allowed qualifier simple names
	 *                          (e.g., grammar recognizer name or {@code tokenVocab})
	 * @return {@code true} if safe for allow-listed predicate deduplication
	 * @since 4.13.2.25
	 */
	public static boolean isAllowListed(@Nullable String predicateText,
										@Nullable Map<String, Integer> tokenTypes,
										@Nullable Map<String, Integer> channelValues,
										@Nullable Collection<String> allowedQualifiers)
	{
		return isAllowListed(predicateText, tokenTypes, channelValues, allowedQualifiers, null);
	}

	/**
	 * Internal tool-support overload of
	 * {@link #isAllowListed(String, Map, Map, Collection)} that additionally
	 * permits qualified {@code <tokenVocabQualifier>.<CHANNEL>} references in
	 * channel comparisons when {@code channelValues} is empty (split parser
	 * grammars importing a {@code .tokens} file that omits lexer channel
	 * declarations), deferring final constant verification to the runtime.
	 *
	 * @param predicateText Java semantic predicate source fragment
	 * @param tokenTypes optional map of symbolic token names to token types
	 * @param channelValues optional map of custom channel names to channel numbers
	 * @param allowedQualifiers optional collection of allowed qualifier simple names
	 * @param tokenVocabQualifier optional {@code tokenVocab} lexer qualifier for
	 *                            deferred channel verification when
	 *                            {@code channelValues} is empty
	 * @return {@code true} if eligible for {@code getSempredText} metadata emission
	 * @since 4.13.2.25
	 */
	public static boolean isAllowListed(@Nullable String predicateText,
										@Nullable Map<String, Integer> tokenTypes,
										@Nullable Map<String, Integer> channelValues,
										@Nullable Collection<String> allowedQualifiers,
										@Nullable String tokenVocabQualifier)
	{
		if (tokenTypes == null && channelValues == null
			&& allowedQualifiers == null && tokenVocabQualifier == null) {
			return canonicalize(predicateText, null) != null;
		}
		return canonicalize(predicateText,
			new MapSymbolResolver(tokenTypes, channelValues, allowedQualifiers, tokenVocabQualifier)) != null;
	}

	/**
	 * Returns {@code true} iff {@code pred} is context-independent and the
	 * recognizer supplies predicate text matching the closed allow-list.
	 */
	static boolean isAllowListed(@Nullable Recognizer<?, ?> recognizer, @NotNull SemanticContext.Predicate pred) {
		if (recognizer == null || pred.isCtxDependent) {
			return false;
		}
		return PredicateCseSupport.canonicalizeForRecognizer(recognizer, pred) != null;
	}

	/**
	 * Parses and canonicalizes {@code predicateText} under {@code resolver},
	 * returning a collision-free canonical key or {@code null} if rejected.
	 */
	@Nullable
	static String canonicalize(@Nullable String predicateText, @Nullable SymbolResolver resolver) {
		if (predicateText == null) {
			return null;
		}
		int start = 0;
		int end = predicateText.length();
		while (start < end && isAsciiWhitespace(predicateText.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(predicateText.charAt(end - 1))) {
			end--;
		}
		if (start >= end) {
			return null;
		}
		// Strip at most one outer ANTLR predicate wrapper `{...}?` or `{...}`.
		if (predicateText.charAt(start) == '{') {
			if (end - start >= 3 && predicateText.charAt(end - 1) == '?' && predicateText.charAt(end - 2) == '}') {
				start++;
				end -= 2;
			}
			else if (end - start >= 2 && predicateText.charAt(end - 1) == '}') {
				start++;
				end--;
			}
			else {
				return null;
			}
		}
		PredicateAllowListParser parser = new PredicateAllowListParser(predicateText, start, end, resolver);
		if (!parser.parseOr(0) || !parser.skipIgnorable() || parser.pos != end) {
			return null;
		}
		return parser.lastCanon;
	}

	static boolean isReservedWord(@NotNull String id) {
		return "true".equals(id) || "false".equals(id) || "null".equals(id)
			|| "this".equals(id) || "super".equals(id) || "class".equals(id)
			|| "new".equals(id) || "instanceof".equals(id);
	}

	static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
	}

	private static final class MapSymbolResolver implements SymbolResolver {
		@Nullable private final Map<String, Integer> tokenTypes;
		@Nullable private final Map<String, Integer> channelValues;
		@Nullable private final Collection<String> allowedQualifiers;
		@Nullable private final String tokenVocabQualifier;

		MapSymbolResolver(@Nullable Map<String, Integer> tokenTypes,
						  @Nullable Map<String, Integer> channelValues,
						  @Nullable Collection<String> allowedQualifiers,
						  @Nullable String tokenVocabQualifier)
		{
			this.tokenTypes = tokenTypes;
			this.channelValues = channelValues;
			this.allowedQualifiers = allowedQualifiers;
			this.tokenVocabQualifier = tokenVocabQualifier;
		}

		@Override
		@Nullable
		public Integer resolveToken(@Nullable String qualifier, @NotNull String name) {
			if (isReservedWord(name)) {
				return null;
			}
			if (qualifier != null && (allowedQualifiers == null || !allowedQualifiers.contains(qualifier))) {
				return null;
			}
			return tokenTypes != null ? tokenTypes.get(name) : null;
		}

		@Override
		@Nullable
		public Integer resolveChannel(@Nullable String qualifier, @NotNull String name) {
			if (qualifier == null || isReservedWord(name)) {
				return null;
			}
			if (channelValues != null && !channelValues.isEmpty()) {
				if (allowedQualifiers != null && allowedQualifiers.contains(qualifier)) {
					return channelValues.get(name);
				}
				return null;
			}
			if (tokenVocabQualifier != null && tokenVocabQualifier.equals(qualifier)) {
				if (tokenTypes != null && tokenTypes.containsKey(name)) {
					return null;
				}
				// Sentinel channel value for compile-time metadata emission only;
				// runtime PredicateCseSupport resolves and verifies the real constant.
				return Integer.valueOf(Lexer.MIN_CHAR_VALUE + 2);
			}
			return null;
		}
	}
}
