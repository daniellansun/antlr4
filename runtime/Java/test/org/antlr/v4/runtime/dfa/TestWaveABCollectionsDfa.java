/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Targeted coverage tests for {@link IdentityObjectIntMap},
 * {@link SingletonEdgeMap#getDfa(int)}, {@link ArrayEdgeMap#putUnderOwnerLock(int, Object)},
 * {@link HashEdgeMap} displaced sparse fallback / {@code putUnderOwnerLock} / lock-free
 * {@code toMap()}, and {@link DFA} mode-scoped {@link FlatLexerState} allocation.
 */
public class TestWaveABCollectionsDfa {

	@Test
	public void testIdentityObjectIntMapGrowthCollisionsAndBounds() {
		// Tiny initial capacity (< 16)
		IdentityObjectIntMap tiny = new IdentityObjectIntMap(1);
		assertEquals(0, tiny.size());
		Object missing = new Object();
		assertEquals(0, tiny.get(missing));

		Object[] keys = new Object[100];
		for (int i = 0; i < keys.length; i++) {
			keys[i] = new Object();
			assertTrue(tiny.putIfAbsent(keys[i], i + 1));
			assertFalse(tiny.putIfAbsent(keys[i], 9999)); // already present
		}
		assertEquals(keys.length, tiny.size());
		for (int i = 0; i < keys.length; i++) {
			assertEquals(i + 1, tiny.get(keys[i]));
		}
		assertEquals(0, tiny.get(missing));

		// Identity semantics (equal strings with distinct references map independently)
		String s1 = new String("ident");
		String s2 = new String("ident");
		assertTrue(tiny.putIfAbsent(s1, 1001));
		assertTrue(tiny.putIfAbsent(s2, 1002));
		assertEquals(1001, tiny.get(s1));
		assertEquals(1002, tiny.get(s2));

		// Large expectedSize path
		IdentityObjectIntMap pre = new IdentityObjectIntMap(64);
		assertTrue(pre.putIfAbsent(s1, 7));
		assertEquals(7, pre.get(s1));
	}

	@Test
	public void testSingletonEdgeMapAndArrayEdgeMapPutUnderOwnerLock() {
		DFAState target = new DFAState(
			EmptyEdgeMap.<DFAState>forDfa(0, 128), EmptyEdgeMap.<DFAState>forDfa(0, 128), new ATNConfigSet());
		SingletonEdgeMap<DFAState> single = new SingletonEdgeMap<>(0, 128, 5, target);
		assertSame(target, single.getDfa(5));
		assertNull(single.getDfa(6));

		ArrayEdgeMap<String> arr = new ArrayEdgeMap<>(0, 16);
		// Out of range is a no-op
		assertSame(arr, arr.putUnderOwnerLock(-1, "x"));
		assertSame(arr, arr.putUnderOwnerLock(17, "x"));
		// Null value routes to remove
		assertSame(arr, arr.putUnderOwnerLock(2, null));
		// Insert, overwrite, remove
		arr = (ArrayEdgeMap<String>) arr.putUnderOwnerLock(2, "v2");
		assertEquals("v2", arr.get(2));
		arr = (ArrayEdgeMap<String>) arr.putUnderOwnerLock(2, "v2b");
		assertEquals("v2b", arr.get(2));
		arr = (ArrayEdgeMap<String>) arr.putUnderOwnerLock(2, null);
		assertNull(arr.get(2));
	}

	@Test
	public void testHashEdgeMapOwnerLockPromotionAndLockFreeToMap() {
		// Compact range [0..127] (<= 256): colliding keys mod 16 (1, 17, 33) promote
		// cleanly to ArrayEdgeMap to keep HashEdgeMap strictly singleProbe=true on hot parser DFAs.
		AbstractEdgeMap<String> m = new HashEdgeMap<>(0, 127);
		m = m.putUnderOwnerLock(1, "a");
		m = m.putUnderOwnerLock(17, "b");
		m = m.putUnderOwnerLock(33, "c");
		assertTrue("Colliding keys mod 16 on compact range promote to ArrayEdgeMap", m instanceof ArrayEdgeMap);
		assertEquals(3, m.size());
		assertEquals("a", m.get(1));
		assertEquals("b", m.get(17));
		assertEquals("c", m.get(33));
		assertNull(m.get(49));

		// Large range [0..10000] (> 4096): multi-probe HashEdgeMap absorbs collisions
		// with putUnderOwnerLock, lock-free toMap(), and removeLocked.
		AbstractEdgeMap<String> large = new HashEdgeMap<>(0, 10000);
		large = large.putUnderOwnerLock(1, "a");
		large = large.putUnderOwnerLock(17, "b");
		large = large.putUnderOwnerLock(33, "c");
		assertTrue(large instanceof HashEdgeMap);
		Map<Integer, String> snap = large.toMap();
		assertEquals(3, snap.size());
		assertEquals("a", snap.get(1));
		assertEquals("b", snap.get(17));
		assertEquals("c", snap.get(33));

		// Remove via putUnderOwnerLock(key, null) exercises removeLocked on multi-probe HashEdgeMap
		large = large.putUnderOwnerLock(17, null);
		assertNull(large.get(17));
		assertEquals("a", large.get(1));
		assertEquals("c", large.get(33));
		assertSame(large, large.putUnderOwnerLock(99, null));
		assertSame(large, large.putUnderOwnerLock(-5, "bad"));
		assertSame(large, large.putUnderOwnerLock(20000, "bad"));

		// Non-colliding sparse keys on [0..127] remain singleProbe HashEdgeMap
		AbstractEdgeMap<String> sparse = new HashEdgeMap<>(0, 127);
		sparse = sparse.putUnderOwnerLock(1, "s1");
		sparse = sparse.putUnderOwnerLock(2, "s2");
		sparse = sparse.putUnderOwnerLock(3, "s3");
		assertTrue(sparse instanceof HashEdgeMap);
		assertEquals(3, sparse.toMap().size());
		assertEquals("s2", sparse.get(2));

		// DirectIndex growth 16 -> 32 when key in [16..31] and size < 5 on range [0..127]
		AbstractEdgeMap<String> direct = new HashEdgeMap<>(0, 127);
		direct = direct.putUnderOwnerLock(1, "d1");
		direct = direct.putUnderOwnerLock(20, "d20");
		assertTrue(direct instanceof HashEdgeMap);
		assertEquals("d1", direct.get(1));
		assertEquals("d20", direct.get(20));

		// DirectIndex demotion when key < 0 on range [-1..200]
		AbstractEdgeMap<String> negRange = new HashEdgeMap<>(-1, 200);
		negRange = negRange.putUnderOwnerLock(1, "p1");
		negRange = negRange.putUnderOwnerLock(-1, "eof");
		assertEquals("p1", negRange.get(1));
		assertEquals("eof", negRange.get(-1));
		// Remove on singleProbe map
		negRange = negRange.remove(1);
		assertNull(negRange.get(1));
		assertEquals("eof", negRange.get(-1));

		// Promotion to ArrayEdgeMap once sparse threshold (size >= 5) is crossed on compact range
		AbstractEdgeMap<String> promo = new HashEdgeMap<>(0, 127);
		for (int i = 0; i < 6; i++) {
			promo = promo.putUnderOwnerLock(i * 16 + 3, "v" + i);
		}
		assertTrue("6 colliding edges on [0..127] should promote to ArrayEdgeMap", promo instanceof ArrayEdgeMap);
		for (int i = 0; i < 6; i++) {
			assertEquals("v" + i, promo.get(i * 16 + 3));
		}
	}

	@Test
	public void testFlatLexerStateScopedToLexerModeDfas() throws Exception {
		ATN lexAtn = new ATN(ATNType.LEXER, 32);
		TokensStartState modeStart = new TokensStartState();
		lexAtn.addState(modeStart);
		BasicBlockStartState decisionStart = new BasicBlockStartState();
		lexAtn.addState(decisionStart);

		DFA modeDfa = new DFA(modeStart, 0);
		DFA decisionDfa = new DFA(decisionStart, 1);

		Field flatStateField = DFA.class.getDeclaredField("flatState");
		flatStateField.setAccessible(true);
		assertNotNull("Lexer-mode TokensStartState DFA must allocate FlatLexerState",
			flatStateField.get(modeDfa));
		assertNull("Non-mode lexer decision DFA must not allocate padded FlatLexerState",
			flatStateField.get(decisionDfa));

		// Safe no-ops on non-mode lexer decision DFA
		assertFalse(decisionDfa.ensureFlatLexerReady(100));
		decisionDfa.onLexerAsciiEdgeAdded();
		decisionDfa.clear();
		assertNull(decisionDfa.rawFlatLexer());
	}
}
