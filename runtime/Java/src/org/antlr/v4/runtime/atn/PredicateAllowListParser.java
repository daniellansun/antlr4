/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private recursive-descent parser and canonicalizer for the closed
 * semantic-predicate allow-list grammar defined by
 * {@link PredicateAllowListMatcher}.
 */
final class PredicateAllowListParser {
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

	private final String src;
	private final int end;
	@Nullable private final PredicateAllowListMatcher.SymbolResolver resolver;
	private final boolean allowSoftKeyword;
	int pos;
	boolean inconclusive;
	boolean hasSoftKeyword;
	boolean hasNonPositiveLookahead;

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

	PredicateAllowListParser(String src, int start, int end,
							 @Nullable PredicateAllowListMatcher.SymbolResolver resolver,
							 boolean allowSoftKeyword)
	{
		this.src = src;
		this.pos = start;
		this.end = end;
		this.resolver = resolver;
		this.allowSoftKeyword = allowSoftKeyword;
	}

	boolean skipIgnorable() {
		while (pos < end) {
			char c = src.charAt(pos);
			if (PredicateAllowListMatcher.isAsciiWhitespace(c)) {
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
		if (peekKeyword("_kw")) {
			return parseSoftKeywordCall();
		}
		if (pos < end && src.charAt(pos) == '"') {
			return parseStringEqualsLtText();
		}
		if (peekKeyword("_input")) {
			return parseInputLedPrimary();
		}
		return parseConstantLedPrimary();
	}

	private boolean parseSoftKeywordCall() {
		if (!allowSoftKeyword || !matchKeyword("_kw") || !skipIgnorable() || !matchChar('(')
			|| !parseSignedDecimalInt()) {
			return false;
		}
		int k = lastInt;
		if (k <= 0) {
			hasNonPositiveLookahead = true;
		}
		if (!skipIgnorable() || !matchChar(',') || !skipIgnorable()
			|| !parseStringLiteral(true) || !skipIgnorable() || !matchChar(')')) {
			return false;
		}
		hasSoftKeyword = true;
		String lit = lastString;
		lastCanon = "KW(" + k + "," + lit.length() + ":" + lit + ")";
		lastPrec = PREC_ATOM;
		return true;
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
		if (k <= 0) {
			hasNonPositiveLookahead = true;
		}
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
			if (lastInt <= 0) {
				hasNonPositiveLookahead = true;
			}
			lastCallKind = CALL_LA;
			lastCallArg = lastInt;
			return true;
		}
		if (!matchKeyword("LT") || !skipIgnorable() || !matchChar('(') || !parseSignedDecimalInt()) {
			return false;
		}
		int k = lastInt;
		if (k <= 0) {
			hasNonPositiveLookahead = true;
		}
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

	private static boolean isBuiltinTokenConstant(@Nullable String qualifier, @NotNull String name) {
		return "EOF".equals(name) && ("Token".equals(qualifier) || "IntStream".equals(qualifier));
	}

	@Nullable
	private static Integer resolveBuiltinChannelConstant(@Nullable String qualifier, @NotNull String name) {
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
		return parseStringLiteral(false);
	}

	private boolean parseStringLiteral(boolean allowNonAsciiUnicode) {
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
				case 'u':
					if (!allowNonAsciiUnicode || pos + 4 > end) {
						inconclusive = true;
						return false;
					}
					int codeUnit = parseHex4(src, pos);
					if (codeUnit < 0x0080) {
						inconclusive = true;
						return false;
					}
					pos += 4;
					sb.append((char) codeUnit);
					break;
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

	private static int parseHex4(String s, int offset) {
		int v = 0;
		for (int i = 0; i < 4; i++) {
			char h = s.charAt(offset + i);
			int d;
			if (h >= '0' && h <= '9') d = h - '0';
			else if (h >= 'a' && h <= 'f') d = h - 'a' + 10;
			else if (h >= 'A' && h <= 'F') d = h - 'A' + 10;
			else return -1;
			v = (v << 4) | d;
		}
		return v;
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
