/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Package-private pure-ATN single-rule ASCII verifier and bounded NFA prefix
 * simulator supporting {@link LexerKeywordAnalyzer}.
 *
 * <p>All transitions are inspected via {@link ATNState#getOptimizedTransition}
 * to maintain exact parity with {@link LexerATNSimulator}. Predicate and action
 * transitions are rejected on ASCII-reachable paths of the identifier rule
 * {@code I}, and conservatively traversed when testing disjointness against
 * non-factored rules {@code R != I}.</p>
 */
final class LexerKeywordRuleSim {

	private static final int MAX_SIM_CONFIGS = 256;
	private static final int MAX_RULE_CALL_DEPTH = 16;

	private LexerKeywordRuleSim() {
	}

	/**
	 * Verifies that rule {@code rsI} is unpredicated, action-free, greedy,
	 * non-nullable, EOF-free, and capable of matching length {@code >= 2}
	 * strings across its entire ASCII-reachable ATN subgraph (including
	 * transitive fragment callees).
	 */
	@SuppressWarnings("unchecked")
	static boolean verifyAsciiIdentifierRule(@NotNull ATN atn, @NotNull RuleStartState rsI, int nStates) {
		int startSn = rsI.stateNumber;
		if (startSn < 0 || startSn >= nStates || atn.states.get(startSn) != rsI) {
			return false;
		}
		int nRules = atn.ruleToStartState.length;
		List<ATNState>[] follows0 = (List<ATNState>[]) new List<?>[nRules];
		List<ATNState>[] follows1 = (List<ATNState>[]) new List<?>[nRules];
		PhaseQueue q = new PhaseQueue(nStates);
		q.enqueue(startSn, 0);

		boolean canMatchLen2 = false;
		while (!q.isEmpty()) {
			int item = q.poll();
			int sn = item & 0x3FFFFFFF;
			int phase = item >>> 30;
			ATNState st = atn.states.get(sn);
			if (st == null || st.stateNumber != sn
					|| (st instanceof DecisionState && ((DecisionState) st).nonGreedy)) {
				return false;
			}
			if (st.stateType == ATNState.RULE_STOP) {
				if (st == rsI.stopState) {
					if (phase == 0) {
						return false;
					}
				}
				else {
					int rIdx = st.ruleIndex;
					if (rIdx < 0 || rIdx >= nRules
							|| !enqueueFollows(q, follows0[rIdx], phase, nStates)
							|| !enqueueFollows(q, follows1[rIdx], 1, nStates)) {
						return false;
					}
				}
				continue;
			}
			for (int i = 0, n = st.getNumberOfOptimizedTransitions(); i < n; i++) {
				Transition tr = st.getOptimizedTransition(i);
				if (tr == null || tr.target == null) {
					return false;
				}
				int tSn = tr.target.stateNumber;
				if (tSn < 0 || tSn >= nStates || atn.states.get(tSn) != tr.target) {
					return false;
				}
				int tType = tr.serializationType;
				if (tType == Transition.PREDICATE || tType == Transition.PRECEDENCE || tType == Transition.ACTION) {
					return false;
				}
				if (tType == Transition.EPSILON) {
					q.enqueue(tSn, phase);
				}
				else if (tType == Transition.RULE) {
					if (!handleFragmentCall(atn, (RuleTransition) tr, phase, nRules, nStates, follows0, follows1, q)) {
						return false;
					}
					q.enqueue(tSn, phase);
				}
				else {
					if (tr.matches(IntStream.EOF, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
						return false;
					}
					if (matchesAnyAscii(tr)) {
						if (phase == 1) {
							canMatchLen2 = true;
						}
						q.enqueue(tSn, 1);
					}
				}
			}
		}
		int stopSn = rsI.stopState.stateNumber;
		return stopSn >= 0 && stopSn < nStates && !q.vis0[stopSn] && q.vis1[stopSn] && canMatchLen2;
	}

	private static boolean handleFragmentCall(@NotNull ATN atn, @NotNull RuleTransition rt, int phase,
											  int nRules, int nStates,
											  @NotNull List<ATNState>[] follows0, @NotNull List<ATNState>[] follows1,
											  @NotNull PhaseQueue q)
	{
		if (rt.followState == null || rt.ruleIndex < 0 || rt.ruleIndex >= nRules) {
			return false;
		}
		int fsn = rt.followState.stateNumber;
		if (fsn < 0 || fsn >= nStates || atn.states.get(fsn) != rt.followState) {
			return false;
		}
		List<ATNState>[] fl = phase == 0 ? follows0 : follows1;
		List<ATNState> list = fl[rt.ruleIndex];
		if (list == null) {
			list = new ArrayList<ATNState>(2);
			fl[rt.ruleIndex] = list;
		}
		if (!list.contains(rt.followState)) {
			list.add(rt.followState);
			RuleStopState fStop = atn.ruleToStopState[rt.ruleIndex];
			if (fStop != null && fStop.stateNumber >= 0 && fStop.stateNumber < nStates) {
				if (q.vis0[fStop.stateNumber]) {
					q.enqueue(fsn, phase);
				}
				if (q.vis1[fStop.stateNumber]) {
					q.enqueue(fsn, 1);
				}
			}
		}
		return true;
	}

	private static boolean enqueueFollows(@NotNull PhaseQueue q, @Nullable List<ATNState> follows,
										  int phase, int nStates)
	{
		if (follows == null) {
			return true;
		}
		for (int j = 0; j < follows.size(); j++) {
			int nextSn = follows.get(j).stateNumber;
			if (nextSn < 0 || nextSn >= nStates) {
				return false;
			}
			q.enqueue(nextSn, phase);
		}
		return true;
	}

	private static boolean matchesAnyAscii(@NotNull Transition tr) {
		for (int c = 0; c < 128; c++) {
			if (tr.matches(c, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Computes the conservative 128-bit ASCII first-character bitmask for rule
	 * {@code rs} into {@code firstLo[altIdx]} / {@code firstHi[altIdx]}.
	 */
	static void computeFirstMask(@NotNull ATN atn, @NotNull RuleStartState rs, int altIdx,
								 @NotNull long[] firstLo, @NotNull long[] firstHi, int nStates)
	{
		List<SimConfig> startSet = epsilonCloseSingle(atn, rs, nStates);
		if (startSet == null) {
			firstLo[altIdx] = -1L;
			firstHi[altIdx] = -1L;
			return;
		}
		long lo = 0L;
		long hi = 0L;
		for (int i = 0; i < startSet.size(); i++) {
			ATNState st = startSet.get(i).state;
			for (int j = 0, n = st.getNumberOfOptimizedTransitions(); j < n; j++) {
				Transition tr = st.getOptimizedTransition(j);
				if (tr == null || tr.epsilon) {
					continue;
				}
				for (int c = 0; c < 64; c++) {
					if (tr.matches(c, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
						lo |= 1L << c;
					}
				}
				for (int c = 64; c < 128; c++) {
					if (tr.matches(c, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
						hi |= 1L << (c - 64);
					}
				}
			}
		}
		firstLo[altIdx] = lo;
		firstHi[altIdx] = hi;
	}

	/**
	 * Returns {@code true} iff rule {@code rs} accepts exact string {@code w}.
	 */
	static boolean matchesRuleExact(@NotNull ATN atn, @NotNull RuleStartState rs,
									@NotNull String w, int nStates)
	{
		List<SimConfig> post = simulateRulePrefix(atn, rs, w, nStates);
		if (post == null) {
			return false;
		}
		for (int i = 0; i < post.size(); i++) {
			SimConfig cfg = post.get(i);
			if (cfg.state == rs.stopState && cfg.ctx.isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns {@code true} conservatively if {@code w} is a strict prefix of
	 * any string in {@code L(rs)} (any reachable non-epsilon outgoing
	 * transition exists from the post-{@code w} closed state set, or simulation
	 * hit safety bounds).
	 */
	static boolean isStrictPrefixOfRule(@NotNull ATN atn, @NotNull RuleStartState rs,
										@NotNull String w, int nStates)
	{
		List<SimConfig> post = simulateRulePrefix(atn, rs, w, nStates);
		if (post == null) {
			return true;
		}
		for (int i = 0; i < post.size(); i++) {
			ATNState st = post.get(i).state;
			for (int j = 0, n = st.getNumberOfOptimizedTransitions(); j < n; j++) {
				Transition tr = st.getOptimizedTransition(j);
				if (tr != null && !tr.epsilon) {
					return true;
				}
			}
		}
		return false;
	}

	@Nullable
	private static List<SimConfig> simulateRulePrefix(@NotNull ATN atn, @NotNull RuleStartState rs,
													  @NotNull String w, int nStates)
	{
		List<SimConfig> cur = epsilonCloseSingle(atn, rs, nStates);
		if (cur == null) {
			return null;
		}
		for (int i = 0; i < w.length(); i++) {
			cur = stepAndClose(atn, cur, w.charAt(i), nStates);
			if (cur == null || cur.isEmpty()) {
				return cur;
			}
		}
		return cur;
	}

	@Nullable
	private static List<SimConfig> epsilonCloseSingle(@NotNull ATN atn, @NotNull RuleStartState rs, int nStates) {
		List<SimConfig> seed = new ArrayList<SimConfig>(1);
		seed.add(new SimConfig(rs, PredictionContext.EMPTY_FULL, 0));
		return epsilonClose(atn, seed, nStates);
	}

	@Nullable
	private static List<SimConfig> stepAndClose(@NotNull ATN atn, @NotNull List<SimConfig> cur, int ch, int nStates) {
		List<SimConfig> next = new ArrayList<SimConfig>(cur.size());
		for (int i = 0; i < cur.size(); i++) {
			SimConfig cfg = cur.get(i);
			ATNState st = cfg.state;
			for (int j = 0, n = st.getNumberOfOptimizedTransitions(); j < n; j++) {
				Transition tr = st.getOptimizedTransition(j);
				if (tr != null && !tr.epsilon && tr.target != null
						&& tr.matches(ch, Lexer.MIN_CHAR_VALUE, Lexer.MAX_CHAR_VALUE)) {
					addUnique(next, tr.target, cfg.ctx, cfg.depth);
					if (next.size() > MAX_SIM_CONFIGS) {
						return null;
					}
				}
			}
		}
		return next.isEmpty() ? next : epsilonClose(atn, next, nStates);
	}

	@Nullable
	private static List<SimConfig> epsilonClose(@NotNull ATN atn, @NotNull List<SimConfig> worklist, int nStates) {
		for (int head = 0; head < worklist.size(); head++) {
			SimConfig cfg = worklist.get(head);
			ATNState st = cfg.state;
			if (st.stateType == ATNState.RULE_STOP) {
				PredictionContext ctx = cfg.ctx;
				if (!ctx.isEmpty()) {
					int nextDepth = cfg.depth > 0 ? cfg.depth - 1 : 0;
					for (int i = 0, n = ctx.size(); i < n; i++) {
						int retSn = ctx.getReturnState(i);
						if (retSn == PredictionContext.EMPTY_FULL_STATE_KEY) {
							continue;
						}
						if (retSn < 0 || retSn >= nStates || atn.states.get(retSn) == null) {
							return null;
						}
						addUnique(worklist, atn.states.get(retSn), ctx.getParent(i), nextDepth);
						if (worklist.size() > MAX_SIM_CONFIGS) {
							return null;
						}
					}
				}
				continue;
			}
			for (int i = 0, n = st.getNumberOfOptimizedTransitions(); i < n; i++) {
				Transition tr = st.getOptimizedTransition(i);
				if (tr == null || !tr.epsilon || tr.target == null) {
					continue;
				}
				if (tr.serializationType == Transition.RULE) {
					RuleTransition rt = (RuleTransition) tr;
					if (cfg.depth >= MAX_RULE_CALL_DEPTH || rt.followState == null) {
						return null;
					}
					addUnique(worklist, rt.target, cfg.ctx.getChild(rt.followState.stateNumber), cfg.depth + 1);
				}
				else {
					addUnique(worklist, tr.target, cfg.ctx, cfg.depth);
				}
				if (worklist.size() > MAX_SIM_CONFIGS) {
					return null;
				}
			}
		}
		return worklist;
	}

	private static void addUnique(@NotNull List<SimConfig> list, @NotNull ATNState state,
								  @NotNull PredictionContext ctx, int depth)
	{
		for (int i = 0, n = list.size(); i < n; i++) {
			SimConfig existing = list.get(i);
			if (existing.state == state && existing.ctx.equals(ctx)) {
				return;
			}
		}
		list.add(new SimConfig(state, ctx, depth));
	}

	private static final class PhaseQueue {
		final boolean[] vis0;
		final boolean[] vis1;
		private int[] buf = new int[64];
		private int head;
		private int tail;

		PhaseQueue(int nStates) {
			this.vis0 = new boolean[nStates];
			this.vis1 = new boolean[nStates];
		}

		void enqueue(int sn, int phase) {
			boolean[] vis = phase == 0 ? vis0 : vis1;
			if (!vis[sn]) {
				vis[sn] = true;
				if (tail == buf.length) {
					buf = Arrays.copyOf(buf, buf.length << 1);
				}
				buf[tail++] = (phase << 30) | sn;
			}
		}

		boolean isEmpty() {
			return head >= tail;
		}

		int poll() {
			return buf[head++];
		}
	}

	private static final class SimConfig {
		final ATNState state;
		final PredictionContext ctx;
		final int depth;

		SimConfig(@NotNull ATNState state, @NotNull PredictionContext ctx, int depth) {
			this.state = state;
			this.ctx = ctx;
			this.depth = depth;
		}
	}
}
