/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 coverage tests for remaining {@code org.antlr.v4.runtime.dfa}
 * classes: {@link DFAStateEdgeSupport}, {@link HashEdgeMap}, {@link ArrayEdgeMap},
 * {@link SingletonEdgeMap}, {@link SparseEdgeMap}, {@link DFAState}, {@link DFA},
 * {@link DfaStatsCollector}, {@link DfaStats}, and {@link DFASerializer}.
 */
public class TestCovIter1RuntimeDfaEdgeMaps {

	private static ATN buildLexerAtn() {
		ATN atn = new ATN(ATNType.LEXER, 10);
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
		return atn;
	}

	private static ATN buildParserAtn(int maxTokenType) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		RuleStartState r0 = new RuleStartState();
		BasicBlockStartState dec0 = new BasicBlockStartState();
		BasicBlockStartState dec1 = new BasicBlockStartState();
		BlockEndState bend = new BlockEndState();
		RuleStopState e0 = new RuleStopState();
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] { r0, dec0, dec1, bend, e0 }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		r0.stopState = e0;
		dec0.endState = bend;
		dec1.endState = bend;
		bend.startState = dec0;
		atn.defineDecisionState(dec0);
		atn.defineDecisionState(dec1);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { e0 };
		atn.clearDFA();
		return atn;
	}

	@Test
	public void testDfaStateEdgeSupportAndDfaStateEdgeCases() {
		ATN lexAtn = buildLexerAtn();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATN parseAtn = buildParserAtn(64);
		DFA parseDfa = parseAtn.decisionToDFA[0];

		// 1. 4-arg updateAsciiEdgesArray overload (L206)
		DFAState s1 = new DFAState(lexDfa, new ATNConfigSet());
		DFAState[] arr = DFAStateEdgeSupport.updateAsciiEdgesArray(
			DFAState.EMPTY_ASCII_EDGES, DFAState.EMPTY_ASCII_EDGES, 'a', s1);
		assertSame(s1, arr['a']);

		// 2. isNonAsciiEdgeCacheConsistent (L302-303, L311) & setNonAsciiTargetLocked idempotent return (L343-345)
		HashEdgeMap<DFAState> directLarge = HashEdgeMap.ofDirectSingle(0, Character.MAX_CODE_POINT, 5, s1, 16);
		DFAState[] directVals = directLarge.directDfaTable();
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, null, null, 5, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, -1, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, 999, s1));
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, 5, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(directLarge, directVals, null, 4, s1));

		HashEdgeMap<DFAState> nonDirectLarge = new HashEdgeMap<DFAState>(0, Character.MAX_CODE_POINT, 8, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(nonDirectLarge, null, null, 5, s1));

		ArrayEdgeMap<DFAState> compactArr = new ArrayEdgeMap<DFAState>(-1, 10, true);
		compactArr.put(3, s1);
		DFAState[] fast = new DFAState[12];
		fast[4] = s1;
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, null, 3, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, -2, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, 50, s1));
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, 3, s1));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(compactArr, null, fast, 2, s1));

		// setNonAsciiTargetLocked idempotent return when consistent (L343-345) & rebuild when inconsistent (fastEdges null)
		DFAState ps = new DFAState(parseDfa, new ATNConfigSet());
		ps.edges = compactArr;
		ps.fastEdges = fast;
		DFAStateEdgeSupport.setNonAsciiTargetLocked(ps, ps.edges, 3, s1); // consistent -> returns early (L345!)
		ps.fastEdges = null;
		ps.setTarget(3, s1); // inconsistent cache -> rebuilds fastEdges (DFAState L866!)
		assertNotNull(ps.fastEdges);

		// 3. setContextBit (L427-431) with bits == null vs bits != null, already set, growing word
		long[] bits0 = DFAStateEdgeSupport.setContextBit(null, 0, 1L << 3);
		assertNotNull(bits0);
		assertNull(DFAStateEdgeSupport.setContextBit(bits0, 0, 1L << 3));
		long[] bits2 = DFAStateEdgeSupport.setContextBit(bits0, 2, 1L);
		assertEquals(3, bits2.length);
		assertEquals(1L, bits2[2]);

		// 4. unsealSnapshot (L464) & initStaticAsciiSelfLoop no-op (L564-565) & isAsciiSelfSnapshotConsistent (L118, L128)
		DFAState.AsciiSelfLoopSnapshot sealedEmpty = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 0L);
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY, DFAStateEdgeSupport.unsealSnapshot(sealedEmpty));
		DFAState.AsciiSelfLoopSnapshot sealedCr = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, true, 0L, 0L);
		assertFalse(DFAStateEdgeSupport.unsealSnapshot(sealedCr).sealed);
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedCr, '\r', ATNSimulator.ERROR));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedCr, '\r', s1));
		// Sealed with staticLo bit set on 'a' (hi) vs unset -> L128
		DFAState.AsciiSelfLoopSnapshot sealedA = new DFAState.AsciiSelfLoopSnapshot(0L, 1L << ('a' - 64), true, false, false, 0L, 1L << ('a' - 64));
		assertTrue(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedA, 'a', s1));
		assertFalse(DFAStateEdgeSupport.isAsciiSelfSnapshotConsistent(s1, sealedA, 'b', s1));

		// initStaticAsciiSelfLoop returning cur when unchanged (L564-565)
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY,
			DFAStateEdgeSupport.initStaticAsciiSelfLoop(s1, DFAState.AsciiSelfLoopSnapshot.EMPTY, 0L, 0L, false));
		// computeUpdatedAsciiSelfSnapshot returning EMPTY (L171) when clearing last bit
		DFAState.AsciiSelfLoopSnapshot onlyCr = new DFAState.AsciiSelfLoopSnapshot(0L, 0L, false, false, true, 0L, 0L);
		assertSame(DFAState.AsciiSelfLoopSnapshot.EMPTY,
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(s1, onlyCr, '\r', ATNSimulator.ERROR));

		// 5. isAllTerminalRuleStop (L283, L288), collectAltSet (L574), formatState (L588), ACCEPT_TERMINAL demotion (DFAState L903-904)
		assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(null));
		assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(new ATNConfigSet()));
		assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(new ATNConfigSet().clone(true)));
		RuleStopState stopWithTrans = new RuleStopState();
		stopWithTrans.addTransition(new EpsilonTransition(lexAtn.states.get(1)));
		ATNConfigSet stopTransSet = new ATNConfigSet();
		stopTransSet.add(ATNConfig.create(stopWithTrans, 1, PredictionContext.EMPTY_LOCAL));
		assertFalse(DFAStateEdgeSupport.isAllTerminalRuleStop(stopTransSet.clone(true)));

		assertNull(DFAStateEdgeSupport.collectAltSet(null));
		assertNull(DFAStateEdgeSupport.collectAltSet(new ATNConfigSet()));

		DFAState nonAcc = new DFAState(parseDfa, new ATNConfigSet());
		assertFalse(DFAStateEdgeSupport.formatState(nonAcc).contains("=>"));

		// ACCEPT_TERMINAL state demoted via setLexerAsciiTarget & setTarget (DFAState L894, L899, L903-904)
		ATNConfigSet termCfg = new ATNConfigSet();
		termCfg.add(ATNConfig.create(lexAtn.ruleToStopState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState termState = new DFAState(lexDfa, termCfg.clone(true));
		termState.setAcceptState(new AcceptStateInfo(1));
		assertEquals(DFAState.ACCEPT_TERMINAL, termState.getAcceptKind());
		assertTrue(termState.setLexerAsciiTarget('a', s1)); // demotes terminalDemoted = true (L904!)
		assertTrue(termState.setLexerAsciiTarget(200, s1)); // non-ASCII fallback via setTarget (L894!)
		// Parser state calling setLexerAsciiTarget falls back to setTarget (L894!)
		assertTrue(ps.setLexerAsciiTarget(3, s1));

		// getLexerTargetNonAscii with directValues OOB (DFAState L836-839)
		DFAState lexDirect = new DFAState(lexDfa, new ATNConfigSet());
		DFAState[] bigDirect = new DFAState[256];
		bigDirect[200] = s1;
		lexDirect.directValues = bigDirect;
		assertNull(lexDirect.getLexerTarget(-1));
		assertNull(lexDirect.getLexerTarget(500));
		assertSame(s1, lexDirect.getLexerTarget(200));

		// isContextSymbol with word >= bits.length (DFAState L437)
		DFAState ctxState = new DFAState(parseDfa, new ATNConfigSet());
		ctxState.setContextSensitive(parseAtn);
		ctxState.setContextSymbol(0);
		assertFalse(ctxState.isContextSymbol(1000));

		// setAcceptState with null configs (DFAStateEdgeSupport L506) and non-empty edges (L527)
		DFAState nullCfgAcc = new DFAState(lexDfa, (ATNConfigSet) null);
		nullCfgAcc.setAcceptState(new AcceptStateInfo(1));
		assertEquals(ATN.INVALID_ALT_NUMBER, nullCfgAcc.unconflictedPrediction);
		DFAState nonEmptyEdgesAcc = new DFAState(lexDfa, termCfg.clone(true));
		nonEmptyEdgesAcc.edges = new SingletonEdgeMap<DFAState>(0, Character.MAX_CODE_POINT, 200, s1);
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(nonEmptyEdgesAcc));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testHashArraySingletonAndSparseEdgeMaps() throws Exception {
		ATN pAtn = buildParserAtn(64);
		DFA pDfa = pAtn.decisionToDFA[0];
		DFAState d0 = new DFAState(pDfa, new ATNConfigSet());
		DFAState d1 = new DFAState(pDfa, new ATNConfigSet());
		DFAState d2 = new DFAState(pDfa, new ATNConfigSet());

		HashEdgeMap<DFAState> direct = HashEdgeMap.ofDirectSingle(0, 200, 2, d0, 16);
		assertSame(d0, direct.slotValue(2));
		AbstractEdgeMap<DFAState> grown32 = direct.put(20, d1);
		assertTrue(grown32 instanceof HashEdgeMap);
		assertSame(d1, grown32.get(20));

		HashEdgeMap<DFAState> negDirect = HashEdgeMap.ofDirectSingle(-1, 5000, 1, d0, 8);
		AbstractEdgeMap<DFAState> demoted = negDirect.put(-1, d1);
		assertSame(d1, demoted.get(-1));
		assertSame(d0, demoted.get(1));

		HashEdgeMap<DFAState> fullDirect = HashEdgeMap.ofDirectSingle(0, 100000, 0, d0, 8);
		for (int i = 1; i < 8; i++) {
			fullDirect = (HashEdgeMap<DFAState>) fullDirect.put(i, d1);
		}
		AbstractEdgeMap<DFAState> resizedFromDirect = fullDirect.put(100, d2);
		assertSame(d2, resizedFromDirect.get(100));

		Method tryBuildCopyM = HashEdgeMap.class.getDeclaredMethod(
			"tryBuildCopy", HashEdgeMap.class, int.class, boolean.class, boolean.class, int.class,
			boolean.class, int.class, Object.class);
		tryBuildCopyM.setAccessible(true);
		Object replaced = tryBuildCopyM.invoke(null, direct, 16, false, false, 0, true, 2, d2);
		assertNotNull(replaced);
		assertSame(d2, ((HashEdgeMap<?>) replaced).get(2));

		assertNull(tryBuildCopyM.invoke(null, fullDirect, 4, false, false, 0, false, 0, null));

		Method shouldPromoteM = HashEdgeMap.class.getDeclaredMethod("shouldPromoteToArray", long.class, long.class, int.class);
		shouldPromoteM.setAccessible(true);
		assertTrue((Boolean) shouldPromoteM.invoke(null, 1000L, 1L << 31, 1));
		assertFalse((Boolean) shouldPromoteM.invoke(null, (long) Integer.MAX_VALUE + 10L, 1L << 31, 1));
		assertTrue((Boolean) shouldPromoteM.invoke(null, 2000L, 1024L, 1));
		assertFalse((Boolean) shouldPromoteM.invoke(null, 2000L, 512L, 1));
		assertTrue((Boolean) shouldPromoteM.invoke(null, 100000L, 100000L, 1));
		assertTrue((Boolean) shouldPromoteM.invoke(null, 100000L, 16L, 30000));
		assertFalse((Boolean) shouldPromoteM.invoke(null, 100000L, 16L, 1));

		Method resizeAndPutM = HashEdgeMap.class.getDeclaredMethod("resizeAndPut", int.class, boolean.class, int.class, Object.class);
		resizeAndPutM.setAccessible(true);
		HashEdgeMap<String> hugeRange = new HashEdgeMap<String>(Integer.MIN_VALUE, Integer.MAX_VALUE, 8, false);
		try {
			resizeAndPutM.invoke(hugeRange, 1 << 30, false, 0, "x");
			fail("Expected OutOfMemoryError");
		}
		catch (InvocationTargetException e) {
			assertTrue(e.getCause() instanceof OutOfMemoryError);
		}

		try {
			new ArrayEdgeMap<String>(Integer.MIN_VALUE, Integer.MAX_VALUE);
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}
		try {
			ArrayEdgeMap.fromHash(hugeRange, 0, "x");
			fail("Expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
		}
		ArrayEdgeMap<DFAState> fromNullExtra = ArrayEdgeMap.fromHash(direct, 5, null);
		assertSame(d0, fromNullExtra.get(2));
		ArrayEdgeMap<DFAState> fromOobExtra = ArrayEdgeMap.fromHash(direct, 999, d1);
		assertEquals(1, fromOobExtra.size());

		ArrayEdgeMap<String> aem = new ArrayEdgeMap<String>(0, 10);
		aem.put(3, "a");
		aem.put(3, "b");
		Method putLockedM = ArrayEdgeMap.class.getDeclaredMethod("putLocked", int.class, Object.class);
		putLockedM.setAccessible(true);
		assertSame(aem, putLockedM.invoke(aem, 3, "b"));

		HashEdgeMap<String> widerHash = new HashEdgeMap<String>(-5, 20, 8, false);
		widerHash.put(-2, "low");
		widerHash.put(3, "overwrite");
		widerHash.put(4, "new4");
		widerHash.put(15, "high");
		aem.putAll(widerHash);
		assertEquals("overwrite", aem.get(3));
		assertEquals("new4", aem.get(4));

		// putAll(SparseEdgeMap) & SparseEdgeMap copy ctor with maxSparseSize < values.size() (L47-48 throws IAE!)
		SparseEdgeMap<String> sparse = new SparseEdgeMap<String>(0, 10, 4);
		sparse.put(1, "s1");
		sparse.put(2, "s2");
		java.lang.reflect.Constructor<?> spCtor =
			SparseEdgeMap.class.getDeclaredConstructor(SparseEdgeMap.class, int.class);
		spCtor.setAccessible(true);
		try {
			spCtor.newInstance(sparse, 1);
			fail("Expected IllegalArgumentException");
		}
		catch (InvocationTargetException e) {
			assertTrue(e.getCause() instanceof IllegalArgumentException);
		}
		aem.putAll(sparse);
		assertEquals("s1", aem.get(1));

		EdgeMap<String> customMap = new EdgeMap<String>() {
			@Override public int size() { return 1; }
			@Override public boolean isEmpty() { return false; }
			@Override public boolean containsKey(int key) { return false; }
			@Override public String get(int key) { return null; }
			@Override public EdgeMap<String> put(int key, String value) { return this; }
			@Override public EdgeMap<String> remove(int key) { return this; }
			@Override public EdgeMap<String> putAll(EdgeMap<? extends String> m) { return this; }
			@Override public EdgeMap<String> clear() { return this; }
			@Override public Map<Integer, String> toMap() { return Collections.singletonMap(1, "x"); }
			@Override public Set<Map.Entry<Integer, String>> entrySet() { return toMap().entrySet(); }
		};
		try {
			aem.putAll(customMap);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
		}

		SingletonEdgeMap<String> emptySingle = new SingletonEdgeMap<String>(0, 10, 5, null);
		assertTrue(emptySingle.isEmpty());
		assertFalse(emptySingle.containsKey(5));
		assertSame(emptySingle, emptySingle.remove(5));
		assertTrue(emptySingle.toMap().isEmpty());
		assertEquals("v", emptySingle.put(6, "v").get(6));
		SingletonEdgeMap<String> oobSingle = new SingletonEdgeMap<String>(0, 10, 99, "v");
		assertTrue(oobSingle.isEmpty());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testDfaStatsCollectorSerializerAndDfaEdgePaths() throws Exception {
		ATN lexAtn = buildLexerAtn();
		ATN parseAtn = buildParserAtn(32);
		DFA lexDfa = lexAtn.modeToDFA[0];
		DFA parseDfa0 = parseAtn.decisionToDFA[0];
		DFA parseDfa1 = parseAtn.decisionToDFA[1];

		ATNConfigSet cfgA = new ATNConfigSet();
		cfgA.add(ATNConfig.create(parseAtn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState sA = new DFAState(parseDfa0, cfgA);
		DFAState sSing = new DFAState(parseDfa0, new ATNConfigSet());
		sSing.edges = new SingletonEdgeMap<DFAState>(-1, 32, 1, sA);
		sSing.fastEdges = new DFAState[4];
		parseDfa0.addState(sA);
		parseDfa0.addState(sSing);

		DFAState sNullCfg = new DFAState(parseDfa0, (ATNConfigSet) null);
		parseDfa1.addState(new DFAState(parseDfa1, cfgA));
		parseDfa1.addState(new DFAState(parseDfa1, new ATNConfigSet()));

		HashEdgeMap<DFAState> directHm = HashEdgeMap.ofDirectSingle(0, 32, 2, sNullCfg, 16);
		Method isAliasedM = DfaStatsCollector.class.getDeclaredMethod("isAliasedFastTable", AbstractEdgeMap.class, DFAState[].class);
		isAliasedM.setAccessible(true);
		assertTrue((Boolean) isAliasedM.invoke(null, directHm, directHm.directTable()));
		assertFalse((Boolean) isAliasedM.invoke(null, directHm, new DFAState[1]));
		assertFalse((Boolean) isAliasedM.invoke(null, sSing.edges, sSing.fastEdges));

		Method edgeBytesM = DfaStatsCollector.class.getDeclaredMethod("estimateEdgeMapBytes", AbstractEdgeMap.class);
		edgeBytesM.setAccessible(true);
		assertEquals(0L, ((Long) edgeBytesM.invoke(null, new Object[] { null })).longValue());
		SparseEdgeMap<DFAState> spEdge = new SparseEdgeMap<DFAState>(0, 10, 4);
		spEdge.put(1, sA);
		assertTrue(((Long) edgeBytesM.invoke(null, spEdge)).longValue() > 0L);

		DfaStats stats = DfaStatsCollector.collect(new DFA[] { parseDfa0, parseDfa1 }, false, new String[0], 0, 0L, 0L);
		assertEquals(2, stats.getDecisions().size());
		assertEquals(0, stats.getDecisions().get(0).getDecision());
		assertEquals(1, stats.getDecisions().get(1).getDecision());

		// 2. DFA edge paths: scanFlatBytePage/scanFlatStringPage invalid pos/limit/ds0/tbl (L347, L374, L379-380),
		//    ensureFlatLexerReady, invalidateFlatLexerIfSame & recordFlatMiss with flatState == null (L471, L478, L482)
		LexerATNSimulator lexSim = new LexerATNSimulator(lexAtn);
		long[] out = new long[8];
		byte[] bytes = "abc".getBytes();
		int params = FlatLexerTable.packPageParams(0, 8, 3, 0);
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((lexDfa.scanFlatBytePage(bytes, (3L << 32) | (-1 & 0xFFFFFFFFL), out, lexSim, params) >>> 16) & 0xFL));
		assertEquals(FlatLexerTable.STOP_SLOW,
			(int) ((lexDfa.scanFlatBytePage(bytes, (10L << 32) | 0L, out, lexSim, params) >>> 16) & 0xFL));
		assertEquals(-1L, lexDfa.scanFlatBytePage(bytes, (3L << 32) | 0L, out, lexSim, params)); // ds0 == null -> L380!
		assertFalse(lexDfa.ensureFlatLexerReady(1));
		lexDfa.s0.set(new DFAState(lexDfa, new ATNConfigSet()));
		assertEquals(-1L, lexDfa.scanFlatBytePage(bytes, (3L << 32) | 0L, out, lexSim, params)); // tbl == null -> L380!
		assertEquals(-1L, lexDfa.scanFlatStringPage("abc", out, 0, lexSim, params)); // ds0 != null, tbl == null!

		FlatLexerTable dummyTbl = FlatLexerTable.newBuildingMarker(0);
		parseDfa0.recordFlatMiss(dummyTbl);
		parseDfa0.invalidateFlatLexerIfSame(dummyTbl);
		assertFalse(parseDfa0.ensureFlatLexerReady(1));

		assertTrue(parseDfa0.isEmpty());
		parseDfa0.s0full.set(sNullCfg);
		assertFalse(parseDfa0.isEmpty());

		ATN precAtn = buildParserAtn(10);
		precAtn.decisionToState.get(0).ruleIndex = 0;
		DFA precDfa = new DFA(precAtn.decisionToState.get(0), 0);
		assertTrue(precDfa.isEmpty());

		// 3. DFASerializer edge branches (L81, L93, L96, L127, L131)
		DFA serDfa = new DFA(parseAtn.decisionToState.get(0), 0);
		DFAState serS0 = new DFAState(serDfa, new ATNConfigSet());
		serS0.stateNumber = 0;
		serS0.setContextSensitive(parseAtn);
		serS0.setContextSymbol(1);
		serS0.setTarget(1, ATNSimulator.ERROR); // ERROR edge that IS a contextSymbol (L81, L93, L96!)
		serDfa.addState(serS0);
		serDfa.s0.set(serS0);
		DFASerializer serNoRules = new DFASerializer(serDfa, VocabularyImpl.EMPTY_VOCABULARY, null, parseAtn);
		String dumped = serNoRules.toString();
		assertFalse(dumped.isEmpty());
		assertNotNull(serNoRules.getContextLabel(-1));
		assertNotNull(serNoRules.getContextLabel(9999)); // out of range state (L127!)
		assertNotNull(serNoRules.getContextLabel(0)); // ruleNames == null (L131!)
		DFASerializer serShortRules = new DFASerializer(serDfa, VocabularyImpl.EMPTY_VOCABULARY, new String[0], parseAtn);
		assertNotNull(serShortRules.getContextLabel(0)); // ruleIndex >= ruleNames.length (L131!)
		DFASerializer serNullAtn = new DFASerializer(serDfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "r0" }, null);
		assertNotNull(serNullAtn.getContextLabel(0)); // atn == null (L127!)
	}
}
