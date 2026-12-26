/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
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
	private static final int MAX_DEPTH = 64;

	private static final int PREC_OR = 0;
	private static final int PREC_AND = 1;
	private static final int PREC_UNARY = 2;
	private static final int PREC_ATOM = 3;

	private static final int CALL_LA = 1;
	private static final int CALL_LT_TYPE = 2;
	private static final int CALL_LT_CHANNEL = 3;
	private static final int CALL_LT_TEXT_EQUALS = 4;

	private static final Integer INT_EOF = Integer.valueOf(Token.EOF);
	private static final Integer INT_DEFAULT_CHANNEL = Integer.valueOf(Token.DEFAULT_CHANNEL);
	private static final Integer INT_HIDDEN_CHANNEL = Integer.valueOf(Token.HIDDEN_CHANNEL);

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
		Parser parser = new Parser(predicateText, start, end, resolver);
		if (!parser.parseOr(0) || !parser.skipIgnorable() || parser.pos != end) {
			return null;
		}
		return parser.lastCanon;
	}

	static boolean isBuiltinTokenConstant(@Nullable String qualifier, @NotNull String name) {
		return "EOF".equals(name) && ("Token".equals(qualifier) || "IntStream".equals(qualifier));
	}

	@Nullable
	static Integer resolveBuiltinChannelConstant(@Nullable String qualifier, @NotNull String name) {
		if ("Token".equals(qualifier)) {
			if ("DEFAULT_CHANNEL".equals(name)) {
				return INT_DEFAULT_CHANNEL;
			}
			if ("HIDDEN_CHANNEL".equals(name)) {
				return INT_HIDDEN_CHANNEL;
			}
		}
		else if ("Lexer".equals(qualifier)) {
			if ("DEFAULT_TOKEN_CHANNEL".equals(name)) {
				return INT_DEFAULT_CHANNEL;
			}
			if ("HIDDEN".equals(name)) {
				return INT_HIDDEN_CHANNEL;
			}
		}
		return null;
	}

	static boolean isReservedWord(@NotNull String id) {
		return "true".equals(id) || "false".equals(id) || "null".equals(id)
			|| "this".equals(id) || "super".equals(id) || "class".equals(id)
			|| "new".equals(id) || "instanceof".equals(id);
	}

	private static boolean isAsciiWhitespace(char c) {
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

	private static final class Parser {
		private final String src;
		private final int end;
		@Nullable private final SymbolResolver resolver;
		int pos;
		boolean inconclusive;

		String lastCanon;
		int lastPrec;
		int lastInt;
		String lastString;
		String lastEqOp;
		int lastCallKind;
		int lastCallArg;
		String lastConstQualifier;
		String lastConstName;
		boolean lastConstIsInt;

		Parser(String src, int start, int end, @Nullable SymbolResolver resolver) {
			this.src = src;
			this.pos = start;
			this.end = end;
			this.resolver = resolver;
		}

		boolean skipIgnorable() {
			while (pos < end) {
				char c = src.charAt(pos);
				if (isAsciiWhitespace(c)) {
					pos++;
					continue;
				}
				if (c == '\\') {
					inconclusive = true;
					return false;
				}
				if (c == '/' && pos + 1 < end) {
					char next = src.charAt(pos + 1);
					if (next == '/') {
						pos += 2;
						while (pos < end) {
							char ch = src.charAt(pos++);
							if (ch == '\\') {
								inconclusive = true;
								return false;
							}
							if (ch == '\n' || ch == '\r') {
								break;
							}
						}
						continue;
					}
					if (next == '*') {
						pos += 2;
						boolean closed = false;
						while (pos < end) {
							char ch = src.charAt(pos);
							if (ch == '\\') {
								inconclusive = true;
								return false;
							}
							if (ch == '*' && pos + 1 < end && src.charAt(pos + 1) == '/') {
								pos += 2;
								closed = true;
								break;
							}
							pos++;
						}
						if (!closed) {
							inconclusive = true;
							return false;
						}
						continue;
					}
				}
				break;
			}
			return true;
		}

		boolean parseOr(int depth) {
			if (depth > MAX_DEPTH || !parseAnd(depth + 1)) {
				return false;
			}
			String first = lastCanon;
			int firstPrec = lastPrec;
			StringBuilder sb = null;
			while (matchTwo('|', '|')) {
				if (!parseAnd(depth + 1)) {
					return false;
				}
				if (sb == null) {
					sb = new StringBuilder(first.length() + lastCanon.length() + 4);
					sb.append(first);
				}
				sb.append("||").append(lastCanon);
			}
			if (sb != null) {
				lastCanon = sb.toString();
				lastPrec = PREC_OR;
			}
			else {
				lastCanon = first;
				lastPrec = firstPrec;
			}
			return true;
		}

		private boolean parseAnd(int depth) {
			if (depth > MAX_DEPTH || !parseUnary(depth + 1)) {
				return false;
			}
			String first = lastCanon;
			int firstPrec = lastPrec;
			StringBuilder sb = null;
			while (skipIgnorable() && matchTwo('&', '&')) {
				if (!parseUnary(depth + 1)) {
					return false;
				}
				if (sb == null) {
					sb = new StringBuilder(first.length() + lastCanon.length() + 6);
					appendSubExpr(sb, first, firstPrec, PREC_AND);
				}
				sb.append("&&");
				appendSubExpr(sb, lastCanon, lastPrec, PREC_AND);
			}
			if (inconclusive) {
				return false;
			}
			if (sb != null) {
				lastCanon = sb.toString();
				lastPrec = PREC_AND;
			}
			else {
				lastCanon = first;
				lastPrec = firstPrec;
			}
			return true;
		}

		private boolean parseUnary(int depth) {
			if (depth > MAX_DEPTH || !skipIgnorable() || pos >= end) {
				return false;
			}
			char c = src.charAt(pos);
			if (c == '!' && (pos + 1 >= end || src.charAt(pos + 1) != '=')) {
				pos++;
				if (!parseUnary(depth + 1)) {
					return false;
				}
				StringBuilder sb = new StringBuilder(lastCanon.length() + 3);
				sb.append('!');
				appendSubExpr(sb, lastCanon, lastPrec, PREC_UNARY);
				lastCanon = sb.toString();
				lastPrec = PREC_UNARY;
				return true;
			}
			if (c == '(') {
				pos++;
				if (!parseOr(depth + 1)) {
					return false;
				}
				if (!matchChar(')')) {
					return false;
				}
				return true;
			}
			return parsePrimary();
		}

		private static void appendSubExpr(StringBuilder sb, String expr, int exprPrec, int minPrec) {
			if (exprPrec < minPrec) {
				sb.append('(').append(expr).append(')');
			}
			else {
				sb.append(expr);
			}
		}

		private boolean parsePrimary() {
			if (matchKeyword("true")) {
				lastCanon = "true";
				lastPrec = PREC_ATOM;
				return true;
			}
			if (matchKeyword("false")) {
				lastCanon = "false";
				lastPrec = PREC_ATOM;
				return true;
			}
			if (pos < end && src.charAt(pos) == '"') {
				return parseStringEqualsLtText();
			}
			if (peekKeyword("_input")) {
				return parseInputLedPrimary();
			}
			return parseConstantLedPrimary();
		}

		private boolean parseStringEqualsLtText() {
			if (!parseStringLiteral()) {
				return false;
			}
			String lit = lastString;
			if (!skipIgnorable() || !matchChar('.') || !skipIgnorable() || !matchKeyword("equals")
				|| !skipIgnorable() || !matchChar('(') || !skipIgnorable()
				|| !matchKeyword("_input") || !skipIgnorable() || !matchChar('.')
				|| !skipIgnorable() || !matchKeyword("LT") || !skipIgnorable() || !matchChar('(')
				|| !parseSignedDecimalInt()) {
				return false;
			}
			int k = lastInt;
			if (!skipIgnorable() || !matchChar(')') || !skipIgnorable() || !matchChar('.')
				|| !skipIgnorable() || !matchKeyword("getText") || !skipIgnorable() || !matchChar('(')
				|| !skipIgnorable() || !matchChar(')') || !skipIgnorable() || !matchChar(')')) {
				return false;
			}
			lastCanon = "ELTX(" + k + "," + lit.length() + ":" + lit + ")";
			lastPrec = PREC_ATOM;
			return true;
		}

		private boolean parseInputLedPrimary() {
			if (!parseInputCall(true)) {
				return false;
			}
			int callKind = lastCallKind;
			int k = lastCallArg;
			if (callKind == CALL_LT_TEXT_EQUALS) {
				lastCanon = "LTXE(" + k + "," + lastString.length() + ":" + lastString + ")";
				lastPrec = PREC_ATOM;
				return true;
			}
			if (!skipIgnorable() || !matchEqOp()) {
				return false;
			}
			String op = lastEqOp;
			if (!parseConstantToken()) {
				return false;
			}
			Integer resolved = resolveParsedConstant(callKind);
			if (resolved == null) {
				return false;
			}
			lastCanon = formatComparison(callKind, k, op, resolved.intValue());
			lastPrec = PREC_ATOM;
			return true;
		}

		private boolean parseConstantLedPrimary() {
			if (!parseConstantToken()) {
				return false;
			}
			boolean isInt = lastConstIsInt;
			int intVal = lastInt;
			String qual = lastConstQualifier;
			String name = lastConstName;
			if (!skipIgnorable() || !matchEqOp()) {
				return false;
			}
			String op = lastEqOp;
			if (!parseInputCall(false)) {
				return false;
			}
			int callKind = lastCallKind;
			int k = lastCallArg;
			lastConstIsInt = isInt;
			lastInt = intVal;
			lastConstQualifier = qual;
			lastConstName = name;
			Integer resolved = resolveParsedConstant(callKind);
			if (resolved == null) {
				return false;
			}
			lastCanon = formatComparison(callKind, k, op, resolved.intValue());
			lastPrec = PREC_ATOM;
			return true;
		}

		private static String formatComparison(int callKind, int k, String op, int constantVal) {
			String prefix = callKind == CALL_LA ? "LA("
				: (callKind == CALL_LT_TYPE ? "LTT(" : "LTC(");
			return prefix + k + ")" + op + constantVal;
		}

		private boolean parseInputCall(boolean allowTextEquals) {
			if (!skipIgnorable() || !matchKeyword("_input") || !skipIgnorable() || !matchChar('.') || !skipIgnorable()) {
				return false;
			}
			if (matchKeyword("LA")) {
				if (!skipIgnorable() || !matchChar('(') || !parseSignedDecimalInt()
					|| !skipIgnorable() || !matchChar(')')) {
					return false;
				}
				lastCallKind = CALL_LA;
				lastCallArg = lastInt;
				return true;
			}
			if (!matchKeyword("LT") || !skipIgnorable() || !matchChar('(') || !parseSignedDecimalInt()) {
				return false;
			}
			int k = lastInt;
			if (!skipIgnorable() || !matchChar(')') || !skipIgnorable() || !matchChar('.') || !skipIgnorable()) {
				return false;
			}
			if (matchKeyword("getType")) {
				if (!skipIgnorable() || !matchChar('(') || !skipIgnorable() || !matchChar(')')) {
					return false;
				}
				lastCallKind = CALL_LT_TYPE;
				lastCallArg = k;
				return true;
			}
			if (matchKeyword("getChannel")) {
				if (!skipIgnorable() || !matchChar('(') || !skipIgnorable() || !matchChar(')')) {
					return false;
				}
				lastCallKind = CALL_LT_CHANNEL;
				lastCallArg = k;
				return true;
			}
			if (allowTextEquals && matchKeyword("getText")) {
				if (!skipIgnorable() || !matchChar('(') || !skipIgnorable() || !matchChar(')')
					|| !skipIgnorable() || !matchChar('.') || !skipIgnorable() || !matchKeyword("equals")
					|| !skipIgnorable() || !matchChar('(') || !skipIgnorable()
					|| !parseStringLiteral() || !skipIgnorable() || !matchChar(')')) {
					return false;
				}
				lastCallKind = CALL_LT_TEXT_EQUALS;
				lastCallArg = k;
				return true;
			}
			return false;
		}

		private boolean parseConstantToken() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			char c = src.charAt(pos);
			if (c == '+' || c == '-' || (c >= '0' && c <= '9')) {
				if (!parseSignedDecimalInt()) {
					return false;
				}
				lastConstIsInt = true;
				lastConstQualifier = null;
				lastConstName = null;
				return true;
			}
			String first = parseIdentifier();
			if (first == null) {
				return false;
			}
			int afterFirst = pos;
			if (!skipIgnorable()) {
				return false;
			}
			if (pos < end && src.charAt(pos) == '.') {
				pos++;
				if (!skipIgnorable()) {
					return false;
				}
				String second = parseIdentifier();
				if (second == null) {
					return false;
				}
				lastConstIsInt = false;
				lastConstQualifier = first;
				lastConstName = second;
				return true;
			}
			pos = afterFirst;
			lastConstIsInt = false;
			lastConstQualifier = null;
			lastConstName = first;
			return true;
		}

		@Nullable
		private Integer resolveParsedConstant(int callKind) {
			if (lastConstIsInt) {
				return Integer.valueOf(lastInt);
			}
			String qual = lastConstQualifier;
			String name = lastConstName;
			if (callKind == CALL_LT_CHANNEL) {
				Integer builtin = resolveBuiltinChannelConstant(qual, name);
				if (builtin != null) {
					return builtin;
				}
				return resolver != null ? resolver.resolveChannel(qual, name) : null;
			}
			if (isBuiltinTokenConstant(qual, name)) {
				return INT_EOF;
			}
			return resolver != null ? resolver.resolveToken(qual, name) : null;
		}

		@Nullable
		private String parseIdentifier() {
			if (pos >= end) {
				return null;
			}
			char c = src.charAt(pos);
			if (!Character.isJavaIdentifierStart(c)) {
				return null;
			}
			int start = pos++;
			while (pos < end && Character.isJavaIdentifierPart(src.charAt(pos))) {
				pos++;
			}
			return src.substring(start, pos);
		}

		private boolean parseStringLiteral() {
			if (pos >= end || src.charAt(pos) != '"') {
				return false;
			}
			pos++;
			StringBuilder sb = new StringBuilder();
			while (pos < end) {
				char c = src.charAt(pos++);
				if (c == '"') {
					lastString = sb.toString();
					return true;
				}
				if (c == '\n' || c == '\r') {
					inconclusive = true;
					return false;
				}
				if (c == '\\') {
					if (pos >= end) {
						inconclusive = true;
						return false;
					}
					char esc = src.charAt(pos++);
					switch (esc) {
					case '\\': sb.append('\\'); break;
					case '"': sb.append('"'); break;
					case '\'': sb.append('\''); break;
					case 'n': sb.append('\n'); break;
					case 'r': sb.append('\r'); break;
					case 't': sb.append('\t'); break;
					case 'b': sb.append('\b'); break;
					case 'f': sb.append('\f'); break;
					default:
						inconclusive = true;
						return false;
					}
				}
				else {
					sb.append(c);
				}
			}
			inconclusive = true;
			return false;
		}

		private boolean parseSignedDecimalInt() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			boolean negative = false;
			char c = src.charAt(pos);
			if (c == '+' || c == '-') {
				negative = (c == '-');
				pos++;
				if (!skipIgnorable() || pos >= end) {
					return false;
				}
				c = src.charAt(pos);
			}
			if (c < '0' || c > '9') {
				return false;
			}
			long limit = negative ? 2147483648L : 2147483647L;
			if (c == '0') {
				pos++;
				if (pos < end) {
					char next = src.charAt(pos);
					if ((next >= '0' && next <= '9') || next == '.' || Character.isJavaIdentifierPart(next)) {
						return false;
					}
				}
				lastInt = 0;
				return true;
			}
			long val = 0L;
			while (pos < end) {
				char d = src.charAt(pos);
				if (d < '0' || d > '9') {
					break;
				}
				val = val * 10L + (d - '0');
				if (val > limit) {
					return false;
				}
				pos++;
			}
			if (pos < end) {
				char next = src.charAt(pos);
				if (next == '.' || Character.isJavaIdentifierPart(next)) {
					return false;
				}
			}
			lastInt = (int) (negative ? -val : val);
			return true;
		}

		private boolean matchChar(char expected) {
			if (pos < end && src.charAt(pos) == expected) {
				pos++;
				return true;
			}
			return false;
		}

		private boolean matchTwo(char first, char second) {
			if (pos + 1 < end && src.charAt(pos) == first && src.charAt(pos + 1) == second) {
				pos += 2;
				return true;
			}
			return false;
		}

		private boolean matchEqOp() {
			if (matchTwo('=', '=')) {
				lastEqOp = "==";
				return true;
			}
			if (matchTwo('!', '=')) {
				lastEqOp = "!=";
				return true;
			}
			return false;
		}

		private boolean peekKeyword(String kw) {
			int len = kw.length();
			if (pos + len > end || !src.regionMatches(pos, kw, 0, len)) {
				return false;
			}
			return pos + len == end || !Character.isJavaIdentifierPart(src.charAt(pos + len));
		}

		private boolean matchKeyword(String kw) {
			if (peekKeyword(kw)) {
				pos += kw.length();
				return true;
			}
			return false;
		}
	}
}
