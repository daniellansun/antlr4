/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Package-private post-deserialization ATN graph wiring, optimizer,
 * tail-call classifier, and transition freezer extracted from
 * {@link ATNDeserializer}.
 */
final class ATNDeserializationOptimizer {
	private static final int MAX_OPTIMIZATION_PASSES = 64;
	private static final int MAX_COMBINED_EPSILON_TRANSITIONS = 1024;
	static final int MAX_DECISION_TRANSITIONS = 0x00FFFFFF;
	/** Cumulative 16 MiB cap (2 Mi long words) across all precedence loopback BitSets. */
	private static final long MAX_PRECEDENCE_LOOPBACK_WORDS = 2L * 1024L * 1024L;

	private ATNDeserializationOptimizer() {
	}

	static void generateRuleBypassTransitions(@NotNull ATN atn) {
		ATNDeserializationColdSupport.generateRuleBypassTransitions(atn);
	}

	static void resolveDeferredStateLinks(
		@NotNull ATN atn,
		List<Tuple2<LoopEndState, Integer>> loopBackStateNumbers,
		List<Tuple2<BlockStartState, Integer>> endStateNumbers) {
		for (Tuple2<LoopEndState, Integer> pair : loopBackStateNumbers) {
			ATNState loopBack = ATNDeserializer.requireStateAllowNull(atn, pair.getItem2());
			if (loopBack != null
				&& !(loopBack instanceof PlusLoopbackState || loopBack instanceof StarLoopbackState)) {
				throw new IllegalArgumentException(
					"ATN state " + pair.getItem2() + " is not a PlusLoopbackState or StarLoopbackState.");
			}
			pair.getItem1().loopBackState = loopBack;
		}
		for (Tuple2<BlockStartState, Integer> pair : endStateNumbers) {
			ATNState endState = ATNDeserializer.requireStateAllowNull(atn, pair.getItem2());
			if (endState != null && !(endState instanceof BlockEndState)) {
				throw new IllegalArgumentException("ATN state " + pair.getItem2() + " is not a BlockEndState.");
			}
			pair.getItem1().endState = (BlockEndState) endState;
		}
	}

	static void wireRuleStopStates(@NotNull ATN atn) {
		int nrules = atn.ruleToStartState.length;
		atn.ruleToStopState = new RuleStopState[nrules];
		for (ATNState state : atn.states) {
			if (!(state instanceof RuleStopState)) {
				continue;
			}
			if (state.ruleIndex < 0 || state.ruleIndex >= nrules) {
				throw new IllegalArgumentException("Invalid rule index on RuleStopState: " + state.ruleIndex);
			}
			RuleStartState startState = atn.ruleToStartState[state.ruleIndex];
			if (startState == null) {
				throw new IllegalArgumentException("Missing start state for rule " + state.ruleIndex);
			}
			if (atn.ruleToStopState[state.ruleIndex] != null) {
				throw new IllegalArgumentException("Duplicate RuleStopState for rule " + state.ruleIndex);
			}
			RuleStopState stopState = (RuleStopState) state;
			atn.ruleToStopState[state.ruleIndex] = stopState;
			startState.stopState = stopState;
		}
	}

	static void wirePostEdgeGraph(@NotNull ATN atn) {
		wireRuleReturnTransitions(atn);
		wireBlockAndLoopBackLinks(atn);
	}

