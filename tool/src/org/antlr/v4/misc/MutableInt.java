/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.misc;

/**
 * Mutable {@code int} wrapper used as an in-place counter.
 */
@SuppressWarnings("serial")
public class MutableInt extends Number implements Comparable<Number> {
	/**
	 * Current integer value.
	 */
	public int v;

	/**
	 * Creates a counter holding {@code v}.
	 *
	 * @param v initial value
	 */
	public MutableInt(int v) { this.v = v; }

	/**
	 * Returns {@code true} when {@code o} is a {@link Number} with the same integer value.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o} is a {@link Number} with the same integer value
	 */
	@Override
	public boolean equals(Object o) {
		if ( o instanceof Number ) return v == ((Number)o).intValue();
		return false;
	}

	/**
	 * Returns the current value, so equal values share a hash code.
	 *
	 * @return the current value, so equal values share a hash code
	 */
	@Override public int hashCode() { return v; }

	/**
	 * Compares this value with {@code o} by their integer difference.
	 *
	 * @param o number to compare against
	 * @return the resulting {@code int}
	 */
	@Override public int compareTo(Number o) { return v-o.intValue(); }
	/**
	 * Returns the current value as an {@code int}.
	 *
	 * @return the current value as an {@code int}
	 */
	@Override public int intValue() { return v; }
	/**
	 * Returns the current value as a {@code long}.
	 *
	 * @return the current value as a {@code long}
	 */
	@Override public long longValue() { return v; }
	/**
	 * Returns the current value as a {@code float}.
	 *
	 * @return the current value as a {@code float}
	 */
	@Override public float floatValue() { return v; }
	/**
	 * Returns the current value as a {@code double}.
	 *
	 * @return the current value as a {@code double}
	 */
	@Override public double doubleValue() { return v; }

	/**
	 * Returns the decimal representation of the current value.
	 *
	 * @return the decimal representation of the current value
	 */
	@Override
	public String toString() {
		return String.valueOf(v);
	}
}
