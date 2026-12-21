/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerSkipAction;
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
 * Package-private unit tests covering Wave 2 {@link FlatLexerState},
 * {@link FlatLexerTable}, {@link HashEdgeMap}, and {@link DFAStateEdgeSupport}
 * edge cases and backoff invariants.
 */
public class TestWave2DfaAndFlatLexerCoverage {

	@Test
	public void testFlatLexerStateClearEpochBackoffAndConcurrentBuildGuards() {
		FlatLexerState st = new FlatLexerState();
		// clearEpoch == 0 uses base threshold max(512, min(clampedStates << 4, 2048))
		assertFalse(st.advanceStability(2, 256, 0));
		assertFalse(st.advanceStability(2, 256, 0));
		assertTrue(st.advanceStability(2, 256, 0));

		// Rebuild backoff doubles threshold per invalidation (capped at << 2)
		st.resetAfterInvalidate(2);
		assertFalse(st.advanceStability(2, 256, 0)); // 256 < 1024
		assertFalse(st.advanceStability(2, 256, 0)); // 512 < 1024
		assertFalse(st.advanceStability(2, 256, 0)); // 768 < 1024
		assertTrue(st.advanceStability(2, 256, 0));  // 1024 >= 1024

		// Post-clear warmups back off to avoid cold-build thrashing (4096 << min(clearEpoch, 3),
		// capped at MAX_POST_CLEAR_WARMUP_THRESHOLD = 32768) without starving long-lived servers.
		st.resetForClear();
		assertFalse(st.advanceStability(2, 256, 1)); // initializes lastStateCount=2
		for (int i = 0; i < 31; i++) {
			assertFalse(st.advanceStability(2, 256, 1)); // 256..7936 < 8192
		}
		assertTrue(st.advanceStability(2, 256, 1));  // 8192 >= 8192

		// Repeated clears cap at MAX_POST_CLEAR_WARMUP_THRESHOLD (32768)
		st.resetForClear();
		assertFalse(st.advanceStability(2, 256, 5)); // initializes lastStateCount=2
		for (int i = 0; i < 127; i++) {
			assertFalse(st.advanceStability(2, 256, 5)); // 256..32512 < 32768
		}
		assertTrue(st.advanceStability(2, 256, 5));  // 32768 >= 32768

		// Huge curStates clamps cleanly without signed shift overflow
		st.resetForClear();
		assertFalse(st.advanceStability(Integer.MAX_VALUE, 256, 5));
		assertFalse(st.advanceStability(Integer.MAX_VALUE, 256, 5));

		// resetAfterInvalidate saturates rebuilds cleanly at 0xFFFF
		st.missesAndRebuilds = 0xFFFF << 16;
		st.resetAfterInvalidate(2);
		assertEquals(0xFFFF, st.missesAndRebuilds >>> 16);

		// buildAndPublish returns existing table when epoch & ds0 match, and null on building marker
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState start = new TokensStartState();
		lexAtn.addState(start);
		lexAtn.modeToStartState.add(start);
		lexAtn.modeToDFA = new DFA[] { new DFA(start, 0) };
		DFA dfa = lexAtn.modeToDFA[0];
		DFAState ds0 = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		dfa.s0.set(ds0);
		int ep = dfa.getClearEpoch();

		// Install building marker -> buildAndPublish & scanFlatStringBatch return null / -1 without stealing marker
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(ep);
		assertTrue(dfa.casFlatLexer(null, marker));
		assertNull(st.buildAndPublish(dfa, ds0));
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1, dfa.scanFlatStringBatch("a", 1, new long[8], 8, new int[6]));

		// Swap marker for a dummy real table -> buildAndPublish returns existing table
		FlatLexerTable dummy = new FlatLexerTable(dfa, ds0, ep, 1, 0,
			new short[128], null, null, 0, null, new int[2], new long[4],
			0L, false, false, 0L, -1, false, 0);
		assertTrue(dfa.casFlatLexer(marker, dummy));
		assertSame(dummy, st.buildAndPublish(dfa, ds0));
		assertTrue(dfa.ensureFlatLexerReady(1));

		// Saturated lock-free recordMiss fast-exits without invalidating when DFA is unchanged
		FlatLexerState dfaFs = new FlatLexerState();
		dfaFs.missesAndRebuilds = FlatLexerTable.REBUILD_MISS_THRESHOLD;
		dfaFs.recordMiss(dfa, dummy);
		assertSame(dummy, dfa.rawFlatLexer());

