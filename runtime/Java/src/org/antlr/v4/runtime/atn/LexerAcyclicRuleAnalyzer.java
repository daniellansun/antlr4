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
 * Package-private pure-ATN static acyclicity analyzer for lexer {@link ATNState}s.
 *
 * <p>Uses an iterative 3-color DFS over both raw and optimized ATN transitions
 * (including {@link RuleTransition#target} and {@link RuleTransition#followState})
 * to prove which lexer ATN states have strictly finite DAG reachable subgraphs.
 * Indexed directly by {@link ATNState#stateNumber} (never trusting uninitialized
 * {@link ATNState#ruleIndex} in synthetic ATNs) and cached once per lexer
 * {@link ATN} (keyed by {@link ATN#structuralEpoch()}) so
 * {@link LexerStaticFastPathAnalyzer} proves keyword/operator prefix DFA states
 * statically acyclic in O(nConfigs) with zero heap allocation during cold DFA
 * construction.</p>
 */
final class LexerAcyclicRuleAnalyzer {

	private static final byte UNVISITED = 0;
	private static final byte VISITING = 1;
	private static final byte ACYCLIC = 2;
	private static final byte CYCLIC = 3;

	static final class Cache {
		final int structuralEpoch;
		final boolean[] acyclicStates;

		Cache(int structuralEpoch, @NotNull boolean[] acyclicStates) {
			this.structuralEpoch = structuralEpoch;
			this.acyclicStates = acyclicStates;
		}
	}

	private LexerAcyclicRuleAnalyzer() {
	}

	@Nullable
	static boolean[] getAcyclicLexerStates(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.LEXER || atn.states.isEmpty()) {
			return null;
		}
		final int epoch = atn.structuralEpoch();
		Cache cached = atn.lexerAcyclicRules;
		if (cached != null && cached.structuralEpoch == epoch) {
			return cached.acyclicStates;
		}
		synchronized (atn.modeToPredEdgesLock) {
			int curEpoch = atn.structuralEpoch();
			Cache locked = atn.lexerAcyclicRules;
			if (locked != null && locked.structuralEpoch == curEpoch) {
				return locked.acyclicStates;
			}
			boolean[] computed = computeAcyclicStates(atn);
			if (atn.structuralEpoch() == curEpoch) {
				atn.lexerAcyclicRules = new Cache(curEpoch, computed);
			}
			return computed;
		}
	}

	/**
	 * Returns {@code true} if {@code src} contains at least one lexer rule
	 * alternative whose every configuration in {@code src} sits at root
	 * ({@link PredictionContext#isEmpty()}) in a statically proven acyclic
	 * {@link ATNState}. Because non-epsilon transitions strictly decrease the
	 * finite remaining path length of every configuration in an acyclic DAG
	 * without changing {@code alt}, {@code reach.equals(src)} is impossible for
	 * every input symbol.
	 */
	static boolean hasPureAcyclicAlt(@NotNull ATNConfigSet src,
									 int nConfigs,
									 @NotNull boolean[] acyclicStates)
	{
		long seenAcyclic = 0L;
		long seenNonAcyclic = 0L;
		boolean hasHighAlt = false;
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNConfig c = src.get(ci);
			int alt = c.getAlt();
			if (alt <= 0 || alt >= 64) {
				hasHighAlt = true;
				continue;
			}
			long bit = 1L << alt;
			if (isRootAcyclic(c, acyclicStates)) {
				seenAcyclic |= bit;
			}
			else {
				seenNonAcyclic |= bit;
			}
		}
		if ((seenAcyclic & ~seenNonAcyclic) != 0L) {
			return true;
		}
		return hasHighAlt && hasPureAcyclicHighAlt(src, nConfigs, acyclicStates);
	}

	private static boolean hasPureAcyclicHighAlt(@NotNull ATNConfigSet src,
												 int nConfigs,
												 @NotNull boolean[] acyclicStates)
	{
		for (int ci = 0; ci < nConfigs; ci++) {
			ATNConfig c = src.get(ci);
			int alt = c.getAlt();
			if ((alt > 0 && alt < 64) || !isRootAcyclic(c, acyclicStates)) {
				continue;
			}
			boolean pure = true;
			for (int k = 0; k < nConfigs; k++) {
				if (k == ci) {
					continue;
				}
				ATNConfig other = src.get(k);
				if (other.getAlt() == alt && !isRootAcyclic(other, acyclicStates)) {
					pure = false;
					break;
				}
			}
			if (pure) {
				return true;
			}
		}
		return false;
	}

	static boolean isRootAcyclic(@NotNull ATNConfig c, @NotNull boolean[] acyclicStates) {
		if (!c.getContext().isEmpty()) {
			return false;
		}
		int sn = c.getState().stateNumber;
		return sn >= 0 && sn < acyclicStates.length && acyclicStates[sn];
	}

	@NotNull
	private static boolean[] computeAcyclicStates(@NotNull ATN atn) {
		final int nStates = atn.states.size();
		final boolean[] acyclic = new boolean[nStates];
		if (nStates == 0) {
			return acyclic;
		}
		ATNState[] snap = atn.statesSnapshot;
		if (snap == null || snap.length != nStates) {
			snap = atn.states.toArray(new ATNState[nStates]);
		}
		final byte[] color = new byte[nStates];
		final int initCap = Math.min(nStates, 64);
		final int[][] stacks = new int[][] { new int[initCap], new int[initCap] };

		for (int id = 0; id < nStates; id++) {
			ATNState st = snap[id];
			if (st == null || st.stateNumber != id) {
				color[id] = CYCLIC;
				continue;
			}
			if (color[id] == UNVISITED) {
				runDfs(snap, nStates, color, id, stacks);
			}
			acyclic[id] = color[id] == ACYCLIC;
		}
		return acyclic;
	}

	/**
	 * Runs iterative 3-color DFS from {@code rootId}, growing
	 * {@code stacks[0]} (state IDs) and {@code stacks[1]} (edge cursors) in
	 * place when deeper paths are encountered.
	 */
	private static void runDfs(@NotNull ATNState[] states,
							   int nStates,
							   @NotNull byte[] color,
							   int rootId,
							   @NotNull int[][] stacks)
	{
		int[] stackState = stacks[0];
		int[] stackEdge = stacks[1];
		int sp = 0;
		color[rootId] = VISITING;
		stackState[sp] = rootId;
		stackEdge[sp] = 0;
		sp++;

		while (sp > 0) {
			int top = sp - 1;
			int uId = stackState[top];
			ATNState u = states[uId];
			if (u == null) {
				markStackCyclic(color, stackState, sp);
				break;
			}
			int tCount = u.getNumberOfTransitions();
			int oCount = u.isOptimized() ? u.getNumberOfOptimizedTransitions() : 0;
			int totalSlots = (tCount + oCount) << 1;
			int e = stackEdge[top];
			boolean pushed = false;
			boolean cyclic = false;
			while (e < totalSlots) {
				int trIdx = e >>> 1;
				boolean isFollow = (e & 1) != 0;
				e++;
				Transition tr = trIdx < tCount ? u.transition(trIdx) : u.getOptimizedTransition(trIdx - tCount);
				if (tr == null) {
					cyclic = true;
					break;
				}
				ATNState target;
				if (isFollow) {
					if (!(tr instanceof RuleTransition)) {
						continue;
					}
					target = ((RuleTransition) tr).followState;
				}
				else {
					target = tr.target;
				}
				if (target == null || target.stateNumber < 0 || target.stateNumber >= nStates
						|| states[target.stateNumber] != target) {
					cyclic = true;
					break;
				}
				int vId = target.stateNumber;
				byte vc = color[vId];
				if (vc == VISITING || vc == CYCLIC) {
					cyclic = true;
					break;
				}
				if (vc == UNVISITED) {
					stackEdge[top] = e;
					if (sp == stackState.length) {
						int nextLen = Math.min(nStates, stackState.length << 1);
						if (nextLen <= stackState.length) {
							nextLen = stackState.length + 1;
						}
						stackState = Arrays.copyOf(stackState, nextLen);
						stackEdge = Arrays.copyOf(stackEdge, nextLen);
						stacks[0] = stackState;
						stacks[1] = stackEdge;
					}
					color[vId] = VISITING;
					stackState[sp] = vId;
					stackEdge[sp] = 0;
					sp++;
					pushed = true;
					break;
				}
			}
			if (cyclic) {
				markStackCyclic(color, stackState, sp);
				break;
			}
			if (!pushed) {
				color[uId] = ACYCLIC;
				sp--;
			}
		}
	}

	private static void markStackCyclic(@NotNull byte[] color, @NotNull int[] stackState, int sp) {
		for (int i = 0; i < sp; i++) {
			color[stackState[i]] = CYCLIC;
		}
	}
}
