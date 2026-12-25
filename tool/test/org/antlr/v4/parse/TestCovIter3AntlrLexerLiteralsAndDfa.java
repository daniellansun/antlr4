/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.EarlyExitException;
import org.antlr.runtime.MismatchedSetException;
import org.antlr.runtime.MismatchedTokenException;
import org.antlr.runtime.NoViableAltException;
import org.antlr.v4.parse.TestCovIter3AntlrLexerDeep.FlipCharStream;
import org.antlr.v4.parse.TestCovIter3AntlrLexerDeep.QuietAntlrLexer;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 deep coverage tests for {@link ANTLRLexer} literals, escapes,
 * whitespace/header rules ({@code mOPTIONS}/{@code mTOKENS_SPEC}/{@code mCHANNELS}/
 * {@code mSRC}/{@code mINT}/{@code mWS}), and {@code DFA2}/{@code DFA34}
 * {@code specialStateTransition} paths.
 */
public class TestCovIter3AntlrLexerLiteralsAndDfa {

	@Test
	public void testOptionsTokensChannelsWsIntSrcAndSynpred4Guards() throws Exception {
		int[] wsMismatches = { '\u0000', '\u000B', '\u000E', 'x' };

		// 1. mOPTIONS (L938, L943-946), mTOKENS_SPEC (L983-999), mCHANNELS (L1036-1052), mWS (L2807-2829), mWSNLCHARS (L2897)
		//    Valid with every whitespace char ('\t', '\n', '\f', '\r', ' ')
		QuietAntlrLexer optOk = new QuietAntlrLexer(new ANTLRStringStream("options\t\n\f\r {"));
		optOk.mOPTIONS();
		assertEquals(13, optOk.getCharIndex());
		QuietAntlrLexer tokOk = new QuietAntlrLexer(new ANTLRStringStream("tokens\t\n\f\r {"));
		tokOk.mTOKENS_SPEC();
		assertEquals(12, tokOk.getCharIndex());
		QuietAntlrLexer chOk = new QuietAntlrLexer(new ANTLRStringStream("channels\t\n\f\r {"));
		chOk.mCHANNELS();
		assertEquals(14, chOk.getCharIndex());
		QuietAntlrLexer wsBt1 = new QuietAntlrLexer(new ANTLRStringStream("\t\n\f\r "));
		wsBt1.setBacktracking(1);
		wsBt1.mWS();
		assertFalse(wsBt1.isFailed());

		for (int m : wsMismatches) {
			QuietAntlrLexer wsnlBad = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf((char) m)));
			try { wsnlBad.mWSNLCHARS(); fail("expected MismatchedSetException in mWSNLCHARS"); }
			catch (MismatchedSetException expected) { assertNotNull(expected); }

