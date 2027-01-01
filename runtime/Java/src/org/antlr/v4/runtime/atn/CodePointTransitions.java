/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;

/**
 * Utility class to create {@link AtomTransition}, {@link RangeTransition},
 * and {@link SetTransition} appropriately based on the range of the input.
 *
 * To keep the serialized ATN size small, we only inline atom and
 * range transitions for Unicode code points {@code <= U+FFFF}.
 *
 * Whenever we encounter a Unicode code point {@code > U+FFFF}, we represent that
 * as a set transition (even if it is logically an atom or a range).
 */
public abstract class CodePointTransitions {
	/**
	 * If {@code codePoint} is &lt;= U+FFFF, returns a new {@link AtomTransition}.
	 * Otherwise, returns a new {@link SetTransition}.
	 *
	 * @param target destination state of the new transition
	 * @param codePoint Unicode code point to match
	 * @return an {@link AtomTransition} when {@code codePoint} is in the BMP;
	 * otherwise a {@link SetTransition} containing that code point
	 */
	public static Transition createWithCodePoint(ATNState target, int codePoint) {
		if (Character.isSupplementaryCodePoint(codePoint)) {
			return new SetTransition(target, IntervalSet.of(codePoint));
		}
		else {
			return new AtomTransition(target, codePoint);
		}
	}

	/**
	 * If {@code codePointFrom == codePointTo}, returns the result of
	 * {@link #createWithCodePoint(ATNState, int)}. Otherwise, if both
	 * endpoints are {@code <= U+FFFF}, returns a new {@link RangeTransition};
	 * else returns a new {@link SetTransition}.
	 *
	 * @param target destination state of the new transition
	 * @param codePointFrom inclusive first code point
	 * @param codePointTo inclusive last code point
	 * @return an atom, range, or set transition as described above
	 */
	public static Transition createWithCodePointRange(
			ATNState target,
			int codePointFrom,
			int codePointTo) {
		if (codePointFrom == codePointTo) {
			return createWithCodePoint(target, codePointFrom);
		}
		if (Character.isSupplementaryCodePoint(codePointFrom) ||
		    Character.isSupplementaryCodePoint(codePointTo)) {
			return new SetTransition(target, IntervalSet.of(codePointFrom, codePointTo));
		}
		else {
			return new RangeTransition(target, codePointFrom, codePointTo);
		}
	}
}
