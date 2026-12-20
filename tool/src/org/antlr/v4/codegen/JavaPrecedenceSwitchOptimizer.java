/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Target-gated codegen pass lowering eligible left-recursive operator
 * {@link StarBlock} loops into a direct {@code switch (_syncLa(_pstate))} with
 * inline {@code _p <= k} precedence comparisons when
 * {@link Target#supportsDirectPrecedenceSwitch()} is enabled.
 *
 * <p>Soundness guarantees:</p>
 * <ul>
 *   <li>Only runs when {@link JavaLeftRecursiveSafetyAnalyzer#canUseDirectPrecedence}
 *       holds (no custom {@code superClass}, no user references to
 *       {@code precpred}/{@code _precedenceStack}/{@code _p}).</li>
 *   <li>Computes the exact transitive external {@code FOLLOW(rule)} excluding
 *       only positive-precedence direct epsilon/action self-loopbacks back to
 *       the rule's precedence {@link StarLoopEntryState}.</li>
 *   <li>Every token {@code t} in the union of recursive alternatives'
 *       {@code FIRST_1} sets (up to {@value #MAX_SWITCH_LABELS} labels) must be
 *       statically proven to belong to {@code FIRST_1(alt_i)} for exactly one
 *       alternative {@code i}, to be absent from external {@code FOLLOW(rule)},
 *       and to be guarded on every epsilon entry path of {@code alt_i} by a
 *       single unambiguous {@link PrecedencePredicateTransition} with zero
 *       intervening actions, semantic predicates, or rule calls. Otherwise the
 *       optimizer leaves the rule untouched.</li>
 *   <li>Runtime profiling, parse listeners, debug, or custom error-strategy
 *       modes bypass the switch transparently via {@code _canDirectPrecSwitch()}.</li>
 * </ul>
 */
final class JavaPrecedenceSwitchOptimizer {

	private static final int MAX_SWITCH_LABELS = 24;

	private JavaPrecedenceSwitchOptimizer() {
	}

	static void optimize(LeftRecursiveRuleFunction function,
						 Grammar g,
						 Target target,
						 LL1Analyzer ll1)
	{
		if (function.code == null || function.code.size() != 1
				|| !(function.code.get(0) instanceof CodeBlockForOuterMostAlt)) {
			return;
		}
		CodeBlockForOuterMostAlt outerAlt = (CodeBlockForOuterMostAlt) function.code.get(0);
		StarBlock star = findEligibleStar(outerAlt.ops, function.rule.index);
		if (star == null) {
			return;
		}
		StarLoopEntryState starState = (StarLoopEntryState) star.ast.atnState;
		AltBlock inner = extractEligibleInnerAlt(star.alts.get(0));
		if (inner == null) {
			return;
		}
		BlockStartState innerState = (BlockStartState) inner.ast.atnState;
		if (!reachesOnlyTargetPureEpsilon(starState.transition(0).target, innerState, g.atn)) {
			return;
		}
		int altCount = inner.alts.size();

		IntervalSet[] altFirst = new IntervalSet[altCount];
		int[] altPrec = new int[altCount];
		IntervalSet unionFirst = new IntervalSet();
		for (int a = 0; a < altCount; a++) {
			ATNState altStart = innerState.transition(a).target;
			IntervalSet first = ll1.LOOK(altStart, PredictionContext.EMPTY_LOCAL);
			if (first.isNil() || first.contains(Token.EPSILON) || first.getMinElement() <= 0) {
				return;
			}
			altFirst[a] = first;
			altPrec[a] = inspectUnambiguousPrefixPrec(altStart, g.atn);
			if (altPrec[a] <= 0) {
				return;
			}
			unionFirst.addAll(first);
		}
		if (unionFirst.size() < 2 || unionFirst.size() > MAX_SWITCH_LABELS) {
			return;
		}

		IntervalSet externalFollow = computeExternalFollow(g.atn, function.rule, starState, ll1);
		List<List<String>> directLabelsByAlt = new ArrayList<List<String>>(altCount);
		for (int a = 0; a < altCount; a++) {
			directLabelsByAlt.add(new ArrayList<String>());
		}

		List<Interval> intervals = unionFirst.getIntervals();
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				int ownerAlt = findUniqueOwnerAlt(altFirst, t);
				if (ownerAlt < 0 || externalFollow.contains(t)) {
					return;
				}
				directLabelsByAlt.get(ownerAlt).add(target.getTokenTypeAsTargetLabel(g, t));
			}
		}

		List<StarBlock.PrecCase> cases = new ArrayList<StarBlock.PrecCase>(altCount);
		for (int a = 0; a < altCount; a++) {
			cases.add(new StarBlock.PrecCase(directLabelsByAlt.get(a), altPrec[a], a + 1));
		}

		StarBlock.DirectPrecSwitch dps = new StarBlock.DirectPrecSwitch(
			star.decision, star.continueAlt, inner.stateNumber, inner.decision, cases);
		star.directPrecSwitch = dps;
		function.directPrecSwitch = dps;
		star.alts = inner.alts;
	}

	private static int findUniqueOwnerAlt(IntervalSet[] altFirst, int tokenType) {
		int owner = -1;
		for (int a = 0; a < altFirst.length; a++) {
			if (altFirst[a].contains(tokenType)) {
				if (owner >= 0) {
					return -1;
				}
				owner = a;
			}
		}
		return owner;
	}

	private static StarBlock findEligibleStar(List<SrcOp> ops, int ruleIndex) {
		if (ops == null) {
			return null;
		}
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (!(op instanceof StarBlock)) {
				continue;
			}
			StarBlock star = (StarBlock) op;
			if (star.getSingleTokenMatch() != null || star.continueAlt != 1
					|| star.label != null || (star.preamble != null && !star.preamble.isEmpty())
					|| star.alts == null || star.alts.size() != 1
					|| !(star.ast.atnState instanceof StarLoopEntryState)) {
				continue;
			}
			StarLoopEntryState starState = (StarLoopEntryState) star.ast.atnState;
			if (starState.ruleIndex != ruleIndex || starState.nonGreedy
					|| starState.getNumberOfTransitions() != 2
					|| !isDirectRuleStopLoopEnd(starState.transition(1).target)) {
				continue;
			}
			return star;
		}
		return null;
	}

	/**
	 * Matches {@code ATNDeserializer.markPrecedenceDecisions}: verifies that the
	 * star-loop exit target is a {@link LoopEndState} whose sole transition is a
	 * pure {@link EpsilonTransition} directly to a {@link RuleStopState}.
	 */
	static boolean isDirectRuleStopLoopEnd(ATNState exitTarget) {
		return exitTarget instanceof LoopEndState
			&& exitTarget.epsilonOnlyTransitions
			&& exitTarget.getNumberOfTransitions() == 1
			&& exitTarget.transition(0).getClass() == EpsilonTransition.class
			&& exitTarget.transition(0).target instanceof RuleStopState;
	}

	private static AltBlock extractEligibleInnerAlt(CodeBlockForAlt wrapper) {
		if ((wrapper.locals != null && !wrapper.locals.isEmpty())
				|| (wrapper.preamble != null && !wrapper.preamble.isEmpty())
				|| wrapper.ops == null || wrapper.ops.size() != 1
				|| !(wrapper.ops.get(0) instanceof AltBlock)) {
			return null;
		}
		AltBlock inner = (AltBlock) wrapper.ops.get(0);
		if (inner.getClass() != AltBlock.class || inner.deferredRule != null
				|| inner.deferredLeftRecRule != null || inner.label != null
				|| (inner.preamble != null && !inner.preamble.isEmpty())
				|| inner.alts == null || inner.alts.size() < 2
				|| !(inner.ast.atnState instanceof BlockStartState)) {
			return null;
		}
		BlockStartState innerState = (BlockStartState) inner.ast.atnState;
		return (innerState.getNumberOfTransitions() == inner.alts.size() && inner.decision >= 0) ? inner : null;
	}

	/**
	 * Verifies that every epsilon path from {@code altStart} to the first
	 * token-consuming transition traverses the exact same positive
	 * {@link PrecedencePredicateTransition} with zero actions, non-precedence
	 * predicates, rule calls, or rule stops before the first token.
	 *
	 * @return the unambiguous positive precedence level, or {@code -1} if ineligible
	 */
	static int inspectUnambiguousPrefixPrec(ATNState altStart, ATN atn) {
		int numStates = atn.states.size();
		IntegerStack stackState = new IntegerStack(16);
		IntegerStack stackPrec = new IntegerStack(16);
		BitSet seenNoPrec = new BitSet(numStates);
		BitSet seenWithPrec = new BitSet(numStates);
		stackState.push(altStart.stateNumber);
		stackPrec.push(0);
		seenNoPrec.set(altStart.stateNumber);

		int requiredPrec = -1;
		boolean sawTokenEdge = false;
		while (!stackState.isEmpty()) {
			ATNState s = atn.states.get(stackState.pop());
			int pathPrec = stackPrec.pop();
			if (s instanceof RuleStopState || s.getNumberOfTransitions() == 0) {
				return -1;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (!tr.isEpsilon()) {
					if (pathPrec <= 0) {
						return -1;
					}
					sawTokenEdge = true;
					continue;
				}
				int nextPrec = pathPrec;
				if (tr instanceof PrecedencePredicateTransition) {
					int p = ((PrecedencePredicateTransition) tr).precedence;
					if (p <= 0 || (pathPrec > 0 && pathPrec != p) || (requiredPrec != -1 && requiredPrec != p)) {
						return -1;
					}
					requiredPrec = p;
					nextPrec = p;
				}
				else if (tr.getClass() != EpsilonTransition.class) {
					return -1;
				}
				ATNState tgt = tr.target;
				BitSet visited = nextPrec > 0 ? seenWithPrec : seenNoPrec;
				if (!visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					stackState.push(tgt.stateNumber);
					stackPrec.push(nextPrec);
				}
			}
		}
		return sawTokenEdge ? requiredPrec : -1;
	}

	/**
	 * Computes the exact conservative external {@code FOLLOW(rule)} across all
	 * transitive callers in {@code atn}, excluding only positive-precedence
	 * direct self-loopback tail returns into {@code starState}.
	 */
	static IntervalSet computeExternalFollow(ATN atn,
											 Rule rule,
											 StarLoopEntryState starState,
											 LL1Analyzer ll1)
	{
		IntervalSet follow = new IntervalSet();
		int nRules = atn.ruleToStartState.length;
		List<List<RuleTransition>> callersByRule = new ArrayList<List<RuleTransition>>(nRules);
		for (int r = 0; r < nRules; r++) {
			callersByRule.add(null);
		}
		for (int si = 0, sn = atn.states.size(); si < sn; si++) {
			ATNState st = atn.states.get(si);
			if (st == null) {
				continue;
			}
			for (int ti = 0, tn = st.getNumberOfTransitions(); ti < tn; ti++) {
				Transition tr = st.transition(ti);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int targetRule = rt.target.ruleIndex;
					if (targetRule >= 0 && targetRule < nRules && atn.ruleToStartState[targetRule] == rt.target) {
						List<RuleTransition> list = callersByRule.get(targetRule);
						if (list == null) {
							list = new ArrayList<RuleTransition>(4);
							callersByRule.set(targetRule, list);
						}
						list.add(rt);
					}
				}
			}
		}

		boolean[] visitedRule = new boolean[nRules];
		int[] queue = new int[nRules];
		int head = 0;
		int tail = 0;
		visitedRule[rule.index] = true;
		queue[tail++] = rule.index;

		while (head < tail) {
			int curRule = queue[head++];
			List<RuleTransition> callers = callersByRule.get(curRule);
			if (callers == null) {
				continue;
			}
			for (int ci = 0, cn = callers.size(); ci < cn; ci++) {
				RuleTransition rt = callers.get(ci);
				ATNState followState = rt.followState;
				if (curRule == rule.index && rt.precedence > 0
						&& isDirectSelfLoopback(followState, starState, atn)) {
					continue;
				}
				IntervalSet f = ll1.LOOK(followState, PredictionContext.EMPTY_LOCAL);
				follow.addAll(f);
				if (f.contains(Token.EPSILON) && !visitedRule[followState.ruleIndex]) {
					visitedRule[followState.ruleIndex] = true;
					queue[tail++] = followState.ruleIndex;
				}
			}
		}
		follow.remove(Token.EPSILON);
		return follow;
	}

	static boolean isDirectSelfLoopback(ATNState start, StarLoopEntryState loopEntry, ATN atn) {
		BitSet visited = new BitSet(atn.states.size());
		IntegerStack stack = new IntegerStack(16);
		visited.set(start.stateNumber);
		stack.push(start.stateNumber);
		boolean sawLoopEntry = false;

		while (!stack.isEmpty()) {
			ATNState s = atn.states.get(stack.pop());
			if (s == loopEntry) {
				sawLoopEntry = true;
				continue;
			}
			if (s instanceof RuleStopState || s.getNumberOfTransitions() == 0) {
				return false;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition t = s.transition(i);
				if (t.getClass() != EpsilonTransition.class && !(t instanceof ActionTransition)) {
					return false;
				}
				ATNState tgt = t.target;
				if (!visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					stack.push(tgt.stateNumber);
				}
			}
		}
		return sawLoopEntry;
	}

	static boolean reachesOnlyTargetPureEpsilon(ATNState start, ATNState target, ATN atn) {
		BitSet visited = new BitSet(atn.states.size());
		IntegerStack stack = new IntegerStack(8);
		visited.set(start.stateNumber);
		stack.push(start.stateNumber);
		boolean sawTarget = false;
		while (!stack.isEmpty()) {
			ATNState s = atn.states.get(stack.pop());
			if (s == target) {
				sawTarget = true;
				continue;
			}
			if (s instanceof RuleStopState || s.getNumberOfTransitions() == 0) {
				return false;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (tr.getClass() != EpsilonTransition.class) {
					return false;
				}
				ATNState tgt = tr.target;
				if (!visited.get(tgt.stateNumber)) {
					visited.set(tgt.stateNumber);
					stack.push(tgt.stateNumber);
				}
			}
		}
		return sawTarget;
	}
}
