/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link Interval}, {@link IntervalSet}, and {@link IntervalSetOps},
 * including pooling concurrency, set algebra, galloping/fastBits/ASCII-mask lookup,
 * monotonic/tail-merge/spill coalescing, and defensive bounds handling.
 */
public class TestIntervalSet {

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

	private static final class ExposedIntervalSet extends IntervalSet {
		int addRangeCalls;

		@Override
		protected void add(Interval addition) {
			addRangeCalls++;
			super.add(addition);
		}

		@SuppressWarnings("deprecation")
		String legacyName(String[] tokenNames, int a) {
			return elementName(tokenNames, a);
		}
	}

	// =========================================================================
	// Interval tests (including #4901 multi-threaded pool publication)
	// =========================================================================

	@Test
	public void intervalPoolingRelationsAndAlgebra() {
		assertSame(Interval.of(5, 5), Interval.of(5, 5));
		assertSame(Interval.of(0, 0), Interval.of(0, 0));
		int maxPool = Interval.INTERVAL_POOL_MAX_VALUE;
		assertSame(Interval.of(maxPool, maxPool), Interval.of(maxPool, maxPool));
		assertNotSame(Interval.of(1, 2), Interval.of(1, 2));
		assertNotSame(Interval.of(-1, -1), Interval.of(-1, -1));
		assertNotSame(Interval.of(maxPool + 1, maxPool + 1), Interval.of(maxPool + 1, maxPool + 1));

		assertEquals(1, Interval.of(3, 3).length());
		assertEquals(2, Interval.of(9, 10).length());
		assertEquals(0, Interval.of(5, 4).length());
		assertEquals(0, Interval.INVALID.length());
		assertEquals("1..3", Interval.of(1, 3).toString());
		assertEquals("-1..-2", Interval.INVALID.toString());

		Interval a = new Interval(1, 3);
		Interval b = Interval.of(1, 3);
		assertTrue(a.equals(a) && a.equals(b));
		assertEquals(a.hashCode(), b.hashCode());
		assertFalse(a.equals(Interval.of(1, 4)) || a.equals(Interval.of(2, 3)) || a.equals(null) || a.equals("1..3"));

		Interval left = Interval.of(1, 3), right = Interval.of(5, 7);
		Interval overlap = Interval.of(3, 6), inside = Interval.of(2, 2), adj = Interval.of(4, 4);
		assertTrue(left.startsBeforeDisjoint(right) && !left.startsBeforeDisjoint(overlap));
		assertTrue(left.startsBeforeNonDisjoint(overlap) && left.startsBeforeNonDisjoint(inside));
		assertFalse(left.startsBeforeNonDisjoint(right) || right.startsBeforeNonDisjoint(left));
		assertTrue(right.startsAfter(left) && !left.startsAfter(right) && right.startsAfterDisjoint(left) && !overlap.startsAfterDisjoint(left));
		assertTrue(overlap.startsAfterNonDisjoint(left) && !left.startsAfterNonDisjoint(right));
		assertTrue(left.disjoint(right) && right.disjoint(left) && !left.disjoint(overlap));
		assertTrue(left.adjacent(adj) && adj.adjacent(left) && !left.adjacent(right));
		assertTrue(left.properlyContains(inside) && left.properlyContains(left) && !left.properlyContains(right));

		Interval r1 = Interval.of(1, 5), r2 = Interval.of(4, 8);
		assertEquals(Interval.of(1, 8), r1.union(r2));
		assertEquals(Interval.of(4, 5), r1.intersection(r2));
		assertEquals(Interval.of(3, 5), r1.differenceNotProperlyContained(Interval.of(0, 2)));
		assertEquals(Interval.of(1, 3), r1.differenceNotProperlyContained(Interval.of(4, 6)));
		assertNull(r1.differenceNotProperlyContained(Interval.of(10, 12)));
	}

	@Test
	public void intervalPoolRemainsConsistentUnderContention() throws Exception {
		final int threads = 8;
		final int iters = 4000;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		final AtomicInteger errors = new AtomicInteger();
		List<Callable<Void>> tasks = new ArrayList<Callable<Void>>(threads);
		for (int t = 0; t < threads; t++) {
			tasks.add(new Callable<Void>() {
				@Override
				public Void call() {
					for (int i = 0; i < iters; i++) {
						int v = i % (Interval.INTERVAL_POOL_MAX_VALUE + 3) - 1;
						Interval single = Interval.of(v, v);
						if (single.a != v || single.b != v) errors.incrementAndGet();
						if (v >= 0 && v <= Interval.INTERVAL_POOL_MAX_VALUE && single != Interval.of(v, v)) {
							errors.incrementAndGet();
						}
						Interval range = Interval.of(v, v + 2);
						if (range.a != v || range.b != v + 2) errors.incrementAndGet();
					}
					return null;
				}
			});
		}
		try {
			for (Future<Void> f : pool.invokeAll(tasks)) {
				f.get();
			}
		}
		finally {
			pool.shutdown();
		}
		assertEquals(0, errors.get());
	}

	// =========================================================================
	// IntervalSet construction, mutations, set algebra, formatting, readonly
	// =========================================================================

