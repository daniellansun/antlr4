/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.CustomPredCtx;
import org.junit.Test;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.antlr.v4.runtime.atn.ReflectTestSupport.getField;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invoke;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.arr;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.chain;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.expectThrows;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.makeArray;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.ps;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.rs;
import static org.antlr.v4.runtime.atn.TestPredictionContextAndArrays.sc;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link PredictionContextCache} open-addressed tables,
 * hash-collision probes, sparse/dense/oversized clearing, {@link PredictionContext#join}
 * ({@code joinArrays}, {@code joinArrayAndSingleton}, {@code joinGeneral}), and
 * iterative/visited {@code getCachedContext} paths.
 */
public class TestPredictionContextCacheAndJoin {

	private static CustomPredCtx custom(PredictionContext[] parents, int[] states) {
		return new CustomPredCtx(parents, states);
	}

	private static CustomPredCtx stubHash(int hash) {
		return CustomPredCtx.id(ps(PredictionContext.EMPTY_FULL), rs(77), hash);
	}

	private static void populateCache(PredictionContextCache cache, PredictionContext parent, int count) {
		PredictionContext[] nodes = new PredictionContext[count];
		for (int i = 0; i < count; i++) {
			nodes[i] = cache.getChild(parent, i + 1);
			cache.getAsCached(nodes[i]);
		}
		for (int i = 0; i < count - 1; i++) {
			cache.join(nodes[i], nodes[i + 1]);
		}
	}

	private static void populateJoins(PredictionContextCache cache, PredictionContext[] base, int maxJoins) {
		int n = 0;
		for (int i = 0; i < base.length && n < maxJoins; i++) {
			for (int j = i + 1; j < base.length && n < maxJoins; j++) {
				cache.join(base[i], base[j]);
				n++;
			}
		}
	}

	@Test
	public void cacheUncachedChildInternAndFastJoinPaths() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;
		PredictionContextCache uncached = PredictionContextCache.UNCACHED;
		assertFalse(uncached.isEnableCache());
		assertFalse(uncached.isOversized(1));
		uncached.clear();

		PredictionContext s1 = full.getChild(1), s2 = full.getChild(2);
		assertSame(s1, uncached.getAsCached(s1));
		assertEquals(s1, uncached.getAsCachedSingleton(full, 1));
		PredictionContext uncPair = uncached.getAsCachedPair(s1, 1, s2, 2);
		assertEquals(2, uncPair.size());
		assertEquals(2, uncached.getAsCachedArray(ps(s1, s2, s1), rs(1, 2, 3), 2).size());
		assertEquals(uncPair, uncached.getAsCachedArray(ps(s1, s2), rs(1, 2), 2));
		assertEquals(2, uncached.getAsCachedExactArray(ps(full, full), rs(10, 20)).size());
		PredictionContext uc1 = uncached.getChild(local, 42), uc2 = uncached.getChild(local, 42);
		assertNotSame(uc1, uc2);
		assertEquals(uc1, uc2);
		assertEquals(2, uncached.join(s1, s2).size());

		PredictionContextCache cache = new PredictionContextCache();
		assertTrue(cache.isEnableCache());
		assertNull(cache.getAsCached(null));
		cache.clear();

		PredictionContext first = cache.getChild(local, 3);
		for (int i = 0; i < 60; i++) {
			assertSame(first, cache.getChild(local, 3));
		}
		assertNotSame(first, cache.getChild(local, 4));
		assertSame(first, cache.getChild(local, 3));

		PredictionContext level1 = cache.getChild(full, 100);
		assertSame(cache.getChild(level1, 200), cache.getChild(cache.getChild(full, 100), 200));
		PredictionContext dup = sc(full, 100);
		assertSame(level1, cache.getAsCached(dup));
		assertSame(cache.getChild(dup, 200), cache.getChild(level1, 200));

		assertSame(level1, cache.join(level1, level1));
		assertSame(local, cache.join(local, local));
		assertSame(full, cache.join(full, full));
		assertSame(local, cache.join(local, level1));
		assertSame(local, cache.join(level1, local));
		assertSame(local, cache.join(local, full));

		PredictionContext withEmpty = cache.join(full, level1);
		assertTrue(withEmpty.hasEmpty() && withEmpty.size() == 2);
		assertSame(withEmpty, cache.join(level1, full));
		assertSame(withEmpty, cache.join(full, withEmpty));
		assertSame(withEmpty, cache.join(withEmpty, full));

		// Recursive join reentrancy & interleaved lookups
		PredictionContext a = cache.getChild(full, 1), b = cache.getChild(full, 2);
		PredictionContext c = cache.getChild(full, 3), d = cache.getChild(full, 4);
		PredictionContext left = cache.getChild(cache.join(a, b), 10);
		PredictionContext right = cache.getChild(cache.join(c, d), 10);
		PredictionContext m1 = cache.join(left, right);
		assertSame(m1, cache.join(left, right));
		assertSame(m1, cache.join(right, left));
		assertSame(a, cache.getChild(full, 1));
	}

	@Test
	public void contextInternSetCollisionsExactInsertReplaceAndCustomParent() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext pA = cache.getChild(full, 10), pB = cache.getChild(full, 20);
		PredictionContext dupA = sc(full, 10), dupB = sc(full, 20);

		// Singleton / Array / Pair full collision matrix
		cache.getAsCached(stubHash(PredictionContext.calculateHashCode(pA, 3)));
		assertNotNull(cache.getAsCachedSingleton(pA, 3));

		int hArr = PredictionContext.calculateHashCode(ps(pA, pB, pB), rs(1, 2, 3), 3);
		cache.getAsCached(stubHash(hArr));
		PredictionContext a3 = cache.getAsCachedArray(ps(pA, pB, pB), rs(1, 2, 3), 3);
		assertSame(a3, cache.getAsCachedArray(ps(dupA, dupB, pB), rs(1, 2, 3), 3));

		int hPair = PredictionContext.calculateHashCodePair(pA, 1, pB, 2);
		for (PredictionContext col : ps(
				stubHash(hPair), arr(ps(pA, pB, pB), rs(1, 2, 3), hPair),
				arr(ps(pA, pB), rs(9, 2), hPair), arr(ps(pA, pB), rs(1, 9), hPair),
				arr(ps(stubHash(pA.cachedHashCode ^ 1), pB), rs(1, 2), hPair),
				arr(ps(stubHash(pA.cachedHashCode), pB), rs(1, 2), hPair),
				arr(ps(pA, stubHash(pB.cachedHashCode ^ 1)), rs(1, 2), hPair),
				arr(ps(pA, stubHash(pB.cachedHashCode)), rs(1, 2), hPair),
				arr(ps(dupA, stubHash(pB.cachedHashCode)), rs(1, 2), hPair))) {
			cache.getAsCached(col);
		}
		PredictionContext pair1 = cache.getAsCachedPair(dupA, 1, dupB, 2);
		assertSame(pair1, cache.getAsCachedPair(pA, 1, pB, 2));
		assertSame(pair1, cache.getAsCachedPair(pA, 1, dupB, 2));
		assertSame(pair1, cache.getAsCachedPair(dupA, 1, pB, 2));

		// getAsCachedExactArray, Insert, Replace & getChild collisions
		PredictionContext[] pExact = ps(full, full);
		int[] rExact = rs(10, 20);
		int hExact = PredictionContext.calculateHashCode(pExact, rExact, 2);
		cache.getAsCached(sc(full, 99, hExact));
		cache.getAsCached(arr(pExact, rs(10, 21), hExact));
		assertSame(cache.getAsCachedExactArray(pExact, rExact), cache.getAsCachedExactArray(pExact, rExact));

		int[] baseR = rs(10, 30);
		int insHash = PredictionContext.calculateHashCodeInsert(pExact, baseR, 1, full, 20);
		cache.getAsCached(sc(full, 98, insHash));
		cache.getAsCached(arr(ps(full, full, full), rs(10, 20, 31), insHash));
		assertSame(cache.getAsCachedArrayInsertCached(pExact, baseR, 1, full, 20),
			cache.getAsCachedArrayInsertCached(pExact, baseR, 1, full, 20));
		assertEquals(3, cache.getAsCachedArrayInsertCached(ps(null, null), rs(1, 3), 1, null, 2).size());

		PredictionContext newP = sc(full, 5);
		int repHash = PredictionContext.calculateHashCodeReplace(pExact, baseR, 0, newP);
		cache.getAsCached(sc(full, 97, repHash));
		cache.getAsCached(arr(ps(full, newP), baseR, repHash));
		assertSame(cache.getAsCachedArrayReplace(pExact, baseR, 0, newP),
			cache.getAsCachedArrayReplace(pExact, baseR, 0, newP));

		int chHash = PredictionContext.calculateHashCode(full, 42);
		cache.getAsCached(sc(full, 43, chHash));
		cache.getAsCached(sc(newP, 42, chHash));
		assertSame(cache.getChild(full, 42), cache.getChild(full, 42));

		PredictionContext origP = sc(local, 77), copyP = sc(local, 77), fakeP = stubHash(origP.hashCode());
		PredictionContext chOrig = cache.getChild(origP, 88);
		assertSame(chOrig, cache.getChild(copyP, 88));
		assertNotSame(chOrig, cache.getChild(fakeP, 88));

		PredictionContext arrA = cache.getAsCachedArray(ps(origP, pA), rs(10, 20), 2);
		assertNotSame(arrA, cache.getAsCachedArray(ps(fakeP, pA), rs(10, 20), 2));
		assertSame(arrA, cache.getAsCachedArray(ps(copyP, pA), rs(10, 20), 2));

		// Custom non-builtin parent via getChild + clear() (hits customChildContexts.clear()) + reflective getOrAddChild
		CustomPredCtx customP = custom(ps(pA), rs(5));
		assertSame(cache.getChild(customP, 7), cache.getChild(customP, 7));
		Object internSet = getField(cache, "contexts");
		PredictionContext refChild = (PredictionContext) invoke(internSet, "getOrAddChild",
			new Class<?>[] { PredictionContext.class, int.class }, stubHash(707), 8);
		assertEquals(8, refChild.getReturnState(0));
		cache.clear();
		assertEquals(7, cache.getChild(customP, 7).getReturnState(0));
	}

	@Test
	public void tableGrowthSparseDenseOversizedShrinkAndJoinMapKeys() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;

		// 1. Small sparse clear, 16384 retained dense clear, usedSlots overflow, and >16384 shrink
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext p1 = cache.getChild(local, 1), p2 = cache.getChild(local, 2);
		assertSame(cache.join(p1, p2), cache.join(p2, p1));
		cache.clear();

		populateCache(cache, local, 4200);
		cache.clear();
		populateCache(cache, local, 4200);
		cache.clear();
		populateCache(cache, local, 8600);
		assertTrue(cache.isOversized(16384));
		assertFalse(cache.isOversized(1 << 20));
		cache.clear();
		assertFalse(cache.isOversized(16384));
		assertEquals(1, cache.getChild(local, 1).getReturnState(0));

		// 2. Join-heavy cache where contexts.length <= maxCap && joinContexts.capacity > maxCap
		PredictionContext[] base = new PredictionContext[140];
		for (int i = 0; i < base.length; i++) {
			base[i] = sc(full, i + 1);
		}
		PredictionContextCache joinHeavy = new PredictionContextCache();
		populateJoins(joinHeavy, base, 4500);
		assertTrue(joinHeavy.isOversized(8192));
		joinHeavy.clear();
		populateJoins(joinHeavy, base, 8500);
		assertTrue(joinHeavy.isOversized(16384));
		joinHeavy.clear();
		assertFalse(joinHeavy.isOversized(16384));

		PredictionContextCache join128 = new PredictionContextCache();
		PredictionContext[] smallBase = Arrays.copyOf(base, 10);
		for (int round = 0; round < 2; round++) {
			populateJoins(join128, smallBase, 45);
			assertTrue(join128.isOversized(64));
			join128.clear();
		}

		// 3. Reflective JoinContextMap probing/update (including lx==y && rx!=x) & protected key classes
		PredictionContextCache mapCache = new PredictionContextCache();
		Object joinMap = getField(mapCache, "joinContexts");
		Class<?>[] putSig = new Class<?>[] { PredictionContext.class, PredictionContext.class, int.class, PredictionContext.class };
		Class<?>[] getSig = new Class<?>[] { PredictionContext.class, PredictionContext.class, int.class };
		PredictionContext a = sc(full, 1, 100), b = sc(full, 2, 100), c = sc(full, 3, 100), d = sc(full, 4, 100);
		invoke(joinMap, "put", putSig, a, b, 12345, a);
		invoke(joinMap, "put", putSig, c, d, 12345, c);
		assertSame(c, invoke(joinMap, "get", getSig, d, c, 12345));
		assertSame(c, invoke(joinMap, "get", getSig, c, d, 12345));
		assertNull(invoke(joinMap, "get", getSig, a, d, 12345));
		assertNull(invoke(joinMap, "get", getSig, c, a, 12345)); // lx == y && rx != x in get()
		invoke(joinMap, "put", putSig, d, a, 12345, d);          // lx == y && rx != x in put()
		assertSame(d, invoke(joinMap, "get", getSig, a, d, 12345));
		invoke(joinMap, "put", putSig, c, d, 12345, d);
		assertSame(d, invoke(joinMap, "get", getSig, c, d, 12345));
		invoke(joinMap, "put", putSig, d, c, 12345, b);
		assertSame(b, invoke(joinMap, "get", getSig, c, d, 12345));

		PredictionContextCache.PredictionContextAndInt k1 = new PredictionContextCache.PredictionContextAndInt(a, 1);
		assertEquals(k1, new PredictionContextCache.PredictionContextAndInt(sc(full, 1, 100), 1));
		assertEquals(k1.hashCode(), new PredictionContextCache.PredictionContextAndInt(a, 1).hashCode());
		assertFalse(k1.equals(new PredictionContextCache.PredictionContextAndInt(a, 2))
			|| k1.equals(new PredictionContextCache.PredictionContextAndInt(b, 1)) || k1.equals("x"));

		PredictionContextCache.IdentityCommutativePredictionContextOperands opAB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, b);
		PredictionContextCache.IdentityCommutativePredictionContextOperands opBA =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, a);
		assertEquals(opAB, opBA);
		assertEquals(opAB.hashCode(), opBA.hashCode());
		assertSame(a, opAB.getX());
		assertSame(b, opAB.getY());
		assertFalse(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, c))
			|| opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(c, b))
			|| opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, c))
			|| opAB.equals("x"));
		PredictionContextCache.IdentityCommutativePredictionContextOperands opNull =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(null, null);
		assertEquals(opNull.hashCode(), opNull.hashCode());
	}

	@Test
	public void joinArraysArraySingletonAndGeneralAllBranches() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;
		PredictionContext p1 = full.getChild(10), p2 = full.getChild(20), p3 = full.getChild(30);
		PredictionContext p12 = PredictionContextCache.UNCACHED.join(p1, p2);
		PredictionContextCache cache = new PredictionContextCache();

		// Direct PredictionContext.join branches (same-ref, left/right wins, r0>r1, empty fast paths, Singleton+Array)
		assertSame(p1, PredictionContext.join(p1, p1));
		PredictionContext local5 = local.getChild(5);
		assertSame(local5, PredictionContext.join(full.getChild(5), local5));
		assertSame(local5, PredictionContext.join(local5, full.getChild(5)));
		assertEquals(5, PredictionContext.join(p1.getChild(5), p2.getChild(5)).getReturnState(0));
		assertEquals(PredictionContext.join(p1, p2), PredictionContext.join(p2, p1));
		assertTrue(PredictionContext.join(full, p1).hasEmpty() && PredictionContext.join(p1, full).hasEmpty());
		assertSame(local, PredictionContext.join(local, p1));
		assertSame(local, PredictionContext.join(p1, local));

		ArrayPredictionContext aOneL = arr(ps(full), rs(5));
		assertSame(aOneL, PredictionContext.join(aOneL, arr(ps(full), rs(5))));
		assertTrue(PredictionContext.join(aOneL, arr(ps(full.getChild(1)), rs(5))) instanceof SingletonPredictionContext);

		// joinArrayAndSingleton: len <= 4 and len > 4, insert at 0/mid/end, replace same & diff parent
		ArrayPredictionContext smallArr = makeArray(p1, 20, 40, 60);
		ArrayPredictionContext largeArr = makeArray(p1, 10, 20, 30, 40, 50, 60);
		for (int rNew : rs(5, 35, 75)) {
			SingletonPredictionContext single = sc(p2, rNew);
			for (ArrayPredictionContext target : new ArrayPredictionContext[] { smallArr, largeArr }) {
				PredictionContext u = PredictionContext.join(target, single);
				if (target == smallArr) {
					assertEquals(u, PredictionContext.join(single, target));
				}
				PredictionContext c = cache.join(target, single);
				assertEquals(u, c);
				assertSame(c, PredictionContext.join(target, single, cache));
			}
		}
		assertSame(smallArr, PredictionContextCache.UNCACHED.join(smallArr, sc(p1, 40)));
		SingletonPredictionContext diffP = sc(p2, 40);
		PredictionContext uRep = PredictionContextCache.UNCACHED.join(smallArr, diffP);
		assertArrayEquals(rs(20, 40, 60), ((ArrayPredictionContext) uRep).returnStates);
		PredictionContextCache repCache = new PredictionContextCache();
		PredictionContext cRep = repCache.join(smallArr, diffP);
		assertEquals(uRep, cRep);
		assertSame(cRep, PredictionContext.join(smallArr, diffP, repCache));

		// joinArrays lazy allocation: subsumption, merged-parent subsumption, disjoint, prevLeft true/false, tail, overlap
		ArrayPredictionContext sup = makeArray(p1, 10, 20, 30, 40), sub = makeArray(p1, 10, 30);
		assertSame(sup, PredictionContextCache.UNCACHED.join(sup, sub));
		assertSame(sup, PredictionContextCache.UNCACHED.join(sub, sup));

		ArrayPredictionContext supP = arr(ps(p12, p1), rs(10, 20)), subP = arr(ps(p1, p1), rs(10, 20));
		assertSame(supP, PredictionContextCache.UNCACHED.join(supP, subP));
		assertSame(supP, PredictionContextCache.UNCACHED.join(subP, supP));

		ArrayPredictionContext d0 = makeArray(p1, 10, 20), d1 = makeArray(p1, 30, 40);
		ArrayPredictionContext m01 = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(d0, d1);
		assertArrayEquals(rs(10, 20, 30, 40), m01.returnStates);
		assertEquals(m01, PredictionContextCache.UNCACHED.join(d1, d0));

		ArrayPredictionContext mLeft = makeArray(p1, 10, 20, 40), mRight = makeArray(p1, 10, 30, 40);
		assertArrayEquals(rs(10, 20, 30, 40), ((ArrayPredictionContext) PredictionContextCache.UNCACHED.join(mLeft, mRight)).returnStates);
		assertSame(cache.join(mLeft, mRight), cache.join(mRight, mLeft));
		assertArrayEquals(rs(1, 2, 3, 4),
			((ArrayPredictionContext) ArrayPredictionContext.joinArrays(makeArray(full, 2, 4), makeArray(full, 1, 3), cache)).returnStates);
		assertArrayEquals(rs(10, 20, 30),
			((ArrayPredictionContext) PredictionContextCache.UNCACHED.join(makeArray(p1, 20, 30), makeArray(p1, 10, 20))).returnStates);
		assertEquals(3, PredictionContext.join(makeArray(full, 1, 3), makeArray(full, 1, 4)).size());
		assertEquals(p12, ((ArrayPredictionContext) PredictionContextCache.UNCACHED.join(
			arr(ps(p1, p1), rs(10, 20)), arr(ps(p1, p2), rs(10, 20)))).parents[1]);
		assertNotNull(PredictionContext.join(makeArray(full, 1, 3), arr(ps(local, full), rs(1, 3))));

		// joinGeneral (via CustomPredCtx): 1x1 all branches + multi-element all branches
		PredictionContext arr12 = arr(ps(full, full), rs(10, 20));
		PredictionContext cArr = custom(ps(arr12), rs(5)), cP1 = custom(ps(p1), rs(5)), cP2 = custom(ps(p2), rs(5));
		assertSame(cArr, PredictionContext.join(cArr, cP1, cache));
		assertSame(cArr, PredictionContext.join(cP1, cArr, cache));
		assertEquals(2, PredictionContext.join(cP1, cP2, cache).getParent(0).size());
		PredictionContext cR3 = custom(ps(full), rs(3)), cR7 = custom(ps(full), rs(7));
		assertEquals(PredictionContext.join(cR3, cR7, cache), PredictionContext.join(cR7, cR3, cache));

		PredictionContext mLSub = custom(ps(arr12, p3, full), rs(1, 2, 4)), mRSub = custom(ps(p1, p3), rs(1, 2));
		assertSame(mLSub, PredictionContext.join(mLSub, mRSub, cache));
		assertSame(mLSub, PredictionContext.join(mRSub, mLSub, cache));

		PredictionContext mA = custom(ps(p1, full, p1, full), rs(2, 4, 6, 9)), mB = custom(ps(full, p2, full), rs(1, 6, 7));
		PredictionContext mergedAB = PredictionContext.join(mA, mB, cache);
		assertEquals(6, mergedAB.size());
		assertEquals(mergedAB, PredictionContext.join(mB, mA, cache));

		PredictionContext mergedSwap = PredictionContext.join(
			custom(ps(arr12, p1), rs(1, 2)), custom(ps(p1, arr12), rs(1, 2)), cache);
		assertEquals(arr12, mergedSwap.getParent(0));
		assertEquals(arr12, mergedSwap.getParent(1));
	}

	@Test
	public void getCachedContextIterativeMapInternerAndAtnPaths() {
		final PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;

		// 1. ConcurrentHashMap overload: empty, 500-frame chain, DAG, racing putIfAbsent/get
		ConcurrentHashMap<PredictionContext, PredictionContext> map = new ConcurrentHashMap<PredictionContext, PredictionContext>();
		assertSame(full, PredictionContext.getCachedContext(full, map, new PredictionContext.IdentityHashMap()));
		assertSame(local, PredictionContext.getCachedContextInternal(local, map));
		assertSame(full, PredictionContext.getCachedContextInternal(full, map));

		PredictionContext deep1 = chain(local, 1, 500);
		PredictionContext deep2 = chain(local, 1, 500);
		assertSame(PredictionContext.getCachedContextInternal(deep1, map),
			PredictionContext.getCachedContextInternal(deep2, map));

		PredictionContext sharedLeaf = sc(local, 55);
		PredictionContext arr1 = PredictionContext.join(sc(sharedLeaf, 10), sc(sharedLeaf, 20), PredictionContextCache.UNCACHED);
		PredictionContext arrTop = PredictionContext.join(sc(arr1, 100), sc(arr1, 200), PredictionContextCache.UNCACHED);
		assertSame(PredictionContext.getCachedContextInternal(arrTop, map),
			PredictionContext.getCachedContextInternal(arrTop, map));
		assertEquals(sc(arr1, 77), PredictionContext.getCachedContextInternal(sc(arr1, 77), new ConcurrentHashMap<PredictionContext, PredictionContext>()));
		assertEquals(sc(full, 42), PredictionContext.getCachedContextInternal(sc(full, 42), new ConcurrentHashMap<PredictionContext, PredictionContext>()));

		PredictionContext.IdentityHashMap idVis = new PredictionContext.IdentityHashMap();
		ConcurrentHashMap<PredictionContext, PredictionContext> map2 = new ConcurrentHashMap<PredictionContext, PredictionContext>();
		assertSame(PredictionContext.getCachedContext(arrTop, map2, idVis),
			PredictionContext.getCachedContext(arrTop, map2, idVis));
		assertEquals(2, PredictionContext.getCachedContext(
			arr(ps(sharedLeaf, sharedLeaf), rs(2, 3)),
			new ConcurrentHashMap<PredictionContext, PredictionContext>(), new PredictionContext.IdentityHashMap()).size());

		final PredictionContext canonical = full.getChild(1), doppel = full.getChild(1);
		ConcurrentMap<PredictionContext, PredictionContext> racing = new ConcurrentHashMap<PredictionContext, PredictionContext>() {
			@Override public PredictionContext get(Object key) { return key == doppel ? canonical : null; }
			@Override public PredictionContext putIfAbsent(PredictionContext key, PredictionContext value) { return key; }
		};
		assertNotNull(PredictionContext.getCachedContext(full.getChild(3), racing, new PredictionContext.IdentityHashMap()));
		assertSame(canonical, PredictionContext.getCachedContext(doppel.getChild(9), racing, new PredictionContext.IdentityHashMap()).getParent(0));

		// 2. ConcurrentContextInterner overload: >8 chain, Array termination, sharedVisited hits, diamond, custom subclasses
		ConcurrentContextInterner interner = new ConcurrentContextInterner(16);
		ContextIdentityMap visited = new ContextIdentityMap(16);
		PredictionContext chain14 = chain(full, 1, 14);
		assertSame(PredictionContext.getCachedContextInternal(chain14, interner, visited), interner.get(chain14));

		ArrayPredictionContext arrBase = arr(ps(full.getChild(1), full.getChild(2)), rs(1, 2));
		PredictionContext onArr = sc(sc(arrBase, 30), 31);
		assertEquals(onArr, PredictionContext.getCachedContextInternal(onArr, interner, visited));
		assertNotNull(PredictionContext.getCachedContextInternal(onArr, new ConcurrentContextInterner(16), null));
		assertSame(interner.get(arrBase), PredictionContext.getCachedContextInternal(
			arr(ps(sc(full, 1), sc(full, 2)), rs(1, 2)), interner, null));

		PredictionContext c41 = sc(full, 41);
		PredictionContext canon41 = PredictionContext.getCachedContextInternal(c41, interner, visited);
		assertSame(canon41, visited.get(c41));
		ContextIdentityMap vis2 = new ContextIdentityMap(16);
		PredictionContext c41Copy = sc(full, 41), c42 = sc(c41Copy, 42);
		PredictionContext canon42 = PredictionContext.getCachedContextInternal(c42, interner, vis2);
		assertSame(canon41, vis2.get(c41Copy));
		assertSame(canon42, vis2.get(c42));

		ContextIdentityMap vis3 = new ContextIdentityMap(16);
		PredictionContext c41Copy2 = sc(full, 41);
		assertEquals(sc(sc(c41Copy2, 99), 100),
			PredictionContext.getCachedContextInternal(sc(sc(c41Copy2, 99), 100), interner, vis3));
		assertSame(canon41, vis3.get(c41Copy2));

		SingletonPredictionContext d1 = sc(full, 11);
		ContextIdentityMap preVis = new ContextIdentityMap(8);
		preVis.put(d1, d1);
		assertEquals(sc(sc(d1, 12), 13),
			PredictionContext.getCachedContextInternal(sc(sc(d1, 12), 13), new ConcurrentContextInterner(16), preVis));

		PredictionContext sharedChild = sc(full, 21);
		ArrayPredictionContext diamond = arr(ps(sharedChild, sharedChild), rs(31, 32));
		assertEquals(diamond, PredictionContext.getCachedContextInternal(diamond, new ConcurrentContextInterner(16), null));

		ConcurrentContextInterner interner2 = new ConcurrentContextInterner(16);
		PredictionContext chainEmpty = chain(local, 10, 12);
		PredictionContext chainOverArr = chain(arr(ps(local, full), rs(201, 202)), 300, 10);
		PredictionContext wrapper1 = arr(
			ps(chainEmpty, sc(sc(((SingletonPredictionContext) chainEmpty).parent, 80), 81),
				chainOverArr, sc(arr(ps(local, full), rs(201, 202)), 400)),
			rs(1, 2, 3, 4));
		assertEquals(wrapper1, PredictionContext.getCachedContextInternal(wrapper1, interner2, new ContextIdentityMap(16)));

		PredictionContext wrapper2 = arr(ps(sc(sc(sc(local, 10), 90), 91), local), rs(5, 6));
		assertEquals(wrapper2, PredictionContext.getCachedContextInternal(wrapper2, interner2, new ContextIdentityMap(16)));

		final ConcurrentContextInterner cInt = new ConcurrentContextInterner(16);
		SingletonPredictionContext canon40 = sc(full, 40);
		cInt.intern(canon40);
		assertEquals(1, PredictionContext.getCachedContextInternal(custom(ps(canon40), rs(50)), cInt, new ContextIdentityMap(4)).size());
		final PredictionContext dup40 = sc(full, 40);
		assertSame(canon40, PredictionContext.getCachedContextInternal(custom(ps(dup40), rs(50)), cInt, null).getParent(0));
		expectThrows(ClassCastException.class,
			() -> PredictionContext.getCachedContextInternal(custom(ps(dup40, sc(full, 40)), rs(51, 52)), cInt, null));

		// 3. ATN.getCachedContext
		ATN atn = new ATN(ATNType.PARSER, 2);
		assertSame(full, atn.getCachedContext(full));
		assertSame(local, atn.getCachedContext(local, null));
		ContextIdentityMap sharedVis = new ContextIdentityMap(4);
		PredictionContext child2 = full.getChild(1).getChild(2);
		assertSame(atn.getCachedContext(child2, sharedVis), atn.getCachedContext(child2, sharedVis));
		assertSame(atn.getCachedContext(child2), atn.getCachedContext(child2));
	}

	@Test
	public void predictionContextCacheOversizedIdentityPairAndArrayEqualsVisitedBranches() throws Exception {
		// 1. PredictionContextCache L221 (isOversized: disabled, joinContexts oversized), L284/287 (joinEmptyCached),
		//    L780 (JoinContextMap shrink with usedSlots.length > INITIAL_SPARSE_TRACK vs <=), L894 (IdentityCommutative equals)
		PredictionContextCache disabled = PredictionContextCache.UNCACHED;
		assertFalse(disabled.isOversized(0));
		PredictionContextCache pcc = new PredictionContextCache();
		PredictionContext a = sc(PredictionContext.EMPTY_FULL, 1);
		PredictionContext b = sc(PredictionContext.EMPTY_FULL, 2);
		PredictionContext c = sc(PredictionContext.EMPTY_FULL, 3);
		// Grow joinContexts past INITIAL_CAPACITY & INITIAL_SPARSE_TRACK while keeping contexts small
		for (int i = 0; i < 40; i++) {
			for (int j = i + 1; j < 40; j++) {
				PredictionContext pi = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 100 + i);
				PredictionContext pj = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 200 + j);
				pcc.join(pi, pj);
			}
		}
		assertTrue(pcc.isOversized(16));
		pcc.clear(); // shrinks joinContexts and resets usedSlots when > INITIAL_SPARSE_TRACK (L780)!
		// Second shrink when usedSlots.length <= INITIAL_SPARSE_TRACK
		pcc.clear();

		// joinEmptyCached L284 & L287 with y == null / x == null / non-empty
		Class<?>[] jeSig = new Class<?>[] { PredictionContext.class, PredictionContext.class };
		PredictionContext joinedEmptyA = pcc.join(PredictionContext.EMPTY_FULL, a);
		assertNotNull(joinedEmptyA); // y != null && !y.hasEmpty()
		assertNotNull(pcc.join(a, PredictionContext.EMPTY_FULL)); // x != null && !x.hasEmpty()
		try {
			ReflectTestSupport.invoke(pcc, "joinEmptyCached", jeSig, PredictionContext.EMPTY_FULL, null);
			fail("expected NullPointerException when right context is null");
		}
		catch (NullPointerException expected) {
			assertSame(joinedEmptyA, pcc.join(PredictionContext.EMPTY_FULL, a));
		}
		try {
			ReflectTestSupport.invoke(pcc, "joinEmptyCached", jeSig, null, PredictionContext.EMPTY_FULL);
			fail("expected NullPointerException when left context is null");
		}
		catch (NullPointerException expected) {
			assertSame(joinedEmptyA, pcc.join(PredictionContext.EMPTY_FULL, a));
		}

		// L894: IdentityCommutativePredictionContextOperands.equals all combinations
		PredictionContextCache.IdentityCommutativePredictionContextOperands opAB =
			new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, b);
		assertTrue(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, b)));
		assertTrue(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, a)));
		assertFalse(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(a, c)));
		assertFalse(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(b, c)));
		assertFalse(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(c, b)));
		assertFalse(opAB.equals(new PredictionContextCache.IdentityCommutativePredictionContextOperands(c, a)));

		// 2. ArrayPredictionContext.equals L805 (all 4 branches of (vx==x && vy==y) || (vx==y && vy==x) in visited table!)
		//    Construct a deep shared DAG where the SAME pair (sub1, sub2) is visited in BOTH orders (sub1, sub2) and (sub2, sub1),
		//    plus colliding pairs sharing hash slots!
		PredictionContext sub1 = arr(ps(a, b), rs(10, 20));
		PredictionContext sub2 = arr(ps(a, b), rs(10, 20)); // equal, distinct identity!
		PredictionContext sub3 = arr(ps(a, c), rs(10, 30)); // distinct
		// Equal DAG visiting (sub1, sub2), then (sub1, sub2) again (vx==x && vy==y), then (sub2, sub1) (vx==y && vy==x)!
		ArrayPredictionContext leftDag = arr(ps(sub1, sub1, sub2, sub1), rs(1, 2, 3, 4));
		ArrayPredictionContext rightDag = arr(ps(sub2, sub2, sub1, sub2), rs(1, 2, 3, 4));
		assertTrue(leftDag.equals(rightDag));
		// Also probe mismatch pairs sharing one operand (vx==x && vy!=y, vx==y && vy!=x)
		ArrayPredictionContext mismatch1 = arr(ps(sub1, sub1, sub2), rs(1, 2, 3));
		ArrayPredictionContext mismatch2 = arr(ps(sub2, sub3, sub3), rs(1, 2, 3));
		assertFalse(mismatch1.equals(mismatch2));
	}
}
