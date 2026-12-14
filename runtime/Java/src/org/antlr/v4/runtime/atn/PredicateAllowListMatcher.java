/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Closed allow-list matcher governing whether a context-independent semantic
 * predicate may be deduplicated across a single decision's SLL-to-LL failover
 * inside {@link ParserATNSimulator}.
 *
 * <p>After skipping ASCII whitespace and ordinary {@code //} and
 * {@code /* ... *}{@code /} comments, only the following closed grammar is
 * accepted:</p>
 * <ul>
 *   <li>boolean literals ({@code true}, {@code false}) combined with
 *       {@code &&}, {@code ||}, {@code !}, and parentheses;</li>
 *   <li>{@code _input.LA(<decimal integer>)} compared with {@code ==} or
 *       {@code !=} to a decimal integer or {@code Token.EOF}.</li>
 * </ul>
 *
 * <p>Everything else ({@code LT}, {@code getType}, {@code getText}, arbitrary
 * calls, assignments, increments, field reads, symbolic token names,
 * string/char literals, JLS &sect;3.3 backslashes, unterminated comments, or
 * deep nesting) returns {@code false}.</p>
 *
 * <p>Exposes only {@link #isAllowListed(String)} publicly so the ANTLR4 Java
 * code generator shares the exact same matcher without duplicating logic;
 * exposes zero HPPC types on any {@code public} or {@code protected} API.</p>
 *
 * @since 4.13.2.21
 */
public final class PredicateAllowListMatcher {
	private static final int MAX_DEPTH = 64;

	private PredicateAllowListMatcher() {
	}

	/**
	 * Returns {@code true} iff {@code predicateText} matches the closed
	 * deduplication allow-list and nothing else.
	 *
	 * @param predicateText Java semantic predicate source fragment (with or
	 *                      without enclosing {@code {...}?} / {@code {...}})
	 * @return {@code true} if safe for cross-stage deduplication
	 */
	public static boolean isAllowListed(@Nullable String predicateText) {
		if (predicateText == null) {
			return false;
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
			return false;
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
				return false;
			}
		}
		Parser parser = new Parser(predicateText, start, end);
		return parser.parseOr(0) && parser.pos == end;
	}

	/**
	 * Returns {@code true} iff {@code pred} is context-independent and the
	 * recognizer supplies predicate text matching the closed allow-list.
	 */
	static boolean isAllowListed(@Nullable Recognizer<?, ?> recognizer, @NotNull SemanticContext.Predicate pred) {
		if (recognizer == null || pred.isCtxDependent) {
			return false;
		}
		return isAllowListed(recognizer.getSempredText(pred.ruleIndex, pred.predIndex));
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
	}

	private static final class Parser {
		private final String src;
		private final int end;
		int pos;
		boolean inconclusive;

		Parser(String src, int start, int end) {
			this.src = src;
			this.pos = start;
			this.end = end;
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
			while (matchTwo('|', '|')) {
				if (!parseAnd(depth + 1)) {
					return false;
				}
			}
			return true;
		}

		private boolean parseAnd(int depth) {
			if (depth > MAX_DEPTH || !parseUnary(depth + 1)) {
				return false;
			}
			while (skipIgnorable() && matchTwo('&', '&')) {
				if (!parseUnary(depth + 1)) {
					return false;
				}
			}
			return !inconclusive;
		}

		private boolean parseUnary(int depth) {
			if (depth > MAX_DEPTH || !skipIgnorable() || pos >= end) {
				return false;
			}
			char c = src.charAt(pos);
			if (c == '!' && (pos + 1 >= end || src.charAt(pos + 1) != '=')) {
				pos++;
				return parseUnary(depth + 1);
			}
			if (c == '(') {
				pos++;
				if (!parseOr(depth + 1)) {
					return false;
				}
				return matchChar(')');
			}
			return parsePrimary();
		}

		private boolean parsePrimary() {
			if (matchKeyword("true") || matchKeyword("false")) {
				return true;
			}
			if (peekKeyword("_input")) {
				return parseLaCall()
					&& skipIgnorable()
					&& matchEqOp()
					&& parseIntOrEof();
			}
			return parseIntOrEof()
				&& skipIgnorable()
				&& matchEqOp()
				&& parseLaCall();
		}

		private boolean parseLaCall() {
			return skipIgnorable()
				&& matchKeyword("_input")
				&& skipIgnorable()
				&& matchChar('.')
				&& skipIgnorable()
				&& matchKeyword("LA")
				&& skipIgnorable()
				&& matchChar('(')
				&& parseSignedDecimalInt()
				&& skipIgnorable()
				&& matchChar(')');
		}

		private boolean parseIntOrEof() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			if (matchKeyword("Token")) {
				return skipIgnorable() && matchChar('.') && skipIgnorable() && matchKeyword("EOF");
			}
			return parseSignedDecimalInt();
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
			return matchTwo('=', '=') || matchTwo('!', '=');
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