	@Test
	public void constructorsElementsMergesAndConversions() {
		IntervalSet single = IntervalSet.of(99);
		assertEquals("99", single.toString());
		assertEquals(1, single.size());
		assertEquals(99, single.getSingleElement());
		assertEquals(99, single.getMinElement());
		assertEquals(99, single.getMaxElement());

		assertEquals(0, IntervalSet.COMPLETE_CHAR_SET.getMinElement());
		assertEquals(Token.EPSILON, IntervalSet.COMPLETE_CHAR_SET.or(IntervalSet.of(Token.EPSILON)).getMinElement());
		assertEquals(Token.EOF, IntervalSet.COMPLETE_CHAR_SET.or(IntervalSet.of(Token.EOF)).getMinElement());
		assertEquals(Token.INVALID_TYPE, new IntervalSet().getMinElement());
		assertEquals(Token.INVALID_TYPE, new IntervalSet().getMaxElement());
		assertEquals(Token.INVALID_TYPE, IntervalSet.of(1, 3).getSingleElement());

		assertTrue(new IntervalSet().isNil());
		assertTrue(new IntervalSet((int[]) null).isNil());
		assertTrue(new IntervalSet((IntervalSet) null).isNil());
		assertTrue(new IntervalSet(new IntervalSet()).isNil());
		assertEquals("{1..3}", new IntervalSet(1, 3, 2).toString());
		assertEquals("{5..6}", new IntervalSet(Collections.singletonList(Interval.of(5, 6))).toString());

		IntervalSet orig = IntervalSet.of(3, 5);
		IntervalSet copy = new IntervalSet(orig);
		assertEquals(orig, copy);
		copy.add(9);
		assertEquals(3, orig.size());
		assertEquals(4, copy.size());
		copy.clear();
		assertTrue(copy.isNil() && !orig.isNil());

		// Invalid range & duplicate add
		IntervalSet s = new IntervalSet();
		s.add(5, 3);
		assertTrue(s.isNil());
		s.add(1, 2);
		s.add(1, 2);
		assertEquals("{1..2}", s.toString());

		// Mixed & merge coalescing orderings
		IntervalSet m1 = IntervalSet.of(0, 41);
		m1.add(42);
		m1.add(43, 65534);
		IntervalSet m2 = IntervalSet.of(43, 65534);
		m2.add(42);
		m2.add(0, 41);
		IntervalSet m3 = IntervalSet.of(42);
		m3.add(10);
		m3.add(0, 9);
		m3.add(43, 65534);
		m3.add(11, 41);
		assertEquals("{0..65534}", m1.toString());
		assertEquals("{0..65534}", m2.toString());
		assertEquals("{0..65534}", m3.toString());

		IntervalSet bridge = new IntervalSet(0, 3, 5);
		bridge.add(0, 7);
		assertEquals("{0..7}", bridge.toString());
		IntervalSet span = IntervalSet.of(1, 10);
		span.add(20, 30);
		span.add(5, 25);
		assertEquals("{1..30}", span.toString());

		// Conversions & get(i)
		IntervalSet conv = IntervalSet.of(20, 25);
		conv.add(50, 55);
		conv.add(5);
		List<Integer> expectedList = Arrays.asList(5, 20, 21, 22, 23, 24, 25, 50, 51, 52, 53, 54, 55);
		assertEquals(expectedList, conv.toList());
		assertEquals(new HashSet<Integer>(expectedList), conv.toSet());
		int[] expectedArr = { 5, 20, 21, 22, 23, 24, 25, 50, 51, 52, 53, 54, 55 };
		assertArrayEquals(expectedArr, conv.toArray());
		assertArrayEquals(expectedArr, conv.toIntegerList().toArray());
		assertEquals(5, conv.get(0));
		assertEquals(55, conv.get(12));
		assertEquals(-1, conv.get(-1));
		assertEquals(-1, conv.get(99));
	}

