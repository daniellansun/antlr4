/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SingletonPredictionContext;
import org.antlr.v4.runtime.atn.Transition;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Package-private unifying-suffix product-BFS and rule-stop completion helper
 * for {@link AtnConflictWitnessFinder} ({@code NG6} Part A).
 *
 * @since 4.13.2.25
 */
final class AtnConflictSuffixFinder {

	private AtnConflictSuffixFinder() {
	}

	private static final class PairNode {
		final ATNState s1;
		final ATNState s2;
		final int[] path;

		PairNode(ATNState s1, ATNState s2, int[] path) {
			this.s1 = s1;
			this.s2 = s2;
			this.path = path;
		}
	}

	static int[] findUnifyingSuffix(ATN atn,
									ATNConfig c1,
									ATNConfig c2,
									MinDerivationTable minTable,
									int[] reps,
									int[] stepBudget)
	{
		if (c1.getState().stateNumber == c2.getState().stateNumber) {
			return completeConfigToStop(c1, minTable);
		}
		ArrayDeque<PairNode> q = new ArrayDeque<PairNode>(64);
		Set<Long> visited = new HashSet<Long>(128);
		q.add(new PairNode(c1.getState(), c2.getState(), new int[0]));
		visited.add(pairKey(c1.getState().stateNumber, c2.getState().stateNumber));
		int expanded = 0;
		while (!q.isEmpty() && expanded < AtnConflictWitnessFinder.MAX_SUFFIX_STATES && stepBudget[0] > 0) {
			PairNode cur = q.poll();
			expanded++;
			stepBudget[0]--;
			if (cur.s1.stateNumber == cur.s2.stateNumber
					|| (cur.s1 instanceof RuleStopState && cur.s2 instanceof RuleStopState
						&& cur.s1.ruleIndex == cur.s2.ruleIndex)) {
				int[] tail = minTable.getMinSuffixTokens(cur.s1.stateNumber);
				return MinDerivationTable.concat(cur.path, tail != null ? tail : new int[0]);
			}
			if (cur.path.length >= AtnConflictWitnessFinder.MAX_SUFFIX_DEPTH) {
				continue;
			}
			Set<ATNState> eps1 = epsilonReach(cur.s1);
			Set<ATNState> eps2 = epsilonReach(cur.s2);
			for (ATNState a : eps1) {
				if (eps2.contains(a)) {
					int[] tail = minTable.getMinSuffixTokens(a.stateNumber);
					return MinDerivationTable.concat(cur.path, tail != null ? tail : new int[0]);
				}
			}
			for (int ri = 0; ri < reps.length && stepBudget[0] > 0; ri++) {
				stepBudget[0]--;
				int tok = reps[ri];
				ATNState n1 = firstTokenTarget(eps1, tok, atn.maxTokenType);
				if (n1 == null) {
					continue;
				}
				ATNState n2 = firstTokenTarget(eps2, tok, atn.maxTokenType);
				if (n2 == null) {
					continue;
				}
				long key = pairKey(n1.stateNumber, n2.stateNumber);
				if (visited.add(key)) {
					q.add(new PairNode(n1, n2, MinDerivationTable.append(cur.path, tok)));
				}
			}
		}
		return null;
	}

	static int[] completeConfigToStop(ATNConfig c, MinDerivationTable minTable) {
		int[] seq = minTable.getMinSuffixTokens(c.getState().stateNumber);
		if (seq == null) {
			return null;
		}
		PredictionContext ctx = c.getContext();
		int guard = 0;
		while (ctx != null && !ctx.isEmpty() && ctx instanceof SingletonPredictionContext && guard++ < 16) {
			SingletonPredictionContext spc = (SingletonPredictionContext) ctx;
			int retState = spc.returnState;
			if (retState >= 0) {
				int[] retTail = minTable.getMinSuffixTokens(retState);
				if (retTail != null && seq.length + retTail.length <= MinDerivationTable.MAX_MIN_DERIVATION_LEN) {
					seq = MinDerivationTable.concat(seq, retTail);
				}
			}
			ctx = spc.parent;
		}
		return seq;
	}

	private static Set<ATNState> epsilonReach(ATNState start) {
		Set<ATNState> out = new HashSet<ATNState>(16);
		ArrayDeque<ATNState> work = new ArrayDeque<ATNState>(16);
		out.add(start);
		work.add(start);
		while (!work.isEmpty() && out.size() < 64) {
			ATNState s = work.poll();
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (tr.isEpsilon() && !(tr instanceof RuleTransition) && out.add(tr.target)) {
					work.add(tr.target);
				}
			}
		}
		return out;
	}

	private static ATNState firstTokenTarget(Set<ATNState> states, int tok, int maxTok) {
		for (ATNState s : states) {
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				if (!tr.isEpsilon() && tr.matches(tok, 1, maxTok)) {
					return tr.target;
				}
			}
		}
		return null;
	}

	private static long pairKey(int a, int b) {
		return (((long) a) << 32) | (b & 0xFFFFFFFFL);
	}
}
