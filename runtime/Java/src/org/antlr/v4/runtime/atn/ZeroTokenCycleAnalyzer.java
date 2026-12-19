/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Static over-approximate zero-token rule-call cycle analyzer over
 * {@code optimizedTransitions}.
 *
 * <p>Validates every {@link RuleTransition} across all ATN states upfront,
 * iterates a monotone over-approximate nullability fixed point
 * ({@code optNull}, copy-on-write seeded from {@code nullOver}, including
 * synthetic {@code optimizedTailCall} propagation) treating every non-rule
 * epsilon transition (predicates, precedence predicates, and actions) as
 * traversable, and runs Kahn's topological sort in O(V + E) on the converged
 * rule-call graph. If every rule is ordered, no direct base-simulator BFS
 * closure under {@code !treatEofAsEpsilon} can push the same return state
 * twice along a single fresh path.</p>
 *
 * <p>Package-private: not part of any {@code public} or {@code protected} API.</p>
 */
final class ZeroTokenCycleAnalyzer {
	private static final int SCAN_OK = 0;
	private static final int SCAN_DISCOVERED_NULL = 1;
	private static final int SCAN_CYCLIC_OR_UNSAFE = 2;

	private final ATNState[] states;
	private final RuleStartState[] ruleStarts;
	private final int[] visited;
	private final int[] workStack;
	private final CallGraph graph;
	private boolean[] optNull;
	private final boolean[] initialNullOver;
	private int stamp;
	private int curStamp;
	private int sp;
	private boolean newlyNullable;

	private ZeroTokenCycleAnalyzer(ATNState[] states,
								   RuleStartState[] ruleStarts,
								   boolean[] nullOver,
								   int[] visited,
								   int[] workStack,
								   int initialStamp)
	{
		this.states = states;
		this.ruleStarts = ruleStarts;
		this.initialNullOver = nullOver;
		this.optNull = nullOver;
		this.visited = visited;
		this.workStack = workStack;
		this.stamp = initialStamp;
		this.graph = new CallGraph(ruleStarts.length);
	}

	/**
	 * Returns {@code true} if the ATN's over-approximate zero-token rule-call
	 * graph over {@code optimizedTransitions} contains a directed cycle, a
	 * {@link RuleTransition} attached to a {@link RuleStopState}, or any
	 * detached/unanalyzable transition target.
	 *
	 * <p><strong>Terminal-consumer contract:</strong> This method mutates
	 * {@code visited} with stamps strictly advancing past {@code initialStamp}
	 * without returning the updated stamp. Callers must invoke this as the
	 * final consumer of {@code visited} (or reset {@code visited} before any
	 * subsequent stamped traversal).</p>
	 */
	static boolean hasZeroTokenRuleCycle(@NotNull ATNState[] states,
										 @NotNull RuleStartState[] ruleStarts,
										 @NotNull boolean[] nullOver,
										 @NotNull int[] visited,
										 @NotNull int[] workStack,
										 int initialStamp)
	{
		return new ZeroTokenCycleAnalyzer(states, ruleStarts, nullOver, visited, workStack, initialStamp)
			.analyze();
	}

	private boolean analyze() {
		if (hasUnsafeRuleTransition()) {
			return true;
		}
		while (true) {
			int passStatus = runFixedPointPass();
			if (passStatus == SCAN_CYCLIC_OR_UNSAFE) {
				return true;
			}
			if (passStatus == SCAN_OK) {
				return graph.hasCycle();
			}
		}
	}

	private int runFixedPointPass() {
		graph.reset();
		boolean discoveredNewNull = false;
		final int nRules = ruleStarts.length;
		for (int r = 0; r < nRules; r++) {
			RuleStartState start = ruleStarts[r];
			if (start == null) {
				continue;
			}
			if (!isValidState(start)) {
				return SCAN_CYCLIC_OR_UNSAFE;
			}
			if (start.pureLeaf) {
				continue;
			}
			int status = scanRuleZeroToken(r, start, !discoveredNewNull);
			if (status == SCAN_CYCLIC_OR_UNSAFE) {
				return SCAN_CYCLIC_OR_UNSAFE;
			}
			if (status == SCAN_DISCOVERED_NULL) {
				markRuleNullable(r);
				discoveredNewNull = true;
			}
		}
		return discoveredNewNull ? SCAN_DISCOVERED_NULL : SCAN_OK;
	}

	private void markRuleNullable(int ruleIndex) {
		if (optNull == initialNullOver) {
			optNull = Arrays.copyOf(initialNullOver, ruleStarts.length);
		}
		optNull[ruleIndex] = true;
	}

	private boolean isValidState(@Nullable ATNState st) {
		if (st == null) {
			return false;
		}
		int sn = st.stateNumber;
		return sn >= 0 && sn < states.length && states[sn] == st;
	}

	/**
	 * Validates every optimized {@link RuleTransition} across all ATN states
	 * (including mid-rule transitions reachable only after consuming a token),
	 * failing closed on any rule-stop rule call or detached/mismatched target
	 * or follow state.
	 */
	private boolean hasUnsafeRuleTransition() {
		for (int i = 0, ns = states.length; i < ns; i++) {
			ATNState st = states[i];
			if (st != null && hasUnsafeRuleTransition(st)) {
				return true;
			}
		}
		return false;
	}

