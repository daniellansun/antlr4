/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.util.Objects;

/**
 * Immutable 3-element value triple providing source/binary compatibility with
 * upstream {@code org.antlr:4.13.2} {@code Triple<A, B, C>}.
 *
 * @param <A> the type of the first element
 * @param <B> the type of the second element
 * @param <C> the type of the third element
 * @since 4.13.2.24
 */
public class Triple<A, B, C> {
	public final A a;
	public final B b;
	public final C c;

	/**
	 * Creates a new immutable triple.
	 *
	 * @param a the first element
	 * @param b the second element
	 * @param c the third element
	 */
	public Triple(A a, B b, C c) {
		this.a = a;
		this.b = b;
		this.c = c;
	}

	/**
	 * Converts a {@link Tuple3} into an equivalent {@link Triple}.
	 *
	 * @param tuple the source tuple
	 * @param <A> the first element type
	 * @param <B> the second element type
	 * @param <C> the third element type
	 * @return a {@link Triple} holding {@code tuple}'s three elements
	 */
	@NotNull
	public static <A, B, C> Triple<A, B, C> from(@NotNull Tuple3<A, B, C> tuple) {
		return new Triple<>(tuple.getItem1(), tuple.getItem2(), tuple.getItem3());
	}

	/**
	 * Converts this triple into an equivalent {@link Tuple3}.
	 *
	 * @return a {@link Tuple3} holding {@link #a}, {@link #b}, and {@link #c}
	 */
	@NotNull
	public Tuple3<A, B, C> toTuple3() {
		return new Tuple3<>(a, b, c);
	}

	@Override
	public boolean equals(Object obj) {
		if (obj == this) {
			return true;
		}
		if (!(obj instanceof Triple<?, ?, ?>)) {
			return false;
		}
		Triple<?, ?, ?> other = (Triple<?, ?, ?>) obj;
		return Objects.equals(a, other.a) && Objects.equals(b, other.b) && Objects.equals(c, other.c);
	}

	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		hash = MurmurHash.update(hash, a);
		hash = MurmurHash.update(hash, b);
		hash = MurmurHash.update(hash, c);
		return MurmurHash.finish(hash, 3);
	}

	@Override
	public String toString() {
		return String.format("(%s, %s, %s)", a, b, c);
	}
}
