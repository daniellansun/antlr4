/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerNoViableAltException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerKeywordTable;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerPopModeAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 4 deep branch and tail-line coverage suite for
 * {@link DFAStateEdgeSupport}, {@link DFA}, {@link DfaByteEstimator},
 * {@link FlatLexerByteScanner}, {@link FlatLexerByteLineFreeScanner},
 * {@link FlatLexerCharChunkMultilineWalker}, {@link FlatLexerNonAsciiWalker},
 * {@link FlatLexerLineBreakWalker}, and {@link FlatLexerTableBuilder}.
 */
public class TestCovDfaEdgeSupportAndScannersIter4 {

	private static ATN newLexerAtn(int maxTok) {
		ATN atn = new ATN(ATNType.LEXER, maxTok);
		TokensStartState ts = new TokensStartState();
		ts.atn = atn;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		atn.modeToDFA = new DFA[] { new DFA(ts, 0) };
		atn.getFixedLiteral(1);
		return atn;
	}

	private static final class CustomAbstractEdgeMap extends AbstractEdgeMap<DFAState> {
		private final Map<Integer, DFAState> backing = new HashMap<Integer, DFAState>();

		CustomAbstractEdgeMap(int minIndex, int maxIndex) {
			super(minIndex, maxIndex);
		}

		CustomAbstractEdgeMap addEntry(int k, DFAState v) {
			backing.put(Integer.valueOf(k), v);
			return this;
		}

		@Override public int size() { return backing.size(); }
		@Override public boolean isEmpty() { return backing.isEmpty(); }
		@Override public boolean containsKey(int key) { return backing.containsKey(Integer.valueOf(key)); }
		@Override public DFAState get(int key) { return backing.get(Integer.valueOf(key)); }
		@Override public AbstractEdgeMap<DFAState> put(int key, DFAState value) { backing.put(key, value); return this; }
		@Override public AbstractEdgeMap<DFAState> remove(int key) { backing.remove(key); return this; }
		@Override public AbstractEdgeMap<DFAState> clear() { backing.clear(); return this; }
		@Override public Map<Integer, DFAState> toMap() { return backing; }
		@Override public Set<Map.Entry<Integer, DFAState>> entrySet() { return backing.entrySet(); }
	}

