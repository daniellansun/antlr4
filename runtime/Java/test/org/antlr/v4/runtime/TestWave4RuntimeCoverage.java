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
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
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
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 4 runtime hot paths:
 * {@link TokenList#scanAndGetPackedOnChannel}, zero-delta streaming
 * {@code packedMode} demotion in {@link TokenListSupport#appendFastCold},
 * trailing-{@code SKIP} {@code HIT_EOF} handling in {@link CodePointLexerRunner},
 * consolidated {@link CodePointTokenBatcher#nextOnChannelFrontier}, and
 * early-exit binary search in {@link IntervalSet#contains}.
 */
public class TestWave4RuntimeCoverage {

	private static final int T_ID = 1;
	private static final int T_WS = 2;

	private static ATN buildSkipWhitespaceLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[] { T_ID, T_WS };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };

		TokensStartState modeStart = new TokensStartState();
		addState(atn, modeStart);
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		// Rule 0: ID = [a-z]+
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

		// Rule 1: WS = [ \t\r\n]+ -> skip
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

	private static final class SimpleSkipLexer extends Lexer {
		private final ATN atn;

		SimpleSkipLexer(ATN atn, CharStream input) {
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
			return "SimpleSkip.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	@Test
	public void testStreamingDemotionAfterLaBeforeLtAvoidsDeltaAllocation() {
		ATN atn = buildSkipWhitespaceLexerAtn();
		SimpleSkipLexer lexer = new SimpleSkipLexer(atn, CharStreams.fromString("alpha beta gamma\n"));
		CommonTokenStream cts = new CommonTokenStream(lexer);

		// LA(1) before LT(1) (as occurs when buildParseTree == false) enters packed mode on slot 0.
		assertEquals(T_ID, cts.LA(1));
		assertTrue(cts.fastTokens.packedMode);
		assertEquals(1, cts.fastTokens.size);

		// Materialize slot 0 via LT(1), then consume() to append token 1 as a CommonToken object.
		Token first = cts.LT(1);
		assertEquals("alpha", first.getText());
		cts.consume();

		// All chunk-0 packed slots were materialized -> TokenList demotes cleanly back to pure object mode.
		assertFalse("Streaming after LA(1)->LT(1)->consume() must demote back to pure object mode",
			cts.fastTokens.packedMode);
		assertFalse("Zero delta chunk should be allocated when demoting materialized chunk 0",
			cts.fastTokens.hasDeltaChunk(0));
		assertEquals("beta", cts.LT(1).getText());
		cts.consume();
		assertEquals("gamma", cts.LT(1).getText());
		cts.consume();
		assertEquals(Token.EOF, cts.LA(1));
	}

	@Test
	public void testStreamingDemotionPreservesUnmaterializedHiddenSlots() {
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(
			new ListTokenSource(Collections.<Token>emptyList()),
			CharStreams.fromString("  alpha beta"));
		TokenList list = new TokenList();
		// Slot 0: packed hidden (NOT materialized), Slot 1: packed default (materialized)
		list.appendPacked(src, T_WS, Lexer.HIDDEN, 0, 1, 1, 0, null);
		list.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 2, 6, 1, 2, null);
		Token tok1 = list.getFast(1);
		assertNotNull(tok1);
		assertNull(list.getExistingObject(0));

		// Appending an object token must NOT demote because slot 0 is still packed/unmaterialized.
		CommonToken obj2 = new CommonToken(src, T_ID, Token.DEFAULT_CHANNEL, 8, 11);
		obj2.index = 2;
		list.appendFast(obj2);
		assertTrue("Unmaterialized hidden slot 0 must stay in packedMode", list.packedMode);
		assertTrue("Mixed chunk with unmaterialized slot 0 must allocate delta chunk", list.hasDeltaChunk(0));
		assertEquals(Lexer.HIDDEN, list.channelAtFast(0));
		assertSame(tok1, list.getFast(1));
		assertSame(obj2, list.getFast(2));
	}

	@Test
	public void testAllChunkZeroMaterializedEdgeCases() {
		assertFalse(TokenListSupport.allChunkZeroMaterialized(null, 1));
		Token[][] emptyDir = new Token[4][];
		assertFalse(TokenListSupport.allChunkZeroMaterialized(emptyDir, 1));
		emptyDir[0] = new Token[TokenList.CHUNK_SIZE];
		assertFalse(TokenListSupport.allChunkZeroMaterialized(emptyDir, 1));
		emptyDir[0][0] = new CommonToken(T_ID, "a");
		assertTrue(TokenListSupport.allChunkZeroMaterialized(emptyDir, 1));
		assertFalse(TokenListSupport.allChunkZeroMaterialized(emptyDir, 2));
		emptyDir[0][1] = new CommonToken(T_ID, "b");
		assertTrue(TokenListSupport.allChunkZeroMaterialized(emptyDir, 2));
	}

	@Test
	public void testTrailingSkipWhitespaceBeforeEofProducesZeroDeltaChunks() {
		ATN atn = buildSkipWhitespaceLexerAtn();
		// Trailing "\r\n   \n" exercises SKIP hitting EOF inside CodePointLexerRunner.matchAndPrepare.
		SimpleSkipLexer lexer = new SimpleSkipLexer(atn, CharStreams.fromString("foo bar   \r\n  \n"));
		CommonTokenStream cts = new CommonTokenStream(lexer);
		cts.fill();

		assertEquals(3, cts.size());
		assertEquals("foo", cts.get(0).getText());
		assertEquals("bar", cts.get(1).getText());
		assertEquals(Token.EOF, cts.get(2).getType());
		assertTrue(cts.fastTokens.packedMode);
		assertFalse("Trailing SKIP->EOF must stay packed with zero delta chunks",
			cts.fastTokens.hasDeltaChunk(0));
	}

	@Test
	public void testScanAndGetPackedOnChannelCompactMixedWideAndCrossChunk() {
		CharStream cs = CharStreams.fromString("abcdefghijklmnopqrstuvwxyz");
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(
			new ListTokenSource(Collections.<Token>emptyList()), cs);
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()));
		TokenList list = cts.fastTokens;

		// Chunk 0: 254 hidden compact slots, slot 254 materialized hidden, slot 255 compact on-channel
		for (int i = 0; i < 255; i++) {
			list.appendPacked(src, T_WS, Lexer.HIDDEN, i & 15, i & 15, 1, i & 15, null);
		}
		list.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 0, 2, 1, 0, null);
		// Materialize slot 254 (hidden) so loop tests existing != null off-channel skip
		assertNotNull(list.getFast(254));
		// Materialize slot 2 (on-channel override) to test existing != null match
		CommonToken mat = new CommonToken(src, T_ID, Token.DEFAULT_CHANNEL, 3, 4);
		mat.index = 2;
		list.set(2, mat);

		Token hitMat = list.scanAndGetPackedOnChannel(cts, 0, list.size, Token.DEFAULT_CHANNEL);
		assertSame(mat, hitMat);
		assertEquals(2, cts.p);

		// Scan past slot 2 across compact packed hidden slots to slot 255
		Token hitPacked = list.scanAndGetPackedOnChannel(cts, 3, list.size, Token.DEFAULT_CHANNEL);
		assertNotNull(hitPacked);
		assertEquals(255, cts.p);
		assertEquals("abc", hitPacked.getText());
		assertSame(hitPacked, list.getExistingObject(255));

		// No match in hidden-only range returns null
		assertNull(list.scanAndGetPackedOnChannel(cts, 3, 255, Token.DEFAULT_CHANNEL));

		// Chunk 1: cross-chunk scan into wide packed page (start >= 1 << 19)
		list.appendPacked(src, T_WS, Lexer.HIDDEN, 600_000, 600_001, 1, 0, null);
		list.appendPacked(src, T_ID, Token.DEFAULT_CHANNEL, 600_002, 600_005, 1, 2, null);
		assertFalse(list.isCompactPackedPage(1));
		Token hitWide = list.scanAndGetPackedOnChannel(cts, 254, list.size, Token.DEFAULT_CHANNEL);
		assertEquals(255, cts.p);
		assertSame(hitPacked, hitWide);
		Token hitChunk1Wide = list.scanAndGetPackedOnChannel(cts, 256, list.size, Token.DEFAULT_CHANNEL);
		assertNotNull(hitChunk1Wide);
		assertEquals(257, cts.p);
		assertEquals(600_002, hitChunk1Wide.getStartIndex());
	}

	@Test
	public void testIntervalSetContainsSlowEarlyExitBinarySearch() {
		IntervalSet set = new IntervalSet();
		set.add('$', '$');
		set.add('0', '9');
		set.add('A', 'Z');
		set.add('_', '_');
		set.add('a', 'z');
		set.add(0x00C0, 0x00D6);
		set.add(0x00D8, 0x00F6);
		set.add(0x00F8, 0x02FF);
		set.add(0x0370, 0x037D);
		set.add(0x4E00, 0x9FFF);
		set.setReadonly(true);

		// ASCII hits & misses
		assertTrue(set.contains('a'));
		assertTrue(set.contains('$'));
		assertFalse(set.contains(' '));
		// Non-ASCII flatBounds early-exit hits (first, middle, last intervals) and boundary misses
		assertTrue(set.contains(0x00C0));
		assertTrue(set.contains(0x00E9));
		assertTrue(set.contains(0x0200));
		assertTrue(set.contains(0x0370));
		assertTrue(set.contains(0x4E2D));
		assertTrue(set.contains(0x9FFF));
		assertFalse(set.contains(0x0080));
		assertFalse(set.contains(0x00D7));
		assertFalse(set.contains(0x00F7));
		assertFalse(set.contains(0x03B1));
		assertFalse(set.contains(0xA000));
		assertFalse(set.contains(-1));
	}
}
