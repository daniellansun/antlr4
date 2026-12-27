/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Decision state for {@code A+} and {@code (A|B)+}.  It has two transitions:
 * one to the loop back to start of the block and one to exit.
 */
public final class PlusLoopbackState extends DecisionState {

	/**
	 * Returns {@link ATNState#PLUS_LOOP_BACK}, the state kind of a {@code +}
	 * loopback decision.
	 *
	 * @return {@link ATNState#PLUS_LOOP_BACK}
	 */
	@Override
	public int getStateType() {
		return PLUS_LOOP_BACK;
	}
}
