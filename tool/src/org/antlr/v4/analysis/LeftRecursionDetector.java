/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds direct and indirect left-recursion cycles in a grammar ATN.
 */
public class LeftRecursionDetector {
	/**
	 * Grammar whose rule call graph is searched for left recursion.
	 */
	Grammar g;
	/**
	 * ATN used to follow rule transitions.
	 */
	public ATN atn;

	/** Holds a list of cycles (sets of rule names). */
	public List<Set<Rule>> listOfRecursiveCycles = new ArrayList<Set<Rule>>();

	/** Which rule start states have we visited while looking for a single
	 * 	left-recursion check?
	 */
	Set<RuleStartState> rulesVisitedPerRuleCheck = new HashSet<RuleStartState>();

	/**
	 * Creates a left recursion detector from {@code g}, {@code atn}.
	 *
	 * @param g grammar being processed
	 * @param atn the ATN
	 */
	public LeftRecursionDetector(Grammar g, ATN atn) {
		this.g = g;
		this.atn = atn;
	}

	/**
	 * Walk state used to distinguish a re-entered rule from a different call stack.
	 */
	static final class StampContext {
		/**
		 * State stamp of this stamp context.
		 */
		final int[] stateStamp;
		/**
		 * Whether rule active is enabled.
		 */
		final boolean[] ruleActive;
		/**
		 * Stamp of this stamp context.
		 */
		int stamp;
		/**
		 * Whether wrapped is enabled.
		 */
		boolean wrapped;

		/**
		 * Creates a stamp context from {@code stateCount}, {@code ruleCount}.
		 *
		 * @param stateCount the state count
		 * @param ruleCount the rule count
		 */
		StampContext(int stateCount, int ruleCount) {
			this.stateStamp = new int[stateCount];
			this.ruleActive = new boolean[ruleCount];
		}

		/**
		 * Computes the next top level stamp.
		 *
		 * @return the resulting {@code int}
		 */
		int nextTopLevelStamp() {
			if (wrapped || ++stamp == 0) {
				Arrays.fill(stateStamp, 0);
				wrapped = false;
				stamp = 1;
			}
			return stamp;
		}

		/**
		 * Computes the next child stamp.
		 *
		 * @return the resulting {@code int}
		 */
		int nextChildStamp() {
			if (wrapped) {
				return 0;
			}
			int next = ++stamp;
			if (next == 0) {
				wrapped = true;
				return 0;
			}
			return next;
		}
	}

	/**
	 * Runs this check.
	 */
	public void check() {
		if (getClass() == LeftRecursionDetector.class
			&& atn.ruleToStartState != null
			&& atn.states != null)
		{
			checkWithStampContext(new StampContext(atn.states.size(), atn.ruleToStartState.length));
		}
		else {
			for (RuleStartState start : atn.ruleToStartState) {
				rulesVisitedPerRuleCheck.clear();
				rulesVisitedPerRuleCheck.add(start);
				check(g.getRule(start.ruleIndex), start, new HashSet<ATNState>());
			}
		}
		if ( !listOfRecursiveCycles.isEmpty() ) {
			g.tool.errMgr.leftRecursionCycles(g.fileName, listOfRecursiveCycles);
		}
	}

	/**
	 * Checks with stamp context.
	 *
	 * @param ctx the ctx
	 */
	void checkWithStampContext(StampContext ctx) {
		for (RuleStartState start : atn.ruleToStartState) {
			if (start.ruleIndex < 0 || start.ruleIndex >= ctx.ruleActive.length) {
				rulesVisitedPerRuleCheck.clear();
				rulesVisitedPerRuleCheck.add(start);
				check(g.getRule(start.ruleIndex), start, new HashSet<ATNState>());
				continue;
			}
			ctx.ruleActive[start.ruleIndex] = true;
			int rootStamp = ctx.nextTopLevelStamp();
			checkStamped(g.getRule(start.ruleIndex), start, rootStamp, ctx);
			ctx.ruleActive[start.ruleIndex] = false;
		}
	}