	@Test
	public void setAlgebraAndOrComplementSubtract() {
		// and
		assertEquals("{13..15}", IntervalSet.of(10, 20).and(IntervalSet.of(13, 15)).toString());
		assertEquals("100", IntervalSet.of('a', 'z').and(IntervalSet.of('d')).toString());
		assertEquals("{}", IntervalSet.of('a', 'z').and(IntervalSet.of('0', '9')).toString());
		assertEquals("{}", IntervalSet.of('a').and(IntervalSet.of('d')).toString());
		assertNull(IntervalSet.of(1, 2).and(null));
		IntervalSet a1 = IntervalSet.of(10, 20), a2 = new IntervalSet(2, 15, 18);
		assertEquals("{15, 18}", a1.and(a2).toString());
		assertEquals("{15, 18}", a2.and(a1).toString());
		assertEquals("115", IntervalSet.of(0, 115).and(IntervalSet.of(115, 200)).toString());
		assertEquals("{5..6}", IntervalSet.of(5, 10).and(IntervalSet.of(1, 6)).toString());
		IntervalSet notR = IntervalSet.of(0, 's');
		notR.add('u', 200);
		IntervalSet notT = IntervalSet.of(0, 'q');
		notT.add('s', 200);
		assertEquals("{0..113, 115, 117..200}", notR.and(notT).toString());

		// or
		IntervalSet o1 = IntervalSet.of(1, 2), o2 = IntervalSet.of(4, 5);
		assertEquals("{1..2, 4..5}", o1.or(o2).toString());
		assertEquals("{1..2, 4..5}", IntervalSet.or(new IntervalSet[] { o1, o2 }).toString());

		// complement
		IntervalSet vocab = IntervalSet.of(1, 1000);
		vocab.add(2000, 3000);
		assertEquals("{1..49, 51..1000, 2000..3000}", IntervalSet.of(50).complement(vocab).toString());
		IntervalSet c = IntervalSet.of(50, 60);
		c.add(5);
		c.add(250, 300);
		assertEquals("{1..4, 6..49, 61..249, 301..1000}", c.complement(IntervalSet.of(1, 1000)).toString());
		assertEquals("{}", IntervalSet.of(1, 1000).complement(IntervalSet.of(1, 1000)).toString());
		assertEquals("2", IntervalSet.of(1).complement(IntervalSet.of(1, 2)).toString());
		assertEquals("{97..98}", IntervalSet.of(1, 96).or(IntervalSet.of(99, Lexer.MAX_CHAR_VALUE))
			.complement(1, Lexer.MAX_CHAR_VALUE).toString());
		assertNull(IntervalSet.of(1).complement((IntSet) null));
		assertNull(IntervalSet.of(1).complement(new IntervalSet()));

		// subtract (all overlap shapes + null/nil/non-IntervalSet)
		assertEquals("{10..11, 16..20}", IntervalSet.of(10, 20).subtract(IntervalSet.of(12, 15)).toString());
		IntervalSet withEof = IntervalSet.of(10, 20);
		withEof.add(Token.EOF);
		assertEquals("{<EOF>, 10..11, 16..20}", withEof.subtract(IntervalSet.of(12, 15)).toString());
		assertEquals("{12..20}", IntervalSet.of(10, 20).subtract(IntervalSet.of(5, 11)).toString());
		assertEquals("{11..20}", IntervalSet.of(10, 20).subtract(IntervalSet.of(5, 10)).toString());
		assertEquals("{10..14}", IntervalSet.of(10, 20).subtract(IntervalSet.of(15, 25)).toString());
		assertEquals("{10..19}", IntervalSet.of(10, 20).subtract(IntervalSet.of(20, 25)).toString());
		assertEquals("{}", IntervalSet.of(10, 20).subtract(IntervalSet.of(1, 25)).toString());
		IntervalSet multi = IntervalSet.of(10, 20);
		multi.add(30, 40);
		multi.add(50, 60);
		assertEquals("{56..60}", multi.subtract(IntervalSet.of(5, 55)).toString());
		assertEquals("{10..14, 56..60}", multi.subtract(IntervalSet.of(15, 55)).toString());
		IntervalSet s1 = IntervalSet.of(0, 113);
		s1.add(115, 200);
		IntervalSet s2 = IntervalSet.of(0, 115);
		s2.add(117, 200);
		assertEquals("116", s1.subtract(s2).toString());
		assertEquals("{}", IntervalSet.of(15).subtract(IntervalSet.of(1, 5).or(IntervalSet.of(10, 20))).toString());
		assertTrue(IntervalSet.subtract(null, o1).isNil());
		assertTrue(IntervalSet.subtract(new IntervalSet(), o1).isNil());
		assertEquals(o1, IntervalSet.subtract(o1, null));
		assertEquals(o1, IntervalSet.subtract(o1, new IntervalSet()));
		assertEquals(o1, o1.subtract(null));
		assertEquals(o1, o1.subtract(new IntervalSet()));
		assertEquals(o1, IntervalSet.subtract(o1, IntervalSet.of(5, 6)));

		// Non-IntervalSet IntSet addAll, complement, subtract
		CustomIntSet custom = new CustomIntSet(1, 2, 3, 4, 5);
		IntervalSet compCustom = IntervalSet.of(1, 3).complement(custom);
		assertEquals("{4..5}", compCustom.toString());
		assertEquals("{1, 3}", IntervalSet.of(1, 3).subtract(new CustomIntSet(2)).toString());
		IntervalSet base = IntervalSet.of(1, 2);
		assertSame(base, base.addAll(null));
		base.addAll(new CustomIntSet(5, 6));
		assertEquals("{1..2, 5..6}", base.toString());
	}

