/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Exhaustive unit tests for A1 pure-Java {@link OpenTableBase} replacements:
 * {@link OpenLongHashSet}, {@link OpenLongObjectMap}, {@link LexerClosureBusyMap},
 * {@link PredictionMode#hasStateAssociatedWithOneAlt}, {@link SemanticContext}
 * large merges, {@link ConflictDetector} slow verification, and
 * {@link LexerATNSimulator} deep cyclic closures.
 */
public class TestA1OpenTablesAndNoHppc {

	// -------------------------------------------------------------------------
	// OpenLongHashSet
	// -------------------------------------------------------------------------

	@Test
	public void openLongHashSetZeroNonZeroCollisionsAndGrowth() {
		OpenLongHashSet set = new OpenLongHashSet();
		assertTrue(set.isEmpty());
		assertEquals(0, set.size());
		assertEquals(OpenTableBase.MIN_CAPACITY, set.capacity());
		assertFalse(set.contains(0L));
		assertFalse(set.contains(42L));

		// Key 0L uses dedicated hasZero flag
		assertTrue(set.add(0L));
		assertFalse(set.isEmpty());
		assertEquals(1, set.size());
		assertTrue(set.contains(0L));
		assertFalse(set.add(0L));
		assertEquals(1, set.size());

		// Force 4 colliding keys landing on bucket 15 (wrap-around into 0, 1, 2) via invMix64
		long k0 = HashMixTestUtil.invMix64(15L);
		long k1 = HashMixTestUtil.invMix64((1L << 32) | 15L);
		long k2 = HashMixTestUtil.invMix64((2L << 32) | 15L);
		long k3 = HashMixTestUtil.invMix64((3L << 32) | 15L);
		assertTrue(k0 != 0L && k1 != 0L && k2 != 0L && k3 != 0L);
		assertTrue(set.add(k0));
		assertTrue(set.add(k1));
		assertTrue(set.add(k2));
		assertFalse(set.add(k1));
		assertTrue(set.contains(k0));
		assertTrue(set.contains(k1));
		assertTrue(set.contains(k2));
		assertFalse(set.contains(k3));

		// Trigger multiple rehashes including collisions during rehash placement
		for (int i = 0; i < 64; i++) {
			assertTrue(set.add(HashMixTestUtil.invMix64(((long) (i + 10) << 32) | (i & 3))));
		}
		assertTrue(set.capacity() >= 128);
		assertTrue(set.contains(0L));
		assertTrue(set.contains(k0));
		assertTrue(set.contains(k2));
		assertEquals(68, set.size());
	}

	@Test
	public void openTablesMaxCapacitySaturationAndOomSentinelGuards() {
		// 1. OpenLongHashSet: cap=16 saturated at maxCap=16 fills up to 15 (leaving >=1 empty sentinel) then throws OOM
		OpenLongHashSet set = new OpenLongHashSet(12);
		for (int i = 1; i <= 12; i++) {
			assertTrue(set.add(i));
		}
		assertEquals(16, set.capacity());
		assertEquals(12, set.size());
		// Insert items 13..15 via package-private maxCap=16 saturation seam
		for (int i = 13; i <= 15; i++) {
			set.insertAndRehash(findEmptyLongSlot(set, i), i, 16);
			assertTrue(set.contains(i));
			assertEquals(15, set.resizeAt);
		}
		assertEquals(15, set.size());
		try {
			set.insertAndRehash(findEmptyLongSlot(set, 16L), 16L, 16);
			fail("Expected OutOfMemoryError when OpenLongHashSet has only 1 empty sentinel left");
		}
		catch (OutOfMemoryError expected) {
			assertEquals(15, set.size());
			assertFalse(set.contains(16L)); // sentinel survived so probe terminates!
		}

		// 2. OpenLongObjectMap: cap=16 saturated at maxCap=16 fills up to 15 then throws OOM
		OpenLongObjectMap<String> map = new OpenLongObjectMap<>(12);
		for (int i = 1; i <= 12; i++) {
			map.indexInsert(map.indexOf(i), i, "v" + i);
		}
		for (int i = 13; i <= 15; i++) {
			int neg = map.indexOf(i);
			assertTrue(neg < 0);
			map.insertAndRehash(~neg, i, "v" + i, 16);
			assertEquals("v" + i, map.indexGet(map.indexOf(i)));
			assertEquals(15, map.resizeAt);
		}
		try {
			map.insertAndRehash(~map.indexOf(16L), 16L, "v16", 16);
			fail("Expected OutOfMemoryError when OpenLongObjectMap has only 1 empty sentinel left");
		}
		catch (OutOfMemoryError expected) {
			assertEquals(15, map.size());
			assertTrue(map.indexOf(16L) < 0);
		}

		// 3. LexerClosureBusyMap: cap=16 saturated at maxCap=16 fills up to 15 then throws OOM
		LexerClosureBusyMap busy = new LexerClosureBusyMap(12);
		for (int i = 1; i <= 12; i++) {
			BasicState s = new BasicState(); s.stateNumber = i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			busy.indexInsert(busy.indexOf(c), c, (byte) 1);
		}
		for (int i = 13; i <= 15; i++) {
			BasicState s = new BasicState(); s.stateNumber = i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			int neg = busy.indexOf(c);
			assertTrue(neg < 0);
			busy.insertAndRehash(~neg, c, (byte) 2, 16);
			assertEquals((byte) 2, busy.indexGet(busy.indexOf(c)));
			assertEquals(15, busy.resizeAt);
		}
		BasicState s16 = new BasicState(); s16.stateNumber = 16;
		ATNConfig c16 = ATNConfig.create(s16, 1, PredictionContext.EMPTY_LOCAL);
		try {
			busy.insertAndRehash(~busy.indexOf(c16), c16, (byte) 1, 16);
			fail("Expected OutOfMemoryError when LexerClosureBusyMap has only 1 empty sentinel left");
		}
		catch (OutOfMemoryError expected) {
			assertEquals(15, busy.size());
			assertTrue(busy.indexOf(c16) < 0);
		}
	}

	private static int findEmptyLongSlot(OpenLongHashSet set, long key) {
		try {
			Field f = OpenLongHashSet.class.getDeclaredField("keys");
			f.setAccessible(true);
			long[] k = (long[]) f.get(set);
			int slot = OpenTableBase.mix64(key) & set.mask;
			while (k[slot] != 0L) {
				slot = (slot + 1) & set.mask;
			}
			return slot;
		}
		catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	// -------------------------------------------------------------------------
	// OpenLongObjectMap
	// -------------------------------------------------------------------------

	@Test
	public void openLongObjectMapZeroKeyCollisionsNullGuardAndGrowth() {
		OpenLongObjectMap<String> map = new OpenLongObjectMap<>();
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertEquals(OpenTableBase.MIN_CAPACITY, map.capacity());

		// Null values must be rejected on insert and replace
		try {
			map.indexInsert(map.indexOf(1L), 1L, null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}

		// Key 0L stored directly via values[slot] == null sentinel
		int idx0 = map.indexOf(0L);
		assertTrue(idx0 < 0);
		map.indexInsert(idx0, 0L, "zero");
		assertFalse(map.isEmpty());
		assertEquals(1, map.size());
		int found0 = map.indexOf(0L);
		assertTrue(found0 >= 0);
		assertEquals("zero", map.indexGet(found0));
		assertEquals("zero", map.indexReplace(found0, "ZERO"));
		assertEquals("ZERO", map.indexGet(found0));

		try {
			map.indexReplace(found0, null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}

		// Force wrap-around collision chain at slot 15 via invMix64
		long[] colliding = new long[4];
		for (int i = 0; i < colliding.length; i++) {
			colliding[i] = HashMixTestUtil.invMix64(((long) (i + 1) << 32) | 15L);
			int slot = map.indexOf(colliding[i]);
			assertTrue(slot < 0);
			map.indexInsert(slot, colliding[i], "v" + i);
		}
		for (int i = 0; i < colliding.length; i++) {
			int slot = map.indexOf(colliding[i]);
			assertTrue(slot >= 0);
			assertEquals("v" + i, map.indexGet(slot));
		}

		// Trigger growth and rehash collisions
		for (int i = 0; i < 64; i++) {
			long k = HashMixTestUtil.invMix64(((long) (i + 20) << 32) | (i & 3));
			int slot = map.indexOf(k);
			assertTrue(slot < 0);
			map.indexInsert(slot, k, "g" + i);
		}
		assertTrue(map.capacity() >= 128);
		assertEquals(69, map.size());

		// Direct backing array scan finds every inserted entry
		long[] keys = map.keysArray();
		Object[] vals = map.valuesArray();
		assertEquals(keys.length, vals.length);
		int nonNull = 0;
		for (int i = 0; i < vals.length; i++) {
			if (vals[i] != null) {
				nonNull++;
			}
		}
		assertEquals(69, nonNull);
	}

	// -------------------------------------------------------------------------
	// LexerClosureBusyMap
	// -------------------------------------------------------------------------

	@Test
	public void lexerClosureBusyMapLifecycleClearModesAndKeyNulling() throws Exception {
		LexerClosureBusyMap map = new LexerClosureBusyMap();
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertEquals(OpenTableBase.MIN_CAPACITY, map.capacity());

		// Empty clear before tracking armed (usedSlots == null)
		map.clear();
		assertTrue(map.isEmpty());

		// Null key rejection
		try {
			map.indexOf(null);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}
		try {
			map.indexInsert(-1, null, (byte) 1);
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// expected
		}

		// Identity + value-equality lookup and deterministic wrap-around collision probing
		BasicState s1 = new BasicState(); s1.stateNumber = 10;
		BasicState s2 = new BasicState(); s2.stateNumber = 20;
		ATNConfig c1a = ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c1b = ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL); // equal, distinct instance
		ATNConfig c2 = ATNConfig.create(s2, 1, PredictionContext.EMPTY_LOCAL);

		// Build 3 distinct configs whose mixed hashes all land on slot 15 (wrapping to 0, 1)
		int targetBucket = 15;
		ATNConfig[] colliding = new ATNConfig[3];
		int foundColl = 0;
		for (int stNum = 10000; foundColl < colliding.length; stNum++) {
			BasicState bs = new BasicState(); bs.stateNumber = stNum;
			ATNConfig cfg = ATNConfig.create(bs, 1, PredictionContext.EMPTY_LOCAL);
			if ((OpenTableBase.mix32(cfg.hashCode()) & 15) == targetBucket) {
				colliding[foundColl++] = cfg;
			}
		}
		for (int i = 0; i < colliding.length; i++) {
			int idx = map.indexOf(colliding[i]);
			assertTrue(idx < 0);
			map.indexInsert(idx, colliding[i], (byte) (i == 0 ? 1 : 2));
		}
		for (int i = 0; i < colliding.length; i++) {
			int idx = map.indexOf(colliding[i]);
			assertTrue(idx >= 0);
			assertEquals((byte) (i == 0 ? 1 : 2), map.indexGet(idx));
		}

		int idx1 = map.indexOf(c1a);
		assertTrue(idx1 < 0);
		map.indexInsert(idx1, c1a, (byte) 2);
		assertFalse(map.isEmpty());
		assertEquals(4, map.size());

		// Identity hit
		int hitSame = map.indexOf(c1a);
		assertTrue(hitSame >= 0);
		assertEquals((byte) 2, map.indexGet(hitSame));
		// Value-equality hit
		int hitEq = map.indexOf(c1b);
		assertEquals(hitSame, hitEq);
		map.indexReplace(hitEq, (byte) 1);
		assertEquals((byte) 1, map.indexGet(hitSame));

		int idx2 = map.indexOf(c2);
		assertTrue(idx2 < 0);
		map.indexInsert(idx2, c2, (byte) 2);
		assertEquals(5, map.size());

		// Grow to >= 256 (arms sparse tracking on dense clear, while staying <= DEFAULT_MAX_RETAINED_CAPACITY)
		for (int i = 0; i < 150; i++) {
			BasicState s = new BasicState(); s.stateNumber = 100 + i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			int slot = map.indexOf(c);
			assertTrue(slot < 0);
			map.indexInsert(slot, c, (byte) 1);
		}
		int cap256Plus = map.capacity();
		assertTrue(cap256Plus >= 256 && cap256Plus <= OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);

		// Dense clear -> arms sparse tracking (usedSlots != null, usedCount == 0)
		map.clear();
		assertTrue(map.isEmpty());
		assertAllKeysNull(map);
		// Empty clear with usedSlots != null
		map.clear();
		assertTrue(map.isEmpty());

		// Sparse round (3 inserts -> O(k) sparse clear nulls keys[] slots)
		for (int i = 0; i < 3; i++) {
			BasicState s = new BasicState(); s.stateNumber = 500 + i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			map.indexInsert(map.indexOf(c), c, (byte) 2);
		}
		assertEquals(3, map.size());
		map.clear();
		assertTrue(map.isEmpty());
		assertEquals(cap256Plus, map.capacity());
		assertAllKeysNull(map);

		// Tracking-overflow round: > DEFAULT_SPARSE_TRACK (64) inserts into retained table (cap <= 1024)
		// disables sparse tracking and falls back to dense Arrays.fill(k, null) without shrinking
		for (int i = 0; i < OpenTableBase.DEFAULT_SPARSE_TRACK + 5; i++) {
			BasicState s = new BasicState(); s.stateNumber = 700 + i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			map.indexInsert(map.indexOf(c), c, (byte) 1);
		}
		assertEquals(-1, map.usedCount);
		map.clear();
		assertTrue(map.isEmpty());
		assertEquals(cap256Plus, map.capacity());
		assertAllKeysNull(map);

		// Oversized grow (> DEFAULT_MAX_RETAINED_CAPACITY = 1024) -> dense clear shrinks to MIN_CAPACITY
		for (int i = 0; i < 1100; i++) {
			BasicState s = new BasicState(); s.stateNumber = 1000 + i;
			ATNConfig c = ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL);
			map.indexInsert(map.indexOf(c), c, (byte) 1);
		}
		assertTrue(map.capacity() > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY);
		map.clear();
		assertTrue(map.isEmpty());
		assertEquals(OpenTableBase.MIN_CAPACITY, map.capacity());
		assertAllKeysNull(map);
	}

	private static void assertAllKeysNull(LexerClosureBusyMap map) throws Exception {
		Field f = LexerClosureBusyMap.class.getDeclaredField("keys");
		f.setAccessible(true);
		ATNConfig[] keys = (ATNConfig[]) f.get(map);
		for (ATNConfig k : keys) {
			assertNull("Cleared LexerClosureBusyMap must not retain ATNConfig references", k);
		}
	}

	// -------------------------------------------------------------------------
	// PredictionMode.hasStateAssociatedWithOneAlt (n=0, 1, <=8, >8, equal states)
	// -------------------------------------------------------------------------

	@Test
	public void predictionModeHasStateAssociatedWithOneAltAllBranches() {
		// n == 0 -> false
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(new ATNConfigSet()));

		// n == 1 -> true
		ATNConfigSet one = new ATNConfigSet();
		BasicState s0 = new BasicState(); s0.stateNumber = 1;
		one.add(ATNConfig.create(s0, 1, PredictionContext.EMPTY_LOCAL));
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(one));

		// n == 2 zero-allocation fast path: same alt, distinct states, same ref diff alt, equal-value diff alt
		BasicState s1a = new BasicState(); s1a.stateNumber = 10;
		BasicState s1b = new BasicState(); s1b.stateNumber = 10; // value-equal, different ref!
		BasicState s2 = new BasicState(); s2.stateNumber = 20;

		ATNConfigSet twoSameAlt = new ATNConfigSet();
		twoSameAlt.add(ATNConfig.create(s1a, 1, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 1)));
		twoSameAlt.add(ATNConfig.create(s1a, 1, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 2)));
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(twoSameAlt));

		ATNConfigSet twoDiffState = new ATNConfigSet();
		twoDiffState.add(ATNConfig.create(s1a, 1, PredictionContext.EMPTY_LOCAL));
		twoDiffState.add(ATNConfig.create(s2, 2, PredictionContext.EMPTY_LOCAL));
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(twoDiffState));

		ATNConfigSet twoSameRefDiffAlt = new ATNConfigSet();
		twoSameRefDiffAlt.add(ATNConfig.create(s1a, 1, PredictionContext.EMPTY_LOCAL));
		twoSameRefDiffAlt.add(ATNConfig.create(s1a, 2, PredictionContext.EMPTY_LOCAL));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(twoSameRefDiffAlt));

		ATNConfigSet twoEqDiffAlt = new ATNConfigSet();
		twoEqDiffAlt.add(ATNConfig.create(s1a, 1, PredictionContext.EMPTY_LOCAL));
		twoEqDiffAlt.add(ATNConfig.create(s1b, 2, PredictionContext.EMPTY_LOCAL));
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(twoEqDiffAlt));

		// n <= 8: distinct ATNState instances with equal stateNumber predicting different alts -> false
		ATNConfigSet smallAllMulti = new ATNConfigSet();
		smallAllMulti.add(ATNConfig.create(s1a, 1, PredictionContext.EMPTY_LOCAL));
		smallAllMulti.add(ATNConfig.create(s1b, 2, PredictionContext.EMPTY_LOCAL));
		smallAllMulti.add(ATNConfig.create(s1a, 3, PredictionContext.EMPTY_LOCAL)); // already MULTIPLE_ALTS
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(smallAllMulti));

		// n <= 8: same state same alt twice + another state with two alts -> true
		ATNConfigSet smallMixed = new ATNConfigSet();
		smallMixed.add(ATNConfig.create(s1a, 1, PredictionContext.EMPTY_LOCAL));
		smallMixed.add(ATNConfig.create(s1a, 2, PredictionContext.EMPTY_LOCAL));
		smallMixed.add(ATNConfig.create(s2, 1, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 5)));
		smallMixed.add(ATNConfig.create(s2, 1, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 6)));
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(smallMixed));

		// n > 8: hash-table path with forced collisions + value-equal states + MULTIPLE_ALTS transitions
		ATNConfigSet largeMulti = new ATNConfigSet();
		for (int i = 0; i < 12; i++) {
			BasicState sa = new BasicState(); sa.stateNumber = HashMixTestUtil.invMix32((i << 5) | 31);
			BasicState sb = new BasicState(); sb.stateNumber = sa.stateNumber; // equal, distinct ref
			largeMulti.add(ATNConfig.create(sa, 1, PredictionContext.EMPTY_LOCAL));
			largeMulti.add(ATNConfig.create(sb, 2, PredictionContext.EMPTY_LOCAL));
			largeMulti.add(ATNConfig.create(sa, 3, PredictionContext.EMPTY_LOCAL));
		}
		assertFalse(PredictionMode.hasStateAssociatedWithOneAlt(largeMulti));

		// n > 8: one single-alt state survives -> true
		ATNConfigSet largeHasOne = new ATNConfigSet();
		for (int i = 0; i < 10; i++) {
			BasicState s = new BasicState(); s.stateNumber = HashMixTestUtil.invMix32((i << 5) | 31);
			largeHasOne.add(ATNConfig.create(s, 1, PredictionContext.EMPTY_LOCAL));
			if (i < 9) {
				largeHasOne.add(ATNConfig.create(s, 2, PredictionContext.EMPTY_LOCAL));
			}
			else {
				// Duplicate same alt on surviving state
				largeHasOne.add(ATNConfig.create(s, 1, new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 99)));
			}
		}
		assertTrue(PredictionMode.hasStateAssociatedWithOneAlt(largeHasOne));
	}

	// -------------------------------------------------------------------------
	// SemanticContext.mergeOperands (> 16 operands via OpenAddressedHashSet)
	// -------------------------------------------------------------------------

	@Test
	public void semanticContextLargeAndOrMergeUsesOpenAddressedHashSet() {
		SemanticContext acc = SemanticContext.NONE;
		for (int i = 0; i < 20; i++) {
			acc = SemanticContext.and(acc, new SemanticContext.Predicate(i / 5, i % 5, false));
		}
		// Merge with overlapping 10 operands + duplicate PrecedencePredicates (maxLen = 30 > 16)
		SemanticContext other = new SemanticContext.PrecedencePredicate(3);
		for (int i = 10; i < 22; i++) {
			other = SemanticContext.and(other, new SemanticContext.Predicate(i / 5, i % 5, false));
		}
		SemanticContext merged = SemanticContext.and(acc, other);
		assertTrue(merged instanceof SemanticContext.AND);
		assertEquals(23, ((SemanticContext.AND) merged).opnds.length); // 22 distinct predicates + 1 prec pred
	}

	// -------------------------------------------------------------------------
	// ConflictDetector slow path via OpenLongObjectMap
	// -------------------------------------------------------------------------

	@Test
	public void conflictDetectorSlowPathExactAndNonExactViaOpenLongObjectMap() {
		PredictionContextCache cache = new PredictionContextCache();
		BasicState s1 = new BasicState(); s1.stateNumber = 1;
		BasicState s2 = new BasicState(); s2.stateNumber = 2;
		PredictionContext cA = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 10);
		PredictionContext cB = new SingletonPredictionContext(PredictionContext.EMPTY_LOCAL, 20);
		PredictionContext cAB = cache.join(cA, cB);

		// Overflow alt (>= 64) with identical joined contexts across alts -> exact conflict
		ATNConfigSet exactSet = new ATNConfigSet();
		exactSet.add(ATNConfig.create(s1, 1, cA));
		exactSet.add(ATNConfig.create(s1, 1, cB));
		exactSet.add(ATNConfig.create(s1, 70, cA));
		exactSet.add(ATNConfig.create(s1, 70, cB));
		exactSet.add(ATNConfig.create(s2, 1, cAB));
		exactSet.add(ATNConfig.create(s2, 70, cAB));

		ConflictDetector det = new ConflictDetector();
		ConflictInfo info = det.detect(exactSet, cache, true);
		assertNotNull(info);
		assertTrue(info.isExact());

		// Non-exact conflict: minCtx = join(cA, cB) subsumes alt 70's cB (so conflicted!),
		// but minCtx != cB (so verifyExactSlow returns exact == false)
		ATNConfigSet nonExact = new ATNConfigSet();
		nonExact.add(ATNConfig.create(s1, 1, cA));
		nonExact.add(ATNConfig.create(s1, 1, cB));
		nonExact.add(ATNConfig.create(s1, 70, cB));
		ConflictInfo info2 = det.detect(nonExact, cache, true);
		assertNotNull(info2);
		assertFalse(info2.isExact());
	}

	// -------------------------------------------------------------------------
	// LexerATNSimulator deep cyclic closure (> 64 depth) using LexerClosureBusyMap
	// -------------------------------------------------------------------------

	@Test
	public void lexerClosureBusyMapStopsDeepEpsilonCycleAndClearsOnReset() {
		// Build a lexer ATN with a 75-state epsilon chain looping back onto itself so closureDepth > 64
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState modeStart = new TokensStartState();
		atn.addState(modeStart);
		atn.defineDecisionState(modeStart);
		atn.modeToStartState.add(modeStart);
		atn.modeToDFA = new org.antlr.v4.runtime.dfa.DFA[] { new org.antlr.v4.runtime.dfa.DFA(modeStart, 0) };

		RuleStartState rStart = new RuleStartState();
		RuleStopState rStop = new RuleStopState();
		rStart.ruleIndex = 0;
		rStop.ruleIndex = 0;
		rStart.stopState = rStop;
		atn.addState(rStart);
		atn.addState(rStop);
		atn.ruleToStartState = new RuleStartState[] { rStart };
		atn.ruleToStopState = new RuleStopState[] { rStop };
		atn.ruleToTokenType = new int[] { 1 };
		modeStart.addTransition(new EpsilonTransition(rStart));

		ATNState prev = rStart;
		ATNState loopEntry = null;
		for (int i = 0; i < 75; i++) {
			BasicState next = new BasicState();
			next.ruleIndex = 0;
			atn.addState(next);
			prev.addTransition(new EpsilonTransition(next));
			if (i == 66) {
				loopEntry = next;
			}
			prev = next;
		}
		// Back-edge cycle at depth > 64 plus a real 'a' exit to rStop
		prev.addTransition(new EpsilonTransition(loopEntry));
		prev.addTransition(new AtomTransition(rStop, 'a'));

		LexerATNSimulator sim = new LexerATNSimulator(atn);
		int tok = sim.match(CharStreams.fromString("a"), 0);
		assertEquals(1, tok);

		// Second match + reset() exercises closureBusy.clear() cleanly without StackOverflowError
		sim.reset();
		int tok2 = sim.match(CharStreams.fromString("a"), 0);
		assertEquals(1, tok2);
		assertEquals(Token.EOF, sim.match(CharStreams.fromString(""), 0));
	}
}
