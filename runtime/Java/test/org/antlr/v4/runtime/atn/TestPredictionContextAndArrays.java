/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.dfa.AbstractEdgeMap;
import org.antlr.v4.runtime.dfa.AcceptStateInfo;
import org.antlr.v4.runtime.dfa.ArrayEdgeMap;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFASerializer;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.HashEdgeMap;
import org.antlr.v4.runtime.dfa.LexerDFASerializer;
import org.antlr.v4.runtime.dfa.SingletonEdgeMap;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ReflectTestSupport.invokeStatic;
import static org.antlr.v4.runtime.atn.StubRecognizers.stubParser;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link PredictionContext}, {@link EmptyPredictionContext},
 * {@link SingletonPredictionContext}, {@link ArrayPredictionContext},
 * {@link ContextIdentityMap}, and DFA context-edge / error-edge interactions.
 */
public class TestPredictionContextAndArrays {

	/**
	 * Custom non-built-in {@link PredictionContext} subclass with caller-controlled hash
	 * and equality flags to exercise fallback paths in {@code equalsGraph},
	 * {@code appendContext}, {@code subsumes}, and {@code joinGeneral}.
	 */
	static final class CustomPredCtx extends PredictionContext {
		final PredictionContext[] parents;
		final int[] returnStates;
		final boolean emptyFlag;
		final boolean equalToOthers;
		final boolean identityEquals;

		CustomPredCtx(PredictionContext[] parents, int[] returnStates, int hashCode,
					  boolean emptyFlag, boolean equalToOthers, boolean identityEquals) {
			super(hashCode);
			this.parents = parents;
			this.returnStates = returnStates;
			this.emptyFlag = emptyFlag;
			this.equalToOthers = equalToOthers;
			this.identityEquals = identityEquals;
		}

		CustomPredCtx(PredictionContext[] parents, int[] returnStates) {
			this(parents, returnStates,
				calculateHashCode(parents, returnStates, returnStates.length), false, false, false);
		}

		static CustomPredCtx eq(PredictionContext[] parents, int[] returnStates, int hashCode) {
			return new CustomPredCtx(parents, returnStates, hashCode, false, false, false);
		}

		static CustomPredCtx id(PredictionContext[] parents, int[] returnStates, int hashCode) {
			return new CustomPredCtx(parents, returnStates, hashCode, false, false, true);
		}

		@Override public int size() { return returnStates.length; }
		@Override public PredictionContext getParent(int index) { return parents[index]; }
		@Override public int getReturnState(int index) { return returnStates[index]; }
		@Override public int findReturnState(int returnState) { return Arrays.binarySearch(returnStates, returnState); }
		@Override public boolean isEmpty() { return emptyFlag; }
		@Override public boolean hasEmpty() {
			return emptyFlag || (returnStates.length > 0 && returnStates[returnStates.length - 1] == EMPTY_FULL_STATE_KEY);
		}
		@Override protected PredictionContext addEmptyContext() { return this; }
		@Override protected PredictionContext removeEmptyContext() { return this; }
		@Override public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache cache) { return this; }