			for (int bt = 0; bt <= 1; bt++) {
				// mOPTIONS loop MSE at pos 7
				QuietAntlrLexer sOpt = new QuietAntlrLexer(new FlipCharStream("options {", 7, ' ', m));
				sOpt.setBacktracking(bt);
				if (bt == 0) {
					try { sOpt.mOPTIONS(); fail("expected MSE in mOPTIONS"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sOpt.mOPTIONS(); assertTrue(sOpt.isFailed()); }

				// mTOKENS_SPEC loop MSE at pos 6
				QuietAntlrLexer sTok = new QuietAntlrLexer(new FlipCharStream("tokens {", 6, ' ', m));
				sTok.setBacktracking(bt);
				if (bt == 0) {
					try { sTok.mTOKENS_SPEC(); fail("expected MSE in mTOKENS_SPEC"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sTok.mTOKENS_SPEC(); assertTrue(sTok.isFailed()); }

				// mCHANNELS loop MSE at pos 8
				QuietAntlrLexer sCh = new QuietAntlrLexer(new FlipCharStream("channels {", 8, ' ', m));
				sCh.setBacktracking(bt);
				if (bt == 0) {
					try { sCh.mCHANNELS(); fail("expected MSE in mCHANNELS"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sCh.mCHANNELS(); assertTrue(sCh.isFailed()); }

				// mWS loop MSE at pos 0
				QuietAntlrLexer sWs = new QuietAntlrLexer(new FlipCharStream(" ", 0, ' ', m));
				sWs.setBacktracking(bt);
				if (bt == 0) {
					try { sWs.mWS(); fail("expected MSE in mWS"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sWs.mWS(); assertTrue(sWs.isFailed()); }

				// synpred4_ANTLRLexer_fragment loop MSE at pos 0 (L3343, L3351, L3356-3359)
				QuietAntlrLexer sSyn4 = new QuietAntlrLexer(new FlipCharStream(" x", 0, ' ', m));
				sSyn4.setBacktracking(bt);
				if (bt == 0) {
					try { sSyn4.synpred4_ANTLRLexer_fragment(); fail("expected MSE in synpred4"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sSyn4.synpred4_ANTLRLexer_fragment(); assertTrue(sSyn4.isFailed()); }
			}
		}
		// synpred4 valid with all whitespace chars followed by "=>"
		QuietAntlrLexer syn4Ok = new QuietAntlrLexer(new ANTLRStringStream("\t\n\f\r =>"));
		syn4Ok.synpred4_ANTLRLexer_fragment();
		assertEquals(7, syn4Ok.getCharIndex());

		// 2. mINT loop MSE (L2136, L2141-2144) on '< 0' ('/') and '> 9' (':') at bt==0 & bt==1
		for (int bad : new int[]{ '/', ':' }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer sInt = new QuietAntlrLexer(new FlipCharStream("0", 0, '0', bad));
				sInt.setBacktracking(bt);
				if (bt == 0) {
					try { sInt.mINT(); fail("expected MSE in mINT"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { sInt.mINT(); assertTrue(sInt.isFailed()); }
			}
		}

		// 3. mSRC (L2186-2268): valid with \t, \f, ' ', bt==1 (L2268), loop1 MSE (L2199-2202), loop2 MSE (L2243-2246),
		//    and loop2 EarlyExitException at bt==1 (L2253)
		QuietAntlrLexer srcOk = new QuietAntlrLexer(new ANTLRStringStream("src\t\f \"f\"\t\f 42"));
		srcOk.mSRC();
		assertEquals(14, srcOk.getCharIndex());

		QuietAntlrLexer srcBt1 = new QuietAntlrLexer(new ANTLRStringStream("src \"f\" 42"));
		srcBt1.setBacktracking(1);
		srcBt1.mSRC();
		assertFalse(srcBt1.isFailed());

		QuietAntlrLexer srcEarly2 = new QuietAntlrLexer(new ANTLRStringStream("src \"f\"42"));
		srcEarly2.setBacktracking(1);
		srcEarly2.mSRC();
		assertTrue(srcEarly2.isFailed());

		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer s1 = new QuietAntlrLexer(new FlipCharStream("src \"f\" 1", 3, ' ', 'x'));
			s1.setBacktracking(bt);
			if (bt == 0) {
				try { s1.mSRC(); fail("expected MSE in mSRC loop 1"); }
				catch (MismatchedSetException expected) { assertNotNull(expected); }
			}
			else { s1.mSRC(); assertTrue(s1.isFailed()); }

			QuietAntlrLexer s2 = new QuietAntlrLexer(new FlipCharStream("src \"f\" 1", 7, ' ', 'x'));
			s2.setBacktracking(bt);
			if (bt == 0) {
				try { s2.mSRC(); fail("expected MSE in mSRC loop 2"); }
				catch (MismatchedSetException expected) { assertNotNull(expected); }
			}
			else { s2.mSRC(); assertTrue(s2.isFailed()); }
		}
	}

	@Test
	public void testActionLiteralsStringLiteralEscSeqAndUnicodeEscapes() throws Exception {
		// 1. mACTION_CHAR_LITERAL (L1923-1982) & mACTION_STRING_LITERAL (L2018-2077):
		//    a) Valid forms exercising LA19_4 / LA20_4 == quote, backslash, other, and EOF (L1933, L2028!)
		String[] validCharLits = { "'\\''", "'\\\\'", "'\\a'", "'\\''a'", "'\\\\'a'", "'\\''\\\\'", "'a\\a'" };
		for (String cl : validCharLits) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(cl));
			lex.mACTION_CHAR_LITERAL();
			assertTrue(lex.getCharIndex() >= 3);
		}
		// Unterminated '\'' (LA19_0=='\\', LA19_2=='\'', LA19_4==EOF -> hits L1933 alt19=2!)
		QuietAntlrLexer clEof = new QuietAntlrLexer(new ANTLRStringStream("'\\'"));
		clEof.mACTION_CHAR_LITERAL();
		assertEquals(3, clEof.getCharIndex());

		// Unterminated "\"" (LA20_0=='\\', LA20_2=='"', LA20_4==EOF -> hits L2028 alt20=2!)
		String[] validStrLits = { "\"\\\"\"", "\"\\\\\"", "\"\\a\"", "\"\\\"a\"", "\"\\\"\\\\\"", "\"a\\a\"" };
		for (String sl : validStrLits) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(sl));
			lex.mACTION_STRING_LITERAL();
			assertTrue(lex.getCharIndex() >= 3);
		}
		QuietAntlrLexer slEof = new QuietAntlrLexer(new ANTLRStringStream("\"\\\""));
		slEof.mACTION_STRING_LITERAL();
		assertEquals(3, slEof.getCharIndex());

		//    b) synpred5 / synpred6 FALSE on LA19_2=='\\' (L1943, L2038) and LA19_2=='a' (L1953, L2048):
		//       Override match(int) to fail on '\\' at state.backtracking == 1 so synpred5/synpred6 return false!
		for (String cl : new String[]{ "'\\\\'", "'\\a'" }) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(cl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) { state.failed = true; return; }
					super.match(c);
				}
			};
			lex.mACTION_CHAR_LITERAL();
			assertEquals(cl.length(), lex.getCharIndex());
		}
		for (String sl : new String[]{ "\"\\\\\"", "\"\\a\"" }) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(sl)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == '\\' && state.backtracking > 0) { state.failed = true; return; }
					super.match(c);
				}
			};
			lex.mACTION_STRING_LITERAL();
			assertEquals(sl.length(), lex.getCharIndex());
		}

		//    c) mACTION_CHAR_LITERAL & mACTION_STRING_LITERAL body MSE (L1979-1982, L2074-2077) & mACTION_ESC fail at bt==1
		for (int mismatch : new int[]{ '\'', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("'a'", 1, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mACTION_CHAR_LITERAL(); fail("expected MSE in mACTION_CHAR_LITERAL"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { s.mACTION_CHAR_LITERAL(); assertTrue(s.isFailed()); }
			}
		}
		for (int mismatch : new int[]{ '"', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("\"a\"", 1, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mACTION_STRING_LITERAL(); fail("expected MSE in mACTION_STRING_LITERAL"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { s.mACTION_STRING_LITERAL(); assertTrue(s.isFailed()); }
			}
		}
		QuietAntlrLexer clEscFail = new QuietAntlrLexer(new ANTLRStringStream("'\\a'")) {
			@Override public void match(int c) throws MismatchedTokenException {
				if (c == '\\' && state.backtracking == 1) { state.failed = true; return; }
				super.match(c);
			}
		};
		clEscFail.setBacktracking(1); clEscFail.mACTION_CHAR_LITERAL(); assertTrue(clEscFail.isFailed());

		QuietAntlrLexer slEscFail = new QuietAntlrLexer(new ANTLRStringStream("\"\\a\"")) {
			@Override public void match(int c) throws MismatchedTokenException {
				if (c == '\\' && state.backtracking == 1) { state.failed = true; return; }
				super.match(c);
			}
		};
		slEscFail.setBacktracking(1); slEscFail.mACTION_STRING_LITERAL(); assertTrue(slEscFail.isFailed());

		// 2. mSTRING_LITERAL (L2295-2375):
		//    a) Range boundaries [0..'\t'], ['\u000B'..'\f'], ['\u000E'..'&'], ['('..'['], [']'..FFFF] + bt==1 (L2375)
		QuietAntlrLexer strOk = new QuietAntlrLexer(new ANTLRStringStream("'\u0000\t\u000B\f\u000E&([]\uFFFF'"));
		strOk.setBacktracking(1);
		strOk.mSTRING_LITERAL();
		assertFalse(strOk.isFailed());

		//    b) Inner alt24 NoViableAltException (L2314-2317): outer LA25_0 sees 'a', inner LA24_0 sees '\''!
		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("'a'", 1, 'a', '\''));
			s.setBacktracking(bt);
			if (bt == 0) {
				try { s.mSTRING_LITERAL(); fail("expected NVAE in mSTRING_LITERAL"); }
				catch (NoViableAltException expected) { assertNotNull(expected); }
			}
			else { s.mSTRING_LITERAL(); assertTrue(s.isFailed()); }
		}
		//    c) Inner alt24=2 body MSE (L2331, L2336-2339): passReads=2 ('a' passes LA25_0 and LA24_0), then mismatch!
		for (int mismatch : new int[]{ '\n', '\r', '\'', '\\', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("'a'", 1, 2, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mSTRING_LITERAL(); fail("expected MSE in mSTRING_LITERAL"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { s.mSTRING_LITERAL(); assertTrue(s.isFailed()); }
			}
		}
		//    d) mESC_SEQ fail (L2324), closing '\'' fail (L2369), unterminated bt==1 (L2375)
		QuietAntlrLexer strEscFail = new QuietAntlrLexer(new ANTLRStringStream("'\\"));
		strEscFail.setBacktracking(1); strEscFail.mSTRING_LITERAL(); assertTrue(strEscFail.isFailed());
		QuietAntlrLexer strUntermBt1 = new QuietAntlrLexer(new ANTLRStringStream("'abc"));
		strUntermBt1.setBacktracking(1); strUntermBt1.mSTRING_LITERAL(); assertFalse(strUntermBt1.isFailed());
		QuietAntlrLexer strCloseFail = new QuietAntlrLexer(new FlipCharStream("'a'", 2, 2, '\'', 'x'));
		strCloseFail.setBacktracking(1); strCloseFail.mSTRING_LITERAL(); assertTrue(strCloseFail.isFailed());

		// 3. mESC_SEQ (L2465-2546): every escape switch arm failing at bt==1, alt27=10 body MSE (L2536, L2541-2544), NVAE at bt==1 (L2470)
		QuietAntlrLexer escEofBt1 = new QuietAntlrLexer(new ANTLRStringStream("\\"));
		escEofBt1.setBacktracking(1); escEofBt1.mESC_SEQ(); assertTrue(escEofBt1.isFailed());

		String[] escAlts = { "\\b", "\\t", "\\n", "\\f", "\\r", "\\'", "\\\\", "\\u0041", "\\u{41}" };
		for (String ea : escAlts) {
			QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream(ea, 1, ea.charAt(1), '!'));
			s.setBacktracking(1);
			s.mESC_SEQ();
			assertTrue("Expected state.failed for mESC_SEQ(" + ea + ")", s.isFailed());
		}
		// alt27=10 valid at bt==1 (L2546 false) + body MSE across all escape gap chars ('\'', '\\', 'b', 'f', 'n', 'r', 't', 'u', EOF)
		QuietAntlrLexer escUnkBt1 = new QuietAntlrLexer(new ANTLRStringStream("\\z"));
		escUnkBt1.setBacktracking(1); escUnkBt1.mESC_SEQ(); assertFalse(escUnkBt1.isFailed());

		for (int mismatch : new int[]{ '\'', '\\', 'b', 'f', 'n', 'r', 't', 'u', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("\\z", 1, 'z', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mESC_SEQ(); fail("expected MSE in mESC_SEQ alt 10"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { s.mESC_SEQ(); assertTrue(s.isFailed()); }
			}
		}

		// 4. mHEX_DIGIT (gap chars '/', ':', 'G', 'g'), mUNICODE_ESC (bt==1 valid & failing at each of 4 hex positions)
		for (char badHex : new char[]{ '/', ':', 'G', 'g' }) {
			QuietAntlrLexer bh = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(badHex)));
			try { bh.mHEX_DIGIT(); fail("expected MSE in mHEX_DIGIT"); }
			catch (MismatchedSetException expected) { assertNotNull(expected); }
		}
		QuietAntlrLexer uOkBt1 = new QuietAntlrLexer(new ANTLRStringStream("u0AFf"));
		uOkBt1.setBacktracking(1); uOkBt1.mUNICODE_ESC(); assertFalse(uOkBt1.isFailed());
		for (int failAt = 1; failAt <= 4; failAt++) {
			QuietAntlrLexer uFail = new QuietAntlrLexer(new FlipCharStream("u0AFf", failAt, '0', 'z'));
			uFail.setBacktracking(1);
			uFail.mUNICODE_ESC();
			assertTrue("Expected mUNICODE_ESC fail at hex pos " + failAt, uFail.isFailed());
		}
		// Also test LA29_0/LA30_0/LA31_0 non-hex exits (0, 1, 2, 3 hex digits before non-hex)
		for (String shortU : new String[]{ "\\u/", "\\u0:", "\\u0AG", "\\u0AFg" }) {
			QuietAntlrLexer su = new QuietAntlrLexer(new ANTLRStringStream(shortU));
			su.mESC_SEQ();
			assertFalse(su.grammarErrors.isEmpty());
		}

		// 5. mUNICODE_EXTENDED_ESC (L2743-2773):
		//    a) > 6 hex digits inside STRING_LITERAL -> numDigits = 13 - 0 - 6 = 7 > 6 -> L2768-2773 ErrorType.INVALID_ESCAPE_SEQUENCE!
		QuietAntlrLexer uExtTooLong = new QuietAntlrLexer(new ANTLRStringStream("'\\u{12345678}'"));
		uExtTooLong.mSTRING_LITERAL();
		assertEquals(1, uExtTooLong.grammarErrors.size());
		assertEquals(ErrorType.INVALID_ESCAPE_SEQUENCE, uExtTooLong.grammarErrors.get(0));

		//    b) bt==1 valid (L2766 false)
		QuietAntlrLexer uExtBt1 = new QuietAntlrLexer(new ANTLRStringStream("u{1aF}"));
		uExtBt1.setBacktracking(1); uExtBt1.mUNICODE_EXTENDED_ESC(); assertFalse(uExtBt1.isFailed());

		//    c) loop body MSE at pos 2 across gap chars ('/', ':', 'G', 'g') at bt==0 & bt==1 (L2743, L2748-2751)
		for (int bad : new int[]{ '/', ':', 'G', 'g' }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("u{a}", 2, 'a', bad));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mUNICODE_EXTENDED_ESC(); fail("expected MSE in mUNICODE_EXTENDED_ESC"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else { s.mUNICODE_EXTENDED_ESC(); assertTrue(s.isFailed()); }
			}
		}
	}

	@Test
	public void testSpecialStateTransitionsDfa2AndDfa34() throws Exception {
		// 1. DFA2 inside mCOMMENT (' $ANTLR' SRC): exercise every special state (13, 14, 15, 18, 19, 20, 23) with
		//    - '\n' & '\r' + synpred1 true/false,
		//    - non-newline chars across all range intervals,
		//    - EOF & failing synpred1 at bt==0 and bt==1 (L3576-3702)!
		String[] dfa2Valid = {
			"// $ANTLRsrc \"file\" 123\n",
			"// $ANTLRsrc \"file\" 123\r",
			"// $ANTLRsrc \"file\" 123",
			"// $ANTLRsrc \"a\\nb\" 1\n",
			"// $ANTLRsrc \t\f\"f\" 1\n",
			"// $ANTLRsrc \"file\" x\n",
			"// $ANTLRsrc \"file\"a\n",
			"// $ANTLRsrc \u000B\n",
			"// $ANTLRsrc \u0000\n",
			"// $ANTLRsrc !\n",
			"// $ANTLRsrc x\n",
			"// $ANTLRsrc \"f\" \u0000\n",
			"// $ANTLRsrc \"f\" \u000B\n",
			"// $ANTLRsrc \"f\" !\n",
			"// $ANTLRsrc \"f\" /\n",
			"// $ANTLRsrc \"f\" :\n",
			"// $ANTLRsrc \"f\" 1\u000B\n",
			"// $ANTLRsrc \"f\" 1!\n",
			"// $ANTLRsrc \"f\" 1:\n",
			"// $ANTLRsrc \"f\" 1\u0000\n",
			"// $ANTLRsrc \"\\\u0000\" 1\n",
			"// $ANTLRsrc \"\\\u000B\" 1\n",
			"// $ANTLRsrc \"\\!\" 1\n",
			"// $ANTLRsrc \"\\a\" 1\n",
			"// $ANTLRsrc \"\\\uFFFF\" 1\n",
			"// $ANTLRsrc \"file\" \n",
			"// $ANTLRsrc \"file\" \r",
			"// $ANTLRsrc \"file\"\n",
			"// $ANTLRsrc \"file\"\r",
			"// $ANTLRsrc \n",
			"// $ANTLRsrc \r",
			"// $ANTLRsrc \"a\"",
			"// $ANTLRsrc \"a\" ",
			"// $ANTLRsrc ",
			"// $ANTLRsrc \"",
			"// $ANTLRsrc \"a\\",
			"// $ANTLRsrc \"a\\x"
		};
		for (String inp : dfa2Valid) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(inp));
			lex.mCOMMENT();
			assertTrue("Expected mCOMMENT to advance on: " + inp, lex.getCharIndex() >= 2);
		}
		// Unclosed-quote "// $ANTLRsrc \"...\n" inputs where DFA2 predicts alt 1 (SRC) via synpred1 and mACTION_STRING_LITERAL hits EOF expecting '"'
		String[] dfa2UnclosedQuote = {
			"// $ANTLRsrc \"\\\"\n",
			"// $ANTLRsrc \"a\\x\n",
			"// $ANTLRsrc \"a\\x\r",
			"// $ANTLRsrc \"a\\\n",
			"// $ANTLRsrc \"a\\\r",
			"// $ANTLRsrc \"a\n",
			"// $ANTLRsrc \"a\r",
			"// $ANTLRsrc \"\n",
			"// $ANTLRsrc \"\r"
		};
		for (String badInp : dfa2UnclosedQuote) {
			QuietAntlrLexer dfa2Throw = new QuietAntlrLexer(new ANTLRStringStream(badInp));
			try {
				dfa2Throw.mCOMMENT();
				fail("expected MismatchedTokenException inside mSRC for: " + badInp);
			}
			catch (MismatchedTokenException expected) {
				assertEquals('"', expected.expecting);
			}
		}
		// Make synpred1 (" $ANTLR") fail at bt==2 on '\n'/'\r' so DFA2 special states hit s=-1 -> L3702 (state.failed=true) at bt==1!
		String[] dfa2SpecialStates = {
			"// $ANTLRsrc \"\n",
			"// $ANTLRsrc \"a\\\n",
			"// $ANTLRsrc \"a\\x\n",
			"// $ANTLRsrc \"a\"\n",
			"// $ANTLRsrc \"a\" \n",
			"// $ANTLRsrc \"a\" 1\n",
			"// $ANTLRsrc \n"
		};
		for (String spInp : dfa2SpecialStates) {
			QuietAntlrLexer l1 = new QuietAntlrLexer(new ANTLRStringStream(spInp)) {
				@Override public void match(String s) throws MismatchedTokenException {
					if (" $ANTLR".equals(s) && state.backtracking >= 2) { state.failed = true; return; }
					super.match(s);
				}
			};
			l1.setBacktracking(1);
			l1.mCOMMENT();
			assertTrue("Expected state.failed or plain-comment advance for: " + spInp, l1.isFailed() || l1.getCharIndex() >= 2);
		}

		// 2. DFA34 inside mTokens (L4029, L4038-4046):
		//    - L4038-4039: '[' followed by '\n' or '\r' with inLexerRule()==false (s=41) vs inLexerRule()==true (s=-1 -> NVAE/failed!)
		//    - L4038: '[' followed by [0..'\t'], ['\u000B'..'\f'], ['\u000E'..FFFF] with inLexerRule()==true & false
		for (String brk : new String[]{ "[\u0000]", "[\u000B]", "[a]", "[\n]", "[\r]" }) {
			QuietAntlrLexer lParser = new QuietAntlrLexer(new ANTLRStringStream(brk));
			lParser.lexerRuleSequence = new boolean[]{ false };
			lParser.mTokens();
			assertEquals(ANTLRLexer.ARG_ACTION, lParser.getStateType());
		}
		// '[' followed by '\n' or '\r' when inLexerRule()==true -> DFA34 falls back to ERRCHAR!
		for (String nlBrk : new String[]{ "[\n]", "[\r]" }) {
			QuietAntlrLexer l0 = new QuietAntlrLexer(new ANTLRStringStream(nlBrk));
			l0.lexerRuleSequence = new boolean[]{ true };
			l0.mTokens();
			assertEquals(ANTLRLexer.ERRCHAR, l0.getStateType());
		}
		// Trigger DFA34 specialStateTransition s=-1 at bt==0 (throws NVAE) and bt==1 (L4046 state.failed=true!) via empty EOF input
		QuietAntlrLexer dfa34Eof0 = new QuietAntlrLexer(new ANTLRStringStream(""));
		try {
			dfa34Eof0.mTokens();
			fail("expected NoViableAltException on empty input in mTokens");
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected);
		}
		QuietAntlrLexer dfa34Eof1 = new QuietAntlrLexer(new ANTLRStringStream(""));
		dfa34Eof1.setBacktracking(1);
		dfa34Eof1.mTokens();
		assertTrue(dfa34Eof1.isFailed());
		// Also L4029 ERRCHAR gaps ('\u0000', '\u000B', '\u000E', '!', '%', '\\', '\u007F', '\u00D7', '\u00F7', '\u0300', '\u037E', '\u2000', '\u200E', '\u2190', '\u2FF0', '\uD800', '\uFDD0', '\uFFFE')
		char[] errGaps = {
			'\u0000', '\u000B', '\u000E', '!', '%', '\\', '\u007F', '\u00D7', '\u00F7',
			'\u0300', '\u037E', '\u2000', '\u200E', '\u2190', '\u2FF0', '\uD800', '\uFDD0', '\uFFFE'
		};
		for (char ec : errGaps) {
			QuietAntlrLexer el = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(ec)));
			el.mTokens();
			assertEquals(ANTLRLexer.ERRCHAR, el.getStateType());
		}

		// 3. Ensure EarlyExitException import used cleanly on mINT("") at bt==0
		QuietAntlrLexer emptyInt = new QuietAntlrLexer(new ANTLRStringStream(""));
		try {
			emptyInt.mINT();
			fail("expected EarlyExitException on empty mINT");
		}
		catch (EarlyExitException expected) {
			assertNotNull(expected);
		}
	}
}
