/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Objects;

/**
 * Immutable diagnostic context passed to an {@link ErrorMessageCatalog} when
 * formatting a syntax error message.
 *
 * <p>All formatted token and expected-set helpers sanitize control characters,
 * ANSI escape sequences, BiDi overrides, and line breaks, and bound displayed
 * untrusted input lengths to prevent log injection or excessive diagnostic
 * allocation.</p>
 *
 * @since 4.13.2.25
 */
public final class ErrorMessageContext {
	/** Maximum length of a sanitized single token display before truncation. */
	public static final int MAX_DISPLAY_TOKEN_CHARS = 128;

	/** Maximum length of a sanitized expected-token summary before truncation. */
	private static final int MAX_DISPLAY_EXPECTED_CHARS = 256;

	private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

	/**
	 * Classification of the parser error site that triggered diagnostic formatting.
	 *
	 * @since 4.13.2.25
	 */
	public enum SiteKind {
		/** Token match failure (missing token or input mismatch). */
		MATCH,
		/** Missing list separator inferred inside a {@code (SEP elem)*} loop. */
		MISSING_SEP,
		/** Decision failure with no viable alternative. */
		NO_VIABLE_ALT,
		/** Extraneous/unwanted input token deletion or loop-back skip. */
		UNWANTED,
		/** Failed semantic predicate. */
		PREDICATE
	}

	@NotNull
	private final Parser recognizer;
	private final int ruleIndex;
	private final int altNumber;
	private final int callerRuleIndex;
	private final int stateNumber;
	@NotNull
	private final SiteKind siteKind;
	private final int expectedTokenType;
	private final int offendingTokenType;
	@Nullable
	private final IntervalSet expectedTokens;
	@Nullable
	private final Token prevToken;
	@Nullable
	private final Token offendingToken;

	/**
	 * Constructs an immutable diagnostic context for a parser error site.
	 *
	 * @param recognizer active parser instance
	 * @param ruleIndex active rule index, or {@code -1} if unavailable
	 * @param altNumber active alternative number (or {@code 0} when unavailable)
	 * @param callerRuleIndex immediate caller rule index, or {@code -1} at root
	 * @param stateNumber ATN state number at the error site
	 * @param siteKind classification of the error site
	 * @param expectedTokenType primary expected token type, or {@link Token#INVALID_TYPE}
	 * @param offendingTokenType offending token type, or {@link Token#INVALID_TYPE}
	 * @param expectedTokens expected token set at the error site, if available
	 * @param prevToken previous token on the default channel, if available
	 * @param offendingToken offending token at the error site, if available
	 */
	public ErrorMessageContext(@NotNull Parser recognizer,
							   int ruleIndex,
							   int altNumber,
							   int callerRuleIndex,
							   int stateNumber,
							   @NotNull SiteKind siteKind,
							   int expectedTokenType,
							   int offendingTokenType,
							   @Nullable IntervalSet expectedTokens,
							   @Nullable Token prevToken,
							   @Nullable Token offendingToken)
	{
		this.recognizer = Objects.requireNonNull(recognizer, "recognizer");
		this.ruleIndex = ruleIndex;
		this.altNumber = altNumber;
		this.callerRuleIndex = callerRuleIndex;
		this.stateNumber = stateNumber;
		this.siteKind = Objects.requireNonNull(siteKind, "siteKind");
		this.expectedTokenType = expectedTokenType;
		this.offendingTokenType = offendingTokenType;
		this.expectedTokens = expectedTokens;
		this.prevToken = prevToken;
		this.offendingToken = offendingToken;
	}

	/**
	 * Returns the active parser instance.
	 *
	 * @return active parser
	 */
	@NotNull
	public Parser getRecognizer() {
		return recognizer;
	}

	/**
	 * Returns the active rule index, or {@code -1} when unavailable.
	 *
	 * @return rule index
	 */
	public int getRuleIndex() {
		return ruleIndex;
	}

	/**
	 * Returns the active outer alternative number, or {@code 0} when unavailable.
	 *
	 * @return alternative number
	 */
	public int getAltNumber() {
		return altNumber;
	}

