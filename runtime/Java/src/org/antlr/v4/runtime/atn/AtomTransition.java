/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Transition that matches one token type or character value, {@link #label}.
 */
public final class AtomTransition extends Transition {
	/**
	 * The token type or character value; or, signifies special label.
	 */
	public final int label;

	/**
	 * Creates an atom transition to {@code target} that matches {@code label}.
	 *
	 * @param target destination state
	 * @param label token type or character value to match
	 */
	public AtomTransition(@NotNull ATNState target, int label) {
		super(target);
		this.label = label;
	}

	/**
	 * Returns {@link Transition#ATOM}.
	 *
	 * @return {@link Transition#ATOM}
	 */
	@Override
	public int getSerializationType() {
		return ATOM;
	}

	/**
	 * Returns the singleton interval containing {@link #label}.
	 *
	 * @return {@link IntervalSet#of(int) IntervalSet.of}{@code (label)}
	 */
	@Override
	@NotNull
	public IntervalSet label() { return IntervalSet.of(label); }

	/**
	 * Matches {@code symbol} exactly against {@link #label}. The vocabulary
	 * bounds are not consulted.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest vocabulary symbol; ignored
	 * @param maxVocabSymbol highest vocabulary symbol; ignored
	 * @return {@code true} when {@code symbol == label}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return label == symbol;
	}

	/**
	 * Returns the decimal text of {@link #label}.
	 *
	 * @return {@link String#valueOf(int) String.valueOf}{@code (label)}
	 */
	@Override
	@NotNull
	public String toString() {
		return String.valueOf(label);
	}
}
