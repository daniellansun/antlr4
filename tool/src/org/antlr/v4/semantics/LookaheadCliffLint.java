/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only lookahead and predicate {@code -perf-lint} pass for parser
 * grammars:
 * <ul>
 *   <li>{@code PL101}: non-LL(1) decisions with concrete colliding token
 *       witnesses, classified as {@code SLL(2)-resolvable},
 *       {@code shared-prefix @leftfactor candidate}, or
 *       {@code unbounded ALL(*)};</li>
 *   <li>{@code PL105}: semantic predicates reachable in multi-alternative
 *       decisions that are context-dependent or fall outside
 *       {@link PredicateAllowListMatcher#isAllowListed(String)}.</li>
 * </ul>
 */
final class LookaheadCliffLint implements PerfLintPass {
	private static final int MAX_WITNESSES = 5;
	private static final int MAX_SLL2_COLLISION_TOKENS = 128;
	private static final int MAX_STEP1_DEPTH = 16;
	private static final int MAX_STEP1_VISITED = 256;
	private static final int MAX_PREFIX_EPSILON_HOPS = 16;

	/**
	 * Returns whether {@code g} is a parser grammar whose decision lookahead is already computed.
	 *
	 * @param g grammar being processed
	 * @return {@code true} when {@code g} is not a lexer and has an ATN, decision lookahead, and rules
	 * @since 4.13.2.25
	 */
	@Override
	public boolean appliesTo(Grammar g) {
		return !g.isLexer() && g.atn != null && g.decisionLOOK != null && g.rules != null;
	}

	/**
	 * Run.
	 *
	 * @param g grammar being processed
	 * @param report the report
	 * @since 4.13.2.25
	 */
	@Override
	public void run(Grammar g, PerfLintReport report) {
		ATN atn = g.atn;
		LL1Analyzer ll1 = LL1Analyzer.createSingleThreaded(atn);
		GrammarAST[] stateToAst = indexStateToAst(g, atn);
		List<List<RuleTransition>> callersByRule = indexCallersByRule(atn);
		Map<Integer, PredAST> indexToPred = g.getIndexToPredicateMap();
		GrammarPredicateAllowList allowList = (indexToPred != null && !indexToPred.isEmpty())
			? GrammarPredicateAllowList.forGrammar(g)
			: null;

		for (DecisionState s : atn.decisionToState) {
			if (s == null || s.decision < 0 || s.getNumberOfTransitions() < 2) {
				continue;
			}
			checkDecisionLookahead(g, s, stateToAst, callersByRule, ll1, report);
			if (allowList != null) {
				checkDecisionPredicates(g, s, indexToPred, allowList, report);
			}
		}
	}

	private static void checkDecisionLookahead(Grammar g,
											   DecisionState s,
											   GrammarAST[] stateToAst,
											   List<List<RuleTransition>> callersByRule,
											   LL1Analyzer ll1,
											   PerfLintReport report)
	{
		if (s.nonGreedy || isSyntheticPrecedenceStar(g, s)) {
			return;
		}
		IntervalSet[] look = s.decision < g.decisionLOOK.size() ? g.decisionLOOK.get(s.decision) : null;
		if (AnalysisPipeline.disjoint(look)) {
			return;
		}

		int nAlts = s.getNumberOfTransitions();
		IntervalSet[] altFirst = new IntervalSet[nAlts];
		IntervalSet seen = new IntervalSet();
		IntervalSet collisions = new IntervalSet();
		for (int a = 0; a < nAlts; a++) {
			IntervalSet f = (look != null && a < look.length && look[a] != null)
				? look[a]
				: ll1.LOOK(s.transition(a).target, null, PredictionContext.EMPTY_LOCAL,
					LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, false);
			altFirst[a] = f;
			if (f != null && !f.isNil()) {
				IntervalSet overlap = f.and(seen);
				overlap.remove(Token.EPSILON);
				collisions.addAll(overlap);
				seen.addAll(f);
			}
		}
		if (collisions.isNil()) {
			return;
		}

		Rule rule = g.getRule(s.ruleIndex);
		String ruleName = rule != null ? rule.name : ("#" + s.ruleIndex);
		GrammarAST loc = locateDecision(s, stateToAst, rule);
		String witnesses = formatTokens(g, collisions);

		String classification;
		if (isSll2Resolvable(g, s, altFirst, collisions, callersByRule, ll1)) {
			classification = "[SLL(2)-resolvable] decision can be disambiguated with 2-token lookahead";
		}
		else {
			String prefixHint = findSharedPrefixHint(g, s, altFirst, collisions);
			if (prefixHint != null) {
				classification = "[shared-prefix @leftfactor candidate] " + prefixHint;
			}
			else {
				classification = "[unbounded ALL(*)] requires arbitrary-depth adaptivePredict lookahead";
			}
		}

		report.add("PL101", loc, "decision " + s.decision + " in rule " + ruleName
			+ " is non-LL(1) on token(s) " + witnesses + ": " + classification);
	}

	/**
	 * Checks whether every colliding first token {@code t} has pairwise-disjoint
	 * second-token lookahead sets across the alternatives that can match {@code t}.
	 *
	 * @param g grammar being processed
	 * @param s decision whose lookahead is computed
	 * @param altFirst the alt first
	 * @param collisions the collisions
	 * @param callersByRule the callers by rule
	 * @param ll1 the LL 1
	 * @return {@code true} when SLL 2 resolvable
	 */
	private static boolean isSll2Resolvable(Grammar g,
											DecisionState s,
											IntervalSet[] altFirst,
											IntervalSet collisions,
											List<List<RuleTransition>> callersByRule,
											LL1Analyzer ll1)
	{
		if (collisions.contains(Token.EOF) || collisions.size() > MAX_SLL2_COLLISION_TOKENS) {
			return false;
		}
		int maxTokenType = g.getMaxTokenType();
		List<Interval> intervals = collisions.getIntervals();
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				IntervalSet seenLa2 = new IntervalSet();
				for (int a = 0; a < altFirst.length; a++) {
					if (!altFirst[a].contains(t)) {
						continue;
					}
					List<StepNode> afterT = collectAfterToken(
						s.transition(a).target, t, callersByRule, maxTokenType);
					if (afterT == null) {
						return false;
					}
					IntervalSet altLa2 = new IntervalSet();
					for (int j = 0, m = afterT.size(); j < m; j++) {
						StepNode node = afterT.get(j);
						IntervalSet follow = ll1.LOOK(
							node.state, null, node.ctx,
							LL1Analyzer.PredicatePolicy.SEE_THROUGH_ALL, false);
						altLa2.addAll(follow);
					}
					altLa2.remove(Token.EPSILON);
					if (altLa2.isNil() || altLa2.intersects(seenLa2)) {
						return false;
					}
					seenLa2.addAll(altLa2);
				}
			}
		}
		return true;
	}

	/**
	 * Collects all {@code (targetState, PredictionContext)} pairs reached by
	 * epsilon transitions from {@code start} followed by consuming token
	 * {@code tokenType}. Returns {@code null} if a semantic predicate or the
	 * worklist/depth cap makes SLL(2) analysis inconclusive.
	 *
	 * @param start the start
	 * @param tokenType the token type
	 * @param callersByRule the callers by rule
	 * @param maxTokenType the max token type
	 * @return the resulting {@code List}
	 */
	private static List<StepNode> collectAfterToken(ATNState start,
													int tokenType,
													List<List<RuleTransition>> callersByRule,
													int maxTokenType)
	{
		Deque<StepNode> stack = new ArrayDeque<StepNode>();
		Set<StepNode> visited = new HashSet<StepNode>();
		List<StepNode> matched = new ArrayList<StepNode>(4);
		StepNode root = new StepNode(start, PredictionContext.EMPTY_LOCAL, 0);
		stack.push(root);
		visited.add(root);

		while (!stack.isEmpty()) {
			if (visited.size() > MAX_STEP1_VISITED) {
				return null;
			}
			StepNode cur = stack.pop();
			ATNState st = cur.state;
			if (st instanceof RuleStopState) {
				if (cur.ctx != null && !cur.ctx.isEmpty()) {
					for (int i = 0, n = cur.ctx.size(); i < n; i++) {
						int retStateNum = cur.ctx.getReturnState(i);
						if (retStateNum == PredictionContext.EMPTY_FULL_STATE_KEY) {
							continue;
						}
						ATNState retState = st.atn.states.get(retStateNum);
						StepNode next = new StepNode(retState, cur.ctx.getParent(i), Math.max(0, cur.depth - 1));
						if (visited.add(next)) {
							stack.push(next);
						}
					}
				}
				else if (cur.depth < MAX_STEP1_DEPTH && st.ruleIndex >= 0 && st.ruleIndex < callersByRule.size()) {
					List<RuleTransition> callers = callersByRule.get(st.ruleIndex);
					if (callers != null) {
						for (int i = 0, n = callers.size(); i < n; i++) {
							StepNode next = new StepNode(
								callers.get(i).followState, PredictionContext.EMPTY_LOCAL, cur.depth + 1);
							if (visited.add(next)) {
								stack.push(next);
							}
						}
					}
				}
				continue;
			}
			for (int i = 0, n = st.getNumberOfTransitions(); i < n; i++) {
				Transition tr = st.transition(i);
				if (tr instanceof PredicateTransition) {
					return null;
				}
				if (tr instanceof RuleTransition) {
					if (cur.depth >= MAX_STEP1_DEPTH) {
						return null;
					}
					RuleTransition rt = (RuleTransition) tr;
					PredictionContext pushed = cur.ctx.getChild(rt.followState.stateNumber);
					StepNode next = new StepNode(rt.target, pushed, cur.depth + 1);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (tr.isEpsilon()) {
					StepNode next = new StepNode(tr.target, cur.ctx, cur.depth);
					if (visited.add(next)) {
						stack.push(next);
					}
				}
				else if (tr.matches(tokenType, 1, maxTokenType)) {
					matched.add(new StepNode(tr.target, cur.ctx, cur.depth));
				}
			}
		}
		return matched;
	}

	/**
	 * Checks whether at least two colliding alternatives of a block decision
	 * share either an identical leading arg-free rule call ({@code @leftfactor}
	 * candidate) or an identical leading sequence of at least two deterministic
	 * token matches.
	 *
	 * @param g grammar being processed
	 * @param s decision whose lookahead is computed
	 * @param altFirst the alt first
	 * @param collisions the collisions
	 * @return the resulting {@code String}
	 */
	private static String findSharedPrefixHint(Grammar g,
											   DecisionState s,
											   IntervalSet[] altFirst,
											   IntervalSet collisions)
	{
		if (!(s instanceof BasicBlockStartState)) {
			return null;
		}
		Map<Integer, Integer> ruleCounts = new HashMap<Integer, Integer>();
		Map<Long, Integer> pairCounts = new HashMap<Long, Integer>();
		for (int a = 0; a < altFirst.length; a++) {
			if (altFirst[a] == null || !altFirst[a].intersects(collisions)) {
				continue;
			}
			Transition first = firstDeterministicTransition(s.transition(a).target, false);
			if (first instanceof RuleTransition) {
				int callee = first.target.ruleIndex;
				Rule calleeRule = g.getRule(callee);
				if (calleeRule != null && (calleeRule.args == null || calleeRule.args.size() == 0)) {
					Integer prev = ruleCounts.get(callee);
					int next = prev == null ? 1 : prev + 1;
					ruleCounts.put(callee, next);
					if (next == 2) {
						return "alternatives share leading rule '" + calleeRule.name
							+ "' (consider @leftfactor{" + calleeRule.name + "} or factoring the prefix)";
					}
				}
			}
			Transition atom1 = first instanceof AtomTransition
				? first
				: firstDeterministicTransition(s.transition(a).target, true);
			if (atom1 instanceof AtomTransition) {
				Transition atom2 = firstDeterministicTransition(atom1.target, true);
				if (atom2 instanceof AtomTransition) {
					int t1 = ((AtomTransition) atom1).label;
					int t2 = ((AtomTransition) atom2).label;
					long key = (((long) t1) << 32) | (t2 & 0xFFFFFFFFL);
					Integer prev = pairCounts.get(key);
					int next = prev == null ? 1 : prev + 1;
					pairCounts.put(key, next);
					if (next == 2) {
						return "alternatives share leading token prefix "
							+ g.getTokenDisplayName(t1) + " " + g.getTokenDisplayName(t2)
							+ " (factor the common prefix into a shared sub-rule)";
					}
				}
			}
		}
		return null;
	}

	private static Transition firstDeterministicTransition(ATNState start, boolean unfoldRules) {
		ATNState cur = start;
		int ruleDepth = 0;
		for (int hops = 0; hops < MAX_PREFIX_EPSILON_HOPS && cur != null; hops++) {
			if (cur.getNumberOfTransitions() != 1) {
				return null;
			}
			Transition tr = cur.transition(0);
			if (tr.getClass() == EpsilonTransition.class || tr instanceof PrecedencePredicateTransition) {
				cur = tr.target;
				continue;
			}
			if (unfoldRules && tr instanceof RuleTransition && ruleDepth < 2) {
				cur = tr.target;
				ruleDepth++;
				continue;
			}
			return tr;
		}
		return null;
	}

	private static void checkDecisionPredicates(Grammar g,
												DecisionState s,
												Map<Integer, PredAST> indexToPred,
												GrammarPredicateAllowList allowList,
												PerfLintReport report)
	{
		int stateCount = g.atn.states.size();
		BitSet visitedDepth0 = new BitSet(stateCount);
		BitSet visitedDeep = new BitSet(stateCount);
		Deque<ATNState> stack = new ArrayDeque<ATNState>();
		Deque<Integer> depths = new ArrayDeque<Integer>();
		Set<Integer> reportedPreds = new HashSet<Integer>();

		for (int a = 0, n = s.getNumberOfTransitions(); a < n; a++) {
			ATNState target = s.transition(a).target;
			if (!visitedDepth0.get(target.stateNumber)) {
				visitedDepth0.set(target.stateNumber);
				stack.push(target);
				depths.push(0);
			}
		}

		Rule decRule = g.getRule(s.ruleIndex);
		String decRuleName = decRule != null ? decRule.name : ("#" + s.ruleIndex);
		while (!stack.isEmpty()) {
			ATNState cur = stack.pop();
			int depth = depths.pop();
			if (cur instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, nt = cur.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = cur.transition(i);
				if (!tr.isEpsilon() || tr instanceof ActionTransition) {
					continue;
				}
				if (tr instanceof PredicateTransition) {
					PredicateTransition pt = (PredicateTransition) tr;
					if (!(depth > 0 && pt.isCtxDependent) && reportedPreds.add(pt.predIndex)) {
						PredAST ast = indexToPred.get(pt.predIndex);
						String text = ast != null ? ast.getText() : null;
						if (pt.isCtxDependent) {
							report.add("PL105", ast, "decision " + s.decision + " in rule " + decRuleName
								+ " uses context-dependent semantic predicate " + summarizePred(text)
								+ "; context-dependent predicates cannot be memoized across SLL/LL failover");
						}
						else if (!allowList.isAllowListed(text)) {
							report.add("PL105", ast, "decision " + s.decision + " in rule " + decRuleName
								+ " uses un-allow-listed semantic predicate " + summarizePred(text)
								+ "; runtime predicate deduplication only accepts pure boolean combinations"
								+ " of _input.LA(k), _input.LT(k).getType()/getChannel()/getText().equals(\"lit\")");
						}
					}
				}
				int nextDepth = tr instanceof RuleTransition ? depth + 1 : depth;
				ATNState tgt = tr.target;
				BitSet seenSet = nextDepth == 0 ? visitedDepth0 : visitedDeep;
				if (!seenSet.get(tgt.stateNumber)) {
					seenSet.set(tgt.stateNumber);
					stack.push(tgt);
					depths.push(nextDepth);
				}
			}
		}
	}

	private static boolean isSyntheticPrecedenceStar(Grammar g, DecisionState s) {
		if (!(s instanceof StarLoopEntryState) || s.getNumberOfTransitions() != 2) {
			return false;
		}
		Rule r = g.getRule(s.ruleIndex);
		if (!(r instanceof LeftRecursiveRule)) {
			return false;
		}
		ATNState exit = s.transition(1).target;
		return exit instanceof LoopEndState
			&& exit.epsilonOnlyTransitions
			&& exit.getNumberOfTransitions() == 1
			&& exit.transition(0).getClass() == EpsilonTransition.class
			&& exit.transition(0).target instanceof RuleStopState;
	}

	private static GrammarAST[] indexStateToAst(Grammar g, ATN atn) {
		GrammarAST[] map = new GrammarAST[atn.states.size()];
		for (Rule r : g.rules.values()) {
			if (r.ast != null) {
				recordAstStates(r.ast, map);
			}
		}
		return map;
	}

	private static void recordAstStates(GrammarAST node, GrammarAST[] map) {
		if (node.atnState != null) {
			int sn = node.atnState.stateNumber;
			if (sn >= 0 && sn < map.length && map[sn] == null) {
				map[sn] = node;
			}
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			Object child = node.getChild(i);
			if (child instanceof GrammarAST) {
				recordAstStates((GrammarAST) child, map);
			}
		}
	}

	private static GrammarAST locateDecision(DecisionState s, GrammarAST[] stateToAst, Rule rule) {
		if (rule instanceof LeftRecursiveRule && ((LeftRecursiveRule) rule).getOriginalAST() != null) {
			GrammarAST orig = ((LeftRecursiveRule) rule).getOriginalAST();
			return orig.getChildCount() > 0 ? (GrammarAST) orig.getChild(0) : orig;
		}
		if (s.stateNumber >= 0 && s.stateNumber < stateToAst.length && stateToAst[s.stateNumber] != null) {
			return stateToAst[s.stateNumber];
		}
		return rule != null && rule.ast != null && rule.ast.getChildCount() > 0
			? (GrammarAST) rule.ast.getChild(0)
			: null;
	}

	private static List<List<RuleTransition>> indexCallersByRule(ATN atn) {
		int nRules = atn.ruleToStartState != null ? atn.ruleToStartState.length : 0;
		List<List<RuleTransition>> callers = new ArrayList<List<RuleTransition>>(nRules);
		for (int r = 0; r < nRules; r++) {
			callers.add(null);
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
					if (targetRule >= 0 && targetRule < nRules) {
						List<RuleTransition> list = callers.get(targetRule);
						if (list == null) {
							list = new ArrayList<RuleTransition>(4);
							callers.set(targetRule, list);
						}
						list.add(rt);
					}
				}
			}
		}
		return callers;
	}

	private static String formatTokens(Grammar g, IntervalSet tokens) {
		StringBuilder sb = new StringBuilder();
		sb.append('[');
		int shown = 0;
		int total = tokens.size();
		List<Interval> intervals = tokens.getIntervals();
		outer:
		for (int i = 0, n = intervals.size(); i < n; i++) {
			Interval iv = intervals.get(i);
			for (int t = iv.a; t <= iv.b; t++) {
				if (shown > 0) {
					sb.append(", ");
				}
				sb.append(t == Token.EOF ? "EOF" : g.getTokenDisplayName(t));
				shown++;
				if (shown == MAX_WITNESSES) {
					break outer;
				}
			}
		}
		if (total > shown) {
			sb.append(", ... (+").append(total - shown).append(" more)");
		}
		sb.append(']');
		return sb.toString();
	}

	private static String summarizePred(String text) {
		if (text == null) {
			return "{...}?";
		}
		String compact = text.replace('\r', ' ').replace('\n', ' ').trim();
		if (compact.length() > 48) {
			return compact.substring(0, 45) + "...";
		}
		return compact;
	}

	private static final class StepNode {
		/**
		 * State of this step node.
		 */
		final ATNState state;
		/**
		 * Ctx of this step node.
		 */
		final PredictionContext ctx;
		/**
		 * Depth of this step node.
		 */
		final int depth;
		/**
		 * Hash of this step node.
		 */
		final int hash;

		/**
		 * Creates a step node from {@code state}, {@code ctx}, {@code depth}.
		 *
		 * @param state the state
		 * @param ctx the ctx
		 * @param depth the depth
		 */
		StepNode(ATNState state, PredictionContext ctx, int depth) {
			this.state = state;
			this.ctx = ctx;
			this.depth = depth;
			int h = state.stateNumber * 31 + (ctx != null ? ctx.hashCode() : 0);
			this.hash = h;
		}

		/**
		 * Returns {@code hash}.
		 *
		 * @return {@code hash}
		 * @since 4.13.2.25
		 */
		@Override
		public int hashCode() {
			return hash;
		}

		/**
		 * Returns whether {@code o} is equal to this step node.
		 *
		 * @param obj the obj
		 * @return {@code true} when {@code o} is equal to this step node
		 * @since 4.13.2.25
		 */
		@Override
		public boolean equals(Object obj) {
			if (!(obj instanceof StepNode)) {
				return false;
			}
			StepNode other = (StepNode) obj;
			return state.stateNumber == other.state.stateNumber && ctx.equals(other.ctx);
		}
	}
}