	@Test
	public void removeToStringEqualsReadonlyAndNullBacking() {
		// Remove at index 0, edges, interior split, misses, binary search
		IntervalSetOps.remove(null, 5);
		IntervalSet r = new IntervalSet();
		r.remove(5);
		r.add(Token.EPSILON);
		r.add(10, 15);
		r.add(30, 35);
		r.add(50, 55);
		r.add(70, 75);
		r.remove(-100);
		assertTrue(r.contains(Token.EPSILON));
		r.remove(Token.EPSILON);
		assertFalse(r.contains(Token.EPSILON));
		r.remove(10);
		r.remove(15);
		r.remove(12);
		assertEquals("{11, 13..14, 30..35, 50..55, 70..75}", r.toString());
		r.remove(30);
		r.remove(35);
		r.remove(52);
		r.remove(40);
		r.remove(999);
		assertFalse(r.contains(30) || r.contains(35) || r.contains(52));
		assertTrue(r.contains(31) && r.contains(51) && r.contains(53));
		IntervalSet singleton = IntervalSet.of(9);
		singleton.remove(9);
		assertTrue(singleton.isNil());

		// toString variants & deprecated elementName
		assertEquals("{}", new IntervalSet().toString(true));
		assertEquals("'a'", IntervalSet.of('a').toString(true));
		assertEquals("{'a'..'c'}", IntervalSet.of('a', 'c').toString(true));
		assertEquals("<EOF>", IntervalSet.of(Token.EOF).toString(false));
		Vocabulary vocab = VocabularyImpl.fromTokenNames(new String[] { null, "A", "B", "C" });
		assertEquals("{A, B, C}", new IntervalSet(1, 2, 3).toString(vocab));
		assertEquals("{}", new IntervalSet().toString(vocab));
		assertEquals("A", IntervalSet.of(1).toString(vocab));
		assertEquals("<EOF>", IntervalSet.of(Token.EOF).toString(vocab));
		assertEquals("<EPSILON>", IntervalSet.of(Token.EPSILON).toString(vocab));
		assertTrue(new IntervalSet(1, 3).toString(VocabularyImpl.EMPTY_VOCABULARY).contains(","));
		@SuppressWarnings("deprecation")
		String legacy = IntervalSet.of(1).toString(new String[] { null, "A" });
		assertEquals("A", legacy);
		ExposedIntervalSet ex = new ExposedIntervalSet();
		assertEquals("<EOF>", ex.legacyName(new String[] { "EOF" }, Token.EOF));
		assertEquals("<EPSILON>", ex.legacyName(new String[0], Token.EPSILON));
		assertEquals("A", ex.legacyName(new String[] { null, "A" }, 1));

		// Readonly enforcement & idempotency
		final IntervalSet ro = IntervalSet.of(1, 2);
		ro.setReadonly(false);
		assertFalse(ro.isReadonly());
		ro.setReadonly(true);
		ro.setReadonly(true);
		assertTrue(ro.isReadonly() && IntervalSet.EMPTY_SET.isReadonly() && IntervalSet.COMPLETE_CHAR_SET.isReadonly());
		ro.addAll(new IntervalSet());
		ThrowingRunnable[] forbidden = {
			new ThrowingRunnable() { @Override public void run() { ro.add(3); } },
			new ThrowingRunnable() { @Override public void run() { ro.add(3, 4); } },
			new ThrowingRunnable() { @Override public void run() { ro.addAll(IntervalSet.of(4, 5)); } },
			new ThrowingRunnable() { @Override public void run() { ro.clear(); } },
			new ThrowingRunnable() { @Override public void run() { ro.remove(1); } },
			new ThrowingRunnable() { @Override public void run() { ro.setReadonly(false); } }
		};
		for (ThrowingRunnable fn : forbidden) {
			assertThrows(IllegalStateException.class, fn);
		}

		// Null backing list, equals edges, inverted intervals in get()
		IntervalSet nilNull = new IntervalSet((List<Interval>) null);
		assertTrue(nilNull.isNil());
		assertEquals(Token.INVALID_TYPE, nilNull.getSingleElement());
		assertEquals(Token.INVALID_TYPE, new IntervalSet().getSingleElement());
		assertEquals(IntervalSet.of(1, 3).hashCode(), IntervalSet.of(1, 3).hashCode());
		assertFalse(IntervalSet.of(1, 2).equals(new IntervalSet(1, 2, 10)));
		assertEquals("{}", nilNull.toString(false));
		assertEquals("{}", nilNull.toString(VocabularyImpl.EMPTY_VOCABULARY));
		assertEquals(-1, nilNull.get(0));
		List<Interval> shared = new ArrayList<Interval>(Collections.singletonList(Interval.of(3, 5)));
		assertEquals(new IntervalSet(shared), new IntervalSet(shared));
		assertEquals(new IntervalSet((List<Interval>) null), nilNull);
		assertNotEquals(nilNull, IntervalSet.of(1));
		assertNotEquals(IntervalSet.of(1), nilNull);
		assertFalse(IntervalSet.of(1).equals(null) || IntervalSet.of(1).equals("x"));
		IntervalSet withNullEl = new IntervalSet(Collections.<Interval>singletonList(null));
		assertNotEquals(withNullEl, IntervalSet.of(1, 2));
		assertNotEquals(IntervalSet.of(1, 2), withNullEl);
		assertEquals(withNullEl, new IntervalSet(Collections.<Interval>singletonList(null)));
		assertNotEquals(IntervalSet.of(1, 2), IntervalSet.of(1, 3));
		assertNotEquals(IntervalSet.of(1, 3), IntervalSet.of(2, 3));
		IntervalSet withInv = new IntervalSet(Arrays.asList(new Interval(5, 2), Interval.of(10, 12)));
		assertEquals(10, withInv.get(0));
		assertEquals(12, withInv.get(2));
		assertEquals(-1, withInv.get(3));
	}

