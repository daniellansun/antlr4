/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Package-private post-deserialization ATN graph transformer, optimizer,
 * tail-call classifier, and transition freezer extracted from
 * {@link ATNDeserializer}.
 */
final class ATNDeserializationOptimizer {
	private static final int MAX_OPTIMIZATION_PASSES = 64;
	private static final int MAX_COMBINED_EPSILON_TRANSITIONS = 1024;

	private ATNDeserializationOptimizer() {
	}

	static void generateRuleBypassTransitions(@NotNull ATN atn) {
		atn.ruleToTokenType = new int[atn.ruleToStartState.length];
		for (int i = 0; i < atn.ruleToStartState.length; i++) {
			atn.ruleToTokenType[i] = atn.maxTokenType + i + 1;
		}

		for (int i = 0; i < atn.ruleToStartState.length; i++) {
			BasicBlockStartState bypassStart = new BasicBlockStartState();
			bypassStart.ruleIndex = i;
			atn.addState(bypassStart);

			BlockEndState bypassStop = new BlockEndState();
			bypassStop.ruleIndex = i;
			atn.addState(bypassStop);

			bypassStart.endState = bypassStop;
			atn.defineDecisionState(bypassStart);

			bypassStop.startState = bypassStart;

			ATNState endState;
			Transition excludeTransition = null;
			if (atn.ruleToStartState[i].isPrecedenceRule) {
				// wrap from the beginning of the rule to the StarLoopEntryState
				endState = null;
				for (ATNState state : atn.states) {
					if (state == null || state.ruleIndex != i) {
						continue;
					}
					if (!(state instanceof StarLoopEntryState)) {
						continue;
					}
					ATNState maybeLoopEndState = state.transition(state.getNumberOfTransitions() - 1).target;
					if (!(maybeLoopEndState instanceof LoopEndState)) {
						continue;
					}
					if (maybeLoopEndState.epsilonOnlyTransitions && maybeLoopEndState.transition(0).target instanceof RuleStopState) {
						endState = state;
						break;
					}
				}
				if (endState == null) {
					throw new UnsupportedOperationException("Couldn't identify final state of the precedence rule prefix section.");
				}
				excludeTransition = ((StarLoopEntryState) endState).loopBackState.transition(0);
			}
			else {
				endState = atn.ruleToStopState[i];
			}

			// all non-excluded transitions that currently target end state need to target blockEnd instead
			for (ATNState state : atn.states) {
				if (state == null) {
					continue;
				}
				for (Transition transition : state.transitions) {
					if (transition == excludeTransition) {
						continue;
					}
					if (transition.target == endState) {
						transition.target = bypassStop;
					}
				}
			}

			// all transitions leaving the rule start state need to leave blockStart instead
			while (atn.ruleToStartState[i].getNumberOfTransitions() > 0) {
				Transition transition = atn.ruleToStartState[i].removeTransition(atn.ruleToStartState[i].getNumberOfTransitions() - 1);
				bypassStart.addTransition(transition);
			}

			// link the new states
			atn.ruleToStartState[i].addTransition(new EpsilonTransition(bypassStart));
			bypassStop.addTransition(new EpsilonTransition(endState));

			ATNState matchState = new BasicState();
			atn.addState(matchState);
			matchState.addTransition(new AtomTransition(bypassStop, atn.ruleToTokenType[i]));
			bypassStart.addTransition(new EpsilonTransition(matchState));
		}
	}

	static void optimize(@NotNull ATN atn) {
		boolean converged = false;
		for (int pass = 0; pass < MAX_OPTIMIZATION_PASSES; pass++) {
			int optimizationCount = 0;
			optimizationCount += inlineSetRules(atn);
			optimizationCount += combineChainedEpsilons(atn);
			boolean preserveOrder = atn.grammarType == ATNType.LEXER;
			optimizationCount += optimizeSets(atn, preserveOrder);
			if (optimizationCount == 0) {
				converged = true;
				break;
			}
		}
		if (!converged) {
			throw new IllegalStateException(
				"ATN optimization did not converge within " + MAX_OPTIMIZATION_PASSES + " passes.");
		}
	}

