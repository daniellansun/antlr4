/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 1 coverage tests for {@link PredictionContext},
 * {@link ArrayPredictionContext}, and {@link SingletonPredictionContext},
 * covering {@code joinGeneral}, hash helpers with null entries, DAG caching,
 * {@code toStrings} stop/bit-width boundaries, bounded &amp; graph structural
 * equality, and hash-collision edges.
 */
public class TestCovIter1RuntimeAtnPredContext {

	/**
	 * Custom {@link PredictionContext} subclass (neither Singleton nor Array nor Empty)
	 * to exercise {@link PredictionContext#joinGeneral}, {@code getCachedContextVisitedMissed}
	 * non-Array fallback, and {@link ArrayPredictionContext#equalsGraph} non-Array loops.
	 */
	private static final class CustomPredCtx extends PredictionContext {
		final PredictionContext[] parents;
		final int[] returnStates;
		final boolean emptyFlag;
		final boolean equalToOthers;

		CustomPredCtx(PredictionContext[] parents, int[] returnStates, int hashCode,
					  boolean emptyFlag, boolean equalToOthers) {
			super(hashCode);
			this.parents = parents;
			this.returnStates = returnStates;
			this.emptyFlag = emptyFlag;
			this.equalToOthers = equalToOthers;
		}

		CustomPredCtx(PredictionContext[] parents, int[] returnStates) {
			this(parents, returnStates,
				calculateHashCode(parents, returnStates, returnStates.length), false, false);
		}

		@Override
		public int size() {
			return returnStates.length;
		}

		@Override
		public PredictionContext getParent(int index) {
			return parents[index];
		}

		@Override
		public int getReturnState(int index) {
			return returnStates[index];
		}

		@Override
		public int findReturnState(int returnState) {
			for (int i = 0; i < returnStates.length; i++) {
				if (returnStates[i] == returnState) {
					return i;
				}
			}
			return -1;
		}

		@Override
		public boolean isEmpty() {
			return emptyFlag;
		}

		@Override
		public boolean hasEmpty() {
			return emptyFlag;
		}

		@Override
		public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) {
			return this;
		}

		@Override
		protected PredictionContext addEmptyContext() {
			return this;
		}

		@Override
		protected PredictionContext removeEmptyContext() {
			return this;
		}

