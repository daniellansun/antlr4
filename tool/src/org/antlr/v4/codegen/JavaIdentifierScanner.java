/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

/**
 * Single-pass, zero-allocation lexical identifier scanner for Java 8 action
 * and semantic predicate source fragments.
 *
 * <p>Skips {@code // ...} line comments, {@code /* ... *}{@code /} block
 * comments, double-quoted string literals, and single-quoted character
 * literals (honoring backslash escapes inside literals). Any raw backslash
 * encountered outside comments and literals (e.g., a JLS &sect;3.3 Unicode
 * escape such as {@code \u005Cu005flocalctx}), any Unicode escape inside a
 * comment, any delimiter/malformed Unicode escape inside a literal, or any
 * Java 15+ text block ({@code """}) yields
 * {@link ContextRefScanResult#INCONCLUSIVE}.</p>
 *
 * @since 4.13.2.20
 */
public final class JavaIdentifierScanner {

	/**
	 * Three-way outcome of scanning a Java source fragment for identifiers.
	 */
	public enum ContextRefScanResult {
		/** Scanned cleanly with no match and no inconclusive construct. */
		NONE,
		/** Definite whole-identifier match outside comments and literals. */
		MATCH,
		/** Scan encountered a construct (backslash, text block, or ambiguous Unicode escape) that could hide an identifier. */
		INCONCLUSIVE
	}

	private JavaIdentifierScanner() {
	}

	/**
	 * Returns {@code true} if {@code src} contains {@code ident} as a whole
	 * Java identifier token outside comments and string/character literals,
	 * or if the scan is inconclusive (JLS &sect;3.3 conservative guard).
	 */
	public static boolean containsIdentifier(String src, String ident) {
		if (src == null || ident == null || src.isEmpty() || ident.isEmpty()) {
			return false;
		}
		return scan(src, ident) != ContextRefScanResult.NONE;
	}

	/**
	 * Scans {@code src} in a single pass for the five raw Java parser-context
	 * identifiers ({@code _ctx}, {@code _localctx}, {@code getContext},
	 * {@code getRuleContext}, {@code getInvokingContext}), distinguishing a
	 * definite {@link ContextRefScanResult#MATCH} from an
	 * {@link ContextRefScanResult#INCONCLUSIVE} scan.
	 */
	public static ContextRefScanResult scanParserContextReference(String src) {
		if (src == null || src.isEmpty()) {
			return ContextRefScanResult.NONE;
		}
		return scan(src, null);
	}

	/**
	 * Returns {@code true} iff {@code src} contains a strict (definitive)
	 * whole-identifier reference to one of the five raw Java parser-context
	 * names ({@code _ctx}, {@code _localctx}, {@code getContext},
	 * {@code getRuleContext}, {@code getInvokingContext}). An inconclusive
	 * scan returns {@code false}.
	 */
	public static boolean referencesParserContext(String src) {
		return scanParserContextReference(src) == ContextRefScanResult.MATCH;
	}

	/**
	 * Returns {@code true} iff {@code src} references one of the five raw Java
	 * parser-context names ({@code _ctx}, {@code _localctx},
	 * {@code getContext}, {@code getRuleContext}, {@code getInvokingContext}),
	 * optionally treating an {@link ContextRefScanResult#INCONCLUSIVE} scan as
	 * a match when {@code treatInconclusiveAsMatch} is {@code true}.
	 */
	public static boolean referencesParserContext(String src, boolean treatInconclusiveAsMatch) {
		ContextRefScanResult result = scanParserContextReference(src);
		return result == ContextRefScanResult.MATCH
			|| (treatInconclusiveAsMatch && result == ContextRefScanResult.INCONCLUSIVE);
	}

	/**
	 * Sole copy of the five raw Java parser-context identifier names.
	 */
	private static boolean isParserContextIdentifier(String src, int start, int len) {
		switch (len) {
			case 4:
				return src.regionMatches(start, "_ctx", 0, 4);
			case 9:
				return src.regionMatches(start, "_localctx", 0, 9);
			case 10:
				return src.regionMatches(start, "getContext", 0, 10);
			case 14:
				return src.regionMatches(start, "getRuleContext", 0, 14);
			case 18:
				return src.regionMatches(start, "getInvokingContext", 0, 18);
			default:
				return false;
		}
	}

