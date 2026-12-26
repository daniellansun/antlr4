/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private pure-ATN static soundness analyzer that proves when a lexer
 * mode's pure-ASCII keyword rules can be suppressed from mode-start DFA closure
 * and classified post-maximal-munch via {@link LexerKeywordTable}.
 *
 * <p>Delegates single-rule ASCII verification and bounded NFA prefix simulation
 * to {@link LexerKeywordRuleSim}, enforcing every formal soundness requirement
 * per mode {@code M}:</p>
 * <ol>
 *   <li>Catch-all identifier rule {@code I}: unpredicated and action-free on
 *       every reachable ASCII transition (guaranteeing {@code executor == null},
 *       default channel {@code 0}, and {@code KIND_PLAIN}), non-nullable,
 *       greedy, EOF-free, capable of matching length {@code >= 2} ASCII strings,
 *       with unique token type in {@code 1..1022} within mode {@code M}.</li>
 *   <li>Keyword rules {@code K_i}: finite non-empty union of pure-ASCII
 *       literals ({@code 1..63} chars) from an acyclic
 *       {@link EpsilonTransition}/{@link AtomTransition} subgraph (excluding
 *       case-insensitive {@code SetTransition}/{@code RangeTransition},
 *       predicates, actions, and fragments), token type in {@code 1..1022},
 *       preceding {@code I} in both mode order and {@code ruleIndex}, with every
 *       literal {@code w in L(K_i)} proven {@code w in L(I)} and
 *       lowest-{@code ruleIndex} duplicate resolution.</li>
 *   <li>Fixed-point disjointness against every non-factored rule {@code R != I}
 *       for both {@code R < I} (no shared non-empty ASCII prefix) and
 *       {@code R > I} (no factored {@code w} is a strict prefix of any string in
 *       {@code L(R)}).</li>
 * </ol>
 */
final class LexerKeywordAnalyzer {

	static final int MAX_KEYWORD_LEN = 63;
	static final int MAX_COMPACT_TYPE = 1022;
	static final int MIN_FACTORED_KEYWORDS = 12;
	private static final int MAX_LITERALS_PER_RULE = 32;
	private static final int MAX_TOTAL_KEYWORDS = 4096;
	private static final int MAX_EXTRACT_STEPS = 512;

	private LexerKeywordAnalyzer() {
	}

	@Nullable
	static LexerKeywordTable analyze(@NotNull ATN atn, int mode) {
		return analyze(atn, mode, MIN_FACTORED_KEYWORDS);
	}

	@Nullable
	static LexerKeywordTable analyze(@NotNull ATN atn, int mode, int minKeywords) {
		int minKw = Math.max(1, minKeywords);
		if (atn.grammarType != ATNType.LEXER
				|| atn.ruleToTokenType == null
				|| atn.ruleToStartState == null
				|| atn.ruleToStopState == null
				|| mode < 0
				|| mode >= atn.modeToStartState.size()) {
			return null;
		}
		TokensStartState modeStart = atn.modeToStartState.get(mode);
		if (modeStart == null || modeStart.getNumberOfTransitions() < 2 || atn.states.isEmpty()) {
			return null;
		}
		int nAlts = modeStart.getNumberOfTransitions();
		int nStates = atn.states.size();
		RuleStartState[] altStarts = collectModeRuleStarts(atn, modeStart, nAlts);
		if (altStarts == null) {
			return null;
		}

		String[][] ruleLiterals = new String[nAlts][];
		int totalLiterals = 0;
		for (int i = 0; i < nAlts; i++) {
			String[] lits = extractPureAsciiLiterals(atn, altStarts[i], nStates);
			if (lits != null) {
				ruleLiterals[i] = lits;
				totalLiterals += lits.length;
			}
		}
		if (totalLiterals < minKw) {
			return null;
		}

		long[] firstLo = new long[nAlts];
		long[] firstHi = new long[nAlts];
		boolean[] firstComputed = new boolean[nAlts];

		int bestIdAlt = -1;
		boolean[] bestFactored = null;
		int bestRules = 0;
		int bestChars = 0;

		for (int idAlt = 1; idAlt < nAlts; idAlt++) {
			if (ruleLiterals[idAlt] != null) {
				continue;
			}
			RuleStartState rsI = altStarts[idAlt];
			int idTokenType = atn.ruleToTokenType[rsI.ruleIndex];
			if (idTokenType < 1 || idTokenType > MAX_COMPACT_TYPE
					|| !isTokenTypeUniqueInMode(atn, altStarts, idAlt, idTokenType)
					|| !LexerKeywordRuleSim.verifyAsciiIdentifierRule(atn, rsI, nStates)) {
				continue;
			}
			boolean[] factored = selectContainedKeywords(atn, altStarts, ruleLiterals, idAlt, nStates);
			if (factored == null) {
				continue;
			}
			int surviving = refineDisjointFixedPoint(
				atn, altStarts, ruleLiterals, idAlt, factored, firstLo, firstHi, firstComputed, nStates);
			if (surviving == 0 || countFactoredLiterals(ruleLiterals, idAlt, factored) < minKw) {
				continue;
			}
			int chars = countFactoredChars(ruleLiterals, idAlt, factored);
			if (surviving > bestRules || (surviving == bestRules && chars > bestChars)) {
				bestIdAlt = idAlt;
				bestFactored = factored;
				bestRules = surviving;
				bestChars = chars;
			}
		}
		return bestIdAlt >= 0 ? buildTable(atn, altStarts, ruleLiterals, bestIdAlt, bestFactored, minKw) : null;
	}