		@Override
		public boolean equals(Object o) {
			if (o == this) {
				return true;
			}
			if (equalToOthers && o instanceof CustomPredCtx) {
				return ((CustomPredCtx) o).equalToOthers;
			}
			if (!(o instanceof CustomPredCtx)) {
				return false;
			}
			CustomPredCtx other = (CustomPredCtx) o;
			if (returnStates.length != other.returnStates.length) {
				return false;
			}
			for (int i = 0; i < returnStates.length; i++) {
				if (returnStates[i] != other.returnStates[i] || !parents[i].equals(other.parents[i])) {
					return false;
				}
			}
			return true;
		}
	}

	@Test
	public void testJoinGeneralSingleAndMultiElementAllBranches() {
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext eFull = PredictionContext.EMPTY_FULL;
		PredictionContext p1 = new SingletonPredictionContext(eFull, 10);
		PredictionContext p2 = new SingletonPredictionContext(eFull, 20);
		PredictionContext p3 = new SingletonPredictionContext(eFull, 30);
		PredictionContext arr12 = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 10, 20 });

		// 1. size==1 && size==1, r0 == r1:
		//    a) merged == p0 -> returns context0
		CustomPredCtx c1_arr = new CustomPredCtx(new PredictionContext[] { arr12 }, new int[] { 5 });
		CustomPredCtx c1_p1 = new CustomPredCtx(new PredictionContext[] { p1 }, new int[] { 5 });
		assertSame(c1_arr, PredictionContext.join(c1_arr, c1_p1, cache));

		//    b) merged == p1 -> returns context1
		assertSame(c1_arr, PredictionContext.join(c1_p1, c1_arr, cache));

		//    c) merged != p0 && merged != p1 -> returns getAsCachedSingleton(merged, r0)
		CustomPredCtx c1_p2 = new CustomPredCtx(new PredictionContext[] { p2 }, new int[] { 5 });
		PredictionContext joinedSameR = PredictionContext.join(c1_p1, c1_p2, cache);
		assertEquals(1, joinedSameR.size());
		assertEquals(5, joinedSameR.getReturnState(0));
		assertEquals(2, joinedSameR.getParent(0).size());

		// 2. size==1 && size==1, r0 < r1 and r0 > r1
		CustomPredCtx c1_r3 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 3 });
		CustomPredCtx c1_r7 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 7 });
		PredictionContext pairAsc = PredictionContext.join(c1_r3, c1_r7, cache);
		assertEquals(2, pairAsc.size());
		assertEquals(3, pairAsc.getReturnState(0));
		assertEquals(7, pairAsc.getReturnState(1));
		PredictionContext pairDesc = PredictionContext.join(c1_r7, c1_r3, cache);
		assertEquals(pairAsc, pairDesc);

		// 3. Multi-element joinGeneral:
		//    a) Equal return states with lp == rp and lp != rp, canReturnLeft == true
		CustomPredCtx mLeftSub = new CustomPredCtx(
			new PredictionContext[] { arr12, p3, eFull }, new int[] { 1, 2, 4 });
		CustomPredCtx mRightSub = new CustomPredCtx(
			new PredictionContext[] { p1, p3 }, new int[] { 1, 2 });
		assertSame(mLeftSub, PredictionContext.join(mLeftSub, mRightSub, cache));

		//    b) canReturnRight == true (right is superset, left has fewer elements, hits right tail loop)
		assertSame(mLeftSub, PredictionContext.join(mRightSub, mLeftSub, cache));

		//    c) Interleaved r0 < r1, r0 > r1, equal r with lp != rp where merged != lp && merged != rp,
		//       left tail loop, and producing a newly merged ArrayPredictionContext
		CustomPredCtx mA = new CustomPredCtx(
			new PredictionContext[] { p1, eFull, p1, eFull }, new int[] { 2, 4, 6, 9 });
		CustomPredCtx mB = new CustomPredCtx(
			new PredictionContext[] { eFull, p2, eFull }, new int[] { 1, 6, 7 });
		PredictionContext mergedAB = PredictionContext.join(mA, mB, cache);
		assertEquals(6, mergedAB.size());
		assertEquals(1, mergedAB.getReturnState(0));
		assertEquals(2, mergedAB.getReturnState(1));
		assertEquals(4, mergedAB.getReturnState(2));
		assertEquals(6, mergedAB.getReturnState(3));
		assertEquals(7, mergedAB.getReturnState(4));
		assertEquals(9, mergedAB.getReturnState(5));

		//    d) Right tail loop when merged creates new array (mB vs mA where mA has higher tail)
		PredictionContext mergedBA = PredictionContext.join(mB, mA, cache);
		assertEquals(mergedAB, mergedBA);

		//    e) Equal return states where merged == lp on slot 0 (canReturnLeft stays true, canReturnRight false)
		//       then merged == rp on slot 1 (canReturnLeft becomes false too) -> allocates new array
		CustomPredCtx mSwap1 = new CustomPredCtx(new PredictionContext[] { arr12, p1 }, new int[] { 1, 2 });
		CustomPredCtx mSwap2 = new CustomPredCtx(new PredictionContext[] { p1, arr12 }, new int[] { 1, 2 });
		PredictionContext mergedSwap = PredictionContext.join(mSwap1, mSwap2, cache);
		assertEquals(2, mergedSwap.size());
		assertEquals(arr12, mergedSwap.getParent(0));
		assertEquals(arr12, mergedSwap.getParent(1));
	}

	@Test
	public void testCalculateHashCodeNullParentsAndGetCachedContextPaths() {
		// 1. calculateHashCodeInsert and calculateHashCodeReplace with null parent entries (L144-171)
		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext[] parentsWithNull = new PredictionContext[] { null, p1, null };
		int[] rs = new int[] { 1, 2, 3 };
		int hInsNullSp = PredictionContext.calculateHashCodeInsert(parentsWithNull, rs, 1, null, 4);
		int hInsNonNull = PredictionContext.calculateHashCodeInsert(parentsWithNull, rs, 1, p1, 4);
		assertNotEquals(hInsNullSp, hInsNonNull);
		int hRepNull = PredictionContext.calculateHashCodeReplace(parentsWithNull, rs, 1, null);
		int hRepNonNull = PredictionContext.calculateHashCodeReplace(parentsWithNull, rs, 1, p1);
		assertNotEquals(hRepNull, hRepNonNull);

		// 2. getCachedContextInternal: singleton chain leading to ArrayPredictionContext
		//    with sharedVisited == null and sharedVisited != null (L661)
		ConcurrentContextInterner interner = new ConcurrentContextInterner(16);
		PredictionContext arr = new ArrayPredictionContext(
			new PredictionContext[] { PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL },
			new int[] { 1, 2 });
		SingletonPredictionContext sMid = new SingletonPredictionContext(arr, 3);
		SingletonPredictionContext sTop = new SingletonPredictionContext(sMid, 4);
		PredictionContext cNullVisited = PredictionContext.getCachedContextInternal(sTop, interner, null);
		assertNotNull(cNullVisited);

		// Fresh interner with sharedVisited != null
		ConcurrentContextInterner interner2 = new ConcurrentContextInterner(16);
		ContextIdentityMap visited = new ContextIdentityMap(8);
		PredictionContext cWithVisited = PredictionContext.getCachedContextInternal(sTop, interner2, visited);
		assertEquals(cNullVisited, cWithVisited);

		// 3. Singleton chain where sharedVisited already contains grandparent `next` (L676-678)
		ConcurrentContextInterner interner3 = new ConcurrentContextInterner(16);
		SingletonPredictionContext d1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 11);
		SingletonPredictionContext d2 = new SingletonPredictionContext(d1, 12);
		SingletonPredictionContext d3 = new SingletonPredictionContext(d2, 13);
		ContextIdentityMap preVisited = new ContextIdentityMap(8);
		preVisited.put(d1, d1);
		PredictionContext cachedD3 = PredictionContext.getCachedContextInternal(d3, interner3, preVisited);
		assertEquals(d3, cachedD3);

		// 4. DAG with shared parent in ArrayPredictionContext hits visited.get(context) != null (L717-718)
		ConcurrentContextInterner interner4 = new ConcurrentContextInterner(16);
		PredictionContext sharedChild = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 21);
		ArrayPredictionContext diamond = new ArrayPredictionContext(
			new PredictionContext[] { sharedChild, sharedChild }, new int[] { 31, 32 });
		PredictionContext cachedDiamond = PredictionContext.getCachedContextInternal(diamond, interner4, null);
		assertEquals(diamond, cachedDiamond);

		// 5. Custom non-Array PredictionContext in getCachedContextVisitedMissed (L816-845):
		//    a) size==1 whose parent is replaced by canonical instance from interner -> updates via L840
		ConcurrentContextInterner interner5 = new ConcurrentContextInterner(16);
		SingletonPredictionContext canonP = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 40);
		interner5.intern(canonP);
		SingletonPredictionContext dupP1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 40);
		CustomPredCtx customSize1 = new CustomPredCtx(new PredictionContext[] { dupP1 }, new int[] { 50 });
		PredictionContext updated1 = PredictionContext.getCachedContextInternal(customSize1, interner5, null);
		assertEquals(1, updated1.size());
		assertSame(canonP, updated1.getParent(0));

		//    b) size==2 where both parents change -> exercises L819 (changed==true) & L820 (!changed==false)
		SingletonPredictionContext dupP2 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 40);
		CustomPredCtx customSize2 = new CustomPredCtx(
			new PredictionContext[] { dupP1, dupP2 }, new int[] { 51, 52 });
		try {
			PredictionContext.getCachedContextInternal(customSize2, interner5, null);
			fail("Expected ClassCastException for non-Array multi-parent updated context");
		}
		catch (ClassCastException expected) {
			// L843 assumes multi-parent changed context is ArrayPredictionContext.
		}
	}

	@Test
	public void testToStringsStopContextAnd64BitPermutationOverflow() {
		// 1. p == stop (L895)
		PredictionContext stop = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 7);
		PredictionContext top = new SingletonPredictionContext(stop, 8);
		String[] stopped = top.toStrings(null, stop, 0);
		assertEquals(1, stopped.length);
		assertEquals("[8]", stopped[0]);

		// 2. 64-deep chain of 2-element ArrayPredictionContext -> offset + bits > 63 (L902-905)
		PredictionContext cur = PredictionContext.EMPTY_FULL;
		for (int i = 0; i < 65; i++) {
			cur = new ArrayPredictionContext(
				new PredictionContext[] { cur, PredictionContext.EMPTY_FULL },
				new int[] { i + 1, i + 1000 });
		}
		String[] overflowed = cur.toStrings(null, 0);
		assertEquals(1, overflowed.length);
		assertTrue(overflowed[0].startsWith("["));
		assertTrue(overflowed[0].endsWith("]"));
	}

	@Test
	public void testSingletonAndArrayEqualsCollisionBoundedAndGraphPaths() {
		PredictionContext eFull = PredictionContext.EMPTY_FULL;

		// 1. SingletonPredictionContext.equals L97-98: same hashCode, different returnState
		SingletonPredictionContext sHash1 = new SingletonPredictionContext(eFull, 1, 777);
		SingletonPredictionContext sHash2 = new SingletonPredictionContext(eFull, 2, 777);
		assertFalse(sHash1.equals(sHash2));

		// 2. ArrayPredictionContext.equals top-level L335-337 (Array vs Empty / Singleton with same hash)
		ArrayPredictionContext innerArr = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 1, 2 }, 888);
		SingletonPredictionContext singleSameHash = new SingletonPredictionContext(eFull, 9, 888);
		ArrayPredictionContext wrapArr = new ArrayPredictionContext(
			new PredictionContext[] { innerArr, eFull }, new int[] { 10, 20 }, 999);
		ArrayPredictionContext wrapSingle = new ArrayPredictionContext(
			new PredictionContext[] { singleSameHash, eFull }, new int[] { 10, 20 }, 999);
		assertFalse(wrapArr.equals(wrapSingle));
		assertFalse(wrapSingle.equals(wrapArr));

		// Empty with matching hash via custom child matching EMPTY_FULL.hashCode()
		int emptyHash = eFull.hashCode();
		ArrayPredictionContext arrEmptyHash = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 3, 4 }, emptyHash);
		ArrayPredictionContext wrapEmptyA = new ArrayPredictionContext(
			new PredictionContext[] { arrEmptyHash, eFull }, new int[] { 10, 20 }, 1111);
		ArrayPredictionContext wrapEmptyB = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 10, 20 }, 1111);
		assertFalse(wrapEmptyA.equals(wrapEmptyB));
		assertFalse(wrapEmptyB.equals(wrapEmptyA));

		// 3. equalsBounded L368 (rx == ry shared int[]), L393-394 (singleton same hash diff returnState),
		//    L415-417 (Array vs Singleton / Empty inside equalsBounded), L408/L410 (nested budget==0)
		int[] sharedRs = new int[] { 10, 20 };
		ArrayPredictionContext nestedS1 = new ArrayPredictionContext(
			new PredictionContext[] { sHash1, eFull }, sharedRs, 2001);
		ArrayPredictionContext nestedS2 = new ArrayPredictionContext(
			new PredictionContext[] { sHash2, eFull }, sharedRs, 2001);
		ArrayPredictionContext outerS1 = new ArrayPredictionContext(
			new PredictionContext[] { nestedS1, eFull }, new int[] { 1, 2 }, 2002);
		ArrayPredictionContext outerS2 = new ArrayPredictionContext(
			new PredictionContext[] { nestedS2, eFull }, new int[] { 1, 2 }, 2002);
		assertFalse(outerS1.equals(outerS2));

		// Inside equalsBounded: Array vs Singleton & Array vs Empty (L415-417)
		ArrayPredictionContext nestedMixA = new ArrayPredictionContext(
			new PredictionContext[] { innerArr, eFull }, sharedRs, 2003);
		ArrayPredictionContext nestedMixB = new ArrayPredictionContext(
			new PredictionContext[] { singleSameHash, eFull }, sharedRs, 2003);
		ArrayPredictionContext outerMixA = new ArrayPredictionContext(
			new PredictionContext[] { nestedMixA, eFull }, new int[] { 1, 2 }, 2004);
		ArrayPredictionContext outerMixB = new ArrayPredictionContext(
			new PredictionContext[] { nestedMixB, eFull }, new int[] { 1, 2 }, 2004);
		assertFalse(outerMixA.equals(outerMixB));
		assertFalse(outerMixB.equals(outerMixA));

		ArrayPredictionContext nestedEmpA = new ArrayPredictionContext(
			new PredictionContext[] { arrEmptyHash, eFull }, sharedRs, 2005);
		ArrayPredictionContext nestedEmpB = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, sharedRs, 2005);
		ArrayPredictionContext outerEmpA = new ArrayPredictionContext(
			new PredictionContext[] { nestedEmpA, eFull }, new int[] { 1, 2 }, 2006);
		ArrayPredictionContext outerEmpB = new ArrayPredictionContext(
			new PredictionContext[] { nestedEmpB, eFull }, new int[] { 1, 2 }, 2006);
		assertFalse(outerEmpA.equals(outerEmpB));
		assertFalse(outerEmpB.equals(outerEmpA));

		// 4. equalsGraph coverage (trigger via custom non-Array child at slot 0 so equals() enters equalsGraph immediately!):
		//    a) L660-661 (initial loop a.hashCode() != b.hashCode())
		CustomPredCtx cEq1 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 5 }, 3000, false, false);
		CustomPredCtx cEq2 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 5 }, 3000, false, false);
		SingletonPredictionContext diffH1 = new SingletonPredictionContext(eFull, 1, 3001);
		SingletonPredictionContext diffH2 = new SingletonPredictionContext(eFull, 1, 3002);
		ArrayPredictionContext gDiffHashA = new ArrayPredictionContext(
			new PredictionContext[] { cEq1, diffH1 }, new int[] { 1, 2 }, 3010);
		ArrayPredictionContext gDiffHashB = new ArrayPredictionContext(
			new PredictionContext[] { cEq2, diffH2 }, new int[] { 1, 2 }, 3010);
		assertFalse(gDiffHashA.equals(gDiffHashB));

		//    b) L663-664 (initial loop stack resize > 8 differing pairs)
		int wide = 10;
		PredictionContext[] wpA = new PredictionContext[wide];
		PredictionContext[] wpB = new PredictionContext[wide];
		int[] wrs = new int[wide];
		for (int i = 0; i < wide; i++) {
			wrs[i] = i + 1;
			wpA[i] = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { i + 10 }, 4000 + i, false, false);
			wpB[i] = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { i + 10 }, 4000 + i, false, false);
		}
		ArrayPredictionContext gWideA = new ArrayPredictionContext(wpA, wrs, 4100);
		ArrayPredictionContext gWideB = new ArrayPredictionContext(wpB, wrs, 4100);
		assertTrue(gWideA.equals(gWideB));

		//    c) equalsGraph singleton unwind: L680-681 (hash mismatch after step 1), L685-686 (returnState mismatch),
		//       L690-693 (x == y break), L697-698 (post-unwind hash mismatch)
		SingletonPredictionContext sChain1 = new SingletonPredictionContext(diffH1, 7, 5000);
		SingletonPredictionContext sChain2 = new SingletonPredictionContext(diffH2, 7, 5000);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, sChain1 }, new int[] { 1, 2 }, 5010)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, sChain2 }, new int[] { 1, 2 }, 5010)));

		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, sHash1 }, new int[] { 1, 2 }, 5011)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, sHash2 }, new int[] { 1, 2 }, 5011)));

		SingletonPredictionContext sSameParent1 = new SingletonPredictionContext(eFull, 7, 5005);
		SingletonPredictionContext sSameParent2 = new SingletonPredictionContext(eFull, 7, 5005);
		assertTrue(new ArrayPredictionContext(new PredictionContext[] { cEq1, sSameParent1 }, new int[] { 1, 2 }, 5012)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, sSameParent2 }, new int[] { 1, 2 }, 5012)));

		// Post-unwind hash mismatch (L697-698): singleton parents are non-singletons with different hashCodes
		CustomPredCtx pDiffH1 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 1 }, 5101, false, false);
		CustomPredCtx pDiffH2 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 1 }, 5102, false, false);
		SingletonPredictionContext sPost1 = new SingletonPredictionContext(pDiffH1, 7, 5100);
		SingletonPredictionContext sPost2 = new SingletonPredictionContext(pDiffH2, 7, 5100);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, sPost1 }, new int[] { 1, 2 }, 5013)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, sPost2 }, new int[] { 1, 2 }, 5013)));

		//    d) L701-705 (xSize == 0 equal true & false) and L710-711 (Singleton vs Custom size==1 same hash)
		CustomPredCtx zeroTrue1 = new CustomPredCtx(new PredictionContext[0], new int[0], 5200, true, true);
		CustomPredCtx zeroTrue2 = new CustomPredCtx(new PredictionContext[0], new int[0], 5200, true, true);
		assertTrue(new ArrayPredictionContext(new PredictionContext[] { cEq1, zeroTrue1 }, new int[] { 1, 2 }, 5201)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, zeroTrue2 }, new int[] { 1, 2 }, 5201)));
		CustomPredCtx zeroFalse = new CustomPredCtx(new PredictionContext[0], new int[0], 5200, true, false);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, zeroTrue1 }, new int[] { 1, 2 }, 5202)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, zeroFalse }, new int[] { 1, 2 }, 5202)));

		SingletonPredictionContext single5300 = new SingletonPredictionContext(eFull, 5, 5300);
		CustomPredCtx custom5300 = new CustomPredCtx(new PredictionContext[] { eFull }, new int[] { 5 }, 5300, false, false);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, single5300 }, new int[] { 1, 2 }, 5301)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, custom5300 }, new int[] { 1, 2 }, 5301)));

		//    e) L734 commutative visited hit (vx == y && vy == x)
		ArrayPredictionContext commA = new ArrayPredictionContext(
			new PredictionContext[] { cEq1, cEq2 }, new int[] { 1, 2 }, 5400);
		ArrayPredictionContext commB = new ArrayPredictionContext(
			new PredictionContext[] { cEq2, cEq1 }, new int[] { 1, 2 }, 5400);
		assertTrue(commA.equals(commB));

		//    f) L752-753 (rx[i] != ry[i]) and L758-759 (cx.hashCode() != cy.hashCode()) inside ArrayPredictionContext branch of equalsGraph
		ArrayPredictionContext subR1 = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 1, 2 }, 5500);
		ArrayPredictionContext subR2 = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 1, 3 }, 5500);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, subR1 }, new int[] { 1, 2 }, 5501)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, subR2 }, new int[] { 1, 2 }, 5501)));

		ArrayPredictionContext subH1 = new ArrayPredictionContext(
			new PredictionContext[] { diffH1, eFull }, new int[] { 1, 2 }, 5510);
		ArrayPredictionContext subH2 = new ArrayPredictionContext(
			new PredictionContext[] { diffH2, eFull }, new int[] { 1, 2 }, 5510);
		assertFalse(new ArrayPredictionContext(new PredictionContext[] { cEq1, subH1 }, new int[] { 1, 2 }, 5511)
			.equals(new ArrayPredictionContext(new PredictionContext[] { cEq2, subH2 }, new int[] { 1, 2 }, 5511)));

		//    g) L780-781 (stack grow in non-Array else branch of equalsGraph)
		CustomPredCtx wideCustomA = new CustomPredCtx(wpA, wrs, 5600, false, false);
		CustomPredCtx wideCustomB = new CustomPredCtx(wpB, wrs, 5600, false, false);
		assertTrue(new ArrayPredictionContext(new PredictionContext[] { wideCustomA, eFull }, new int[] { 1, 2 }, 5601)
			.equals(new ArrayPredictionContext(new PredictionContext[] { wideCustomB, eFull }, new int[] { 1, 2 }, 5601)));
	}

	@Test
	public void testArrayJoinArraysPrevLeftFalseAndAppendContextHasEmpty() {
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext eFull = PredictionContext.EMPTY_FULL;

		// 1. joinArrays L583-584 prevLeft == false:
		//    a1 starts with smaller returnState 1 (so canReturnLeft becomes false, prevLeft=false),
		//    then a0 has returnState 2 < a1's 3 (so canReturnRight also becomes false -> copies prefix from p1/r1!).
		ArrayPredictionContext a0 = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 2, 4 });
		ArrayPredictionContext a1 = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 1, 3 });
		PredictionContext joined = ArrayPredictionContext.joinArrays(a0, a1, cache);
		assertEquals(4, joined.size());
		assertEquals(1, joined.getReturnState(0));
		assertEquals(2, joined.getReturnState(1));
		assertEquals(3, joined.getReturnState(2));
		assertEquals(4, joined.getReturnState(3));

		// 2. ArrayPredictionContext.appendContext with hasEmpty() == true and false (L214)
		ArrayPredictionContext withEmpty = new ArrayPredictionContext(
			new PredictionContext[] { eFull, eFull }, new int[] { 5, PredictionContext.EMPTY_FULL_STATE_KEY });
		PredictionContext suffix = new SingletonPredictionContext(eFull, 99);
		PredictionContext appWithEmpty = withEmpty.appendContext(suffix, cache);
		assertNotNull(appWithEmpty);
		assertFalse(appWithEmpty.hasEmpty());

		PredictionContext appNoEmpty = a0.appendContext(suffix, cache);
		assertEquals(2, appNoEmpty.size());
	}
}
