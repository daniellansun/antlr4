/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for {@code org.antlr.v4.runtime.misc} collection types:
 * {@link IntegerList}, {@link IntegerStack}, {@link Array2DHashSet},
 * {@link FlexibleHashMap}, {@link OrderedHashSet}, {@link DoubleKeyMap}, and {@link MultiMap}.
 */
public class TestMiscCollections {

	private static final class CollidingComparator extends AbstractEqualityComparator<String> {
		@Override public int hashCode(String obj) { return 7; }
		@Override public boolean equals(String a, String b) { return a == null ? b == null : a.equals(b); }
	}

	private static final class TestableFlexibleHashMap extends FlexibleHashMap<String, String> {
		TestableFlexibleHashMap(AbstractEqualityComparator<? super String> cmp, int initialCap) {
			super(cmp, initialCap, 4);
		}

		void appendNullEntryToBucket(String key) {
			LinkedList<Entry<String, String>> bucket = buckets[getBucket(key)];
			if (bucket != null) {
				bucket.add(null);
			}
		}

		void triggerExpand() {
			expand();
		}
	}

	@Test
	public void integerListCoreBoundsTrimAndOverflow() {
		IntegerList empty = new IntegerList();
		assertTrue(empty.isEmpty() && empty.size() == 0);
		assertArrayEquals(new int[0], empty.toArray());
		assertEquals("[]", empty.toString());
		assertTrue(new IntegerList(0).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> new IntegerList(-1));

		// Capacity growth, copy ctors, addAll, get/set/contains
		IntegerList cap16 = new IntegerList(16);
		assertEquals("[]", new IntegerList(cap16).toString());
		cap16.trimToSize();

		final IntegerList list = new IntegerList(1);
		list.add(10);
		assertEquals("[10]", list.toString());
		list.addAll(new int[] { 20, 30 });
		IntegerList extra = new IntegerList();
		extra.add(40);
		list.addAll(extra);
		list.addAll(Arrays.asList(50));
		assertEquals("[10, 20, 30, 40, 50]", list.toString());
		assertEquals(20, list.set(1, 25));
		assertEquals(25, list.get(1));
		assertTrue(list.contains(25) && !list.contains(99));

		IntegerList copy = new IntegerList(list);
		assertEquals(list, copy);
		assertEquals(list.hashCode(), copy.hashCode());
		assertTrue(list.equals(list));
		assertFalse(list.equals(null) || list.equals(Arrays.asList(10, 25, 30, 40, 50)));
		copy.add(60);
		assertFalse(list.equals(copy));
		IntegerList diffVal = new IntegerList(list);
		diffVal.set(0, 99);
		assertFalse(list.equals(diffVal));
		assertArrayEquals(new int[] { 1, 2 }, new IntegerList(Arrays.asList(1, 2)).toArray());

		// removeAt, removeRange, sort, binarySearch, trimToSize, clear
		assertEquals(30, list.removeAt(2));
		list.removeRange(1, 3);
		list.removeRange(0, 0);
		assertArrayEquals(new int[] { 10, 50 }, list.toArray());
		list.add(30);
		list.trimToSize();
		list.trimToSize();
		list.sort();
		assertArrayEquals(new int[] { 10, 30, 50 }, list.toArray());
		assertEquals(1, list.binarySearch(30));
		assertTrue(list.binarySearch(99) < 0);
		assertEquals(0, list.binarySearch(0, 2, 10));
		assertTrue(list.binarySearch(0, 2, 50) < 0);

		// All OOB / IAE / OOME bounds
		ThrowingRunnable[] oob = {
			new ThrowingRunnable() { @Override public void run() { list.get(-1); } },
			new ThrowingRunnable() { @Override public void run() { list.get(3); } },
			new ThrowingRunnable() { @Override public void run() { list.set(-1, 0); } },
			new ThrowingRunnable() { @Override public void run() { list.set(3, 0); } },
			new ThrowingRunnable() { @Override public void run() { list.removeRange(-1, 1); } },
			new ThrowingRunnable() { @Override public void run() { list.removeRange(0, -1); } },
			new ThrowingRunnable() { @Override public void run() { list.removeRange(4, 3); } },
			new ThrowingRunnable() { @Override public void run() { list.removeRange(0, 4); } },
			new ThrowingRunnable() { @Override public void run() { list.binarySearch(-1, 1, 10); } },
			new ThrowingRunnable() { @Override public void run() { list.binarySearch(0, -1, 10); } },
			new ThrowingRunnable() { @Override public void run() { list.binarySearch(4, 3, 10); } },
			new ThrowingRunnable() { @Override public void run() { list.binarySearch(0, 4, 10); } }
		};
		for (ThrowingRunnable fn : oob) {
			assertThrows(IndexOutOfBoundsException.class, fn);
		}
		assertThrows(IllegalArgumentException.class, () -> list.removeRange(2, 1));
		assertThrows(IllegalArgumentException.class, () -> list.binarySearch(2, 1, 10));
		assertThrows(OutOfMemoryError.class, () -> list.ensureCapacity(-1));
		assertThrows(OutOfMemoryError.class, () -> list.ensureCapacity(Integer.MAX_VALUE));
		assertThrows(OutOfMemoryError.class, new ThrowingRunnable() {
			@Override public void run() {
				new IntegerList().addAll(new AbstractCollection<Integer>() {
					@Override public int size() { return Integer.MAX_VALUE; }
					@Override public Iterator<Integer> iterator() { return Collections.emptyIterator(); }
				});
			}
		});

		// trim(maxRetained) & computeGrownLength
		final IntegerList tr = new IntegerList(256);
		assertThrows(IllegalArgumentException.class, () -> tr.trim(-1));
		tr.trim(256);
		tr.trim(64);
		tr.trim(0);
		for (int i = 0; i < 100; i++) tr.add(i);
		tr.ensureCapacity(512);
		tr.trim(128);
		assertEquals(100, tr.size());
		tr.trim(32);
		assertEquals(100, tr.size());
		assertEquals(0, tr.get(0));
		assertEquals(99, tr.get(99));
		assertEquals(4, IntegerList.computeGrownLength(0, 1));
		assertEquals(Integer.MAX_VALUE - 8, IntegerList.computeGrownLength(1_600_000_000, 1_600_000_001));
		assertEquals(Integer.MAX_VALUE - 8, IntegerList.computeGrownLength(1_600_000_000, Integer.MAX_VALUE));

		list.clear();
		assertTrue(list.isEmpty());
		assertEquals(0, list.toCharArray().length);
	}

