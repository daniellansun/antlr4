/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 1 coverage tests for {@link FlatLexerTable},
 * {@link FlatLexerTableSupport}, {@link FlatLexerState}, and
 * {@link FlatLexerTableBuilder}.
 */
public class TestCovIter1RuntimeDfaFlatLexerTable {

	private static final class LexerFixture {
		final ATN atn;
		final DFA dfa;
		final DFAState s0;
		final LexerATNSimulator interp;

		LexerFixture() {
			atn = new ATN(ATNType.LEXER, 10);
			TokensStartState ts = new TokensStartState();
			ts.ruleIndex = -1;
			RuleStartState r0 = new RuleStartState();
			BasicState mid = new BasicState();
			RuleStopState e0 = new RuleStopState();
			r0.ruleIndex = 0;
			mid.ruleIndex = 0;
			e0.ruleIndex = 0;
			r0.stopState = e0;
			atn.addState(ts);
			atn.addState(r0);
			atn.addState(mid);
			atn.addState(e0);
			atn.ruleToStartState = new RuleStartState[] { r0 };
			atn.ruleToStopState = new RuleStopState[] { e0 };
			atn.ruleToTokenType = new int[] { 1 };
			atn.defineMode("DEFAULT_MODE", ts);
			atn.clearDFA();
			dfa = atn.modeToDFA[0];
			s0 = new DFAState(dfa, new ATNConfigSet());
			dfa.s0.set(s0);
			interp = new LexerATNSimulator(atn);
		}
	}

