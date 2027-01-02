/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.Interval;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral line and branch coverage tests for {@link PredicateAllowListParser},
 * {@link PredicateAllowListMatcher}, and {@link LexerSimulatorHooks}.
 */
public class TestCovAtnAllowListAndHooks {

	// =========================================================================
	// PredicateAllowListParser & PredicateAllowListMatcher
	// =========================================================================

	@Test
	public void testAllowListParserEscapesHexAndSignedInts() {
		// Uppercase hex A-F, lowercase hex a-f, digits 0-9, all single-char escapes.
		String canon = PredicateAllowListMatcher.canonicalize(
			"_kw(1, \"\\u00E9\\u00af\\u0109\\\\\\\"\\'\\n\\r\\t\\b\\f\")", null);
		assertNotNull(canon);
		assertTrue(canon.startsWith("KW(1,"));

		// Non-positive lookahead in "lit".equals(_input.LT(k).getText()) -> sets hasNonPositiveLookahead (line 277!).
		assertTrue(PredicateAllowListMatcher.isAllowListed("\"foo\".equals(_input.LT(0).getText())"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("\"foo\".equals(_input.LT(-1).getText())"));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"\"foo\".equals(_input.LT(0).getText())", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"\"foo\".equals(_input.LT(-2).getText())", null, null, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"\"foo\".equals(_input.LT(1).getText())", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"_input.LT(0).getText().equals(\"foo\")", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"_kw(0, \"foo\")", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"_input.LA(-1) == 1", null, null, null, null));

		// Invalid hex digits across all ASCII boundary ranges around '0'..'9', 'A'..'F', 'a'..'f'.
		String[] badStrings = new String[] {
			"_kw(1, \"\\u00GG\")",
			"_kw(1, \"\\u00:0\")",
			"_kw(1, \"\\u00@0\")",
			"_kw(1, \"\\u00[0\")",
			"_kw(1, \"\\u00`0\")",
			"_kw(1, \"\\u00{0\")",
			"_kw(1, \"\\u00/0\")",
			"_kw(1, \"\\u001\")",    // truncated unicode escape
			"_kw(1, \"\\u0041\")",  // < 0x80 JLS 3.3 escape rejected
			"_kw(1, \"\\u007f\")",  // 0x7F rejected
			"_kw(1, \"\\x\")",      // unknown escape
			"_kw(1, \"\\\"",        // trailing backslash at EOF
			"_kw(1, \"ab\ncd\")",   // raw LF in string
			"_kw(1, \"ab\rcd\")",   // raw CR in string
			"_kw(1, \"unterminated" // EOF before closing quote
		};
		for (String s : badStrings) {
			assertFalse("Expected rejection for: " + s, PredicateAllowListMatcher.isAllowListed(s));
		}

		// Signed decimal integers: +0, +5, -0, -2147483648, 2147483647, and rejections.
		assertEquals("LA(1)==5", PredicateAllowListMatcher.canonicalize("_input.LA(+1) == +5", null));
		assertEquals("LA(0)==0", PredicateAllowListMatcher.canonicalize("_input.LA(+0) == -0", null));
		assertEquals("LA(1)==-2147483648", PredicateAllowListMatcher.canonicalize("_input.LA(1) == -2147483648", null));
		assertEquals("LA(1)==2147483647", PredicateAllowListMatcher.canonicalize("_input.LA(1) == 2147483647", null));

