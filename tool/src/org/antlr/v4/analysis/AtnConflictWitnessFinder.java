/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic, step-budgeted bounded ATN static ambiguity and SLL-to-LL
 * conflict witness finder ({@code NG6} Part A).
 *
 * <p>Uses zero wall-clock timers for 100% deterministic CI reproducibility.
 * Skips LL(1)-disjoint decisions, non-greedy decisions, and synthetic
 * precedence star loops; runs shortest-first parallel-configuration BFS
 * under strict per-decision and global expansion caps; applies exact
 * {@code (state, context)} conflict detection; and runs step-budgeted
 * product-BFS to synthesize unifying ambiguity suffixes {@code u · w · v} or
 * non-unifying SLL-to-LL failover suffixes {@code u · w · v1}.</p>
 *
 * @since 4.13.2.25
 */
public final class AtnConflictWitnessFinder {

	/** Maximum lookahead token depth explored per decision. */
	public static final int MAX_LOOKAHEAD_DEPTH = 12;
	/** Maximum BFS configuration-set states expanded per decision. */
	public static final int MAX_BFS_STATES_PER_DECISION = 1024;
	/** Maximum ATN configurations permitted in a single BFS state. */
	public static final int MAX_CONFIGS_PER_BFS_STATE = 256;
	/** Maximum cumulative expansion steps across an entire grammar scan. */
	public static final int MAX_TOTAL_EXPANSION_STEPS = 250_000;
	/** Maximum expansion steps allocated to any single decision. */
	private static final int MAX_STEPS_PER_DECISION = 25_000;
	/** Maximum call-stack depth inside ATN epsilon closure. */
	private static final int MAX_CLOSURE_DEPTH = 32;
	/** Maximum token depth for unifying-suffix product BFS. */
	public static final int MAX_SUFFIX_DEPTH = 12;
	/** Maximum product states expanded while searching for a unifying suffix. */
	public static final int MAX_SUFFIX_STATES = 512;

	private AtnConflictWitnessFinder() {
	}

	/**
	 * Unverified candidate conflict witness produced by bounded ATN BFS prior
	 * to constructive runtime verification by {@link ConflictWitnessVerifier}.
	 *
	 * @since 4.13.2.25
	 */
	public static final class CandidateWitness {
		/** Conflicting ATN decision state. */
		public final DecisionState decision;
		/** Start rule index from which {@link #fullWitness} is parsed. */
		public final int startRuleIndex;
		/** Minimal token prefix reaching {@link #decision} from {@link #startRuleIndex}. */
		public final int[] prefixTokens;
		/** Shortest lookahead token sequence triggering the conflict. */
		public final int[] conflictLookahead;
		/** Synthesized unifying or failover suffix completing the sentence. */
		public final int[] suffixTokens;
		/** Concatenated full witness token sequence {@code prefix + lookahead + suffix}. */
		public final int[] fullWitness;
		/** 1-based alternative indices involved in the detected conflict. */
		public final BitSet conflictingAlts;
		/** {@code true} when a unifying suffix common to both conflicting alternatives was found. */
		public final boolean unifyingSuffixFound;
		/** {@code true} when search stopped early due to deterministic step-budget exhaustion. */
		public final boolean budgetTruncated;

		CandidateWitness(DecisionState decision,
						 int startRuleIndex,
						 int[] prefixTokens,
						 int[] conflictLookahead,
						 int[] suffixTokens,
						 BitSet conflictingAlts,
						 boolean unifyingSuffixFound,
						 boolean budgetTruncated)
		{
			this.decision = decision;
			this.startRuleIndex = startRuleIndex;
			this.prefixTokens = prefixTokens;
			this.conflictLookahead = conflictLookahead;
			this.suffixTokens = suffixTokens;
			this.conflictingAlts = conflictingAlts;
			this.unifyingSuffixFound = unifyingSuffixFound;
			this.budgetTruncated = budgetTruncated;
			int[] uw = MinDerivationTable.concat(prefixTokens, conflictLookahead);
			this.fullWitness = MinDerivationTable.concat(uw, suffixTokens);
		}
	}