	@Test
	public void integerStackPushPopPeekAndErrors() {
		final IntegerStack stack = new IntegerStack();
		assertThrows(IndexOutOfBoundsException.class, () -> stack.peek());
		assertThrows(IndexOutOfBoundsException.class, () -> stack.pop());
		for (int i = 0; i < 32; i++) stack.push(i);
		assertEquals(31, stack.peek());
		for (int i = 31; i >= 0; i--) {
			assertEquals(i, stack.pop());
			assertEquals(i, stack.size());
		}
		assertTrue(stack.isEmpty());

		IntegerStack s1 = new IntegerStack(4);
		assertEquals(-1, s1.peekOrDefault(-1));
		s1.addAll(new int[0]);
		s1.addAll(new IntegerList());
		s1.addAll(Collections.<Integer>emptyList());
		s1.sort();
		s1.addAll(new int[] { 10, 20 });
		IntegerList more = new IntegerList();
		more.add(30);
		s1.addAll(more);
		s1.addAll(Arrays.asList(5, 15));
		s1.set(0, 99);
		s1.set(s1.size() - 1, 42);
		assertEquals(42, s1.peekOrDefault(-1));
		s1.sort();
		assertEquals(99, s1.peek());
		s1.removeAt(s1.size() - 1);
		assertEquals(42, s1.peek());
		s1.removeRange(0, s1.size());
		s1.push(7);
		assertEquals(7, s1.removeAt(0));
		s1.push(1);
		s1.push(2);
		IntegerStack s2 = new IntegerStack(s1);
		assertEquals(2, s2.pop());
		assertEquals(2, s1.size());
		s1.removeRange(0, 1);
		assertEquals(2, s1.pop());
		assertTrue(s1.isEmpty());
	}