	private static ContextRefScanResult scan(String src, String singleIdent) {
		final int len = src.length();
		final int identLen = singleIdent != null ? singleIdent.length() : -1;
		int i = 0;
		while (i < len) {
			char c = src.charAt(i);
			if (c == '/') {
				if (i + 1 < len) {
					char next = src.charAt(i + 1);
					if (next == '/') {
						i += 2;
						while (i < len) {
							char ch = src.charAt(i++);
							if (ch == '\\' && i < len && src.charAt(i) == 'u') {
								// JLS §3.3: Unicode escapes (U+000A / U+000D) can terminate a line comment early.
								return ContextRefScanResult.INCONCLUSIVE;
							}
							if (ch == '\n' || ch == '\r') {
								break;
							}
						}
						continue;
					}
					if (next == '*') {
						i += 2;
						while (i < len) {
							char ch = src.charAt(i);
							if (ch == '\\' && i + 1 < len && src.charAt(i + 1) == 'u') {
								// JLS §3.3: Unicode escapes (U+002A / U+002F) can terminate a block comment early.
								return ContextRefScanResult.INCONCLUSIVE;
							}
							if (ch == '*' && i + 1 < len && src.charAt(i + 1) == '/') {
								i += 2;
								break;
							}
							i++;
						}
						continue;
					}
				}
				i++;
				continue;
			}
			if (c == '"' || c == '\'') {
				if (c == '"' && i + 2 < len && src.charAt(i + 1) == '"' && src.charAt(i + 2) == '"') {
					// Java 15+ text block: conservatively mark inconclusive rather than mis-scanning.
					return ContextRefScanResult.INCONCLUSIVE;
				}
				final char quote = c;
				i++;
				while (i < len) {
					char ch = src.charAt(i++);
					if (ch == '\\') {
						if (i < len) {
							if (src.charAt(i) == 'u' && isLiteralDelimiterUnicodeEscape(src, i + 1, len)) {
								return ContextRefScanResult.INCONCLUSIVE;
							}
							i++;
						}
					}
					else if (ch == quote) {
						break;
					}
				}
				continue;
			}
			if (c == '\\') {
				// JLS §3.3 Unicode escapes are translated prior to lexical
				// tokenization; mark inconclusive so an escaped identifier
				// (e.g., \u005flocalctx) is never misclassified.
				return ContextRefScanResult.INCONCLUSIVE;
			}
			int cp = src.codePointAt(i);
			if (Character.isJavaIdentifierStart(cp)) {
				int start = i;
				i += Character.charCount(cp);
				while (i < len) {
					int part = src.codePointAt(i);
					if (!Character.isJavaIdentifierPart(part)) {
						break;
					}
					i += Character.charCount(part);
				}
				if (singleIdent != null) {
					if (i - start == identLen && src.regionMatches(start, singleIdent, 0, identLen)) {
						return ContextRefScanResult.MATCH;
					}
				}
				else if (isParserContextIdentifier(src, start, i - start)) {
					return ContextRefScanResult.MATCH;
				}
				continue;
			}
			i += Character.charCount(cp);
		}
		return ContextRefScanResult.NONE;
	}

	/**
	 * Checks whether a JLS &sect;3.3 Unicode escape inside a string or
	 * character literal decodes to a quote, backslash, or line terminator
	 * ({@code "}, {@code '}, {@code \}, {@code \n}, {@code \r}) or is malformed,
	 * which could close or shift the literal prior to lexical tokenization.
	 */
	private static boolean isLiteralDelimiterUnicodeEscape(String src, int pos, int len) {
		while (pos < len && src.charAt(pos) == 'u') {
			pos++;
		}
		if (pos + 4 > len) {
			return true;
		}
		int code = 0;
		for (int k = 0; k < 4; k++) {
			int d = Character.digit(src.charAt(pos + k), 16);
			if (d < 0) {
				return true;
			}
			code = (code << 4) | d;
		}
		return code == '"' || code == '\'' || code == '\\' || code == '\n' || code == '\r';
	}

