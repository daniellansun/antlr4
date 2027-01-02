/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.CodePointTransitions;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;

import java.util.List;

/**
 * Collapses and rewrites ATN states after the factory has built the raw network.
 *
 * @author Sam Harwell
 */
public class ATNOptimizer {

	/**
	 * Optimizes the ATN of the grammar.
	 *
	 * @param g grammar being processed
	 * @param atn the ATN
	 */
	public static void optimize(@NotNull Grammar g, @NotNull ATN atn) {
		optimizeSets(g, atn);
		optimizeStates(atn);
	}

	private static void optimizeSets(Grammar g, ATN atn) {
		if (g.isParser()) {
			// parser codegen doesn't currently support SetTransition
			return;
		}

		int removedStates = 0;
		List<DecisionState> decisions = atn.decisionToState;
		for (DecisionState decision : decisions) {
			if (decision.ruleIndex >= 0) {
				Rule rule = g.getRule(decision.ruleIndex);
				if (Character.isLowerCase(rule.name.charAt(0))) {
					// parser codegen doesn't currently support SetTransition
					continue;
				}
			}

			IntervalSet setTransitions = new IntervalSet();
			for (int i = 0; i < decision.getNumberOfTransitions(); i++) {
				Transition epsTransition = decision.transition(i);
				if (!(epsTransition instanceof EpsilonTransition)) {
					continue;
				}

				if (epsTransition.target.getNumberOfTransitions() != 1) {
					continue;
				}

				Transition transition = epsTransition.target.transition(0);
				if (!(transition.target instanceof BlockEndState)) {
					continue;
				}

				if (transition instanceof NotSetTransition) {
					// TODO: not yet implemented
					continue;
				}

				if (transition instanceof AtomTransition
					|| transition instanceof RangeTransition
					|| transition instanceof SetTransition)
				{
					setTransitions.add(i);
				}
			}

			// due to min alt resolution policies, can only collapse sequential alts
			for (int i = setTransitions.getIntervals().size() - 1; i >= 0; i--) {
				Interval interval = setTransitions.getIntervals().get(i);
				if (interval.length() <= 1) {
					continue;
				}

				ATNState blockEndState = decision.transition(interval.a).target.transition(0).target;
				IntervalSet matchSet = new IntervalSet();
				for (int j = interval.a; j <= interval.b; j++) {
					Transition matchTransition = decision.transition(j).target.transition(0);
					if (matchTransition instanceof NotSetTransition) {
						throw new UnsupportedOperationException("Not yet implemented.");
					}
					IntervalSet set = matchTransition.label();
					if (!matchSet.isNil()) {
						List<Interval> intervals = set.getIntervals();
						int sSize = intervals.size();
						if (sSize == 1) {
							Interval setInterval = intervals.get(0);
							int a = setInterval.a;
							int b = setInterval.b;
							if (a != -1 && b != -1) {
								int v = CaseInsensitiveRangeFolder.firstOverlapCodePoint(matchSet, a, b);
								if (v >= 0) {
									reportCharCollision(g, v, matchSet);
								}
							}
						}
						else if (sSize > 1) {
							List<Interval> matchIntervals = matchSet.getIntervals();
							int mSize = matchIntervals.size();
							int mi = 0;
							for (int si = 0; si < sSize && mi < mSize; si++) {
								Interval setInterval = intervals.get(si);
								int a = setInterval.a;
								int b = setInterval.b;
								if (a == -1 || b == -1 || a > b) {
									continue;
								}
								while (mi < mSize && matchIntervals.get(mi).b < a) {
									if (mSize - mi > ((sSize - si) << 2)) {
										mi = advanceIntervalIndex(matchIntervals, mi + 1, mSize, a);
										break;
									}
									mi++;
								}
								if (mi >= mSize) {
									break;
								}
								Interval m = matchIntervals.get(mi);
								if (m.a <= b) {
									int v = Math.max(a, m.a);
									if (v >= 0) {
										reportCharCollision(g, v, matchSet);
									}
								}
							}
						}
					}
					matchSet.addAll(set);
				}

				Transition newTransition;
				if (matchSet.getIntervals().size() == 1) {
					if (matchSet.size() == 1) {
						newTransition = CodePointTransitions.createWithCodePoint(blockEndState, matchSet.getMinElement());
					}
					else {
						Interval matchInterval = matchSet.getIntervals().get(0);
						newTransition = CodePointTransitions.createWithCodePointRange(blockEndState, matchInterval.a, matchInterval.b);
					}
				}
				else {
					newTransition = new SetTransition(blockEndState, matchSet);
				}

				decision.transition(interval.a).target.setTransition(0, newTransition);
				for (int j = interval.a + 1; j <= interval.b; j++) {
					Transition removed = decision.removeTransition(interval.a + 1);
					atn.removeState(removed.target);
					removedStates++;
				}
			}
		}

//		System.out.println("ATN optimizer removed " + removedStates + " states by collapsing sets.");
	}

