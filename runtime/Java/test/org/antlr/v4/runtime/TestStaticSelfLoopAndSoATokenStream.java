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
 * fast-skip masks, long maximal-munch rollback parity, dual-mode SoA
 * {@link TokenList}, {@link CommonTokenStream} off-channel elision, and
 * multi-width {@link CodePointCharStream} / {@link CodePointLexerRunner} lexing.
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
		// Build a 1,500-char input with repeated quoted strings followed by an unclosed '"' at EOF
		// that rolls back across 400 chars; dead-horizon early break is disabled (P0.7) so maximal-munch
		// tokenization stays exact and fastStringReady remains true.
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
		assertTrue("fastStringReady must remain true after long rollback", lex.getInterpreter().isFastStringReady());
		assertFalse(lex.getInterpreter().hasDeadHorizonState());
		assertEquals(0, lex.getInterpreter().getDeadHorizonMaxEnd());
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
		assertEquals((1L << ' ') | (1L << '\t') | (1L << '\n'), dfa.getFastSkipLoWithLf());
		dfa.clear();
		assertEquals(0L, dfa.getFastSkipLo());
		assertEquals(0L, dfa.getFastSkipLoWithLf());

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

	private static ATN buildAcceptingSelfLoopAtn() {
		// ID : [a-z]+ ; LONG_CHAIN : [a-z]+ ('.' [a-z]+)+ '!' ; DOT : '.' ;
		ATN atn = new ATN(ATNType.LEXER, 3);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 0;
		atn.addState(idStart); atn.addState(idLoop); atn.addState(idStop);
		idStart.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new EpsilonTransition(idStop));

		RuleStartState longStart = new RuleStartState(); longStart.ruleIndex = 1;
		RuleStopState longStop = new RuleStopState(); longStop.ruleIndex = 1;
		longStart.stopState = longStop;
		BasicState longId1 = new BasicState(); longId1.ruleIndex = 1;
		BasicState longDot = new BasicState(); longDot.ruleIndex = 1;
		BasicState longId2 = new BasicState(); longId2.ruleIndex = 1;
		atn.addState(longStart); atn.addState(longId1); atn.addState(longDot);
		atn.addState(longId2); atn.addState(longStop);
		longStart.addTransition(new RangeTransition(longId1, 'a', 'z'));
		longId1.addTransition(new RangeTransition(longId1, 'a', 'z'));
		longId1.addTransition(new AtomTransition(longDot, '.'));
		longDot.addTransition(new RangeTransition(longId2, 'a', 'z'));
		longId2.addTransition(new RangeTransition(longId2, 'a', 'z'));
		longId2.addTransition(new AtomTransition(longDot, '.'));
		longId2.addTransition(new AtomTransition(longStop, '!'));

		RuleStartState dotStart = new RuleStartState(); dotStart.ruleIndex = 2;
		RuleStopState dotStop = new RuleStopState(); dotStop.ruleIndex = 2;
		dotStart.stopState = dotStop;
		atn.addState(dotStart); atn.addState(dotStop);
		dotStart.addTransition(new AtomTransition(dotStop, '.'));

		modeStart.addTransition(new EpsilonTransition(idStart));
		modeStart.addTransition(new EpsilonTransition(longStart));
		modeStart.addTransition(new EpsilonTransition(dotStart));

		atn.ruleToStartState = new RuleStartState[] { idStart, longStart, dotStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, longStop, dotStop };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();
		return atn;
	}

	private static List<String> lexAllSnapshot(Lexer lex) {
		List<String> out = new ArrayList<String>();
		Token tok;
		do {
			tok = lex.nextToken();
			out.add(tok.getType() + ":" + tok.getStartIndex() + ".." + tok.getStopIndex()
				+ "@" + tok.getLine() + ":" + tok.getCharPositionInLine() + "=" + tok.getText());
		} while (tok.getType() != Token.EOF);
		return out;
	}

	@Test
	public void testAcceptingSelfLoopFailedExtensionMatchesUnguardedAndKeepsFastStringReady() {
		final ATN atn = buildAcceptingSelfLoopAtn();
		StringBuilder chain = new StringBuilder(220);
		for (int i = 0; i < 40; i++) {
			chain.append("aaaa.");
		}
		StringBuilder longFail = new StringBuilder(130);
		longFail.append("a.");
		for (int i = 0; i < 120; i++) {
			longFail.append('b');
		}
		String[] samples = new String[] { chain.toString(), longFail.toString() };

		for (String sample : samples) {
			final int[] unguardedSteps = new int[1];
			final CharStream backing = CharStreams.fromString(sample);
			CharStream counting = new CharStream() {
				@Override public String getText(org.antlr.v4.runtime.misc.Interval interval) { return backing.getText(interval); }
				@Override public void consume() { unguardedSteps[0]++; backing.consume(); }
				@Override public int LA(int i) { return backing.LA(i); }
				@Override public int mark() { return backing.mark(); }
				@Override public void release(int marker) { backing.release(marker); }
				@Override public int index() { return backing.index(); }
				@Override public void seek(int index) { backing.seek(index); }
				@Override public int size() { return backing.size(); }
				@Override public String getSourceName() { return backing.getSourceName(); }
			};

			// Unguarded reference simulator (fastDfaEligibleClass() == null)
			final ATN refAtn = buildAcceptingSelfLoopAtn();
			Lexer unguarded = new Lexer(counting) {
				@Override public String[] getRuleNames() { return new String[] { "ID", "LONG_CHAIN", "DOT" }; }
				@Override public String getGrammarFileName() { return "AcceptLoop.g4"; }
				@Override public ATN getATN() { return refAtn; }
			};
			unguarded.setInterpreter(new LexerATNSimulator(unguarded, refAtn) {
				@Override
				protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() {
					return null;
				}
			});
			List<String> expected = lexAllSnapshot(unguarded);
			assertTrue("Accepting-self-loop failed extension must record rollback steps > input length",
				unguardedSteps[0] > sample.length());

			int[] cps = new int[sample.length()];
			for (int i = 0; i < sample.length(); i++) {
				cps[i] = sample.charAt(i);
			}
			CodePointCharStream[] fastStreams = new CodePointCharStream[] {
				CharStreams.fromString(sample),
				CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(sample.getBytes()))),
				CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(sample.toCharArray()))),
				CodePointCharStream.fromBuffer(CodePointBuffer.withInts(IntBuffer.wrap(cps)))
			};
			for (CodePointCharStream cs : fastStreams) {
				Lexer fast = new Lexer(cs) {
					@Override public String[] getRuleNames() { return new String[] { "ID", "LONG_CHAIN", "DOT" }; }
					@Override public String getGrammarFileName() { return "AcceptLoop.g4"; }
					@Override public ATN getATN() { return atn; }
				};
				LexerATNSimulator fastInterp = new LexerATNSimulator(fast, atn);
				fast.setInterpreter(fastInterp);
				List<String> actual = lexAllSnapshot(fast);
				assertEquals("Fast runner token stream must match unguarded lexer", expected, actual);
				assertTrue("fastStringReady must remain true after long failed extension", fastInterp.isFastStringReady());
				assertFalse(fastInterp.hasDeadHorizonState());
				assertEquals(0, fastInterp.getDeadHorizonMaxEnd());
				assertFalse(fastInterp.isDeadHorizon(cs, 0, 1, 5));
				fastInterp.recordDeadHorizon(cs, 0, 1, 0, 200);
				assertTrue("recordDeadHorizon must not clear fastStringReady", fastInterp.isFastStringReady());
				assertFalse("recordDeadHorizon must not allocate dead-horizon state", fastInterp.hasDeadHorizonState());
				assertEquals(0, fastInterp.getDeadHorizonMaxEnd());
				assertFalse(fastInterp.isDeadHorizon(cs, 0, 1, 5));
			}
		}

		// Verify the accepting self-loop DFA state indeed accepts ID and loops on [a-z]
		DFAState idState = atn.modeToDFA[0].s0.get().getLexerTarget('a');
		assertNotNull(idState);
		assertTrue(idState.isAcceptState());
		assertEquals(1, idState.getPrediction());
		assertTrue(idState.hasAsciiSelfLoop());
	}

	@Test
	public void testNoAcceptLongFailureRecoverOffsetMatchesUnguarded() {
		// STR : '"' (~["\n])* '"' ; (no fallback '.' rule -> unclosed quotes invoke Lexer.recover)
		final ATN fastAtn = buildStrOnlyAtn();
		final ATN refAtn = buildStrOnlyAtn();

		StringBuilder sb = new StringBuilder(220);
		sb.append('"');
		for (int i = 0; i < 90; i++) {
			sb.append('a');
		}
		sb.append('\n').append('"');
		for (int i = 0; i < 90; i++) {
			sb.append('a');
		}
		sb.append("\n\"ok\"");
		String sample = sb.toString();

		final List<String> refErrors = new ArrayList<String>();
		final List<String> refRecovers = new ArrayList<String>();
		Lexer refLex = new Lexer(CharStreams.fromString(sample)) {
			@Override public String[] getRuleNames() { return new String[] { "STR" }; }
			@Override public String getGrammarFileName() { return "StrOnly.g4"; }
			@Override public ATN getATN() { return refAtn; }
			@Override
			public void recover(LexerNoViableAltException e) {
				refRecovers.add(e.getStartIndex() + "@" + _input.index());
				super.recover(e);
			}
		};
		refLex.setInterpreter(new LexerATNSimulator(refLex, refAtn) {
			@Override protected Class<? extends LexerATNSimulator> fastDfaEligibleClass() { return null; }
		});
		refLex.removeErrorListeners();
		refLex.addErrorListener(new ANTLRErrorListener<Integer>() {
			@Override
			public <T extends Integer> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
														int line, int charPositionInLine, String msg,
														RecognitionException e) {
				refErrors.add(line + ":" + charPositionInLine + ":" + msg);
			}
		});
		List<String> refTokens = lexAllSnapshot(refLex);
		assertTrue("Expected syntax errors on unclosed long strings", refErrors.size() >= 2);
		assertEquals(refErrors.size(), refRecovers.size());

		CodePointCharStream[] fastStreams = new CodePointCharStream[] {
			CharStreams.fromString(sample),
			CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(sample.getBytes())))
		};
		for (CodePointCharStream cs : fastStreams) {
			final List<String> fastErrors = new ArrayList<String>();
			final List<String> fastRecovers = new ArrayList<String>();
			Lexer fastLex = new Lexer(cs) {
				@Override public String[] getRuleNames() { return new String[] { "STR" }; }
				@Override public String getGrammarFileName() { return "StrOnly.g4"; }
				@Override public ATN getATN() { return fastAtn; }
				@Override
				public void recover(LexerNoViableAltException e) {
					fastRecovers.add(e.getStartIndex() + "@" + _input.index());
					super.recover(e);
				}
			};
			LexerATNSimulator fastInterp = new LexerATNSimulator(fastLex, fastAtn);
			fastLex.setInterpreter(fastInterp);
			fastLex.removeErrorListeners();
			fastLex.addErrorListener(new ANTLRErrorListener<Integer>() {
				@Override
				public <T extends Integer> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
															int line, int charPositionInLine, String msg,
															RecognitionException e) {
					fastErrors.add(line + ":" + charPositionInLine + ":" + msg);
				}
			});
			List<String> fastTokens = lexAllSnapshot(fastLex);
			assertEquals("Token streams must match unguarded lexer", refTokens, fastTokens);
			assertEquals("Error diagnostics must match unguarded lexer", refErrors, fastErrors);
			assertEquals("Lexer.recover offsets must match unguarded lexer", refRecovers, fastRecovers);
			assertTrue("fastStringReady must remain true after unclosed-string failure", fastInterp.isFastStringReady());
		}
	}

	private static ATN buildStrOnlyAtn() {
		ATN atn = new ATN(ATNType.LEXER, 1);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		RuleStartState strStart = new RuleStartState(); strStart.ruleIndex = 0;
		RuleStopState strStop = new RuleStopState(); strStop.ruleIndex = 0;
		strStart.stopState = strStop;
		BasicState strBody = new BasicState(); strBody.ruleIndex = 0;
		atn.addState(strStart); atn.addState(strBody); atn.addState(strStop);
		strStart.addTransition(new AtomTransition(strBody, '"'));
		IntervalSet excluded = IntervalSet.of('"');
		excluded.add('\n');
		strBody.addTransition(new NotSetTransition(strBody, excluded));
		strBody.addTransition(new AtomTransition(strStop, '"'));
		modeStart.addTransition(new EpsilonTransition(strStart));

		atn.ruleToStartState = new RuleStartState[] { strStart };
		atn.ruleToStopState = new RuleStopState[] { strStop };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();
		return atn;
	}

	private static ATN buildDirectEligibleAtn(boolean skipWs) {
		// Standard direct-packed-eligible lexer ATN (no emit() override needed: WS uses LexerSkipAction or LexerChannelAction(HIDDEN))
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		// Rule 0: ID : [a-z]+ -> type 1
		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 0;
		atn.addState(idStart); atn.addState(idLoop); atn.addState(idStop);
		idStart.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new EpsilonTransition(idStop));

		// Rule 1: WS : [ \t]+ -> skip OR channel(HIDDEN), type 2
		RuleStartState wsStart = new RuleStartState(); wsStart.ruleIndex = 1;
		RuleStopState wsStop = new RuleStopState(); wsStop.ruleIndex = 1;
		wsStart.stopState = wsStop;
		BasicState wsLoop = new BasicState(); wsLoop.ruleIndex = 1;
		atn.addState(wsStart); atn.addState(wsLoop); atn.addState(wsStop);
		wsStart.addTransition(new AtomTransition(wsLoop, ' '));
		wsStart.addTransition(new AtomTransition(wsLoop, '\t'));
		wsLoop.addTransition(new AtomTransition(wsLoop, ' '));
		wsLoop.addTransition(new AtomTransition(wsLoop, '\t'));
		wsLoop.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsStop, 1, 0, false));

		modeStart.addTransition(new EpsilonTransition(idStart));
		modeStart.addTransition(new EpsilonTransition(wsStart));

		atn.ruleToStartState = new RuleStartState[] { idStart, wsStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, wsStop };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[] {
			skipWs ? LexerSkipAction.INSTANCE : new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL)
		};
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();
		return atn;
	}

	private static Lexer newDirectEligibleLexer(final ATN atn, CharStream input) {
		Lexer lex = new Lexer(input) {
			@Override public String[] getRuleNames() { return new String[] { "ID", "WS" }; }
			@Override public String getGrammarFileName() { return "DirectPacked.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, atn));
		return lex;
	}

	@Test
	public void testUnifiedTokenStreamZeroAllocLAAndSeekContractAndWritableVisibility() {
		ATN hiddenAtn = buildDirectEligibleAtn(false);
		String src = "  alpha \t beta   gamma  ";

		// 1. CommonTokenStream: LA(k) and seek MUST NOT allocate CommonToken or set cachedLT1
		Lexer lex1 = newDirectEligibleLexer(hiddenAtn, CharStreams.fromString(src));
		assertTrue(lex1.isDirectPackedTokenEligible());
		CommonTokenStream cts = new CommonTokenStream(lex1);
		assertEquals(1, cts.LA(1)); // alpha (index 1, skipping hidden index 0)
		assertNull("LA(1) must not set cachedLT1", cts.cachedLT1());
		assertEquals(1, cts.index());
		assertEquals(1, cts.LA(2)); // beta (index 3)
		assertEquals(1, cts.LA(3)); // gamma (index 5)
		assertEquals(Token.EOF, cts.LA(4));
		assertEquals(Token.EOF, cts.LA(99));
		assertNull(cts.cachedLT1());
		for (int i = 0; i < cts.size(); i++) {
			assertNull("LA(k) must not materialize slot " + i, cts.fastTokens.getExistingObject(i));
		}

		// seek() across hidden, on-channel, and past-EOF must NOT materialize or set cachedLT1
		cts.seek(2); // hidden -> adjusts to index 3 (beta)
		assertEquals(3, cts.index());
		assertNull(cts.cachedLT1());
		assertEquals(1, cts.LA(-1)); // alpha without materializing
		cts.seek(99); // clamps to EOF
		assertEquals(Token.EOF, cts.LA(1));
		assertEquals(1, cts.LA(-2)); // beta
		cts.seek(0); // hidden -> adjusts to index 1 (alpha)
		assertEquals(1, cts.index());
		assertNull(cts.cachedLT1());
		for (int i = 0; i < cts.size(); i++) {
			assertNull("seek()/LA(-k) must not materialize slot " + i, cts.fastTokens.getExistingObject(i));
		}

		// getNumberOfOnChannelTokens must not materialize packed slots
		assertEquals(4, cts.getNumberOfOnChannelTokens());
		for (int i = 0; i < cts.size(); i++) {
			assertNull("getNumberOfOnChannelTokens must not materialize slot " + i, cts.fastTokens.getExistingObject(i));
		}

		// LT(1) materializes ONLY slot p and sets cachedLT1; skipped hidden tokens remain packed
		Token alpha = cts.LT(1);
		assertSame(alpha, cts.cachedLT1());
		assertEquals("alpha", alpha.getText());
		assertNull("Leading hidden token must stay packed", cts.fastTokens.getExistingObject(0));
		assertSame(alpha, cts.fastTokens.getExistingObject(1));
		assertNull("Following hidden token must stay packed", cts.fastTokens.getExistingObject(2));

		// LT(2) materializes beta without overwriting cachedLT1
		Token beta = cts.LT(2);
		assertEquals("beta", beta.getText());
		assertSame(alpha, cts.cachedLT1());
		assertNull("Intervening hidden token must stay packed", cts.fastTokens.getExistingObject(2));

		// WritableToken mutations (setType & setChannel) are immediately visible to LA
		((WritableToken) alpha).setType(77);
		assertEquals(77, cts.LA(1));
		cts.clearCachedLT1();
		assertEquals(77, cts.LA(1));
		((WritableToken) beta).setChannel(Token.HIDDEN_CHANNEL);
		// beta (index 3) is now hidden, so LA(2) skips beta and sees gamma (index 5, type 1)
		assertEquals(1, cts.LA(2));
		assertEquals("gamma", cts.LT(2).getText());
		// Mutating p's token to HIDDEN: LA(1) and LT(1) stay strictly consistent at p (before & after LT(1)),
		// while seek(p) re-aligns p past hidden alpha & beta to gamma.
		((WritableToken) alpha).setChannel(Token.HIDDEN_CHANNEL);
		assertEquals(77, cts.LA(1));
		assertEquals(77, cts.LT(1).getType());
		assertEquals(77, cts.LA(1));
		cts.clearCachedLT1();
		assertEquals(77, cts.LA(1));
		cts.seek(cts.index());
		assertEquals(5, cts.index()); // re-aligned past hidden alpha & beta to gamma
		assertEquals(1, cts.LA(1));
		assertEquals("gamma", cts.LT(1).getText());
		// Restore channels and verify getHiddenTokensToLeft/Right materialize only hidden tokens
		((WritableToken) alpha).setChannel(Token.DEFAULT_CHANNEL);
		((WritableToken) alpha).setType(1);
		((WritableToken) beta).setChannel(Token.DEFAULT_CHANNEL);
		cts.seek(0);
		List<Token> leftHidden = cts.getHiddenTokensToLeft(3);
		assertNotNull(leftHidden);
		assertEquals(1, leftHidden.size());
		assertEquals(" \t ", leftHidden.get(0).getText());
		assertSame(leftHidden.get(0), cts.get(2));

		// 2. Unfilled-cachedLT1 consumeNonEOF(current) & 0-arg consume() on CommonTokenStream
		Lexer lex2 = newDirectEligibleLexer(hiddenAtn, CharStreams.fromString("  aa  bb  cc"));
		CommonTokenStream cts2 = new CommonTokenStream(lex2);
		assertEquals(1, cts2.LA(1)); // packed only, cachedLT1 == null
		assertNull(cts2.cachedLT1());
		// 0-arg consume() when cachedLT1 == null advances cleanly and populates cachedLT1
		cts2.consume();
		assertNotNull(cts2.cachedLT1());
		assertEquals("bb", cts2.cachedLT1().getText());
		assertNull("Leading hidden token stays packed after uncached consume()", cts2.fastTokens.getExistingObject(0));
		assertNull("Skipped hidden token stays packed after uncached consume()", cts2.fastTokens.getExistingObject(2));
		// Now clear cachedLT1 while caller holds on-channel current token bb -> consumeNonEOF(bb) advances at frontier
		Token bb = cts2.get(cts2.index());
		cts2.clearCachedLT1();
		assertNull(cts2.cachedLT1());
		cts2.consumeNonEOF(bb);
		assertNotNull(cts2.cachedLT1());
		assertEquals("cc", cts2.cachedLT1().getText());
		assertSame(bb, cts2.LT(-1));
		assertNull("Frontier hidden token between bb and cc stays packed", cts2.fastTokens.getExistingObject(4));

		// 3. BufferedTokenStream (no channel filter): LA(k) and seek allocate zero CommonTokens
		Lexer lex3 = newDirectEligibleLexer(hiddenAtn, CharStreams.fromString("  foo bar"));
		BufferedTokenStream bts = new BufferedTokenStream(lex3);
		assertEquals(2, bts.LA(1)); // leading WS token (no channel filter!)
		assertNull(bts.cachedLT1());
		assertEquals(1, bts.LA(2)); // foo
		assertEquals(2, bts.LA(3)); // space
		assertEquals(1, bts.LA(4)); // bar
		assertEquals(Token.EOF, bts.LA(5));
		assertEquals(Token.EOF, bts.LA(Integer.MAX_VALUE));
		bts.seek(2);
		assertNull(bts.cachedLT1());
		assertEquals(1, bts.LA(-1)); // foo
		assertEquals(2, bts.LA(-2)); // leading WS
		for (int i = 0; i < bts.size(); i++) {
			assertNull("BufferedTokenStream LA/seek must not materialize slot " + i, bts.fastTokens.getExistingObject(i));
		}
		Token foo = bts.get(1);
		((WritableToken) foo).setType(55);
		assertEquals(55, bts.LA(-1));
	}

	@Test
	public void testSkipGrammarStaysObjectModeAndPerChunkLazyAfterIsolatedLA() {
		ATN skipAtn = buildDirectEligibleAtn(true);
		StringBuilder sb = new StringBuilder(3000);
		for (int i = 0; i < 600; i++) {
			sb.append("id ");
		}
		String input = sb.toString();

		// 1. Standard LT(1)/LA(1)/LT(2)/consume() parse on -> skip stays 100% object mode (0 packed pages)
		Lexer lex = newDirectEligibleLexer(skipAtn, CharStreams.fromString(input));
		assertTrue(lex.isDirectPackedTokenEligible());
		CommonTokenStream cts = new CommonTokenStream(lex);
		assertEquals("id", cts.LT(1).getText());
		assertEquals("id", cts.LT(2).getText());
		int count = 0;
		while (cts.LA(1) != Token.EOF) {
			assertEquals(1, cts.LA(1));
			cts.consume();
			count++;
		}
		assertEquals(600, count);
		assertFalse("-> skip stream must stay in object mode (zero packed pages)", cts.fastTokens.packedMode);
		assertFalse(cts.fastTokens.hasPackedChunkMetadata(0));

		// 2. Single LA(2) frontier fetch in chunk 0 promotes chunk 0 only; chunks 1 and 2 stay free of packed metadata
		Lexer lex2 = newDirectEligibleLexer(skipAtn, CharStreams.fromString(input));
		CommonTokenStream cts2 = new CommonTokenStream(lex2);
		assertEquals(1, cts2.LA(1));
		assertEquals(1, cts2.LA(2));
		assertTrue(cts2.fastTokens.packedMode);
		assertTrue(cts2.fastTokens.hasPackedChunkMetadata(0));
		int count2 = 0;
		while (cts2.LA(1) != Token.EOF) {
			assertEquals("id", cts2.LT(1).getText());
			cts2.consume();
			count2++;
		}
		assertEquals(600, count2);
		assertFalse("Object-only chunk 1 must not allocate packed metadata", cts2.fastTokens.hasPackedChunkMetadata(1));
		assertFalse("Object-only chunk 2 must not allocate packed metadata", cts2.fastTokens.hasPackedChunkMetadata(2));
	}

	@Test
	public void testCodePointLexerRunnerSlowPackedDiscardOffChannel() {
		// Predicated start state forces matchAndPrepare -> FALLBACK_MATCH -> nextOnChannelFrontierSlow,
		// exercising discardOffChannel skipping of off-channel tokens from finishCodePointSlowForPacked.
		final ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		atn.addState(modeStart);

		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		atn.addState(idStart); atn.addState(idStop);
		idStart.addTransition(new RangeTransition(idStop, 'a', 'z'));

		RuleStartState wsStart = new RuleStartState(); wsStart.ruleIndex = 1;
		RuleStopState wsStop = new RuleStopState(); wsStop.ruleIndex = 1;
		wsStart.stopState = wsStop;
		BasicState wsPred = new BasicState(); wsPred.ruleIndex = 1;
		BasicState wsAct = new BasicState(); wsAct.ruleIndex = 1;
		atn.addState(wsStart); atn.addState(wsPred); atn.addState(wsAct); atn.addState(wsStop);
		wsStart.addTransition(new org.antlr.v4.runtime.atn.PredicateTransition(wsPred, 1, 0, false));
		wsPred.addTransition(new AtomTransition(wsAct, ' '));
		wsAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsStop, 1, 0, false));

		modeStart.addTransition(new EpsilonTransition(idStart));
		modeStart.addTransition(new EpsilonTransition(wsStart));

		atn.ruleToStartState = new RuleStartState[] { idStart, wsStart };
		atn.ruleToStopState = new RuleStopState[] { idStop, wsStop };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[] {
			new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL)
		};
		atn.defineMode("DEFAULT_MODE", modeStart);
		atn.clearDFA();

		Lexer lex = new Lexer(CharStreams.fromString(" a b ")) {
			@Override public String[] getRuleNames() { return new String[] { "ID", "WS" }; }
			@Override public String getGrammarFileName() { return "PredHidden.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) { return true; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, atn));
		assertTrue(lex.isDirectPackedTokenEligible());

		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.setDiscardOffChannelTokens(true);
		assertEquals("a", cts.LT(1).getText());
		cts.consume();
		assertEquals("b", cts.LT(1).getText());
		cts.consume();
		assertEquals(Token.EOF, cts.LT(1).getType());
		// Only 'a', 'b', and EOF were retained; predicated off-channel spaces were discarded
		assertEquals(3, cts.size());
	}

	@Test
	public void testPackedCommonAndBufferedTokenStreamAllBranches() {
		ATN hiddenAtn = buildDirectEligibleAtn(false);

		// 1. Packed consumeBufferedSlow (on-channel, EOF-on-other-channel, off-channel) + consumeBufferedOffChannel (packed loop hit, EOF, & exhaust)
		// Build a 3-rule direct-packed ATN: A:'a' (ch 0), B:'b' (ch 0), WS:' ' -> channel(HIDDEN)
		ATN abWsAtn = new ATN(ATNType.LEXER, 3);
		TokensStartState ms = new TokensStartState(); ms.ruleIndex = -1; abWsAtn.addState(ms);
		RuleStartState aS = new RuleStartState(); aS.ruleIndex = 0; RuleStopState aE = new RuleStopState(); aE.ruleIndex = 0; aS.stopState = aE;
		RuleStartState bS = new RuleStartState(); bS.ruleIndex = 1; RuleStopState bE = new RuleStopState(); bE.ruleIndex = 1; bS.stopState = bE;
		RuleStartState wS = new RuleStartState(); wS.ruleIndex = 2; RuleStopState wE = new RuleStopState(); wE.ruleIndex = 2; wS.stopState = wE;
		BasicState wAct = new BasicState(); wAct.ruleIndex = 2;
		abWsAtn.addState(aS); abWsAtn.addState(aE);
		abWsAtn.addState(bS); abWsAtn.addState(bE);
		abWsAtn.addState(wS); abWsAtn.addState(wAct); abWsAtn.addState(wE);
		aS.addTransition(new AtomTransition(aE, 'a'));
		bS.addTransition(new AtomTransition(bE, 'b'));
		wS.addTransition(new AtomTransition(wAct, ' '));
		wAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wE, 2, 0, false));
		ms.addTransition(new EpsilonTransition(aS));
		ms.addTransition(new EpsilonTransition(bS));
		ms.addTransition(new EpsilonTransition(wS));
		abWsAtn.ruleToStartState = new RuleStartState[] { aS, bS, wS };
		abWsAtn.ruleToStopState = new RuleStopState[] { aE, bE, wE };
		abWsAtn.ruleToTokenType = new int[] { 1, 2, 3 };
		abWsAtn.lexerActions = new LexerAction[] { new org.antlr.v4.runtime.atn.LexerChannelAction(Token.HIDDEN_CHANNEL) };
		abWsAtn.defineMode("DEFAULT_MODE", ms);
		abWsAtn.clearDFA();

		// 1a. Packed adjacent on-channel at next (consumeBufferedSlow L287: packedMode && channelAtFast == channel)
		CommonTokenStream packedAdj = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab")));
		assertEquals(2, packedAdj.LA(2)); // buffers a, b in packed mode without materializing
		assertEquals("a", packedAdj.LT(1).getText()); // materializes slot 0 only; slot 1 remains packed!
		packedAdj.consume(); // hits consumeBufferedSlow packed on-channel hit
		assertEquals("b", packedAdj.LT(1).getText());

		// 1b. Packed adjacent EOF on non-target channel (CommonTokenStream on HIDDEN channel: [WS(H), EOF(0)])
		CommonTokenStream packedEofAdj = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString(" ")), Token.HIDDEN_CHANNEL);
		assertEquals(Token.EOF, packedEofAdj.LA(2)); // buffers WS(H), EOF(0) in packed mode
		assertEquals(" ", packedEofAdj.LT(1).getText());
		packedEofAdj.consume(); // hits consumeBufferedSlow L287: packedMode && channelAtFast != HIDDEN && typeAtFast == EOF!
		assertEquals(Token.EOF, packedEofAdj.LT(1).getType());

		// 1c. Packed off-channel at next followed by packed off-channel + packed on-channel (consumeBufferedOffChannel L330-331)
		CommonTokenStream packedOffHit = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a  b")));
		assertEquals(2, packedOffHit.LA(2)); // buffers [a0, ws1, ws2, b3] in packed mode
		assertEquals("a", packedOffHit.LT(1).getText());
		packedOffHit.consume(); // skips ws1 (next), loops j=2 (ws2), hits j=3 (b3) in packed loop!
		assertEquals("b", packedOffHit.LT(1).getText());

		// 1d. Packed off-channel at next followed by packed EOF on non-target channel (L331 typeAtFast == EOF)
		CommonTokenStream packedOffEof = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString(" a")), Token.HIDDEN_CHANNEL);
		assertEquals(Token.EOF, packedOffEof.LA(2)); // buffers [WS0(H), A1(0), EOF2(0)]
		assertEquals(" ", packedOffEof.LT(1).getText());
		packedOffEof.consume(); // next=1 (A1 off-channel), j=2 (EOF on channel 0 != HIDDEN)!
		assertEquals(Token.EOF, packedOffEof.LT(1).getType());

		// 1e. Packed off-channel at next followed by packed off-channel exhausting buffer before EOF -> frontier fetch (L330 exit + L341)
		CommonTokenStream packedOffExhaust = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString(" ab ")), Token.HIDDEN_CHANNEL);
		packedOffExhaust.fetchForLA(3); // buffers [WS0(H), A1(0), B2(0)], !fetchedEOF
		packedOffExhaust.seek(0);
		assertEquals(" ", packedOffExhaust.LT(1).getText());
		packedOffExhaust.consume(); // next=1 (A1), j=2 (B2), exits while (j < sz) -> frontier fetches WS3(H)!
		assertEquals(" ", packedOffExhaust.LT(1).getText());
		assertEquals(3, packedOffExhaust.index());

		// 2. scanBufferedOnChannelIndex in packed mode: exhaust buffer (L375) AND hit EOF on non-target channel (L376)
		CommonTokenStream packedScanExhaust = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab ")), Token.HIDDEN_CHANNEL);
		packedScanExhaust.fetchForLA(2); // buffers [A0(0), B1(0)], !fetchedEOF
		assertEquals(3, packedScanExhaust.LA(1)); // scans packed [0, 1], exits while (j < sz) -> -1, fetches WS2(H)!

		CommonTokenStream packedScanEof = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a")), Token.HIDDEN_CHANNEL);
		packedScanEof.fetchForLA(2); // buffers [A0(0), EOF1(0)]
		assertEquals(Token.EOF, packedScanEof.LA(1)); // scans packed [0, 1], hits channelAtFast != HIDDEN && typeAtFast == EOF!

		// 3. nextOnChannelPacked (L657, L675): on-channel hit, EOF on non-target channel hit, off-channel slow fallback
		CommonTokenStream packedNext = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab b")));
		packedNext.fetchForLA(5); // buffers [a0, b1, ws2, b3, EOF4] in packed mode
		assertEquals("b", packedNext.nextOnChannel(0).getText()); // next=1 on-channel packed hit
		assertEquals("b", packedNext.nextOnChannel(1).getText()); // next=2 ws2 off-channel -> nextOnChannelSlow
		CommonTokenStream packedNextFrontier = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b")));
		packedNextFrontier.fetchForLA(2); // buffers [a0, ws1] in packed mode, !fetchedEOF
		assertEquals("b", packedNextFrontier.nextOnChannel(0).getText()); // exits j < sz -> nextOnChannelSlow!

		CommonTokenStream partialNoc = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a   b")));
		partialNoc.fetchForLA(3); // buffers [a0, ws1, ws2] in packed mode, !fetchedEOF
		assertEquals("b", partialNoc.nextOnChannel(0).getText()); // scans [1..3) -> j == sz -> nextOnChannelSlow!
		CommonTokenStream partialCon = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a   b")));
		assertEquals("a", partialCon.LT(1).getText());
		partialCon.fetchForLA(2); // buffers [a0, ws1, ws2] in packed mode, !fetchedEOF
		partialCon.consume(); // consumeBufferedSlow scans [1..3) -> consumeBufferedOffChannel(sz, sz) -> frontier 'b'!
		assertEquals("b", partialCon.LT(1).getText());

		CommonTokenStream packedNextEof = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString(" ")), Token.HIDDEN_CHANNEL);
		packedNextEof.fetchForLA(2); // [WS0(H), EOF1(0)]
		assertEquals(Token.EOF, packedNextEof.nextOnChannel(0).getType()); // next=1 EOF on channel 0 != HIDDEN!

		// 4. fetchNextOnChannelIndexForLA packed (L548): lastIdx < startIdx (seek on uninitialized), discardOff == true, and off-channel
		CommonTokenStream seekPacked = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b a")));
		seekPacked.seek(3); // syncForLA(3) + nextOnChannelIndexForLA
		assertEquals(4, seekPacked.index());
		CommonTokenStream discardLaPacked = new CommonTokenStream(newDirectEligibleLexer(hiddenAtn, CharStreams.fromString("  alpha beta")));
		discardLaPacked.setDiscardOffChannelTokens(true);
		assertEquals(1, discardLaPacked.LA(1)); // fetchNextOnChannelIndexForLA with discardOff == true
		assertEquals(1, discardLaPacked.LA(2));

		// 5. fetchNextOnChannelFrontier (L691): fastPackedLexer cached at construction, then invalidated via setTokenFactory!
		Lexer flipLex = newDirectEligibleLexer(hiddenAtn, CharStreams.fromString("alpha beta"));
		CommonTokenStream flipCts = new CommonTokenStream(flipLex);
		flipLex.setTokenFactory(new CommonTokenFactory(true)); // now isDirectPackedTokenEligible() == false while fastPackedLexer != null!
		assertEquals("alpha", flipCts.LT(1).getText());
		flipCts.consume();
		assertEquals("beta", flipCts.LT(1).getText());

		// 6. fetchNextOnChannel (L717, L733, L735, L737): direct-packed (non-EOF, EOF after loop, EOF inside loop) + non-eligible Lexer
		CommonTokenStream fncNonEof = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab ab")));
		assertEquals("a", fncNonEof.nextOnChannel(2).getText()); // loops size <= 2, exits to fetchNextOnChannelFrontierPacked returning 'a' (non-EOF)
		CommonTokenStream fncEofAfter = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab")));
		assertEquals(Token.EOF, fncEofAfter.nextOnChannel(1).getType()); // loops size <= 1, exits to fetchNextOnChannelFrontierPacked returning EOF!
		CommonTokenStream fncEofInside = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a")));
		assertEquals(Token.EOF, fncEofInside.nextOnChannel(5).getType()); // hits type == EOF inside while (list.size <= afterIndex)!
		Lexer nonEligLex = newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab"));
		nonEligLex.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream fncNonElig = new CommonTokenStream(nonEligLex);
		assertEquals(Token.EOF, fncNonElig.nextOnChannel(3).getType()); // src instanceof Lexer && !isDirectPackedTokenEligible()

		// 7. ltForwardFast (L820, L822, L826, L830): direct-packed LT(4) with discardOff=false/true, early EOF, LT(2), and non-eligible Lexer
		CommonTokenStream ltfPacked = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b a b")));
		assertEquals("a", ltfPacked.LT(1).getText());
		assertEquals("b", ltfPacked.LT(4).getText()); // while (n < k - 1), discardOff=false, skips hidden spaces, counts on-channel!

		CommonTokenStream ltfDiscard = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b a b")));
		ltfDiscard.setDiscardOffChannelTokens(true);
		assertEquals("a", ltfDiscard.LT(1).getText());
		assertEquals("b", ltfDiscard.LT(4).getText()); // discardOff == true in while (n < k - 1)!

		CommonTokenStream ltfEarlyEof = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b")));
		assertEquals("a", ltfEarlyEof.LT(1).getText());
		assertEquals(Token.EOF, ltfEarlyEof.LT(5).getType()); // type == EOF inside while (n < k - 1)!

		CommonTokenStream ltfSkipLoop = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b")));
		assertEquals("a", ltfSkipLoop.LT(1).getText());
		assertEquals("b", ltfSkipLoop.LT(2).getText()); // n == 1, k - 1 == 1 -> skips while (n < k - 1)!

		Lexer nonEligLtf = newDirectEligibleLexer(abWsAtn, CharStreams.fromString("a b a"));
		nonEligLtf.setTokenFactory(new CommonTokenFactory(true));
		CommonTokenStream ltfNonElig = new CommonTokenStream(nonEligLtf);
		assertEquals("a", ltfNonElig.LT(1).getText());
		assertEquals("a", ltfNonElig.LT(3).getText()); // src instanceof Lexer && !isDirectPackedTokenEligible()!

		// 8. BufferedTokenStream.fetchForLA (L352) & fetch (L381) with eligible/non-eligible Lexer and n==1 in packed vs object mode
		Lexer nonEligBtsLex = newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ab"));
		nonEligBtsLex.setTokenFactory(new CommonTokenFactory(true));
		BufferedTokenStream btsNonElig = new BufferedTokenStream(nonEligBtsLex);
		assertEquals(1, btsNonElig.fetchForLA(1)); // src instanceof Lexer && !isDirectPackedTokenEligible()
		assertEquals(2, btsNonElig.fetch(2));      // n > 1 && src instanceof Lexer && !isDirectPackedTokenEligible()

		BufferedTokenStream btsFetchOne = new BufferedTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("aba")));
		assertEquals(1, btsFetchOne.fetch(1)); // n == 1 && !list.packedMode -> object mode
		assertFalse(btsFetchOne.fastTokens.packedMode);
		assertEquals(1, btsFetchOne.fetchForLA(1)); // promotes to packedMode!
		assertTrue(btsFetchOne.fastTokens.packedMode);
		assertEquals(1, btsFetchOne.fetch(1)); // n == 1 && list.packedMode -> fetchPacked!

		// 9. fetchNextOnChannelIndexForLA packed with lastIdx < startIdx (L545)
		CommonTokenStream packedStartIdx = new CommonTokenStream(newDirectEligibleLexer(abWsAtn, CharStreams.fromString("ababa")));
		packedStartIdx.p = 2; // list.size == 0 -> laSlow(2) calls fetchNextOnChannelIndexForLA(list, 3): tokens 0..2 hit lastIdx < 3!
		assertEquals(2, packedStartIdx.LA(2));
	}

	@Test
	public void testLfInclusiveSkipPreScanAndExactLineColumnTracking() {
		ATN lfSkipAtn = new ATN(ATNType.LEXER, 3);
		TokensStartState modeStart = new TokensStartState();
		modeStart.ruleIndex = -1;
		lfSkipAtn.addState(modeStart);

		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = 0;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = 0;
		idStart.stopState = idStop;
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = 0;
		lfSkipAtn.addState(idStart); lfSkipAtn.addState(idLoop); lfSkipAtn.addState(idStop);
		idStart.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		idLoop.addTransition(new EpsilonTransition(idStop));

		RuleStartState wsStart = new RuleStartState(); wsStart.ruleIndex = 1;
		RuleStopState wsStop = new RuleStopState(); wsStop.ruleIndex = 1;
		wsStart.stopState = wsStop;
		BasicState wsLoop = new BasicState(); wsLoop.ruleIndex = 1;
		lfSkipAtn.addState(wsStart); lfSkipAtn.addState(wsLoop); lfSkipAtn.addState(wsStop);
		wsStart.addTransition(new AtomTransition(wsLoop, ' '));
		wsStart.addTransition(new AtomTransition(wsLoop, '\t'));
		wsStart.addTransition(new AtomTransition(wsLoop, '\n'));
		wsLoop.addTransition(new AtomTransition(wsLoop, ' '));
		wsLoop.addTransition(new AtomTransition(wsLoop, '\t'));
		wsLoop.addTransition(new AtomTransition(wsLoop, '\n'));
		wsLoop.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(wsStop, 1, 0, false));

		RuleStartState otherStart = new RuleStartState(); otherStart.ruleIndex = 2;
		RuleStopState otherStop = new RuleStopState(); otherStop.ruleIndex = 2;
		otherStart.stopState = otherStop;
		lfSkipAtn.addState(otherStart); lfSkipAtn.addState(otherStop);
		otherStart.addTransition(new AtomTransition(otherStop, '\r'));
		otherStart.addTransition(new AtomTransition(otherStop, '\u00E9'));
		otherStart.addTransition(new AtomTransition(otherStop, ';'));

		modeStart.addTransition(new EpsilonTransition(idStart));
		modeStart.addTransition(new EpsilonTransition(wsStart));
		modeStart.addTransition(new EpsilonTransition(otherStart));

		lfSkipAtn.ruleToStartState = new RuleStartState[] { idStart, wsStart, otherStart };
		lfSkipAtn.ruleToStopState = new RuleStopState[] { idStop, wsStop, otherStop };
		lfSkipAtn.ruleToTokenType = new int[] { 1, 2, 3 };
		lfSkipAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		lfSkipAtn.defineMode("DEFAULT_MODE", modeStart);
		lfSkipAtn.clearDFA();

		String sample = "\n   ab\n\t cd  ;ef\n  \r\ngh\n  \u00E9 \n   ";
		Lexer refLex = newDirectEligibleLexer(lfSkipAtn,
			CodePointCharStream.fromBuffer(CodePointBuffer.withChars(CharBuffer.wrap(sample.toCharArray()))));
		List<String> expected = new ArrayList<String>();
		for (Token t = refLex.nextToken(); t.getType() != Token.EOF; t = refLex.nextToken()) {
			expected.add(t.getType() + ":" + t.getText() + "@" + t.getLine() + ":" + t.getCharPositionInLine());
		}

		// Warm DFA static proofs, then verify fastSkipLoWithLf retains '\n' while getFastSkipLo masks it out.
		long expectedMaskWithLf = (1L << ' ') | (1L << '\t') | (1L << '\n');
		assertEquals(expectedMaskWithLf, lfSkipAtn.modeToDFA[0].getFastSkipLoWithLf());
		assertEquals(0L, lfSkipAtn.modeToDFA[0].getFastSkipLo() & (1L << '\n'));

		Lexer strLex = newDirectEligibleLexer(lfSkipAtn, CharStreams.fromString(sample));
		List<String> actual = new ArrayList<String>();
		for (Token t = strLex.nextToken(); t.getType() != Token.EOF; t = strLex.nextToken()) {
			actual.add(t.getType() + ":" + t.getText() + "@" + t.getLine() + ":" + t.getCharPositionInLine());
		}
		assertEquals(expected, actual);
		Token eofTok = strLex.nextToken();
		assertEquals(Token.EOF, eofTok.getType());
		assertEquals(7, eofTok.getLine());
		assertEquals(3, eofTok.getCharPositionInLine());
	}
}
