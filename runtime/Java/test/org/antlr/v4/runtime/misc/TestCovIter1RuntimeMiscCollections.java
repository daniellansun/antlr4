/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@code org.antlr.v4.runtime.misc} collections, set algebra,
 * utilities, and interpreter data parsing.
 */
public class TestCovIter1RuntimeMiscCollections {

	@Rule
	public TemporaryFolder tmpDir = new TemporaryFolder();

	private static IntervalSet readonlyOf(int... pairs) {
		IntervalSet s = new IntervalSet();
		for (int i = 0; i < pairs.length; i += 2) {
			s.add(pairs[i], pairs[i + 1]);
		}
		s.setReadonly(true);
		return s;
	}

	private static IntervalSet rawIntervalSet(List<Interval> backing) {
		return new IntervalSet(backing);
	}

	@Test
	public void testIntervalSetOpsIntersectsAndSubsetFastPaths() {
		IntervalSet empty = new IntervalSet();
		IntervalSet smallRo = readonlyOf(1, 3);
		IntervalSet smallMut = IntervalSet.of(2, 4);
		IntervalSet highOnlyRo = readonlyOf(20000, 20005); // hasAsciiMask=true, asciiLo=asciiHi=0, fastBits=null
		IntervalSet asciiAndHighRo = readonlyOf(65, 66, 20000, 20005);
		IntervalSet asciiOtherAndHighRo = readonlyOf(67, 68, 20000, 20005);
		IntervalSet asciiAndHighMut = new IntervalSet();
		asciiAndHighMut.add(65, 66);
		asciiAndHighMut.add(20000, 20005);

		// intersects null / empty / mixed fastBits / asciiMask / self-identity paths
		assertFalse(IntervalSetOps.intersects(null, smallRo));
		assertFalse(IntervalSetOps.intersects(smallRo, null));
		assertFalse(IntervalSetOps.intersects(empty, smallRo));
		assertFalse(IntervalSetOps.intersects(smallRo, empty));

		assertTrue(IntervalSetOps.intersects(smallRo, smallMut));
		assertTrue(IntervalSetOps.intersects(smallMut, smallRo));
		assertTrue(IntervalSetOps.intersects(smallRo, readonlyOf(3, 5)));
		assertFalse(IntervalSetOps.intersects(smallRo, readonlyOf(10, 12)));

		// Both have asciiMask, zero ASCII overlap, non-ASCII overlap
		assertTrue(IntervalSetOps.intersects(asciiAndHighRo, asciiOtherAndHighRo));
		// One has asciiMask, other does not
		assertTrue(IntervalSetOps.intersects(asciiAndHighRo, asciiAndHighMut));
		assertTrue(IntervalSetOps.intersects(asciiAndHighMut, asciiAndHighRo));
		// Self-intersection with hasAsciiMask=true, asciiLo==0, asciiHi==0, fastBits==null (L47-48)
		assertTrue(IntervalSetOps.intersects(highOnlyRo, highOnlyRo));
		// Self-intersection with mutable set (a == b, fastBits == null, !hasAsciiMask)
		assertTrue(IntervalSetOps.intersects(smallMut, smallMut));

		// isSubsetOf null / empty / mixed fastBits / asciiMask paths
		assertTrue(IntervalSetOps.isSubsetOf(null, smallRo));
		assertTrue(IntervalSetOps.isSubsetOf(empty, smallRo));
		assertFalse(IntervalSetOps.isSubsetOf(smallRo, null));
		assertFalse(IntervalSetOps.isSubsetOf(smallRo, empty));

		assertFalse(IntervalSetOps.isSubsetOf(smallRo, smallMut));
		assertFalse(IntervalSetOps.isSubsetOf(smallMut, smallRo));
		assertTrue(IntervalSetOps.isSubsetOf(readonlyOf(2, 3), smallMut));
		assertTrue(IntervalSetOps.isSubsetOf(IntervalSet.of(1, 2), smallRo));

		// asciiMask combinations in isSubsetOf
		assertFalse(IntervalSetOps.isSubsetOf(asciiAndHighRo, asciiOtherAndHighRo));
		assertTrue(IntervalSetOps.isSubsetOf(highOnlyRo, asciiAndHighRo));
		assertTrue(IntervalSetOps.isSubsetOf(asciiAndHighRo, asciiAndHighMut));
		assertTrue(IntervalSetOps.isSubsetOf(asciiAndHighMut, asciiAndHighRo));
	}

