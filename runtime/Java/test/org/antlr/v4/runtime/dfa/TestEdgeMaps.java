/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.junit.Test;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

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
