/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Start of a plain alternative block {@code (a|b|c)}, rather than a
 * {@code +} or {@code *} block.
 *
 * @author Sam Harwell
 */
public final class BasicBlockStartState extends BlockStartState {

	/**
	 * Returns {@link ATNState#BLOCK_START}, the state kind of a plain
	 * alternative-block start.
	 *
	 * @return {@link ATNState#BLOCK_START}
	 */
	@Override
	public int getStateType() {
		return BLOCK_START;
	}

}
