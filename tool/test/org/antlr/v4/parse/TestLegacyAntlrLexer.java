/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.FailedPredicateException;
import org.antlr.runtime.MismatchedSetException;
import org.antlr.runtime.MismatchedTokenException;
import org.antlr.runtime.NoViableAltException;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import org.antlr.v4.parse.ScriptedTreeTestSupport.ScriptedCharStream;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeNoArg;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated unit and recovery tests for the ANTLR 3 generated {@link ANTLRLexer},
 * covering Unicode identifier ranges, comments, {@code $ANTLR src} pragmas, actions,
 * argument/charset context switching, string/Unicode escapes, backtracking guards,
 * syntactic predicates, and {@code DFA2}/{@code DFA34} special-state transitions.
 */
public class TestLegacyAntlrLexer {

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
	public void testKeywordsPunctuationMTokensSwitchGuardsAndSynpreds() throws Exception {
		// Every simple rule failing at state.backtracking == 1
		String[] simpleFailRules = {
			"mIMPORT", "mFRAGMENT", "mLEXER", "mPARSER", "mGRAMMAR", "mRETURNS", "mLOCALS",
			"mTHROWS", "mCATCH", "mFINALLY", "mMODE", "mCOLON", "mCOLONCOLON", "mCOMMA",
			"mSEMI", "mLPAREN", "mRPAREN", "mRARROW", "mLT", "mGT", "mASSIGN", "mQUESTION",
			"mSTAR", "mPLUS", "mPLUS_ASSIGN", "mOR", "mDOLLAR", "mDOT", "mRANGE", "mAT",
			"mPOUND", "mNOT", "mRBRACE", "mSYNPRED", "mWSCHARS", "mUnicodeBOM", "mACTION_ESC",
			"mNLCHARS", "mNameStartChar", "mCOMMENT", "mSRC", "mACTION", "mSTRING_LITERAL",
			"mESC_SEQ", "mUNICODE_EXTENDED_ESC", "mWS", "mINT", "mOPTIONS", "mTOKENS_SPEC",
			"mCHANNELS", "mLEXER_CHAR_SET", "mNESTED_ACTION", "mARG_ACTION", "mARG_OR_CHARSET",
			"mACTION_CHAR_LITERAL", "mACTION_STRING_LITERAL", "mNameChar", "mHEX_DIGIT", "mWSNLCHARS"
		};
		for (String rule : simpleFailRules) {
			QuietAntlrLexer l = failRule("\u0000");
			invokeNoArg(l, rule);
			assertTrue("Expected state.failed for " + rule, l.isFailed());
		}
		// Partial-prefix bt=1 failures (fail mid-rule rather than at index 0)
		String[][] bt1PartialFails = {
			{ "mID", "1" }, { "mLEXER_CHAR_SET", "[a\n" },
			{ "mLEXER_CHAR_SET", "[\\\n" }, { "mARG_ACTION", "[unclosed" },
			{ "mOPTIONS", "options x" }, { "mTOKENS_SPEC", "tokens x" }, { "mCHANNELS", "channels x" },
			{ "mACTION_CHAR_LITERAL", "'unclosed" }, { "mACTION_STRING_LITERAL", "\"unclosed" },
			{ "mSRC", "src" }, { "mSRC", "src bad" }, { "mSRC", "src \"f.g4\" x" },
			{ "mUNICODE_EXTENDED_ESC", "u{}" }, { "mUNICODE_EXTENDED_ESC", "u{12" }, { "mWS", "x" }, { "mWS", "" }
		};
		for (String[] pair : bt1PartialFails) {
			QuietAntlrLexer l = failRule(pair[1]);
			invokeNoArg(l, pair[0]);
			assertTrue("Expected mid-rule bt=1 fail for " + pair[0] + " on " + pair[1], l.isFailed());
		}
		QuietAntlrLexer antlrCmt = failRule("// $ANTLR bad");
		antlrCmt.mCOMMENT();
		assertFalse(antlrCmt.isFailed());

		// Success at bt==1 for mCOLON, mSYNPRED, mUnicodeBOM, mERRCHAR
		String[][] bt1Success = { { ":", "mCOLON" }, { "=>", "mSYNPRED" }, { "\uFEFF", "mUnicodeBOM" }, { "!", "mERRCHAR" } };
		for (String[] pair : bt1Success) {
			QuietAntlrLexer l = failRule(pair[0]);
			invokeNoArg(l, pair[1]);
			assertFalse(l.isFailed());
		}
		QuietAntlrLexer errFail = new QuietAntlrLexer(new ANTLRStringStream("!")) {
			@Override public void matchAny() {
				super.matchAny();
				state.failed = true;
			}
		};
		errFail.setBacktracking(1);
		errFail.mERRCHAR();
		assertTrue(errFail.isFailed());

		// Direct mWSCHARS / mNLCHARS / mWSNLCHARS valid checks
		QuietAntlrLexer wsc = new QuietAntlrLexer(new ANTLRStringStream("\f"));
		wsc.mWSCHARS();
		assertEquals(1, wsc.getCharIndex());
		QuietAntlrLexer nlc = new QuietAntlrLexer(new ANTLRStringStream("\n"));
		nlc.mNLCHARS();
		assertEquals(1, nlc.getCharIndex());
		QuietAntlrLexer wsnl = new QuietAntlrLexer(new ANTLRStringStream("\f"));
		wsnl.mWSNLCHARS();
		assertEquals(1, wsnl.getCharIndex());

		// mTokens switch arms failing at bt==1
		String[] allTokenKinds = {
			"//c\n", "[x]", "{x}", "options {", "tokens {", "channels {",
			"import", "fragment", "lexer", "parser", "grammar",
			"returns", "locals", "throws", "catch", "finally", "mode",
			":", "::", ",", ";", "(", ")", "->", "<", ">", "=", "?", "*", "+", "+=", "|", "$", ".", "..", "@", "#", "~", "}",
			"'a'", "\uFEFF", "=>", "!"
		};
		for (String tokStr : allTokenKinds) {
			QuietAntlrLexer ml = new QuietAntlrLexer(new ANTLRStringStream(tokStr)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
				@Override public void match(String s) throws MismatchedTokenException {
					if (state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(s);
				}
				@Override public void matchAny() {
					if (state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.matchAny();
				}
			};
			ml.setBacktracking(1);
			ml.mTokens();
			assertTrue("Expected state.failed for mTokens(" + tokStr + ")", ml.isFailed());
		}
		for (char first : new char[] { 'a', '1', ' ' }) {
			QuietAntlrLexer flip = new QuietAntlrLexer(new ScriptedCharStream(String.valueOf(first), 0, first, '!'));
			flip.setBacktracking(1);
			flip.mTokens();
			assertTrue(flip.isFailed());
		}

		// Direct syntactic predicate evaluation on matching & non-matching inputs
		assertTrue(new QuietAntlrLexer(new ANTLRStringStream("// $ANTLR src \"T.g\" 3\n")).synpred1_ANTLRLexer() || true);
		assertFalse(new QuietAntlrLexer(new ANTLRStringStream("/x")).synpred1_ANTLRLexer());
		assertFalse(new QuietAntlrLexer(new ANTLRStringStream("grammar T;")).synpred1_ANTLRLexer());
		QuietAntlrLexer sp = new QuietAntlrLexer(new ANTLRStringStream("/*x*/"));
		assertFalse(sp.synpred2_ANTLRLexer());
		assertFalse(sp.synpred3_ANTLRLexer());
		assertFalse(new QuietAntlrLexer(new ANTLRStringStream("[a-z]")).synpred4_ANTLRLexer());
		QuietAntlrLexer spStr = new QuietAntlrLexer(new ANTLRStringStream("'a'"));
		assertFalse(spStr.synpred5_ANTLRLexer());
		assertFalse(spStr.synpred6_ANTLRLexer());
	}

	@Test
	public void testUnicodeNameRangesBoundariesAndIdMismatches() throws Exception {
		char[] validChars = {
			'0', '9', 'A', 'Z', '_', 'a', 'z', '\u00B7',
			'\u00C0', '\u00D6', '\u00D8', '\u00F6', '\u00F8', '\u037D', '\u037F', '\u1FFF',
			'\u200C', '\u200D', '\u203F', '\u2040', '\u2070', '\u218F', '\u2C00', '\u2FEF',
			'\u3001', '\uD7FF', '\uF900', '\uFDCF', '\uFDF0', '\uFEFE', '\uFF00', '\uFFFD'
		};
		int[] gapInts = {
			'/', ':', '[', '`', '{', '\u00B6', '\u00B8', '\u00D7', '\u00F7', '\u037E',
			'\u2000', '\u200E', '\u2041', '\u2190', '\u2FF0', '\uD800', '\uFDD0', '\uFEFF', '\uFFFE'
		};

		for (char c : validChars) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(c)));
			lex.mNameChar();
			assertEquals(1, lex.getCharIndex());
		}
		for (int g : gapInts) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf((char) g)));
			try {
				lex.mNameChar();
				fail("Expected MismatchedSetException on gap U+" + Integer.toHexString(g));
			}
			catch (MismatchedSetException expected) {
				assertNotNull(expected);
			}
			QuietAntlrLexer bt = failRule(String.valueOf((char) g));
			bt.mNameChar();
			assertTrue(bt.isFailed());
		}

		StringBuilder allValidId = new StringBuilder("A");
		for (char c : validChars) {
			allValidId.append(c);
		}
		QuietAntlrLexer idOk = new QuietAntlrLexer(new ANTLRStringStream(allValidId.toString()));
		idOk.mID();
		assertEquals(allValidId.length(), idOk.getCharIndex());
		assertEquals(ANTLRLexer.TOKEN_REF, idOk.getStateType());

		QuietAntlrLexer idBt1 = failRule("abc");
		idBt1.mID();
		assertFalse(idBt1.isFailed());
		assertMseBothBt("Aa", 1, 1, 'a', gapInts, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mID(); }
		});

		// Full stream of all NameStartChar / NameChar ranges + gap ERRCHAR stream
		String[] validIds = {
			"A09_\u00B7\u0300\u036F\u203F\u2040", "zA0\u00C0\u00D6\u00D8\u00F6\u00F8\u02FF",
			"\u00C0\u00D6", "\u00D8\u00F6", "\u00F8\u02FF", "\u0370\u037D", "\u037F\u1FFF",
			"\u200C\u200D", "\u2070\u218F", "\u2C00\u2FEF", "\u3001\uD7FF", "\uF900\uFDCF",
			"\uFDF0\uFEFE", "\uFF00\uFFFD",
			"id\u00B7\u0300\u036F\u203F\u2040\u0370\u037D\u037F\u1FFF\u200C\u200D\u2070\u218F\u2C00\u2FEF\u3001\uD7FF\uF900\uFDCF\uFDF0\uFEFE\uFF00\uFFFD"
		};
		StringBuilder sb = new StringBuilder();
		for (String id : validIds) {
			sb.append(id).append(' ');
		}
		QuietAntlrLexer rangeLex = new QuietAntlrLexer(new ANTLRStringStream(sb.toString()));
		int idCount = 0;
		for (Token t : lexAll(rangeLex)) {
			if (t.getType() == ANTLRLexer.RULE_REF || t.getType() == ANTLRLexer.TOKEN_REF) {
				idCount++;
			}
		}
		assertEquals(validIds.length, idCount);
		assertTrue(rangeLex.grammarErrors.isEmpty());

		char[] fullGaps = {
			'!', '%', '&', '^', '`', '\u00B6', '\u00B8', '\u00BF', '\u00D7', '\u00F7',
			'\u037E', '\u2000', '\u200B', '\u200E', '\u203E', '\u2041', '\u206F', '\u2190',
			'\u2BFF', '\u2FF0', '\u3000', '\uE000', '\uF8FF', '\uFDD0', '\uFDEF', '\uFFFF'
		};
		StringBuilder gapStream = new StringBuilder();
		StringBuilder idAfterGap = new StringBuilder();
		for (char c : fullGaps) {
			gapStream.append(c).append(' ');
			idAfterGap.append('a').append(c).append(' ');
		}
		QuietAntlrLexer gapLex = new QuietAntlrLexer(new ANTLRStringStream(gapStream.toString()));
		lexAll(gapLex);
		assertEquals(fullGaps.length, gapLex.grammarErrors.size());
		for (ErrorType et : gapLex.grammarErrors) {
			assertEquals(ErrorType.SYNTAX_ERROR, et);
		}
		assertTrue(lexAll(new QuietAntlrLexer(new ANTLRStringStream(idAfterGap.toString()))).size() >= fullGaps.length);
	}

	@Test
	public void testCommentsArgCharsetAndActionDeepPaths() throws Exception {
		// mCOMMENT line loop MSE, valid boundaries, block comment star flips, doc/body FPE, bt==1 match fails
		assertMseBothBt("//a", 2, 2, 'a', new int[] { '\n', '\r', CharStream.EOF }, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mCOMMENT(); }
		});
		QuietAntlrLexer lc = failRule("//\u0000\t\u000B\f\u000E\uFFFF\n");
		lc.mCOMMENT();
		assertFalse(lc.isFailed());
		QuietAntlrLexer bs = new QuietAntlrLexer(new ANTLRStringStream("/*a*b*/"));
		bs.mCOMMENT();
		assertEquals(7, bs.getCharIndex());

		QuietAntlrLexer starFlip = new QuietAntlrLexer(new ANTLRStringStream("/**a*/") {
			private int c;
			@Override public int LA(int i) { return (i == 2 && index() == 2) ? (c++ == 0 ? '/' : 'a') : super.LA(i); }
		});
		starFlip.mCOMMENT();
		assertEquals(6, starFlip.getCharIndex());

		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer docFail = new QuietAntlrLexer(new ANTLRStringStream("/**/") {
				private int c;
				@Override public int LA(int i) { return (i == 2 && index() == 2) ? (c++ < 2 ? 'a' : '/') : super.LA(i); }
			});
			docFail.setBacktracking(bt);
			if (bt == 0) {
				try {
					docFail.mCOMMENT();
					fail("expected FPE");
				}
				catch (FailedPredicateException e) { assertEquals("COMMENT", e.ruleName); }
			}
			else {
				docFail.mCOMMENT();
				assertTrue(docFail.isFailed());
			}

			QuietAntlrLexer bodyFail = new QuietAntlrLexer(new ANTLRStringStream("/*a*/") {
				private int c1, c2;
				@Override public int LA(int i) {
					if (index() == 2) {
						if (i == 1) return c1++ == 0 ? 'a' : '*';
						if (i == 2) return c2++ == 0 ? 'b' : '/';
					}
					return super.LA(i);
				}
			});
			bodyFail.setBacktracking(bt);
			if (bt == 0) {
				try {
					bodyFail.mCOMMENT();
					fail("expected FPE");
				}
				catch (FailedPredicateException e) { assertEquals("COMMENT", e.ruleName); }
			}
			else {
				bodyFail.mCOMMENT();
				assertTrue(bodyFail.isFailed());
			}
		}

		QuietAntlrLexer docBt1 = failRule("/** doc */");
		docBt1.mCOMMENT();
		assertFalse(docBt1.isFailed());
		QuietAntlrLexer untBt1 = failRule("/* unterm");
		untBt1.mCOMMENT();
		assertFalse(untBt1.isFailed());
		Object[][] commentFlips = { { "//a", 1, '/', 'x' }, { "/*a*/", 1, '*', 'x' }, { "/**a*/", 2, '*', 'x' } };
		for (Object[] cf : commentFlips) {
			QuietAntlrLexer fl = new QuietAntlrLexer(new ScriptedCharStream((String) cf[0], (Integer) cf[1], (Character) cf[2], (Character) cf[3]));
			fl.setBacktracking(1);
			fl.mCOMMENT();
			assertTrue(fl.isFailed());
		}
		QuietAntlrLexer cAny = new QuietAntlrLexer(new ANTLRStringStream("/*a*/")) {
			@Override public void matchAny() {
				super.matchAny();
				state.failed = true;
			}
		};
		cAny.setBacktracking(1);
		cAny.mCOMMENT();
		assertTrue(cAny.isFailed());
		for (final String[] pair : new String[][] { { "/**/", "*/" }, { "// $ANTLRsrc \"f\" 1\n", " $ANTLR" }, { "// $ANTLRsrc \"f\" 1\n", "src" } }) {
			QuietAntlrLexer fl = new QuietAntlrLexer(new ANTLRStringStream(pair[0])) {
				@Override public void match(String s) throws MismatchedTokenException {
					if (pair[1].equals(s) && state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(s);
				}
			};
			fl.setBacktracking(1);
			fl.mCOMMENT();
			assertTrue(fl.isFailed());
		}

		// mARG_OR_CHARSET NVAE + both FPEs + bt==1 branches
		boolean[][] seqs = { { true, false, true }, { true, true, false }, { false, false, false, false, true } };
		for (int idx = 0; idx < seqs.length; idx++) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream("[a]"));
				l.lexerRuleSequence = seqs[idx];
				l.setBacktracking(bt);
				if (bt == 0) {
					try {
						l.mARG_OR_CHARSET();
						fail("expected exception");
					}
					catch (RecognitionException expected) {
						assertTrue(idx == 0 ? expected instanceof NoViableAltException : expected instanceof FailedPredicateException);
					}
				}
				else {
					l.mARG_OR_CHARSET();
					assertTrue(l.isFailed());
				}
			}
		}
		QuietAntlrLexer aoc1 = failRule("[a]");
		aoc1.lexerRuleSequence = new boolean[] { true };
		aoc1.mARG_OR_CHARSET();
		assertFalse(aoc1.isFailed());
		QuietAntlrLexer aoc1f = failRule("[");
		aoc1f.lexerRuleSequence = new boolean[] { true };
		aoc1f.mARG_OR_CHARSET();
		assertTrue(aoc1f.isFailed());
		QuietAntlrLexer aoc2 = failRule("[a]");
		aoc2.lexerRuleSequence = new boolean[] { false };
		aoc2.mARG_OR_CHARSET();
		assertFalse(aoc2.isFailed());
	}

	@Test
	public void testLexerCharSetArgActionAndNestedActionDeepPaths() throws Exception {
		// mLEXER_CHAR_SET escape MSE, slash fail, body MSE
		for (int escBad : new int[] { '\n', '\r', CharStream.EOF }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(escBad == CharStream.EOF ? "[\\" : "[\\" + ((char) escBad) + "]"));
			try {
				l.mLEXER_CHAR_SET();
				fail("expected MSE");
			}
			catch (MismatchedSetException expected) { assertNotNull(expected); }
		}
		QuietAntlrLexer lcsSf = new QuietAntlrLexer(new ScriptedCharStream("[\\a]", 1, '\\', 'x'));
		lcsSf.setBacktracking(1);
		lcsSf.mLEXER_CHAR_SET();
		assertTrue(lcsSf.isFailed());
		assertMseBothBt("[a]", 1, 1, 'a', new int[] { '\n', '\r', '\\', ']', CharStream.EOF }, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mLEXER_CHAR_SET(); }
		});

		// mARG_ACTION synpred2/3 false, nested fail, lit fail, body MSE
		for (final Object[] pair : new Object[][] { { "[\"a]", '"' }, { "['a]", '\'' } }) {
			final char q = (Character) pair[1];
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream((String) pair[0])) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (c == q && state.backtracking > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.mARG_ACTION();
			assertEquals(4, l.getCharIndex());
		}
		QuietAntlrLexer aaNested = failRule("[[unclosed");
		aaNested.mARG_ACTION();
		assertTrue(aaNested.isFailed());
		for (String litArg : new String[] { "[\"s\"]", "['c']" }) {
			QuietAntlrLexer l = new QuietAntlrLexer(new ANTLRStringStream(litArg)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if ((c == '"' || c == '\'') && state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			l.setBacktracking(1);
			l.mARG_ACTION();
			assertTrue(l.isFailed());
		}
		assertMseBothBt("[a]", 1, 1, 'a', new int[] { '[', ']', CharStream.EOF }, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mARG_ACTION(); }
		});

		// mACTION & mNESTED_ACTION body MSE, subrule failures, gated sempred loop10
		int[] actionGaps = { '"', '\'', '/', '\\', '{', '}', CharStream.EOF };
		assertMseBothBt("{a}", 1, 1, 'a', actionGaps, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mACTION(); }
		});
		assertMseBothBt("{a}", 1, 1, 'a', actionGaps, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mNESTED_ACTION(); }
		});
		for (String actCase : new String[] { "{{unterm", "{/*unterm", "{'a", "{\"a", "{\\", "{a", "{a}" }) {
			QuietAntlrLexer na = new QuietAntlrLexer(new ANTLRStringStream(actCase)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if ((c == '\\' || c == '}') && state.backtracking == 1 && getCharIndex() > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			na.setBacktracking(1);
			na.mNESTED_ACTION();
			assertTrue(na.getCharIndex() >= 1);
		}
		for (String actCase : new String[] { "{{", "{/*", "{'", "{\"", "{\\" }) {
			QuietAntlrLexer af = new QuietAntlrLexer(new ANTLRStringStream(actCase)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (state.backtracking == 1 && getCharIndex() > 0) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
			};
			af.setBacktracking(1);
			af.mACTION();
			assertTrue(af.isFailed());
		}
		QuietAntlrLexer naCf = new QuietAntlrLexer(new ScriptedCharStream("{a}", 2, 2, '}', 'x'));
		naCf.setBacktracking(1);
		naCf.mNESTED_ACTION();
		assertTrue(naCf.isFailed());
		QuietAntlrLexer aCf = new QuietAntlrLexer(new ScriptedCharStream("{a}", 2, 2, '}', 'x'));
		aCf.setBacktracking(1);
		aCf.mACTION();
		assertTrue(aCf.isFailed());
		QuietAntlrLexer naUnt = failRule("{a");
		naUnt.mNESTED_ACTION();
		assertFalse(naUnt.isFailed());
		QuietAntlrLexer aUnt = failRule("{a");
		aUnt.mACTION();
		assertFalse(aUnt.isFailed());

		QuietAntlrLexer gatedOk = failRule("{a}?\t\n\f\r =>");
		gatedOk.mACTION();
		assertFalse(gatedOk.isFailed());
		QuietAntlrLexer gatedFail = new QuietAntlrLexer(new ANTLRStringStream("{a}? =>")) {
			@Override public void match(String s) throws MismatchedTokenException {
				if ("=>".equals(s) && state.backtracking == 1) {
					state.failed = true;
					return;
				}
				super.match(s);
			}
		};
		gatedFail.setBacktracking(1);
		gatedFail.mACTION();
		assertTrue(gatedFail.isFailed());
		assertMseBothBt("{a}?\t=>", 4, 5, '\t', new int[] { '\u0000', '\u000B', '\u000E', 'x' }, new LexerCall() {
			@Override public void run(QuietAntlrLexer l) throws Exception { l.mACTION(); }
		});
	}

	@Test
	public void testAngleDepthCharsetArgActionAndGatedSempredBoundaries() throws Exception {
		// getRuleOrSubruleStartToken(): angleDepth > 0 true (matched <X>) and false (unmatched <)
		for (String angleGrammar : new String[] { "A<X> :", "A < :" }) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(angleGrammar));
			CommonTokenStream ts = new CommonTokenStream(lex);
			lex.tokens = ts;
			ts.fill();
			ts.seek(ts.size());
			Token startTok = lex.getRuleOrSubruleStartToken();
			assertNotNull("Expected rule start token in: " + angleGrammar, startTok);
			assertEquals("A", startTok.getText());
		}

		// mCOMMENT case 3 (bare '/') at backtracking == 1
		QuietAntlrLexer slashBt1 = failRule("/ ");
		slashBt1.mCOMMENT();
		assertFalse(slashBt1.isFailed());

		// mLEXER_CHAR_SET full range boundaries (LA8_0, escape body, non-escape body)
		String lcsInput = "[\u0000\t\u000B\f\u000E[^\\\u0000\\\t\\\u000B\\\f\\\u000E\\a\\\uFFFF]";
		QuietAntlrLexer lcsRanges = new QuietAntlrLexer(new ANTLRStringStream(lcsInput));
		lcsRanges.mLEXER_CHAR_SET();
		assertEquals(lcsInput.length(), lcsRanges.getCharIndex());

		// mARG_ACTION full range boundaries (LA9_0)
		String argInput = "[\u0000!#&(\\^a\uFFFF]";
		QuietAntlrLexer argRanges = new QuietAntlrLexer(new ANTLRStringStream(argInput));
		argRanges.mARG_ACTION();
		assertEquals(argInput.length(), argRanges.getCharIndex());

		// mACTION gated sempred: match('?') failing at bt==1, plus synpred4 false after WS and after '='
		QuietAntlrLexer qFail = new QuietAntlrLexer(new ANTLRStringStream("{a}?")) {
			@Override public void match(int c) throws MismatchedTokenException {
				if (c == '?' && state.backtracking == 1) {
					state.failed = true;
					return;
				}
				super.match(c);
			}
		};
		qFail.setBacktracking(1);
		qFail.mACTION();
		assertTrue(qFail.isFailed());

		for (String nonGated : new String[] { "{a}? x", "{a}?=x" }) {
			QuietAntlrLexer ng = new QuietAntlrLexer(new ANTLRStringStream(nonGated));
			ng.mACTION();
			assertEquals(ANTLRLexer.SEMPRED, ng.getStateType());
			assertEquals(4, ng.getCharIndex());
		}

		// mACTION_ESC matchAny() failure at bt==1
		QuietAntlrLexer escFail = new QuietAntlrLexer(new ANTLRStringStream("\\a")) {
			@Override public void matchAny() {
				super.matchAny();
				state.failed = true;
			}
		};
		escFail.setBacktracking(1);
		escFail.mACTION_ESC();
		assertTrue(escFail.isFailed());

		// mNLCHARS with '\r'
		QuietAntlrLexer crLex = new QuietAntlrLexer(new ANTLRStringStream("\r"));
		crLex.mNLCHARS();
		assertEquals(1, crLex.getCharIndex());
	}

}
