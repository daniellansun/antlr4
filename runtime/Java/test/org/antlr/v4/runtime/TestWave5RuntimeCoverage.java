/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 5 runtime hot paths:
 * unified {@link TokenStreamCursor#advanceNonEOF},
 * {@link CodePointTokenBatcher#finishOnChannelFrontier},
 * {@link CodePointLexerRunner} single-loop extended skip/hidden pre-scanners,
 * {@link Parser#consume(Token)} tree-on/tree-off/listener dispatch,
 * {@link SmallChildList} exact-{@code Object[]} tail growth,
 * {@link Lexer} {@code ClassValue} fast-path flags,
 * {@link CodePointCharStream#fromString} package-private constructors, and
 * {@link IntervalSet#contains} fast-bit boundary wraparound + flat-bounds search.
 */
public class TestWave5RuntimeCoverage {

	private static final int T_ID = 1;
	private static final int T_WS = 2;

	private static ATN buildLexerAtn(boolean hiddenWs) {
		ATN atn = new ATN(ATNType.LEXER, 2);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[] { T_ID, T_WS };
		atn.lexerActions = new LexerAction[] {
			hiddenWs ? new LexerChannelAction(Lexer.HIDDEN) : LexerSkipAction.INSTANCE
		};

		TokensStartState modeStart = addState(atn, new TokensStartState());
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		RuleStartState r0 = newRule(atn, 0);
		PlusBlockStartState idBlk = addState(atn, new PlusBlockStartState());
		BlockEndState idEnd = addState(atn, new BlockEndState());
		PlusLoopbackState idLoop = addState(atn, new PlusLoopbackState());
		idBlk.endState = idEnd;
		idBlk.loopBackState = idLoop;
		atn.defineDecisionState(idLoop);
		r0.addTransition(new EpsilonTransition(idBlk));
		idBlk.addTransition(new RangeTransition(idEnd, 'a', 'z'));
		idEnd.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idBlk));
		idLoop.addTransition(new EpsilonTransition(r0.stopState));
		modeStart.addTransition(new EpsilonTransition(r0));

		RuleStartState r1 = newRule(atn, 1);
		PlusBlockStartState wsBlk = addState(atn, new PlusBlockStartState());
		BlockEndState wsEnd = addState(atn, new BlockEndState());
		PlusLoopbackState wsLoop = addState(atn, new PlusLoopbackState());
		BasicState wsAct = addState(atn, new BasicState());
		wsBlk.endState = wsEnd;
		wsBlk.loopBackState = wsLoop;
		atn.defineDecisionState(wsLoop);
		r1.addTransition(new EpsilonTransition(wsBlk));
		IntervalSet ws = IntervalSet.of(' ');
		ws.add('\t');
		ws.add('\r');
		ws.add('\n');
		wsBlk.addTransition(new SetTransition(wsEnd, ws));
		wsEnd.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsBlk));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsAct.addTransition(new ActionTransition(r1.stopState, 1, 0, false));
		modeStart.addTransition(new EpsilonTransition(r1));

		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
		return atn;
	}

	private static <T extends ATNState> T addState(ATN atn, T st) {
		st.atn = atn;
		st.stateNumber = atn.states.size();
		atn.addState(st);
		return st;
	}

	private static RuleStartState newRule(ATN atn, int ruleIndex) {
		RuleStartState start = addState(atn, new RuleStartState());
		RuleStopState stop = addState(atn, new RuleStopState());
		start.ruleIndex = ruleIndex;
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		atn.ruleToStartState[ruleIndex] = start;
		atn.ruleToStopState[ruleIndex] = stop;
		return start;
	}

	private static class TestLexer extends Lexer {
		private final ATN atn;

		TestLexer(ATN atn, CharStream input) {
			super(input);
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
			removeErrorListeners();
		}

		@Override
		public String[] getRuleNames() {
			return new String[] { "ID", "WS" };
		}

		@Override
		public String getGrammarFileName() {
			return "Wave5Test.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	@Test
	public void testAdvanceNonEofAndFinishOnChannelFrontierAllPaths() {
		ATN skipAtn = buildLexerAtn(false);
		// Streaming fast emit + CRLF/LF/bare-CR extended skip + EOF
		TestLexer lex = new TestLexer(skipAtn, CharStreams.fromString("alpha \r\n\t beta\rgamma\n"));
		CommonTokenStream cts = new CommonTokenStream(lex);
		assertEquals("alpha", cts.LT(1).getText());
		cts.consume();
		assertEquals("beta", cts.LT(1).getText());
		assertEquals(2, cts.LT(1).getLine());
		cts.consume();
		assertEquals("gamma", cts.LT(1).getText());
		assertEquals(3, cts.LT(1).getLine());
		cts.consume();
		assertEquals(Token.EOF, cts.LA(1));

		// Hidden channel keep vs discard through advanceNonEOF -> finishOnChannelFrontier
		ATN hiddenAtn = buildLexerAtn(true);
		TestLexer hKeep = new TestLexer(hiddenAtn, CharStreams.fromString("one \r\n two \n three  "));
		CommonTokenStream ctsKeep = new CommonTokenStream(hKeep);
		assertEquals("one", ctsKeep.LT(1).getText());
		ctsKeep.consume();
		assertEquals("two", ctsKeep.LT(1).getText());
		assertEquals(2, ctsKeep.LT(1).getLine());
		ctsKeep.consume();
		assertEquals("three", ctsKeep.LT(1).getText());
		assertEquals(3, ctsKeep.LT(1).getLine());
		ctsKeep.consume();
		assertEquals(Token.EOF, ctsKeep.LA(1));
		assertTrue("Keep-mode hidden tokens must remain buffered", ctsKeep.size() > 4);

		TestLexer hDiscard = new TestLexer(hiddenAtn, CharStreams.fromString("one \r\n two \r three\n"));
		CommonTokenStream ctsDiscard = new CommonTokenStream(hDiscard);
		ctsDiscard.setDiscardOffChannelTokens(true);
		assertEquals("one", ctsDiscard.LT(1).getText());
		ctsDiscard.consume();
		assertEquals("two", ctsDiscard.LT(1).getText());
		assertEquals(2, ctsDiscard.LT(1).getLine());
		ctsDiscard.consume();
		assertEquals("three", ctsDiscard.LT(1).getText());
		assertEquals(3, ctsDiscard.LT(1).getLine());
		ctsDiscard.consume();
		assertEquals(Token.EOF, ctsDiscard.LA(1));
		assertEquals("Discard mode keeps only on-channel tokens + EOF", 4, ctsDiscard.size());

		// Buffered 8-bit CodePointCharStream exercising skipLeadingBuffered (LF, CRLF, bare CR, EOF)
		byte[] rawBytes = "first\r\n  second\rthird\n   ".getBytes(StandardCharsets.ISO_8859_1);
		CodePointBuffer buf = CodePointBuffer.withBytes(ByteBuffer.wrap(rawBytes));
		CodePointCharStream cs8 = CodePointCharStream.fromBuffer(buf, "buf8");
		TestLexer lexBuf = new TestLexer(skipAtn, cs8);
		CommonTokenStream ctsBuf = new CommonTokenStream(lexBuf);
		assertEquals("first", ctsBuf.LT(1).getText());
		ctsBuf.consume();
		assertEquals("second", ctsBuf.LT(1).getText());
		assertEquals(2, ctsBuf.LT(1).getLine());
		ctsBuf.consume();
		assertEquals("third", ctsBuf.LT(1).getText());
		assertEquals(3, ctsBuf.LT(1).getLine());
		ctsBuf.consume();
		assertEquals(Token.EOF, ctsBuf.LA(1));

		// Buffered 8-bit hidden discard exercising skipLeadingBuffered hidden mask
		CodePointBuffer hBuf = CodePointBuffer.withBytes(ByteBuffer.wrap("aa \r\n bb \n ".getBytes(StandardCharsets.ISO_8859_1)));
		TestLexer lexBufH = new TestLexer(hiddenAtn, CodePointCharStream.fromBuffer(hBuf, "buf8h"));
		CommonTokenStream ctsBufH = new CommonTokenStream(lexBufH);
		ctsBufH.setDiscardOffChannelTokens(true);
		assertEquals("aa", ctsBufH.LT(1).getText());
		ctsBufH.consume();
		assertEquals("bb", ctsBufH.LT(1).getText());
		assertEquals(2, ctsBufH.LT(1).getLine());
		ctsBufH.consume();
		assertEquals(Token.EOF, ctsBufH.LA(1));

		// Buffered object-mode and replaced backing list paths in advanceNonEOF
		List<Token> customTokens = new ArrayList<Token>(Arrays.<Token>asList(
			new CommonToken(T_ID, "a"),
			new CommonToken(T_WS, " "),
			new CommonToken(T_ID, "b"),
			new CommonToken(Token.EOF, "<EOF>")));
		((CommonToken) customTokens.get(1)).setChannel(Lexer.HIDDEN);
		CommonTokenStream ctsObj = new CommonTokenStream(new ListTokenSource(customTokens));
		ctsObj.fill();
		ctsObj.seek(0);
		assertEquals("a", ctsObj.LT(1).getText());
		ctsObj.consume();
		assertEquals("b", ctsObj.LT(1).getText());
		ctsObj.consume();
		assertEquals(Token.EOF, ctsObj.LA(1));

		// Replaced backing tokens list forces consumeSuper() fallback
		CommonTokenStream ctsReplaced = new CommonTokenStream(new ListTokenSource(customTokens));
		ctsReplaced.tokens = new ArrayList<Token>(customTokens);
		ctsReplaced.fetchedEOF = true;
		ctsReplaced.p = 0;
		ctsReplaced.cachedLT1 = customTokens.get(0);
		ctsReplaced.consume();
		assertEquals("b", ctsReplaced.LT(1).getText());
	}

	@Test
	public void testParserConsumeTreeOnTreeOffListenersAndSmallChildListGrowth() {
		ATN pAtn = new ATN(ATNType.PARSER, 2);
		pAtn.ruleToStartState = new RuleStartState[1];
		pAtn.ruleToStopState = new RuleStopState[1];
		newRule(pAtn, 0);

		List<Token> toks = new ArrayList<Token>();
		for (int i = 0; i < 20; i++) {
			toks.add(new CommonToken(T_ID, "t" + i));
		}
		toks.add(new CommonToken(Token.EOF, "<EOF>"));

		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(toks));
		Parser parser = new Parser(stream) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { "", "ID", "WS" }; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return pAtn; }
		};
		parser.setInterpreter(new ParserATNSimulator(parser, pAtn));

		// 1. Tree ON without listeners: exercises raw token leaf + SmallChildList.growAndAdd (1 -> 12 -> 18)
		ParserRuleContext ctx = new ParserRuleContext();
		parser.enterRule(ctx, 0, 0);
		for (int i = 0; i < 18; i++) {
			Token consumed = parser.consume();
			assertEquals("t" + i, consumed.getText());
		}
		assertEquals(18, ctx.getChildCount());
		assertEquals("t0", ctx.getChild(0).getText());
		assertEquals("t17", ctx.getChild(17).getText());
		// Also test SmallChildList.ensureTailCapacity via addAll past initial capacity
		List<org.antlr.v4.runtime.tree.ParseTree> extra = new ArrayList<org.antlr.v4.runtime.tree.ParseTree>();
		for (int i = 0; i < 20; i++) {
			extra.add(new TerminalNodeImpl(new CommonToken(T_ID, "x" + i)));
		}
		assertTrue(ctx.children.addAll(extra));
		assertEquals(38, ctx.getChildCount());
		assertEquals("x19", ctx.getChild(37).getText());

		// 2. Tree OFF without listeners: must bypass consumeSlow completely
		CommonTokenStream streamOff = new CommonTokenStream(new ListTokenSource(toks));
		parser.setInputStream(streamOff);
		parser.setBuildParseTree(false);
		ParserRuleContext ctxOff = new ParserRuleContext();
		parser.enterRule(ctxOff, 0, 0);
		assertEquals("t0", parser.consume().getText());
		assertEquals("t1", parser.consume().getText());
		assertEquals(0, ctxOff.getChildCount());

		// 3. Tree OFF WITH listener: must still fire visitTerminal via consumeSlow
		final List<String> visited = new ArrayList<String>();
		parser.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { visited.add(node.getText()); }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext c) { }
			@Override public void exitEveryRule(ParserRuleContext c) { }
		});
		assertEquals("t2", parser.consume().getText());
		assertEquals(Collections.singletonList("t2"), visited);
	}

	@Test
	public void testLexerClassValueFastFlagsOverrides() {
		ATN atn = buildLexerAtn(false);
		TestLexer defaultLex = new TestLexer(atn, CharStreams.fromString("abc"));
		assertTrue(defaultLex.isDefaultSkipEligible());
		assertTrue(defaultLex.isDefaultChannelEligible());
		assertTrue(defaultLex.isDefaultPackedSubclass());
		assertTrue(defaultLex.isDirectPackedRuntimeReady());
		assertTrue(defaultLex.isFastHiddenChannelEligible());

		TestLexer customSkip = new TestLexer(atn, CharStreams.fromString("abc")) {
			@Override public void skip() { super.skip(); }
		};
		assertFalse(customSkip.isDefaultSkipEligible());
		assertTrue(customSkip.isDefaultChannelEligible());

		TestLexer customChannel = new TestLexer(atn, CharStreams.fromString("abc")) {
			@Override public void setChannel(int channel) { super.setChannel(channel); }
		};
		assertTrue(customChannel.isDefaultSkipEligible());
		assertFalse(customChannel.isDefaultChannelEligible());
		assertFalse(customChannel.isFastHiddenChannelEligible());

		TestLexer customEmit = new TestLexer(atn, CharStreams.fromString("abc")) {
			@Override public Token emit() { return super.emit(); }
		};
		assertFalse(customEmit.isDefaultPackedSubclass());
		assertFalse(customEmit.isDirectPackedTokenEligible());
	}

	@Test
	public void testCodePointCharStreamFromStringAndIntervalSetContainsBoundaries() {
		// CharStreams.fromString direct route + compact vs JDK 8 scan + BMP + surrogates
		CodePointCharStream s1 = CharStreams.fromString("hello world");
		assertEquals("hello world", s1.getText(0, 10));
		CodePointCharStream sCompact = CodePointCharStream.fromString("caf\u00e9", "bmp", true);
		assertEquals(4, sCompact.size());
		assertEquals('\u00e9', sCompact.LA(4));
		CodePointCharStream sJdk8 = CodePointCharStream.fromString("0123456789abcdef\u00e9", "bmp8", false);
		assertEquals(17, sJdk8.size());
		CodePointCharStream sSurr = CodePointCharStream.fromString("a\uD83D\uDE00b", "emoji", true);
		assertEquals(3, sSurr.size());
		assertEquals(0x1F600, sSurr.LA(2));
		CodePointCharStream sSurr8 = CodePointCharStream.fromString("01234567\uD83D\uDE00z", "emoji8", false);
		assertEquals(10, sSurr8.size());
		assertEquals(0x1F600, sSurr8.LA(9));

		// IntervalSet.contains fastBits wraparound & extreme int boundaries
		IntervalSet small = new IntervalSet();
		small.add(Token.EOF);
		small.add(0);
		small.add(511);
		small.setReadonly(true);
		assertTrue(small.contains(Token.EOF));
		assertTrue(small.contains(0));
		assertTrue(small.contains(511));
		assertFalse(small.contains(-2));
		assertFalse(small.contains(-3));
		assertFalse(small.contains(Integer.MIN_VALUE));
		assertFalse(small.contains(512));
		assertFalse(small.contains(Integer.MAX_VALUE - 1));
		assertFalse(small.contains(Integer.MAX_VALUE));

		// Mutable IntervalSet (containsIntervals fallback) + read-only wide flatBounds
		IntervalSet wide = new IntervalSet();
		wide.add(10, 20);
		wide.add(1000, 1010);
		wide.add(2000, 2010);
		wide.add(3000, 3010);
		assertTrue(wide.contains(1005));
		assertFalse(wide.contains(1500));
		wide.setReadonly(true);
		assertTrue(wide.contains(10));
		assertTrue(wide.contains(1000));
		assertTrue(wide.contains(2005));
		assertTrue(wide.contains(3010));
		assertFalse(wide.contains(999));
		assertFalse(wide.contains(1999));
		assertFalse(wide.contains(3011));
		assertFalse(wide.contains(Integer.MIN_VALUE));
		assertFalse(wide.contains(Integer.MAX_VALUE));

		// TokenList.appendPacked compact -> wide promotion branch coverage
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(
			new ListTokenSource(Collections.<Token>emptyList()), s1);
		TokenList tl = new TokenList();
		tl.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 0, 2, 1, 0, null);
		assertTrue(tl.isCompactPackedPage(0));
		tl.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 600_000, 600_003, 1, 0, null);
		assertFalse(tl.isCompactPackedPage(0));
		tl.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 3, 4, 1, 3, null);
		assertEquals(3, tl.size);
		assertEquals(600_000, tl.getFast(1).getStartIndex());
	}
}
