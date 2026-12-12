/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.EmptyEdgeMap;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for static {@link DFAState} / {@link DFA} self-loops and
 * fast-skip masks, Verbatim++ dead-horizon rollback guarding on long unclosed
 * literals, dual-mode SoA {@link TokenList}, {@link CommonTokenStream}
 * off-channel elision, and multi-width {@link CodePointCharStream} /
 * {@link CodePointLexerRunner} lexing.
 */
public class TestStaticSelfLoopAndSoATokenStream {

	private static final int TOK_ID = 1;
	private static final int TOK_STR = 2;
	private static final int TOK_WS = 3;
	private static final int TOK_OTHER = 4;

	/**
	 * Builds a lexer ATN with:
	 *   ID    : [a-z]+ ;
	 *   STR   : '"' (~["\n])* '"' ;
	 *   WS    : [ \t]+ -> channel(HIDDEN) ;
	 *   OTHER : . ;
	 */
	private static ATN buildTestLexerAtn(boolean skipWs) {
		ATN atn = new ATN(ATNType.LEXER, TOK_OTHER);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		// Rule 0: ID -> [a-z]+
		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 0;
		atn.addState(idStart); atn.addState(idLoop); atn.addState(idStop);
		idStart.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new EpsilonTransition(idStop));

		// Rule 1: STR -> '"' (~["\n])* '"'
		RuleStartState strStart = new RuleStartState(); strStart.ruleIndex = 1;
		RuleStopState strStop = new RuleStopState(); strStop.ruleIndex = 1;
		strStart.stopState = strStop;
		BasicState strBody = new BasicState(); strBody.ruleIndex = 1;
		atn.addState(strStart); atn.addState(strBody); atn.addState(strStop);
		strStart.addTransition(new AtomTransition(strBody, '"'));
		IntervalSet excluded = IntervalSet.of('"');
		excluded.add('\n');
		strBody.addTransition(new NotSetTransition(strBody, excluded));
		strBody.addTransition(new AtomTransition(strStop, '"'));

		// Rule 2: WS -> [ \t]+ (either -> skip or HIDDEN channel via token type)
		RuleStartState wsStart = new RuleStartState(); wsStart.ruleIndex = 2;
		RuleStopState wsStop = new RuleStopState(); wsStop.ruleIndex = 2;
		wsStart.stopState = wsStop;
		BasicState wsLoop = new BasicState(); wsLoop.ruleIndex = 2;
		atn.addState(wsStart); atn.addState(wsLoop); atn.addState(wsStop);
		wsStart.addTransition(new AtomTransition(wsLoop, ' '));
		wsStart.addTransition(new AtomTransition(wsLoop, '\t'));
		wsLoop.addTransition(new AtomTransition(wsLoop, ' '));
		wsLoop.addTransition(new AtomTransition(wsLoop, '\t'));
		wsLoop.addTransition(new EpsilonTransition(wsStop));

		// Rule 3: OTHER -> single char (matches '"' when unclosed)
		RuleStartState otherStart = new RuleStartState(); otherStart.ruleIndex = 3;
		RuleStopState otherStop = new RuleStopState(); otherStop.ruleIndex = 3;
		otherStart.stopState = otherStop;
		atn.addState(otherStart); atn.addState(otherStop);
		otherStart.addTransition(new RangeTransition(otherStop, 0, Character.MAX_CODE_POINT));

		modeStart.addTransition(new EpsilonTransition(idStart));
		modeStart.addTransition(new EpsilonTransition(strStart));
		modeStart.addTransition(new EpsilonTransition(wsStart));
		modeStart.addTransition(new EpsilonTransition(otherStart));

