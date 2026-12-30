/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Package-private cold-only deserialization support routines isolated from
 * {@link ATNDeserializer} and {@link ATNDeserializationOptimizer} so default
 * legacy ATN v3 deserialization never loads this class under JVMS 4.10.1.2.
 *
 * <p>Covers three cold paths: opt-in rule-bypass transition generation,
 * 2013 {@code BASE_SERIALIZED_UUID} lexer-action conversion, and the
 * {@code O(V + E)} reverse-epsilon BFS tail-call fallback triggered only when
 * bounded forward DFS exceeds its step budget.</p>
 */
final class ATNDeserializationColdSupport {
	private static final byte FLAG_BAD = 1;
	private static final byte FLAG_NEEDS_DFS = 2;

	private ATNDeserializationColdSupport() {
	}

	static void generateRuleBypassTransitions(@NotNull ATN atn) {
		int nrules = atn.ruleToStartState.length;
		if ((long) atn.maxTokenType + (long) nrules > Integer.MAX_VALUE) {
			throw new IllegalArgumentException(
				"Rule bypass token type exceeds 32-bit range (maxTokenType="
					+ atn.maxTokenType + ", nrules=" + nrules + ").");
		}
		atn.ruleToTokenType = new int[nrules];
		for (int i = 0; i < nrules; i++) {
			atn.ruleToTokenType[i] = atn.maxTokenType + i + 1;
		}

		for (int i = 0; i < nrules; i++) {
			generateRuleBypassForRule(atn, i);
		}
	}

	private static void generateRuleBypassForRule(ATN atn, int ruleIndex) {
		RuleStartState ruleStart = atn.ruleToStartState[ruleIndex];
		if (ruleStart == null) {
			throw new IllegalArgumentException("Missing start state for rule " + ruleIndex);
		}

		BasicBlockStartState bypassStart = new BasicBlockStartState();
		bypassStart.ruleIndex = ruleIndex;
		atn.addState(bypassStart);

		BlockEndState bypassStop = new BlockEndState();
		bypassStop.ruleIndex = ruleIndex;
		atn.addState(bypassStop);

		bypassStart.endState = bypassStop;
		atn.defineDecisionState(bypassStart);
		bypassStop.startState = bypassStart;

		ATNState endState;
		Transition excludeTransition = null;
		if (ruleStart.isPrecedenceRule) {
			StarLoopEntryState precEnd = findPrecedenceBypassEndState(atn, ruleIndex);
			endState = precEnd;
			StarLoopbackState loopBack = precEnd.loopBackState;
			if (loopBack == null || loopBack.getNumberOfTransitions() <= 0) {
				throw new IllegalStateException(
					"Precedence StarLoopEntryState is missing loopBackState transition for rule " + ruleIndex);
			}
			excludeTransition = loopBack.transition(0);
		}
		else {
			endState = (atn.ruleToStopState != null && ruleIndex < atn.ruleToStopState.length)
				? atn.ruleToStopState[ruleIndex] : null;
			if (endState == null) {
				throw new IllegalArgumentException("Missing stop state for rule " + ruleIndex);
			}
		}

		redirectTransitionsToBypassStop(atn, endState, bypassStop, excludeTransition);

		while (ruleStart.getNumberOfTransitions() > 0) {
			Transition transition = ruleStart.removeTransition(ruleStart.getNumberOfTransitions() - 1);
			bypassStart.addTransition(transition);
		}

		ruleStart.addTransition(new EpsilonTransition(bypassStart));
		bypassStop.addTransition(new EpsilonTransition(endState));

		ATNState matchState = new BasicState();
		atn.addState(matchState);
		matchState.addTransition(new AtomTransition(bypassStop, atn.ruleToTokenType[ruleIndex]));
		bypassStart.addTransition(new EpsilonTransition(matchState));
	}

	private static StarLoopEntryState findPrecedenceBypassEndState(ATN atn, int ruleIndex) {
		for (ATNState state : atn.states) {
			if (state == null || state.ruleIndex != ruleIndex || !(state instanceof StarLoopEntryState)) {
				continue;
			}
			int nTrans = state.getNumberOfTransitions();
			if (nTrans <= 0) {
				continue;
			}
			ATNState maybeLoopEndState = state.transition(nTrans - 1).target;
			if (!(maybeLoopEndState instanceof LoopEndState)) {
				continue;
			}
			if (maybeLoopEndState.epsilonOnlyTransitions
				&& maybeLoopEndState.getNumberOfTransitions() > 0
				&& maybeLoopEndState.transition(0).target instanceof RuleStopState) {
				return (StarLoopEntryState) state;
			}
		}
		throw new UnsupportedOperationException("Couldn't identify final state of the precedence rule prefix section.");
	}

