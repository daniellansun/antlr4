/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Mark the end of a * or + loop.
 */
public final class LoopEndState extends ATNState {
	/**
	 * State at which this loop continues.
	 */
	public ATNState loopBackState;

	/**
	 * Returns {@link ATNState#LOOP_END}, the state kind of a {@code *} or
	 * {@code +} loop end.
	 *
	 * @return {@link ATNState#LOOP_END}
	 */
	@Override
	public int getStateType() {
		return LOOP_END;
	}
}
