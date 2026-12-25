/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * Package-private unit tests for {@link LexerPredEdgeTable} bounded BMP
 * non-ASCII caching ({@value LexerPredEdgeTable#MAX_NON_ASCII_ENTRIES} cap)
 * and defensive boundary guards.
 */
public class TestSwarmIter2LexerPredCache {

	@Test
	public void testNonAsciiCacheBoundedAndGuardsValid() {
		ATN atn = ATNTestHelpers.buildLexerMatchA();
		DFA dfa = atn.modeToDFA[0];
		DFAState s0 = new DFAState(dfa, new ATNConfigSet());
		DFAState targetTrue = new DFAState(dfa, new ATNConfigSet());
		DFAState targetFalse = new DFAState(dfa, new ATNConfigSet());
		LexerPredEdgeTable tbl = new LexerPredEdgeTable(s0, 0);

		// Defensive rejections
		assertNull(tbl.getNonAsciiRoot(-1, 0x00E9));
		assertNull(tbl.getNonAsciiRoot(0, 'a'));
		assertNull(tbl.getNonAsciiRoot(0, 0x10000));
		tbl.putNonAscii(-1, 0x00E9, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, targetTrue);
		tbl.putNonAscii(0, 'a', new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, targetTrue);
		tbl.putNonAscii(0, 0x10000, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, targetTrue);
		assertNull(tbl.getNonAsciiRoot(0, 0x00E9));

		// True/false merge on BMP non-ASCII
		tbl.putNonAscii(0, 0x03BC, new int[] { 1 }, new int[] { 0 }, new boolean[] { true }, 1, targetTrue);
		tbl.putNonAscii(0, 0x03BC, new int[] { 1 }, new int[] { 0 }, new boolean[] { false }, 1, targetFalse);
		LexerPredEdgeTable.PredNode root = tbl.getNonAsciiRoot(0, 0x03BC);
		assertNotNull(root);
		assertSame(targetTrue, root.onTrue);
		assertSame(targetFalse, root.onFalse);

		// Enforce MAX_NON_ASCII_ENTRIES cap
		for (int i = 0; i < LexerPredEdgeTable.MAX_NON_ASCII_ENTRIES + 50; i++) {
			int cp = 0x0400 + i;
			tbl.putNonAscii(1, cp, new int[] { 0 }, new int[] { 0 }, new boolean[] { true }, 1, targetTrue);
		}
		assertNotNull(tbl.getNonAsciiRoot(1, 0x0400));
		assertNull("Entries beyond MAX_NON_ASCII_ENTRIES must be rejected cleanly",
			tbl.getNonAsciiRoot(1, 0x0400 + LexerPredEdgeTable.MAX_NON_ASCII_ENTRIES + 10));
	}
}
