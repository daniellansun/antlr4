/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * Single-pass monotone bitset fixed-point analyzer (Vermillion-style) that
 * builds {@link ATNStaticSummary} for a parser {@link ATN}:
 * <ul>
 *   <li>Per-rule {@code FIRST}/{@code FOLLOW} and nullability (both
 *       over-approximation {@code U} and predicate-free under-approximation
 *       {@code S});</li>
 *   <li>Flat zero-volatile per-state intra-rule next-token bitsets
 *       ({@link ATNStaticSummary#stateNextBits});</li>
 *   <li>Bi-directional {@code ll1Dense} seed template ({@code 1..253} proven
 *       unique alternative, {@code 0xFE} {@link ATN#LL1_CHECK_PRECEDENCE}
 *       routing sentinel, {@code 0xFF} proven {@link ATN#LL1_NO_VIABLE_ALT}
 *       reject certificate on non-nullable non-precedence decisions);</li>
 *   <li>Static {@code precedenceLL1} seed templates across precedence levels
 *       {@code 0..maxPrec} for left-recursive expression loops;</li>
 *   <li>Over-approximate zero-token rule-call cycle classification
 *       ({@link ATNStaticSummary#hasZeroTokenRuleCycle}) over
 *       {@code optimizedTransitions} enabling safe BFS return-cycle tracker
 *       bypass on acyclic parser ATNs.</li>
 * </ul>
 */
final class StaticLL1Analyzer {
	static final int DEPTH_ZERO = 0;
	static final int DEPTH_CALLEE = 1;
	static final int DEPTH_CALLER = -1;
	static final int MAX_STATIC_SUMMARY_TOKEN_TYPE = 65_535;
	private static final long MAX_SUMMARY_RULE_WORDS = 512L * 1024L;
	private static final long MAX_STATE_NEXT_WORDS = 2L * 1024L * 1024L;
	private static final long MAX_SUMMARY_TOTAL_WORDS = 3L * 1024L * 1024L;

	final ATNState[] states;
	final int maxTok;
	final int eofBit;
	final int words;
	private final int[] workStack;
	private final int[] visited;
	private final long[] tmpBits;
	private final long[] negScratch;
	private int[] callCaller;
	private int[] callCallee;
	private int callEdgeCount;
	private int stamp;

	private StaticLL1Analyzer(ATNState[] states, int maxTok) {
		this.states = states;
		this.maxTok = maxTok;
		this.eofBit = maxTok + 1;
		this.words = (eofBit + 64) >>> 6;
		this.workStack = new int[states.length];
		this.visited = new int[states.length];
		this.tmpBits = new long[words];
		this.negScratch = new long[words];
	}

	static boolean isWithinBudgetCounts(int nRules, int nStates, int maxTok) {
		if (nRules <= 0 || nStates <= 0 || maxTok < 0 || maxTok > MAX_STATIC_SUMMARY_TOKEN_TYPE) {
			return false;
		}
		long wordsL = (((long) maxTok + 1L) + 64L) >>> 6;
		long ruleWords = (long) nRules * wordsL;
		long stateWords = (long) nStates * wordsL;
		return ruleWords <= MAX_SUMMARY_RULE_WORDS
			&& stateWords <= MAX_STATE_NEXT_WORDS
			&& (4L * ruleWords + stateWords) <= MAX_SUMMARY_TOTAL_WORDS;
	}

	static boolean isWithinBudget(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.PARSER) {
			return false;
		}
		RuleStartState[] ruleStarts = atn.ruleToStartState;
		RuleStopState[] ruleStops = atn.ruleToStopState;
		if (ruleStarts == null || ruleStops == null
			|| ruleStarts.length == 0 || ruleStops.length != ruleStarts.length) {
			return false;
		}
		int nStates = atn.states.size();
		return isWithinBudgetCounts(ruleStarts.length, nStates, atn.maxTokenType);
	}

	/**
	 * Builds the complete immutable {@link ATNStaticSummary} for a parser
	 * {@link ATN}, or returns {@code null} for lexer/empty/invalid/over-budget ATNs.
	 */
	@Nullable
	static ATNStaticSummary buildSummary(@NotNull ATN atn) {
		if (!isWithinBudget(atn)) {
			return null;
		}
		final RuleStartState[] ruleStarts = atn.ruleToStartState;
		final RuleStopState[] ruleStops = atn.ruleToStopState;
		if (ruleStarts == null || ruleStops == null
			|| ruleStarts.length == 0 || ruleStops.length != ruleStarts.length) {
			return null;
		}
		final int maxTok = atn.maxTokenType;
		final int epoch = atn.structuralEpoch();
		final ATNState[] states = snapshotStates(atn);
		if (!isWithinBudgetCounts(ruleStarts.length, states.length, maxTok)) {
			return null;
		}
		return new StaticLL1Analyzer(states, maxTok).build(atn, ruleStarts, ruleStops, epoch);
	}

	/**
	 * Legacy package-private entry point seeding only positive static LL(1)
	 * entries into a caller-supplied {@code dense} buffer (used by unit tests).
	 */
	static void seed(@NotNull ATN atn, @NotNull byte[] dense, int stride) {
		if (!isWithinBudget(atn)) {
			return;
		}
		final RuleStartState[] ruleStarts = atn.ruleToStartState;
		final RuleStopState[] ruleStops = atn.ruleToStopState;
		if (ruleStarts == null || ruleStops == null
			|| ruleStarts.length == 0 || ruleStops.length != ruleStarts.length) {
			return;
		}
		final int maxTok = atn.maxTokenType;
		final int nDecs = atn.decisionToState.size();
		if (maxTok < 0 || maxTok >= stride || nDecs == 0 || (long) nDecs * (long) stride > dense.length) {
			return;
		}
		final ATNState[] states = snapshotStates(atn);
		if (!isWithinBudgetCounts(ruleStarts.length, states.length, maxTok)) {
			return;
		}
		new StaticLL1Analyzer(states, maxTok).runSeedOnly(atn, ruleStarts, ruleStops, dense, stride);
	}

	private ATNStaticSummary build(ATN atn, RuleStartState[] ruleStarts, RuleStopState[] ruleStops, int structuralEpoch) {
		final int nRules = ruleStarts.length;
		final int nDecs = atn.decisionToState.size();
		final int nStates = states.length;

		final long[][] firstOver = new long[nRules][words];
		final boolean[] nullOver = new boolean[nRules];
		final long[][] firstUnder = new long[nRules][];
		final boolean[] nullUnder = new boolean[nRules];
		final long[][] followOver = new long[nRules][words];
		final long[][] followUnder = new long[nRules][words];
		final boolean[] reachesPred = new boolean[nRules];
		final boolean[] reachesAction = new boolean[nRules];

		computeFirstOverAndUnder(ruleStarts, firstOver, nullOver, firstUnder, nullUnder, reachesPred, reachesAction);

		final int eofWord = eofBit >>> 6;
		final long eofMask = 1L << eofBit;
		int nullableCount = 0;
		for (int r = 0; r < nRules; r++) {
			followOver[r][eofWord] |= eofMask;
			if (nullOver[r]) {
				nullableCount++;
			}
		}
		computeFollow(ruleStops, true, firstOver, nullOver, followOver);
		computeFollow(ruleStops, false, firstUnder, nullUnder, followUnder);

		// Bi-directional LL(1) dense template (1..252 unique alt, 0xFD 1-hop context FOLLOW, 0xFE precedence, 0xFF reject).
		final int stride = maxTok + 1;
		final long needL = nDecs > 0 ? (long) nDecs * (long) stride : 0L;
		final byte[] ll1Template = (needL > 0L && needL <= ATN.MAX_LL1_DENSE_SLOTS)
			? new byte[(int) needL]
			: null;
		final int ll1Rows = ll1Template != null ? nDecs : 0;

		if (ll1Template != null) {
			seedDecisions(atn, nRules, nDecs, firstOver, nullOver, firstUnder, nullUnder,
				followOver, followUnder, ll1Template, stride, true);
		}

		// Static precedence-LL(1) seed templates run after seedDecisions and overwrite 0 or 0xFD so 0xFE takes priority over 0xFD.
		final ATN.PrecedenceTable[] precTemplates = (nDecs > 0 && stride <= ATN.MAX_PRECEDENCE_LL1_STRIDE && hasAnyPrecedenceTransition(states))
			? new PrecedenceLL1Analyzer(this, firstOver, nullOver, firstUnder, nullUnder,
					followOver, followUnder, reachesPred, reachesAction)
				.computeStaticPrecedenceTables(atn, ruleStops, nRules, nDecs, stride, ll1Template)
			: null;

		// Terminal consumer of visited[]/stamp: must stay after all walkFresh passes.
		final boolean hasZeroTokenRuleCycle = ZeroTokenCycleAnalyzer.hasZeroTokenRuleCycle(
			states, ruleStarts, nullOver, visited, workStack, stamp);

		return new ATNStaticSummary(
			structuralEpoch, maxTok, eofBit, words, nStates, nRules, nullableCount,
			stride, ll1Rows, states, firstOver, followOver, nullOver,
			hasZeroTokenRuleCycle, ll1Template, precTemplates);
	}

	private static boolean hasAnyPrecedenceTransition(@NotNull ATNState[] states) {
		for (int i = 0; i < states.length; i++) {
			ATNState s = states[i];
			if (s != null) {
				for (int j = 0, nt = s.getNumberOfTransitions(); j < nt; j++) {
					if (s.transition(j) instanceof PrecedencePredicateTransition) {
						return true;
					}
				}
			}
		}
		return false;
	}

	@NotNull
	static StaticLL1Analyzer createForSummary(@NotNull ATNStaticSummary summary) {
		return new StaticLL1Analyzer(summary.statesSnapshot, summary.maxTokenType);
	}

	void computeFirstUnderAll(@NotNull RuleStartState[] ruleStarts,
							  @NotNull long[][] firstUnder,
							  @NotNull boolean[] nullUnder)
	{
		final int nRules = ruleStarts.length;
		boolean changed = true;
		while (changed) {
			changed = false;
			for (int r = 0; r < nRules; r++) {
				RuleStartState start = ruleStarts[r];
				if (start == null) {
					continue;
				}
				Arrays.fill(tmpBits, 0L);
				if (walkFresh(start, false, DEPTH_CALLEE, firstUnder, nullUnder, null, tmpBits, -1) && !nullUnder[r]) {
					nullUnder[r] = true;
					changed = true;
				}
				if (orInto(firstUnder[r], tmpBits)) {
					changed = true;
				}
			}
		}
	}

	@NotNull
	static long[] computeStateNextBits(@NotNull ATNState[] statesSnapshot,
									   int maxTok,
									   @NotNull long[][] firstOver,
									   @NotNull boolean[] nullOver)
	{
		if (maxTok < 0 || maxTok > MAX_STATIC_SUMMARY_TOKEN_TYPE
			|| (long) statesSnapshot.length * ((((long) maxTok + 1L) + 64L) >>> 6) > MAX_STATE_NEXT_WORDS) {
			throw new IllegalArgumentException(
				"StaticLL1Analyzer stateNextBits exceeds budget (nStates="
					+ statesSnapshot.length + ", maxTok=" + maxTok + ").");
		}
		return new StaticLL1Analyzer(statesSnapshot, maxTok)
			.computeStateNextBits(statesSnapshot.length, firstOver, nullOver);
	}

	private void runSeedOnly(ATN atn, RuleStartState[] ruleStarts, RuleStopState[] ruleStops, byte[] dense, int stride) {
		final int nRules = ruleStarts.length;
		final int nDecs = atn.decisionToState.size();
		final long[][] firstOver = new long[nRules][words];
		final boolean[] nullOver = new boolean[nRules];
		final long[][] firstUnder = new long[nRules][];
		final boolean[] nullUnder = new boolean[nRules];
		final long[][] followOver = new long[nRules][words];
		final long[][] followUnder = new long[nRules][words];

		computeFirstOverAndUnder(ruleStarts, firstOver, nullOver, firstUnder, nullUnder,
			new boolean[nRules], new boolean[nRules]);
		final int eofWord = eofBit >>> 6;
		final long eofMask = 1L << eofBit;
		for (int r = 0; r < nRules; r++) {
			followOver[r][eofWord] |= eofMask;
		}
		computeFollow(ruleStops, true, firstOver, nullOver, followOver);
		computeFollow(ruleStops, false, firstUnder, nullUnder, followUnder);
		seedDecisions(atn, nRules, nDecs, firstOver, nullOver, firstUnder, nullUnder,
			followOver, followUnder, dense, stride, false);
	}

	private long[] computeStateNextBits(int nStates, long[][] firstOver, boolean[] nullOver) {
		final long[] flat = new long[nStates * words];
		for (int sn = 0; sn < nStates; sn++) {
			ATNState s = states[sn];
			if (s == null) {
				continue;
			}
			if (!(s instanceof RuleStopState) && s.stateNumber == sn && s.getNumberOfTransitions() == 1) {
				Transition t = s.transition(0);
				if (!t.isEpsilon()) {
					addTransitionTokens(t, flat, sn * words);
					continue;
				}
			}
			Arrays.fill(tmpBits, 0L);
			boolean reachesStop = walkFresh(s, true, DEPTH_CALLEE, firstOver, nullOver, null, tmpBits, -1);
			if (reachesStop) {
				tmpBits[0] |= 1L; // BIT_EPSILON = 0
			}
			System.arraycopy(tmpBits, 0, flat, sn * words, words);
		}
		return flat;
	}

	private void seedDecisions(ATN atn, int nRules, int nDecs,
							   long[][] firstOver, boolean[] nullOver,
							   long[][] firstUnder, boolean[] nullUnder,
							   long[][] followOver, long[][] followUnder,
							   byte[] dense, int stride, boolean emitNegativeCertificates)
	{
		long[][] uBuf = new long[0][];
		long[][] sBuf = new long[0][];
		for (int d = 0; d < nDecs; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy) {
				continue;
			}
			int nAlts = ds.getNumberOfTransitions();
			int ruleIdx = ds.ruleIndex;
			if (nAlts <= 0 || nAlts > ATN.MAX_LL1_DENSE_ALT || ruleIdx < 0 || ruleIdx >= nRules) {
				continue;
			}
			if (uBuf.length < nAlts) {
				uBuf = new long[nAlts][words];
				sBuf = new long[nAlts][words];
			}
			boolean anyNullable = false;
			for (int a = 0; a < nAlts; a++) {
				Transition tr = ds.transition(a);
				long[] ua = uBuf[a];
				long[] sa = sBuf[a];
				Arrays.fill(ua, 0L);
				Arrays.fill(sa, 0L);
				if (tr.isEpsilon()) {
					if (tr instanceof AbstractPredicateTransition) {
						anyNullable |= walkFresh(tr.target, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua, -1);
					}
					else if (tr instanceof RuleTransition) {
						RuleTransition rt = (RuleTransition) tr;
						int callee = rt.ruleIndex;
						if (callee >= 0 && callee < nRules) {
							orInto(ua, firstOver[callee]);
							if (nullOver[callee] && rt.followState != null) {
								anyNullable |= walkFresh(rt.followState, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua, -1);
							}
							orInto(sa, firstUnder[callee]);
							if (nullUnder[callee] && rt.followState != null) {
								walkFresh(rt.followState, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], sa, -1);
							}
						}
					}
					else if (tr.target != null) {
						anyNullable |= walkFresh(tr.target, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua, -1);
						walkFresh(tr.target, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], sa, -1);
					}
				}
				else {
					addTransitionTokens(tr, ua);
					orInto(sa, ua);
				}
			}

			final boolean isPrecDfa = (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision)
				|| (atn.decisionToDFA != null && d < atn.decisionToDFA.length
					&& atn.decisionToDFA[d] != null && atn.decisionToDFA[d].isPrecedenceDfa());
			int base = d * stride;
			for (int w = 0; w < words; w++) {
				long once = 0L;
				long multi = 0L;
				for (int a = 0; a < nAlts; a++) {
					long u = uBuf[a][w];
					multi |= (once & u);
					once |= u;
				}
				long unique = once & ~multi;
				if (unique != 0L) {
					for (int a = isPrecDfa ? 1 : 0; a < nAlts; a++) {
						long decided = unique & uBuf[a][w] & sBuf[a][w];
						if (decided == 0L) {
							continue;
						}
						byte altVal = (byte) (a + 1);
						while (decided != 0L) {
							int bit = Long.numberOfTrailingZeros(decided);
							decided &= decided - 1L;
							int tok = (w << 6) + bit;
							if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok && dense[base + tok] == 0) {
								dense[base + tok] = altVal;
							}
						}
					}
				}
				// Vermillion negative Reject certificate (0xFF), strictly from the
				// over-approximation (uBuf / once, seeAll == true with predicates
				// traversed as epsilon):
				// - !isPrecDfa: never emit on precedence decisions;
				// - nAlts > 1: a 1-alt decision accepts unconditionally in s0
				//   without throwing NoViableAltException;
				// - !anyNullable: when any alternative reaches RuleStopState,
				//   ParserATNSimulator.handleNoViableAlt sees outerCount > 0 and
				//   returns minAlt instead of throwing NoViableAltException, so
				//   0xFF disagrees with full adaptivePredict (intra-rule nullable
				//   subrules like `(A | ) B`, `A? B`, `A* B` do not reach
				//   RuleStopState, so they have anyNullable == false and validly
				//   emit 0xFF here);
				// - Token.EOF is never written (tok >= MIN_USER_TOKEN_TYPE);
				//   ll1Stride remains maxTokenType + 1.
				if (emitNegativeCertificates && !isPrecDfa && !anyNullable && nAlts > 1) {
					long impossible = ~once;
					if (w == 0) {
						impossible &= ~1L; // skip bit 0 (INVALID_TYPE / EPSILON)
					}
					while (impossible != 0L) {
						int bit = Long.numberOfTrailingZeros(impossible);
						impossible &= impossible - 1L;
						int tok = (w << 6) + bit;
						if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok && dense[base + tok] == 0) {
							dense[base + tok] = (byte) ATN.LL1_NO_VIABLE_ALT;
						}
					}
				}
				else if (emitNegativeCertificates && !isPrecDfa && anyNullable && nAlts > 1 && !ds.sll) {
					// Zero-alloc candidate 0xFD stamping for lazy per-decision F07-1Hop disambiguation:
					// every 1-hop disambiguable unresolved token is guaranteed to lie in followOver[ruleIdx].
					long cand = followOver[ruleIdx][w];
					if (w == 0) {
						cand &= ~1L;
					}
					while (cand != 0L) {
						int bit = Long.numberOfTrailingZeros(cand);
						cand &= cand - 1L;
						int tok = (w << 6) + bit;
						if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok && dense[base + tok] == 0) {
							dense[base + tok] = (byte) ATN.LL1_CHECK_CTX_FOLLOW;
						}
					}
				}
			}
		}
	}

	private void computeFirstOverAndUnder(RuleStartState[] ruleStarts,
										  long[][] firstOver, boolean[] nullOver,
										  long[][] firstUnder, boolean[] nullUnder,
										  boolean[] reachesPred,
										  boolean[] reachesAction)
	{
		final int nRules = ruleStarts.length;
		computeFirstOver(ruleStarts, firstOver, nullOver, reachesPred, reachesAction);
		propagateCallFlag(reachesPred, callCaller, callCallee, callEdgeCount);
		propagateCallFlag(reachesAction, callCaller, callCallee, callEdgeCount);

		int predRuleCount = 0;
		for (int r = 0; r < nRules; r++) {
			if (reachesPred[r]) {
				firstUnder[r] = new long[words];
				predRuleCount++;
			}
			else {
				// Transitive AbstractPredicateTransition-free rule: under-approximation is bit-identical to over-approximation.
				firstUnder[r] = firstOver[r];
				nullUnder[r] = nullOver[r];
			}
		}
		if (predRuleCount > 0) {
			computeFirstUnderSubset(ruleStarts, reachesPred, firstUnder, nullUnder);
		}
	}

	private void computeFirstOver(RuleStartState[] ruleStarts,
								  long[][] firstOver,
								  boolean[] nullOver,
								  boolean[] reachesPred,
								  boolean[] reachesAction)
	{
		final int nRules = ruleStarts.length;
		int initCap = Math.max(16, nRules * 2);
		callCaller = new int[initCap];
		callCallee = new int[initCap];

		boolean changed = true;
		while (changed) {
			changed = false;
			callEdgeCount = 0;
			Arrays.fill(reachesPred, false);
			Arrays.fill(reachesAction, false);
			for (int r = 0; r < nRules; r++) {
				RuleStartState start = ruleStarts[r];
				if (start == null) {
					continue;
				}
				Arrays.fill(tmpBits, 0L);
				if (walkFirstOver(start, r, firstOver, nullOver, tmpBits, reachesPred, reachesAction) && !nullOver[r]) {
					nullOver[r] = true;
					changed = true;
				}
				if (orInto(firstOver[r], tmpBits)) {
					changed = true;
				}
			}
		}
	}

	private void recordCallEdge(int caller, int callee) {
		int idx = callEdgeCount;
		if (idx == callCaller.length) {
			int nextCap = idx << 1;
			callCaller = Arrays.copyOf(callCaller, nextCap);
			callCallee = Arrays.copyOf(callCallee, nextCap);
		}
		callCaller[idx] = caller;
		callCallee[idx] = callee;
		callEdgeCount = idx + 1;
	}

	private boolean walkFirstOver(@NotNull ATNState start,
								  int ruleIdx,
								  long[][] firstOver,
								  boolean[] nullOver,
								  long[] outBits,
								  boolean[] hasDirectPred,
								  boolean[] hasDirectAction)
	{
		final int curStamp = OpenTableBase.nextStamp(stamp, visited);
		stamp = curStamp;
		int startNum = start.stateNumber;
		if (startNum < 0 || startNum >= states.length) {
			return false;
		}
		int sp = 0;
		visited[startNum] = curStamp;
		workStack[sp++] = startNum;
		boolean reachedStop = false;

		while (sp > 0) {
			ATNState s = states[workStack[--sp]];
			if (s == null) {
				continue;
			}
			if (s instanceof RuleStopState) {
				reachedStop = true;
				continue;
			}
			sp = expandFirstOverState(s, ruleIdx, firstOver, nullOver, outBits, hasDirectPred, hasDirectAction, curStamp, sp);
		}
		return reachedStop;
	}

	private int expandFirstOverState(@NotNull ATNState s,
									 int ruleIdx,
									 long[][] firstOver,
									 boolean[] nullOver,
									 long[] outBits,
									 boolean[] hasDirectPred,
									 boolean[] hasDirectAction,
									 int curStamp,
									 int sp)
	{
		final int nRules = firstOver.length;
		for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
			Transition t = s.transition(i);
			if (t instanceof RuleTransition) {
				sp = visitFirstOverRuleTransition((RuleTransition) t, ruleIdx, nRules, firstOver, nullOver, outBits, curStamp, sp);
			}
			else if (t instanceof AbstractPredicateTransition) {
				hasDirectPred[ruleIdx] = true;
				sp = pushTarget(t.target, curStamp, sp);
			}
			else if (t instanceof ActionTransition) {
				hasDirectAction[ruleIdx] = true;
				sp = pushTarget(t.target, curStamp, sp);
			}
			else if (t.isEpsilon()) {
				sp = pushTarget(t.target, curStamp, sp);
			}
			else {
				addTransitionTokens(t, outBits, 0);
			}
		}
		return sp;
	}

	private int visitFirstOverRuleTransition(@NotNull RuleTransition rt,
											 int ruleIdx,
											 int nRules,
											 long[][] firstOver,
											 boolean[] nullOver,
											 long[] outBits,
											 int curStamp,
											 int sp)
	{
		int callee = rt.ruleIndex;
		if (callee < 0 || callee >= nRules) {
			return sp;
		}
		if (callee != ruleIdx) {
			recordCallEdge(ruleIdx, callee);
		}
		orInto(outBits, firstOver[callee]);
		return nullOver[callee] ? pushTarget(rt.followState, curStamp, sp) : sp;
	}

	private static void propagateCallFlag(boolean[] flag, int[] callCaller, int[] callCallee, int edgeCount) {
		boolean changed = edgeCount > 0;
		while (changed) {
			changed = false;
			for (int e = 0; e < edgeCount; e++) {
				int caller = callCaller[e];
				if (flag[callCallee[e]] && !flag[caller]) {
					flag[caller] = true;
					changed = true;
				}
			}
		}
	}

	private void computeFirstUnderSubset(RuleStartState[] ruleStarts,
										 boolean[] reachesPred,
										 long[][] firstUnder,
										 boolean[] nullUnder)
	{
		final int nRules = ruleStarts.length;
		boolean changed = true;
		while (changed) {
			changed = false;
			for (int r = 0; r < nRules; r++) {
				RuleStartState start;
				if (!reachesPred[r] || (start = ruleStarts[r]) == null) {
					continue;
				}
				Arrays.fill(tmpBits, 0L);
				if (walkFresh(start, false, DEPTH_CALLEE, firstUnder, nullUnder, null, tmpBits, -1) && !nullUnder[r]) {
					nullUnder[r] = true;
					changed = true;
				}
				if (orInto(firstUnder[r], tmpBits)) {
					changed = true;
				}
			}
		}
	}

	private void computeFollow(RuleStopState[] ruleStops,
							   boolean seeAll,
							   long[][] firstRef,
							   boolean[] nullRef,
							   long[][] followOut)
	{
		final int nRules = ruleStops.length;
		int depCap = Math.max(16, nRules * 2);
		int[] depCallee = new int[depCap];
		int[] depCaller = new int[depCap];
		int depCount = 0;

		for (int r = 0; r < nRules; r++) {
			RuleStopState stop = ruleStops[r];
			if (stop == null) {
				continue;
			}
			long[] dst = followOut[r];
			int nt = stop.getNumberOfTransitions();
			for (int i = 0; i < nt; i++) {
				ATNState callerFollow = stop.transition(i).target;
				if (callerFollow == null) {
					continue;
				}
				int callerRule = callerFollow.ruleIndex;
				if (callerRule < 0 || callerRule >= nRules) {
					continue;
				}
				Arrays.fill(tmpBits, 0L);
				boolean reachesStop = walkFresh(callerFollow, seeAll, DEPTH_CALLER, firstRef, nullRef, null, tmpBits, -1);
				orInto(dst, tmpBits);
				if (reachesStop && callerRule != r) {
					if (depCount == depCallee.length) {
						int nextCap = depCallee.length << 1;
						depCallee = Arrays.copyOf(depCallee, nextCap);
						depCaller = Arrays.copyOf(depCaller, nextCap);
					}
					depCallee[depCount] = r;
					depCaller[depCount] = callerRule;
					depCount++;
				}
			}
		}

		boolean changed = depCount > 0;
		while (changed) {
			changed = false;
			for (int e = 0; e < depCount; e++) {
				if (orInto(followOut[depCallee[e]], followOut[depCaller[e]])) {
					changed = true;
				}
			}
		}
	}

	private static ATNState[] snapshotStates(@NotNull ATN atn) {
		ATNState[] snap = atn.statesSnapshot;
		if (snap != null && snap.length == atn.states.size()) {
			return snap;
		}
		return atn.states.toArray(new ATNState[atn.states.size()]);
	}

	/**
	 * Walks intra-rule epsilon closure from {@code start}. When
	 * {@code minPrecedence >= 0} (static precedence-level analysis at depth 0),
	 * {@link PrecedencePredicateTransition}s with {@code prec < minPrecedence}
	 * are pruned and those with {@code prec >= minPrecedence} are traversed as
	 * satisfied. At {@link #DEPTH_CALLER} (after stepping out of a
	 * {@link RuleStopState} to {@code depth < 0}), ALL(*) permanently sets
	 * {@code inContext = false} and treats every
	 * {@link PrecedencePredicateTransition} as epsilon even during
	 * under-approximation ({@code seeAll == false}).
	 */
	boolean walkFresh(@Nullable ATNState start,
					  boolean seeAll,
					  int depthKind,
					  long[][] firstRef,
					  boolean[] nullRef,
					  @Nullable long[] followOnStop,
					  long[] outBits,
					  int minPrecedence)
	{
		if (start == null) {
			return false;
		}
		final int curStamp = OpenTableBase.nextStamp(stamp, visited);
		stamp = curStamp;
		final int nRules = firstRef.length;
		int startNum = start.stateNumber;
		if (startNum < 0 || startNum >= states.length) {
			return false;
		}
		int sp = 0;
		visited[startNum] = curStamp;
		workStack[sp++] = startNum;
		boolean reachedStop = false;

		while (sp > 0) {
			ATNState s = states[workStack[--sp]];
			if (s == null) {
				continue;
			}
			if (s instanceof RuleStopState) {
				reachedStop = true;
				if (followOnStop != null) {
					orInto(outBits, followOnStop);
				}
				continue;
			}

			int nt = s.getNumberOfTransitions();
			for (int i = 0; i < nt; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						orInto(outBits, firstRef[callee]);
						if (nullRef[callee]) {
							sp = pushTarget(rt.followState, curStamp, sp);
						}
					}
				}
				else if (t instanceof PrecedencePredicateTransition) {
					if (minPrecedence >= 0 && depthKind == DEPTH_ZERO) {
						if (((PrecedencePredicateTransition) t).precedence >= minPrecedence) {
							sp = pushTarget(t.target, curStamp, sp);
						}
					}
					else if (seeAll || depthKind == DEPTH_CALLER) {
						sp = pushTarget(t.target, curStamp, sp);
					}
				}
				else if (t instanceof AbstractPredicateTransition) {
					if (seeAll) {
						sp = pushTarget(t.target, curStamp, sp);
					}
				}
				else if (t.isEpsilon()) {
					sp = pushTarget(t.target, curStamp, sp);
				}
				else {
					addTransitionTokens(t, outBits);
				}
			}
		}
		return reachedStop;
	}

	private int pushTarget(@Nullable ATNState target, int curStamp, int sp) {
		if (target != null) {
			int tn = target.stateNumber;
			if (tn >= 0 && tn < states.length && visited[tn] != curStamp) {
				visited[tn] = curStamp;
				workStack[sp++] = tn;
			}
		}
		return sp;
	}

	private void addTransitionTokens(Transition t, long[] outBits) {
		addTransitionTokens(t, outBits, 0);
	}

	void addTransitionTokens(Transition t, long[] outBits, int base) {
		Class<?> cls = t.getClass();
		if (cls == AtomTransition.class) {
			int label = ((AtomTransition) t).label;
			if (label == Token.EOF) {
				outBits[base + (eofBit >>> 6)] |= 1L << eofBit;
			}
			else if (label >= 0 && label <= maxTok) {
				outBits[base + (label >>> 6)] |= 1L << label;
			}
		}
		else if (cls == RangeTransition.class) {
			RangeTransition rt = (RangeTransition) t;
			setRange(outBits, base, rt.from, rt.to);
		}
		else if (cls == WildcardTransition.class) {
			setRange(outBits, base, Token.MIN_USER_TOKEN_TYPE, maxTok);
		}
		else {
			addSetTransitionTokens(t, outBits, base);
		}
	}

	private void addSetTransitionTokens(Transition t, long[] outBits, int base) {
		IntervalSet set = t.label();
		boolean isNotSet = t instanceof NotSetTransition;
		if (!isNotSet && (set == null || set.isNil())) {
			return;
		}
		long[] targetBits = isNotSet ? negScratch : outBits;
		int targetBase = isNotSet ? 0 : base;
		if (isNotSet) {
			Arrays.fill(negScratch, 0L);
		}
		if (set != null && !set.isNil()) {
			List<Interval> intervals = set.getIntervals();
			for (int i = 0, n = intervals.size(); i < n; i++) {
				Interval iv = intervals.get(i);
				setRange(targetBits, targetBase, iv.a, iv.b);
			}
		}
		if (isNotSet && Token.MIN_USER_TOKEN_TYPE <= maxTok) {
			applyNotSetComplement(outBits, base);
		}
	}

	private void applyNotSetComplement(long[] outBits, int base) {
		int lo = Token.MIN_USER_TOKEN_TYPE;
		int loWord = lo >>> 6;
		int hiWord = maxTok >>> 6;
		for (int w = loWord; w <= hiWord; w++) {
			long validMask = ~0L;
			if (w == loWord) {
				validMask &= (~0L << lo);
			}
			if (w == hiWord && (maxTok & 63) != 63) {
				validMask &= (1L << ((maxTok & 63) + 1)) - 1L;
			}
			outBits[base + w] |= (~negScratch[w]) & validMask;
		}
	}

	private void setRange(long[] bits, int base, int from, int to) {
		if (from > to) {
			return;
		}
		if (from <= Token.EOF && to >= Token.EOF) {
			bits[base + (eofBit >>> 6)] |= 1L << eofBit;
		}
		int lo = Math.max(0, from);
		int hi = Math.min(maxTok, to);
		if (lo > hi) {
			return;
		}
		int loWord = lo >>> 6;
		int hiWord = hi >>> 6;
		long hiMask = ((hi & 63) == 63) ? ~0L : ((1L << ((hi & 63) + 1)) - 1L);
		if (loWord == hiWord) {
			bits[base + loWord] |= (~0L << lo) & hiMask;
			return;
		}
		bits[base + loWord] |= (~0L << lo);
		for (int w = loWord + 1; w < hiWord; w++) {
			bits[base + w] = ~0L;
		}
		bits[base + hiWord] |= hiMask;
	}

	boolean orInto(long[] dst, long[] src) {
		boolean changed = false;
		for (int w = 0; w < words; w++) {
			long before = dst[w];
			long after = before | src[w];
			if (after != before) {
				dst[w] = after;
				changed = true;
			}
		}
		return changed;
	}
}
