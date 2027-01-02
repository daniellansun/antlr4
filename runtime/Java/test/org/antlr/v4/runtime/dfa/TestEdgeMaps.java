/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.newInstance;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.assertThrows;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.createParserDfa;
import static org.antlr.v4.runtime.dfa.DfaTestHelpers.newParserState;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Cohesive unit tests for {@link AbstractEdgeMap}, {@link EmptyEdgeMap},
 * {@link SingletonEdgeMap}, {@link ArrayEdgeMap}, {@link SparseEdgeMap},
 * and {@link HashEdgeMap} (including capacity normalization, direct-index
 * promotion/demotion, owner-lock puts, and {@code dfaBacked} invariants).
 */
public class TestEdgeMaps {

	@Test
	@SuppressWarnings("deprecation")
	public void testEmptySingletonArrayAndSparseEdgeMaps() {
		// EmptyEdgeMap
		EmptyEdgeMap<String> empty = new EmptyEdgeMap<String>(1, 5);
		assertEquals(0, empty.size());
		assertTrue(empty.isEmpty() && empty.toMap().isEmpty() && empty.entrySet().isEmpty());
		assertFalse(empty.containsKey(1));
		assertNull(empty.get(3));
		assertSame(empty, empty.clear());
		assertSame(empty, empty.remove(3));
		assertSame(empty, empty.put(0, "a"));
		assertSame(empty, empty.put(6, "a"));
		assertSame(empty, empty.put(3, null));
		AbstractEdgeMap<String> fromEmpty = empty.put(3, "three");
		assertTrue(fromEmpty instanceof SingletonEdgeMap);
		assertEquals("three", fromEmpty.get(3));

		// SingletonEdgeMap
		SingletonEdgeMap<String> single = new SingletonEdgeMap<String>(0, 10, 4, "four");
		assertEquals(4, single.getKey());
		assertEquals("four", single.getValue());
		assertEquals(1, single.size());
		assertTrue(single.containsKey(4) && !single.containsKey(5));
		assertSame(single, single.put(4, "four"));
		assertEquals("FOUR", single.put(4, "FOUR").get(4));
		assertTrue(single.put(4, null).isEmpty());
		assertSame(single, single.put(-1, "x"));
		assertSame(single, single.put(11, "x"));
		assertSame(single, single.put(5, null));
		assertEquals(2, single.put(7, "seven").size());
		assertTrue(single.remove(4) instanceof EmptyEdgeMap);
		assertSame(single, single.remove(5));
		assertTrue(single.clear() instanceof EmptyEdgeMap);

		SingletonEdgeMap<String> oobHi = new SingletonEdgeMap<String>(0, 5, 99, "x");
		SingletonEdgeMap<String> oobLo = new SingletonEdgeMap<String>(5, 10, 1, "x");
		assertEquals(0, oobHi.size());
		assertTrue(oobHi.isEmpty() && oobLo.isEmpty());
		assertSame(oobHi, oobHi.clear());
		SingletonEdgeMap<String> nullSingle = new SingletonEdgeMap<String>(0, 10, 5, null);
		assertEquals(0, nullSingle.size());
		assertFalse(nullSingle.containsKey(5));
		assertSame(nullSingle, nullSingle.remove(5));
		assertTrue(nullSingle.toMap().isEmpty());
		assertEquals("v", nullSingle.put(6, "v").get(6));

		Set<Map.Entry<Integer, String>> sEntries = single.entrySet();
		assertEquals(1, sEntries.size());
		assertTrue(sEntries.contains(single.toMap().entrySet().iterator().next()));
		Iterator<Map.Entry<Integer, String>> sIt = sEntries.iterator();
		assertTrue(sIt.hasNext());
		Map.Entry<Integer, String> se = sIt.next();
		assertEquals(Integer.valueOf(4), se.getKey());
		assertThrows(UnsupportedOperationException.class, () -> se.setValue("x"));
		assertThrows(UnsupportedOperationException.class, () -> sIt.remove());
		assertFalse(sIt.hasNext());
		assertThrows(NoSuchElementException.class, () -> sIt.next());

		DFAState target = newParserState(4);
		SingletonEdgeMap<DFAState> dfaSingle = new SingletonEdgeMap<DFAState>(0, 10, 5, target, true);
		assertSame(target, dfaSingle.getDfa(5));
		assertNull(dfaSingle.getDfa(6));
		assertTrue(new SingletonEdgeMap<DFAState>(0, 4, 1, null, true).dfaBacked);
		assertThrows(ClassCastException.class, () -> new SingletonEdgeMap<Object>(0, 4, 1, "bad", true));

		AbstractEdgeMap<String> combined = new EmptyEdgeMap<String>(0, 20)
			.putAll(new SingletonEdgeMap<String>(0, 20, 1, "one"))
			.putAll(new SingletonEdgeMap<String>(0, 20, 2, "two"));
		assertEquals("one", combined.get(1));
		assertEquals("two", combined.get(2));

		// ArrayEdgeMap: basics, containsKey, toMap, putLocked, putUnderOwnerLock, putAll, entrySet, fromHash
		assertThrows(IllegalArgumentException.class, () -> new ArrayEdgeMap<String>(Integer.MIN_VALUE, Integer.MAX_VALUE));
		assertThrows(IllegalArgumentException.class, () -> new ArrayEdgeMap<String>(-10, Integer.MAX_VALUE));
		ArrayEdgeMap<String> arr = new ArrayEdgeMap<String>(0, 20);
		assertTrue(arr.isEmpty() && arr.toMap().isEmpty() && !arr.containsKey(2));
		assertSame(arr, arr.put(2, "two"));
		assertTrue(arr.containsKey(2));
		arr.put(2, "TWO");
		arr.put(0, "zero");
		arr.put(-1, "neg");
		arr.put(25, "big");
		assertEquals(2, arr.toMap().size());
		assertSame(arr, invoke(arr, "putLocked", new Class<?>[] { int.class, Object.class }, 2, "TWO"));
		arr.put(2, null);
		arr.put(9, null);
		assertEquals(1, arr.size());
		assertSame(arr, arr.remove(0));
		assertTrue(arr.clear().isEmpty());

		assertSame(arr, arr.putUnderOwnerLock(-1, "x"));
		assertSame(arr, arr.putUnderOwnerLock(21, "x"));
		assertSame(arr, arr.putUnderOwnerLock(2, null));
		arr = arr.putUnderOwnerLock(2, "v2").putUnderOwnerLock(2, "v2b").putUnderOwnerLock(2, null);
		assertNull(arr.get(2));

		assertSame(arr, arr.putAll(new EmptyEdgeMap<String>(0, 20)));
		arr.putAll(new SingletonEdgeMap<String>(0, 20, 2, "two"));
		HashEdgeMap<String> widerHash = new HashEdgeMap<String>(-5, 30, 8, false);
		widerHash.put(-2, "low");
		widerHash.put(2, "TWO");
		widerHash.put(5, "five");
		widerHash.put(25, "high");
		arr.putAll(widerHash);
		ArrayEdgeMap<String> overlap = new ArrayEdgeMap<String>(3, 10);
		overlap.put(3, "three");
		overlap.put(5, "FIVE");
		arr.putAll(overlap);
		assertEquals("FIVE", arr.get(5));
		ArrayEdgeMap<String> disjoint = new ArrayEdgeMap<String>(25, 30);
		disjoint.put(26, "x");
		arr.putAll(disjoint);

		SparseEdgeMap<String> sp = new SparseEdgeMap<String>(0, 20, 4);
		sp.put(1, "s1");
		sp.put(2, "s2");
		arr.putAll(sp);
		assertEquals("s1", arr.get(1));
		assertThrows(IllegalArgumentException.class,
			() -> newInstance(SparseEdgeMap.class, new Class<?>[] { SparseEdgeMap.class, int.class }, sp, 1));
		final ArrayEdgeMap<String> arrRef = arr;
		assertThrows(UnsupportedOperationException.class, () -> arrRef.putAll(new CustomUnsupportedEdgeMap()));

		ArrayEdgeMap<String> aEntries = new ArrayEdgeMap<String>(0, 5);
		aEntries.put(0, "zero");
		aEntries.put(3, "three");
		Set<Map.Entry<Integer, String>> es = aEntries.entrySet();
		assertEquals(2, es.size());
		assertTrue(es.contains(new AbstractMap.SimpleEntry<Integer, String>(0, "zero")));
		assertFalse(es.contains("not-entry"));
		assertFalse(es.contains(new AbstractMap.SimpleEntry<String, String>("0", "zero")));
		Iterator<Map.Entry<Integer, String>> aIt = es.iterator();
		assertTrue(aIt.hasNext());
		Map.Entry<Integer, String> ae = aIt.next();
		assertThrows(UnsupportedOperationException.class, () -> ae.setValue("x"));
		assertTrue(aIt.hasNext());
		aIt.next();
		assertFalse(aIt.hasNext());
		assertThrows(NoSuchElementException.class, () -> aIt.next());
		assertThrows(UnsupportedOperationException.class, () -> aIt.remove());

		assertThrows(IllegalArgumentException.class,
			() -> ArrayEdgeMap.fromHash(new HashEdgeMap<String>(-10, Integer.MAX_VALUE), 0, "x"));
		HashEdgeMap<String> srcHm = (HashEdgeMap<String>) new HashEdgeMap<String>(2, 6).put(3, "a");
		ArrayEdgeMap<String> prom = ArrayEdgeMap.fromHash(srcHm, 3, "a2");
		assertEquals("a2", prom.get(3));
		assertNotNull(prom.tableSnapshot());
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 99, "oob").size());
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 0, "lo").size());
		assertEquals(1, ArrayEdgeMap.fromHash(srcHm, 4, null).size());
		ArrayEdgeMap<DFAState> nonDfaArr = ArrayEdgeMap.fromHash(new HashEdgeMap<DFAState>(0, 10), 0, null);
		assertThrows(IllegalStateException.class, () -> nonDfaArr.dfaTable());
		assertTrue(new ArrayEdgeMap<DFAState>(0, 4, true).dfaTable() != null);
		assertEquals("ok", new ArrayEdgeMap<Object>(0, 4, false).put(1, "ok").get(1));

		// SparseEdgeMap
		SparseEdgeMap<String> sparse = new SparseEdgeMap<String>(0, 100);
		assertEquals(5, sparse.getMaxSparseSize());
		assertFalse(sparse.containsKey(10));
		assertSame(sparse, sparse.clear());
		assertTrue(sparse.toMap().isEmpty() && sparse.entrySet().equals(sparse.toMap().entrySet()));
		assertSame(sparse, sparse.put(-1, "n"));
		assertSame(sparse, sparse.put(101, "n"));
		sparse.put(10, "ten");
		assertTrue(sparse.containsKey(10));
		sparse.put(10, "TEN");
		SparseEdgeMap<String> spMid = (SparseEdgeMap<String>) sparse.put(5, "five");
		assertEquals(2, spMid.toMap().size());
		assertTrue(spMid.getKeys().length >= spMid.size());
		assertEquals(spMid.size(), spMid.getValues().size());
		assertSame(spMid, spMid.remove(99));
		assertNull(spMid.remove(5).get(5));
		assertNull(spMid.put(5, null).get(5));
		assertTrue(spMid.clear() instanceof EmptyEdgeMap);
		SparseEdgeMap<String> smallSp = new SparseEdgeMap<String>(0, 9, 2);
		smallSp.put(0, "a");
		smallSp.put(1, "b");
		assertEquals(3, smallSp.put(2, "c").size());
	}

	@Test
	@SuppressWarnings({"rawtypes", "unchecked"})
	public void testHashEdgeMapCompleteLifecycleCapacityAndPromotion() {
		int[][] capCases = { { -1, 1 }, { 0, 1 }, { 1, 1 }, { 2, 2 }, { 3, 4 }, { 4, 4 }, { 5, 8 }, { 16, 16 } };
		for (int[] c : capCases) {
			assertEquals(c[1], new HashEdgeMap<String>(0, 100, c[0]).tableLength());
		}
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo(1 << 30));
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo((1 << 30) + 1));
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo(Integer.MAX_VALUE));

		HashEdgeMap<String> emptyH = new HashEdgeMap<String>(0, 50);
		assertTrue(emptyH.isEmpty() && emptyH.toMap().isEmpty() && !emptyH.containsKey(1));
		assertNull(emptyH.directTable());
		assertTrue(emptyH.clear() == emptyH && emptyH.put(-1, "n") == emptyH && emptyH.put(51, "n") == emptyH);
		AbstractEdgeMap<String> m = emptyH.put(1, "a").put(1, "A").put(2, "b");
		assertTrue(m.containsKey(1) && !m.containsKey(9));
		assertEquals(2, m.entrySet().size());
		assertTrue(m.clear() instanceof EmptyEdgeMap);
		m = m.remove(1);
		assertNull(m.get(1));
		assertSame(m, m.remove(99));
		assertTrue(m.put(2, null).isEmpty());

		assertEquals("b", HashEdgeMap.ofTwo(-1, 64, 1, "a", 2, "b").get(2));
		assertEquals("b", HashEdgeMap.ofTwo(-1, 64, 1, "a", 9, "b").get(9));
		assertTrue(HashEdgeMap.ofTwo(0, 10, 1, null, 2, null, true).dfaBacked);
		assertThrows(ClassCastException.class, () -> HashEdgeMap.ofTwo(0, 10, 1, "bad", 2, null, true));
		assertThrows(ClassCastException.class, () -> HashEdgeMap.ofTwo(0, 10, 1, null, 2, "bad", true));

		// Direct-index lexer promotion, same-ref overwrite, OOB get, demotion, hashed same-ref overwrite, remove
		AbstractEdgeMap<String> lex = new HashEdgeMap<String>(0, 100000);
		for (int i = 0; i <= 40; i++) {
			lex = lex.put(i, "v" + i);
		}
		HashEdgeMap<String> dir = (HashEdgeMap<String>) lex;
		assertTrue(dir.isDirectIndex());
		assertEquals(dir.tableLength(), dir.directTable().length);
		assertEquals("v0", dir.getDirect(0));
		assertTrue(dir.getDirect(-1) == null && dir.getDirect(dir.tableLength()) == null
			&& dir.get(-1) == null && dir.get(999999) == null);
		String repVal = "replaced";
		assertSame(dir, dir.put(3, repVal));
		assertSame(dir, dir.put(3, repVal));
		assertThrows(IllegalStateException.class, () -> dir.directDfaTable());

		String wideVal = "wide";
		AbstractEdgeMap<String> demoted = dir.put(dir.tableLength(), wideVal);
		assertFalse(((HashEdgeMap<String>) demoted).isDirectIndex());
		assertSame(demoted, demoted.put(dir.tableLength(), wideVal));
		assertTrue(dir.remove(3).isDirectIndex());
		assertTrue(dir.clear() instanceof EmptyEdgeMap);
		assertFalse(((HashEdgeMap<String>) new HashEdgeMap<String>(0, 100000).put(8, "8").put(1, "1")).remove(1).isDirectIndex());

		AbstractEdgeMap<String> parserH = new HashEdgeMap<String>(-1, 100000).put(-1, "eof");
		for (int i = 0; i <= 30; i++) {
			parserH = parserH.put(i, "t" + i);
		}
		assertFalse(((HashEdgeMap<String>) parserH).isDirectIndex());
		AbstractEdgeMap<String> wide = new HashEdgeMap<String>(0, 100000, 8);
		for (int i = 0; i < 6; i++) {
			wide = wide.put(i * 8, "k" + i);
		}
		assertEquals("k5", wide.get(40));

		// putUnderOwnerLock
		assertTrue(new HashEdgeMap<String>(0, 127)
			.putUnderOwnerLock(1, "a").putUnderOwnerLock(17, "b").putUnderOwnerLock(33, "c") instanceof ArrayEdgeMap);
		AbstractEdgeMap<String> large = new HashEdgeMap<String>(0, 10000)
			.putUnderOwnerLock(1, "a").putUnderOwnerLock(17, "b").putUnderOwnerLock(33, "c");
		assertEquals(3, large.toMap().size());
		large = large.putUnderOwnerLock(17, null);
		assertNull(large.get(17));
		assertSame(large, large.putUnderOwnerLock(99, null));
		assertSame(large, large.putUnderOwnerLock(-5, "bad"));
		assertSame(large, large.putUnderOwnerLock(20000, "bad"));
		assertEquals(3, new HashEdgeMap<String>(0, 127)
			.putUnderOwnerLock(1, "s1").putUnderOwnerLock(2, "s2").putUnderOwnerLock(3, "s3").toMap().size());
		assertEquals("d20", new HashEdgeMap<String>(0, 127).putUnderOwnerLock(1, "d1").putUnderOwnerLock(20, "d20").get(20));
		assertNull(new HashEdgeMap<String>(-1, 200).putUnderOwnerLock(1, "p1").putUnderOwnerLock(-1, "eof").remove(1).get(1));
		AbstractEdgeMap<String> promo = new HashEdgeMap<String>(0, 127);
		for (int i = 0; i < 6; i++) {
			promo = promo.putUnderOwnerLock(i * 16 + 3, "v" + i);
		}
		assertTrue(promo instanceof ArrayEdgeMap);

		// dfaBacked full chain, strict guards, ofDirectSingle, compact/tiny/neg/wide dfaBacked puts
		DFA dfa = createParserDfa(64);
		DFAState d0 = new DFAState(dfa, new ATNConfigSet());
		DFAState d1 = new DFAState(dfa, new ATNConfigSet());
		DFAState d2 = new DFAState(dfa, new ATNConfigSet());
		AbstractEdgeMap<DFAState> dfaMap = EmptyEdgeMap.<DFAState>forDfa(0, 100).put(0, d0);
		final AbstractEdgeMap rawSingle = dfaMap;
		assertThrows(ClassCastException.class, () -> rawSingle.put(1, "bad"));
		assertThrows(ClassCastException.class, () -> rawSingle.put(0, "bad"));
		dfaMap = dfaMap.put(8, d1);
		final HashEdgeMap<DFAState> dfaHash = (HashEdgeMap<DFAState>) dfaMap;
		assertNotNull(dfaHash.directDfaTable());
		assertThrows(ArrayStoreException.class, () -> ((HashEdgeMap) dfaHash).put(2, "bad"));
		for (int k = 1; k <= 6; k++) {
			dfaMap = dfaMap.put(k, d0);
		}
		final ArrayEdgeMap<DFAState> dfaArr = (ArrayEdgeMap<DFAState>) dfaMap.put(16, d0);
		assertNotNull(dfaArr.dfaTable());
		dfaArr.put(1, null);
		assertThrows(ArrayStoreException.class, () -> ((ArrayEdgeMap) dfaArr).put(4, "bad"));
		assertTrue(dfaArr.clear().dfaBacked);
		assertThrows(IllegalStateException.class, () -> new HashEdgeMap<DFAState>(-1, 100, 8, true).directDfaTable());

		assertTrue(EmptyEdgeMap.<DFAState>forDfa(0, 64).put(0, d0).put(1, d1).put(2, d2).put(20, d0) instanceof HashEdgeMap);
		HashEdgeMap<DFAState> od = HashEdgeMap.ofDirectSingle(0, 200, 2, d0, 16);
		assertSame(d0, od.slotValue(2));
		assertSame(d1, od.put(20, d1).get(20));
		assertSame(d1, HashEdgeMap.ofDirectSingle(-1, 5000, 1, d0, 8).put(-1, d1).get(-1));
		HashEdgeMap<DFAState> fullDir = HashEdgeMap.ofDirectSingle(0, 100000, 0, d0, 8);
		for (int i = 1; i < 8; i++) {
			fullDir = (HashEdgeMap<DFAState>) fullDir.put(i, d1);
		}
		assertSame(d2, fullDir.put(100, d2).get(100));

		assertSame(d0, new HashEdgeMap<DFAState>(0, 60, 4, true).put(1, d0).put(2, d0).put(3, d0).put(10, d0).get(10));
		assertSame(d0, new HashEdgeMap<DFAState>(0, 20, 4, true).put(1, d0).put(2, d0).put(3, d0).put(4, d0).put(5, d0).get(5));
		assertSame(d0, new HashEdgeMap<DFAState>(-5, 40, 2, true).put(-2, d0).put(0, d0).put(-1, d0).put(35, d0).get(35));
		assertSame(d0, new HashEdgeMap<DFAState>(0, 200000, 4, true).put(1, d0).put(2, d0).put(3, d0).put(4, d0).put(5, d0).get(5));

		// Reflective probes: tryBuildCopy, shouldPromoteToArray, resizeAndPut OOM
		Class<?>[] tbcParams = new Class<?>[] {
			HashEdgeMap.class, int.class, boolean.class, boolean.class, int.class, boolean.class, int.class, Object.class
		};
		assertSame(d2, ((HashEdgeMap<?>) invokeStatic(HashEdgeMap.class, "tryBuildCopy", tbcParams,
			od, 16, false, false, 0, true, 2, d2)).get(2));
		assertNull(invokeStatic(HashEdgeMap.class, "tryBuildCopy", tbcParams,
			fullDir, 4, false, false, 0, false, 0, null));

		Class<?>[] spParams = new Class<?>[] { long.class, long.class, int.class };
		Object[][] spCases = {
			{ 1000L, 1L << 31, 1, Boolean.TRUE }, { (long) Integer.MAX_VALUE + 10L, 1L << 31, 1, Boolean.FALSE },
			{ 2000L, 1024L, 1, Boolean.TRUE }, { 2000L, 512L, 1, Boolean.FALSE },
			{ 100000L, 100000L, 1, Boolean.TRUE }, { 100000L, 16L, 30000, Boolean.TRUE },
			{ 100000L, 16L, 1, Boolean.FALSE }
		};
		for (Object[] tc : spCases) {
			assertEquals(tc[3], invokeStatic(HashEdgeMap.class, "shouldPromoteToArray", spParams, tc[0], tc[1], tc[2]));
		}
		HashEdgeMap<String> huge = new HashEdgeMap<String>(Integer.MIN_VALUE, Integer.MAX_VALUE, 8, false);
		assertThrows(OutOfMemoryError.class, () -> invoke(huge, "resizeAndPut",
			new Class<?>[] { int.class, boolean.class, int.class, Object.class }, 1 << 30, false, 0, "x"));
	}

	@Test(timeout = 30000)
	@SuppressWarnings("deprecation")
	public void dfaStateEdgeSupportAllBranchesAndContendedDoubleCheckLocks() throws Exception {
		DFA dfa = createParserDfa(64);
		DFAState d0 = newParserState(64);
		DFAState d1 = newParserState(64);

		// L134: putNonAsciiEdge SingletonEdgeMap with minIndex==0, dfaBacked, maxIndex < COMPACT_RANGE_PROMOTION_LIMIT, k >= 32
		AbstractEdgeMap<DFAState> empty64 = EmptyEdgeMap.<DFAState>forDfa(0, 64);
		assertTrue(DFAStateEdgeSupport.putNonAsciiEdge(empty64, 40, d0) instanceof SingletonEdgeMap);
		assertTrue(DFAStateEdgeSupport.putNonAsciiEdge(new EmptyEdgeMap<DFAState>(0, 64), 1, d0) instanceof SingletonEdgeMap); // !dfaBacked
		assertTrue(DFAStateEdgeSupport.putNonAsciiEdge(EmptyEdgeMap.<DFAState>forDfa(0, 10), 1, d0) instanceof SingletonEdgeMap); // maxIndex < cap
		assertTrue(DFAStateEdgeSupport.putNonAsciiEdge(EmptyEdgeMap.<DFAState>forDfa(0, 5000), 1, d0) instanceof SingletonEdgeMap); // maxIndex >= limit

		// L211 & L566: computeUpdatedAsciiSelfSnapshot / unsealSnapshot with staticLo != 0L, staticHi != 0L, crSelfLoop
		DFAState.AsciiSelfLoopSnapshot hiStaticOnly =
			new DFAState.AsciiSelfLoopSnapshot(1L << 'a', 0L, true, false, false, 0L, 1L);
		DFAState.AsciiSelfLoopSnapshot clearedLo =
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, hiStaticOnly, 'a', d1);
		assertNotNull(clearedLo);
		assertTrue(clearedLo != DFAState.AsciiSelfLoopSnapshot.EMPTY && clearedLo.staticHi == 1L);
		DFAState.AsciiSelfLoopSnapshot loStaticOnly =
			new DFAState.AsciiSelfLoopSnapshot(1L << 'a', 0L, false, false, false, 1L, 0L);
		assertTrue(DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, loStaticOnly, 'a', d1) != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		DFAState.AsciiSelfLoopSnapshot crStillSet =
			new DFAState.AsciiSelfLoopSnapshot(1L << 'a', 0L, false, false, true, 0L, 0L);
		assertTrue(DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, crStillSet, 'a', d1) != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		DFAState.AsciiSelfLoopSnapshot unsealed = DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 0L, 1L));
		assertTrue(unsealed != DFAState.AsciiSelfLoopSnapshot.EMPTY && !unsealed.sealed);
		assertTrue(DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, false, 1L, 0L)) != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		assertTrue(DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, false, true, 0L, 0L)) != DFAState.AsciiSelfLoopSnapshot.EMPTY);

		// L360: isNonAsciiEdgeCacheConsistent with ArrayEdgeMap having minIndex > 0 & minIndex < -1, HashEdgeMap non-direct
		ArrayEdgeMap<DFAState> posArray = new ArrayEdgeMap<DFAState>(1, 10, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(posArray, null, null, 2, d0));
		ArrayEdgeMap<DFAState> negArray = new ArrayEdgeMap<DFAState>(-2, 10, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(negArray, null, null, 2, d0));
		HashEdgeMap<DFAState> nonDirectHash = new HashEdgeMap<DFAState>(-1, 50, 8, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(nonDirectHash, null, null, 2, d0));

		// L451: updateShiftedFastEdges with symbol == -1 (idx == 0), out-of-range, and prev[idx] == target
		DFAState[] src = new DFAState[4];
		DFAState[] prev = new DFAState[5];
		prev[2] = d0;
		assertSame(prev, invokeStatic(DFAStateEdgeSupport.class, "updateShiftedFastEdges",
			new Class<?>[] { DFAState[].class, DFAState[].class, int.class, DFAState.class }, src, prev, -1, d0));
		assertSame(prev, invokeStatic(DFAStateEdgeSupport.class, "updateShiftedFastEdges",
			new Class<?>[] { DFAState[].class, DFAState[].class, int.class, DFAState.class }, src, prev, 10, d0));
		assertSame(prev, invokeStatic(DFAStateEdgeSupport.class, "updateShiftedFastEdges",
			new Class<?>[] { DFAState[].class, DFAState[].class, int.class, DFAState.class }, src, prev, 1, d0));

		// L659: setContextSymbol duplicate symbol -> setContextBit returns null (no-op)
		d0.setContextSensitive(new ATN(ATNType.PARSER, 4));
		DFAStateEdgeSupport.setContextSymbol(d0, 1);
		long[] bitsAfterFirst = d0.contextSymbolBits;
		DFAStateEdgeSupport.setContextSymbol(d0, 1);
		assertSame(bitsAfterFirst, d0.contextSymbolBits);

		// L688: computeAcceptKind on wide-lexer DFAState with EMPTY_ASCII_EDGES and non-empty edges / terminal configs
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(0x10FFFF);
		TokensStartState ms = lb.mode("M");
		RuleStartState r0 = lb.rule(0);
		RuleStopState stop = r0.stopState;
		ATNTestHelpers.eps(ms, r0);
		ATNTestHelpers.eps(r0, stop);
		ATN lexAtn = lb.build();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet stopCfgs = new ATNConfigSet();
		stopCfgs.add(org.antlr.v4.runtime.atn.ATNConfig.create(stop, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL));
		DFAState termState = new DFAState(lexDfa, stopCfgs.clone(true));
		termState.asciiEdges = DFAState.EMPTY_ASCII_EDGES;
		assertEquals(DFAState.ACCEPT_TERMINAL, DFAStateEdgeSupport.computeAcceptKind(termState));
		termState.edges = termState.edges.put(200, d0);
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(termState));

		// L833 & L890: forEachEdge with hasAscii == true AND SingletonEdgeMap / SparseEdgeMap holding an ASCII key
		DFAState asciiCombo = new DFAState(lexDfa, new ATNConfigSet().clone(true));
		asciiCombo.asciiEdges = new DFAState[128];
		asciiCombo.asciiEdges['a'] = d0;
		asciiCombo.edges = new SingletonEdgeMap<DFAState>(0, 0x10FFFF, 'b', d1, true);
		final int[] seen = new int[1];
		DFAStateEdgeSupport.forEachEdge(asciiCombo, 0, 200, new DfaEdgeConsumer() {
			@Override public void accept(int symbol, DFAState target) { seen[0]++; }
		});
		assertEquals(1, seen[0]); // 'b' skipped because hasAscii && (k & ~0x7F) == 0

		SparseEdgeMap<DFAState> spMap = new SparseEdgeMap<DFAState>(0, 0x10FFFF);
		spMap = (SparseEdgeMap<DFAState>) spMap.put('c', d0).put(300, d1);
		asciiCombo.edges = spMap;
		seen[0] = 0;
		DFAStateEdgeSupport.forEachEdge(asciiCombo, 0, 400, new DfaEdgeConsumer() {
			@Override public void accept(int symbol, DFAState target) { seen[0]++; }
		});
		assertEquals(2, seen[0]); // 'a' from ascii + 300 from sparse ('c' skipped)

		// L547 & L787: deterministic monitor-contended double-checked locks on initStaticAsciiSelfLoopLocked & setContextSensitive
		final DFAState lockState = new DFAState(lexDfa, new ATNConfigSet().clone(true));
		lockState.setAcceptState(new AcceptStateInfo(1));
		final AtomicReference<Throwable> lockErr = new AtomicReference<Throwable>();
		Thread tSnap = new Thread(new Runnable() {
			@Override public void run() {
				try {
					DFAStateEdgeSupport.initStaticAsciiSelfLoopLocked(lockState, 1L << 'a', 0L, true);
				}
				catch (Throwable t) { lockErr.compareAndSet(null, t); }
			}
		});
		boolean snapBlocked = false;
		synchronized (lockState) {
			tSnap.start();
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (tSnap.getState() != Thread.State.BLOCKED && tSnap.isAlive() && System.nanoTime() - dl < 0L) {
				Thread.yield();
			}
			snapBlocked = tSnap.getState() == Thread.State.BLOCKED;
			DFAStateEdgeSupport.initStaticAsciiSelfLoopLocked(lockState, 1L << 'a', 0L, true);
		}
		boolean snapHung = false;
		try {
			tSnap.join(15_000L);
		}
		finally {
			snapHung = tSnap.isAlive();
			if (snapHung) {
				tSnap.interrupt();
				try {
					tSnap.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertTrue("tSnap must block on lockState monitor", snapBlocked);
		assertFalse("tSnap hung", snapHung);
		if (lockErr.get() != null) throw new AssertionError(lockErr.get());

		final DFAState ctxLockState = newParserState(64);
		Thread tCtx = new Thread(new Runnable() {
			@Override public void run() {
				try {
					DFAStateEdgeSupport.setContextSensitive(ctxLockState);
				}
				catch (Throwable t) { lockErr.compareAndSet(null, t); }
			}
		});
		boolean ctxBlocked = false;
		synchronized (ctxLockState) {
			tCtx.start();
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (tCtx.getState() != Thread.State.BLOCKED && tCtx.isAlive() && System.nanoTime() - dl < 0L) {
				Thread.yield();
			}
			ctxBlocked = tCtx.getState() == Thread.State.BLOCKED;
			DFAStateEdgeSupport.setContextSensitive(ctxLockState);
		}
		boolean ctxHung = false;
		try {
			tCtx.join(15_000L);
		}
		finally {
			ctxHung = tCtx.isAlive();
			if (ctxHung) {
				tCtx.interrupt();
				try {
					tCtx.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertTrue("tCtx must block on ctxLockState monitor", ctxBlocked);
		assertFalse("tCtx hung", ctxHung);
		if (lockErr.get() != null) throw new AssertionError(lockErr.get());
	}

	@Test(timeout = 30000)
	@SuppressWarnings("deprecation")
	public void dfaStateEdgeSupportSetContextTargetContendedAndRemainingBranches() throws Exception {
		// 1. Mandatory deterministic closure of DFAStateEdgeSupport.setContextTarget L724-725:
		//    hold monitor on state while worker passes unlocked check and blocks on synchronized (state),
		//    publish the same target under lock on test thread, release monitor -> worker hits L725 return!
		final DFAState ctxState = newParserState(64);
		ctxState.setContextSensitive(new ATN(ATNType.PARSER, 4));
		final DFAState target = newParserState(64);
		final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
		Thread worker = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					DFAStateEdgeSupport.setContextTarget(ctxState, 5, target);
				}
				catch (Throwable t) {
					workerErr.compareAndSet(null, t);
				}
			}
		});
		boolean blockedObserved = false;
		synchronized (ctxState) {
			worker.start();
			long dl = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (worker.getState() != Thread.State.BLOCKED && worker.isAlive() && System.nanoTime() - dl < 0L) {
				Thread.yield();
			}
			blockedObserved = worker.getState() == Thread.State.BLOCKED;
			// Publish same target while holding reentrant monitor so worker hits L724-725 on wakeup.
			DFAStateEdgeSupport.setContextTarget(ctxState, 5, target);
		}
		boolean aliveAfterJoin = false;
		try {
			worker.join(15_000L);
		}
		finally {
			aliveAfterJoin = worker.isAlive();
			if (aliveAfterJoin) {
				worker.interrupt();
				try {
					worker.join(5_000L);
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				}
			}
		}
		assertTrue("Worker must block on synchronized(ctxState) before publication", blockedObserved);
		assertFalse("Worker thread must finish cleanly", aliveAfterJoin);
		if (workerErr.get() != null) {
			throw new AssertionError(workerErr.get());
		}
		assertSame(target, ctxState.getContextTarget(5));

		// 2. DFAStateEdgeSupport L211 & L566: sealed=true preserved on ERROR target, lfSelfLoop=true, hi!=0, lo!=0.
		DFAState d0 = newParserState(64);
		DFAState d1 = newParserState(64);
		DFAState.AsciiSelfLoopSnapshot sealedLo =
			new DFAState.AsciiSelfLoopSnapshot(1L << '!', 0L, true, false, false, 1L << '!', 0L);
		DFAState.AsciiSelfLoopSnapshot afterErr =
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, sealedLo, '!', ATNSimulator.ERROR);
		assertNotNull(afterErr);
		assertTrue(afterErr.sealed && afterErr != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		DFAState.AsciiSelfLoopSnapshot lfOnly =
			new DFAState.AsciiSelfLoopSnapshot(1L << '!', 0L, false, true, false, 0L, 0L);
		DFAState.AsciiSelfLoopSnapshot afterLf =
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, lfOnly, '!', d1);
		assertNotNull(afterLf);
		assertTrue(afterLf.lfSelfLoop && afterLf != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		DFAState.AsciiSelfLoopSnapshot hiNonZero =
			new DFAState.AsciiSelfLoopSnapshot(1L << '!', 1L << ('a' - 64), false, false, false, 0L, 0L);
		DFAState.AsciiSelfLoopSnapshot afterHiRemains =
			DFAStateEdgeSupport.computeUpdatedAsciiSelfSnapshot(d0, hiNonZero, '!', d1);
		assertNotNull(afterHiRemains);
		assertTrue(afterHiRemains.hi != 0L && afterHiRemains != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		assertTrue(DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(0L, 0L, true, true, false, 0L, 0L)) != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		assertTrue(DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(0L, 1L, true, false, false, 0L, 0L)) != DFAState.AsciiSelfLoopSnapshot.EMPTY);
		assertTrue(DFAStateEdgeSupport.unsealSnapshot(
			new DFAState.AsciiSelfLoopSnapshot(1L, 0L, true, false, false, 0L, 0L)) != DFAState.AsciiSelfLoopSnapshot.EMPTY);

		// 3. L360: wide-lexer (minIndex==0 && maxIndex>0xFFFF) with non-HashEdgeMap, non-direct HashEdgeMap, direct HashEdgeMap.
		SingletonEdgeMap<DFAState> wideSingle = new SingletonEdgeMap<DFAState>(0, 0x10FFFF, 200, d0, true);
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(wideSingle, null, null, 200, d0));
		HashEdgeMap<DFAState> wideNonDirect = (HashEdgeMap<DFAState>) new HashEdgeMap<DFAState>(0, 0x10FFFF, 8, true)
			.put(0x10000, d0);
		assertFalse(wideNonDirect.isDirectIndex());
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(wideNonDirect, null, null, 0x10000, d0));
		HashEdgeMap<DFAState> wideDirect = HashEdgeMap.ofDirectSingle(0, 0x10FFFF, 5, d0, 16);
		assertTrue(wideDirect.isDirectIndex());
		assertTrue(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(wideDirect, wideDirect.directDfaTable(), null, 5, d0));
		assertFalse(DFAStateEdgeSupport.isNonAsciiEdgeCacheConsistent(wideDirect, null, null, 5, d0));

		// 4. L451: updateShiftedFastEdges with prev == null and prev.length != targetLen.
		DFAState[] src4 = new DFAState[4];
		src4[1] = d0;
		DFAState[] fromNull = (DFAState[]) invokeStatic(DFAStateEdgeSupport.class, "updateShiftedFastEdges",
			new Class<?>[] { DFAState[].class, DFAState[].class, int.class, DFAState.class }, src4, null, 1, d0);
		assertEquals(5, fromNull.length);
		DFAState[] wrongLen = (DFAState[]) invokeStatic(DFAStateEdgeSupport.class, "updateShiftedFastEdges",
			new Class<?>[] { DFAState[].class, DFAState[].class, int.class, DFAState.class }, src4, new DFAState[2], 1, d0);
		assertEquals(5, wrongLen.length);

		// 5. L688: computeAcceptKind across minIndex != 0, maxIndex <= 0xFFFF, EMPTY_FAST_EDGES, custom asciiEdges, non-terminal configs.
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(d0));
		ATNTestHelpers.AtnBuilder lb = ATNTestHelpers.AtnBuilder.lexer(0x10FFFF);
		TokensStartState ms = lb.mode("M");
		RuleStartState r0 = lb.rule(0);
		RuleStopState stop = r0.stopState;
		ATNTestHelpers.eps(ms, r0);
		ATNTestHelpers.eps(r0, stop);
		ATN lexAtn = lb.build();
		DFA lexDfa = lexAtn.modeToDFA[0];
		ATNConfigSet stopCfgs = new ATNConfigSet();
		stopCfgs.add(org.antlr.v4.runtime.atn.ATNConfig.create(stop, 1, PredictionContext.EMPTY_FULL));
		DFAState wideTerm = new DFAState(lexDfa, stopCfgs.clone(true));
		wideTerm.asciiEdges = DFAState.EMPTY_FAST_EDGES;
		assertEquals(DFAState.ACCEPT_TERMINAL, DFAStateEdgeSupport.computeAcceptKind(wideTerm));
		wideTerm.asciiEdges = new DFAState[128];
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(wideTerm));
		DFAState narrowLex = new DFAState(createParserDfa(64), stopCfgs.clone(true));
		narrowLex.edges = EmptyEdgeMap.<DFAState>forDfa(0, 64);
		assertEquals(DFAState.ACCEPT_CONTINUE, DFAStateEdgeSupport.computeAcceptKind(narrowLex));

		// 6. L890: SparseEdgeMap in forEachEdge with keys below minSymbol, in range, above maxSymbol (hasAscii=false & true).
		SparseEdgeMap<DFAState> spRange = (SparseEdgeMap<DFAState>) new SparseEdgeMap<DFAState>(0, 0x10FFFF)
			.put(50, d0).put(150, d1).put(250, d0);
		DFAState spState = new DFAState(lexDfa, new ATNConfigSet().clone(true));
		spState.edges = spRange;
		final int[] cnt = new int[1];
		DFAStateEdgeSupport.forEachEdge(spState, 100, 200, new DfaEdgeConsumer() {
			@Override public void accept(int symbol, DFAState t) { cnt[0]++; }
		});
		assertEquals(1, cnt[0]);
	}

	@Test
	public void arrayAndHashEdgeMapRemainingGuardBranches() {
		// ArrayEdgeMap L71 (len < 0L) & L103 (fromHash lenLong > Integer.MAX_VALUE) & L275/L277 (replace existing non-null)
		Class<? extends Throwable> invertedRangeEx =
			AbstractEdgeMap.class.desiredAssertionStatus() ? AssertionError.class : IllegalArgumentException.class;
		assertThrows(invertedRangeEx, new Runnable() {
			@Override public void run() { new ArrayEdgeMap<String>(10, 2); }
		});
		final HashEdgeMap<String> maxSpan = new HashEdgeMap<String>(0, Integer.MAX_VALUE, 4, false);
		assertThrows(IllegalArgumentException.class, new Runnable() {
			@Override public void run() { ArrayEdgeMap.fromHash(maxSpan, 1, "v"); }
		});
		ArrayEdgeMap<String> arr = new ArrayEdgeMap<String>(0, 8, false);
		arr.putUnderOwnerLock(2, "a");
		assertEquals(1, arr.size());
		arr.putUnderOwnerLock(2, "b"); // existing != null && value != null
		assertEquals(1, arr.size());
		assertEquals("b", arr.get(2));
		arr.putUnderOwnerLock(3, null); // existing == null && value == null
		assertEquals(1, arr.size());

		// HashEdgeMap L324/L334 (negative keys in tryBuildCopy) & L673/L674 (directIndex growth boundaries)
		HashEdgeMap<String> negMap = new HashEdgeMap<String>(-1, 64, 8, false);
		negMap = (HashEdgeMap<String>) negMap.put(-1, "eof").put(1, "one");
		assertEquals("eof", negMap.get(-1));
		// Direct-index HashEdgeMap(0, 64, len=16): test size >= 5, key >= 32, len >= 32, maxIndex < 32
		HashEdgeMap<DFAState> hm64 = HashEdgeMap.ofDirectSingle(0, 64, 0, newParserState(64), 16);
		DFAState st = newParserState(64);
		hm64 = (HashEdgeMap<DFAState>) hm64.put(1, st).put(2, st).put(3, st).put(4, st);
		assertEquals(5, hm64.size());
		AbstractEdgeMap<DFAState> promotedBySize = hm64.put(20, st); // size == 5 -> size < 5 false (L674)
		assertSame(st, promotedBySize.get(20));

		HashEdgeMap<DFAState> hmSmallMax = HashEdgeMap.ofDirectSingle(0, 30, 0, st, 16);
		AbstractEdgeMap<DFAState> promotedByMax = hmSmallMax.put(20, st); // maxIndex < 32 (L674)
		assertSame(st, promotedByMax.get(20));

		HashEdgeMap<DFAState> hmKeyGe32 = HashEdgeMap.ofDirectSingle(0, 64, 0, st, 16);
		AbstractEdgeMap<DFAState> promotedByKey = hmKeyGe32.put(40, st); // key >= 32 (L674)
		assertSame(st, promotedByKey.get(40));

		HashEdgeMap<DFAState> hmLen32 = HashEdgeMap.ofDirectSingle(0, 64, 20, st, 32);
		AbstractEdgeMap<DFAState> promotedByLen = hmLen32.put(40, st); // len == 32 -> len < 32 false (L674)
		assertSame(st, promotedByLen.get(40));
	}

	private static final class CustomUnsupportedEdgeMap implements EdgeMap<String> {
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
	}
}
