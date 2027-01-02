/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive coverage suite for {@link PredicateAllowListMatcher},
 * covering allow-list parsing wrappers, symbol resolution, forward-only checks,
 * and full read-only evaluation via {@code CanonicalEvaluator}.
 */
public class TestCovAtnPredicateAllowListMatcher {

	private static TokenStream streamOf(Token... tokens) {
		return new BufferedTokenStream(new ListTokenSource(Arrays.asList(tokens)));
	}

	private static CommonToken tok(int type, int channel, String text) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		return t;
	}

	private static TokenStream customStream(final Token[] byK, final boolean throwOnLa, final boolean throwOnLt) {
		final TokenStream delegate = streamOf(tok(1, 0, "alpha"));
		return new BufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(tok(1, 0, "alpha")))) {
			@Override
			public int LA(int i) {
				if (throwOnLa) {
					throw new IllegalStateException("LA boom");
				}
				if (i >= 0 && i < byK.length && byK[i] != null) {
					return byK[i].getType();
				}
				return delegate.LA(i);
			}

			@Override
			public Token LT(int k) {
				if (throwOnLt) {
					throw new IllegalStateException("LT boom");
				}
				if (k >= 0 && k < byK.length) {
					return byK[k];
				}
				return null;
			}
		};
	}

	private static final class PredTextParser extends Parser {
		private final ATN atn;
		private final String predText;

		PredTextParser(ATN atn, String predText) {
			super(streamOf(tok(1, 0, "a")));
			this.atn = atn;
			this.predText = predText;
		}

		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override public String getGrammarFileName() { return "PredCov.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) { return predText; }
	}

	private static Parser recognizerWithPredText(String predText) {
		return new PredTextParser(ATNTestHelpers.AtnBuilder.parser(4).build(), predText);
	}

	@Test
	public void testOverloadsWrappersReservedWordsAndMapSymbolResolver() {
		// Null, empty, whitespace-only, and malformed wrapper forms
		assertFalse(PredicateAllowListMatcher.isAllowListed(null));
		assertFalse(PredicateAllowListMatcher.isAllowListed("   \t\r\n\f "));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{true"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{}"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("{}?"));
		assertTrue(PredicateAllowListMatcher.isAllowListed(" \f\r\n\t{ true }?\t "));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{ false }"));

		// isAsciiWhitespace & isReservedWord all branches
		assertTrue(PredicateAllowListMatcher.isAsciiWhitespace(' '));
		assertTrue(PredicateAllowListMatcher.isAsciiWhitespace('\t'));
		assertTrue(PredicateAllowListMatcher.isAsciiWhitespace('\n'));
		assertTrue(PredicateAllowListMatcher.isAsciiWhitespace('\r'));
		assertTrue(PredicateAllowListMatcher.isAsciiWhitespace('\f'));
		assertFalse(PredicateAllowListMatcher.isAsciiWhitespace('a'));
		for (String rw : new String[] { "true", "false", "null", "this", "super", "class", "new", "instanceof" }) {
			assertTrue(PredicateAllowListMatcher.isReservedWord(rw));
		}
		assertFalse(PredicateAllowListMatcher.isReservedWord("IDENT"));

		// 4-arg and 5-arg isAllowListed with combinations of null / non-null arguments
		Map<String, Integer> tokens = new HashMap<String, Integer>();
		tokens.put("ID", 5);
		tokens.put("COLLIDE", 6);
		Map<String, Integer> channels = new HashMap<String, Integer>();
		channels.put("COMMENTS", 2);
		List<String> quals = Collections.singletonList("MyLexer");

		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, null, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == ID", tokens, null, null));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == MyLexer.ID", tokens, null, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == Other.ID", tokens, null, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == MyLexer.ID", tokens, null, null));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == MyLexer.ID", null, null, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == MyLexer.true", tokens, null, quals));

		// Channel resolution: explicit channelValues, bad qualifier, unqualified, deferred tokenVocabQualifier
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == MyLexer.COMMENTS", tokens, channels, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == Other.COMMENTS", tokens, channels, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == MyLexer.COMMENTS", tokens, channels, null));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == COMMENTS", tokens, channels, quals));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == MyLexer.null", tokens, channels, quals));
		// Deferred tokenVocabQualifier when channelValues is empty: accepts non-token name, rejects token collision & wrong qualifier
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLex.CUSTOM_CH", tokens, Collections.<String, Integer>emptyMap(), null, "VocabLex"));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLex.COLLIDE", tokens, Collections.<String, Integer>emptyMap(), null, "VocabLex"));
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == OtherLex.CUSTOM_CH", tokens, Collections.<String, Integer>emptyMap(), null, "VocabLex"));
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == VocabLex.CUSTOM_CH", null, null, null, "VocabLex"));

		// Recognizer overloads: isAllowListed & isForwardOnlyAllowListed
		SemanticContext.Predicate ctxIndep = new SemanticContext.Predicate(0, 0, false);
		SemanticContext.Predicate ctxDep = new SemanticContext.Predicate(0, 0, true);
		Parser recForward = recognizerWithPredText("_input.LA(1) == 1");
		Parser recLookbehind = recognizerWithPredText("_input.LA(-1) == 1");
		Parser recDisallowed = recognizerWithPredText("customCall()");

		assertFalse(PredicateAllowListMatcher.isAllowListed(null, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isAllowListed(recForward, ctxDep));
		assertTrue(PredicateAllowListMatcher.isAllowListed(recForward, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isAllowListed(recDisallowed, ctxIndep));

		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(null, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(recForward, ctxDep));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed(recForward, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(recLookbehind, ctxIndep));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed(recDisallowed, ctxIndep));

		// String isForwardOnlyAllowListed with and without maps
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 1", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(-1) == 1", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LT(0).getType() == 1", null, null, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == ID", tokens, null, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"_input.LT(1).getChannel() == MyLexer.COMMENTS", null, channels, quals, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed(
			"_input.LT(1).getChannel() == VocabLex.CH", null, null, null, "VocabLex"));

		// canonicalize with allowSoftKeyword == false rejects _kw
		assertNotNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"foo\")", null, true));
		assertNull(PredicateAllowListMatcher.canonicalize("_kw(1, \"foo\")", null, false));
	}

	@Test
	public void testEvaluateAllowListedAllAtomTypesBooleanOpsAndTraps() {
		TokenStream ts = streamOf(tok(5, 0, "hello"), tok(6, 2, "world"));
		Map<String, Integer> tokens = new HashMap<String, Integer>();
		tokens.put("HELLO", 5);
		Map<String, Integer> channels = new HashMap<String, Integer>();
		channels.put("CH2", 2);
		List<String> quals = Collections.singletonList("L");

		// Null input & non-allow-listed predicate return null
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("true", null, null, null, null));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("foo()", null, null, null, ts));

		// Boolean literals, unary '!', parentheses, '&&', '||' including short-circuiting over trapping RHS
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("true", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("false", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("!true", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("(!false && (false || true))", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("true && false", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("false || false", null, null, null, ts));

		// LA(k) == / != (including negative lookahead & negative expected Token.EOF = -1)
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == HELLO", tokens, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) != 5", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) != Token.EOF", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(3) == Token.EOF", null, null, null, ts));
		// LA(-1) at index 0 traps -> null; after consuming 1 token LA(-1) == 5 is TRUE
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LA(-1) == 5", null, null, null, ts));
		TokenStream tsMoved = streamOf(tok(5, 0, "hello"), tok(6, 2, "world"));
		tsMoved.consume();
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(-1) == 5", null, null, null, tsMoved));

		// LTT(k) == / != and LTC(k) == / !=
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getType() == 5", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(2).getType() != 5", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getChannel() == 0", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"_input.LT(2).getChannel() == L.CH2", null, channels, quals, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"_input.LT(2).getChannel() != L.CH2", null, channels, quals, ts));

		// KW, ELTX ("lit".equals(LT(k).getText())), LTXE (LT(k).getText().equals("lit")), plus empty string literal
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"hello\")", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"other\")", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(0, \"hello\")", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("\"hello\".equals(_input.LT(1).getText())", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("\"\".equals(_input.LT(1).getText())", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"hello\")", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"world\")", null, null, null, ts));

		// Short-circuit skipping (exec == false) on both text atoms and int atoms
		TokenStream throwingStream = customStream(new Token[0], true, true);
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"true || _kw(1, \"hello\")", null, null, null, throwingStream));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"true || \"hello\".equals(_input.LT(1).getText())", null, null, null, throwingStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"false && _input.LA(1) == 5", null, null, null, throwingStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"false && _input.LT(1).getType() == 5", null, null, null, throwingStream));

		// Trapping RuntimeException from LA and LT -> returns null
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == 5", null, null, null, throwingStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getType() == 5", null, null, null, throwingStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"hello\")", null, null, null, throwingStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("\"hello\".equals(_input.LT(1).getText())", null, null, null, throwingStream));

		// LT(k) == null: _kw returns false (mode 0), while ELTX/LTXE/LTT/LTC trap and return null!
		TokenStream nullTokenStream = customStream(new Token[] { null, null }, false, false);
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"hello\")", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("\"hello\".equals(_input.LT(1).getText())", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"hello\")", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getType() == 5", null, null, null, nullTokenStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getChannel() == 0", null, null, null, nullTokenStream));

		// Token with null text: ELTX returns false, KW returns false, LTXE traps and returns null!
		CommonToken nullTextTok = new CommonToken(5, (String) null);
		TokenStream nullTextStream = customStream(new Token[] { null, nullTextTok }, false, false);
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("\"hello\".equals(_input.LT(1).getText())", null, null, null, nullTextStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"hello\")", null, null, null, nullTextStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_input.LT(1).getText().equals(\"hello\")", null, null, null, nullTextStream));
	}

	@Test
	public void testCanonicalEvaluatorMalformedInputsAndIgnorableTail() throws Exception {
		// Unterminated trailing block comment (!parser.skipIgnorable()) and trailing garbage (parser.pos != end).
		assertFalse(PredicateAllowListMatcher.isAllowListed("true /* unterminated"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("true false"));

		TokenStream ts = streamOf(tok(5, 0, "hello"), tok(6, 2, "world"));
		// Direct short-circuit & channel != evaluation through evaluateAllowListed
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"_input.LT(2).getChannel() != 0", null, null, null, ts));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed(
			"false && _input.LT(2).getChannel() != 0", null, null, null, ts));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed(
			"true || _input.LT(1).getChannel() == 0", null, null, null, ts));

		Class<?> evalCls = Class.forName("org.antlr.v4.runtime.atn.PredicateAllowListMatcher$CanonicalEvaluator");
		Constructor<?> ctor = evalCls.getDeclaredConstructor(String.class, TokenStream.class);
		ctor.setAccessible(true);
		Method evalM = evalCls.getDeclaredMethod("eval");
		evalM.setAccessible(true);

		// Valid canonical forms directly exercising LTC, !=, ==, text atoms, and short-circuiting.
		assertEquals(Boolean.TRUE, evalM.invoke(ctor.newInstance("LTC(1)==0", ts)));
		assertEquals(Boolean.TRUE, evalM.invoke(ctor.newInstance("LTC(2)!=0", ts)));
		assertEquals(Boolean.FALSE, evalM.invoke(ctor.newInstance("false&&LTC(1)!=0", ts)));
		assertEquals(Boolean.TRUE, evalM.invoke(ctor.newInstance("true||KW(1,5:hello)", ts)));

		// Every malformed canonical grammar error path in CanonicalEvaluator must return null.
		String[] malformed = {
			"",
			"true&&",
			"true trailing",
			"(true",
			"(true]",
			"UNKNOWN(1)",
			"KW(",
			"KW(1x)",
			"KW(1,)",
			"KW(1,-1:)",
			"KW(1,2xab)",
			"KW(1,99:ab)",
			"KW(1,2:ab]",
			"ELTX(1,2:he",
			"LA(",
			"LA()",
			"LA(1x==5",
			"LA(1)??5",
			"LA(1)==-",
			"LA(1)==999999999999999",
			"LTT(1)==",
			"LTC(1)!=999999999999999",
			"false&&LA(1)==-"
		};
		for (String bad : malformed) {
			Object evaluator = ctor.newInstance(bad, ts);
			assertNull("Expected null for malformed canonical input: " + bad, evalM.invoke(evaluator));
		}
		// Re-evaluating an already-failed evaluator hits the defensive `if (failed || ...)` entry guard.
		Object failedOnce = ctor.newInstance("UNKNOWN", ts);
		assertNull(evalM.invoke(failedOnce));
		assertNull(evalM.invoke(failedOnce));
	}
}
