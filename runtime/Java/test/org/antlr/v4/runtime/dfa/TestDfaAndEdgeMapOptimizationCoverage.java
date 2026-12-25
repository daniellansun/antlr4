/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests covering {@link DFAState}, {@link HashEdgeMap},
 * {@link ArrayEdgeMap}, {@link SingletonEdgeMap}, and concurrent edge
 * publication invariants introduced in the optimized runtime.
 */
public class TestDfaAndEdgeMapOptimizationCoverage {

	private static DFAState newParserState(int maxToken) {
		EmptyEdgeMap<DFAState> edges = new EmptyEdgeMap<DFAState>(-1, maxToken);
		EmptyEdgeMap<DFAState> ctx = new EmptyEdgeMap<DFAState>(-1, maxToken);
		return new DFAState(edges, ctx, new ATNConfigSet());
	}

	private static DFAState newLexerState() {
		EmptyEdgeMap<DFAState> edges = new EmptyEdgeMap<DFAState>(0, Character.MAX_CODE_POINT);
		EmptyEdgeMap<DFAState> ctx = new EmptyEdgeMap<DFAState>(-1, -2);
		ATNConfigSet configs = new ATNConfigSet();
		RuleStopState stop = new RuleStopState();
		configs.add(ATNConfig.create(stop, 1, PredictionContext.EMPTY_LOCAL));
		return new DFAState(edges, ctx, configs.clone(true));
	}

	@Test
	public void dfaStateParserFastEdgesPromotionRemovalAndBounds() {
		DFAState root = newParserState(64);
		DFAState t1 = newParserState(64);
		DFAState t2 = newParserState(64);

		// Empty -> Singleton -> Hash -> ArrayEdgeMap (triggers updateParserFastEdges!)
		root.setTarget(1, t1);
		assertSame(t1, root.getTarget(1));
		assertNull(root.getTarget(2));

		// Idempotent setTarget fast-return
		root.setTarget(1, t1);

		// Promote Singleton -> Hash (via HashEdgeMap.ofTwo) -> ArrayEdgeMap
		for (int sym = -1; sym <= 40; sym++) {
			root.setTarget(sym, (sym & 1) == 0 ? t1 : t2);
		}
		// Now backed by ArrayEdgeMap + fastEdges
		assertSame(t2, root.getTarget(-1));
		assertSame(t1, root.getTarget(0));
		assertSame(t1, root.getTarget(40));
		// Idempotent setTarget while backed by ArrayEdgeMap + fastEdges
		root.setTarget(40, t1);
		// Overwrite existing edge on fastEdges
		root.setTarget(40, t2);
		assertSame(t2, root.getTarget(40));
		// Out-of-range symbols (including Integer.MIN_VALUE and Integer.MAX_VALUE)
		assertNull(root.getTarget(-2));
		assertNull(root.getTarget(65));
		assertNull(root.getTarget(Integer.MIN_VALUE));
		assertNull(root.getTarget(Integer.MAX_VALUE));
		// Removing edge via setTarget(sym, null) clears fastEdges slot
		root.setTarget(40, null);
		assertNull(root.getTarget(40));

		// Parser state with minEdgeIndex > 0 does not use fastEdges
		DFAState shifted = new DFAState(new EmptyEdgeMap<DFAState>(5, 20), new EmptyEdgeMap<DFAState>(-1, -2), new ATNConfigSet());
		for (int s = 5; s <= 18; s++) {
			shifted.setTarget(s, t1);
		}
		assertSame(t1, shifted.getTarget(10));
		shifted.setTarget(10, t1); // idempotent on non-fastEdges ArrayEdgeMap

		// Shifted wide range (minIndex > 0 && maxIndex > 0xFFFF): must NOT treat as 0-based lexer fastEdges
		DFAState shiftedWide = new DFAState(new EmptyEdgeMap<DFAState>(5, 70000), new EmptyEdgeMap<DFAState>(-1, -2), new ATNConfigSet());
		shiftedWide.setTarget(65, t1);
		shiftedWide.setTarget(66, t2);
		assertSame(t1, shiftedWide.getTarget(65));
		assertSame(t2, shiftedWide.getTarget(66));
		assertSame(t1, shiftedWide.getLexerTarget(65));
		assertNull(shiftedWide.getTarget(4));
		assertNull(shiftedWide.getLexerTarget(64));
	}

