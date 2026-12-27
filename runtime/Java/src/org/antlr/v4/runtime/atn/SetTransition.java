/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * A transition containing a set of values. A {@code null} set is stored as
 * {@link IntervalSet#of(int) IntervalSet.of}{@code (}{@link Token#INVALID_TYPE}{@code )}.
 */
public class SetTransition extends Transition {
	/**
	 * Symbols matched by this transition. Never {@code null} after construction.
	 */
	@NotNull
	public final IntervalSet set;

	/**
	 * Creates a set transition to {@code target}.
	 *
	 * @param target destination state
	 * @param set symbols to match, or {@code null} to match
	 * {@link Token#INVALID_TYPE} only
	 */
	public SetTransition(@NotNull ATNState target, @Nullable IntervalSet set) {
		super(target);
		if ( set == null ) set = IntervalSet.of(Token.INVALID_TYPE);
		this.set = set;
	}

	/**
	 * Returns {@link Transition#SET}.
	 *
	 * @return {@link Transition#SET}
	 */
	@Override
	public int getSerializationType() {
		return SET;
	}

	/**
	 * Returns {@link #set}.
	 *
	 * @return the matched symbol set
	 */
	@Override
	@NotNull
	public IntervalSet label() { return set; }

	/**
	 * Matches {@code symbol} when {@link #set} contains it. The vocabulary
	 * bounds are not consulted.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest vocabulary symbol; ignored
	 * @param maxVocabSymbol highest vocabulary symbol; ignored
	 * @return {@code true} when {@code set} contains {@code symbol}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return set.contains(symbol);
	}

	/**
	 * Returns {@link IntervalSet#toString()} for {@link #set}.
	 *
	 * @return the set text
	 */
	@Override
	@NotNull
	public String toString() {
		return set.toString();
	}
}
