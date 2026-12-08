/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link ConcurrentIntIntMapView} backing {@link ATN#LL1Table}
 * over {@link ATN#ll1Dense} plus lazy {@link ATN#ll1Overflow}.
 */
public class TestConcurrentIntIntMap {

	private static ATN denseAtn(int maxTokenType, int decisions) {
		ATN atn = new ATN(ATNType.PARSER, maxTokenType);
		atn.ensureLl1Dense(decisions);
		return atn;
	}

	@Test
	public void putGetRemoveReplaceAndOverflowSemantics() {
		ATN atn = denseAtn(8, 4);
		ConcurrentMap<Integer, Integer> map = atn.LL1Table;
		assertTrue(map.isEmpty());
		assertEquals(0, map.size());
		assertNull(map.get(42));
		assertNull(map.get("non-int"));
		assertFalse(map.containsKey("non-int"));
		assertFalse(map.containsValue("non-int"));
		assertFalse(map.containsValue(3));

		int key = (0 << 16) + 1;
		assertNull(map.put(key, 3));
		assertEquals(3, atn.ll1Dense[1]);
		assertEquals(Integer.valueOf(3), map.get(key));
		assertTrue(map.containsKey(key));
		assertTrue(map.containsValue(3));
		assertEquals(1, map.size());
		assertFalse(map.isEmpty());

		// Overwrite & idempotent put
		assertEquals(Integer.valueOf(3), map.put(key, 3));
		assertEquals(Integer.valueOf(3), map.put(key, 9));
		assertEquals(9, atn.ll1Dense[1]);
		assertEquals(Integer.valueOf(9), map.get(key));

		// Zero and > Short.MAX_VALUE values move cleanly to overflow (no zombie entry!)
		assertEquals(Integer.valueOf(9), map.put(key, 0));
		assertEquals(0, atn.ll1Dense[1]);
		assertEquals(Integer.valueOf(0), map.get(key));
		assertTrue(map.containsKey(key));
		assertTrue(map.containsValue(0));
		assertEquals(1, map.size());
		assertEquals(Integer.valueOf(0), map.remove(key));
		assertNull(map.get(key));
		assertTrue(map.isEmpty());

		int key2 = (0 << 16) + 2;
		assertNull(map.put(key2, Short.MAX_VALUE + 1));
		assertEquals(0, atn.ll1Dense[2]);
		assertEquals(Integer.valueOf(Short.MAX_VALUE + 1), map.get(key2));
		assertTrue(map.containsValue(Short.MAX_VALUE + 1));
		// Moving back into dense clears overflow slot
		assertEquals(Integer.valueOf(Short.MAX_VALUE + 1), map.put(key2, 4));
		assertEquals(4, atn.ll1Dense[2]);
		assertEquals(1, map.size());
	}

	@Test
	public void putIfAbsentConditionalRemoveAndReplace() {
		ATN atn = denseAtn(4, 2);
		ConcurrentMap<Integer, Integer> map = atn.LL1Table;
		int key = (0 << 16) + 3;
		assertNull(map.putIfAbsent(key, 4));
		assertEquals(4, atn.ll1Dense[3]);
		assertEquals(Integer.valueOf(4), map.putIfAbsent(key, 9));
		assertTrue(map.replace(key, 4, 5));
		assertEquals(5, atn.ll1Dense[3]);
		assertFalse(map.replace(key, 4, 6));
		assertEquals(Integer.valueOf(5), map.replace(key, 7));
		assertEquals(7, atn.ll1Dense[3]);
		assertNull(map.replace(99 << 16, 1));
		assertFalse(map.remove(key, 99));
		assertFalse(map.remove("x", 7));
		assertFalse(map.remove(key, "x"));
		assertNull(map.remove("x"));
		assertTrue(map.remove(key, 7));
		assertEquals(0, atn.ll1Dense[3]);
		assertNull(map.remove(key));
	}

	@Test
	public void nullArgumentsRejected() {
		ConcurrentMap<Integer, Integer> map = denseAtn(4, 1).LL1Table;
		try { map.put(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.put(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.putIfAbsent(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.putIfAbsent(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.replace(null, 1); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, null); fail(); } catch (NullPointerException expected) { }
		try { map.replace(null, 1, 2); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, null, 2); fail(); } catch (NullPointerException expected) { }
		try { map.replace(1, 2, null); fail(); } catch (NullPointerException expected) { }
	}

	@Test
	public void viewEntrySetIterationSetValueAndClear() {
		ATN atn = denseAtn(4, 2);
		int k1 = (0 << 16) + 1;
		int kOverflow = (99 << 16) + 1;
		atn.LL1Table.put(k1, 4);
		atn.LL1Table.put(kOverflow, 12);
		assertEquals(2, atn.LL1Table.size());
		assertEquals(2, atn.LL1Table.entrySet().size());
		assertTrue(atn.LL1Table.entrySet().contains(new AbstractMap.SimpleEntry<Integer, Integer>(k1, 4)));
		assertTrue(atn.LL1Table.entrySet().contains(new AbstractMap.SimpleEntry<Integer, Integer>(kOverflow, 12)));

		Map<Integer, Integer> seen = new HashMap<Integer, Integer>();
		for (Map.Entry<Integer, Integer> entry : atn.LL1Table.entrySet()) {
			seen.put(entry.getKey(), entry.getValue());
			if (entry.getKey().intValue() == k1) {
				assertEquals(Integer.valueOf(4), entry.setValue(6));
				assertEquals(6, atn.ll1Dense[1]);
			}
		}
		assertEquals(new HashSet<Integer>(Arrays.asList(k1, kOverflow)), seen.keySet());
		assertTrue(atn.LL1Table.entrySet().remove(new AbstractMap.SimpleEntry<Integer, Integer>(kOverflow, 12)));
		assertEquals(1, atn.LL1Table.size());

		Iterator<Map.Entry<Integer, Integer>> it = atn.LL1Table.entrySet().iterator();
		assertTrue(it.hasNext());
		it.next();
		it.remove();
		assertEquals(0, atn.ll1Dense[1]);
		assertTrue(atn.LL1Table.isEmpty());

		atn.LL1Table.put(k1, 8);
		atn.LL1Table.entrySet().clear();
		assertEquals(0, atn.ll1Dense[1]);
		assertTrue(atn.LL1Table.isEmpty());
	}

	@Test
	public void ensureLl1DenseCoversStrideOverflowCapAndFill() {
		ATN negativeMax = new ATN(ATNType.PARSER, -1);
		negativeMax.ensureLl1Dense(3);
		assertEquals(1, negativeMax.ll1Stride);
		assertEquals(3, negativeMax.ll1Dense.length);

		// Signed int wraparound to positive (65536 * 65537 wraps to +65536 in 32-bit int!)
		ATN wrapPositive = new ATN(ATNType.PARSER, 65536);
		wrapPositive.ensureLl1Dense(65536);
		assertEquals(0, wrapPositive.ll1Dense.length);

		// Above MAX_LL1_DENSE_SLOTS cap
		ATN huge = new ATN(ATNType.PARSER, 10000);
		huge.ensureLl1Dense(1000);
		assertEquals(0, huge.ll1Dense.length);

		ATN overflow = new ATN(ATNType.PARSER, Integer.MAX_VALUE - 1);
		overflow.ensureLl1Dense(4);
		assertEquals(0, overflow.ll1Dense.length);

		ATN atn = new ATN(ATNType.PARSER, 2);
		atn.ensureLl1Dense(1);
		int stride = atn.ll1Stride;
		atn.ll1Dense[0] = 11;
		atn.ensureLl1Dense(1);
		assertEquals(stride, atn.ll1Stride);
		assertEquals(0, atn.ll1Dense[0]);
		atn.ensureLl1Dense(4);
		assertEquals(4 * stride, atn.ll1Dense.length);

		// Out-of-stride token key must not alias adjacent decision row
		atn.LL1Table.put((0 << 16) + 5, 7);
		assertEquals(0, atn.ll1Dense[1 * stride + 2]);
		assertEquals(Integer.valueOf(7), atn.LL1Table.get((0 << 16) + 5));
	}

	@Test
	public void atnOverflowHelpersAndClearDfa() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.getLl1Overflow(0, 1));
		atn.putLl1Overflow(0, 1, 0); // ignored
		assertNull(atn.ll1Overflow);
		atn.putLl1Overflow(0, 1, 4);
		assertEquals(4, atn.getLl1Overflow(0, 1));
		assertEquals(Integer.valueOf(4), atn.LL1Table.get((0 << 16) + 1));
		atn.clearDFA();
		assertTrue(atn.LL1Table.isEmpty());
	}

	@Test
	public void viewConcurrentPutIfAbsent() throws Exception {
		final ATN atn = denseAtn(64, 4);
		final ConcurrentMap<Integer, Integer> table = atn.LL1Table;
		final int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<Integer>> futures = new ArrayList<Future<Integer>>();
			for (int t = 0; t < threads; t++) {
				futures.add(pool.submit(new Callable<Integer>() {
					@Override
					public Integer call() {
						return table.putIfAbsent(42, 7);
					}
				}));
			}
			int nulls = 0;
			int sevens = 0;
			for (Future<Integer> f : futures) {
				Integer r = f.get();
				if (r == null) nulls++;
				else if (r.intValue() == 7) sevens++;
			}
			assertEquals(1, nulls);
			assertEquals(threads - 1, sevens);
			assertEquals(Integer.valueOf(7), table.get(42));
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	public void precedenceLl1LazyGrowthAndClear() {
		ATN atn = new ATN(ATNType.PARSER, 8);
		atn.ensureLl1Dense(2);
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 0, 1));
		atn.cachePrecedenceAlt(0, 3, 1, 2);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		// Duplicate write hits unlocked fast-path and keeps original value
		atn.cachePrecedenceAlt(0, 3, 1, 5);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		// Grow past initial 24 rows while preserving earlier entries
		atn.cachePrecedenceAlt(0, 100, 2, 7);
		assertEquals(2, atn.cachedPrecedenceAlt(0, 3, 1));
		assertEquals(7, atn.cachedPrecedenceAlt(0, 100, 2));
		// Grow up to MAX_PRECEDENCE_LL1 = 200
		atn.cachePrecedenceAlt(0, 200, 3, 9);
		assertEquals(9, atn.cachedPrecedenceAlt(0, 200, 3));
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 201, 3));
		atn.clearDFA();
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.cachedPrecedenceAlt(0, 3, 1));
	}
}