	/**
	 * Returns the immediate caller rule index, or {@code -1} at the root rule.
	 *
	 * @return caller rule index
	 */
	public int getCallerRuleIndex() {
		return callerRuleIndex;
	}

	/**
	 * Returns the ATN state number associated with the error site.
	 *
	 * @return ATN state number
	 */
	public int getStateNumber() {
		return stateNumber;
	}

	/**
	 * Returns the error site classification.
	 *
	 * @return error site kind
	 */
	@NotNull
	public SiteKind getSiteKind() {
		return siteKind;
	}

	/**
	 * Returns the primary expected token type, or {@link Token#INVALID_TYPE}.
	 *
	 * @return expected token type
	 */
	public int getExpectedTokenType() {
		return expectedTokenType;
	}

	/**
	 * Returns the offending token type, or {@link Token#INVALID_TYPE}.
	 *
	 * @return offending token type
	 */
	public int getOffendingTokenType() {
		return offendingTokenType;
	}

	/**
	 * Returns the expected token set, if available.
	 *
	 * @return expected token set, or {@code null}
	 */
	@Nullable
	public IntervalSet getExpectedTokens() {
		return expectedTokens;
	}

	/**
	 * Returns the immediately preceding token, if available.
	 *
	 * @return preceding token, or {@code null}
	 */
	@Nullable
	public Token getPrevToken() {
		return prevToken;
	}

	/**
	 * Returns the offending token, if available.
	 *
	 * @return offending token, or {@code null}
	 */
	@Nullable
	public Token getOffendingToken() {
		return offendingToken;
	}

	/**
	 * Returns the 1-based source line number of the offending token, or {@code 0}.
	 *
	 * @return source line number
	 */
	public int getLine() {
		return offendingToken != null ? offendingToken.getLine() : 0;
	}

	/**
	 * Returns the 0-based character column of the offending token, or {@code -1}.
	 *
	 * @return character position in line
	 */
	public int getCharPositionInLine() {
		return offendingToken != null ? offendingToken.getCharPositionInLine() : -1;
	}

	/**
	 * Formats the offending token text safely, escaping control/ANSI characters
	 * and bounding display length to {@value #MAX_DISPLAY_TOKEN_CHARS} characters.
	 *
	 * @return sanitized offending token display
	 */
	@NotNull
	public String formatFound() {
		return formatTokenDisplay(offendingToken);
	}

	/**
	 * Formats the vocabulary display name of the offending token type.
	 *
	 * @return sanitized offending token type display name
	 */
	@NotNull
	public String formatFoundType() {
		Vocabulary vocab = recognizer.getVocabulary();
		String name = vocab != null ? vocab.getDisplayName(offendingTokenType) : String.valueOf(offendingTokenType);
		return sanitize(name, MAX_DISPLAY_TOKEN_CHARS);
	}

	/**
	 * Formats the immediately preceding token safely, escaping control/ANSI
	 * characters and bounding display length to {@value #MAX_DISPLAY_TOKEN_CHARS} characters.
	 *
	 * @return sanitized preceding token display
	 */
	@NotNull
	public String formatPrev() {
		return formatTokenDisplay(prevToken);
	}

	/**
	 * Formats the expected token set using the parser's vocabulary, sanitized and bounded.
	 *
	 * @return sanitized expected token display
	 */
	@NotNull
	public String formatExpected() {
		Vocabulary vocab = recognizer.getVocabulary();
		if (expectedTokens != null && !expectedTokens.isNil()) {
			String raw = vocab != null ? expectedTokens.toString(vocab) : expectedTokens.toString();
			return sanitize(raw, MAX_DISPLAY_EXPECTED_CHARS);
		}
		if (expectedTokenType != Token.INVALID_TYPE) {
			String name = vocab != null ? vocab.getDisplayName(expectedTokenType) : String.valueOf(expectedTokenType);
			return sanitize(name, MAX_DISPLAY_TOKEN_CHARS);
		}
		return "";
	}