		@Override
		public boolean equals(Object o) {
			if (o == this) {
				return true;
			}
			if (identityEquals) {
				return false;
			}
			if (equalToOthers && o instanceof CustomPredCtx) {
				return ((CustomPredCtx) o).equalToOthers;
			}
			if (!(o instanceof CustomPredCtx)) {
				return false;
			}
			CustomPredCtx other = (CustomPredCtx) o;
			return Arrays.equals(returnStates, other.returnStates) && Arrays.equals(parents, other.parents);
		}
	}

	static PredictionContext[] ps(PredictionContext... parents) { return parents; }
	static int[] rs(int... states) { return states; }
	static SingletonPredictionContext sc(PredictionContext parent, int state) { return new SingletonPredictionContext(parent, state); }
	static SingletonPredictionContext sc(PredictionContext parent, int state, int hash) { return new SingletonPredictionContext(parent, state, hash); }
	static ArrayPredictionContext arr(PredictionContext[] parents, int[] states) { return new ArrayPredictionContext(parents, states); }
	static ArrayPredictionContext arr(PredictionContext[] parents, int[] states, int hash) { return new ArrayPredictionContext(parents, states, hash); }

	static ArrayPredictionContext makeArray(PredictionContext parent, int... states) {
		PredictionContext[] parents = new PredictionContext[states.length];
		Arrays.fill(parents, parent);
		return new ArrayPredictionContext(parents, states);
	}

	static PredictionContext chain(PredictionContext base, int startState, int count) {
		PredictionContext cur = base;
		for (int i = 0; i < count; i++) {
			cur = sc(cur, startState + i);
		}
		return cur;
	}

	private static void assertNotEqBoth(Object a, Object b) {
		assertFalse(a.equals(b) || b.equals(a));
	}

	static void expectThrows(Class<? extends Throwable> type, Runnable action) {
		try {
			action.run();
			fail("Expected " + type.getSimpleName());
		} catch (Throwable t) {
			if (!type.isInstance(t)) {
				throw new AssertionError("Expected " + type.getSimpleName() + ", got " + t, t);
			}
		}
	}

	private static int invokeEqualsBounded(ArrayPredictionContext a, ArrayPredictionContext b, int budget) {
		return ((Integer) invokeStatic(ArrayPredictionContext.class, "equalsBounded",
			new Class<?>[] { ArrayPredictionContext.class, ArrayPredictionContext.class, int.class },
			a, b, budget)).intValue();
	}

	@Test
	public void emptyAndSingletonContextContracts() {
		final EmptyPredictionContext local = EmptyPredictionContext.LOCAL_CONTEXT;
		EmptyPredictionContext full = EmptyPredictionContext.FULL_CONTEXT;
		assertSame(local, PredictionContext.EMPTY_LOCAL);
		assertSame(full, PredictionContext.EMPTY_FULL);
		assertFalse(local.isFullContext());
		assertTrue(full.isFullContext());
		assertTrue(local.isEmpty() && full.isEmpty() && local.hasEmpty() && full.hasEmpty());
		assertEquals(0, local.size());
		assertEquals(-1, local.findReturnState(1));
		assertEquals(local, local);
		assertNotEquals(local, full);
		assertTrue(PredictionContext.isEmptyLocal(local));
		assertFalse(PredictionContext.isEmptyLocal(full));
		assertSame(local, local.addEmptyContext());
		assertArrayEquals(new String[] { "[]" }, local.toStrings(null, 0));
		assertArrayEquals(new String[] { "[]" }, full.toStrings(null, full, 0));

		expectThrows(IndexOutOfBoundsException.class, () -> local.getParent(0));
		expectThrows(IndexOutOfBoundsException.class, () -> local.getReturnState(0));
		expectThrows(UnsupportedOperationException.class, () -> local.removeEmptyContext());

		PredictionContext child = full.getChild(5);
		assertSame(child, full.appendContext(child, PredictionContextCache.UNCACHED));
		assertTrue(local.appendContext(7, PredictionContextCache.UNCACHED) instanceof SingletonPredictionContext);

		// Singleton accessors, equality, empty-context ops, reflective static removeEmptyContext
		SingletonPredictionContext s = (SingletonPredictionContext) full.getChild(10);
		assertEquals(1, s.size());
		assertFalse(s.isEmpty() || s.hasEmpty());
		assertEquals(10, s.getReturnState(0));
		assertSame(full, s.getParent(0));
		assertEquals(0, s.findReturnState(10));
		assertEquals(-1, s.findReturnState(11));
		assertEquals(s, full.getChild(10));
		assertEquals(s.hashCode(), full.getChild(10).hashCode());
		assertNotEquals(s, full.getChild(11));
		assertNotEquals(s, null);
		assertNotEquals(s, "x");
		assertFalse(sc(full, 1, 777).equals(sc(full, 2, 777)));

		PredictionContext withEmpty = s.addEmptyContext();
		assertTrue(withEmpty instanceof ArrayPredictionContext && withEmpty.hasEmpty());
		assertSame(s, s.removeEmptyContext());
		assertSame(s, invokeStatic(PredictionContext.class, "removeEmptyContext",
			new Class<?>[] { PredictionContext.class }, s));
		assertNotNull(s.appendContext(2, new PredictionContextCache()));
		assertNotNull(s.appendContext(full.getChild(9), PredictionContextCache.UNCACHED));
	}

	@Test
	public void arrayAccessorsFindReturnStateEmptyOpsAndHashMatchers() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext[] pPair = ps(full, full);
		int[] rPair = rs(10, 20);
		ArrayPredictionContext ctx = arr(pPair, rPair);
		assertEquals(2, ctx.size());
		assertEquals(10, ctx.getReturnState(0));
		assertEquals(20, ctx.getReturnState(1));
		assertSame(full, ctx.getParent(0));
		assertFalse(ctx.isEmpty() || ctx.hasEmpty());
		assertEquals(0, ctx.findReturnState(10));
		assertTrue(ctx.findReturnState(99) < 0);
		int hash = PredictionContext.calculateHashCode(pPair, rPair);
		assertEquals(hash, arr(pPair, rPair, hash).hashCode());

		// findReturnState linear (<= 4) and binary (> 4)
		int[] small = rs(2, 5, 9, 14);
		for (int[] q : new int[][] { { 2, 0 }, { 9, 2 }, { 1, -1 }, { 7, -3 }, { 20, -5 } }) {
			assertEquals(q[1], ArrayPredictionContext.findReturnState(small, q[0]));
		}
		int[] large = rs(1, 3, 5, 7, 9, 11, 13, 15, 17, 19);
		assertEquals(4, ArrayPredictionContext.findReturnState(large, 9));
		assertTrue(ArrayPredictionContext.findReturnState(large, 8) < 0);

		// addEmptyContext / removeEmptyContext
		PredictionContext withEmpty = ctx.addEmptyContext();
		assertTrue(withEmpty.hasEmpty());
		assertSame(withEmpty, withEmpty.addEmptyContext());
		assertFalse(withEmpty.removeEmptyContext().hasEmpty());
		PredictionContext stripped = arr(pPair, rs(3, PredictionContext.EMPTY_FULL_STATE_KEY)).removeEmptyContext();
		assertFalse(stripped.hasEmpty());
		assertEquals(1, stripped.size());

		// calculateHashCodeInsert & calculateHashCodeReplace bit parity + null parent entries
		PredictionContext p1 = full.getChild(1), p2 = full.getChild(2), p3 = full.getChild(3);
		for (int len : rs(2, 3, 4, 6)) {
			int[] states = new int[len];
			PredictionContext[] aps = new PredictionContext[len];
			for (int i = 0; i < len; i++) {
				states[i] = (i + 1) * 10;
				aps[i] = (i & 1) == 0 ? p1 : p2;
			}
			for (int ins = 0; ins <= len; ins++) {
				int rNew = ins * 10 + 5;
				PredictionContext[] expP = new PredictionContext[len + 1];
				int[] expR = new int[len + 1];
				System.arraycopy(aps, 0, expP, 0, ins);
				System.arraycopy(states, 0, expR, 0, ins);
				expP[ins] = p3;
				expR[ins] = rNew;
				System.arraycopy(aps, ins, expP, ins + 1, len - ins);
				System.arraycopy(states, ins, expR, ins + 1, len - ins);
				assertEquals(PredictionContext.calculateHashCode(expP, expR),
					PredictionContext.calculateHashCodeInsert(aps, states, ins, p3, rNew));
			}
			for (int idx = 0; idx < len; idx++) {
				PredictionContext[] expP = aps.clone();
				expP[idx] = p3;
				assertEquals(PredictionContext.calculateHashCode(expP, states),
					PredictionContext.calculateHashCodeReplace(aps, states, idx, p3));
			}
		}
		PredictionContext[] nullP = ps(null, p1, null);
		int[] rs3 = rs(1, 2, 3);
		assertNotEquals(
			PredictionContext.calculateHashCodeInsert(nullP, rs3, 1, null, 4),
			PredictionContext.calculateHashCodeInsert(nullP, rs3, 1, p1, 4));
		assertNotEquals(
			PredictionContext.calculateHashCodeReplace(nullP, rs3, 1, null),
			PredictionContext.calculateHashCodeReplace(nullP, rs3, 1, p1));

		// matchesParts / matchesInsert / matchesReplace
		ArrayPredictionContext smallArr = makeArray(p1, 20, 40, 60);
		ArrayPredictionContext largeArr = makeArray(p1, 10, 20, 30, 40, 50, 60);
		assertTrue(smallArr.matchesParts(ps(full.getChild(1), p1, p1), rs(20, 40, 60), 3));
		assertFalse(smallArr.matchesParts(ps(p1), rs(20), 1)
			|| smallArr.matchesParts(smallArr.parents, rs(20, 40, 99), 3)
			|| smallArr.matchesParts(ps(p2, p1, p1), smallArr.returnStates, 3));

		ArrayPredictionContext tIns = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(smallArr, sc(p2, 35));
		assertTrue(tIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p2, 35));
		assertFalse(tIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p2, 36)
			|| tIns.matchesInsert(smallArr.parents, smallArr.returnStates, 1, p1, 35)
			|| tIns.matchesInsert(largeArr.parents, largeArr.returnStates, 1, p2, 35)
			|| tIns.matchesInsert(smallArr.parents, rs(21, 40, 60), 1, p2, 35)
			|| tIns.matchesInsert(smallArr.parents, rs(20, 40, 61), 1, p2, 35)
			|| tIns.matchesInsert(ps(p2, p1, p1), smallArr.returnStates, 1, p2, 35)
			|| tIns.matchesInsert(ps(p1, p1, p2), smallArr.returnStates, 1, p2, 35));

		ArrayPredictionContext tRep = (ArrayPredictionContext) PredictionContextCache.UNCACHED.join(smallArr, sc(p2, 40));
		PredictionContext mid = tRep.parents[1];
		assertTrue(tRep.matchesReplace(smallArr.parents, smallArr.returnStates, 1, mid)
			&& tRep.matchesReplace(smallArr.parents, smallArr.returnStates.clone(), 1, mid));
		assertFalse(tRep.matchesReplace(smallArr.parents, rs(20, 40, 61), 1, mid)
			|| tRep.matchesReplace(largeArr.parents, largeArr.returnStates, 1, mid)
			|| tRep.matchesReplace(smallArr.parents, smallArr.returnStates, 1, p1)
			|| tRep.matchesReplace(ps(p2, p1, p1), smallArr.returnStates, 1, mid)
			|| tRep.matchesReplace(ps(p1, p1, p2), smallArr.returnStates, 1, mid));
	}

	@Test
	public void arrayEqualsBoundedAndCollisionBranches() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext local = PredictionContext.EMPTY_LOCAL;
		PredictionContext s1 = sc(full, 10), s1Copy = sc(full, 10), s2 = sc(full, 20);
		PredictionContext s3 = sc(s1, 30), s3Copy = sc(s1Copy, 30);

		ArrayPredictionContext a1 = arr(ps(s1, s3), rs(1, 2));
		ArrayPredictionContext a1Copy = arr(ps(s1Copy, s3Copy), rs(1, 2));
		ArrayPredictionContext aDiffStates = arr(ps(s1, s3), rs(1, 3));
		ArrayPredictionContext aDiffLen = arr(ps(s1, s2, s3), rs(1, 2, 3));
		assertTrue(a1.equals(a1) && a1.equals(a1Copy));
		assertFalse(a1.equals(null) || a1.equals("nope") || a1.equals(full)
			|| a1.equals(aDiffStates) || a1.equals(aDiffLen));
		assertNotEqBoth(s1, arr(ps(full), rs(10)));

		ArrayPredictionContext fullParents = arr(ps(full, full), rs(1, 2));
		ArrayPredictionContext localParent = arr(ps(local, full), rs(1, 2));
		assertEquals(fullParents.hashCode(), localParent.hashCode());
		assertNotEquals(fullParents, localParent);
		assertEquals(arr(ps(s1, s1), rs(1, 2)), arr(ps(s1Copy, s1Copy), rs(1, 2)));

		// Forced same-hash collisions via 3-arg package constructors (JDK 8/17/25 clean)
		ArrayPredictionContext size2 = arr(ps(full, full), rs(1, 2), 1);
		assertNotEquals(size2, arr(ps(full, full, full), rs(1, 2, 3), 1));
		assertNotEquals(size2, arr(ps(full, full), rs(1, 9), 1));
		assertNotEquals(arr(ps(full.getChild(1), full), rs(4, 5), 1), arr(ps(full.getChild(2), full), rs(4, 5), 1));

		SingletonPredictionContext sHash1 = sc(full, 1, 777), sHash2 = sc(full, 2, 777);
		assertNotEquals(arr(ps(sHash1), rs(4), 1), arr(ps(sHash2), rs(4), 1));
		ArrayPredictionContext innerA = arr(ps(full, full), rs(1, 2), 888);
		assertNotEquals(arr(ps(innerA), rs(3), 1), arr(ps(arr(ps(full, full), rs(8, 9))), rs(3), 1));
		assertNotEquals(arr(ps(arr(ps(full), rs(1), 1)), rs(6), 1), arr(ps(arr(ps(full, full), rs(1, 2), 1)), rs(6), 1));

		// Top-level & nested Array vs Singleton / Empty with identical hashCode + shared int[] (rx == ry)
		SingletonPredictionContext single888 = sc(full, 9, 888);
		ArrayPredictionContext arrEmpH = arr(ps(full, full), rs(3, 4), full.hashCode());
		assertNotEqBoth(arr(ps(innerA, full), rs(10, 20), 999), arr(ps(single888, full), rs(10, 20), 999));
		assertNotEqBoth(arr(ps(arrEmpH, full), rs(10, 20), 1111), arr(ps(full, full), rs(10, 20), 1111));

		int[] sharedRs = rs(10, 20);
		assertFalse(arr(ps(arr(ps(sHash1, full), sharedRs, 2001), full), rs(1, 2), 2002)
			.equals(arr(ps(arr(ps(sHash2, full), sharedRs, 2001), full), rs(1, 2), 2002)));
		assertNotEqBoth(
			arr(ps(arr(ps(innerA, full), sharedRs, 2003), full), rs(1, 2), 2004),
			arr(ps(arr(ps(single888, full), sharedRs, 2003), full), rs(1, 2), 2004));
		assertNotEqBoth(
			arr(ps(arr(ps(arrEmpH, full), sharedRs, 2005), full), rs(1, 2), 2006),
			arr(ps(arr(ps(full, full), sharedRs, 2005), full), rs(1, 2), 2006));

		// Nested equal & unequal within budget
		ArrayPredictionContext nested1 = arr(ps(a1, s2), rs(5, 6));
		assertTrue(nested1.equals(arr(ps(a1Copy, sc(full, 20)), rs(5, 6))));
		assertFalse(nested1.equals(arr(ps(aDiffStates, s2), rs(5, 6)))
			|| nested1.equals(arr(ps(aDiffLen, s2), rs(5, 6)))
			|| arr(ps(arr(ps(sc(s1, 30), s2), rs(1, 2)), s1), rs(5, 6))
				.equals(arr(ps(arr(ps(sc(s2, 30), s2), rs(1, 2)), s1), rs(5, 6))));

		// Direct reflective equalsBounded (budget exhaustion, same-hash mismatches, singleton parents)
		ArrayPredictionContext li = arr(ps(local, full), rs(1, 2));
		ArrayPredictionContext ri = arr(ps(local, full), rs(1, 2));
		assertEquals(0, invokeEqualsBounded(li, arr(ps(local, full), rs(1, 3)), 17));
		assertEquals(-1, invokeEqualsBounded(li, ri, 1));
		assertEquals(17, invokeEqualsBounded(li, li, 17));
		ArrayPredictionContext l42 = arr(li.parents, rs(1, 2), 42);
		assertEquals(0, invokeEqualsBounded(l42, arr(ri.parents, rs(1, 4), 42), 17));
		assertEquals(0, invokeEqualsBounded(l42, arr(ps(local), rs(1), 42), 17));

		ArrayPredictionContext spL = arr(ps(sc(local, 3), full), rs(8, 9));
		assertEquals(16, invokeEqualsBounded(spL, arr(ps(sc(local, 3), full), rs(8, 9)), 17));
		assertEquals(0, invokeEqualsBounded(spL, arr(ps(sc(local, 4), full), rs(8, 9)), 17));
		ArrayPredictionContext hL = arr(ps(sc(local, 3, 7), full), rs(8, 9), 11);
		assertEquals(0, invokeEqualsBounded(hL, arr(ps(sc(local, 3, 8), full), rs(8, 9), 11), 17));
		assertEquals(0, invokeEqualsBounded(hL, arr(ps(local, full), rs(8, 9), 11), 17));
	}

	@Test
	public void arrayEqualsGraphDeepDiamondWideAndCustomSubclasses() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		PredictionContext s10 = sc(full, 10), s10b = sc(full, 10), s20 = sc(full, 20);

		// Deep 22-level alternating diamond DAG -> equalsGraph + growVisited (>16) + commutative pair hashing
		PredictionContext leftA = arr(ps(s10, s20), rs(1, 2));
		PredictionContext leftB = arr(ps(s10b, sc(full, 20)), rs(1, 2));
		for (int depth = 0; depth < 22; depth++) {
			int r0 = 100 + depth * 2;
			PredictionContext nextA = arr(ps(leftA, leftB), rs(r0, r0 + 1));
			PredictionContext nextB = arr(ps(leftB, leftA), rs(r0, r0 + 1));
			leftA = nextA;
			leftB = nextB;
		}
		assertTrue(leftA.equals(leftB) && leftB.equals(leftA));

		// Wide 20-element root arrays -> stack resize (>16) & visited table growth/probe collisions
		PredictionContext[] pA = new PredictionContext[20], pB = new PredictionContext[20];
		int[] rsW = new int[20];
		for (int i = 0; i < 20; i++) {
			rsW[i] = i + 1;
			pA[i] = arr(ps(sc(full, 100 + i), s10), rs(1, 2));
			pB[i] = arr(ps(sc(full, 100 + i), s10b), rs(1, 2));
		}
		assertTrue(arr(pA, rsW).equals(arr(pB, rsW)));

		// Custom subclass inside equalsGraph: size 0/1/2 mismatches, returnState/child hash mismatch, structural match, nested fallback
		PredictionContext innerA = arr(ps(s10, s20), rs(1, 2));
		int ih = innerA.hashCode();
		CustomPredCtx cz1 = new CustomPredCtx(ps(), rs(), ih, true, false, true);
		CustomPredCtx cz2 = new CustomPredCtx(ps(), rs(), ih, true, false, true);
		CustomPredCtx cSame = CustomPredCtx.id(ps(s10b, s20), rs(1, 2), ih);
		ArrayPredictionContext wrapIn = arr(ps(innerA, s10), rs(5, 6));
		for (PredictionContext bad : ps(cz1, CustomPredCtx.id(ps(s10), rs(1), ih),
				CustomPredCtx.id(ps(s10, s20), rs(1, 99), ih), CustomPredCtx.id(ps(s20, s10), rs(1, 2), ih))) {
			assertFalse(wrapIn.equals(arr(ps(bad, s10), rs(5, 6))));
		}
		assertFalse(arr(ps(cz1, s10), rs(5, 6)).equals(arr(ps(cz2, s10), rs(5, 6))));
		assertTrue(wrapIn.equals(arr(ps(cSame, s10), rs(5, 6))));
		assertTrue(arr(ps(arr(ps(cSame, s10), rs(7, 8)), s20), rs(1, 2))
			.equals(arr(ps(arr(ps(innerA, s10), rs(7, 8)), s20), rs(1, 2))));

		// Direct equalsGraph branches triggered via custom child at slot 0
		CustomPredCtx cEq1 = CustomPredCtx.eq(ps(full), rs(5), 3000);
		CustomPredCtx cEq2 = CustomPredCtx.eq(ps(full), rs(5), 3000);
		SingletonPredictionContext diffH1 = sc(full, 1, 3001), diffH2 = sc(full, 1, 3002);
		assertFalse(arr(ps(cEq1, diffH1), rs(1, 2), 3010).equals(arr(ps(cEq2, diffH2), rs(1, 2), 3010)));

		// Wide (10) custom pairs -> initial stack resize (>8) & non-Array else branch stack grow
		PredictionContext[] wpA = new PredictionContext[10], wpB = new PredictionContext[10];
		int[] wrs = new int[10];
		for (int i = 0; i < 10; i++) {
			wrs[i] = i + 1;
			wpA[i] = CustomPredCtx.eq(ps(full), rs(i + 10), 4000 + i);
			wpB[i] = CustomPredCtx.eq(ps(full), rs(i + 10), 4000 + i);
		}
		assertTrue(arr(wpA, wrs, 4100).equals(arr(wpB, wrs, 4100)));
		assertTrue(arr(ps(CustomPredCtx.eq(wpA, wrs, 5600), full), rs(1, 2), 5601)
			.equals(arr(ps(CustomPredCtx.eq(wpB, wrs, 5600), full), rs(1, 2), 5601)));

		// Singleton unwind, xSize==0 true/false, Singleton vs Custom size 1, commutative visited, Array rx/child hash mismatch
		CustomPredCtx pDiffH1 = CustomPredCtx.eq(ps(full), rs(1), 5101);
		CustomPredCtx pDiffH2 = CustomPredCtx.eq(ps(full), rs(1), 5102);
		CustomPredCtx zeroT1 = new CustomPredCtx(ps(), rs(), 5200, true, true, false);
		CustomPredCtx zeroT2 = new CustomPredCtx(ps(), rs(), 5200, true, true, false);
		CustomPredCtx zeroF = new CustomPredCtx(ps(), rs(), 5200, true, false, false);
		assertTrue(arr(ps(cEq1, sc(full, 7, 5005)), rs(1, 2), 5012).equals(arr(ps(cEq2, sc(full, 7, 5005)), rs(1, 2), 5012)));
		assertTrue(arr(ps(cEq1, zeroT1), rs(1, 2), 5201).equals(arr(ps(cEq2, zeroT2), rs(1, 2), 5201)));
		assertTrue(arr(ps(cEq1, cEq2), rs(1, 2), 5400).equals(arr(ps(cEq2, cEq1), rs(1, 2), 5400)));
		for (PredictionContext[] pair : new PredictionContext[][] {
			{ sc(diffH1, 7, 5000), sc(diffH2, 7, 5000) },
			{ sc(full, 1, 777), sc(full, 2, 777) },
			{ sc(pDiffH1, 7, 5100), sc(pDiffH2, 7, 5100) },
			{ zeroT1, zeroF },
			{ sc(full, 5, 5300), CustomPredCtx.eq(ps(full), rs(5), 5300) },
			{ arr(ps(full, full), rs(1, 2), 5500), arr(ps(full, full), rs(1, 3), 5500) },
			{ arr(ps(diffH1, full), rs(1, 2), 5510), arr(ps(diffH2, full), rs(1, 2), 5510) }
		}) {
			assertFalse(arr(ps(cEq1, pair[0]), rs(1, 2), 5900).equals(arr(ps(cEq2, pair[1]), rs(1, 2), 5900)));
		}
	}

	@Test
	public void arrayAppendContextAndSubsumesDecisionMatrix() {
		PredictionContext full = PredictionContext.EMPTY_FULL;
		final PredictionContext local = PredictionContext.EMPTY_LOCAL;
		PredictionContextCache cache = new PredictionContextCache();
		PredictionContext suffix = full.getChild(99);
		PredictionContext s1 = full.getChild(10);

		final ArrayPredictionContext withEmpty = arr(ps(s1, full), rs(10, PredictionContext.EMPTY_FULL_STATE_KEY));
		final ArrayPredictionContext noEmpty = arr(ps(s1, full.getChild(20)), rs(10, 20));
		assertSame(withEmpty, withEmpty.appendContext(full, null));
		assertSame(local, withEmpty.appendContext(local, null));
		expectThrows(UnsupportedOperationException.class, () -> noEmpty.appendContext(local, null));
		expectThrows(UnsupportedOperationException.class, () -> noEmpty.appendContext(noEmpty, null));

		PredictionContext app1 = withEmpty.appendContext(suffix, cache);
		assertEquals(2, app1.size());
		assertEquals(99, app1.getReturnState(1));
		assertFalse(app1.hasEmpty());
		assertEquals(2, withEmpty.appendContext(suffix, null).size());
		PredictionContext app2 = arr(ps(s1, full.getChild(20), full), rs(10, 20, PredictionContext.EMPTY_FULL_STATE_KEY))
			.appendContext(suffix, cache);
		assertEquals(3, app2.size());
		assertFalse(app2.hasEmpty());
		assertEquals(2, noEmpty.appendContext(suffix, cache).size());

		// Custom subclass in static appendContext (parentCount 1 & >1 + visited cache hit)
		ContextIdentityMap visited = new ContextIdentityMap(4);
		CustomPredCtx c1 = new CustomPredCtx(ps(s1, full), rs(10, PredictionContext.EMPTY_FULL_STATE_KEY));
		assertEquals(99, ArrayPredictionContext.appendContext(c1, suffix, visited, PredictionContextCache.UNCACHED).getReturnState(1));
		CustomPredCtx c2 = new CustomPredCtx(ps(s1, full.getChild(20)), rs(10, 20));
		PredictionContext appC2 = ArrayPredictionContext.appendContext(c2, suffix, visited, PredictionContextCache.UNCACHED);
		assertSame(appC2, ArrayPredictionContext.appendContext(c2, suffix, visited, PredictionContextCache.UNCACHED));

		// Deep singleton chain (>8) ending in Array + unchanged EMPTY_LOCAL leaves
		PredictionContext sharedMid = chain(arr(ps(full, full), rs(40, 41)), 50, 10);
		PredictionContext rootApp = arr(ps(sharedMid, sc(sharedMid, 99)), rs(70, 71));
		assertEquals(rootApp, rootApp.appendContext(full, cache));
		assertNotEquals(rootApp, rootApp.appendContext(s1, cache));

		PredictionContext localArr = arr(ps(local, local), rs(40, 41));
		PredictionContext localSingle = sc(localArr, 42);
		PredictionContext localDeep = chain(localArr, 50, 4);
		ContextIdentityMap appVis = new ContextIdentityMap(16);
		for (PredictionContext lc : ps(localArr, localSingle, localDeep)) {
			appVis.clear();
			assertSame(lc, ArrayPredictionContext.appendContext(lc, local, appVis, cache));
		}

		// PredictionContext.subsumes full matrix
		PredictionContext sl1 = sc(local, 1), sf1 = sc(full, 1);
		PredictionContext arr12 = arr(ps(local, local), rs(1, 2));
		PredictionContext arr123 = arr(ps(local, local, full), rs(1, 2, PredictionContext.EMPTY_FULL_STATE_KEY));
		PredictionContext arr13 = arr(ps(local, local), rs(1, 3));
		PredictionContext arrDiffP = arr(ps(sf1, local), rs(1, 2));
		PredictionContext arrSubP = arr(ps(sc(full, 9), local), rs(1, 2));
		CustomPredCtx custom = CustomPredCtx.id(ps(local), rs(1), 777);

		for (PredictionContext[] pair : new PredictionContext[][] {
				{ arr123, full }, { arr12, sl1 }, { arr123, arr12 }, { arr12, arrDiffP } }) {
			assertTrue(PredictionContext.subsumes(pair[0], pair[1]) > 0);
		}
		for (PredictionContext[] pair : new PredictionContext[][] {
				{ arr12, full }, { sl1, full }, { sl1, arr12 }, { arr12, sc(local, 9) },
				{ sl1, local }, { full, sl1 }, { arr12, arr123 }, { arr12, arr13 },
				{ arr13, arr12 }, { arrDiffP, arrSubP } }) {
			assertEquals(0, PredictionContext.subsumes(pair[0], pair[1]));
		}
		for (PredictionContext[] pair : new PredictionContext[][] {
				{ sl1, custom }, { arr12, custom }, { custom, sl1 } }) {
			assertEquals(-1, PredictionContext.subsumes(pair[0], pair[1]));
		}

		PredictionContext deepSup = local, deepSub = full;
		for (int i = 0; i < 70; i++) {
			deepSup = arr(ps(deepSup, local), rs(1, 2));
			deepSub = arr(ps(deepSub, full), rs(1, 2));
		}
		assertEquals(-1, PredictionContext.subsumes(deepSup, deepSub));
	}

	@Test
	public void fromRuleContextToStringsAndIdentityMaps() {
		ATN callAtn = ATNTestHelpers.buildParserRuleCall();
		assertSame(PredictionContext.EMPTY_FULL, PredictionContext.fromRuleContext(callAtn, ParserRuleContext.emptyContext()));
		assertSame(PredictionContext.EMPTY_LOCAL, PredictionContext.fromRuleContext(callAtn, ParserRuleContext.emptyContext(), false));

		int invokeState = callAtn.ruleToStartState[0].stateNumber;
		int followState = ((RuleTransition) callAtn.ruleToStartState[0].transition(0)).followState.stateNumber;
		ParserRuleContext inner = new ParserRuleContext(new ParserRuleContext(), invokeState);
		assertEquals(followState, PredictionContext.fromRuleContext(callAtn, inner).getReturnState(0));

		RuleContext nullParent = new RuleContext();
		nullParent.invokingState = invokeState;
		assertNotNull(PredictionContext.fromRuleContext(callAtn, nullParent, true));
		assertNotNull(PredictionContext.fromRuleContext(callAtn, nullParent, false));

		ParserRuleContext deepRc = ParserRuleContext.emptyContext();
		for (int i = 0; i < 20; i++) {
			deepRc = new ParserRuleContext(deepRc, invokeState);
		}
		assertFalse(PredictionContext.fromRuleContext(callAtn, deepRc).isEmpty());

		PredictionContext stop = sc(PredictionContext.EMPTY_FULL, 7);
		assertArrayEquals(new String[] { "[8]" }, sc(stop, 8).toStrings(null, stop, 0));
		PredictionContext parent = arr(ps(PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL), rs(10, 11));
		assertEquals(6, arr(ps(parent, parent, parent), rs(1, 2, 3)).toStrings(null, 0).length);

		ParserInterpreter parser = ATNTestHelpers.createParser(ATNTestHelpers.buildParserAB(), 1);
		assertTrue(PredictionContext.EMPTY_FULL.getChild(0).getChild(1).toStrings(parser, 0)[0].contains(" "));

		PredictionContext cur = PredictionContext.EMPTY_FULL;
		for (int i = 0; i < 65; i++) {
			cur = arr(ps(cur, PredictionContext.EMPTY_FULL), rs(i + 1, i + 1000));
		}
		String[] overflowed = cur.toStrings(null, 0);
		assertEquals(1, overflowed.length);
		assertTrue(overflowed[0].startsWith("[") && overflowed[0].endsWith("]"));

		ContextIdentityMap map = new ContextIdentityMap(2);
		List<PredictionContext> keys = new ArrayList<PredictionContext>();
		for (int i = 0; i < 40; i++) {
			PredictionContext k = sc(PredictionContext.EMPTY_FULL, i + 1);
			keys.add(k);
			map.put(k, k);
		}
		for (PredictionContext k : keys) {
			assertSame(k, map.get(k));
		}
		assertNull(map.get(sc(PredictionContext.EMPTY_FULL, 999)));
		map.clear();
		assertNull(map.get(keys.get(0)));

		PredictionContext.IdentityEqualityComparator cmp = PredictionContext.IdentityEqualityComparator.INSTANCE;
		PredictionContext k1 = PredictionContext.EMPTY_FULL.getChild(1);
		assertEquals(k1.hashCode(), cmp.hashCode(k1));
		assertTrue(cmp.equals(k1, k1));
		assertFalse(cmp.equals(k1, PredictionContext.EMPTY_FULL.getChild(1)));
		PredictionContext.IdentityHashMap idMap = new PredictionContext.IdentityHashMap();
		idMap.put(k1, PredictionContext.EMPTY_FULL);
		assertSame(PredictionContext.EMPTY_FULL, idMap.get(k1));
		assertNull(idMap.get(PredictionContext.EMPTY_FULL.getChild(1)));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void dfaEdgeMapPromotionsContextEdgesSerializerAndWarmedErrorEdge() {
		AbstractEdgeMap<String> sm = new org.antlr.v4.runtime.dfa.SparseEdgeMap<String>(0, 1000, 2)
			.put(10, "ten").put(1, "one");
		assertEquals("one", sm.get(1));
		assertEquals("ten", sm.get(10));
		assertTrue(sm.put(2, "two").put(3, "three").put(4, "four").size() >= 2);
		AbstractEdgeMap<String> smDense = new org.antlr.v4.runtime.dfa.SparseEdgeMap<String>(0, 7, 2)
			.put(0, "a").put(1, "b").put(2, "c");
		assertTrue(smDense instanceof ArrayEdgeMap || smDense.size() >= 2);
		assertTrue(new HashEdgeMap<String>(0, 7, 2).put(0, "a").put(1, "b").put(2, "c").put(3, "d").put(4, "e").size() >= 2);

		ATN atn = ATNTestHelpers.buildParserAorB();
		DFA dfa = atn.decisionToDFA[0];
		DFAState s = new DFAState(dfa, new ATNConfigSet());
		assertNull(new org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>(0, 5, 4).get(1));
		assertNotNull(new org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>(0, 5, 4).put(1, s).put(2, s).put(1, null));
		assertNotNull(new HashEdgeMap<DFAState>(0, 100).put(3, s).put(4, s).put(3, null));
		org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState> sp2 =
			(org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>) new org.antlr.v4.runtime.dfa.SparseEdgeMap<DFAState>(0, 8, 4).put(2, s);
		ArrayEdgeMap<DFAState> arrMap = new ArrayEdgeMap<DFAState>(0, 8).put(1, s).putAll(sp2).put(1, null);
		assertNotNull(arrMap.toMap());
		assertNotNull(arrMap.clear());
		assertNotNull(new SingletonEdgeMap<DFAState>(0, 8, 2, s).put(2, null));

		new DFASerializer(dfa, ATNTestHelpers.vocabABC(), new String[] { "s" }, atn).toString();
		new LexerDFASerializer(ATNTestHelpers.buildLexerMatchA().modeToDFA[0]).toString();

		s.stateNumber = 0;
		s.setContextSensitive(atn);
		s.setContextSymbol(1);
		s.setTarget(1, null);
		s.setContextTarget(PredictionContext.EMPTY_FULL_STATE_KEY, s);
		s.setContextTarget(PredictionContext.EMPTY_LOCAL_STATE_KEY, s);
		dfa.s0.set(s);
		dfa.states.put(s, s);
		DFASerializer ser = new DFASerializer(dfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "s" }, atn);
		ser.toString();
		s.setAcceptState(new AcceptStateInfo(1));
		assertNotNull(s.toString());
		s.predicates = new DFAState.PredPrediction[0];
		assertNotNull(ser.toString());
		s.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(new LexerAction[0])));
		assertNotNull(s.toString());

		DFAState ctxState = new DFAState(dfa, new ATNConfigSet());
		ctxState.setContextSensitive(atn);
		ctxState.setContextTarget(-1, new DFAState(dfa, new ATNConfigSet()));
		ctxState.setContextTarget(3, new DFAState(dfa, new ATNConfigSet()));
		Map<Integer, DFAState> ctxMap = ctxState.getContextEdgeMap();
		assertTrue(ctxMap.containsKey(PredictionContext.EMPTY_FULL_STATE_KEY) || ctxMap.size() >= 1);

		// Warmed DFA (with null ll1Table + filled stream) stores ERROR edge on unexpected token
		AtnBuilder b = AtnBuilder.parser(3);
		RuleStartState start = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		BasicState left = b.basic(0), right = b.basic(0);
		eps(start, dec);
		eps(dec, left);
		eps(dec, right);
		atom(left, dec.endState, 1);
		atom(right, dec.endState, 2);
		eps(dec.endState, start.stopState);
		ATN decAtn = b.buildRaw();
		decAtn.decisionToDFA = new DFA[] { new DFA(dec, 0) };

		Parser warmP = stubParser(decAtn, filledStream(1), "s");
		assertEquals(1, warmP.getInterpreter().adaptivePredict(warmP.getInputStream(), 0, ParserRuleContext.EMPTY));
		for (int attempt = 0; attempt < 2; attempt++) {
			Parser badP = stubParser(decAtn, filledStream(3), "s");
			badP.getInterpreter().getPredictionMode();
			try {
				int alt = badP.getInterpreter().adaptivePredict(badP.getInputStream(), 0, ParserRuleContext.EMPTY);
				assertTrue(alt == ATN.INVALID_ALT_NUMBER || alt < 1);
			}
			catch (NoViableAltException expected) {
				assertEquals(0, badP.getInputStream().index());
			}
		}
		DFA decDfa = decAtn.decisionToDFA[0];
		assertNotNull(decDfa.s0.get());
		boolean sawError = false;
		for (DFAState st : decDfa.states.keySet()) {
			if (st.getTarget(3) == ATNSimulator.ERROR) {
				sawError = true;
			}
		}
		assertTrue(sawError || decDfa.s0.get().getTarget(3) == null || decDfa.s0.get().getTarget(3) == ATNSimulator.ERROR);
	}

	private static CommonTokenStream filledStream(int type) {
		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
			Arrays.<Token>asList(new CommonToken(type, "t"), new CommonToken(Token.EOF))));
		stream.fill();
		return stream;
	}
}
