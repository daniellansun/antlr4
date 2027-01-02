/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.green;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Package-private branch-coverage tests for {@code RS-4b}
 * ({@link GreenCstBuilder#leftRecCount} exact pre-sizing, zero-copy
 * {@code buildSlab} left-recursion sidecars, {@code growLeftRec} fallback, and
 * {@link GreenCstBuilderOps} stack-reuse validation arms).
 */
public class TestStreamWaveGreenCstOps {

	private static final String[] RULES = { "root", "expr" };

	@Test
	public void testLeftRecExactSizingDetachedTrimAndFallbackGrowth() {
		CharStream cs = CharStreams.fromString("a+b+c+d+e+f+g+h+i+j");

		// 1. Exact pre-sizing: enterRecursionRule increments leftRecCount; pushNewRecursionContext is net-0!
		GreenCstBuilder exact = new GreenCstBuilder(64);
		exact.enterRule(0, 1, 0);
		exact.enterRecursionRule(1, 1, 2, 0);
		exact.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		exact.pushNewRecursionContext(1, 2);
		exact.appendToken(2, 0, 1, 1, false, null, 0, 0, 1);
		exact.pushNewRecursionContext(1, 2);
		exact.appendToken(1, 0, 1, 1, false, null, 0, 0, 2);
		exact.exitRule(2);
		exact.enterRecursionRule(1, 1, 5, 3);
		exact.appendToken(1, 0, 1, 1, false, null, 0, 0, 3);
		exact.exitRule(3);
		exact.exitRule(3);
		assertEquals("pushNewRecursionContext must keep leftRecCount invariant", 2, exact.leftRecCount);
		GreenCst exactCst = exact.finish(cs, RULES);
		GreenSlab exactSlab = exactCst.getRootSlab();
		assertEquals(2, exactSlab.getEntryPrecedence(1));
		assertEquals(5, exactSlab.getEntryPrecedence(7));

		// 2. Detached left-recursive root: leftRecCount(2) > emitted lrCount(1) -> buildSlab trim copy
		GreenCstBuilder detached = new GreenCstBuilder(64);
		detached.enterRule(0, 1, 0);
		detached.enterRecursionRule(1, 1, 3, 0);
		detached.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
		detached.exitRule(0);
		detached.exitRule(0);
		// Second top-level enterRecursionRule is detached from rootBuildIdx
		detached.enterRecursionRule(1, 1, 9, 1);
		detached.exitRule(1);
		assertEquals(2, detached.leftRecCount);
		GreenCst detCst = detached.finish(cs, RULES);
		assertEquals(3, detCst.getRootSlab().getNodeCount());
		assertEquals(3, detCst.getRootSlab().getEntryPrecedence(1));

		// 3. Under-estimated leftRecCount = 0 with 10 left-rec roots -> exercises growLeftRec null-init(8) AND doubling(16)
		GreenCstBuilder under = new GreenCstBuilder(64);
		try {
			under.enterRule(0, 1, 0);
			for (int i = 0; i < 10; i++) {
				under.enterRecursionRule(1, 1, i + 1, i);
				under.appendToken(1, 0, 1, 1, false, null, 0, 0, i);
				under.exitRule(i);
			}
			under.exitRule(9);
			assertEquals(10, under.leftRecCount);
			under.leftRecCount = 0;
			GreenCst underCst = GreenCstBuilderOps.linearizeAndFinish(under, 0, cs, RULES);
			assertEquals(21, underCst.getRootSlab().getNodeCount());
			for (int i = 0; i < 10; i++) {
				assertEquals(i + 1, underCst.getRootSlab().getEntryPrecedence(1 + i * 2));
			}
		}
		finally {
			under.abort();
		}
	}

	@Test
	public void testLinearizeStateFallbackStackArms() {
		CharStream cs = CharStreams.fromString("abc");
		// Exercise all 3 fallback arms in LinearizeState ctor: stackCap < 16, frameMaxReadTok mismatch, frameStopTok mismatch
		for (int mode = 0; mode < 3; mode++) {
			GreenCstBuilder b = new GreenCstBuilder(64);
			try {
				b.enterRule(0, 1, 0);
				b.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
				b.exitRule(0);
				if (mode == 0) {
					b.frameNode = new int[4];
					b.frameMaxReadTok = new int[4];
					b.frameStopTok = new int[4];
				}
				else if (mode == 1) {
					b.frameMaxReadTok = new int[4];
				}
				else {
					b.frameStopTok = new int[4];
				}
				GreenCst cst = GreenCstBuilderOps.linearizeAndFinish(b, 0, cs, RULES);
				assertEquals(2, cst.getRootSlab().getNodeCount());
			}
			finally {
				b.abort();
			}
		}

		// Force LinearizeState.run stack growth (sp == sNode.length) with exact length-16 reused frame stack + depth 20
		GreenCstBuilder deep = new GreenCstBuilder(64);
		try {
			for (int d = 0; d < 20; d++) {
				deep.enterRule(0, 1, 0);
			}
			deep.appendToken(1, 0, 1, 1, false, null, 0, 0, 0);
			for (int d = 0; d < 20; d++) {
				deep.exitRule(0);
			}
			deep.frameNode = new int[16];
			deep.frameMaxReadTok = new int[16];
			deep.frameStopTok = new int[16];
			deep.framePrevLastChild = new int[16];
			GreenCst deepCst = GreenCstBuilderOps.linearizeAndFinish(deep, 0, cs, RULES);
			assertEquals(21, deepCst.getRootSlab().getNodeCount());
		}
		finally {
			deep.abort();
		}
	}
}
