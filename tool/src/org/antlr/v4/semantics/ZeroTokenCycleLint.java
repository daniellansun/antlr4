/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.List;

/**
 * Read-only {@code -perf-lint} pass detecting zero-token rule-call cycles
 * ({@code PL104}) using the same over-approximate monotone nullability
 * fixed-point and Kahn topological-sort algorithm as runtime
 * {@code ZeroTokenCycleAnalyzer}, while identifying the exact cyclic rules.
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
	 * Run.
	 *
	 * @param g grammar being processed
	 * @param report the report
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
		int nStates = atn.states.size();
		boolean[] nullable = new boolean[nRules];
		int[] visited = new int[nStates];
		int[] workStack = new int[Math.max(16, nStates)];
		int stamp = 0;

		List<List<Integer>> edges = new ArrayList<List<Integer>>(nRules);
		for (int r = 0; r < nRules; r++) {
			edges.add(null);
		}
		boolean[] selfCycle = new boolean[nRules];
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

		// Kahn topological peel over the converged zero-token rule-call graph.
		int[] inDegree = new int[nRules];
		for (int r = 0; r < nRules; r++) {
			List<Integer> out = edges.get(r);
			if (out != null) {
				for (int i = 0, n = out.size(); i < n; i++) {
					inDegree[out.get(i)]++;
				}
			}
		}
		int[] queue = new int[nRules];
		int qHead = 0;
		int qTail = 0;
		for (int r = 0; r < nRules; r++) {
			if (!selfCycle[r] && inDegree[r] == 0) {
				queue[qTail++] = r;
			}
		}
		while (qHead < qTail) {
			int u = queue[qHead++];
			List<Integer> out = edges.get(u);
			if (out != null) {
				for (int i = 0, n = out.size(); i < n; i++) {
					int v = out.get(i);
					if (!selfCycle[v] && --inDegree[v] == 0) {
						queue[qTail++] = v;
					}
				}
			}
		}
		if (qTail == nRules) {
			return;
		}

		boolean[] pruned = new boolean[nRules];
		for (int i = 0; i < qTail; i++) {
			pruned[queue[i]] = true;
		}
		// Reverse-peel sink nodes (zero out-degree among unpruned nodes) so
		// downstream non-cyclic callees are excluded from the reported cycle.
		int[] outDegree = new int[nRules];
		List<List<Integer>> revEdges = new ArrayList<List<Integer>>(nRules);
		for (int r = 0; r < nRules; r++) {
			revEdges.add(null);
		}
		for (int u = 0; u < nRules; u++) {
			if (pruned[u]) {
				continue;
			}
			List<Integer> out = edges.get(u);
			if (out != null) {
				for (int i = 0, n = out.size(); i < n; i++) {
					int v = out.get(i);
					if (!pruned[v]) {
						outDegree[u]++;
						List<Integer> rev = revEdges.get(v);
						if (rev == null) {
							rev = new ArrayList<Integer>(4);
							revEdges.set(v, rev);
						}
						rev.add(u);
					}
				}
			}
		}
		qHead = 0;
		qTail = 0;
		for (int r = 0; r < nRules; r++) {
			if (!pruned[r] && !selfCycle[r] && outDegree[r] == 0) {
				pruned[r] = true;
				queue[qTail++] = r;
			}
		}
		while (qHead < qTail) {
			int v = queue[qHead++];
			List<Integer> preds = revEdges.get(v);
			if (preds != null) {
				for (int i = 0, n = preds.size(); i < n; i++) {
					int u = preds.get(i);
					if (!pruned[u] && !selfCycle[u] && --outDegree[u] == 0) {
						pruned[u] = true;
						queue[qTail++] = u;
					}
				}
			}
		}

		List<String> cycleNames = new ArrayList<String>();
		GrammarAST firstLoc = null;
		for (int r = 0; r < nRules; r++) {
			if (!pruned[r]) {
				Rule rule = g.getRule(r);
				String name = rule != null ? rule.name : ("#" + r);
				cycleNames.add(name);
				if (firstLoc == null && rule != null && rule.ast != null && rule.ast.getChildCount() > 0) {
					firstLoc = (GrammarAST) rule.ast.getChild(0);
				}
			}
		}
		report.add("PL104", firstLoc, "zero-token rule-call cycle involving rule(s) " + cycleNames
			+ ": disables the runtime EpsilonClosure direct-BFS fast path and risks non-terminating closures");
	}
}
