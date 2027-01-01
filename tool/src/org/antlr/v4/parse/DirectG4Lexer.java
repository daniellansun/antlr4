/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;

import java.util.Arrays;

/**
 * Clean-room single-pass {@code .g4} lexer mirroring {@code ANTLRLexer.g} on
 * valid ANTLR 4 grammars without loading ANTLR 3's {@code ANTLRLexer},
 * {@code Lexer}, or DFA classes.
 *
 * <p>Uses only compile-time {@code static final int} token-type constants from
 * {@link ANTLRParser} so neither {@code ANTLRParser} nor {@code ANTLRLexer} is
 * loaded at runtime. Any lexical error, malformed escape, unterminated literal
 * or block, {@code // $ANTLR} directive, or legacy v3 construct throws
 * {@link DirectG4TokenStream.Fallback#INSTANCE} so callers fall back cleanly to
 * {@link ToolANTLRLexer}.</p>
 */
final class DirectG4Lexer {
	private static final int COMMENTS_CHANNEL = 2;

	private final CharStream input;
	private final String text;
	private final int len;

	private int pos;
	private int line = 1;
	private int charPosInLine;
	private boolean isLexerRule;

	private CommonToken[] allTokens;
	private int tokenCount;
	private int[] defaultPositions;
	private int defaultCount;

	private DirectG4Lexer(CharStream input, String text) {
		this.input = input;
		this.text = text;
		this.len = text.length();
		int est = Math.max(32, len >>> 2);
		this.allTokens = new CommonToken[est];
		this.defaultPositions = new int[est];
	}

	static DirectG4TokenStream tokenize(CharStream in) {
		int size = in.size();
		String src = size <= 0 ? "" : in.substring(0, size - 1);
		DirectG4Lexer lexer = new DirectG4Lexer(in, src);
		return lexer.scanAll();
	}

