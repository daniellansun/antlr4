/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.LexerTestSupport.ActionFn;
import static org.antlr.v4.runtime.LexerTestSupport.AtnBuilder;
import static org.antlr.v4.runtime.LexerTestSupport.CustomWritableToken;
import static org.antlr.v4.runtime.LexerTestSupport.NonWritableToken;
import static org.antlr.v4.runtime.LexerTestSupport.TestLexer;
import static org.antlr.v4.runtime.LexerTestSupport.bytesStream;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@link CommonTokenStream}, covering channel filtering,
 * off-channel discard, negative channels, lookback, swapped lists, mid-token
 * input swaps, and multi-token SLL parser lookahead parity.
 */
public class TestCommonTokenStream {

	private static CommonToken ct(int type, int channel, String text, int index) {
		CommonToken t = new CommonToken(type, text);
		t.setChannel(channel);
		t.setTokenIndex(index);
		return t;
	}

	private static TokenSource sourceOf(Token... tokens) {
		return new ListTokenSource(Arrays.asList(tokens));
	}

	private static ATN buildIdWsAtn(int wsChannel, boolean customAction) {
		AtnBuilder b = new AtnBuilder()
			.actions(customAction ? new LexerCustomAction(1, 0) : new LexerChannelAction(wsChannel))
			.plusRange(1, 'a', 'z')
			.plus(2, IntervalSet.of(' '), 0);
		return b.build();
	}

	private static Lexer newSwapChannelLexer(String text, final int wsChannel, final String swapTo) {
		ATN atn = buildIdWsAtn(wsChannel, swapTo != null);
		final boolean[] swapped = { false };
		return new TestLexer(atn, CharStreams.fromString(text), swapTo == null ? null : new ActionFn() {
			@Override
			public void run(TestLexer lex, int ruleIndex, int actionIndex) {
				lex.setChannel(wsChannel);
				if (!swapped[0]) {
					swapped[0] = true;
					lex.setType(2);
					Token pre = lex.emit();
					lex.setInputStream(CharStreams.fromString(swapTo));
					lex.setType(2);
					lex.setChannel(wsChannel);
					lex.setToken(pre);
				}
			}
		}, null);
	}