		// invalidateFlatLexerIfSame atomically clears flatLexer and increments rebuild count
		dfa.invalidateFlatLexerIfSame(dummy);
		assertNull(dfa.rawFlatLexer());
	}

	@Test
	public void testHashEdgeMapDirectGrowthBelowPromotionLimit() {
		// minIndex == 0, maxIndex in [32, 255], size < 5, key in [16, 31] -> grows direct HashEdgeMap(32)
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState start = new TokensStartState();
		lexAtn.addState(start);
		DFA dfa = new DFA(start, 0);
		AbstractEdgeMap<DFAState> map = EmptyEdgeMap.<DFAState>forDfa(0, 64);
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState s1 = new DFAState(dfa, new ATNConfigSet());
		DFAState s2 = new DFAState(dfa, new ATNConfigSet());
		DFAState s20 = new DFAState(dfa, new ATNConfigSet());
		map = map.put(0, s0);
		map = map.put(1, s1);
		map = map.put(2, s2);
		assertTrue(map instanceof HashEdgeMap);
		AbstractEdgeMap<DFAState> grown = map.put(20, s20);
		assertTrue(grown instanceof HashEdgeMap);
		assertSame(s0, grown.get(0));
		assertSame(s20, grown.get(20));

		// Verify DFAStateEdgeSupport.putNonAsciiEdge promotes precedence s0.fastEdges cleanly
		DFAState precS0 = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 128), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		DFAState target0 = new DFAState(dfa, new ATNConfigSet());
		DFAState target1 = new DFAState(dfa, new ATNConfigSet());
		DFAState target2 = new DFAState(dfa, new ATNConfigSet());
		DFAState target20 = new DFAState(dfa, new ATNConfigSet());
		precS0.setTarget(0, target0);
		precS0.setTarget(1, target1);
		precS0.setTarget(2, target2);
		precS0.setTarget(20, target20);
		assertSame(target0, precS0.getTarget(0));
		assertSame(target20, precS0.getTarget(20));

		// Also exercise k >= 16 initial direct-32 promotion in putNonAsciiEdge
		DFAState precHigh = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 128), dfa.getEmptyContextEdgeMap(), new ATNConfigSet());
		precHigh.setTarget(20, target20);
		assertSame(target20, precHigh.getTarget(20));
		assertTrue(precHigh.edges instanceof HashEdgeMap);
	}

	@Test
	public void testFlatLexerTableSpaceBeforeNonAsciiAndCoordOverflow() {
		// Build a minimal lexer: ID=[a-z]+ (type 1), NL='\n' (type 2), WS=[ \t]+ -> skip (type 3)
		ATN atn = new ATN(ATNType.LEXER, 128);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.modeToStartState.add(modeStart);

		RuleStartState rId = new RuleStartState();
		rId.ruleIndex = 0;
		RuleStopState rIdStop = new RuleStopState();
		rIdStop.ruleIndex = 0;
		rId.stopState = rIdStop;

		RuleStartState rNl = new RuleStartState();
		rNl.ruleIndex = 1;
		RuleStopState rNlStop = new RuleStopState();
		rNlStop.ruleIndex = 1;
		rNl.stopState = rNlStop;

		RuleStartState rWs = new RuleStartState();
		rWs.ruleIndex = 2;
		RuleStopState rWsStop = new RuleStopState();
		rWsStop.ruleIndex = 2;
		rWs.stopState = rWsStop;

		BasicState idBody = new BasicState();
		idBody.ruleIndex = 0;
		BasicState wsBody = new BasicState();
		wsBody.ruleIndex = 2;

		atn.addState(rId);
		atn.addState(rIdStop);
		atn.addState(rNl);
		atn.addState(rNlStop);
		atn.addState(rWs);
		atn.addState(rWsStop);
		atn.addState(idBody);
		atn.addState(wsBody);

		atn.ruleToStartState = new RuleStartState[] { rId, rNl, rWs };
		atn.ruleToStopState = new RuleStopState[] { rIdStop, rNlStop, rWsStop };
		atn.ruleToTokenType = new int[] { 1, 2, 3 };
		atn.lexerActions = new org.antlr.v4.runtime.atn.LexerAction[] { LexerSkipAction.INSTANCE };

		modeStart.addTransition(new EpsilonTransition(rId));
		modeStart.addTransition(new EpsilonTransition(rNl));
		modeStart.addTransition(new EpsilonTransition(rWs));

		IntervalSet az = IntervalSet.of('a', 'z');
		rId.addTransition(new SetTransition(idBody, az));
		idBody.addTransition(new SetTransition(idBody, az));
		idBody.addTransition(new EpsilonTransition(rIdStop));

		rNl.addTransition(new AtomTransition(rNlStop, '\n'));

		IntervalSet spTab = new IntervalSet();
		spTab.add(' ');
		spTab.add('\t');
		rWs.addTransition(new SetTransition(wsBody, spTab));
		wsBody.addTransition(new SetTransition(wsBody, spTab));
		wsBody.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(rWsStop, 2, 0, false));
		atn.modeToDFA = new DFA[] { new DFA(modeStart, 0) };

		final ATN finalAtn = atn;
		Lexer lex = new Lexer(CharStreams.fromString("a b\n")) {
			@Override public String[] getRuleNames() { return new String[] { "ID", "NL", "WS" }; }
			@Override public String getGrammarFileName() { return "Mini.g4"; }
			@Override public ATN getATN() { return finalAtn; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE" }; }
			@Override @Deprecated
			public String[] getTokenNames() { return new String[] { "<INVALID>", "ID", "NL", "WS" }; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, finalAtn));

		// Warm up the lexer DFA and build FlatLexerTable
		StringBuilder warm = new StringBuilder();
		for (int i = 0; i < 400; i++) {
			warm.append("abc \t xyz\n");
		}
		for (int r = 0; r < 4; r++) {
			lex.setInputStream(CharStreams.fromString(warm.toString()));
			CommonTokenStream cts = new CommonTokenStream(lex);
			cts.fill();
		}
		DFA dfa = finalAtn.modeToDFA[0];
		assertNotNull(dfa.rawFlatLexer());

		// Exercise single space followed by ASCII char (" a\n") AND followed by non-ASCII (" \u00e9")
		LexerATNSimulator interp = lex.getInterpreter();
		long[] out = new long[256];
		int params = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_SKIP_ELIGIBLE, -1);

		interp.setLine(1);
		interp.setCharPositionInLine(0);
		long r0 = dfa.scanFlatStringPage(" a\n", out, 0, interp, params);
		assertEquals(2, (int) (r0 & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_EOF, (int) ((r0 >>> 16) & 0xFL));
		assertEquals(3, (int) (r0 >>> 32));
		// Verify decoded compact records for self-loop ID ("a") and 1-char NL ("\n") + post-scan coordinates
		assertEquals(1, ((int) ((out[0] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1);
		assertEquals(1, (int) (out[0] >>> FlatLexerTable.COMPACT_START_SHIFT));
		assertEquals(1, (int) ((out[0] >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL));
		assertEquals(1, (int) ((out[0] >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL));
		assertEquals(1, (int) (out[0] & 0x3FFL));
		assertEquals(2, ((int) ((out[1] >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL)) - 1);
		assertEquals(2, (int) (out[1] >>> FlatLexerTable.COMPACT_START_SHIFT));
		assertEquals(1, (int) ((out[1] >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL));
		assertEquals(1, (int) ((out[1] >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL));
		assertEquals(2, (int) (out[1] & 0x3FFL));
		assertEquals(2, interp.getLine());
		assertEquals(0, interp.getCharPositionInLine());

		interp.setLine(1);
		interp.setCharPositionInLine(0);
		long r1 = dfa.scanFlatStringPage(" \u00e9", out, 0, interp, params);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((r1 >>> 16) & 0xFL));

		// Trigger safeCoords == false (curLine = 17000 > 16383) on 1-char NL and self-loop ID
		interp.setLine(17000);
		interp.setCharPositionInLine(0);
		long r2 = dfa.scanFlatStringPage("\n", out, 0, interp, params);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((r2 >>> 16) & 0xFL));

		interp.setLine(17000);
		interp.setCharPositionInLine(0);
		long r3 = dfa.scanFlatStringPage("abc ", out, 0, interp, params);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((r3 >>> 16) & 0xFL));

		// Trigger column >= 1024 overflow with safeCoords == true on 1-char NL and self-loop ID
		interp.setLine(1);
		interp.setCharPositionInLine(1100);
		long r4 = dfa.scanFlatStringPage("\n", out, 0, interp, params);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((r4 >>> 16) & 0xFL));

		interp.setLine(1);
		interp.setCharPositionInLine(1100);
		long r5 = dfa.scanFlatStringPage("abc ", out, 0, interp, params);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((r5 >>> 16) & 0xFL));
	}
}