	@Test
	public void containsFastBitsAsciiMaskAndBinarySearch() {
		// >4 disjoint mutable intervals -> binary search
		IntervalSet many = new IntervalSet(1, 3, 5, 7, 9, 11);
		assertTrue(many.contains(1) && many.contains(5) && many.contains(11));
		assertFalse(many.contains(0) || many.contains(2) || many.contains(6) || many.contains(12));

		// Readonly fastBits valid & bounds
		IntervalSet fb = readonlyOf(Token.EOF, Token.EOF, 1, 5, 10, 12, 100, 100);
		assertTrue(fb.contains(Token.EOF) && fb.contains(3) && fb.contains(100));
		assertFalse(fb.contains(7) || fb.contains(-3) || fb.contains(2049));

		// Readonly skipping fastBits: min < -2, max > 2048 (asciiLo/asciiHi words), malformed lists
		IntervalSet lowMin = readonlyOf(-5, -5, 1, 1, 5, 5);
		assertTrue(lowMin.contains(-5) && lowMin.contains(5));

		IntervalSet asciiAndHigh = readonlyOf(5, 10, 70, 70, 100000, 100000);
		assertTrue(asciiAndHigh.contains(5) && asciiAndHigh.contains(70) && asciiAndHigh.contains(100000));
		assertFalse(asciiAndHigh.contains(4) || asciiAndHigh.contains(71) || asciiAndHigh.contains(99999));

		IntervalSet wideFlat = readonlyOf('$', '$', '0', '9', 'A', 'Z', '_', '_', 'a', 'z',
			0x00C0, 0x00D6, 0x00D8, 0x00F6, 0x00F8, 0x02FF, 0x0370, 0x037D, 0x4E00, 0x9FFF);
		assertTrue(wideFlat.contains('$') && wideFlat.contains(0x00C0) && wideFlat.contains(0x4E2D) && wideFlat.contains(0x9FFF));
		assertFalse(wideFlat.contains(0x00D7) || wideFlat.contains(0xA000));

		IntervalSet bad1 = new IntervalSet(Arrays.asList(Interval.of(10, 20), Interval.of(5, 6), Interval.of(-10, -5)));
		bad1.setReadonly(true);
		assertFalse(bad1.contains(999));

		IntervalSet bad2 = new IntervalSet(Arrays.asList(Interval.of(1, 2), Interval.of(10, 50), Interval.of(5, 8)));
		bad2.setReadonly(true);
		assertNotNull(bad2.getIntervals());
	}