	/**
	 * Searches every eligible non-LL(1) parser decision in {@code g} for
	 * shortest candidate ambiguity or SLL-to-LL conflict witnesses.
	 *
	 * @param g processed parser or combined grammar
	 * @param minTable precomputed Knuth shortest-derivation table
	 * @return ordered candidate witnesses
	 * @since 4.13.2.25
	 */
	public static List<CandidateWitness> findCandidates(Grammar g, MinDerivationTable minTable) {
		List<CandidateWitness> out = new ArrayList<CandidateWitness>();
		if (g == null || g.isLexer() || g.atn == null || minTable == null) {
			return out;
		}
		ATN atn = g.atn;
		int[] reps = WitnessSentenceBuilder.computeParserTokenRepresentatives(atn);
		if (reps.length == 0) {
			return out;
		}
		ATNState[][] ruleCallers = buildRuleCallers(atn);
		int[] globalBudget = new int[] { MAX_TOTAL_EXPANSION_STEPS };
		for (int d = 0, n = atn.decisionToState.size(); d < n; d++) {
			if (globalBudget[0] <= 0) {
				break;
			}
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy || ds.getNumberOfTransitions() < 2) {
				continue;
			}
			if (MinDerivationTable.isSyntheticPrecedenceStar(g, ds) || isLl1Disjoint(atn, ds)) {
				continue;
			}
			int decisionAlloc = Math.min(MAX_STEPS_PER_DECISION, globalBudget[0]);
			int[] decBudget = new int[] { decisionAlloc };
			CandidateWitness cw = searchDecision(atn, ds, minTable, reps, ruleCallers, decBudget);
			globalBudget[0] -= (decisionAlloc - Math.max(0, decBudget[0]));
			if (cw != null) {
				out.add(cw);
			}
		}
		return out;
	}

	private static ATNState[][] buildRuleCallers(ATN atn) {
		int nRules = atn.ruleToStartState.length;
		List<List<ATNState>> lists = new ArrayList<List<ATNState>>(nRules);
		for (int r = 0; r < nRules; r++) {
			lists.add(null);
		}
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int r = rt.target.ruleIndex;
					if (r >= 0 && r < nRules && rt.followState != null) {
						List<ATNState> list = lists.get(r);
						if (list == null) {
							list = new ArrayList<ATNState>(4);
							lists.set(r, list);
						}
						if (!list.contains(rt.followState)) {
							list.add(rt.followState);
						}
					}
				}
			}
		}
		ATNState[][] res = new ATNState[nRules][];
		for (int r = 0; r < nRules; r++) {
			List<ATNState> list = lists.get(r);
			res[r] = list != null ? list.toArray(new ATNState[list.size()]) : new ATNState[0];
		}
		return res;
	}

	private static boolean isLl1Disjoint(ATN atn, DecisionState ds) {
		int nAlts = ds.getNumberOfTransitions();
		IntervalSet seen = new IntervalSet();
		LL1Analyzer ll1 = new LL1Analyzer(atn);
		for (int i = 0; i < nAlts; i++) {
			IntervalSet s = ll1.LOOK(ds.transition(i).target, PredictionContext.EMPTY_LOCAL);
			if (s.contains(Token.EPSILON) || s.intersects(seen)) {
				return false;
			}
			seen.addAll(s);
		}
		return true;
	}

	private static final class BfsNode {
		final ATNConfigSet configs;
		final int[] path;

		BfsNode(ATNConfigSet configs, int[] path) {
			this.configs = configs;
			this.path = path;
		}
	}

	private static CandidateWitness searchDecision(ATN atn,
												   DecisionState ds,
												   MinDerivationTable minTable,
												   int[] reps,
												   ATNState[][] ruleCallers,
												   int[] stepBudget)
	{
		int[] prefix = minTable.getMinPrefixTokens(ds.stateNumber);
		int startRule = minTable.getPrefixStartRule(ds.stateNumber);
		if (prefix == null || startRule < 0) {
			prefix = new int[0];
			startRule = ds.ruleIndex >= 0 ? ds.ruleIndex : 0;
		}

		ATNConfigSet startSet = new ATNConfigSet();
		int nAlts = ds.getNumberOfTransitions();
		for (int a = 0; a < nAlts && stepBudget[0] > 0; a++) {
			ATNConfig init = ATNConfig.create(ds.transition(a).target, a + 1, PredictionContext.EMPTY_LOCAL);
			closure(atn, init, startSet, ruleCallers, stepBudget);
		}
		if (startSet.size() > MAX_CONFIGS_PER_BFS_STATE) {
			return null;
		}

		ArrayDeque<BfsNode> queue = new ArrayDeque<BfsNode>(64);
		Set<ATNConfigSet> visited = new HashSet<ATNConfigSet>(128);
		queue.add(new BfsNode(startSet, new int[0]));
		visited.add(startSet);
		int expanded = 0;

		while (!queue.isEmpty() && expanded < MAX_BFS_STATES_PER_DECISION && stepBudget[0] > 0) {
			BfsNode node = queue.poll();
			expanded++;
			BitSet conflictAlts = detectConflictAlts(node.configs);
			if (conflictAlts != null) {
				return buildCandidateWithSuffix(
					atn, ds, startRule, prefix, node.path, node.configs, conflictAlts, minTable, reps, stepBudget);
			}
			if (node.path.length >= MAX_LOOKAHEAD_DEPTH) {
				continue;
			}
			for (int ri = 0; ri < reps.length && stepBudget[0] > 0; ri++) {
				int tok = reps[ri];
				stepBudget[0]--;
				ATNConfigSet next = step(atn, node.configs, tok, ruleCallers, stepBudget);
				if (next == null || next.isEmpty() || next.size() > MAX_CONFIGS_PER_BFS_STATE) {
					continue;
				}
				int uniqueAlt = getUniqueAlt(next);
				if (uniqueAlt != ATN.INVALID_ALT_NUMBER) {
					continue;
				}
				if (visited.add(next)) {
					queue.add(new BfsNode(next, MinDerivationTable.append(node.path, tok)));
				}
			}
		}
		return null;
	}

	private static CandidateWitness buildCandidateWithSuffix(ATN atn,
															 DecisionState ds,
															 int startRule,
															 int[] prefix,
															 int[] conflictPath,
															 ATNConfigSet conflictSet,
															 BitSet conflictAlts,
															 MinDerivationTable minTable,
															 int[] reps,
															 int[] stepBudget)
	{
		int alt1 = conflictAlts.nextSetBit(0);
		int alt2 = conflictAlts.nextSetBit(alt1 + 1);
		ATNConfig c1 = null;
		ATNConfig c2 = null;
		for (int i = 0, n = conflictSet.size(); i < n; i++) {
			ATNConfig c = conflictSet.get(i);
			if (c.getAlt() == alt1 && c1 == null) {
				c1 = c;
			}
			else if (c.getAlt() == alt2 && c2 == null) {
				c2 = c;
			}
		}
		if (c1 != null && c2 != null) {
			int[] unified = AtnConflictSuffixFinder.findUnifyingSuffix(atn, c1, c2, minTable, reps, stepBudget);
			if (unified != null) {
				return new CandidateWitness(ds, startRule, prefix, conflictPath, unified, conflictAlts, true, stepBudget[0] <= 0);
			}
		}
		// Non-unifying (potential SLL->LL failover): complete alt1 via minSuffix
		int[] fallbackSuffix = c1 != null ? AtnConflictSuffixFinder.completeConfigToStop(c1, minTable) : new int[0];
		if (fallbackSuffix == null) {
			fallbackSuffix = new int[0];
		}
		return new CandidateWitness(ds, startRule, prefix, conflictPath, fallbackSuffix, conflictAlts, false, stepBudget[0] <= 0);
	}

	private static ATNConfigSet step(ATN atn, ATNConfigSet source, int tok, ATNState[][] ruleCallers, int[] stepBudget) {
		ATNConfigSet next = new ATNConfigSet();
		int maxTok = atn.maxTokenType;
		for (int i = 0, n = source.size(); i < n && stepBudget[0] > 0; i++) {
			ATNConfig c = source.get(i);
			ATNState s = c.getState();
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (!tr.isEpsilon() && tr.matches(tok, 1, maxTok)) {
					ATNConfig moved = c.transform(tr.target, false);
					closure(atn, moved, next, ruleCallers, stepBudget);
					if (next.size() > MAX_CONFIGS_PER_BFS_STATE) {
						return null;
					}
				}
			}
		}
		return next;
	}

	private static void closure(ATN atn, ATNConfig root, ATNConfigSet out, ATNState[][] ruleCallers, int[] stepBudget) {
		ArrayDeque<ATNConfig> work = new ArrayDeque<ATNConfig>(32);
		ArrayDeque<Integer> depths = new ArrayDeque<Integer>(32);
		Set<ATNConfig> seen = new HashSet<ATNConfig>(64);
		work.add(root);
		depths.add(Integer.valueOf(0));
		seen.add(root);
		while (!work.isEmpty() && stepBudget[0] > 0 && out.size() <= MAX_CONFIGS_PER_BFS_STATE) {
			stepBudget[0]--;
			ATNConfig c = work.poll();
			int depth = depths.poll().intValue();
			ATNState s = c.getState();
			if (!s.onlyHasEpsilonTransitions()) {
				out.add(c);
			}
			if (s instanceof RuleStopState) {
				closureRuleStop(atn, c, depth, s, out, ruleCallers, work, depths, seen);
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (!tr.isEpsilon()) {
					continue;
				}
				ATNConfig next;
				int nextDepth = depth;
				if (tr instanceof RuleTransition) {
					if (depth >= MAX_CLOSURE_DEPTH) {
						continue;
					}
					RuleTransition rt = (RuleTransition) tr;
					PredictionContext newCtx = c.getContext().getChild(rt.followState.stateNumber);
					next = c.transform(rt.target, newCtx, false);
					nextDepth = depth + 1;
				}
				else {
					next = c.transform(tr.target, false);
				}
				if (seen.add(next)) {
					work.add(next);
					depths.add(Integer.valueOf(nextDepth));
				}
			}
		}
	}

	private static void closureRuleStop(ATN atn,
										ATNConfig c,
										int depth,
										ATNState s,
										ATNConfigSet out,
										ATNState[][] ruleCallers,
										ArrayDeque<ATNConfig> work,
										ArrayDeque<Integer> depths,
										Set<ATNConfig> seen)
	{
		PredictionContext ctx = c.getContext();
		if (ctx != null && !ctx.isEmpty()) {
			int nextDepth = Math.max(0, depth - 1);
			for (int i = 0, sz = ctx.size(); i < sz; i++) {
				int ret = ctx.getReturnState(i);
				if (ret == PredictionContext.EMPTY_FULL_STATE_KEY
						|| ret == PredictionContext.EMPTY_LOCAL_STATE_KEY
						|| ret < 0 || ret >= atn.states.size()) {
					continue;
				}
				ATNConfig up = c.transform(atn.states.get(ret), ctx.getParent(i), false);
				if (seen.add(up)) {
					work.add(up);
					depths.add(Integer.valueOf(nextDepth));
				}
			}
		}
		else {
			out.add(c);
			int rIdx = s.ruleIndex;
			if (rIdx >= 0 && rIdx < ruleCallers.length) {
				ATNState[] callers = ruleCallers[rIdx];
				for (int ci = 0; ci < callers.length; ci++) {
					ATNConfig up = c.transform(callers[ci], PredictionContext.EMPTY_LOCAL, false);
					if (seen.add(up)) {
						work.add(up);
						depths.add(Integer.valueOf(depth));
					}
				}
			}
		}
	}

	private static final class StateContextKey {
		final int stateNumber;
		final PredictionContext context;
		final int hash;

		StateContextKey(int stateNumber, PredictionContext context) {
			this.stateNumber = stateNumber;
			this.context = context;
			this.hash = 31 * stateNumber + (context != null ? context.hashCode() : 0);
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
			if (!(o instanceof StateContextKey)) {
				return false;
			}
			StateContextKey other = (StateContextKey) o;
			if (this.stateNumber != other.stateNumber) {
				return false;
			}
			return this.context == other.context
				|| (this.context != null && this.context.equals(other.context));
		}
	}

	private static BitSet detectConflictAlts(ATNConfigSet configs) {
		Map<StateContextKey, BitSet> stateCtxToAlts = new HashMap<StateContextKey, BitSet>(configs.size() * 2);
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			StateContextKey key = new StateContextKey(c.getState().stateNumber, c.getContext());
			BitSet alts = stateCtxToAlts.get(key);
			if (alts == null) {
				alts = new BitSet();
				stateCtxToAlts.put(key, alts);
			}
			alts.set(c.getAlt());
			if (alts.cardinality() >= 2) {
				return alts;
			}
		}
		return null;
	}

	private static int getUniqueAlt(ATNConfigSet configs) {
		int alt = ATN.INVALID_ALT_NUMBER;
		for (int i = 0, n = configs.size(); i < n; i++) {
			int a = configs.get(i).getAlt();
			if (alt == ATN.INVALID_ALT_NUMBER) {
				alt = a;
			}
			else if (a != alt) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}
		return alt;
	}
}
