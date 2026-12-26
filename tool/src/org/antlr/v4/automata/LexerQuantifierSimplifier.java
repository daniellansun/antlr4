/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.v4.runtime.atn.*;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/**
 * Post-diagnostic lexer ATN quantifier simplifier ({@code F09-Lexer}).
 *
 * <p>Invoked strictly inside {@link LexerATNFactory#createATN()} <em>after</em>
 * {@code checkEpsilonClosureBlocks} so {@code ErrorType.EPSILON_CLOSURE} (#153)
 * is never suppressed. Collapses redundant greedy, action-free, predicate-free,
 * non-recursive lexer sub-blocks {@code (A?)? -> A?} and {@code (A+)* -> A*},
 * prunes dead decisions from {@link ATN#decisionToState}, and compacts states
 * via {@link ATNOptimizer#optimizeStates(ATN)} while preserving
 * {@code ruleToStartState}, {@code ruleToTokenType}, and
 * {@code ATNSerializer}/{@code ATNDeserializer.verifyATN} round-trip parity.</p>
 */
final class LexerQuantifierSimplifier {

	private static final byte PURITY_UNKNOWN = 0;
	private static final byte PURITY_VISITING = 1;
	private static final byte PURITY_PURE = 2;
	private static final byte PURITY_IMPURE = 3;

	private LexerQuantifierSimplifier() {
	}

	/**
	 * Simplifies eligible redundant lexer quantifier sub-blocks in {@code atn}
	 * to a fixed point and compacts dead states/decisions when any collapse
	 * occurs. Performs a zero-allocation linear pre-scan and exits immediately
	 * on grammars without {@code (A?)?} or {@code (A+)*} candidates.
	 *
	 * @param atn the lexer ATN after {@code ATNOptimizer.optimize} and
	 *            {@code checkEpsilonClosureBlocks}
	 * @return number of collapsed quantifier sub-blocks ({@code 0} if unchanged)
	 */
	static int simplify(@Nullable ATN atn) {
		if (atn == null || atn.grammarType != ATNType.LEXER || atn.states.isEmpty() || !hasCandidate(atn)) {
			return 0;
		}
		final int stateCount = atn.states.size();
		final int ruleCount = atn.ruleToStartState != null ? atn.ruleToStartState.length : 0;
		final int[] inDegree = new int[stateCount];
		final byte[] rulePurity = new byte[ruleCount];
		final List<ATNState> bodyStates = new ArrayList<ATNState>();

		int totalSimplified = 0;
		while (true) {
			computeInDegrees(atn, inDegree);
			int passSimplified = 0;
			for (int i = 0; i < stateCount; i++) {
				ATNState s = atn.states.get(i);
				if (s != null && (trySimplifyNestedOptional(atn, s, inDegree, rulePurity)
						|| trySimplifyPlusInStar(atn, s, inDegree, rulePurity, bodyStates))) {
					passSimplified++;
				}
			}
			if (passSimplified == 0) {
				break;
			}
			totalSimplified += passSimplified;
		}
		if (totalSimplified > 0) {
			pruneAndRenumberDecisions(atn);
			ATNOptimizer.optimizeStates(atn);
		}
		return totalSimplified;
	}