	/**
	 * Formats the expected token set with rule-level condensation, sanitized and bounded.
	 *
	 * @return sanitized condensed expected display
	 */
	@NotNull
	public String formatExpectedCondensed() {
		if (expectedTokens != null && !expectedTokens.isNil()) {
			return sanitize(ParserDiagnostics.formatExpectedSummary(recognizer, expectedTokens), MAX_DISPLAY_EXPECTED_CHARS);
		}
		return formatExpected();
	}

	/**
	 * Returns the active parser rule name, or an empty string if unavailable.
	 *
	 * @return active rule name
	 */
	@NotNull
	public String formatRule() {
		return resolveRuleName(ruleIndex);
	}

	/**
	 * Returns the immediate caller rule name, or an empty string at root.
	 *
	 * @return caller rule name
	 */
	@NotNull
	public String formatCaller() {
		return resolveRuleName(callerRuleIndex);
	}

	@NotNull
	private String resolveRuleName(int index) {
		String[] names = recognizer.getRuleNames();
		if (names != null && index >= 0 && index < names.length && names[index] != null) {
			return sanitize(names[index], MAX_DISPLAY_TOKEN_CHARS);
		}
		return "";
	}

	@NotNull
	private static String formatTokenDisplay(@Nullable Token token) {
		if (token == null) {
			return "<no token>";
		}
		String s = token.getText();
		if (s == null) {
			int type = token.getType();
			s = type == Token.EOF ? "<EOF>" : "<" + type + ">";
		}
		return "'" + sanitize(s, MAX_DISPLAY_TOKEN_CHARS) + "'";
	}

	/**
	 * Escapes line breaks, tabs, ANSI escape bytes, ASCII/C1 control characters,
	 * and Unicode BiDi override/line-separator controls, truncating cleanly at
	 * {@code maxChars} without splitting surrogate pairs.
	 *
	 * @param raw raw untrusted text
	 * @param maxChars maximum output characters before ellipsis
	 * @return sanitized text
	 */
	@NotNull
	public static String sanitize(@Nullable String raw, int maxChars) {
		if (raw == null || raw.isEmpty()) {
			return "";
		}
		int cap = Math.max(4, maxChars);
		StringBuilder sb = new StringBuilder(Math.min(raw.length(), cap) + 8);
		int len = raw.length();
		for (int i = 0; i < len; i++) {
			char c = raw.charAt(i);
			if (sb.length() >= cap) {
				if (sb.length() > 0 && Character.isHighSurrogate(sb.charAt(sb.length() - 1))) {
					sb.setLength(sb.length() - 1);
				}
				sb.append("...");
				return sb.toString();
			}
			if (c == '\n') {
				sb.append("\\n");
			}
			else if (c == '\r') {
				sb.append("\\r");
			}
			else if (c == '\t') {
				sb.append("\\t");
			}
			else if (isControlOrBidi(c)) {
				appendHexEscape(sb, c);
			}
			else if (Character.isHighSurrogate(c)) {
				if (i + 1 < len && Character.isLowSurrogate(raw.charAt(i + 1))) {
					if (sb.length() + 2 > cap) {
						sb.append("...");
						return sb.toString();
					}
					sb.append(c).append(raw.charAt(++i));
				}
				else {
					appendHexEscape(sb, c);
				}
			}
			else if (Character.isLowSurrogate(c)) {
				appendHexEscape(sb, c);
			}
			else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	private static boolean isControlOrBidi(char c) {
		return c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F)
			|| c == 0x061C || c == 0x200E || c == 0x200F
			|| (c >= 0x2028 && c <= 0x202E)
			|| (c >= 0x2066 && c <= 0x2069);
	}

	private static void appendHexEscape(@NotNull StringBuilder sb, char c) {
		sb.append("\\u")
			.append(HEX_DIGITS[(c >>> 12) & 0xF])
			.append(HEX_DIGITS[(c >>> 8) & 0xF])
			.append(HEX_DIGITS[(c >>> 4) & 0xF])
			.append(HEX_DIGITS[c & 0xF]);
	}
}
