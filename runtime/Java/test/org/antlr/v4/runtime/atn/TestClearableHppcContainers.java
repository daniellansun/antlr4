/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for package-private clear-optimized containers used on ATN
 * hot paths: {@link ConfigMergeTable} (merge index) and empty-fast
 * clear on the busy set via {@link OpenAddressedHashSet}. Empty clear must be
 * a pure no-op; non-empty clear must fully drop entries while retaining
 * capacity for reuse.
 */
public class TestClearableHppcContainers {

	@Test
	public void configMergeTableEmptyClearIsIdempotent() {
		ConfigMergeTable table = new ConfigMergeTable(8);
		assertTrue(table.isEmpty());
		int tableLen = table.capacity();
		assertTrue(tableLen > 0);

		// Empty clear must not shrink or reallocate; repeated calls are free.
		table.clear();
		table.clear();
		assertTrue(table.isEmpty());
		assertEquals(0, table.size());
		assertEquals(tableLen, table.capacity());
	}

	@Test
	public void configMergeTableClearDropsEntriesAndAllowsReuse() {
		ConfigMergeTable table = new ConfigMergeTable(4);
		BasicState s0 = new BasicState(); s0.stateNumber = 0;
		BasicState s1 = new BasicState(); s1.stateNumber = 1;
		BasicState s2 = new BasicState(); s2.stateNumber = 2;
		BasicState s9 = new BasicState(); s9.stateNumber = 9;
		ATNConfig c0 = ATNConfig.create(s0, 0, PredictionContext.EMPTY_LOCAL);
		ATNConfig c1 = ATNConfig.create(s1, 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c2 = ATNConfig.create(s2, 2, PredictionContext.EMPTY_LOCAL);
		table.indexInsert(table.indexOfStateAlt(1, 1), c1, null);
		table.indexInsert(table.indexOfStateAlt(2, 2), c2, null);
		table.indexInsert(table.indexOfStateAlt(0, 0), c0, null);
		assertEquals(3, table.size());
		assertSame(c1, table.indexGet(table.indexOfStateAlt(1, 1)));
		assertSame(c0, table.indexGet(table.indexOfStateAlt(0, 0)));

		table.clear();
		assertTrue(table.isEmpty());
		assertTrue(table.indexOfStateAlt(1, 1) < 0);
		assertTrue(table.indexOfStateAlt(0, 0) < 0);
		assertTrue(table.indexOfStateAlt(2, 2) < 0);

		int tableLen = table.capacity();
		ATNConfig c9 = ATNConfig.create(s9, 1, PredictionContext.EMPTY_LOCAL);
		table.indexInsert(table.indexOfStateAlt(9, 1), c9, null);
		assertEquals(1, table.size());
		assertSame(c9, table.indexGet(table.indexOfStateAlt(9, 1)));
		assertEquals(tableLen, table.capacity());

		table.clear();
		assertTrue(table.isEmpty());
		table.clear();
		assertTrue(table.isEmpty());
	}

	@Test
	public void configMergeTableDefaultConstructorAndCopyPreserveIsolation() {
		ConfigMergeTable table = new ConfigMergeTable();
		BasicState state = new BasicState();
		state.stateNumber = 3;
		ATNConfig config = ATNConfig.create(state, 1, PredictionContext.EMPTY_LOCAL);
		table.indexInsert(table.indexOfStateAlt(3, 1), config, null);

		ConfigMergeTable copy = table.copy();
		assertEquals(1, copy.size());
		assertSame(config, copy.indexGet(copy.indexOfStateAlt(3, 1)));
		copy.clear();
		assertTrue(copy.isEmpty());
		assertEquals(1, table.size());
		copy.clear();
		assertTrue(copy.isEmpty());
	}

	@Test
	public void openAddressedBusySetEmptyClearIsIdempotent() {
		// Busy-set path: empty clear after every close must not pay bulk fill.
		OpenAddressedHashSet<String> set = new OpenAddressedHashSet<String>(8);
		assertTrue(set.isEmpty());
		set.clear();
		set.clear();
		assertTrue(set.isEmpty());
		assertEquals(0, set.size());
	}

	@Test
	public void openAddressedBusySetClearDropsElementsAndAllowsReuse() {
		OpenAddressedHashSet<String> set = new OpenAddressedHashSet<String>(4);
		assertTrue(set.add("x"));
		assertTrue(set.add("y"));
		assertTrue(set.add(null)); // empty-key path
		assertEquals(3, set.size());

		set.clear();
		assertTrue(set.isEmpty());
		assertFalse(set.contains("x"));
		assertFalse(set.contains(null));

		assertTrue(set.add("z"));
		assertEquals(1, set.size());
		set.clear();
		set.clear();
		assertTrue(set.isEmpty());
	}

	@Test
	public void openAddressedBusySetGrowsThenEmptyClearKeepsCapacitySemantics() {
		OpenAddressedHashSet<Integer> set = new OpenAddressedHashSet<Integer>(2);
		for (int i = 0; i < 64; i++) {
			assertTrue(set.add(i));
		}
		assertEquals(64, set.size());
		set.clear();
		assertTrue(set.isEmpty());
		// Reuse after growth: empty clear must leave the set usable.
		set.clear();
		assertTrue(set.add(100));
		assertTrue(set.contains(100));
		assertEquals(1, set.size());
	}
}
