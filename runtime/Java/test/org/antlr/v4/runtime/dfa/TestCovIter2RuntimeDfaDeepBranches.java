/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 2 deep branch coverage tests for {@link FlatLexerTable},
 * {@link FlatLexerTableSupport}, {@link FlatLexerByteScanner},
 * {@link FlatLexerState}, {@link DFAStateEdgeSupport}, {@link DFAState},
 * {@link ArrayEdgeMap}, and {@link HashEdgeMap}.
 */
public class TestCovIter2RuntimeDfaDeepBranches {

	private static int stopOf(long packed) {
		return (int) ((packed >>> 16) & 0xFFFFL);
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

	private static ATN buildLexerMatchA() {
		ATN atn = new ATN(ATNType.LEXER, 127);
		TokensStartState ts = new TokensStartState(); ts.ruleIndex = -1;
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState e0 = new RuleStopState(); e0.ruleIndex = 0;
		r0.stopState = e0;
		atn.addState(ts); atn.addState(r0); atn.addState(e0);
		ts.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new AtomTransition(e0, 'a'));
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", ts);
		atn.clearDFA();
		return atn;
	}

	private static FlatLexerTable buildTable(ATN atn, boolean direct,
											 long skipLo, boolean skipCrFree, boolean spaceTabOnly,
											 long hidLo, int hidCh, boolean hidCrFree, int hidEmitWord) {
		DFA dfa = atn.modeToDFA[0];
		ATNConfigSet cs = new ATNConfigSet();
		cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = new DFAState(dfa, cs.clone(true));
		s0.stateNumber = 0;
		dfa.s0.set(s0);

		int numStates = 8;
		int[] meta = new int[numStates];
		long[] selfMasks = new long[numStates * 2];
		// State 2: plain 'a' with SEALED_EXIT and NO self-loop (hits walkWithLineBreaks L256 t >= 128!)
		meta[2] = metaPlain(1, FlatLexerTable.FLAG_SEALED_EXIT | FlatLexerTable.FLAG_EOF_ERROR);
		// State 3: skip ('s', '\n', '\r')
		meta[3] = metaSkip(FlatLexerTable.FLAG_EOF_ERROR);
		// State 4: channel 1 ('h', '\n', '\r')
		meta[4] = metaChannel(3, 1, FlatLexerTable.FLAG_EOF_ERROR);
		// State 5: non-accept ('x') with EOF_ERROR cleared
		meta[5] = 0;
		// State 6: line self-loop ('l' + '\n' + '\r')
		meta[6] = metaPlain(4, FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR);
		// State 7: multi-char line break ('n' + '\n' + '\r')
		meta[7] = metaPlain(5, FlatLexerTable.FLAG_EOF_ERROR);

		short[] startTrans = new short[128];
		startTrans['p'] = (short) (-1 - 1);
		startTrans['1'] = (short) (-2 - 1); // digit < 64 NOT in extMask!
		startTrans['a'] = 2;
		startTrans['s'] = 3;
		startTrans['h'] = 4;
		startTrans['x'] = 5;
		startTrans['l'] = 6;
		startTrans['n'] = 7;
		startTrans['\n'] = 3;
		startTrans['\r'] = 3;

		byte[] directTrans = null;
		byte[] charClass = null;
		int classShift = 0;
		short[] compTrans = null;
		if (direct) {
			directTrans = new byte[numStates * 128];
			Arrays.fill(directTrans, (byte) FlatLexerTable.EDGE_ERROR);
			directTrans[(2 << 7) | 'a'] = 2;
			directTrans[(3 << 7) | 's'] = 3;
			directTrans[(3 << 7) | '\n'] = 3;
			directTrans[(3 << 7) | '\r'] = 3;
			directTrans[(4 << 7) | 'h'] = 4;
			directTrans[(5 << 7) | 'y'] = 2;
			directTrans[(6 << 7) | '\n'] = 6;
			directTrans[(6 << 7) | '\r'] = 6;
			directTrans[(7 << 7) | '\n'] = 7;
			directTrans[(7 << 7) | '\r'] = 7;
		}
		else {
			charClass = new byte[128];
			for (int i = 0; i < 128; i++) charClass[i] = (byte) i;
			classShift = 7;
			compTrans = new short[numStates * 128];
			Arrays.fill(compTrans, FlatLexerTable.EDGE_ERROR);
			compTrans[(2 << 7) | 'a'] = 2;
			compTrans[(3 << 7) | 's'] = 3;
			compTrans[(3 << 7) | '\n'] = 3;
			compTrans[(3 << 7) | '\r'] = 3;
			compTrans[(4 << 7) | 'h'] = 4;
			compTrans[(5 << 7) | 'y'] = 2;
			compTrans[(6 << 7) | '\n'] = 6;
			compTrans[(6 << 7) | '\r'] = 6;
			compTrans[(7 << 7) | '\n'] = 7;
			compTrans[(7 << 7) | '\r'] = 7;
		}
		return new FlatLexerTable(dfa, s0, dfa.getClearEpoch(), numStates, 0,
			startTrans, directTrans, charClass, classShift, compTrans,
			meta, selfMasks, skipLo, skipCrFree, spaceTabOnly, hidLo, hidCh, hidCrFree, hidEmitWord);
	}

