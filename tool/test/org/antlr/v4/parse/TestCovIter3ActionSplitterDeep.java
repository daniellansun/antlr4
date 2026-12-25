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
import org.antlr.runtime.NoViableAltException;
import org.antlr.runtime.Token;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 deep coverage tests for ANTLR 3 generated {@link ActionSplitter},
 * exercising all character-range boundary branches, backtracking/failed guards,
 * {@code MismatchedSetException}, {@code FailedPredicateException}, and
 * {@code NoViableAltException} paths with zero stdout/stderr noise.
 */
public class TestCovIter3ActionSplitterDeep {

	private static final class RecordingListener extends BlankActionSplitterListener {
		final List<String> events = new ArrayList<String>();

		@Override public void qualifiedAttr(String expr, Token x, Token y) { events.add("Q:" + expr); }
		@Override public void setAttr(String expr, Token x, Token rhs) { events.add("SA:" + expr); }
		@Override public void attr(String expr, Token x) { events.add("A:" + expr); }
		@Override public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) { events.add("SNL:" + expr); }
		@Override public void nonLocalAttr(String expr, Token x, Token y) { events.add("NL:" + expr); }
		@Override public void text(String text) { events.add("T:" + text); }
	}

	/**
	 * Quiet {@link ActionSplitter} subclass capturing error messages instead of
	 * writing to {@code System.err}.
	 */
	private static class QuietActionSplitter extends ActionSplitter {
		final List<String> errors = new ArrayList<String>();

		QuietActionSplitter(CharStream input, ActionSplitterListener delegate) {
			super(input, delegate);
			state.tokenStartCharIndex = 0;
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}

		void setBacktracking(int level) {
			state.backtracking = level;
		}

		boolean isFailed() {
			return state.failed;
		}
	}

	/**
	 * Deterministic {@link ANTLRStringStream} supporting either a one-position
	 * lookahead flip (first {@code LA(1)} at {@code flipPos} returns
	 * {@code firstLa1}, subsequent {@code LA(1)} reads at {@code flipPos} return
	 * {@code thenLa1}) or a scripted {@code LA(2)} sequence.
	 */
	private static final class ScriptedCharStream extends ANTLRStringStream {
		private final int flipPos;
		private final int firstLa1;
		private final int thenLa1;
		private int flipReads;
		private final int[] la2Overrides;
		private int la2Calls;
		private final boolean repeatLastLa2;

		ScriptedCharStream(String input, int flipPos, int firstLa1, int thenLa1) {
			super(input);
			this.flipPos = flipPos;
			this.firstLa1 = firstLa1;
			this.thenLa1 = thenLa1;
			this.la2Overrides = null;
			this.repeatLastLa2 = false;
		}

		ScriptedCharStream(String input, int[] la2Overrides, boolean repeatLastLa2) {
			super(input);
			this.flipPos = -1;
			this.firstLa1 = 0;
			this.thenLa1 = 0;
			this.la2Overrides = la2Overrides;
			this.repeatLastLa2 = repeatLastLa2;
		}

		@Override
		public int LA(int i) {
			if (i == 1 && flipPos >= 0 && index() == flipPos) {
				return flipReads++ == 0 ? firstLa1 : thenLa1;
			}
			if (i == 2 && la2Overrides != null && la2Overrides.length > 0) {
				int idx = la2Calls < la2Overrides.length ? la2Calls++ : (repeatLastLa2 ? la2Overrides.length - 1 : -1);
				if (idx >= 0 && la2Overrides[idx] != Integer.MIN_VALUE) {
					return la2Overrides[idx];
				}
			}
			return super.LA(i);
		}
	}

	private static QuietActionSplitter splitter(String text, RecordingListener out) {
		return new QuietActionSplitter(new ANTLRStringStream(text), out);
	}

	@Test
	public void testActionSplitterRangeBoundariesAndValidTokens() throws Exception {
		RecordingListener out = new RecordingListener();

		// 1. mCOMMENT boundaries: LA1_1 in [0..'.'] (e.g. '*') and ['0'..FFFF] (e.g. 'a'), LA1_0 in [0..')'] ('!') and ['+'..FFFF] ('a')
		QuietActionSplitter s1 = splitter("/*!a**a*\u0000*/", out);
		s1.mCOMMENT();
		assertEquals(11, s1.getCharIndex());

		// 2. mLINE_COMMENT boundaries: chars in [0..'\t'], ['\u000B'..'\f'], ['\u000E'..FFFF], plus '\r\n', '\n', and unterminated EOF
		QuietActionSplitter s2 = splitter("//\u0000\t\u000B\f\u000E\uFFFF\r\n", out);
		s2.mLINE_COMMENT();
		assertEquals(10, s2.getCharIndex());
		QuietActionSplitter s2b = splitter("//abc\n", out);
		s2b.mLINE_COMMENT();
		assertEquals(6, s2b.getCharIndex());
		QuietActionSplitter s2c = splitter("//eof", out);
		try {
			s2c.mLINE_COMMENT();
			fail("expected MismatchedTokenException on unterminated LINE_COMMENT");
		}
		catch (org.antlr.runtime.MismatchedTokenException expected) {
			assertEquals('\n', expected.expecting);
		}

		// 3. mSET_NONLOCAL_ATTR & mSET_ATTR whitespace lookahead branches ('\t', '\n', '\r', ' ', none)
		String[] wsVariants = { "", "\t", "\n", "\r", " " };
		for (String ws : wsVariants) {
			RecordingListener l = new RecordingListener();
			QuietActionSplitter snl = splitter("$x::y" + ws + "=1;", l);
			snl.setBacktracking(1);
			snl.mSET_NONLOCAL_ATTR();
			assertFalse(snl.isFailed());
			assertEquals(1, l.events.size());
			assertTrue(l.events.get(0).startsWith("SNL:"));

			RecordingListener l2 = new RecordingListener();
			QuietActionSplitter sa = splitter("$x" + ws + "=1;", l2);
			sa.setBacktracking(1);
			sa.mSET_ATTR();
			assertFalse(sa.isFailed());
			assertEquals(1, l2.events.size());
			assertTrue(l2.events.get(0).startsWith("SA:"));
		}

		// 4. mTEXT boundaries: [0..'#'], ['%'..'['], [']'..FFFF], '\\$', '\\' + [0..'#'] / ['%'..FFFF], '$' + non-IDStart
		RecordingListener tOut = new RecordingListener();
		QuietActionSplitter st = splitter("\u0000#%[]\uFFFF\\$\\!\\a$1", tOut);
		st.setBacktracking(1);
		st.mTEXT();
		assertFalse(st.isFailed());
		assertEquals(1, tOut.events.size());
		assertTrue(tOut.events.get(0).contains("\\!\\a$"));

		// mTEXT at bt==0 (covers state.backtracking==1 FALSE at L573!)
		RecordingListener tOut0 = new RecordingListener();
		QuietActionSplitter st0 = splitter("\\a", tOut0);
		st0.mTEXT();
		assertEquals(2, st0.getCharIndex());
		assertTrue(tOut0.events.isEmpty());

		// 5. mID boundaries: start in ['A'..'Z'], '_', ['a'..'z']; continuation in ['0'..'9'], ['A'..'Z'], '_', ['a'..'z'], plus gap exits
		String[] ids = { "A09AZ_az!", "_0:", "z9[", "a`", "b{" };
		for (String id : ids) {
			QuietActionSplitter sid = splitter(id, out);
			sid.mID();
			assertTrue(sid.getCharIndex() >= 1);
		}
		// mID start mismatch across gaps ('@' < 'A', '[' between 'Z' and '_', '`' between '_' and 'a', '{' > 'z')
		for (String badId : new String[]{ "@", "[", "`", "{" }) {
			QuietActionSplitter bad = splitter(badId, out);
			try {
				bad.mID();
				fail("expected MismatchedSetException on mID(" + badId + ")");
			}
			catch (MismatchedSetException expected) {
				assertNotNull(expected);
			}
		}

		// 6. mATTR_VALUE_EXPR boundaries: first char in [0..'<'] and ['>'..FFFF]; loop in [0..':'] and ['<'..FFFF], exit on ';'
		QuietActionSplitter ave1 = splitter("\u0000:<>\uFFFF;", out);
		ave1.mATTR_VALUE_EXPR();
		assertEquals(5, ave1.getCharIndex());
		QuietActionSplitter ave2 = splitter("=a;", out);
		try {
			ave2.mATTR_VALUE_EXPR();
			fail("expected MismatchedSetException on leading '=' in ATTR_VALUE_EXPR");
		}
		catch (MismatchedSetException expected) {
			assertNotNull(expected);
		}

		// 7. mWS boundaries: '\t', '\n', '\r', ' ', plus exit on gap '\u000B'
		QuietActionSplitter sws = splitter("\t\n\r \u000B", out);
		sws.mWS();
		assertEquals(4, sws.getCharIndex());

		// 8. mTokens LA10_0 range branches: [0..'#'], ['%'..'.'], ['0'..FFFF] (plus '/' and '$')
		String[] tokenInputs = { "\u0000", "#", "%", ".", "0", "\uFFFF", "//c\n", "/*c*/", "$a", "$a.b", "$a=1;", "$a::b", "$a::b=1;", "$1" };
		for (String inp : tokenInputs) {
			RecordingListener l = new RecordingListener();
			QuietActionSplitter sm = splitter(inp, l);
			List<Token> toks = sm.getActionTokens();
			assertFalse("Expected tokens for input: " + inp, toks.isEmpty());
		}
	}

	@Test
	public void testActionSplitterBacktrackingFailedAndScriptedErrorGuards() throws Exception {
		RecordingListener out = new RecordingListener();

		// 1. mTEXT FailedPredicateException: decision LA(2) sees '1' (enters alt 4), body L579 LA(2) sees 'a' (predicate fails!)
		QuietActionSplitter fp0 = new QuietActionSplitter(
			new ScriptedCharStream("$1", new int[]{ '1', 'a' }, false), out);
		try {
			fp0.mTEXT();
			fail("expected FailedPredicateException at bt==0");
		}
		catch (FailedPredicateException expected) {
			assertEquals("TEXT", expected.ruleName);
		}
		QuietActionSplitter fp1 = new QuietActionSplitter(
			new ScriptedCharStream("$1", new int[]{ '1', 'a' }, false), out);
		fp1.setBacktracking(1);
		fp1.mTEXT();
		assertTrue(fp1.isFailed());

		// 2. mTokens EOF -> NoViableAltException at L830-833 (bt==0 throws, bt==1 sets state.failed)
		QuietActionSplitter eof0 = splitter("", out);
		try {
			eof0.mTokens();
			fail("expected NoViableAltException at EOF");
		}
		catch (NoViableAltException expected) {
			assertNotNull(expected);
		}
		QuietActionSplitter eof1 = splitter("", out);
		eof1.setBacktracking(1);
		eof1.mTokens();
		assertTrue(eof1.isFailed());

		// 3. Failed-propagation guards on every rule at bt==1 (L154, L228, L259, L288, L330, L372, L417, L436, L553, L561, L583, L840..882)
		//    a) Failing match('\r') in mLINE_COMMENT: at pos 2, LA2_0 sees '\r' (exits loop) and LA3_0 sees '\r' (enters '\r' alt), then match('\r') sees 'x'!
		QuietActionSplitter lcFail = new QuietActionSplitter(new ANTLRStringStream("//\r\n") {
			private int atPos2;
			@Override public int LA(int i) {
				if (i == 1 && index() == 2) {
					return atPos2++ < 2 ? '\r' : 'x';
				}
				return super.LA(i);
			}
		}, out);
		lcFail.setBacktracking(1);
		lcFail.mLINE_COMMENT();
		assertTrue(lcFail.isFailed());

		//    b) Failing match('$') in mSET_NONLOCAL_ATTR (L259), mNONLOCAL_ATTR (L330), mQUALIFIED_ATTR (L372), mSET_ATTR (L417)
		QuietActionSplitter snlFail = splitter("x", out);
		snlFail.setBacktracking(1);
		snlFail.mSET_NONLOCAL_ATTR();
		assertTrue(snlFail.isFailed());

		QuietActionSplitter nlFail = splitter("x", out);
		nlFail.setBacktracking(1);
		nlFail.mNONLOCAL_ATTR();
		assertTrue(nlFail.isFailed());

		QuietActionSplitter qaFail = splitter("x", out);
		qaFail.setBacktracking(1);
		qaFail.mQUALIFIED_ATTR();
		assertTrue(qaFail.isFailed());

		QuietActionSplitter saFail = splitter("x", out);
		saFail.setBacktracking(1);
		saFail.mSET_ATTR();
		assertTrue(saFail.isFailed());

		//    c) Failing mWS() inside mSET_NONLOCAL_ATTR (L288) and mSET_ATTR (L436):
		//       At pos 5 of "$x::y =" (or pos 2 of "$x ="), mID's exit sees ' ' (read 0 -> exits mID), LA4_0/LA5_0 sees ' ' (read 1 -> enters mWS),
		//       and mWS() sees '!' (read 2 -> fails!).
		QuietActionSplitter snlWsFail = new QuietActionSplitter(new ANTLRStringStream("$x::y =1;") {
			private int at5;
			@Override public int LA(int i) {
				if (i == 1 && index() == 5) {
					return at5++ < 2 ? ' ' : '!';
				}
				return super.LA(i);
			}
		}, out);
		snlWsFail.setBacktracking(1);
		snlWsFail.mSET_NONLOCAL_ATTR();
		assertTrue(snlWsFail.isFailed());

		QuietActionSplitter saWsFail = new QuietActionSplitter(new ANTLRStringStream("$x =1;") {
			private int at2;
			@Override public int LA(int i) {
				if (i == 1 && index() == 2) {
					return at2++ < 2 ? ' ' : '!';
				}
				return super.LA(i);
			}
		}, out);
		saWsFail.setBacktracking(1);
		saWsFail.mSET_ATTR();
		assertTrue(saWsFail.isFailed());

		//    d) Failing match("\\$"), match('\\'), match('$') in mTEXT at bt==1 (L553, L561, L583)
		QuietActionSplitter txtEscDollarFail = new QuietActionSplitter(
			new ScriptedCharStream("\\$x", 0, '\\', 'x'), out);
		txtEscDollarFail.setBacktracking(1);
		txtEscDollarFail.mTEXT();
		assertTrue(txtEscDollarFail.isFailed());

		QuietActionSplitter txtSlashFail = new QuietActionSplitter(
			new ScriptedCharStream("\\a", 0, '\\', 'x'), out);
		txtSlashFail.setBacktracking(1);
		txtSlashFail.mTEXT();
		assertTrue(txtSlashFail.isFailed());

		QuietActionSplitter txtDollarFail = new QuietActionSplitter(
			new ScriptedCharStream("$1", 0, '$', 'x'), out);
		txtDollarFail.setBacktracking(1);
		txtDollarFail.mTEXT();
		assertTrue(txtDollarFail.isFailed());

		//    e) Failing matchAny() in mCOMMENT at bt==1 (L154) via subclass setting state.failed = true on matchAny()
		QuietActionSplitter commentFail = new QuietActionSplitter(new ANTLRStringStream("/*a*/"), out) {
			@Override
			public void matchAny() {
				super.matchAny();
				state.failed = true;
			}
		};
		commentFail.setBacktracking(1);
		commentFail.mCOMMENT();
		assertTrue(commentFail.isFailed());

		// 4. Scripted MismatchedSetException guards at BOTH bt==0 (throws MSE) and bt==1 (sets state.failed):
		//    a) mLINE_COMMENT L200/L205-208 (mismatch with '\n', '\r', and EOF -1 to cover all L200 range gaps!)
		for (int mismatch : new int[]{ '\n', '\r', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("//a", 2, 'a', mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mLINE_COMMENT(); fail("expected MismatchedSetException in mLINE_COMMENT"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mLINE_COMMENT();
					assertTrue(s.isFailed());
				}
			}
		}

		//    b) mTEXT alt 1 L537/L542-545 (mismatch with '$', '\\', and EOF -1!)
		for (int mismatch : new int[]{ '$', '\\', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("a", 0, 'a', mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mTEXT(); fail("expected MismatchedSetException in mTEXT alt 1"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mTEXT();
					assertTrue(s.isFailed());
				}
			}
		}

		//    c) mTEXT alt 3 L563/L568-571 (after '\\' at pos 0 is consumed, pos 1 returns '$' or EOF -1!)
		for (int mismatch : new int[]{ '$', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("\\a", 1, mismatch, mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mTEXT(); fail("expected MismatchedSetException in mTEXT alt 3"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mTEXT();
					assertTrue(s.isFailed());
				}
			}
		}

		//    d) mID loop L638/L643-646: 'A' matched at pos 0, at pos 1 decision sees 'b', body sees gap chars ('!', ':', '[', '`', '{')!
		for (int mismatch : new int[]{ '!', ':', '[', '`', '{' }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("Ab", 1, 'b', mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mID(); fail("expected MismatchedSetException in mID"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mID();
					assertTrue(s.isFailed());
				}
			}
		}

		//    e) mATTR_VALUE_EXPR loop L694/L699-702: 'a' matched at pos 0, at pos 1 decision sees 'b', body sees ';' or EOF -1!
		for (int mismatch : new int[]{ ';', CharStream.EOF }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("ab;", 1, 'b', mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mATTR_VALUE_EXPR(); fail("expected MismatchedSetException in mATTR_VALUE_EXPR"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mATTR_VALUE_EXPR();
					assertTrue(s.isFailed());
				}
			}
		}

		//    f) mWS loop L741/L746-749: at pos 0 decision sees ' ', body sees '\u000B' or 'x'!
		for (int mismatch : new int[]{ '\u000B', 'x' }) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream(" x", 0, ' ', mismatch), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try { s.mWS(); fail("expected MismatchedSetException in mWS"); }
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					s.mWS();
					assertTrue(s.isFailed());
				}
			}
		}

		// 5. mTokens L807 false -> L812-820 NoViableAltException (LA(1)=='$', all synpreds fail, LA(2) is ID start 'a'!)
		for (int bt = 0; bt <= 1; bt++) {
			QuietActionSplitter s = new QuietActionSplitter(
				new ScriptedCharStream("$!", new int[]{ 'a' }, true), out);
			s.setBacktracking(bt);
			if (bt == 0) {
				try { s.mTokens(); fail("expected NoViableAltException in mTokens '$' branch"); }
				catch (NoViableAltException expected) { assertNotNull(expected); }
			}
			else {
				s.mTokens();
				assertTrue(s.isFailed());
			}
		}

		// 6. mTokens switch L840..L882 `if (state.failed) return;` TRUE for all 7 non-TEXT alts
		String[] alts = { "/*c*/", "//c\n", "$a::b=1;", "$a::b", "$a.b", "$a=1;", "$a" };
		for (int idx = 0; idx < alts.length; idx++) {
			QuietActionSplitter s = new QuietActionSplitter(new ANTLRStringStream(alts[idx]), out) {
				@Override public void match(int c) throws org.antlr.runtime.MismatchedTokenException {
					if (state.backtracking == 1) { state.failed = true; return; }
					super.match(c);
				}
				@Override public void match(String str) throws org.antlr.runtime.MismatchedTokenException {
					if (state.backtracking == 1) { state.failed = true; return; }
					super.match(str);
				}
			};
			s.setBacktracking(1);
			s.mTokens();
			assertTrue("Expected state.failed for alt " + idx, s.isFailed());
		}
	}
}
