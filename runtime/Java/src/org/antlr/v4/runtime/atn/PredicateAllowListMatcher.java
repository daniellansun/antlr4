/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Collection;
import java.util.Map;

/**
 * Closed allow-list matcher, canonicalizer, and read-only evaluator governing
 * whether a context-independent semantic predicate may be deduplicated across a
 * decision's SLL-to-LL failover, cached across decisions at the same token
 * index inside {@link ParserATNSimulator}, treated as forward-only for
 * incremental reuse, or evaluated statically against a witness token stream.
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
 *   <li>{@code _input.LT(<decimal int>).getText().equals("<lit>")},
 *       {@code "<lit>".equals(_input.LT(<decimal int>).getText())}, and
 *       (for {@link org.antlr.v4.runtime.Parser} recognizers)
 *       {@code _kw(<decimal int>, "<lit>")}.</li>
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
	 *
	 * @param recognizer active recognizer supplying predicate metadata, or {@code null}
	 * @param pred semantic predicate to inspect
	 * @return {@code true} if {@code pred} is statically allow-listed as pure
	 * @since 4.13.2.25
	 */
	public static boolean isAllowListed(@Nullable Recognizer<?, ?> recognizer, @NotNull SemanticContext.Predicate pred) {
		if (recognizer == null || pred.isCtxDependent) {
			return false;
		}
		return PredicateCseSupport.canonicalizeForRecognizer(recognizer, pred) != null;
	}

	/**
	 * Returns {@code true} iff {@code pred} is context-independent, matches the
	 * closed allow-list for {@code recognizer}, and exclusively inspects strictly
	 * forward lookahead ({@code k >= 1}) with zero lookbehind ({@code k <= 0}).
	 *
	 * @param recognizer active recognizer supplying predicate metadata, or {@code null}
	 * @param pred semantic predicate to inspect
	 * @return {@code true} if {@code pred} is pure and strictly forward-only
	 * @since 4.13.2.25
	 */
	public static boolean isForwardOnlyAllowListed(@Nullable Recognizer<?, ?> recognizer,
												   @NotNull SemanticContext.Predicate pred)
	{
		if (recognizer == null || pred.isCtxDependent) {
			return false;
		}
		return PredicateCseSupport.isForwardOnlyForRecognizer(recognizer, pred);
	}

	/**
	 * Returns {@code true} iff {@code predicateText} matches the closed
	 * allow-list under the supplied grammar symbol maps and exclusively inspects
	 * strictly forward lookahead ({@code k >= 1}) with zero lookbehind
	 * ({@code k <= 0}).
	 *
	 * @param predicateText Java semantic predicate source fragment
	 * @param tokenTypes optional map of symbolic token names to token types
	 * @param channelValues optional map of custom channel names to channel numbers
	 * @param allowedQualifiers optional collection of allowed qualifier simple names
	 * @param tokenVocabQualifier optional {@code tokenVocab} lexer qualifier
	 * @return {@code true} if {@code predicateText} is allow-listed and strictly forward-only
	 * @since 4.13.2.25
	 */
	public static boolean isForwardOnlyAllowListed(@Nullable String predicateText,
												   @Nullable Map<String, Integer> tokenTypes,
												   @Nullable Map<String, Integer> channelValues,
												   @Nullable Collection<String> allowedQualifiers,
												   @Nullable String tokenVocabQualifier)
	{
		SymbolResolver resolver = (tokenTypes == null && channelValues == null
			&& allowedQualifiers == null && tokenVocabQualifier == null)
			? null
			: new MapSymbolResolver(tokenTypes, channelValues, allowedQualifiers, tokenVocabQualifier);
		return canonicalize(predicateText, resolver, true, true) != null;
	}

	/**
	 * Evaluates an allow-listed context-independent semantic predicate directly
	 * against {@code input} without compiling or executing arbitrary user code.
	 *
	 * <p>Returns {@link Boolean#TRUE} or {@link Boolean#FALSE} when the predicate
	 * parses cleanly under the closed allow-list (with all token/channel symbols
	 * resolved) and evaluates without null/bounds traps; returns {@code null}
	 * whenever the predicate is outside the allow-list, references unresolved
	 * symbols, or would trap on {@code input}.</p>
	 *
	 * @param predicateText Java semantic predicate source fragment
	 * @param tokenTypes optional map of symbolic token names to token types
	 * @param channelValues optional map of custom channel names to channel numbers
	 * @param allowedQualifiers optional collection of allowed qualifier simple names
	 * @param input token stream positioned at the evaluation point
	 * @return {@link Boolean#TRUE}, {@link Boolean#FALSE}, or {@code null} if indeterminate
	 * @since 4.13.2.25
	 */
	@Nullable
	public static Boolean evaluateAllowListed(@Nullable String predicateText,
											  @Nullable Map<String, Integer> tokenTypes,
											  @Nullable Map<String, Integer> channelValues,
											  @Nullable Collection<String> allowedQualifiers,
											  @Nullable TokenStream input)
	{
		if (input == null) {
			return null;
		}
		SymbolResolver resolver = (tokenTypes == null && channelValues == null && allowedQualifiers == null)
			? null
			: new MapSymbolResolver(tokenTypes, channelValues, allowedQualifiers, null);
		String canon = canonicalize(predicateText, resolver, true, false);
		if (canon == null) {
			return null;
		}
		return new CanonicalEvaluator(canon, input).eval();
	}

	/**
	 * Parses and canonicalizes {@code predicateText} under {@code resolver},
	 * returning a collision-free canonical key or {@code null} if rejected.
	 */
	@Nullable
	static String canonicalize(@Nullable String predicateText, @Nullable SymbolResolver resolver) {
		return canonicalize(predicateText, resolver, true, false);
	}

	@Nullable
	static String canonicalize(@Nullable String predicateText,
							   @Nullable SymbolResolver resolver,
							   boolean allowSoftKeyword)
	{
		return canonicalize(predicateText, resolver, allowSoftKeyword, false);
	}

	@Nullable
	static String canonicalize(@Nullable String predicateText,
							   @Nullable SymbolResolver resolver,
							   boolean allowSoftKeyword,
							   boolean requireForwardOnly)
	{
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
		PredicateAllowListParser parser = new PredicateAllowListParser(
			predicateText, start, end, resolver, allowSoftKeyword);
		if (!parser.parseOr(0) || !parser.skipIgnorable() || parser.pos != end) {
			return null;
		}
		if (requireForwardOnly && parser.hasNonPositiveLookahead) {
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

	private static final class CanonicalEvaluator {
		private final String canon;
		private final TokenStream input;
		private int pos;
		private boolean failed;

		CanonicalEvaluator(@NotNull String canon, @NotNull TokenStream input) {
			this.canon = canon;
			this.input = input;
		}

		@Nullable
		Boolean eval() {
			boolean res = evalOr(true);
			if (failed || pos != canon.length()) {
				return null;
			}
			return Boolean.valueOf(res);
		}

		private boolean evalOr(boolean exec) {
			boolean left = evalAnd(exec);
			while (!failed && match("||")) {
				boolean right = evalAnd(exec && !left);
				left = left || right;
			}
			return left;
		}

		private boolean evalAnd(boolean exec) {
			boolean left = evalUnary(exec);
			while (!failed && match("&&")) {
				boolean right = evalUnary(exec && left);
				left = left && right;
			}
			return left;
		}

		private boolean evalUnary(boolean exec) {
			if (failed || pos >= canon.length()) {
				failed = true;
				return false;
			}
			char c = canon.charAt(pos);
			if (c == '!') {
				pos++;
				return !evalUnary(exec);
			}
			if (c == '(') {
				pos++;
				boolean v = evalOr(exec);
				if (!matchChar(')')) {
					failed = true;
					return false;
				}
				return v;
			}
			return evalAtom(exec);
		}

		private boolean evalAtom(boolean exec) {
			if (match("true")) {
				return true;
			}
			if (match("false")) {
				return false;
			}
			if (match("KW(")) {
				return evalTextAtom(exec, 0);
			}
			if (match("ELTX(")) {
				return evalTextAtom(exec, 1);
			}
			if (match("LTXE(")) {
				return evalTextAtom(exec, 2);
			}
			if (match("LA(")) {
				return evalIntAtom(exec, 0);
			}
			if (match("LTT(")) {
				return evalIntAtom(exec, 1);
			}
			if (match("LTC(")) {
				return evalIntAtom(exec, 2);
			}
			failed = true;
			return false;
		}

		private boolean evalTextAtom(boolean exec, int mode) {
			int k = parseInt();
			if (failed || !matchChar(',')) {
				failed = true;
				return false;
			}
			int litLen = parseInt();
			if (failed || litLen < 0 || !matchChar(':') || pos + litLen > canon.length()) {
				failed = true;
				return false;
			}
			String lit = canon.substring(pos, pos + litLen);
			pos += litLen;
			if (!matchChar(')')) {
				failed = true;
				return false;
			}
			if (!exec) {
				return false;
			}
			if (mode == 0 && k == 0) {
				return false;
			}
			Token t;
			try {
				t = input.LT(k);
			}
			catch (RuntimeException ex) {
				failed = true;
				return false;
			}
			if (t == null) {
				if (mode == 0) {
					return false;
				}
				failed = true;
				return false;
			}
			String text = t.getText();
			if (mode == 2 && text == null) {
				failed = true;
				return false;
			}
			return lit.equals(text);
		}

		private boolean evalIntAtom(boolean exec, int mode) {
			int k = parseInt();
			if (failed || !matchChar(')')) {
				failed = true;
				return false;
			}
			boolean eq;
			if (match("==")) {
				eq = true;
			}
			else if (match("!=")) {
				eq = false;
			}
			else {
				failed = true;
				return false;
			}
			int expected = parseInt();
			if (failed || !exec) {
				return false;
			}
			try {
				int actual;
				if (mode == 0) {
					actual = input.LA(k);
				}
				else {
					Token t = input.LT(k);
					if (t == null) {
						failed = true;
						return false;
					}
					actual = (mode == 1) ? t.getType() : t.getChannel();
				}
				return eq ? (actual == expected) : (actual != expected);
			}
			catch (RuntimeException ex) {
				failed = true;
				return false;
			}
		}

		private int parseInt() {
			if (pos >= canon.length()) {
				failed = true;
				return 0;
			}
			int start = pos;
			if (canon.charAt(pos) == '-') {
				pos++;
			}
			int digitStart = pos;
			while (pos < canon.length()) {
				char c = canon.charAt(pos);
				if (c < '0' || c > '9') {
					break;
				}
				pos++;
			}
			if (pos == digitStart) {
				failed = true;
				return 0;
			}
			try {
				return Integer.parseInt(canon.substring(start, pos));
			}
			catch (NumberFormatException ex) {
				failed = true;
				return 0;
			}
		}

		private boolean match(@NotNull String token) {
			int len = token.length();
			if (pos + len <= canon.length() && canon.regionMatches(pos, token, 0, len)) {
				pos += len;
				return true;
			}
			return false;
		}

		private boolean matchChar(char expected) {
			if (pos < canon.length() && canon.charAt(pos) == expected) {
				pos++;
				return true;
			}
			return false;
		}
	}
}
