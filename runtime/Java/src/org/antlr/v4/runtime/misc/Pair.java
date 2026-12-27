/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.io.Serializable;
import java.util.Objects;

/**
 * Immutable 2-element value pair providing source/binary compatibility with
 * upstream {@code org.antlr:4.13.2} {@code Pair<A, B>}.
 *
 * @param <A> the type of the first element
 * @param <B> the type of the second element
 * @since 4.13.2.24
 */
public class Pair<A, B> implements Serializable {
	private static final long serialVersionUID = 1L;

	/**
	 * The first element.
	 */
	public final A a;

	/**
	 * The second element.
	 */
	public final B b;

	/**
	 * Creates a new immutable pair.
	 *
	 * @param a the first element
	 * @param b the second element
	 */
	public Pair(A a, B b) {
		this.a = a;
		this.b = b;
	}

	/**
	 * Converts a {@link Tuple2} into an equivalent {@link Pair}.
	 *
	 * @param tuple the source tuple
	 * @param <A> the first element type
	 * @param <B> the second element type
	 * @return a {@link Pair} holding {@code tuple.getItem1()} and {@code tuple.getItem2()}
	 */
	@NotNull
	public static <A, B> Pair<A, B> from(@NotNull Tuple2<A, B> tuple) {
		return new Pair<>(tuple.getItem1(), tuple.getItem2());
	}

	/**
	 * Converts this pair into an equivalent {@link Tuple2}.
	 *
	 * @return a {@link Tuple2} holding {@link #a} and {@link #b}
	 */
	@NotNull
	public Tuple2<A, B> toTuple2() {
		return new Tuple2<>(a, b);
	}

	/**
	 * Returns {@code true} when {@code obj} is a {@code Pair} with equal elements.
	 *
	 * @param obj object to compare
	 * @return {@code true} when both elements are equal
	 */
	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!(obj instanceof Pair<?, ?>)) {
			return false;
		}
		Pair<?, ?> other = (Pair<?, ?>) obj;
		return Objects.equals(a, other.a) && Objects.equals(b, other.b);
	}

	/**
	 * Returns a MurmurHash of {@link #a} and {@link #b}.
	 *
	 * @return the hash code
	 */
	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		hash = MurmurHash.update(hash, a);
		hash = MurmurHash.update(hash, b);
		return MurmurHash.finish(hash, 2);
	}

	/**
	 * Returns {@code (a, b)}.
	 *
	 * @return the formatted pair
	 */
	@Override
	public String toString() {
		return String.format("(%s, %s)", a, b);
	}
}