	private static int pp(int outLimit, int ch, boolean skipElig, boolean hidElig) {
		int flags = (skipElig ? FlatLexerTable.FLAG_SKIP_ELIGIBLE : 0)
			| (hidElig ? FlatLexerTable.FLAG_HIDDEN_ELIGIBLE : 0);
		return FlatLexerTable.packPageParams(0, outLimit, flags, ch);
	}

	@Test
	public void testFlatLexerHighOffsetsSafeColAndByteWalkBranches() {
		ATN atn = buildLexerMatchA();
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[32];

		long skipMask = (1L << ' ') | (1L << '\t') | (1L << '\n');
		FlatLexerTable directExt = buildTable(atn, true, skipMask, true, false, 0L, -1, true, 0);
		FlatLexerTable compExt = buildTable(atn, false, skipMask, true, false, 0L, -1, true, 0);
		FlatLexerTable directSt = buildTable(atn, true, (1L << ' ') | (1L << '\t'), true, true, 0L, -1, true, 0);

		// 1. safeCoords == true WITH col >= 1024 -> (col >>> 10) != 0 (FlatLexerTable L672 & FlatLexerTableSupport L571!)
		sim.setLine(1);
		sim.setCharPositionInLine(1030);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directSt.scanPage("p", out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directExt.scanPage("p", out, 0, sim, pp(32, -1, true, true))));