	private static boolean hasCandidate(@NotNull ATN atn) {
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s != null && (matchNestedOptional(s) != null || matchPlusInStar(s) != null)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isPlainEpsilon(@NotNull Transition t) {
		return t instanceof EpsilonTransition && ((EpsilonTransition) t).outermostPrecedenceReturn() == -1;
	}

	@Nullable
	private static ATNState singleEpsTarget(@NotNull ATNState s) {
		return s.getNumberOfTransitions() == 1 && isPlainEpsilon(s.transition(0)) ? s.transition(0).target : null;
	}

	@Nullable
	private static ATNState transitionTarget(@NotNull Transition t) {
		return t instanceof RuleTransition ? ((RuleTransition) t).followState : t.target;
	}

	@Nullable
	private static BasicBlockStartState matchNestedOptional(@NotNull ATNState s) {
		if (s.getStateType() != ATNState.BLOCK_START) { return null; }
		BasicBlockStartState outer = (BasicBlockStartState) s;
		if (outer.nonGreedy || outer.endState == null || outer.getNumberOfTransitions() != 2) { return null; }
		Transition t0 = outer.transition(0), t1 = outer.transition(1);
		if (!isPlainEpsilon(t0) || !isPlainEpsilon(t1) || t1.target != outer.endState
				|| t0.target.getStateType() != ATNState.BLOCK_START) { return null; }
		BasicBlockStartState inner = (BasicBlockStartState) t0.target;
		int m = inner.getNumberOfTransitions();
		return (inner != outer && !inner.nonGreedy && inner.ruleIndex == outer.ruleIndex
			&& inner.endState != null && inner.endState != outer.endState && m >= 2
			&& (outer.endState.startState == null || outer.endState.startState == outer)
			&& (inner.endState.startState == null || inner.endState.startState == inner)
			&& isPlainEpsilon(inner.transition(m - 1)) && inner.transition(m - 1).target == inner.endState
			&& singleEpsTarget(inner.endState) == outer.endState) ? inner : null;
	}

	@Nullable
	private static PlusBlockStartState matchPlusInStar(@NotNull ATNState s) {
		if (s.getStateType() != ATNState.STAR_LOOP_ENTRY) { return null; }
		StarLoopEntryState entry = (StarLoopEntryState) s;
		if (entry.nonGreedy || entry.loopBackState == null || entry.getNumberOfTransitions() != 2) { return null; }
		Transition e0 = entry.transition(0), e1 = entry.transition(1);
		if (!isPlainEpsilon(e0) || !isPlainEpsilon(e1)
				|| !(e0.target instanceof StarBlockStartState) || !(e1.target instanceof LoopEndState)) { return null; }
		StarBlockStartState starStart = (StarBlockStartState) e0.target;
		LoopEndState starLoopEnd = (LoopEndState) e1.target;
		StarLoopbackState starLoop = entry.loopBackState;
		BlockEndState starEnd = starStart.endState;
		ATNState starBody = singleEpsTarget(starStart);
		if (starStart.nonGreedy || starEnd == null || starLoopEnd.loopBackState != starLoop
				|| (starEnd.startState != null && starEnd.startState != starStart)
				|| starStart.ruleIndex != entry.ruleIndex || starEnd.ruleIndex != entry.ruleIndex
				|| singleEpsTarget(starEnd) != starLoop || singleEpsTarget(starLoop) != entry
				|| !(starBody instanceof PlusBlockStartState)) { return null; }
		PlusBlockStartState plusStart = (PlusBlockStartState) starBody;
		BlockEndState plusEnd = plusStart.endState;
		PlusLoopbackState plusLoop = plusStart.loopBackState;
		if (plusStart.nonGreedy || plusEnd == null || plusEnd == starEnd || plusLoop == null || plusLoop.nonGreedy
				|| (plusEnd.startState != null && plusEnd.startState != plusStart)
				|| plusStart.ruleIndex != entry.ruleIndex || plusEnd.ruleIndex != entry.ruleIndex
				|| plusLoop.ruleIndex != entry.ruleIndex || plusStart.getNumberOfTransitions() < 1
				|| singleEpsTarget(plusEnd) != plusLoop || plusLoop.getNumberOfTransitions() != 2
				|| !isPlainEpsilon(plusLoop.transition(0)) || !isPlainEpsilon(plusLoop.transition(1))
				|| plusLoop.transition(0).target != plusStart
				|| !(plusLoop.transition(1).target instanceof LoopEndState)) { return null; }
		LoopEndState plusLoopEnd = (LoopEndState) plusLoop.transition(1).target;
		return (plusLoopEnd.loopBackState == plusLoop && plusLoopEnd.ruleIndex == entry.ruleIndex
			&& singleEpsTarget(plusLoopEnd) == starEnd) ? plusStart : null;
	}

	private static boolean trySimplifyNestedOptional(@NotNull ATN atn, @NotNull ATNState s,
													 @NotNull int[] inDegree, @NotNull byte[] rulePurity)
	{
		BasicBlockStartState inner = matchNestedOptional(s);
		if (inner == null) { return false; }
		BasicBlockStartState outer = (BasicBlockStartState) s;
		BlockEndState outerEnd = outer.endState, innerEnd = inner.endState;
		if (inDegree[inner.stateNumber] != 1 || inDegree[outerEnd.stateNumber] != 2
				|| outerEnd.getNumberOfTransitions() > 1) { return false; }
		if (outerEnd.getNumberOfTransitions() == 1) {
			ATNState outTarget = transitionTarget(outerEnd.transition(0));
			if (outTarget == outer || outTarget == outerEnd) { return false; }
		}
		if (!isPureGreedySubgraph(atn, inner, innerEnd, inner.ruleIndex, rulePurity, null)) { return false; }
		redirectEdges(atn.states, outer, inner);
		replaceTransitions(innerEnd, outerEnd);
		outer.endState = null;
		outerEnd.startState = null;
		inDegree[inner.stateNumber] = inDegree[outer.stateNumber];
		disposeState(atn, outer, inDegree);
		disposeState(atn, outerEnd, inDegree);
		return true;
	}

	private static boolean trySimplifyPlusInStar(@NotNull ATN atn, @NotNull ATNState s, @NotNull int[] inDegree,
												 @NotNull byte[] rulePurity, @NotNull List<ATNState> bodyStates)
	{
		PlusBlockStartState plusStart = matchPlusInStar(s);
		if (plusStart == null) { return false; }
		StarLoopEntryState entry = (StarLoopEntryState) s;
		StarBlockStartState starStart = (StarBlockStartState) entry.transition(0).target;
		BlockEndState starEnd = starStart.endState, plusEnd = plusStart.endState;
		PlusLoopbackState plusLoop = plusStart.loopBackState;
		LoopEndState plusLoopEnd = (LoopEndState) plusLoop.transition(1).target;
		if (inDegree[starStart.stateNumber] != 1 || inDegree[plusStart.stateNumber] != 2
				|| inDegree[plusLoop.stateNumber] != 1 || inDegree[plusLoopEnd.stateNumber] != 1
				|| inDegree[starEnd.stateNumber] != 1 || inDegree[entry.loopBackState.stateNumber] != 1) { return false; }
		bodyStates.clear();
		if (!isPureGreedySubgraph(atn, plusStart, plusEnd, entry.ruleIndex, rulePurity, bodyStates)) { return false; }
		int edgesToPlusEnd = countEdgesTo(bodyStates, plusEnd);
		if (edgesToPlusEnd == 0 || edgesToPlusEnd != inDegree[plusEnd.stateNumber]) { return false; }
		redirectEdges(bodyStates, plusEnd, starEnd);
		replaceTransitions(starStart, plusStart);
		if (starStart.getNumberOfTransitions() > 1 && starStart.decision < 0) {
			starStart.sll = plusStart.sll;
			atn.defineDecisionState(starStart);
		}
		plusStart.endState = null;
		plusStart.loopBackState = null;
		plusEnd.startState = null;
		plusLoopEnd.loopBackState = null;
		inDegree[starEnd.stateNumber] = edgesToPlusEnd;
		disposeState(atn, plusStart, inDegree);
		disposeState(atn, plusEnd, inDegree);
		disposeState(atn, plusLoop, inDegree);
		disposeState(atn, plusLoopEnd, inDegree);
		return true;
	}

	private static boolean isPureGreedySubgraph(@NotNull ATN atn, @NotNull ATNState start, @NotNull ATNState stop,
												int ruleIndex, @NotNull byte[] rulePurity,
												@Nullable List<ATNState> outBodyStates)
	{
		boolean trackRoot = ruleIndex >= 0 && ruleIndex < rulePurity.length;
		byte prevRoot = trackRoot ? rulePurity[ruleIndex] : PURITY_UNKNOWN;
		if (trackRoot) { rulePurity[ruleIndex] = PURITY_VISITING; }
		try {
			BitSet visited = new BitSet(atn.states.size());
			List<ATNState> work = new ArrayList<ATNState>();
			visited.set(start.stateNumber);
			work.add(start);
			for (int wi = 0; wi < work.size(); wi++) {
				ATNState cur = work.get(wi);
				if (outBodyStates != null) { outBodyStates.add(cur); }
				if (cur instanceof RuleStopState || cur.ruleIndex != ruleIndex
						|| (cur != start && cur instanceof DecisionState && ((DecisionState) cur).nonGreedy)) {
					return false;
				}
				for (int i = 0, n = cur.getNumberOfTransitions(); i < n; i++) {
					Transition t = cur.transition(i);
					int type = t.getSerializationType();
					if (type == Transition.ACTION || type == Transition.PREDICATE || type == Transition.PRECEDENCE
							|| (t instanceof RuleTransition && !isPureGreedyFragment(atn, ((RuleTransition) t).ruleIndex, rulePurity))) {
						return false;
					}
					ATNState next = transitionTarget(t);
					if (next == null) { return false; }
					if (next != stop && !visited.get(next.stateNumber)) {
						visited.set(next.stateNumber);
						work.add(next);
					}
				}
			}
			return true;
		}
		finally {
			if (trackRoot) { rulePurity[ruleIndex] = prevRoot; }
		}
	}

	private static boolean isPureGreedyFragment(@NotNull ATN atn, int ruleIndex, @NotNull byte[] rulePurity) {
		if (ruleIndex < 0 || ruleIndex >= rulePurity.length) { return false; }
		byte state = rulePurity[ruleIndex];
		if (state != PURITY_UNKNOWN) { return state == PURITY_PURE; }
		RuleStartState start = atn.ruleToStartState[ruleIndex];
		RuleStopState stop = atn.ruleToStopState != null ? atn.ruleToStopState[ruleIndex] : null;
		boolean ok = start != null && stop != null && isPureGreedySubgraph(atn, start, stop, ruleIndex, rulePurity, null);
		rulePurity[ruleIndex] = ok ? PURITY_PURE : PURITY_IMPURE;
		return ok;
	}

	private static void computeInDegrees(@NotNull ATN atn, @NotNull int[] inDegree) {
		Arrays.fill(inDegree, 0);
		for (ATNState s : atn.states) {
			if (s == null) { continue; }
			for (int j = 0, m = s.getNumberOfTransitions(); j < m; j++) {
				ATNState tgt = transitionTarget(s.transition(j));
				if (tgt != null && tgt.stateNumber >= 0 && tgt.stateNumber < inDegree.length) {
					inDegree[tgt.stateNumber]++;
				}
			}
		}
	}

	private static int countEdgesTo(@NotNull List<ATNState> states, @NotNull ATNState target) {
		int count = 0;
		for (ATNState s : states) {
			for (int j = 0, m = s.getNumberOfTransitions(); j < m; j++) {
				if (transitionTarget(s.transition(j)) == target) { count++; }
			}
		}
		return count;
	}

	private static void redirectEdges(@NotNull List<ATNState> states, @NotNull ATNState from, @NotNull ATNState to) {
		for (ATNState s : states) {
			if (s == null) { continue; }
			for (int j = 0, m = s.getNumberOfTransitions(); j < m; j++) {
				Transition t = s.transition(j);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					if (rt.followState == from) { rt.followState = to; s.setTransition(j, rt); }
				}
				else if (t.target == from) { t.target = to; s.setTransition(j, t); }
			}
		}
	}

