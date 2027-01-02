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
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.parse.ScriptedTreeTestSupport.QuietActionSplitter;
import org.antlr.v4.parse.ScriptedTreeTestSupport.RecordingSplitterListener;
import org.antlr.v4.parse.ScriptedTreeTestSupport.ScriptedCharStream;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeNoArg;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link ActionSplitter}: expression chunking, listener
 * callbacks, character-range boundaries, memoization, backtracking failure guards,
 * scripted error recovery, and action-bearing codegen integration.
 */
public class TestLegacyActionSplitter {

	private interface SplitterCall {
		void run(QuietActionSplitter s) throws Exception;
	}

	private static QuietActionSplitter splitter(String text, ActionSplitterListener listener) {
		return new QuietActionSplitter(new ANTLRStringStream(text), listener);
	}

	private static void assertMseBothBt(String input, int flipPos, int firstLa1, int[] mismatches, SplitterCall call) throws Exception {
		RecordingSplitterListener out = new RecordingSplitterListener();
		for (int m : mismatches) {
			for (int bt = 0; bt <= 1; bt++) {
				QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream(input, flipPos, firstLa1, m), out);
				s.setBacktracking(bt);
				if (bt == 0) {
					try {
						call.run(s);
						fail("Expected MismatchedSetException");
					}
					catch (MismatchedSetException expected) { assertNotNull(expected); }
				}
				else {
					call.run(s);
					assertTrue(s.isFailed());
				}
			}
		}
	}

	@Test
	public void testExpressionChunkingAndListenerCallbacks() {
		String[] exprs = {
			"foo", "['foo'<" + ActionSplitter.TEXT + ">]",
			"$x", "['$x'<" + ActionSplitter.ATTR + ">]",
			"\\$x", "['\\$x'<" + ActionSplitter.TEXT + ">]",
			"$x.y", "['$x.y'<" + ActionSplitter.QUALIFIED_ATTR + ">]",
			"$ID.text", "['$ID.text'<" + ActionSplitter.QUALIFIED_ATTR + ">]",
			"$ID", "['$ID'<" + ActionSplitter.ATTR + ">]",
			"$ID.getText()", "['$ID'<" + ActionSplitter.ATTR + ">, '.getText()'<" + ActionSplitter.TEXT + ">]",
			"$ID.text = \"test\";", "['$ID.text'<" + ActionSplitter.QUALIFIED_ATTR + ">, ' = \"test\";'<" + ActionSplitter.TEXT + ">]",
			"$a.line == $b.line",
			"['$a.line'<" + ActionSplitter.QUALIFIED_ATTR + ">, ' == '<" + ActionSplitter.TEXT + ">, '$b.line'<"
				+ ActionSplitter.QUALIFIED_ATTR + ">]",
			"$r.tree", "['$r.tree'<" + ActionSplitter.QUALIFIED_ATTR + ">]",
			"foo $a::n bar", "['foo '<" + ActionSplitter.TEXT + ">, '$a::n'<" + ActionSplitter.NONLOCAL_ATTR + ">, ' bar'<" + ActionSplitter.TEXT + ">]",
			"$rule::x;", "['$rule::x'<" + ActionSplitter.NONLOCAL_ATTR + ">, ';'<" + ActionSplitter.TEXT + ">]",
			"$field::x = $field.st;", "['$field::x = $field.st;'<" + ActionSplitter.SET_NONLOCAL_ATTR + ">]",
			"$foo.get(\"ick\");", "['$foo'<" + ActionSplitter.ATTR + ">, '.get(\"ick\");'<" + ActionSplitter.TEXT + ">]",
		};
		for (int i = 0; i < exprs.length; i += 2) {
			List<String> chunks = new ArrayList<String>();
			QuietActionSplitter sp = splitter(exprs[i], new BlankActionSplitterListener());
			for (Token t = sp.nextToken(); t.getType() != Token.EOF; t = sp.nextToken()) {
				chunks.add("'" + t.getText() + "'<" + t.getType() + ">");
			}
			assertEquals("input: " + exprs[i], exprs[i + 1], chunks.toString());
		}

		RecordingSplitterListener rec = new RecordingSplitterListener();
		QuietActionSplitter full = splitter(
			"/*c*/ // line\n$s::x = 1;\n$s::y;\n$ctx.foo;\n$text = \"a\";\n$start;\nplain \\$ text", rec);
		assertFalse(full.getActionTokens().isEmpty());
		assertTrue(rec.events.contains("SNL:$s::x = 1;"));
		assertTrue(rec.events.contains("NL:$s::y"));
		assertTrue(rec.events.contains("Q:$ctx.foo"));
		assertTrue(rec.events.contains("SA:$text = \"a\";"));
		assertTrue(rec.events.contains("A:$start"));
	}

	@Test
	public void testRangeBoundariesDirectRulesAndMalformedActions() throws Exception {
		RecordingSplitterListener out = new RecordingSplitterListener();
		QuietActionSplitter s1 = splitter("/*!a**a*\u0000*/", out);
		s1.mCOMMENT();
		assertEquals(11, s1.getCharIndex());
		QuietActionSplitter s2 = splitter("//\u0000\t\u000B\f\u000E\uFFFF\r\n", out);
		s2.mLINE_COMMENT();
		assertEquals(10, s2.getCharIndex());
		QuietActionSplitter s2b = splitter("//abc\n", out);
		s2b.mLINE_COMMENT();
		assertEquals(6, s2b.getCharIndex());
		try {
			splitter("//eof", out).mLINE_COMMENT();
			fail("expected MTE");
		}
		catch (MismatchedTokenException expected) { assertEquals('\n', expected.expecting); }

		for (String ws : new String[] { "", "\t", "\n", "\r", " " }) {
			RecordingSplitterListener l1 = new RecordingSplitterListener();
			QuietActionSplitter snl = splitter("$x::y" + ws + "=1;", l1);
			snl.setBacktracking(1);
			snl.mSET_NONLOCAL_ATTR();
			assertFalse(snl.isFailed());
			assertTrue(l1.events.get(0).startsWith("SNL:"));

			RecordingSplitterListener l2 = new RecordingSplitterListener();
			QuietActionSplitter sa = splitter("$x" + ws + "=1;", l2);
			sa.setBacktracking(1);
			sa.mSET_ATTR();
			assertFalse(sa.isFailed());
			assertTrue(l2.events.get(0).startsWith("SA:"));
		}

		RecordingSplitterListener tOut = new RecordingSplitterListener();
		QuietActionSplitter st = splitter("\u0000#%[]\uFFFF\\$\\!\\a$1", tOut);
		st.setBacktracking(1);
		st.mTEXT();
		assertFalse(st.isFailed());
		assertTrue(tOut.events.get(0).contains("\\!\\a$"));

		RecordingSplitterListener tOut0 = new RecordingSplitterListener();
		QuietActionSplitter st0 = splitter("\\a", tOut0);
		st0.mTEXT();
		assertEquals(2, st0.getCharIndex());
		assertTrue(tOut0.events.isEmpty());

		for (String id : new String[] { "A09AZ_az!", "_0:", "z9[", "a`", "b{" }) {
			QuietActionSplitter sid = splitter(id, out);
			sid.mID();
			assertTrue(sid.getCharIndex() >= 1);
		}
		for (String badId : new String[] { "@", "[", "`", "{", "1" }) {
			try {
				splitter(badId, out).mID();
				fail("expected MSE");
			}
			catch (MismatchedSetException expected) { assertNotNull(expected); }
		}

		QuietActionSplitter ave = splitter("\u0000:<>\uFFFF;", out);
		ave.mATTR_VALUE_EXPR();
		assertEquals(5, ave.getCharIndex());
		try {
			splitter("=a;", out).mATTR_VALUE_EXPR();
			fail("expected MSE");
		}
		catch (MismatchedSetException expected) { assertNotNull(expected); }

		QuietActionSplitter sws = splitter("\t\n\r \u000B", out);
		sws.mWS();
		assertEquals(4, sws.getCharIndex());

		// Direct rule invocations (valid and malformed)
		String[][] directValid = {
			{ "/*c*/", "mCOMMENT" }, { "// line\n", "mLINE_COMMENT" }, { "// line\r\n", "mLINE_COMMENT" },
			{ "$s::x = 1;", "mSET_NONLOCAL_ATTR" }, { "$s::y", "mNONLOCAL_ATTR" }, { "$ctx.foo", "mQUALIFIED_ATTR" },
			{ "$text = \"a\";", "mSET_ATTR" }, { "$start", "mATTR" }, { "plain", "mTEXT" }, { "abc", "mID" }, { "  ", "mWS" }
		};
		for (String[] pair : directValid) {
			QuietActionSplitter sp = splitter(pair[0], out);
			invokeNoArg(sp, pair[1]);
			assertEquals(0, sp.getNumberOfSyntaxErrors());
		}
		String[][] directBad = {
			{ "1", "mID" }, { "x", "mWS" }, { "=", "mATTR_VALUE_EXPR" }, { "/", "mLINE_COMMENT" },
			{ "$x", "mTEXT" }, { "$_a", "mTEXT" }, { "x", "mCOMMENT" }, { "/* unterminated", "mCOMMENT" }, { "/* *", "mCOMMENT" },
			{ "//", "mLINE_COMMENT" }, { "/", "mCOMMENT" }, { "\\", "mTEXT" }, { "$", "mTEXT" }, { "$ctx.foo(", "mQUALIFIED_ATTR" }
		};
		for (String[] pair : directBad) {
			QuietActionSplitter sp = splitter(pair[0], out);
			try { invokeNoArg(sp, pair[1]); }
			catch (InvocationTargetException expected) { assertTrue(expected.getCause() instanceof RecognitionException); }
		}
		assertNotNull(new ActionSplitter());

		// Malformed & full-range token stream corpus
		String[] corpus = {
			"\u0000", "#", "%", ".", "0", "\uFFFF", "//c\n", "/*c*/", "$a", "$_a", "$a.b", "$a=1;", "$a::b", "$a::b=1;", "$1",
			"$x:: = ; $.; $ctx.; $\\q $$ $1", "$ctx.foo(1)", "$x =", "$x == 1", "$", "$$", "\\$x",
			"$x::", "$x::y =", "$x.", "/* unterminated", "// no newline", "\\", "\\$", "$1abc", "$ x", "text $ctx.foo(1) more"
		};
		for (String inp : corpus) {
			assertNotNull(splitter(inp, new BlankActionSplitterListener()).getActionTokens());
		}

		// Nested backtracking memoization table check
		@SuppressWarnings("unchecked")
		Map<Integer, Integer>[] memo = (Map<Integer, Integer>[]) new Map<?, ?>[32];
		QuietActionSplitter memoSp = splitter("abc", out);
		memoSp.getState().ruleMemo = memo;
		memoSp.setBacktracking(2);
		memoSp.mID();
		assertFalse(memoSp.isFailed());
		memoSp.alreadyParsedRule(memoSp.getCharStream(), 1);
		memoSp.memoize(memoSp.getCharStream(), 1, 0);
		memoSp.setBacktracking(1);
		assertFalse(memoSp.alreadyParsedRule(memoSp.getCharStream(), 1));
		memoSp.memoize(memoSp.getCharStream(), 1, 0);
	}

	@Test
	public void testBacktrackingFailedScriptedGuardsAndCodegenIntegration() throws Exception {
		RecordingSplitterListener out = new RecordingSplitterListener();

		// mTEXT FailedPredicateException at bt==0 and bt==1
		try {
			new QuietActionSplitter(new ScriptedCharStream("$1", new int[] { '1', 'a' }, false), out).mTEXT();
			fail("expected FPE");
		}
		catch (FailedPredicateException expected) { assertEquals("TEXT", expected.ruleName); }
		QuietActionSplitter fp1 = new QuietActionSplitter(new ScriptedCharStream("$1", new int[] { '1', 'a' }, false), out);
		fp1.setBacktracking(1);
		fp1.mTEXT();
		assertTrue(fp1.isFailed());

		// mTokens EOF -> NVAE
		try {
			splitter("", out).mTokens();
			fail("expected NVAE");
		}
		catch (NoViableAltException expected) { assertNotNull(expected); }
		QuietActionSplitter eof1 = splitter("", out);
		eof1.setBacktracking(1);
		eof1.mTokens();
		assertTrue(eof1.isFailed());

		// Failed-propagation guards at bt==1
		QuietActionSplitter lcFail = new QuietActionSplitter(new ANTLRStringStream("//\r\n") {
			private int at2;
			@Override public int LA(int i) { return (i == 1 && index() == 2) ? (at2++ < 2 ? '\r' : 'x') : super.LA(i); }
		}, out);
		lcFail.setBacktracking(1);
		lcFail.mLINE_COMMENT();
		assertTrue(lcFail.isFailed());

		String[][] bt1Fails = {
			{ "x", "mSET_NONLOCAL_ATTR" }, { "$a::b=1", "mSET_NONLOCAL_ATTR" }, { "x", "mNONLOCAL_ATTR" }, { "x", "mQUALIFIED_ATTR" }, { "x", "mSET_ATTR" },
			{ "$x", "mTEXT" }, { "\u0000", "mLINE_COMMENT" }, { "/", "mLINE_COMMENT" },
			{ "x", "mWS" }, { "1", "mID" }, { "x", "mCOMMENT" }, { "=", "mATTR_VALUE_EXPR" }
		};
		for (String[] pair : bt1Fails) {
			QuietActionSplitter sp = splitter(pair[0], out);
			sp.setBacktracking(1);
			invokeNoArg(sp, pair[1]);
			assertTrue(sp.isFailed());
		}

		for (final boolean nonLocal : new boolean[] { true, false }) {
			final int pos = nonLocal ? 5 : 2;
			QuietActionSplitter wsFail = new QuietActionSplitter(new ANTLRStringStream(nonLocal ? "$x::y =1;" : "$x =1;") {
				private int cnt;
				@Override public int LA(int i) { return (i == 1 && index() == pos) ? (cnt++ < 2 ? ' ' : '!') : super.LA(i); }
			}, out);
			wsFail.setBacktracking(1);
			if (nonLocal) wsFail.mSET_NONLOCAL_ATTR();
			else wsFail.mSET_ATTR();
			assertTrue(wsFail.isFailed());
		}

		for (Object[] tf : new Object[][] { { "\\$x", '\\' }, { "\\a", '\\' }, { "$1", '$' } }) {
			QuietActionSplitter sp = new QuietActionSplitter(new ScriptedCharStream((String) tf[0], 0, (Character) tf[1], 'x'), out);
			sp.setBacktracking(1);
			sp.mTEXT();
			assertTrue(sp.isFailed());
		}
		QuietActionSplitter cFail = new QuietActionSplitter(new ANTLRStringStream("/*a*/"), out) {
			@Override public void matchAny() {
				super.matchAny();
				state.failed = true;
			}
		};
		cFail.setBacktracking(1);
		cFail.mCOMMENT();
		assertTrue(cFail.isFailed());

		// Scripted MSE guards at bt==0 and bt==1
		assertMseBothBt("//a", 2, 'a', new int[] { '\n', '\r', CharStream.EOF }, s -> s.mLINE_COMMENT());
		assertMseBothBt("a", 0, 'a', new int[] { '$', '\\', CharStream.EOF }, s -> s.mTEXT());
		for (int m : new int[] { '$', CharStream.EOF }) {
			assertMseBothBt("\\a", 1, m, new int[] { m }, s -> s.mTEXT());
		}
		assertMseBothBt("Ab", 1, 'b', new int[] { '!', ':', '[', '`', '{' }, s -> s.mID());
		assertMseBothBt("ab;", 1, 'b', new int[] { ';', CharStream.EOF }, s -> s.mATTR_VALUE_EXPR());
		assertMseBothBt(" x", 0, ' ', new int[] { '\u0000', '\u000B', 'x' }, s -> s.mWS());

		// mTokens '$' NVAE + all 7 non-TEXT switch-arm failures at bt==1
		for (int bt = 0; bt <= 1; bt++) {
			QuietActionSplitter s = new QuietActionSplitter(new ScriptedCharStream("$!", new int[] { 'a' }, true), out);
			s.setBacktracking(bt);
			if (bt == 0) {
				try {
					s.mTokens();
					fail("expected NVAE");
				}
				catch (NoViableAltException e) { assertNotNull(e); }
			}
			else {
				s.mTokens();
				assertTrue(s.isFailed());
			}
		}
		for (String alt : new String[] { "/*c*/", "//c\n", "$a::b=1;", "$a::b", "$a.b", "$a=1;", "$a" }) {
			QuietActionSplitter s = new QuietActionSplitter(new ANTLRStringStream(alt), out) {
				@Override public void match(int c) throws MismatchedTokenException {
					if (state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(c);
				}
				@Override public void match(String str) throws MismatchedTokenException {
					if (state.backtracking == 1) {
						state.failed = true;
						return;
					}
					super.match(str);
				}
			};
			s.setBacktracking(1);
			s.mTokens();
			assertTrue(s.isFailed());
		}

		// ActionSplitter + CodeGenerator integration with predicates, labels, and lexer commands
		Grammar g = new Grammar("T.g4",
			"grammar T;\ns[int i] : {i>0}? a=ID b+=ID+ | ID ID* ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t]+ -> skip ;\nCMT: '//' .*? '\\n' -> channel(HIDDEN) ;\n");
		new SemanticPipeline(g).process();
		g.atn = new ParserATNFactory(g).createATN();
		g.name = "T";
		CodeGenerator gen = new CodeGenerator(g);
		assertTrue(gen.generateParser(false).render().contains("s("));
		if (g.implicitLexer != null) {
			g.implicitLexer.atn = new LexerATNFactory(g.implicitLexer).createATN();
			assertTrue(new CodeGenerator(g.implicitLexer).generateLexer().render().contains("WS"));
		}
		assertTrue(gen.generateListener(false).render().contains("Listener"));
		assertTrue(gen.generateVisitor(false).render().contains("Visitor"));

		// Base ActionSplitter metadata, getActionTokens catch/recover, slash non-comment, mTEXT bt=0 '$', SET_EXPR char boundaries
		ActionSplitter bare = new ActionSplitter(new ANTLRStringStream("/ text $x=a; $y=<;"));
		assertEquals(0, bare.getDelegates().length);
		assertEquals("org/antlr/v4/parse/ActionSplitter.g", bare.getGrammarFileName().replace('\\', '/'));
		ActionSplitter throwing = new ActionSplitter(new ANTLRStringStream("$a")) {
			private boolean fired;
			@Override public void mTokens() throws RecognitionException {
				if (!fired) {
					fired = true;
					throw new RecognitionException(input);
				}
				state.type = Token.EOF;
			}
			@Override public void emitErrorMessage(String msg) { }
		};
		assertNotNull(throwing.getActionTokens());
		QuietActionSplitter txtDollar = new QuietActionSplitter(new ANTLRStringStream("\\$a"), new RecordingSplitterListener());
		txtDollar.mTEXT();
		assertEquals(0, txtDollar.errors.size());
		for (String s : new String[] { "/", "/ ", "/a", "/0", "$x=1;", "$x=a;", "$x=<;", "$x=:;", "$x=;" }) {
			assertNotNull(new QuietActionSplitter(new ANTLRStringStream(s), new RecordingSplitterListener()).getActionTokens());
		}
	}
}
