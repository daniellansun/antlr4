/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;

/**
 * CoStar++ static diagnostic analyzer identifying semantic predicates that
 * appear after an embedded action or token transition inside a multi-alternative
 * decision without an enclosing sub-decision block.
 *
 * <p>In ALL(*), predicates separated from a decision start by an action or
 * non-epsilon transition are not collected into that decision's lookahead
 * {@link org.antlr.v4.runtime.atn.SemanticContext} (they run only as validating
 * checks after the alternative is chosen). Calling {@link #check(Grammar)}
 * reports {@link ErrorType#PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION}
 * warnings so grammar authors can inspect potential CoStar++ completeness
 * boundaries without breaking existing grammars.</p>
 */
public final class PredicatePurityAnalyzer {
	private PredicatePurityAnalyzer() {
	}

	/**
	 * Scans every multi-alternative decision in parser grammar {@code g} and
	 * reports {@link ErrorType#PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION}
	 * for each semantic predicate reachable only after an action or terminal
	 * transition within the same decision block.
	 *
	 * @return number of post-action / post-token predicates detected
	 */
	public static int check(Grammar g) {
		if (g == null || g.atn == null || g.isLexer()) {
			return 0;
		}
		int count = 0;
		for (DecisionState ds : g.atn.decisionToState) {
			if (ds == null || ds.getNumberOfTransitions() < 2) {
				continue;
			}
			ATNState stopBoundary = (ds instanceof BlockStartState)
				? ((BlockStartState) ds).endState
				: g.atn.ruleToStopState[ds.ruleIndex];
			Rule r = g.getRule(ds.ruleIndex);
			String ruleName = r != null ? r.name : ("rule_" + ds.ruleIndex);
			count += scanDecision(g, ds, stopBoundary, ruleName);
		}
		return count;
	}

	private static int scanDecision(Grammar g, DecisionState ds, ATNState stopBoundary, String ruleName) {
		int reported = 0;
		BitSet visitedBefore = new BitSet();
		BitSet visitedAfter = new BitSet();
		Deque<ATNState> qBefore = new ArrayDeque<>();
		Deque<ATNState> qAfter = new ArrayDeque<>();

		for (int i = 0, n = ds.getNumberOfTransitions(); i < n; i++) {
			ATNState target = ds.transition(i).target;
			if (target != null && target != stopBoundary && target.stateNumber >= 0 && !visitedBefore.get(target.stateNumber)) {
				visitedBefore.set(target.stateNumber);
				qBefore.add(target);
			}
		}

		// Phase 1: traverse pure epsilon paths before any action or token.
		while (!qBefore.isEmpty()) {
			ATNState u = qBefore.poll();
			if (u == stopBoundary || u instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
				Transition t = u.transition(i);
				ATNState v = t.target;
				if (v == null || v == stopBoundary || v.stateNumber < 0) {
					continue;
				}
				if (t instanceof ActionTransition || !t.isEpsilon()) {
					if (!visitedAfter.get(v.stateNumber)) {
						visitedAfter.set(v.stateNumber);
						qAfter.add(v);
					}
				}
				else if (!(v instanceof DecisionState) && !visitedBefore.get(v.stateNumber)) {
					visitedBefore.set(v.stateNumber);
					qBefore.add(v);
				}
			}
		}

		// Phase 2: walk within the same decision alternative after an action/token
		// (stopping at nested DecisionStates, RuleStopStates, or block end).
		while (!qAfter.isEmpty()) {
			ATNState u = qAfter.poll();
			if (u == stopBoundary || u instanceof RuleStopState || u instanceof DecisionState) {
				continue;
			}
			for (int i = 0, n = u.getNumberOfTransitions(); i < n; i++) {
				Transition t = u.transition(i);
				ATNState v = t.target;
				if (t instanceof PredicateTransition) {
					reported++;
					if (g.tool != null && g.tool.errMgr != null) {
						g.tool.errMgr.grammarError(
							ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION,
							g.fileName,
							null,
							ruleName,
							ds.decision);
					}
				}
				if (v != null && v != stopBoundary && v.stateNumber >= 0
					&& !(v instanceof DecisionState) && !visitedAfter.get(v.stateNumber)) {
					visitedAfter.set(v.stateNumber);
					qAfter.add(v);
				}
			}
		}
		return reported;
	}
}