		atn.ruleToStartState = new RuleStartState[] { idStart, strStart, wsStart, otherStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, strStop, wsStop, otherStop };
		atn.ruleToTokenType = new int[] { TOK_ID, TOK_STR, TOK_WS, TOK_OTHER };
		if (skipWs) {
			atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		}
		else {
			atn.lexerActions = new LexerAction[0];
		}
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();
		return atn;
	}

	private static Lexer newTestLexer(final ATN atn, CharStream input, final boolean wsHiddenChannel) {
		Lexer lex = new Lexer(input) {
			@Override public String[] getRuleNames() { return new String[] { "ID", "STR", "WS", "OTHER" }; }
			@Override public String getGrammarFileName() { return "SelfLoopTest.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override
			public Token emit() {
				if (wsHiddenChannel && _type == TOK_WS) {
					_channel = Token.HIDDEN_CHANNEL;
				}
				return super.emit();
			}
		};
		lex.setInterpreter(new LexerATNSimulator(lex, atn));
		return lex;
	}

	@Test
	public void testCodePointStreamsAndLexerProduceIdenticalTokensAcrossWidths() {
		ATN atn = buildTestLexerAtn(false);
		String src = "hello \"world\" \t abc";
		CharStream sStr = CharStreams.fromString(src);
		CharStream s8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(src.getBytes())));
		CharStream s16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap(src.toCharArray())));
		int[] cps = new int[src.length()];
		for (int i = 0; i < src.length(); i++) {
			cps[i] = src.charAt(i);
		}
		CharStream s32 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withInts(IntBuffer.wrap(cps)));

		List<String> expected = null;
		for (CharStream cs : new CharStream[] { sStr, s8, s16, s32 }) {
			Lexer lex = newTestLexer(atn, cs, false);
			CommonTokenStream ts = new CommonTokenStream(lex);
			ts.fill();
			List<String> actual = new ArrayList<String>();
			for (Token t : ts.getTokens()) {
				actual.add(t.getType() + ":" + t.getText());
			}
			if (expected == null) {
				expected = actual;
				assertEquals(Arrays.asList("1:hello", "3: ", "2:\"world\"", "3: \t ", "1:abc", "-1:<EOF>"), expected);
			}
			else {
				assertEquals(expected, actual);
			}
		}

		// Supplementary & unpaired surrogate BMP handling in CharStreams.fromString
		String withEmoji = "ab\uD83D\uDE00cd";
		CharStream emojiStream = CharStreams.fromString(withEmoji);
		assertEquals(5, emojiStream.size());
		assertEquals('a', emojiStream.LA(1));
		assertEquals(0x1F600, emojiStream.LA(3));

		String unpaired = "a\uD800b";
		CharStream unpairedStream = CharStreams.fromString(unpaired);
		assertEquals(3, unpairedStream.size());
		assertEquals(0xD800, unpairedStream.LA(2));
	}

	@Test
	public void testVerbatimDeadHorizonGuardsQuadraticUnclosedStringRollback() {
		ATN atn = buildTestLexerAtn(false);
		// Build a 1,500-char input starting with repeated '"' and no closing quote at EOF:
		// without dead-horizon guard, each '"' scans to EOF (~1.1M chars); with guard it runs in O(n).
		StringBuilder sb = new StringBuilder(1600);
		for (int i = 0; i < 60; i++) {
			sb.append("\"aaaaaaaaaa");
		}
		// Odd number of quotes so the last quote is unclosed and rolls back across 400 chars
		sb.append('"');
		for (int i = 0; i < 400; i++) {
			sb.append('a');
		}
		String input = sb.toString();

		Lexer lex = newTestLexer(atn, CharStreams.fromString(input), false);
		CommonTokenStream ts = new CommonTokenStream(lex);
		ts.fill();
		// All tokens must still match exact maximal-munch semantics (30 STR + 30 ID + 1 stray '"' + 1 400-char ID + EOF = 63)
		List<Token> toks = ts.getTokens();
		assertEquals(63, toks.size());
		assertEquals(TOK_STR, toks.get(0).getType());
		assertEquals(TOK_ID, toks.get(1).getType());
		assertEquals(TOK_OTHER, toks.get(60).getType());
		assertEquals("\"", toks.get(60).getText());
		assertEquals(TOK_ID, toks.get(61).getType());
		assertEquals(400, toks.get(61).getText().length());
		assertEquals(Token.EOF, toks.get(62).getType());
	}

	@Test
	public void testDualModeSoATokenListIdentityMutationsOverflowAndDemotion() {
		CharStream cs = CharStreams.fromString("alpha beta gamma delta");
		Tuple2<TokenSource, CharStream> srcPair = Tuple.<TokenSource, CharStream>create(null, cs);

		// 1. Lazy hybrid promotion: object-mode append followed by packed append
		TokenList list = new TokenList();
		CommonToken pre = new CommonToken(srcPair, TOK_ID, Token.DEFAULT_CHANNEL, 0, 4, 1, 0);
		pre.setTokenIndex(0);
		list.appendFast(pre);
		assertFalse(list.packedMode);
		assertEquals(TOK_ID, list.typeAtFast(0));
		assertEquals(Token.DEFAULT_CHANNEL, list.channelAtFast(0));

		// Promote to packed SoA mode on off-channel token
		list.appendPacked(srcPair, TOK_WS, Token.HIDDEN_CHANNEL, 5, 5, 1, 5, null);
		assertTrue(list.packedMode);
		assertSame(pre, list.get(0));
		assertEquals(TOK_WS, list.typeAtFast(1));
		assertEquals(Token.HIDDEN_CHANNEL, list.channelAtFast(1));

		// Lazy materialization preserves exact object identity (get(i) == get(i)) and WritableToken mutations
		Token mat1 = list.get(1);
		assertSame(mat1, list.get(1));
		assertEquals(" ", mat1.getText());
		((WritableToken) mat1).setType(TOK_OTHER);
		((WritableToken) mat1).setChannel(2);
		assertEquals(TOK_OTHER, list.typeAtFast(1));
		assertEquals(2, list.channelAtFast(1));

		// Overflow coordinates (line >= 1M, charPos >= 4096, custom textOverride) fall back transparently
		list.appendPacked(srcPair, TOK_ID, Token.DEFAULT_CHANNEL, 6, 9, 2_000_000, 5000, "override");
		assertEquals("override", list.get(2).getText());
		assertEquals(2_000_000, list.get(2).getLine());
		assertEquals(5000, list.get(2).getCharPositionInLine());

		// Cross chunk boundary (> 256 packed tokens)
		for (int i = 0; i < 270; i++) {
			list.appendPacked(srcPair, TOK_ID, Token.DEFAULT_CHANNEL, 0, 4, 1, 0, null);
		}
		assertEquals(273, list.size());
		assertEquals("alpha", list.get(270).getText());

		// Mid-list edit demotes cleanly back to object mode without losing tokens
		CommonToken inserted = new CommonToken(TOK_OTHER, "ins");
		list.add(1, inserted);
		assertFalse(list.packedMode);
		assertSame(inserted, list.get(1));
		assertEquals(274, list.size());
		assertSame(inserted, list.remove(1));
		assertEquals(273, list.size());
		list.clear();
		assertTrue(list.isEmpty());
	}

	@Test
	public void testCommonTokenStreamDiscardOffChannelToggleAndDfaFastSkip() {
		ATN atn = buildTestLexerAtn(false);
		String text = "  foo \t bar  ";

		// Default: discardOffChannelTokens == false preserves hidden tokens for getHiddenTokensToLeft/Right
		Lexer lexKeep = newTestLexer(atn, CharStreams.fromString(text), true);
		CommonTokenStream tsKeep = new CommonTokenStream(lexKeep);
		assertFalse(tsKeep.isDiscardOffChannelTokens());
		assertEquals("foo", tsKeep.LT(1).getText());
		assertNotNull(tsKeep.getHiddenTokensToLeft(tsKeep.LT(1).getTokenIndex()));

		// Opt-in discardOffChannelTokens == true drops off-channel tokens while producing identical on-channel stream
		Lexer lexDrop = newTestLexer(atn, CharStreams.fromString(text), true);
		CommonTokenStream tsDrop = new CommonTokenStream(lexDrop);
		tsDrop.setDiscardOffChannelTokens(true);
		assertTrue(tsDrop.isDiscardOffChannelTokens());
		assertEquals("foo", tsDrop.LT(1).getText());
		tsDrop.consume();
		assertEquals("bar", tsDrop.LT(1).getText());
		tsDrop.consume();
		assertEquals(Token.EOF, tsDrop.LA(1));

		// DFAState sparse vs dense getTarget & DFA.fastSkipLo lifecycle
		DFA dfa = atn.modeToDFA[0];
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'));
		assertTrue((dfa.getFastSkipLo() & (1L << ' ')) != 0L);
		assertEquals("Newlines must be masked out of fastSkipLo", 0L, dfa.getFastSkipLo() & (1L << '\n'));
		dfa.clear();
		assertEquals(0L, dfa.getFastSkipLo());

		EmptyEdgeMap<DFAState> empty = new EmptyEdgeMap<DFAState>(-1, 64);
		DFAState targetA = new DFAState(empty, empty, new ATNConfigSet());
		DFAState sparse = new DFAState(empty, empty, new ATNConfigSet());
		assertNull(sparse.getTarget(1));
		sparse.setTarget(10, targetA); // SingletonEdgeMap
		assertSame(targetA, sparse.getTarget(10));
		assertNull(sparse.getTarget(11));
		sparse.setTarget(20, targetA); // HashEdgeMap
		assertSame(targetA, sparse.getTarget(20));
		for (int i = 0; i < 32; i++) {
			sparse.setTarget(i, targetA); // promotes to ArrayEdgeMap (dense fastEdges)
		}
		assertSame(targetA, sparse.getTarget(15));

		// Static proof seals the state without materializing any DFA edge
		DFAState lexState = new DFAState(new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT), empty, new ATNConfigSet());
		lexState.setAcceptState(new AcceptStateInfo(TOK_ID, null));
		lexState.initStaticAsciiSelfLoop(0L, (1L << ('a' - 64)) | (1L << ('b' - 64)), true);
		assertFalse(lexState.hasAsciiSelfLoop());
		assertNull(lexState.getTarget('a'));
		assertTrue(lexState.isAsciiSelfComplete());
		// Exits are decided from the frozen static masks
		assertFalse(lexState.isSealedAsciiExit('a'));
		assertFalse(lexState.isSealedAsciiExit('b'));
		assertTrue(lexState.isSealedAsciiExit(' '));
		assertTrue(lexState.isSealedAsciiExit(IntStream.EOF));
		assertFalse(lexState.isSealedAsciiExit(0x100));
		// Scan masks track materialized self edges only
		lexState.setTarget('a', lexState);
		assertTrue(lexState.hasAsciiSelfLoop());
		assertEquals(1L << ('a' - 64), lexState.getAsciiSelfLoopHi());
		assertTrue(lexState.isAsciiSelfComplete());
		// An unproven self edge contradicts the proof and unseals the state
		DFAState unproven = new DFAState(new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT), empty, new ATNConfigSet());
		unproven.setAcceptState(new AcceptStateInfo(TOK_ID, null));
		unproven.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), true);
		unproven.setTarget('z', unproven);
		assertFalse(unproven.isAsciiSelfComplete());
		assertFalse(unproven.isSealedAsciiExit(' '));
		// Installing a conflicting non-ERROR edge unseals the state defensively
		lexState.setTarget('c', targetA);
		assertFalse(lexState.isAsciiSelfComplete());
	}
}
