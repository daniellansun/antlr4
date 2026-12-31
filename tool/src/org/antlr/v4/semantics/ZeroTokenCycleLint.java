/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Read-only {@code -perf-lint} pass detecting zero-token rule-call cycles
 * ({@code PL104}) using the same over-approximate monotone nullability
 * fixed-point algorithm as runtime {@code ZeroTokenCycleAnalyzer}, paired with
 * iterative Tarjan SCC decomposition to identify the exact cyclic rules while
 * excluding non-SCC bridge nodes between disjoint cycles.
 *
 * <p>A zero-token rule cycle disables the runtime direct-BFS
 * {@code FreshReturnTracker} fast path inside {@code EpsilonClosure},
 * forcing fallback cycle tracking during cold ALL(*) ATN closures.</p>
 */
final class ZeroTokenCycleLint implements PerfLintPass {

	/**
	 * Returns whether {@code g} has rules and a built ATN for this lint to walk.
	 *
	 * @param g grammar being processed
	 * @return {@code true} when {@code g} has rules and a built ATN
	 * @since 4.13.2.25
	 */
	@Override
	public boolean appliesTo(Grammar g) {
		return g.atn != null && g.atn.ruleToStartState != null && g.rules != null;
	}

	/**
	 * Runs the zero-token cycle lint over {@code g}.
	 *
	 * @param g grammar being processed
	 * @param report diagnostic report receiving any {@code PL104} finding
	 * @since 4.13.2.25
	 */
	@Override
	public void run(Grammar g, PerfLintReport report) {
		ATN atn = g.atn;
		RuleStartState[] starts = atn.ruleToStartState;
		int nRules = starts.length;
		if (nRules == 0) {
			return;
		}
		boolean[] nullable = new boolean[nRules];
		boolean[] selfCycle = new boolean[nRules];
		List<List<Integer>> edges = buildZeroTokenCallGraph(atn, starts, nullable, selfCycle);

		boolean[] inCycle = findCyclicRulesTarjan(nRules, edges, selfCycle);
		List<String> cycleNames = new ArrayList<String>();
		List<String> lrNullableCycles = new ArrayList<String>();
		GrammarAST firstLoc = null;
		for (int r = 0; r < nRules; r++) {
			if (!inCycle[r]) {
				continue;
			}
			Rule rule = g.getRule(r);
			String name = rule != null ? rule.name : ("#" + r);
			cycleNames.add(name);
			if (rule instanceof LeftRecursiveRule && hasNullablePrecedenceLoop(atn, r, nullable)) {
				lrNullableCycles.add(name);
			}
			if (firstLoc == null && rule != null && rule.ast != null && rule.ast.getChildCount() > 0) {
				firstLoc = (GrammarAST) rule.ast.getChild(0);
			}
		}
		if (cycleNames.isEmpty()) {
			return;
		}
		String lrDetail = lrNullableCycles.isEmpty() ? ""
			: " (includes precedence-rewritten nullable left-recursive loop in " + lrNullableCycles + ")";
		report.add("PL104", firstLoc, "zero-token rule-call cycle involving rule(s) " + cycleNames + lrDetail
			+ ": disables the runtime EpsilonClosure direct-BFS fast path and risks non-terminating closures");
	}

	private static List<List<Integer>> buildZeroTokenCallGraph(ATN atn,
															   RuleStartState[] starts,
															   boolean[] nullable,
															   boolean[] selfCycle)
	{
		int nRules = starts.length;
		int nStates = atn.states.size();
		int[] visited = new int[nStates];
		int[] workStack = new int[Math.max(16, nStates)];
		int stamp = 0;

		List<List<Integer>> edges = new ArrayList<List<Integer>>(nRules);
		for (int r = 0; r < nRules; r++) {
			edges.add(null);
		}
		int[] edgeStamp = new int[nRules];
		int curEdgeTag = 0;

		boolean changed = true;
		while (changed) {
			changed = false;
			for (int r = 0; r < nRules; r++) {
				edges.set(r, null);
				selfCycle[r] = false;
			}
			for (int r = 0; r < nRules; r++) {
				RuleStartState start = starts[r];
				if (start == null) {
					continue;
				}
				stamp++;
				curEdgeTag++;
				int sp = 0;
				visited[start.stateNumber] = stamp;
				workStack[sp++] = start.stateNumber;
				while (sp > 0) {
					ATNState st = atn.states.get(workStack[--sp]);
					if (st instanceof RuleStopState) {
						if (!nullable[r]) {
							nullable[r] = true;
							changed = true;
						}
						continue;
					}
					for (int i = 0, nt = st.getNumberOfTransitions(); i < nt; i++) {
						Transition tr = st.transition(i);
						if (!tr.isEpsilon()) {
							continue;
						}
						if (tr instanceof RuleTransition) {
							RuleTransition rt = (RuleTransition) tr;
							int callee = rt.target.ruleIndex;
							if (callee >= 0 && callee < nRules) {
								if (callee == r) {
									selfCycle[r] = true;
								}
								else if (edgeStamp[callee] != curEdgeTag) {
									edgeStamp[callee] = curEdgeTag;
									List<Integer> list = edges.get(r);
									if (list == null) {
										list = new ArrayList<Integer>(4);
										edges.set(r, list);
									}
									list.add(callee);
								}
								if (nullable[callee]) {
									int followNum = rt.followState.stateNumber;
									if (visited[followNum] != stamp) {
										visited[followNum] = stamp;
										workStack[sp++] = followNum;
									}
								}
							}
						}
						else {
							int tgtNum = tr.target.stateNumber;
							if (visited[tgtNum] != stamp) {
								visited[tgtNum] = stamp;
								workStack[sp++] = tgtNum;
							}
						}
					}
				}
			}
		}
		return edges;
	}

