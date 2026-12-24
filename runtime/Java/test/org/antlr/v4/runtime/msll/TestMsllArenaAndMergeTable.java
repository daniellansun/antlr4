/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Targeted tests for {@code FH2} and {@code FA3} in {@code org.antlr.v4.runtime.msll}:
 * {@link MsllStepMergeTable#normalizeCapacity} overflow clamping and
 * {@link MsllEventArena} thresholded reuse and stride-aligned growth.
 */
public class TestMsllArenaAndMergeTable {

	@Test
	public void testMsllStepMergeTableNormalizeCapacityClampsWithoutInfiniteLoop() {
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(-5));
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(0));
		assertEquals(16, MsllStepMergeTable.normalizeCapacity(16));
		assertEquals(32, MsllStepMergeTable.normalizeCapacity(17));
		assertEquals(64, MsllStepMergeTable.normalizeCapacity(64));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(1 << 27));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity((1 << 27) + 1));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(1 << 30));
		assertEquals(MsllStepMergeTable.MAX_CAPACITY, MsllStepMergeTable.normalizeCapacity(Integer.MAX_VALUE));
	}

	@Test
	public void testMsllStepMergeTableInsertDedupeRehashTrimAndStampRollover() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		int c1 = arena.pushCallFrame(-1, 10, 0, false, 1);
		int c2 = arena.pushCallFrame(-1, 10, 0, false, 1); // structurally equal to c1
		int c3 = arena.pushCallFrame(-1, 20, 0, false, 2);
		int p1 = arena.pushPrecFrame(-1, 5);
		int p2 = arena.pushPrecFrame(-1, 5); // structurally equal to p1
		int p3 = arena.pushPrecFrame(-1, 6);

		MsllStepMergeTable table = new MsllStepMergeTable(arena, 16);
		assertEquals(16, table.capacity());
		assertEquals(0, table.size());
		table.clear(); // empty clear is a no-op

		// Insert and deduplicate across growth (16 -> 32 -> 64 -> 128)
		for (int i = 0; i < 60; i++) {
			assertTrue(table.addIfAbsent(i, c1, p1, i * 2, i));
		}
		assertEquals(60, table.size());
		assertTrue(table.capacity() >= 128);
		for (int i = 0; i < 60; i++) {
			// Structurally equal callHead c2 / precHead p2 must merge!
			assertTrue(!table.addIfAbsent(i, c2, p2, i * 2, i));
		}

		// Forced hash collisions verifying exact 5-component equality check
		assertTrue(table.addIfAbsentWithHash(0x1234, 1, c1, p1, 99, 7));
		assertTrue(!table.addIfAbsentWithHash(0x1234, 1, c2, p2, 99, 7));
		assertTrue(table.addIfAbsentWithHash(0x1234, 2, c1, p1, 99, 7)); // different state
		assertTrue(table.addIfAbsentWithHash(0x1234, 1, c3, p1, 99, 7)); // different call spine
		assertTrue(table.addIfAbsentWithHash(0x1234, 1, c1, p3, 99, 7)); // different prec spine
		assertTrue(table.addIfAbsentWithHash(0x1234, 1, c1, p1, 100, 7)); // different inputIndex
		assertTrue(table.addIfAbsentWithHash(0x1234, 1, c1, p1, 99, 8)); // different treeEventHead

		// clearAndTrim within retention limit retains capacity via O(1) stamp bump
		int capBefore = table.capacity();
		table.clearAndTrim(4096, 16);
		assertEquals(0, table.size());
		assertEquals(capBefore, table.capacity());

		// Stamp rollover (-1 -> 0 -> 1) clears meta stamps safely without stale-entry collisions
		assertTrue(table.addIfAbsent(1, c1, p1, 10, 1));
		try {
			java.lang.reflect.Field stampField = MsllStepMergeTable.class.getDeclaredField("stamp");
			stampField.setAccessible(true);
			stampField.setInt(table, -1);
		}
		catch (Exception e) {
			throw new AssertionError(e);
		}
		table.clear();
		assertEquals(0, table.size());
		assertTrue("Entry must not collide with stale stamp after -1 -> 0 rollover",
			table.addIfAbsent(1, c1, p1, 10, 1));
		assertTrue(table.addIfAbsent(0, c1, p1, 0, 0));

		// clearAndTrim when capacity > maxRetainedCap shrinks back to targetCapacity (even after clear())
		table.clear();
		assertEquals(0, table.size());
		table.clearAndTrim(64, 16);
		assertEquals(16, table.capacity());
		assertTrue(table.addIfAbsent(0, c1, p1, 0, 0));
		assertTrue(!table.addIfAbsent(0, c2, p2, 0, 0));
	}

	@Test
	public void testMsllEventArenaReuseTrimmingAndStrideAlignedGrowth() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		// Normal growth within retention thresholds
		for (int i = 0; i < 300; i++) {
			arena.appendTreeEvent(i - 1, MsllEventArena.EVT_CONSUME_TOKEN, i, 0);
		}
		for (int i = 0; i < 80; i++) {
			arena.pushCallFrame(i - 1, i, 0, false, i);
		}
		for (int i = 0; i < 40; i++) {
			arena.pushPrecFrame(i - 1, i);
		}
		// Reset reuses retained arrays when <= maxRetained
		arena.reset();
		assertEquals(0, arena.getTreeEventCount());

		// Exceed maxRetained on all 3 arenas (> 4096 events, > 1024 calls, > 512 precs) -> reset trims
		for (int i = 0; i < 4200; i++) {
			arena.appendTreeEvent(i - 1, MsllEventArena.EVT_CONSUME_TOKEN, i, 0);
		}
		for (int i = 0; i < 1100; i++) {
			arena.pushCallFrame(i - 1, i, 0, false, i);
		}
		for (int i = 0; i < 600; i++) {
			arena.pushPrecFrame(i - 1, i);
		}
		arena.reset();
		assertEquals(0, arena.getTreeEventCount());

		// Direct stride-aligned growth & overflow guards
		int[] g3 = MsllEventArena.growArena(new int[12], 4, 3);
		assertEquals(0, g3.length % 3);
		assertEquals(18, g3.length);
		int[] g5 = MsllEventArena.growArena(new int[5], 1, 5);
		assertEquals(0, g5.length % 5);
		assertEquals(10, g5.length);

		// Overflow at maxAligned boundary
		int maxAligned3 = ((1 << 30) / 3) * 3;
		try {
			MsllEventArena.growArena(new int[3], maxAligned3 / 3, 3);
			fail("Expected OutOfMemoryError when off + stride > maxAligned");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}
		// newLen <= len guard (array already at or larger than grown target)
		try {
			MsllEventArena.growArena(new int[30], 2, 3);
			fail("Expected OutOfMemoryError when grown length <= current length");
		}
		catch (OutOfMemoryError expected) {
			assertTrue(expected.getMessage().contains("arena"));
		}
	}
}
