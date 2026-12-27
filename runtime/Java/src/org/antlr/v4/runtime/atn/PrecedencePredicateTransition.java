/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Epsilon transition that carries a precedence predicate {@code precedence >= _p}.
 * It does not match symbols.
 *
 * @author Sam Harwell
 */
public final class PrecedencePredicateTransition extends AbstractPredicateTransition {
	/**
	 * Precedence compared with the current precedence {@code _p}.
	 */
	public final int precedence;

	@NotNull
	private final SemanticContext.PrecedencePredicate predicate;

	/**
	 * Creates a precedence-predicate transition for {@code precedence >= _p}.
	 *
	 * @param target destination state
	 * @param precedence precedence value that must be greater than or equal to
	 * {@code _p}
	 */
	public PrecedencePredicateTransition(@NotNull ATNState target, int precedence) {
		super(target);
		this.precedence = precedence;
		this.predicate = SemanticContext.PrecedencePredicate.of(precedence);
	}

	/**
	 * Returns {@link Transition#PRECEDENCE}. This transition does not match
	 * symbols.
	 *
	 * @return {@link Transition#PRECEDENCE}
	 */
	@Override
	public int getSerializationType() {
		return PRECEDENCE;
	}

	/**
	 * Returns {@code true}. Traversing this transition does not consume an input
	 * symbol.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEpsilon() {
		return true;
	}

	/**
	 * Does not match symbols. Precedence predicates are evaluated by the
	 * simulator and do not consume input.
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
	 * Returns the precedence predicate carried by this transition.
	 *
	 * @return the {@link SemanticContext.PrecedencePredicate} for {@link #precedence}
	 */
	public SemanticContext.PrecedencePredicate getPredicate() {
		return predicate;
	}

	/**
	 * Returns {@code precedence >= _p}.
	 *
	 * @return the predicate text
	 */
	@Override
	public String toString() {
		return precedence + " >= _p";
	}

}
