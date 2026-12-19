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
		assertEquals(1 << 30, MsllStepMergeTable.normalizeCapacity(1 << 30));
		assertEquals(1 << 30, MsllStepMergeTable.normalizeCapacity((1 << 30) + 1));
		assertEquals(1 << 30, MsllStepMergeTable.normalizeCapacity(Integer.MAX_VALUE));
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
