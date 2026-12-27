/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Epsilon transition that invokes the rule at {@link #target} and resumes at
 * {@link #followState}. It does not match symbols.
 */
public final class RuleTransition extends Transition {
	/**
	 * Index of the invoked rule. No rule object is available at runtime.
	 */
	public final int ruleIndex;     // no Rule object at runtime

	/**
	 * Precedence of the invoked rule, or {@code 0} when the rule is not a
	 * precedence rule.
	 */
	public final int precedence;

	/**
	 * State at which simulation resumes after the invoked rule returns.
	 */
	@NotNull
	public ATNState followState;

	/**
	 * {@code true} when every path from {@link #followState} along raw
	 * transitions reaches a {@link RuleStopState} using only epsilon transitions.
	 */
	public boolean tailCall;

	/**
	 * {@code true} when every path from {@link #followState} along optimized
	 * transitions reaches a {@link RuleStopState} using only epsilon transitions.
	 */
	public boolean optimizedTailCall;

	/**
	 * Creates a rule transition with precedence {@code 0}.
	 *
	 * @param ruleStart start state of the invoked rule; also the transition target
	 * @param ruleIndex index of the invoked rule
	 * @param followState state at which simulation resumes after the invoked rule
	 * @deprecated Use
	 * {@link #RuleTransition(RuleStartState, int, int, ATNState)} instead.
	 */
	@Deprecated
	public RuleTransition(@NotNull RuleStartState ruleStart,
						  int ruleIndex,
						  @NotNull ATNState followState)
	{
		this(ruleStart, ruleIndex, 0, followState);
	}

	/**
	 * Creates a rule-invocation transition.
	 *
	 * @param ruleStart start state of the invoked rule; also the transition target
	 * @param ruleIndex index of the invoked rule
	 * @param precedence precedence of the invoked rule, or {@code 0} when it is
	 * not a precedence rule
	 * @param followState state at which simulation resumes after the invoked rule
	 */
	public RuleTransition(@NotNull RuleStartState ruleStart,
						  int ruleIndex,
						  int precedence,
						  @NotNull ATNState followState)
	{
		super(ruleStart);
		this.ruleIndex = ruleIndex;
		this.precedence = precedence;
		this.followState = followState;
	}

	/**
	 * Returns {@link Transition#RULE}. This transition does not match symbols.
	 *
	 * @return {@link Transition#RULE}
	 */
	@Override
	public int getSerializationType() {
		return RULE;
	}

	/**
	 * Returns {@code true}. Traversing this transition does not consume an input
	 * symbol; the simulator pushes {@link #followState} and enters the rule.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEpsilon() { return true; }

	/**
	 * Does not match symbols. Rule transitions are traversed without consuming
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
}
