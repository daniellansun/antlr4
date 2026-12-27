/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * ATN state that chooses among outgoing alternatives. Decision numbers are
 * assigned when the ATN is built.
 */
public abstract class DecisionState extends ATNState {
	/**
	 * Decision number, or {@code -1} when this state has not been numbered.
	 */
	public int decision = -1;

	/**
	 * {@code true} when this decision is the entry of a non-greedy quantifier.
	 */
	public boolean nonGreedy;

	/**
	 * {@code true} when this decision carries the {@code sll} grammar option
	 * and is predicted with SLL.
	 */
	public boolean sll;
}
