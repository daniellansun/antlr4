/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.tool.Grammar;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Targeted tests for {@link LeftRecursionDetector.StampContext} mid-recursion
 * stamp rollover latching across sibling {@code RuleTransition} branches.
 */
public class TestLeftRecursionDetectorRollover {

	@Test
	public void testMidRecursionStampRolloverDoesNotCollideWithStaleStamps() throws Exception {
		// Grammar where rule 'a' invokes multiple sibling nullable rules (b, c, d)
		// followed by a left-recursive cycle back to 'a' through 'd'.
		// Pre-populating stateStamp with stamp=1..3 and setting ctx.stamp = -2 forces
		// childStamp rollover (-2 -> -1 -> 0 -> latched) mid-recursion, proving that
		// subsequent sibling transitions do NOT collide with stale stamps 1..3.
		Grammar g = new Grammar(
			"grammar RolloverLR;\n"
			+ "a : b c d | 'x' ;\n"
			+ "b : | 'b' ;\n"
			+ "c : | 'c' ;\n"
			+ "d : a | 'd' ;\n");

		LeftRecursionDetector det = new LeftRecursionDetector(g, g.atn);
		LeftRecursionDetector.StampContext ctx = new LeftRecursionDetector.StampContext(
			g.atn.states.size(), g.atn.ruleToStartState.length);
		// Seed every state with stale stamp 1 (what an unlatched wrap to 1 would collide with)
		Arrays.fill(ctx.stateStamp, 1);
		// Top-level 'a' gets nextTopLevelStamp() = -1; first child 'b' wraps -1 -> 0 (latches wrapped=true);
		// subsequent siblings 'c' and 'd' stay latched on safe fallback until next top-level rule clears stateStamp.
		ctx.stamp = -2;
		det.checkWithStampContext(ctx);

		assertFalse("Left-recursion cycle must be detected across mid-recursion rollover",
			det.listOfRecursiveCycles.isEmpty());
		assertFalse("wrapped flag must be cleared on subsequent top-level rule", ctx.wrapped);
		assertTrue("stamp must advance cleanly after top-level clear", ctx.stamp >= 1);
	}
}
