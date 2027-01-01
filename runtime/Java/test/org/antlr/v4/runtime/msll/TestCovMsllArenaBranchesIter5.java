/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.msll;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 tail branch coverage for {@link MsllEventArena}.
 */
public class TestCovMsllArenaBranchesIter5 {

	@Test
	public void testMsllEventArenaGrowthAndPayloadBoundaries() {
		MsllEventArena arena = new MsllEventArena();
		arena.reset();
		// Exercise growth of treeEventArena, callArena, and precArena beyond initial capacities.
		int lastEvt = -1;
		for (int i = 0; i < 600; i++) {
			lastEvt = arena.appendTreeEvent(lastEvt, 1, i, i);
		}
		assertEquals(600, arena.getTreeEventCount());
		int lastCall = -1;
		for (int i = 0; i < 300; i++) {
			lastCall = arena.pushCallFrame(lastCall, i, i & 7, (i & 1) == 0, i);
		}
		assertTrue(lastCall >= 299);
		int lastPrec = -1;
		for (int i = 0; i < 300; i++) {
			lastPrec = arena.pushPrecFrame(lastPrec, i);
		}
		assertEquals(299, arena.currentPrecedence(lastPrec));
		assertEquals(298, arena.currentPrecedence(arena.precParent(lastPrec)));
		assertEquals(0, arena.currentPrecedence(-1));
	}
}
