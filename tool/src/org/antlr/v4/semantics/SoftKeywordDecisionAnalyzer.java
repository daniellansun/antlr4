/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private inter-procedural ATN competition analyzer for
 * {@link SoftKeywordLowerer}.
 *
 * <p>Tracks bounded call-return frames so {@link RuleStopState} returns stay
 * context-sensitive inside called subrules, avoids token-set truncation via
 * exact {@link IntervalSet} intersections, ignores synthetic left-recursive
 * precedence loop re-entries, and excludes self-identical soft-keyword sites
 * from false self-competition.</p>
 *
 * @since 4.13.2.25
 */
final class SoftKeywordDecisionAnalyzer {
	static final int MAX_HOIST_DEPTH = 16;
	private static final int MAX_PRODUCT_STATES = 512;

	private SoftKeywordDecisionAnalyzer() {
	}

	static List<List<RuleTransition>> buildRuleCallers(ATN atn) {
		int numRules = atn.ruleToStartState.length;
		List<List<RuleTransition>> callers = new ArrayList<List<RuleTransition>>(numRules);
		for (int i = 0; i < numRules; i++) {
			callers.add(null);
		}
		for (ATNState s : atn.states) {
			if (s == null) {
				continue;
			}
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					int idx = rt.ruleIndex;
					if (idx >= 0 && idx < numRules) {
						List<RuleTransition> list = callers.get(idx);
						if (list == null) {
							list = new ArrayList<RuleTransition>(4);
							callers.set(idx, list);
						}
						list.add(rt);
					}
				}
			}
		}
		return callers;
	}

	static ArmInfo analyzeArmK1(ATN atn,
								ATNState armStart,
								Map<ATNState, SoftKeywordLowerer.SoftSite> stateToSite,
								List<List<RuleTransition>> ruleCallers)
	{
		ArmInfo info = new ArmInfo();
		Set<StateFrame> visited = new HashSet<StateFrame>();
		ArrayDeque<StateFrame> work = new ArrayDeque<StateFrame>();
		StateFrame root = new StateFrame(armStart, null);
		visited.add(root);
		work.add(root);
		while (!work.isEmpty()) {
			StateFrame cur = work.poll();
			ATNState s = cur.state;
			CallFrame frame = cur.frame;
			SoftKeywordLowerer.SoftSite site = stateToSite.get(s);
			if (site != null) {
				info.k1Sites.add(site);
			}
			if (s instanceof RuleStopState) {
				if (frame != null) {
					if (frame.returnState != null) {
						StateFrame next = new StateFrame(frame.returnState, frame.parent);
						if (visited.add(next)) {
							work.add(next);
						}
					}
				}
				else {
					// Exited the decision's own enclosing rule: consult callers of that enclosing rule.
					List<RuleTransition> callers = s.ruleIndex >= 0 && s.ruleIndex < ruleCallers.size()
						? ruleCallers.get(s.ruleIndex)
						: null;
					if (callers == null || callers.isEmpty()) {
						info.firstTokens.add(Token.EOF);
					}
					else {
						for (RuleTransition rt : callers) {
							if (rt.followState != null) {
								StateFrame next = new StateFrame(rt.followState, null);
								if (visited.add(next)) {
									work.add(next);
								}
							}
						}
					}
				}
				continue;
			}
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					CallFrame pushed = pushFrame(frame, rt.followState);
					if (pushed != null) {
						StateFrame next = new StateFrame(rt.target, pushed);
						if (visited.add(next)) {
							work.add(next);
						}
					}
				}
				else if (t.isEpsilon()) {
					StateFrame next = new StateFrame(t.target, frame);
					if (visited.add(next)) {
						work.add(next);
					}
				}
				else {
					addTransitionTokens(atn, t, info.firstTokens);
				}
			}
		}
		return info;
	}

	static boolean otherArmMatchesToken(ArmInfo[] arms, int excludeAlt, int ttype) {
		for (int b = 0; b < arms.length; b++) {
			if (b != excludeAlt && arms[b].firstTokens.contains(ttype)) {
				return true;
			}
		}
		return false;
	}

	static boolean overlapsAnyOtherArm(ArmInfo[] arms, int alt) {
		IntervalSet aSet = arms[alt].firstTokens;
		for (int b = 0; b < arms.length; b++) {
			if (b != alt && !aSet.and(arms[b].firstTokens).isNil()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Bounded synchronized product BFS checking whether any competing arm
	 * {@code b != alt} of {@code d} can match a common token prefix followed by
	 * {@code site.tokenType} at the same token offset where arm {@code alt}
	 * reaches {@code site.atnState}.
	 */
	static boolean competesAtDepthGe2(ATN atn,
									  DecisionState d,
									  int alt,
									  ArmInfo[] arms,
									  SoftKeywordLowerer.SoftSite site)
	{
		if (d instanceof StarLoopEntryState && ((StarLoopEntryState) d).precedenceRuleDecision) {
			// Synthetic left-recursive precedence loops delegate alt disambiguation to their inner BlockStartState.
			return false;
		}
		int nAlts = d.getNumberOfTransitions();
		for (int b = 0; b < nAlts; b++) {
			if (b == alt || arms[alt].firstTokens.and(arms[b].firstTokens).isNil()) {
				continue;
			}
			if (armsSharePrefixToSite(atn, d.transition(alt).target, d.transition(b).target, site)) {
				return true;
			}
		}
		return false;
	}

	private static boolean armsSharePrefixToSite(ATN atn,
												 ATNState startA,
												 ATNState startB,
												 SoftKeywordLowerer.SoftSite site)
	{
		Set<StateFrame> frontierA = epsilonReachable(startA, null);
		Set<StateFrame> frontierB = epsilonReachable(startB, null);
		int visitedPairs = 0;
		for (int depth = 1; depth <= MAX_HOIST_DEPTH; depth++) {
			Map<StateFrame, IntervalSet> edgesA = collectTokenEdges(atn, frontierA);
			Map<StateFrame, IntervalSet> edgesB = collectTokenEdges(atn, frontierB);
			Set<StateFrame> mergedA = new HashSet<StateFrame>();
			Set<StateFrame> mergedB = new HashSet<StateFrame>();
			for (Map.Entry<StateFrame, IntervalSet> ea : edgesA.entrySet()) {
				IntervalSet setA = ea.getValue();
				for (Map.Entry<StateFrame, IntervalSet> eb : edgesB.entrySet()) {
					if (setA.and(eb.getValue()).isNil()) {
						continue;
					}
					if (mergedA.size() < MAX_PRODUCT_STATES) {
						StateFrame da = ea.getKey();
						mergedA.addAll(epsilonReachable(da.state, da.frame));
					}
					if (mergedB.size() < MAX_PRODUCT_STATES) {
						StateFrame db = eb.getKey();
						mergedB.addAll(epsilonReachable(db.state, db.frame));
					}
					if (++visitedPairs >= MAX_PRODUCT_STATES) {
						return true;
					}
				}
			}
			if (mergedA.isEmpty() || mergedB.isEmpty()) {
				return false;
			}
			if (containsState(mergedA, site.atnState) && anyCompetingStateMatchesToken(atn, mergedB, site)) {
				return true;
			}
			frontierA = mergedA;
			frontierB = mergedB;
		}
		return false;
	}

	/**
	 * Context-sensitive epsilon closure that returns across {@link RuleStopState}
	 * strictly via active {@link CallFrame} return pointers (never leaking into
	 * unrelated callers) and skips synthetic left-recursive precedence loops.
	 */
	private static Set<StateFrame> epsilonReachable(ATNState start, CallFrame initialFrame) {
		Set<StateFrame> visited = new HashSet<StateFrame>();
		ArrayDeque<StateFrame> work = new ArrayDeque<StateFrame>();
		StateFrame root = new StateFrame(start, initialFrame);
		visited.add(root);
		work.add(root);
		while (!work.isEmpty() && visited.size() < MAX_PRODUCT_STATES) {
			StateFrame cur = work.poll();
			ATNState s = cur.state;
			CallFrame frame = cur.frame;
			if (s instanceof RuleStopState) {
				if (frame != null && frame.returnState != null) {
					StateFrame ret = new StateFrame(frame.returnState, frame.parent);
					if (visited.add(ret)) {
						work.add(ret);
					}
				}
				continue;
			}
			if (s instanceof StarLoopEntryState && ((StarLoopEntryState) s).precedenceRuleDecision) {
				// Follow only the non-loop exit transition of synthetic left-recursive precedence loops.
				int n = s.getNumberOfTransitions();
				if (n >= 2) {
					Transition exitT = s.transition(n - 1);
					if (exitT.isEpsilon()) {
						StateFrame next = new StateFrame(exitT.target, frame);
						if (visited.add(next)) {
							work.add(next);
						}
					}
				}
				continue;
			}
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					CallFrame pushed = pushFrame(frame, rt.followState);
					if (pushed != null) {
						StateFrame next = new StateFrame(rt.target, pushed);
						if (visited.add(next)) {
							work.add(next);
						}
					}
				}
				else if (t.isEpsilon()) {
					StateFrame next = new StateFrame(t.target, frame);
					if (visited.add(next)) {
						work.add(next);
					}
				}
			}
		}
		return visited;
	}

	private static Map<StateFrame, IntervalSet> collectTokenEdges(ATN atn, Set<StateFrame> states) {
		Map<StateFrame, IntervalSet> edges = new LinkedHashMap<StateFrame, IntervalSet>();
		for (StateFrame sf : states) {
			ATNState s = sf.state;
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t.isEpsilon() || t instanceof RuleTransition) {
					continue;
				}
				StateFrame dest = new StateFrame(t.target, sf.frame);
				IntervalSet set = edges.get(dest);
				if (set == null) {
					set = new IntervalSet();
					edges.put(dest, set);
				}
				addTransitionTokens(atn, t, set);
			}
		}
		return edges;
	}

	private static boolean containsState(Set<StateFrame> frames, ATNState target) {
		for (StateFrame sf : frames) {
			if (sf.state == target) {
				return true;
			}
		}
		return false;
	}

	private static boolean anyCompetingStateMatchesToken(ATN atn,
														 Set<StateFrame> states,
														 SoftKeywordLowerer.SoftSite site)
	{
		IntervalSet scratch = new IntervalSet();
		for (StateFrame sf : states) {
			ATNState s = sf.state;
			// Exclude self-identical soft-keyword site (same ATN state does not compete with itself).
			if (s == site.atnState) {
				continue;
			}
			int n = s.getNumberOfTransitions();
			for (int i = 0; i < n; i++) {
				Transition t = s.transition(i);
				if (t.isEpsilon() || t instanceof RuleTransition) {
					continue;
				}
				scratch.clear();
				addTransitionTokens(atn, t, scratch);
				if (scratch.contains(site.tokenType)) {
					return true;
				}
			}
		}
		return false;
	}

	private static void addTransitionTokens(ATN atn, Transition t, IntervalSet out) {
		if (t instanceof AtomTransition) {
			out.add(((AtomTransition) t).label);
		}
		else if (t instanceof NotSetTransition) {
			IntervalSet label = ((NotSetTransition) t).set;
			IntervalSet comp = label != null
				? label.complement(IntervalSet.of(Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType))
				: IntervalSet.of(Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType);
			out.addAll(comp);
		}
		else if (t instanceof SetTransition) {
			IntervalSet label = ((SetTransition) t).set;
			if (label != null) {
				out.addAll(label);
			}
		}
		else if (t instanceof WildcardTransition) {
			out.add(Token.MIN_USER_TOKEN_TYPE, atn.maxTokenType);
		}
	}

	private static CallFrame pushFrame(CallFrame parent, ATNState returnState) {
		if (parent != null && parent.depth >= MAX_HOIST_DEPTH) {
			return null;
		}
		for (CallFrame f = parent; f != null; f = f.parent) {
			if (f.returnState == returnState) {
				return null;
			}
		}
		return new CallFrame(returnState, parent);
	}

	static final class ArmInfo {
		final Set<SoftKeywordLowerer.SoftSite> k1Sites = new HashSet<SoftKeywordLowerer.SoftSite>(4);
		final IntervalSet firstTokens = new IntervalSet();
	}

	private static final class CallFrame {
		final ATNState returnState;
		final CallFrame parent;
		final int depth;
		final int hash;

		CallFrame(ATNState returnState, CallFrame parent) {
			this.returnState = returnState;
			this.parent = parent;
			this.depth = parent == null ? 1 : parent.depth + 1;
			this.hash = 31 * System.identityHashCode(returnState) + (parent != null ? parent.hash : 0);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof CallFrame)) {
				return false;
			}
			CallFrame a = this;
			CallFrame b = (CallFrame) o;
			if (a.hash != b.hash || a.depth != b.depth) {
				return false;
			}
			while (a != null && b != null) {
				if (a.returnState != b.returnState) {
					return false;
				}
				a = a.parent;
				b = b.parent;
			}
			return a == b;
		}
	}

	private static final class StateFrame {
		final ATNState state;
		final CallFrame frame;
		final int hash;

		StateFrame(ATNState state, CallFrame frame) {
			this.state = state;
			this.frame = frame;
			this.hash = 31 * System.identityHashCode(state) + (frame != null ? frame.hash : 0);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) {
				return true;
			}
			if (!(o instanceof StateFrame)) {
				return false;
			}
			StateFrame other = (StateFrame) o;
			if (this.state != other.state) {
				return false;
			}
			return this.frame == other.frame || (this.frame != null && this.frame.equals(other.frame));
		}
	}
}
