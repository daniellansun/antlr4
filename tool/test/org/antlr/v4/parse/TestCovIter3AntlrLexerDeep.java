/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.FailedPredicateException;
import org.antlr.runtime.MismatchedSetException;
import org.antlr.runtime.MismatchedTokenException;
import org.antlr.runtime.NoViableAltException;
import org.antlr.v4.tool.ErrorType;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 deep coverage tests for ANTLR 3 generated {@link ANTLRLexer}:
 * keyword/punctuation backtracking guards, {@code mTokens} switch-arm failure
 * paths, full 16-range Unicode {@code mNameChar}/{@code mID} boundaries, and
 * comment/charset/action rule edge cases.
 */
public class TestCovIter3AntlrLexerDeep {

	static class QuietAntlrLexer extends ANTLRLexer {
		final List<String> errors = new ArrayList<String>();
		final List<ErrorType> grammarErrors = new ArrayList<ErrorType>();
		boolean[] lexerRuleSequence;
		int lexerRuleIdx;

		QuietAntlrLexer(CharStream input) {
			super(input);
			state.tokenStartCharIndex = 0;
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}

		@Override
		public void grammarError(ErrorType etype, org.antlr.runtime.Token token, Object... args) {
			grammarErrors.add(etype);
		}

		@Override
		public boolean inLexerRule() {
			if (lexerRuleSequence != null && lexerRuleSequence.length > 0) {
				int idx = lexerRuleIdx < lexerRuleSequence.length ? lexerRuleIdx++ : lexerRuleSequence.length - 1;
				return lexerRuleSequence[idx];
			}
			return super.inLexerRule();
		}

		void setBacktracking(int level) {
			state.backtracking = level;
		}

		boolean isFailed() {
			return state.failed;
		}

		int getStateType() {
			return state.type;
		}
	}

	/**
	 * Deterministic {@link ANTLRStringStream} that flips {@code LA(1)} after
	 * {@code passReads} reads at {@code flipPos}.
	 */
	static final class FlipCharStream extends ANTLRStringStream {
		private final int flipPos;
		private final int passReads;
		private final int firstLa1;
		private final int thenLa1;
		private int seen;

		FlipCharStream(String input, int flipPos, int firstLa1, int thenLa1) {
			this(input, flipPos, 1, firstLa1, thenLa1);
		}

		FlipCharStream(String input, int flipPos, int passReads, int firstLa1, int thenLa1) {
			super(input);
			this.flipPos = flipPos;
			this.passReads = passReads;
			this.firstLa1 = firstLa1;
			this.thenLa1 = thenLa1;
		}

		@Override
		public int LA(int i) {
			if (i == 1 && index() == flipPos) {
				return seen++ < passReads ? firstLa1 : thenLa1;
			}
			return super.LA(i);
		}
	}

