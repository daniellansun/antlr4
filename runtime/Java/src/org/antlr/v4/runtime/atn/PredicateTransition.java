/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Epsilon transition that carries one semantic predicate, identified by
 * {@link #ruleIndex} and {@link #predIndex}. It does not match symbols.
 * {@link #isCtxDependent} is {@code true} when the predicate reads local
 * context such as {@code $i}.
 */
public final class PredicateTransition extends AbstractPredicateTransition {
	/**
	 * Index of the rule that contains the predicate.
	 */
	public final int ruleIndex;

	/**
	 * Index of the predicate within {@link #ruleIndex}.
	 */
	public final int predIndex;

	/**
	 * {@code true} when the predicate reads local context, such as {@code $i}.
	 */
	public final boolean isCtxDependent;  // e.g., $i ref in pred

	@NotNull
	private final SemanticContext.Predicate predicate;

	/**
	 * Creates a predicate transition and its {@link SemanticContext.Predicate}.
	 *
	 * @param target destination state
	 * @param ruleIndex index of the rule that contains the predicate
	 * @param predIndex index of the predicate within the rule
	 * @param isCtxDependent {@code true} when the predicate reads local context
	 */
	public PredicateTransition(@NotNull ATNState target, int ruleIndex, int predIndex, boolean isCtxDependent) {
		super(target);
		this.ruleIndex = ruleIndex;
		this.predIndex = predIndex;
		this.isCtxDependent = isCtxDependent;
		this.predicate = new SemanticContext.Predicate(ruleIndex, predIndex, isCtxDependent);
	}

	/**
	 * Returns {@link Transition#PREDICATE}. This transition does not match
	 * symbols.
	 *
	 * @return {@link Transition#PREDICATE}
	 */
	@Override
	public int getSerializationType() {
		return PREDICATE;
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
	 * Does not match symbols. Predicate transitions are evaluated by the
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
	 * Returns the predicate carried by this transition.
	 *
	 * @return the {@link SemanticContext.Predicate} built from {@link #ruleIndex},
	 * {@link #predIndex}, and {@link #isCtxDependent}
	 */
	public SemanticContext.Predicate getPredicate() {
		return predicate;
	}

	/**
	 * Returns {@code pred_ruleIndex:predIndex}.
	 *
	 * @return the predicate text
	 */
	@Override
	@NotNull
	public String toString() {
		return "pred_"+ruleIndex+":"+predIndex;
	}

}
