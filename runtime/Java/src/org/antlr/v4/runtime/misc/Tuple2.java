/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

/**
 * An immutable pair of values.
 *
 * @author Sam Harwell
 * @param <T1> type of the first element
 * @param <T2> type of the second element
 */
public class Tuple2<T1, T2> {

	private final T1 item1;
	private final T2 item2;

	/**
	 * Creates a pair.
	 *
	 * @param item1 first element
	 * @param item2 second element
	 */
	public Tuple2(T1 item1, T2 item2) {
		this.item1 = item1;
		this.item2 = item2;
	}

	/**
	 * Returns the first element.
	 *
	 * @return the first element
	 */
	public final T1 getItem1() {
		return item1;
	}

	/**
	 * Returns the second element.
	 *
	 * @return the second element
	 */
	public final T2 getItem2() {
		return item2;
	}

	/**
	 * Returns {@code true} when {@code obj} is a {@code Tuple2} whose elements
	 * are equal to this pair's elements under {@link Tuple#equals}.
	 *
	 * @param obj object to compare
	 * @return {@code true} when the pairs are equal
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		else if (!(obj instanceof Tuple2<?, ?>)) {
			return false;
		}

		Tuple2<?, ?> other = (Tuple2<?, ?>)obj;
		return Tuple.equals(this.item1, other.item1)
			&& Tuple.equals(this.item2, other.item2);
	}

	/**
	 * Returns a hash of the two elements. A {@code null} element contributes {@code 0}.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = 5;
		hash = 79 * hash + (this.item1 != null ? this.item1.hashCode() : 0);
		hash = 79 * hash + (this.item2 != null ? this.item2.hashCode() : 0);
		return hash;
	}

	/**
	 * Returns {@code (item1, item2)}.
	 *
	 * @return the formatted pair
	 */
	@Override
	public String toString() {
		return String.format("(%s, %s)", item1, item2);
	}

}