	@Test
	public void array2DHashSetCoreCollisionsExpansionAndBulkOps() {
		Array2DHashSet<String> set = new Array2DHashSet<String>();
		assertTrue(set.isEmpty());
		assertEquals("{}", set.toString());
		String a1 = new String("a"), a2 = new String("a");
		assertTrue(set.add(a1));
		assertFalse(set.isEmpty());
		assertFalse(set.add(a2));
		assertSame(a1, set.getOrAdd(a2));
		assertSame(a1, set.get(a2));
		assertNull(set.get("missing"));
		assertNull(set.get(null));
		assertTrue(set.contains(new String("a")));
		assertFalse(set.contains("b") || set.contains(null) || set.containsFast(null));
		assertTrue(set.remove(new String("a")));
		assertFalse(set.remove(new String("a")) || set.remove(null));
		assertTrue(set.isEmpty());

		// Comparator ctors, expansion & bucket growth
		Array2DHashSet<String> cmpSet = new Array2DHashSet<String>(ObjectEqualityComparator.INSTANCE);
		cmpSet.add("x");
		assertTrue(cmpSet.contains("x"));
		Array2DHashSet<Integer> ints = new Array2DHashSet<Integer>(null, 2, 1);
		for (int i = 0; i < 50; i++) assertTrue(ints.add(Integer.valueOf(i)));
		ints.add(Integer.valueOf(200));
		assertFalse(ints.add(Integer.valueOf(200)));
		Array2DHashSet<String> strings = new Array2DHashSet<String>(null, 2, 1);
		for (int i = 0; i < 50; i++) strings.add(new String("v" + i));
		assertFalse(strings.add(new String("v0")));
		assertTrue(strings.contains(new String("v49")));

		// Equals, hashCode, toArray, iterator
		Array2DHashSet<String> ea = new Array2DHashSet<String>(), eb = new Array2DHashSet<String>();
		assertTrue(ea.equals(ea) && !ea.equals(null) && !ea.equals("x"));
		ea.add("x");
		ea.add("y");
		eb.add("y");
		eb.add("x");
		assertEquals(ea, eb);
		assertEquals(ea.hashCode(), eb.hashCode());
		assertTrue(ea.toString().contains("x") && ea.toTableString().length() > 0);
		assertEquals(2, ((Array2DHashSet<?>) ea).toArray().length);
		assertEquals(2, ea.toArray(new String[0]).length);
		assertEquals(5, ea.toArray(new String[5]).length);
		eb.add("z");
		assertFalse(ea.equals(eb));

		final Iterator<String> it = ea.iterator();
		String first = it.next();
		it.remove();
		assertFalse(ea.contains(first));
		assertThrows(IllegalStateException.class, () -> it.remove());
		it.next();
		assertFalse(it.hasNext());
		assertThrows(NoSuchElementException.class, () -> it.next());

		// Bulk operations (including retainAll empty/noop)
		Array2DHashSet<String> bulk = new Array2DHashSet<String>();
		bulk.addAll(Arrays.asList("a", "b", "c"));
		Array2DHashSet<String> sub = new Array2DHashSet<String>();
		sub.add("a");
		sub.add("b");
		assertTrue(bulk.containsAll(Arrays.asList("a", "b", "c")) && bulk.containsAll(sub));
		assertFalse(bulk.containsAll(Arrays.asList("a", "z")));
		assertTrue(bulk.removeAll(Arrays.asList("a", "z")));
		bulk.retainAll(Arrays.asList("b", "c", "d"));
		assertTrue(bulk.contains("b") && bulk.contains("c"));
		bulk.retainAll(Collections.singletonList("b"));
		assertTrue(bulk.contains("b") && !bulk.contains("c"));
		bulk.retainAll(Collections.<String>emptyList());
		assertFalse(bulk.contains("b"));
		bulk.clear();
		assertTrue(bulk.isEmpty());

		// Full-bucket collision paths (no trailing null slot, bucket doubling on expand, retainAll shift)
		AbstractEqualityComparator<String> colliding = new CollidingComparator();
		Array2DHashSet<String> full = new Array2DHashSet<String>(colliding, 4, 2);
		assertTrue(full.add("k1") && full.add("k2"));
		assertNull(full.get("missing"));
		int hc = full.hashCode();
		assertEquals(2, ((Array2DHashSet<?>) full).toArray().length);
		assertEquals(2, full.toArray(new String[2]).length);
		assertTrue(full.toString().contains("k1") && full.toString().contains("k2"));

		Array2DHashSet<String> same = new Array2DHashSet<String>(colliding, 4, 2);
		same.add("k1");
		same.add("k2");
		assertEquals(hc, same.hashCode());
		assertTrue(full.containsAll(same));
		Array2DHashSet<String> diff = new Array2DHashSet<String>(colliding, 4, 2);
		diff.add("k1");
		diff.add("k3");
		assertFalse(full.containsAll(diff));

		assertTrue(full.addAll(Collections.singletonList(new String("k1"))));
		assertFalse(full.addAll(Collections.singletonList("k3")));
		full.expand();
		assertEquals(3, full.size());
		assertTrue(full.retainAll(Collections.singletonList("k2")));
		assertEquals(1, full.size());
		assertTrue(full.contains("k2") && !full.contains("k1"));
	}

