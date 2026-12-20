/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted Wave 3 DFA coverage tests for {@link FlatLexerTable}
 * ({@code scanMultiOrComplex} plain/self-loop/multi/overflow/miss paths),
 * {@link DFAState#maySkipExtended}, {@link DFAState#setLexerAsciiTarget},
 * and {@link DFA#setPrecedenceStartState}.
 */
public class TestWave3DfaCoverage {

	@Test
	public void testDfaStateMaySkipExtendedAndSetLexerAsciiTargetAndPrecedenceStart() {
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState start = new TokensStartState();
		lexAtn.addState(start);
		lexAtn.modeToStartState.add(start);
		DFA dfa = new DFA(start, 0);
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		s.markStaticLexerStart();
		dfa.addState(s);
		dfa.s0.set(s);

		// Initially no skip/hidden flags -> false for all (t, keepChannel)
		assertFalse(s.maySkipExtended(' ', -1));
		assertFalse(s.maySkipExtended('#', 0));

		// Multi-line skip <= ' ' (no above-space bit)
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '\n'), false);
		assertTrue(s.maySkipExtended(' ', -1));
		assertTrue(s.maySkipExtended('\n', 0));
		assertFalse(s.maySkipExtended('(', -1));
		assertFalse(s.maySkipExtended('0', 0));

		// Skip with above-space bit '#'
		dfa.initStaticFastSkipLo((1L << ' ') | (1L << '#'), false);
		assertTrue(s.maySkipExtended('#', -1));
		assertTrue(s.maySkipExtended(' ', -1));

		// Clear skip, enable hidden space-tab only (no above-space bit)
		dfa.initStaticFastSkipLo(0L, false);
		dfa.initStaticFastHiddenLo((1L << ' ') | (1L << '\t'), Lexer.HIDDEN, false);
		assertFalse(s.maySkipExtended(' ', -1)); // keepChannel < 0 -> false
		assertTrue(s.maySkipExtended(' ', 0));   // keepChannel >= 0 -> true
		assertFalse(s.maySkipExtended('(', 0));

		// Hidden with above-space bit '#'
		dfa.initStaticFastHiddenLo((1L << ' ') | (1L << '#'), Lexer.HIDDEN, false);
		assertFalse(s.maySkipExtended('#', -1));
		assertTrue(s.maySkipExtended('#', 0));

		// setLexerAsciiTarget: non-ASCII symbol delegates to setTarget, idempotent ASCII write returns false,
		// ACCEPT_TERMINAL demotion sets terminalDemoted
		DFAState tgt = new DFAState(dfa, new ATNConfigSet());
		assertTrue(s.setLexerAsciiTarget(200, tgt));
		assertTrue(s.setLexerAsciiTarget(200, tgt)); // exercises DFAStateEdgeSupport idempotent fast-return
		assertSame(tgt, s.getLexerTarget(200));
		s.setTarget(200, null);
		assertTrue(s.setLexerAsciiTarget('a', tgt));
		assertFalse(s.setLexerAsciiTarget('a', tgt)); // idempotent fast return
		assertTrue(s.setLexerAsciiTarget('a', null));
		assertTrue(s.setLexerAsciiTarget('b', ATNSimulator.ERROR));

		// Terminal demotion via setLexerAsciiTarget on ACCEPT_TERMINAL state
		DFAState term = new DFAState(dfa, new ATNConfigSet());
		term.setAcceptState(new AcceptStateInfo(1, null));
		assertTrue(term.setLexerAsciiTarget('x', tgt));
		assertFalse(term.setLexerAsciiTarget('x', tgt));

		// Precedence DFA setPrecedenceStartState: negative prec / valid update / idempotent fast-return / null reset
		ATN pAtn = new ATN(ATNType.PARSER, 4);
		StarLoopEntryState precStart = new StarLoopEntryState();
		precStart.atn = pAtn;
		precStart.precedenceRuleDecision = true;
		DFA precDfa = new DFA(precStart, 0);
		DFAState ps0 = new DFAState(precDfa, new ATNConfigSet());
		precDfa.setPrecedenceStartState(-1, false, ps0);
		precDfa.setPrecedenceStartState(0, false, ps0);
		precDfa.setPrecedenceStartState(0, false, ps0); // unlocked idempotent return (local)
		assertSame(ps0, precDfa.getPrecedenceStartState(0, false));
		precDfa.setPrecedenceStartState(0, false, null);
		precDfa.setPrecedenceStartState(0, true, ps0);
		precDfa.setPrecedenceStartState(0, true, ps0);  // unlocked idempotent return (fullContext)
		assertSame(ps0, precDfa.getPrecedenceStartState(0, true));
		precDfa.setPrecedenceStartState(0, true, null);
	}

	@Test
	public void testFlatLexerTableScanMultiOrComplexPlainSelfLoopMultiAndOverflow() {
		// Build a lexer ATN with:
		//  - WS: [ \t\r\n]+ -> skip (so fastSkipSpaceTabOnly == false, hasExt == true)
		//  - LPAREN: '(' (plain 1-char < 64 stays on scanChunk fast path via activeExtendedMask!)
		//  - NUM: [0-9]+ (self-loop < 64 stays on scanChunk fast path via activeExtendedMask!)
		//  - EQEQ: '==' (multi-char < 64 -> hits scanMultiOrComplex walkDirect KIND_PLAIN!)
		//  - COMMENT: '//' [a-z]+ -> skip (multi-char single-line skip -> hits scanMultiOrComplex KIND_SKIP!)
		//  - ID: [a-z]+
		ATN atn = new ATN(ATNType.LEXER, 6);
		TokensStartState start = new TokensStartState();
		start.ruleIndex = -1;
		atn.addState(start);

		// Rule 0: ID = [a-z]+
		RuleStartState r0 = addRule(atn, start, 0);
		BasicState m0 = addState(atn, 0);
		r0.addTransition(new RangeTransition(m0, 'a', 'z'));
		m0.addTransition(new RangeTransition(m0, 'a', 'z'));
		m0.addTransition(new EpsilonTransition(r0.stopState));

		// Rule 1: NUM = [0-9]+
		RuleStartState r1 = addRule(atn, start, 1);
		BasicState m1 = addState(atn, 1);
		r1.addTransition(new RangeTransition(m1, '0', '9'));
		m1.addTransition(new RangeTransition(m1, '0', '9'));
		m1.addTransition(new EpsilonTransition(r1.stopState));

		// Rule 2: LPAREN = '('
		RuleStartState r2 = addRule(atn, start, 2);
		BasicState m2 = addState(atn, 2);
		r2.addTransition(new AtomTransition(m2, '('));
		m2.addTransition(new EpsilonTransition(r2.stopState));

		// Rule 3: EQEQ = '=='
		RuleStartState r3 = addRule(atn, start, 3);
		BasicState m3a = addState(atn, 3);
		BasicState m3b = addState(atn, 3);
		r3.addTransition(new AtomTransition(m3a, '='));
		m3a.addTransition(new AtomTransition(m3b, '='));
		m3b.addTransition(new EpsilonTransition(r3.stopState));

		// Rule 4: WS = [ \t\r\n]+ -> skip
		RuleStartState r4 = addRule(atn, start, 4);
		BasicState m4 = addState(atn, 4);
		BasicState a4 = addState(atn, 4);
		IntervalSet ws = IntervalSet.of(' ', ' ');
		ws.add('\t'); ws.add('\r'); ws.add('\n');
		r4.addTransition(new SetTransition(m4, ws));
		m4.addTransition(new SetTransition(m4, ws));
		m4.addTransition(new ActionTransition(a4, 4, 0, false));
		a4.addTransition(new EpsilonTransition(r4.stopState));

		// Rule 5: COMMENT = '//' [a-z]+ -> skip
		RuleStartState r5 = addRule(atn, start, 5);
		BasicState m5a = addState(atn, 5);
		BasicState m5b = addState(atn, 5);
		BasicState m5c = addState(atn, 5);
		BasicState a5 = addState(atn, 5);
		r5.addTransition(new AtomTransition(m5a, '/'));
		m5a.addTransition(new AtomTransition(m5b, '/'));
		m5b.addTransition(new RangeTransition(m5c, 'a', 'z'));
		m5c.addTransition(new RangeTransition(m5c, 'a', 'z'));
		m5c.addTransition(new ActionTransition(a5, 5, 0, false));
		a5.addTransition(new EpsilonTransition(r5.stopState));

		atn.ruleToStartState = new RuleStartState[] { r0, r1, r2, r3, r4, r5 };
		atn.ruleToStopState = new RuleStopState[] { r0.stopState, r1.stopState, r2.stopState, r3.stopState, r4.stopState, r5.stopState };
		atn.ruleToTokenType = new int[] { 1, 2, 3, 4, 5, 6 };
		atn.lexerActions = new LexerAction[] { LexerSkipAction.INSTANCE };
		atn.defineMode("DEFAULT_MODE", start);
		atn.clearDFA();

		// Warm up DFA states & edges across all 6 rules so FlatLexerTable builds cleanly
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 60; i++) {
			sb.append(" ( 123 == //note \n abc \n ");
		}
		String warmText = sb.toString();
		for (int i = 0; i < 4; i++) {
			LexerInterpreter lex = new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
				Arrays.asList("ID", "NUM", "LP", "EQ", "WS", "CMT"), Collections.<String>emptyList(),
				Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(warmText));
			CommonTokenStream ts = new CommonTokenStream(lex);
			ts.fill();
			assertEquals(241, ts.size()); // 60 * 4 + EOF
		}

		DFA dfa = atn.modeToDFA[0];
		boolean ready = false;
		for (int i = 0; i < 64 && !ready; i++) {
			ready = dfa.ensureFlatLexerReady(256);
		}
		assertTrue(ready);

		// Drive scanFlatStringPage directly and verify decoded compact records:
		// 1) plain '(' + self-loop '123' + multi-char '==' + single-line skip '//note' + extended skip ' \n' + ID 'abc'
		String sample = "( 123 == //note \n abc";
		LexerInterpreter probeLex = new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "EQ", "WS", "CMT"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString(sample));
		LexerATNSimulator sim = probeLex.getInterpreter();
		long[] page = new long[256];
		int params = (256 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 0; // keepChannel = -1
		long res = dfa.scanFlatStringPage(sample, page, 0, sim, params);
		assertEquals(4, (int) (res & 0xFFFFL));
		// Verify decoded compact fields (start, len, type, line, col) for every record in page[0..3]
		assertCompactRecord(page[0], 0, 1, 3, 1, 0);   // '('
		assertCompactRecord(page[1], 2, 3, 2, 1, 2);   // '123'
		assertCompactRecord(page[2], 6, 2, 4, 1, 6);   // '=='
		assertCompactRecord(page[3], 18, 3, 1, 2, 1);  // 'abc' on line 2 col 1

		// 2) Self-loop stopping on non-ASCII char (> 127) -> STOP_MISS!
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		long nonAsciiRes = dfa.scanFlatStringPage("123\u00e9", page, 0, sim, params);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((nonAsciiRes >>> 16) & 0xFL));

		// 3) Overflow coordinates (line >= 16384) for plain '(', self-loop '123', multi '=='
		sim.setLine(20000);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((dfa.scanFlatStringPage("(", page, 0, sim, params) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((dfa.scanFlatStringPage("123 ", page, 0, sim, params) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((dfa.scanFlatStringPage("== ", page, 0, sim, params) >>> 16) & 0xFL));

		// 4) Sync stale _token and _text on flat-lexer batch fill (covers CodePointTokenBatcher syncLexerFromCompactRecord)
		LexerInterpreter syncLex = new LexerInterpreter("F.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "NUM", "LP", "EQ", "WS", "CMT"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), atn, CharStreams.fromString("( 123 == abc"));
		syncLex._token = new org.antlr.v4.runtime.CommonToken(1, "stale");
		syncLex._text = "stale";
		CommonTokenStream syncTs = new CommonTokenStream(syncLex);
		syncTs.fill();
		assertEquals(5, syncTs.size());
		assertNull(syncLex._token);
		assertNull(syncLex._text);

		// 5) Verify FlatLexerTable.activeExtendedMask decodes keepChannel after masking out CHUNK_HAS_EXT (bit 9):
		//    with a hidden-channel WS rule, keepChannel == -1 retains hidden tokens while keepChannel == 0 skips them.
		ATN hidAtn = new ATN(ATNType.LEXER, 2);
		TokensStartState hStart = new TokensStartState();
		hStart.ruleIndex = -1;
		hidAtn.addState(hStart);
		RuleStartState hr0 = addRule(hidAtn, hStart, 0);
		BasicState hm0 = addState(hidAtn, 0);
		hr0.addTransition(new RangeTransition(hm0, 'a', 'z'));
		hm0.addTransition(new RangeTransition(hm0, 'a', 'z'));
		hm0.addTransition(new EpsilonTransition(hr0.stopState));
		RuleStartState hr1 = addRule(hidAtn, hStart, 1);
		BasicState hm1 = addState(hidAtn, 1);
		BasicState ha1 = addState(hidAtn, 1);
		IntervalSet hws = IntervalSet.of(' ', ' '); hws.add('\n');
		hr1.addTransition(new SetTransition(hm1, hws));
		hm1.addTransition(new SetTransition(hm1, hws));
		hm1.addTransition(new ActionTransition(ha1, 1, 0, false));
		ha1.addTransition(new EpsilonTransition(hr1.stopState));
		hidAtn.ruleToStartState = new RuleStartState[] { hr0, hr1 };
		hidAtn.ruleToStopState = new RuleStopState[] { hr0.stopState, hr1.stopState };
		hidAtn.ruleToTokenType = new int[] { 1, 2 };
		hidAtn.lexerActions = new LexerAction[] { new org.antlr.v4.runtime.atn.LexerChannelAction(Lexer.HIDDEN) };
		hidAtn.defineMode("DEFAULT_MODE", hStart);
		hidAtn.clearDFA();
		StringBuilder hWarm = new StringBuilder();
		for (int i = 0; i < 60; i++) {
			hWarm.append("abc \n def ");
		}
		for (int i = 0; i < 4; i++) {
			LexerInterpreter hl = new LexerInterpreter("H.g4", VocabularyImpl.EMPTY_VOCABULARY,
				Arrays.asList("ID", "WS"), Collections.<String>emptyList(),
				Collections.singletonList("DEFAULT_MODE"), hidAtn, CharStreams.fromString(hWarm.toString()));
			new CommonTokenStream(hl).fill();
		}
		DFA hDfa = hidAtn.modeToDFA[0];
		boolean hReady = false;
		for (int i = 0; i < 64 && !hReady; i++) {
			hReady = hDfa.ensureFlatLexerReady(256);
		}
		assertTrue(hReady);
		LexerInterpreter hProbe = new LexerInterpreter("H.g4", VocabularyImpl.EMPTY_VOCABULARY,
			Arrays.asList("ID", "WS"), Collections.<String>emptyList(),
			Collections.singletonList("DEFAULT_MODE"), hidAtn, CharStreams.fromString(" \nabc \ndef"));
		LexerATNSimulator hSim = hProbe.getInterpreter();
		int keepAllParams = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, -1);
		long keepAllRes = hDfa.scanFlatStringPage(" \nabc \ndef", page, 0, hSim, keepAllParams);
		assertEquals(4, (int) (keepAllRes & 0xFFFFL)); // WS, 'abc', WS, 'def' all emitted!
		hSim.setLine(1);
		hSim.setCharPositionInLine(0);
		int keepDefParams = FlatLexerTable.packPageParams(0, 256, FlatLexerTable.FLAG_HIDDEN_ELIGIBLE, 0);
		long keepDefRes = hDfa.scanFlatStringPage(" \nabc \ndef", page, 0, hSim, keepDefParams);
		assertEquals(2, (int) (keepDefRes & 0xFFFFL)); // only 'abc' and 'def' emitted; WS skipped!
	}

	private static void assertCompactRecord(long rec, int expectedStart, int expectedLen,
											int expectedType, int expectedLine, int expectedCol) {
		assertEquals("start", expectedStart, (int) ((rec >>> FlatLexerTable.COMPACT_START_SHIFT) & 0x7FFFFL));
		assertEquals("len", expectedLen, (int) ((rec >>> FlatLexerTable.COMPACT_LEN_SHIFT) & 0xFFL));
		assertEquals("type", expectedType, (int) (((rec >>> FlatLexerTable.COMPACT_TYPE_SHIFT) & 0x3FFL) - 1));
		assertEquals("line", expectedLine, (int) ((rec >>> FlatLexerTable.COMPACT_LINE_SHIFT) & 0x3FFFL));
		assertEquals("col", expectedCol, (int) (rec & 0x3FFL));
	}

	private static RuleStartState addRule(ATN atn, TokensStartState start, int idx) {
		RuleStartState rs = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		rs.ruleIndex = idx; stop.ruleIndex = idx; rs.stopState = stop;
		atn.addState(rs); atn.addState(stop);
		start.addTransition(new EpsilonTransition(rs));
		return rs;
	}

	private static BasicState addState(ATN atn, int idx) {
		BasicState s = new BasicState();
		s.ruleIndex = idx;
		atn.addState(s);
		return s;
	}
}