	private static QuietAntlrLexer failRule(String input) {
		QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(input));
		lex.setBacktracking(1);
		return lex;
	}

	@Test
	public void testAllSimpleRulesBacktrackingFailAndMTokensSwitchGuards() throws Exception {
		// 1. Every keyword/punctuation/helper rule failing at state.backtracking == 1 (closes ~40 single-branch guards!)
		QuietAntlrLexer l;
		l = failRule("\u0000"); l.mIMPORT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mFRAGMENT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mLEXER(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mPARSER(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mGRAMMAR(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mRETURNS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mLOCALS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mTHROWS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mCATCH(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mFINALLY(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mMODE(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mCOLON(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mCOLONCOLON(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mCOMMA(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mSEMI(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mLPAREN(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mRPAREN(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mRARROW(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mLT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mGT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mASSIGN(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mQUESTION(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mSTAR(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mPLUS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mPLUS_ASSIGN(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mOR(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mDOLLAR(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mDOT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mRANGE(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mAT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mPOUND(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mNOT(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mRBRACE(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mSYNPRED(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mWSCHARS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mUnicodeBOM(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mACTION_ESC(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mNLCHARS(); assertTrue(l.isFailed());
		l = failRule("\u0000"); l.mNameStartChar(); assertTrue(l.isFailed());

		// Also cover mCOLON, mSYNPRED, mUnicodeBOM, mERRCHAR at bt==1 when match succeeds (state.backtracking==0 FALSE!)
		QuietAntlrLexer colBt1 = failRule(":");
		colBt1.mCOLON();
		assertFalse(colBt1.isFailed());
		QuietAntlrLexer synBt1 = failRule("=>");
		synBt1.mSYNPRED();
		assertFalse(synBt1.isFailed());
		QuietAntlrLexer bomBt1 = failRule("\uFEFF");
		bomBt1.mUnicodeBOM();
		assertFalse(bomBt1.isFailed());
		QuietAntlrLexer errBt1 = failRule("!");
		errBt1.mERRCHAR();
		assertFalse(errBt1.isFailed());
		// mERRCHAR matchAny() failing at bt==1
		QuietAntlrLexer errFail = new QuietAntlrLexer(new ANTLRStringStream("!")) {
			@Override public void matchAny() { super.matchAny(); state.failed = true; }
		};
		errFail.setBacktracking(1);
		errFail.mERRCHAR();
		assertTrue(errFail.isFailed());

		// mWSCHARS valid '\f' and '\t'
		QuietAntlrLexer wsc = new QuietAntlrLexer(new ANTLRStringStream("\f"));
		wsc.mWSCHARS();
		assertEquals(1, wsc.getCharIndex());

		// 2. mTokens switch arms: run every match()-based token kind at state.backtracking == 1 with match/matchAny failing at bt == 1
		String[] allTokenKinds = {
			"//c\n", "[x]", "{x}", "options {", "tokens {", "channels {",
			"import", "fragment", "lexer", "parser", "grammar",
			"returns", "locals", "throws", "catch", "finally", "mode",
			":", "::", ",", ";", "(", ")", "->", "<", ">", "=", "?", "*", "+", "+=", "|", "$", ".", "..", "@", "#", "~", "}",
			"'a'", "\uFEFF", "=>"
		};
		for (String tokStr : allTokenKinds) {
			QuietAntlrLexer ml = new QuietAntlrLexer(new ANTLRStringStream(tokStr)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (state.backtracking == 1) { state.failed = true; return; }
					super.match(c);
				}
				@Override public void match(String s) throws MismatchedTokenException {
					if (state.backtracking == 1) { state.failed = true; return; }
					super.match(s);
				}
				@Override public void matchAny() {
					if (state.backtracking == 1) { state.failed = true; return; }
					super.matchAny();
				}
			};
			ml.setBacktracking(1);
			ml.mTokens();
			assertTrue("Expected state.failed for mTokens(" + tokStr + ")", ml.isFailed());
		}
		// mTokens switch arms that use set-match/consume (ID, INT, WS): flip pos 0 after DFA34 selects arm so arm fails at bt==1!
		QuietAntlrLexer idArmFail = new QuietAntlrLexer(new FlipCharStream("a", 0, 'a', '!'));
		idArmFail.setBacktracking(1); idArmFail.mTokens(); assertTrue(idArmFail.isFailed());
		QuietAntlrLexer intArmFail = new QuietAntlrLexer(new FlipCharStream("1", 0, '1', '!'));
		intArmFail.setBacktracking(1); intArmFail.mTokens(); assertTrue(intArmFail.isFailed());
		QuietAntlrLexer wsArmFail = new QuietAntlrLexer(new FlipCharStream(" ", 0, ' ', '!'));
		wsArmFail.setBacktracking(1); wsArmFail.mTokens(); assertTrue(wsArmFail.isFailed());

		// ERRCHAR arm of mTokens (e.g. '!')
		QuietAntlrLexer errTok = new QuietAntlrLexer(new ANTLRStringStream("!")) {
			@Override public void matchAny() {
				if (state.backtracking == 1) { state.failed = true; return; }
				super.matchAny();
			}
		};
		errTok.setBacktracking(1);
		errTok.mTokens();
		assertTrue(errTok.isFailed());
	}

	@Test
	public void testNameCharAndIdFullUnicodeRangesAndMismatches() throws Exception {
		// All 16 valid Unicode NameChar ranges (low & high endpoints) + all 17 inter-range gaps!
		char[] validChars = {
			'0', '9', 'A', 'Z', '_', 'a', 'z', '\u00B7',
			'\u00C0', '\u00D6', '\u00D8', '\u00F6', '\u00F8', '\u037D', '\u037F', '\u1FFF',
			'\u200C', '\u200D', '\u203F', '\u2040', '\u2070', '\u218F', '\u2C00', '\u2FEF',
			'\u3001', '\uD7FF', '\uF900', '\uFDCF', '\uFDF0', '\uFEFE', '\uFF00', '\uFFFD'
		};
		char[] gapChars = {
			'/', ':', '[', '`', '{', '\u00B6', '\u00B8', '\u00D7', '\u00F7', '\u037E',
			'\u2000', '\u200E', '\u2041', '\u2190', '\u2FF0', '\uD800', '\uFDD0', '\uFEFF', '\uFFFE'
		};

		// 1. mNameChar directly across every valid range and every gap (closes all 34B in mNameChar!)
		for (char c : validChars) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(c)));
			lex.mNameChar();
			assertEquals(1, lex.getCharIndex());
		}
		for (char g : gapChars) {
			QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(String.valueOf(g)));
			try {
				lex.mNameChar();
				fail("expected MismatchedSetException on mNameChar for gap U+" + Integer.toHexString(g));
			}
			catch (MismatchedSetException expected) {
				assertNotNull(expected);
			}
			QuietAntlrLexer lexBt = failRule(String.valueOf(g));
			lexBt.mNameChar();
			assertTrue(lexBt.isFailed());
		}

		// 2. mID continuation loop across every valid range + scripted gap mismatch (L1824, L1829-1832) + bt==1 (L1842)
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

		for (char g : gapChars) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("Aa", 1, 'a', g));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mID(); fail("expected MismatchedSetException in mID for gap U+" + Integer.toHexString(g)); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mID();
					assertTrue(s.isFailed());
				}
			}
		}
	}

	@Test
	public void testCommentArgOrCharsetLexerCharSetArgActionAndActionsDeep() throws Exception {
		// 1. mCOMMENT:
		//    a) Line comment loop MSE (L267, L272-275) across '\n', '\r', EOF at bt==0 & bt==1
		//       (passReads=2: read 0 is DFA2 checking '// $ANTLR', read 1 is LA1_0 entering loop body, reads 2+ fail body check!)
		for (int mismatch : new int[]{ '\n', '\r', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("//a", 2, 2, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mCOMMENT(); fail("expected MismatchedSetException in mCOMMENT line"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mCOMMENT();
					assertTrue(s.isFailed());
				}
			}
		}
		//    b) Line comment valid range boundaries [0..'\t'], ['\u000B'..'\f'], ['\u000E'..FFFF] + bt==1 (L422)
		QuietAntlrLexer lcValid = failRule("//\u0000\t\u000B\f\u000E\uFFFF\n");
		lcValid.mCOMMENT();
		assertFalse(lcValid.isFailed());

		//    c) Block comment with internal '*' NOT followed by '/' + L357 (LA4_0=='*' && LA4_1=='/', then L356 LA(2) flips to 'a' -> alt4=1!)
		QuietAntlrLexer blkStar = new QuietAntlrLexer(new ANTLRStringStream("/*a*b*/"));
		blkStar.mCOMMENT();
		assertEquals(7, blkStar.getCharIndex());

		QuietAntlrLexer blkStarFlip = new QuietAntlrLexer(new ANTLRStringStream("/**a*/") {
			private int la2At2;
			@Override public int LA(int i) {
				if (i == 2 && index() == 2) {
					return la2At2++ == 0 ? '/' : 'a'; // LA4_1 sees '/' (enters L355), L356 sees 'a' (sets alt4=1 at L357!)
				}
				return super.LA(i);
			}
		});
		blkStarFlip.mCOMMENT();
		assertEquals(6, blkStarFlip.getCharIndex());

		//    d) Doc comment predicate fail at L327-329: "/**/" where LA(2) returns 'a' on decision (LA3_1 + pred) then '/' on L327 body!
		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer docFail = new QuietAntlrLexer(new ANTLRStringStream("/**/") {
				private int la2At2;
				@Override public int LA(int i) {
					if (i == 2 && index() == 2) {
						return la2At2++ < 2 ? 'a' : '/';
					}
					return super.LA(i);
				}
			});
			docFail.setBacktracking(bt);
			if (bt == 0) {
				try { docFail.mCOMMENT(); fail("expected FailedPredicateException on doc comment"); }
				catch (FailedPredicateException expected) { assertEquals("COMMENT", expected.ruleName); }
			}
			else {
				docFail.mCOMMENT();
				assertTrue(docFail.isFailed());
			}
		}
		//    e) Block comment body predicate fail at L374-376: "/*a*/" where decision sees 'a' and body L374 sees '*'+'/'!
		for (int bt = 0; bt <= 1; bt++) {
			QuietAntlrLexer bodyFail = new QuietAntlrLexer(new ANTLRStringStream("/*a*/") {
				private int la1At2;
				private int la2At2;
				@Override public int LA(int i) {
					if (index() == 2) {
						if (i == 1) return la1At2++ == 0 ? 'a' : '*';
						if (i == 2) return la2At2++ == 0 ? 'b' : '/';
					}
					return super.LA(i);
				}
			});
			bodyFail.setBacktracking(bt);
			if (bt == 0) {
				try { bodyFail.mCOMMENT(); fail("expected FailedPredicateException on block comment body"); }
				catch (FailedPredicateException expected) { assertEquals("COMMENT", expected.ruleName); }
			}
			else {
				bodyFail.mCOMMENT();
				assertTrue(bodyFail.isFailed());
			}
		}
		//    f) Doc comment, unterminated block comment, and failing match('/') / match(" $ANTLR") / match('*') / matchAny() / match("*/") at bt==1
		QuietAntlrLexer docBt1 = failRule("/** doc */");
		docBt1.mCOMMENT();
		assertFalse(docBt1.isFailed());

		QuietAntlrLexer untermBt1 = failRule("/* unterm");
		untermBt1.mCOMMENT();
		assertFalse(untermBt1.isFailed());

		// Fail match('/') (L237), match('*') (L295), match('*') doc (L331), matchAny() (L378), match("*/") (L402), match(" $ANTLR") (L245), mSRC (L247)
		QuietAntlrLexer cFail1 = new QuietAntlrLexer(new FlipCharStream("//a", 1, '/', 'x'));
		cFail1.setBacktracking(1); cFail1.mCOMMENT(); assertTrue(cFail1.isFailed());

		QuietAntlrLexer cFail2 = new QuietAntlrLexer(new FlipCharStream("/*a*/", 1, '*', 'x'));
		cFail2.setBacktracking(1); cFail2.mCOMMENT(); assertTrue(cFail2.isFailed());

		QuietAntlrLexer cFailDocMatch = new QuietAntlrLexer(new FlipCharStream("/**a*/", 2, '*', 'x'));
		cFailDocMatch.setBacktracking(1); cFailDocMatch.mCOMMENT(); assertTrue(cFailDocMatch.isFailed());

		QuietAntlrLexer cFailAny = new QuietAntlrLexer(new ANTLRStringStream("/*a*/")) {
			@Override public void matchAny() { super.matchAny(); state.failed = true; }
		};
		cFailAny.setBacktracking(1); cFailAny.mCOMMENT(); assertTrue(cFailAny.isFailed());

		QuietAntlrLexer cFailClose = new QuietAntlrLexer(new ANTLRStringStream("/**/")) {
			@Override public void match(String s) throws MismatchedTokenException {
				if ("*/".equals(s) && state.backtracking == 1) { state.failed = true; return; }
				super.match(s);
			}
		};
		cFailClose.setBacktracking(1); cFailClose.mCOMMENT(); assertTrue(cFailClose.isFailed());

		QuietAntlrLexer cFailAntlr = new QuietAntlrLexer(new ANTLRStringStream("// $ANTLRsrc \"f\" 1\n")) {
			@Override public void match(String s) throws MismatchedTokenException {
				if (" $ANTLR".equals(s) && state.backtracking == 1) { state.failed = true; return; }
				super.match(s);
			}
		};
		cFailAntlr.setBacktracking(1); cFailAntlr.mCOMMENT(); assertTrue(cFailAntlr.isFailed());

		QuietAntlrLexer cFailSrc = new QuietAntlrLexer(new ANTLRStringStream("// $ANTLRsrc \"f\" 1\n")) {
			@Override public void match(String s) throws MismatchedTokenException {
				if ("src".equals(s) && state.backtracking == 1) { state.failed = true; return; }
				super.match(s);
			}
		};
		cFailSrc.setBacktracking(1); cFailSrc.mCOMMENT(); assertTrue(cFailSrc.isFailed());

		// 2. mARG_OR_CHARSET (L457-503): flip inLexerRule() to hit NoViableAltException (L467-475),
		//    both FailedPredicateExceptions (L486-487, L498-499), and bt==1 branches (L489, L491, L503)!
		for (int bt = 0; bt <= 1; bt++) {
			// a) L457 true (1st call true), L460 false (2nd call false), L462 !inLexerRule() false (3rd call true) -> L467-475 NVAE!
			QuietAntlrLexer nvae = new QuietAntlrLexer(new ANTLRStringStream("[a]"));
			nvae.lexerRuleSequence = new boolean[]{ true, false, true };
			nvae.setBacktracking(bt);
			if (bt == 0) {
				try { nvae.mARG_OR_CHARSET(); fail("expected NoViableAltException in mARG_OR_CHARSET"); }
				catch (NoViableAltException expected) { assertNotNull(expected); }
			}
			else {
				nvae.mARG_OR_CHARSET();
				assertTrue(nvae.isFailed());
			}

			// b) alt7=1 selected (L457 true, L460 true), body L485 inLexerRule() false -> L486-487 FailedPredicateException!
			QuietAntlrLexer fpLex = new QuietAntlrLexer(new ANTLRStringStream("[a]"));
			fpLex.lexerRuleSequence = new boolean[]{ true, true, false };
			fpLex.setBacktracking(bt);
			if (bt == 0) {
				try { fpLex.mARG_OR_CHARSET(); fail("expected FailedPredicateException(inLexerRule())"); }
				catch (FailedPredicateException expected) { assertEquals("ARG_OR_CHARSET", expected.ruleName); }
			}
			else {
				fpLex.mARG_OR_CHARSET();
				assertTrue(fpLex.isFailed());
			}

			// c) alt7=2 selected (L457 false->!false=true, L460 false, L462 !false=true), body L497 !inLexerRule() false -> L498-499 FPE!
			QuietAntlrLexer fpArg = new QuietAntlrLexer(new ANTLRStringStream("[a]"));
			fpArg.lexerRuleSequence = new boolean[]{ false, false, false, false, true };
			fpArg.setBacktracking(bt);
			if (bt == 0) {
				try { fpArg.mARG_OR_CHARSET(); fail("expected FailedPredicateException(!inLexerRule())"); }
				catch (FailedPredicateException expected) { assertEquals("ARG_OR_CHARSET", expected.ruleName); }
			}
			else {
				fpArg.mARG_OR_CHARSET();
				assertTrue(fpArg.isFailed());
			}
		}
		// Valid mARG_OR_CHARSET at bt==1 for both alt7=1 (LEXER_CHAR_SET) and alt7=2 (ARG_ACTION) + failing mLEXER_CHAR_SET
		QuietAntlrLexer aoc1 = failRule("[a]"); aoc1.lexerRuleSequence = new boolean[]{ true };
		aoc1.mARG_OR_CHARSET(); assertFalse(aoc1.isFailed());
		QuietAntlrLexer aoc1Fail = failRule("["); aoc1Fail.lexerRuleSequence = new boolean[]{ true };
		aoc1Fail.mARG_OR_CHARSET(); assertTrue(aoc1Fail.isFailed());
		QuietAntlrLexer aoc2 = failRule("[a]"); aoc2.lexerRuleSequence = new boolean[]{ false };
		aoc2.mARG_OR_CHARSET(); assertFalse(aoc2.isFailed());

		// 3. mLEXER_CHAR_SET (L538-570): escaped newline MSE at bt==0 (L553-555), fail match('\\') (L546), body MSE (L567-570)
		for (int escBad : new int[]{ '\n', '\r', CharStream.EOF }) {
			String badLcs = escBad == CharStream.EOF ? "[\\" : "[\\" + ((char) escBad) + "]";
			QuietAntlrLexer lcsEsc = new QuietAntlrLexer(new ANTLRStringStream(badLcs));
			try {
				lcsEsc.mLEXER_CHAR_SET();
				fail("expected MismatchedSetException on escaped char in LEXER_CHAR_SET");
			}
			catch (MismatchedSetException expected) {
				assertNotNull(expected);
			}
		}
		QuietAntlrLexer lcsSlashFail = new QuietAntlrLexer(new FlipCharStream("[\\a]", 1, '\\', 'x'));
		lcsSlashFail.setBacktracking(1);
		lcsSlashFail.mLEXER_CHAR_SET();
		assertTrue(lcsSlashFail.isFailed());
		for (int mismatch : new int[]{ '\n', '\r', '\\', ']', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("[a]", 1, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mLEXER_CHAR_SET(); fail("expected MismatchedSetException in mLEXER_CHAR_SET"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mLEXER_CHAR_SET();
					assertTrue(s.isFailed());
				}
			}
		}

		// 4. mARG_ACTION (L607-662): synpred2 FALSE on '"' (L611 alt9=4!), synpred3 FALSE on '\'' (L621 alt9=4!), nested/string/char fail at bt==1, body MSE (L659-662)
		QuietAntlrLexer aaUnclosedStr = new QuietAntlrLexer(new ANTLRStringStream("[\"a]")) {
			@Override public void match(int c) throws MismatchedTokenException {
				if (c == '"' && state.backtracking > 0) { state.failed = true; return; }
				super.match(c);
			}
		};
		aaUnclosedStr.mARG_ACTION();
		assertEquals(4, aaUnclosedStr.getCharIndex());

		QuietAntlrLexer aaUnclosedChr = new QuietAntlrLexer(new ANTLRStringStream("['a]")) {
			@Override public void match(int c) throws MismatchedTokenException {
				if (c == '\'' && state.backtracking > 0) { state.failed = true; return; }
				super.match(c);
			}
		};
		aaUnclosedChr.mARG_ACTION();
		assertEquals(4, aaUnclosedChr.getCharIndex());

		QuietAntlrLexer aaFailNested = failRule("[[unclosed");
		aaFailNested.mARG_ACTION();
		assertTrue(aaFailNested.isFailed());

		// Fail mACTION_STRING_LITERAL (L640) & mACTION_CHAR_LITERAL (L647) at bt==1 after synpred succeeds at bt==2
		for (String litArg : new String[]{ "[\"s\"]", "['c']" }) {
			QuietAntlrLexer aaLitFail = new QuietAntlrLexer(new ANTLRStringStream(litArg)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if ((c == '"' || c == '\'') && state.backtracking == 1) { state.failed = true; return; }
					super.match(c);
				}
			};
			aaLitFail.setBacktracking(1);
			aaLitFail.mARG_ACTION();
			assertTrue(aaLitFail.isFailed());
		}

		for (int mismatch : new int[]{ '[', ']', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("[a]", 1, 'a', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mARG_ACTION(); fail("expected MismatchedSetException in mARG_ACTION"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mARG_ACTION();
					assertTrue(s.isFailed());
				}
			}
		}

		// 5. mACTION (L735-738) & mNESTED_ACTION (L844-897): body MSE across gap chars + bt==1 subrule failure & closing '}'
		int[] actionGaps = { '"', '\'', '/', '\\', '{', '}', CharStream.EOF };
		for (int mismatch : actionGaps) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietAntlrLexer a = new QuietAntlrLexer(new FlipCharStream("{a}", 1, 'a', mismatch));
				a.setBacktracking(bt);
				if (bt == 0) {
					try { a.mACTION(); fail("expected MismatchedSetException in mACTION"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					a.mACTION();
					assertTrue(a.isFailed());
				}
				QuietAntlrLexer na = new QuietAntlrLexer(new FlipCharStream("{a}", 1, 'a', mismatch));
				na.setBacktracking(bt);
				if (bt == 0) {
					try { na.mNESTED_ACTION(); fail("expected MismatchedSetException in mNESTED_ACTION"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					na.mNESTED_ACTION();
					assertTrue(na.isFailed());
				}
			}
		}
		// mNESTED_ACTION & mACTION bt==1 subrule fail on nested {}, comment, char lit, string lit, action esc, closing '}' and EOF
		for (String actCase : new String[]{ "{{unterm", "{/*unterm", "{'a", "{\"a", "{\\", "{a", "{a}" }) {
			QuietAntlrLexer naFail = new QuietAntlrLexer(new ANTLRStringStream(actCase)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if ((c == '\\' || c == '}') && state.backtracking == 1 && getCharIndex() > 0) { state.failed = true; return; }
					super.match(c);
				}
			};
			naFail.setBacktracking(1);
			naFail.mNESTED_ACTION();
			assertTrue(naFail.getCharIndex() >= 1);
		}
		QuietAntlrLexer naCloseFail = new QuietAntlrLexer(new FlipCharStream("{a}", 2, 2, '}', 'x'));
		naCloseFail.setBacktracking(1);
		naCloseFail.mNESTED_ACTION();
		assertTrue(naCloseFail.isFailed());
		QuietAntlrLexer naUntermBt1 = failRule("{a");
		naUntermBt1.mNESTED_ACTION();
		assertFalse(naUntermBt1.isFailed());
		QuietAntlrLexer aUntermBt1 = failRule("{a");
		aUntermBt1.mACTION();
		assertFalse(aUntermBt1.isFailed());
		// mACTION subrule failures at bt==1 (nested, comment, char, string, esc, closing '}')
		for (String actCase : new String[]{ "{{", "{/*", "{'", "{\"", "{\\" }) {
			QuietAntlrLexer af = new QuietAntlrLexer(new ANTLRStringStream(actCase)) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (state.backtracking == 1 && getCharIndex() > 0) { state.failed = true; return; }
					super.match(c);
				}
			};
			af.setBacktracking(1);
			af.mACTION();
			assertTrue(af.isFailed());
		}
		QuietAntlrLexer aCloseFail = new QuietAntlrLexer(new FlipCharStream("{a}", 2, 2, '}', 'x'));
		aCloseFail.setBacktracking(1);
		aCloseFail.mACTION();
		assertTrue(aCloseFail.isFailed());

		// mACTION gated-sempred trailing WS loop10 MSE (L730, L735-738) + valid '{a} =>' at bt==1 (L748, L750):
		// At pos 3 of "{a}? =>": LA11_0 sees ' ' (read 0), synpred4 reads ' ' twice (LA35_0 + body -> reads 1, 2),
		// LA10_0 sees ' ' (read 3), then loop10 body sees mismatch (reads 4+)!
		QuietAntlrLexer gatedOk = failRule("{a}?\t\n\f\r =>");
		gatedOk.mACTION();
		assertFalse(gatedOk.isFailed());

		QuietAntlrLexer gatedArrowFail = new QuietAntlrLexer(new ANTLRStringStream("{a}? =>")) {
			@Override public void match(String s) throws MismatchedTokenException {
				if ("=>".equals(s) && state.backtracking == 1) { state.failed = true; return; }
				super.match(s);
			}
		};
		gatedArrowFail.setBacktracking(1);
		gatedArrowFail.mACTION();
		assertTrue(gatedArrowFail.isFailed());

		for (int mismatch : new int[]{ '\u0000', '\u000B', '\u000E', 'x' }) {
			for (int bt = 0; bt <= 1; bt++) {
				// At pos 4 of "{a}?\t=>": LA11_0(1) + synpred4(LA35_0(1)+L3351(2)) + LA10_0(1) = 5 reads before body L730!
				QuietAntlrLexer s = new QuietAntlrLexer(new FlipCharStream("{a}?\t=>", 4, 5, '\t', mismatch));
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mACTION(); fail("expected MismatchedSetException in mACTION loop10"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mACTION();
					assertTrue(s.isFailed());
				}
			}
		}
	}
}
