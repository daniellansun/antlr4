/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Token;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted correctness and branch-coverage tests for {@link IntervalSetOps} and
 * {@link IntervalSet#intersects(IntSet)}, {@link IntervalSet#containsAll(IntSet)},
 * {@link IntervalSet#addAll(IntSet)}, {@link IntervalSet#subtract(IntSet)},
 * {@link IntervalSet#and(IntSet)}, and {@link IntervalSet#remove(int)}.
 */
public class TestIntervalSetOpsAndContains {

	private static IntervalSet readonlyOf(int... pairs) {
		IntervalSet s = new IntervalSet();
		for (int i = 0; i < pairs.length; i += 2) {
			s.add(pairs[i], pairs[i + 1]);
		}
		s.setReadonly(true);
		return s;
	}

	private static final class CustomIntSet implements IntSet {
		private final List<Integer> values;

		CustomIntSet(Integer... vals) {
			this.values = Arrays.asList(vals);
		}

		@Override public void add(int el) { throw new UnsupportedOperationException(); }
		@Override public IntSet addAll(IntSet set) { throw new UnsupportedOperationException(); }
		@Override public IntSet and(IntSet a) { throw new UnsupportedOperationException(); }
		@Override public IntSet complement(IntSet elements) { throw new UnsupportedOperationException(); }
		@Override public IntSet or(IntSet a) { throw new UnsupportedOperationException(); }
		@Override public IntSet subtract(IntSet a) { throw new UnsupportedOperationException(); }
		@Override public int size() { return values.size(); }
		@Override public boolean isNil() { return values.isEmpty(); }
		@Override public boolean contains(int el) { return values.contains(el); }
		@Override public void remove(int el) { throw new UnsupportedOperationException(); }
		@Override public int getSingleElement() { return values.size() == 1 ? values.get(0) : Token.INVALID_TYPE; }
		@Override public List<Integer> toList() { return values; }
	}

	private static final class IntervalSetSubclass extends IntervalSet {
		int addRangeCalls;

		@Override
		protected void add(Interval addition) {
			addRangeCalls++;
			super.add(addition);
		}
	}

	@Test
	public void testIntersectsFastBitsAsciiMaskGallopingAndCustomIntSet() {
		IntervalSet empty = new IntervalSet();
		IntervalSet fbSmall = readonlyOf(1, 3, 10, 12);
		IntervalSet fbOverlap = readonlyOf(12, 15, 300, 305);
		IntervalSet fbDisjoint = readonlyOf(4, 9, 20, 25);

		// Null / empty guards
		assertFalse(empty.intersects(null));
		assertFalse(empty.intersects(fbSmall));
		assertFalse(fbSmall.intersects(null));
		assertFalse(fbSmall.intersects(empty));
		assertFalse(IntervalSetOps.intersects(null, fbSmall));
		assertFalse(IntervalSetOps.intersects(fbSmall, null));

		// Self fast path (fastBits and asciiMask and mutable)
		assertTrue(fbSmall.intersects(fbSmall));
		IntervalSet asciiUnicodeA = readonlyOf('a', 'c', 0x4E00, 0x4E10);
		IntervalSet asciiUnicodeB = readonlyOf('c', 'f', 0x5000, 0x5010);
		IntervalSet asciiUnicodeDisjointAsciiOverlapUni = readonlyOf('x', 'z', 0x4E05, 0x4E20);
		IntervalSet asciiUnicodeFullyDisjoint = readonlyOf('x', 'z', 0x6000, 0x6010);
		assertTrue(asciiUnicodeA.intersects(asciiUnicodeA));
		assertTrue(asciiUnicodeA.intersects(asciiUnicodeB));
		assertTrue(asciiUnicodeA.intersects(asciiUnicodeDisjointAsciiOverlapUni));
		assertFalse(asciiUnicodeA.intersects(asciiUnicodeFullyDisjoint));

		// fastBits x fastBits (overlap and disjoint)
		assertTrue(fbSmall.intersects(fbOverlap));
		assertFalse(fbSmall.intersects(fbDisjoint));

		// Skewed sizes triggering advanceGallop in both directions (a >> b and b >> a)
		IntervalSet huge = new IntervalSet();
		for (int i = 0; i < 64; i++) {
			int base = 1000 + i * 20;
			huge.add(base, base + 5);
		}
		IntervalSet probeHitEnd = IntervalSet.of(1000 + 60 * 20 + 2);
		IntervalSet probeMissMid = IntervalSet.of(1000 + 30 * 20 + 10);
		IntervalSet probeMissAfter = IntervalSet.of(1000 + 100 * 20);
		IntervalSet probeHitFirst = IntervalSet.of(1000);
		assertTrue(huge.intersects(probeHitEnd));
		assertTrue(probeHitEnd.intersects(huge));
		assertFalse(huge.intersects(probeMissMid));
		assertFalse(probeMissMid.intersects(huge));
		assertFalse(huge.intersects(probeMissAfter));
		assertFalse(probeMissAfter.intersects(huge));
		assertTrue(huge.intersects(probeHitFirst));

		// Degenerate/null interval resilience in intersectsIntervals & advanceGallop -> linearAdvance
		IntervalSet degenerateA = new IntervalSet();
		degenerateA.intervals.add(null);
		degenerateA.intervals.add(new Interval(10, 5));
		for (int i = 0; i < 20; i++) {
			degenerateA.intervals.add(Interval.of(i * 10, i * 10 + 2));
		}
		degenerateA.intervals.set(5, null); // triggers linearAdvance during galloping/binary search
		degenerateA.intervals.set(9, new Interval(99, 10));
		IntervalSet target180 = IntervalSet.of(180);
		assertTrue(degenerateA.intersects(target180));
		assertTrue(target180.intersects(degenerateA));
		assertFalse(degenerateA.intersects(IntervalSet.of(185)));
		assertFalse(IntervalSet.of(185).intersects(degenerateA));
		IntervalSet onlyDegenerate = new IntervalSet();
		onlyDegenerate.intervals.add(null);
		onlyDegenerate.intervals.add(new Interval(5, 2));
		assertFalse(onlyDegenerate.intersects(onlyDegenerate));
		assertFalse(onlyDegenerate.intersects(target180));

		// Custom non-IntervalSet IntSet fallback
		assertTrue(fbSmall.intersects(new CustomIntSet(99, 11)));
		assertFalse(fbSmall.intersects(new CustomIntSet(99, 100)));
		assertFalse(fbSmall.intersects(new CustomIntSet()));
	}

	@Test
	public void testContainsAllFastBitsAsciiMaskGallopingAndCustomIntSet() {
		IntervalSet empty = new IntervalSet();
		IntervalSet supFb = readonlyOf(1, 20, 100, 120);
		IntervalSet subFbOk = readonlyOf(2, 5, 105, 110);
		IntervalSet subFbLonger = readonlyOf(2, 5, 400, 405);
		IntervalSet subFbBitMiss = readonlyOf(2, 25);

		// Null / empty / self
		assertTrue(empty.containsAll(null));
		assertTrue(empty.containsAll(empty));
		assertTrue(supFb.containsAll(null));
		assertTrue(supFb.containsAll(empty));
		assertFalse(empty.containsAll(subFbOk));
		assertTrue(supFb.containsAll(supFb));
		assertTrue(IntervalSetOps.isSubsetOf(null, empty));
		assertFalse(IntervalSetOps.isSubsetOf(subFbOk, null));

		// fastBits x fastBits
		assertTrue(supFb.containsAll(subFbOk));
		assertFalse(supFb.containsAll(subFbLonger));
		assertFalse(supFb.containsAll(subFbBitMiss));

		// asciiMask fast rejection and fallback
		IntervalSet supUni = readonlyOf('a', 'z', 0x4E00, 0x4E50);
		IntervalSet subUniAsciiMiss = readonlyOf('A', 'B', 0x4E00, 0x4E10);
		IntervalSet subUniOk = readonlyOf('b', 'd', 0x4E10, 0x4E20);
		IntervalSet subUniHighMiss = readonlyOf('b', 'd', 0x4E40, 0x4E60);
		assertFalse(supUni.containsAll(subUniAsciiMiss));
		assertTrue(supUni.containsAll(subUniOk));
		assertFalse(supUni.containsAll(subUniHighMiss));

		// Skewed sizes triggering advanceGallop in isSubsetOfIntervals
		IntervalSet hugeSup = new IntervalSet();
		for (int i = 0; i < 64; i++) {
			int base = 1000 + i * 20;
			hugeSup.add(base, base + 10);
		}
		assertTrue(hugeSup.containsAll(IntervalSet.of(1000 + 50 * 20 + 2, 1000 + 50 * 20 + 8)));
		assertFalse(hugeSup.containsAll(IntervalSet.of(1000 + 50 * 20 + 15)));
		assertFalse(hugeSup.containsAll(IntervalSet.of(1000 + 100 * 20)));

		// Adjacent split coverage (sub [2..5] covered by adjacent sup intervals [1..3],[4..6])
		IntervalSet splitSup = new IntervalSet();
		splitSup.intervals.add(null);
		splitSup.intervals.add(new Interval(9, 1));
		splitSup.intervals.add(Interval.of(1, 3));
		splitSup.intervals.add(Interval.of(4, 6));
		IntervalSet subSpan = new IntervalSet();
		subSpan.intervals.add(null);
		subSpan.intervals.add(new Interval(5, 2));
		subSpan.intervals.add(Interval.of(2, 5));
		assertTrue(splitSup.containsAll(subSpan));
		assertFalse(splitSup.containsAll(IntervalSet.of(2, 7)));

		// Custom IntSet fallback
		assertTrue(supFb.containsAll(new CustomIntSet(1, 10, 120)));
		assertFalse(supFb.containsAll(new CustomIntSet(1, 50)));
	}

	@Test
	public void testAddAllPathsMonotonicTailMergeGeneralAndFallback() {
		// Null / empty / self / readonly
		IntervalSet target = new IntervalSet();
		target.addAll(null);
		target.addAll(new IntervalSet());
		assertTrue(target.isNil());

		IntervalSet ro = readonlyOf(1, 3);
		ro.addAll(new IntervalSet()); // empty addAll on readonly is a no-op
		try {
			ro.addAll(IntervalSet.of(4, 5));
			fail("Expected IllegalStateException on readonly addAll");
		}
		catch (IllegalStateException expected) {
		}

		// Subclass path routes through addAllOneByOne
		IntervalSetSubclass sub = new IntervalSetSubclass();
		sub.addAll(IntervalSet.of(1, 3).or(IntervalSet.of(10, 12)));
		assertEquals(2, sub.addRangeCalls);

		// Empty target monotonic copy + coalescing adjacent/overlapping + null/degenerate
		IntervalSet srcOverlap = new IntervalSet();
		srcOverlap.intervals.add(null);
		srcOverlap.intervals.add(new Interval(5, 2));
		srcOverlap.intervals.add(Interval.of(1, 5));
		srcOverlap.intervals.add(Interval.of(6, 10));
		srcOverlap.intervals.add(Interval.of(8, 9)); // contained within [1..10]
		srcOverlap.intervals.add(Interval.of(20, 25));
		IntervalSet destEmpty = new IntervalSet();
		destEmpty.addAll(srcOverlap);
		assertEquals(Arrays.asList(Interval.of(1, 10), Interval.of(20, 25)), destEmpty.getIntervals());

		// Empty target non-monotonic fallback
		IntervalSet unsortedSrc = new IntervalSet();
		unsortedSrc.intervals.add(Interval.of(20, 25));
		unsortedSrc.intervals.add(Interval.of(1, 5));
		IntervalSet destUnsorted = new IntervalSet();
		destUnsorted.addAll(unsortedSrc);
		assertEquals(Arrays.asList(Interval.of(1, 5), Interval.of(20, 25)), destUnsorted.getIntervals());

		// Tail-append fast path (disjoint, overlapping, adjacent, non-monotonic abort, all-degenerate)
		IntervalSet tailTarget = new IntervalSet();
		for (int i = 0; i < 10; i++) {
			tailTarget.add(i * 10, i * 10 + 3);
		}
		IntervalSet tailOther = new IntervalSet();
		tailOther.intervals.add(Interval.of(92, 96));
		tailOther.intervals.add(null);
		tailOther.intervals.add(Interval.of(97, 100));
		tailOther.intervals.add(Interval.of(120, 125));
		tailTarget.addAll(tailOther);
		assertTrue(tailTarget.contains(95));
		assertTrue(tailTarget.contains(100));
		assertTrue(tailTarget.contains(125));
		assertFalse(tailTarget.contains(110));

		// Tail-append with non-monotonic other aborts to general merge -> fallback
		IntervalSet tailAbortTarget = new IntervalSet();
		for (int i = 0; i < 10; i++) {
			tailAbortTarget.add(i * 10, i * 10 + 2);
		}
		IntervalSet tailNonMono = new IntervalSet();
		tailNonMono.intervals.add(Interval.of(200, 205));
		tailNonMono.intervals.add(Interval.of(150, 155));
		tailNonMono.intervals.add(Interval.of(10, 15));
		tailAbortTarget.addAll(tailNonMono);
		assertTrue(tailAbortTarget.contains(15));
		assertTrue(tailAbortTarget.contains(155));
		assertTrue(tailAbortTarget.contains(205));

		// General O(N+M) mergeSortedCoalescing: in-place coalesce (same size)
		IntervalSet even = new IntervalSet();
		IntervalSet odd = new IntervalSet();
		for (int i = 0; i < 20; i++) {
			even.add(i * 20, i * 20 + 5);
			odd.add(i * 20 + 6, i * 20 + 12);
		}
		even.addAll(odd);
		assertEquals(20, even.getIntervals().size());
		assertEquals(Interval.of(0, 12), even.getIntervals().get(0));

		// In-place shrink (many intervals collapsed into one -> subList().clear())
		IntervalSet shrinkTarget = new IntervalSet();
		for (int i = 0; i < 10; i++) {
			shrinkTarget.add(i * 10, i * 10 + 3);
		}
		IntervalSet bridge = new IntervalSet();
		bridge.add(-5, 95);
		bridge.add(96, 110);
		bridge.add(120, 125);
		shrinkTarget.addAll(bridge);
		assertEquals(Arrays.asList(Interval.of(-5, 110), Interval.of(120, 125)), shrinkTarget.getIntervals());

		// In-place tail append after all of aList is consumed (ia == aSize)
		IntervalSet growTail = new IntervalSet();
		growTail.add(0, 1);
		growTail.add(10, 11);
		IntervalSet interleaveTail = new IntervalSet();
		interleaveTail.add(5, 6);
		interleaveTail.add(20, 21);
		interleaveTail.add(30, 31);
		interleaveTail.add(40, 41);
		growTail.addAll(interleaveTail);
		assertEquals(Arrays.asList(
			Interval.of(0, 1), Interval.of(5, 6), Interval.of(10, 11),
			Interval.of(20, 21), Interval.of(30, 31), Interval.of(40, 41)), growTail.getIntervals());

		// Spill-to-new-list when bList emits multiple disjoint intervals ahead of unread aList
		IntervalSet spillTarget = new IntervalSet();
		spillTarget.add(50, 52);
		spillTarget.add(60, 62);
		spillTarget.add(70, 72);
		IntervalSet frontHeavy = new IntervalSet();
		frontHeavy.add(1, 2);
		frontHeavy.add(10, 12);
		frontHeavy.add(20, 22);
		frontHeavy.add(55, 57);
		spillTarget.addAll(frontHeavy);
		assertEquals(Arrays.asList(
			Interval.of(1, 2), Interval.of(10, 12), Interval.of(20, 22),
			Interval.of(50, 52), Interval.of(55, 57), Interval.of(60, 62), Interval.of(70, 72)),
			spillTarget.getIntervals());

		// Two distinct IntervalSet instances aliasing the same ArrayList (general merge + tail-merge guard)
		java.util.ArrayList<Interval> sharedBacking = new java.util.ArrayList<>(Arrays.asList(
			Interval.of(1, 2), Interval.of(10, 12), Interval.of(20, 22)));
		IntervalSet aliasA = new IntervalSet(sharedBacking);
		IntervalSet aliasB = new IntervalSet(sharedBacking);
		aliasA.addAll(aliasB);
		assertEquals(Arrays.asList(Interval.of(1, 2), Interval.of(10, 12), Interval.of(20, 22)),
			aliasA.getIntervals());

		java.util.ArrayList<Interval> sharedTail = new java.util.ArrayList<>(Arrays.asList(
			Interval.of(10, 10), Interval.of(10, 12), Interval.of(10, 15)));
		IntervalSet aliasTailA = new IntervalSet(sharedTail);
		IntervalSet aliasTailB = new IntervalSet(sharedTail);
		aliasTailA.addAll(aliasTailB);
		assertEquals(Arrays.asList(Interval.of(10, 15)), aliasTailA.getIntervals());

		// Non-ArrayList backing list in target
		IntervalSet linkedTarget = new IntervalSet(new LinkedList<>(Arrays.asList(
			Interval.of(0, 2), Interval.of(10, 12), Interval.of(20, 22))));
		IntervalSet add3 = new IntervalSet();
		add3.add(5, 7);
		add3.add(15, 17);
		add3.add(25, 27);
		linkedTarget.addAll(add3);
		assertEquals(6, linkedTarget.getIntervals().size());

		// General merge fallback when target.intervals is corrupted unsorted
		IntervalSet unsortedTarget = new IntervalSet();
		unsortedTarget.intervals.add(Interval.of(50, 55));
		unsortedTarget.intervals.add(Interval.of(10, 15));
		unsortedTarget.intervals.add(Interval.of(30, 35));
		unsortedTarget.addAll(add3);
		assertTrue(unsortedTarget.getIntervals().contains(Interval.of(5, 7)));
		assertTrue(unsortedTarget.getIntervals().contains(Interval.of(50, 55)));

		// Self addAll on mutable set is a no-op
		even.addAll(even);
		assertEquals(20, even.getIntervals().size());
	}

	@Test
	public void testRemoveIndexZeroAndBinarySearchAndSubtractAnd() {
		IntervalSet set = new IntervalSet();
		IntervalSetOps.remove(null, 5);
		set.remove(5); // empty

		// Index 0: miss below, single-element remove, low-edge trim, high-edge trim, middle split
		set.add(Token.EPSILON);
		set.add(10, 15);
		set.add(30, 35);
		set.add(50, 55);
		set.add(70, 75);
		set.remove(-100); // miss below index 0
		assertTrue(set.contains(Token.EPSILON));
		set.remove(Token.EPSILON); // single element removal at index 0
		assertFalse(set.contains(Token.EPSILON));

		// Binary search hits: low edge, high edge, middle split, single element, and misses
		set.remove(30); // low edge -> [31..35]
		set.remove(35); // high edge -> [31..34]
		set.remove(52); // split -> [50..51], [53..55]
		set.remove(40); // miss between intervals
		set.remove(999); // miss above max
		assertFalse(set.contains(30));
		assertFalse(set.contains(35));
		assertFalse(set.contains(52));
		assertTrue(set.contains(31));
		assertTrue(set.contains(51));
		assertTrue(set.contains(53));

		// Subtract & and edge cases
		assertTrue(IntervalSet.subtract(null, set).isNil());
		assertEquals(set, IntervalSet.subtract(set, null));
		assertEquals(set, IntervalSet.subtract(set, new IntervalSet()));
		IntervalSet sub = IntervalSet.subtract(IntervalSet.of(1, 20), IntervalSet.of(-5, -1).or(IntervalSet.of(5, 10)).or(IntervalSet.of(15, 25)));
		assertEquals(Arrays.asList(Interval.of(1, 4), Interval.of(11, 14)), sub.getIntervals());
		IntervalSet andRes = IntervalSet.of(1, 10).or(IntervalSet.of(20, 30))
			.and(IntervalSet.of(5, 25));
		assertEquals(Arrays.asList(Interval.of(5, 10), Interval.of(20, 25)), andRes.getIntervals());
		assertTrue(IntervalSet.of(1, 5).and(IntervalSet.of(10, 15)).isNil());
		assertEquals(Collections.emptyList(), new IntervalSet().getIntervals());
	}
}