	@Test
	public void testCommonTokenStreamCoreChannelFilteringDiscardAndLookback() {
		CommonTokenStream cts = new CommonTokenStream(sourceOf(
			ct(2, 1, " ", 0),
			ct(1, 0, "a", 1),
			ct(2, 1, " ", 2),
			ct(3, 2, "c", 3),
			ct(1, 0, "b", 4),
			ct(2, 1, " ", 5),
			ct(Token.EOF, 0, "<EOF>", 6)
		));
		assertFalse(cts.isDiscardOffChannelTokens());
		cts.setDiscardOffChannelTokens(true);
		assertTrue(cts.isDiscardOffChannelTokens());
		cts.setDiscardOffChannelTokens(false);
		assertFalse(cts.isDiscardOffChannelTokens());

		assertEquals("a", cts.LT(1).getText());
		assertEquals("b", cts.LT(2).getText());
		assertEquals(Token.EOF, cts.LA(3));
		assertNull(cts.LT(0));
		assertNull(cts.LT(-1));
		assertEquals(3, cts.getNumberOfOnChannelTokens());
		assertEquals(" a cb ", cts.getText());

		// Consume, stable LT(-1) until seek, lookback beyond start
		cts.consume();
		assertEquals("b", cts.LT(1).getText());
		assertEquals("a", cts.LT(-1).getText());
		assertEquals("a", cts.LB(1).getText());
		assertNull(cts.LB(2));
		assertNull(cts.LB(0));
		assertNull(cts.LB(5));
		cts.seek(1);
		assertEquals("a", cts.LT(1).getText());
		assertNull(cts.LT(-1));
		cts.seek(4);
		assertEquals("b", cts.LT(1).getText());
		cts.consume();
		assertEquals(Token.EOF, cts.LA(1));
		assertThrows(IllegalStateException.class, () -> cts.consume());

		// Custom channel constructor (channel=2) and single-EOF stream
		CommonTokenStream ch2 = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(3, 2, "c1", 1), ct(2, 1, " ", 2), ct(3, 2, "c2", 3), ct(Token.EOF, 0, "<EOF>", 4)
		), 2);
		assertEquals("c1", ch2.LT(1).getText());
		assertEquals("c2", ch2.LT(2).getText());
		assertEquals(Token.EOF, ch2.LA(3));

		final CommonTokenStream singleEof = new CommonTokenStream(sourceOf(ct(Token.EOF, 0, "<EOF>", 0)));
		assertEquals(Token.EOF, singleEof.LA(1));
		assertEquals(1, singleEof.getNumberOfOnChannelTokens());
		assertThrows(IllegalStateException.class, () -> singleEof.consume());

		// LB hitting i <= 0 across multiple leading hidden tokens
		CommonTokenStream ctsLb = new CommonTokenStream(sourceOf(
			ct(2, 1, " ", 0), ct(2, 1, " ", 1), ct(2, 1, " ", 2),
			ct(1, 0, "a", 3), ct(1, 0, "b", 4), ct(Token.EOF, 0, "<EOF>", 5)
		));
		ctsLb.fill();
		ctsLb.seek(4);
		assertNull(ctsLb.LB(3));

		// setTokenSource refreshes fastPackedLexer for both eligible AND ineligible Lexer subclasses (nextToken override)
		ATN idWs = buildIdWsAtn(Token.HIDDEN_CHANNEL, false);
		TestLexer ineligibleLex = new TestLexer(idWs, CharStreams.fromString("aa bb")) {
			@Override public Token nextToken() { return super.nextToken(); }
		};
		CommonTokenStream ctsInelig = new CommonTokenStream(ineligibleLex);
		assertEquals("aa", ctsInelig.LT(1).getText());
		ctsInelig.setTokenSource(new TestLexer(idWs, CharStreams.fromString("cc dd")));
		assertEquals("cc", ctsInelig.LT(1).getText());

		// Negative channel routing (unpacked + packed)
		CommonTokenStream negUnpacked = new CommonTokenStream(sourceOf(
			ct(10, 0, "s0", 0), ct(20, -2, "n1", 1), ct(30, -3, "s3", 2), ct(40, -2, "n2", 3), ct(Token.EOF, 0, "<EOF>", 4)
		), -2);
		assertEquals(20, negUnpacked.LA(1));
		assertEquals(40, negUnpacked.LA(2));
		assertEquals(Token.EOF, negUnpacked.LA(3));
		negUnpacked.consume();
		assertEquals(40, negUnpacked.LA(1));
		assertEquals(20, negUnpacked.LA(-1));
		negUnpacked.seek(1);
		assertEquals(20, negUnpacked.LA(1));

		CommonTokenStream negPacked = new CommonTokenStream(newSwapChannelLexer("aa  bb", -2, null), -2);
		assertEquals(2, negPacked.LA(1));
		assertEquals(Token.EOF, negPacked.LA(2));
		assertEquals("  ", negPacked.LT(1).getText());
		negPacked.consume();
		assertEquals(Token.EOF, negPacked.LA(1));
		assertEquals(2, negPacked.LA(-1));
		negPacked.seek(1);
		assertEquals(2, negPacked.LA(1));

		// Zero-allocation cold LA on packed CommonTokenStream
		CommonTokenStream coldPacked = new CommonTokenStream(new TestLexer(idWs, CharStreams.fromString("aa bb cc")));
		assertEquals(1, coldPacked.LA(1));
		assertEquals(1, coldPacked.LA(2));
		assertEquals(1, coldPacked.LA(3));
		assertEquals(Token.EOF, coldPacked.LA(5));
		assertEquals(Token.EOF, coldPacked.LA(Integer.MAX_VALUE));
		assertNull(coldPacked.cachedLT1());
		coldPacked.seek(2);
		assertEquals(1, coldPacked.LA(-1));
		assertTrue(coldPacked.fastTokens.packedMode);
		for (int i = 0; i < coldPacked.fastTokens.size; i++) {
			assertNull(coldPacked.fastTokens.getExistingObject(i));
		}
	}

	@Test
	public void testCommonTokenStreamSwappedListSubclassesAndMidTokenInputSwaps() {
		// 1. Mid-token _input swap on off-channel WS (retain + discard, LA + LT paths)
		for (boolean disc : new boolean[] { false, true }) {
			CommonTokenStream s1 = new CommonTokenStream(newSwapChannelLexer(" aa", Token.HIDDEN_CHANNEL, "bb"));
			if (disc) s1.setDiscardOffChannelTokens(true);
			assertEquals(1, s1.LA(1));
			assertEquals("bb", s1.LT(1).getText());
			assertEquals(Token.EOF, s1.LA(2));

			CommonTokenStream s2 = new CommonTokenStream(newSwapChannelLexer(" aa", Token.HIDDEN_CHANNEL, "dd"));
			if (disc) s2.setDiscardOffChannelTokens(true);
			assertEquals("dd", s2.LT(1).getText());
			assertEquals(Token.EOF, s2.LA(2));
		}

		// 2. Swapped tokens ArrayList + no-EOF getNumberOfOnChannelTokens + subclass overrides
		List<Token> hiddenLead = Arrays.<Token>asList(
			ct(2, 1, " ", 0), ct(1, 0, "a", 1), ct(1, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)
		);
		CommonTokenStream ctsArr = new CommonTokenStream(new ListTokenSource(hiddenLead)) {
			{ this.tokens = new ArrayList<Token>(); }
		};
		assertEquals(1, ctsArr.LT(1).getType());
		ctsArr.cachedLT1 = null;
		ctsArr.p = 99;
		assertNotNull(ctsArr.ltOneSlow());

		CommonTokenStream ctsNoEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList())) {
			{
				this.tokens = new ArrayList<Token>(Arrays.<Token>asList(ct(1, 0, "a", 0), ct(2, 1, " ", 1)));
				this.fetchedEOF = true;
				this.p = 0;
			}
			@Override public void fill() {}
		};
		assertEquals(1, ctsNoEof.getNumberOfOnChannelTokens());

		// Subclass CommonTokenStream: ltCommonSlow, consume at EOF, LA override guard
		final CommonTokenStream ctsSub = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))) {};
		assertEquals(Token.EOF, ctsSub.LT(5).getType());
		assertEquals(1, CommonTokenStreamCursor.ltCommonSlow(ctsSub, 1).getType());
		assertEquals(Token.EOF, CommonTokenStreamCursor.ltCommonSlow(ctsSub, 10).getType());
		ctsSub.consume();
		assertEquals(1, CommonTokenStreamCursor.ltCommonSlow(ctsSub, -1).getType());
		assertThrows(IllegalStateException.class, () -> ctsSub.consume());

		// LA subclass override disables fast path cleanly
		final int[] laCalls = { 0 };
		CommonTokenStream laSub = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(Token.EOF, 0, "<EOF>", 1))) {
			@Override public int LA(int i) {
				laCalls[0]++;
				return super.LA(i);
			}
		};
		assertEquals(1, laSub.LA(1));
		assertTrue(laCalls[0] >= 1);

		// Empty fetchedEOF CommonTokenStream bounds
		final CommonTokenStream ctsEmpty = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		ctsEmpty.fetchedEOF = true;
		ctsEmpty.p = 0;
		assertThrows(IndexOutOfBoundsException.class, () -> TokenStreamCursor.laSlow(ctsEmpty, 2));
		assertThrows(IndexOutOfBoundsException.class, () -> ctsEmpty.LT(1));
		ctsEmpty.p = -2;
		assertThrows(IndexOutOfBoundsException.class, () -> ctsEmpty.LT(1));

		// Cached + uncached EOF consume, ltCommonSlow(0/10), truncated trailing off-channel at fetchedEOF
		final CommonTokenStream ctsEof = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), ct(2, 0, "b", 1), ct(Token.EOF, 0, "<EOF>", 2)));
		ctsEof.fill();
		assertEquals(Token.EOF, ctsEof.LT(5).getType());
		ctsEof.consume();
		ctsEof.consume();
		assertThrows(IllegalStateException.class, () -> ctsEof.consume());
		ctsEof.seek(2);
		assertThrows(IllegalStateException.class, () -> ctsEof.consume());
		assertNull(CommonTokenStreamCursor.ltCommonSlow(ctsEof, 0));
		ctsEof.seek(0);
		assertEquals(Token.EOF, CommonTokenStreamCursor.ltCommonSlow(ctsEof, 10).getType());

		CommonToken offTail = ct(2, Token.HIDDEN_CHANNEL, "ws", 1);
		CommonTokenStream truncCts = new CommonTokenStream(sourceOf(ct(1, 0, "a", 0), offTail));
		truncCts.fastTokens.add(ct(1, 0, "a", 0));
		truncCts.fastTokens.add(offTail);
		truncCts.p = 0;
		truncCts.fetchedEOF = true;
		truncCts.cachedLT1 = truncCts.fastTokens.get(0);
		truncCts.consume();
		assertEquals(1, truncCts.index());

		// Non-packed frontier CommonToken + ReadOnlyToken + CustomWritableToken (retain & discard)
		CommonTokenStream hidImmEof = new CommonTokenStream(sourceOf(ct(Token.EOF, 0, "<EOF>", 0)), Token.HIDDEN_CHANNEL);
		assertEquals(Token.EOF, hidImmEof.LT(1).getType());

		CommonTokenStream fRet = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, "ws", 1), ct(3, 0, "b", 2), ct(Token.EOF, 1, "<EOF>", 3)
		));
		assertEquals(1, fRet.LT(1).getType());
		fRet.consume();
		assertEquals(3, fRet.LT(1).getType());
		fRet.consume();
		assertEquals(Token.EOF, fRet.LT(1).getType());

		CommonTokenStream fDiscEof = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, "ws", 1), ct(Token.EOF, 1, "<EOF>", 2)
		));
		fDiscEof.setDiscardOffChannelTokens(true);
		assertEquals(1, fDiscEof.LT(1).getType());
		fDiscEof.consume();
		assertEquals(Token.EOF, fDiscEof.LT(1).getType());
		assertEquals(2, fDiscEof.size());

		CommonTokenStream fDiscMatch = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), ct(2, 1, "ws", 1), ct(3, 0, "b", 2), ct(Token.EOF, 0, "<EOF>", 3)
		));
		fDiscMatch.setDiscardOffChannelTokens(true);
		assertEquals(1, fDiscMatch.LT(1).getType());
		fDiscMatch.consume();
		assertEquals(3, fDiscMatch.LT(1).getType());

		CommonTokenStream fCustRet = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), new NonWritableToken(2, 1, "rws", -1),
			new CustomWritableToken(3, 0, "wb"), new NonWritableToken(Token.EOF, 1, "<EOF>", -1)
		));
		assertEquals(1, fCustRet.LT(1).getType());
		fCustRet.consume();
		assertEquals(3, fCustRet.LT(1).getType());
		assertEquals(2, fCustRet.LT(1).getTokenIndex());
		fCustRet.consume();
		assertEquals(Token.EOF, fCustRet.LT(1).getType());

		CommonTokenStream fCustDisc = new CommonTokenStream(sourceOf(
			ct(1, 0, "a", 0), new CustomWritableToken(2, 1, "wws"), new CustomWritableToken(3, 0, "wb"),
			new NonWritableToken(4, 1, "rws2", -1), new NonWritableToken(Token.EOF, 0, "<EOF>", -1)
		));
		fCustDisc.setDiscardOffChannelTokens(true);
		assertEquals(1, fCustDisc.LT(1).getType());
		fCustDisc.consume();
		assertEquals(3, fCustDisc.LT(1).getType());
		fCustDisc.consume();
		assertEquals(Token.EOF, fCustDisc.LT(1).getType());
	}


	@Test
	public void testP1MultiTokenSllParserLookaheadParityAcrossStreamModes() {
		// 2-alt LL(3) parser ATN: alt 1 = (1, 1, 2) ; alt 2 = (1, 1, 3)
		final ATN pAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = ParserTestSupport.addState(pAtn, new RuleStartState(), 0);
		RuleStopState re = ParserTestSupport.addState(pAtn, new RuleStopState(), 0);
		rs.stopState = re;
		BasicBlockStartState dec = ParserTestSupport.addState(pAtn, new BasicBlockStartState(), 0);
		BlockEndState end = ParserTestSupport.addState(pAtn, new BlockEndState(), 0);
		dec.endState = end;
		BasicState a1a = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		BasicState a1b = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		BasicState a1c = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		BasicState a2a = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		BasicState a2b = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		BasicState a2c = ParserTestSupport.addState(pAtn, new BasicState(), 0);
		pAtn.defineDecisionState(dec);
		rs.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1a));
		dec.addTransition(new EpsilonTransition(a2a));
		a1a.addTransition(new AtomTransition(a1b, 1));
		a1b.addTransition(new AtomTransition(a1c, 1));
		a1c.addTransition(new AtomTransition(end, 2));
		a2a.addTransition(new AtomTransition(a2b, 1));
		a2b.addTransition(new AtomTransition(a2c, 1));
		a2c.addTransition(new AtomTransition(end, 3));
		end.addTransition(new EpsilonTransition(re));
		pAtn.ruleToStartState = new RuleStartState[] { rs };
		pAtn.ruleToStopState = new RuleStopState[] { re };
		pAtn.clearDFA();

		ATN lexAtn = new AtnBuilder().actions(new LexerChannelAction(Token.HIDDEN_CHANNEL))
			.atom(1, 'a').atom(2, 'b').atom(3, 'c').plus(4, IntervalSet.of(' '), 0).build();

		String[] inputs = { "a a b", "  a   a   c ", "a a b", "a a c" };
		int[] expectedAlts = { 1, 2, 1, 2 };

		for (int mode = 0; mode < 4; mode++) {
			for (int i = 0; i < inputs.length; i++) {
				TokenStream ts;
				if (mode == 0) {
					ts = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString(inputs[i])));
				}
				else if (mode == 1) {
					CommonTokenStream cts = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString(inputs[i])));
					cts.setDiscardOffChannelTokens(true);
					ts = cts;
				}
				else if (mode == 2) {
					CommonTokenStream cts = new CommonTokenStream(new TestLexer(lexAtn, bytesStream(inputs[i])));
					cts.fill();
					ts = cts;
				}
				else {
					List<Token> toks = new ArrayList<Token>();
					TestLexer l = new TestLexer(lexAtn, CharStreams.fromString(inputs[i]));
					for (Token t = l.nextToken(); ; t = l.nextToken()) {
						toks.add(t);
						if (t.getType() == Token.EOF) break;
					}
					ts = new CommonTokenStream(new ListTokenSource(toks));
				}
				Parser p = new Parser(ts) {
					{
						_interp = new ParserATNSimulator(this, pAtn);
						_interp.setPredictionMode(PredictionMode.SLL);
					}
					@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C" }; }
					@Override public String[] getRuleNames() { return new String[] { "r" }; }
					@Override public String getGrammarFileName() { return "P1.g4"; }
					@Override public ATN getATN() { return pAtn; }
				};
				assertEquals("mode=" + mode + " i=" + i, expectedAlts[i],
					p.getInterpreter().adaptivePredict(ts, 0, ParserRuleContext.emptyContext()));
			}
		}
	}

}