	@Test
	public void testIntervalSetOpsAdvanceGallopAndLinearAdvance() {
		Interval invalid = new Interval(10, 5);

		// Empty / start >= size
		List<Interval> one = Collections.singletonList(Interval.of(1, 2));
		assertEquals(1, IntervalSetOps.advanceGallop(one, 1, 1, 5));

		// All null / inverted entries -> prev reaches size
		List<Interval> allBad = Arrays.asList(null, invalid, null);
		assertEquals(3, IntervalSetOps.advanceGallop(allBad, 0, 3, 5));

		// Leading null and inverted skipped, then immediate match iv.b >= target
		List<Interval> skipToMatch = Arrays.asList(null, invalid, Interval.of(4, 8), Interval.of(10, 12));
		assertEquals(2, IntervalSetOps.advanceGallop(skipToMatch, 0, skipToMatch.size(), 6));

		// Bound equals size immediately (single valid element < target)
		assertEquals(1, IntervalSetOps.advanceGallop(one, 0, 1, 5));

		// Hit null at bound in gallop loop -> linearAdvance finds match AND reaches end
		List<Interval> nullAtBound = Arrays.asList(
			Interval.of(1, 2), null, Interval.of(5, 6), Interval.of(9, 10));
		assertEquals(2, IntervalSetOps.advanceGallop(nullAtBound, 0, nullAtBound.size(), 6));
		assertEquals(4, IntervalSetOps.advanceGallop(nullAtBound, 0, nullAtBound.size(), 99));

		// Hit inverted at bound in gallop loop -> linearAdvance
		List<Interval> invAtBound = Arrays.asList(
			Interval.of(1, 2), invalid, Interval.of(7, 8));
		assertEquals(2, IntervalSetOps.advanceGallop(invAtBound, 0, invAtBound.size(), 7));

		// Step exceeds remaining (step > size - bound) clamping bound = size
		List<Interval> gallopClamp = Arrays.asList(
			Interval.of(1, 2), Interval.of(3, 4), Interval.of(5, 6),
			Interval.of(7, 8), Interval.of(9, 10));
		assertEquals(5, IntervalSetOps.advanceGallop(gallopClamp, 0, gallopClamp.size(), 50));
		assertEquals(4, IntervalSetOps.advanceGallop(gallopClamp, 0, gallopClamp.size(), 9));

		// Binary search hits null and inverted at mid -> linearAdvance fallback:
		// prev=0 -> bound=1(step=1->2) -> prev=1, bound=2(step=2->4) -> prev=2, bound=4(step=4->8) -> lo=5, hi=8 -> mid=6.
		List<Interval> nullAtBinaryMid = Arrays.asList(
			Interval.of(1, 1),    // 0
			Interval.of(2, 2),    // 1 (bound 1, step 1 -> bound=2, step=2)
			Interval.of(3, 3),    // 2 (bound 2, step 2 -> bound=4, step=4)
			Interval.of(4, 4),    // 3
			Interval.of(5, 5),    // 4 (bound 4, step 4 -> bound=8, step=8; prev=4)
			Interval.of(6, 6),    // 5
			null,                 // 6: mid of [5, 8) = 6!
			Interval.of(80, 85),  // 7
			Interval.of(100, 101) // 8 (bound 8 >= 82 -> break; lo=5, hi=8 -> mid=6!)
		);
		assertEquals(7, IntervalSetOps.advanceGallop(nullAtBinaryMid, 0, nullAtBinaryMid.size(), 82));

		List<Interval> invAtBinaryMid = new ArrayList<Interval>(nullAtBinaryMid);
		invAtBinaryMid.set(6, invalid);
		assertEquals(7, IntervalSetOps.advanceGallop(invAtBinaryMid, 0, invAtBinaryMid.size(), 82));
	}