	private static void wireRuleReturnTransitions(ATN atn) {
		// Edges for rule stop states can be derived, so they aren't serialized.
		// Deduplicate (targetRuleIndex, followStateNumber, outermostPrecedenceReturnFlag)
		// using private primitive OpenLongHashSet while preserving discovery order.
		OpenLongHashSet seenReturnTransitions = new OpenLongHashSet();
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			for (int i = 0, n = state.getNumberOfTransitions(); i < n; i++) {
				Transition t = state.transition(i);
				if (t instanceof RuleTransition) {
					wireRuleTransitionReturn(atn, (RuleTransition) t, seenReturnTransitions);
				}
			}
		}
	}

	private static void wireRuleTransitionReturn(
		ATN atn, RuleTransition ruleTransition, OpenLongHashSet seenReturnTransitions) {
		int targetRuleIndex = ruleTransition.target.ruleIndex;
		if (targetRuleIndex < 0 || targetRuleIndex >= atn.ruleToStartState.length
			|| atn.ruleToStartState[targetRuleIndex] == null) {
			throw new IllegalArgumentException("Invalid target rule index: " + targetRuleIndex);
		}
		int outermostPrecedenceReturn =
			(atn.ruleToStartState[targetRuleIndex].isPrecedenceRule && ruleTransition.precedence == 0)
				? targetRuleIndex : -1;
		int followStateNumber = ruleTransition.followState.stateNumber;
		long key = (((long) targetRuleIndex) << 33)
			| (((long) followStateNumber & 0xFFFFFFFFL) << 1)
			| (outermostPrecedenceReturn >= 0 ? 1L : 0L);
		if (seenReturnTransitions.add(key)) {
			RuleStopState stopState = atn.ruleToStopState[targetRuleIndex];
			if (stopState == null) {
				throw new IllegalArgumentException("Missing stop state for rule " + targetRuleIndex);
			}
			stopState.addTransition(new EpsilonTransition(ruleTransition.followState, outermostPrecedenceReturn));
		}
	}

	private static void wireBlockAndLoopBackLinks(ATN atn) {
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			if (state instanceof BlockStartState) {
				BlockStartState blockStart = (BlockStartState) state;
				if (blockStart.endState == null || blockStart.endState.startState != null) {
					throw new IllegalStateException();
				}
				blockStart.endState.startState = blockStart;
			}
			if (state instanceof PlusLoopbackState) {
				wirePlusLoopbackTargets((PlusLoopbackState) state);
			}
			else if (state instanceof StarLoopbackState) {
				wireStarLoopbackTargets((StarLoopbackState) state);
			}
		}
	}

	private static void wirePlusLoopbackTargets(PlusLoopbackState loopbackState) {
		for (int i = 0, n = loopbackState.getNumberOfTransitions(); i < n; i++) {
			ATNState target = loopbackState.transition(i).target;
			if (target instanceof PlusBlockStartState) {
				((PlusBlockStartState) target).loopBackState = loopbackState;
			}
		}
	}

	private static void wireStarLoopbackTargets(StarLoopbackState loopbackState) {
		for (int i = 0, n = loopbackState.getNumberOfTransitions(); i < n; i++) {
			ATNState target = loopbackState.transition(i).target;
			if (target instanceof StarLoopEntryState) {
				((StarLoopEntryState) target).loopBackState = loopbackState;
			}
		}
	}

	static void registerDecisionState(@NotNull ATN atn, int stateNumber, int decisionIndex) {
		DecisionState decState = ATNDeserializer.requireStateOfType(atn, stateNumber, DecisionState.class);
		if (decState.decision != -1) {
			throw new IllegalArgumentException("Duplicate ATN decision state: " + stateNumber);
		}
		atn.decisionToState.add(decState);
		decState.decision = decisionIndex;
	}

	static void markPrecedenceDecisions(@NotNull ATN atn) {
		StarLoopEntryState[] rulePrecedenceDecisions = new StarLoopEntryState[atn.ruleToStartState.length];

		for (ATNState state : atn.states) {
			if (state instanceof StarLoopEntryState) {
				registerPrecedenceLoopEntry(atn, (StarLoopEntryState) state, rulePrecedenceDecisions);
			}
		}

		long totalLoopbackWords = 0L;
		for (int ruleIndex = 0; ruleIndex < rulePrecedenceDecisions.length; ruleIndex++) {
			StarLoopEntryState loopEntry = rulePrecedenceDecisions[ruleIndex];
			if (loopEntry == null) {
				continue;
			}
			RuleStopState stopState = atn.ruleToStopState[ruleIndex];
			if (stopState == null) {
				throw new IllegalArgumentException("Missing stop state for precedence rule " + ruleIndex);
			}
			int maxState = findMaxPrecedenceLoopbackState(stopState);
			if (maxState >= 0) {
				long words = ((long) maxState >>> 6) + 1L;
				totalLoopbackWords += words;
				if (totalLoopbackWords > MAX_PRECEDENCE_LOOPBACK_WORDS) {
					throw new IllegalArgumentException(
						"Precedence loopback BitSet allocation exceeds limit (" + totalLoopbackWords + " words)");
				}
			}
			loopEntry.precedenceLoopbackStates = buildPrecedenceLoopbackStates(stopState, maxState);
		}
	}

	private static void registerPrecedenceLoopEntry(
		ATN atn, StarLoopEntryState loopEntry, StarLoopEntryState[] rulePrecedenceDecisions) {
		if (loopEntry.ruleIndex < 0 || loopEntry.ruleIndex >= atn.ruleToStartState.length
			|| atn.ruleToStartState[loopEntry.ruleIndex] == null) {
			throw new IllegalArgumentException("Invalid rule index " + loopEntry.ruleIndex + " on StarLoopEntryState");
		}
		if (!atn.ruleToStartState[loopEntry.ruleIndex].isPrecedenceRule) {
			return;
		}
		int numTransitions = loopEntry.getNumberOfTransitions();
		if (numTransitions <= 0) {
			throw new IllegalArgumentException("Precedence StarLoopEntryState has no outgoing transitions");
		}
		ATNState maybeLoopEndState = loopEntry.transition(numTransitions - 1).target;
		if (maybeLoopEndState instanceof LoopEndState
			&& maybeLoopEndState.epsilonOnlyTransitions
			&& maybeLoopEndState.getNumberOfTransitions() > 0
			&& maybeLoopEndState.transition(0).target instanceof RuleStopState) {
			if (rulePrecedenceDecisions[loopEntry.ruleIndex] != null) {
				throw new IllegalArgumentException(
					"Duplicate precedence StarLoopEntryState for rule " + loopEntry.ruleIndex);
			}
			rulePrecedenceDecisions[loopEntry.ruleIndex] = loopEntry;
			loopEntry.precedenceRuleDecision = true;
		}
	}

	private static int findMaxPrecedenceLoopbackState(RuleStopState stopState) {
		List<Transition> transitions = stopState.transitions;
		int maxState = -1;
		for (int i = 0, n = transitions.size(); i < n; i++) {
			Transition transition = transitions.get(i);
			if (transition.getSerializationType() == Transition.EPSILON
				&& ((EpsilonTransition) transition).outermostPrecedenceReturn() == -1) {
				int sn = transition.target.stateNumber;
				if (sn > maxState) {
					maxState = sn;
				}
			}
		}
		return maxState;
	}

	private static BitSet buildPrecedenceLoopbackStates(RuleStopState stopState, int maxState) {
		if (maxState < 0) {
			return new BitSet(0);
		}
		BitSet loopbackStates = maxState < Integer.MAX_VALUE ? new BitSet(maxState + 1) : new BitSet();
		List<Transition> transitions = stopState.transitions;
		for (int i = 0, n = transitions.size(); i < n; i++) {
			Transition transition = transitions.get(i);
			if (transition.getSerializationType() == Transition.EPSILON
				&& ((EpsilonTransition) transition).outermostPrecedenceReturn() == -1) {
				int sn = transition.target.stateNumber;
				if (sn >= 0) {
					loopbackStates.set(sn);
				}
			}
		}
		return loopbackStates;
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
				if (state instanceof DecisionState && state.getNumberOfTransitions() > MAX_DECISION_TRANSITIONS) {
					throw new IllegalArgumentException(
						"Decision state " + state.stateNumber + " transition count exceeds 24-bit limit: "
							+ state.getNumberOfTransitions());
				}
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
			if (scratch != null && scratch.remainingSteps < 0) {
				ATNDeserializationColdSupport.identifyTailCallsReverseBfs(atn);
				return;
			}
			if (state.isOptimized()) {
				scratch = identifyTailCallsForList(state.optimizedTransitions, stateCount, scratch);
				if (scratch != null && scratch.remainingSteps < 0) {
					ATNDeserializationColdSupport.identifyTailCallsReverseBfs(atn);
					return;
				}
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
				scratch = resolveRuleTransitionTailCall(ruleTransition, false, stateCount, scratch);
				if (scratch != null && scratch.remainingSteps < 0) {
					return scratch;
				}
			}
			if (!ruleTransition.optimizedTailCall) {
				scratch = resolveRuleTransitionTailCall(ruleTransition, true, stateCount, scratch);
				if (scratch != null && scratch.remainingSteps < 0) {
					return scratch;
				}
			}
		}
		return scratch;
	}

	private static TailCallScratch resolveRuleTransitionTailCall(RuleTransition ruleTransition,
																 boolean optimizedPath,
																 int stateCount,
																 TailCallScratch scratch) {
		int res = testTailCallFast(ruleTransition, optimizedPath);
		if (res >= 0) {
			setTailCallFlag(ruleTransition, optimizedPath, res == 1);
			return scratch;
		}
		if (scratch == null) {
			scratch = new TailCallScratch(stateCount);
			// Each popped state charges 1 + outDegree(u); 8 * V keeps complex real
			// grammars (e.g., Java/Groovy at ~2.8 * V) on the zero-classload fast path
			// while remaining strictly O(V + E) against adversarial fan-out / chains.
			scratch.remainingSteps = (int) Math.min(Integer.MAX_VALUE, Math.max(256L, (long) stateCount * 8L));
		}
		int dfsRes = testTailCallDfsCore(ruleTransition.followState, optimizedPath, scratch, true);
		if (dfsRes >= 0) {
			setTailCallFlag(ruleTransition, optimizedPath, dfsRes == 1);
		}
		return scratch;
	}

	private static void setTailCallFlag(RuleTransition ruleTransition, boolean optimizedPath, boolean value) {
		if (optimizedPath) {
			ruleTransition.optimizedTailCall = value;
		}
		else {
			ruleTransition.tailCall = value;
		}
	}

	static final class TailCallScratch {
		int[] visitedStamp;
		int stamp;
		int remainingSteps = Integer.MAX_VALUE;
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
					if (newLen > (ATNDeserializer.MAX_ARRAY_SIZE >>> 1)) {
						if (stateNumber >= ATNDeserializer.MAX_ARRAY_SIZE) {
							throw new IllegalArgumentException("ATN stateNumber exceeds array limit: " + stateNumber);
						}
						newLen = stateNumber + 1;
						break;
					}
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

	static boolean testTailCallDfs(ATNState follow, boolean optimizedPath, TailCallScratch scratch) {
		return testTailCallDfsCore(follow, optimizedPath, scratch, false) == 1;
	}

	private static int testTailCallDfsCore(
		ATNState follow, boolean optimizedPath, TailCallScratch scratch, boolean bounded) {
		final int curStamp = scratch.nextStamp();
		int sp = 0;
		scratch.stack[sp++] = follow;
		while (sp > 0) {
			if (bounded && !consumeTailCallSteps(scratch, 1)) {
				return -1;
			}
			ATNState state = scratch.stack[--sp];
			if (!scratch.markVisited(state.stateNumber, curStamp) || state instanceof RuleStopState) {
				continue;
			}
			if (!state.onlyHasEpsilonTransitions()) {
				return 0;
			}

			List<Transition> transitions = optimizedPath ? state.optimizedTransitions : state.transitions;
			if (bounded && !consumeTailCallSteps(scratch, transitions.size())) {
				return -1;
			}
			sp = pushEpsilonSuccessors(transitions, scratch, sp);
			if (sp < 0) {
				return 0;
			}
		}
		return 1;
	}

	private static boolean consumeTailCallSteps(TailCallScratch scratch, int cost) {
		if (cost > scratch.remainingSteps) {
			scratch.remainingSteps = -1;
			return false;
		}
		scratch.remainingSteps -= cost;
		return true;
	}

	private static int pushEpsilonSuccessors(List<Transition> transitions, TailCallScratch scratch, int sp) {
		ATNState[] stack = scratch.stack;
		for (int i = 0, n = transitions.size(); i < n; i++) {
			Transition t = transitions.get(i);
			if (t.getSerializationType() != Transition.EPSILON) {
				return -1;
			}
			if (sp == stack.length) {
				stack = growTailCallStack(scratch, sp);
			}
			stack[sp++] = t.target;
		}
		return sp;
	}

	private static ATNState[] growTailCallStack(TailCallScratch scratch, int sp) {
		int curLen = scratch.stack.length;
		int nextCap = curLen > (ATNDeserializer.MAX_ARRAY_SIZE >>> 1) ? ATNDeserializer.MAX_ARRAY_SIZE : (curLen << 1);
		if (sp >= nextCap) {
			throw new IllegalArgumentException("ATN tail-call DFS stack exceeds limit: " + sp);
		}
		ATNState[] grown = Arrays.copyOf(scratch.stack, nextCap);
		scratch.stack = grown;
		return grown;
	}
}