		String[] badInts = new String[] {
			"_input.LA(1) == 2147483648",
			"_input.LA(1) == -2147483649",
			"_input.LA(1) == 00",
			"_input.LA(1) == 01",
			"_input.LA(1) == 0a",
			"_input.LA(1) == 0.5",
			"_input.LA(1) == 1a",
			"_input.LA(1) == 1.5",
			"_input.LA(1) == 1_0",
			"_input.LA(1) == 0_0",
			"_input.LA(1) == +",
			"_input.LA(1) == -",
			"_input.LA(1) == 99999999999999999"
		};
		for (String s : badInts) {
			assertFalse("Expected int rejection: " + s, PredicateAllowListMatcher.isAllowListed(s));
		}
	}

	@Test
	public void testAllowListParserCommentsMalformedConstructsAndWrappers() {
		// Comments: // with \n, \r, EOF; /* ... */; nested / and * inside block comment; rejections.
		assertEquals("true", PredicateAllowListMatcher.canonicalize("  // line1\r\n/* block * / */ true // eof", null));
		assertEquals("false", PredicateAllowListMatcher.canonicalize("// cr only\rfalse", null));
		assertEquals("true", PredicateAllowListMatcher.canonicalize("  { true }?  ", null));
		assertEquals("true", PredicateAllowListMatcher.canonicalize("  { true }  ", null));

		// Wrapper edge cases and invalid comments / operators / primaries.
		String[] rejected = new String[] {
			null,
			"",
			"   \t\r\n\f ",
			"{",
			"{ true",
			"{ true }!",
			"/* unterminated comment",
			"/* \\u0041 */ true",
			"// \\u0041\ntrue",
			"/ true",
			"true &&",
			"true ||",
			"true & false",
			"true | false",
			"true == false",
			"!",
			"(true",
			"()",
			// Malformed _kw(...) — hit every short-circuit branch in parseSoftKeywordCall (lines 244, 252, 253)
			"_kw",
			"_kw /*",
			"_kw( /*",
			"_kw(1 /*",
			"_kw(1,",
			"_kw(1, /*",
			"_kw(1)",
			"_kw(1, 2)",
			"_kw(x, \"a\")",
			"_kw(1, \"a\" /*",
			"_kw(1, \"a\"",
			"_kw(1, \"a\", 2)",
			// Malformed "lit".equals(...) — hit every branch in parseStringEqualsLtText (lines 268..281)
			"\"a\"",
			"\"a\" /*",
			"\"a\" . /*",
			"\"a\".foo(_input.LT(1).getText())",
			"\"a\".equals /*",
			"\"a\".equals",
			"\"a\".equals( /*",
			"\"a\".equals(foo)",
			"\"a\".equals(_input /*",
			"\"a\".equals(_input)",
			"\"a\".equals(_input. /*",
			"\"a\".equals(_input.LA(1))",
			"\"a\".equals(_input.LT /*",
			"\"a\".equals(_input.LT)",
			"\"a\".equals(_input.LT(x).getText())",
			"\"a\".equals(_input.LT(1 /*",
			"\"a\".equals(_input.LT(1))",
			"\"a\".equals(_input.LT(1) /*",
			"\"a\".equals(_input.LT(1). /*",
			"\"a\".equals(_input.LT(1).getType())",
			"\"a\".equals(_input.LT(1).getText /*",
			"\"a\".equals(_input.LT(1).getText)",
			"\"a\".equals(_input.LT(1).getText( /*",
			"\"a\".equals(_input.LT(1).getText(1))",
			"\"a\".equals(_input.LT(1).getText() /*",
			"\"a\".equals(_input.LT(1).getText()",
			"\"a\".equals(_input.LT(1).getText(), 1)",
			// Malformed _input.* — hit every branch in parseInputCall (lines 368..398)
			"_input",
			"_input /*",
			"_input.foo()",
			"_input.LA(1)",
			"_input.LA(1) = 2",
			"_input.LA(1) === 2",
			"_input.LA(1) == ",
			"_input.LA(x) == 1",
			"_input.LA(1 == 1",
			"_input.LT /*",
			"_input.LT)",
			"_input.LT(x) == 1",
			"_input.LT(1 /*",
			"_input.LT(1)",
			"_input.LT(1) /*",
			"_input.LT(1). /*",
			"_input.LT(1).foo()",
			"_input.LT(1).getType /*",
			"_input.LT(1).getType == 1",
			"_input.LT(1).getType( /*",
			"_input.LT(1).getType(1) == 1",
			"_input.LT(1).getType() == ",
			"_input.LT(1).getType() == Lexer.HIDDEN",
			"_input.LT(1).getChannel /*",
			"_input.LT(1).getChannel == 0",
			"_input.LT(1).getChannel( /*",
			"_input.LT(1).getChannel(1) == 0",
			"_input.LT(1).getChannel() == Token.EOF",
			"_input.LT(1).getChannel() == 1 == 2",
			"_input.LT(1).getText /*",
			"_input.LT(1).getText == 1",
			"_input.LT(1).getText( /*",
			"_input.LT(1).getText(1).equals(\"a\")",
			"_input.LT(1).getText() /*",
			"_input.LT(1).getText()",
			"_input.LT(1).getText(). /*",
			"_input.LT(1).getText().foo(\"a\")",
			"_input.LT(1).getText().equals /*",
			"_input.LT(1).getText().equals( /*",
			"_input.LT(1).getText().equals(1)",
			"_input.LT(1).getText().equals(\"a\" /*",
			"_input.LT(1).getText().equals(\"a\"",
			// Constant-led comparisons with mismatched domains or bad syntax
			"1",
			"1 == 2",
			"1 == _input.LT(1).getText()",
			"Token.EOF == _input.LT(1).getChannel()",
			"IntStream.EOF == _input.LT(1).getChannel()",
			"Token.HIDDEN_CHANNEL == _input.LA(1)",
			"Lexer.DEFAULT_TOKEN_CHANNEL == _input.LT(1).getType()",
			"Token.UNKNOWN == _input.LA(1)",
			"IntStream.UNKNOWN == _input.LA(1)",
			"Lexer.UNKNOWN == _input.LT(1).getChannel()",
			"Other.EOF == _input.LA(1)",
			"1 != _input.LA(1",
			"1 == _input.LT(1).getText().equals(\"a\")",
			"true extra"
		};
		for (String expr : rejected) {
			assertNull("Expected null for: " + expr, PredicateAllowListMatcher.canonicalize(expr, null));
		}

		// Disallow soft keyword when allowSoftKeyword == false.
		assertNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"if\")", null, false));
		assertNotNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"if\")", null, true));

		// Constant-led valid forms (commutative normalization).
		assertEquals("LA(1)==-1", PredicateAllowListMatcher.canonicalize("Token.EOF == _input.LA(1)", null));
		assertEquals("LA(1)!=-1", PredicateAllowListMatcher.canonicalize("IntStream.EOF != _input.LA(1)", null));
		assertEquals("LTT(1)==-1", PredicateAllowListMatcher.canonicalize("Token.EOF == _input.LT(1).getType()", null));
		assertEquals("LTC(1)==0", PredicateAllowListMatcher.canonicalize("Token.DEFAULT_CHANNEL == _input.LT(1).getChannel()", null));
		assertEquals("LTC(1)==1", PredicateAllowListMatcher.canonicalize("Token.HIDDEN_CHANNEL == _input.LT(1).getChannel()", null));
		assertEquals("LTC(1)==0", PredicateAllowListMatcher.canonicalize("Lexer.DEFAULT_TOKEN_CHANNEL == _input.LT(1).getChannel()", null));
		assertEquals("LTC(1)!=1", PredicateAllowListMatcher.canonicalize("Lexer.HIDDEN != _input.LT(1).getChannel()", null));
		assertEquals("LA(2)==7", PredicateAllowListMatcher.canonicalize("7 == _input.LA(2)", null));
		assertEquals("LTC(2)!=2", PredicateAllowListMatcher.canonicalize("2 != _input.LT(2).getChannel()", null));

		// Deep nesting > MAX_DEPTH (64) rejected.
		StringBuilder deep = new StringBuilder();
		for (int i = 0; i < 70; i++) {
			deep.append('(');
		}
		deep.append("true");
		for (int i = 0; i < 70; i++) {
			deep.append(')');
		}
		assertNull(PredicateAllowListMatcher.canonicalize(deep.toString(), null));
	}

	@Test
	public void testAllowListMatcherResolverAndEvaluatorPaths() {
		Map<String, Integer> tokens = new HashMap<String, Integer>();
		tokens.put("ID", 5);
		tokens.put("true", 99); // reserved word must still be rejected
		Map<String, Integer> channels = new HashMap<String, Integer>();
		channels.put("COMMENTS", 2);
		channels.put("class", 3); // reserved word rejected

		// Unqualified & qualified token resolution, reserved-word rejection, bad qualifier rejection.
		assertTrue(PredicateAllowListMatcher.isAllowListed("ID == _input.LA(1)", tokens, channels, Collections.singleton("MyLexer")));
		assertTrue(PredicateAllowListMatcher.isAllowListed("MyLexer.ID == _input.LA(1)", tokens, channels, Collections.singleton("MyLexer")));
		assertFalse(PredicateAllowListMatcher.isAllowListed("OtherLexer.ID == _input.LA(1)", tokens, channels, Collections.singleton("MyLexer")));
		assertFalse(PredicateAllowListMatcher.isAllowListed("MyLexer.ID == _input.LA(1)", tokens, channels, null));
		assertFalse(PredicateAllowListMatcher.isAllowListed("MyLexer.true == _input.LA(1)", tokens, channels, Collections.singleton("MyLexer")));

		// Channel resolution: qualified allowed, unqualified rejected, reserved rejected, wrong qualifier rejected.
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == MyLexer.COMMENTS", tokens, channels, Collections.singleton("MyLexer")));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == COMMENTS", tokens, channels, Collections.singleton("MyLexer")));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == Other.COMMENTS", tokens, channels, Collections.singleton("MyLexer")));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == MyLexer.COMMENTS", tokens, channels, null));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == MyLexer.class", tokens, channels, Collections.singleton("MyLexer")));

		// Split-grammar tokenVocabQualifier deferred channel resolution (channelValues empty/null).
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLexer.CUSTOM_CH", tokens, Collections.<String, Integer>emptyMap(),
			Collections.singleton("VocabLexer"), "VocabLexer"));
		// Rejected if symbol name collides with known tokenTypes!
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLexer.ID", tokens, null,
			Collections.singleton("VocabLexer"), "VocabLexer"));
		// Rejected if qualifier != tokenVocabQualifier!
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == Other.CUSTOM_CH", tokens, null,
			Collections.singleton("VocabLexer"), "VocabLexer"));
		// Rejected if tokenVocabQualifier is null and channelValues is empty.
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLexer.CUSTOM_CH", tokens, null,
			Collections.singleton("VocabLexer"), null));
		// tokenTypes == null with tokenVocabQualifier non-null succeeds.
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLexer.CUSTOM_CH", null, null, null, "VocabLexer"));

		// isAllowListed / isForwardOnlyAllowListed with recognizer == null and ctx-dependent pred.
		SemanticContext.Predicate ctxDep = new SemanticContext.Predicate(0, 0, true);
		SemanticContext.Predicate ctxIndep = new SemanticContext.Predicate(0, 0, false);
		assertFalse(PredicateAllowListMatcher.isAllowListed(null, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(null, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"ID == _input.LA(0)", tokens, channels, Collections.singleton("MyLexer"), null));

		// evaluateAllowListed: null input, non-allowlisted expr, normal evaluation, short-circuit, null token, null text, exceptions.
		CommonToken t1 = new CommonToken(5, "hello");
		t1.setChannel(2);
		CommonToken tNullText = new CommonToken(6, (String) null);
		TokenStream ts = new StubTokenStream(t1, false);

		assertNull(PredicateAllowListMatcher.evaluateAllowListed("true", null, null, null, null));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("unknown()", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("true", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("false", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("!true", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("(false || true) && !false", null, null, null, ts));
		// Short-circuit: RHS not evaluated (exec == false) even though RHS would fail or trap!
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("true || _kw(99, \"x\")", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("false && _input.LA(-99) == 1", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"_input.LA(1) == ID && _input.LT(1).getType() == 5 && _input.LT(1).getChannel() == MyLexer.COMMENTS",
			tokens, channels, Collections.singleton("MyLexer"), ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"_input.LA(1) != 9 && _input.LT(1).getType() != 9 && _input.LT(1).getChannel() != 0",
			null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"hello\")", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(0, \"hello\")", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("\"hello\".equals(_input.LT(1).getText())", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"hello\")", null, null, null, ts));

		// Custom TokenStream returning null token, null text, and throwing RuntimeException.
		TokenStream nullTokenStream = new StubTokenStream(null, false);
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"a\")", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("\"a\".equals(_input.LT(1).getText())", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"a\")", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getType() == 1", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getChannel() == 0", null, null, null, nullTokenStream));

		TokenStream nullTextStream = new StubTokenStream(tNullText, false);
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"a\")", null, null, null, nullTextStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("\"a\".equals(_input.LT(1).getText())", null, null, null, nullTextStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"a\")", null, null, null, nullTextStream));

		TokenStream throwingStream = new StubTokenStream(t1, true);
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"a\")", null, null, null, throwingStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == 5", null, null, null, throwingStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getType() == 5", null, null, null, throwingStream));
	}

	private static final class StubTokenStream implements TokenStream {
		private final Token tok;
		private final boolean fail;

		StubTokenStream(Token tok, boolean fail) {
			this.tok = tok;
			this.fail = fail;
		}

		@Override
		public Token LT(int k) {
			if (fail) {
				throw new IllegalStateException("trap");
			}
			return tok;
		}

		@Override
		public int LA(int i) {
			if (fail) {
				throw new IllegalStateException("trap");
			}
			return tok != null ? tok.getType() : Token.EOF;
		}

		@Override public Token get(int index) { return tok; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public String getText(Interval interval) { return ""; }
		@Override public String getText() { return ""; }
		@Override public String getText(RuleContext ctx) { return ""; }
		@Override public String getText(Object start, Object stop) { return ""; }
		@Override public void consume() { }
		@Override public int mark() { return 0; }
		@Override public void release(int marker) { }
		@Override public int index() { return 0; }
		@Override public void seek(int index) { }
		@Override public int size() { return 1; }
		@Override public String getSourceName() { return "stub"; }
	}

	// =========================================================================
	// LexerSimulatorHooks
	// =========================================================================

	private static ATN newMinimalLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 5);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		rs.stopState = stop;
		BasicState mid = new BasicState();
		mid.ruleIndex = 0;
		atn.addState(rs);
		atn.addState(stop);
		atn.addState(mid);
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.ruleToTokenType = new int[] { 1 };
		rs.addTransition(new EpsilonTransition(mid));
		mid.addTransition(new AtomTransition(stop, 'a'));
		TokensStartState m0 = new TokensStartState();
		m0.ruleIndex = -1;
		atn.addState(m0);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);
		m0.addTransition(new EpsilonTransition(rs));
		atn.modeToDFA = new DFA[] { new DFA(m0, 0) };
		return atn;
	}

	private static final class MinimalLexer extends Lexer {
		boolean predResult = true;
		int predCalls;

		MinimalLexer(CharStream input, ATN atn) {
			super(input);
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "Minimal.g4"; }
		@Override public ATN getATN() { return _interp.atn; }

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			predCalls++;
			return predResult;
		}
	}

	private static final class CustomCharStream implements CharStream {
		private final String s;
		private int idx;

		CustomCharStream(String s) {
			this.s = s;
		}

		@Override public String getText(Interval interval) { return s.substring(interval.a, interval.b + 1); }
		@Override public void consume() { idx++; }
		@Override public int LA(int i) {
			int p = i > 0 ? idx + i - 1 : idx + i;
			if (p < 0 || p >= s.length()) {
				return IntStream.EOF;
			}
			return s.charAt(p);
		}
		@Override public int mark() { return 0; }
		@Override public void release(int marker) { }
		@Override public int index() { return idx; }
		@Override public void seek(int index) { this.idx = index; }
		@Override public int size() { return s.length(); }
		@Override public String getSourceName() { return "custom"; }
	}

	private static final class NoOverrideSim extends LexerATNSimulator {
		NoOverrideSim(ATN atn) { super(atn); }
		@SuppressWarnings("unused")
		private void customPrivateHelper() { }
		@SuppressWarnings("unused")
		static void resetStatic() { }
	}

	private static final class CseTestParser extends Parser {
		private final ATN atn;
		CseTestParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
		}
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override public String getGrammarFileName() { return "CseTest.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return "_input.LA(1) == 1"; }
	}

	/** Builds a minimal valid Java 8 classfile extending LexerATNSimulator with one custom-flag method. */
	private static byte[] buildSyntheticSimClassBytes(String internalName, String methodName,
													  String methodDesc, int methodAccess) throws Exception
	{
		String superName = "org/antlr/v4/runtime/atn/LexerATNSimulator";
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		DataOutputStream out = new DataOutputStream(baos);
		out.writeInt(0xCAFEBABE);
		out.writeShort(0);
		out.writeShort(52); // Java 8 classfile
		out.writeShort(7);
		out.writeByte(1); out.writeUTF(internalName);
		out.writeByte(7); out.writeShort(1);
		out.writeByte(1); out.writeUTF(superName);
		out.writeByte(7); out.writeShort(3);
		out.writeByte(1); out.writeUTF(methodName);
		out.writeByte(1); out.writeUTF(methodDesc);
		out.writeShort(0x0021); // ACC_PUBLIC | ACC_SUPER
		out.writeShort(2);
		out.writeShort(4);
		out.writeShort(0);
		out.writeShort(0);
		out.writeShort(1);
		out.writeShort(methodAccess);
		out.writeShort(5);
		out.writeShort(6);
		out.writeShort(0);
		out.writeShort(0);
		out.flush();
		return baos.toByteArray();
	}

	private static class PkgOverrideSim extends LexerATNSimulator {
		PkgOverrideSim(ATN atn) { super(atn); }
		@Override
		protected DFAState getExistingTargetState(DFAState previousD, int t) {
			return super.getExistingTargetState(previousD, t);
		}
	}

	private static final class SubOfPkgOverrideSim extends PkgOverrideSim {
		SubOfPkgOverrideSim(ATN atn) { super(atn); }
	}

	@Test
	public void testLexerSimulatorHooksSyncLazyLinePosAllBranches() {
		ATN atn = newMinimalLexerAtn();

		// 1. sim.recog == null -> returns immediately, clears lazyLineDirty.
		LexerATNSimulator noRecog = new LexerATNSimulator(atn);
		noRecog.line = 9;
		noRecog.charPositionInLine = 7;
		noRecog.lazyLineDirty = true;
		LexerSimulatorHooks.syncLazyLinePos(noRecog);
		assertFalse(noRecog.lazyLineDirty);
		assertEquals(9, noRecog.line);
		assertEquals(7, noRecog.charPositionInLine);

		// 2. sim.recog != null, _input == null -> returns immediately.
		MinimalLexer lexNullInput = new MinimalLexer(null, atn);
		LexerATNSimulator simNullInput = lexNullInput.getInterpreter();
		simNullInput.line = 5;
		simNullInput.lazyLineDirty = true;
		LexerSimulatorHooks.syncLazyLinePos(simNullInput);
		assertFalse(simNullInput.lazyLineDirty);
		assertEquals(5, simNullInput.line);

		// 3. pos == 0 -> resets to line=1, col=0.
		MinimalLexer lexZero = new MinimalLexer(CharStreams.fromString("abc\ndef"), atn);
		LexerATNSimulator simZero = lexZero.getInterpreter();
		simZero.line = 4;
		simZero.charPositionInLine = 9;
		LexerSimulatorHooks.syncLazyLinePos(simZero);
		assertEquals(1, simZero.line);
		assertEquals(0, simZero.charPositionInLine);

		// 4. StringCharStream fast path: LF only (multiple LFs, trailing LF right before pos).
		assertStringSync(atn, "ab\ncd\nef", 6, 3, 0);
		assertStringSync(atn, "ab\ncd\nef", 8, 3, 2);
		assertStringSync(atn, "abcdef", 4, 1, 4);

		// 5. StringCharStream with CR, LF, CRLF, split CRLF right at pos, and future CR/LF after pos.
		// "a\nb\rc\r\nd\re\nf"
		// idx: 0:a 1:\n 2:b 3:\r 4:c 5:\r 6:\n 7:d 8:\r 9:e 10:\n 11:f
		String mix = "a\nb\rc\r\nd\re\nf";
		// pos=6: right between '\r'(5) and '\n'(6) -> split CRLF stays on line 3, col = 6 - 4 = 2!
		assertStringSync(atn, mix, 6, 3, 2);
		// pos=7: after '\r\n' -> line 4, col 0; nextLf(10) >= 7, nextCr(8) >= 7!
		assertStringSync(atn, mix, 7, 4, 0);
		// pos=8: 'd' consumed -> line 4, col 1; nextCr(8) >= 8!
		assertStringSync(atn, mix, 8, 4, 1);
		// pos=9: standalone '\r'(8) consumed -> line 5, col 0; nextCr(-1), nextLf(10) >= 9!
		assertStringSync(atn, mix, 9, 5, 0);
		// pos=12: end of string -> line 6, col 1!
		assertStringSync(atn, mix, 12, 6, 1);
		// pos=4: after standalone '\r'(3), nextCr=5>=4, nextLf=6>=4 -> line 3, col 0!
		assertStringSync(atn, mix, 4, 3, 0);
		// Trailing '\r' at end of string (nextCr + 1 == strLen):
		assertStringSync(atn, "a\r", 2, 2, 0);
		// LF before CR where nextLf >= pos after advancing:
		assertStringSync(atn, "a\nb\rc\nd", 5, 3, 1);

		// 6. Non-StringCharStream fallback path (CustomCharStream):
		// Tests c == '\n', c == '\r' followed by '\n' inside stream, split '\r\n' at pos (nextIsLf == true),
		// standalone '\r' before pos (nextIsLf == false), and regular chars.
		assertCustomSync(atn, mix, 6, 3, 2); // split CRLF at pos -> followedByLf=true -> col++!
		assertCustomSync(atn, mix, 7, 4, 0); // CRLF inside [0..pos) -> '\r' col++, '\n' line++ col=0
		assertCustomSync(atn, mix, 9, 5, 0); // standalone '\r'(8) at offset=-1 with nextIsLf=false -> line++ col=0
		assertCustomSync(atn, mix, 12, 6, 1);
	}

	private static void assertStringSync(ATN atn, String text, int seekPos, int expLine, int expCol) {
		CharStream cs = CharStreams.fromString(text);
		cs.seek(seekPos);
		MinimalLexer lex = new MinimalLexer(cs, atn);
		LexerATNSimulator sim = lex.getInterpreter();
		sim.lazyLineDirty = true;
		LexerSimulatorHooks.syncLazyLinePos(sim);
		assertEquals("line at pos=" + seekPos, expLine, sim.line);
		assertEquals("col at pos=" + seekPos, expCol, sim.charPositionInLine);
	}

	private static void assertCustomSync(ATN atn, String text, int seekPos, int expLine, int expCol) {
		CustomCharStream cs = new CustomCharStream(text);
		cs.seek(seekPos);
		MinimalLexer lex = new MinimalLexer(cs, atn);
		LexerATNSimulator sim = lex.getInterpreter();
		sim.lazyLineDirty = true;
		LexerSimulatorHooks.syncLazyLinePos(sim);
		assertEquals("custom line at pos=" + seekPos, expLine, sim.line);
		assertEquals("custom col at pos=" + seekPos, expCol, sim.charPositionInLine);
	}

	@Test
	public void testLexerSimulatorHooksOverridesAddStateMatchAndEvalPred() {
		// 1. hasNoHookOverrides & packageName edge cases.
		assertTrue(LexerSimulatorHooks.hasNoHookOverrides(LexerATNSimulator.class));
		assertTrue(LexerSimulatorHooks.hasNoHookOverrides(NoOverrideSim.class));
		assertFalse(LexerSimulatorHooks.hasNoHookOverrides(PkgOverrideSim.class));
		assertFalse(LexerSimulatorHooks.hasNoHookOverrides(SubOfPkgOverrideSim.class));
		assertEquals("org.antlr.v4.runtime.atn", LexerSimulatorHooks.packageName(LexerATNSimulator.class));
		assertEquals("", LexerSimulatorHooks.packageName(int.class));

		// 2. addDFAState: existing state promoted to staticStart, and non-fast-eligible terminal marked staticAcyclic.
		ATN atn = newMinimalLexerAtn();
		LexerATNSimulator fastSim = new LexerATNSimulator(atn);
		ATNConfigSet s0Cfg = new ATNConfigSet();
		s0Cfg.add(ATNConfig.create(atn.modeToStartState.get(0), 1, PredictionContext.EMPTY_LOCAL));
		DFAState first = LexerSimulatorHooks.addDFAState(fastSim, s0Cfg, false);
		assertFalse(first.isStaticLexerStart());
		DFAState promoted = LexerSimulatorHooks.addDFAState(fastSim, s0Cfg, true);
		assertSame(first, promoted);
		assertTrue(promoted.isStaticLexerStart());

		PkgOverrideSim slowSim = new PkgOverrideSim(atn);
		assertFalse(slowSim.isFastDFAEligible());
		ATNConfigSet termCfg = new ATNConfigSet();
		termCfg.add(ATNConfig.create(atn.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState termState = LexerSimulatorHooks.addDFAState(slowSim, termCfg, false);
		assertTrue(termState.isAcceptState());
		assertTrue(termState.isStaticAcyclic());

		// 3. matchATN: non-fast-eligible path + semantic-context suppressEdge path.
		atn.modeToDFA[0].clear();
		int tokSlow = LexerSimulatorHooks.matchATN(slowSim, CharStreams.fromString("a"));
		assertEquals(1, tokSlow);
		assertNotNull(atn.modeToDFA[0].s0.get());

		// Semantic predicate in start closure sets suppressEdge = true so s0 is NOT published.
		ATN predAtn = newMinimalLexerAtn();
		predAtn.ruleToStartState[0].transitions.clear();
		predAtn.ruleToStartState[0].addTransition(
			new PredicateTransition(predAtn.states.get(2), 0, 0, false));
		MinimalLexer predLex = new MinimalLexer(CharStreams.fromString("a"), predAtn);
		predLex.predResult = true;
		int tokPred = LexerSimulatorHooks.matchATN(predLex.getInterpreter(), predLex._input);
		assertEquals(1, tokPred);

		// 4. evaluatePredicate: recog == null, non-speculative, speculative CodePointCharStream, speculative CustomCharStream.
		assertTrue(LexerSimulatorHooks.evaluatePredicate(fastSim, CharStreams.fromString("a"), 0, 0, true));

		MinimalLexer evalLex = new MinimalLexer(CharStreams.fromString("a\nb"), atn);
		LexerATNSimulator evalSim = evalLex.getInterpreter();
		evalLex.predResult = false;
		assertFalse(LexerSimulatorHooks.evaluatePredicate(evalSim, evalLex._input, 0, 0, false));
		evalLex.predResult = true;
		assertTrue(LexerSimulatorHooks.evaluatePredicate(evalSim, evalLex._input, 0, 0, true));
		assertEquals(0, evalLex._input.index());
		assertEquals(1, evalSim.line);
		assertEquals(0, evalSim.charPositionInLine);

		// Non-CodePointCharStream fallback in speculative evaluatePredicate.
		CustomCharStream customIn = new CustomCharStream("a\nb");
		assertTrue(LexerSimulatorHooks.evaluatePredicate(evalSim, customIn, 0, 0, true));
		assertEquals(0, customIn.index());
		assertEquals(1, evalSim.line);
		assertEquals(0, evalSim.charPositionInLine);
		assertEquals(3, evalLex.predCalls);
	}

	@Test
	public void testHooksLinkageErrorLineEndAndPredicateCseNonFastStream() throws Exception {
		ATN atn = newMinimalLexerAtn();
		// 1. syncLazyLinePosFromString where LF ends right at pos (lastStart == pos -> nextLf = -1 branch at L120!)
		assertStringSync(atn, "a\r\nb\n", 5, 3, 0);

		// 2. Private/static methods matching hook name, foreign package/loader, and LinkageError subclass in custom ClassLoader!
		assertTrue(LexerSimulatorHooks.hasNoHookOverrides(NoOverrideSim.class));
		final byte[] privResetBytes = buildSyntheticSimClassBytes(
			"org/antlr/v4/runtime/otherpkg/PrivResetSim", "reset", "()V", 0x0102); // ACC_PRIVATE | ACC_NATIVE
		final byte[] staticResetBytes = buildSyntheticSimClassBytes(
			"org/antlr/v4/runtime/otherpkg/StaticResetSim", "reset", "()V", 0x0109); // ACC_PUBLIC | ACC_STATIC | ACC_NATIVE
		final byte[] badBytes = buildSyntheticSimClassBytes(
			"org/antlr/v4/runtime/atn/BrokenLinkageSim", "reset", "(Lnonexistent/MissingType;)V", 0x0101);
		ClassLoader childLoader = new ClassLoader(LexerATNSimulator.class.getClassLoader()) {
			@Override
			protected Class<?> findClass(String name) throws ClassNotFoundException {
				if ("org.antlr.v4.runtime.otherpkg.PrivResetSim".equals(name)) {
					return defineClass(name, privResetBytes, 0, privResetBytes.length);
				}
				if ("org.antlr.v4.runtime.otherpkg.StaticResetSim".equals(name)) {
					return defineClass(name, staticResetBytes, 0, staticResetBytes.length);
				}
				if ("org.antlr.v4.runtime.atn.BrokenLinkageSim".equals(name)) {
					return defineClass(name, badBytes, 0, badBytes.length);
				}
				return super.findClass(name);
			}
		};
		assertTrue(LexerSimulatorHooks.hasNoHookOverrides(childLoader.loadClass("org.antlr.v4.runtime.otherpkg.PrivResetSim")));
		assertTrue(LexerSimulatorHooks.hasNoHookOverrides(childLoader.loadClass("org.antlr.v4.runtime.otherpkg.StaticResetSim")));
		assertFalse(LexerSimulatorHooks.hasNoHookOverrides(childLoader.loadClass("org.antlr.v4.runtime.atn.BrokenLinkageSim")));

		// 3. PredicateCseSupport.prepareCrossCache rejects CommonTokenStream whose tokens list was replaced (!_isFastBufferedTokens())!
		ATNTestHelpers.AtnBuilder pb = ATNTestHelpers.AtnBuilder.parser(4);
		RuleStartState r0 = pb.rule(0);
		BasicBlockStartState blk = pb.block(0);
		BasicState mid = pb.basic(0);
		ATNTestHelpers.eps(r0, blk);
		blk.addTransition(new PredicateTransition(mid, 0, 0, false));
		ATNTestHelpers.atom(mid, blk.endState, 1);
		ATNTestHelpers.eps(blk.endState, r0.stopState);
		ATN pAtn = pb.build();

		CommonToken tok1 = new CommonToken(1, "a");
		CommonTokenStream nonFastStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok1)));
		nonFastStream.LA(1);
		Field tokensField = BufferedTokenStream.class.getDeclaredField("tokens");
		tokensField.setAccessible(true);
		tokensField.set(nonFastStream, new ArrayList<Token>(Collections.<Token>singletonList(tok1)));
		assertFalse(nonFastStream._isFastBufferedTokens());

		CseTestParser cseParser = new CseTestParser(pAtn, nonFastStream);
		ParserATNSimulator pSim = new ParserATNSimulator(cseParser, pAtn);
		PredicateCseSupport.PredicateCseTable cse = PredicateCseSupport.resolveForSimulator(pSim, nonFastStream);
		assertTrue(cse.hasPurePreds);
		assertNull(PredicateCseSupport.prepareCrossCache(pSim, nonFastStream, cse));

		// Valid fast CommonTokenStream with null tokenSource exercises source == null branch in prepareCrossCache!
		CommonTokenStream nullSrcStream = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok1)));
		nullSrcStream.LA(1);
		Field srcField = BufferedTokenStream.class.getDeclaredField("tokenSource");
		srcField.setAccessible(true);
		srcField.set(nullSrcStream, null);
		assertNotNull(PredicateCseSupport.prepareCrossCache(pSim, nullSrcStream, cse));
	}
}
