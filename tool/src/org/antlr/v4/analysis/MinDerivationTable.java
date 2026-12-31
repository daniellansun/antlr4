/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Clean-room Knuth (1977) monotone hypergraph shortest-derivation table over
 * a parser {@link ATN} ({@code NG6} / {@code NG8}).
 *
 * <p>Computes bounded shortest non-EOF token sequences deriving every rule
 * ({@link #getMinRuleTokens(int)}), shortest suffixes from any ATN state to
 * its enclosing {@link RuleStopState} ({@link #getMinSuffixTokens(int)}), and
 * shortest concrete prefixes from grammar start/root rules to any reachable
 * ATN state ({@link #getMinPrefixTokens(int)}) while tracking precedence
 * feasibility across left-recursive {@link RuleTransition}s and clamping every
 * witness length at {@value #MAX_MIN_DERIVATION_LEN}.</p>
 *
 * @since 4.13.2.25
 */
public final class MinDerivationTable {

	/** Hard upper bound on any derived witness segment (prevents {@code 2^N} grammar bombs). */
	public static final int MAX_MIN_DERIVATION_LEN = 128;

	private static final int INF = Integer.MAX_VALUE / 4;
	private static final int[] EMPTY = new int[0];

	private final ATN atn;
	private final int[][] minRuleTokens;
	private final int[][] minSuffixTokens;
	private final int[][] minPrefixTokens;
	private final int[] prefixStartRule;
	private final int[] startRules;

	private MinDerivationTable(ATN atn,
							   int[][] minRuleTokens,
							   int[][] minSuffixTokens,
							   int[][] minPrefixTokens,
							   int[] prefixStartRule,
							   int[] startRules)
	{
		this.atn = atn;
		this.minRuleTokens = minRuleTokens;
		this.minSuffixTokens = minSuffixTokens;
		this.minPrefixTokens = minPrefixTokens;
		this.prefixStartRule = prefixStartRule;
		this.startRules = startRules;
	}

	/**
	 * Shared utility identifying synthetic precedence star loops emitted by
	 * {@link LeftRecursiveRule} transformation ({@code NG6}).
	 *
	 * @param g owning parser grammar
	 * @param s decision state to check
	 * @return {@code true} iff {@code s} is a synthetic precedence star loop
	 * @since 4.13.2.25
	 */
	public static boolean isSyntheticPrecedenceStar(Grammar g, DecisionState s) {
		if (g == null || !(s instanceof StarLoopEntryState) || s.getNumberOfTransitions() != 2) {
			return false;
		}
		Rule r = g.getRule(s.ruleIndex);
		if (!(r instanceof LeftRecursiveRule)) {
			return false;
		}
		ATNState exit = s.transition(1).target;
		return exit instanceof LoopEndState
			&& exit.epsilonOnlyTransitions
			&& exit.getNumberOfTransitions() == 1
			&& exit.transition(0).getClass() == EpsilonTransition.class
			&& exit.transition(0).target instanceof RuleStopState;
	}

	/**
	 * Computes shortest derivation tables for parser grammar {@code g}.
	 *
	 * @param g processed parser or combined grammar with built ATN
	 * @return immutable {@link MinDerivationTable}
	 * @since 4.13.2.25
	 */
	public static MinDerivationTable build(Grammar g) {
		ATN atn = g.atn;
		int nStates = atn.states.size();
		int nRules = atn.ruleToStartState.length;

		int[] suffixLen = new int[nStates];
		int[][] suffixToks = new int[nStates][];
		int[] ruleLen = new int[nRules];
		int[][] ruleToks = new int[nRules][];
		computeMinSuffixAndRules(atn, suffixLen, suffixToks, ruleLen, ruleToks);

		int[] startRules = findStartRules(atn);
		int[][] prefToks = new int[nStates][];
		int[] prefStartRule = new int[nStates];
		computeMinPrefixes(atn, startRules, ruleLen, ruleToks, prefToks, prefStartRule);

		return new MinDerivationTable(atn, ruleToks, suffixToks, prefToks, prefStartRule, startRules);
	}

	private static void computeMinSuffixAndRules(ATN atn,
												 int[] suffixLen,
												 int[][] suffixToks,
												 int[] ruleLen,
												 int[][] ruleToks)
	{
		int nStates = atn.states.size();
		int nRules = atn.ruleToStartState.length;
		int maxTok = atn.maxTokenType;

		Arrays.fill(suffixLen, INF);
		for (int i = 0; i < nStates; i++) {
			ATNState s = atn.states.get(i);
			if (s instanceof RuleStopState) {
				suffixLen[i] = 0;
				suffixToks[i] = EMPTY;
			}
		}
		Arrays.fill(ruleLen, INF);

		// Knuth monotone hypergraph fixed point: relax backward edges until convergence
		boolean changed = true;
		int pass = 0;
		int maxPasses = Math.max(16, nStates + nRules + 4);
		while (changed && pass++ < maxPasses) {
			changed = relaxSuffixPass(atn, nStates, nRules, maxTok, suffixLen, suffixToks, ruleLen, ruleToks);
			for (int r = 0; r < nRules; r++) {
				RuleStartState rs = atn.ruleToStartState[r];
				if (rs != null && suffixLen[rs.stateNumber] < ruleLen[r]) {
					ruleLen[r] = suffixLen[rs.stateNumber];
					ruleToks[r] = suffixToks[rs.stateNumber];
					changed = true;
				}
			}
		}
	}

	private static boolean relaxSuffixPass(ATN atn,
										   int nStates,
										   int nRules,
										   int maxTok,
										   int[] suffixLen,
										   int[][] suffixToks,
										   int[] ruleLen,
										   int[][] ruleToks)
	{
		boolean changed = false;
		for (int i = 0; i < nStates; i++) {
			ATNState s = atn.states.get(i);
			if (s == null || s instanceof RuleStopState) {
				continue;
			}
			int bestLen = suffixLen[i];
			int[] bestSeq = suffixToks[i];
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int callee = rt.target.ruleIndex;
					int follow = rt.followState.stateNumber;
					if (callee >= 0 && callee < nRules && follow >= 0 && follow < nStates
							&& ruleLen[callee] < INF && suffixLen[follow] < INF) {
						int cand = ruleLen[callee] + suffixLen[follow];
						if (cand <= MAX_MIN_DERIVATION_LEN && cand < bestLen) {
							bestLen = cand;
							bestSeq = concat(ruleToks[callee], suffixToks[follow]);
						}
					}
				}
				else if (tr.isEpsilon()) {
					int tgt = tr.target.stateNumber;
					if (tgt >= 0 && tgt < nStates && suffixLen[tgt] < bestLen) {
						bestLen = suffixLen[tgt];
						bestSeq = suffixToks[tgt];
					}
				}
				else {
					int tgt = tr.target.stateNumber;
					if (tgt < 0 || tgt >= nStates || suffixLen[tgt] >= INF) {
						continue;
					}
					int tok = firstNonEofToken(tr, maxTok);
					if (tok <= 0) {
						if (tr.matches(Token.EOF, Token.EOF, maxTok) && suffixLen[tgt] < bestLen) {
							bestLen = suffixLen[tgt];
							bestSeq = suffixToks[tgt];
						}
					}
					else {
						int cand = 1 + suffixLen[tgt];
						if (cand <= MAX_MIN_DERIVATION_LEN && cand < bestLen) {
							bestLen = cand;
							bestSeq = prepend(tok, suffixToks[tgt]);
						}
					}
				}
			}
			if (bestLen < suffixLen[i]) {
				suffixLen[i] = bestLen;
				suffixToks[i] = bestSeq;
				changed = true;
			}
		}
		return changed;
	}

	private static void computeMinPrefixes(ATN atn,
										   int[] startRules,
										   int[] ruleLen,
										   int[][] ruleToks,
										   int[][] prefToks,
										   int[] prefStartRule)
	{
		int nStates = atn.states.size();
		int nRules = atn.ruleToStartState.length;
		int maxTok = atn.maxTokenType;
		int[] prefLen = new int[nStates];
		int[] stateMinPrec = new int[nStates];
		Arrays.fill(prefLen, INF);
		Arrays.fill(prefStartRule, -1);
		Arrays.fill(stateMinPrec, Integer.MAX_VALUE);

		for (int sr : startRules) {
			RuleStartState rs = atn.ruleToStartState[sr];
			if (rs != null && prefLen[rs.stateNumber] == INF) {
				prefLen[rs.stateNumber] = 0;
				prefToks[rs.stateNumber] = EMPTY;
				prefStartRule[rs.stateNumber] = sr;
				stateMinPrec[rs.stateNumber] = 0;
			}
		}

		boolean changed = true;
		int pass = 0;
		int maxPasses = Math.max(16, nStates + nRules + 4);
		while (changed && pass++ < maxPasses) {
			changed = relaxPrefixPass(
				atn, nStates, nRules, maxTok, ruleLen, ruleToks, prefLen, prefToks, prefStartRule, stateMinPrec);
		}
	}

	private static boolean relaxPrefixPass(ATN atn,
										   int nStates,
										   int nRules,
										   int maxTok,
										   int[] ruleLen,
										   int[][] ruleToks,
										   int[] prefLen,
										   int[][] prefToks,
										   int[] prefStartRule,
										   int[] stateMinPrec)
	{
		boolean changed = false;
		for (int i = 0; i < nStates; i++) {
			if (prefLen[i] >= INF) {
				continue;
			}
			ATNState s = atn.states.get(i);
			if (s == null || s instanceof RuleStopState) {
				continue;
			}
			int curLen = prefLen[i];
			int[] curSeq = prefToks[i];
			int curStart = prefStartRule[i];
			int curPrec = stateMinPrec[i];
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof PrecedencePredicateTransition) {
					if (((PrecedencePredicateTransition) tr).precedence >= curPrec) {
						changed |= relaxPrefixTarget(
							tr.target.stateNumber, curLen, curSeq, curStart, curPrec, prefLen, prefToks, prefStartRule, stateMinPrec);
					}
				}
				else if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					changed |= relaxPrefixTarget(
						rt.target.stateNumber, curLen, curSeq, curStart, rt.precedence, prefLen, prefToks, prefStartRule, stateMinPrec);
					int calleeRule = rt.target.ruleIndex;
					if (calleeRule >= 0 && calleeRule < nRules && ruleLen[calleeRule] < INF) {
						int cand = curLen + ruleLen[calleeRule];
						if (cand <= MAX_MIN_DERIVATION_LEN) {
							changed |= relaxPrefixTarget(
								rt.followState.stateNumber, cand, concat(curSeq, ruleToks[calleeRule]),
								curStart, curPrec, prefLen, prefToks, prefStartRule, stateMinPrec);
						}
					}
				}
				else if (tr.isEpsilon()) {
					changed |= relaxPrefixTarget(
						tr.target.stateNumber, curLen, curSeq, curStart, curPrec, prefLen, prefToks, prefStartRule, stateMinPrec);
				}
				else {
					int tok = firstNonEofToken(tr, maxTok);
					int cand = curLen + 1;
					if (tok > 0 && cand <= MAX_MIN_DERIVATION_LEN) {
						changed |= relaxPrefixTarget(
							tr.target.stateNumber, cand, append(curSeq, tok),
							curStart, curPrec, prefLen, prefToks, prefStartRule, stateMinPrec);
					}
				}
			}
		}
		return changed;
	}

	private static boolean relaxPrefixTarget(int tgt,
											 int candLen,
											 int[] candSeq,
											 int candStart,
											 int candPrec,
											 int[] prefLen,
											 int[][] prefToks,
											 int[] prefStartRule,
											 int[] stateMinPrec)
	{
		if (candLen < prefLen[tgt] || (candLen == prefLen[tgt] && candPrec < stateMinPrec[tgt])) {
			prefLen[tgt] = candLen;
			prefToks[tgt] = candSeq;
			prefStartRule[tgt] = candStart;
			stateMinPrec[tgt] = candPrec;
			return true;
		}
		return false;
	}

	/**
	 * Returns a defensive copy of the shortest non-EOF token sequence deriving
	 * {@code ruleIndex}, or {@code null} if unreachable/unbounded.
	 *
	 * @param ruleIndex 0-based grammar rule index
	 * @return defensive copy of shortest deriving tokens, or {@code null}
	 */
	public int[] getMinRuleTokens(int ruleIndex) {
		int[] arr = ruleIndex >= 0 && ruleIndex < minRuleTokens.length ? minRuleTokens[ruleIndex] : null;
		return arr != null ? arr.clone() : null;
	}

	/**
	 * Returns a defensive copy of the shortest non-EOF suffix token sequence
	 * from {@code stateNumber} to its enclosing rule stop, or {@code null}.
	 *
	 * @param stateNumber ATN state number
	 * @return defensive copy of shortest suffix tokens, or {@code null}
	 */
	public int[] getMinSuffixTokens(int stateNumber) {
		int[] arr = stateNumber >= 0 && stateNumber < minSuffixTokens.length ? minSuffixTokens[stateNumber] : null;
		return arr != null ? arr.clone() : null;
	}

	/**
	 * Returns a defensive copy of the shortest non-EOF prefix token sequence
	 * from a start rule to {@code stateNumber}, or {@code null}.
	 *
	 * @param stateNumber ATN state number
	 * @return defensive copy of shortest prefix tokens, or {@code null}
	 */
	public int[] getMinPrefixTokens(int stateNumber) {
		int[] arr = stateNumber >= 0 && stateNumber < minPrefixTokens.length ? minPrefixTokens[stateNumber] : null;
		return arr != null ? arr.clone() : null;
	}

	/**
	 * Returns the start rule index used to reach {@code stateNumber}, or
	 * {@code -1} if unreachable.
	 *
	 * @param stateNumber ATN state number
	 * @return 0-based start rule index, or {@code -1}
	 */
	public int getPrefixStartRule(int stateNumber) {
		return stateNumber >= 0 && stateNumber < prefixStartRule.length ? prefixStartRule[stateNumber] : -1;
	}

	/**
	 * Returns a defensive copy of the grammar's detected start/root rule indices.
	 *
	 * @return defensive copy of start rule indices
	 */
	public int[] getStartRules() {
		return startRules.clone();
	}

	/**
	 * Returns the owning {@link ATN}.
	 *
	 * @return owning ATN
	 */
	public ATN getATN() {
		return atn;
	}

	private static int[] findStartRules(ATN atn) {
		int nRules = atn.ruleToStartState.length;
		if (nRules == 0) {
			return EMPTY;
		}
		int[] inDeg = new int[nRules];
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr instanceof RuleTransition) {
					int targetRule = tr.target.ruleIndex;
					if (targetRule >= 0 && targetRule < nRules && targetRule != s.ruleIndex) {
						inDeg[targetRule]++;
					}
				}
			}
		}
		List<Integer> roots = new ArrayList<Integer>(4);
		for (int r = 0; r < nRules; r++) {
			if (inDeg[r] == 0) {
				roots.add(Integer.valueOf(r));
			}
		}
		if (roots.isEmpty()) {
			roots.add(Integer.valueOf(0));
		}
		int[] out = new int[roots.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = roots.get(i).intValue();
		}
		return out;
	}

	static int firstNonEofToken(Transition tr, int maxTok) {
		if (tr.isEpsilon()) {
			return Token.INVALID_TYPE;
		}
		IntervalSet set = tr.label();
		if (tr instanceof org.antlr.v4.runtime.atn.NotSetTransition) {
			for (int t = 1; t <= maxTok; t++) {
				if (tr.matches(t, 1, maxTok)) {
					return t;
				}
			}
			return Token.INVALID_TYPE;
		}
		if (set != null) {
			int min = set.getMinElement();
			if (min >= 1 && min <= maxTok) {
				return min;
			}
			for (int t = 1; t <= maxTok; t++) {
				if (set.contains(t)) {
					return t;
				}
			}
			return Token.INVALID_TYPE;
		}
		if (tr instanceof org.antlr.v4.runtime.atn.WildcardTransition && maxTok >= 1) {
			return 1;
		}
		return Token.INVALID_TYPE;
	}

	static int[] concat(int[] a, int[] b) {
		if (a == null || a.length == 0) {
			return b != null ? b : EMPTY;
		}
		if (b == null || b.length == 0) {
			return a;
		}
		int[] r = new int[a.length + b.length];
		System.arraycopy(a, 0, r, 0, a.length);
		System.arraycopy(b, 0, r, a.length, b.length);
		return r;
	}

	static int[] prepend(int tok, int[] tail) {
		int len = tail != null ? tail.length : 0;
		int[] r = new int[len + 1];
		r[0] = tok;
		if (len > 0) {
			System.arraycopy(tail, 0, r, 1, len);
		}
		return r;
	}

	static int[] append(int[] head, int tok) {
		int len = head != null ? head.length : 0;
		int[] r = new int[len + 1];
		if (len > 0) {
			System.arraycopy(head, 0, r, 0, len);
		}
		r[len] = tok;
		return r;
	}
}
