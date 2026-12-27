/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * State that returns a closure loop to its {@link StarLoopEntryState}.
 * The entry is the target of transition 0.
 */
public final class StarLoopbackState extends ATNState {
	/**
	 * Returns the {@link StarLoopEntryState} targeted by transition 0.
	 *
	 * @return the loop entry this state returns to
	 */
	public final StarLoopEntryState getLoopEntryState() {
		return (StarLoopEntryState)transition(0).target;
	}

	/**
	 * Returns {@link ATNState#STAR_LOOP_BACK}, the state kind of a closure
	 * loopback.
	 *
	 * @return {@link ATNState#STAR_LOOP_BACK}
	 */
	@Override
	public int getStateType() {
		return STAR_LOOP_BACK;
	}
}