	private static void reportCharCollision(Grammar g, int codePoint, IntervalSet matchSet) {
		// TODO: Token is missing (i.e. position in source will not be displayed).
		g.tool.errMgr.grammarError(ErrorType.CHARACTERS_COLLISION_IN_SET, g.fileName,
			null,
			CharSupport.getANTLRCharLiteralForChar(codePoint),
			CharSupport.getIntervalSetEscapedString(matchSet));
	}

	/**
	 * Optimizes states.
	 *
	 * @param atn the ATN
	 */
	static void optimizeStates(ATN atn) {
		List<ATNState> states = atn.states;

		int current = 0;
		for (int i = 0; i < states.size(); i++) {
			ATNState state = states.get(i);
			if (state == null) {
				continue;
			}

			if (i != current) {
				state.stateNumber = current;
				states.set(current, state);
				states.set(i, null);
			}

			current++;
		}

//		System.out.println("ATN optimizer removed " + (states.size() - current) + " null states.");
		states.subList(current, states.size()).clear();
	}

	private static int advanceIntervalIndex(List<Interval> list, int start, int size, int target) {
		if (start >= size || list.get(start).b >= target) {
			return start;
		}
		int prev = start;
		int step = 1;
		int bound = prev + 1;
		while (bound < size && list.get(bound).b < target) {
			prev = bound;
			if (step <= 0 || step > size - bound) {
				bound = size;
				break;
			}
			bound += step;
			step <<= 1;
		}
		int lo = prev + 1;
		int hi = Math.min(bound, size);
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (list.get(mid).b < target) {
				lo = mid + 1;
			}
			else {
				hi = mid;
			}
		}
		return lo;
	}

	/**
	 * Marks {@link StarLoopEntryState#precedenceRuleDecision} on build-time
	 * parser ATNs, matching {@code ATNDeserializer.markPrecedenceDecisions} so
	 * build-time analyzers observe the same flag as deserialized runtime ATNs.
	 *
	 * @param atn parser or lexer ATN to mark in place
	 */
	static void markPrecedenceDecisions(ATN atn) {
		if (atn == null || atn.grammarType != ATNType.PARSER || atn.ruleToStartState == null) {
			return;
		}
		int numRules = atn.ruleToStartState.length;
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState state = atn.states.get(i);
			if (!(state instanceof StarLoopEntryState)) {
				continue;
			}
			StarLoopEntryState loopEntry = (StarLoopEntryState) state;
			int ruleIdx = loopEntry.ruleIndex;
			if (ruleIdx < 0 || ruleIdx >= numRules) {
				continue;
			}
			RuleStartState ruleStart = atn.ruleToStartState[ruleIdx];
			if (ruleStart == null || !ruleStart.isPrecedenceRule) {
				continue;
			}
			int numTransitions = loopEntry.getNumberOfTransitions();
			if (numTransitions <= 0) {
				continue;
			}
			ATNState maybeLoopEndState = loopEntry.transition(numTransitions - 1).target;
			if (maybeLoopEndState instanceof LoopEndState
				&& maybeLoopEndState.epsilonOnlyTransitions
				&& maybeLoopEndState.getNumberOfTransitions() > 0
				&& maybeLoopEndState.transition(0).target instanceof RuleStopState) {
				loopEntry.precedenceRuleDecision = true;
			}
		}
	}

	private ATNOptimizer() {
	}

}
