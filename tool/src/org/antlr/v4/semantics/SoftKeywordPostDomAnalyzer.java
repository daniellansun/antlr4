/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Package-private deep-site discovery and context-keyed post-dominance offset
 * verifier for {@link SoftKeywordLowerer} ({@code NG2}).
 *
 * @since 4.13.2.25
 */
final class SoftKeywordPostDomAnalyzer {
	private static final int MAX_POSTDOM_VISITS = 2048;

	private SoftKeywordPostDomAnalyzer() {
	}

	static Set<SoftKeywordLowerer.SoftSite> findDeepSoftSites(DecisionState d,
															  int alt,
															  Map<ATNState, SoftKeywordLowerer.SoftSite> stateToSite)
	{
		Set<SoftKeywordLowerer.SoftSite> result = new HashSet<SoftKeywordLowerer.SoftSite>();
		BlockEndState endState = d instanceof BlockStartState ? ((BlockStartState) d).endState : null;
		Set<ATNState> seenZero = new HashSet<ATNState>();
		Set<ATNState> seenPos = new HashSet<ATNState>();
		ArrayDeque<ATNState> q = new ArrayDeque<ATNState>();
		ArrayDeque<Integer> qd = new ArrayDeque<Integer>();
		ATNState start = d.transition(alt).target;
		seenZero.add(start);
		q.add(start);
		qd.add(Integer.valueOf(0));
		while (!q.isEmpty()) {
			ATNState s = q.poll();
			int depth = qd.poll().intValue();
			if (s == endState || s instanceof RuleStopState) {
				continue;
			}
			if (s instanceof StarLoopEntryState && ((StarLoopEntryState) s).precedenceRuleDecision && s != d) {
				continue;
			}
			if (depth >= 1) {
				SoftKeywordLowerer.SoftSite site = stateToSite.get(s);
				if (site != null) {
					result.add(site);
				}
			}
			if (depth >= SoftKeywordDecisionAnalyzer.MAX_HOIST_DEPTH) {
				continue;
			}
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				int nextDepth = (t.isEpsilon() || t instanceof RuleTransition) ? depth : depth + 1;
				ATNState target = t.target;
				Set<ATNState> bucket = nextDepth == 0 ? seenZero : seenPos;
				if (bucket.add(target)) {
					q.add(target);
					qd.add(Integer.valueOf(nextDepth));
				}
				if (t instanceof RuleTransition) {
					ATNState follow = ((RuleTransition) t).followState;
					if (follow != null && depth + 1 <= SoftKeywordDecisionAnalyzer.MAX_HOIST_DEPTH && seenPos.add(follow)) {
						q.add(follow);
						qd.add(Integer.valueOf(depth + 1));
					}
				}
			}
		}
		return result;
	}

	/**
	 * Verifies whether {@code targetState} post-dominates arm {@code alt} of
	 * {@code d} at a unique constant token offset {@code >= 1} with zero
	 * intervening user {@link ActionTransition}s and zero bypassing paths, keying
	 * memoization by {@code (ATNState, returnState)}.
	 *
	 * @return unique constant token offset ({@code >= 1}), or {@code -1} if unhoistable
	 */
	static int computePostDominatedOffset(ATN atn, DecisionState d, int alt, ATNState targetState) {
		BlockEndState endState = d instanceof BlockStartState ? ((BlockStartState) d).endState : null;
		int requiredOffset = -1;
		int visits = 0;
		Map<PostDomKey, Integer> seenOffset = new HashMap<PostDomKey, Integer>();
		ArrayList<ATNState> stackS = new ArrayList<ATNState>(32);
		ArrayList<Integer> stackD = new ArrayList<Integer>(32);
		ArrayList<ATNState> stackRet = new ArrayList<ATNState>(32);
		ATNState root = d.transition(alt).target;
		stackS.add(root);
		stackD.add(Integer.valueOf(0));
		stackRet.add(null);

		while (!stackS.isEmpty()) {
			if (++visits > MAX_POSTDOM_VISITS) {
				return -1;
			}
			int top = stackS.size() - 1;
			ATNState s = stackS.remove(top);
			int depth = stackD.remove(top).intValue();
			ATNState ret = stackRet.remove(top);
			if (s == targetState) {
				if (depth < 1) {
					return -1;
				}
				if (requiredOffset == -1) {
					requiredOffset = depth;
				}
				else if (requiredOffset != depth) {
					return -1;
				}
				continue;
			}
			if (depth > SoftKeywordDecisionAnalyzer.MAX_HOIST_DEPTH || s == endState) {
				return -1;
			}
			if (s instanceof RuleStopState) {
				if (ret == null) {
					return -1;
				}
				stackS.add(ret);
				stackD.add(Integer.valueOf(depth));
				stackRet.add(null);
				continue;
			}
			PostDomKey key = new PostDomKey(s, ret);
			Integer prev = seenOffset.get(key);
			if (prev != null) {
				if (prev.intValue() != depth) {
					return -1;
				}
				continue;
			}
			seenOffset.put(key, Integer.valueOf(depth));
			int n = s.getNumberOfTransitions();
			if (n == 0) {
				return -1;
			}
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof ActionTransition) {
					if (isSyntheticLeftRecPreambleAction(atn, s, t)) {
						stackS.add(t.target);
						stackD.add(Integer.valueOf(depth));
						stackRet.add(ret);
						continue;
					}
					return -1;
				}
				if (t instanceof RuleTransition) {
					if (ret != null) {
						return -1;
					}
					RuleTransition rt = (RuleTransition) t;
					stackS.add(rt.target);
					stackD.add(Integer.valueOf(depth));
					stackRet.add(rt.followState);
				}
				else if (t.isEpsilon()) {
					stackS.add(t.target);
					stackD.add(Integer.valueOf(depth));
					stackRet.add(ret);
				}
				else {
					stackS.add(t.target);
					stackD.add(Integer.valueOf(depth + 1));
					stackRet.add(ret);
				}
			}
		}
		return requiredOffset;
	}

	/**
	 * Matches strictly the single synthetic empty {@code {}} preamble action
	 * emitted by {@code LeftRecursiveRules.stg} at the entry of a precedence
	 * rule's primary block (both single- and multi-primary-alt forms).
	 */
	static boolean isSyntheticLeftRecPreambleAction(ATN atn, ATNState state, Transition tr) {
		if (!(tr instanceof ActionTransition) || atn == null || state == null) {
			return false;
		}
		ActionTransition at = (ActionTransition) tr;
		if (at.actionIndex != -1 || at.isCtxDependent) {
			return false;
		}
		int r = state.ruleIndex;
		if (r < 0 || atn.ruleToStartState == null || r >= atn.ruleToStartState.length) {
			return false;
		}
		RuleStartState rs = atn.ruleToStartState[r];
		if (rs == null || !rs.isPrecedenceRule || rs.getNumberOfTransitions() == 0) {
			return false;
		}
		ATNState entry = rs.transition(0).target;
		if (entry == null) {
			return false;
		}
		if (entry instanceof BlockStartState) {
			return entry.getNumberOfTransitions() > 0 && entry.transition(0).target == state;
		}
		return entry == state;
	}

	private static final class PostDomKey {
		final ATNState state;
		final ATNState ret;

		PostDomKey(ATNState state, ATNState ret) {
			this.state = state;
			this.ret = ret;
		}

		@Override
		public int hashCode() {
			return 31 * System.identityHashCode(state) + System.identityHashCode(ret);
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof PostDomKey)) {
				return false;
			}
			PostDomKey other = (PostDomKey) o;
			return this.state == other.state && this.ret == other.ret;
		}
	}
}
