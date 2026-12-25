/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * High-coverage unit tests for {@link ANTLRLexer} covering Unicode identifier
 * ranges, comments, {@code $ANTLR src} pragmas, actions, argument/charset
 * switching, string/Unicode escape variants, keywords, punctuation, and
 * malformed-input recovery.
 */
public class TestCovIter2ToolCoreAntlrLexer {

	private static final class RecordingLexer extends ANTLRLexer {
		final List<ErrorType> errors = new ArrayList<ErrorType>();

		RecordingLexer(String text) {
			super(new ANTLRStringStream(text));
		}

		@Override
		public void grammarError(ErrorType etype, Token token, Object... args) {
			errors.add(etype);
		}
	}

	private static List<Token> lexAll(RecordingLexer lexer) {
		CommonTokenStream stream = new CommonTokenStream(lexer);
		lexer.tokens = stream;
		stream.fill();
		List<Token> out = new ArrayList<Token>();
		for (int i = 0; i < stream.size(); i++) {
			Token t = stream.get(i);
			if (t.getType() != Token.EOF) {
				out.add(t);
			}
		}
		return out;
	}

	@Test
	public void testUnicodeNameStartCharAndNameCharRangesAndBoundaries() {
		// Cover every NameStartChar range (both lower & upper boundaries) and NameChar ranges
		// as both rule refs (lowercase/other) and token refs (uppercase), plus gap ERRCHARs.
		String[] validIds = new String[] {
			"A09_\u00B7\u0300\u036F\u203F\u2040",
			"zA0\u00C0\u00D6\u00D8\u00F6\u00F8\u02FF",
			"\u00C0\u00D6",
			"\u00D8\u00F6",
			"\u00F8\u02FF",
			"\u0370\u037D",
			"\u037F\u1FFF",
			"\u200C\u200D",
			"\u2070\u218F",
			"\u2C00\u2FEF",
			"\u3001\uD7FF",
			"\uF900\uFDCF",
			"\uFDF0\uFEFE",
			"\uFF00\uFFFD",
			"id\u00B7\u0300\u036F\u203F\u2040\u0370\u037D\u037F\u1FFF\u200C\u200D\u2070\u218F\u2C00\u2FEF\u3001\uD7FF\uF900\uFDCF\uFDF0\uFEFE\uFF00\uFFFD"
		};
		StringBuilder sb = new StringBuilder();
		for (String id : validIds) {
			sb.append(id).append(' ');
		}
		RecordingLexer lex = new RecordingLexer(sb.toString());
		List<Token> toks = lexAll(lex);
		int idCount = 0;
		for (Token t : toks) {
			if (t.getType() == ANTLRLexer.RULE_REF || t.getType() == ANTLRLexer.TOKEN_REF) {
				idCount++;
			}
		}
		assertEquals(validIds.length, idCount);
		assertTrue("Expected zero errors for valid Unicode IDs: " + lex.errors, lex.errors.isEmpty());

		// Boundary gap characters immediately outside NameStartChar/NameChar ranges trigger ERRCHAR -> SYNTAX_ERROR
		char[] gapChars = new char[] {
			'!', '%', '&', '^', '`',
			'\u00B6', '\u00B8', '\u00BF', '\u00D7', '\u00F7',
			'\u037E', '\u2000', '\u200B', '\u200E', '\u203E', '\u2041',
			'\u206F', '\u2190', '\u2BFF', '\u2FF0', '\u3000',
			'\uE000', '\uF8FF', '\uFDD0', '\uFDEF', '\uFFFF'
		};
		StringBuilder gaps = new StringBuilder();
		for (char c : gapChars) {
			gaps.append(c).append(' ');
		}
		RecordingLexer gapLex = new RecordingLexer(gaps.toString());
		lexAll(gapLex);
		assertEquals(gapChars.length, gapLex.errors.size());
		for (ErrorType et : gapLex.errors) {
			assertEquals(ErrorType.SYNTAX_ERROR, et);
		}
	}

