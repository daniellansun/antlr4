/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * The Tokens rule start state linking to each lexer rule start state.
 */
public final class TokensStartState extends DecisionState {

	/**
	 * Lexer mode index in {@link ATN#modeToDFA} ({@code 0..32766}), or
	 * {@code -1} when unassigned or beyond {@link Short#MAX_VALUE}. Uses free
	 * superclass-gap padding on OpenJDK 17/25 ({@code +0 B} JOL) and {@code +8 B}
	 * per lexer mode on OpenJDK 8, with {@code +0 B} JOL on
	 * {@link org.antlr.v4.runtime.dfa.DFA} and {@link org.antlr.v4.runtime.dfa.DFAState}.
	 */
	short modeIndex = -1;

	/**
	 * Returns {@link ATNState#TOKEN_START}, the state kind of the lexer
	 * {@code Tokens} rule start state.
	 *
	 * @return {@link ATNState#TOKEN_START}
	 */
	@Override
	public int getStateType() {
		return TOKEN_START;
	}
}
