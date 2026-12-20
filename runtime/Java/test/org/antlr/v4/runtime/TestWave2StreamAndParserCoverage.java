/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Tuple;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Package-private coverage tests for Wave 2 {@link TokenListSupport},
 * {@link TokenStreamCursor}, {@link CommonTokenStream}, {@link Parser},
 * {@link ParserDiagnostics}, and {@link IntegerStack} paths.
 */
public class TestWave2StreamAndParserCoverage {

	private static Lexer createTwoTokenLexer(String input) {
		final ATN atn = new ATN(ATNType.LEXER, 128);
		TokensStartState mode0 = new TokensStartState();
		atn.addState(mode0);
		atn.modeToStartState.add(mode0);

		RuleStartState rA = new RuleStartState();
		rA.ruleIndex = 0;
		RuleStopState rAStop = new RuleStopState();
		rAStop.ruleIndex = 0;
		rA.stopState = rAStop;

		RuleStartState rB = new RuleStartState();
		rB.ruleIndex = 1;
		RuleStopState rBStop = new RuleStopState();
		rBStop.ruleIndex = 1;
		rB.stopState = rBStop;

		atn.addState(rA);
		atn.addState(rAStop);
		atn.addState(rB);
		atn.addState(rBStop);
		atn.ruleToStartState = new RuleStartState[] { rA, rB };
		atn.ruleToStopState = new RuleStopState[] { rAStop, rBStop };
		atn.ruleToTokenType = new int[] { 1, 2 };

		mode0.addTransition(new EpsilonTransition(rA));
		mode0.addTransition(new EpsilonTransition(rB));
		rA.addTransition(new AtomTransition(rAStop, 'a'));
		rB.addTransition(new AtomTransition(rBStop, 'b'));
		atn.modeToDFA = new org.antlr.v4.runtime.dfa.DFA[] { new org.antlr.v4.runtime.dfa.DFA(mode0, 0) };

		Lexer lex = new Lexer(CharStreams.fromString(input)) {
			@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
			@Override public String getGrammarFileName() { return "AB.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE" }; }
			@Override @Deprecated
			public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, atn));
		return lex;
	}

	private static Parser createSimpleParser(TokenStream ts) {
		final ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		r0.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0.stopState = r0Stop;
		BasicState s1 = new BasicState();
		s1.ruleIndex = 0;
		atn.addState(r0);
		atn.addState(s1);
		atn.addState(r0Stop);
		r0.addTransition(new AtomTransition(s1, 1));
		s1.addTransition(new AtomTransition(r0Stop, 2));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { r0Stop };
		atn.decisionToDFA = new org.antlr.v4.runtime.dfa.DFA[0];

		Parser p = new Parser(ts) {
			@Override @Deprecated
			public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Simple.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		p.setInterpreter(new ParserATNSimulator(p, atn));
		return p;
	}

	@Test
	public void testTokenListSupportEmptyDemoteAndOversizedReset() {
		TokenList list = new TokenList();
		list.packedMode = true;
		// Empty-list demoteToObjectMode path
		TokenListSupport.demoteToObjectMode(list);
		assertFalse(list.packedMode);
		assertEquals(0, list.size);

		// Oversized packedMetaA directory (> MAX_REUSABLE_PACKED_DIR) shrinks on keepPage0 reset
		list.packedMode = true;
		list.packedMetaA = new long[TokenList.MAX_REUSABLE_PACKED_DIR + 4][];
		list.packedMetaA[0] = new long[TokenList.PACKED_SIZE];
		list.packedMetaB = new long[TokenList.MAX_REUSABLE_PACKED_DIR + 4][];
		list.chunkPackedBase = new int[TokenList.MAX_REUSABLE_PACKED_DIR + 4];
		TokenListSupport.resetPackedState(list, true);
		assertEquals(TokenList.MAX_REUSABLE_PACKED_DIR, list.packedMetaA.length);
		assertNull(list.chunkPackedBase);

		// Non-empty packed list demoteToObjectMode preserves materialized tokens
		list.appendPacked(Tuple.create(null, null), 1, Token.DEFAULT_CHANNEL, 0, 0, 1, 0, null);
		assertTrue(list.packedMode);
		TokenListSupport.demoteToObjectMode(list);
		assertFalse(list.packedMode);
		assertEquals(1, list.size);
		assertNotNull(list.getObjectFast(0));
	}

	@Test
	public void testTokenStreamCursorPackedLookaheadAndBufferedAdvance() {
		// Packed-mode LT(k) frontier loop (list.size == 0 -> packed append loop & EOF)
		CommonTokenStream ctsPacked = new CommonTokenStream(createTwoTokenLexer("aab"));
		Token t3 = ctsPacked.LT(3);
		assertEquals(2, t3.getType());
		Token tEof = ctsPacked.LT(5);
		assertEquals(Token.EOF, tEof.getType());

		// Packed-mode LT(k) directly from p == -1 (list.size == 0) via seek/LT(2)
		CommonTokenStream ctsPackedStart = new CommonTokenStream(createTwoTokenLexer("ab"));
		assertEquals(2, ctsPackedStart.LT(2).getType());
		// Also test packed LT(2) with off-channel filtering
		CommonTokenStream ctsPackedOff = new CommonTokenStream(createTwoTokenLexer("aab"), 99);
		assertEquals(Token.EOF, ctsPackedOff.LT(2).getType());

		// Discard-off-channel packed LT(k) path
		CommonTokenStream ctsDiscard = new CommonTokenStream(createTwoTokenLexer("ab"));
		ctsDiscard.setDiscardOffChannelTokens(true);
		assertEquals(2, ctsDiscard.LT(2).getType());

		// Packed-mode LT(>= 3) directly when list.packedMode is already true
		CommonTokenStream ctsPackedLook3 = new CommonTokenStream(createTwoTokenLexer("aab"));
		ctsPackedLook3.fastTokens.appendPacked(
			Tuple.create(ctsPackedLook3.tokenSource, ((Lexer) ctsPackedLook3.tokenSource).getInputStream()),
			1, Token.DEFAULT_CHANNEL, 0, 0, 1, 0, null);
		ctsPackedLook3.p = 0;
		assertTrue(ctsPackedLook3.fastTokens.packedMode);
		assertEquals(2, ctsPackedLook3.LT(4).getType());

		// Object-mode frontier advance followed by buffered advance & EOF
		CommonTokenStream ctsObj = new CommonTokenStream(createTwoTokenLexer("aab"));
		Token first = ctsObj.LT(1);
		assertEquals(1, first.getType());
		// pullNextMatchIndexFrontier in object mode (list.size > 0 && !packedMode)
		assertEquals(2, ctsObj.LA(3));
		// Look ahead so next < list.size triggers advanceNonEOFBuffered
		assertEquals(2, ctsObj.LT(3).getType());
		ctsObj.consume();
		assertEquals(1, ctsObj.LA(1));
		ctsObj.consume();
		assertEquals(2, ctsObj.LA(1));
		ctsObj.consume();
		assertEquals(Token.EOF, ctsObj.LA(1));

		// Mid-loop direct-packed eligibility flip via LexerCustomAction falls back safely to custom TokenFactory
		final TokenFactory customFactory = new CommonTokenFactory() {
			@Override
			public CommonToken create(org.antlr.v4.runtime.misc.Tuple2<? extends TokenSource, CharStream> source,
									  int type, String text, int channel, int start, int stop, int line, int charPositionInLine) {
				CommonToken tok = super.create(source, type, text, channel, start, stop, line, charPositionInLine);
				if (type == 2) {
					tok.setText("customB");
				}
				return tok;
			}
		};
		final ATN flipAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState fMode = new TokensStartState();
		flipAtn.addState(fMode);
		flipAtn.modeToStartState.add(fMode);
		RuleStartState fA = new RuleStartState();
		fA.ruleIndex = 0;
		RuleStopState fAStop = new RuleStopState();
		fAStop.ruleIndex = 0;
		fA.stopState = fAStop;
		BasicState fAAct = new BasicState();
		fAAct.ruleIndex = 0;
		RuleStartState fB = new RuleStartState();
		fB.ruleIndex = 1;
		RuleStopState fBStop = new RuleStopState();
		fBStop.ruleIndex = 1;
		fB.stopState = fBStop;
		flipAtn.addState(fA);
		flipAtn.addState(fAAct);
		flipAtn.addState(fAStop);
		flipAtn.addState(fB);
		flipAtn.addState(fBStop);
		flipAtn.ruleToStartState = new RuleStartState[] { fA, fB };
		flipAtn.ruleToStopState = new RuleStopState[] { fAStop, fBStop };
		flipAtn.ruleToTokenType = new int[] { 1, 2 };
		flipAtn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerCustomAction(0, 0)
		};
		fMode.addTransition(new EpsilonTransition(fA));
		fMode.addTransition(new EpsilonTransition(fB));
		fA.addTransition(new AtomTransition(fAAct, 'a'));
		fAAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(fAStop, 0, 0, false));
		fB.addTransition(new AtomTransition(fBStop, 'b'));
		flipAtn.modeToDFA = new org.antlr.v4.runtime.dfa.DFA[] { new org.antlr.v4.runtime.dfa.DFA(fMode, 0) };

		Lexer flippingLexer = new Lexer(CharStreams.fromString("aab")) {
			private int actionHits;
			@Override public String[] getRuleNames() { return new String[] { "A", "B" }; }
			@Override public String getGrammarFileName() { return "Flip.g4"; }
			@Override public ATN getATN() { return flipAtn; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
				if (++actionHits == 2) {
					setTokenFactory(customFactory);
				}
			}
		};
		flippingLexer.setInterpreter(new LexerATNSimulator(flippingLexer, flipAtn));
		CommonTokenStream flipStream = new CommonTokenStream(flippingLexer);
		assertEquals(1, flipStream.LT(1).getType());
		assertTrue(flippingLexer.isDirectPackedTokenEligible());
		// LT(3) enters ltForwardFast with eligibility=true, flips on token 2 ('a'), and falls back for token 3 ('b')
		assertEquals("customB", flipStream.LT(3).getText());
		assertFalse(flippingLexer.isDirectPackedTokenEligible());
	}

	@Test
	public void testParserFastHelpersSyncLaAndIntegerStackPeekOrDefault() {
		IntegerStack stack = new IntegerStack();
		assertEquals(-1, stack.peekOrDefault(-1));
		stack.push(7);
		assertEquals(7, stack.peekOrDefault(-1));

		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(1, "a"),
			new CommonToken(2, "b"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		Parser p = createSimpleParser(ts);
		ParserRuleContext root = new ParserRuleContext();
		p.enterRule(root, 0, 0);

		// _matchStar consumes both 'a' tokens via _input.LT(1)
		p._matchStar(0, 0, 0, 1);
		assertEquals(2, p._input.LA(1));

		// _matchOpt consumes 'b'
		p._matchOpt(1, 1, 2);
		assertEquals(Token.EOF, p._input.LA(1));

		// Nested rule enter/exit hits tryFastExit fast path
		ParserRuleContext child = new ParserRuleContext(root, 1);
		p.enterRule(child, 1, 0);
		p.exitRule();
		assertSame(root, p.getContext());

		// _syncLaSlow under BailErrorStrategy (no sync) and custom error handler
		CommonTokenStream ts2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"),
			new CommonToken(Token.EOF, "<EOF>")
		)));
		Parser p2 = createSimpleParser(ts2);
		p2.setErrorHandler(new BailErrorStrategy());
		assertEquals(1, p2._syncLa(0));

		p2.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) { /* custom override */ }
		});
		assertEquals(1, p2._syncLa(0));
	}
}
