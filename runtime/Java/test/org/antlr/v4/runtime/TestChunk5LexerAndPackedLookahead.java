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
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerModeAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive unit tests for Chunk 5 ({@code L1a}, {@code S2/L2}, {@code FA1},
 * and {@code P1}) covering multi-line {@code lfSelfLoop}, lossless Windows CRLF /
 * bare-CR fast-skip, multi-channel hidden fast-skip and in-place discard across
 * all four {@link CodePointCharStream} storage representations,
 * {@link CodePointTokenBatcher}, {@link TokenList} chunk-hoisted packed scans and
 * chunk-level shifts, and {@link CommonTokenStream#nextOnChannelIndexAndType}
 * non-allocating SLL lookahead.
 */
public class TestChunk5LexerAndPackedLookahead {

	private static final int T_ID = 1;
	private static final int T_SEMI = 2;
	private static final int T_WS = 3;
	private static final int T_COMMENT = 4;
	private static final int T_KW = 5;

	private enum WsMode {
		SKIP_CRLF,
		SKIP_SPACE_TAB,
		SKIP_PAIRED_CRLF,
		HIDDEN_CRLF,
		HIDDEN_SPACE_TAB
	}

	/**
	 * Builds a synthetic lexer ATN with:
	 * - rule 0 (T_KW=5): 'i' 'f'
	 * - rule 1 (T_ID=1): [a-z]+
	 * - rule 2 (T_SEMI=2): ';'
	 * - rule 3 (T_WS=3): configured per {@code wsMode}
	 * - rule 4 (T_COMMENT=4): '/' '*' (~'*')* '*' '/' -> channel(HIDDEN)
	 */
	private static ATN buildLexerAtn(WsMode wsMode) {
		ATN atn = new ATN(ATNType.LEXER, 5);
		atn.ruleToStartState = new RuleStartState[5];
		atn.ruleToStopState = new RuleStopState[5];
		atn.ruleToTokenType = new int[] { T_KW, T_ID, T_SEMI, T_WS, T_COMMENT };

		LexerAction wsAction;
		if (wsMode == WsMode.HIDDEN_CRLF || wsMode == WsMode.HIDDEN_SPACE_TAB) {
			wsAction = new LexerChannelAction(Lexer.HIDDEN);
		}
		else {
			wsAction = LexerSkipAction.INSTANCE;
		}
		atn.lexerActions = new LexerAction[] {
			wsAction,
			new LexerChannelAction(Lexer.HIDDEN)
		};

		TokensStartState modeStart = new TokensStartState();
		addState(atn, modeStart);
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		// Rule 0: 'i' 'f' (acyclic keyword)
		RuleStartState r0 = newRule(atn, 0);
		BasicState r0mid = addState(atn, new BasicState());
		r0.addTransition(new AtomTransition(r0mid, 'i'));
		r0mid.addTransition(new AtomTransition(r0.stopState, 'f'));
		modeStart.addTransition(new EpsilonTransition(r0));

		// Rule 1: [a-z]+
		RuleStartState r1 = newRule(atn, 1);
		PlusBlockStartState idBlk = addState(atn, new PlusBlockStartState());
		BlockEndState idEnd = addState(atn, new BlockEndState());
		PlusLoopbackState idLoop = addState(atn, new PlusLoopbackState());
		idBlk.endState = idEnd;
		idBlk.loopBackState = idLoop;
		idLoop.nonGreedy = false;
		atn.defineDecisionState(idLoop);
		r1.addTransition(new EpsilonTransition(idBlk));
		idBlk.addTransition(new RangeTransition(idEnd, 'a', 'z'));
		idEnd.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idBlk));
		idLoop.addTransition(new EpsilonTransition(r1.stopState));
		modeStart.addTransition(new EpsilonTransition(r1));

		// Rule 2: ';' (ACCEPT_TERMINAL)
		RuleStartState r2 = newRule(atn, 2);
		r2.addTransition(new AtomTransition(r2.stopState, ';'));
		modeStart.addTransition(new EpsilonTransition(r2));

		// Rule 3: WS
		RuleStartState r3 = newRule(atn, 3);
		PlusBlockStartState wsBlk = addState(atn, new PlusBlockStartState());
		BlockEndState wsEnd = addState(atn, new BlockEndState());
		PlusLoopbackState wsLoop = addState(atn, new PlusLoopbackState());
		BasicState wsAct = addState(atn, new BasicState());
		wsBlk.endState = wsEnd;
		wsBlk.loopBackState = wsLoop;
		atn.defineDecisionState(wsLoop);
		r3.addTransition(new EpsilonTransition(wsBlk));
		if (wsMode == WsMode.SKIP_SPACE_TAB || wsMode == WsMode.HIDDEN_SPACE_TAB) {
			IntervalSet st = IntervalSet.of(' ');
			st.add('\t');
			wsBlk.addTransition(new SetTransition(wsEnd, st));
		}
		else if (wsMode == WsMode.SKIP_PAIRED_CRLF) {
			IntervalSet st = IntervalSet.of(' ');
			st.add('\t');
			wsBlk.addTransition(new SetTransition(wsEnd, st));
			BasicState crMid = addState(atn, new BasicState());
			wsBlk.addTransition(new AtomTransition(crMid, '\r'));
			crMid.addTransition(new AtomTransition(wsEnd, '\n'));
		}
		else {
			IntervalSet ws = IntervalSet.of(' ');
			ws.add('\t');
			ws.add('\r');
			ws.add('\n');
			wsBlk.addTransition(new SetTransition(wsEnd, ws));
		}
		wsEnd.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsBlk));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsAct.addTransition(new ActionTransition(r3.stopState, 3, 0, false));
		modeStart.addTransition(new EpsilonTransition(r3));

		// Rule 4: '/' '*' (~'*')* '*' '/' -> channel(HIDDEN)
		RuleStartState r4 = newRule(atn, 4);
		BasicState c1 = addState(atn, new BasicState());
		StarLoopEntryState cEntry = addState(atn, new StarLoopEntryState());
		StarBlockStartState cBlk = addState(atn, new StarBlockStartState());
		BlockEndState cEnd = addState(atn, new BlockEndState());
		StarLoopbackState cBack = addState(atn, new StarLoopbackState());
		BasicState cExit = addState(atn, new BasicState());
		BasicState cSlash = addState(atn, new BasicState());
		BasicState cAct = addState(atn, new BasicState());
		cBlk.endState = cEnd;
		cEntry.loopBackState = cBack;
		atn.defineDecisionState(cEntry);
		r4.addTransition(new AtomTransition(c1, '/'));
		c1.addTransition(new AtomTransition(cEntry, '*'));
		cEntry.addTransition(new EpsilonTransition(cBlk));
		cEntry.addTransition(new EpsilonTransition(cExit));
		IntervalSet notStar = new IntervalSet();
		notStar.add(0, '*' - 1);
		notStar.add('*' + 1, 0x10FFFF);
		cBlk.addTransition(new SetTransition(cEnd, notStar));
		cEnd.addTransition(new EpsilonTransition(cBack));
		cBack.addTransition(new EpsilonTransition(cEntry));
		cExit.addTransition(new AtomTransition(cSlash, '*'));
		cSlash.addTransition(new AtomTransition(cAct, '/'));
		cAct.addTransition(new ActionTransition(r4.stopState, 4, 1, false));
		modeStart.addTransition(new EpsilonTransition(r4));

		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };
		finalizeAtnStates(atn);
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

	private static void finalizeAtnStates(ATN atn) {
		for (ATNState st : atn.states) {
			if (st != null) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					st.addOptimizedTransition(st.transition(i));
				}
				st.freezeOptimizedTransitions();
			}
		}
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
			return new String[] { "KW", "ID", "SEMI", "WS", "COMMENT" };
		}

		@Override
		public String getGrammarFileName() {
			return "Chunk5Test.g4";
		}

		@Override
		public ATN getATN() {
			return atn;
		}
	}

	private static CodePointCharStream[] allFourStreams(String asciiOrBmp) {
		CodePointCharStream sStr = CharStreams.fromString(asciiOrBmp);
		byte[] bytes = asciiOrBmp.getBytes(StandardCharsets.ISO_8859_1);
		CodePointCharStream s8 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(bytes)));
		char[] chars = asciiOrBmp.toCharArray();
		CodePointCharStream s16 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap(chars)));
		int[] ints = new int[chars.length];
		for (int i = 0; i < chars.length; i++) {
			ints[i] = chars[i];
		}
		CodePointCharStream s32 = CodePointCharStream.fromBuffer(
			CodePointBuffer.withInts(IntBuffer.wrap(ints)));
		return new CodePointCharStream[] { sStr, s8, s16, s32 };
	}

	private static String snapshotTokens(TokenStream ts) {
		StringBuilder sb = new StringBuilder();
		while (true) {
			Token t = ts.LT(1);
			sb.append(t.getType()).append('@')
				.append(t.getChannel()).append(':')
				.append(t.getStartIndex()).append('-').append(t.getStopIndex()).append('@')
				.append(t.getLine()).append(':').append(t.getCharPositionInLine())
				.append('=').append(t.getText()).append('|');
			if (t.getType() == Token.EOF) {
				break;
			}
			ts.consume();
		}
		return sb.toString();
	}

	@Test
	public void lexerActionExecutorGetSingleChannelStrictFiltering() {
		LexerActionExecutor hid = new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) });
		assertEquals(Lexer.HIDDEN, hid.getSingleChannel());

		LexerActionExecutor customCh = new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(7) });
		assertEquals(7, customCh.getSingleChannel());

		LexerActionExecutor negCh = new LexerActionExecutor(new LexerAction[] { new LexerChannelAction(-1) });
		assertEquals(-1, negCh.getSingleChannel());

		LexerActionExecutor skip = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		assertEquals(-1, skip.getSingleChannel());

		LexerActionExecutor compound = new LexerActionExecutor(new LexerAction[] {
			new LexerChannelAction(Lexer.HIDDEN), new LexerModeAction(1)
		});
		assertEquals(-1, compound.getSingleChannel());

		LexerActionExecutor customPlusChannel = new LexerActionExecutor(new LexerAction[] {
			new LexerCustomAction(0, 0), new LexerChannelAction(Lexer.HIDDEN)
		});
		assertEquals(-1, customPlusChannel.getSingleChannel());
	}

	@Test
	public void l1aMultiLineLfSelfLoopAndStaticAcyclicAcrossStringAndBufferedStreams() {
		ATN atn = buildLexerAtn(WsMode.SKIP_CRLF);
		String input = "if /* line1\nline2\n\nline4 */ foo; /* tail\n";
		String ref = snapshotTokens(new CommonTokenStream(new TestLexer(atn, new ANTLRInputStream(input))));

		for (CodePointCharStream stream : allFourStreams(input)) {
			TestLexer lex = new TestLexer(atn, stream);
			CommonTokenStream cts = new CommonTokenStream(lex);
			assertEquals("Mismatch on " + stream.getClass().getSimpleName(), ref, snapshotTokens(cts));
		}

		// Verify static acyclic flag on ACCEPT_TERMINAL (';') and keyword prefix ('i')
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = dfa.s0.get();
		assertNotNull(s0);
		DFAState semiState = s0.getLexerTarget(';');
		assertNotNull(semiState);
		assertEquals(DFAState.ACCEPT_TERMINAL, semiState.getAcceptKind());
		assertTrue(semiState.isStaticAcyclic());
		assertNull(semiState.getRunnerAsciiSelfLoopSnapshot());

		// Block comment body state should have lfSelfLoop == true after lexing '\n' inside comment
		DFAState slash = s0.getLexerTarget('/');
		assertNotNull(slash);
		DFAState body = slash.getLexerTarget('*');
		assertNotNull(body);
		assertTrue(body.getAsciiSelfLoopSnapshot().lfSelfLoop);
		assertNotNull(body.getRunnerAsciiSelfLoopSnapshot());
	}

	@Test
	public void s2l2LosslessCrlfBareCrAndMultiChannelHiddenFastSkipAcrossAllRepresentations() {
		String[] inputs = new String[] {
			"   \t  if; foo;",
			"\r\n  \r\nfoo\rbar\r\r\n\n \t ;",
			"  \r\n/* c1\nc2 */  \t if /* c3 */;   \r\n",
			"  \r",
			"\r\n",
			" \t\u00A0foo;",
			"foo   \t"
		};

		for (WsMode wsMode : WsMode.values()) {
			ATN atn = buildLexerAtn(wsMode);
			// Warm s0 once so we can assert static flags
			TestLexer warm = new TestLexer(atn, CharStreams.fromString("if;"));
			warm.nextToken();
			DFA dfa = atn.modeToDFA[0];
			DFAState s0 = dfa.s0.get();
			assertNotNull(s0);
			if (wsMode == WsMode.SKIP_CRLF) {
				assertTrue(s0.hasFastSkipAny());
				assertTrue(dfa.hasFastSkipCrSelfLoops());
				assertFalse(dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.SKIP_SPACE_TAB) {
				assertTrue(s0.hasFastSkipSpaceTabOnly());
				assertTrue(dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.SKIP_PAIRED_CRLF) {
				assertTrue(s0.hasFastSkipAny());
				assertFalse(dfa.hasFastSkipCrSelfLoops());
				assertFalse(dfa.isFastSkipCrFree());
			}
			else if (wsMode == WsMode.HIDDEN_CRLF) {
				assertTrue(s0.hasFastHiddenAny());
				assertEquals(Lexer.HIDDEN, dfa.getFastHiddenChannel());
				assertTrue(dfa.hasFastHiddenCrSelfLoops());
			}
			else if (wsMode == WsMode.HIDDEN_SPACE_TAB) {
				assertTrue(s0.hasFastHiddenSpaceTabOnly());
				assertEquals(Lexer.HIDDEN, dfa.getFastHiddenChannel());
				assertTrue(dfa.isFastHiddenCrFree());
			}

			for (String src : inputs) {
				// Ground truth via ANTLRInputStream (non-CodePointCharStream fallback)
				TestLexer refLex = new TestLexer(atn, new ANTLRInputStream(src));
				CommonTokenStream refCts = new CommonTokenStream(refLex);
				String refDefault = snapshotTokens(refCts);

				TestLexer refHidLex = new TestLexer(atn, new ANTLRInputStream(src));
				CommonTokenStream refHidCts = new CommonTokenStream(refHidLex, Lexer.HIDDEN);
				String refHidden = snapshotTokens(refHidCts);

				for (CodePointCharStream cs : allFourStreams(src)) {
					// 1. Default keep-all mode (discardOffChannel=false)
					TestLexer lexKeep = new TestLexer(atn, cs);
					CommonTokenStream ctsKeep = new CommonTokenStream(lexKeep);
					assertEquals(wsMode + " keep " + cs.getClass().getSimpleName() + " on " + src,
						refDefault, snapshotTokens(ctsKeep));

					// 2. discardOffChannel=true via streaming consume AND via fill() batching
					cs.seek(0);
					TestLexer lexDisc = new TestLexer(atn, cs);
					CommonTokenStream ctsDisc = new CommonTokenStream(lexDisc);
					ctsDisc.setDiscardOffChannelTokens(true);
					assertEquals(wsMode + " discard-stream " + cs.getClass().getSimpleName() + " on " + src,
						refDefault, snapshotTokens(ctsDisc));

					cs.seek(0);
					TestLexer lexFill = new TestLexer(atn, cs);
					CommonTokenStream ctsFill = new CommonTokenStream(lexFill);
					ctsFill.setDiscardOffChannelTokens(true);
					ctsFill.fill();
					assertEquals(wsMode + " discard-fill " + cs.getClass().getSimpleName() + " on " + src,
						refDefault, snapshotTokens(ctsFill));

					// 3. Non-default keepChannel=HIDDEN with discardOffChannel=true MUST keep HIDDEN tokens!
					cs.seek(0);
					TestLexer lexHid = new TestLexer(atn, cs);
					CommonTokenStream ctsHid = new CommonTokenStream(lexHid, Lexer.HIDDEN);
					ctsHid.setDiscardOffChannelTokens(true);
					ctsHid.fill();
					assertEquals(wsMode + " keep-hidden " + cs.getClass().getSimpleName() + " on " + src,
						refHidden, snapshotTokens(ctsHid));
				}
			}
		}
	}

	@Test
	public void s2l2CustomSetChannelOverrideDisablesHiddenFastSkipAndPreservesSideEffects() {
		ATN atn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		final int[] setChannelCalls = new int[1];
		Lexer customChannelLex = new TestLexer(atn, CharStreams.fromString("  \r\n/* c */ foo;")) {
			@Override
			public void setChannel(int channel) {
				setChannelCalls[0]++;
				super.setChannel(channel);
			}
		};
		assertFalse(customChannelLex.isDefaultChannelEligible());
		CommonTokenStream cts = new CommonTokenStream(customChannelLex);
		cts.setDiscardOffChannelTokens(true);
		cts.fill();
		assertEquals(3, cts.size()); // foo, ';', EOF
		assertTrue("setChannel override must still execute for hidden tokens", setChannelCalls[0] >= 3);

		// Also verify CodePointLexerRunner.match falls back safely when mode != recog._mode
		TestLexer modeLex = new TestLexer(atn, CharStreams.fromString("foo"));
		modeLex._mode = 99;
		assertEquals(T_ID, CodePointLexerRunner.match(modeLex, (CodePointCharStream) modeLex._input, modeLex._interp, 0));
	}

	@Test
	public void codePointTokenBatcherNonCodePointAndMidBatchInputSwap() {
		ATN atn = buildLexerAtn(WsMode.HIDDEN_CRLF);

		// 1. Non-CodePointCharStream fallback in appendPackedBatch
		TestLexer antlrLex = new TestLexer(atn, new ANTLRInputStream("  foo; bar;"));
		CommonTokenStream cts = new CommonTokenStream(antlrLex);
		TokenList sink = new TokenList();
		int count = CodePointTokenBatcher.appendPackedBatch(cts, 10, antlrLex, sink, true, Token.DEFAULT_CHANNEL);
		assertEquals(5, count); // foo, ';', bar, ';', EOF
		assertTrue(cts.fetchedEOF);

		// 2. Non-CodePointCharStream batch returning exact n (stops before EOF)
		TestLexer antlrLex2 = new TestLexer(atn, new ANTLRInputStream("foo; bar;"));
		CommonTokenStream cts2 = new CommonTokenStream(antlrLex2);
		TokenList sink2 = new TokenList();
		assertEquals(2, CodePointTokenBatcher.appendPackedBatch(cts2, 2, antlrLex2, sink2, false, Token.DEFAULT_CHANNEL));
		assertFalse(cts2.fetchedEOF);

		// 3. Mid-batch _input swap inside slow path switches cleanly to new input
		final boolean[] swapped = new boolean[1];
		final CodePointCharStream secondInput = CharStreams.fromString("baz;");
		// Trigger slow path via Lexer with custom action swapping _input mid-batch
		ATN customAtn = buildLexerAtn(WsMode.SKIP_SPACE_TAB);
		customAtn.lexerActions = new LexerAction[] {
			LexerSkipAction.INSTANCE,
			new LexerCustomAction(4, 0)
		};
		TestLexer actionSwapLex = new TestLexer(customAtn, CharStreams.fromString("/*x*/ a;")) {
			@Override
			public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
				if (!swapped[0]) {
					swapped[0] = true;
					setInputStream(secondInput);
				}
			}
		};
		CommonTokenStream swapCts = new CommonTokenStream(actionSwapLex);
		TokenList swapSink = new TokenList();
		int nFetched = CodePointTokenBatcher.appendPackedBatch(swapCts, 10, actionSwapLex, swapSink, false, Token.DEFAULT_CHANNEL);
		assertTrue(swapped[0]);
		assertTrue(nFetched >= 3);
		assertTrue(swapCts.fetchedEOF);
	}

	@Test
	public void fa1TokenListChunkHoistedScansAcrossPureMixedObjectChunksAndMultiChunkEdits() {
		Tuple2<TokenSource, CharStream> srcPair = Tuple.create(null, CharStreams.fromString("x"));
		TokenList list = new TokenList();

		// Chunk 0 (0..255): pure packed hidden tokens except index 255 = on-channel
		for (int i = 0; i < 255; i++) {
			list.appendPacked(srcPair, 10, Lexer.HIDDEN, i, i, 1, i & 0xFFF, null);
		}
		list.appendPacked(srcPair, 11, Token.DEFAULT_CHANNEL, 255, 255, 1, 255, null);

		// Chunk 1 (256..511): object-only chunk (textOverride != null -> appendUnpackable -> deltaChunk == null!)
		for (int i = 256; i < 511; i++) {
			list.appendPacked(srcPair, 10, Lexer.HIDDEN, i, i, 1, 0, "hid" + i);
		}
		list.appendPacked(srcPair, 12, Token.DEFAULT_CHANNEL, 511, 511, 1, 0, "ok511");

		// Chunk 2 (512..1050): mixed chunk crossing packed page boundary (1024!)
		for (int i = 512; i < 1050; i++) {
			list.appendPacked(srcPair, 10, Lexer.HIDDEN, i, i, 1, 0, null);
		}
		list.appendPacked(srcPair, Token.EOF, Lexer.HIDDEN, 1050, 1049, 1, 0, null);

		// Materialize slot 512 (delta == 0!) and mutate its channel to DEFAULT_CHANNEL -> MUST win over packed HIDDEN!
		CommonToken mutated = (CommonToken) list.getFast(512);
		mutated.setChannel(Token.DEFAULT_CHANNEL);

		// Verify scanPackedOnChannel & scanPackedOnChannelIndexAndType across pure, object-only, mixed, page-crossing, EOF
		assertEquals(255, list.scanPackedOnChannel(0, list.size, Token.DEFAULT_CHANNEL));
		long p255 = list.scanPackedOnChannelIndexAndType(0, list.size, Token.DEFAULT_CHANNEL);
		assertEquals(255, (int) (p255 >>> 32));
		assertEquals(11, (int) p255);
		assertNull("Pure packed scan must not materialize CommonToken", list.getExistingObject(255));

		// Object-only chunk hit at 511
		assertEquals(511, list.scanPackedOnChannel(256, list.size, Token.DEFAULT_CHANNEL));
		long p511 = list.scanPackedOnChannelIndexAndType(256, list.size, Token.DEFAULT_CHANNEL);
		assertEquals(511, (int) (p511 >>> 32));
		assertEquals(12, (int) p511);

		// Mixed chunk hit at 512 (delta == 0, materialized & mutated!)
		assertEquals(512, list.scanPackedOnChannel(512, list.size, Token.DEFAULT_CHANNEL));
		long p512 = list.scanPackedOnChannelIndexAndType(512, list.size, Token.DEFAULT_CHANNEL);
		assertEquals(512, (int) (p512 >>> 32));
		assertEquals(10, (int) p512);

		// Cross packed page boundary to EOF at 1050 (on HIDDEN channel, EOF still matches!)
		assertEquals(1050, list.scanPackedOnChannel(513, list.size, Token.DEFAULT_CHANNEL));
		long pEof = list.scanPackedOnChannelIndexAndType(513, list.size, Token.DEFAULT_CHANNEL);
		assertTrue(pEof >= 0L);
		assertEquals(1050, (int) (pEof >>> 32));
		assertEquals(Token.EOF, (int) pEof);

		// Not-found in prefix slice
		assertEquals(-1, list.scanPackedOnChannel(0, 100, Token.DEFAULT_CHANNEL));
		assertEquals(-1L, list.scanPackedOnChannelIndexAndType(0, 100, Token.DEFAULT_CHANNEL));

		// Tampered token index in mixed chunk -> returns -2L sentinel
		mutated.setTokenIndex(9999);
		assertEquals(-2L, list.scanPackedOnChannelIndexAndType(512, list.size, Token.DEFAULT_CHANNEL));
		mutated.setTokenIndex(512);

		// Custom non-CommonToken in object-only chunk -> returns -2L sentinel
		Token customTok = new Token() {
			@Override public String getText() { return "c"; }
			@Override public int getType() { return 15; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
			@Override public int getTokenIndex() { return 511; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		list.set(511, customTok);
		assertEquals(-2L, list.scanPackedOnChannelIndexAndType(256, list.size, Token.DEFAULT_CHANNEL));

		// Multi-chunk add(int, Token) and remove(int) vs ArrayList reference model (triggers demoteToObjectMode!)
		List<Token> ref = new ArrayList<>(list.size());
		for (int i = 0; i < list.size(); i++) {
			ref.add(list.get(i));
		}
		Token ins0 = new CommonToken(77, "ins0");
		Token ins255 = new CommonToken(78, "ins255");
		Token ins256 = new CommonToken(79, "ins256");
		Token insTail = new CommonToken(80, "insTail");
		list.add(0, ins0); ref.add(0, ins0);
		list.add(255, ins255); ref.add(255, ins255);
		list.add(256, ins256); ref.add(256, ins256);
		list.add(list.size() - 1, insTail); ref.add(ref.size() - 1, insTail);
		assertEquals(ref.size(), list.size());
		for (int i = 0; i < ref.size(); i++) {
			assertSame("add mismatch at " + i, ref.get(i), list.get(i));
		}

		// Multi-chunk removes (head, chunk boundary, tail, single-chunk)
		int[] removeFixed = new int[] { 0, 255, 255 };
		for (int idx : removeFixed) {
			assertSame(ref.remove(idx), list.remove(idx));
		}
		assertSame(ref.remove(ref.size() - 2), list.remove(list.size() - 2));
		assertSame(ref.remove(ref.size() - 1), list.remove(list.size() - 1));
		assertEquals(ref.size(), list.size());
		for (int i = 0; i < ref.size(); i++) {
			assertSame("remove mismatch at " + i, ref.get(i), list.get(i));
		}

		// Single-chunk add & remove
		TokenList small = new TokenList();
		List<Token> smallRef = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			CommonToken t = new CommonToken(i + 1, "t" + i);
			small.add(t); smallRef.add(t);
		}
		CommonToken mid = new CommonToken(99, "mid");
		small.add(5, mid); smallRef.add(5, mid);
		assertSame(smallRef.remove(3), small.remove(3));
		assertEquals(smallRef, new ArrayList<>(small));
	}

	@Test
	public void p1NextOnChannelIndexAndTypeZeroAllocAndAllFallbackGuards() {
		ATN hiddenAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		TestLexer lex = new TestLexer(hiddenAtn, CharStreams.fromString("  if /* c */ foo ;"));
		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.fill(); // packedMode == true!
		assertTrue(cts.fastTokens.packedMode);

		// Cursor must remain completely untouched by nextOnChannelIndexAndType
		int savedP = cts.p;
		assertEquals(1, savedP);
		assertNull(cts.cachedLT1);
		assertNull(cts.cachedLTMinus1);

		long p0 = cts.nextOnChannelIndexAndType(-1);
		assertTrue(p0 >= 0L);
		int idx0 = (int) (p0 >>> 32);
		assertEquals(T_KW, (int) p0);
		assertNull("nextOnChannelIndexAndType must NOT materialize packed token", cts.fastTokens.getExistingObject(idx0));

		long p1 = cts.nextOnChannelIndexAndType(idx0);
		int idx1 = (int) (p1 >>> 32);
		assertEquals(T_ID, (int) p1);
		assertNull(cts.fastTokens.getExistingObject(idx1));

		long p2 = cts.nextOnChannelIndexAndType(idx1);
		int idx2 = (int) (p2 >>> 32);
		assertEquals(T_SEMI, (int) p2);

		long pEof = cts.nextOnChannelIndexAndType(idx2);
		assertTrue(pEof >= 0L);
		int idxEof = (int) (pEof >>> 32);
		assertEquals(Token.EOF, (int) pEof);

		// Past EOF -> returns -1L (nextIdx <= afterIndex)
		assertEquals(-1L, cts.nextOnChannelIndexAndType(idxEof));
		assertEquals(-1L, cts.nextOnChannelIndexAndType(idxEof + 5));
		assertEquals(-1L, cts.nextOnChannelIndexAndType(-2));
		assertEquals(-1L, cts.nextOnChannelIndexAndType(Integer.MAX_VALUE));

		// Cursor still untouched!
		assertEquals(savedP, cts.p);
		assertNull(cts.cachedLT1);
		assertNull(cts.cachedLTMinus1);

		// Streaming packed frontier keeps packedMode without materializing frontier lookahead!
		TestLexer streamLex = new TestLexer(hiddenAtn, CharStreams.fromString("  if  foo;"));
		CommonTokenStream streamCts = new CommonTokenStream(streamLex);
		streamCts.LA(1); // triggers packed mode via hidden leading token
		assertTrue(streamCts.fastTokens.packedMode);
		long sp = streamCts.nextOnChannelIndexAndType(streamCts.index());
		assertTrue(sp >= 0L);
		int sIdx = (int) (sp >>> 32);
		assertEquals(T_ID, (int) sp);
		assertNull(streamCts.fastTokens.getExistingObject(sIdx));

		// Pure object-mode (-> skip) stream stays !packedMode across frontier lookahead!
		ATN skipAtn = buildLexerAtn(WsMode.SKIP_SPACE_TAB);
		TestLexer skipLex = new TestLexer(skipAtn, CharStreams.fromString("if foo;"));
		CommonTokenStream skipCts = new CommonTokenStream(skipLex);
		assertEquals(T_KW, skipCts.LT(1).getType());
		assertFalse(skipCts.fastTokens.packedMode);
		long objP = skipCts.nextOnChannelIndexAndType(skipCts.index());
		assertEquals(1, (int) (objP >>> 32));
		assertEquals(T_ID, (int) objP);
		assertFalse("Pure object-mode stream must stay in object mode", skipCts.fastTokens.packedMode);

		// Object-mode off-channel scan + null slot + custom token + tampered index + subclass + swapped list
		CommonToken h0 = new CommonToken(T_WS, " "); h0.setChannel(Lexer.HIDDEN); h0.setTokenIndex(0);
		CommonToken a1 = new CommonToken(T_ID, "a"); a1.setTokenIndex(1);
		CommonToken e2 = new CommonToken(Token.EOF, "<EOF>"); e2.setTokenIndex(2);
		CommonTokenStream listCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(h0, a1, e2)));
		listCts.fill();
		assertFalse(listCts.fastTokens.packedMode);
		long lp = listCts.nextOnChannelIndexAndType(-1);
		assertEquals(1, (int) (lp >>> 32));
		assertEquals(T_ID, (int) lp);

		// Far-ahead unbuffered index (afterIndex >= sz)
		CommonTokenStream farCts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(h0, a1, e2)));
		long farP = farCts.nextOnChannelIndexAndType(0);
		assertEquals(1, (int) (farP >>> 32));
		assertEquals(T_ID, (int) farP);
		// Far-ahead past EOF returns -1L
		assertEquals(-1L, farCts.nextOnChannelIndexAndType(5));

		// Tampered token index -> -1L fallback
		a1.setTokenIndex(99);
		assertEquals(-1L, listCts.nextOnChannelIndexAndType(-1));
		assertEquals(-1L, listCts.nextOnChannelIndexAndType(0));
		a1.setTokenIndex(1);

		// Null slot in object mode -> -1L fallback
		listCts.fastTokens.set(0, null);
		assertEquals(-1L, listCts.nextOnChannelIndexAndType(-1));
		listCts.fastTokens.set(0, h0);

		// Subclass CommonTokenStream -> -1L fallback
		CommonTokenStream subCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(e2))) {
			@Override
			protected int adjustSeekIndex(int i) {
				return super.adjustSeekIndex(i);
			}
		};
		assertEquals(-1L, subCts.nextOnChannelIndexAndType(-1));

		// Replaced tokens list -> -1L fallback
		CommonTokenStream swappedListCts = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(e2)));
		swappedListCts.tokens = new ArrayList<Token>();
		assertEquals(-1L, swappedListCts.nextOnChannelIndexAndType(-1));
	}

	@Test
	public void p1ParserMultiTokenSllUsesNonAllocatingPackedLookahead() {
		// Grammar: start : ID SEMI | ID ID ;  (2-token SLL decision exercising execDFASllWarm & walkFastSllMultiToken!)
		ATN pAtn = new ATN(ATNType.PARSER, 5);
		pAtn.ruleToStartState = new RuleStartState[1];
		pAtn.ruleToStopState = new RuleStopState[1];

		RuleStartState r0 = newRule(pAtn, 0);
		BasicBlockStartState dec = addState(pAtn, new BasicBlockStartState());
		BlockEndState end = addState(pAtn, new BlockEndState());
		dec.endState = end;
		pAtn.defineDecisionState(dec);
		r0.addTransition(new EpsilonTransition(dec));

		BasicState alt1a = addState(pAtn, new BasicState());
		BasicState alt1b = addState(pAtn, new BasicState());
		dec.addTransition(new EpsilonTransition(alt1a));
		alt1a.addTransition(new AtomTransition(alt1b, T_ID));
		alt1b.addTransition(new AtomTransition(end, T_SEMI));

		BasicState alt2a = addState(pAtn, new BasicState());
		BasicState alt2b = addState(pAtn, new BasicState());
		dec.addTransition(new EpsilonTransition(alt2a));
		alt2a.addTransition(new AtomTransition(alt2b, T_ID));
		alt2b.addTransition(new AtomTransition(end, T_ID));

		end.addTransition(new EpsilonTransition(r0.stopState));
		pAtn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		finalizeAtnStates(pAtn);

		ATN lexAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		ParserATNSimulator sim = new ParserATNSimulator(pAtn);
		sim.setPredictionMode(PredictionMode.SLL);

		// Cold build of DFA on both alternatives
		CommonTokenStream c1 = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString("foo ;")));
		c1.fill();
		c1.seek(0);
		assertEquals(1, sim.adaptivePredict(c1, 0, ParserRuleContext.emptyContext()));

		CommonTokenStream c2 = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString("foo bar")));
		c2.fill();
		c2.seek(0);
		assertEquals(2, sim.adaptivePredict(c2, 0, ParserRuleContext.emptyContext()));

		// Warm packed multi-token SLL prediction: lookahead token 2 MUST NOT be materialized!
		CommonTokenStream warm = new CommonTokenStream(new TestLexer(lexAtn, CharStreams.fromString("foo   /* hidden */   bar")));
		warm.fill();
		warm.seek(0);
		assertTrue(warm.fastTokens.packedMode);
		assertEquals(2, sim.adaptivePredict(warm, 0, ParserRuleContext.emptyContext()));
		int barIdx = warm.nextTokenOnChannel(1, Token.DEFAULT_CHANNEL);
		assertNull("Warm multi-token SLL must not materialize lookahead CommonToken",
			warm.fastTokens.getExistingObject(barIdx));

		// Also exercise fast-path tryFastSll (walkFastSllMultiToken)
		assertEquals(2, sim.tryFastSll(warm, 0));
		assertNull(warm.fastTokens.getExistingObject(barIdx));
	}

	@Test
	public void p1FrontierSlowPathsAndTokenListEdgeCoverage() {
		final Token customOnChannel = new Token() {
			@Override public String getText() { return "x"; }
			@Override public int getType() { return T_ID; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};
		final Token customOffChannel = new Token() {
			@Override public String getText() { return " "; }
			@Override public int getType() { return T_WS; }
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public int getChannel() { return Lexer.HIDDEN; }
			@Override public int getTokenIndex() { return 0; }
			@Override public int getStartIndex() { return 0; }
			@Override public int getStopIndex() { return 0; }
			@Override public TokenSource getTokenSource() { return null; }
			@Override public CharStream getInputStream() { return null; }
		};

		// 1. Packed frontier hitting EOF and unpackable/materialized token (text override)
		ATN hiddenAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		TestLexer eofLex = new TestLexer(hiddenAtn, CharStreams.fromString("  if   "));
		CommonTokenStream eofCts = new CommonTokenStream(eofLex);
		eofCts.LA(1); // triggers packed mode via leading hidden token
		assertTrue(eofCts.fastTokens.packedMode);
		long eofPacked = eofCts.nextOnChannelIndexAndType(eofCts.index()); // fetches trailing WS + EOF at frontier
		assertTrue(eofPacked >= 0L);
		assertEquals(Token.EOF, (int) eofPacked);
		assertTrue(eofCts.fetchedEOF);

		// 2. Packed buffer containing only trailing hidden tokens -> scan returns -1L -> falls through to frontier!
		TestLexer trailLex = new TestLexer(hiddenAtn, CharStreams.fromString("  if   foo"));
		CommonTokenStream trailCts = new CommonTokenStream(trailLex);
		trailCts.fetch(3); // buffers: [0:WS, 1:if, 2:WS] (packedMode=true, !fetchedEOF)
		assertTrue(trailCts.fastTokens.packedMode);
		long trailHit = trailCts.nextOnChannelIndexAndType(1); // index 2 is hidden -> -1L -> frontier fetches 'foo' at 3!
		assertEquals(3, (int) (trailHit >>> 32));
		assertEquals(T_ID, (int) trailHit);

		// 3. Packed buffer far-ahead (afterIndex >= sz) -> exercises packSlotIfValid (both packed and materialized)
		TestLexer farLex = new TestLexer(hiddenAtn, CharStreams.fromString("  if  foo  bar;"));
		CommonTokenStream farCts = new CommonTokenStream(farLex);
		farCts.fetch(2); // buffers [0:WS, 1:if] in packed mode
		long farPacked = farCts.nextOnChannelIndexAndType(4); // afterIndex >= sz -> pullNextMatchIndex + packSlotIfValid
		assertTrue(farPacked >= 0L);
		assertEquals(T_ID, (int) farPacked);
		// Also exercise packSlotIfValid with materialized valid & invalid token
		farCts.fastTokens.getFast(1); // materialize slot 1
		assertTrue(CommonTokenStreamCursor.packSlotIfValid(farCts.fastTokens, 1) >= 0L);
		farCts.fastTokens.set(1, customOnChannel);
		assertEquals(-1L, CommonTokenStreamCursor.packSlotIfValid(farCts.fastTokens, 1));
		// Also packed scan returning -2L directly inside nextOnChannelIndexAndType
		assertEquals(-1L, farCts.nextOnChannelIndexAndType(0));

		// 4. Packed frontier with unpackable token (text override) -> existing != null path in fetchNextOnChannelFrontierIndexAndType
		ATN txtAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		txtAtn.lexerActions = new LexerAction[] {
			new LexerChannelAction(Lexer.HIDDEN),
			new LexerCustomAction(4, 0)
		};
		TestLexer txtLex = new TestLexer(txtAtn, CharStreams.fromString("  /*a*/ ;")) {
			@Override
			public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
				setText("override");
			}
		};
		CommonTokenStream txtCts = new CommonTokenStream(txtLex);
		txtCts.fetch(1); // [0:WS] in packed mode
		long txtHit = txtCts.nextOnChannelIndexAndType(0); // frontier hits unpackable /*a*/ (text != null) -> materialized CommonToken!
		assertEquals(1, (int) (txtHit >>> 32));
		assertEquals(T_COMMENT, (int) txtHit);

		// 5. Object mode: custom on-channel at next -> -1L; custom off-channel -> scans past; chunk boundary + null slot in slow scan
		List<Token> bigList = new ArrayList<>();
		bigList.add(customOffChannel); // 0: off-channel custom
		bigList.add(customOnChannel);  // 1: on-channel custom
		for (int i = 2; i < 260; i++) {
			CommonToken h = new CommonToken(T_WS, " ");
			h.setChannel(Lexer.HIDDEN);
			h.setTokenIndex(i);
			bigList.add(h);
		}
		CommonToken endTok = new CommonToken(T_ID, "end");
		endTok.setTokenIndex(260);
		bigList.add(endTok);
		CommonToken eofTok = new CommonToken(Token.EOF, "<EOF>");
		eofTok.setTokenIndex(261);
		bigList.add(eofTok);
		CommonTokenStream objCts = new CommonTokenStream(new ListTokenSource(bigList));
		objCts.fill();
		assertEquals(-1L, objCts.nextOnChannelIndexAndType(0));  // slot 1 is customOnChannel
		assertEquals(-1L, objCts.nextOnChannelIndexAndType(-1)); // slot 0 customOffChannel -> slow scan hits slot 1 customOnChannel -> -1L
		long crossChunk = objCts.nextOnChannelIndexAndType(1);   // scans slots 2..260 across 256-chunk boundary!
		assertEquals(260, (int) (crossChunk >>> 32));
		assertEquals(T_ID, (int) crossChunk);
		objCts.fastTokens.set(10, null);
		assertEquals(-1L, objCts.nextOnChannelIndexAndType(1));  // slow scan hits null at slot 10 -> -1L

		// 6. Object frontier returning custom non-CommonToken -> -1L
		CommonTokenStream customFrontCts = new CommonTokenStream(new ListTokenSource(Arrays.asList(customOnChannel, eofTok)));
		assertEquals(-1L, customFrontCts.nextOnChannelIndexAndType(-1));

		// 7. TokenList: object-only chunk with all hidden tokens + null slot, and mixed chunk hitting packed slot
		Tuple2<TokenSource, CharStream> pair = Tuple.create(null, CharStreams.fromString("z"));
		TokenList tl = new TokenList();
		for (int i = 0; i < 256; i++) {
			tl.appendPacked(pair, T_WS, Lexer.HIDDEN, i, i, 1, 0, "h"); // object-only chunk 0 (all hidden)
		}
		tl.appendPacked(pair, T_WS, Lexer.HIDDEN, 256, 256, 1, 0, null); // chunk 1 slot 0: packed hidden
		tl.appendPacked(pair, T_ID, Token.DEFAULT_CHANNEL, 257, 257, 1, 0, null); // chunk 1 slot 1: packed on-channel
		tl.getFast(256); // materialize slot 256 ONLY -> chunk 1 is now MIXED (slot 256 object hidden, slot 257 packed on-channel!)
		assertEquals(257, tl.scanPackedOnChannel(0, tl.size, Token.DEFAULT_CHANNEL));
		long mixHit = tl.scanPackedOnChannelIndexAndType(0, tl.size, Token.DEFAULT_CHANNEL);
		assertEquals(257, (int) (mixHit >>> 32));
		assertEquals(T_ID, (int) mixHit);
		// Object-only chunk null slot returns -2L
		tl.chunkAt(0)[5] = null;
		assertEquals(-2L, tl.scanPackedOnChannelIndexAndType(0, tl.size, Token.DEFAULT_CHANNEL));
	}

	@Test
	public void m3CompetingCrlfSimultaneousSkipHiddenPureLfAndConcurrentClearStress() throws Exception {
		// 1. WS : [ \t]+ -> skip ; CRLF : [ \t]+ '\r' '\n' ; on "   \r\n" (crFree=false must not split CRLF!)
		ATN crlfCompAtn = new ATN(ATNType.LEXER, 3);
		crlfCompAtn.ruleToStartState = new RuleStartState[3];
		crlfCompAtn.ruleToStopState = new RuleStopState[3];
		crlfCompAtn.ruleToTokenType = new int[] { 1, 2, 3 }; // 1=WS(skip), 2=CRLF, 3=ID
		crlfCompAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState ms1 = addState(crlfCompAtn, new TokensStartState());
		crlfCompAtn.modeToStartState.add(ms1);
		crlfCompAtn.defineDecisionState(ms1);
		IntervalSet spTab = IntervalSet.of(' '); spTab.add('\t');
		// Rule 0: [ \t]+ -> skip
		RuleStartState cr0 = newRule(crlfCompAtn, 0);
		PlusBlockStartState cr0b = addState(crlfCompAtn, new PlusBlockStartState());
		BlockEndState cr0e = addState(crlfCompAtn, new BlockEndState());
		PlusLoopbackState cr0l = addState(crlfCompAtn, new PlusLoopbackState());
		BasicState cr0a = addState(crlfCompAtn, new BasicState());
		cr0b.endState = cr0e; cr0b.loopBackState = cr0l; crlfCompAtn.defineDecisionState(cr0l);
		cr0.addTransition(new EpsilonTransition(cr0b));
		cr0b.addTransition(new SetTransition(cr0e, spTab));
		cr0e.addTransition(new EpsilonTransition(cr0l));
		cr0l.addTransition(new EpsilonTransition(cr0b));
		cr0l.addTransition(new EpsilonTransition(cr0a));
		cr0a.addTransition(new ActionTransition(cr0.stopState, 0, 0, false));
		ms1.addTransition(new EpsilonTransition(cr0));
		// Rule 1: [ \t]+ '\r' '\n'
		RuleStartState cr1 = newRule(crlfCompAtn, 1);
		PlusBlockStartState cr1b = addState(crlfCompAtn, new PlusBlockStartState());
		BlockEndState cr1e = addState(crlfCompAtn, new BlockEndState());
		PlusLoopbackState cr1l = addState(crlfCompAtn, new PlusLoopbackState());
		BasicState cr1m = addState(crlfCompAtn, new BasicState());
		cr1b.endState = cr1e; cr1b.loopBackState = cr1l; crlfCompAtn.defineDecisionState(cr1l);
		cr1.addTransition(new EpsilonTransition(cr1b));
		cr1b.addTransition(new SetTransition(cr1e, spTab));
		cr1e.addTransition(new EpsilonTransition(cr1l));
		cr1l.addTransition(new EpsilonTransition(cr1b));
		cr1l.addTransition(new AtomTransition(cr1m, '\r'));
		cr1m.addTransition(new AtomTransition(cr1.stopState, '\n'));
		ms1.addTransition(new EpsilonTransition(cr1));
		// Rule 2: [a-z]+
		RuleStartState cr2 = newRule(crlfCompAtn, 2);
		cr2.addTransition(new RangeTransition(cr2.stopState, 'a', 'z'));
		ms1.addTransition(new EpsilonTransition(cr2));
		crlfCompAtn.modeToDFA = new DFA[] { new DFA(ms1, 0) };
		finalizeAtnStates(crlfCompAtn);

		String s1 = "   \r\na   b";
		String ref1 = snapshotTokens(new CommonTokenStream(new TestLexer(crlfCompAtn, new ANTLRInputStream(s1))));
		for (CodePointCharStream cs : allFourStreams(s1)) {
			assertEquals(ref1, snapshotTokens(new CommonTokenStream(new TestLexer(crlfCompAtn, cs))));
		}
		assertFalse(crlfCompAtn.modeToDFA[0].isFastSkipCrFree());
		assertFalse(crlfCompAtn.modeToDFA[0].hasFastSkipCrSelfLoops());

		// 2. WS : [ \t\r]+ -> skip ; WIN_NL : '\r' '\n' ; on "\r\n" and "  \r\n" (provesCrSelfLoop rejects!)
		ATN winNlAtn = new ATN(ATNType.LEXER, 3);
		winNlAtn.ruleToStartState = new RuleStartState[3];
		winNlAtn.ruleToStopState = new RuleStopState[3];
		winNlAtn.ruleToTokenType = new int[] { 1, 2, 3 };
		winNlAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		TokensStartState ms2 = addState(winNlAtn, new TokensStartState());
		winNlAtn.modeToStartState.add(ms2);
		winNlAtn.defineDecisionState(ms2);
		IntervalSet spTabCr = IntervalSet.of(' '); spTabCr.add('\t'); spTabCr.add('\r');
		RuleStartState w0 = newRule(winNlAtn, 0);
		PlusBlockStartState w0b = addState(winNlAtn, new PlusBlockStartState());
		BlockEndState w0e = addState(winNlAtn, new BlockEndState());
		PlusLoopbackState w0l = addState(winNlAtn, new PlusLoopbackState());
		BasicState w0a = addState(winNlAtn, new BasicState());
		w0b.endState = w0e; w0b.loopBackState = w0l; winNlAtn.defineDecisionState(w0l);
		w0.addTransition(new EpsilonTransition(w0b));
		w0b.addTransition(new SetTransition(w0e, spTabCr));
		w0e.addTransition(new EpsilonTransition(w0l));
		w0l.addTransition(new EpsilonTransition(w0b));
		w0l.addTransition(new EpsilonTransition(w0a));
		w0a.addTransition(new ActionTransition(w0.stopState, 0, 0, false));
		ms2.addTransition(new EpsilonTransition(w0));
		RuleStartState w1 = newRule(winNlAtn, 1);
		BasicState w1m = addState(winNlAtn, new BasicState());
		w1.addTransition(new AtomTransition(w1m, '\r'));
		w1m.addTransition(new AtomTransition(w1.stopState, '\n'));
		ms2.addTransition(new EpsilonTransition(w1));
		RuleStartState w2 = newRule(winNlAtn, 2);
		w2.addTransition(new RangeTransition(w2.stopState, 'a', 'z'));
		ms2.addTransition(new EpsilonTransition(w2));
		winNlAtn.modeToDFA = new DFA[] { new DFA(ms2, 0) };
		finalizeAtnStates(winNlAtn);

		for (String s2 : new String[] { "\r\na", "  \r\na" }) {
			String ref2 = snapshotTokens(new CommonTokenStream(new TestLexer(winNlAtn, new ANTLRInputStream(s2))));
			for (CodePointCharStream cs : allFourStreams(s2)) {
				assertEquals(ref2, snapshotTokens(new CommonTokenStream(new TestLexer(winNlAtn, cs))));
			}
		}
		assertFalse("Competing WIN_NL must reject crSelfLoops", winNlAtn.modeToDFA[0].hasFastSkipCrSelfLoops());

		// 3. Simultaneous HWS : [ \t]+ -> skip ; FF : '\f'+ -> channel(HIDDEN) ; NL : '\n'+ ; (tests M2 fix + pure-LF!)
		ATN dualAtn = new ATN(ATNType.LEXER, 4);
		dualAtn.ruleToStartState = new RuleStartState[4];
		dualAtn.ruleToStopState = new RuleStopState[4];
		dualAtn.ruleToTokenType = new int[] { 1, 2, 3, 4 };
		dualAtn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN) };
		TokensStartState ms3 = addState(dualAtn, new TokensStartState());
		dualAtn.modeToStartState.add(ms3);
		dualAtn.defineDecisionState(ms3);
		// Rule 0: [ \t]+ -> skip
		RuleStartState d0 = newRule(dualAtn, 0);
		PlusBlockStartState d0b = addState(dualAtn, new PlusBlockStartState());
		BlockEndState d0e = addState(dualAtn, new BlockEndState());
		PlusLoopbackState d0l = addState(dualAtn, new PlusLoopbackState());
		BasicState d0a = addState(dualAtn, new BasicState());
		d0b.endState = d0e; d0b.loopBackState = d0l; dualAtn.defineDecisionState(d0l);
		d0.addTransition(new EpsilonTransition(d0b));
		d0b.addTransition(new SetTransition(d0e, spTab));
		d0e.addTransition(new EpsilonTransition(d0l));
		d0l.addTransition(new EpsilonTransition(d0b));
		d0l.addTransition(new EpsilonTransition(d0a));
		d0a.addTransition(new ActionTransition(d0.stopState, 0, 0, false));
		ms3.addTransition(new EpsilonTransition(d0));
		// Rule 1: '\f'+ -> channel(HIDDEN)
		RuleStartState d1 = newRule(dualAtn, 1);
		PlusBlockStartState d1b = addState(dualAtn, new PlusBlockStartState());
		BlockEndState d1e = addState(dualAtn, new BlockEndState());
		PlusLoopbackState d1l = addState(dualAtn, new PlusLoopbackState());
		BasicState d1a = addState(dualAtn, new BasicState());
		d1b.endState = d1e; d1b.loopBackState = d1l; dualAtn.defineDecisionState(d1l);
		d1.addTransition(new EpsilonTransition(d1b));
		d1b.addTransition(new AtomTransition(d1e, '\f'));
		d1e.addTransition(new EpsilonTransition(d1l));
		d1l.addTransition(new EpsilonTransition(d1b));
		d1l.addTransition(new EpsilonTransition(d1a));
		d1a.addTransition(new ActionTransition(d1.stopState, 1, 1, false));
		ms3.addTransition(new EpsilonTransition(d1));
		// Rule 2: '\n'+ (pure-LF rule!)
		RuleStartState d2 = newRule(dualAtn, 2);
		PlusBlockStartState d2b = addState(dualAtn, new PlusBlockStartState());
		BlockEndState d2e = addState(dualAtn, new BlockEndState());
		PlusLoopbackState d2l = addState(dualAtn, new PlusLoopbackState());
		d2b.endState = d2e; d2b.loopBackState = d2l; dualAtn.defineDecisionState(d2l);
		d2.addTransition(new EpsilonTransition(d2b));
		d2b.addTransition(new AtomTransition(d2e, '\n'));
		d2e.addTransition(new EpsilonTransition(d2l));
		d2l.addTransition(new EpsilonTransition(d2b));
		d2l.addTransition(new EpsilonTransition(d2.stopState));
		ms3.addTransition(new EpsilonTransition(d2));
		// Rule 3: [a-z]
		RuleStartState d3 = newRule(dualAtn, 3);
		d3.addTransition(new RangeTransition(d3.stopState, 'a', 'z'));
		ms3.addTransition(new EpsilonTransition(d3));
		dualAtn.modeToDFA = new DFA[] { new DFA(ms3, 0) };
		finalizeAtnStates(dualAtn);

		String s3 = "\f\f a \t\f\f\n\n b";
		String ref3 = snapshotTokens(new CommonTokenStream(new TestLexer(dualAtn, new ANTLRInputStream(s3))));
		for (CodePointCharStream cs : allFourStreams(s3)) {
			TestLexer lx = new TestLexer(dualAtn, cs);
			CommonTokenStream cts = new CommonTokenStream(lx);
			cts.setDiscardOffChannelTokens(true);
			cts.fill();
			assertEquals(ref3, snapshotTokens(cts));
		}
		DFAState dualS0 = dualAtn.modeToDFA[0].s0.get();
		assertTrue(dualS0.hasFastSkipSpaceTabOnly());
		assertTrue(dualS0.hasFastHiddenAny());
		DFAState nlState = dualS0.getLexerTarget('\n');
		assertNotNull(nlState);
		assertTrue(nlState.isStaticAcyclic()); // non-CR/LF acyclic
		assertTrue(nlState.getAsciiSelfLoopSnapshot().lfSelfLoop);

		// 4. Mid-batch setTokenFactory swap in CodePointTokenBatcher & fetchPackedFrontierIndexAndType
		ATN swapFacAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		swapFacAtn.lexerActions = new LexerAction[] {
			new LexerChannelAction(Lexer.HIDDEN),
			new LexerCustomAction(4, 0)
		};
		final TokenFactory customFactory = new CommonTokenFactory(true);
		TestLexer facLex = new TestLexer(swapFacAtn, CharStreams.fromString("  /*a*/  foo  bar;")) {
			@Override
			public void action(RuleContext _localctx, int ruleIndex, int actionIndex) {
				setTokenFactory(customFactory);
			}
		};
		CommonTokenStream facCts = new CommonTokenStream(facLex);
		facCts.setDiscardOffChannelTokens(true);
		facCts.fill();
		assertEquals(5, facCts.size()); // /*a*/, foo, bar, ';', EOF
		assertEquals("foo", ((CommonToken) facCts.get(1)).text); // customFactory(copyText=true) actually ran!

		// 5. Concurrent DFA.clear() + initStaticFastHiddenLo/SkipLo + CodePointLexerRunner stress test
		final ATN raceAtn = buildLexerAtn(WsMode.HIDDEN_CRLF);
		final String raceInput = "  \r\n/* block\ncomment */  if   foo;  \r\n  bar; ";
		final String expectedRace = snapshotTokens(new CommonTokenStream(new TestLexer(raceAtn, new ANTLRInputStream(raceInput))));
		final java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
		Thread[] threads = new Thread[4];
		for (int ti = 0; ti < threads.length; ti++) {
			final int tid = ti;
			threads[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int iter = 0; iter < 150 && failure.get() == null; iter++) {
							if (tid == 0 && (iter % 15 == 0)) {
								raceAtn.modeToDFA[0].clear();
							}
							CodePointCharStream cs = (iter % 2 == 0)
								? CharStreams.fromString(raceInput)
								: CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(
									ByteBuffer.wrap(raceInput.getBytes(StandardCharsets.ISO_8859_1))));
							TestLexer lx = new TestLexer(raceAtn, cs);
							CommonTokenStream cts = new CommonTokenStream(lx);
							cts.setDiscardOffChannelTokens((iter & 1) == 0);
							String actual = snapshotTokens(cts);
							if (!expectedRace.equals(actual)) {
								failure.compareAndSet(null, new AssertionError("Mismatch: " + actual));
								return;
							}
						}
					}
					catch (Throwable t) {
						failure.compareAndSet(null, t);
					}
				}
			});
			threads[ti].start();
		}
		for (Thread th : threads) {
			th.join(15000);
			assertFalse("Worker thread timed out", th.isAlive());
		}
		if (failure.get() != null) {
			throw new AssertionError("Concurrent race failure", failure.get());
		}
	}
}
