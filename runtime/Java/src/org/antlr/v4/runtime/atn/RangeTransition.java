/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Transition that matches every symbol in the closed range
 * {@code [}{@link #from}{@code , }{@link #to}{@code ]}.
 */
public final class RangeTransition extends Transition {
	/**
	 * Inclusive first symbol of the matched range.
	 */
	public final int from;

	/**
	 * Inclusive last symbol of the matched range.
	 */
	public final int to;

	/**
	 * Creates a range transition to {@code target}.
	 *
	 * @param target destination state
	 * @param from inclusive first symbol
	 * @param to inclusive last symbol
	 */
	public RangeTransition(@NotNull ATNState target, int from, int to) {
		super(target);
		this.from = from;
		this.to = to;
	}

	/**
	 * Returns {@link Transition#RANGE}.
	 *
	 * @return {@link Transition#RANGE}
	 */
	@Override
	public int getSerializationType() {
		return RANGE;
	}

	/**
	 * Returns the interval {@code [from, to]}.
	 *
	 * @return {@link IntervalSet#of(int, int) IntervalSet.of}{@code (from, to)}
	 */
	@Override
	@NotNull
	public IntervalSet label() { return IntervalSet.of(from, to); }

	/**
	 * Matches {@code symbol} when it lies in {@code [from, to]}. The vocabulary
	 * bounds are not consulted.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest vocabulary symbol; ignored
	 * @param maxVocabSymbol highest vocabulary symbol; ignored
	 * @return {@code true} when {@code from <= symbol <= to}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return symbol >= from && symbol <= to;
	}

	/**
	 * Returns the range as quoted code points, {@code 'from'..'to'}.
	 *
	 * @return the range text
	 */
	@Override
	@NotNull
	public String toString() {
		return new StringBuilder("'")
				.appendCodePoint(from)
				.append("'..'")
				.appendCodePoint(to)
				.append("'")
				.toString();
	}
}
