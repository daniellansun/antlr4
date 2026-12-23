/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Copy, append, and indexed lookup paths on {@link IntervalSet}.
 */
public class TestIntervalSetCopyAndIndexPaths {

	@Test
	public void copyConstructorTreatsNullAndNilAsEmpty() {
		IntervalSet fromNull = new IntervalSet((IntervalSet) null);
		assertTrue(fromNull.isNil());
		assertEquals(0, fromNull.size());

		IntervalSet fromNil = new IntervalSet(new IntervalSet());
		assertTrue(fromNil.isNil());

		IntervalSet original = IntervalSet.of(3, 5);
		IntervalSet copy = new IntervalSet(original);
		assertEquals(original, copy);
		copy.add(9);
		assertEquals(3, original.size());
		assertEquals(4, copy.size());
	}

	@Test
	public void addIntervalAfterTheCurrentMaximumExtendsTheSet() {
		IntervalSet set = new IntervalSet();
		set.add(1, 2);
		set.add(10, 12);
		assertEquals(5, set.size());
		assertEquals(1, set.get(0));
		assertEquals(12, set.get(4));
		assertEquals(-1, set.get(-1));
		assertEquals(-1, set.get(99));
	}
}