	@Nullable
	private static RuleStartState[] collectModeRuleStarts(@NotNull ATN atn,
														  @NotNull TokensStartState modeStart,
														  int nAlts)
	{
		if (modeStart.isOptimized() && modeStart.getNumberOfOptimizedTransitions() != nAlts) {
			return null;
		}
		int ruleCount = atn.ruleToTokenType.length;
		int prevRuleIdx = -1;
		RuleStartState[] starts = new RuleStartState[nAlts];
		for (int i = 0; i < nAlts; i++) {
			Transition rawTr = modeStart.transition(i);
			if (rawTr == null || rawTr.serializationType != Transition.EPSILON
					|| !(rawTr.target instanceof RuleStartState)) {
				return null;
			}
			if (modeStart.isOptimized()) {
				Transition optTr = modeStart.getOptimizedTransition(i);
				if (optTr == null || optTr.serializationType != Transition.EPSILON || optTr.target != rawTr.target) {
					return null;
				}
			}
			RuleStartState rs = (RuleStartState) rawTr.target;
			if (rs.isPrecedenceRule || rs.ruleIndex <= prevRuleIdx || rs.ruleIndex >= ruleCount
					|| rs.stopState == null) {
				return null;
			}
			prevRuleIdx = rs.ruleIndex;
			starts[i] = rs;
		}
		return starts;
	}

	private static boolean isTokenTypeUniqueInMode(@NotNull ATN atn,
												   @NotNull RuleStartState[] altStarts,
												   int targetAlt,
												   int tokenType)
	{
		for (int i = 0; i < altStarts.length; i++) {
			if (i != targetAlt && atn.ruleToTokenType[altStarts[i].ruleIndex] == tokenType) {
				return false;
			}
		}
		return true;
	}

	@Nullable
	private static String[] extractPureAsciiLiterals(@NotNull ATN atn, @NotNull RuleStartState rs, int nStates) {
		int tokenType = atn.ruleToTokenType[rs.ruleIndex];
		if (tokenType < 1 || tokenType > MAX_COMPACT_TYPE) {
			return null;
		}
		boolean[] inPath = new boolean[nStates];
		char[] buf = new char[MAX_KEYWORD_LEN];
		List<String> out = new ArrayList<String>(4);
		int[] steps = new int[1];
		if (!extractDfs(atn, rs, rs.stopState, nStates, inPath, buf, 0, out, steps) || out.isEmpty()) {
			return null;
		}
		if (out.size() == 1) {
			return new String[] { out.get(0) };
		}
		List<String> dedup = new ArrayList<String>(out.size());
		for (int i = 0; i < out.size(); i++) {
			String s = out.get(i);
			if (!dedup.contains(s)) {
				dedup.add(s);
			}
		}
		return dedup.toArray(new String[dedup.size()]);
	}