	@Test
	public void testCommentsSrcPragmasKeywordsOperatorsBomAndWhitespace() {
		String input =
			"\uFEFF" + // UnicodeBOM skipped
			"// $ANTLR src \"Orig.g4\" 123\n" +
			"// plain line comment\r\n" +
			"// cr line comment\r" +
			"/** javadoc style comment */\n" +
			"/**/\n" +
			"/* multi * star / comment */\n" +
			"/ \n" + // standalone '/' malformed comment
			"options \t\f\r\n { } tokens \n { } channels { }\n" +
			"import fragment lexer parser grammar returns locals throws catch finally mode\n" +
			": :: , ; ( ) -> < > = ? => * + += | $ . .. @ # ~ }\n" +
			"12345 0\n" +
			"/* unterminated block comment";

		RecordingLexer lex = new RecordingLexer(input);
		List<Token> toks = lexAll(lex);

		boolean sawDocComment = false;
		boolean sawComment = false;
		boolean sawSynpred = false;
		boolean sawOptions = false;
		boolean sawTokens = false;
		boolean sawChannels = false;
		for (Token t : toks) {
			if (t.getType() == ANTLRLexer.DOC_COMMENT) sawDocComment = true;
			if (t.getType() == ANTLRLexer.COMMENT) sawComment = true;
			if (t.getType() == ANTLRLexer.SYNPRED) sawSynpred = true;
			if (t.getType() == ANTLRLexer.OPTIONS) sawOptions = true;
			if (t.getType() == ANTLRLexer.TOKENS_SPEC) sawTokens = true;
			if (t.getType() == ANTLRLexer.CHANNELS) sawChannels = true;
		}
		assertTrue(sawDocComment);
		assertTrue(sawComment);
		assertTrue(sawSynpred);
		assertTrue(sawOptions);
		assertTrue(sawTokens);
		assertTrue(sawChannels);
		assertTrue(lex.errors.contains(ErrorType.V3_SYNPRED));
	}

	@Test
	public void testActionsNestedBlocksArgActionVsLexerCharSetAndContextHelpers() throws Exception {
		// Cover ACTION, SEMPRED, v3 gated sempred, NESTED_ACTION (all alts + imbalanced),
		// ARG_ACTION (nested brackets, strings, chars, escapes), LEXER_CHAR_SET (escapes & normal),
		// and COLON -> getRuleOrSubruleStartToken (options block skipping, LPAREN, TOKEN_REF, RULE_REF).
		String valid =
			"r[int a[0], String s = \"a\\\"\\\\b\", char c = '\\''] options { k = 1; } :\n" +
			"  { { int n = 1; } char c1 = 'a'; char c2 = '\\''; String s1 = \"x\\\"y\"; // lc\n /* bc */ \\q z }\n" +
			"  { true }?\n" +
			"  { true }? \t\n =>\n" +
			"  (options { k = 1; } : 'a')\n" +
			";\n" +
			"L options { caseInsensitive = true; } : [a-z\\]\\\\\\n0-9] ;\n" +
			"r2[int x] : L ;\n";

		// Parse through Tool so CommonTokenStream advances and triggers inLexerRule()/getRuleOrSubruleStartToken()
		org.antlr.v4.Tool tool = new org.antlr.v4.Tool();
		final List<org.antlr.v4.tool.ANTLRMessage> toolWarns = new ArrayList<org.antlr.v4.tool.ANTLRMessage>();
		tool.addListener(new org.antlr.v4.tool.ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(org.antlr.v4.tool.ANTLRMessage msg) { toolWarns.add(msg); }
			@Override public void warning(org.antlr.v4.tool.ANTLRMessage msg) { toolWarns.add(msg); }
		});
		org.antlr.v4.tool.ast.GrammarRootAST parsedRoot = tool.parseGrammarFromString("grammar ActCtx;\n" + valid);
		assertNotNull(parsedRoot);
		assertFalse("Expected V3_GATED_SEMPRED diagnostic", toolWarns.isEmpty());

		// Also lex directly to verify V3_GATED_SEMPRED, SEMPRED, and ACTION tokens
		RecordingLexer lex = new RecordingLexer(valid);
		List<Token> toks = lexAll(lex);
		int sempreds = 0;
		for (Token t : toks) {
			if (t.getType() == ANTLRLexer.SEMPRED) sempreds++;
		}
		assertEquals(2, sempreds);
		assertTrue(lex.errors.contains(ErrorType.V3_GATED_SEMPRED));

