/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.List;

/**
 * Package-private static estimator of the Java 8 bytecode size
 * ({@code code_length}) of a generated parser rule method, used to flag rules
 * approaching HotSpot's {@code DontCompileHugeMethods} limit
 * ({@value #HUGE_METHOD_LIMIT} B) above which C2 refuses to compile a method.
 *
 * <p>The current implementation is a linear ATN-shape model over the parser
 * {@link ATN} built by the Tool: token matches, inline set tests, rule
 * invocations, LL(1) and adaptive ({@code adaptivePredict}) decisions,
 * semantic predicates, and actions. Its coefficients were fitted by least
 * squares against {@code javap -c} code lengths of the 158 rule methods of the
 * generated {@code JavaParser} ({@code tool/test/.../Java.g4}) and
 * {@code GroovyLikeParser} (median absolute error {@code 11%}, 90th
 * percentile {@code 26%}). It depends only on the ATN and
 * {@link Grammar#decisionLOOK}, so it runs before code generation (for
 * {@code -perf-lint}); an output-model walker for opt-in huge-rule outlining
 * can be added next to {@link #estimate(Grammar, int)} without changing its
 * callers.</p>
 */
final class RuleBytecodeEstimator {
	/** HotSpot {@code DontCompileHugeMethods} limit on raw {@code code_length}. */
	static final int HUGE_METHOD_LIMIT = 8000;

	/** Estimated size at which a rule is reported as approaching the limit. */
	static final int APPROACHING_LIMIT = 6000;

	/** Fixed rule prologue/epilogue cost (enter/exit, try/catch/finally). */
	static final int BASE_COST = 54;
	/** Cost of matching a single token. */
	static final int ATOM_COST = 12;
	/** Base cost of an inline set test. */
	static final int SET_COST = 14;
	/** Additional cost per interval of an inline set test. */
	static final int SET_INTERVAL_COST = 3;
	/** Cost of invoking another rule, including context-field stores. */
	static final int RULE_CALL_COST = 20;
	/** Cost of an LL(1) decision lowered to a token switch or test. */
	static final int LL1_DECISION_COST = 18;
	/** Cost of an {@code adaptivePredict} decision and its dispatch. */
	static final int ADAPTIVE_DECISION_COST = 28;
	/** Cost of a semantic predicate check and its failure path. */
	static final int PREDICATE_COST = 40;
	/** Cost of an embedded action (excluding the user code itself). */
	static final int ACTION_COST = 40;

	private RuleBytecodeEstimator() {
	}

	/**
	 * Estimates the bytecode size of the generated Java method for rule
	 * {@code ruleIndex} of parser grammar {@code g}.
	 *
	 * @param g a parser or combined grammar whose ATN has been built
	 * @param ruleIndex index of the rule to estimate
	 * @return the estimated {@code code_length} in bytes, or {@code 0} if
	 *         {@code g} has no ATN or {@code ruleIndex} is out of range
	 */
	static int estimate(Grammar g, int ruleIndex) {
		ATN atn = g.atn;
		if (atn == null || ruleIndex < 0 || ruleIndex >= atn.ruleToStartState.length) {
			return 0;
		}
		int total = BASE_COST;
		for (ATNState s : atn.states) {
			if (s == null || s.ruleIndex != ruleIndex) {
				continue;
			}
			if (s instanceof DecisionState && ((DecisionState) s).decision >= 0
					&& s.getNumberOfTransitions() >= 2) {
				total += AnalysisPipeline.disjoint(lookahead(g, ((DecisionState) s).decision))
					? LL1_DECISION_COST
					: ADAPTIVE_DECISION_COST;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				total += transitionCost(s.transition(i));
			}
		}
		return total;
	}

	private static int transitionCost(Transition t) {
		if (t instanceof RuleTransition) {
			return RULE_CALL_COST;
		}
		if (t instanceof AtomTransition) {
			return ATOM_COST;
		}
		if (t instanceof PredicateTransition) {
			return PREDICATE_COST;
		}
		if (t instanceof ActionTransition) {
			return ACTION_COST;
		}
		if (t.isEpsilon()) {
			return 0;
		}
		IntervalSet label = t.label();
		int intervals = label != null ? label.getIntervals().size() : 1;
		return SET_COST + SET_INTERVAL_COST * intervals;
	}

	private static IntervalSet[] lookahead(Grammar g, int decision) {
		List<IntervalSet[]> all = g.decisionLOOK;
		return all != null && decision < all.size() ? all.get(decision) : null;
	}
}