	/**
	 * Iterative Tarjan SCC algorithm marking exactly those rules participating
	 * in a self-cycle or a strongly connected component of size {@code >= 2},
	 * excluding non-cyclic bridge rules connecting two disjoint cycles.
	 */
	private static boolean[] findCyclicRulesTarjan(int nRules, List<List<Integer>> edges, boolean[] selfCycle) {
		boolean[] inCycle = new boolean[nRules];
		int[] index = new int[nRules];
		int[] lowlink = new int[nRules];
		boolean[] onStack = new boolean[nRules];
		Arrays.fill(index, -1);

		int[] tarjanStack = new int[nRules];
		int tarjanTop = 0;
		int[] callNode = new int[nRules];
		int[] callEdgeIdx = new int[nRules];
		int nextIndex = 0;

		for (int start = 0; start < nRules; start++) {
			if (selfCycle[start]) {
				inCycle[start] = true;
			}
			if (index[start] != -1) {
				continue;
			}
			int sp = 0;
			callNode[sp] = start;
			callEdgeIdx[sp] = 0;
			sp++;
			index[start] = nextIndex;
			lowlink[start] = nextIndex;
			nextIndex++;
			tarjanStack[tarjanTop++] = start;
			onStack[start] = true;

			while (sp > 0) {
				int u = callNode[sp - 1];
				int ei = callEdgeIdx[sp - 1];
				List<Integer> out = edges.get(u);
				if (out != null && ei < out.size()) {
					callEdgeIdx[sp - 1] = ei + 1;
					int v = out.get(ei).intValue();
					if (index[v] == -1) {
						index[v] = nextIndex;
						lowlink[v] = nextIndex;
						nextIndex++;
						tarjanStack[tarjanTop++] = v;
						onStack[v] = true;
						callNode[sp] = v;
						callEdgeIdx[sp] = 0;
						sp++;
					}
					else if (onStack[v] && index[v] < lowlink[u]) {
						lowlink[u] = index[v];
					}
				}
				else {
					sp--;
					if (lowlink[u] == index[u]) {
						int sccStart = tarjanTop;
						while (true) {
							int w = tarjanStack[--tarjanTop];
							onStack[w] = false;
							if (w == u) {
								break;
							}
						}
						if (sccStart - tarjanTop >= 2) {
							for (int k = tarjanTop; k < sccStart; k++) {
								inCycle[tarjanStack[k]] = true;
							}
						}
					}
					if (sp > 0) {
						int parent = callNode[sp - 1];
						if (lowlink[u] < lowlink[parent]) {
							lowlink[parent] = lowlink[u];
						}
					}
				}
			}
		}
		return inCycle;
	}

	private static boolean hasNullablePrecedenceLoop(ATN atn, int ruleIndex, boolean[] nullable) {
		for (int d = 0, n = atn.decisionToState.size(); d < n; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds instanceof StarLoopEntryState
					&& ds.ruleIndex == ruleIndex
					&& ((StarLoopEntryState) ds).precedenceRuleDecision
					&& ds.getNumberOfTransitions() > 0
					&& canReachLoopBackWithZeroTokens(atn, ds.transition(0).target, ds, nullable)) {
				return true;
			}
		}
		return false;
	}

	private static boolean canReachLoopBackWithZeroTokens(ATN atn, ATNState start, ATNState loopEntry, boolean[] nullable) {
		BitSet visited = new BitSet(atn.states.size());
		ArrayDeque<ATNState> work = new ArrayDeque<ATNState>(16);
		visited.set(start.stateNumber);
		work.add(start);
		while (!work.isEmpty()) {
			ATNState s = work.poll();
			if (s instanceof StarLoopbackState) {
				for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
					if (s.transition(i).target == loopEntry) {
						return true;
					}
				}
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition tr = s.transition(i);
				if (!tr.isEpsilon()) {
					continue;
				}
				ATNState next;
				if (tr instanceof RuleTransition) {
					int callee = tr.target.ruleIndex;
					if (callee < 0 || callee >= nullable.length || !nullable[callee]) {
						continue;
					}
					next = ((RuleTransition) tr).followState;
				}
				else {
					next = tr.target;
				}
				if (next != null && next != loopEntry && !visited.get(next.stateNumber)) {
					visited.set(next.stateNumber);
					work.add(next);
				}
			}
		}
		return false;
	}
}