	/**
	 * Returns {@code true} iff {@code predicateText} matches the runtime's
	 * closed cross-stage predicate deduplication allow-list (matching
	 * {@code org.antlr.v4.runtime.atn.PredicateAllowListMatcher} verbatim):
	 * boolean literals combined with {@code &&}, {@code ||}, {@code !}, and
	 * parentheses, and {@code _input.LA(<decimal int>)} compared via
	 * {@code ==} or {@code !=} to a decimal integer or {@code Token.EOF}.
	 *
	 * <p>Used by Java code generation so {@code getSempredText(int, int)} is
	 * emitted only for grammars containing at least one allow-listed predicate,
	 * keeping generated parser bytecode size unchanged for all other grammars.</p>
	 */
	public static boolean isAllowListedPurePredicate(String predicateText) {
		if (predicateText == null) {
			return false;
		}
		int start = 0;
		int end = predicateText.length();
		while (start < end && isAsciiSpace(predicateText.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiSpace(predicateText.charAt(end - 1))) {
			end--;
		}
		if (start >= end) {
			return false;
		}
		if (predicateText.charAt(start) == '{') {
			if (end - start >= 3 && predicateText.charAt(end - 2) == '}' && predicateText.charAt(end - 1) == '?') {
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
		AllowListParser parser = new AllowListParser(predicateText, start, end);
		return parser.parseOrExpr(0) && parser.skipIgnorable() && parser.pos == parser.end && !parser.inconclusive;
	}

	private static boolean isAsciiSpace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
	}

	private static final class AllowListParser {
		private static final int MAX_DEPTH = 64;
		final String s;
		final int end;
		int pos;
		boolean inconclusive;

		AllowListParser(String s, int start, int end) {
			this.s = s;
			this.pos = start;
			this.end = end;
		}

		boolean skipIgnorable() {
			while (pos < end) {
				char c = s.charAt(pos);
				if (isAsciiSpace(c)) {
					pos++;
					continue;
				}
				if (c == '\\') {
					inconclusive = true;
					return false;
				}
				if (c == '/' && pos + 1 < end) {
					char next = s.charAt(pos + 1);
					if (next == '/') {
						pos += 2;
						while (pos < end) {
							char ch = s.charAt(pos++);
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
							char ch = s.charAt(pos);
							if (ch == '\\') {
								inconclusive = true;
								return false;
							}
							if (ch == '*' && pos + 1 < end && s.charAt(pos + 1) == '/') {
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

		boolean parseOrExpr(int depth) {
			if (depth > MAX_DEPTH || !parseAndExpr(depth + 1)) {
				return false;
			}
			while (skipIgnorable() && matchTwo('|', '|')) {
				if (!parseAndExpr(depth + 1)) {
					return false;
				}
			}
			return !inconclusive;
		}

		boolean parseAndExpr(int depth) {
			if (depth > MAX_DEPTH || !parseUnaryExpr(depth + 1)) {
				return false;
			}
			while (skipIgnorable() && matchTwo('&', '&')) {
				if (!parseUnaryExpr(depth + 1)) {
					return false;
				}
			}
			return !inconclusive;
		}

		boolean parseUnaryExpr(int depth) {
			if (depth > MAX_DEPTH || !skipIgnorable() || pos >= end) {
				return false;
			}
			char c = s.charAt(pos);
			if (c == '!' && (pos + 1 >= end || s.charAt(pos + 1) != '=')) {
				pos++;
				return parseUnaryExpr(depth + 1);
			}
			if (c == '(') {
				pos++;
				if (!parseOrExpr(depth + 1)) {
					return false;
				}
				return skipIgnorable() && matchChar(')');
			}
			return parsePrimary();
		}

		boolean parsePrimary() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			if (matchKeyword("true") || matchKeyword("false")) {
				return true;
			}
			if (peekKeyword("_input")) {
				return parseLaCall() && skipIgnorable() && matchEqOp() && parseIntOrEof();
			}
			return parseIntOrEof() && skipIgnorable() && matchEqOp() && parseLaCall();
		}

		boolean parseLaCall() {
			return skipIgnorable()
				&& matchKeyword("_input")
				&& skipIgnorable()
				&& matchChar('.')
				&& skipIgnorable()
				&& matchKeyword("LA")
				&& skipIgnorable()
				&& matchChar('(')
				&& parseSignedDecInt()
				&& skipIgnorable()
				&& matchChar(')');
		}

		boolean parseIntOrEof() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			if (matchKeyword("Token")) {
				return skipIgnorable() && matchChar('.') && skipIgnorable() && matchKeyword("EOF");
			}
			return parseSignedDecInt();
		}

		boolean parseSignedDecInt() {
			if (!skipIgnorable() || pos >= end) {
				return false;
			}
			boolean negative = false;
			char c = s.charAt(pos);
			if (c == '+' || c == '-') {
				negative = (c == '-');
				pos++;
				if (!skipIgnorable() || pos >= end) {
					return false;
				}
				c = s.charAt(pos);
			}
			if (c < '0' || c > '9') {
				return false;
			}
			long limit = negative ? 2147483648L : 2147483647L;
			if (c == '0') {
				pos++;
				if (pos < end) {
					char next = s.charAt(pos);
					if ((next >= '0' && next <= '9') || next == '.' || Character.isJavaIdentifierPart(next)) {
						return false;
					}
				}
				return true;
			}
			long val = 0L;
			while (pos < end) {
				char d = s.charAt(pos);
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
				char next = s.charAt(pos);
				if (next == '.' || Character.isJavaIdentifierPart(next)) {
					return false;
				}
			}
			return true;
		}

		boolean matchChar(char expected) {
			if (pos < end && s.charAt(pos) == expected) {
				pos++;
				return true;
			}
			return false;
		}

		boolean matchTwo(char first, char second) {
			if (pos + 1 < end && s.charAt(pos) == first && s.charAt(pos + 1) == second) {
				pos += 2;
				return true;
			}
			return false;
		}

		boolean matchEqOp() {
			return matchTwo('=', '=') || matchTwo('!', '=');
		}

		boolean peekKeyword(String kw) {
			int klen = kw.length();
			if (pos + klen > end || !s.regionMatches(pos, kw, 0, klen)) {
				return false;
			}
			return pos + klen == end || !Character.isJavaIdentifierPart(s.charAt(pos + klen));
		}

		boolean matchKeyword(String kw) {
			if (peekKeyword(kw)) {
				pos += kw.length();
				return true;
			}
			return false;
		}
	}
}