	@Test
	public void intersectsAndContainsAllFastPathsGallopingAndDegenerate() {
		IntervalSet empty = new IntervalSet();
		IntervalSet fbSmall = readonlyOf(1, 3, 10, 12);
		IntervalSet fbOverlap = readonlyOf(12, 15, 300, 305);
		IntervalSet fbDisjoint = readonlyOf(4, 9, 20, 25);
		IntervalSet smallMut = IntervalSet.of(2, 4);
		IntervalSet highOnlyRo = readonlyOf(20000, 20005);
		IntervalSet asciiHighRoA = readonlyOf('a', 'c', 0x4E00, 0x4E10);
		IntervalSet asciiHighRoB = readonlyOf('c', 'f', 0x5000, 0x5010);
		IntervalSet asciiDisjUniOverlap = readonlyOf('x', 'z', 0x4E05, 0x4E20);
		IntervalSet asciiDisjUniDisj = readonlyOf('x', 'z', 0x6000, 0x6010);
		IntervalSet asciiHighMut = IntervalSet.of('a', 'c');
		asciiHighMut.add(0x4E00, 0x4E10);

		// intersects guards, self, fastBits, asciiMask, mixed
		assertFalse(empty.intersects(null) || empty.intersects(fbSmall) || fbSmall.intersects(null) || fbSmall.intersects(empty));
		assertFalse(IntervalSetOps.intersects(null, fbSmall) || IntervalSetOps.intersects(fbSmall, null));
		assertFalse(IntervalSetOps.intersects(empty, fbSmall) || IntervalSetOps.intersects(fbSmall, empty));
		assertTrue(IntervalSetOps.isSubsetOf(empty, fbSmall));
		assertFalse(IntervalSetOps.isSubsetOf(fbSmall, empty));
		assertTrue(fbSmall.intersects(fbSmall) && highOnlyRo.intersects(highOnlyRo) && smallMut.intersects(smallMut));
		assertTrue(fbSmall.intersects(fbOverlap) && !fbSmall.intersects(fbDisjoint));
		assertTrue(fbSmall.intersects(smallMut) && smallMut.intersects(fbSmall));
		assertTrue(asciiHighRoA.intersects(asciiHighRoA) && asciiHighRoA.intersects(asciiHighRoB));
		assertTrue(asciiHighRoA.intersects(asciiDisjUniOverlap) && !asciiHighRoA.intersects(asciiDisjUniDisj));
		assertTrue(asciiHighRoA.intersects(asciiHighMut) && asciiHighMut.intersects(asciiHighRoA));
		assertTrue(fbSmall.intersects(new CustomIntSet(99, 11)));
		assertFalse(fbSmall.intersects(new CustomIntSet(99, 100)) || fbSmall.intersects(new CustomIntSet()));

		// containsAll / isSubsetOf guards, fastBits, asciiMask, mixed, custom
		IntervalSet supFb = readonlyOf(1, 20, 100, 120);
		assertTrue(empty.containsAll(null) && empty.containsAll(empty) && supFb.containsAll(null) && supFb.containsAll(empty));
		assertFalse(empty.containsAll(readonlyOf(2, 5)));
		assertTrue(supFb.containsAll(supFb) && IntervalSetOps.isSubsetOf(null, empty) && !IntervalSetOps.isSubsetOf(supFb, null));
		assertTrue(supFb.containsAll(readonlyOf(2, 5, 105, 110)));
		assertFalse(supFb.containsAll(readonlyOf(2, 5, 400, 405)) || supFb.containsAll(readonlyOf(2, 25)));
		assertFalse(IntervalSetOps.isSubsetOf(readonlyOf(1, 3), smallMut) || IntervalSetOps.isSubsetOf(smallMut, readonlyOf(1, 3)));
		assertTrue(IntervalSetOps.isSubsetOf(readonlyOf(2, 3), smallMut) && IntervalSetOps.isSubsetOf(IntervalSet.of(1, 2), readonlyOf(1, 3)));
		assertFalse(asciiHighRoA.containsAll(asciiHighRoB));
		assertTrue(readonlyOf('a', 'z', 0x4E00, 0x4E50).containsAll(readonlyOf('b', 'd', 0x4E10, 0x4E20)));
		assertFalse(readonlyOf('a', 'z', 0x4E00, 0x4E50).containsAll(readonlyOf('b', 'd', 0x4E40, 0x4E60)));
		assertTrue(IntervalSetOps.isSubsetOf(highOnlyRo, readonlyOf(65, 66, 20000, 20005)));
		assertTrue(IntervalSetOps.isSubsetOf(asciiHighRoA, asciiHighMut) && IntervalSetOps.isSubsetOf(asciiHighMut, asciiHighRoA));
		assertTrue(supFb.containsAll(new CustomIntSet(1, 10, 120)) && !supFb.containsAll(new CustomIntSet(1, 50)));

		// Skewed galloping in both directions
		IntervalSet huge = new IntervalSet();
		for (int i = 0; i < 64; i++) {
			huge.add(1000 + i * 20, 1000 + i * 20 + 10);
		}
		assertTrue(huge.intersects(IntervalSet.of(2202)) && IntervalSet.of(2202).intersects(huge) && huge.intersects(IntervalSet.of(1000)));
		assertFalse(huge.intersects(IntervalSet.of(1615)) || IntervalSet.of(1615).intersects(huge));
		assertFalse(huge.intersects(IntervalSet.of(3000)) || IntervalSet.of(3000).intersects(huge));
		assertTrue(huge.containsAll(IntervalSet.of(2002, 2008)));
		assertFalse(huge.containsAll(IntervalSet.of(2015)) || huge.containsAll(IntervalSet.of(3000)));

		// Degenerate/null entries + adjacent split coverage
		Interval invalid = new Interval(10, 5);
		IntervalSet deg = new IntervalSet();
		deg.intervals.add(null);
		deg.intervals.add(invalid);
		for (int i = 0; i < 20; i++) deg.intervals.add(Interval.of(i * 10, i * 10 + 2));
		deg.intervals.set(5, null);
		deg.intervals.set(9, new Interval(99, 10));
		assertTrue(deg.intersects(IntervalSet.of(180)) && IntervalSet.of(180).intersects(deg));
		assertFalse(deg.intersects(IntervalSet.of(185)) || IntervalSet.of(185).intersects(deg));
		IntervalSet onlyDeg = new IntervalSet(Arrays.asList(null, invalid));
		assertFalse(onlyDeg.intersects(onlyDeg) || onlyDeg.intersects(IntervalSet.of(180)));

		IntervalSet splitSup = new IntervalSet(Arrays.asList(null, invalid, Interval.of(1, 3), Interval.of(4, 6)));
		IntervalSet subSpan = new IntervalSet(Arrays.asList(null, invalid, Interval.of(2, 5)));
		assertTrue(splitSup.containsAll(subSpan) && !splitSup.containsAll(IntervalSet.of(2, 7)));

		// Direct advanceGallop / linearAdvance edge cases
		List<Interval> one = Collections.singletonList(Interval.of(1, 2));
		assertEquals(1, IntervalSetOps.advanceGallop(one, 1, 1, 5));
		assertEquals(1, IntervalSetOps.advanceGallop(one, 0, 1, 5));
		assertEquals(3, IntervalSetOps.advanceGallop(Arrays.asList(null, invalid, null), 0, 3, 5));
		assertEquals(2, IntervalSetOps.advanceGallop(Arrays.asList(null, invalid, Interval.of(4, 8), Interval.of(10, 12)), 0, 4, 6));
		List<Interval> nullAtBound = Arrays.asList(Interval.of(1, 2), null, Interval.of(5, 6), Interval.of(9, 10));
		assertEquals(2, IntervalSetOps.advanceGallop(nullAtBound, 0, 4, 6));
		assertEquals(4, IntervalSetOps.advanceGallop(nullAtBound, 0, 4, 99));
		assertEquals(2, IntervalSetOps.advanceGallop(Arrays.asList(Interval.of(1, 2), invalid, Interval.of(7, 8)), 0, 3, 7));
		List<Interval> clamp = Arrays.asList(Interval.of(1, 2), Interval.of(3, 4), Interval.of(5, 6), Interval.of(7, 8), Interval.of(9, 10));
		assertEquals(5, IntervalSetOps.advanceGallop(clamp, 0, 5, 50));
		assertEquals(4, IntervalSetOps.advanceGallop(clamp, 0, 5, 9));
		List<Interval> nullMid = new ArrayList<Interval>(Arrays.asList(
			Interval.of(1, 1), Interval.of(2, 2), Interval.of(3, 3), Interval.of(4, 4),
			Interval.of(5, 5), Interval.of(6, 6), null, Interval.of(80, 85), Interval.of(100, 101)));
		assertEquals(7, IntervalSetOps.advanceGallop(nullMid, 0, nullMid.size(), 82));
		nullMid.set(6, invalid);
		assertEquals(7, IntervalSetOps.advanceGallop(nullMid, 0, nullMid.size(), 82));
	}

