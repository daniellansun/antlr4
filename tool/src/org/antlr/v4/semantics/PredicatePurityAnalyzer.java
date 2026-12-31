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

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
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
	 * Method-local, thread-confined primitive traversal scratch allocated once
	 * per {@link #check(Grammar)} invocation. Three independent queues and
	 * generation-stamped visited arrays keep {@code before}, {@code after}, and
	 * re-entrant nested-block nullability walks completely disjoint.
	 */
	private static final class TraversalScratch {
		/**
		 * States of this traversal scratch.
		 */
		final List<ATNState> states;
		/**
		 * State count of this traversal scratch.
		 */
		final int stateCount;
		/**
		 * Q before of this traversal scratch.
		 */
		final int[] qBefore;
		/**
		 * Q after of this traversal scratch.
		 */
		final int[] qAfter;
		/**
		 * Q nested of this traversal scratch.
		 */
		final int[] qNested;
		/**
		 * Visited before of this traversal scratch.
		 */
		final int[] visitedBefore;
		/**
		 * Visited after of this traversal scratch.
		 */
		final int[] visitedAfter;
		/**
		 * Visited nested of this traversal scratch.
		 */
		final int[] visitedNested;
		/**
		 * Stamp before of this traversal scratch.
		 */
		int stampBefore;
		/**
		 * Stamp after of this traversal scratch.
		 */
		int stampAfter;
		/**
		 * Stamp nested of this traversal scratch.
		 */
		int stampNested;
		/**
		 * Before head of this traversal scratch.
		 */
		int beforeHead;
		/**
		 * Before tail of this traversal scratch.
		 */
		int beforeTail;
		/**
		 * After head of this traversal scratch.
		 */
		int afterHead;
		/**
		 * After tail of this traversal scratch.
		 */
		int afterTail;
		/**
		 * Depth zero preds of this traversal scratch.
		 */
		final Set<PredicateTransition> depthZeroPreds = new HashSet<PredicateTransition>();
		/**
		 * Reported preds of this traversal scratch.
		 */
		final Set<PredicateTransition> reportedPreds = new HashSet<PredicateTransition>();

		/**
		 * Creates a traversal scratch from {@code atn}.
		 *
		 * @param atn the ATN
		 */
		TraversalScratch(ATN atn) {
			this.states = atn.states;
			this.stateCount = states.size();
			int n = Math.max(16, stateCount);
			this.qBefore = new int[n];
			this.qAfter = new int[n];
			this.qNested = new int[n];
			this.visitedBefore = new int[n];
			this.visitedAfter = new int[n];
			this.visitedNested = new int[n];
		}

		/**
		 * Begin decision.
		 */
		void beginDecision() {
			stampBefore = nextStamp(visitedBefore, stampBefore);
			stampAfter = nextStamp(visitedAfter, stampAfter);
			beforeHead = 0;
			beforeTail = 0;
			afterHead = 0;
			afterTail = 0;
			depthZeroPreds.clear();
			reportedPreds.clear();
		}

		/**
		 * Nested head of this traversal scratch.
		 */
		int nestedHead;
		/**
		 * Nested tail of this traversal scratch.
		 */
		int nestedTail;

		/**
		 * Begin nested.
		 *
		 * @param startNum the start num
		 */
		void beginNested(int startNum) {
			stampNested = nextStamp(visitedNested, stampNested);
			nestedHead = 0;
			nestedTail = 0;
			visitedNested[startNum] = stampNested;
			qNested[nestedTail++] = startNum;
		}

		/**
		 * Enqueue nested.
		 *
		 * @param stateNum the state num
		 */
		void enqueueNested(int stateNum) {
			if (stateNum >= 0 && stateNum < stateCount && visitedNested[stateNum] != stampNested) {
				visitedNested[stateNum] = stampNested;
				qNested[nestedTail++] = stateNum;
			}
		}

		private static int nextStamp(int[] visited, int current) {
			int next = current + 1;
			if (next == 0) {
				Arrays.fill(visited, 0);
				return 1;
			}
			return next;
		}

		/**
		 * Enqueue before.
		 *
		 * @param stateNum the state num
		 */
		void enqueueBefore(int stateNum) {
			if (visitedBefore[stateNum] != stampBefore) {
				visitedBefore[stateNum] = stampBefore;
				qBefore[beforeTail++] = stateNum;
			}
		}

		/**
		 * Enqueue after.
		 *
		 * @param stateNum the state num
		 */
		void enqueueAfter(int stateNum) {
			if (visitedAfter[stateNum] != stampAfter) {
				visitedAfter[stateNum] = stampAfter;
				qAfter[afterTail++] = stateNum;
			}
		}
	}

	/**
	 * Scans every multi-alternative decision in parser grammar {@code g} and
	 * reports {@link ErrorType#PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION}
	 * for each semantic predicate reachable only after a token, non-nullable
	 * rule reference, or action within the decision's own rule.
	 *
	 * @param g the compiled parser grammar to analyze
	 * @return number of prediction-ignored predicates detected
	 */
	public static int check(Grammar g) {
		if (g == null || g.atn == null || g.isLexer() || g.sempreds == null || g.sempreds.isEmpty()) {
			return 0;
		}
		int numRules = g.atn.ruleToStartState != null ? g.atn.ruleToStartState.length : 0;
		boolean[] ruleHasPred = new boolean[numRules];
		boolean anyPred = false;
		for (int i = 0, n = g.atn.states.size(); i < n; i++) {
			ATNState s = g.atn.states.get(i);
			if (s == null || s.ruleIndex < 0 || s.ruleIndex >= numRules || ruleHasPred[s.ruleIndex]) {
				continue;
			}
			for (int j = 0, m = s.getNumberOfTransitions(); j < m; j++) {
				if (s.transition(j) instanceof PredicateTransition) {
					ruleHasPred[s.ruleIndex] = true;
					anyPred = true;
					break;
				}
			}
		}
		if (!anyPred) {
			return 0;
		}
		Map<Integer, PredAST> indexToPred = g.getIndexToPredicateMap();
		TraversalScratch scratch = new TraversalScratch(g.atn);
		boolean[] pureEpsilonNullable = computePureEpsilonNullableRules(g.atn, scratch);
		int count = 0;
		for (DecisionState ds : g.atn.decisionToState) {
			if (ds == null || ds.getNumberOfTransitions() < 2
					|| ds.ruleIndex < 0 || ds.ruleIndex >= numRules || !ruleHasPred[ds.ruleIndex]) {
				continue;
			}
			ATNState stopBoundary = findStopBoundary(g.atn, ds);
			Rule r = g.getRule(ds.ruleIndex);
			String ruleName = r != null ? r.name : ("rule_" + ds.ruleIndex);
			count += scanDecision(g, ds, stopBoundary, ruleName, indexToPred, pureEpsilonNullable, scratch);
		}
		return count;
	}

	/**
	 * Computes, in {@code O(V + E)}, which parser rules directly or transitively
	 * reach a semantic predicate strictly after consuming a token, non-nullable
	 * rule call, or embedded action ({@code PL108}, {@code NG6} Part B).
	 */
	static boolean[] computeRuleReachesPostPred(Grammar g) {
		int numRules = (g != null && g.atn != null && g.atn.ruleToStartState != null)
			? g.atn.ruleToStartState.length : 0;
		boolean[] reaches = new boolean[numRules];
		if (numRules == 0 || g.isLexer() || g.sempreds == null || g.sempreds.isEmpty()) {
			return reaches;
		}
		ATN atn = g.atn;
		TraversalScratch scratch = new TraversalScratch(atn);
		boolean[] pureEpsilonNullable = computePureEpsilonNullableRules(atn, scratch);

		for (int r = 0; r < numRules; r++) {
			RuleStartState start = atn.ruleToStartState[r];
			if (start != null && ruleContainsDirectPostPred(r, start, numRules, pureEpsilonNullable, scratch)) {
				reaches[r] = true;
			}
		}
		propagateReachesTransitively(atn, numRules, reaches);
		return reaches;
	}

	private static boolean ruleContainsDirectPostPred(int ruleIndex,
													  RuleStartState start,
													  int numRules,
													  boolean[] pureEpsilonNullable,
													  TraversalScratch scratch)
	{
		scratch.beginDecision();
		scratch.enqueueBefore(start.stateNumber);
		while (scratch.beforeHead < scratch.beforeTail) {
			ATNState s = scratch.states.get(scratch.qBefore[scratch.beforeHead++]);
			if (s instanceof RuleStopState) {
				continue;
			}
			enqueueBeforeTransitions(s, numRules, pureEpsilonNullable, scratch);
		}
		while (scratch.afterHead < scratch.afterTail) {
			ATNState s = scratch.states.get(scratch.qAfter[scratch.afterHead++]);
			if (s instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (tr instanceof PredicateTransition && !scratch.depthZeroPreds.contains(tr)) {
					return true;
				}
				ATNState next = tr instanceof RuleTransition ? ((RuleTransition) tr).followState : tr.target;
				if (next != null && next.ruleIndex == ruleIndex) {
					scratch.enqueueAfter(next.stateNumber);
				}
			}
		}
		return false;
	}

	private static void enqueueBeforeTransitions(ATNState s,
												 int numRules,
												 boolean[] pureEpsilonNullable,
												 TraversalScratch scratch)
	{
		for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
			Transition tr = s.transition(i);
			if (tr instanceof PredicateTransition) {
				scratch.depthZeroPreds.add((PredicateTransition) tr);
				scratch.enqueueBefore(tr.target.stateNumber);
			}
			else if (tr instanceof ActionTransition) {
				scratch.enqueueAfter(tr.target.stateNumber);
			}
			else if (tr instanceof RuleTransition) {
				RuleTransition rt = (RuleTransition) tr;
				int callee = rt.target.ruleIndex;
				if (callee >= 0 && callee < numRules && pureEpsilonNullable[callee]) {
					scratch.enqueueBefore(rt.followState.stateNumber);
				}
				else {
					scratch.enqueueAfter(rt.followState.stateNumber);
				}
			}
			else if (tr.isEpsilon()) {
				scratch.enqueueBefore(tr.target.stateNumber);
			}
			else {
				scratch.enqueueAfter(tr.target.stateNumber);
			}
		}
	}

	private static void propagateReachesTransitively(ATN atn, int numRules, boolean[] reaches) {
		boolean changed = true;
		while (changed) {
			changed = false;
			for (int i = 0, n = atn.states.size(); i < n; i++) {
				ATNState s = atn.states.get(i);
				if (s == null || s.ruleIndex < 0 || s.ruleIndex >= numRules || reaches[s.ruleIndex]) {
					continue;
				}
				for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
					Transition tr = s.transition(ti);
					if (tr instanceof RuleTransition) {
						int callee = tr.target.ruleIndex;
						if (callee >= 0 && callee < numRules && reaches[callee]) {
							reaches[s.ruleIndex] = true;
							changed = true;
							break;
						}
					}
				}
			}
		}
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
	 *
	 * @param atn the ATN
	 * @param scratch the scratch
	 * @return the resulting {@code boolean[]}
	 */
	private static boolean[] computePureEpsilonNullableRules(ATN atn, TraversalScratch scratch) {
		int numRules = atn.ruleToStartState != null ? atn.ruleToStartState.length : 0;
		boolean[] nullable = new boolean[numRules];
		boolean changed = true;
		while (changed) {
			changed = false;
			for (int r = 0; r < numRules; r++) {
				if (nullable[r]) {
					continue;
				}
				RuleStartState start = atn.ruleToStartState[r];
				RuleStopState stop = atn.ruleToStopState[r];
				if (start != null && stop != null && canReachPureEpsilon(start, stop, r, nullable, scratch)) {
					nullable[r] = true;
					changed = true;
				}
			}
		}
		return nullable;
	}

	/**
	 * Returns {@code true} iff {@code bss.endState} is reachable from
	 * {@code bss} intra-rule without consuming a token or crossing an
	 * {@link ActionTransition}.
	 *
	 * @param bss block decision whose exit alternative is recovered
	 * @param pureEpsilonNullable the pure epsilon nullable
	 * @param scratch the scratch
	 * @return {@code true} iff {@code bss.endState} is reachable from {@code bss} intra-rule without consuming a token or crossing an {@link ActionTransition}
	 */
	private static boolean blockCanDerivePureEpsilon(BlockStartState bss,
													 boolean[] pureEpsilonNullable,
													 TraversalScratch scratch) {
		ATNState end = bss.endState;
		if (end == null) {
			return false;
		}
		return canReachPureEpsilon(bss, end, bss.ruleIndex, pureEpsilonNullable, scratch);
	}

	private static boolean canReachPureEpsilon(ATNState start,
											   ATNState targetEnd,
											   int ruleIndex,
											   boolean[] pureEpsilonNullable,
											   TraversalScratch scratch) {
		if (start == targetEnd) {
			return true;
		}
		int startNum = start.stateNumber;
		if (startNum < 0 || startNum >= scratch.stateCount) {
			return false;
		}
		scratch.beginNested(startNum);
		while (scratch.nestedHead < scratch.nestedTail) {
			ATNState u = scratch.states.get(scratch.qNested[scratch.nestedHead++]);
			if (expandNestedPureEpsilon(u, targetEnd, ruleIndex, pureEpsilonNullable, scratch)) {
				return true;
			}
		}
		return false;
	}

	private static boolean expandNestedPureEpsilon(ATNState u,
												   ATNState targetEnd,
												   int ruleIndex,
												   boolean[] pureEpsilonNullable,
												   TraversalScratch scratch) {
		for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
			ATNState next = pureEpsilonStep(u.transition(i), pureEpsilonNullable);
			if (next == null || next.ruleIndex != ruleIndex) {
				continue;
			}
			if (next == targetEnd) {
				return true;
			}
			scratch.enqueueNested(next.stateNumber);
		}
		return false;
	}

	private static ATNState pureEpsilonStep(Transition t, boolean[] pureEpsilonNullable) {
		if (t instanceof ActionTransition || !t.isEpsilon()) {
			return null;
		}
		if (t instanceof RuleTransition) {
			RuleTransition rt = (RuleTransition) t;
			if (rt.ruleIndex < 0 || rt.ruleIndex >= pureEpsilonNullable.length || !pureEpsilonNullable[rt.ruleIndex]) {
				return null;
			}
			return rt.followState;
		}
		return t.target;
	}

	private static int scanDecision(Grammar g,
									DecisionState ds,
									ATNState stopBoundary,
									String ruleName,
									Map<Integer, PredAST> indexToPred,
									boolean[] pureEpsilonNullable,
									TraversalScratch scratch)
	{
		final int ruleIndex = ds.ruleIndex;
		scratch.beginDecision();

		for (int i = 0, n = ds.getNumberOfTransitions(); i < n; i++) {
			enqueueBeforeTarget(ds.transition(i).target, ds, ruleIndex, stopBoundary, pureEpsilonNullable, scratch);
		}

		// Phase 1: walk strictly intra-rule pure epsilon paths before any
		// token, action, or non-nullable rule call (depth-0 collectible zone).
		while (scratch.beforeHead < scratch.beforeTail) {
			ATNState u = scratch.states.get(scratch.qBefore[scratch.beforeHead++]);
			expandBeforeState(u, ds, ruleIndex, stopBoundary, pureEpsilonNullable, scratch);
		}

		// Phase 2: walk strictly intra-rule paths after a token, action, or
		// non-nullable rule/block, reporting predicates not collected at depth 0.
		int reported = 0;
		while (scratch.afterHead < scratch.afterTail) {
			ATNState u = scratch.states.get(scratch.qAfter[scratch.afterHead++]);
			reported += expandAfterState(u, g, ds, ruleIndex, stopBoundary, ruleName, indexToPred, scratch);
		}
		return reported;
	}

	private static void expandBeforeState(ATNState u,
										  DecisionState ds,
										  int ruleIndex,
										  ATNState stopBoundary,
										  boolean[] pureEpsilonNullable,
										  TraversalScratch scratch) {
		for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
			Transition t = u.transition(i);
			if (t instanceof RuleTransition) {
				// Stay strictly intra-rule: follow followState, never enter callee target.
				RuleTransition rt = (RuleTransition) t;
				ATNState follow = rt.followState;
				if (rt.ruleIndex >= 0 && rt.ruleIndex < pureEpsilonNullable.length
						&& pureEpsilonNullable[rt.ruleIndex]) {
					enqueueBeforeTarget(follow, ds, ruleIndex, stopBoundary, pureEpsilonNullable, scratch);
				}
				else {
					enqueueAfterTarget(follow, ds, ruleIndex, stopBoundary, scratch);
				}
				continue;
			}
			ATNState v = t.target;
			if (t instanceof ActionTransition || !t.isEpsilon()) {
				enqueueAfterTarget(v, ds, ruleIndex, stopBoundary, scratch);
				continue;
			}
			if (t instanceof PredicateTransition) {
				scratch.depthZeroPreds.add((PredicateTransition) t);
			}
			enqueueBeforeTarget(v, ds, ruleIndex, stopBoundary, pureEpsilonNullable, scratch);
		}
	}

	private static int expandAfterState(ATNState u,
										Grammar g,
										DecisionState ds,
										int ruleIndex,
										ATNState stopBoundary,
										String ruleName,
										Map<Integer, PredAST> indexToPred,
										TraversalScratch scratch) {
		int reported = 0;
		for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
			Transition t = u.transition(i);
			if (t instanceof RuleTransition) {
				// Follow caller continuation intra-rule; never descend into callee.
				enqueueAfterTarget(((RuleTransition) t).followState, ds, ruleIndex, stopBoundary, scratch);
				continue;
			}
			if (t instanceof PredicateTransition) {
				PredicateTransition pt = (PredicateTransition) t;
				if (!scratch.depthZeroPreds.contains(pt) && scratch.reportedPreds.add(pt)) {
					reported++;
					reportIgnoredPredicate(g, ds, ruleName, indexToPred, pt);
				}
			}
			enqueueAfterTarget(t.target, ds, ruleIndex, stopBoundary, scratch);
		}
		return reported;
	}

	private static void reportIgnoredPredicate(Grammar g,
											   DecisionState ds,
											   String ruleName,
											   Map<Integer, PredAST> indexToPred,
											   PredicateTransition pt) {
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

	private static void enqueueBeforeTarget(ATNState v,
											DecisionState ds,
											int ruleIndex,
											ATNState stopBoundary,
											boolean[] pureEpsilonNullable,
											TraversalScratch scratch)
	{
		if (isBoundary(v, ruleIndex, stopBoundary, scratch.stateCount)) {
			return;
		}
		if (v instanceof BlockStartState && v != ds && v.getNumberOfTransitions() >= 2) {
			BlockStartState nested = (BlockStartState) v;
			if (blockCanDerivePureEpsilon(nested, pureEpsilonNullable, scratch)) {
				enqueueBeforeIfInScope(nested.endState, ruleIndex, stopBoundary, scratch);
			}
			else {
				enqueueAfterIfInScope(nested.endState, ruleIndex, stopBoundary, scratch);
			}
		}
		else if (v instanceof StarLoopEntryState && v != ds) {
			enqueueBeforeIfInScope(findLoopEndState(v), ruleIndex, stopBoundary, scratch);
		}
		else {
			enqueueBeforeIfInScope(v, ruleIndex, stopBoundary, scratch);
		}
	}

	private static void enqueueAfterTarget(ATNState v,
										   DecisionState ds,
										   int ruleIndex,
										   ATNState stopBoundary,
										   TraversalScratch scratch)
	{
		if (isBoundary(v, ruleIndex, stopBoundary, scratch.stateCount)) {
			return;
		}
		if (v instanceof BlockStartState && v != ds && v.getNumberOfTransitions() >= 2) {
			enqueueAfterIfInScope(((BlockStartState) v).endState, ruleIndex, stopBoundary, scratch);
		}
		else if ((v instanceof StarLoopEntryState || v instanceof PlusLoopbackState) && v != ds) {
			enqueueAfterIfInScope(findLoopEndState(v), ruleIndex, stopBoundary, scratch);
		}
		else {
			enqueueAfterIfInScope(v, ruleIndex, stopBoundary, scratch);
		}
	}

	private static boolean isBoundary(ATNState state, int ruleIndex, ATNState stopBoundary, int stateCount) {
		return state == null
			|| state == stopBoundary
			|| state instanceof RuleStopState
			|| state.ruleIndex != ruleIndex
			|| state.stateNumber < 0
			|| state.stateNumber >= stateCount;
	}

	private static void enqueueBeforeIfInScope(ATNState state,
											   int ruleIndex,
											   ATNState stopBoundary,
											   TraversalScratch scratch) {
		if (!isBoundary(state, ruleIndex, stopBoundary, scratch.stateCount)) {
			scratch.enqueueBefore(state.stateNumber);
		}
	}

	private static void enqueueAfterIfInScope(ATNState state,
											  int ruleIndex,
											  ATNState stopBoundary,
											  TraversalScratch scratch) {
		if (!isBoundary(state, ruleIndex, stopBoundary, scratch.stateCount)) {
			scratch.enqueueAfter(state.stateNumber);
		}
	}
}
