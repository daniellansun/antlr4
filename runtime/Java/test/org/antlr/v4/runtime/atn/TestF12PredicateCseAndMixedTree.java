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
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.PredDecisionTree;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive unit and soundness tests for Phase P1 {@code F12-CSE}:
 * <ul>
 *   <li>Symbolic token/channel resolution, {@code _input.LT(k)} allow-list
 *       extensions, and canonicalization non-aliasing;</li>
 *   <li>Canonical runtime memo-key CSE, reflection-verified symbol resolution,
 *       and custom {@code sempred}/{@code getSempredText} subclass override
 *       isolation on shared ATNs;</li>
 *   <li>Sound {@code _input}-only cross-decision token-index cache
 *       (CoStar++ NFM 2023) including all invalidation, bypass, and exception
 *       invariants;</li>
 *   <li>Mixed {@link SemanticContext.PrecedencePredicate} + up to 6
 *       {@link SemanticContext.Predicate} {@link PredDecisionTree} compilation,
 *       exact {@code p >= currentPrec} polarity, {@code <= 63} node budget,
 *       pure-only frequency ordering, and {@link PredDecisionTree#EVAL_BAIL};</li>
 *   <li>{@link SemanticContext} lattice absorption (including precedence
 *       implication polarity and {@code > 64}-operand arrays).</li>
 * </ul>
 */
public class TestF12PredicateCseAndMixedTree {

	private static Map<String, Integer> sampleTokens() {
		Map<String, Integer> m = new HashMap<String, Integer>();
		m.put("SEMI", 42);
		m.put("ID", 1);
		m.put("EOF", Token.EOF);
		return m;
	}

	private static Map<String, Integer> sampleChannels() {
		Map<String, Integer> m = new HashMap<String, Integer>();
		m.put("COMMENTS", 2);
		m.put("DOCS", 3);
		return m;
	}

	private static Set<String> sampleQualifiers() {
		return new HashSet<String>(Arrays.asList("MyParser", "MyLexer"));
	}

	@Test
	public void testPredicateAllowListMatcherExtendedFormsDomainsAndCanonicalization() {
		Map<String, Integer> tokens = sampleTokens();
		Map<String, Integer> channels = sampleChannels();
		Set<String> qualifiers = sampleQualifiers();

		// 1-arg built-in LT(k) forms (no grammar maps needed)
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == IntStream.EOF"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("IntStream.EOF != _input.LA(2)"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getType() == 7"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("7 != _input.LT(-1).getType()"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getType() == Token.EOF"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == 0"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("Token.DEFAULT_CHANNEL == _input.LT(1).getChannel()"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == Token.HIDDEN_CHANNEL"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("Lexer.DEFAULT_TOKEN_CHANNEL != _input.LT(1).getChannel()"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("Lexer.HIDDEN == _input.LT(2).getChannel()"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getText().equals(\"var\")"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("\"var\".equals(_input.LT(1).getText())"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("!\"a\\\"b\\n\\r\\t\\b\\f\\'\\\\\".equals(_input.LT(1).getText())"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{!_input.LT(1).getText().equals(\"\")}?"));

		// 4-arg symbol-aware token & channel forms
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == SEMI", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("SEMI == _input.LA(1)", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == MyLexer.SEMI", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("MyParser.SEMI != _input.LT(1).getType()", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == EOF", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LT(1).getChannel() == MyLexer.COMMENTS", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("MyLexer.DOCS != _input.LT(-1).getChannel()", tokens, channels, qualifiers));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_input.LA(1) == 1", null, null, null, null));

		// 5-arg deferred tokenVocab channel resolution when channelValues is empty
		assertTrue(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == MyLexer.CUSTOM_CH", tokens, Collections.<String, Integer>emptyMap(), qualifiers, "MyLexer"));
		// Token name in channel position MUST be rejected even in deferred mode
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == MyLexer.SEMI", tokens, Collections.<String, Integer>emptyMap(), qualifiers, "MyLexer"));
		// Wrong qualifier in deferred mode MUST be rejected
		assertFalse(PredicateAllowListMatcher.isAllowListed(
			"_input.LT(1).getChannel() == OtherLex.CUSTOM_CH", tokens, Collections.<String, Integer>emptyMap(), qualifiers, "MyLexer"));

		// Cross-domain & soundness rejections
		String[] rejectedWithMaps = new String[] {
			"\"unterminated.equals(_input.LT(1).getText())",
			"Token.HIDDEN_CHANNEL == _input.LA(1)",
			"MyLexer.COMMENTS == _input.LA(1)",
			"_input.LA(1) == Token.DEFAULT_CHANNEL",
			"_input.LA(1) == Token.HIDDEN_CHANNEL",
			"_input.LT(1).getType() == Lexer.HIDDEN",
			"_input.LT(1).getChannel() == Token.EOF",
			"_input.LT(1).getChannel() == IntStream.EOF",
			"_input.LT(1).getChannel() == SEMI",
			"_input.LT(1).getChannel() == MyLexer.SEMI",
			"_input.LA(1) == MyLexer.COMMENTS",
			"_input.LT(1).getChannel() == COMMENTS",
			"_input.LT(1).getChannel() == OtherClass.COMMENTS",
			"_input.LA(1) == OtherClass.SEMI",
			"_input.LA(1) == true",
			"_input.LA(1) == false",
			"_input.LA(1) == null",
			"_input.LA(1) == this",
			"_input.LA(1) == super",
			"_input.LA(1) == class",
			"_input.LA(1) == new",
			"_input.LA(1) == instanceof",
			"_input.LT(1).getChannel() == MyLexer.true",
			"_input.LA(1) == Token.UNKNOWN",
			"_input.LT(1).getChannel() == Token.UNKNOWN",
			"_input.LT(1).getChannel() == Lexer.UNKNOWN",
			"_input.LT(1).getText() == \"var\"",
			"_input.LT(1).getText().equalsIgnoreCase(\"var\")",
			"_input.LT(1).getText().equals(SEMI)",
			"_input.LT(1).getText().equals(\"a\" + \"b\")",
			"_input.LT(1).getText().equals(\"unterminated",
			"_input.LT(1).getText().equals(\"raw\nnewline\")",
			"_input.LT(1).getText().equals(\"raw\rcr\")",
			"_input.LT(1).getText().equals(\"bad\\xescape\")",
			"_input.LT(1).getText().equals(\"bad\\u0020escape\")",
			"_input.LT(1).getText().equals(\"trailing\\",
			"\"var\".equals(_input.LA(1))",
			"\"var\".equals(_input.LT(1).getType())",
			"\"var\".equals(_input.LT(1).getText()",
			"\"var\".equals(_input.LT(1).getText(1))",
			"\"var\".equals(_input.LT().getText())",
			"\"var\".notEquals(_input.LT(1).getText())",
			"\"var\" == _input.LT(1).getText()",
			"1 == _input.LT(1).getText().equals(\"a\")",
			"_input.LT(1).getLine() == 1",
			"_input.LT(1).getType(1) == 1",
			"_input.LT(1).getChannel(1) == 0",
			"_input.LT(1).getText(1).equals(\"a\")",
			"_input.LT(1).getText().equals(\"a\") == true",
			"_input.LT(1) == 1",
			"_input.LT() == 1",
			"_input.LA(1) == MyLexer.",
			"_input.LA(1) == MyLexer.123",
			"_input.LA(1) == MyLexer \\ .SEMI",
			"_input.LA(1) == MyLexer. \\ SEMI",
			"_input.LA(1) == MyLexer.UNKNOWN",
			"_input.LT(1).getChannel() == MyLexer.UNKNOWN",
			"_input.LA(1) == UNKNOWN"
		};
		for (String bad : rejectedWithMaps) {
			assertFalse("Expected rejection for: " + bad,
				PredicateAllowListMatcher.isAllowListed(bad, tokens, channels, qualifiers));
		}

		// Canonicalization: equivalence vs strict non-aliasing
		PredicateAllowListMatcher.SymbolResolver resolver = new PredicateAllowListMatcher.SymbolResolver() {
			@Override public Integer resolveToken(String q, String n) { return tokens.get(n); }
			@Override public Integer resolveChannel(String q, String n) { return q != null ? channels.get(n) : null; }
		};
		String cLa1 = PredicateAllowListMatcher.canonicalize("{ _input.LA(1) == SEMI }?", resolver);
		String cLa2 = PredicateAllowListMatcher.canonicalize("SEMI == _input.LA(+1)", resolver);
		String cLa3 = PredicateAllowListMatcher.canonicalize("/* c */ (MyLexer.SEMI == _input . LA ( 1 ))", resolver);
		String cLa4 = PredicateAllowListMatcher.canonicalize("_input.LA(1) == 42", resolver);
		assertEquals("LA(1)==42", cLa1);
		assertEquals(cLa1, cLa2);
		assertEquals(cLa1, cLa3);
		assertEquals(cLa1, cLa4);

		// LA vs LT.getType MUST stay distinct!
		String cLtt = PredicateAllowListMatcher.canonicalize("_input.LT(1).getType() == SEMI", resolver);
		assertEquals("LTT(1)==42", cLtt);
		assertNotEquals(cLa1, cLtt);

		// Channel constants merge across Token/Lexer/int forms
		assertEquals("LTC(1)==1", PredicateAllowListMatcher.canonicalize("_input.LT(1).getChannel() == Token.HIDDEN_CHANNEL", resolver));
		assertEquals("LTC(1)==1", PredicateAllowListMatcher.canonicalize("Lexer.HIDDEN == _input.LT(1).getChannel()", resolver));
		assertEquals("LTC(1)==0", PredicateAllowListMatcher.canonicalize("Lexer.DEFAULT_TOKEN_CHANNEL == _input.LT(1).getChannel()", resolver));
		assertEquals("LTC(1)==2", PredicateAllowListMatcher.canonicalize("MyLexer.COMMENTS == _input.LT(1).getChannel()", resolver));

		// getText().equals vs "lit".equals MUST stay distinct!
		String cLtxe = PredicateAllowListMatcher.canonicalize("_input.LT(1).getText().equals(\"var\")", resolver);
		String cEltx = PredicateAllowListMatcher.canonicalize("\"var\".equals(_input.LT(1).getText())", resolver);
		assertEquals("LTXE(1,3:var)", cLtxe);
		assertEquals("ELTX(1,3:var)", cEltx);
		assertNotEquals(cLtxe, cEltx);

		// Precedence / parenthesization preservation
		assertEquals("!(true||false)", PredicateAllowListMatcher.canonicalize("!(true || false)", resolver));
		assertEquals("(true||false)&&true", PredicateAllowListMatcher.canonicalize("(true || false) && true", resolver));
		assertEquals("true&&false||true", PredicateAllowListMatcher.canonicalize("(true && false) || true", resolver));
		assertEquals("true&&false&&true", PredicateAllowListMatcher.canonicalize("(true && false) && true", resolver));
		assertEquals("!true", PredicateAllowListMatcher.canonicalize("!(true)", resolver));
	}

	/** Sample generated-style Lexer exposing verified token + channel constants. */
	public static class SampleVerifiedLexer extends Lexer {
		public static final int A = 1;
		public static final int B = 2;
		public static final int COMMENTS = 2;
		public static int MUTABLE_CONST = 2;
		public static String[] channelNames = { "DEFAULT_TOKEN_CHANNEL", "HIDDEN", "COMMENTS" };

		public SampleVerifiedLexer(CharStream input) {
			super(input);
		}
		@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
		@Override public String getGrammarFileName() { return "SampleVerifiedLexer.g4"; }
		@Override public ATN getATN() { return new ATN(ATNType.LEXER, 2); }
		@Override public String[] getChannelNames() { return channelNames; }
	}

	/** Generated-style static Parser (declares sempred, getSempredText, getSerializedATN). */
	public static class GeneratedStyleParser extends Parser {
		public static final int A = 1;
		public static final int B = 2;
		private static final Vocabulary VOCAB = new VocabularyImpl(
			new String[] { null, "'a'", "'b'" },
			new String[] { null, "A", "B" });

		final ATN customAtn;
		final int[] calls;

		public GeneratedStyleParser(TokenStream input, ATN atn, int[] calls) {
			super(input);
			this.customAtn = atn;
			this.calls = calls;
		}
		@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public Vocabulary getVocabulary() { return VOCAB; }
		@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
		@Override public String getGrammarFileName() { return "GeneratedStyle.g4"; }
		@Override public String getSerializedATN() { return ""; }
		@Override public ATN getATN() { return customAtn; }
		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			calls[predIndex]++;
			if (predIndex == 0 || predIndex == 1) {
				return _input.LA(1) == A;
			}
			if (predIndex == 2) {
				return _input.LT(1).getChannel() == SampleVerifiedLexer.COMMENTS;
			}
			return _input.LT(1).getText().equals("a");
		}
		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			switch (predIndex) {
			case 0: return "{_input.LA(1) == A}?";
			case 1: return "{GeneratedStyleParser.A == _input.LA(1)}?";
			case 2: return "{_input.LT(1).getChannel() == SampleVerifiedLexer.COMMENTS}?";
			case 3: return "{_input.LT(1).getText().equals(\"a\")}?";
			default: return null;
			}
		}
	}

	/** Dedicated generated-style static subclass with its own ClassPredPolicy to test epoch CAS refresh before DYNAMIC. */
	public static final class EpochRefreshStyleParser extends GeneratedStyleParser {
		public EpochRefreshStyleParser(TokenStream input, ATN atn, int[] calls) {
			super(input, atn, calls);
		}
		@Override public String getSerializedATN() { return ""; }
		@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			return super.sempred(localctx, ruleIndex, predIndex);
		}
		@Override public String getSempredText(int ruleIndex, int predIndex) {
			return super.getSempredText(ruleIndex, predIndex);
		}
	}

	/** Subclass overriding sempred on the SAME shared ATN -> must bypass CSE & pure-CSE PredDecisionTree! */
	public static final class OverridingSempredSubParser extends GeneratedStyleParser {
		public OverridingSempredSubParser(TokenStream input, ATN atn, int[] calls) {
			super(input, atn, calls);
		}
		@Override
		public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
			calls[predIndex]++;
			// Deliberately return DIFFERENT values for predIndex 0 vs 1!
			return predIndex == 1;
		}
	}

	/** Subclass overriding getSempredText without overriding sempred -> must resolve to DISABLED! */
	public static final class OverridingTextSubParser extends GeneratedStyleParser {
		public OverridingTextSubParser(TokenStream input, ATN atn, int[] calls) {
			super(input, atn, calls);
		}
		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			return "{true}?";
		}
	}

	/** Subclass shadowing Recognizer.EOF with a mutable non-final int field -> must be rejected! */
	public static final class ShadowedEofParser extends Parser {
		@SuppressWarnings("hiding")
		public int EOF = 99;
		private final ATN atn;

		public ShadowedEofParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
		}
		@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override public String getGrammarFileName() { return "ShadowEof.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) { return true; }
		@Override public String getSempredText(int ruleIndex, int predIndex) {
			return predIndex == 0 ? "{_input.LA(1) == EOF}?" : "{_input.LT(1).getChannel() == SampleVerifiedLexer.MUTABLE_CONST}?";
		}
	}

	private static ATN buildTwoDecisionDuplicatePredAtn(boolean includeAction, boolean includeThirdNonPurePred) {
		// r0 : d0 (alt1: {p0}? A | alt2: {p1}? A) ;  r1 : d1 (alt1: {p1}? A | alt2: A) ;
		// Both p0 and p1 are canonically equivalent ({_input.LA(1) == A}? and {GeneratedStyleParser.A == _input.LA(1)}?)!
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0; r0Start.stopState = r0Stop;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1; r1Start.stopState = r1Stop;

		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState d0Alt1 = new BasicState(); d0Alt1.ruleIndex = 0;
		BasicState d0Alt1After = new BasicState(); d0Alt1After.ruleIndex = 0;
		BasicState d0Alt2 = new BasicState(); d0Alt2.ruleIndex = 0;
		BasicState d0Alt2After = new BasicState(); d0Alt2After.ruleIndex = 0;
		BasicState d0ActionAfter = new BasicState(); d0ActionAfter.ruleIndex = 0;

		BasicBlockStartState d1 = new BasicBlockStartState(); d1.ruleIndex = 1;
		BlockEndState d1End = new BlockEndState(); d1End.ruleIndex = 1; d1.endState = d1End;
		BasicState d1Alt1 = new BasicState(); d1Alt1.ruleIndex = 1;
		BasicState d1Alt1After = new BasicState(); d1Alt1After.ruleIndex = 1;
		BasicState d1Alt2 = new BasicState(); d1Alt2.ruleIndex = 1;
		BasicState d1Alt3 = new BasicState(); d1Alt3.ruleIndex = 1;
		BasicState d1Alt3After = new BasicState(); d1Alt3After.ruleIndex = 1;

		for (ATNState s : new ATNState[] {
			r0Start, r0Stop, r1Start, r1Stop,
			d0, d0End, d0Alt1, d0Alt1After, d0Alt2, d0Alt2After, d0ActionAfter,
			d1, d1End, d1Alt1, d1Alt1After, d1Alt2, d1Alt3, d1Alt3After
		}) {
			atn.addState(s);
		}
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		atn.defineDecisionState(d0);
		atn.defineDecisionState(d1);

		r0Start.addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(d0Alt1));
		d0.addTransition(new EpsilonTransition(d0Alt2));
		d0Alt1.addTransition(new PredicateTransition(d0Alt1After, 0, 0, false));
		if (includeAction) {
			d0Alt1After.addTransition(new ActionTransition(d0ActionAfter, 0, 0, false));
			d0ActionAfter.addTransition(new AtomTransition(d0End, 1));
		}
		else {
			d0Alt1After.addTransition(new AtomTransition(d0End, 1));
		}
		d0Alt2.addTransition(new PredicateTransition(d0Alt2After, 0, 1, false));
		d0Alt2After.addTransition(new AtomTransition(d0End, 1));
		d0End.addTransition(new EpsilonTransition(r0Stop));

		r1Start.addTransition(new EpsilonTransition(d1));
		d1.addTransition(new EpsilonTransition(d1Alt1));
		d1.addTransition(new EpsilonTransition(d1Alt2));
		d1Alt1.addTransition(new PredicateTransition(d1Alt1After, 1, 1, false));
		d1Alt1After.addTransition(new AtomTransition(d1End, 1));
		d1Alt2.addTransition(new AtomTransition(d1End, 1));
		if (includeThirdNonPurePred) {
			d1.addTransition(new EpsilonTransition(d1Alt3));
			d1Alt3.addTransition(new PredicateTransition(d1Alt3After, 1, 4, false));
			d1Alt3After.addTransition(new AtomTransition(d1End, 2));
		}
		d1End.addTransition(new EpsilonTransition(r1Stop));

		for (ATNState s : atn.states) {
			if (s != null) {
				s.freezeOptimizedTransitions();
			}
		}
		atn.freezeStatesSnapshot();
		atn.ensureLl1Dense(atn.getNumberOfDecisions());
		atn.buildAndPublishStaticSummary();
		return atn;
	}

	@Test
	public void testCanonicalCseSharedAtnOverrideIsolationAndShadowedFields() {
		ATN sharedAtn = buildTwoDecisionDuplicatePredAtn(false, false);

		// 1. Base generated-style parser merges p0 and p1 in PredDecisionTree AND cross-decision cache!
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		int[] baseCalls = new int[5];
		GeneratedStyleParser baseParser = new GeneratedStyleParser(stream, sharedAtn, baseCalls);
		ParserATNSimulator baseSim = new ParserATNSimulator(baseParser, sharedAtn);
		baseSim.setPredictionMode(PredictionMode.SLL);
		baseParser.setInterpreter(baseSim);

		// Decision 0 has alt1:{p0}?, alt2:{p1}? (same canonical ID -> 1 call total!)
		assertEquals(1, baseSim.adaptivePredict(stream, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, baseCalls[0] + baseCalls[1]);
		// Decision 1 at the EXACT SAME tokenIndex=0 checks p1 (same canonical ID!) -> Cross-decision HIT (0 new calls!)
		assertEquals(1, baseSim.adaptivePredict(stream, 1, ParserRuleContext.emptyContext()));
		assertEquals("Cross-decision cache must reuse canonical result across d0 and d1 at tokenIndex=0",
			1, baseCalls[0] + baseCalls[1]);

		// Verify PredDecisionTree compiled on d0's accept state has usesPureCse() == true
		DFAState d0Target = sharedAtn.decisionToDFA[0].s0.get().getTarget(1);
		assertNotNull(d0Target);
		assertNotNull(d0Target.getPredTree());
		assertTrue(d0Target.getPredTree().usesPureCse());

		// 2. Subclass overriding sempred on the EXACT SAME shared ATN & warm DFAState must bypass pure-CSE tree!
		CommonTokenStream subStream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
		int[] subCalls = new int[5];
		OverridingSempredSubParser subParser = new OverridingSempredSubParser(subStream, sharedAtn, subCalls);
		ParserATNSimulator subSim = new ParserATNSimulator(subParser, sharedAtn);
		subSim.setPredictionMode(PredictionMode.SLL);
		subParser.setInterpreter(subSim);
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED,
			PredicateCseSupport.resolveForSimulator(subSim, subStream));
		// Subclass returns false for p0 and true for p1 -> MUST predict alt 2 (not alt 1!)
		assertEquals(2, subSim.adaptivePredict(subStream, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, subCalls[0]);
		assertEquals(1, subCalls[1]);
		// tryFastSll on subclass must ALSO bypass usesPureCse tree and return alt 2!
		assertEquals(2, subSim.tryFastSll(subStream, 0));

		// 3. Subclass overriding getSempredText without overriding sempred -> DISABLED
		OverridingTextSubParser textSub = new OverridingTextSubParser(subStream, sharedAtn, new int[5]);
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED, PredicateCseSupport.resolveForRecognizer(textSub));

		// 4. ParserInterpreter -> DISABLED
		ParserInterpreter interp = new ParserInterpreter("P.g4", GeneratedStyleParser.VOCAB,
			Arrays.asList("r0", "r1"), sharedAtn, subStream);
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED, PredicateCseSupport.resolveForRecognizer(interp));
		assertNull(PredicateCseSupport.canonicalizeForRecognizer(interp, new SemanticContext.Predicate(0, 0, false)));

		// 5. Shadowed non-final EOF field and mutable Lexer field MUST be rejected at runtime!
		ShadowedEofParser shadowParser = new ShadowedEofParser(subStream, sharedAtn);
		assertFalse(PredicateAllowListMatcher.isAllowListed(shadowParser, new SemanticContext.Predicate(0, 0, false)));
		assertFalse(PredicateAllowListMatcher.isAllowListed(shadowParser, new SemanticContext.Predicate(0, 1, false)));

		// 6. Verified Lexer channel constant SampleVerifiedLexer.COMMENTS resolves cleanly
		SampleVerifiedLexer verifiedLex = new SampleVerifiedLexer(CharStreams.fromString("a"));
		CommonTokenStream lexStream = new CommonTokenStream(verifiedLex);
		GeneratedStyleParser lexBackedParser = new GeneratedStyleParser(lexStream, sharedAtn, new int[5]);
		assertTrue(PredicateAllowListMatcher.isAllowListed(lexBackedParser, new SemanticContext.Predicate(0, 2, false)));
		assertTrue(PredicateAllowListMatcher.isAllowListed(lexBackedParser, new SemanticContext.Predicate(0, 3, false)));
		assertEquals("LTC(1)==2", PredicateCseSupport.canonicalizeForRecognizer(
			lexBackedParser, new SemanticContext.Predicate(0, 2, false)));

		// 7. Standalone resolveForRecognizer, null parser/ATN, ClassPredPolicy CachedEntry hit + DYNAMIC transition,
		//    and top-level Class.forName Lexer resolution (token + static channelNames + non-Lexer rejection)
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED, PredicateCseSupport.resolveForRecognizer(null));
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED,
			PredicateCseSupport.resolveForSimulator(new ParserATNSimulator(sharedAtn), subStream));
		assertEquals(PredDecisionTree.EVAL_BAIL,
			ParserPredicateSupport.evalPredTreeFast(new ParserATNSimulator(sharedAtn), d0Target.getPredTree(), subStream, null, false));
		GeneratedStyleParser nullAtnParser = new GeneratedStyleParser(subStream, null, new int[5]);
		assertSame(PredicateCseSupport.PredicateCseTable.DISABLED, PredicateCseSupport.resolveForRecognizer(nullAtnParser));
		// Eligible resolveForRecognizer with attached Lexer hits ClassPredPolicy CachedEntry, refreshes on
		// atn.invalidateClosureTables() via CAS without poisoning to DYNAMIC, and falls back to O(1)
		// per-simulator localCseTable caching after a different Lexer triggers DYNAMIC!
		EpochRefreshStyleParser epochParser = new EpochRefreshStyleParser(lexStream, sharedAtn, new int[5]);
		PredicateCseSupport.PredicateCseTable ep1 = PredicateCseSupport.resolveForRecognizer(epochParser);
		PredicateCseSupport.PredicateCseTable ep2 = PredicateCseSupport.resolveForRecognizer(epochParser);
		assertTrue(ep1.hasPurePreds);
		assertSame("ClassPredPolicy CachedEntry must hit on identical ATN/epoch/lexer", ep1, ep2);
		sharedAtn.invalidateClosureTables();
		PredicateCseSupport.PredicateCseTable ep3 = PredicateCseSupport.resolveForRecognizer(epochParser);
		PredicateCseSupport.PredicateCseTable ep4 = PredicateCseSupport.resolveForRecognizer(epochParser);
		assertNotSame("invalidateClosureTables() must refresh CachedEntry", ep1, ep3);
		assertSame("CAS-refreshed CachedEntry must remain cached without poisoning to DYNAMIC", ep3, ep4);

		PredicateCseSupport.PredicateCseTable tLex1 = PredicateCseSupport.resolveForRecognizer(lexBackedParser);
		PredicateCseSupport.PredicateCseTable tLex1Again = PredicateCseSupport.resolveForRecognizer(lexBackedParser);
		assertTrue(tLex1.hasPurePreds);
		assertNotNull(tLex1Again);
		CommonTokenStream topLexStream = new CommonTokenStream(new F12TopLevelTestLexer(CharStreams.fromString("a")));
		GeneratedStyleParser topLexParser = new GeneratedStyleParser(topLexStream, sharedAtn, new int[5]);
		assertTrue(PredicateCseSupport.resolveForRecognizer(topLexParser).hasPurePreds);
		// GeneratedStyleParser ClassPredPolicy is now DYNAMIC; verify resolveForSimulator caches in sim.scratch (0 rebuilds)!
		ParserATNSimulator dynSim = new ParserATNSimulator(topLexParser, sharedAtn);
		PredicateCseSupport.PredicateCseTable dyn1 = PredicateCseSupport.resolveForSimulator(dynSim, topLexStream);
		PredicateCseSupport.PredicateCseTable dyn2 = PredicateCseSupport.resolveForSimulator(dynSim, topLexStream);
		assertSame("DYNAMIC ClassPredPolicy must reuse sim.scratch.localCseTable", dyn1, dyn2);
		sharedAtn.invalidateClosureTables();
		PredicateCseSupport.PredicateCseTable dyn3 = PredicateCseSupport.resolveForSimulator(dynSim, topLexStream);
		PredicateCseSupport.PredicateCseTable dyn4 = PredicateCseSupport.resolveForSimulator(dynSim, topLexStream);
		assertNotSame("invalidateClosureTables() must refresh sim.scratch.localCseTable", dyn2, dyn3);
		assertSame(dyn3, dyn4);
		PredicateCseSupport.PredicateCseTable dyn5 = PredicateCseSupport.resolveForSimulator(dynSim, lexStream);
		PredicateCseSupport.PredicateCseTable dyn6 = PredicateCseSupport.resolveForSimulator(dynSim, lexStream);
		assertNotSame("Changing Lexer class must refresh sim.scratch.localCseTable", dyn4, dyn5);
		assertSame(dyn5, dyn6);
		assertNull(PredicateCseSupport.canonicalizeForRecognizer(baseParser, new SemanticContext.Predicate(0, 0, true)));
		assertNull(PredicateCseSupport.canonicalizeForRecognizer(baseParser, new SemanticContext.Predicate(0, 99, false)));

		// Top-level Class.forName Lexer resolution WITHOUT attached Lexer (ListTokenSource):
		// resolves F12TopLevelTestLexer.A (token), F12TopLevelTestLexer.COMMENTS (static channelNames),
		// rejects F12TopLevelTestLexer.NOT_A_CHANNEL and non-Lexer class ATN.A!
		Parser topLevelRefParser = new Parser(subStream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "TopLexRef.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 2); } // 0 ATN predicates -> maxPredIndex < 0 + ad-hoc!
			@Override public boolean sempred(RuleContext l, int r, int p) { return true; }
			@Override public String getSempredText(int r, int p) {
				switch (p) {
				case 0: return "{_input.LA(1) == F12TopLevelTestLexer.A}?";
				case 1: return "{F12TopLevelTestLexer.A == _input.LA(1)}?";
				case 2: return "{_input.LT(1).getChannel() == F12TopLevelTestLexer.COMMENTS}?";
				case 3: return "{_input.LT(1).getChannel() == F12TopLevelTestLexer.NOT_A_CHANNEL}?";
				case 4: return "{_input.LA(1) == ATN.A}?";
				case 5: return "{_input.LT(1).getChannel() == ATN.COMMENTS}?";
				case 6: return "{_input.LA(1) == NoSuchClass.A}?";
				case 7: return "{_input.LA(1) == true}?";
				default: return null;
				}
			}
		};
		PredicateCseSupport.PredicateCseTable emptyAtnTbl = PredicateCseSupport.resolveForRecognizer(topLevelRefParser);
		assertFalse(emptyAtnTbl.hasPurePreds);
		assertEquals(0, emptyAtnTbl.canonicalIdFast(new SemanticContext.Predicate(0, 0, false)));
		int adHoc0 = emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 0, false));
		int adHoc1 = emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 1, false));
		int adHoc2 = emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 2, false));
		assertTrue(adHoc0 > 0);
		assertEquals("Ad-hoc duplicate canonical predicates must share canonical ID", adHoc0, adHoc1);
		assertTrue("Static channelNames on Class.forName Lexer must resolve", adHoc2 > 0);
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 3, false)));
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 4, false)));
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 5, false)));
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 6, false)));
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 7, false)));
		assertEquals(0, emptyAtnTbl.canonicalId(topLevelRefParser, new SemanticContext.Predicate(0, 0, true)));
	}

	@Test
	public void testPredicateCseTableRuleCollisionAndOverflowPredIndex() {
		// Build ATN where rule 0 and rule 1 BOTH use predIndex = 0 with DIFFERENT texts,
		// plus a huge predIndex = 5000 (>= 4096 dense limit).
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0s = new RuleStopState(); r0s.ruleIndex = 0; r0.stopState = r0s;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState r1s = new RuleStopState(); r1s.ruleIndex = 1; r1.stopState = r1s;
		BasicState a = new BasicState(); a.ruleIndex = 0;
		BasicState b = new BasicState(); b.ruleIndex = 1;
		BasicState c = new BasicState(); c.ruleIndex = 1;
		for (ATNState st : new ATNState[] { r0, r0s, r1, r1s, a, b, c }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { r0, r1 };
		atn.ruleToStopState = new RuleStopState[] { r0s, r1s };
		r0.addTransition(new PredicateTransition(a, 0, 0, false));
		a.addTransition(new EpsilonTransition(r0s));
		r1.addTransition(new PredicateTransition(b, 1, 0, false));
		b.addTransition(new PredicateTransition(c, 1, 5000, false));
		c.addTransition(new EpsilonTransition(r1s));

		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"))));
		Parser p = new Parser(stream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "Col.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext l, int ruleIndex, int predIndex) { return true; }
			@Override public String getSempredText(int ruleIndex, int predIndex) {
				if (ruleIndex == 0 && predIndex == 0) return "{_input.LA(1) == 1}?";
				if (ruleIndex == 1 && predIndex == 0) return "{_input.LA(1) == 2}?";
				if (ruleIndex == 1 && predIndex == 5000) return "{1 == _input.LA(1)}?";
				return null;
			}
		};
		PredicateCseSupport.PredicateCseTable tbl = PredicateCseSupport.buildTable(p, atn, null, null);
		int idR0P0 = tbl.applyAsInt(new SemanticContext.Predicate(0, 0, false));
		int idR1P0 = tbl.applyAsInt(new SemanticContext.Predicate(1, 0, false));
		int idR1P5000 = tbl.applyAsInt(new SemanticContext.Predicate(1, 5000, false));
		assertTrue(idR0P0 > 0);
		assertTrue(idR1P0 > 0);
		assertNotEquals("Same predIndex in different rules with different text must NOT alias", idR0P0, idR1P0);
		assertEquals("Overflow predIndex 5000 with equivalent text must share canonical ID with (0,0)", idR0P0, idR1P5000);
		assertEquals(0, tbl.applyAsInt(new SemanticContext.Predicate(0, 0, true))); // ctx-dependent
		assertEquals(0, tbl.applyAsInt(new SemanticContext.Predicate(9, 0, false))); // unseen rule on colliding predIndex
		assertEquals(0, tbl.applyAsInt(new SemanticContext.Predicate(0, 9999, false))); // out-of-range unseen
	}

	@Test
	public void testCrossDecisionPredCacheInvalidationGuardsAndNoExceptionCaching() {
		ATN atn = buildTwoDecisionDuplicatePredAtn(false, false);
		CommonToken tok0 = new CommonToken(1, "a");
		CommonToken tok1 = new CommonToken(1, "a");
		CommonTokenStream stream1 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(tok0, tok1)));
		int[] calls = new int[5];
		GeneratedStyleParser parser = new GeneratedStyleParser(stream1, atn, calls);
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		sim.setPredictionMode(PredictionMode.SLL);
		parser.setInterpreter(sim);

		// 1. Multi-decision hit at tokenIndex=0 (d0 -> d1 -> tryFastSll(d1))
		assertEquals(1, sim.adaptivePredict(stream1, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.adaptivePredict(stream1, 1, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.tryFastSll(stream1, 1));
		assertEquals(1, calls[0] + calls[1]);

		// 2. Advance tokenIndex 0 -> 1 invalidates cache
		stream1.consume();
		assertEquals(1, sim.adaptivePredict(stream1, 1, ParserRuleContext.emptyContext()));
		assertEquals(2, calls[0] + calls[1]);

		// 3. Swap TokenStream invalidates cache (even at index 0)
		CommonTokenStream stream2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		assertEquals(1, sim.adaptivePredict(stream2, 1, ParserRuleContext.emptyContext()));
		assertEquals(3, calls[0] + calls[1]);

		// 4. setTokenSource on SAME CommonTokenStream invalidates cache
		stream2.setTokenSource(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		stream2.LA(1);
		assertEquals(1, sim.adaptivePredict(stream2, 1, ParserRuleContext.emptyContext()));
		assertEquals(4, calls[0] + calls[1]);

		// 5. Same Lexer instance with new CharStream + setTokenSource(sameLexer) invalidates cache!
		SampleVerifiedLexer reusableLex = new SampleVerifiedLexer(CharStreams.fromString("a")) {
			private boolean first = true;
			@Override public void setInputStream(CharStream input) {
				super.setInputStream(input);
				first = true;
			}
			@Override public Token nextToken() {
				if (first) { first = false; return new CommonToken(1, "a"); }
				return new CommonToken(Token.EOF, "<EOF>");
			}
		};
		CommonTokenStream lexStream = new CommonTokenStream(reusableLex);
		lexStream.LA(1);
		assertEquals(1, sim.adaptivePredict(lexStream, 1, ParserRuleContext.emptyContext()));
		int beforeCharSwap = calls[0] + calls[1];
		reusableLex.setInputStream(CharStreams.fromString("b"));
		lexStream.setTokenSource(reusableLex);
		lexStream.LA(1);
		sim.adaptivePredict(lexStream, 1, ParserRuleContext.emptyContext());
		assertEquals("Swapping CharStream on same Lexer/CommonTokenStream must invalidate cache",
			beforeCharSwap + 1, calls[0] + calls[1]);

		// 6. sim.reset() invalidates cache
		CommonTokenStream stream3 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		assertEquals(1, sim.adaptivePredict(stream3, 0, ParserRuleContext.emptyContext()));
		int afterHit = calls[0] + calls[1];
		sim.reset();
		assertEquals(1, sim.adaptivePredict(stream3, 1, ParserRuleContext.emptyContext()));
		assertEquals(afterHit + 1, calls[0] + calls[1]);

		// 7. BufferedTokenStream exact class backed by fastTokens IS eligible; custom tokens list is NOT!
		BufferedTokenStream fastBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		assertTrue(fastBts._isFastBufferedTokens());
		assertEquals(1, sim.adaptivePredict(fastBts, 0, ParserRuleContext.emptyContext()));
		int afterBts0 = calls[0] + calls[1];
		assertEquals(1, sim.adaptivePredict(fastBts, 1, ParserRuleContext.emptyContext()));
		assertEquals("Fast BufferedTokenStream must hit cross-decision cache", afterBts0, calls[0] + calls[1]);

		BufferedTokenStream nonFastBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		// Subclass / replaced backing list check
		BufferedTokenStream subBts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a")))) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertFalse(subBts._isFastBufferedTokens());
		assertEquals(1, sim.adaptivePredict(subBts, 0, ParserRuleContext.emptyContext()));
		int afterSub0 = calls[0] + calls[1];
		assertEquals(1, sim.adaptivePredict(subBts, 1, ParserRuleContext.emptyContext()));
		assertEquals("Custom TokenStream subclass must bypass cross-decision cache", afterSub0 + 1, calls[0] + calls[1]);
		// Direct non-fast tokens on exact BufferedTokenStream (via reflection simulating subclass/mutation)
		nonFastBts.LA(1);
		assertNotNull(PredicateCseSupport.prepareCrossCache(sim, nonFastBts, PredicateCseSupport.resolveForSimulator(sim, nonFastBts)));

		// 8. Active ParseTreeListener disables cross-decision cache
		ParseTreeListener noopListener = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) {}
			@Override public void visitErrorNode(ErrorNode node) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {}
			@Override public void exitEveryRule(ParserRuleContext ctx) {}
		};
		parser.addParseListener(noopListener);
		int beforeListener = calls[0] + calls[1];
		assertEquals(1, sim.adaptivePredict(stream3, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, sim.adaptivePredict(stream3, 1, ParserRuleContext.emptyContext()));
		assertEquals("Active ParseTreeListener must disable cross-decision cache", beforeListener + 2, calls[0] + calls[1]);
		parser.removeParseListeners();

		// 9. Parser ATN with ActionTransition disables cross-decision cache
		ATN actionAtn = buildTwoDecisionDuplicatePredAtn(true, false);
		int[] actCalls = new int[5];
		CommonTokenStream actStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		GeneratedStyleParser actParser = new GeneratedStyleParser(actStream, actionAtn, actCalls);
		ParserATNSimulator actSim = new ParserATNSimulator(actParser, actionAtn);
		actSim.setPredictionMode(PredictionMode.SLL);
		actParser.setInterpreter(actSim);
		assertEquals(1, actSim.adaptivePredict(actStream, 0, ParserRuleContext.emptyContext()));
		assertEquals(1, actSim.adaptivePredict(actStream, 1, ParserRuleContext.emptyContext()));
		assertEquals("Parser ActionTransition must disable cross-decision cache", 2, actCalls[0] + actCalls[1]);

		// 10. reportAmbiguities = true, input == null, uninitialized stream (index == -1), non-base sim disable cache
		sim.reportAmbiguities = true;
		assertNull(PredicateCseSupport.prepareCrossCache(sim, stream3, PredicateCseSupport.resolveForSimulator(sim, stream3)));
		sim.reportAmbiguities = false;
		PredicateCseSupport.PredicateCseTable validCse = PredicateCseSupport.resolveForSimulator(sim, stream3);
		assertNull(PredicateCseSupport.prepareCrossCache(sim, null, validCse));
		CommonTokenStream uninitStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		assertEquals(-1, uninitStream.index());
		assertNull(PredicateCseSupport.prepareCrossCache(sim, uninitStream, validCse));
		// Fresh simulator with scratch == null exercises lazy scratch allocation in prepareCrossCache
		ParserATNSimulator freshSim = new ParserATNSimulator(parser, atn);
		stream3.LA(1);
		PredicateCseSupport.CrossDecisionPredCache freshCross = PredicateCseSupport.prepareCrossCache(freshSim, stream3, validCse);
		assertNotNull(freshCross);
		// Re-entrant CrossDecisionPredCache.evalUnmemoized, evalPureMemo & prepareCrossCache while evaluating == true
		final PredicateCseSupport.CrossDecisionPredCache[] crossRef = new PredicateCseSupport.CrossDecisionPredCache[1];
		final ParserATNSimulator[] reentSimRef = new ParserATNSimulator[1];
		final PredicateCseSupport.PredicateCseTable[] reentCseRef = new PredicateCseSupport.PredicateCseTable[1];
		final int[] reentCalls = new int[1];
		Parser reentParser = new Parser(stream3) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "ReentCross.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext l, int r, int p) {
				int callNo = ++reentCalls[0];
				if (callNo == 1) {
					assertTrue(crossRef[0].isEvaluating());
					assertNull("Re-entrant prepareCrossCache must bail while evaluating",
						PredicateCseSupport.prepareCrossCache(reentSimRef[0], stream3, reentCseRef[0]));
					assertEquals(-1, crossRef[0].lookup(1));
					crossRef[0].store(1, false); // ignored while evaluating == true
					assertTrue(crossRef[0].test(this, new SemanticContext.Predicate(0, 0, false)));
				}
				else if (callNo == 3) {
					assertTrue("evalPureMemo must guard pred.eval via cross.evalUnderGuard", crossRef[0].isEvaluating());
					ParserATNSimulator.PurePredicateMemo nestedMemo = new ParserATNSimulator.PurePredicateMemo();
					nestedMemo.bindCse(reentCseRef[0], crossRef[0]);
					assertTrue(ParserPredicateSupport.evalPureMemo(nestedMemo, this, new SemanticContext.Predicate(0, 0, false)));
				}
				return true;
			}
			@Override public String getSempredText(int r, int p) { return "{_input.LA(1) == 1}?"; }
		};
		ParserATNSimulator reentSim = new ParserATNSimulator(reentParser, atn);
		reentSimRef[0] = reentSim;
		PredicateCseSupport.PredicateCseTable reentCse = PredicateCseSupport.resolveForSimulator(reentSim, stream3);
		reentCseRef[0] = reentCse;
		crossRef[0] = PredicateCseSupport.prepareCrossCache(reentSim, stream3, reentCse);
		assertTrue(crossRef[0].test(reentParser, new SemanticContext.Predicate(0, 0, false)));
		assertEquals(2, reentCalls[0]);
		// Exercise evalPureMemo top-level evalUnderGuard + re-entrant cross.isEvaluating() bypass
		crossRef[0].invalidate();
		ParserATNSimulator.PurePredicateMemo topMemo = new ParserATNSimulator.PurePredicateMemo();
		topMemo.bindCse(reentCse, crossRef[0]);
		assertTrue(ParserPredicateSupport.evalPureMemo(topMemo, reentParser, new SemanticContext.Predicate(0, 0, false)));
		assertEquals(4, reentCalls[0]);
		assertFalse(crossRef[0].isEvaluating());
		// Epoch wraparound (-1 -> 0 -> reset to 1)
		try {
			java.lang.reflect.Field epochField = PredicateCseSupport.CrossDecisionPredCache.class.getDeclaredField("epoch");
			epochField.setAccessible(true);
			epochField.setInt(freshCross, -1);
			freshCross.invalidate();
			assertEquals(1, epochField.getInt(freshCross));
		}
		catch (Exception e) {
			throw new AssertionError(e);
		}

		// 11. Thrown exception (e.g., NPE on LT(0) == null) MUST NEVER be cached!
		ATN excAtn = buildTwoDecisionDuplicatePredAtn(false, false);
		final int[] npeCalls = new int[1];
		CommonTokenStream npeStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		Parser npeParser = new Parser(npeStream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "Npe.g4"; }
			@Override public ATN getATN() { return excAtn; }
			@Override public boolean sempred(RuleContext l, int r, int p) {
				npeCalls[0]++;
				return _input.LT(0).getType() == 1; // LT(0) is null -> NPE!
			}
			@Override public String getSempredText(int r, int p) {
				return "{_input.LT(0).getType() == 1}?";
			}
		};
		ParserATNSimulator npeSim = new ParserATNSimulator(npeParser, excAtn);
		npeSim.setPredictionMode(PredictionMode.SLL);
		npeParser.setInterpreter(npeSim);
		for (int attempt = 1; attempt <= 2; attempt++) {
			try {
				npeSim.adaptivePredict(npeStream, 0, ParserRuleContext.emptyContext());
				fail("Expected NullPointerException from LT(0).getType() on attempt " + attempt);
			}
			catch (NullPointerException expected) {
				assertEquals("Thrown exception must never be cached", attempt, npeCalls[0]);
			}
		}

		// 12. ATN with ANY non-allow-listed or ctx-dependent PredicateTransition disables cross-decision cache
		//     (protects against validating predicates mutating token/parser state outside adaptivePredict),
		//     while keeping intra-decision PurePredicateMemo/PredDecisionTree CSE active; direct
		//     CrossDecisionPredCache also invalidates on non-allow-listed, ctx-dependent, or cseTable swap!
		ATN mutAtn = buildTwoDecisionDuplicatePredAtn(false, true);
		final int[] mutCalls = new int[5];
		final CommonToken mutableTok = new CommonToken(1, "a");
		CommonTokenStream mutStream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(mutableTok, new CommonToken(2, "b"))));
		Parser mutParser = new Parser(mutStream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "Mut.g4"; }
			@Override public ATN getATN() { return mutAtn; }
			@Override public boolean sempred(RuleContext l, int r, int p) {
				mutCalls[p]++;
				if (p == 4) {
					mutableTok.setText("mutated");
					return true;
				}
				return _input.LT(1).getText().equals("a");
			}
			@Override public String getSempredText(int r, int p) {
				return (p == 0 || p == 1) ? "{_input.LT(1).getText().equals(\"a\")}?" : null;
			}
		};
		ParserATNSimulator mutSim = new ParserATNSimulator(mutParser, mutAtn);
		mutSim.setPredictionMode(PredictionMode.SLL);
		mutParser.setInterpreter(mutSim);
		PredicateCseSupport.PredicateCseTable mutCse = PredicateCseSupport.resolveForSimulator(mutSim, mutStream);
		mutStream.LA(1);
		assertTrue("Intra-decision pure CSE must stay active even when ATN has an impure predicate", mutCse.hasPurePreds);
		assertTrue("ATN containing a non-allow-listed predicate must mark hasImpurePreds=true", mutCse.hasImpurePreds);
		assertNull("ATN with non-allow-listed/validating predicate must disable cross-decision cache",
			PredicateCseSupport.prepareCrossCache(mutSim, mutStream, mutCse));

		// Also verify an isCtxDependent=true PredicateTransition disables cross-decision cache
		ATN ctxPredAtn = buildTwoDecisionDuplicatePredAtn(false, false);
		BasicState ctxSt = new BasicState(); ctxSt.ruleIndex = 1;
		ctxPredAtn.addState(ctxSt);
		ctxSt.addTransition(new PredicateTransition(ctxPredAtn.ruleToStopState[1], 1, 9, true));
		Parser ctxParser = new Parser(mutStream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
			@Override public String getGrammarFileName() { return "CtxPred.g4"; }
			@Override public ATN getATN() { return ctxPredAtn; }
			@Override public boolean sempred(RuleContext l, int r, int p) { return true; }
			@Override public String getSempredText(int r, int p) { return "{_input.LA(1) == 1}?"; }
		};
		ParserATNSimulator ctxSim = new ParserATNSimulator(ctxParser, ctxPredAtn);
		PredicateCseSupport.PredicateCseTable ctxCse = PredicateCseSupport.resolveForSimulator(ctxSim, mutStream);
		assertTrue(ctxCse.hasPurePreds);
		assertTrue("ATN containing a ctx-dependent predicate must mark hasImpurePreds=true", ctxCse.hasImpurePreds);
		assertNull("ATN with ctx-dependent predicate must disable cross-decision cache",
			PredicateCseSupport.prepareCrossCache(ctxSim, mutStream, ctxCse));

		// Direct CrossDecisionPredCache invalidation on cseTable swap, non-allow-listed pred, and ctx-dependent pred
		PredicateCseSupport.CrossDecisionPredCache directCross = new PredicateCseSupport.CrossDecisionPredCache();
		directCross.prepare(mutCse, mutStream, mutStream.getTokenSource(), null, mutStream.index());
		assertTrue(directCross.test(mutParser, new SemanticContext.Predicate(0, 0, false)));
		assertTrue(directCross.test(mutParser, new SemanticContext.Predicate(1, 1, false))); // cached hit!
		assertEquals(1, mutCalls[0] + mutCalls[1]);
		// Swapping PredicateCseTable instance invalidates cached canonical IDs
		PredicateCseSupport.PredicateCseTable mutCse2 = PredicateCseSupport.buildTable(mutParser, mutAtn, null, null);
		directCross.prepare(mutCse2, mutStream, mutStream.getTokenSource(), null, mutStream.index());
		assertTrue(directCross.test(mutParser, new SemanticContext.Predicate(0, 0, false)));
		assertEquals(2, mutCalls[0] + mutCalls[1]);
		// Running non-allow-listed pred (p=4) mutates token text AND invalidates cross cache!
		assertTrue(directCross.test(mutParser, new SemanticContext.Predicate(1, 4, false)));
		assertFalse("After non-allow-listed pred mutated token, pure pred must re-evaluate to false",
			directCross.test(mutParser, new SemanticContext.Predicate(0, 0, false)));
		assertEquals(3, mutCalls[0] + mutCalls[1]);
		// Running ctx-dependent pred also invalidates cross cache (and sees mutated token -> false)!
		assertFalse(directCross.test(mutParser, new SemanticContext.Predicate(0, 0, true)));
	}

	@Test
	public void testMaxIntPredIndexNoOverflowNullAdHocResolverGuardAndExpiredNullLexerRef() throws Exception {
		// 1. maxPredIndex == Integer.MAX_VALUE must clamp denseLen to 4096 without integer overflow
		ATN maxIdxAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState r0s = new RuleStopState(); r0s.ruleIndex = 0; r0.stopState = r0s;
		maxIdxAtn.addState(r0);
		maxIdxAtn.addState(r0s);
		maxIdxAtn.ruleToStartState = new RuleStartState[] { r0 };
		maxIdxAtn.ruleToStopState = new RuleStopState[] { r0s };
		r0.addTransition(new PredicateTransition(r0s, 0, Integer.MAX_VALUE, false));
		maxIdxAtn.freezeStatesSnapshot();

		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"))));
		Parser maxIdxParser = new Parser(stream) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "MaxPredIdx.g4"; }
			@Override public ATN getATN() { return maxIdxAtn; }
			@Override public boolean sempred(RuleContext l, int r, int p) { return true; }
			@Override public String getSempredText(int r, int p) {
				return (p == Integer.MAX_VALUE || p == 0) ? "{true}?" : null;
			}
		};
		PredicateCseSupport.PredicateCseTable maxTbl = PredicateCseSupport.buildTable(maxIdxParser, maxIdxAtn, null, null);
		assertTrue(maxTbl.hasPurePreds);
		SemanticContext.Predicate maxPred = new SemanticContext.Predicate(0, Integer.MAX_VALUE, false);
		assertEquals(1, maxTbl.canonicalIdFast(maxPred));
		assertEquals(1, maxTbl.canonicalId(maxIdxParser, maxPred));

		// 2. canonicalId with adHocResolver == null must NOT bypass the null guard when r != pred.ruleIndex && r != RULE_UNSEEN
		PredicateCseSupport.PredicateCseTable noResolverTbl = new PredicateCseSupport.PredicateCseTable(
			true, false, false,
			new int[] { 7 },
			new int[] { 0 },
			null, null, null, 7);
		assertEquals(7, noResolverTbl.canonicalId(maxIdxParser, new SemanticContext.Predicate(0, 0, false)));
		assertEquals("null adHocResolver must return 0 even when getSempredText returns allow-listed '{true}?'",
			0, noResolverTbl.canonicalId(maxIdxParser, new SemanticContext.Predicate(1, 0, false)));

		// 3. CachedEntry.isExpired() with hasLexer == true and lexerClassRef == null must return true without NPE
		Class<?> entryCls = Class.forName("org.antlr.v4.runtime.atn.PredicateCseSupport$CachedEntry");
		java.lang.reflect.Constructor<?> ctor = entryCls.getDeclaredConstructor(
			ATN.class, int.class, Class.class, PredicateCseSupport.PredicateCseTable.class);
		ctor.setAccessible(true);
		Object entry = ctor.newInstance(maxIdxAtn, maxIdxAtn.structuralEpoch(), SampleVerifiedLexer.class, maxTbl);
		java.lang.reflect.Field lexRefField = entryCls.getDeclaredField("lexerClassRef");
		lexRefField.setAccessible(true);
		lexRefField.set(entry, null);
		java.lang.reflect.Method isExpired = entryCls.getDeclaredMethod("isExpired");
		isExpired.setAccessible(true);
		assertEquals(Boolean.TRUE, isExpired.invoke(entry));
	}
}
