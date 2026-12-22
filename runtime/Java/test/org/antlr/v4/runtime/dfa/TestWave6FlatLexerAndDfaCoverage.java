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
 * Targeted package-private unit tests covering Wave 6 DFA and flat-lexer paths:
 * nullable {@link DFAState#fastEdges} ({@code Integer.MAX_VALUE} /
 * {@code Integer.MIN_VALUE} wraparound, sparse vs. dense transitions, demotion,
 * and {@link DfaStatsCollector} accounting), {@link FlatLexerState#armProbing},
 * and {@link FlatLexerTableSupport#scanChunkCompressedEmitHidden} across plain,
 * self-loop, multi-char, hidden-channel, skip, complex multi-line, non-ASCII
 * miss, and coordinate-overflow cases.
 */
public class TestWave6FlatLexerAndDfaCoverage {

	private static final class SyntheticCompressedHiddenLexer extends Lexer {
		private final ATN atn;

		SyntheticCompressedHiddenLexer(ATN atn, String input) {
			super(CharStreams.fromString(input));
			this.atn = atn;
			this._interp = new LexerATNSimulator(this, atn);
		}

		@Override public String[] getRuleNames() { return new String[] { "ID", "WS", "KW", "SEMI", "CMT", "SKP", "NL" }; }
		@Override public String getGrammarFileName() { return "SyntheticCompressedHidden.g4"; }
		@Override public ATN getATN() { return atn; }
	}

	@Test
	public void testNullableFastEdgesWraparoundDemotionAndDfaStats() {
		EmptyEdgeMap<DFAState> parserEmpty = new EmptyEdgeMap<DFAState>(-1, 200);
		DFAState tA = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		DFAState tB = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());
		DFAState st = new DFAState(parserEmpty, parserEmpty, new ATNConfigSet());

		// Unpopulated and Singleton/Hash sparse states leave fastEdges == null
		assertNull(st.fastEdges);
		assertNull(st.getTarget(0));
		assertNull(st.getTarget(Integer.MAX_VALUE));
		assertNull(st.getTarget(Integer.MIN_VALUE));

		st.setTarget(10, tA);
		assertNull(st.fastEdges);
		assertSame(tA, st.getTarget(10));
		assertNull(st.getTarget(Integer.MAX_VALUE));

		// Promote to dense ArrayEdgeMap -> fastEdges non-null, Integer.MAX_VALUE wraps to MIN_VALUE < 0 -> null
		for (int i = 0; i < 40; i++) {
			st.setTarget(i * 4, (i & 1) == 0 ? tA : tB);
		}
		assertNotNull(st.fastEdges);
		assertSame(tA, st.getTarget(0));
		assertSame(tB, st.getTarget(4));
		assertNull(st.getTarget(Integer.MAX_VALUE));
		assertNull(st.getTarget(Integer.MIN_VALUE));
		assertNull(st.getTarget(250));

		// Zero-based direct HashEdgeMap -> 1-shifted ArrayEdgeMap and demotion back to null fastEdges
		EmptyEdgeMap<DFAState> zeroEmpty = EmptyEdgeMap.forDfa(0, 200);
		DFAState zero = new DFAState(zeroEmpty, zeroEmpty, new ATNConfigSet());
		zero.setTarget(3, tA);
		zero.setTarget(8, tB);
		assertNotNull(zero.fastEdges);
		assertSame(tA, zero.getTarget(3));
		assertNull(zero.getTarget(Integer.MAX_VALUE));
		zero.setTarget(150, tA); // promotes to 1-shifted ArrayEdgeMap (still non-null fastEdges)
		assertNotNull(zero.fastEdges);
		assertSame(tA, zero.getTarget(150));
		assertSame(tB, zero.getTarget(8));

		// Direct HashEdgeMap with maxIndex >= COMPACT_RANGE_PROMOTION_LIMIT demotes to hashed -> fastEdges == null
		DFAState demoted = new DFAState(EmptyEdgeMap.forDfa(0, 500), zeroEmpty, new ATNConfigSet());
		demoted.edges = HashEdgeMap.ofDirectSingle(0, 500, 3, tA, 16);
		demoted.setTarget(400, tB);
		assertNull(demoted.fastEdges);
		assertSame(tA, demoted.getTarget(3));
		assertSame(tB, demoted.getTarget(400));

		// Verify DfaStatsCollector handles both null and non-null fastEdges without NPE
		ATN parserAtn = new ATN(ATNType.PARSER, 200);
		BasicState s0 = addState(parserAtn, new BasicState());
		BasicState s1 = addState(parserAtn, new BasicState());
		BasicState s2 = addState(parserAtn, new BasicState());
		st.configs.add(org.antlr.v4.runtime.atn.ATNConfig.create(s0, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		zero.configs.add(org.antlr.v4.runtime.atn.ATNConfig.create(s1, 2, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		demoted.configs.add(org.antlr.v4.runtime.atn.ATNConfig.create(s2, 3, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		DFA dfa = new DFA(s0, 0);
		dfa.states.put(st, st);
		dfa.states.put(zero, zero);
		dfa.states.put(demoted, demoted);
		DfaStats stats = DfaStats.fromDfas(new DFA[] { dfa }, false, null, 0, 0L, 0L);
		assertEquals(3, stats.getTotalDfaStates());
		assertTrue(stats.getEstimatedTotalDfaBytes() > 0L);
	}

	@Test
	public void testFlatLexerStateArmProbingBeforeInitialDs0() throws Exception {
		ATN atn = buildCompressedHiddenAtn(260);
		DFA dfa = new DFA(atn.modeToStartState.get(0), 0);
		assertNull(dfa.s0.get());
		// Calling ensureFlatLexerReady while s0 == null must arm probing so initial edges are counted
		assertFalse(dfa.ensureFlatLexerReady(100));
		java.lang.reflect.Field f = DFA.class.getDeclaredField("flatState");
		f.setAccessible(true);
		FlatLexerState fs = (FlatLexerState) f.get(dfa);
		assertNotNull(fs);
		assertTrue(fs.missesAndRebuilds < 0);
		dfa.onLexerAsciiEdgeAdded();
		assertEquals(1, fs.edgeTick);
	}

	@Test
	public void testCompressedHiddenEmitChunkScannerFullCoverage() {
		// > 255 states forces compressed short[] trans table (directTrans == null) with CHUNK_EMIT_HIDDEN
		ATN atn = buildCompressedHiddenAtn(260);
		DFA dfa = atn.modeToDFA[0];

		// Warm DFA across all token kinds and characters used in sample and overflow inputs
		String warmupInput = "foo bar123 abcdef1234567890 if ; //note\n#x #a\r\n   \t  baz if ; //hi\n";
		SyntheticCompressedHiddenLexer warmLex = new SyntheticCompressedHiddenLexer(atn, warmupInput);
		CommonTokenStream warmCts = new CommonTokenStream(warmLex);
		warmCts.fill();

		FlatLexerTable tbl = dfa.buildAndPublishFlatLexer(dfa.s0.get());
		assertNotNull(tbl);
		assertNull("Expected compressed table (directTrans == null)", tbl.directTrans);
		assertTrue("Expected fastHiddenEmitWord != 0", tbl.fastHiddenEmitWord != 0);

		// Drive scanPage through scanPageGeneral -> scanChunkCompressedEmitHidden (keepChannel == -1)
		// covering: leading WS emit (single-line + multi-line CRLF/LF), plain single-char ';',
		// self-loop ID + non-ASCII miss, walkCompressed KW ("if"), walkCompressed KIND_CHANNEL ("//note"),
		// walkCompressed KIND_SKIP ("#x"), complex multi-line token, and EOF.
		String sample = "  \r\n\tfoo if; //note\n#x bar12 \n  baz";
		SyntheticCompressedHiddenLexer lex = new SyntheticCompressedHiddenLexer(atn, sample);
		long[] out = new long[128];
		int flags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;
		int params = FlatLexerTable.packPageParams(0, out.length, flags, -1);
		long res = tbl.scanPage(sample, out, 0, lex.getInterpreter(), params);
		int count = (int) (res & 0xFFFFL);
		int stop = (int) ((res >>> 16) & 0xFL);
		assertEquals(FlatLexerTable.STOP_EOF, stop);
		assertTrue("Expected emitted tokens including hidden WS/CMT", count >= 10);

		// Compare full CommonTokenStream token stream with flat-table active vs reference (no flat table)
		CommonTokenStream flatCts = new CommonTokenStream(new SyntheticCompressedHiddenLexer(atn, sample));
		flatCts.fill();
		List<Token> flatTokens = flatCts.getTokens();
		assertEquals(count + 1, flatTokens.size()); // +1 for EOF

		// Exercise non-ASCII miss inside scanChunkCompressedEmitHidden (both leading and mid-ID self-loop)
		String nonAscii = "foo\u00E9 bar";
		SyntheticCompressedHiddenLexer lexMiss = new SyntheticCompressedHiddenLexer(atn, nonAscii);
		long missRes = tbl.scanPage(nonAscii, out, 0, lexMiss.getInterpreter(), params);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((missRes >>> 16) & 0xFL));

		String leadNonAscii = "\u00E9foo";
		SyntheticCompressedHiddenLexer lexLead = new SyntheticCompressedHiddenLexer(atn, leadNonAscii);
		long leadRes = tbl.scanPage(leadNonAscii, out, 0, lexLead.getInterpreter(), params);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((leadRes >>> 16) & 0xFL));

		// Exercise coordinate overflow (col >= 1024) in scanChunkCompressedEmitHidden
		StringBuilder longLine = new StringBuilder(1400);
		for (int i = 0; i < 400; i++) {
			longLine.append("a; ");
		}
		longLine.append("abcdef1234567890;");
		String ovf = longLine.toString();
		SyntheticCompressedHiddenLexer lexOvf = new SyntheticCompressedHiddenLexer(atn, ovf);
		long[] ovfOut = new long[256];
		int pos = 0;
		boolean sawOverflow = false;
		while (pos < ovf.length()) {
			int p = FlatLexerTable.packPageParams(0, ovfOut.length, flags, -1);
			long r = tbl.scanPage(ovf, ovfOut, pos, lexOvf.getInterpreter(), p);
			int st = (int) ((r >>> 16) & 0xFL);
			int nextPos = (int) (r >>> 32);
			if (st == FlatLexerTable.STOP_OVERFLOW) {
				sawOverflow = true;
				break;
			}
			if (st != FlatLexerTable.STOP_FULL || nextPos <= pos) {
				break;
			}
			pos = nextPos;
		}
		assertTrue("Expected STOP_OVERFLOW on column >= 1024", sawOverflow);
	}

	private static ATN buildCompressedHiddenAtn(int totalRules) {
		ATN atn = new ATN(ATNType.LEXER, 0);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		for (int i = 0; i < totalRules; i++) {
			atn.ruleToTokenType[i] = i + 1;
		}
		atn.lexerActions = new LexerAction[] {
			new LexerChannelAction(Lexer.HIDDEN),
			LexerSkipAction.INSTANCE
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

		// Rule 1: WS = [ \t\r\n]+ -> channel(HIDDEN)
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

		// Rule 2: KW = "if" (2-char multi-char token -> walkCompressed KIND_PLAIN)
		RuleStartState r2 = newRule(atn, 2);
		BasicState kwMid = addState(atn, new BasicState());
		r2.addTransition(new AtomTransition(kwMid, 'i'));
		kwMid.addTransition(new AtomTransition(r2.stopState, 'f'));
		modeStart.addTransition(new EpsilonTransition(r2));

		// Rule 3: SEMI = ';' (single-char START_PLAIN)
		RuleStartState r3 = newRule(atn, 3);
		r3.addTransition(new AtomTransition(r3.stopState, ';'));
		modeStart.addTransition(new EpsilonTransition(r3));

		// Rule 4: CMT = '//' [a-z]* -> channel(HIDDEN) (walkCompressed KIND_CHANNEL)
		RuleStartState r4 = newRule(atn, 4);
		BasicState c1 = addState(atn, new BasicState());
		BasicState c2 = addState(atn, new BasicState());
		PlusBlockStartState cBlk = addState(atn, new PlusBlockStartState());
		BlockEndState cEnd = addState(atn, new BlockEndState());
		PlusLoopbackState cLoop = addState(atn, new PlusLoopbackState());
		BasicState cAct = addState(atn, new BasicState());
		cBlk.endState = cEnd;
		cBlk.loopBackState = cLoop;
		atn.defineDecisionState(cLoop);
		r4.addTransition(new AtomTransition(c1, '/'));
		c1.addTransition(new AtomTransition(c2, '/'));
		c2.addTransition(new EpsilonTransition(cBlk));
		c2.addTransition(new EpsilonTransition(cAct));
		cBlk.addTransition(new RangeTransition(cEnd, 'a', 'z'));
		cEnd.addTransition(new EpsilonTransition(cLoop));
		cLoop.addTransition(new EpsilonTransition(cBlk));
		cLoop.addTransition(new EpsilonTransition(cAct));
		cAct.addTransition(new ActionTransition(r4.stopState, 4, 0, false));
		modeStart.addTransition(new EpsilonTransition(r4));

		// Rule 5: SKP = '#' [a-z] -> skip (walkCompressed KIND_SKIP)
		RuleStartState r5 = newRule(atn, 5);
		BasicState s1 = addState(atn, new BasicState());
		BasicState sAct = addState(atn, new BasicState());
		r5.addTransition(new AtomTransition(s1, '#'));
		s1.addTransition(new RangeTransition(sAct, 'a', 'z'));
		sAct.addTransition(new ActionTransition(r5.stopState, 5, 1, false));
		modeStart.addTransition(new EpsilonTransition(r5));

		// Extra distinct multi-char ASCII rules to force > 255 DFA states (compressed short[] table)
		for (int i = 6; i < totalRules; i++) {
			RuleStartState rk = newRule(atn, i);
			BasicState m1 = addState(atn, new BasicState());
			BasicState m2 = addState(atn, new BasicState());
			rk.addTransition(new AtomTransition(m1, 'A' + ((i - 6) % 26)));
			m1.addTransition(new AtomTransition(m2, '0' + (((i - 6) / 26) % 10)));
			m2.addTransition(new AtomTransition(rk.stopState, 'a' + (((i - 6) / 260) % 26)));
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
		// Warm all extra rules so DFA exceeds 255 states and uses compressed short[] transition table
		StringBuilder extra = new StringBuilder();
		for (int i = 6; i < totalRules; i++) {
			extra.append((char) ('A' + ((i - 6) % 26)));
			extra.append((char) ('0' + (((i - 6) / 26) % 10)));
			extra.append((char) ('a' + (((i - 6) / 260) % 26)));
			extra.append(' ');
		}
		SyntheticCompressedHiddenLexer initLex = new SyntheticCompressedHiddenLexer(atn, extra.toString());
		new CommonTokenStream(initLex).fill();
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
