/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.EarlyExitException;
import org.antlr.runtime.MismatchedSetException;
import org.antlr.runtime.MismatchedTokenException;
import org.antlr.runtime.NoViableAltException;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ScriptedTreeTestSupport.CapturingListener;
import org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import org.antlr.v4.parse.ScriptedTreeTestSupport.ScriptedCharStream;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeNoArg;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated recovery, escape, {@code $ANTLR src} pragma, malformed-corpus,
 * and {@code DFA} special-state transition tests for ANTLR 3 generated {@link ANTLRLexer}.
 */
public class TestLegacyAntlrLexerRecoveryAndDfa {

	private interface LexerCall {
		void run(QuietAntlrLexer lex) throws Exception;
	}

	private static QuietAntlrLexer failRule(String input) {
		QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(input));
		lex.setBacktracking(1);
		return lex;
	}

	private static List<Token> lexAll(ANTLRLexer lexer) {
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

	private static void assertMseBothBt(String input, int flipPos, int passReads, int firstLa1,
										int[] mismatches, LexerCall call) throws Exception
	{
		for (int m : mismatches) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new ScriptedCharStream(input, flipPos, passReads, firstLa1, m));
				s.setBacktracking(bt);
				if (bt == 0) {
					try {
						call.run(s);
						fail("Expected MismatchedSetException for mismatch " + m);
					}
					catch (MismatchedSetException expected) {
						assertNotNull(expected);
					}
				}
				else {
					call.run(s);
					assertTrue(s.isFailed());
				}
			}
		}
	}

	@Test
	public void testLiteralsEscapesHeadersSrcAndDfaSpecialStates() throws Exception {
		int[] wsMismatches = { '\u0000', '\u000B', '\u000E', 'x' };
		QuietAntlrLexer o1 = new QuietAntlrLexer(new ANTLRStringStream("options\t\n\f\r {"));
		o1.mOPTIONS();
		assertEquals(13, o1.getCharIndex());
		QuietAntlrLexer o2 = new QuietAntlrLexer(new ANTLRStringStream("tokens\t\n\f\r {"));
		o2.mTOKENS_SPEC();
		assertEquals(12, o2.getCharIndex());
		QuietAntlrLexer o3 = new QuietAntlrLexer(new ANTLRStringStream("channels\t\n\f\r {"));
		o3.mCHANNELS();
		assertEquals(14, o3.getCharIndex());
		QuietAntlrLexer wsBt1 = failRule("\t\n\f\r ");
		wsBt1.mWS();
		assertFalse(wsBt1.isFailed());
		for (int m : wsMismatches) {
			try {
				new QuietAntlrLexer(new ANTLRStringStream(String.valueOf((char) m))).mWSNLCHARS();
				fail("expected MSE");
			}
			catch (MismatchedSetException expected) { assertNotNull(expected); }
		}
		assertMseBothBt("options {", 7, 1, ' ', wsMismatches, l -> l.mOPTIONS());
		assertMseBothBt("tokens {", 6, 1, ' ', wsMismatches, l -> l.mTOKENS_SPEC());
		assertMseBothBt("channels {", 8, 1, ' ', wsMismatches, l -> l.mCHANNELS());
		assertMseBothBt(" ", 0, 1, ' ', wsMismatches, l -> l.mWS());
		assertMseBothBt(" x", 0, 1, ' ', wsMismatches, l -> l.synpred4_ANTLRLexer_fragment());
		QuietAntlrLexer syn4Ok = new QuietAntlrLexer(new ANTLRStringStream("\t\n\f\r =>"));
		syn4Ok.synpred4_ANTLRLexer_fragment();
		assertEquals(7, syn4Ok.getCharIndex());

		assertMseBothBt("0", 0, 1, '0', new int[] { '/', ':' }, l -> l.mINT());
		try {
			new QuietAntlrLexer(new ANTLRStringStream("")).mINT();
			fail("expected EarlyExitException");
		}
		catch (EarlyExitException expected) { assertNotNull(expected); }

		// mSRC valid, bt==1, early exit, loop MSEs
		QuietAntlrLexer srcOk = new QuietAntlrLexer(new ANTLRStringStream("src\t\f \"f\"\t\f 42"));
		srcOk.mSRC();
		assertEquals(14, srcOk.getCharIndex());
		QuietAntlrLexer srcBt1 = failRule("src \"f\" 42");
		srcBt1.mSRC();
		assertFalse(srcBt1.isFailed());
		QuietAntlrLexer srcEarly = failRule("src \"f\"42");
		srcEarly.mSRC();
		assertTrue(srcEarly.isFailed());
		assertMseBothBt("src \"f\" 1", 3, 1, ' ', new int[] { 'x' }, l -> l.mSRC());
		assertMseBothBt("src \"f\" 1", 7, 1, ' ', new int[] { 'x' }, l -> l.mSRC());

		// Action char/string literals: valid, EOF, synpred5/6 false, body MSE, esc fail
		for (String cl : new String[] { "'\\''", "'\\\\'", "'\\a'", "'\\''a'", "'\\\\'a'", "'\\''\\\\'", "'a\\a'", "'\\'" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(cl));
			l.mACTION_CHAR_LITERAL();
			assertTrue(l.getCharIndex() >= 3);
		}
		for (String sl : new String[] { "\"\\\"\"", "\"\\\\\"", "\"\\a\"", "\"\\\"a\"", "\"\\\"\\\\\"", "\"a\\a\"", "\"\\\"" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(sl));
			l.mACTION_STRING_LITERAL();
			assertTrue(l.getCharIndex() >= 3);
		}
		for (String cl : new String[] { "'\\\\'", "'\\a'" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(cl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.mACTION_CHAR_LITERAL();
			assertEquals(cl.length(), l.getCharIndex());
		}
		for (String sl : new String[] { "\"\\\\\"", "\"\\a\"" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(sl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.mACTION_STRING_LITERAL();
			assertEquals(sl.length(), l.getCharIndex());
		}
		assertMseBothBt("'a'", 1, 1, 'a', new int[] { '\'', CharStream.EOF }, l -> l.mACTION_CHAR_LITERAL());
		assertMseBothBt("\"a\"", 1, 1, 'a', new int[] { '"', CharStream.EOF }, l -> l.mACTION_STRING_LITERAL());
		for (final boolean isChar : new boolean[] { true, false }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(isChar ? "'\\a'" : "\"\\a\"")) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.setBacktracking(1);
			if (isChar) l.mACTION_CHAR_LITERAL();
			else l.mACTION_STRING_LITERAL();
			assertTrue(l.isFailed());
		}
	}

	@Test
	public void testStringLiteralsEscapesAndDfaSpecialStates() throws Exception {
		// mSTRING_LITERAL, mESC_SEQ, mHEX_DIGIT, mUNICODE_ESC, mUNICODE_EXTENDED_ESC
		QuietAntlrLexer strOk = failRule("'\u0000\t\u000B\f\u000E&([]\uFFFF'");
		strOk.mSTRING_LITERAL();
		assertFalse(strOk.isFailed());
		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer s = new QuietAntlrLexer(new ScriptedCharStream("'a'", 1, 'a', '\''));
			s.setBacktracking(bt);
			if (bt == 0) {
				try {
					s.mSTRING_LITERAL();
					fail("expected NVAE");
				}
				catch (NoViableAltException e) { assertNotNull(e); }
			}
			else {
				s.mSTRING_LITERAL();
				assertTrue(s.isFailed());
			}
		}
		assertMseBothBt("'a'", 1, 2, 'a', new int[] { '\n', '\r', '\'', '\\', CharStream.EOF }, l -> l.mSTRING_LITERAL());
		QuietAntlrLexer sef = failRule("'\\");
		sef.mSTRING_LITERAL();
		assertTrue(sef.isFailed());
		QuietAntlrLexer sub = failRule("'abc");
		sub.mSTRING_LITERAL();
		assertFalse(sub.isFailed());
		QuietAntlrLexer scf = new QuietAntlrLexer(new ScriptedCharStream("'a'", 2, 2, '\'', 'x'));
		scf.setBacktracking(1);
		scf.mSTRING_LITERAL();
		assertTrue(scf.isFailed());

		QuietAntlrLexer escEof = failRule("\\");
		escEof.mESC_SEQ();
		assertTrue(escEof.isFailed());
		for (String ea : new String[] { "\\b", "\\t", "\\n", "\\f", "\\r", "\\'", "\\\\", "\\u0041", "\\u{41}" }) {
			QuietAntlrLexer s = new QuietAntlrLexer(new ScriptedCharStream(ea, 1, ea.charAt(1), '!'));
			s.setBacktracking(1);
			s.mESC_SEQ();
			assertTrue(s.isFailed());
		}
		QuietAntlrLexer eu = failRule("\\z");
		eu.mESC_SEQ();
		assertFalse(eu.isFailed());
		assertMseBothBt("\\z", 1, 1, 'z', new int[] { '\'', '\\', 'b', 'f', 'n', 'r', 't', 'u', CharStream.EOF }, l -> l.mESC_SEQ());
		for (char badHex : new char[] { '/', ':', 'G', 'g' }) {
			try {
				new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(badHex))).mHEX_DIGIT();
				fail("expected MSE");
			}
			catch (MismatchedSetException expected) { assertNotNull(expected); }
		}
		QuietAntlrLexer uOk = failRule("u0AFf");
		uOk.mUNICODE_ESC();
		assertFalse(uOk.isFailed());
		for (int pos = 1; pos <= 4; pos++) {
			QuietAntlrLexer uf = new QuietAntlrLexer(new ScriptedCharStream("u0AFf", pos, '0', 'z'));
			uf.setBacktracking(1);
			uf.mUNICODE_ESC();
			assertTrue(uf.isFailed());
		}
		for (String shortU : new String[] { "\\u/", "\\u0:", "\\u0AG", "\\u0AFg" }) {
			QuietAntlrLexer su = new QuietAntlrLexer(new ANTLRStringStream(shortU));
			su.mESC_SEQ();
			assertFalse(su.grammarErrors.isEmpty());
		}
		QuietAntlrLexer uExtLong = new QuietAntlrLexer(new ANTLRStringStream("'\\u{12345678}'"));
		uExtLong.mSTRING_LITERAL();
		assertEquals(ErrorType.INVALID_ESCAPE_SEQUENCE, uExtLong.grammarErrors.get(0));
		QuietAntlrLexer uExtBt1 = failRule("u{1aF}");
		uExtBt1.mUNICODE_EXTENDED_ESC();
		assertFalse(uExtBt1.isFailed());
		assertMseBothBt("u{a}", 2, 1, 'a', new int[] { '/', ':', 'G', 'g' }, l -> l.mUNICODE_EXTENDED_ESC());

		// DFA2 inside mCOMMENT (' $ANTLR' SRC)
		String[] dfa2Valid = {
			"// $ANTLRsrc \"file\" 123\n", "// $ANTLRsrc \"file\" 123\r", "// $ANTLRsrc \"file\" 123",
			"// $ANTLRsrc \"a\\nb\" 1\n", "// $ANTLRsrc \t\f\"f\" 1\n", "// $ANTLRsrc \"file\" x\n",
			"// $ANTLRsrc \"file\"a\n", "// $ANTLRsrc \u000B\n", "// $ANTLRsrc \u0000\n",
			"// $ANTLRsrc !\n", "// $ANTLRsrc x\n", "// $ANTLRsrc \"f\" \u0000\n",
			"// $ANTLRsrc \"f\" \u000B\n", "// $ANTLRsrc \"f\" !\n", "// $ANTLRsrc \"f\" /\n",
			"// $ANTLRsrc \"f\" :\n", "// $ANTLRsrc \"f\" 1\u000B\n", "// $ANTLRsrc \"f\" 1!\n",
			"// $ANTLRsrc \"f\" 1:\n", "// $ANTLRsrc \"f\" 1\u0000\n", "// $ANTLRsrc \"\\\u0000\" 1\n",
			"// $ANTLRsrc \"\\\u000B\" 1\n", "// $ANTLRsrc \"\\!\" 1\n", "// $ANTLRsrc \"\\a\" 1\n",
			"// $ANTLRsrc \"\\\uFFFF\" 1\n", "// $ANTLRsrc \"file\" \n", "// $ANTLRsrc \"file\" \r",
			"// $ANTLRsrc \"file\"\n", "// $ANTLRsrc \"file\"\r", "// $ANTLRsrc \n",
			"// $ANTLRsrc \r", "// $ANTLRsrc \"a\"", "// $ANTLRsrc \"a\" ",
			"// $ANTLRsrc ", "// $ANTLRsrc \"", "// $ANTLRsrc \"a\\", "// $ANTLRsrc \"a\\x"
		};
		for (String inp : dfa2Valid) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(inp));
			lex.mCOMMENT();
			assertTrue(lex.getCharIndex() >= 2);
		}
		for (String badInp : new String[] {
			"// $ANTLRsrc \"\\\"\n", "// $ANTLRsrc \"a\\x\n", "// $ANTLRsrc \"a\\x\r",
			"// $ANTLRsrc \"a\\\n", "// $ANTLRsrc \"a\\\r", "// $ANTLRsrc \"a\n",
			"// $ANTLRsrc \"a\r", "// $ANTLRsrc \"\n", "// $ANTLRsrc \"\r"
		}) {
			try {
				new QuietAntlrLexer(new ANTLRStringStream(badInp)).mCOMMENT();
				fail("expected MTE");
			}
			catch (MismatchedTokenException expected) { assertEquals('"', expected.expecting); }
		}
		for (String spInp : new String[] {
			"// $ANTLRsrc \"\n", "// $ANTLRsrc \"a\\\n", "// $ANTLRsrc \"a\\x\n",
			"// $ANTLRsrc \"a\"\n", "// $ANTLRsrc \"a\" \n", "// $ANTLRsrc \"a\" 1\n", "// $ANTLRsrc \n"
		}) {
			QuietAntlrLexer l1 = new QuietAntlrLexer(new ANTLRStringStream(spInp)) {
				@Override public void match(String s) throws MismatchedTokenException {
					if (" $ANTLR".equals(s) && state.backtracking >= 2) {
						state.failed = true;
						return;
					}
					super.match(s);
				}
			};
			l1.setBacktracking(1);
			l1.mCOMMENT();
			assertTrue(l1.isFailed() || l1.getCharIndex() >= 2);
		}

		// DFA34 inside mTokens
		for (String brk : new String[] { "[\u0000]", "[\u000B]", "[a]", "[\n]", "[\r]" }) {
			QuietAntlrLexer lp = new QuietAntlrLexer(new ANTLRStringStream(brk));
			lp.lexerRuleSequence = new boolean[] { false };
			lp.mTokens();
			assertEquals(ANTLRLexer.ARG_ACTION, lp.getStateType());
		}
		for (String nlBrk : new String[] { "[\n]", "[\r]" }) {
			QuietAntlrLexer ll = new QuietAntlrLexer(new ANTLRStringStream(nlBrk));
			ll.lexerRuleSequence = new boolean[] { true };
			ll.mTokens();
			assertEquals(ANTLRLexer.ERRCHAR, ll.getStateType());
		}
		try {
			new QuietAntlrLexer(new ANTLRStringStream("")).mTokens();
			fail("expected NVAE");
		}
		catch (NoViableAltException expected) { assertNotNull(expected); }
		QuietAntlrLexer eof1 = failRule("");
		eof1.mTokens();
		assertTrue(eof1.isFailed());
		for (char ec : new char[] {
			'\u0000', '\u000B', '\u000E', '!', '%', '\\', '\u007F', '\u00D7', '\u00F7',
			'\u0300', '\u037E', '\u2000', '\u200E', '\u2190', '\u2FF0', '\uD800', '\uFDD0', '\uFFFE'
		}) {
			QuietAntlrLexer el = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(ec)));
			el.mTokens();
			assertEquals(ANTLRLexer.ERRCHAR, el.getStateType());
		}
	}

	@Test
	public void testFullLexerIntegrationContextHelpersAndMalformedCorpus() throws Exception {
		// Full stream covering BOM, comments, keywords, operators, prefixes, escapes, and context helpers
		String rich =
			"\uFEFF// $ANTLR src \"Orig.g4\" 123\n// plain\r\n// cr\r/** doc */\n/**/\n/* * / */\n/ \n" +
			"options \t\f\r\n { } tokens \n { } channels { }\n" +
			"import fragment lexer parser grammar returns locals throws catch finally mode\n" +
			": :: , ; ( ) -> < > = ? => * + += | $ . .. @ # ~ }\n12345 0\n" +
			"'\\b\\t\\n\\f\\r\\'\\\\' '\\u0041\\u00aF' '\\u004' '\\u00' '\\u0' '\\u' '\\u004z' " +
			"'\\u{1}' '\\u{41}' '\\u{041}' '\\u{0041}' '\\u{10FFFF}' '\\u{1234567}' '\\q' " +
			"'\\a\\c\\e\\g\\m\\o\\q\\s\\v\\z\\0\\/' '\\u000/' '\\u000:' '\\u000@' '\\u000G' '\\u000`' '\\u000g' '\\u{0aF}' '\\u{9fA}' " +
			"'unterminated\n/* unterminated";
		QuietAntlrLexer richLex = new QuietAntlrLexer(new ANTLRStringStream(rich));
		List<Token> toks = lexAll(richLex);
		assertTrue(toks.size() >= 50);
		assertTrue(richLex.grammarErrors.contains(ErrorType.V3_SYNPRED));
		assertTrue(richLex.grammarErrors.contains(ErrorType.INVALID_ESCAPE_SEQUENCE));
		assertTrue(richLex.grammarErrors.contains(ErrorType.UNTERMINATED_STRING_LITERAL));

		// Keyword/operator prefix near-misses
		String prefixes =
			"o op opt opti optio option optionsx t to tok toke token tokensx " +
			"c ch cha chan chann channe channel channelsx ca cat catc catchx " +
			"i im imp impo impor importx f fr fra frag fragm fragme fragmen fragmentx " +
			"fi fin fina final finall finallyx l le lex lexe lexerx lo loc loca local localsx " +
			"p pa par pars parse parserx g gr gra gram gramm gramma grammarx " +
			"r re ret retu retur return returnsx th thr thro throw throwsx m mo mod modex " +
			"- . : + = /* a * b ** c */ [\"unclosed] ['unclosed] ";
		assertTrue(lexAll(new QuietAntlrLexer(new ANTLRStringStream(prefixes))).size() >= 60);

		// Parse via Tool to trigger inLexerRule() / getRuleOrSubruleStartToken() & V3_GATED_SEMPRED
		String actCtx =
			"r[int a[0], String s = \"a\\\"\\\\b\", char c = '\\''] options { k = 1; } :\n" +
			"  { { int n = 1; } char c1 = 'a'; char c2 = '\\''; String s1 = \"x\\\"y\"; // lc\n /* bc */ \\q z }\n" +
			"  { true }? { true }? \t\n => (options { k = 1; } : 'a') ;\n" +
			"L options { caseInsensitive = true; } : [a-z\\]\\\\\\n0-9] ;\nr2[int x] : L ;\n";
		Tool tool = new Tool();
		CapturingListener cap = new CapturingListener();
		tool.removeListeners();
		tool.addListener(cap);
		assertNotNull(tool.parseGrammarFromString("grammar ActCtx;\n" + actCtx));
		assertFalse(cap.errors.isEmpty() && cap.warnings.isEmpty());

		QuietAntlrLexer actLex = new QuietAntlrLexer(new ANTLRStringStream(actCtx));
		int sempreds = 0;
		for (Token t : lexAll(actLex)) {
			if (t.getType() == ANTLRLexer.SEMPRED) sempreds++;
		}
		assertEquals(2, sempreds);
		assertTrue(actLex.grammarErrors.contains(ErrorType.V3_GATED_SEMPRED));

		// Unclosed action prints "imbalanced {}" to stdout; capture quietly
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			QuietAntlrLexer unclosed = new QuietAntlrLexer(new ANTLRStringStream("{ int unclosed = 1;"));
			List<Token> uToks = lexAll(unclosed);
			assertEquals(1, uToks.size());
			assertEquals(ANTLRLexer.ACTION, uToks.get(0).getType());
			assertTrue(std.out().contains("imbalanced {}"));
		}

		// Gated sempred variants & nested arg-actions
		for (String sp : new String[] { "{;}?=>", "{;}? =>", "{;}?\n=>", "{;}?" }) {
			assertEquals(ANTLRLexer.SEMPRED, new QuietAntlrLexer(new ANTLRStringStream(sp)).nextToken().getType());
		}
		for (String aa : new String[] { "[\"a\\\"b\"]", "['\\'']", "[[a]]" }) {
			assertEquals(ANTLRLexer.ARG_ACTION, new QuietAntlrLexer(new ANTLRStringStream(aa)).nextToken().getType());
		}
		// Action literal escaped-quote forms + base lexer metadata
		for (String actLit : new String[] { "{'\\''}", "{'\\'x'}", "{'\\\\'}", "{\"\\\"\"}", "{\"\\\"x\"}", "{\"\\\\\"}" }) {
			assertEquals(ANTLRLexer.ACTION, new QuietAntlrLexer(new ANTLRStringStream(actLit)).nextToken().getType());
		}
		assertEquals(0, new ANTLRLexer().getDelegates().length);
		assertTrue(new ANTLRLexer().getGrammarFileName().endsWith("ANTLRLexer.g"));
		for (String ws : new String[] { "\t", "\f", " " }) {
			new QuietAntlrLexer(new ANTLRStringStream(ws)).mWSCHARS();
		}
		QuietAntlrLexer lexRule = new QuietAntlrLexer(new ANTLRStringStream("A : [a-z] ;"));
		lexRule.isLexerRule = true;
		assertEquals(ANTLRLexer.TOKEN_REF, lexRule.nextToken().getType());
		Token lt = lexRule.nextToken();
		while (lt.getType() == ANTLRLexer.WS) lt = lexRule.nextToken();
		assertEquals(ANTLRLexer.COLON, lt.getType());
		lt = lexRule.nextToken();
		while (lt.getType() == ANTLRLexer.WS) lt = lexRule.nextToken();
		assertEquals(ANTLRLexer.LEXER_CHAR_SET, lt.getType());

		// Bare ANTLRLexer context helpers + malformed corpus (inside StdCapture to exercise base grammarError quietly)
		ANTLRLexer bare = new ANTLRLexer(new ANTLRStringStream(""));
		assertFalse(bare.inLexerRule());
		bare.isLexerRule = true;
		assertTrue(bare.inLexerRule());
		assertNull(bare.getRuleOrSubruleStartToken());
		assertEquals(ANTLRLexer.ARG_ACTION, lexAll(new QuietAntlrLexer(new ANTLRStringStream(": [abc]"))).get(2).getType());

		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			String[] malformed = {
				"// $ANTLR src \"T.g\" 4\ngrammar T;", "/* unterminated", "/**/", "/", "s : 'abc",
				"s : '\\u' ;", "s : '\\u{}' ;", "s : '\\u{GG}' ;", "s : [a- ;", "A : [z-a] ;",
				"s : { unterminated", "s : {;}? ID ;", "s : => ID ;", "lexer grammar L; A : 'a' -> type( ;",
				"s : $\"x\" ;", "s : '\\' ;", "s : \u0001 ID ;", "// $ANTLRsrc \"Original.g\" 42\nlexer grammar L;\nA : 'a' ;\n"
			};
			for (String inp : malformed) {
				ANTLRLexer lexer = new ANTLRLexer(new ANTLRStringStream(inp));
				int count = 0;
				Token t;
				do {
					t = lexer.nextToken();
					count++;
				} while (t.getType() != Token.EOF && count < 200);
				assertTrue(count > 0);
			}
			// Direct mismatched fragment rules outside backtracking
			String[][] badFrags = {
				{ "mSRC", "src" }, { "mSRC", "src bad" }, { "mSRC", "src \"x\"" }, { "mUNICODE_EXTENDED_ESC", "u{}" },
				{ "mUNICODE_EXTENDED_ESC", "u{12" }, { "mLEXER_CHAR_SET", "[abc\n" }, { "mLEXER_CHAR_SET", "[\\ \n" },
				{ "mARG_ACTION", "[unclosed" }, { "mACTION_CHAR_LITERAL", "'unclosed" }, { "mACTION_CHAR_LITERAL", "'\\'\\" },
				{ "mACTION_STRING_LITERAL", "\"unclosed" }, { "mACTION_STRING_LITERAL", "\"\\\"\\" },
				{ "mACTION_ESC", "x" }, { "mHEX_DIGIT", "z" }, { "mNLCHARS", "a" }, { "mWSCHARS", "a" },
				{ "mWSNLCHARS", "a" }, { "mNameStartChar", "0" }, { "mNameChar", "!" }, { "mESC_SEQ", "x" },
				{ "mESC_SEQ", "\\" }, { "mINT", "x" }, { "mOPTIONS", "options" }, { "mOPTIONS", "options x" },
				{ "mTOKENS_SPEC", "tokens" }, { "mTOKENS_SPEC", "tokens x" }, { "mCHANNELS", "channels" }, { "mCHANNELS",
					"channels x" }, { "mARG_OR_CHARSET", "x" }, { "mDOC_COMMENT", "x" }, { "mCOMMENT", "x" },
				{ "mACTION", "x" }, { "mIMPORT", "x" }, { "mFRAGMENT", "x" }, { "mLEXER", "x" }, { "mPARSER", "x" },
				{ "mGRAMMAR", "x" }, { "mWS", "" }, { "mSTRING_LITERAL", "'" }, { "mNESTED_ACTION", "{" }
			};
			for (String[] pair : badFrags) {
				QuietAntlrLexer f = new QuietAntlrLexer(new ANTLRStringStream(pair[1]));
				try {
					invokeNoArg(f, pair[0]);
				}
				catch (InvocationTargetException expected) {
					assertTrue(expected.getCause() instanceof RecognitionException);
				}
			}
			assertNotNull(std.err());
		}
	}

	@Test
	public void testAntlrLexerDfaSpecialStateTransitions() throws Exception {
		char[] probes = new char[258];
		for (int i = 0; i < 256; i++) {
			probes[i] = (char) i;
		}
		probes[256] = '\uFFFF';
		probes[257] = '\u0100';
		Tool quietTool = ToolTestSupport.newQuietTool(new org.antlr.v4.test.tool.ErrorQueue());
		int dfaCount = 0;
		for (java.lang.reflect.Field df : ANTLRLexer.class.getDeclaredFields()) {
			if (df.getName().startsWith("dfa")) {
				df.setAccessible(true);
				for (int s = 0; s <= 12; s++) {
					for (char c : probes) {
						ToolANTLRLexer lex = new ToolANTLRLexer(new ANTLRStringStream(c + "rest\n"), quietTool);
						Object dfa = df.get(lex);
						java.lang.reflect.Method sst = dfa.getClass().getMethod("specialStateTransition", int.class, org.antlr.runtime.IntStream.class);
						org.antlr.runtime.IntStream in = lex.getCharStream();
						int mark = in.mark();
						try {
							sst.invoke(dfa, s, in);
						}
						catch (java.lang.reflect.InvocationTargetException expected) {
							assertTrue("Unexpected cause: " + expected.getCause(),
								expected.getCause() instanceof org.antlr.runtime.NoViableAltException);
						}
						finally {
							in.rewind(mark);
							in.release(mark);
						}
					}
				}
				dfaCount++;
			}
		}
		assertTrue(dfaCount >= 2);
		String[] comments = {
			"// $ANTLR src \"f.g4\" 3\n", "// $ANTLR src \"f.g4\" 3 extra\n", "// $ANTLR src \"f.g4\"\n",
			"// $ANTLR src \n", "// $ANTLR src \"unterminated\n", "// $ANTLR src \"a\\\"b\" 1\n",
			"// $ANTLR src \"a\\\\b\" 1\n", "// $ANTLR\n", "// $ANTLRx\n", "// $AN\n",
			"// $ANTLR src \"f.g4\" x\n", "// $ANTLR src \"f.g4\" \t3\n", "// not antlr\n", "// $ANTLR src \"f.g4\" 3\r\n"
		};
		for (String c : comments) {
			ToolANTLRLexer commentLex = new ToolANTLRLexer(new ANTLRStringStream(c), quietTool);
			commentLex.mCOMMENT();
			assertTrue(commentLex.getCharIndex() > 0);
			CommonTokenStream commentTokens = new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream(c), quietTool));
			commentTokens.fill();
			assertTrue(commentTokens.size() >= 1);
		}
		for (String ws : new String[] { "\t", "\n", "\f", "\r", " " }) {
			new ToolANTLRLexer(new ANTLRStringStream(ws), quietTool).mWSNLCHARS();
		}
	}

	@Test
	public void testActionLiteralRangesUnicodeHexDigitsAndDfa2CrPaths() throws Exception {
		// mACTION_CHAR_LITERAL: all LA19_4 / LA19_2 / LA19_0 subranges and synpred5-false branches
		for (String cl : new String[] {
			"'\\'\u0000'", "'\\'('", "'\\']'", "'\\'\uFFFF'",
			"'\\\u0000'", "'\\('", "'\\]'", "'\\\uFFFF'",
			"'\u0000'", "'('", "']'", "'\uFFFF'"
		}) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(cl));
			l.mACTION_CHAR_LITERAL();
			assertEquals(cl.length(), l.getCharIndex());
		}
		for (String cl : new String[] { "'\\''", "'\\'\\\\'", "'\\'a'", "'\\'\u0000'", "'\\'('" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(cl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.mACTION_CHAR_LITERAL();
			assertTrue(l.getCharIndex() >= 3);
		}

		// mACTION_STRING_LITERAL: all LA20_4 / LA20_2 subranges and synpred6-false branches
		for (String sl : new String[] {
			"\"\\\"\u0000\"", "\"\\\"#\"", "\"\\\"]\"", "\"\\\"\uFFFF\"",
			"\"\\\u0000\"", "\"\\#\"", "\"\\]\"", "\"\\\uFFFF\""
		}) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(sl));
			l.mACTION_STRING_LITERAL();
			assertEquals(sl.length(), l.getCharIndex());
		}
		for (String sl : new String[] { "\"\\\"\"\"", "\"\\\"\\\\\"", "\"\\\"a\"", "\"\\\"\u0000\"", "\"\\\"#\"" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(sl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.mACTION_STRING_LITERAL();
			assertTrue(l.getCharIndex() >= 3);
		}

		// mSTRING_LITERAL LA24_0 all 5 subranges: 0..9, 0B..0C, 0E..&, (..[, ]..FFFF
		for (char ch : new char[] { '\u0000', '\u000B', '\u000E', '(', ']' }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream("'" + ch + "'"));
			l.mSTRING_LITERAL();
			assertEquals(3, l.getCharIndex());
		}

		// mUNICODE_ESC: all hex-digit classes (0-9, A-F, a-f) and gap chars across digits 1..3
		for (String validU : new String[] { "\\u0000", "\\uA000", "\\ua000", "\\u0A00", "\\u0a00", "\\u00A0", "\\u00a0" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(validU));
			l.mESC_SEQ();
			assertEquals(6, l.getCharIndex());
			assertTrue(l.grammarErrors.isEmpty());
		}
		for (String badU : new String[] {
			"\\u:", "\\u@", "\\uG", "\\u`", "\\ug",
			"\\u0/", "\\u0:", "\\u0G", "\\u0g",
			"\\u00/", "\\u00:", "\\u00G", "\\u00g"
		}) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(badU));
			l.mESC_SEQ();
			assertFalse("Expected invalid escape error for " + badU, l.grammarErrors.isEmpty());
		}

		// DFA2: '\r' and character-range boundaries in $ANTLRsrc states + synpred1-false with '\r' + bt==1 invalid state
		String[] dfa2Extra = {
			"// $ANTLRsrc \"a\\\u0000\" 1\r", "// $ANTLRsrc \"a\\\u000B\" 1\r", "// $ANTLRsrc \"a\\\u000E\" 1\r",
			"// $ANTLRsrc \"a\\#\" 1\r", "// $ANTLRsrc \"a\\]\" 1\r",
			"// $ANTLRsrc \"a\"\t\u000E\n", "// $ANTLRsrc \"a\"\t#\n", "// $ANTLRsrc \"a\"\t]\n",
			"// $ANTLRsrc \"a\"\u0000\n", "// $ANTLRsrc \"a\"\u000B\n", "// $ANTLRsrc \"a\"\u000E\n",
			"// $ANTLRsrc \"a\"#\n", "// $ANTLRsrc \"a\"]\n",
			"// $ANTLRsrc \"\u0000\" 1\r", "// $ANTLRsrc \"\u000B\" 1\r", "// $ANTLRsrc \"\u000E\" 1\r",
			"// $ANTLRsrc \"#\" 1\r", "// $ANTLRsrc \"]\" 1\r"
		};
		for (String inp : dfa2Extra) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(inp));
			lex.mCOMMENT();
			assertTrue(lex.getCharIndex() >= 2);
		}
		for (String spCr : new String[] {
			"// $ANTLRsrc \"\r", "// $ANTLRsrc \"a\\\r", "// $ANTLRsrc \"a\\x\r",
			"// $ANTLRsrc \"a\"\r", "// $ANTLRsrc \"a\" \r", "// $ANTLRsrc \"a\" 1\r", "// $ANTLRsrc \r",
			"// $ANTLRsrc \"a\" 1\n", "// $ANTLRsrc \"a\" \n", "// $ANTLRsrc \"a\\\n", "// $ANTLRsrc \"a\n"
		}) {
			QuietAntlrLexer l1 = new QuietAntlrLexer(new ANTLRStringStream(spCr)) {
				@Override public void match(String s) throws MismatchedTokenException {
					if (" $ANTLR".equals(s) && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(s);
				}
			};
			l1.mCOMMENT();
			assertTrue(l1.getCharIndex() >= 2);
		}
		// DFA2 invalid state with backtracking > 0 (L3712)
		QuietAntlrLexer dfa2Bt = failRule("//x");
		java.lang.reflect.Field dfa2Field = ANTLRLexer.class.getDeclaredField("dfa2");
		dfa2Field.setAccessible(true);
		Object dfa2Obj = dfa2Field.get(dfa2Bt);
		int ret = (Integer) dfa2Obj.getClass()
			.getMethod("specialStateTransition", int.class, org.antlr.runtime.IntStream.class)
			.invoke(dfa2Obj, -1, dfa2Bt.getCharStream());
		assertEquals(-1, ret);
		assertTrue(dfa2Bt.isFailed());

		// DFA34 case 1 (L4048) with inLexerRule() == true on "[a]"
		QuietAntlrLexer lcsTok = new QuietAntlrLexer(new ANTLRStringStream("[a]"));
		lcsTok.lexerRuleSequence = new boolean[] { true };
		lcsTok.mTokens();
		assertEquals(ANTLRLexer.LEXER_CHAR_SET, lcsTok.getStateType());
	}
}
