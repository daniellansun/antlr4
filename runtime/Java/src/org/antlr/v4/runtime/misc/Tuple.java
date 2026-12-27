/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.Objects;

/**
 * Factory for {@link Tuple2} and {@link Tuple3}.
 *
 * @author Sam Harwell
 */
public final class Tuple {

	/**
	 * Returns a pair of {@code item1} and {@code item2}.
	 *
	 * @param item1 first element
	 * @param item2 second element
	 * @param <T1> type of {@code item1}
	 * @param <T2> type of {@code item2}
	 * @return a new pair
	 */
	public static <T1, T2> Tuple2<T1, T2> create(T1 item1, T2 item2) {
		return new Tuple2<>(item1, item2);
	}

	/**
	 * Returns a triple of {@code item1}, {@code item2}, and {@code item3}.
	 *
	 * @param item1 first element
	 * @param item2 second element
	 * @param item3 third element
	 * @param <T1> type of {@code item1}
	 * @param <T2> type of {@code item2}
	 * @param <T3> type of {@code item3}
	 * @return a new triple
	 */
	public static <T1, T2, T3> Tuple3<T1, T2, T3> create(T1 item1, T2 item2, T3 item3) {
		return new Tuple3<>(item1, item2, item3);
	}

	/**
	 * Compares {@code x} and {@code y} with {@link Objects#equals}.
	 *
	 * @param x first object
	 * @param y second object
	 * @return {@code true} when both are equal or both are {@code null}
	 */
	/*package*/ static boolean equals(Object x, Object y) {
		return Objects.equals(x, y);
	}

	// static utility class
	private Tuple() {}

}
