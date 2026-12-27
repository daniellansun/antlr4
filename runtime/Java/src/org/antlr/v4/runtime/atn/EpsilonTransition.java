/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Transition traversed without consuming an input symbol. It does not match
 * symbols. {@link #outermostPrecedenceReturn()} identifies a precedence-rule
 * return when the value is not {@code -1}.
 */
public final class EpsilonTransition extends Transition {

	private final int outermostPrecedenceReturn;

	/**
	 * Creates an epsilon transition to {@code target} that is not a precedence
	 * return.
	 *
	 * @param target destination state
	 */
	public EpsilonTransition(@NotNull ATNState target) {
		this(target, -1);
	}

	/**
	 * Creates an epsilon transition to {@code target}.
	 *
	 * @param target destination state
	 * @param outermostPrecedenceReturn rule index returned from when this edge
	 * leaves the outermost precedence rule at precedence 0, or {@code -1} when
	 * this edge is not that return
	 */
	public EpsilonTransition(@NotNull ATNState target, int outermostPrecedenceReturn) {
		super(target);
		this.outermostPrecedenceReturn = outermostPrecedenceReturn;
	}

	/**
	 * @return the rule index of a precedence rule for which this transition is
	 * returning from, where the precedence value is 0; otherwise, -1.
	 *
	 * @see ATNConfig#isPrecedenceFilterSuppressed()
	 * @see ParserATNSimulator#applyPrecedenceFilter(ATNConfigSet, ParserRuleContext, PredictionContextCache) 
	 * @since 4.4.1
	 */
	public int outermostPrecedenceReturn() {
		return outermostPrecedenceReturn;
	}

	/**
	 * Returns {@link Transition#EPSILON}. This transition does not match symbols.
	 *
	 * @return {@link Transition#EPSILON}
	 */
	@Override
	public int getSerializationType() {
		return EPSILON;
	}

	/**
	 * Returns {@code true}. Traversing this transition does not consume an input
	 * symbol.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEpsilon() { return true; }

	/**
	 * Does not match symbols. Epsilon transitions are taken without consuming
	 * input.
	 *
	 * @param symbol input symbol; ignored
	 * @param minVocabSymbol lowest vocabulary symbol; ignored
	 * @param maxVocabSymbol highest vocabulary symbol; ignored
	 * @return always {@code false}
	 */
	@Override
	public boolean matches(int symbol, int minVocabSymbol, int maxVocabSymbol) {
		return false;
	}

	/**
	 * Returns the text {@code epsilon}.
	 *
	 * @return {@code epsilon}
	 */
	@Override
	@NotNull
	public String toString() {
		return "epsilon";
	}
}
