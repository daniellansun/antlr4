/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Terminal node of a simple {@code (a|b|c)} block.
 */
public final class BlockEndState extends ATNState {
	/**
	 * {@link BlockStartState} that opens the block closed by this state.
	 */
	public BlockStartState startState;

	/**
	 * Returns {@link ATNState#BLOCK_END}, the state kind of a simple
	 * alternative-block end.
	 *
	 * @return {@link ATNState#BLOCK_END}
	 */
	@Override
	public int getStateType() {
		return BLOCK_END;
	}
}