	private boolean hasUnsafeRuleTransition(@NotNull ATNState st) {
		for (int j = 0, nt = st.getNumberOfOptimizedTransitions(); j < nt; j++) {
			Transition t = st.getOptimizedTransition(j);
			if (t.serializationType == Transition.RULE && !isValidRuleTransition(st, (RuleTransition) t)) {
				return true;
			}
		}
		return false;
	}

	private boolean isValidRuleTransition(@NotNull ATNState st, @NotNull RuleTransition rt) {
		if (st.stateType == ATNState.RULE_STOP) {
			return false;
		}
		ATNState target = rt.target;
		int callee = target != null ? target.ruleIndex : -1;
		return callee >= 0
			&& callee < ruleStarts.length
			&& target == ruleStarts[callee]
			&& isValidState(rt.followState);
	}

	private int scanRuleZeroToken(int r, @NotNull RuleStartState start, boolean recordEdges) {
		curStamp = OpenTableBase.nextStamp(stamp, visited);
		stamp = curStamp;
		final int edgeTag = recordEdges ? graph.nextEdgeTag() : 0;
		newlyNullable = false;
		sp = 0;
		pushIfUnvisited(start.stateNumber);

		while (sp > 0) {
			ATNState s = states[workStack[--sp]];
			if (s.stateType == ATNState.RULE_STOP) {
				if (!optNull[r]) {
					newlyNullable = true;
				}
				continue;
			}
			if (!scanStateTransitions(s, r, edgeTag, recordEdges)) {
				return SCAN_CYCLIC_OR_UNSAFE;
			}
		}
		return newlyNullable ? SCAN_DISCOVERED_NULL : SCAN_OK;
	}

	private boolean scanStateTransitions(@NotNull ATNState s, int r, int edgeTag, boolean recordEdges) {
		for (int i = 0, nt = s.getNumberOfOptimizedTransitions(); i < nt; i++) {
			Transition t = s.getOptimizedTransition(i);
			if (!t.epsilon) {
				continue;
			}
			if (t.serializationType == Transition.RULE) {
				if (!scanRuleTransition((RuleTransition) t, r, edgeTag, recordEdges)) {
					return false;
				}
			}
			else {
				ATNState tgt = t.target;
				if (!isValidState(tgt)) {
					return false;
				}
				pushIfUnvisited(tgt.stateNumber);
			}
		}
		return true;
	}

	private boolean scanRuleTransition(@NotNull RuleTransition rt, int r, int edgeTag, boolean recordEdges) {
		int callee = rt.target.ruleIndex;
		if (callee == r) {
			return false;
		}
		if (recordEdges && !newlyNullable) {
			graph.addEdge(r, callee, edgeTag);
		}
		if (optNull[callee]) {
			if (rt.optimizedTailCall && !optNull[r]) {
				newlyNullable = true;
			}
			pushIfUnvisited(rt.followState.stateNumber);
		}
		return true;
	}

	private void pushIfUnvisited(int sn) {
		if (visited[sn] != curStamp) {
			visited[sn] = curStamp;
			workStack[sp++] = sn;
		}
	}

	/** Compact adjacency-list builder and Kahn topological-sort cycle detector. */
	static final class CallGraph {
		final int nRules;
		final int[] head;
		final int[] inDegree;
		final int[] edgeSeen;
		int[] edgeTo;
		int[] edgeNext;
		int edgeCount;
		int edgeTagBase;

		CallGraph(int nRules) {
			this.nRules = nRules;
			this.head = new int[nRules];
			this.inDegree = new int[nRules];
			this.edgeSeen = new int[nRules];
			int cap = Math.max(16, nRules << 1);
			this.edgeTo = new int[cap];
			this.edgeNext = new int[cap];
		}

		void reset() {
			Arrays.fill(head, -1);
			Arrays.fill(inDegree, 0);
			edgeCount = 0;
		}

		int nextEdgeTag() {
			int next = OpenTableBase.nextStamp(edgeTagBase, edgeSeen);
			edgeTagBase = next;
			return next;
		}

		void addEdge(int from, int to, int edgeTag) {
			if (edgeSeen[to] == edgeTag) {
				return;
			}
			edgeSeen[to] = edgeTag;
			if (edgeCount == edgeTo.length) {
				int newCap = edgeTo.length << 1;
				edgeTo = Arrays.copyOf(edgeTo, newCap);
				edgeNext = Arrays.copyOf(edgeNext, newCap);
			}
			edgeTo[edgeCount] = to;
			edgeNext[edgeCount] = head[from];
			head[from] = edgeCount++;
			inDegree[to]++;
		}

		/**
		 * Runs Kahn's topological sort without mutating {@link #edgeSeen}.
		 * Consumes {@link #inDegree} destructively; call {@link #reset()}
		 * before reusing this graph.
		 */
		boolean hasCycle() {
			final int[] queue = new int[nRules];
			int qHead = 0;
			int qTail = 0;
			for (int r = 0; r < nRules; r++) {
				if (inDegree[r] == 0) {
					queue[qTail++] = r;
				}
			}
			while (qHead < qTail) {
				int u = queue[qHead++];
				for (int e = head[u]; e >= 0; e = edgeNext[e]) {
					int v = edgeTo[e];
					if (--inDegree[v] == 0) {
						queue[qTail++] = v;
					}
				}
			}
			return qTail < nRules;
		}
	}
}
