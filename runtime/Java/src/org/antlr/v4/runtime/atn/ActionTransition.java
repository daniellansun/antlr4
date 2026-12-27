/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Epsilon transition that records an action in {@link #ruleIndex}. It does not
 * match symbols. {@link #actionIndex} is {@code -1} when the action has no
 * index, and {@link #isCtxDependent} is {@code true} when the action reads
 * local context such as {@code $i}.
 */
public final class ActionTransition extends Transition {
	/**
	 * Index of the rule that contains the action.
	 */
	public final int ruleIndex;

	/**
	 * Index of the action within {@link #ruleIndex}, or {@code -1} when unset.
	 */
	public final int actionIndex;

	/**
	 * {@code true} when the action reads local context, such as {@code $i}.
	 */
	public final boolean isCtxDependent; // e.g., $i ref in action

	/**
	 * Creates an action transition with {@link #actionIndex} {@code -1} and
	 * {@link #isCtxDependent} {@code false}.
	 *
	 * @param target destination state
	 * @param ruleIndex index of the rule that contains the action
	 */
	public ActionTransition(@NotNull ATNState target, int ruleIndex) {
		this(target, ruleIndex, -1, false);
	}

	/**
	 * Creates an action transition.
	 *
	 * @param target destination state
	 * @param ruleIndex index of the rule that contains the action
	 * @param actionIndex index of the action within the rule, or {@code -1}
	 * @param isCtxDependent {@code true} when the action reads local context
	 */
	public ActionTransition(@NotNull ATNState target, int ruleIndex, int actionIndex, boolean isCtxDependent) {
		super(target);
		this.ruleIndex = ruleIndex;
		this.actionIndex = actionIndex;
		this.isCtxDependent = isCtxDependent;
	}

	/**
	 * Returns {@link Transition#ACTION}. This transition does not match symbols.
	 *
	 * @return {@link Transition#ACTION}
	 */
	@Override
	public int getSerializationType() {
		return ACTION;
	}

	/**
	 * Returns {@code true}. Traversing this transition does not consume an input
	 * symbol.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEpsilon() {
		return true; // we are to be ignored by analysis 'cept for predicates
	}

	/**
	 * Does not match symbols. Action transitions are traversed without consuming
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
	 * Returns {@code action_ruleIndex:actionIndex}.
	 *
	 * @return the action text
	 */
	@Override
	public String toString() {
		return "action_"+ruleIndex+":"+actionIndex;
	}
}