	private static boolean extractDfs(@NotNull ATN atn, @NotNull ATNState st, @NotNull RuleStopState stopState,
									  int nStates, @NotNull boolean[] inPath, @NotNull char[] buf,
									  int depth, @NotNull List<String> out, @NotNull int[] steps)
	{
		int sn = st.stateNumber;
		if (++steps[0] > MAX_EXTRACT_STEPS || sn < 0 || sn >= nStates || atn.states.get(sn) != st || inPath[sn]) {
			return false;
		}
		if (st.stateType == ATNState.RULE_STOP) {
			if (st != stopState || depth == 0 || st.getNumberOfOptimizedTransitions() != 0
					|| out.size() >= MAX_LITERALS_PER_RULE) {
				return false;
			}
			out.add(new String(buf, 0, depth));
			return true;
		}
		int n = st.getNumberOfOptimizedTransitions();
		if (n == 0) {
			return false;
		}
		inPath[sn] = true;
		try {
			for (int i = 0; i < n; i++) {
				Transition tr = st.getOptimizedTransition(i);
				if (tr == null || tr.target == null) {
					return false;
				}
				if (tr.serializationType == Transition.EPSILON) {
					if (!extractDfs(atn, tr.target, stopState, nStates, inPath, buf, depth, out, steps)) {
						return false;
					}
				}
				else if (tr.serializationType == Transition.ATOM) {
					int label = ((AtomTransition) tr).label;
					if (label < 0 || label >= 128 || depth >= MAX_KEYWORD_LEN) {
						return false;
					}
					buf[depth] = (char) label;
					if (!extractDfs(atn, tr.target, stopState, nStates, inPath, buf, depth + 1, out, steps)) {
						return false;
					}
				}
				else {
					return false;
				}
			}
			return true;
		}
		finally {
			inPath[sn] = false;
		}
	}

	@Nullable
	private static boolean[] selectContainedKeywords(@NotNull ATN atn, @NotNull RuleStartState[] altStarts,
													 @NotNull String[][] ruleLiterals, int idAlt, int nStates)
	{
		RuleStartState rsI = altStarts[idAlt];
		boolean[] factored = new boolean[altStarts.length];
		int count = 0;
		for (int k = 0; k < idAlt; k++) {
			String[] lits = ruleLiterals[k];
			if (lits == null || altStarts[k].ruleIndex >= rsI.ruleIndex) {
				continue;
			}
			boolean allInI = true;
			for (int j = 0; j < lits.length; j++) {
				if (!LexerKeywordRuleSim.matchesRuleExact(atn, rsI, lits[j], nStates)) {
					allInI = false;
					break;
				}
			}
			if (allInI) {
				factored[k] = true;
				count++;
			}
		}
		return count > 0 ? factored : null;
	}

	private static int refineDisjointFixedPoint(@NotNull ATN atn, @NotNull RuleStartState[] altStarts,
												@NotNull String[][] ruleLiterals, int idAlt,
												@NotNull boolean[] factored, @NotNull long[] firstLo,
												@NotNull long[] firstHi, @NotNull boolean[] firstComputed,
												int nStates)
	{
		boolean changed = true;
		while (changed) {
			changed = false;
			long blockedBeforeLo = 0L;
			long blockedBeforeHi = 0L;
			for (int r = 0; r < idAlt; r++) {
				if (!factored[r]) {
					ensureFirstMask(atn, altStarts[r], r, firstLo, firstHi, firstComputed, nStates);
					blockedBeforeLo |= firstLo[r];
					blockedBeforeHi |= firstHi[r];
				}
			}
			for (int k = 0; k < idAlt; k++) {
				if (!factored[k]) {
					continue;
				}
				if (!isRuleDisjoint(atn, altStarts, ruleLiterals[k], idAlt,
						blockedBeforeLo, blockedBeforeHi, firstLo, firstHi, firstComputed, nStates)) {
					factored[k] = false;
					changed = true;
				}
			}
		}
		int count = 0;
		for (int k = 0; k < idAlt; k++) {
			if (factored[k]) {
				count++;
			}
		}
		return count;
	}

