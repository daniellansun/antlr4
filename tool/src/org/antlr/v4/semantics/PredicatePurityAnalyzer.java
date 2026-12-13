/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Static diagnostic analyzer identifying semantic predicates that appear after
 * a token, non-nullable rule reference, or embedded action inside a
 * multi-alternative parser decision and are therefore not consulted while
 * predicting that decision.
 *
 * <p>In ALL(*), predicates reachable at depth 0 before any token or action are
 * collected into the decision's lookahead
 * {@link org.antlr.v4.runtime.atn.SemanticContext}, whereas predicates that
 * appear only after a consumed token, non-nullable rule call, or action are
 * assumed true during prediction and evaluated only when the committed
 * alternative reaches them. {@link #check(Grammar)} reports
 * {@link ErrorType#PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION} warnings with
 * each predicate's source location so grammar authors know which predicates
 * prediction ignores.</p>
 */
public final class PredicatePurityAnalyzer {
	private PredicatePurityAnalyzer() {
	}

	/**
	 * Scans every multi-alternative decision in parser grammar {@code g} and
	 * reports {@link ErrorType#PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION}
	 * for each semantic predicate reachable only after a token, non-nullable
	 * rule reference, or action within the decision's own rule.
	 *
	 * @return number of prediction-ignored predicates detected
	 */
	public static int check(Grammar g) {
		if (g == null || g.atn == null || g.isLexer() || g.sempreds == null || g.sempreds.isEmpty()) {
			return 0;
		}
		Map<Integer, PredAST> indexToPred = g.getIndexToPredicateMap();
		boolean[] pureEpsilonNullable = computePureEpsilonNullableRules(g.atn);
		int count = 0;
		for (DecisionState ds : g.atn.decisionToState) {
			if (ds == null || ds.getNumberOfTransitions() < 2) {
				continue;
			}
			ATNState stopBoundary = findStopBoundary(g.atn, ds);
			Rule r = g.getRule(ds.ruleIndex);
			String ruleName = r != null ? r.name : ("rule_" + ds.ruleIndex);
			count += scanDecision(g, ds, stopBoundary, ruleName, indexToPred, pureEpsilonNullable);
		}
		return count;
	}

	private static ATNState findStopBoundary(ATN atn, DecisionState ds) {
		if (ds instanceof BlockStartState) {
			return ((BlockStartState) ds).endState;
		}
		if (ds instanceof StarLoopEntryState || ds instanceof PlusLoopbackState) {
			ATNState loopEnd = findLoopEndState(ds);
			if (loopEnd != null) {
				return loopEnd;
			}
		}
		return atn.ruleToStopState[ds.ruleIndex];
	}

	private static ATNState findLoopEndState(ATNState loopDecision) {
		for (int i = 0, n = loopDecision.getNumberOfTransitions(); i < n; i++) {
			ATNState target = loopDecision.transition(i).target;
			if (target instanceof LoopEndState) {
				return target;
			}
		}
		return null;
	}

	/**
	 * Computes, via monotone fixed-point iteration, which rules can derive the
	 * empty string without consuming a token or crossing an
	 * {@link ActionTransition} (the exact condition under which depth-0 ATN
	 * closure can cross a {@link RuleTransition} while still collecting
	 * predicates).
	 */
	private static boolean[] computePureEpsilonNullableRules(ATN atn) {
		int numRules = atn.ruleToStartState != null ? atn.ruleToStartState.length : 0;
		boolean[] nullable = new boolean[numRules];
		BitSet visited = new BitSet();
		Deque<ATNState> queue = new ArrayDeque<ATNState>();
		boolean changed = true;
		while (changed) {
			changed = false;
			for (int r = 0; r < numRules; r++) {
				if (nullable[r]) {
					continue;
				}
				RuleStartState start = atn.ruleToStartState[r];
				RuleStopState stop = atn.ruleToStopState[r];
				if (start == null || stop == null) {
					continue;
				}
				visited.clear();
				queue.clear();
				if (start.stateNumber >= 0) {
					visited.set(start.stateNumber);
				}
				queue.add(start);
				while (!queue.isEmpty()) {
					ATNState u = queue.poll();
					if (u == stop) {
						nullable[r] = true;
						changed = true;
						break;
					}
					for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
						Transition t = u.transition(i);
						if (t instanceof ActionTransition || !t.isEpsilon()) {
							continue;
						}
						ATNState next;
						if (t instanceof RuleTransition) {
							RuleTransition rt = (RuleTransition) t;
							if (rt.ruleIndex < 0 || rt.ruleIndex >= numRules || !nullable[rt.ruleIndex]) {
								continue;
							}
							next = rt.followState;
						}
						else {
							next = t.target;
						}
						if (next != null && next.ruleIndex == r && next.stateNumber >= 0 && !visited.get(next.stateNumber)) {
							visited.set(next.stateNumber);
							queue.add(next);
						}
					}
				}
			}
		}
		return nullable;
	}

	/**
	 * Returns {@code true} iff {@code bss.endState} is reachable from
	 * {@code bss} intra-rule without consuming a token or crossing an
	 * {@link ActionTransition}.
	 */
	private static boolean blockCanDerivePureEpsilon(BlockStartState bss, boolean[] pureEpsilonNullable) {
		ATNState end = bss.endState;
		if (end == null) {
			return false;
		}
		int ruleIndex = bss.ruleIndex;
		BitSet visited = new BitSet();
		Deque<ATNState> queue = new ArrayDeque<ATNState>();
		if (bss.stateNumber >= 0) {
			visited.set(bss.stateNumber);
		}
		queue.add(bss);
		while (!queue.isEmpty()) {
			ATNState u = queue.poll();
			if (u == end) {
				return true;
			}
			for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
				Transition t = u.transition(i);
				if (t instanceof ActionTransition || !t.isEpsilon()) {
					continue;
				}
				ATNState next;
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					if (rt.ruleIndex < 0 || rt.ruleIndex >= pureEpsilonNullable.length
							|| !pureEpsilonNullable[rt.ruleIndex]) {
						continue;
					}
					next = rt.followState;
				}
				else {
					next = t.target;
				}
				if (next != null && next.ruleIndex == ruleIndex && next.stateNumber >= 0 && !visited.get(next.stateNumber)) {
					visited.set(next.stateNumber);
					queue.add(next);
				}
			}
		}
		return false;
	}

	private static int scanDecision(Grammar g,
									DecisionState ds,
									ATNState stopBoundary,
									String ruleName,
									Map<Integer, PredAST> indexToPred,
									boolean[] pureEpsilonNullable)
	{
		final int ruleIndex = ds.ruleIndex;
		int reported = 0;
		BitSet visitedBefore = new BitSet();
		BitSet visitedAfter = new BitSet();
		Deque<ATNState> qBefore = new ArrayDeque<ATNState>();
		Deque<ATNState> qAfter = new ArrayDeque<ATNState>();
		Set<PredicateTransition> depthZeroPreds = new HashSet<PredicateTransition>();
		Set<PredicateTransition> reportedPreds = new HashSet<PredicateTransition>();

		for (int i = 0, n = ds.getNumberOfTransitions(); i < n; i++) {
			enqueueBeforeTarget(ds.transition(i).target, ds, ruleIndex, stopBoundary,
				pureEpsilonNullable, visitedBefore, qBefore, visitedAfter, qAfter);
		}

		// Phase 1: walk strictly intra-rule pure epsilon paths before any
		// token, action, or non-nullable rule call (depth-0 collectible zone).
		while (!qBefore.isEmpty()) {
			ATNState u = qBefore.poll();
			if (isBoundary(u, ruleIndex, stopBoundary)) {
				continue;
			}
			for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
				Transition t = u.transition(i);
				if (t instanceof RuleTransition) {
					// Stay strictly intra-rule: follow followState, never enter callee target.
					RuleTransition rt = (RuleTransition) t;
					ATNState follow = rt.followState;
					if (rt.ruleIndex >= 0 && rt.ruleIndex < pureEpsilonNullable.length
							&& pureEpsilonNullable[rt.ruleIndex]) {
						enqueueBeforeTarget(follow, ds, ruleIndex, stopBoundary,
							pureEpsilonNullable, visitedBefore, qBefore, visitedAfter, qAfter);
					}
					else {
						enqueueAfterTarget(follow, ds, ruleIndex, stopBoundary, visitedAfter, qAfter);
					}
					continue;
				}
				ATNState v = t.target;
				if (t instanceof ActionTransition || !t.isEpsilon()) {
					enqueueAfterTarget(v, ds, ruleIndex, stopBoundary, visitedAfter, qAfter);
					continue;
				}
				if (t instanceof PredicateTransition) {
					depthZeroPreds.add((PredicateTransition) t);
				}
				enqueueBeforeTarget(v, ds, ruleIndex, stopBoundary,
					pureEpsilonNullable, visitedBefore, qBefore, visitedAfter, qAfter);
			}
		}

		// Phase 2: walk strictly intra-rule paths after a token, action, or
		// non-nullable rule/block, reporting predicates not collected at depth 0.
		while (!qAfter.isEmpty()) {
			ATNState u = qAfter.poll();
			if (isBoundary(u, ruleIndex, stopBoundary)) {
				continue;
			}
			for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
				Transition t = u.transition(i);
				if (t instanceof RuleTransition) {
					// Follow caller continuation intra-rule; never descend into callee.
					enqueueAfterTarget(((RuleTransition) t).followState, ds, ruleIndex, stopBoundary, visitedAfter, qAfter);
					continue;
				}
				if (t instanceof PredicateTransition) {
					PredicateTransition pt = (PredicateTransition) t;
					if (!depthZeroPreds.contains(pt) && reportedPreds.add(pt)) {
						reported++;
						if (g.tool != null && g.tool.errMgr != null) {
							PredAST predAST = indexToPred.get(pt.predIndex);
							Token tok = predAST != null ? predAST.token : null;
							g.tool.errMgr.grammarError(
								ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION,
								g.fileName,
								tok,
								ruleName,
								ds.decision);
						}
					}
				}
				enqueueAfterTarget(t.target, ds, ruleIndex, stopBoundary, visitedAfter, qAfter);
			}
		}
		return reported;
	}

	private static void enqueueBeforeTarget(ATNState v,
											DecisionState ds,
											int ruleIndex,
											ATNState stopBoundary,
											boolean[] pureEpsilonNullable,
											BitSet visitedBefore,
											Deque<ATNState> qBefore,
											BitSet visitedAfter,
											Deque<ATNState> qAfter)
	{
		if (isBoundary(v, ruleIndex, stopBoundary)) {
			return;
		}
		if (v instanceof BlockStartState && v != ds && v.getNumberOfTransitions() >= 2) {
			BlockStartState nested = (BlockStartState) v;
			if (blockCanDerivePureEpsilon(nested, pureEpsilonNullable)) {
				enqueueIfInScope(nested.endState, ruleIndex, stopBoundary, visitedBefore, qBefore);
			}
			else {
				enqueueIfInScope(nested.endState, ruleIndex, stopBoundary, visitedAfter, qAfter);
			}
		}
		else if (v instanceof StarLoopEntryState && v != ds) {
			enqueueIfInScope(findLoopEndState(v), ruleIndex, stopBoundary, visitedBefore, qBefore);
		}
		else {
			enqueueIfInScope(v, ruleIndex, stopBoundary, visitedBefore, qBefore);
		}
	}

	private static void enqueueAfterTarget(ATNState v,
										   DecisionState ds,
										   int ruleIndex,
										   ATNState stopBoundary,
										   BitSet visitedAfter,
										   Deque<ATNState> qAfter)
	{
		if (isBoundary(v, ruleIndex, stopBoundary)) {
			return;
		}
		if (v instanceof BlockStartState && v != ds && v.getNumberOfTransitions() >= 2) {
			enqueueIfInScope(((BlockStartState) v).endState, ruleIndex, stopBoundary, visitedAfter, qAfter);
		}
		else if ((v instanceof StarLoopEntryState || v instanceof PlusLoopbackState) && v != ds) {
			enqueueIfInScope(findLoopEndState(v), ruleIndex, stopBoundary, visitedAfter, qAfter);
		}
		else {
			enqueueIfInScope(v, ruleIndex, stopBoundary, visitedAfter, qAfter);
		}
	}

	private static boolean isBoundary(ATNState state, int ruleIndex, ATNState stopBoundary) {
		return state == null
			|| state == stopBoundary
			|| state instanceof RuleStopState
			|| state.ruleIndex != ruleIndex
			|| state.stateNumber < 0;
	}

	private static void enqueueIfInScope(ATNState state,
										 int ruleIndex,
										 ATNState stopBoundary,
										 BitSet visited,
										 Deque<ATNState> queue)
	{
		if (!isBoundary(state, ruleIndex, stopBoundary) && !visited.get(state.stateNumber)) {
			visited.set(state.stateNumber);
			queue.add(state);
		}
	}
}