	@Test
	public void testIntervalSetOpsAddAllTailMergeAndSpillPaths() {
		Interval invalid = new Interval(10, 5);

		// other.intervals == null
		IntervalSet target = IntervalSet.of(1, 2);
		IntervalSet nullBacking = rawIntervalSet(null);
		IntervalSetOps.addAll(target, nullBacking);
		assertEquals(IntervalSet.of(1, 2), target);

		// appendMonotonicInPlace: all invalid/null -> hasCur == false
		IntervalSet emptyTarget = new IntervalSet();
		IntervalSet allBadOther = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(null, invalid)));
		IntervalSetOps.addAll(emptyTarget, allBadOther);
		assertTrue(emptyTarget.isNil());

		// appendMonotonicInPlace: overlapping intervals leaving curIv == null at final flush
		IntervalSet overlapOther = rawIntervalSet(new ArrayList<Interval>(
			Arrays.asList(Interval.of(1, 5), Interval.of(3, 8))));
		IntervalSetOps.addAll(emptyTarget, overlapOther);
		assertEquals(IntervalSet.of(1, 8), emptyTarget);

		// tryTailMergeInPlace: null & inverted inside other, subsumed interval (iv.b <= curB),
		// modifiedLast flushed before disjoint interval, and modifiedLast flushed at end
		IntervalSet tailTarget = new IntervalSet();
		tailTarget.add(1, 2);
		tailTarget.add(10, 15);
		List<Interval> tailList = new ArrayList<Interval>(Arrays.asList(
			Interval.of(10, 12), // subsumed: iv.b <= curB (12 <= 15)
			null,
			invalid,
			Interval.of(14, 18), // extends curB to 18 -> modifiedLast = true
			Interval.of(25, 27), // disjoint -> flushes modifiedLast (10..18)
			Interval.of(27, 30)  // extends last to 30 -> modifiedLast = true at loop exit
		));
		IntervalSetOps.addAll(tailTarget, rawIntervalSet(tailList));
		assertEquals("{1..2, 10..18, 25..30}", tailTarget.toString());

		// tryTailMergeInPlace ending without modifiedLast
		IntervalSet tailTarget2 = new IntervalSet();
		tailTarget2.add(1, 2);
		tailTarget2.add(5, 6);
		IntervalSetOps.addAll(tailTarget2, rawIntervalSet(Arrays.asList(
			Interval.of(10, 11), Interval.of(20, 21), Interval.of(30, 31))));
		assertEquals("{1..2, 5..6, 10..11, 20..21, 30..31}", tailTarget2.toString());

		// L282 branches: lastMine null / inverted, firstOther null / inverted, plus isSortedValid branches
		IntervalSet oAllInv = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			invalid, invalid, invalid)));
		IntervalSet tNullLast = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(1, 2), Interval.of(4, 5), null)));
		IntervalSetOps.addAll(tNullLast, oAllInv);
		assertEquals(3, tNullLast.getIntervals().size());

		IntervalSet oThree = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(10, 11), Interval.of(13, 14), Interval.of(16, 17))));
		IntervalSet tInvLast = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(1, 2), Interval.of(4, 5), invalid)));
		IntervalSetOps.addAll(tInvLast, oThree);
		assertTrue(tInvLast.contains(16));

		// Trigger isSortedValid with first == null and first inverted on bList (other)
		IntervalSet tGood = new IntervalSet();
		tGood.add(10, 11);
		tGood.add(20, 21);
		tGood.add(30, 31);
		IntervalSet oFirstInv = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			invalid, Interval.of(1, 2), Interval.of(4, 5))));
		IntervalSetOps.addAll(tGood, oFirstInv);
		assertTrue(tGood.contains(1));
		assertTrue(tGood.contains(5));

		// Trigger isSortedValid with null / inverted / unsorted at i >= 1 in bList
		IntervalSet oSecondInv = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(1, 1), invalid, Interval.of(7, 7))));
		IntervalSetOps.addAll(tGood, oSecondInv);
		assertTrue(tGood.contains(7));

		IntervalSet oUnsorted = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(8, 8), Interval.of(3, 3), Interval.of(9, 9))));
		IntervalSetOps.addAll(tGood, oUnsorted);
		assertTrue(tGood.contains(3));
		assertTrue(tGood.contains(9));

		// Trigger isSortedValid with first == null on aList (catch NPE? No, aList has first==null only if we don't deref it in add)
		// Wait: if bList has first == null, addAllOneByOne calls target.add(null) which throws NPE.
		// Instead put null at aList[0] (size 3) and bList=[inv, inv, inv] (all skipped by target.add!)
		IntervalSet tFirstNull = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			null, Interval.of(5, 6), Interval.of(8, 9))));
		IntervalSetOps.addAll(tFirstNull, oAllInv);
		assertEquals(3, tFirstNull.getIntervals().size());

		// Put null at aList[1] and bList=[inv, inv, inv] -> covers isSortedValid L404 iv == null!
		IntervalSet tSecondNull = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			Interval.of(1, 2), null, Interval.of(8, 9))));
		IntervalSetOps.addAll(tSecondNull, oAllInv);
		assertEquals(3, tSecondNull.getIntervals().size());

		// Also cover L282 firstOther == null (when lastMine is valid):
		IntervalSet tValidForNullFirst = new IntervalSet();
		tValidForNullFirst.add(1, 2);
		tValidForNullFirst.add(4, 5);
		tValidForNullFirst.add(7, 8);
		IntervalSet oNullFirstOnly = rawIntervalSet(new ArrayList<Interval>(Arrays.asList(
			null, Interval.of(10, 11), Interval.of(12, 13))));
		try {
			IntervalSetOps.addAll(tValidForNullFirst, oNullFirstOnly);
			fail("expected NullPointerException from add(null)");
		}
		catch (NullPointerException expected) {
			// Reached L282 firstOther == null and L398 first == null before addAllOneByOne.
		}

		// Trigger emitOverflow with written > 0 (L498-499):
		// a = [0..0, 10..10, 20..20], b = [2..2, 4..4, 6..6]
		// ia=1 emits 0..0 into a[0] (w=1), then b emits 2..2 while w=1 == ia=1 and ia < aSize -> spills with written=1!
		IntervalSet spillTarget = new IntervalSet();
		spillTarget.add(0);
		spillTarget.add(10);
		spillTarget.add(20);
		IntervalSet spillOther = new IntervalSet();
		spillOther.add(2);
		spillOther.add(4);
		spillOther.add(6);
		IntervalSetOps.addAll(spillTarget, spillOther);
		assertEquals("{0, 2, 4, 6, 10, 20}", spillTarget.toString());
	}

	@Test
	public void testIntervalAndIntervalSetEdgeBranches() {
		// Interval.startsBeforeNonDisjoint & disjoint
		Interval i12 = Interval.of(1, 2);
		Interval i25 = Interval.of(2, 5);
		Interval i56 = Interval.of(5, 6);
		assertFalse(i12.startsBeforeNonDisjoint(i56)); // a<=other.a true, b>=other.a false
		assertFalse(i56.startsBeforeNonDisjoint(i12)); // a<=other.a false
		assertTrue(i12.startsBeforeNonDisjoint(i25));  // both true
		assertTrue(i12.disjoint(i56));                 // startsBeforeDisjoint true
		assertTrue(i56.disjoint(i12));                 // startsBeforeDisjoint false, startsAfterDisjoint true
		assertFalse(i12.disjoint(i25));                // both false

		// IntervalSet with null backing list
		IntervalSet nilNull = rawIntervalSet(null);
		assertTrue(nilNull.isNil());
		assertEquals(Token.INVALID_TYPE, nilNull.getSingleElement());
		assertEquals(Token.INVALID_TYPE, new IntervalSet().getSingleElement());
		assertEquals(Token.INVALID_TYPE, IntervalSet.of(1, 2).getSingleElement());
		assertEquals(7, IntervalSet.of(7).getSingleElement());
		assertEquals("{}", nilNull.toString(false));
		assertEquals("{}", nilNull.toString(VocabularyImpl.EMPTY_VOCABULARY));
		assertEquals(-1, nilNull.get(0));

		// IntervalSet.equals: shared backing list (a == b), one null / both null, null elements, a/b mismatch
		List<Interval> shared = new ArrayList<Interval>(Collections.singletonList(Interval.of(3, 5)));
		assertEquals(rawIntervalSet(shared), rawIntervalSet(shared));
		assertEquals(rawIntervalSet(null), rawIntervalSet(null));
		assertNotEquals(nilNull, IntervalSet.of(1));
		assertNotEquals(IntervalSet.of(1), nilNull);

		IntervalSet withNullElem = rawIntervalSet(Collections.<Interval>singletonList(null));
		IntervalSet withValidElem = rawIntervalSet(Collections.singletonList(Interval.of(1, 2)));
		assertNotEquals(withNullElem, withValidElem);
		assertNotEquals(withValidElem, withNullElem);
		assertEquals(withNullElem, rawIntervalSet(Collections.<Interval>singletonList(null)));
		assertNotEquals(IntervalSet.of(1, 2), IntervalSet.of(1, 3));
		assertNotEquals(IntervalSet.of(1, 3), IntervalSet.of(2, 3));

		// IntervalSet.get(i) skips inverted interval (span <= 0)
		IntervalSet withInv = rawIntervalSet(Arrays.asList(new Interval(5, 2), Interval.of(10, 12)));
		assertEquals(10, withInv.get(0));
		assertEquals(12, withInv.get(2));
		assertEquals(-1, withInv.get(3));

		// IntervalSet.setReadonly(false) on mutable and idempotent setReadonly(true)
		IntervalSet ro = IntervalSet.of(1, 3);
		ro.setReadonly(false);
		assertFalse(ro.isReadonly());
		ro.setReadonly(true);
		ro.setReadonly(true);
		assertTrue(ro.isReadonly());
	}

	private static final class CollidingComparator extends AbstractEqualityComparator<String> {
		@Override
		public int hashCode(String obj) {
			return 7;
		}

		@Override
		public boolean equals(String a, String b) {
			return a == null ? b == null : a.equals(b);
		}
	}

	private static final class TestableFlexibleHashMap extends FlexibleHashMap<String, String> {
		TestableFlexibleHashMap(AbstractEqualityComparator<? super String> cmp, int initialCap) {
			super(cmp, initialCap, 4);
		}

		void appendNullEntryToBucket(String key) {
			int b = getBucket(key);
			LinkedList<Entry<String, String>> bucket = buckets[b];
			if (bucket != null) {
				bucket.add(null);
			}
		}

		void triggerExpand() {
			expand();
		}
	}

	@Test
	public void testFlexibleHashMapAndOrderedHashSetAndUtils() {
		TestableFlexibleHashMap map = new TestableFlexibleHashMap(new CollidingComparator(), 2);
		assertTrue(map.isEmpty());
		map.put("a", "1");
		assertFalse(map.isEmpty());
		map.put("b", "2");
		String table = map.toTableString();
		assertTrue(table.contains("a:1 b:2"));

		// Add a trailing null Entry to cover defensive null-sentinel checks in hashCode/toString/toTableString/rehashBucket
		int hcBeforeNull = map.hashCode();
		map.appendNullEntryToBucket("a");
		assertEquals(hcBeforeNull, map.hashCode());
		assertTrue(map.toString().contains("a:1"));
		assertTrue(map.toTableString().contains("_"));
		map.triggerExpand();
		assertEquals("1", map.get("a"));
		assertEquals("2", map.get("b"));

		// OrderedHashSet with null elements list via subclass
		OrderedHashSet<String> nullEls = new OrderedHashSet<String>() {
			{
				this.elements = null;
			}
		};
		assertFalse(nullEls.equals(new OrderedHashSet<String>()));

		// Utils.sequence empty string branch
		assertEquals("", Utils.sequence(5, ""));
		assertEquals("", Utils.sequence(0, "x"));
		assertEquals("xxx", Utils.sequence(3, "x"));
	}

	@Test
	public void testArray2DHashSetFullBucketBranches() {
		AbstractEqualityComparator<String> colliding = new CollidingComparator();
		Array2DHashSet<String> set = new Array2DHashSet<String>(colliding, 4, 2);
		assertTrue(set.isEmpty());

		// Add exactly 2 colliding elements to fill initialBucketCapacity=2 completely (no trailing null!)
		assertTrue(set.add("k1"));
		assertTrue(set.add("k2"));
		assertFalse(set.isEmpty());

		// Full-bucket loop exits without hitting null:
		assertNull(set.get("missing"));
		int fullBucketHash = set.hashCode();
		assertEquals(fullBucketHash, set.hashCode());
		Array2DHashSet<?> rawView = set;
		assertEquals(2, rawView.toArray().length);
		String[] typed = set.toArray(new String[2]);
		assertEquals(2, typed.length);
		assertTrue(set.toString().contains("k1") && set.toString().contains("k2"));

		// containsAll(Array2DHashSet): both full-bucket match (true) and mismatch (false)
		Array2DHashSet<String> otherSame = new Array2DHashSet<String>(colliding, 4, 2);
		otherSame.add("k1");
		otherSame.add("k2");
		assertEquals(fullBucketHash, otherSame.hashCode());
		assertTrue(set.containsAll(otherSame));

		Array2DHashSet<String> otherExtra = new Array2DHashSet<String>(colliding, 4, 2);
		otherExtra.add("k1");
		otherExtra.add("k3");
		assertFalse(set.containsAll(otherExtra));

		// addAll: one existing (distinct String instance -> existing != o -> changed=true) and one fresh
		assertTrue(set.addAll(Collections.singletonList(new String("k1"))));
		assertFalse(set.addAll(Collections.singletonList("k3")));
		assertEquals(3, set.size());

		// expand() with 3 colliding elements when initialBucketCapacity=2 -> triggers bucket doubling at L173
		set.expand();
		assertEquals(3, set.size());
		assertTrue(set.contains("k1") && set.contains("k2") && set.contains("k3"));

		// retainAll removing first slot (k1) and keeping later slot (k2) -> triggers i != j shift at L355-356
		assertTrue(set.retainAll(Collections.singletonList("k2")));
		assertEquals(1, set.size());
		assertTrue(set.contains("k2"));
		assertFalse(set.contains("k1"));
	}

	@Test
	public void testIntegerListBoundsBranches() {
		IntegerList list = new IntegerList();
		list.add(10);
		list.add(20);
		list.add(30);

		// removeRange: cover all 4 OOB conditions
		try { list.removeRange(-1, 1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.removeRange(0, -1); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.removeRange(4, 3); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.removeRange(0, 4); fail(); } catch (IndexOutOfBoundsException expected) {}

		// binarySearch: cover all 4 OOB conditions
		try { list.binarySearch(-1, 1, 10); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.binarySearch(0, -1, 10); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.binarySearch(4, 3, 10); fail(); } catch (IndexOutOfBoundsException expected) {}
		try { list.binarySearch(0, 4, 10); fail(); } catch (IndexOutOfBoundsException expected) {}

		// ensureCapacity: negative and > MAX_ARRAY_SIZE
		try { list.ensureCapacity(-1); fail(); } catch (OutOfMemoryError expected) {}
		try { list.ensureCapacity(Integer.MAX_VALUE); fail(); } catch (OutOfMemoryError expected) {}

		// Valid operation still works
		list.removeRange(1, 2);
		assertArrayEquals(new int[]{10, 30}, list.toArray());
		assertEquals(1, list.binarySearch(0, 2, 30));
	}

	private File writeTempInterp(String name, String content) throws IOException {
		File f = tmpDir.newFile(name);
		try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
			w.write(content);
		}
		return f;
	}

	@Test
	public void testInterpreterDataReaderTruncatedAndMalformedFiles() throws IOException {
		// 1. Truncated during token literal names (while exits at EOF -> next line null -> NPE)
		File f1 = writeTempInterp("t1.interp", "token literal names:\n'a'\n");
		try { InterpreterDataReader.parseFile(f1.getPath()); fail(); } catch (RuntimeException expected) {}

		// 2. Truncated during token symbolic names
		File f2 = writeTempInterp("t2.interp", "token literal names:\n\ntoken symbolic names:\nID\n");
		try { InterpreterDataReader.parseFile(f2.getPath()); fail(); } catch (RuntimeException expected) {}

		// 3. Truncated during rule names
		File f3 = writeTempInterp("t3.interp", "token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n");
		try { InterpreterDataReader.parseFile(f3.getPath()); fail(); } catch (RuntimeException expected) {}

		// 4. Truncated during channel names -> line == null at mode names check (L100, L107)
		File f4 = writeTempInterp("t4.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\nchannel names:\nDEFAULT_TOKEN_CHANNEL\n");
		try { InterpreterDataReader.parseFile(f4.getPath()); fail(); } catch (RuntimeException expected) {}

		// 5. Truncated during mode names -> line == null at atn check (L110, L121-122)
		File f5 = writeTempInterp("t5.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\nchannel names:\n\nmode names:\nDEFAULT_MODE\n");
		try { InterpreterDataReader.parseFile(f5.getPath()); fail(); } catch (RuntimeException expected) {}

		// 6. Truncated right after rule names blank line (L117 line == null -> L121)
		File f6 = writeTempInterp("t6.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n");
		try { InterpreterDataReader.parseFile(f6.getPath()); fail(); } catch (RuntimeException expected) {}

		// 7. Unexpected header instead of "atn:" (L121 !line.equals("atn:"))
		File f7 = writeTempInterp("t7.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\nnot_atn:\n");
		try { InterpreterDataReader.parseFile(f7.getPath()); fail(); } catch (RuntimeException expected) {}

		// 8. Truncated right after "atn:" (L124-125 line == null)
		File f8 = writeTempInterp("t8.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n");
		try { InterpreterDataReader.parseFile(f8.getPath()); fail(); } catch (RuntimeException expected) {}

		// 9. Payload starting with '[' without closing ']' (L127 false2)
		File f9 = writeTempInterp("t9.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n[3, 0\n");
		try { InterpreterDataReader.parseFile(f9.getPath()); fail(); } catch (RuntimeException expected) {}

		// 10. Empty bracket payload "[]" (L130 payload.isEmpty() true -> ATNDeserializer fails on empty char[])
		File f10 = writeTempInterp("t10.interp",
			"token literal names:\n\ntoken symbolic names:\n\nrule names:\ns\n\n\natn:\n[]\n");
		try { InterpreterDataReader.parseFile(f10.getPath()); fail(); } catch (RuntimeException expected) {}
	}
}
