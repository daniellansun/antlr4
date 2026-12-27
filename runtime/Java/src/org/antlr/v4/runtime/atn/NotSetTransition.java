/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Transition that matches vocabulary symbols outside {@link #set}. Symbols
 * outside {@code [minVocabSymbol, maxVocabSymbol]} do not match.
 */
public final class NotSetTransition extends SetTransition {
	/**
	 * Creates a complement-set transition to {@code target}.
	 *
	 * @param target destination state
	 * @param set symbols that do not match, or {@code null} to treat
	 * {@link org.antlr.v4.runtime.Token#INVALID_TYPE} as the excluded symbol
	 */
	public NotSetTransition(@NotNull ATNState target, @Nullable IntervalSet set) {
		super(target, set);
	}

	/**
	 * Returns {@link Transition#NOT_SET}.
	 *
	 * @return {@link Transition#NOT_SET}
	 */
	@Override
	public int getSerializationType() {
		return NOT_SET;
	}

	/**
	 * Matches {@code symbol} when it lies in the vocabulary range and
	 * {@link #set} does not contain it.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest symbol in the vocabulary
	 * @param maxVocabSymbol highest symbol in the vocabulary
	 * @return {@code true} when {@code symbol} is in range and not in {@link #set}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return symbol >= minVocabSymbol
			&& symbol <= maxVocabSymbol
			&& !super.matches(symbol, minVocabSymbol, maxVocabSymbol);
	}

	/**
	 * Returns {@code ~} followed by the text of {@link #set}.
	 *
	 * @return the complemented set text
	 */
	@Override
	public String toString() {
		return '~'+super.toString();
	}
}