	@Test
	public void addAllMonotonicTailMergeGeneralSpillAndAliasing() {
		Interval invalid = new Interval(10, 5);

		// Subclass routes through addAllOneByOne
		ExposedIntervalSet sub = new ExposedIntervalSet();
		sub.addAll(IntervalSet.of(1, 3).or(IntervalSet.of(10, 12)));
		assertEquals(2, sub.addRangeCalls);

		// Null backing other & empty target monotonic/overlap/unsorted/all-invalid
		IntervalSet t = IntervalSet.of(1, 2);
		IntervalSetOps.addAll(t, new IntervalSet((List<Interval>) null));
		assertEquals(IntervalSet.of(1, 2), t);

		IntervalSet dest = new IntervalSet();
		IntervalSetOps.addAll(dest, new IntervalSet(new ArrayList<Interval>(Arrays.asList(null, invalid))));
		assertTrue(dest.isNil());
		IntervalSetOps.addAll(dest, new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(1, 5), Interval.of(3, 8)))));
		assertEquals(IntervalSet.of(1, 8), dest);

		IntervalSet dest2 = new IntervalSet();
		dest2.addAll(new IntervalSet(new ArrayList<Interval>(Arrays.asList(
			null, invalid, Interval.of(1, 5), Interval.of(6, 10), Interval.of(8, 9), Interval.of(20, 25)))));
		assertEquals(Arrays.asList(Interval.of(1, 10), Interval.of(20, 25)), dest2.getIntervals());

		IntervalSet destUnsorted = new IntervalSet();
		destUnsorted.addAll(new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(20, 25), Interval.of(1, 5)))));
		assertEquals(Arrays.asList(Interval.of(1, 5), Interval.of(20, 25)), destUnsorted.getIntervals());

		// Tail merge: subsumed, null/inv, flush before disjoint, flush at end, no-modify end, non-monotonic abort
		IntervalSet tail = new IntervalSet();
		tail.add(1, 2);
		tail.add(10, 15);
		IntervalSetOps.addAll(tail, new IntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(10, 12), null, invalid, Interval.of(14, 18), Interval.of(25, 27), Interval.of(27, 30)))));
		assertEquals("{1..2, 10..18, 25..30}", tail.toString());

		IntervalSet tailClean = new IntervalSet();
		tailClean.add(1, 2);
		tailClean.add(5, 6);
		IntervalSetOps.addAll(tailClean, new IntervalSet(Arrays.asList(Interval.of(10, 11), Interval.of(20, 21), Interval.of(30, 31))));
		assertEquals("{1..2, 5..6, 10..11, 20..21, 30..31}", tailClean.toString());

		IntervalSet tailAbort = new IntervalSet();
		for (int i = 0; i < 10; i++) tailAbort.add(i * 10, i * 10 + 2);
		tailAbort.addAll(new IntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(200, 205), Interval.of(150, 155), Interval.of(10, 15)))));
		assertTrue(tailAbort.contains(15) && tailAbort.contains(155) && tailAbort.contains(205));

		// General merge: coalesce in-place, shrink, grow tail, spill with written==0 and written>0
		IntervalSet even = new IntervalSet(), odd = new IntervalSet();
		for (int i = 0; i < 20; i++) {
			even.add(i * 20, i * 20 + 5);
			odd.add(i * 20 + 6, i * 20 + 12);
		}
		even.addAll(odd);
		even.addAll(even);
		assertEquals(20, even.getIntervals().size());
		assertEquals(Interval.of(0, 12), even.getIntervals().get(0));

		IntervalSet shrink = new IntervalSet();
		for (int i = 0; i < 10; i++) shrink.add(i * 10, i * 10 + 3);
		IntervalSet br = new IntervalSet();
		br.add(-5, 95);
		br.add(96, 110);
		br.add(120, 125);
		shrink.addAll(br);
		assertEquals(Arrays.asList(Interval.of(-5, 110), Interval.of(120, 125)), shrink.getIntervals());

		IntervalSet growTail = new IntervalSet();
		growTail.add(0, 1);
		growTail.add(10, 11);
		IntervalSet inter = new IntervalSet();
		inter.add(5, 6);
		inter.add(20, 21);
		inter.add(30, 31);
		inter.add(40, 41);
		growTail.addAll(inter);
		assertEquals(6, growTail.getIntervals().size());

		IntervalSet spill0 = new IntervalSet();
		spill0.add(50, 52);
		spill0.add(60, 62);
		spill0.add(70, 72);
		IntervalSet front = new IntervalSet();
		front.add(1, 2);
		front.add(10, 12);
		front.add(20, 22);
		front.add(55, 57);
		spill0.addAll(front);
		assertEquals(7, spill0.getIntervals().size());

		IntervalSet spillWritten = new IntervalSet(0, 10, 20);
		IntervalSetOps.addAll(spillWritten, new IntervalSet(2, 4, 6));
		assertEquals("{0, 2, 4, 6, 10, 20}", spillWritten.toString());

		// Self-aliasing backing ArrayList (general merge + tail merge) & non-ArrayList backing
		ArrayList<Interval> sharedA = new ArrayList<Interval>(Arrays.asList(Interval.of(1, 2), Interval.of(10, 12), Interval.of(20, 22)));
		IntervalSet aliasA = new IntervalSet(sharedA);
		aliasA.addAll(new IntervalSet(sharedA));
		assertEquals(3, aliasA.getIntervals().size());

		ArrayList<Interval> sharedTail = new ArrayList<Interval>(Arrays.asList(Interval.of(10, 10), Interval.of(10, 12), Interval.of(10, 15)));
		IntervalSet aliasTail = new IntervalSet(sharedTail);
		aliasTail.addAll(new IntervalSet(sharedTail));
		assertEquals(Collections.singletonList(Interval.of(10, 15)), aliasTail.getIntervals());

		IntervalSet linked = new IntervalSet(new LinkedList<Interval>(Arrays.asList(Interval.of(0, 2), Interval.of(10, 12), Interval.of(20, 22))));
		IntervalSet add3 = new IntervalSet();
		add3.add(5, 7);
		add3.add(15, 17);
		add3.add(25, 27);
		linked.addAll(add3);
		assertEquals(6, linked.getIntervals().size());

		// isSortedValid & degenerate guards on aList and bList
		IntervalSet oAllInv = new IntervalSet(new ArrayList<Interval>(Arrays.asList(invalid, invalid, invalid)));
		IntervalSet tNullLast = new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(1, 2), Interval.of(4, 5), null)));
		IntervalSetOps.addAll(tNullLast, oAllInv);
		assertEquals(3, tNullLast.getIntervals().size());

		IntervalSet tInvLast = new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(1, 2), Interval.of(4, 5), invalid)));
		IntervalSetOps.addAll(tInvLast, new IntervalSet(Arrays.asList(Interval.of(10, 11), Interval.of(13, 14), Interval.of(16, 17))));
		assertTrue(tInvLast.contains(16));

		IntervalSet tGood = new IntervalSet();
		tGood.add(10, 11);
		tGood.add(20, 21);
		tGood.add(30, 31);
		IntervalSetOps.addAll(tGood, new IntervalSet(Arrays.asList(invalid, Interval.of(1, 2), Interval.of(4, 5))));
		IntervalSetOps.addAll(tGood, new IntervalSet(Arrays.asList(Interval.of(1, 1), invalid, Interval.of(7, 7))));
		IntervalSetOps.addAll(tGood, new IntervalSet(Arrays.asList(Interval.of(8, 8), Interval.of(3, 3), Interval.of(9, 9))));
		assertTrue(tGood.contains(1) && tGood.contains(3) && tGood.contains(7) && tGood.contains(9));

		IntervalSet tFirstNull = new IntervalSet(new ArrayList<Interval>(Arrays.asList(null, Interval.of(5, 6), Interval.of(8, 9))));
		IntervalSetOps.addAll(tFirstNull, oAllInv);
		IntervalSet tSecondNull = new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(1, 2), null, Interval.of(8, 9))));
		IntervalSetOps.addAll(tSecondNull, oAllInv);
		assertEquals(3, tFirstNull.getIntervals().size());
		assertEquals(3, tSecondNull.getIntervals().size());

		IntervalSet unsortedT = new IntervalSet(new ArrayList<Interval>(Arrays.asList(Interval.of(50, 55), Interval.of(10, 15), Interval.of(30, 35))));
		unsortedT.addAll(add3);
		assertTrue(unsortedT.getIntervals().contains(Interval.of(5, 7)));

		IntervalSet tValid = new IntervalSet();
		tValid.add(1, 2);
		tValid.add(4, 5);
		tValid.add(7, 8);
		try {
			IntervalSetOps.addAll(tValid, new IntervalSet(Arrays.asList(null, Interval.of(10, 11), Interval.of(12, 13))));
			fail("expected NullPointerException from add(null)");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}

		// Overflow-safe IntervalSet.get(int) across full int range
		IntervalSet byIdx = new IntervalSet();
		byIdx.add(10, 12);
		byIdx.add(20, 21);
		assertEquals(-1, byIdx.get(-1));
		assertEquals(10, byIdx.get(0));
		assertEquals(12, byIdx.get(2));
		assertEquals(20, byIdx.get(3));
		assertEquals(21, byIdx.get(4));
		assertEquals(-1, byIdx.get(5));
		IntervalSet fullRange = IntervalSet.of(Integer.MIN_VALUE, Integer.MAX_VALUE);
		assertEquals(Integer.MIN_VALUE, fullRange.get(0));
		assertEquals(Integer.MIN_VALUE + 100, fullRange.get(100));

		// IntervalSetOps.tryAppendSortedOther L360-361: non-empty target + >=3 invalid intervals in other (hasPrev == false!)
		IntervalSet nonEmptyT = new IntervalSet();
		nonEmptyT.add(1, 2);
		IntervalSet allInvalidOther = new IntervalSet(Arrays.asList(
			Interval.of(5, 2), Interval.of(9, 3), Interval.of(12, 4)));
		IntervalSetOps.addAll(nonEmptyT, allInvalidOther);
		assertEquals(2, nonEmptyT.size());
	}
}