	private static int metaPlain(int type, int flags) {
		return (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | type | flags;
	}

	private static int metaSkip(int flags) {
		return (FlatLexerTable.KIND_SKIP << FlatLexerTable.META_KIND_SHIFT) | flags;
	}

	private static int metaChannel(int type, int ch, int flags) {
		return (FlatLexerTable.KIND_CHANNEL << FlatLexerTable.META_KIND_SHIFT)
			| ((ch & FlatLexerTable.META_CHANNEL_MASK) << FlatLexerTable.META_CHANNEL_SHIFT)
			| type | flags;
	}

	private static FlatLexerTable buildTable(LexerFixture fx, boolean direct,
											 long fastSkipLo, boolean skipCrFree, boolean spaceTabOnly,
											 long fastHiddenLo, int fastHiddenCh, boolean hiddenCrFree,
											 int fastHiddenEmitWord) {
		int numStates = 11;
		int[] meta = new int[numStates + 1];
		long[] selfMasks = new long[(numStates + 1) << 1];
		meta[1] = 0;
		meta[2] = metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[3] = FlatLexerTable.FLAG_EOF_ERROR; // non-accept
		meta[4] = metaPlain(2, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(4 << 1) | 1] = 1L << ('s' - 64);
		meta[5] = metaPlain(3, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(5 << 1) | 1] = 1L << ('l' - 64);
		meta[6] = metaPlain(4, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		selfMasks[(6 << 1) | 1] = 1L << ('b' - 64);
		meta[7] = metaPlain(5, FlatLexerTable.FLAG_EOF_ERROR);
		meta[8] = metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		meta[9] = metaChannel(6, 1, FlatLexerTable.FLAG_EOF_ERROR);
		meta[10] = metaChannel(7, 4, FlatLexerTable.FLAG_EOF_ERROR); // ch=4 > 3
		meta[11] = metaChannel(8, 0, FlatLexerTable.FLAG_EOF_ERROR); // ch=0

		short[] startTrans = new short[128];
		startTrans['a'] = 2;
		startTrans['n'] = 3;
		startTrans['s'] = 4;
		startTrans['l'] = 5;
		startTrans['b'] = 6;
		startTrans['k'] = 8;
		startTrans['h'] = 9;
		startTrans['H'] = 10;
		startTrans['z'] = 11;
		startTrans['p'] = (short) (-1 - 1); // START_PLAIN horiz
		startTrans['\n'] = (short) (-(FlatLexerTable.START_PLAIN_LF_BASE + 1)); // START_PLAIN LF
		startTrans['\r'] = 2; // edge > 0 on '\r' -> WALK_LINE_BREAK!

		short[] raw = new short[(numStates + 1) << 7];
		Arrays.fill(raw, 2 << 7, 3 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(2 << 7) | 'a'] = 2;
		raw[(2 << 7) | '\n'] = 2;
		raw[(2 << 7) | '\r'] = 2;
		raw[(2 << 7) | 't'] = (short) (-7 - 1);
		Arrays.fill(raw, 3 << 7, 4 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(3 << 7) | '\n'] = (short) (-7 - 1);
		raw[(3 << 7) | '\r'] = (short) (-7 - 1);
		Arrays.fill(raw, 4 << 7, 5 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(4 << 7) | 's'] = 4;
		Arrays.fill(raw, 5 << 7, 6 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(5 << 7) | 'l'] = 5;
		raw[(5 << 7) | '\n'] = 5;
		Arrays.fill(raw, 6 << 7, 7 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(6 << 7) | 'b'] = 6;
		raw[(6 << 7) | '\n'] = 6;
		raw[(6 << 7) | '\r'] = 6;
		Arrays.fill(raw, 8 << 7, 9 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(8 << 7) | 'k'] = 8;
		Arrays.fill(raw, 9 << 7, 10 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(9 << 7) | 'h'] = 9;
		Arrays.fill(raw, 10 << 7, 11 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(10 << 7) | 'H'] = 10;
		Arrays.fill(raw, 11 << 7, 12 << 7, FlatLexerTable.EDGE_ERROR);
		raw[(11 << 7) | 'z'] = 11;

		byte[] directTrans = null;
		byte[] charClass = null;
		int shift = 0;
		short[] compactTrans = null;
		if (direct) {
			directTrans = new byte[raw.length];
			for (int i = 0; i < raw.length; i++) {
				directTrans[i] = (byte) raw[i];
			}
		}
		else {
			charClass = new byte[128];
			for (int c = 0; c < 128; c++) {
				charClass[c] = (byte) c;
			}
			shift = 7;
			compactTrans = raw;
		}
		return new FlatLexerTable(
			fx.dfa, fx.s0, fx.dfa.getClearEpoch(), 11, 0,
			startTrans, directTrans, charClass, shift, compactTrans, meta, selfMasks,
			fastSkipLo, skipCrFree, spaceTabOnly,
			fastHiddenLo, fastHiddenCh, hiddenCrFree, fastHiddenEmitWord);
	}

	private static long scan(FlatLexerTable tbl, String data, long[] out, LexerATNSimulator interp,
							 int keepChannel, boolean skipEligible, boolean hiddenEligible) {
		int flags = (skipEligible ? FlatLexerTable.FLAG_SKIP_ELIGIBLE : 0)
			| (hiddenEligible ? FlatLexerTable.FLAG_HIDDEN_ELIGIBLE : 0);
		int params = FlatLexerTable.packPageParams(0, out.length, flags, keepChannel);
		return tbl.scanPage(data, out, 0, interp, params);
	}

	private static int stopOf(long res) {
		return (int) ((res >>> 16) & 0xFL);
	}

	private static int countOf(long res) {
		return (int) (res & 0xFFFFL);
	}

	@Test
	public void testFlatLexerTableAndSupportStringScanPaths() {
		LexerFixture fx = new LexerFixture();
		long[] out = new long[32];
		int bothFlags = FlatLexerTable.FLAG_SKIP_ELIGIBLE | FlatLexerTable.FLAG_HIDDEN_ELIGIBLE;

		// 1. Direct space/tab fast path (scanChunkDirectSpaceTab):
		//    hits KIND_SKIP in-place (L645-648), '\r' walkFast, sealed-exit on '\r' (walkDirect L349),
		//    resolveFastModeByte non-default flags (L229-231), unsafe coords (L498, L672)
		long stMask = (1L << ' ') | (1L << '\t');
		FlatLexerTable directSt = buildTable(fx, true, stMask, true, true, 0L, -1, true, 0);
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		long r1 = scan(directSt, " kk ss\rp", out, fx.interp, 0, true, true);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(r1));
		assertTrue(countOf(r1) >= 2);
		// Non-default eligibility flags (skip=true, hidden=false and skip=false, hidden=true) hit resolveFastModeByte L229-231!
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(directSt, " p", out, fx.interp, 0, true, false)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(directSt, " p", out, fx.interp, 0, false, true)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(directSt, " p", out, fx.interp, 0, false, false)));

