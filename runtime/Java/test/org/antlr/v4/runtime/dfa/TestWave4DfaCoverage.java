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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted unit tests covering Wave 4 DFA and flat-lexer optimizations:
 * {@link DFAState#getTarget} 2-level {@code <= 35 B} lookup across
 * {@link SingletonEdgeMap}, {@link HashEdgeMap}, and lexer {@code asciiEdges}
 * fallback; {@link FlatLexerTableBuilder} ATN rule/state threshold gating
 * direct {@code byte[]} vs compressed {@code short[]} storage;
 * {@link FlatLexerState} warmup threshold scaling above {@code edgeTick > 128};
 * and {@link FlatLexerTableSupport#scanLeadingRun} packed terminating ASCII char.
 */
public class TestWave4DfaCoverage {

	@Test
	public void testDfaStateGetTargetSparseAndLexerAsciiFallback() {
		// Parser state (minEdgeIndex = -1, wide range > 256 so 3 entries stay HashEdgeMap):
		EmptyEdgeMap<DFAState> parserEmpty = new EmptyEdgeMap<DFAState>(-1, 512);
		DFAState targetA = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		DFAState targetB = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());

		DFAState emptyState = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		assertNull(emptyState.getTarget(5));

		DFAState single = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		single.setTarget(42, targetA);
		assertSame(targetA, single.getTarget(42));
		assertNull(single.getTarget(7));

		DFAState hash = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		int[] syms = new int[] { 3, 17, 45 };
		for (int i = 0; i < syms.length; i++) {
			hash.setTarget(syms[i], (i & 1) == 0 ? targetA : targetB);
		}
		assertTrue(hash.edges instanceof HashEdgeMap);
		assertSame(targetA, hash.getTarget(3));
		assertSame(targetB, hash.getTarget(17));
		assertNull(hash.getTarget(99));

		// Lexer state (minEdgeIndex = 0, maxIndex > 0xFFFF): ASCII stored in asciiEdges + non-ASCII in HashEdgeMap
		EmptyEdgeMap<DFAState> lexEmpty = new EmptyEdgeMap<DFAState>(0, 0x10FFFF);
		DFAState lexState = new DFAState(lexEmpty, lexEmpty, new ATNConfigSet());
		lexState.setTarget('a', targetA);
		// Only ASCII edge -> edges is still EmptyEdgeMap; getTarget('a') falls back to asciiEdges
		assertSame(targetA, lexState.getTarget('a'));
		assertNull(lexState.getTarget('b'));
		assertNull(lexState.getTarget(-1));

		// Add two non-ASCII edges so edges becomes HashEdgeMap while ASCII stays in asciiEdges
		lexState.setTarget(0x00E9, targetB);
		lexState.setTarget(0x03B1, targetA);
		assertTrue(lexState.edges instanceof HashEdgeMap);
		assertSame(targetB, lexState.getTarget(0x00E9));
		assertSame(targetA, lexState.getTarget(0x03B1));
		assertSame("getTarget(ascii) must still resolve asciiEdges when edges is HashEdgeMap",
			targetA, lexState.getTarget('a'));
		assertNull(lexState.getTarget('z'));
	}

	@Test
	public void testFlatLexerTableBuilderDirectByteVsCompressedAtnGate() {
		// Small ATN (2 rules <= 48, few states <= 512) -> directTrans != null (direct byte[])
		ATN smallAtn = buildMiniLexerAtn(2);
		DFA smallDfa = smallAtn.modeToDFA[0];
		populateMiniDfa(smallAtn, "foo bar\n");
		FlatLexerTable smallTable = FlatLexerTableBuilder.build(smallDfa, smallDfa.s0.get(), 1, 0);
		assertNotNull(smallTable);
		assertNotNull("Small lexer ATN must select direct byte[] transitions", smallTable.directTrans);

		// Large ATN (50 rules > DIRECT_BYTE_MAX_ATN_RULES = 48) -> compressed short[] from Build #1
		ATN largeAtn = buildMiniLexerAtn(50);
		DFA largeDfa = largeAtn.modeToDFA[0];
		populateMiniDfa(largeAtn, "foo bar\n");
		assertTrue(largeDfa.states.size() <= FlatLexerTableBuilder.DIRECT_BYTE_MAX_STATES);
		FlatLexerTable largeTable = FlatLexerTableBuilder.build(largeDfa, largeDfa.s0.get(), 1, 0);
		assertNotNull(largeTable);
		assertNull("Large lexer ATN (> 48 rules) must select compressed short[] on Build #1", largeTable.directTrans);
		assertNotNull(largeTable.trans);
	}

	@Test
	public void testFlatLexerStateTickThresholdScalingAndScanLeadingRunPackedChar() {
		FlatLexerState state = new FlatLexerState();
		// Small tick (<= 128): activates promptly at FLAT_LEXER_STABLE_TOKENS (1024)
		state.edgeTick = 80;
		assertFalse(state.advanceStability(40, 256)); // syncs lastStateCount/lastEdgeTick
		boolean readySmall = false;
		for (int i = 0; i < 6; i++) {
			if (state.advanceStability(40, 256)) {
				readySmall = true;
				break;
			}
		}
		assertTrue("Small lexer (tick <= 128) must reach stability within 6 x 256 probes", readySmall);

		// Medium tick (274 > 128): requires 274 << 5 = 8768 stable tokens (> 7097 tokens of 1 file)
		FlatLexerState medState = new FlatLexerState();
		medState.edgeTick = 274;
		assertFalse(medState.advanceStability(127, 256)); // sync
		// 20 probes * 256 = 5120 < 8768 -> must NOT trigger mid-file
		for (int i = 0; i < 20; i++) {
			assertFalse(medState.advanceStability(127, 256));
		}
		// 15 more probes * 256 = 8960 >= 8768 -> triggers cleanly after file 0 completes
		boolean readyMed = false;
		for (int i = 0; i < 16; i++) {
			if (medState.advanceStability(127, 256)) {
				readyMed = true;
				break;
			}
		}
		assertTrue("Medium lexer (tick=274) must reach stability after >= 8768 tokens", readyMed);

		// Verify FlatLexerTableSupport.scanLeadingRun packs terminating ASCII char in bits 54..60
		long wsMask = (1L << ' ') | (1L << '\t') | (1L << '\r') | (1L << '\n');
		String sample = "  \r\n\t  abc";
		long packed = FlatLexerTableSupport.scanLeadingRun(sample, sample.length(), 0, wsMask, true);
		assertTrue(packed >= 0L);
		assertEquals(7, (int) (packed & 0xFFFFFL));
		assertEquals(1, (int) ((packed >>> 40) & 0x3FFFL)); // 1 line break
		assertEquals(4, (int) ((packed >>> 20) & 0xFFFFFL)); // lineStartPos right after \r\n
		assertEquals('a', (int) (packed >>> 54));            // terminating char packed in bits 54..60
	}

	private static ATN buildMiniLexerAtn(int totalRules) {
		ATN atn = new ATN(ATNType.LEXER, totalRules);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		for (int i = 0; i < totalRules; i++) {
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(Lexer.HIDDEN) };

		TokensStartState modeStart = addState(atn, new TokensStartState());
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
		ws.add('\t'); ws.add('\r'); ws.add('\n');
		wsBlk.addTransition(new SetTransition(wsEnd, ws));
		wsEnd.addTransition(new EpsilonTransition(wsLoop));
		wsLoop.addTransition(new EpsilonTransition(wsBlk));
		wsLoop.addTransition(new EpsilonTransition(wsAct));
		wsAct.addTransition(new ActionTransition(r1.stopState, 1, 0, false));
		modeStart.addTransition(new EpsilonTransition(r1));

		// Extra dummy keyword rules to scale ATN rule count above DIRECT_BYTE_MAX_ATN_RULES
		for (int i = 2; i < totalRules; i++) {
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

	private static void populateMiniDfa(final ATN atn, String text) {
		Lexer lex = new Lexer(CharStreams.fromString(text)) {
			{ this._interp = new LexerATNSimulator(this, atn); removeErrorListeners(); }
			@Override public String[] getRuleNames() { return new String[atn.ruleToStartState.length]; }
			@Override public String getGrammarFileName() { return "Mini.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		CommonTokenStream cts = new CommonTokenStream(lex);
		cts.fill();
		assertTrue(cts.size() >= 2);
		assertEquals(Token.EOF, cts.get(cts.size() - 1).getType());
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
