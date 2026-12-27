/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Removes redundant epsilon transitions that trail a state already connected to its target.
 *
 * @author Terence Parr
 */
public class TailEpsilonRemover extends ATNVisitor {
	@NotNull
	private final ATN _atn;
	private int[] visitedStamps;
	private int currentStamp;

	/**
	 * Creates a tail epsilon remover from {@code atn}.
	 *
	 * @param atn the ATN
	 */
	public TailEpsilonRemover(@NotNull ATN atn) {
		this._atn = atn;
	}

	/**
	 * Visits reachable states from {@code s} using a reusable generation-stamped
	 * primitive array instead of allocating a boxed {@code HashSet<Integer>}.
	 *
	 * @param s ATN state to visit
	 */
	void visitPooled(@NotNull ATNState s) {
		int stamp = ++currentStamp;
		if (stamp == 0) {
			if (visitedStamps != null) {
				Arrays.fill(visitedStamps, 0);
			}
			stamp = currentStamp = 1;
		}
		visitPooled_(s, stamp);
	}

	private void visitPooled_(@NotNull ATNState s, int stamp) {
		int stateNum = s.stateNumber;
		if (stateNum < 0) {
			return;
		}
		int[] stamps = ensureVisitedCapacity(stateNum);
		if (stamps[stateNum] == stamp) {
			return;
		}
		stamps[stateNum] = stamp;
		visitState(s);
		int n = s.getNumberOfTransitions();
		for (int i = 0; i < n; i++) {
			Transition t = s.transition(i);
			if (t instanceof RuleTransition) {
				continue;
			}
			visitPooled_(t.target, stamp);
		}
	}

	private int[] ensureVisitedCapacity(int stateNum) {
		int[] stamps = visitedStamps;
		if (stamps == null || stateNum >= stamps.length) {
			int targetSize = Math.max(stateNum + 1, _atn.states.size());
			int newLen = stamps == null ? Math.max(64, targetSize) : Math.max(targetSize, stamps.length << 1);
			stamps = stamps == null ? new int[newLen] : Arrays.copyOf(stamps, newLen);
			visitedStamps = stamps;
		}
		return stamps;
	}

	/**
	 * Visits state.
	 *
	 * @param p the {@code ATNState} value
	 */
	@Override
	public void visitState(@NotNull ATNState p) {
		if (p.getStateType() == ATNState.BASIC && p.getNumberOfTransitions() == 1) {
			ATNState q = p.transition(0).target;
			if (p.transition(0) instanceof RuleTransition) {
				q = ((RuleTransition) p.transition(0)).followState;
			}
			if (q.getStateType() == ATNState.BASIC) {
				// we have p-x->q for x in {rule, action, pred, token, ...}
				// if edge out of q is single epsilon to block end
				// we can strip epsilon p-x->q-eps->r
				Transition trans = q.transition(0);
				if (q.getNumberOfTransitions() == 1 && trans instanceof EpsilonTransition) {
					ATNState r = trans.target;
					if (r instanceof BlockEndState || r instanceof PlusLoopbackState || r instanceof StarLoopbackState) {
						// skip over q
						if (p.transition(0) instanceof RuleTransition) {
							((RuleTransition) p.transition(0)).followState = r;
						}
						else {
							p.transition(0).target = r;
						}
						_atn.removeState(q);
					}
				}
			}
		}
	}
}