		fx.interp.setLine(16380);
		fx.interp.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(directSt, "pp", out, fx.interp, 0, true, true)));
		StringBuilder sbLong = new StringBuilder();
		for (int i = 0; i < 265; i++) sbLong.append('a');
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(directSt, sbLong.toString(), out, fx.interp, 0, true, true)));

		long skipMask = (1L << ' ') | (1L << '\t') | (1L << '\n');
		FlatLexerTable compSkip = buildTable(fx, false, skipMask, false, false, 0L, -1, false, 0);
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		long rc1 = scan(compSkip, " \nkk hh ss\r\np", out, fx.interp, 0, true, true);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(rc1));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compSkip, "zz kk", out, fx.interp, 0, true, true)));
		FlatLexerTable compHiddenDisc = buildTable(fx, false, 0L, true, false,
			(1L << ' ') | (1L << '\r'), 1, false, ((6 + 1) << 2) | 1);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compHiddenDisc, " \rhh kk p", out, fx.interp, 0, false, true)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compHiddenDisc, " \rhh kk p", out, fx.interp, 0, true, false)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compHiddenDisc, " \r\np", out, fx.interp, 0, true, true)));

		int emitWord = ((6 + 1) << 2) | 1;
		FlatLexerTable directExt = buildTable(fx, true, 0L, true, false,
			(1L << ' ') | (1L << '\r'), 1, false, emitWord);
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(directExt, " \r\nhh\np", out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(directExt, "HHp", out, fx.interp, -1, true, true)));
		fx.interp.setLine(16380);
		fx.interp.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(directExt, sbLong.toString(), out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(directExt, "", out, fx.interp, -1, true, true)));

		FlatLexerTable compSpaceTab = buildTable(fx, false, stMask, true, true, 0L, -1, true, 0);
		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		long rCst = scan(compSpaceTab, " \t kk p  ", out, fx.interp, 0, true, true);
		assertTrue(countOf(rCst) >= 1);
		FlatLexerTable compEmit = buildTable(fx, false, 0L, true, false,
			(1L << ' ') | (1L << '\r'), 1, false, emitWord);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compEmit, " \r\nhh kk", out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compEmit, "kkp", out, fx.interp, -1, false, true)));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(compEmit, "HHp", out, fx.interp, -1, true, true)));
		fx.interp.setLine(16380);
		fx.interp.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(compEmit, sbLong.toString(), out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compSpaceTab, "  ", out, fx.interp, 0, true, true)));

		fx.interp.setLine(1);
		fx.interp.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compSkip, "l\nl\rp", out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compSkip, "n\np", out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compSkip, "n\rp", out, fx.interp, -1, true, true)));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compSkip, "n\r\np", out, fx.interp, -1, true, true)));
		compSkip.stateMeta[5] |= FlatLexerTable.FLAG_SEALED_EXIT;
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(scan(compSkip, "l\nl\r", out, fx.interp, -1, true, true)));
		compSkip.stateMeta[5] &= ~FlatLexerTable.FLAG_SEALED_EXIT;

		// handleComplexToken KIND_PLAIN len >= 256 overflow (L369-370)
		StringBuilder longLbPlain = new StringBuilder("a\n");
		for (int i = 0; i < 265; i++) longLbPlain.append('a');
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(scan(compSkip, longLbPlain.toString(), out, fx.interp, -1, true, true)));

		// walkWithLineBreaks acceptCol >= 2048 (L197)
		StringBuilder wideLb = new StringBuilder("a\n");
		for (int i = 0; i < 2100; i++) wideLb.append('a');
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compSkip, wideLb.toString(), out, fx.interp, -1, true, true)));

		// advanceLineSelfLoop lineDelta >= 16384 (L252)
		StringBuilder hugeLines = new StringBuilder("b");
		for (int i = 0; i < 16395; i++) hugeLines.append('\n');
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(scan(compSkip, hugeLines.toString(), out, fx.interp, -1, true, true)));

		// scanLeadingRun L798-848
		long maskCrNoLf = (1L << '\r') | (1L << ' ');
		assertTrue(FlatLexerTableSupport.scanLeadingRun("\r\np", 3, 0, maskCrNoLf, true) >= 0L);
		assertTrue(FlatLexerTableSupport.scanLeadingRun(" \r\np", 4, 0, maskCrNoLf, true) >= 0L);
		assertTrue(FlatLexerTableSupport.scanLeadingRun("\rp", 2, 0, maskCrNoLf, true) >= 0L);
		assertTrue(FlatLexerTableSupport.scanLeadingRun(" \rp", 3, 0, maskCrNoLf, true) >= 0L);
		StringBuilder hugeLead = new StringBuilder();
		for (int i = 0; i < 16395; i++) hugeLead.append('\n');
		hugeLead.append('p');
		assertEquals(-1L, FlatLexerTableSupport.scanLeadingRun(hugeLead.toString(), hugeLead.length(), 0, (1L << '\n'), true));

		// packNonPlain L274/L281-282 edge cases
		int skipM = metaSkip(0);
		int ch1M = metaChannel(6, 1, 0);
		int baseBoth = (bothFlags << 12) | 1; // keepChannel=0
		int baseNoSkip = (FlatLexerTable.FLAG_HIDDEN_ELIGIBLE << 12) | 1;
		assertEquals(-1L, FlatLexerTableSupport.packNonPlain(skipM, baseNoSkip, 0, 2, 5, 1L << 32));
		assertEquals(-1L, FlatLexerTableSupport.packNonPlain(skipM, baseBoth, 0, 5, 5, 1L << 32));
		assertEquals(-1L, FlatLexerTableSupport.packNonPlain(ch1M, baseBoth, 0, 5, 5, 1L << 32));
		assertTrue(FlatLexerTableSupport.packNonPlain(metaChannel(6, 0, 0), baseBoth, 0, 2, 5, 1L << 32) >= 0L);
	}

	@Test
	public void testFlatLexerTableBuilderEdgePaths() throws Exception {
		LexerFixture fx = new LexerFixture();

		// 1. resolveFastHiddenEmitWord edge branches (L143, L155-156, L161-162, L171-172)
		Method resolveHidM = FlatLexerTableBuilder.class.getDeclaredMethod(
			"resolveFastHiddenEmitWord", short[].class, int[].class, long.class, int.class);
		resolveHidM.setAccessible(true);
		short[] raw = new short[4 << 7];
		int[] meta = new int[4];
		assertEquals(0, ((Integer) resolveHidM.invoke(null, raw, meta, 1L << ' ', 4)).intValue());
		raw[(1 << 7) | ' '] = FlatLexerTable.EDGE_ERROR;
		assertEquals(0, ((Integer) resolveHidM.invoke(null, raw, meta, 1L << ' ', 1)).intValue());
		raw[(1 << 7) | ' '] = 2;
		raw[(1 << 7) | '\t'] = 3;
		assertEquals(0, ((Integer) resolveHidM.invoke(null, raw, meta, (1L << ' ') | (1L << '\t'), 1)).intValue());
		meta[2] = metaPlain(1, 0);
		assertEquals(0, ((Integer) resolveHidM.invoke(null, raw, meta, 1L << ' ', 1)).intValue());
		meta[2] = metaChannel(1, 2, 0);
		assertEquals(0, ((Integer) resolveHidM.invoke(null, raw, meta, 1L << ' ', 1)).intValue());

		// 2. isStaticEofError (L459) and classifyAcceptState (L481, L489) edge branches
		Method isStaticEofM = FlatLexerTableBuilder.class.getDeclaredMethod("isStaticEofError", DFAState.class);
		isStaticEofM.setAccessible(true);
		Method classifyM = FlatLexerTableBuilder.class.getDeclaredMethod("classifyAcceptState", DFAState.class);
		classifyM.setAccessible(true);
		DFAState nullCfg = new DFAState(fx.dfa, (ATNConfigSet) null);
		assertFalse((Boolean) isStaticEofM.invoke(null, nullCfg));
		DFAState mutableCfg = new DFAState(fx.dfa, new ATNConfigSet());
		assertFalse((Boolean) isStaticEofM.invoke(null, mutableCfg));
		DFAState emptyRoCfg = new DFAState(fx.dfa, new ATNConfigSet().clone(true));
		assertFalse((Boolean) isStaticEofM.invoke(null, emptyRoCfg));
		ATNConfigSet semSet = new ATNConfigSet();
		semSet.add(ATNConfig.create(fx.atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL, new SemanticContext.Predicate(0, 0, false)));
		DFAState semState = new DFAState(fx.dfa, semSet.clone(true));
		assertFalse((Boolean) isStaticEofM.invoke(null, semState));

		ATNConfigSet okSet = new ATNConfigSet();
		okSet.add(ATNConfig.create(fx.atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		DFAState bigPred = new DFAState(fx.dfa, okSet.clone(true));
		bigPred.setAcceptState(new AcceptStateInfo(100000));
		assertEquals(FlatLexerTable.KIND_SLOW,
			(((Integer) classifyM.invoke(null, bigPred)).intValue() >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK);
		DFAState twoAct = new DFAState(fx.dfa, okSet.clone(true));
		twoAct.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(
			new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(1) })));
		assertEquals(FlatLexerTable.KIND_SLOW,
			(((Integer) classifyM.invoke(null, twoAct)).intValue() >>> FlatLexerTable.META_KIND_SHIFT) & FlatLexerTable.META_KIND_MASK);

		// 3. collectReachableStates & buildRawTransitions with asciiEdges.length < 128 (L189/L191, L241/L243)
		//    and > DIRECT_BYTE_MAX_STATES states (L92 compressed build) + high plain type > MAX_START_PLAIN_TYPE (L361)
		DFAState startNoAscii = new DFAState(fx.dfa, okSet.clone(true));
		startNoAscii.markStaticLexerStart();
		DFAState chainPrev = startNoAscii;
		for (int i = 0; i < 130; i++) {
			DFAState next = new DFAState(fx.dfa, okSet.clone(true));
			if (i == 0) {
				next.setAcceptState(new AcceptStateInfo(1022));
			}
			else if (i == 129) {
				next.setAcceptState(new AcceptStateInfo(1));
			}
			if (i == 0) {
				// Put edge in edges map & shrink asciiEdges to EMPTY_FAST_EDGES to hit fastAscii == false (L189/191, L241/243)!
				startNoAscii.edges = new SingletonEdgeMap<DFAState>(0, 127, 'a', next);
				startNoAscii.asciiEdges = DFAState.EMPTY_FAST_EDGES;
			}
			else {
				chainPrev.setTarget('a', next);
			}
			chainPrev = next;
		}
		FlatLexerTable built = FlatLexerTableBuilder.build(fx.dfa, startNoAscii, fx.dfa.getClearEpoch(), 0);
		assertNotNull(built);
		assertNull(built.directTrans);
		assertNotNull(built.trans);
	}

	@Test
	public void testFlatLexerStateEdgePathsAndConcurrency() throws Exception {
		LexerFixture fx = new LexerFixture();
		FlatLexerState state = new FlatLexerState();

		assertFalse(state.advanceStability(0, 10, 0));
		assertFalse(state.advanceStability(1, 10, 0));
		state.resetAfterInvalidate(Integer.MAX_VALUE);

		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(fx.atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		DFAState sA = new DFAState(fx.dfa, cfgA.clone(true));
		sA.markStaticLexerStart();
		DFAState sB = new DFAState(fx.dfa, new ATNConfigSet().clone(true));
		sB.markStaticLexerStart();
		sB.setAcceptState(new AcceptStateInfo(1));
		sA.setTarget('a', sB);
		fx.dfa.s0.set(sA);
		FlatLexerTable builtA = state.buildAndPublish(fx.dfa, sA);
		assertNotNull(builtA);
		assertNull(state.buildAndPublish(fx.dfa, sB));

		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 5; i++) {
			state.recordMiss(fx.dfa, builtA);
		}
		ATNConfigSet extra = new ATNConfigSet();
		extra.add(ATNConfig.create(fx.atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		fx.dfa.addState(new DFAState(fx.dfa, extra));
		fx.dfa.addState(new DFAState(fx.dfa, new ATNConfigSet()));
		state.recordMiss(fx.dfa, builtA);

		final LexerFixture rfx = new LexerFixture();
		final FlatLexerState rstate = new FlatLexerState();
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] workers = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						for (int r = 0; r < 30; r++) {
							if (idx == 0) {
								rfx.dfa.clear();
								rfx.dfa.s0.set(rfx.s0);
								rstate.resetForClear();
							}
							barrier.await();
							if (idx == 0) {
								rstate.armProbing();
								rstate.resetAfterInvalidate(2);
							}
							else if (idx == 1 || idx == 2) {
								rstate.buildAndPublish(rfx.dfa, rfx.s0);
							}
							else {
								for (int k = 0; k < 20; k++) {
									rstate.recordMissAndShouldInvalidate(rfx.dfa, 1, 0);
								}
							}
							barrier.await();
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			workers[ti].start();
		}
		for (int ti = 0; ti < threads; ti++) {
			workers[ti].join();
			if (errs[ti] != null) {
				throw new AssertionError("FlatLexerState race failed", errs[ti]);
			}
		}
	}
}
