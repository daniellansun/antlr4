/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Package-private flat invoking-return-state table builder and optimized
 * tail-call traversal helpers shared by full-context ATN simulation and
 * {@link ContextFollowAnalyzer}.
 */
final class InvokingReturnStateSupport {

	private InvokingReturnStateSupport() {
	}

	/**
	 * Builds a flat {@code int[]} indexed by {@code ATNState.stateNumber}:
	 * non-negative entries store {@code rt.followState.stateNumber} for
	 * non-elidable {@link RuleTransition} callers; negative entries other than
	 * {@link Integer#MIN_VALUE} store {@code ~followState.stateNumber} for
	 * optimized tail-call callers ({@code rt.tailCall && rt.optimizedTailCall});
	 * {@link Integer#MIN_VALUE} marks non-invoking or unmapped states.
	 */
	@NotNull
	static int[] buildInvokingReturnStates(@NotNull ATN atn) {
		final int n = atn.states.size();
		final int[] table = new int[n];
		for (int i = 0; i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s != null && s.getNumberOfTransitions() > 0) {
				Transition tr = s.transition(0);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					if (rt.followState != null) {
						int follow = rt.followState.stateNumber;
						if (follow >= 0 && follow < Integer.MAX_VALUE) {
							table[i] = (rt.tailCall && rt.optimizedTailCall) ? ~follow : follow;
							continue;
						}
					}
				}
			}
			table[i] = Integer.MIN_VALUE;
		}
		return table;
	}

	/**
	 * Skips tail-call frames strictly matching {@link ParserATNSimulator#buildFullContextInitial}:
	 * only when {@code optimizeTailCalls && transition.tailCall && transition.optimizedTailCall}.
	 *
	 * @param atn parser ATN providing invoking-state lookup
	 * @param context starting rule context
	 * @param optimizeTailCalls whether tail-call frame elision is enabled
	 * @return the first non-elidable enclosing context, or {@link ParserRuleContext#EMPTY}
	 */
	@NotNull
	static ParserRuleContext skipOptimizedTailCalls(@NotNull ATN atn,
													@NotNull ParserRuleContext context,
													boolean optimizeTailCalls)
	{
		if (!optimizeTailCalls) {
			return context;
		}
		while (!context.isEmpty()) {
			ATNState state = atn.getCachedState(context.invokingState);
			RuleTransition transition = (RuleTransition) state.transition(0);
			if (!transition.tailCall || !transition.optimizedTailCall) {
				break;
			}
			ParserRuleContext parent = context.getParent();
			if (parent == null) {
				return ParserRuleContext.EMPTY;
			}
			context = parent;
		}
		return context;
	}

	/**
	 * Flat-table equivalent of {@link #skipOptimizedTailCalls}
	 * avoiding per-frame {@code ATNState}/{@code Transition} pointer chasing.
	 */
	@NotNull
	static ParserRuleContext skipOptimizedTailCallsFast(@NotNull ParserATNSimulator sim,
														@NotNull int[] retTable,
														@NotNull ParserRuleContext context)
	{
		if (!sim.optimize_tail_calls) {
			return context;
		}
		while (!context.isEmpty()) {
			int inv = context.invokingState;
			if (inv < 0 || inv >= retTable.length) {
				return skipOptimizedTailCalls(sim.atn, context, true);
			}
			int entry = retTable[inv];
			if (entry >= 0) {
				break;
			}
			if (entry == Integer.MIN_VALUE) {
				return skipOptimizedTailCalls(sim.atn, context, true);
			}
			ParserRuleContext parent = context.getParent();
			if (parent == null) {
				return ParserRuleContext.EMPTY;
			}
			context = parent;
		}
		return context;
	}

	/**
	 * Resolves the return-state key for {@code rem} after
	 * {@link #skipOptimizedTailCallsFast}, decoding {@code ~entry} when
	 * {@code optimize_tail_calls} is {@code false}.
	 */
	static int resolveReturnStateSlow(@NotNull ParserATNSimulator sim,
									  @NotNull int[] retTable,
									  @NotNull ParserRuleContext rem)
	{
		if (rem.isEmpty()) {
			return PredictionContext.EMPTY_FULL_STATE_KEY;
		}
		int inv = rem.invokingState;
		if (inv >= 0 && inv < retTable.length) {
			int entry = retTable[inv];
			if (entry >= 0) {
				return entry;
			}
			if (entry != Integer.MIN_VALUE) {
				return ~entry;
			}
		}
		return sim.getReturnState(rem);
	}
}