	private static void redirectTransitionsToBypassStop(
		ATN atn, ATNState endState, BlockEndState bypassStop, Transition excludeTransition) {
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			for (Transition transition : state.transitions) {
				if (transition != excludeTransition && transition.target == endState) {
					transition.target = bypassStop;
				}
			}
		}
	}

	static void resolveLegacyLexerActions(@NotNull ATN atn) {
		// Convert pre-ADDED_LEXER_ACTIONS action transitions into LexerCustomAction entries.
		List<LexerAction> legacyLexerActions = new ArrayList<>();
		for (ATNState state : atn.states) {
			if (state == null) {
				continue;
			}
			for (int i = 0, n = state.getNumberOfTransitions(); i < n; i++) {
				Transition transition = state.transition(i);
				if (!(transition instanceof ActionTransition)) {
					continue;
				}
				ActionTransition actionTransition = (ActionTransition) transition;
				int ruleIndex = actionTransition.ruleIndex;
				int actionIndex = actionTransition.actionIndex;
				LexerCustomAction lexerAction = new LexerCustomAction(ruleIndex, actionIndex);
				state.setTransition(i, new ActionTransition(transition.target, ruleIndex, legacyLexerActions.size(), false));
				legacyLexerActions.add(lexerAction);
			}
		}
		atn.lexerActions = legacyLexerActions.toArray(new LexerAction[0]);
	}

	static void identifyTailCallsReverseBfs(@NotNull ATN atn) {
		final List<ATNState> states = atn.states;
		final int stateCount = states.size();
		if (stateCount == 0) {
			return;
		}
		boolean anyOptimized = hasAnyOptimizedState(states, stateCount);
		byte[] rawTailCache = buildReverseEpsilonTailCache(states, stateCount, false);
		byte[] optTailCache = anyOptimized
			? buildReverseEpsilonTailCache(states, stateCount, true)
			: rawTailCache;

		ATNDeserializationOptimizer.TailCallScratch scratch = null;
		for (int i = 0; i < stateCount; i++) {
			ATNState state = states.get(i);
			if (state == null) {
				continue;
			}
			scratch = applyTailCallCacheForList(
				state.transitions, states, stateCount, rawTailCache, optTailCache, scratch);
			if (state.isOptimized()) {
				scratch = applyTailCallCacheForList(
					state.optimizedTransitions, states, stateCount, rawTailCache, optTailCache, scratch);
			}
		}
	}

	private static boolean hasAnyOptimizedState(List<ATNState> states, int stateCount) {
		for (int i = 0; i < stateCount; i++) {
			ATNState state = states.get(i);
			if (state != null && state.isOptimized()) {
				return true;
			}
		}
		return false;
	}

	private static byte[] buildReverseEpsilonTailCache(List<ATNState> states, int stateCount, boolean optimizedPath) {
		byte[] flags = new byte[stateCount];
		int[] revDegree = new int[stateCount];
		long scanSummary = classifyStatesForReverseBfs(states, stateCount, optimizedPath, flags, revDegree);
		boolean anyNeedsDfs = scanSummary < 0L;
		long totalRevEdges = scanSummary & Long.MAX_VALUE;

		if (totalRevEdges > ATNDeserializer.MAX_ARRAY_SIZE) {
			throw new IllegalArgumentException(
				"Serialized ATN epsilon graph exceeds reverse BFS edge limit: " + totalRevEdges);
		}
		int[] head = new int[stateCount + 1];
		for (int i = 0; i < stateCount; i++) {
			head[i + 1] = head[i] + revDegree[i];
		}
		int[] revEdges = new int[(int) totalRevEdges];
		int[] cursor = new int[stateCount];
		System.arraycopy(head, 0, cursor, 0, stateCount);
		populateReverseEdges(states, stateCount, optimizedPath, flags, cursor, revEdges);

		int[] queue = new int[stateCount];
		propagateReverseFlag(flags, head, revEdges, queue, stateCount, FLAG_BAD);
		if (anyNeedsDfs) {
			propagateReverseFlag(flags, head, revEdges, queue, stateCount, FLAG_NEEDS_DFS);
		}
		return flags;
	}

	/**
	 * Classifies all states and accumulates reverse in-degrees.
	 *
	 * @return {@code totalRevEdges} with sign bit ({@code Long.MIN_VALUE}) set when any state sets {@code FLAG_NEEDS_DFS}
	 */
	private static long classifyStatesForReverseBfs(
		List<ATNState> states, int stateCount, boolean optimizedPath, byte[] flags, int[] revDegree) {
		boolean anyNeedsDfs = false;
		long totalRevEdges = 0L;
		for (int i = 0; i < stateCount; i++) {
			ATNState u = states.get(i);
			if (u == null) {
				continue;
			}
			if (u.stateNumber != i) {
				flags[i] |= FLAG_NEEDS_DFS;
				anyNeedsDfs = true;
			}
			if (u instanceof RuleStopState) {
				continue;
			}
			int classified = classifyStateTransitions(u, states, stateCount, optimizedPath, revDegree);
			if (classified == -1) {
				flags[i] |= FLAG_BAD;
				continue;
			}
			if ((classified & 1) != 0) {
				flags[i] |= FLAG_NEEDS_DFS;
				anyNeedsDfs = true;
			}
			totalRevEdges += classified >>> 1;
		}
		return anyNeedsDfs ? (totalRevEdges | Long.MIN_VALUE) : totalRevEdges;
	}

	/**
	 * Classifies state {@code u} for reverse-epsilon BFS.
	 *
	 * @param u state being classified
	 * @param states ATN state list
	 * @param stateCount cached {@code states.size()}
	 * @param optimizedPath {@code true} to inspect {@code optimizedTransitions}, {@code false} for raw {@code transitions}
	 * @param revDegree reverse in-degree accumulator array
	 * @return {@code -1} if {@code u} is unconditionally a non-tail bad state; otherwise
	 * {@code (canonicalEdgeCount << 1) | (hasNonCanonicalTarget ? 1 : 0)}
	 */
	private static int classifyStateTransitions(
		ATNState u, List<ATNState> states, int stateCount, boolean optimizedPath, int[] revDegree) {
		if (!u.onlyHasEpsilonTransitions()) {
			return -1;
		}
		List<Transition> transitions = optimizedPath ? u.optimizedTransitions : u.transitions;
		int n = transitions.size();
		for (int j = 0; j < n; j++) {
			if (transitions.get(j).getSerializationType() != Transition.EPSILON) {
				return -1;
			}
		}
		int canonicalEdges = 0;
		int nonCanonicalBit = 0;
		for (int j = 0; j < n; j++) {
			ATNState target = transitions.get(j).target;
			int sn = target != null ? target.stateNumber : -1;
			if (target != null && sn >= 0 && sn < stateCount && states.get(sn) == target) {
				revDegree[sn]++;
				canonicalEdges++;
			}
			else {
				nonCanonicalBit = 1;
			}
		}
		return (canonicalEdges << 1) | nonCanonicalBit;
	}

	private static void populateReverseEdges(
		List<ATNState> states, int stateCount, boolean optimizedPath,
		byte[] flags, int[] cursor, int[] revEdges) {
		for (int i = 0; i < stateCount; i++) {
			ATNState u = states.get(i);
			if (u == null || u instanceof RuleStopState || (flags[i] & FLAG_BAD) != 0) {
				continue;
			}
			List<Transition> transitions = optimizedPath ? u.optimizedTransitions : u.transitions;
			for (int j = 0, n = transitions.size(); j < n; j++) {
				ATNState target = transitions.get(j).target;
				int sn = target != null ? target.stateNumber : -1;
				if (target != null && sn >= 0 && sn < stateCount && states.get(sn) == target) {
					revEdges[cursor[sn]++] = i;
				}
			}
		}
	}

	private static void propagateReverseFlag(
		byte[] flags, int[] head, int[] revEdges, int[] queue, int stateCount, byte flag) {
		int qHead = 0;
		int qTail = 0;
		for (int i = 0; i < stateCount; i++) {
			if ((flags[i] & flag) != 0) {
				queue[qTail++] = i;
			}
		}
		while (qHead < qTail) {
			int v = queue[qHead++];
			for (int e = head[v], end = head[v + 1]; e < end; e++) {
				int prev = revEdges[e];
				if ((flags[prev] & flag) == 0) {
					flags[prev] |= flag;
					queue[qTail++] = prev;
				}
			}
		}
	}

	private static ATNDeserializationOptimizer.TailCallScratch applyTailCallCacheForList(
		List<Transition> transitions, List<ATNState> states, int stateCount,
		byte[] rawTailCache, byte[] optTailCache, ATNDeserializationOptimizer.TailCallScratch scratch) {
		for (int j = 0, tn = transitions.size(); j < tn; j++) {
			Transition transition = transitions.get(j);
			if (!(transition instanceof RuleTransition)) {
				continue;
			}
			RuleTransition ruleTransition = (RuleTransition) transition;
			ATNState follow = ruleTransition.followState;
			if (!ruleTransition.tailCall) {
				scratch = evaluateRuleTransitionTailCall(
					ruleTransition, follow, false, states, stateCount, rawTailCache, scratch);
			}
			if (!ruleTransition.optimizedTailCall) {
				scratch = evaluateRuleTransitionTailCall(
					ruleTransition, follow, true, states, stateCount, optTailCache, scratch);
			}
		}
		return scratch;
	}

	private static ATNDeserializationOptimizer.TailCallScratch evaluateRuleTransitionTailCall(
		RuleTransition ruleTransition, ATNState follow, boolean optimizedPath,
		List<ATNState> states, int stateCount, byte[] cache,
		ATNDeserializationOptimizer.TailCallScratch scratch) {
		int fsn = follow.stateNumber;
		boolean canonical = fsn >= 0 && fsn < stateCount && states.get(fsn) == follow;
		boolean isTail;
		if (canonical && (cache[fsn] & FLAG_NEEDS_DFS) == 0) {
			isTail = (cache[fsn] & FLAG_BAD) == 0;
		}
		else {
			if (scratch == null) {
				scratch = new ATNDeserializationOptimizer.TailCallScratch(stateCount);
			}
			isTail = ATNDeserializationOptimizer.testTailCallDfs(follow, optimizedPath, scratch);
		}
		if (optimizedPath) {
			ruleTransition.optimizedTailCall = isTail;
		}
		else {
			ruleTransition.tailCall = isTail;
		}
		return scratch;
	}
}
