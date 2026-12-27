/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sound minterm-DFA lexer rule-shadowing inclusion analyzer ({@code PL304})
 * integrated strictly under the opt-in {@code -perf-lint} pipeline.
 *
 * <p>For each lexer mode, verifies whether an unpredicated, non-EOF rule
 * {@code R_j} satisfies {@code L(R_j) ⊆ ⋃_{i < j} L(R_i)} over earlier
 * unpredicated, greedy, non-EOF rules {@code R_i} in the same mode. Flat
 * per-rule NFAs (with acyclic {@code fragment} calls inlined) and Unicode
 * minterm tables are built by {@link LexerShadowingNfa}. Subset construction
 * is bounded at {@value #MAX_PRODUCT_STATES} product states per mode and
 * reports {@code PL304} only when inclusion is proved without hitting the cap.
 * Token type constants and {@code .tokens} ABI are never mutated.</p>
 */
final class LexerRuleShadowingAnalyzer implements PerfLintPass {
	/**
	 * MAX product states of this lexer rule shadowing analyzer.
	 */
	static final int MAX_PRODUCT_STATES = 4096;

	/**
	 * Returns whether {@code g} is a lexer grammar with an ATN and a mode table.
	 *
	 * @param g grammar being processed
	 * @return {@code true} when {@code g} is a {@link org.antlr.v4.tool.LexerGrammar} with an ATN and modes
	 * @since 4.13.2.25
	 */
	@Override
	public boolean appliesTo(Grammar g) {
		return g instanceof LexerGrammar && g.atn != null && ((LexerGrammar) g).modes != null;
	}

	/**
	 * Run.
	 *
	 * @param g grammar being processed
	 * @param report the report
	 * @since 4.13.2.25
	 */
	@Override
	public void run(Grammar g, PerfLintReport report) {
		LexerGrammar lg = (LexerGrammar) g;
		for (Map.Entry<String, List<Rule>> entry : lg.modes.entrySet()) {
			analyzeMode(lg, entry.getKey(), entry.getValue(), MAX_PRODUCT_STATES, report);
		}
	}

	/**
	 * Analyzes one lexer mode with an explicit product-DFA state budget
	 * (package-private hook for deterministic unit testing of cap bailout).
	 *
	 * @param g owning lexer grammar
	 * @param modeName lexer mode name
	 * @param modeRules declared rules in priority order
	 * @param maxProductStates maximum product-DFA states explored in this mode
	 * @param report advisory sink receiving {@code PL304} findings
	 */
	static void analyzeMode(LexerGrammar g,
							String modeName,
							List<Rule> modeRules,
							int maxProductStates,
							PerfLintReport report)
	{
		if (modeRules == null || modeRules.size() < 2) {
			return;
		}
		ATN atn = g.atn;
		List<LexerShadowingNfa> nfas = new ArrayList<LexerShadowingNfa>(modeRules.size());
		int unionCount = 0;
		boolean hasLaterCandidate = false;
		for (int i = 0, n = modeRules.size(); i < n; i++) {
			Rule r = modeRules.get(i);
			if (r == null || r.isFragment()) {
				continue;
			}
			LexerShadowingNfa nfa = LexerShadowingNfa.build(atn, r);
			if (nfa == null) {
				continue;
			}
			if (unionCount > 0) {
				hasLaterCandidate = true;
			}
			if (!nfa.hasNonGreedy) {
				unionCount++;
			}
			nfas.add(nfa);
		}
		if (!hasLaterCandidate || nfas.size() < 2) {
			return;
		}

		LexerShadowingNfa.buildMintermTransitions(nfas);
		int[] modeBudget = new int[]{ maxProductStates };
		for (int j = 1, n = nfas.size(); j < n && modeBudget[0] > 0; j++) {
			LexerShadowingNfa cand = nfas.get(j);
			List<LexerShadowingNfa> union = filterOverlappingEarlierRules(nfas, j, cand);
			if (union.isEmpty()) {
				continue;
			}
			checkShadowed(modeName, cand, union, modeBudget, report);
		}
	}

	private static List<LexerShadowingNfa> filterOverlappingEarlierRules(List<LexerShadowingNfa> nfas,
																		 int candIdx,
																		 LexerShadowingNfa cand)
	{
		List<LexerShadowingNfa> out = new ArrayList<LexerShadowingNfa>();
		for (int i = 0; i < candIdx; i++) {
			LexerShadowingNfa prev = nfas.get(i);
			if (prev.hasNonGreedy) {
				continue;
			}
			if (prev.firstMinterms.intersects(cand.firstMinterms) || (cand.nullable && prev.nullable)) {
				out.add(prev);
			}
		}
		return out;
	}

	private static void checkShadowed(String modeName,
									  LexerShadowingNfa cand,
									  List<LexerShadowingNfa> union,
									  int[] modeBudget,
									  PerfLintReport report)
	{
		int uCount = union.size();
		int[] uOffsets = new int[uCount];
		int totalBits = cand.nStates;
		for (int k = 0; k < uCount; k++) {
			uOffsets[k] = totalBits;
			totalBits += union.get(k).nStates;
		}
		BitSet init = new BitSet(totalBits);
		init.or(cand.startSet);
		for (int k = 0; k < uCount; k++) {
			LexerShadowingNfa.orShifted(init, union.get(k).startSet, uOffsets[k]);
		}

		Set<BitSet> visited = new HashSet<BitSet>();
		Deque<BitSet> queue = new ArrayDeque<BitSet>();
		visited.add(init);
		queue.add(init);
		modeBudget[0]--;

		boolean sawCandAccept = false;
		boolean shadowed = true;
		boolean hitCap = false;
		BitSet witnesses = new BitSet(uCount);

		while (!queue.isEmpty()) {
			BitSet cur = queue.poll();
			if (cur.get(cand.exit)) {
				sawCandAccept = true;
				int covering = -1;
				for (int k = 0; k < uCount; k++) {
					if (cur.get(uOffsets[k] + union.get(k).exit)) {
						covering = k;
						break;
					}
				}
				if (covering < 0) {
					shadowed = false;
					break;
				}
				witnesses.set(covering);
			}
			for (int m = cand.activeMinterms.nextSetBit(0); m >= 0; m = cand.activeMinterms.nextSetBit(m + 1)) {
				BitSet next = new BitSet(totalBits);
				if (!cand.step(cur, 0, m, next)) {
					continue;
				}
				for (int k = 0; k < uCount; k++) {
					union.get(k).step(cur, uOffsets[k], m, next);
				}
				if (visited.add(next)) {
					if (modeBudget[0] <= 0) {
						hitCap = true;
						break;
					}
					modeBudget[0]--;
					queue.add(next);
				}
			}
			if (hitCap) {
				break;
			}
		}

		if (!hitCap && shadowed && sawCandAccept && !witnesses.isEmpty()) {
			StringBuilder wNames = new StringBuilder();
			for (int k = witnesses.nextSetBit(0); k >= 0; k = witnesses.nextSetBit(k + 1)) {
				if (wNames.length() > 0) {
					wNames.append(", ");
				}
				wNames.append(union.get(k).rule.name);
			}
			report.add("PL304", PerfLintReport.ruleLocation(cand.rule),
				"mode " + modeName + ", rule " + cand.rule.name
				+ ": completely shadowed by earlier rule(s) [" + wNames
				+ "] (unreachable at runtime; token type preserved)");
		}
	}
}