	@Test
	public void flexibleHashMapAndOrderedHashSetAndMaps() {
		final FlexibleHashMap<String, Integer> map = new FlexibleHashMap<String, Integer>();
		assertTrue(map.isEmpty());
		assertEquals("{}", map.toString());
		assertNull(map.put("a", 1));
		assertFalse(map.isEmpty());
		assertEquals(Integer.valueOf(1), map.put("a", 2));
		assertEquals(Integer.valueOf(2), map.get("a"));
		assertTrue(map.containsKey("a") && !map.containsKey("b") && !map.containsKey(null));
		assertNull(map.get(null));
		assertNull(map.put(null, 99));
		map.put("b", 3);
		Collection<Integer> vals = map.values();
		assertEquals(2, vals.size());
		assertTrue(vals.contains(2) && vals.contains(3));
		assertEquals(map.hashCode(), map.hashCode());
		assertTrue(map.toString().contains("a:2") && map.toTableString().length() > 0);
		assertEquals("k:5", new FlexibleHashMap.Entry<String, Integer>("k", 5).toString());

		ThrowingRunnable[] unsup = {
			new ThrowingRunnable() { @Override public void run() { map.remove("a"); } },
			new ThrowingRunnable() { @Override public void run() { map.putAll(new HashMap<String, Integer>()); } },
			new ThrowingRunnable() { @Override public void run() { map.keySet(); } },
			new ThrowingRunnable() { @Override public void run() { map.entrySet(); } },
			new ThrowingRunnable() { @Override public void run() { map.containsValue(2); } },
			new ThrowingRunnable() { @Override public void run() { map.equals(map); } }
		};
		for (ThrowingRunnable fn : unsup) {
			assertThrows(UnsupportedOperationException.class, fn);
		}
		map.clear();
		assertTrue(map.isEmpty());

		assertEquals(0, new FlexibleHashMap<String, Integer>(ObjectEqualityComparator.INSTANCE).size());
		FlexibleHashMap<Integer, String> grown = new FlexibleHashMap<Integer, String>(null, 2, 2);
		for (int i = 0; i < 30; i++) grown.put(i, "v" + i);
		assertEquals("v29", grown.get(29));

		// Colliding bucket with trailing null Entry sentinel
		TestableFlexibleHashMap colMap = new TestableFlexibleHashMap(new CollidingComparator(), 2);
		colMap.put("a", "1");
		colMap.put("b", "2");
		assertTrue(colMap.toTableString().contains("a:1 b:2"));
		int hcBefore = colMap.hashCode();
		colMap.appendNullEntryToBucket("a");
		assertEquals(hcBefore, colMap.hashCode());
		assertTrue(colMap.toString().contains("a:1") && colMap.toTableString().contains("_"));
		colMap.triggerExpand();
		assertEquals("1", colMap.get("a"));
		assertEquals("2", colMap.get("b"));

		// OrderedHashSet
		final OrderedHashSet<String> ord = new OrderedHashSet<String>();
		assertTrue(ord.add("c") && ord.add("a") && ord.add("b") && !ord.add("a"));
		assertEquals("c", ord.get(0));
		assertEquals(Arrays.asList("c", "a", "b"), ord.elements());
		assertArrayEquals(new Object[] { "c", "a", "b" }, ord.toArray());
		assertEquals("[c, a, b]", ord.toString());
		assertEquals("c", ord.set(0, "z"));
		assertTrue(ord.contains("z") && !ord.contains("c"));
		assertTrue(ord.remove(1));
		assertEquals(Arrays.asList("z", "b"), ord.elements());
		assertThrows(UnsupportedOperationException.class, () -> ord.remove("z"));
		OrderedHashSet<String> ord2 = new OrderedHashSet<String>();
		ord2.add("z");
		ord2.add("b");
		assertEquals(ord, ord2);
		assertEquals(ord.hashCode(), ord2.hashCode());
		assertFalse(ord.equals("z") || ord.equals(null));
		@SuppressWarnings("unchecked")
		OrderedHashSet<String> clone = (OrderedHashSet<String>) ord.clone();
		assertEquals(ord, clone);
		clone.set(0, "q");
		assertFalse(ord.equals(clone));
		Iterator<String> oit = ord.iterator();
		assertEquals("z", oit.next());
		assertEquals("b", oit.next());
		assertFalse(oit.hasNext());
		ord.clear();
		assertTrue(ord.isEmpty());
		OrderedHashSet<String> nullEls = new OrderedHashSet<String>() {
			{ this.elements = null; }
		};
		assertFalse(nullEls.equals(new OrderedHashSet<String>()));

		// DoubleKeyMap & MultiMap
		DoubleKeyMap<String, String, Integer> dkm = new DoubleKeyMap<String, String, Integer>();
		assertNull(dkm.put("r1", "c1", 1));
		assertEquals(Integer.valueOf(1), dkm.put("r1", "c1", 2));
		dkm.put("r1", "c2", 3);
		dkm.put("r2", "c1", 4);
		assertEquals(Integer.valueOf(2), dkm.get("r1", "c1"));
		assertNull(dkm.get("missing", "c1"));
		assertNull(dkm.get("r1", "missing"));
		assertNull(dkm.get("missing"));
		assertNull(dkm.values("missing"));
		assertNull(dkm.keySet("missing"));
		assertEquals(2, dkm.values("r1").size());
		assertTrue(dkm.keySet().contains("r2") && dkm.keySet("r1").contains("c2"));

		MultiMap<String, Integer> mm = new MultiMap<String, Integer>();
		assertTrue(mm.getPairs().isEmpty());
		mm.map("a", 1);
		mm.map("a", 2);
		mm.map("b", 3);
		assertEquals(Arrays.asList(1, 2), mm.get("a"));
		assertEquals(Arrays.asList(Tuple.create("a", 1), Tuple.create("a", 2), Tuple.create("b", 3)), mm.getPairs());
	}
}
