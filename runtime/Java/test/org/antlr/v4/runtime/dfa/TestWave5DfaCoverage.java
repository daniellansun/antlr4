/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 5 DFA and flat-lexer specialization paths:
 * {@link DFAState#getTarget} {@code minEdgeIndex != 0} direct {@link HashEdgeMap}
 * lookup (hit and miss), {@link FlatLexerState} {@code PROBE_ACTIVE_FLAG} gating
 * and clear/invalidate atomicity, and {@link FlatLexerTable}'s three chunk
 * specializations ({@code scanChunkDirectSpaceTab}, {@code scanChunkCompressedExt},
 * and {@link FlatLexerTableSupport#scanChunkGeneral} with {@code CHUNK_EMIT_HIDDEN}).
 */
public class TestWave5DfaCoverage {

	@Test
	public void testDfaStateSparseHashHitAndMissBypassSlowPath() {
		EmptyEdgeMap<DFAState> parserEmpty = new EmptyEdgeMap<DFAState>(-1, 512);
		DFAState tA = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		DFAState tB = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		DFAState st = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		st.setTarget(5, tA);
		st.setTarget(21, tB);
		st.setTarget(49, tA);
		assertTrue(st.edges instanceof HashEdgeMap);
		assertSame(tA, st.getTarget(5));
		assertSame(tB, st.getTarget(21));
		assertSame(tA, st.getTarget(49));
		assertNull(st.getTarget(100));
		assertNull(st.getTarget(Token.EOF));

		// Zero-based lexer state still falls back to asciiEdges when edges is HashEdgeMap
		EmptyEdgeMap<DFAState> lexEmpty = new EmptyEdgeMap<DFAState>(0, 0x10FFFF);
		DFAState lex = new DFAState(lexEmpty, lexEmpty, new ATNConfigSet());
		lex.setTarget('x', tA);
		lex.setTarget(0x0100, tB);
		lex.setTarget(0x0200, tA);
		assertTrue(lex.edges instanceof HashEdgeMap);
		assertSame(tB, lex.getTarget(0x0100));
		assertSame(tA, lex.getTarget('x'));
		assertNull(lex.getTarget('y'));
	}

	@Test
	public void testFlatLexerStateProbeActivationClearAndPostClearBackoff() {
		FlatLexerState state = new FlatLexerState();
		// Before probing activates, noteAsciiEdge is a zero-atomic no-op.
		state.noteAsciiEdge();
		state.noteAsciiEdge();
		assertEquals(0, state.edgeTick);

		// advanceStability arms PROBE_ACTIVE_FLAG and syncs stateAndStable.
		assertFalse(state.advanceStability(10, 64, 0));
		state.noteAsciiEdge();
		assertEquals(1, state.edgeTick);

		// resetAfterInvalidate keeps probing armed and increments rebuild count.
		state.resetAfterInvalidate(10);
		state.noteAsciiEdge();
		assertEquals(2, state.edgeTick);

		// resetForClear snapshots epochStartEdgeTick and disarms PROBE_ACTIVE_FLAG.
		state.resetForClear();
		assertEquals(2, state.epochStartEdgeTick);
		assertEquals(2, state.lastEdgeTick);
		state.noteAsciiEdge();
		assertEquals("noteAsciiEdge must remain inert after clear until probing resumes", 2, state.edgeTick);

		// Post-clear backoff (clearEpoch > 0) requires >= 4096 << min(clearEpoch, 3) capped at 32768
		assertFalse(state.advanceStability(10, 256, 3)); // syncs stateAndStable & arms probing
		for (int i = 0; i < 127; i++) {
			assertFalse(state.advanceStability(10, 256, 3));
		}
		assertTrue("32768 tokens (128 * 256) must reach MAX_POST_CLEAR_WARMUP_THRESHOLD",
			state.advanceStability(10, 256, 3));
	}

	@Test
	public void testFlatLexerTableSpecializationsDirectCompressedAndHiddenEmit() {
		// 1. Direct byte[] + space/tab-only skip -> scanChunkDirectSpaceTab
		ATN directAtn = buildLexerAtn(4, false, true);
		String directSrc = repeat("foo bar\t+;\n", 120) + "end\n";
		List<Token> directTokens = lexViaFlatTable(directAtn, directSrc, -1, true, false);
		assertTrue(directTokens.size() > 400);
		assertEquals("foo", directTokens.get(0).getText());
		assertEquals("bar", directTokens.get(1).getText());
		assertEquals("+", directTokens.get(2).getText());
		assertEquals(";", directTokens.get(3).getText());

		// 2. Compressed short[] (> 48 rules) + extended multi-line skip -> scanChunkCompressedExt
		ATN compAtn = buildLexerAtn(52, false, false);
		String compSrc = repeat("alpha \r\n\t beta + ;\n", 120) + "omega";
		List<Token> compTokens = lexViaFlatTable(compAtn, compSrc, -1, false, false);
		assertTrue(compTokens.size() > 400);
		assertEquals("alpha", compTokens.get(0).getText());
		assertEquals("beta", compTokens.get(1).getText());
		assertEquals(2, compTokens.get(1).getLine());

		// 3. Compressed short[] + hidden-channel WS (keepChannel == -1 -> scanChunkGeneral + CHUNK_EMIT_HIDDEN)
		ATN hiddenAtn = buildLexerAtn(52, true, false);
		String hiddenSrc = repeat("id \n\t id2 + ;\r\n", 120) + "tail";
		List<Token> keepTokens = lexViaFlatTable(hiddenAtn, hiddenSrc, -1, false, true);
		assertTrue(keepTokens.size() > 600);
		assertEquals("id", keepTokens.get(0).getText());
		assertEquals(Token.DEFAULT_CHANNEL, keepTokens.get(0).getChannel());
		assertEquals(Lexer.HIDDEN, keepTokens.get(1).getChannel());
		assertEquals(" \n\t ", keepTokens.get(1).getText());
		assertEquals("id2", keepTokens.get(2).getText());
		assertEquals(2, keepTokens.get(2).getLine());

		// 4. Same hidden-channel ATN with discard off-channel (keepChannel == 0 -> scanChunkCompressedExt)
		List<Token> discardTokens = lexViaFlatTable(hiddenAtn, hiddenSrc, Token.DEFAULT_CHANNEL, false, true);
		assertEquals("id", discardTokens.get(0).getText());
		assertEquals("id2", discardTokens.get(1).getText());
		assertEquals(2, discardTokens.get(1).getLine());
		for (int i = 0; i < discardTokens.size() - 1; i++) {
			assertEquals(Token.DEFAULT_CHANNEL, discardTokens.get(i).getChannel());
		}

		// 5. Verify packCompactRecord bit-field encoding round-trip
		long rec = FlatLexerTable.packCompactRecord(1234, 7, ((5 + 1) << 2) | 1, 42, 19);
		assertEquals(1234, (int) (rec >>> FlatLexerTable.COMPACT_START_SHIFT));
		assertEquals(7, (int) ((rec >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL));
		assertEquals(5, (int) (((rec >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1));
		assertEquals(1, (int) ((rec >>> FlatLexerTable.COMPACT_CHANNEL_SHIFT) & 0x3L));
		assertEquals(42, (int) ((rec >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL));
		assertEquals(19, (int) (rec & 0x3FFL));
	}

	private static List<Token> lexViaFlatTable(final ATN atn,
											   String text,
											   int keepChannel,
											   boolean expectDirect,
											   boolean expectHiddenEmit)
	{
		// Warm DFA first, then explicitly build and publish FlatLexerTable, then lex through CommonTokenStream.fill().
		Lexer warm = newSyntheticLexer(atn, text);
		CommonTokenStream warmCts = new CommonTokenStream(warm);
		warmCts.fill();

		DFA dfa = atn.modeToDFA[0];
		FlatLexerTable tbl = FlatLexerTableBuilder.build(dfa, dfa.s0.get(), dfa.getClearEpoch(), 0);
		assertNotNull(tbl);
		if (expectDirect) {
			assertNotNull(tbl.directTrans);
		}
		else {
			assertNull(tbl.directTrans);
			assertNotNull(tbl.trans);
		}
		if (expectHiddenEmit) {
			assertTrue("Hidden whitespace grammar must resolve fastHiddenEmitWord", tbl.fastHiddenEmitWord != 0);
		}
		dfa.casFlatLexer(dfa.rawFlatLexer(), tbl);

		Lexer lex = newSyntheticLexer(atn, text);
		CommonTokenStream cts = new CommonTokenStream(lex);
		if (keepChannel >= 0) {
			cts.setDiscardOffChannelTokens(true);
		}
		cts.fill();
		return cts.getTokens();
	}

	private static Lexer newSyntheticLexer(final ATN atn, String text) {
		return new Lexer(CharStreams.fromString(text)) {
			{ this._interp = new LexerATNSimulator(this, atn); removeErrorListeners(); }
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Wave5Flat.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static String repeat(String s, int n) {
		StringBuilder sb = new StringBuilder(s.length() * n);
		for (int i = 0; i < n; i++) {
			sb.append(s);
		}
		return sb.toString();
	}

	private static ATN buildLexerAtn(int totalRules, boolean hiddenWs, boolean spaceTabOnly) {
		ATN atn = new ATN(ATNType.LEXER, totalRules);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		for (int i = 0; i < totalRules; i++) {
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.lexerActions = new LexerAction[] {
			hiddenWs ? new LexerChannelAction(Lexer.HIDDEN) : LexerSkipAction.INSTANCE
		};

		TokensStartState modeStart = addState(atn, new TokensStartState());
		atn.modeToStartState.add(modeStart);
		atn.defineDecisionState(modeStart);

		// Rule 0: ID = [a-z][a-z0-9]*
		RuleStartState r0 = newRule(atn, 0);
		BasicState idMid = addState(atn, new BasicState());
		PlusBlockStartState idTail = addState(atn, new PlusBlockStartState());
		BlockEndState idEnd = addState(atn, new BlockEndState());
		PlusLoopbackState idLoop = addState(atn, new PlusLoopbackState());
		idTail.endState = idEnd;
		idTail.loopBackState = idLoop;
		atn.defineDecisionState(idLoop);
		r0.addTransition(new RangeTransition(idMid, 'a', 'z'));
		idMid.addTransition(new EpsilonTransition(idTail));
		idMid.addTransition(new EpsilonTransition(r0.stopState));
		IntervalSet idChars = IntervalSet.of('a', 'z');
		idChars.add('0', '9');
		idTail.addTransition(new SetTransition(idEnd, idChars));
		idEnd.addTransition(new EpsilonTransition(idLoop));
		idLoop.addTransition(new EpsilonTransition(idTail));
		idLoop.addTransition(new EpsilonTransition(r0.stopState));
		modeStart.addTransition(new EpsilonTransition(r0));

		// Rule 1: WS -> skip or channel(HIDDEN)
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
		if (!spaceTabOnly) {
			ws.add('\r');
			ws.add('\n');
		}
		wsBlk.addTransition(new SetTransition(wsEnd, ws));
		wsEnd.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsBlk));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsAct.addTransition(new ActionTransition(r1.stopState, 1, 0, false));
		modeStart.addTransition(new EpsilonTransition(r1));

		// Rule 2: '+' ; Rule 3: ';' or '\n'
		RuleStartState r2 = newRule(atn, 2);
		r2.addTransition(new AtomTransition(r2.stopState, '+'));
		modeStart.addTransition(new EpsilonTransition(r2));

		RuleStartState r3 = newRule(atn, 3);
		r3.addTransition(new AtomTransition(r3.stopState, ';'));
		modeStart.addTransition(new EpsilonTransition(r3));

		if (spaceTabOnly && totalRules > 4) {
			RuleStartState rNl = newRule(atn, 4);
			rNl.addTransition(new AtomTransition(rNl.stopState, '\n'));
			modeStart.addTransition(new EpsilonTransition(rNl));
		}
		else if (spaceTabOnly) {
			r3.addTransition(new AtomTransition(r3.stopState, '\n'));
		}

		int startExtra = (spaceTabOnly && totalRules > 4) ? 5 : 4;
		for (int i = startExtra; i < totalRules; i++) {
			RuleStartState rk = newRule(atn, i);
			rk.addTransition(new AtomTransition(rk.stopState, 0x0100 + i));
			modeStart.addTransition(new EpsilonTransition(rk));
		}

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
}