	@Test
	public void dfaStateLexerAcceptLifecycleSelfLoopsAndContextSymbols() {
		DFAState lex = newLexerState();
		DFAState other = newLexerState();

		// Terminal accept -> non-ERROR edge flips ACCEPT_TERMINAL to ACCEPT_CONTINUE
		LexerActionExecutor skipExec = new LexerActionExecutor(new LexerAction[] { LexerSkipAction.INSTANCE });
		lex.setAcceptState(new AcceptStateInfo(1, skipExec));
		assertEquals(DFAState.ACCEPT_TERMINAL, lex.getAcceptKind());
		assertTrue(lex.isSingleSkipAccept());
		assertTrue(lex.isAcceptState());
		assertEquals(1, lex.getUnconflictedPrediction());

		// Self-loop ASCII bits (0..63 and 64..127), excluding '\n' and '\r'
		lex.setTarget('a', lex);
		lex.setTarget('0', lex);
		lex.setTarget('\n', lex);
		lex.setTarget('\r', lex);
		assertEquals(DFAState.ACCEPT_CONTINUE, lex.getAcceptKind());
		assertTrue(((lex.getAsciiSelfLoopHi() >>> 'a') & 1L) != 0L);
		assertTrue(((lex.getAsciiSelfLoopLo() >>> '0') & 1L) != 0L);
		assertEquals(0L, (lex.getAsciiSelfLoopLo() >>> '\n') & 1L);
		assertEquals(0L, (lex.getAsciiSelfLoopLo() >>> '\r') & 1L);

		// Idempotent setTarget on ASCII self-loop, newline, and non-ASCII
		lex.setTarget('a', lex);
		lex.setTarget('\n', lex);
		lex.setTarget(0x4E2D, other);
		lex.setTarget(0x4E2D, other);
		assertSame(other, lex.getLexerTarget(0x4E2D));
		assertNull(lex.getLexerTarget(-1));

		// Overwrite self-loop clears self-loop bit
		lex.setTarget('a', other);
		assertEquals(0L, (lex.getAsciiSelfLoopHi() >>> 'a') & 1L);
		lex.setTarget('0', other);
		assertEquals(0L, (lex.getAsciiSelfLoopLo() >>> '0') & 1L);

		// Reset acceptStateInfo to null
		lex.setAcceptState(null);
		assertFalse(lex.isAcceptState());
		assertEquals(DFAState.ACCEPT_NONE, lex.getAcceptKind());
		assertEquals(ATN.INVALID_ALT_NUMBER, lex.getPrediction());
		assertNull(lex.getLexerActionExecutor());
		assertFalse(lex.isSingleSkipAccept());

		// Static lexer start idempotency
		lex.markStaticLexerStart();
		lex.markStaticLexerStart();
		assertTrue(lex.isStaticLexerStart());

		// Context sensitivity & context symbols (negative, 0, >64 growth, idempotent)
		DFAState ctxState = newParserState(200);
		assertFalse(ctxState.isContextSymbol(1));
		ctxState.setContextSensitive(new ATN(ATNType.PARSER, 200));
		ctxState.setContextSensitive(new ATN(ATNType.PARSER, 200)); // idempotent
		assertFalse(ctxState.isContextSymbol(-10));
		ctxState.setContextSymbol(-10); // ignored (bit < 0)
		ctxState.setContextSymbol(5);
		ctxState.setContextSymbol(5); // idempotent
		ctxState.setContextSymbol(150); // grows long[] word
		assertTrue(ctxState.isContextSymbol(5));
		assertTrue(ctxState.contextSymbolAfterEdge(150));
		assertFalse(ctxState.isContextSymbol(149));

		// Context targets including EMPTY_FULL_STATE_KEY
		ctxState.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, other);
		ctxState.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, other); // idempotent
		assertSame(other, ctxState.getContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY));
		ctxState.setContextTarget(7, lex);
		Map<Integer, DFAState> cmap = ctxState.getContextEdgeMap();
		assertEquals(2, cmap.size());
		assertSame(other, cmap.get(PredictionContext.EMPTY_FULL_STATE_KEY));
	}

	@Test
	public void hashEdgeMapNormalizationOfTwoCollisionsDirectDemotionAndRemove() {
		// normalizePowerOfTwo: <= 1, power of 2, non-power of 2
		HashEdgeMap<String> hMin = new HashEdgeMap<String>(0, 100, 0);
		assertEquals(1, hMin.tableLength());
		HashEdgeMap<String> hOdd = new HashEdgeMap<String>(0, 100, 5);
		assertEquals(8, hOdd.tableLength());

		// HashEdgeMap.ofTwo colliding (k1 & 7 == k2 & 7) and non-colliding
		AbstractEdgeMap<String> nonColliding = HashEdgeMap.ofTwo(-1, 64, 1, "a", 2, "b");
		assertEquals("a", nonColliding.get(1));
		assertEquals("b", nonColliding.get(2));
		AbstractEdgeMap<String> colliding = HashEdgeMap.ofTwo(-1, 64, 1, "a", 9, "b");
		assertEquals("a", colliding.get(1));
		assertEquals("b", colliding.get(9));

		// Direct-index lexer promotion, overwrite, and out-of-range demotion
		AbstractEdgeMap<String> lexMap = new HashEdgeMap<String>(0, Character.MAX_CODE_POINT, 8);
		// Insert enough colliding keys in [0..15] to trigger resize -> directIndex=true
		for (int k = 0; k < 12; k++) {
			lexMap = lexMap.put(k, "v" + k);
		}
		assertTrue(lexMap instanceof HashEdgeMap);
		HashEdgeMap<String> hm = (HashEdgeMap<String>) lexMap;
		assertTrue("Expected direct-index promotion for dense ASCII lexer keys", hm.isDirectIndex());
		assertNotNull(hm.directTable());
		// Overwrite existing key in directIndex mode (same & different value)
		hm.put(0, "v0");
		hm.put(0, "v0-updated");
		assertEquals("v0-updated", hm.get(0));
		assertNull(hm.get(-1));
		assertNull(hm.get(999999));
		// Out-of-range key demotes directIndex -> hashed
		AbstractEdgeMap<String> demoted = hm.put(0x4E2D, "han");
		assertEquals("han", demoted.get(0x4E2D));
		assertEquals("v0-updated", demoted.get(0));
		lexMap = demoted;
		// Overwrite existing key in hashed mode (same & different value)
		lexMap = lexMap.put(0x4E2D, "han");
		lexMap = lexMap.put(0x4E2D, "han2");
		assertEquals("han2", lexMap.get(0x4E2D));

		// Remove missing, remove present, clear, toMap, entrySet
		AbstractEdgeMap<String> afterRemoveMiss = lexMap.remove(777777);
		assertSame(lexMap, afterRemoveMiss);
		AbstractEdgeMap<String> afterRemove = lexMap.remove(0x4E2D);
		assertNull(afterRemove.get(0x4E2D));
		assertEquals(afterRemove.size(), afterRemove.toMap().size());
		assertEquals(afterRemove.size(), afterRemove.entrySet().size());
		assertTrue(afterRemove.clear().isEmpty());

		// Wide range > 4096 linear probe overflow -> resize
		AbstractEdgeMap<String> wide = new HashEdgeMap<String>(0, 100000, 8);
		// Keys 0, 8, 16, 24, 32 all hash to bucket 0 -> exceeds MAX_PROBE (4) -> resizes
		for (int i = 0; i < 6; i++) {
			wide = wide.put(i * 8, "k" + i);
		}
		for (int i = 0; i < 6; i++) {
			assertEquals("k" + i, wide.get(i * 8));
		}
	}

	@Test
	public void arrayEdgeMapInvalidRangeAndFromHashEdgeCases() {
		try {
			new ArrayEdgeMap<String>(Integer.MIN_VALUE, Integer.MAX_VALUE);
			fail("expected IllegalArgumentException for overflow range");
		} catch (IllegalArgumentException expected) {
		}

		HashEdgeMap<String> h = new HashEdgeMap<String>(0, 10, 8);
		h.put(1, "a");
		h.put(2, "b");
		// Extra key replaces existing key 1 (does not double-count size)
		ArrayEdgeMap<String> promoted = ArrayEdgeMap.fromHash(h, 1, "a2");
		assertEquals(2, promoted.size());
		assertEquals("a2", promoted.get(1));
		assertEquals("b", promoted.get(2));
		assertNotNull(promoted.tableSnapshot());

		// Disjoint ArrayEdgeMap putAll (minOverlap > maxOverlap)
		ArrayEdgeMap<String> other = new ArrayEdgeMap<String>(20, 30);
		other.put(25, "x");
		promoted.putAll(other);
		assertEquals(2, promoted.size());
	}

	@Test
	public void dfaStateConcurrentSetAndGetStress() throws Exception {
		final DFAState root = newParserState(128);
		final DFAState[] targets = new DFAState[128];
		for (int i = 0; i < targets.length; i++) {
			targets[i] = newParserState(128);
			targets[i].stateNumber = i;
		}
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Callable<Void>> tasks = new ArrayList<Callable<Void>>();
			for (int t = 0; t < 4; t++) {
				final int tid = t;
				tasks.add(new Callable<Void>() {
					@Override
					public Void call() {
						for (int round = 0; round < 3; round++) {
							for (int i = 0; i < targets.length; i++) {
								int sym = (i + tid * 17) & 127;
								root.setTarget(sym, targets[sym]);
								DFAState got = root.getTarget(sym);
								assertSame(targets[sym], got);
							}
						}
						return null;
					}
				});
			}
			for (Future<Void> f : pool.invokeAll(tasks)) {
				f.get();
			}
			for (int i = 0; i < targets.length; i++) {
				assertSame(targets[i], root.getTarget(i));
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	@Test
	public void dfaStateAndEdgeMapCompleteBranchCoverage() {
		// 1. DFAState.initStaticAsciiSelfLoop all guard arms (L667, L672)
		DFAState s = newLexerState();
		DFAState other = newLexerState();
		long zeroBit = 1L << '0';
		long aBit = 1L << ('a' - 64);
		long bBit = 1L << ('b' - 64);

		// Not accept state + sealed=true -> nextSealed=false
		s.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertFalse(s.isAsciiSelfComplete());
		// Reset back to EMPTY (cur.lo==0 && cur.hi==0 && !nextSealed && cleanLo==0 && hi==0)
		s.initStaticAsciiSelfLoop(0L, 0L, false);
		assertFalse(s.isAsciiSelfComplete());

		// Accept state + only newline bits (cleanLo | hi == 0) + sealed=true -> nextSealed=false
		s.setAcceptState(new AcceptStateInfo(1, null));
		s.initStaticAsciiSelfLoop((1L << '\n') | (1L << '\r'), 0L, true);
		assertFalse(s.isAsciiSelfComplete());

		// Materialize hi self-loop on 'a', then initStaticAsciiSelfLoop with disjoint mask 'b' -> ((cur.lo & ~cleanLo) | (cur.hi & ~hi)) != 0 -> nextSealed=false
		s.setTarget('a', s);
		s.initStaticAsciiSelfLoop(0L, bBit, true);
		assertFalse(s.isAsciiSelfComplete());
		// Reset static masks while cur.hi != 0 (L672: cur.lo==0 && cur.hi!=0)
		s.initStaticAsciiSelfLoop(0L, 0L, false);
		// Materialize lo self-loop on '0', clear 'a', reset static masks while cur.lo != 0 (L672: cur.lo!=0)
		s.setTarget('0', s);
		s.setTarget('a', other);
		s.initStaticAsciiSelfLoop(zeroBit, 0L, false);
		s.initStaticAsciiSelfLoop(0L, 0L, false);
		// Clear '0', set staticHi only with sealed=false (L672: cur.lo==0 && cur.hi==0 && !nextSealed && cleanLo==0 && hi!=0)
		s.setTarget('0', other);
		s.initStaticAsciiSelfLoop(0L, aBit, false);
		s.initStaticAsciiSelfLoop(0L, 0L, false);

		// 2. isAsciiSelfSnapshotConsistent + setTarget fast-path + unseal + pendingSelfSnap (L691, L697, L723, L783, L789)
		DFAState sealTest = newLexerState();
		sealTest.setAcceptState(new AcceptStateInfo(1, null));
		// prev == null && target == null on L789
		sealTest.setTarget('a', null);
		// Repeat setTarget('\r', sealTest) covers symbol == '\r' crSelfLoop tracking & idempotency
		sealTest.setTarget('\r', sealTest);
		sealTest.setTarget('\r', sealTest);
		assertTrue(sealTest.getAsciiSelfLoopSnapshot().crSelfLoop);
		assertTrue(sealTest.getAsciiSelfLoopSnapshot().hasLineSelfLoop());
		// Materialized '\r' self-loop blocks static sealing just like '\n' lfSelfLoop
		sealTest.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertFalse(sealTest.isAsciiSelfComplete());
		sealTest.setTarget('\r', null);
		assertFalse(sealTest.getAsciiSelfLoopSnapshot().crSelfLoop);

		// Install non-ERROR non-self edge 'x' -> other BEFORE sealing; sealing succeeds because cur.lo==0 && cur.hi==0 && !lfSelfLoop && !crSelfLoop
		sealTest.setTarget('x', other);
		sealTest.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		assertTrue(sealTest.isAsciiSelfComplete());
		// Repeat setTarget('x', other): hits isAsciiSelfSnapshotConsistent returning false (target != this on sealed),
		// enters synchronized, unseals with staticLo != 0 (L783), and sees prev['x'] == other (L789 false)!
		sealTest.setTarget('x', other);
		assertFalse(sealTest.isAsciiSelfComplete());

		// Repeat with staticHi != 0 and '\r' -> sealTest2 (self edge NOT in static masks!)
		DFAState sealTest2 = newLexerState();
		sealTest2.setAcceptState(new AcceptStateInfo(1, null));
		sealTest2.initStaticAsciiSelfLoop(0L, aBit, true);
		assertTrue(sealTest2.isAsciiSelfComplete());
		// Adding '\r' -> sealTest2 hits target == this && staticBit == 0 -> unseals with staticHi != 0 and sets crSelfLoop!
		sealTest2.setTarget('\r', sealTest2);
		assertFalse(sealTest2.isAsciiSelfComplete());
		assertTrue(sealTest2.getAsciiSelfLoopSnapshot().crSelfLoop);

		// Sealed state with ERROR edge repeated (L697 target == ERROR) and self-edge removed via ERROR (L783 newLo==0 && newHi==0 && newSealed==true!)
		DFAState sealTest3 = newLexerState();
		sealTest3.setAcceptState(new AcceptStateInfo(1, null));
		sealTest3.initStaticAsciiSelfLoop(zeroBit, 0L, true);
		sealTest3.setTarget('z', org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		sealTest3.setTarget('z', org.antlr.v4.runtime.atn.ATNSimulator.ERROR);
		assertTrue(sealTest3.isAsciiSelfComplete());
		sealTest3.setTarget('0', sealTest3);
		sealTest3.setTarget('0', sealTest3); // L697: target == this && staticBit == 1 -> consistent!
		sealTest3.setTarget('0', org.antlr.v4.runtime.atn.ATNSimulator.ERROR); // L783: newLo==0, newHi==0, newSealed==true!
		assertTrue(sealTest3.isAsciiSelfComplete());
		assertEquals(0L, sealTest3.getAsciiSelfLoopLo());

		// 3. Lexer DFAState promoted to direct-index HashEdgeMap of capacity >= 256 -> repeat setTarget(128, other) (L710-712)
		DFAState wideLex = newLexerState();
		for (int k = 0; k <= 140; k++) {
			wideLex.setTarget(k, other);
		}
		assertSame(other, wideLex.getLexerTarget(128));
		wideLex.setTarget(128, other); // idempotent hit on non-ASCII direct-indexed HashEdgeMap (L710-712)!

		// 4. Parser DFAState with minIndex == 0, maxIndex <= 0xFFFF -> direct-index HashEdgeMap (L729-730, L819-820) -> ArrayEdgeMap (L813, L877, L886)
		DFAState zeroMin = new DFAState(new EmptyEdgeMap<DFAState>(0, 64), new EmptyEdgeMap<DFAState>(-1, 8), new ATNConfigSet());
		// Insert keys 0..3 -> HashEdgeMap(cap=8, hashed); trigger collision on bucket 0 (0, 8) to resize to cap=16 (directIndex=true!)
		zeroMin.setTarget(0, other);
		zeroMin.setTarget(1, other);
		zeroMin.setTarget(8, other); // collides with 0 in small range (probeLimit=1) -> resizes to cap=16 directIndex=true!
		assertSame(other, zeroMin.getTarget(8));
		zeroMin.setTarget(8, other); // idempotent fast-return on minIndex==0 directIndex HashEdgeMap (L729-730)!
		// Insert more keys to promote to ArrayEdgeMap(minIndex=0, maxIndex=64) -> updateShiftedFastEdges (L813, L877, L886)
		for (int k = 2; k <= 20; k++) {
			zeroMin.setTarget(k, other);
		}
		assertSame(other, zeroMin.getTarget(10));
		zeroMin.setTarget(10, s);      // overwrite existing slot in updateShiftedFastEdges (prev.length == targetLen, prev[idx] != target)
		assertSame(s, zeroMin.getTarget(10));
		zeroMin.setTarget(50, null);   // slot 50 already null -> prev[idx] == target (L886 false)
		zeroMin.setTarget(-1, other);  // out-of-range symbol -> idx == 0 (idx > 0 false on L886)
		zeroMin.setTarget(100, other); // out-of-range symbol -> idx >= prev.length (L886 false)

		// Parser ArrayEdgeMap(minIndex=-1): out-of-range / no-op null setTarget hits fastEdges == backing (L805 false)
		DFAState parserArr = newParserState(32);
		for (int k = -1; k <= 20; k++) {
			parserArr.setTarget(k, other);
		}
		parserArr.setTarget(30, null);  // already null -> backing == fastEdges
		parserArr.setTarget(99, other); // out of range -> backing == fastEdges

		// Lexer SingletonEdgeMap non-ASCII repeat (L710 cur.getClass() != HashEdgeMap.class)
		DFAState singleLex = newLexerState();
		singleLex.setTarget(0x4E2D, other);
		singleLex.setTarget(0x4E2D, other);
		assertSame(other, singleLex.getLexerTarget(0x4E2D));

		// Parser ArrayEdgeMap with minIndex < -1 repeat (L728 cur.minIndex >= -1 false)
		DFAState negMin = new DFAState(new EmptyEdgeMap<DFAState>(-5, 10), new EmptyEdgeMap<DFAState>(-1, 8), new ATNConfigSet());
		for (int k = -5; k <= 8; k++) {
			negMin.setTarget(k, other);
		}
		negMin.setTarget(0, other);
		assertSame(other, negMin.getTarget(0));

		// Parser minIndex == 0 hashed HashEdgeMap repeat (L730 !isDirectIndex()) AND directIndex -> hashed demotion resetting fastEdges (L814 fastEdges.length != 0 true!)
		DFAState demoteZeroMin = new DFAState(new EmptyEdgeMap<DFAState>(0, 64), new EmptyEdgeMap<DFAState>(-1, 8), new ATNConfigSet());
		demoteZeroMin.setTarget(0, other);
		demoteZeroMin.setTarget(1, other); // HashEdgeMap(cap=8, directIndex=false)
		demoteZeroMin.setTarget(0, other); // L730: cur.getClass()==HashEdgeMap && minIndex==0 && !isDirectIndex()!
		demoteZeroMin.setTarget(8, other); // resizes to cap=16 directIndex=true -> fastEdges.length == 17!
		demoteZeroMin.setTarget(50, s);    // key 50 >= 16 demotes directIndex -> hashed -> L814 else if (fastEdges.length != 0) resets EMPTY_FAST_EDGES!
		assertSame(s, demoteZeroMin.getTarget(50));
		assertSame(other, demoteZeroMin.getTarget(0));

		// Parser minIndex == -1 HashEdgeMap repeat (L729: cur.getClass()==HashEdgeMap && cur.minIndex != 0)
		DFAState parserHash = newParserState(64);
		parserHash.setTarget(1, other);
		parserHash.setTarget(2, s);
		parserHash.setTarget(1, other);
		assertSame(other, parserHash.getTarget(1));

		// 5. ArrayEdgeMap & HashEdgeMap strict dfaBacked invariant tests
		try {
			ArrayEdgeMap.fromHash(new HashEdgeMap<String>(-1, Integer.MAX_VALUE), 0, "x");
			fail("Expected IllegalArgumentException for lenLong > Integer.MAX_VALUE");
		} catch (IllegalArgumentException expected) {}

		// Non-dfaBacked generic maps allocate Object[] and reject dfaTable() / directDfaTable()
		final ArrayEdgeMap<DFAState> genericArr = ArrayEdgeMap.fromHash(new HashEdgeMap<DFAState>(0, 10), 0, null);
		try {
			genericArr.dfaTable();
			fail("Expected IllegalStateException on non-dfaBacked ArrayEdgeMap");
		} catch (IllegalStateException expected) {}

		AbstractEdgeMap<String> directStr = new HashEdgeMap<String>(0, 100, 8);
		directStr = directStr.put(0, "s0");
		directStr = directStr.put(8, "s8");
		assertTrue(((HashEdgeMap<String>) directStr).isDirectIndex());
		try {
			((HashEdgeMap<String>) directStr).directDfaTable();
			fail("Expected IllegalStateException on non-dfaBacked HashEdgeMap");
		} catch (IllegalStateException expected) {}
		String sameRef = "s0";
		directStr = directStr.put(0, sameRef);
		directStr = directStr.put(0, sameRef);
		assertSame(sameRef, directStr.get(0));

		// DFA-backed map chain: EmptyEdgeMap.forDfa -> SingletonEdgeMap -> HashEdgeMap(direct) -> ArrayEdgeMap
		AbstractEdgeMap<DFAState> dfaMap = EmptyEdgeMap.forDfa(0, 100);
		assertTrue(dfaMap.dfaBacked);
		dfaMap = dfaMap.put(0, other);
		assertTrue(dfaMap instanceof SingletonEdgeMap && dfaMap.dfaBacked);
		// SingletonEdgeMap enforces DFAState on dfaBacked maps
		try {
			((AbstractEdgeMap) dfaMap).put(1, "notDfa");
			fail("Expected ClassCastException for non-DFAState in SingletonEdgeMap");
		} catch (ClassCastException expected) {}
		try {
			((AbstractEdgeMap) dfaMap).put(0, "notDfa");
			fail("Expected ClassCastException for overwrite non-DFAState in SingletonEdgeMap");
		} catch (ClassCastException expected) {}

		dfaMap = dfaMap.put(8, s); // collides with 0 in small range (probeLimit=1) -> HashEdgeMap(cap=16, directIndex=true)
		assertTrue(dfaMap instanceof HashEdgeMap && dfaMap.dfaBacked);
		HashEdgeMap<DFAState> dfaHash = (HashEdgeMap<DFAState>) dfaMap;
		assertTrue(dfaHash.isDirectIndex());
		assertNotNull(dfaHash.directDfaTable());
		try {
			((HashEdgeMap) dfaHash).put(2, "notDfa");
			fail("Expected ArrayStoreException without Object[] demotion");
		} catch (ArrayStoreException expected) {}
		assertNotNull(dfaHash.directDfaTable());

		// Promote HashEdgeMap -> ArrayEdgeMap preserving dfaBacked and non-null dfaTable()
		for (int k = 1; k <= 6; k++) {
			dfaMap = dfaMap.put(k, other);
		}
		dfaMap = dfaMap.put(16, other); // key 16 collides with 0 in cap=16 -> nextCap=32 -> ArrayEdgeMap.fromHash
		assertTrue(dfaMap instanceof ArrayEdgeMap && dfaMap.dfaBacked);
		ArrayEdgeMap<DFAState> dfaArr = (ArrayEdgeMap<DFAState>) dfaMap;
		assertNotNull(dfaArr.dfaTable());
		dfaArr.put(1, null);
		assertNotNull(dfaArr.dfaTable());
		try {
			((ArrayEdgeMap) dfaArr).put(4, "notDfa");
			fail("Expected ArrayStoreException without Object[] demotion in ArrayEdgeMap");
		} catch (ArrayStoreException expected) {}
		assertNotNull(dfaArr.dfaTable());

		// Clear propagates dfaBacked cleanly back to EmptyEdgeMap
		AbstractEdgeMap<DFAState> clearedDfa = dfaArr.clear();
		assertTrue(clearedDfa instanceof EmptyEdgeMap && clearedDfa.dfaBacked);

		// Hashed HashEdgeMap throws IllegalStateException if directDfaTable() is called directly
		final HashEdgeMap<DFAState> nonDirectHash = new HashEdgeMap<DFAState>(-1, 100, 8, true);
		try {
			nonDirectHash.directDfaTable();
			fail("Expected IllegalStateException on non-direct-indexed HashEdgeMap");
		} catch (IllegalStateException expected) {}
	}

	@Test
	public void predDecisionTreeEvalUnderMaskChecksAllAtomsAndOrTypes() {
		SemanticContext.Predicate a0 = new SemanticContext.Predicate(1, 0, false);
		SemanticContext.Predicate a1 = new SemanticContext.Predicate(1, 1, false);
		SemanticContext.Predicate unknown = new SemanticContext.Predicate(1, 99, false);
		SemanticContext.Predicate[] atoms = new SemanticContext.Predicate[] { a0, a1 };

		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.NONE, atoms, 2, 0));
		assertTrue(PredDecisionTree.evalUnderMask(a0, atoms, 2, 0b01));
		assertTrue(PredDecisionTree.evalUnderMask(a1, atoms, 2, 0b10));
		assertFalse(PredDecisionTree.evalUnderMask(a1, atoms, 2, 0b01));
		// Unknown atom must return false even when bit (nAtoms - 1) is set!
		assertFalse(PredDecisionTree.evalUnderMask(unknown, atoms, 2, 0b11));

		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.and(a0, a1), atoms, 2, 0b11));
		assertFalse(PredDecisionTree.evalUnderMask(SemanticContext.and(a0, unknown), atoms, 2, 0b11));

		assertTrue(PredDecisionTree.evalUnderMask(SemanticContext.or(a0, a1), atoms, 2, 0b10));
		assertFalse(PredDecisionTree.evalUnderMask(SemanticContext.or(a0, unknown), atoms, 2, 0b10));

		// Unsupported SemanticContext subtype must safely return false rather than throwing ClassCastException
		assertFalse(PredDecisionTree.evalUnderMask(new SemanticContext.PrecedencePredicate(1), atoms, 2, 0b11));
	}

	@Test
	public void testDfaBackedConstructorGuardsAndAsciiSelfSnapshotMismatch() {
		// ArrayEdgeMap direct package-private constructor for both dfaBacked == true and false
		ArrayEdgeMap<DFAState> dfaBackedArray = new ArrayEdgeMap<DFAState>(0, 4, true);
		ArrayEdgeMap<Object> objectBackedArray = new ArrayEdgeMap<Object>(0, 4, false);
		assertTrue(dfaBackedArray.dfaBacked && dfaBackedArray.dfaTable() != null);
		assertFalse(objectBackedArray.dfaBacked);
		assertNotNull(objectBackedArray.put(1, "ok").get(1));

		// SingletonEdgeMap dfaBacked null and non-DFAState guards
		SingletonEdgeMap<DFAState> nullSingleton = new SingletonEdgeMap<DFAState>(0, 4, 1, null, true);
		assertTrue(nullSingleton.dfaBacked);
		assertNull(nullSingleton.get(1));
		assertNull(nullSingleton.get(2));
		SingletonEdgeMap<Object> objSingleton = new SingletonEdgeMap<Object>(0, 4, 1, "str");
		assertEquals("str", objSingleton.get(1));
		DFAState singletonTarget = newParserState(4);
		SingletonEdgeMap<DFAState> dfaSingleton = new SingletonEdgeMap<DFAState>(0, 4, 1, singletonTarget, true);
		assertSame(singletonTarget, dfaSingleton.get(1));
		assertNull(dfaSingleton.get(2));
		DFAState singletonCarrier = new DFAState(EmptyEdgeMap.forDfa(-1, 8), EmptyEdgeMap.forDfa(-1, 8), new ATNConfigSet());
		singletonCarrier.setTarget(5, singletonTarget);
		assertSame(singletonTarget, singletonCarrier.getTarget(5));
		assertNull(singletonCarrier.getTarget(6));
		try {
			new SingletonEdgeMap<Object>(0, 4, 1, "bad", true);
			fail("Expected ClassCastException for non-DFAState in dfaBacked SingletonEdgeMap");
		}
		catch (ClassCastException expected) {}

		// HashEdgeMap.ofTwo null and non-DFAState checks on v1 and v2
		AbstractEdgeMap<DFAState> twoNulls = HashEdgeMap.ofTwo(0, 10, 1, null, 2, null, true);
		assertTrue(twoNulls.dfaBacked);
		try {
			HashEdgeMap.ofTwo(0, 10, 1, "bad", 2, null, true);
			fail("Expected ClassCastException on bad v1");
		}
		catch (ClassCastException expected) {}
		try {
			HashEdgeMap.ofTwo(0, 10, 1, null, 2, "bad", true);
			fail("Expected ClassCastException on bad v2");
		}
		catch (ClassCastException expected) {}

		// DFAState isAsciiSelfSnapshotConsistent: sealed lexer accept state with static self-loop vs non-self target
		DFAState state = newLexerState();
		state.setAcceptState(new AcceptStateInfo(1));
		DFAState other = newLexerState();
		state.setTarget('a', state);
		state.setTarget('z', other);
		// Re-seal over 'a' only while 'z' already points to non-self target; sealed static exit rejects fast no-op on 'z'
		state.initStaticAsciiSelfLoop(1L << 'a', 0L, true);
		state.setTarget('a', state); // consistent fast no-op (bit 'a' in lo & staticLo)
		state.setTarget('z', other); // sealed=true & non-ERROR non-self target -> hits L683-685 consistency check
		// Overwrite static mask with self-loop bit for 'a' only (while 'z' stays non-self, unsealed)
		state.initStaticAsciiSelfLoop(1L << 'a', 1L << ('b' - 64), false);
		state.setTarget('z', other); // non-sealed non-self -> fast no-op
		assertSame(state, state.getTarget('a'));
		assertSame(other, state.getTarget('z'));
	}
}
