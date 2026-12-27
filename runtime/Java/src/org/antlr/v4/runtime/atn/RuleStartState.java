/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * First state of a rule.
 */
public final class RuleStartState extends ATNState {
	/**
	 * Stop state that ends this rule.
	 */
	public RuleStopState stopState;

	/**
	 * {@code true} when this rule is a precedence (left-recursive) rule.
	 */
	public boolean isPrecedenceRule;

	/**
	 * {@code true} when this rule is a left-factored variant.
	 */
	public boolean leftFactored;

	/**
	 * Returns {@link ATNState#RULE_START}, the state kind of a rule start.
	 *
	 * @return {@link ATNState#RULE_START}
	 */
	@Override
	public int getStateType() {
		return RULE_START;
	}
}