		// 2. c < 64 NOT in extMask (' 1'), c == '\r' with extCrFree == true (' \r1'), t == '\n' < ' ' ('\n1'),
		//    and skipEligible == false on KIND_SKIP ('s1') -> L739/740, L485/486, L654, L735!
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(compExt.scanPage(" 1", out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(compExt.scanPage(" \r1", out, 0, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExt.scanPage(" 1", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExt.scanPage(" \r1", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(directExt.scanPage("\n1", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF, stopOf(compExt.scanPage("\n1", out, 0, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(compExt.scanPage("s1", out, 0, sim, pp(32, -1, false, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExt.scanPage("s1", out, 0, sim, pp(32, 0, false, true))));

		// 3. FlatLexerByteScanner L99 (walkDirect acceptState == 0 -> WALK_SLOW on "xx"),
		//    L103 (t < 0 with FLAG_EOF_ERROR == 0 on {'x', 0xE9}), L256 (walkWithLineBreaks SEALED_EXIT with t >= 128 on {'a', 0xE9})!
		assertEquals(FlatLexerTable.STOP_SLOW,
			stopOf(FlatLexerByteScanner.scanPage(directExt, "xx".getBytes(StandardCharsets.ISO_8859_1), (2L << 32), out, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(directExt, new byte[] { 'x', (byte) 0xE9 }, (2L << 32), out, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_MISS,
			stopOf(FlatLexerByteScanner.scanPage(directExt, new byte[] { 'a', (byte) 0xE9 }, (2L << 32), out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(directExt, " 1".getBytes(StandardCharsets.ISO_8859_1), (2L << 32), out, sim, pp(32, 0, true, true))));
		assertEquals(FlatLexerTable.STOP_EOF,
			stopOf(FlatLexerByteScanner.scanPage(directExt, " \r1".getBytes(StandardCharsets.ISO_8859_1), (3L << 32), out, sim, pp(32, 0, true, true))));

		// 4. High pos >= (1 << 20) (1 MiB buffer, scanned only at tail [1048570..1048584] -> < 2 ms!):
		//    Covers FlatLexerTable L498 (limit >= 1<<19), FlatLexerTableSupport L197/L252/L811 (pos >= 1<<20),
		//    FlatLexerByteScanner L198/L307/L344/L465 (pos >= 1<<20 & limit >= 1<<19)!
		int base = (1 << 20) - 4;
		char[] hiChars = new char[base + 16];
		Arrays.fill(hiChars, base, base + 8, ' ');
		hiChars[base + 8] = 'l';
		hiChars[base + 9] = '\n';
		hiChars[base + 10] = 'n';
		hiChars[base + 11] = '\n';
		hiChars[base + 12] = 'p';
		String hiStr = new String(hiChars, 0, base + 13);
		sim.setLine(1);
		sim.setCharPositionInLine(0);
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExt.scanPage(hiStr, out, base, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExt.scanPage(hiStr, out, base + 8, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(directExt.scanPage(hiStr, out, base + 10, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(directSt.scanPage(hiStr, out, base + 12, sim, pp(32, 0, true, true))));

		byte[] hiBytes = new byte[base + 16];
		Arrays.fill(hiBytes, base, base + 8, (byte) ' ');
		hiBytes[base + 8] = 'l';
		hiBytes[base + 9] = '\n';
		hiBytes[base + 10] = 'n';
		hiBytes[base + 11] = '\n';
		hiBytes[base + 12] = 'p';
		long limShift = ((long) (base + 13)) << 32;
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(FlatLexerByteScanner.scanPage(directExt, hiBytes, limShift | base, out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(FlatLexerByteScanner.scanPage(directExt, hiBytes, limShift | (base + 8), out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_SLOW, stopOf(FlatLexerByteScanner.scanPage(directExt, hiBytes, limShift | (base + 10), out, sim, pp(32, -1, true, true))));
		assertEquals(FlatLexerTable.STOP_OVERFLOW, stopOf(FlatLexerByteScanner.scanPage(directSt, hiBytes, limShift | (base + 12), out, sim, pp(32, 0, true, true))));
	}

	@Test
	public void testDfaStateEdgeSupportL325FlatLexerStateSaturationAndEdgeMaps() throws Exception {
		// 1. DFAStateEdgeSupport L324-325 (100% L!) & DFAState L899:
		//    prev[symbol] == target ALREADY, while asciiSelfSnapshot is inconsistent -> L324 false -> L325 NOT returned!
		ATN lexAtn = buildLexerMatchA();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet cfg = new ATNConfigSet();
		cfg.add(ATNConfig.create(lexAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState st = new DFAState(lexDfa, cfg.clone(true));
		st.stateNumber = 1;
		// First set 'a' -> st (populates asciiEdges['a'] = st AND asciiSelfSnapshot with 'a' bit!)
		st.setTarget('a', st);
		assertSame(st, st.getTarget('a'));
		// Now set asciiSelfSnapshot to an empty non-null snapshot so isAsciiSelfSnapshotConsistent returns false while prev['a'] == st!
		Object emptySnap = new DFAState(lexDfa, cfg.clone(true)).getAsciiSelfLoopSnapshot();
		Field snapF = DFAState.class.getDeclaredField("asciiSelfSnapshot");
		snapF.setAccessible(true);
		snapF.set(st, emptySnap);
		// Calling setTarget('a', st) AND setLexerAsciiTarget('a', st) hits prev['a'] == st && !isAsciiSelfSnapshotConsistent!
		st.setTarget('a', st);
		assertNotNull(st.getAsciiSelfLoopSnapshot());
		snapF.set(st, emptySnap);
		assertFalse(st.setLexerAsciiTarget('a', st)); // L899 false -> enters locked path -> L324 false -> rebuilds snapshot!
		assertNotNull(st.getAsciiSelfLoopSnapshot());

		// 2. FlatLexerState L256 (recordMiss saturation: cur < missThreshold -> cur == missThreshold!)
		LexerATNSimulator sim = new LexerATNSimulator(lexAtn);
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		DFAState ds0 = lexDfa.s0.get();
		assertNotNull(ds0);
		Field fsF = DFA.class.getDeclaredField("flatState");
		fsF.setAccessible(true);
		FlatLexerState fs = (FlatLexerState) fsF.get(lexDfa);
		FlatLexerTable built = fs.buildAndPublish(lexDfa, ds0);
		assertNotNull(built);
		// Record > REBUILD_MISS_THRESHOLD misses without changing stateCount/edgeTick -> hits cur != missThreshold true & false!
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 5; i++) {
			fs.recordMiss(lexDfa, built);
		}
		assertNotNull(lexDfa.rawFlatLexer());

		// 3. ArrayEdgeMap.fromHash L61 (overflowing range), L77, L83 (extraKey OOB & extraValue null)
		HashEdgeMap<String> srcHm = new HashEdgeMap<String>(2, 6);
		srcHm = (HashEdgeMap<String>) srcHm.put(3, "a");
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 99, "oob").size());
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 4, null).size());
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 0, "lo").size());
		HashEdgeMap<String> hugeHm = new HashEdgeMap<String>(-10, Integer.MAX_VALUE);
		try {
			ArrayEdgeMap.fromHash(hugeHm, 1, "x");
			org.junit.Assert.fail("Expected IllegalArgumentException for overflowing fromHash range");
		}
		catch (IllegalArgumentException expected) {
		}
	}
}