	private static void replaceTransitions(@NotNull ATNState dst, @NotNull ATNState src) {
		for (int i = dst.getNumberOfTransitions() - 1; i >= 0; i--) { dst.removeTransition(i); }
		for (int i = 0, n = src.getNumberOfTransitions(); i < n; i++) { dst.addTransition(src.transition(i)); }
	}

	private static void disposeState(@NotNull ATN atn, @NotNull ATNState s, @NotNull int[] inDegree) {
		for (int i = s.getNumberOfTransitions() - 1; i >= 0; i--) { s.removeTransition(i); }
		inDegree[s.stateNumber] = 0;
		atn.removeState(s);
	}

	private static void pruneAndRenumberDecisions(@NotNull ATN atn) {
		List<DecisionState> decisions = atn.decisionToState;
		List<ATNState> states = atn.states;
		int write = 0;
		for (int i = 0, n = decisions.size(); i < n; i++) {
			DecisionState d = decisions.get(i);
			if (d != null && d.stateNumber >= 0 && d.stateNumber < states.size() && states.get(d.stateNumber) == d) {
				d.decision = write;
				if (write != i) { decisions.set(write, d); }
				write++;
			}
			else if (d != null) { d.decision = -1; }
		}
		if (write < decisions.size()) { decisions.subList(write, decisions.size()).clear(); }
		DFA[] nextDfas = new DFA[write];
		for (int i = 0; i < write; i++) {
			nextDfas[i] = new DFA(decisions.get(i), i);
		}
		atn.decisionToDFA = nextDfas;
	}
}