	private boolean checkStamped(Rule enclosingRule, ATNState s, int myStamp, StampContext ctx) {
		if (s instanceof RuleStopState) {
			return true;
		}
		int stateNum = s.stateNumber;
		if (stateNum < 0 || stateNum >= ctx.stateStamp.length || s.ruleIndex != enclosingRule.index) {
			syncRulesVisited(ctx.ruleActive);
			return check(enclosingRule, s, new HashSet<ATNState>());
		}
		if (ctx.stateStamp[stateNum] == myStamp) {
			return false;
		}
		ctx.stateStamp[stateNum] = myStamp;

		int n = s.getNumberOfTransitions();
		boolean stateReachesStopState = false;
		for (int i = 0; i < n; i++) {
			Transition t = s.transition(i);
			if (t instanceof RuleTransition) {
				RuleTransition rt = (RuleTransition) t;
				int targetRuleIdx = rt.ruleIndex;
				Rule r = g.getRule(targetRuleIdx);
				if (targetRuleIdx >= 0 && targetRuleIdx < ctx.ruleActive.length) {
					if (ctx.ruleActive[targetRuleIdx]) {
						addRulesToCycle(enclosingRule, r);
					}
					else {
						ctx.ruleActive[targetRuleIdx] = true;
						int childStamp = ctx.nextChildStamp();
						boolean nullable;
						if (childStamp == 0) {
							// Depth > 0 stamp rollover latched: cannot clear active outer stamps; fall back safely.
							syncRulesVisited(ctx.ruleActive);
							nullable = check(r, t.target, new HashSet<ATNState>());
						}
						else {
							nullable = checkStamped(r, t.target, childStamp, ctx);
						}
						ctx.ruleActive[targetRuleIdx] = false;
						if (nullable) {
							stateReachesStopState |= checkStamped(enclosingRule, rt.followState, myStamp, ctx);
						}
					}
				}
				else {
					syncRulesVisited(ctx.ruleActive);
					if (rulesVisitedPerRuleCheck.contains((RuleStartState) t.target)) {
						addRulesToCycle(enclosingRule, r);
					}
					else {
						rulesVisitedPerRuleCheck.add((RuleStartState) t.target);
						boolean nullable = check(r, t.target, new HashSet<ATNState>());
						rulesVisitedPerRuleCheck.remove((RuleStartState) t.target);
						if (nullable) {
							stateReachesStopState |= checkStamped(enclosingRule, rt.followState, myStamp, ctx);
						}
					}
				}
			}
			else if (t.isEpsilon()) {
				stateReachesStopState |= checkStamped(enclosingRule, t.target, myStamp, ctx);
			}
		}
		return stateReachesStopState;
	}

	private void syncRulesVisited(boolean[] ruleActive) {
		rulesVisitedPerRuleCheck.clear();
		for (int i = 0; i < ruleActive.length; i++) {
			if (ruleActive[i]) {
				rulesVisitedPerRuleCheck.add(atn.ruleToStartState[i]);
			}
		}
	}

	/** From state s, look for any transition to a rule that is currently
	 *  being traced.  When tracing r, visitedPerRuleCheck has r
	 *  initially.  If you reach a rule stop state, return but notify the
	 *  invoking rule that the called rule is nullable. This implies that
	 *  invoking rule must look at follow transition for that invoking state.
	 *
	 *  The visitedStates tracks visited states within a single rule so
	 *  we can avoid epsilon-loop-induced infinite recursion here.  Keep
	 *  filling the cycles in listOfRecursiveCycles and also, as a
	 *  side-effect, set leftRecursiveRules.
	 *
	 * @param enclosingRule rule that contains the state being checked
	 * @param s ATN state to visit
	 * @param visitedStates states already entered on this recursion check
	 * @return {@code true} when {@code s} is a rule stop or reaches one, so the called rule is nullable
	 */
	public boolean check(Rule enclosingRule, ATNState s, Set<ATNState> visitedStates) {
		if ( s instanceof RuleStopState) return true;
		if ( visitedStates.contains(s) ) return false;
		visitedStates.add(s);

		//System.out.println("visit "+s);
		int n = s.getNumberOfTransitions();
		boolean stateReachesStopState = false;
		for (int i=0; i<n; i++) {
			Transition t = s.transition(i);
			if ( t instanceof RuleTransition ) {
				RuleTransition rt = (RuleTransition) t;
				Rule r = g.getRule(rt.ruleIndex);
				if ( rulesVisitedPerRuleCheck.contains((RuleStartState)t.target) ) {
					addRulesToCycle(enclosingRule, r);
				}
				else {
					// must visit if not already visited; mark target, pop when done
					rulesVisitedPerRuleCheck.add((RuleStartState)t.target);
					// send new visitedStates set per rule invocation
					boolean nullable = check(r, t.target, new HashSet<ATNState>());
					// we're back from visiting that rule
					rulesVisitedPerRuleCheck.remove((RuleStartState)t.target);
					if ( nullable ) {
						stateReachesStopState |= check(enclosingRule, rt.followState, visitedStates);
					}
				}
			}
			else if ( t.isEpsilon() ) {
				stateReachesStopState |= check(enclosingRule, t.target, visitedStates);
			}
			// else ignore non-epsilon transitions
		}
		return stateReachesStopState;
	}

	/** enclosingRule calls targetRule. Find the cycle containing
	 *  the target and add the caller.  Find the cycle containing the caller
	 *  and add the target.  If no cycles contain either, then create a new
	 *  cycle.
	 *
	 * @param enclosingRule rule that contains the state being checked
	 * @param targetRule rule reached by a left-recursive call
	 */
	protected void addRulesToCycle(Rule enclosingRule, Rule targetRule) {
		//System.err.println("left-recursion to "+targetRule.name+" from "+enclosingRule.name);
		boolean foundCycle = false;
		for (Set<Rule> rulesInCycle : listOfRecursiveCycles) {
			// ensure both rules are in same cycle
			if (rulesInCycle.contains(targetRule)) {
				rulesInCycle.add(enclosingRule);
				foundCycle = true;
			}
			if (rulesInCycle.contains(enclosingRule)) {
				rulesInCycle.add(targetRule);
				foundCycle = true;
			}
		}
		if ( !foundCycle ) {
			Set<Rule> cycle = new OrderedHashSet<Rule>();
			cycle.add(targetRule);
			cycle.add(enclosingRule);
			listOfRecursiveCycles.add(cycle);
		}
	}
}