	private DirectG4TokenStream scanAll() {
		while (pos < len) {
			int start = pos;
			int startLine = line;
			int startCol = charPosInLine;
			char c = text.charAt(pos);

			if (c == '\uFEFF') {
				advanceOne();
				continue;
			}
			if (isWs(c)) {
				advanceOne();
				while (pos < len && isWs(text.charAt(pos))) {
					advanceOne();
				}
				emit(ANTLRParser.WS, Token.HIDDEN_CHANNEL, start, pos - 1, startLine, startCol, null);
				continue;
			}
			if (c == '/') {
				scanComment(start, startLine, startCol);
				continue;
			}
			if (c == '\'') {
				scanStringLiteral(start, startLine, startCol);
				continue;
			}
			if (c == '[') {
				scanArgOrCharset(start, startLine, startCol);
				continue;
			}
			if (c == '{') {
				scanActionOrSempred(start, startLine, startCol);
				continue;
			}
			if (c >= '0' && c <= '9') {
				advanceOne();
				while (pos < len) {
					char d = text.charAt(pos);
					if (d < '0' || d > '9') {
						break;
					}
					advanceOne();
				}
				emit(ANTLRParser.INT, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
				continue;
			}
			if (isNameStartChar(c)) {
				scanIdOrKeyword(start, startLine, startCol);
				continue;
			}
			scanPunctuation(c, start, startLine, startCol);
		}

		CommonToken eof = new CommonToken(input, Token.EOF, Token.DEFAULT_CHANNEL, len, len - 1);
		eof.setLine(line);
		eof.setCharPositionInLine(charPosInLine);
		eof.setTokenIndex(tokenCount);

		CommonToken[] trimmedAll = tokenCount == allTokens.length
			? allTokens
			: Arrays.copyOf(allTokens, tokenCount);
		return new DirectG4TokenStream(input, trimmedAll, defaultPositions, defaultCount, eof);
	}

	private void scanComment(int start, int startLine, int startCol) {
		advanceOne(); // '/'
		if (pos >= len) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		char next = text.charAt(pos);
		if (next == '/') {
			advanceOne();
			if (startsWith(" $ANTLR", pos)) {
				scanAntlrSrcDirective();
				emit(ANTLRParser.COMMENT, COMMENTS_CHANNEL, start, pos - 1, startLine, startCol, null);
				return;
			}
			while (pos < len) {
				char ch = text.charAt(pos);
				if (ch == '\n' || ch == '\r') {
					break;
				}
				advanceOne();
			}
			emit(ANTLRParser.COMMENT, COMMENTS_CHANNEL, start, pos - 1, startLine, startCol, null);
			return;
		}
		if (next == '*') {
			advanceOne();
			int type = ANTLRParser.COMMENT;
			if (pos < len && text.charAt(pos) == '*' && (pos + 1 >= len || text.charAt(pos + 1) != '/')) {
				advanceOne();
				type = ANTLRParser.DOC_COMMENT;
			}
			while (pos < len) {
				if (text.charAt(pos) == '*' && pos + 1 < len && text.charAt(pos + 1) == '/') {
					advanceOne();
					advanceOne();
					emit(type, COMMENTS_CHANNEL, start, pos - 1, startLine, startCol, null);
					return;
				}
				advanceOne();
			}
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private void scanStringLiteral(int start, int startLine, int startCol) {
		advanceOne(); // '\''
		while (pos < len) {
			char ch = text.charAt(pos);
			if (ch == '\'') {
				advanceOne();
				emit(ANTLRParser.STRING_LITERAL, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
				return;
			}
			if (ch == '\r' || ch == '\n') {
				throw DirectG4TokenStream.Fallback.INSTANCE;
			}
			if (ch == '\\') {
				advanceOne();
				if (pos >= len) {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
				char esc = text.charAt(pos);
				if (esc == 'b' || esc == 't' || esc == 'n' || esc == 'f'
						|| esc == 'r' || esc == '\'' || esc == '\\') {
					advanceOne();
				}
				else if (esc == 'u') {
					advanceOne();
					if (pos < len && text.charAt(pos) == '{') {
						scanExtendedUnicodeEscape(start);
					}
					else {
						for (int i = 0; i < 4; i++) {
							if (pos >= len || !isHexDigit(text.charAt(pos))) {
								throw DirectG4TokenStream.Fallback.INSTANCE;
							}
							advanceOne();
						}
					}
				}
				else {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
			}
			else {
				advanceOne();
			}
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private void scanArgOrCharset(int start, int startLine, int startCol) {
		if (inLexerRule()) {
			advanceOne(); // '['
			while (pos < len) {
				char ch = text.charAt(pos);
				if (ch == ']') {
					advanceOne();
					emit(ANTLRParser.LEXER_CHAR_SET, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
					return;
				}
				if (ch == '\r' || ch == '\n') {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
				if (ch == '\\') {
					advanceOne();
					if (pos >= len) {
						throw DirectG4TokenStream.Fallback.INSTANCE;
					}
					char esc = text.charAt(pos);
					if (esc == '\r' || esc == '\n') {
						throw DirectG4TokenStream.Fallback.INSTANCE;
					}
					advanceOne();
				}
				else {
					advanceOne();
				}
			}
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		scanArgAction(0);
		String stripped = text.substring(start + 1, pos - 1);
		emit(ANTLRParser.ARG_ACTION, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, stripped);
	}

	private void scanArgAction(int depth) {
		if (depth > 64) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		advanceOne(); // '['
		while (pos < len) {
			char ch = text.charAt(pos);
			if (ch == ']') {
				advanceOne();
				return;
			}
			if (ch == '[') {
				scanArgAction(depth + 1);
			}
			else if (ch == '"') {
				scanActionQuoted('"');
			}
			else if (ch == '\'') {
				scanActionQuoted('\'');
			}
			else {
				advanceOne();
			}
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private void scanActionOrSempred(int start, int startLine, int startCol) {
		scanNestedAction(0);
		int type = ANTLRParser.ACTION;
		if (pos < len && text.charAt(pos) == '?') {
			advanceOne();
			type = ANTLRParser.SEMPRED;
			int look = pos;
			while (look < len && isWs(text.charAt(look))) {
				look++;
			}
			if (look + 1 < len && text.charAt(look) == '=' && text.charAt(look + 1) == '>') {
				throw DirectG4TokenStream.Fallback.INSTANCE;
			}
		}
		emit(type, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
	}

	private void scanNestedAction(int depth) {
		if (depth > 64) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		advanceOne(); // '{'
		while (pos < len) {
			char ch = text.charAt(pos);
			if (ch == '}') {
				advanceOne();
				return;
			}
			if (ch == '{') {
				scanNestedAction(depth + 1);
			}
			else if (ch == '"') {
				scanActionQuoted('"');
			}
			else if (ch == '\'') {
				scanActionQuoted('\'');
			}
			else if (ch == '\\') {
				advanceOne();
				if (pos >= len) {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
				advanceOne();
			}
			else if (ch == '/') {
				advanceOne();
				if (pos < len && text.charAt(pos) == '/') {
					advanceOne();
					if (startsWith(" $ANTLR", pos)) {
						scanAntlrSrcDirective();
					}
					else {
						while (pos < len && text.charAt(pos) != '\n' && text.charAt(pos) != '\r') {
							advanceOne();
						}
					}
				}
				else if (pos < len && text.charAt(pos) == '*') {
					advanceOne();
					boolean closed = false;
					while (pos < len) {
						if (text.charAt(pos) == '*' && pos + 1 < len && text.charAt(pos + 1) == '/') {
							advanceOne();
							advanceOne();
							closed = true;
							break;
						}
						advanceOne();
					}
					if (!closed) {
						throw DirectG4TokenStream.Fallback.INSTANCE;
					}
				}
			}
			else {
				advanceOne();
			}
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private void scanActionQuoted(char quote) {
		advanceOne();
		while (pos < len) {
			char ch = text.charAt(pos);
			if (ch == quote) {
				advanceOne();
				return;
			}
			if (ch == '\\') {
				advanceOne();
				if (pos >= len) {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
				advanceOne();
			}
			else {
				advanceOne();
			}
		}
		throw DirectG4TokenStream.Fallback.INSTANCE;
	}

	private void scanIdOrKeyword(int start, int startLine, int startCol) {
		advanceOne();
		while (pos < len && isNameChar(text.charAt(pos))) {
			advanceOne();
		}
		int end = pos;
		int wordLen = end - start;
		int kwType = matchKeyword(start, wordLen);
		if (kwType == ANTLRParser.OPTIONS || kwType == ANTLRParser.TOKENS_SPEC || kwType == ANTLRParser.CHANNELS) {
			int look = pos;
			while (look < len && isWs(text.charAt(look))) {
				look++;
			}
			if (look >= len || text.charAt(look) != '{') {
				throw DirectG4TokenStream.Fallback.INSTANCE;
			}
			while (pos <= look) {
				advanceOne();
			}
			emit(kwType, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
			return;
		}
		if (kwType != 0) {
			emit(kwType, Token.DEFAULT_CHANNEL, start, end - 1, startLine, startCol, null);
			return;
		}
		int idType = Character.isUpperCase(text.charAt(start))
			? ANTLRParser.TOKEN_REF
			: ANTLRParser.RULE_REF;
		emit(idType, Token.DEFAULT_CHANNEL, start, end - 1, startLine, startCol, null);
	}

	private int matchKeyword(int start, int wordLen) {
		switch (wordLen) {
			case 4:
				return text.regionMatches(start, "mode", 0, 4) ? ANTLRParser.MODE : 0;
			case 5:
				if (text.regionMatches(start, "lexer", 0, 5)) return ANTLRParser.LEXER;
				if (text.regionMatches(start, "catch", 0, 5)) return ANTLRParser.CATCH;
				return 0;
			case 6:
				if (text.regionMatches(start, "parser", 0, 6)) return ANTLRParser.PARSER;
				if (text.regionMatches(start, "import", 0, 6)) return ANTLRParser.IMPORT;
				if (text.regionMatches(start, "locals", 0, 6)) return ANTLRParser.LOCALS;
				if (text.regionMatches(start, "throws", 0, 6)) return ANTLRParser.THROWS;
				if (text.regionMatches(start, "tokens", 0, 6)) return ANTLRParser.TOKENS_SPEC;
				return 0;
			case 7:
				if (text.regionMatches(start, "grammar", 0, 7)) return ANTLRParser.GRAMMAR;
				if (text.regionMatches(start, "returns", 0, 7)) return ANTLRParser.RETURNS;
				if (text.regionMatches(start, "finally", 0, 7)) return ANTLRParser.FINALLY;
				if (text.regionMatches(start, "options", 0, 7)) return ANTLRParser.OPTIONS;
				return 0;
			case 8:
				if (text.regionMatches(start, "fragment", 0, 8)) return ANTLRParser.FRAGMENT;
				if (text.regionMatches(start, "channels", 0, 8)) return ANTLRParser.CHANNELS;
				return 0;
			default:
				return 0;
		}
	}

	private void scanPunctuation(char c, int start, int startLine, int startCol) {
		int type;
		switch (c) {
			case ':':
				advanceOne();
				if (pos < len && text.charAt(pos) == ':') {
					advanceOne();
					type = ANTLRParser.COLONCOLON;
				}
				else {
					updateIsLexerRuleOnColon();
					type = ANTLRParser.COLON;
				}
				break;
			case ',': advanceOne(); type = ANTLRParser.COMMA; break;
			case ';': advanceOne(); type = ANTLRParser.SEMI; break;
			case '(': advanceOne(); type = ANTLRParser.LPAREN; break;
			case ')': advanceOne(); type = ANTLRParser.RPAREN; break;
			case '-':
				advanceOne();
				if (pos < len && text.charAt(pos) == '>') {
					advanceOne();
					type = ANTLRParser.RARROW;
				}
				else {
					throw DirectG4TokenStream.Fallback.INSTANCE;
				}
				break;
			case '<': advanceOne(); type = ANTLRParser.LT; break;
			case '>': advanceOne(); type = ANTLRParser.GT; break;
			case '=':
				advanceOne();
				if (pos < len && text.charAt(pos) == '>') {
					throw DirectG4TokenStream.Fallback.INSTANCE; // v3 SYNPRED
				}
				type = ANTLRParser.ASSIGN;
				break;
			case '?': advanceOne(); type = ANTLRParser.QUESTION; break;
			case '*': advanceOne(); type = ANTLRParser.STAR; break;
			case '+':
				advanceOne();
				if (pos < len && text.charAt(pos) == '=') {
					advanceOne();
					type = ANTLRParser.PLUS_ASSIGN;
				}
				else {
					type = ANTLRParser.PLUS;
				}
				break;
			case '|': advanceOne(); type = ANTLRParser.OR; break;
			case '$': advanceOne(); type = ANTLRParser.DOLLAR; break;
			case '.':
				advanceOne();
				if (pos < len && text.charAt(pos) == '.') {
					advanceOne();
					type = ANTLRParser.RANGE;
				}
				else {
					type = ANTLRParser.DOT;
				}
				break;
			case '@': advanceOne(); type = ANTLRParser.AT; break;
			case '#': advanceOne(); type = ANTLRParser.POUND; break;
			case '~': advanceOne(); type = ANTLRParser.NOT; break;
			case '}': advanceOne(); type = ANTLRParser.RBRACE; break;
			default:
				throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		emit(type, Token.DEFAULT_CHANNEL, start, pos - 1, startLine, startCol, null);
	}

	private boolean inLexerRule() {
		for (int i = tokenCount - 1; i >= 0; i--) {
			int ttype = allTokens[i].getType();
			if (ttype == ANTLRParser.COLON) {
				return isLexerRule;
			}
			if (ttype == ANTLRParser.SEMI) {
				return false;
			}
		}
		return false;
	}

	private void updateIsLexerRuleOnColon() {
		boolean withinOptionsBlock = false;
		int angleDepth = 0;
		for (int i = tokenCount - 1; i >= 0; i--) {
			int ttype = allTokens[i].getType();
			if (withinOptionsBlock) {
				if (ttype == ANTLRParser.OPTIONS) {
					withinOptionsBlock = false;
				}
			}
			else if (ttype == ANTLRParser.RBRACE) {
				withinOptionsBlock = true;
			}
			else if (ttype == ANTLRParser.SEMI) {
				return;
			}
			else if (ttype == ANTLRParser.GT) {
				angleDepth++;
			}
			else if (ttype == ANTLRParser.LT) {
				if (angleDepth > 0) {
					angleDepth--;
				}
			}
			else if (angleDepth == 0) {
				if (ttype == ANTLRParser.RULE_REF) {
					isLexerRule = false;
					return;
				}
				if (ttype == ANTLRParser.TOKEN_REF) {
					isLexerRule = true;
					return;
				}
				if (ttype == ANTLRParser.LPAREN) {
					return;
				}
			}
		}
	}

	private void emit(int type, int channel, int start, int stop,
					  int startLine, int startCol, String explicitText)
	{
		CommonToken tok = new CommonToken(input, type, channel, start, stop);
		tok.setLine(startLine);
		tok.setCharPositionInLine(startCol);
		if (explicitText != null) {
			tok.setText(explicitText);
		}
		int idx = tokenCount;
		tok.setTokenIndex(idx);
		if (idx == allTokens.length) {
			allTokens = Arrays.copyOf(allTokens, allTokens.length << 1);
		}
		allTokens[idx] = tok;
		tokenCount = idx + 1;
		if (channel == Token.DEFAULT_CHANNEL) {
			if (defaultCount == defaultPositions.length) {
				defaultPositions = Arrays.copyOf(defaultPositions, defaultPositions.length << 1);
			}
			defaultPositions[defaultCount++] = idx;
		}
	}

	private void advanceOne() {
		if (text.charAt(pos++) == '\n') {
			line++;
			charPosInLine = 0;
		}
		else {
			charPosInLine++;
		}
	}

	private void scanAntlrSrcDirective() {
		if (!startsWith(" $ANTLRsrc", pos)) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		for (int i = 0; i < 10; i++) {
			advanceOne();
		}
		if (!consumeInlineWsPlus()) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		if (pos >= len || text.charAt(pos) != '"') {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		scanActionQuoted('"');
		if (!consumeInlineWsPlus()) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		if (pos >= len || !isAsciiDigit(text.charAt(pos))) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		while (pos < len && isAsciiDigit(text.charAt(pos))) {
			advanceOne();
		}
	}

	private boolean consumeInlineWsPlus() {
		int startPos = pos;
		while (pos < len && isInlineWs(text.charAt(pos))) {
			advanceOne();
		}
		return pos > startPos;
	}

	private void scanExtendedUnicodeEscape(int tokenStart) {
		advanceOne(); // '{'
		int hexCount = 0;
		while (pos < len && isHexDigit(text.charAt(pos))) {
			advanceOne();
			hexCount++;
		}
		if (hexCount == 0 || hexCount > 6 || pos >= len || text.charAt(pos) != '}') {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
		advanceOne(); // '}'
		// Match ANTLRLexer.g:640 (getCharIndex() - state.tokenStartCharIndex - 6 > 6) fail-closed.
		if (pos - tokenStart - 6 > 6) {
			throw DirectG4TokenStream.Fallback.INSTANCE;
		}
	}

	private boolean startsWith(String prefix, int offset) {
		return text.regionMatches(offset, prefix, 0, prefix.length());
	}

	private static boolean isInlineWs(char c) {
		return c == ' ' || c == '\t' || c == '\f';
	}

	private static boolean isAsciiDigit(char c) {
		return c >= '0' && c <= '9';
	}

	private static boolean isWs(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f';
	}

	private static boolean isHexDigit(char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
	}

	private static boolean isNameStartChar(char c) {
		if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
			return true;
		}
		if (c < 0x00C0) {
			return false;
		}
		return (c <= 0x00D6)
			|| (c >= 0x00D8 && c <= 0x00F6)
			|| (c >= 0x00F8 && c <= 0x02FF)
			|| (c >= 0x0370 && c <= 0x037D)
			|| (c >= 0x037F && c <= 0x1FFF)
			|| (c == 0x200C || c == 0x200D)
			|| (c >= 0x2070 && c <= 0x218F)
			|| (c >= 0x2C00 && c <= 0x2FEF)
			|| (c >= 0x3001 && c <= 0xD7FF)
			|| (c >= 0xF900 && c <= 0xFDCF)
			|| (c >= 0xFDF0 && c <= 0xFEFE)
			|| (c >= 0xFF00 && c <= 0xFFFD);
	}

	private static boolean isNameChar(char c) {
		if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
				|| (c >= '0' && c <= '9') || c == '_') {
			return true;
		}
		return isNameStartChar(c)
			|| c == '\u00B7'
			|| (c >= '\u0300' && c <= '\u036F')
			|| (c >= '\u203F' && c <= '\u2040');
	}
}