		// Unclosed NESTED_ACTION prints diagnostic to System.out
		PrintStream origOut = System.out;
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		try {
			System.setOut(new PrintStream(outBuf, true, "UTF-8"));
			RecordingLexer unclosed = new RecordingLexer("{ int unclosed = 1;");
			List<Token> uToks = lexAll(unclosed);
			assertEquals(1, uToks.size());
			assertEquals(ANTLRLexer.ACTION, uToks.get(0).getType());
		}
		finally {
			System.setOut(origOut);
		}
		assertTrue(outBuf.toString("UTF-8").contains("imbalanced {}"));

		// Context helpers with tokens == null and empty/colon-less stream
		ANTLRLexer bare = new ANTLRLexer(new ANTLRStringStream(""));
		assertFalse(bare.inLexerRule());
		bare.isLexerRule = true;
		assertTrue(bare.inLexerRule());
		assertNull(bare.getRuleOrSubruleStartToken());

		RecordingLexer colonOnly = new RecordingLexer(": [abc]");
		List<Token> cToks = lexAll(colonOnly);
		assertEquals(ANTLRLexer.ARG_ACTION, cToks.get(2).getType());
		assertFalse(colonOnly.inLexerRule());
	}

	@Test
	public void testStringLiteralsUnicodeEscapesAndDirectFragmentRecovery() throws Exception {
		// Cover every ESC_SEQ char, UNICODE_ESC with 4/3/2/1/0 hex digits & trailing non-quote,
		// UNICODE_EXTENDED_ESC valid & >6 digits, invalid escape, and unterminated string literal.
		String literals =
			"'\\b\\t\\n\\f\\r\\'\\\\' " +
			"'\\u0041\\u00aF' " +
			"'\\u004' '\\u00' '\\u0' '\\u' '\\u004z' " +
			"'\\u{41}' '\\u{10FFFF}' '\\u{1234567}' " +
			"'\\q' " +
			"'unterminated\n" +
			"'unterminatedEof";

		RecordingLexer lex = new RecordingLexer(literals);
		List<Token> toks = lexAll(lex);
		assertTrue(toks.size() >= 10);
		assertTrue(lex.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE));
		assertTrue(lex.errors.contains(ErrorType.UNTERMINATED_STRING_LITERAL));

		// Direct fragment invocations on malformed inputs (expect RecognitionException)
		String[][] badFragments = new String[][] {
			{ "SRC", "src bad" },
			{ "UNICODE_EXTENDED_ESC", "u{}" },
			{ "UNICODE_EXTENDED_ESC", "u{12" },
			{ "LEXER_CHAR_SET", "[abc\n" },
			{ "LEXER_CHAR_SET", "[\\ \n" },
			{ "ARG_ACTION", "[unclosed" },
			{ "ACTION_CHAR_LITERAL", "'unclosed" },
			{ "ACTION_STRING_LITERAL", "\"unclosed" },
			{ "ACTION_ESC", "x" },
			{ "HEX_DIGIT", "z" },
			{ "NLCHARS", "a" },
			{ "WSCHARS", "a" },
			{ "WSNLCHARS", "a" },
			{ "NameStartChar", "0" },
			{ "NameChar", "!" },
			{ "ESC_SEQ", "x" },
			{ "INT", "x" },
			{ "OPTIONS", "options x" },
			{ "TOKENS_SPEC", "tokens x" },
			{ "CHANNELS", "channels x" }
		};
		for (String[] pair : badFragments) {
			RecordingLexer f = new RecordingLexer(pair[1]);
			try {
				if ("SRC".equals(pair[0])) f.mSRC();
				else if ("UNICODE_EXTENDED_ESC".equals(pair[0])) f.mUNICODE_EXTENDED_ESC();
				else if ("LEXER_CHAR_SET".equals(pair[0])) f.mLEXER_CHAR_SET();
				else if ("ARG_ACTION".equals(pair[0])) f.mARG_ACTION();
				else if ("ACTION_CHAR_LITERAL".equals(pair[0])) f.mACTION_CHAR_LITERAL();
				else if ("ACTION_STRING_LITERAL".equals(pair[0])) f.mACTION_STRING_LITERAL();
				else if ("ACTION_ESC".equals(pair[0])) f.mACTION_ESC();
				else if ("HEX_DIGIT".equals(pair[0])) f.mHEX_DIGIT();
				else if ("NLCHARS".equals(pair[0])) f.mNLCHARS();
				else if ("WSCHARS".equals(pair[0])) f.mWSCHARS();
				else if ("WSNLCHARS".equals(pair[0])) f.mWSNLCHARS();
				else if ("NameStartChar".equals(pair[0])) f.mNameStartChar();
				else if ("NameChar".equals(pair[0])) f.mNameChar();
				else if ("ESC_SEQ".equals(pair[0])) f.mESC_SEQ();
				else if ("INT".equals(pair[0])) f.mINT();
				else if ("OPTIONS".equals(pair[0])) f.mOPTIONS();
				else if ("TOKENS_SPEC".equals(pair[0])) f.mTOKENS_SPEC();
				else if ("CHANNELS".equals(pair[0])) f.mCHANNELS();
				fail("Expected RecognitionException for " + pair[0] + " on " + pair[1]);
			}
			catch (RecognitionException expected) {
				assertNotNull(expected);
			}
		}

		// Valid direct calls to WSCHARS / WSNLCHARS / NLCHARS and keyword-prefix near-misses in mTokens DFA
		RecordingLexer okLex = new RecordingLexer(" ");
		okLex.mWSCHARS();
		assertEquals(1, okLex.getCharIndex());
		RecordingLexer okNl = new RecordingLexer("\n");
		okNl.mNLCHARS();
		assertEquals(1, okNl.getCharIndex());
		RecordingLexer okWsNl = new RecordingLexer("\f");
		okWsNl.mWSNLCHARS();
		assertEquals(1, okWsNl.getCharIndex());

		// mARG_OR_CHARSET on non-'[' input triggers NoViableAltException (L467-475)
		RecordingLexer badArgOrCs = new RecordingLexer("x");
		try {
			badArgOrCs.mARG_OR_CHARSET();
			fail("Expected RecognitionException for mARG_OR_CHARSET on 'x'");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		// Keyword prefixes + operator prefixes + star-inside-block-comment + unclosed quotes in ARG_ACTION
		String prefixTokens =
			"o op opt opti optio option optionsx " +
			"t to tok toke token tokensx " +
			"c ch cha chan chann channe channel channelsx ca cat catc catchx " +
			"i im imp impo impor importx " +
			"f fr fra frag fragm fragme fragmen fragmentx fi fin fina final finall finallyx " +
			"l le lex lexe lexerx lo loc loca local localsx " +
			"p pa par pars parse parserx " +
			"g gr gra gram gramm gramma grammarx " +
			"r re ret retu retur return returnsx " +
			"th thr thro throw throwsx " +
			"m mo mod modex " +
			"- . : + = /* a * b ** c */ [\"unclosed] ['unclosed] ";
		RecordingLexer prefLex = new RecordingLexer(prefixTokens);
		PrintStream origErr = System.err;
		List<Token> prefToks;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			prefToks = lexAll(prefLex);
		}
		finally {
			System.setErr(origErr);
		}
		assertTrue("Expected >= 60 tokens across keyword/operator prefixes, got " + prefToks.size(), prefToks.size() >= 60);

		// NameChar loop boundary exits: every gap char immediately after 'a' exercises mID/mNameChar upper/lower bounds
		char[] nameCharGaps = new char[] {
			'/', ':', '@', ']', '^', '`', '}',
			'\u00B6', '\u00B8', '\u00BF', '\u00D7', '\u00F7',
			'\u02FF', '\u036F', '\u037E', '\u1FFF', '\u200B', '\u200E',
			'\u203E', '\u2041', '\u206F', '\u2190', '\u2BFF', '\u2FF0',
			'\u3000', '\uD7FF', '\uE000', '\uF8FF', '\uFDD0', '\uFDEF', '\uFEFF', '\uFFFF'
		};
		StringBuilder idGaps = new StringBuilder();
		for (char c : nameCharGaps) {
			idGaps.append('a').append(c).append(' ');
		}
		RecordingLexer idGapLex = new RecordingLexer(idGaps.toString());
		assertTrue(lexAll(idGapLex).size() >= nameCharGaps.length);

		// ESC_SEQ and UNICODE_ESC boundary characters between valid escapes & hex ranges
		String escBoundaries =
			"'\\a\\c\\e\\g\\m\\o\\q\\s\\v\\z\\0\\/' " +
			"'\\u000/' '\\u000:' '\\u000@' '\\u000G' '\\u000`' '\\u000g' " +
			"'\\u{0aF}' '\\u{9fA}' ";
		RecordingLexer escLex = new RecordingLexer(escBoundaries);
		assertTrue(lexAll(escLex).size() >= 6);
		assertTrue(escLex.errors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE));

		// Backtracking=1 fragment failure checks cover `if (state.backtracking > 0) { state.failed = true; return; }`
		String[][] bt1Frags = new String[][] {
			{ "COMMENT", "x" },
			{ "COMMENT", "// $ANTLR bad" },
			{ "ARG_OR_CHARSET", "x" },
			{ "LEXER_CHAR_SET", "x" },
			{ "LEXER_CHAR_SET", "[a\n" },
			{ "LEXER_CHAR_SET", "[\\\n" },
			{ "ARG_ACTION", "x" },
			{ "ARG_ACTION", "[unclosed" },
			{ "ACTION", "x" },
			{ "NESTED_ACTION", "x" },
			{ "OPTIONS", "options x" },
			{ "TOKENS_SPEC", "tokens x" },
			{ "CHANNELS", "channels x" },
			{ "ID", "0" },
			{ "NameChar", "!" },
			{ "ACTION_CHAR_LITERAL", "x" },
			{ "ACTION_CHAR_LITERAL", "'unclosed" },
			{ "ACTION_STRING_LITERAL", "x" },
			{ "ACTION_STRING_LITERAL", "\"unclosed" },
			{ "ACTION_ESC", "x" },
			{ "INT", "x" },
			{ "SRC", "src bad" },
			{ "SRC", "src \"f.g4\" x" },
			{ "STRING_LITERAL", "x" },
			{ "ESC_SEQ", "x" },
			{ "UNICODE_ESC", "x" },
			{ "UNICODE_EXTENDED_ESC", "u{}" },
			{ "UNICODE_EXTENDED_ESC", "u{12" },
			{ "WS", "x" }
		};
		int bt1Fails = 0;
		for (String[] pair : bt1Frags) {
			RecordingLexer f = new RecordingLexer(pair[1]);
			f.setBacktrackingLevel(1);
			if ("COMMENT".equals(pair[0])) f.mCOMMENT();
			else if ("ARG_OR_CHARSET".equals(pair[0])) f.mARG_OR_CHARSET();
			else if ("LEXER_CHAR_SET".equals(pair[0])) f.mLEXER_CHAR_SET();
			else if ("ARG_ACTION".equals(pair[0])) f.mARG_ACTION();
			else if ("ACTION".equals(pair[0])) f.mACTION();
			else if ("NESTED_ACTION".equals(pair[0])) f.mNESTED_ACTION();
			else if ("OPTIONS".equals(pair[0])) f.mOPTIONS();
			else if ("TOKENS_SPEC".equals(pair[0])) f.mTOKENS_SPEC();
			else if ("CHANNELS".equals(pair[0])) f.mCHANNELS();
			else if ("ID".equals(pair[0])) f.mID();
			else if ("NameChar".equals(pair[0])) f.mNameChar();
			else if ("ACTION_CHAR_LITERAL".equals(pair[0])) f.mACTION_CHAR_LITERAL();
			else if ("ACTION_STRING_LITERAL".equals(pair[0])) f.mACTION_STRING_LITERAL();
			else if ("ACTION_ESC".equals(pair[0])) f.mACTION_ESC();
			else if ("INT".equals(pair[0])) f.mINT();
			else if ("SRC".equals(pair[0])) f.mSRC();
			else if ("STRING_LITERAL".equals(pair[0])) f.mSTRING_LITERAL();
			else if ("ESC_SEQ".equals(pair[0])) f.mESC_SEQ();
			else if ("UNICODE_ESC".equals(pair[0])) f.mUNICODE_ESC();
			else if ("UNICODE_EXTENDED_ESC".equals(pair[0])) f.mUNICODE_EXTENDED_ESC();
			else if ("WS".equals(pair[0])) f.mWS();
			if (f.failed()) bt1Fails++;
		}
		assertTrue("Expected bt=1 fragment failures >= 25, got " + bt1Fails, bt1Fails >= 25);
	}
}