	@Test
	public void testDfaStateEdgeSupportForEachEdgeAndHelpersAllBranches() {
		ATN atn = newLexerAtn(20);
		DFA dfa = atn.modeToDFA[0];
		DFAState targetA = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		BasicState b1 = new BasicState(); atn.addState(b1);
		ATNConfigSet cfgB = new ATNConfigSet();
		cfgB.add(ATNConfig.create(b1, 1, PredictionContext.EMPTY_LOCAL));
		DFAState targetB = dfa.addState(new DFAState(dfa, cfgB));

		final List<Integer> seen = new ArrayList<Integer>();
		DfaEdgeConsumer collector = new DfaEdgeConsumer() {
			@Override
			public void accept(int symbol, DFAState target) {
				seen.add(Integer.valueOf(symbol));
			}
		};

		// 1. minSymbol > maxSymbol early return & empty map early return.
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		DFAStateEdgeSupport.forEachEdge(s, 10, 5, collector);
		assertTrue(seen.isEmpty());
		DFAStateEdgeSupport.forEachEdge(s, 0, 200, collector);
		assertTrue(seen.isEmpty());

		// 2. SingletonEdgeMap with hasAscii == false and hasAscii == true, key < min, in range, > max, < 128, >= 128!
		DFAState[] asciiArr = new DFAState[128];
		asciiArr[65] = targetA;
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			// Key < 128 (65): skipped when hasAscii == true (already emitted from asciiEdges), emitted when false
			s.edges = new SingletonEdgeMap<DFAState>(0, 500, 65, targetA);
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 500, collector);
			assertEquals(Collections.singletonList(Integer.valueOf(65)), seen);
			// Key < minSymbol and key > maxSymbol
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 100, 500, collector);
			assertTrue(seen.isEmpty());
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 50, collector);
			assertTrue(seen.isEmpty());
			// Key >= 128 (300): emitted regardless of hasAscii
			s.edges = new SingletonEdgeMap<DFAState>(0, 500, 300, targetB);
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 128, 400, collector);
			assertEquals(Collections.singletonList(Integer.valueOf(300)), seen);
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 200, collector);
			assertEquals(hasAscii ? 1 : 0, seen.size());
		}

		// 3. ArrayEdgeMap with hasAscii false & true, keys < 128 & >= 128, loL > hiL, null slots!
		ArrayEdgeMap<DFAState> aem = new ArrayEdgeMap<DFAState>(0, 300);
		aem = aem.put(10, targetA).put(200, targetB);
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			s.edges = aem;
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 300, collector);
			assertTrue(seen.contains(Integer.valueOf(200)));
			assertEquals(hasAscii, seen.contains(Integer.valueOf(65)));
			assertEquals(!hasAscii, seen.contains(Integer.valueOf(10)));
			// Out of array bounds (loL > hiL)
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 400, 500, collector);
			assertTrue(seen.isEmpty());
		}

		// 4. HashEdgeMap directIndex (via HashEdgeMap.ofDirectSingle!) AND open-addressed (sparse wide keys)!
		HashEdgeMap<DFAState> directHash = HashEdgeMap.ofDirectSingle(0, 255, 10, targetA, 256);
		directHash = (HashEdgeMap<DFAState>) directHash.put(150, targetB);
		assertTrue(directHash.isDirectIndex());
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			s.edges = directHash;
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 255, collector);
			assertTrue(seen.contains(Integer.valueOf(150)));
			assertEquals(!hasAscii, seen.contains(Integer.valueOf(10)));
		}

		HashEdgeMap<DFAState> openHash = new HashEdgeMap<DFAState>(0, 100000, 8, true);
		openHash = (HashEdgeMap<DFAState>) openHash.put(5, targetA).put(500, targetB).put(50000, targetB);
		assertFalse(openHash.isDirectIndex());
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			s.edges = openHash;
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 10, 1000, collector);
			assertEquals(hasAscii ? 2 : 1, seen.size()); // 65 (if ascii) + 500; skips 5 (<min) and 50000 (>max)
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 1000, collector);
			assertTrue(seen.contains(Integer.valueOf(500)));
			assertEquals(!hasAscii, seen.contains(Integer.valueOf(5)));
		}

		// 5. SparseEdgeMap with hasAscii false & true, keys < min, in range, > max, < 128, >= 128!
		runSparseEdgeMapChecks(s, asciiArr, targetA, targetB, collector, seen);

		// 6. Custom fallback AbstractEdgeMap (lines 897..903!) with null value, < min, > max, < 128, >= 128, hasAscii true/false!
		CustomAbstractEdgeMap custom = new CustomAbstractEdgeMap(0, 1000)
			.addEntry(5, targetA)
			.addEntry(250, targetB)
			.addEntry(900, targetA)
			.addEntry(300, null);
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			s.edges = custom;
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 10, 500, collector);
			assertTrue(seen.contains(Integer.valueOf(250)));
			assertFalse(seen.contains(Integer.valueOf(300)));
			assertFalse(seen.contains(Integer.valueOf(900)));
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 500, collector);
			assertEquals(!hasAscii, seen.contains(Integer.valueOf(5)));
		}

		// 7. unsealSnapshot & putNonAsciiEdge & DfaByteEstimator null/edge branches.
		DFAState.AsciiSelfLoopSnapshot zeroSealed = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 0L);
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(zeroSealed));
		DFAState.AsciiSelfLoopSnapshot nonZeroLo = new DFAState.AsciiSelfLoopSnapshot(1L, 0L, true, false, false, 0L, 0L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(nonZeroLo).sealed);
		DFAState.AsciiSelfLoopSnapshot nonZeroStaticHi = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 1L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(nonZeroStaticHi).sealed);
		DFAState.AsciiSelfLoopSnapshot lfLoopSnap = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, true, false, 0L, 0L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(lfLoopSnap).sealed);
		DFAState.AsciiSelfLoopSnapshot crLoopSnap = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, true, 0L, 0L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(crLoopSnap).sealed);

		// DfaByteEstimator null DFA (line 54!) and state with EMPTY_FAST_EDGES vs real fastEdges
		assertEquals(0L, DfaByteEstimator.estimateDfaBytes(null));
		assertEquals(0L, DfaByteEstimator.estimateLiveStateBytes(null));
		DFAState sFast = new DFAState(dfa, new ATNConfigSet());
		sFast.asciiEdges = DFAState.EMPTY_FAST_EDGES;
		assertTrue(DfaByteEstimator.estimateStateBytes(sFast) > 0L);
		sFast.asciiEdges = asciiArr;
		assertTrue(DfaByteEstimator.estimateStateBytes(sFast) > 0L);
	}

	@SuppressWarnings("deprecation")
	private static void runSparseEdgeMapChecks(DFAState s, DFAState[] asciiArr, DFAState targetA, DFAState targetB,
											   DfaEdgeConsumer collector, List<Integer> seen) {
		AbstractEdgeMap<DFAState> sparse = new SparseEdgeMap<DFAState>(0, 1000)
			.put(5, targetA).put(250, targetB).put(900, targetA);
		for (boolean hasAscii : new boolean[] { false, true }) {
			s.asciiEdges = hasAscii ? asciiArr : DFAState.EMPTY_ASCII_EDGES;
			s.edges = sparse;
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 10, 500, collector);
			assertTrue(seen.contains(Integer.valueOf(250)));
			assertFalse(seen.contains(Integer.valueOf(5)));
			assertFalse(seen.contains(Integer.valueOf(900)));
			seen.clear();
			DFAStateEdgeSupport.forEachEdge(s, 0, 500, collector);
			assertEquals(!hasAscii, seen.contains(Integer.valueOf(5)));
		}
	}

	@Test
	public void testDfaAotAttachMissAndByteScannerEdgeBranches() {
		ATN atn = newLexerAtn(10);
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		long[] out = new long[128];

		// 1. DFA.scanFlatStringPage & scanFlatBytePage with registered non-BlobSource AOT -> tryAttachAotLexer returns null (lines 352, 392!)
		LexerMintermEdgeCache.registerAotLexerSource(atn, "invalid-source");
		assertEquals(-1L, dfa.scanFlatStringPage("a", out, 0, sim, (0 << 23) | (16 << 14) | 1));
		assertEquals(-1L, dfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), out, sim, (0 << 23) | (16 << 14) | 1));
		// Invalid pos/limit bounds on scanFlatBytePage
		long badBounds = dfa.scanFlatBytePage(new byte[] { 'a' }, (5L << 32), out, sim, 1);
		assertEquals(FlatLexerTable.STOP_SLOW, (int) ((badBounds >>> 16) & 0xFL));

		// 2. Build a direct space-tab-only AOT table & attach -> exercises DFA.recordFlatMiss(aotTbl) (line 473!),
		//    scanPageDirectSpaceTab multi-chunk STOP_FULL on BOTH FlatLexerByteScanner (line 489!)
		//    AND FlatLexerByteLineFreeScanner (line 217!), AND handleComplexToken STOP_OVERFLOW (FlatLexerByteScanner line 384!)
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		byte[] directTrans = new byte[4 << 7];
		int[] meta = new int[4];
		long[] sm = new long[8];
		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		startTrans[';'] = (short) -(1 + 2);
		// Multi-char '\n'-accepting token 'x' -> 'a'* -> '\n' -> state 3 (accepts type 2 via complex line-break handler!)
		meta[2] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		meta[3] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR);
		startTrans['x'] = 2;
		sm[(2 << 1) | 1] = 1L << ('a' - 64);
		directTrans[(2 << 7) | '\n'] = 3;

		long spTab = (1L << ' ') | (1L << '\t');
		FlatLexerTable directAot = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 3, 0,
			startTrans, directTrans, null, 0, null, meta, sm,
			spTab, true, true, 0L, -1, false, 0, FlatLexerTable.TFLAG_AOT);
		// recordFlatMiss on AOT table returns immediately without touching flatState (DFA line 473!)
		dfa.recordFlatMiss(directAot);

		// Multi-chunk STOP_FULL (> CHUNK_TOKENS_DIRECT=128 -> outLimit=160) in FlatLexerByteScanner & FlatLexerByteLineFreeScanner!
		byte[] manySemi = new byte[200];
		Arrays.fill(manySemi, (byte) ';');
		long[] bigOut = new long[200];
		int packedDirectFull = (0 << 23) | (160 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1;
		sim.syncFastLinePos(1, 0);
		long rEagerFull = FlatLexerByteScanner.scanPage(directAot, manySemi, (((long) manySemi.length) << 32), bigOut, sim, packedDirectFull);
		assertEquals(160, (int) (rEagerFull & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rEagerFull >>> 16) & 0xFL));

		long rLfFull = FlatLexerByteLineFreeScanner.scanPage(directAot, manySemi, (((long) manySemi.length) << 32), bigOut, sim, packedDirectFull);
		assertEquals(160, (int) (rLfFull & 0xFFFFL));
		assertEquals(FlatLexerTable.STOP_FULL, (int) ((rLfFull >>> 16) & 0xFL));

		// FlatLexerByteScanner.handleComplexToken STOP_OVERFLOW (line 384!): 270-byte line-break token ("x" + 268 'a' + "\n")
		byte[] hugeLb = new byte[270];
		hugeLb[0] = 'x';
		Arrays.fill(hugeLb, 1, 269, (byte) 'a');
		hugeLb[269] = '\n';
		sim.syncFastLinePos(1, 0);
		long rComplexOvf = FlatLexerByteScanner.scanPage(directAot, hugeLb, (((long) hugeLb.length) << 32), bigOut, sim, packedDirectFull);
		assertEquals(FlatLexerTable.STOP_OVERFLOW, (int) ((rComplexOvf >>> 16) & 0xFL));

		// 3. FlatLexerByteLineFreeScanner.scanChunkCompressedExt lines 457..458 (t >= 128 WITH TFLAG_HAS_NON_ASCII!):
		byte[] charClass = new byte[128];
		for (int c = 0; c < 128; c++) charClass[c] = (byte) c;
		short[] compTrans = new short[4 << 7];
		FlatLexerTable compExtWithNa = new FlatLexerTable(
			dfa, FlatLexerTable.AOT_START_STATE, 0, 3, 0,
			startTrans, null, charClass, 7, compTrans, meta, sm,
			spTab | (1L << '\n'), true, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		byte[] naByte = new byte[] { (byte) 0xE9, ';' };
		long rByteLfNa = FlatLexerByteLineFreeScanner.scanPage(compExtWithNa, naByte, (2L << 32), out, sim,
			(0 << 23) | (16 << 14) | (FlatLexerTable.FLAG_SKIP_ELIGIBLE << 12) | 1);
		assertEquals(FlatLexerTable.STOP_MISS, (int) ((rByteLfNa >>> 16) & 0xFL));
	}

	@Test
	public void testMultilineChunkRefillNonAsciiByteStepAndLineBreakWalkerBranches() {
		ATN atn = newLexerAtn(10);
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = dfa.addState(new DFAState(dfa, new ATNConfigSet()));
		dfa.s0.set(s0);
		LexerATNSimulator sim = new LexerATNSimulator(atn);

		// 1. FlatLexerCharChunkMultilineWalker lines 161..164 (exclusion self-loop crossing > CHUNK_CHARS=4096!)
		//    and line 186 (non-exclusion self-loop crossing > CHUNK_CHARS=4096!).
		int numStates = 6;
		short[] startTrans = new short[128];
		Arrays.fill(startTrans, FlatLexerTable.EDGE_ERROR);
		byte[] charClass = new byte[128];
		for (int c = 0; c < 128; c++) charClass[c] = (byte) c;
		short[] trans = new short[numStates << 7];
		Arrays.fill(trans, FlatLexerTable.EDGE_ERROR);
		int[] meta = new int[numStates];
		long[] sm = new long[numStates * 3];

		meta[1] = FlatLexerTable.FLAG_EOF_ERROR;
		// State 2: exclusion self-loop ('"' ... '"' -> state 3 plain type 1), lfLoop=true, crLoop=true
		meta[2] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP
			| FlatLexerTable.FLAG_CR_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		meta[3] = DfaTestHelpers.metaPlain(1, FlatLexerTable.FLAG_EOF_ERROR);
		long lo2 = ~((1L << '"') | (1L << '\n') | (1L << '\r'));
		long hi2 = ~0L;
		long desc2 = FlatLexerExclusionScanner.extractExclusionStops(lo2 | (1L << '\n') | (1L << '\r'), hi2)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		sm[2 << 1] = lo2 | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[(2 << 1) | 1] = hi2;
		sm[sm.length - 1 - 2] = desc2;
		startTrans['"'] = 2;
		trans[(2 << 7) | '"'] = (short) -(3 + 1);

		// State 4: non-exclusion self-loop ('[' ['a'|'\n']* ']' -> state 5 plain type 2)
		meta[4] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		meta[5] = DfaTestHelpers.metaPlain(2, FlatLexerTable.FLAG_EOF_ERROR);
		sm[(4 << 1) | 1] = 1L << ('a' - 64);
		startTrans['['] = 4;
		trans[(4 << 7) | ']'] = (short) -(5 + 1);

		FlatLexerTable tbl = new FlatLexerTable(
			dfa, s0, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, trans, meta, sm,
			(1L << ' ') | (1L << '\n'), false, false, 0L, -1, false, 0, (byte) 0);

		// 4502-char exclusion string crossing CHUNK_CHARS (4096) with '\n' at 4200 (acceptCol < 2048) -> refills at lines 161..164!
		StringBuilder bigExcl = new StringBuilder(5010);
		bigExcl.append('"');
		for (int i = 0; i < 4500; i++) {
			bigExcl.append(i == 4200 ? '\n' : 'a');
		}
		bigExcl.append('"');
		char[] chunkBuf = new char[FlatLexerCharChunkScanner.CHUNK_CHARS];
		String exclStr = bigExcl.toString();
		exclStr.getChars(0, FlatLexerCharChunkScanner.CHUNK_CHARS, chunkBuf, 0);
		long initWin = (0L << 32) | (FlatLexerCharChunkScanner.CHUNK_CHARS & 0xFFFFFFFFL);
		long walkExcl = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tbl, exclStr, chunkBuf, initWin, 0, 2);
		assertTrue("Expected FLAG_BUF_REFILLED set across chunk refill",
			(walkExcl & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) != 0L);
		long walkExclUnmasked = walkExcl & ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED;
		assertEquals(3, (int) (walkExclUnmasked & 0x1FFFL));
		assertEquals(exclStr.length(), (int) ((walkExclUnmasked >>> 13) & 0xFFFFFL));

		// 4502-char non-exclusion self-loop crossing CHUNK_CHARS (4096) -> hits line 186 refill loop!
		StringBuilder bigPlainLoop = new StringBuilder(5010);
		bigPlainLoop.append('[');
		for (int i = 0; i < 4500; i++) {
			bigPlainLoop.append(i == 4200 ? '\n' : 'a');
		}
		bigPlainLoop.append(']');
		String plainStr = bigPlainLoop.toString();
		plainStr.getChars(0, FlatLexerCharChunkScanner.CHUNK_CHARS, chunkBuf, 0);
		long walkPlain = FlatLexerCharChunkMultilineWalker.walkWithLineBreaksChars(
			tbl, plainStr, chunkBuf, initWin, 0, 4);
		assertTrue("Expected FLAG_BUF_REFILLED set for non-exclusion loop",
			(walkPlain & FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED) != 0L);
		long walkPlainUnmasked = walkPlain & ~FlatLexerCharChunkMultilineWalker.FLAG_BUF_REFILLED;
		assertEquals(5, (int) (walkPlainUnmasked & 0x1FFFL));

		// Also hit FlatLexerLineBreakWalker line 336 (stopCount == 2 && !crLoop && a == '\r', stopChar != '\r')
		// by building a state with exclusion stops ('\r' and '"') and crLoop == false, lfLoop == true!
		long loCr = ~((1L << '\r') | (1L << '"'));
		long descCr = FlatLexerExclusionScanner.extractExclusionStops(loCr, ~0L)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		sm[2 << 1] = (loCr & ~(1L << '\n')) | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[sm.length - 1 - 2] = descCr;
		meta[2] = FlatLexerTable.FLAG_HAS_SELF_LOOP | FlatLexerTable.FLAG_LF_SELF_LOOP | FlatLexerTable.FLAG_EOF_ERROR;
		long walkCrHit = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, "\"ab\ncd\"e", 8, 0, 2);
		assertTrue(walkCrHit > 0L);
		// Trigger line 336: stopCount == 2 with a != '\r' (e.g. '"' and '\'') and !crLoop -> returns -2L (fallback)!
		long loTwo = ~((1L << '"') | (1L << '\'') | (1L << '\r'));
		long descTwo = FlatLexerExclusionScanner.extractExclusionStops(loTwo, ~0L)
			| FlatLexerExclusionScanner.DESC_NON_ASCII;
		sm[2 << 1] = (loTwo & ~(1L << '\n')) | FlatLexerExclusionScanner.EXCLUSION_TAG_BIT;
		sm[sm.length - 1 - 2] = descTwo;
		long walkFallback = FlatLexerLineBreakWalker.walkWithLineBreaks(tbl, "\"ab\ncd\"", 7, 0, 2);
		assertTrue(walkFallback > 0L);

		// 2. FlatLexerNonAsciiWalker line 433 (non-self-loop state in continueByteWalk with pos < limit AND pos == limit!)
		FlatLexerTable naTbl = new FlatLexerTable(
			dfa, s0, 0, numStates - 1, 0,
			startTrans, null, charClass, 7, trans, meta, sm,
			0L, false, false, 0L, -1, false, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		LexerMintermEdgeCache naCache = LexerMintermEdgeCache.createAotMintermCache(dfa, new int[] { 128 });
		// State 1 (non-self-loop!) -> minterm 0 -> state 3 (accepting, non-self-loop!)
		short[] hiTrans = new short[] { 0, 3, 0, 0, 0, 0 };
		int[] stateOff = new int[] { 0, 1, 2, 3, 4, 5 };
		FlatLexerNonAsciiWalker.NonAsciiSidecar sidecar = new FlatLexerNonAsciiWalker.NonAsciiSidecar(
			naTbl, naCache, hiTrans, stateOff, 1);
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(dfa, sidecar));
		// Byte [0xE9, 'a'] -> step 1 transitions 1->3 (non-self-loop), step 2 reads 'a' at pos < limit (line 433 true branch!)
		byte[] naTwo = new byte[] { (byte) 0xE9, 'a' };
		long rNa1 = FlatLexerNonAsciiWalker.continueByteWalk(naTbl, naTwo, (2L << 32) | 0L, 1, 0L, 0xE9);
		assertEquals(3, (int) rNa1);
		assertEquals(1, (int) (rNa1 >>> 32));
		// Byte [0xE9] -> step 1 transitions 1->3, step 2 hits pos == limit -> IntStream.EOF (line 433 false branch!)
		byte[] naOne = new byte[] { (byte) 0xE9 };
		long rNa2 = FlatLexerNonAsciiWalker.continueByteWalk(naTbl, naOne, (1L << 32) | 0L, 1, 0L, 0xE9);
		assertEquals(3, (int) rNa2);
		assertEquals(1, (int) (rNa2 >>> 32));
	}

	@Test
	public void testFlatLexerTableBuilderMintermQueueGrowthAndSkipTargets() {
		// Build a real lexer ATN with 72 distinct non-ASCII single-char rules + 1 ASCII rule:
		// running LexerATNSimulator populates LexerMintermEdgeCache with >64 non-ASCII targets
		// (triggering BFS queue growth in FlatLexerTableBuilder line 315!), plus an unmatched
		// non-ASCII char (caches ATNSimulator.ERROR -> skipped at line 310) and a target marked
		// predicated (skipped at line 310!).
		int numNonAsciiRules = 72;
		int totalRules = numNonAsciiRules + 1;
		ATN atn = new ATN(ATNType.LEXER, totalRules);
		TokensStartState ts = new TokensStartState();
		ts.atn = atn;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		for (int i = 0; i < totalRules; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
			atn.ruleToTokenType[i] = i + 1;
			ts.addTransition(new EpsilonTransition(rs));
			int cp = (i == 0) ? 'a' : (0x0100 + (i - 1) * 2);
			rs.addTransition(new AtomTransition(stop, cp));
		}
		atn.modeToDFA = new DFA[] { new DFA(ts, 0) };
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		// Warm ASCII rule + 72 non-ASCII rules + unmatched non-ASCII code point (0x0101 -> ERROR)
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		for (int i = 1; i < totalRules; i++) {
			char ch = (char) (0x0100 + (i - 1) * 2);
			assertEquals(i + 1, sim.match(CharStreams.fromString(String.valueOf(ch)), 0));
		}
		boolean threwNoViable = false;
		try {
			sim.match(CharStreams.fromString("\u0101"), 0);
		}
		catch (LexerNoViableAltException ex) {
			threwNoViable = true;
		}
		assertTrue(threwNoViable);
		DFAState s0 = dfa.s0.get();
		assertNotNull(s0);
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.getForFlatBuild(dfa, s0, dfa.getClearEpoch());
		assertNotNull(cache);
		assertSame(ATNSimulator.ERROR, cache.get(s0, 0x0101));
		// Mark one cached non-ASCII target as predicated so line 310 skips target.predicates != null
		DFAState predTarget = cache.get(s0, 0x0100 + 70 * 2);
		assertNotNull(predTarget);
		predTarget.predicates = new DFAState.PredPrediction[0];
		FlatLexerTableBuilder.BuildResult res = FlatLexerTableBuilder.buildWithSidecar(dfa, s0, dfa.getClearEpoch(), 0);
		assertNotNull(res);
		assertNotNull(res.table);
		assertTrue(res.table.buildStateCount >= 70);
	}

	@Test
	public void testFlatLexerTableBuilderHopcroftOverflowSealedAndDfaGuards() {
		// 1. Hopcroft minimization WITH rawHi != null (>16 non-terminal states + non-ASCII minterm edge -> L164 true)
		//    AND duplicate non-ASCII target (L308 putIfAbsent false) + multi-action executor (L608 length != 1).
		int nChain = 20;
		ATN atn = new ATN(ATNType.LEXER, 4);
		TokensStartState ts = new TokensStartState();
		ts.atn = atn;
		atn.addState(ts);
		atn.modeToStartState.add(ts);
		atn.ruleToStartState = new RuleStartState[2];
		atn.ruleToStopState = new RuleStopState[2];
		atn.ruleToTokenType = new int[] { 1, 2 };
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState s0Stop = new RuleStopState(); s0Stop.ruleIndex = 0; r0.stopState = s0Stop;
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1;
		RuleStopState s1Stop = new RuleStopState(); s1Stop.ruleIndex = 1; r1.stopState = s1Stop;
		atn.addState(r0); atn.addState(s0Stop); atn.addState(r1); atn.addState(s1Stop);
		atn.ruleToStartState[0] = r0; atn.ruleToStopState[0] = s0Stop;
		atn.ruleToStartState[1] = r1; atn.ruleToStopState[1] = s1Stop;
		ts.addTransition(new EpsilonTransition(r0));
		ts.addTransition(new EpsilonTransition(r1));
		r0.addTransition(new AtomTransition(s0Stop, 0x0100));
		r1.addTransition(new AtomTransition(s1Stop, 0x0102));
		atn.modeToDFA = new DFA[] { new DFA(ts, 0) };
		DFA dfa = atn.modeToDFA[0];
		LexerATNSimulator sim = new LexerATNSimulator(atn);
		assertEquals(1, sim.match(CharStreams.fromString("\u0100"), 0));
		assertEquals(2, sim.match(CharStreams.fromString("\u0102"), 0));
		DFAState ds0 = dfa.s0.get();
		assertNotNull(ds0);
		// Attach 19 non-terminal ASCII chain states so numNonTerminal > MINIMIZE_MIN_NON_TERMINAL (16)
		// while mintermCache has non-ASCII edges (rawHi != null)!
		DFAState prev = ds0;
		for (int i = 0; i < nChain; i++) {
			BasicState bs = new BasicState(); atn.addState(bs);
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			DFAState cur = dfa.addState(new DFAState(dfa, cs.clone(true)));
			cur.setAcceptState(new AcceptStateInfo(1));
			prev.setTarget('a', cur);
			prev = cur;
		}
		// Attach sealed state with lfSelfLoop, sealed state with crSelfLoop, and 2-action executor state (L436, L608)
		BasicState bLf = new BasicState(); atn.addState(bLf);
		ATNConfigSet cLf = new ATNConfigSet(); cLf.add(ATNConfig.create(bLf, 1, PredictionContext.EMPTY_LOCAL));
		DFAState stLf = dfa.addState(new DFAState(dfa, cLf.clone(true)));
		stLf.setAcceptState(new AcceptStateInfo(1));
		stLf.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(1L << 'x', 0L, true, true, false, 1L << 'x', 0L);
		ds0.setTarget('b', stLf);

		BasicState bCr = new BasicState(); atn.addState(bCr);
		ATNConfigSet cCr = new ATNConfigSet(); cCr.add(ATNConfig.create(bCr, 1, PredictionContext.EMPTY_LOCAL));
		DFAState stCr = dfa.addState(new DFAState(dfa, cCr.clone(true)));
		stCr.setAcceptState(new AcceptStateInfo(1));
		stCr.asciiSelfSnapshot = new DFAState.AsciiSelfLoopSnapshot(1L << 'x', 0L, true, false, true, 1L << 'x', 0L);
		ds0.setTarget('c', stCr);

		BasicState bAct = new BasicState(); atn.addState(bAct);
		ATNConfigSet cAct = new ATNConfigSet(); cAct.add(ATNConfig.create(bAct, 1, PredictionContext.EMPTY_LOCAL));
		DFAState stAct = dfa.addState(new DFAState(dfa, cAct.clone(true)));
		LexerActionExecutor twoActs = new LexerActionExecutor(new LexerAction[] {
			LexerSkipAction.INSTANCE, LexerPopModeAction.INSTANCE
		});
		stAct.setAcceptState(new AcceptStateInfo(1, twoActs));
		ds0.setTarget('d', stAct);

		// Also put a duplicate non-ASCII target into mintermCache (pointing to stLf already reached via 'b') -> L308 putIfAbsent false!
		LexerMintermEdgeCache cache = LexerMintermEdgeCache.getForRunner(sim, 0, ds0);
		assertNotNull(cache);
		org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(cache, "put",
			new Class<?>[] { DFAState.class, int.class, DFAState.class }, ds0, 0x0100, dfa.addState(new DFAState(dfa, new ATNConfigSet().clone(true))));
		org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(cache, "put",
			new Class<?>[] { DFAState.class, int.class, DFAState.class }, ds0, 0x0104, stLf);

		FlatLexerTableBuilder.BuildResult minRes = FlatLexerTableBuilder.buildWithSidecar(dfa, ds0, dfa.getClearEpoch(), 0);
		assertNotNull(minRes);
		assertNotNull(minRes.table);
		assertNotNull(minRes.nonAsciiSidecar);

		// 2. MAX_FLAT_STATES overflow during mintermCache BFS (L308 numStates < MAX_FLAT_STATES false & L343 bfsId == 0)!
		ATN capAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState capTs = new TokensStartState();
		capTs.atn = capAtn;
		capAtn.addState(capTs);
		capAtn.modeToStartState.add(capTs);
		capAtn.ruleToStartState = new RuleStartState[1];
		capAtn.ruleToStopState = new RuleStopState[1];
		capAtn.ruleToTokenType = new int[] { 1 };
		RuleStartState capR0 = new RuleStartState(); capR0.ruleIndex = 0;
		RuleStopState capStop = new RuleStopState(); capStop.ruleIndex = 0; capR0.stopState = capStop;
		capAtn.addState(capR0); capAtn.addState(capStop);
		capAtn.ruleToStartState[0] = capR0; capAtn.ruleToStopState[0] = capStop;
		capTs.addTransition(new EpsilonTransition(capR0));
		capR0.addTransition(new AtomTransition(capStop, 0x0100));
		capAtn.modeToDFA = new DFA[] { new DFA(capTs, 0) };
		DFA capDfa = capAtn.modeToDFA[0];
		LexerATNSimulator capSim = new LexerATNSimulator(capAtn);
		assertEquals(1, capSim.match(CharStreams.fromString("\u0100"), 0));
		DFAState capS0 = capDfa.s0.get();
		DFAState chain = capS0;
		// Create 4093 more ASCII chain states (total 4094 == MAX_FLAT_STATES), then cache an extra non-ASCII target!
		for (int i = 0; i < FlatLexerTable.MAX_FLAT_STATES - 1; i++) {
			BasicState bs = new BasicState(); capAtn.addState(bs);
			ATNConfigSet cs = new ATNConfigSet();
			cs.add(ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL));
			DFAState nxt = new DFAState(capDfa, cs.clone(true));
			nxt.setAcceptState(new AcceptStateInfo(1));
			chain.setTarget('a', nxt);
			chain = nxt;
		}
		BasicState extraBs = new BasicState(); capAtn.addState(extraBs);
		ATNConfigSet extraCs = new ATNConfigSet();
		extraCs.add(ATNConfig.create(extraBs, 1, PredictionContext.EMPTY_LOCAL));
		DFAState extraTarget = new DFAState(capDfa, extraCs.clone(true));
		extraTarget.setAcceptState(new AcceptStateInfo(1));
		LexerMintermEdgeCache capCache = LexerMintermEdgeCache.getForRunner(capSim, 0, capS0);
		assertNotNull(capCache);
		org.antlr.v4.runtime.atn.ReflectTestSupport.invoke(capCache, "put",
			new Class<?>[] { DFAState.class, int.class, DFAState.class }, capS0, 0x0102, extraTarget);
		FlatLexerTableBuilder.BuildResult capRes = FlatLexerTableBuilder.buildWithSidecar(capDfa, capS0, capDfa.getClearEpoch(), 0);
		assertNotNull(capRes);
		assertNotNull(capRes.table);

		// 3. DFA.java L288/L321/L358/L396/L398/L919: detached atnStartState.atn == null & stale/mismatched flatLexer table
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = capAtn;
		DFA orphanDfa = new DFA(orphanTs, 0);
		orphanTs.atn = null;
		DFAState orphanState = orphanDfa.addState(new DFAState(orphanDfa, new ATNConfigSet().clone(true)));
		assertNotNull(orphanState);
		// Stale non-AOT FlatLexerTable (ds0 == null, startState != ds0, buildEpoch != clearEpoch) on scanFlatStringPage/scanFlatBytePage/ensureFlatLexerReady
		FlatLexerTable staleTbl = minRes.table;
		int scanParams = (0 << 23) | (8 << 14) | 1;
		assertTrue(dfa.casFlatLexer(dfa.rawFlatLexer(), staleTbl));
		dfa.s0.set(null);
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1L, dfa.scanFlatStringPage("a", new long[8], 0, sim, scanParams));
		assertEquals(-1L, dfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), new long[8], sim, scanParams));
		DFAState otherS0 = new DFAState(dfa, new ATNConfigSet().clone(true));
		dfa.s0.set(otherS0);
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1L, dfa.scanFlatStringPage("a", new long[8], 0, sim, scanParams));
		assertEquals(-1L, dfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), new long[8], sim, scanParams));
		dfa.clear();
		dfa.s0.set(ds0);
		dfa.casFlatLexer(dfa.rawFlatLexer(), staleTbl);
		assertFalse(dfa.ensureFlatLexerReady(1));
		assertEquals(-1L, dfa.scanFlatStringPage("a", new long[8], 0, sim, scanParams));
		assertEquals(-1L, dfa.scanFlatBytePage(new byte[] { 'a' }, (1L << 32), new long[8], sim, scanParams));
	}
}
