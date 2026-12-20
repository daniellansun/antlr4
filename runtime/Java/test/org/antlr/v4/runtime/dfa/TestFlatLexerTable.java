/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link FlatLexerTable} and {@link DFA#scanFlatStringBatch}
 * covering construction, equivalence-class compression, terminal accept,
 * self-loops (ASCII + LF + sealed exit), leading skip/hidden runs, CRLF/bare-CR
 * line tracking, slow/predicated/EOF/overflow/miss bailouts, and invalidation.
 */
public class TestFlatLexerTable {

	private static DFA createLexerDfa() {
		ATN atn = new ATN(ATNType.LEXER, 20);
		TokensStartState start = new TokensStartState();
		start.atn = atn;
		start.stateNumber = 0;
		atn.addState(start);
		atn.modeToStartState.add(start);
		return new DFA(start, 0);
	}

	private int nextAtnStateId = 10;

	private DFAState newLexerState(DFA dfa, int acceptType, LexerActionExecutor exec, boolean terminal) {
		ATNConfigSet cfgs = new ATNConfigSet();
		org.antlr.v4.runtime.atn.ATNState st = terminal
			? new RuleStopState()
			: new org.antlr.v4.runtime.atn.BasicState();
		st.stateNumber = nextAtnStateId++;
		cfgs.add(org.antlr.v4.runtime.atn.ATNConfig.create(st, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		ATNConfigSet ro = cfgs.clone(true);
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), ro);
		if (acceptType != 0) {
			s.setAcceptState(new AcceptStateInfo(acceptType, exec));
		}
		return dfa.addState(s);
	}

	@Test
	public void testBuildEligibilityWarmupInvalidationAndClear() {
		DFA dfa = createLexerDfa();
		int[] cursor = new int[6];
		long[] out = new long[16];

		// s0 == null -> -1
		assertEquals(-1, dfa.scanFlatStringBatch("a", 1, out, 16, cursor));

		// ds0 not marked staticLexerStart -> build returns null
		DFAState nonStatic = newLexerState(dfa, 0, null, false);
		dfa.s0.set(nonStatic);
		assertNull(dfa.buildAndPublishFlatLexer(nonStatic));

		// ds0 accepting (empty match) -> build returns null
		DFAState acceptStart = newLexerState(dfa, 1, null, false);
		acceptStart.markStaticLexerStart();
		dfa.s0.set(acceptStart);
		assertNull(dfa.buildAndPublishFlatLexer(acceptStart));

		// ds0 predicated -> build returns null
		DFAState predStart = newLexerState(dfa, 0, null, false);
		predStart.markStaticLexerStart();
		predStart.predicates = new DFAState.PredPrediction[0];
		dfa.s0.set(predStart);
		assertNull(dfa.buildAndPublishFlatLexer(predStart));

		// Valid ds0 + single terminal edge ';'
		DFAState ds0 = newLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();
		DFAState semi = newLexerState(dfa, 5, null, true);
		ds0.setTarget(';', semi);
		dfa.s0.set(ds0);

		// Warmup stability gate: requires >= 512 stable tokens with states.size() > 1
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(-1, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
		// Simulate reaching stability threshold
		for (int i = 0; i < 40; i++) {
			cursor[5] = 0;
			int r = dfa.scanFlatStringBatch(";", 1, out, 16, cursor);
			if (r >= 0) {
				assertEquals(1, r);
				break;
			}
		}
		// Now warm and active
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
		assertEquals(1, cursor[0]);

		// Invalidate + clear resets flat lexer cleanly
		FlatLexerTable built = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(built);
		dfa.invalidateFlatLexerIfSame(built);
		dfa.invalidateFlatLexerIfSame(built); // second call is no-op
		dfa.clear();
		assertEquals(-1, dfa.scanFlatStringBatch(";", 1, out, 16, cursor));
	}

	@Test
	public void testFullScanSelfLoopsLeadingRunsChannelsSkipMissAndOverflow() {
		DFA dfa = createLexerDfa();
		DFAState ds0 = newLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();

		// 1. Terminal single-char ';' (type 1) and terminal '\n' (type 2) and '\r' (type 3)
		DFAState semi = newLexerState(dfa, 1, null, true);
		DFAState nlTerm = newLexerState(dfa, 2, null, true);
		DFAState crTerm = newLexerState(dfa, 3, null, true);
		ds0.setTarget(';', semi);
		ds0.setTarget('\n', nlTerm);
		ds0.setTarget('\r', crTerm);

		// 2. Identifier state (type 10): sealed ASCII self-loop on 'a'..'z'
		DFAState id = newLexerState(dfa, 10, null, false);
		long idHi = 0L;
		for (int c = 'a'; c <= 'z'; c++) {
			idHi |= (1L << (c - 64));
		}
		id.initStaticAsciiSelfLoop(0L, idHi, true);
		for (int c = 'a'; c <= 'z'; c++) {
			ds0.setTarget(c, id);
		}

		// 3. Multi-line block/comment state (type 11, channel 1 = HIDDEN) starting with '#'
		//    self-loops on 'a'..'z', ' ', and '\n', ends on ERROR for ';' and EOF
		DFAState comment = newLexerState(dfa, 11, new LexerActionExecutor(new LexerAction[]{new LexerChannelAction(1)}), false);
		ds0.setTarget('#', comment);
		comment.setTarget(' ', comment);
		comment.setTarget('x', comment);
		comment.setTarget('\n', comment);
		comment.setTarget(';', ATNSimulator.ERROR);
		comment.setTarget(IntStream.EOF, ATNSimulator.ERROR);

		// 4. Skip whitespace state (type 12, SKIP) on ' ' and '\t'
		DFAState ws = newLexerState(dfa, 12, new LexerActionExecutor(new LexerAction[]{LexerSkipAction.INSTANCE}), false);
		ds0.setTarget(' ', ws);
		ds0.setTarget('\t', ws);
		ws.setTarget(' ', ws);
		ws.setTarget('\t', ws);
		ws.initStaticAsciiSelfLoop((1L << ' ') | (1L << '\t'), 0L, true);
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t'), false);

		// 5. Slow action state (MORE) on '!' and two-char terminal '==' (type 14)
		DFAState slow = newLexerState(dfa, 13, new LexerActionExecutor(new LexerAction[]{LexerMoreAction.INSTANCE}), false);
		ds0.setTarget('!', slow);
		slow.setTarget(';', ATNSimulator.ERROR);
		slow.setTarget(IntStream.EOF, ATNSimulator.ERROR);

		DFAState eq1 = newLexerState(dfa, 0, null, false);
		DFAState eq2 = newLexerState(dfa, 14, null, true);
		ds0.setTarget('=', eq1);
		eq1.setTarget('=', eq2);
		eq1.setTarget(';', ATNSimulator.ERROR);

		// 6. Predicated target on '?' (must become MISS) and explicit ERROR on '@'
		DFAState predTarget = newLexerState(dfa, 15, null, false);
		predTarget.predicates = new DFAState.PredPrediction[0];
		ds0.setTarget('?', predTarget);
		ds0.setTarget('@', ATNSimulator.ERROR);

		// 7. Invalid prediction type (> 65535) and out-of-range channel (300) -> KIND_SLOW
		DFAState hugeType = newLexerState(dfa, 70000, null, false);
		ds0.setTarget('$', hugeType);
		hugeType.setTarget(';', ATNSimulator.ERROR);
		DFAState hugeCh = newLexerState(dfa, 16, new LexerActionExecutor(new LexerAction[]{new LexerChannelAction(300)}), false);
		ds0.setTarget('%', hugeCh);
		hugeCh.setTarget(';', ATNSimulator.ERROR);

		// 8. Non-sealed non-EOF-error state on '+' (has ATN EOF transition -> tests EOF miss bailout)
		DFAState plus = newLexerState(dfa, 17, null, false);
		plus.configs.get(0).getState().addTransition(
			new org.antlr.v4.runtime.atn.AtomTransition(new RuleStopState(), IntStream.EOF));
		ds0.setTarget('+', plus);

		// 9. Sealed channel 2 state for channel discard/EOF coverage on '~'
		DFAState ch2 = newLexerState(dfa, 18, new LexerActionExecutor(new LexerAction[]{new LexerChannelAction(2)}), false);
		ds0.setTarget('~', ch2);
		ch2.initStaticAsciiSelfLoop(0L, 1L << ('~' - 64), true);

		// 10. Channel 5 state (fits in 8-bit meta, overflows 2-bit compact channel!) on '^'
		DFAState ch5 = newLexerState(dfa, 19, new LexerActionExecutor(new LexerAction[]{new LexerChannelAction(5)}), false);
		ds0.setTarget('^', ch5);
		ch5.setTarget(';', ATNSimulator.ERROR);
		ch5.setTarget(IntStream.EOF, ATNSimulator.ERROR);

		dfa.s0.set(ds0);
		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);

		long[] out = new long[32];
		int[] cursor = new int[6];

		// Happy path: leading spaces + id + ';' + '==' + multi-line comment + '\r\n' + bare '\r' + id
		String text = "  \tabc;==#xx\n x;\r\n\rdef";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		int n = dfa.scanFlatStringBatch(text, text.length(), out, out.length, cursor);
		// Tokens: abc(10), ;(1), ==(14), #xx\n x(11,ch1), ;(1), \r(3), \n(2), \r(3), def(10) = 9 tokens
		assertEquals(9, n);
		assertEquals(text.length(), cursor[0]);
		assertEquals(4, cursor[1]); // 3 line breaks (\n in comment, \r\n -> 1, bare \r -> 1) -> line 4
		assertEquals(FlatLexerTable.STOP_EOF, cursor[3]);

		// Discard off-channel mode (keepChannel = 0): #x\nx (ch1) and ~ (ch2) discarded in place!
		String text2 = "abc #x\nx;~;def";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = 0; cursor[4] = 3; cursor[5] = 0;
		int n2 = dfa.scanFlatStringBatch(text2, text2.length(), out, out.length, cursor);
		assertEquals(4, n2); // abc, ;, ;, def
		assertEquals(text2.length(), cursor[0]);

		// Discard off-channel when hidden token ends at EOF -> bails cleanly before swallowing EOF
		String text3 = "abc~";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = 0; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch(text3, text3.length(), out, out.length, cursor));
		assertEquals(3, cursor[0]);
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// Skip token ending at EOF -> bails cleanly before swallowing EOF
		String text4 = "abc   ";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch(text4, text4.length(), out, out.length, cursor));
		assertEquals(3, cursor[0]);
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// Skip ineligible (flags = 0) -> bails on skip & channel states
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 0; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(" abc", 4, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 0; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("~;", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);

		// Slow action ('!'), explicit ERROR ('@'), non-accepting prefix ('=;'), hugeType ('$'), hugeCh ('%')
		for (String s : new String[]{"!;", "@", "=;", "$;", "%;"}) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			assertEquals(0, dfa.scanFlatStringBatch(s, s.length(), out, out.length, cursor));
			assertEquals(FlatLexerTable.STOP_SLOW, cursor[3]);
		}

		// Compact overflow: channel 5 ('^;'), token length >= 256 ('a'*300), line >= 16384
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch("^;", 2, out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, cursor[3]);

		StringBuilder longId = new StringBuilder();
		for (int i = 0; i < 300; i++) longId.append('a');
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(longId.toString(), longId.length(), out, out.length, cursor));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, cursor[3]);

		// Non-ASCII ('\u00e9'), predicated target ('?'), unbuilt EOF edge ('+'), mid-token non-ASCII ('a\u00e9'), mid-token miss ('=a')
		for (String s : new String[]{"\u00e9", "?", "+", "a\u00e9", "=a"}) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			assertEquals(0, dfa.scanFlatStringBatch(s, s.length(), out, out.length, cursor));
			assertEquals(FlatLexerTable.STOP_MISS, cursor[3]);
		}

		// Out buffer full (STOP_FULL)
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(2, dfa.scanFlatStringBatch(";;;", 3, out, 2, cursor));
		assertEquals(FlatLexerTable.STOP_FULL, cursor[3]);
		assertEquals(2, cursor[0]);

		// Rebuild invalidation after REBUILD_MISS_THRESHOLD misses once DFA grows
		newLexerState(dfa, 20, null, true); // bump dfa.states.size() > buildStateCount
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 2; i++) {
			cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
			dfa.scanFlatStringBatch("?", 1, out, out.length, cursor);
		}
		// After invalidation, next scan returns -1 while re-warming
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(-1, dfa.scanFlatStringBatch(";", 1, out, 1, cursor));
	}

	@Test
	public void testLeadingSkipWithNewlinesAndLeadingHiddenPreScan() {
		DFA dfa = createLexerDfa();
		DFAState ds0 = newLexerState(dfa, 0, null, false);
		ds0.markStaticLexerStart();
		DFAState semi = newLexerState(dfa, 1, null, true);
		ds0.setTarget(';', semi);

		// Leading skip mask with \n and \r self-loops
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\t') | (1L << '\n'), true);
		dfa.initStaticFastHiddenLo((1L << ' ') | (1L << '\n'), 1, true);
		dfa.s0.set(ds0);

		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(ds0);
		assertNotNull(tbl);
		long[] out = new long[8];
		int[] cursor = new int[6];

		// Leading skip run with \n, \r\n, bare \r before ';'
		String s1 = " \n\r\n\r;";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch(s1, s1.length(), out, out.length, cursor));
		assertEquals(s1.length(), cursor[0]);
		assertEquals(4, cursor[1]);

		// Leading hidden run when skip is disabled (flags = 2) and keepChannel = 0
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = 0; cursor[4] = 2; cursor[5] = 0;
		assertEquals(1, dfa.scanFlatStringBatch(s1, s1.length(), out, out.length, cursor));
		assertEquals(s1.length(), cursor[0]);
		assertEquals(4, cursor[1]);

		// Leading run reaching EOF returns -1 from scanLeadingRun and falls through to miss/bail
		String s2 = "  \n";
		cursor[0] = 0; cursor[1] = 1; cursor[2] = 0; cursor[3] = -1; cursor[4] = 3; cursor[5] = 0;
		assertEquals(0, dfa.scanFlatStringBatch(s2, s2.length(), out, out.length, cursor));
		assertTrue(cursor[3] == FlatLexerTable.STOP_MISS || cursor[3] == FlatLexerTable.STOP_SLOW);
	}
}
