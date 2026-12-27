/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Transition that matches any symbol in the vocabulary range
 * {@code [minVocabSymbol, maxVocabSymbol]}.
 */
public final class WildcardTransition extends Transition {
	/**
	 * Creates a wildcard transition to {@code target}.
	 *
	 * @param target destination state
	 */
	public WildcardTransition(@NotNull ATNState target) { super(target); }

	/**
	 * Returns {@link Transition#WILDCARD}.
	 *
	 * @return {@link Transition#WILDCARD}
	 */
	@Override
	public int getSerializationType() {
		return WILDCARD;
	}

	/**
	 * Matches {@code symbol} when it lies in the closed vocabulary range.
	 *
	 * @param symbol input symbol to test
	 * @param minVocabSymbol lowest symbol in the vocabulary
	 * @param maxVocabSymbol highest symbol in the vocabulary
	 * @return {@code true} when {@code minVocabSymbol <= symbol <= maxVocabSymbol}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return symbol >= minVocabSymbol && symbol <= maxVocabSymbol;
	}

	/**
	 * Returns the text {@code .}.
	 *
	 * @return {@code .}
	 */
	@Override
	@NotNull
	public String toString() {
		return ".";
	}
}