	private static boolean isRuleDisjoint(@NotNull ATN atn, @NotNull RuleStartState[] altStarts,
										  @NotNull String[] lits, int idAlt,
										  long blockedBeforeLo, long blockedBeforeHi,
										  @NotNull long[] firstLo, @NotNull long[] firstHi,
										  @NotNull boolean[] firstComputed, int nStates)
	{
		for (int j = 0; j < lits.length; j++) {
			String w = lits[j];
			int c0 = w.charAt(0);
			if ((((c0 < 64 ? blockedBeforeLo : blockedBeforeHi) >>> c0) & 1L) != 0L) {
				return false;
			}
			for (int r = idAlt + 1; r < altStarts.length; r++) {
				ensureFirstMask(atn, altStarts[r], r, firstLo, firstHi, firstComputed, nStates);
				if ((((c0 < 64 ? firstLo[r] : firstHi[r]) >>> c0) & 1L) != 0L
						&& LexerKeywordRuleSim.isStrictPrefixOfRule(atn, altStarts[r], w, nStates)) {
					return false;
				}
			}
		}
		return true;
	}

	private static void ensureFirstMask(@NotNull ATN atn, @NotNull RuleStartState rs, int altIdx,
										@NotNull long[] firstLo, @NotNull long[] firstHi,
										@NotNull boolean[] firstComputed, int nStates)
	{
		if (!firstComputed[altIdx]) {
			firstComputed[altIdx] = true;
			LexerKeywordRuleSim.computeFirstMask(atn, rs, altIdx, firstLo, firstHi, nStates);
		}
	}

	private static int countFactoredLiterals(@NotNull String[][] ruleLiterals, int idAlt, @NotNull boolean[] factored) {
		int count = 0;
		for (int k = 0; k < idAlt; k++) {
			if (factored[k]) {
				count += ruleLiterals[k].length;
			}
		}
		return count;
	}

	private static int countFactoredChars(@NotNull String[][] ruleLiterals, int idAlt, @NotNull boolean[] factored) {
		int chars = 0;
		for (int k = 0; k < idAlt; k++) {
			if (factored[k]) {
				String[] lits = ruleLiterals[k];
				for (int j = 0; j < lits.length; j++) {
					chars += lits[j].length();
				}
			}
		}
		return chars;
	}

	@Nullable
	private static LexerKeywordTable buildTable(@NotNull ATN atn, @NotNull RuleStartState[] altStarts,
												@NotNull String[][] ruleLiterals, int idAlt,
												@NotNull boolean[] factored, int minKw)
	{
		Map<String, Integer> dedup = new LinkedHashMap<String, Integer>();
		long[] suppressedAltBits = new long[(altStarts.length + 63) >>> 6];
		for (int k = 0; k < idAlt; k++) {
			if (!factored[k]) {
				continue;
			}
			int kwType = atn.ruleToTokenType[altStarts[k].ruleIndex];
			String[] lits = ruleLiterals[k];
			for (int j = 0; j < lits.length; j++) {
				String w = lits[j];
				if (!dedup.containsKey(w)) {
					if (dedup.size() >= MAX_TOTAL_KEYWORDS) {
						return null;
					}
					dedup.put(w, Integer.valueOf(kwType));
				}
			}
			suppressedAltBits[k >>> 6] |= 1L << k;
		}
		int count = dedup.size();
		if (count < minKw) {
			return null;
		}
		String[] literals = new String[count];
		int[] types = new int[count];
		int idx = 0;
		for (Map.Entry<String, Integer> e : dedup.entrySet()) {
			literals[idx] = e.getKey();
			types[idx] = e.getValue().intValue();
			idx++;
		}
		return new LexerKeywordTable(atn.ruleToTokenType[altStarts[idAlt].ruleIndex], literals, types, suppressedAltBits);
	}
}
