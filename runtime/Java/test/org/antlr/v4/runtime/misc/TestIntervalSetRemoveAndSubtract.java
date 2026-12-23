/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Interval removal at edges and interiors, plus null-safe subtraction.
 */
public class TestIntervalSetRemoveAndSubtract {

	@Test
	public void removeSplitsAndShrinksIntervals() {
		IntervalSet set = IntervalSet.of(1, 5);
		set.remove(1);
		assertFalse(set.contains(1));
		assertTrue(set.contains(2));
		assertEquals(4, set.size());

		set.remove(5);
		assertFalse(set.contains(5));
		assertEquals(3, set.size());

		set.remove(3);
		assertFalse(set.contains(3));
		assertTrue(set.contains(2));
		assertTrue(set.contains(4));
		assertEquals(2, set.size());

		IntervalSet singleton = IntervalSet.of(9);
		singleton.remove(9);
		assertTrue(singleton.isNil());
	}

	@Test
	public void subtractTreatsNullAndNilAsEmpty() {
		IntervalSet left = IntervalSet.of(1, 3);
		assertTrue(IntervalSet.subtract(null, left).isNil());
		assertTrue(IntervalSet.subtract(new IntervalSet(), left).isNil());
		assertEquals(left, IntervalSet.subtract(left, null));
		assertEquals(left, IntervalSet.subtract(left, new IntervalSet()));
		IntervalSet diff = IntervalSet.subtract(left, IntervalSet.of(2));
		assertTrue(diff.contains(1));
		assertFalse(diff.contains(2));
		assertTrue(diff.contains(3));
	}
}