	static void freezeAndFinalize(@NotNull ATN atn) {
		// PERF: Freeze optimized transition lists into arrays and mark all
		// SetTransition IntervalSets read-only so IntervalSet.fastBits O(1)
		// bitmask lookup is active on prediction hot paths.
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState state = atn.states.get(i);
			if (state != null) {
				state.freezeOptimizedTransitions();
				Transition[] frozen = state.frozenOptimizedTransitions();
				for (int j = 0; j < frozen.length; j++) {
					Transition t = frozen[j];
					if (t instanceof SetTransition) {
						((SetTransition) t).set.setReadonly(true);
					}
				}
			}
		}
		atn.freezeStatesSnapshot();
		atn.buildAndPublishStaticSummary();
	}

	private static void replaceOptimizedTransitions(ATNState state, List<Transition> optimizedTransitions) {
		if (state.isOptimized()) {
			while (state.getNumberOfOptimizedTransitions() > 0) {
				state.removeOptimizedTransition(state.getNumberOfOptimizedTransitions() - 1);
			}
		}
		for (int i = 0, n = optimizedTransitions.size(); i < n; i++) {
			state.addOptimizedTransition(optimizedTransitions.get(i));
		}
	}

	private static int inlineSetRules(ATN atn) {
		int inlinedCalls = 0;
		final int maxSteps = atn.states.size();

		Transition[] ruleToInlineTransition = new Transition[atn.ruleToStartState.length];
		for (int i = 0; i < atn.ruleToStartState.length; i++) {
			RuleStartState startState = atn.ruleToStartState[i];
			ATNState middleState = startState;
			int steps = 0;
			while (middleState != null
				&& middleState.onlyHasEpsilonTransitions()
				&& middleState.getNumberOfOptimizedTransitions() == 1
				&& middleState.getOptimizedTransition(0).getSerializationType() == Transition.EPSILON
				&& ++steps <= maxSteps)
			{
				middleState = middleState.getOptimizedTransition(0).target;
			}

			if (middleState == null || steps > maxSteps || middleState.getNumberOfOptimizedTransitions() != 1) {
				continue;
			}

			Transition matchTransition = middleState.getOptimizedTransition(0);
			ATNState matchTarget = matchTransition.target;
			if (matchTransition.isEpsilon()
				|| !matchTarget.onlyHasEpsilonTransitions()
				|| matchTarget.getNumberOfOptimizedTransitions() != 1
				|| !(matchTarget.getOptimizedTransition(0).target instanceof RuleStopState))
			{
				continue;
			}

			switch (matchTransition.getSerializationType()) {
			case Transition.ATOM:
			case Transition.RANGE:
			case Transition.SET:
				ruleToInlineTransition[i] = matchTransition;
				break;

			case Transition.NOT_SET:
			case Transition.WILDCARD:
				// not implemented yet
				continue;

			default:
				continue;
			}
		}

		for (int stateNumber = 0; stateNumber < atn.states.size(); stateNumber++) {
			ATNState state = atn.states.get(stateNumber);
			if (state == null || state.ruleIndex < 0) {
				continue;
			}

			List<Transition> optimizedTransitions = null;
			for (int i = 0; i < state.getNumberOfOptimizedTransitions(); i++) {
				Transition transition = state.getOptimizedTransition(i);
				if (!(transition instanceof RuleTransition)) {
					if (optimizedTransitions != null) {
						optimizedTransitions.add(transition);
					}
					continue;
				}

				RuleTransition ruleTransition = (RuleTransition) transition;
				Transition effective = ruleToInlineTransition[ruleTransition.target.ruleIndex];
				if (effective == null) {
					if (optimizedTransitions != null) {
						optimizedTransitions.add(transition);
					}
					continue;
				}

				if (optimizedTransitions == null) {
					optimizedTransitions = new ArrayList<>();
					for (int j = 0; j < i; j++) {
						optimizedTransitions.add(state.getOptimizedTransition(j));
					}
				}

				inlinedCalls++;
				ATNState target = ruleTransition.followState;
				ATNState intermediateState = new BasicState();
				intermediateState.setRuleIndex(target.ruleIndex);
				atn.addState(intermediateState);
				optimizedTransitions.add(new EpsilonTransition(intermediateState));

				switch (effective.getSerializationType()) {
				case Transition.ATOM:
					intermediateState.addTransition(new AtomTransition(target, ((AtomTransition) effective).label));
					break;

				case Transition.RANGE:
					intermediateState.addTransition(new RangeTransition(target, ((RangeTransition) effective).from, ((RangeTransition) effective).to));
					break;

				case Transition.SET:
					intermediateState.addTransition(new SetTransition(target, effective.label()));
					break;

				default:
					throw new UnsupportedOperationException();
				}
			}

			if (optimizedTransitions != null) {
				replaceOptimizedTransitions(state, optimizedTransitions);
			}
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + inlinedCalls + " rule invocations by inlining sets.");
		}

		return inlinedCalls;
	}

	private static int combineChainedEpsilons(ATN atn) {
		int removedEdges = 0;
		BitSet seenTargets = null;

		for (ATNState state : atn.states) {
			if (state == null || !state.onlyHasEpsilonTransitions() || state instanceof RuleStopState) {
				continue;
			}
			final int origCount = state.getNumberOfOptimizedTransitions();

			List<Transition> optimizedTransitions = null;
			nextTransition:
			for (int i = 0; i < origCount; i++) {
				Transition transition = state.getOptimizedTransition(i);
				ATNState intermediate = transition.target;
				if (transition.getSerializationType() != Transition.EPSILON
					|| ((EpsilonTransition) transition).outermostPrecedenceReturn() != -1
					|| intermediate == state
					|| intermediate.getStateType() != ATNState.BASIC
					|| !intermediate.onlyHasEpsilonTransitions())
				{
					if (optimizedTransitions != null) {
						addDeduplicatedTransition(optimizedTransitions, transition, seenTargets);
					}
					continue nextTransition;
				}

				final int interCount = intermediate.getNumberOfOptimizedTransitions();
				for (int j = 0; j < interCount; j++) {
					Transition nextTrans = intermediate.getOptimizedTransition(j);
					if (nextTrans.getSerializationType() != Transition.EPSILON
						|| ((EpsilonTransition) nextTrans).outermostPrecedenceReturn() != -1
						|| nextTrans.target == intermediate
						|| nextTrans.target == state)
					{
						if (optimizedTransitions != null) {
							addDeduplicatedTransition(optimizedTransitions, transition, seenTargets);
						}
						continue nextTransition;
					}
				}

				int projected = (optimizedTransitions != null ? optimizedTransitions.size() : i)
					+ interCount + (origCount - i - 1);
				if (projected > MAX_COMBINED_EPSILON_TRANSITIONS) {
					throw new IllegalStateException(
						"Chained epsilon fan-out at ATN state " + state.stateNumber
							+ " exceeds limit of " + MAX_COMBINED_EPSILON_TRANSITIONS + " transitions.");
				}

				removedEdges++;
				if (optimizedTransitions == null) {
					optimizedTransitions = new ArrayList<>();
					if (seenTargets == null) {
						seenTargets = new BitSet(atn.states.size());
					}
					else {
						seenTargets.clear();
					}
					if (state.stateNumber >= 0) {
						seenTargets.set(state.stateNumber);
					}
					for (int j = 0; j < i; j++) {
						addDeduplicatedTransition(optimizedTransitions, state.getOptimizedTransition(j), seenTargets);
					}
				}

				for (int j = 0; j < interCount; j++) {
					ATNState target = intermediate.getOptimizedTransition(j).target;
					if (target == state) {
						continue;
					}
					int tsn = target.stateNumber;
					if (tsn >= 0) {
						if (seenTargets.get(tsn)) {
							continue;
						}
						seenTargets.set(tsn);
					}
					optimizedTransitions.add(new EpsilonTransition(target));
				}
			}

			if (optimizedTransitions != null) {
				replaceOptimizedTransitions(state, optimizedTransitions);
			}
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + removedEdges + " transitions by combining chained epsilon transitions.");
		}

		return removedEdges;
	}

	private static void addDeduplicatedTransition(List<Transition> dest, Transition transition, BitSet seenTargets) {
		if (transition.getSerializationType() == Transition.EPSILON
			&& ((EpsilonTransition) transition).outermostPrecedenceReturn() == -1
			&& transition.target != null
			&& transition.target.stateNumber >= 0) {
			int tsn = transition.target.stateNumber;
			if (seenTargets.get(tsn)) {
				return;
			}
			seenTargets.set(tsn);
		}
		dest.add(transition);
	}

	private static int optimizeSets(ATN atn, boolean preserveOrder) {
		if (preserveOrder) {
			// this optimization currently doesn't preserve edge order.
			return 0;
		}

		int removedPaths = 0;
		List<DecisionState> decisions = atn.decisionToState;
		for (DecisionState decision : decisions) {
			IntervalSet setTransitions = new IntervalSet();
			for (int i = 0; i < decision.getNumberOfOptimizedTransitions(); i++) {
				Transition epsTransition = decision.getOptimizedTransition(i);
				if (!(epsTransition instanceof EpsilonTransition)) {
					continue;
				}
				if (epsTransition.target.getNumberOfOptimizedTransitions() != 1) {
					continue;
				}
				Transition transition = epsTransition.target.getOptimizedTransition(0);
				if (!(transition.target instanceof BlockEndState)) {
					continue;
				}
				if (transition instanceof NotSetTransition) {
					// TODO: not yet implemented
					continue;
				}
				if (transition instanceof AtomTransition
					|| transition instanceof RangeTransition
					|| transition instanceof SetTransition)
				{
					setTransitions.add(i);
				}
			}

			if (setTransitions.size() <= 1) {
				continue;
			}

			List<Transition> optimizedTransitions = new ArrayList<>();
			for (int i = 0; i < decision.getNumberOfOptimizedTransitions(); i++) {
				if (!setTransitions.contains(i)) {
					optimizedTransitions.add(decision.getOptimizedTransition(i));
				}
			}

			ATNState blockEndState = decision.getOptimizedTransition(setTransitions.getMinElement()).target.getOptimizedTransition(0).target;
			IntervalSet matchSet = new IntervalSet();
			for (int i = 0; i < setTransitions.getIntervals().size(); i++) {
				Interval interval = setTransitions.getIntervals().get(i);
				for (int j = interval.a; j <= interval.b; j++) {
					Transition matchTransition = decision.getOptimizedTransition(j).target.getOptimizedTransition(0);
					if (matchTransition instanceof NotSetTransition) {
						throw new UnsupportedOperationException("Not yet implemented.");
					}
					else {
						matchSet.addAll(matchTransition.label());
					}
				}
			}

			Transition newTransition;
			if (matchSet.getIntervals().size() == 1) {
				if (matchSet.size() == 1) {
					newTransition = new AtomTransition(blockEndState, matchSet.getMinElement());
				}
				else {
					Interval matchInterval = matchSet.getIntervals().get(0);
					newTransition = new RangeTransition(blockEndState, matchInterval.a, matchInterval.b);
				}
			}
			else {
				matchSet.setReadonly(true);
				newTransition = new SetTransition(blockEndState, matchSet);
			}

			ATNState setOptimizedState = new BasicState();
			setOptimizedState.setRuleIndex(decision.ruleIndex);
			atn.addState(setOptimizedState);

			setOptimizedState.addTransition(newTransition);
			optimizedTransitions.add(new EpsilonTransition(setOptimizedState));

			removedPaths += decision.getNumberOfOptimizedTransitions() - optimizedTransitions.size();
			replaceOptimizedTransitions(decision, optimizedTransitions);
		}

		if (ParserATNSimulator.debug) {
			System.out.println("ATN runtime optimizer removed " + removedPaths + " paths by collapsing sets.");
		}

		return removedPaths;
	}

	static void identifyTailCalls(@NotNull ATN atn) {
		final List<ATNState> states = atn.states;
		final int stateCount = states.size();
		TailCallScratch scratch = null;
		for (int i = 0; i < stateCount; i++) {
			ATNState state = states.get(i);
			if (state == null) {
				continue;
			}
			scratch = identifyTailCallsForList(state.transitions, stateCount, scratch);
			if (state.isOptimized()) {
				scratch = identifyTailCallsForList(state.optimizedTransitions, stateCount, scratch);
			}
		}
	}

	private static TailCallScratch identifyTailCallsForList(List<Transition> transitions,
															int stateCount,
															TailCallScratch scratch) {
		for (int j = 0, tn = transitions.size(); j < tn; j++) {
			Transition transition = transitions.get(j);
			if (!(transition instanceof RuleTransition)) {
				continue;
			}
			RuleTransition ruleTransition = (RuleTransition) transition;
			if (!ruleTransition.tailCall) {
				int res = testTailCallFast(ruleTransition, false);
				if (res >= 0) {
					ruleTransition.tailCall = res == 1;
				}
				else {
					if (scratch == null) {
						scratch = new TailCallScratch(stateCount);
					}
					ruleTransition.tailCall = testTailCallDfs(ruleTransition.followState, false, scratch);
				}
			}
			if (!ruleTransition.optimizedTailCall) {
				int res = testTailCallFast(ruleTransition, true);
				if (res >= 0) {
					ruleTransition.optimizedTailCall = res == 1;
				}
				else {
					if (scratch == null) {
						scratch = new TailCallScratch(stateCount);
					}
					ruleTransition.optimizedTailCall = testTailCallDfs(ruleTransition.followState, true, scratch);
				}
			}
		}
		return scratch;
	}

	private static final class TailCallScratch {
		int[] visitedStamp;
		int stamp;
		ATNState[] stack;

		TailCallScratch(int initialStates) {
			this.visitedStamp = new int[Math.max(16, initialStates)];
			this.stack = new ATNState[16];
		}

		int nextStamp() {
			int next = ++stamp;
			if (next == 0) {
				Arrays.fill(visitedStamp, 0);
				next = 1;
				stamp = 1;
			}
			return next;
		}

		boolean markVisited(int stateNumber, int curStamp) {
			if (stateNumber < 0) {
				throw new IllegalArgumentException("Negative ATN stateNumber: " + stateNumber);
			}
			int[] arr = visitedStamp;
			if (stateNumber >= arr.length) {
				int newLen = arr.length;
				while (newLen <= stateNumber) {
					newLen <<= 1;
				}
				arr = Arrays.copyOf(arr, newLen);
				visitedStamp = arr;
			}
			if (arr[stateNumber] == curStamp) {
				return false;
			}
			arr[stateNumber] = curStamp;
			return true;
		}
	}

	/**
	 * 0-/1-hop fast check returning {@code 1} (definitely tail call), {@code 0}
	 * (definitely not tail call), or {@code -1} (requires full DFS).
	 */
	private static int testTailCallFast(RuleTransition transition, boolean optimizedPath) {
		ATNState follow = transition.followState;
		if (follow instanceof RuleStopState) {
			return 1;
		}
		if (!follow.onlyHasEpsilonTransitions()) {
			return 0;
		}
		List<Transition> followTrans = optimizedPath ? follow.optimizedTransitions : follow.transitions;
		if (followTrans.size() == 1) {
			Transition t0 = followTrans.get(0);
			if (t0.getSerializationType() != Transition.EPSILON) {
				return 0;
			}
			ATNState next = t0.target;
			if (next instanceof RuleStopState) {
				return 1;
			}
			if (!next.onlyHasEpsilonTransitions()) {
				return 0;
			}
		}
		return -1;
	}

	private static boolean testTailCallDfs(ATNState follow, boolean optimizedPath, TailCallScratch scratch) {
		final int curStamp = scratch.nextStamp();
		ATNState[] stack = scratch.stack;
		int sp = 0;
		stack[sp++] = follow;
		while (sp > 0) {
			ATNState state = stack[--sp];
			if (!scratch.markVisited(state.stateNumber, curStamp)) {
				continue;
			}

			if (state instanceof RuleStopState) {
				continue;
			}

			if (!state.onlyHasEpsilonTransitions()) {
				return false;
			}

			List<Transition> transitions = optimizedPath ? state.optimizedTransitions : state.transitions;
			for (int i = 0, n = transitions.size(); i < n; i++) {
				Transition t = transitions.get(i);
				if (t.getSerializationType() != Transition.EPSILON) {
					return false;
				}
				if (sp == stack.length) {
					stack = Arrays.copyOf(stack, stack.length << 1);
					scratch.stack = stack;
				}
				stack[sp++] = t.target;
			}
		}

		return true;
	}
}
