/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Ordinary ATN state used between rule, block, and loop boundary states.
 *
 * @author Sam Harwell
 */
public final class BasicState extends ATNState {

	/**
	 * Returns {@link ATNState#BASIC}, the state kind of an ordinary ATN state.
	 *
	 * @return {@link ATNState#BASIC}
	 */
	@Override
	public int getStateType() {
		return BASIC;
	}

}
