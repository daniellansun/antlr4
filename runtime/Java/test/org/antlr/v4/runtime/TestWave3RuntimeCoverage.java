/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted Wave 3 runtime coverage tests for {@link Parser#_canDirectPrecSwitch},
 * {@link CodePointLexerRunner} extended leading skip / CRLF / buffered scanning,
 * {@link CodePointTokenBatcher}, {@link CommonTokenStream}, {@link TokenList},
 * {@link IntegerList#removeLast}, and {@link IntervalSet}.
 */
public class TestWave3RuntimeCoverage {

	private static final class DirectPrecTestParser extends Parser {
		DirectPrecTestParser(TokenStream input, ATN atn) {
			super(input);
			_interp = new ParserATNSimulator(this, atn);
		}

		boolean canDirectPrec() {
			return _canDirectPrecSwitch();
		}

		@Override public String[] getTokenNames() { return new String[0]; }
		@Override public String[] getRuleNames() { return new String[] { "r" }; }
		@Override public String getGrammarFileName() { return "DirectPrecTest.g4"; }
		@Override public ATN getATN() { return _interp.atn; }
	}

	private static ATN minimalParserAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		rs.ruleIndex = 0;
		stop.ruleIndex = 0;
		rs.stopState = stop;
		atn.addState(rs);
		atn.addState(stop);
		rs.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testParserCanDirectPrecSwitchAcrossHandlersAndInterpreterModes() {
		ATN atn = minimalParserAtn();
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		DirectPrecTestParser p = new DirectPrecTestParser(cts, atn);

		// DefaultErrorStrategy + default ParserATNSimulator -> eligible
		assertTrue(p.canDirectPrec());

		// BailErrorStrategy -> still eligible
		p.setErrorHandler(new BailErrorStrategy());
		assertTrue(p.canDirectPrec());

		// Subclass DefaultErrorStrategy (requires sync override) -> ineligible
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) { super.sync(recognizer); }
		});
		assertFalse(p.canDirectPrec());

		// Restore DefaultErrorStrategy, then directly mutate _errHandler -> ineligible
		p.setErrorHandler(new DefaultErrorStrategy());
		assertTrue(p.canDirectPrec());
		p._errHandler = new BailErrorStrategy();
		assertFalse(p.canDirectPrec());

		// Sync via setErrorHandler, then disable via ProfilingATNSimulator
		p.setErrorHandler(new DefaultErrorStrategy());
		assertTrue(p.canDirectPrec());
		p.setProfile(true);
		assertFalse(p.canDirectPrec());
		p.setProfile(false);
		assertTrue(p.canDirectPrec());

		// Individual simulator flag toggles
		ParserATNSimulator sim = p.getInterpreter();
		sim.optimize_ll1 = false;
		assertFalse(p.canDirectPrec());
		sim.optimize_ll1 = true;

		sim.always_try_local_context = false;
		assertFalse(p.canDirectPrec());
		sim.always_try_local_context = true;

		sim.force_global_context = true;
		assertFalse(p.canDirectPrec());
		sim.force_global_context = false;

		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse(p.canDirectPrec());
		sim.setPredictionMode(PredictionMode.LL);
		assertTrue(p.canDirectPrec());

		// Active ParseTreeListener disables direct precedence switch
		ParseTreeListener noop = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
			@Override public void enterEveryRule(ParserRuleContext ctx) { }
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		p.addParseListener(noop);
		assertFalse(p.canDirectPrec());
		p.removeParseListeners();
		assertTrue(p.canDirectPrec());
	}

	/**
	 * Builds a lexer ATN with:
	 *  - rule 0 (type 1): [a-z]+
	 *  - rule 1 (type 2): [0-9]+
	 *  - rule 2 (type 3): '('
	 *  - rule 3 (type 4): WS = skipSet+ -> skip (or channel(HIDDEN) when hidden=true)
	 */
	private static ATN buildExtendedSkipLexerAtn(IntervalSet skipSet, boolean hidden) {
		ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		// Rule 0: ID = [a-z]+
		RuleStartState r0 = addLexRule(atn, start, 0);
		BasicState idMid = addLexState(atn, 0);
		r0.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(r0.stopState));

		// Rule 1: NUM = [0-9]+
		RuleStartState r1 = addLexRule(atn, start, 1);
		BasicState numMid = addLexState(atn, 1);
		r1.addTransition(new RangeTransition(numMid, '0', '9'));
		numMid.addTransition(new RangeTransition(numMid, '0', '9'));
		numMid.addTransition(new EpsilonTransition(r1.stopState));

		// Rule 2: LPAREN = '('
		RuleStartState r2 = addLexRule(atn, start, 2);
		BasicState lpMid = addLexState(atn, 2);
		r2.addTransition(new AtomTransition(lpMid, '('));
		lpMid.addTransition(new EpsilonTransition(r2.stopState));

		// Rule 3: WS = skipSet+ -> skip / channel(HIDDEN)
		RuleStartState r3 = addLexRule(atn, start, 3);
		BasicState wsMid = addLexState(atn, 3);
		BasicState wsAct = addLexState(atn, 3);
		r3.addTransition(new SetTransition(wsMid, skipSet));
		wsMid.addTransition(new SetTransition(wsMid, skipSet));
		wsMid.addTransition(new ActionTransition(wsAct, 3, 0, false));
		wsAct.addTransition(new EpsilonTransition(r3.stopState));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3 };
		atn.ruleToStopState = new RuleStopState[] { r0.stopState, r1.stopState, r2.stopState, r3.stopState };
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		atn.lexerActions = new LexerAction[] {
			hidden ? new LexerChannelAction(Lexer.HIDDEN) : LexerSkipAction.INSTANCE
		};
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();
		return atn;
	}

	private static RuleStartState addLexRule(ATN atn, TokensStartState start, int idx) {
		RuleStartState rs = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		rs.ruleIndex = idx;
		stop.ruleIndex = idx;
		rs.stopState = stop;
		atn.addState(rs);
		atn.addState(stop);
		start.addTransition(new EpsilonTransition(rs));
		return rs;
	}

	private static BasicState addLexState(ATN atn, int idx) {
		BasicState s = new BasicState();
		s.ruleIndex = idx;
		atn.addState(s);
		return s;
	}

	@Test
	public void testCodePointLexerRunnerExtendedSkipStringAndBufferedWithCrlfAndAboveSpace() {
		// 1. Standard Java-like WS: [ \t\r\n]+ -> skip (crFree == false, crSelfLoops == true, aboveSpace == false)
		IntervalSet wsCrLf = IntervalSet.of(' ', ' ');
		wsCrLf.add('\t');
		wsCrLf.add('\r');
		wsCrLf.add('\n');
		ATN skipAtn = buildExtendedSkipLexerAtn(wsCrLf, false);
		String sample = " \r\n\r\n\t(\r42\n  abc\r\n";

		// String stream (execString)
		LexerInterpreter lexStr = new LexerInterpreter("Skip.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), skipAtn, CharStreams.fromString(sample));
		CommonTokenStream tsStr = new CommonTokenStream(lexStr);
		tsStr.fill();
		assertEquals(4, tsStr.size()); // '(', 42, abc, EOF
		assertEquals(3, tsStr.get(0).getType());
		assertEquals(2, tsStr.get(1).getType());
		assertEquals(1, tsStr.get(2).getType());

		// 8-bit buffered stream (execBuffered)
		byte[] latin1 = sample.getBytes(StandardCharsets.ISO_8859_1);
		CodePointBuffer buf8 = CodePointBuffer.withBytes(ByteBuffer.wrap(latin1));
		LexerInterpreter lexBuf = new LexerInterpreter("Skip.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), skipAtn, CodePointCharStream.fromBuffer(buf8));
		CommonTokenStream tsBuf = new CommonTokenStream(lexBuf);
		tsBuf.fill();
		assertEquals(4, tsBuf.size());
		assertEquals(tsStr.get(1).getLine(), tsBuf.get(1).getLine());
		assertEquals(tsStr.get(2).getLine(), tsBuf.get(2).getLine());

		// Trailing CR before EOF and non-ASCII after WS (exercises skipLeadingStringRun / scanLeadingBufferedRun bailouts)
		String edgeInput = " \r\n\u00e9";
		LexerInterpreter lexEdge = new LexerInterpreter("Skip.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), skipAtn, CharStreams.fromString(edgeInput));
		lexEdge.removeErrorListeners();
		assertEquals(Token.EOF, lexEdge.nextToken().getType());

		// 2. Skip set containing '#' (> 32, <= 63) -> exercises hasLeadingSkipAboveSpace() == true in maySkipExtended!
		IntervalSet hashSkip = IntervalSet.of(' ', ' ');
		hashSkip.add('#');
		hashSkip.add('\n');
		ATN hashAtn = buildExtendedSkipLexerAtn(hashSkip, false);
		String hashInput = "## \n( 123 #abc";
		LexerInterpreter lexHashStr = new LexerInterpreter("Hash.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), hashAtn, CharStreams.fromString(hashInput));
		CommonTokenStream tsHashStr = new CommonTokenStream(lexHashStr);
		tsHashStr.fill();
		assertEquals(4, tsHashStr.size());
		assertEquals(1, tsHashStr.get(2).getType());
		DFAState ds0 = hashAtn.modeToDFA[0].s0.get();
		assertNotNull(ds0);
		assertTrue(ds0.maySkipExtended('#', -1));
		assertTrue(ds0.maySkipExtended(' ', -1));

		// Also buffered 16-bit char stream with hashSkip
		CodePointBuffer buf16 = CodePointBuffer.withChars(CharBuffer.wrap(hashInput.toCharArray()));
		LexerInterpreter lexHashBuf = new LexerInterpreter("Hash.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), hashAtn, CodePointCharStream.fromBuffer(buf16));
		CommonTokenStream tsHashBuf = new CommonTokenStream(lexHashBuf);
		tsHashBuf.fill();
		assertEquals(4, tsHashBuf.size());

		// 3. Hidden channel with discardOffChannelTokens = true (keepChannel == 0) via nextOnChannelFrontier
		ATN hiddenAtn = buildExtendedSkipLexerAtn(wsCrLf, true);
		LexerInterpreter lexHid = new LexerInterpreter("Hid.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), hiddenAtn, CharStreams.fromString(" \r\n( 99 \n abc"));
		CommonTokenStream tsHid = new CommonTokenStream(lexHid);
		tsHid.setDiscardOffChannelTokens(true);
		assertEquals(3, tsHid.LA(1));
		tsHid.consume();
		assertEquals(2, tsHid.LA(1));
		tsHid.consume();
		assertEquals(1, tsHid.LA(1));
		tsHid.consume();
		assertEquals(Token.EOF, tsHid.LA(1));
	}

	@Test
	public void testIntegerListRemoveLastAndIntervalSetAndTokenList() {
		IntegerStack stack = new IntegerStack(4);
		stack.push(10);
		stack.push(20);
		assertEquals(20, stack.pop());
		assertEquals(10, stack.pop());
		try {
			stack.pop();
			fail("Expected IndexOutOfBoundsException");
		}
		catch (IndexOutOfBoundsException expected) {
			// expected
		}

		// IntervalSet.contains binary search & fast bitmask paths
		IntervalSet sparse = new IntervalSet();
		for (int i = 0; i < 40; i++) {
			sparse.add(i * 10);
		}
		assertTrue(sparse.contains(0));
		assertTrue(sparse.contains(390));
		assertFalse(sparse.contains(-1));
		assertFalse(sparse.contains(395));
		assertFalse(sparse.contains(1000));

		// TokenList.getFast on object mode
		TokenList tl = new TokenList();
		CommonToken t0 = new CommonToken(1, "a");
		tl.appendFast(t0);
		assertEquals(t0, tl.getFast(0));
		assertEquals(t0, tl.getObjectFast(0));
	}

	@Test
	public void testCommonTokenStreamNextOnChannelIndexAndTypeAndConsumeNonEof() {
		// Exercises CommonTokenStream.nextOnChannelIndexAndType on non-CommonToken, off-channel, and EOF
		Token custom = new Token() {
			@Override public String getText() { return "x"; }
			@Override public int getType() { return 1; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		CommonToken hidden = new CommonToken(2, " ");
		hidden.setChannel(Token.HIDDEN_CHANNEL);
		CommonToken tok2 = new CommonToken(3, "b");
		List<Token> toks = Arrays.<Token>asList(custom, hidden, tok2);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(toks));
		cts.fill();
		// index 0 -> next on channel is index 2 (type 3)
		long packed = cts.nextOnChannelIndexAndType(0);
		assertEquals(2, (int) (packed >>> 32));
		assertEquals(3, (int) packed);

		// index 2 -> next on channel is EOF (index 3, type -1)
		long packedEof = cts.nextOnChannelIndexAndType(2);
		assertEquals(3, (int) (packedEof >>> 32));
		assertEquals(Token.EOF, (int) packedEof);

		// consumeNonEOF slow path when cachedLT1 is cleared
		assertEquals(1, cts.LA(1));
		cts.cachedLT1 = null;
		cts.consumeNonEOF(custom);
		assertEquals(3, cts.LA(1));
		// Consuming across buffered CommonToken + EOF exercises advanceNonEOFBuffered
		cts.consumeNonEOF(tok2);
		assertEquals(Token.EOF, cts.LA(1));

		// Also exercise advanceNonEOFBuffered across a chunk boundary (> 256 tokens) and packed mode + frontier refill
		List<Token> many = new java.util.ArrayList<Token>(300);
		for (int i = 0; i < 260; i++) {
			CommonToken ct = new CommonToken(i == 259 ? 7 : 2, "x");
			if (i > 0 && i < 259) {
				ct.setChannel(Token.HIDDEN_CHANNEL);
			}
			many.add(ct);
		}
		CommonTokenStream bigCts = new CommonTokenStream(new ListTokenSource(many));
		bigCts.fill();
		Token first = bigCts.LT(1);
		bigCts.consumeNonEOF(first);
		assertEquals(7, bigCts.LA(1));

		// Custom non-CommonToken on-channel match inside advanceNonEOFBuffered + frontier refill without EOF
		final Token customOnCh = new Token() {
			@Override public String getText() { return "y"; }
			@Override public int getType() { return 9; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
			@Override public int getTokenIndex() { return 1; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		CommonTokenStream customCts = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(1, "a"), customOnCh)));
		customCts.fill();
		customCts.consumeNonEOF(customCts.LT(1));
		assertEquals(9, customCts.LA(1));

		// Packed-mode advanceNonEOFBuffered (buffered packed tokens + hidden run + frontier refill + EOF on frontier)
		ATN packAtn = buildExtendedSkipLexerAtn(IntervalSet.of(' ', ' '), true);
		LexerInterpreter packLex = new LexerInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), packAtn, CharStreams.fromString("a   b   c"));
		CommonTokenStream packCts = new CommonTokenStream(packLex);
		packCts.LA(2); // triggers packed buffering without fetching EOF
		Token firstPack = packCts.LT(1);
		packCts.consumeNonEOF(firstPack);
		assertEquals("b", packCts.LT(1).getText());
		packCts.consumeNonEOF(packCts.LT(1));
		assertEquals("c", packCts.LT(1).getText());
		packCts.consumeNonEOF(packCts.LT(1));
		assertEquals(Token.EOF, packCts.LA(1));

		// Buffered off-channel trailing whitespace followed by un-fetched EOF (hits frontier EOF in advanceNonEOFBuffered)
		LexerInterpreter eofLex = new LexerInterpreter("P.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), packAtn, CharStreams.fromString("a   "));
		CommonTokenStream eofCts = new CommonTokenStream(eofLex);
		eofCts.sync(1); // buffers 'a' (index 0) and hidden '   ' (index 1), leaving EOF un-fetched!
		Token aTok = eofCts.LT(1);
		eofCts.consumeNonEOF(aTok);
		assertEquals(Token.EOF, eofCts.LA(1));
	}
}
