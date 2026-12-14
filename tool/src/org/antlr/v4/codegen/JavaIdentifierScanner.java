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
}
