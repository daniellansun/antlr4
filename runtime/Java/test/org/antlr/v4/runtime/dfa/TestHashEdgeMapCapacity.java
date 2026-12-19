/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Covers {@link HashEdgeMap} power-of-two capacity normalization boundaries ({@code FH2}).
 */
public class TestHashEdgeMapCapacity {

	@Test
	public void testNormalizePowerOfTwoBoundaries() {
		assertEquals(1, new HashEdgeMap<String>(0, 100, -1).tableLength());
		assertEquals(1, new HashEdgeMap<String>(0, 100, 0).tableLength());
		assertEquals(1, new HashEdgeMap<String>(0, 100, 1).tableLength());
		assertEquals(2, new HashEdgeMap<String>(0, 100, 2).tableLength());
		assertEquals(4, new HashEdgeMap<String>(0, 100, 3).tableLength());
		assertEquals(4, new HashEdgeMap<String>(0, 100, 4).tableLength());
		assertEquals(8, new HashEdgeMap<String>(0, 100, 5).tableLength());
		assertEquals(16, new HashEdgeMap<String>(0, 100, 16).tableLength());
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo(1 << 30));
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo((1 << 30) + 1));
		assertEquals(1 << 30, HashEdgeMap.normalizePowerOfTwo(Integer.MAX_VALUE));
	}
}
