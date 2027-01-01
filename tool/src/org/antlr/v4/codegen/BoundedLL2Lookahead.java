/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AbstractPredicateTransition;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Bounded 1-step and 2-step ATN lookahead engine for
 * {@link BoundedLL2Optimizer}.
 *
 * <p>Enforces strong-{@code SLL(2)} soundness by rejecting depth-0 predicates,
 * context-independent predicates at any depth, and depth-0/depth-1 actions
 * both before and after consuming step-1 token {@code t_1} (while seeing
 * through dropped callee predicates as in
 * {@code AnalysisPipeline:134-156}), and explicitly unioning
 * {@link Token#EOF} whenever any {@link RuleStopState} is reached under
 * {@link PredictionContext#EMPTY_LOCAL}.</p>
 */
final class BoundedLL2Lookahead {
	private static final int MAX_WALK_DEPTH = 16;
	private static final int MAX_WALK_VISITED = 1024;

	private BoundedLL2Lookahead() {
	}

	/**
	 * Builds the bitset of {@link LeftRecursiveRule} indices in {@code g} whose
	 * only rule-level actions are synthetic empty {@code {}} anchors inserted
	 * by {@code LeftRecursiveRuleTransformer}. Returns {@code null} when no
	 * such rules exist.
	 *
	 * @param g owning parser grammar
	 * @return bitset of eligible rule indices, or {@code null}
	 */
	static BitSet buildSyntheticEmptyActionRules(Grammar g) {
		if (g == null || g.rules == null || g.rules.isEmpty()) {
			return null;
		}
		BitSet eligible = null;
		for (Rule r : g.rules.values()) {
			if (r instanceof LeftRecursiveRule
					&& r.index >= 0
					&& hasOnlySyntheticEmptyActions(r)) {
				if (eligible == null) {
					eligible = new BitSet(g.rules.size());
				}
				eligible.set(r.index);
			}
		}
		return eligible;
	}

	/**
	 * Returns {@code true} when {@code rule} has no user-written rule-level
	 * actions other than synthetic empty {@code {}} preamble anchors.
	 *
	 * @param rule rule to inspect, or {@code null}
	 * @return {@code true} when only synthetic empty actions (or none) exist
	 */
	static boolean hasOnlySyntheticEmptyActions(Rule rule) {
		if (rule == null || rule.actions == null || rule.actions.isEmpty()) {
			return true;
		}
		for (int i = 0, n = rule.actions.size(); i < n; i++) {
			ActionAST act = rule.actions.get(i);
			if (act == null || act.getType() != ANTLRParser.ACTION) {
				continue;
			}
			String txt = act.getText();
			if (txt == null || !"{}".equals(txt.trim())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Computes lookahead tokens reachable from {@code (start, startCtx, startDepth)}
	 * with explicit {@link Token#EOF} union on {@link RuleStopState} under
	 * {@link PredictionContext#EMPTY_LOCAL}, returning {@code null} if a
	 * blocked predicate, depth-0/1 action, or worklist bound is hit.
	 *
	 * @param atn parser ATN
	 * @param start initial ATN state
	 * @param startCtx initial prediction context
	 * @param startDepth initial call depth relative to the decision rule
	 * @return reachable lookahead token set, or {@code null} if unsafe/inconclusive
	 */
	static IntervalSet computeLook(ATN atn, ATNState start, PredictionContext startCtx, int startDepth) {
		return computeLook(atn, start, startCtx, startDepth, (BitSet) null);
	}

	static IntervalSet computeLook(ATN atn,
								   ATNState start,
								   PredictionContext startCtx,
								   int startDepth,
								   BitSet allowedSyntheticActionRules)
	{
		IntervalSet look = new IntervalSet();
		Set<StepNode> visited = new HashSet<StepNode>();
		BitSet calledRules = new BitSet();
		if (!walkLook(atn, start, startCtx, startDepth, allowedSyntheticActionRules, look, visited, calledRules)) {
			return null;
		}
		return look;
	}

	/**
	 * Collects all {@code (targetState, ctx, depth)} nodes reached immediately
	 * after consuming {@code tokenType} from {@code start}, returning
	 * {@code null} if a blocked predicate, depth-0/1 action, or depth/worklist
	 * bound is hit.
	 *
	 * @param atn parser ATN
	 * @param start alternative start ATN state
	 * @param tokenType colliding step-1 token type to consume
	 * @return post-step-1 nodes, or {@code null} if unsafe/inconclusive
	 */
	static List<StepNode> collectAfterToken(ATN atn, ATNState start, int tokenType) {
		return collectAfterToken(atn, start, tokenType, null, false);
	}

	static List<StepNode> collectAfterToken(ATN atn,
											ATNState start,
											int tokenType,
											BitSet allowedSyntheticActionRules)
	{
		return collectAfterToken(atn, start, tokenType, allowedSyntheticActionRules, false);
	}

	/**
	 * Collects all {@code (targetState, ctx, depth)} nodes reached immediately
	 * after consuming {@code tokenType} from {@code start}. When
	 * {@code allowDepth0PrecedencePred} is {@code true} (strictly for
	 * precedence operator alternatives already proven by
	 * {@link JavaPrecedenceSwitchOptimizer#inspectUnambiguousPrefixPrec}),
	 * depth-0 {@link PrecedencePredicateTransition}s before {@code tokenType}
	 * are traversed; post-{@code tokenType} {@link #computeLook} always blocks
	 * all depth-0 predicates.
	 */
	static List<StepNode> collectAfterToken(ATN atn,
											ATNState start,
											int tokenType,
											BitSet allowedSyntheticActionRules,
											boolean allowDepth0PrecedencePred)
	{
		Deque<StepNode> stack = new ArrayDeque<StepNode>();
		Set<StepNode> visited = new HashSet<StepNode>();
		List<StepNode> matched = new ArrayList<StepNode>(4);
		StepNode root = new StepNode(start, PredictionContext.EMPTY_LOCAL, 0);
		stack.push(root);
		visited.add(root);

		while (!stack.isEmpty()) {
			if (visited.size() > MAX_WALK_VISITED) {
				return null;
			}
			StepNode cur = stack.pop();
			ATNState s = cur.state;
			final boolean isStop = s instanceof RuleStopState;
			if (isStop && !PredictionContext.isEmptyLocal(cur.ctx)) {
				int poppedDepth = cur.depth > 0 ? cur.depth - 1 : -1;
				for (int i = 0, n = cur.ctx.size(); i < n; i++) {
					int retNum = cur.ctx.getReturnState(i);
					StepNode next = new StepNode(atn.states.get(retNum), cur.ctx.getParent(i), poppedDepth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				continue;
			}
			int edgeDepth = isStop ? (cur.depth > 0 ? cur.depth - 1 : -1) : cur.depth;
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof AbstractPredicateTransition) {
					boolean allowedDepth0Prec = allowDepth0PrecedencePred
						&& edgeDepth == 0
						&& t instanceof PrecedencePredicateTransition;
					if (!allowedDepth0Prec && isBlockedPredicate(t, edgeDepth)) {
						return null;
					}
					StepNode next = new StepNode(t.target, cur.ctx, edgeDepth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (t instanceof ActionTransition) {
					if ((edgeDepth == 0 || edgeDepth == 1)
							&& !isAllowedSyntheticAction((ActionTransition) t, allowedSyntheticActionRules)) {
						return null;
					}
					StepNode next = new StepNode(t.target, cur.ctx, edgeDepth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (t instanceof RuleTransition) {
					if (edgeDepth >= MAX_WALK_DEPTH) {
						return null;
					}
					RuleTransition rt = (RuleTransition) t;
					int pushedDepth = edgeDepth >= 0 ? edgeDepth + 1 : edgeDepth;
					StepNode next = new StepNode(rt.target, cur.ctx.getChild(rt.followState.stateNumber), pushedDepth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (t.isEpsilon()) {
					StepNode next = new StepNode(t.target, cur.ctx, edgeDepth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (t.matches(tokenType, Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType)) {
					matched.add(new StepNode(t.target, cur.ctx, edgeDepth));
				}
			}
		}
		return matched;
	}

	private static boolean walkLook(ATN atn,
									ATNState s,
									PredictionContext ctx,
									int depth,
									BitSet allowedSyntheticActionRules,
									IntervalSet look,
									Set<StepNode> visited,
									BitSet calledRules)
	{
		if (visited.size() >= MAX_WALK_VISITED) {
			return false;
		}
		int depthBucket = depth == 0 ? 0 : (depth == 1 ? 1 : (depth > 1 ? 2 : -1));
		if (!visited.add(new StepNode(s, ctx, depthBucket))) {
			return true;
		}

		final boolean isStop = s instanceof RuleStopState;
		if (isStop) {
			if (PredictionContext.isEmptyLocal(ctx)) {
				// Explicit EOF union fix: EMPTY_LOCAL does not otherwise emit EOF.
				look.add(Token.EOF);
			}
			else {
				int poppedDepth = depth > 0 ? depth - 1 : -1;
				boolean removed = s.ruleIndex >= 0 && calledRules.get(s.ruleIndex);
				if (removed) {
					calledRules.clear(s.ruleIndex);
				}
				try {
					for (int i = 0, n = ctx.size(); i < n; i++) {
						int retNum = ctx.getReturnState(i);
						if (!walkLook(atn, atn.states.get(retNum), ctx.getParent(i), poppedDepth,
								allowedSyntheticActionRules, look, visited, calledRules)) {
							return false;
						}
					}
				}
				finally {
					if (removed) {
						calledRules.set(s.ruleIndex);
					}
				}
				return true;
			}
		}

		int edgeDepth = isStop ? (depth > 0 ? depth - 1 : -1) : depth;
		for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
			Transition t = s.transition(i);
			if (t instanceof RuleTransition) {
				RuleTransition rt = (RuleTransition) t;
				if (rt.ruleIndex >= 0 && calledRules.get(rt.ruleIndex)) {
					return false;
				}
				PredictionContext pushed = ctx.getChild(rt.followState.stateNumber);
				int pushedDepth = edgeDepth >= 0 ? edgeDepth + 1 : edgeDepth;
				if (rt.ruleIndex >= 0) {
					calledRules.set(rt.ruleIndex);
				}
				try {
					if (!walkLook(atn, rt.target, pushed, pushedDepth,
							allowedSyntheticActionRules, look, visited, calledRules)) {
						return false;
					}
				}
				finally {
					if (rt.ruleIndex >= 0) {
						calledRules.clear(rt.ruleIndex);
					}
				}
			}
			else if (t instanceof AbstractPredicateTransition) {
				if (isBlockedPredicate(t, edgeDepth)) {
					return false;
				}
				if (!walkLook(atn, t.target, ctx, edgeDepth,
						allowedSyntheticActionRules, look, visited, calledRules)) {
					return false;
				}
			}
			else if (t instanceof ActionTransition) {
				if ((edgeDepth == 0 || edgeDepth == 1)
						&& !isAllowedSyntheticAction((ActionTransition) t, allowedSyntheticActionRules)) {
					return false;
				}
				if (!walkLook(atn, t.target, ctx, edgeDepth,
						allowedSyntheticActionRules, look, visited, calledRules)) {
					return false;
				}
			}
			else if (t.isEpsilon()) {
				if (!walkLook(atn, t.target, ctx, edgeDepth,
						allowedSyntheticActionRules, look, visited, calledRules)) {
					return false;
				}
			}
			else {
				addTerminalTokens(atn, t, look);
			}
		}
		return true;
	}

	private static boolean isAllowedSyntheticAction(ActionTransition at, BitSet allowedSyntheticActionRules) {
		return allowedSyntheticActionRules != null
			&& at.actionIndex < 0
			&& at.ruleIndex >= 0
			&& allowedSyntheticActionRules.get(at.ruleIndex);
	}

	private static boolean isBlockedPredicate(Transition t, int depth) {
		if (depth == 0) {
			return true;
		}
		if (t instanceof PrecedencePredicateTransition) {
			return false;
		}
		return !(t instanceof PredicateTransition && ((PredicateTransition) t).isCtxDependent);
	}

	private static void addTerminalTokens(ATN atn, Transition t, IntervalSet look) {
		if (t instanceof AtomTransition) {
			look.add(((AtomTransition) t).label);
		}
		else if (t instanceof RangeTransition) {
			RangeTransition rt = (RangeTransition) t;
			look.add(rt.from, rt.to);
		}
		else if (t instanceof WildcardTransition) {
			look.add(Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType);
		}
		else if (t instanceof SetTransition) {
			IntervalSet set = ((SetTransition) t).set;
			if (set != null) {
				if (t instanceof NotSetTransition) {
					set = set.complement(IntervalSet.of(Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType));
				}
				look.addAll(set);
			}
		}
	}

	static final class StepNode {
		final ATNState state;
		final PredictionContext ctx;
		final int depth;

		StepNode(ATNState state, PredictionContext ctx, int depth) {
			this.state = state;
			this.ctx = ctx;
			this.depth = depth;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof StepNode)) return false;
			StepNode that = (StepNode) o;
			return depth == that.depth
				&& state.stateNumber == that.state.stateNumber
				&& (ctx == that.ctx || (ctx != null && ctx.equals(that.ctx)));
		}

		@Override
		public int hashCode() {
			int h = state.stateNumber * 31 + depth;
			return h * 31 + (ctx != null ? ctx.hashCode() : 0);
		}
	}
}
