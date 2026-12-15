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
 *   <li>Bi-directional {@code ll1Dense} seed template ({@code 1..254} proven
 *       unique alternative, {@code 0xFF} proven {@link ATN#LL1_NO_VIABLE_ALT}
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
	private static final int DEPTH_ZERO = 0;
	private static final int DEPTH_CALLEE = 1;
	private static final int DEPTH_CALLER = -1;

	private final ATNState[] states;
	private final int maxTok;
	private final int eofBit;
	private final int words;
	private final int[] workStack;
	private final int[] visited;
	private final long[] tmpBits;
	private final long[] negScratch;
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

	/**
	 * Builds the complete immutable {@link ATNStaticSummary} for a parser
	 * {@link ATN}, or returns {@code null} for lexer/empty/invalid ATNs.
	 */
	@Nullable
	static ATNStaticSummary buildSummary(@NotNull ATN atn) {
		if (atn.grammarType != ATNType.PARSER) {
			return null;
		}
		final RuleStartState[] ruleStarts = atn.ruleToStartState;
		final RuleStopState[] ruleStops = atn.ruleToStopState;
		if (ruleStarts == null || ruleStops == null
			|| ruleStarts.length == 0 || ruleStops.length != ruleStarts.length) {
			return null;
		}
		final int maxTok = atn.maxTokenType;
		if (maxTok < 0) {
			return null;
		}
		final int epoch = atn.structuralEpoch();
		final ATNState[] states = snapshotStates(atn);
		if (states.length == 0) {
			return null;
		}
		return new StaticLL1Analyzer(states, maxTok).build(atn, ruleStarts, ruleStops, epoch);
	}

	/**
	 * Legacy package-private entry point seeding only positive static LL(1)
	 * entries into a caller-supplied {@code dense} buffer (used by unit tests).
	 */
	static void seed(@NotNull ATN atn, @NotNull byte[] dense, int stride) {
		if (atn.grammarType != ATNType.PARSER) {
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
		if (states.length == 0) {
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
		final long[][] firstUnder = new long[nRules][words];
		final boolean[] nullUnder = new boolean[nRules];
		final long[][] followOver = new long[nRules][words];
		final long[][] followUnder = new long[nRules][words];

		computeFirst(ruleStarts, true, firstOver, nullOver);
		computeFirst(ruleStarts, false, firstUnder, nullUnder);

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

		// Per-state intra-rule next-token matrix (zero-volatile sync & recovery).
		final long[] stateNextBits = computeStateNextBits(nStates, firstOver, nullOver);

		// Bi-directional LL(1) dense template (1..254 unique alt, 0xFF proven reject).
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

		// Static precedence-LL(1) seed templates for left-recursive expression loops.
		final ATN.PrecedenceTable[] precTemplates = (nDecs > 0 && stride <= ATN.MAX_PRECEDENCE_LL1_STRIDE)
			? computeStaticPrecedenceTables(atn, nRules, nDecs, stride, firstOver, nullOver, firstUnder, nullUnder,
				followOver, followUnder)
			: null;

		final boolean hasZeroTokenRuleCycle = computeHasZeroTokenRuleCycle(ruleStarts, nullOver);

		return new ATNStaticSummary(
			structuralEpoch, maxTok, eofBit, words, nStates, nRules, nullableCount,
			stride, ll1Rows, stateNextBits, firstOver, followOver, nullOver,
			hasZeroTokenRuleCycle, ll1Template, precTemplates);
	}

	private void runSeedOnly(ATN atn, RuleStartState[] ruleStarts, RuleStopState[] ruleStops, byte[] dense, int stride) {
		final int nRules = ruleStarts.length;
		final int nDecs = atn.decisionToState.size();
		final long[][] firstOver = new long[nRules][words];
		final boolean[] nullOver = new boolean[nRules];
		final long[][] firstUnder = new long[nRules][words];
		final boolean[] nullUnder = new boolean[nRules];
		final long[][] followOver = new long[nRules][words];
		final long[][] followUnder = new long[nRules][words];

		computeFirst(ruleStarts, true, firstOver, nullOver);
		computeFirst(ruleStarts, false, firstUnder, nullUnder);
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
			}
		}
	}

	@Nullable
	private ATN.PrecedenceTable[] computeStaticPrecedenceTables(
			ATN atn, int nRules, int nDecs, int stride,
			long[][] firstOver, boolean[] nullOver,
			long[][] firstUnder, boolean[] nullUnder,
			long[][] followOver, long[][] followUnder)
	{
		ATN.PrecedenceTable[] tables = null;
		long[] u0 = new long[words];
		long[] s0 = new long[words];
		for (int d = 0; d < nDecs; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (!(ds instanceof StarLoopEntryState) || !((StarLoopEntryState) ds).precedenceRuleDecision || ds.nonGreedy) {
				continue;
			}
			int ruleIdx = ds.ruleIndex;
			if (ruleIdx < 0 || ruleIdx >= nRules || ds.getNumberOfTransitions() != 2) {
				continue;
			}
			int maxPrec = findMaxPrecedenceInRule(ruleIdx);
			if (maxPrec < 0) {
				continue;
			}
			if (maxPrec > ATN.MAX_PRECEDENCE_LL1) {
				maxPrec = ATN.MAX_PRECEDENCE_LL1;
			}
			int rows = Math.max(ATN.INITIAL_PRECEDENCE_ROWS, maxPrec + 2);
			if (rows > ATN.MAX_PRECEDENCE_LL1 + 1) {
				rows = ATN.MAX_PRECEDENCE_LL1 + 1;
			}
			byte[] data = new byte[rows * stride];
			boolean anySeeded = false;
			ATNState enterTarget = ds.transition(0).target;
			ATNState exitTarget = ds.transition(1).target;
			long[] u1 = new long[words];
			long[] s1 = new long[words];
			walkFresh(exitTarget, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], u1, -1);
			walkFresh(exitTarget, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], s1, -1);

			for (int p = 0; p < rows; p++) {
				Arrays.fill(u0, 0L);
				Arrays.fill(s0, 0L);
				walkFresh(enterTarget, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], u0, p);
				walkFresh(enterTarget, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], s0, p);
				int rowBase = p * stride;
				for (int w = 0; w < words; w++) {
					// Exit (alt 2) proven unique when token cannot enter loop at precedence p.
					long exitDecided = (~u0[w]) & s1[w];
					while (exitDecided != 0L) {
						int bit = Long.numberOfTrailingZeros(exitDecided);
						exitDecided &= exitDecided - 1L;
						int tok = (w << 6) + bit;
						if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
							data[rowBase + tok] = 2;
							anySeeded = true;
						}
					}
					// Enter (alt 1) proven unique when token is guaranteed predicate-free in loop and disjoint from FOLLOW.
					long enterDecided = s0[w] & (~u1[w]);
					while (enterDecided != 0L) {
						int bit = Long.numberOfTrailingZeros(enterDecided);
						enterDecided &= enterDecided - 1L;
						int tok = (w << 6) + bit;
						if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
							data[rowBase + tok] = 1;
							anySeeded = true;
						}
					}
				}
			}
			if (anySeeded) {
				if (tables == null) {
					tables = new ATN.PrecedenceTable[nDecs];
				}
				tables[d] = new ATN.PrecedenceTable(data, stride, rows);
			}
		}
		return tables;
	}

	private int findMaxPrecedenceInRule(int ruleIdx) {
		int maxPrec = -1;
		for (int i = 0, n = states.length; i < n; i++) {
			ATNState st = states[i];
			if (st == null || st.ruleIndex != ruleIdx) {
				continue;
			}
			int nt = st.getNumberOfTransitions();
			for (int j = 0; j < nt; j++) {
				Transition t = st.transition(j);
				if (t instanceof PrecedencePredicateTransition) {
					int prec = ((PrecedencePredicateTransition) t).precedence;
					if (prec > maxPrec) {
						maxPrec = prec;
					}
				}
			}
		}
		return maxPrec;
	}

	private void computeFirst(RuleStartState[] ruleStarts, boolean seeAll, long[][] firstOut, boolean[] nullOut) {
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
				boolean nul = walkFresh(start, seeAll, DEPTH_CALLEE, firstOut, nullOut, null, tmpBits, -1);
				if (nul && !nullOut[r]) {
					nullOut[r] = true;
					changed = true;
				}
				if (orInto(firstOut[r], tmpBits)) {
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
	 * satisfied.
	 */
	private boolean walkFresh(@Nullable ATNState start,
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
		int next = stamp + 1;
		if (next == 0) {
			Arrays.fill(visited, 0);
			next = 1;
		}
		stamp = next;
		final int curStamp = next;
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
				else if (t instanceof PrecedencePredicateTransition && minPrecedence >= 0 && depthKind == DEPTH_ZERO) {
					if (((PrecedencePredicateTransition) t).precedence >= minPrecedence) {
						sp = pushTarget(t.target, curStamp, sp);
					}
				}
				else if (t instanceof AbstractPredicateTransition) {
					// P0.1: under-approximation (seeAll == false) never traverses any
					// semantic or precedence predicate at DEPTH_ZERO, DEPTH_CALLEE, or
					// DEPTH_CALLER (the sole exception is the depth-0 precedence-table
					// arm above). Over-approximation (seeAll == true) keeps assuming
					// predicates true so stateNextBits / syncCore / isExpectedToken
					// remain unchanged.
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
		Class<?> cls = t.getClass();
		if (cls == AtomTransition.class) {
			int label = ((AtomTransition) t).label;
			if (label == Token.EOF) {
				outBits[eofBit >>> 6] |= 1L << eofBit;
			}
			else if (label >= 0 && label <= maxTok) {
				outBits[label >>> 6] |= 1L << label;
			}
		}
		else if (cls == RangeTransition.class) {
			RangeTransition rt = (RangeTransition) t;
			setRange(outBits, rt.from, rt.to);
		}
		else if (cls == WildcardTransition.class) {
			setRange(outBits, Token.MIN_USER_TOKEN_TYPE, maxTok);
		}
		else {
			IntervalSet set = t.label();
			boolean isNotSet = t instanceof NotSetTransition;
			if (!isNotSet && (set == null || set.isNil())) {
				return;
			}
			long[] targetBits = isNotSet ? negScratch : outBits;
			if (isNotSet) {
				Arrays.fill(negScratch, 0L);
			}
			if (set != null && !set.isNil()) {
				List<Interval> intervals = set.getIntervals();
				for (int i = 0, n = intervals.size(); i < n; i++) {
					Interval iv = intervals.get(i);
					setRange(targetBits, iv.a, iv.b);
				}
			}
			if (isNotSet && Token.MIN_USER_TOKEN_TYPE <= maxTok) {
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
					outBits[w] |= (~negScratch[w]) & validMask;
				}
			}
		}
	}

	private void setRange(long[] bits, int from, int to) {
		if (from > to) {
			return;
		}
		if (from <= Token.EOF && to >= Token.EOF) {
			bits[eofBit >>> 6] |= 1L << eofBit;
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
			bits[loWord] |= (~0L << lo) & hiMask;
			return;
		}
		bits[loWord] |= (~0L << lo);
		for (int w = loWord + 1; w < hiWord; w++) {
			bits[w] = ~0L;
		}
		bits[hiWord] |= hiMask;
	}

	private boolean orInto(long[] dst, long[] src) {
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

	private static final int SCAN_OK = 0;
	private static final int SCAN_DISCOVERED_NULL = 1;
	private static final int SCAN_CYCLIC_OR_UNSAFE = 2;

	/**
	 * Determines whether the ATN's over-approximate zero-token rule-call graph
	 * over {@code optimizedTransitions} contains a directed cycle, a
	 * {@link RuleTransition} attached to a {@link RuleStopState}, or any
	 * unanalyzable/detached transition target.
	 *
	 * <p>Validates every {@link RuleTransition} across all states upfront,
	 * iterates an over-approximate nullability fixed point ({@code optNull},
	 * copy-on-write seeded from {@code nullOver}, including synthetic
	 * {@code optimizedTailCall} propagation) treating every non-rule epsilon
	 * transition (predicates, precedence predicates, and actions) as
	 * traversable, and runs Kahn's topological sort in O(V + E) on the
	 * converged rule-call graph (worst-case O(R*(S + T)) across fixed-point
	 * passes, typically 1 pass on deserialized ATNs). If every rule is ordered,
	 * no direct base-simulator BFS closure under {@code !treatEofAsEpsilon} can
	 * push the same return state twice along a single fresh path.</p>
	 */
	private boolean computeHasZeroTokenRuleCycle(RuleStartState[] ruleStarts,
												 boolean[] nullOver)
	{
		if (hasUnsafeRuleTransition(ruleStarts)) {
			return true;
		}
		final int nRules = ruleStarts.length;
		boolean[] optNull = nullOver;
		final ZeroTokenCallGraph graph = new ZeroTokenCallGraph(nRules);

		while (true) {
			graph.reset();
			boolean discoveredNewNull = false;
			for (int r = 0; r < nRules; r++) {
				RuleStartState start = ruleStarts[r];
				if (start == null) {
					continue;
				}
				if (!isValidState(start)) {
					return true;
				}
				if (start.pureLeaf) {
					continue;
				}
				int status = scanRuleZeroToken(r, start, optNull, graph, !discoveredNewNull);
				if (status == SCAN_CYCLIC_OR_UNSAFE) {
					return true;
				}
				if (status == SCAN_DISCOVERED_NULL) {
					if (optNull == nullOver) {
						optNull = Arrays.copyOf(nullOver, nRules);
					}
					optNull[r] = true;
					discoveredNewNull = true;
				}
			}
			if (!discoveredNewNull) {
				break;
			}
		}
		return graph.hasCycle();
	}

	private boolean isValidState(@Nullable ATNState st) {
		if (st == null) {
			return false;
		}
		int sn = st.stateNumber;
		return sn >= 0 && sn < states.length && states[sn] == st;
	}

	/**
	 * Validates every optimized {@link RuleTransition} across all ATN states
	 * (including mid-rule transitions reachable only after consuming a token),
	 * failing closed on any rule-stop rule call or detached/mismatched target
	 * or follow state.
	 */
	private boolean hasUnsafeRuleTransition(RuleStartState[] ruleStarts) {
		final int nRules = ruleStarts.length;
		for (int i = 0, ns = states.length; i < ns; i++) {
			ATNState st = states[i];
			if (st == null) {
				continue;
			}
			Transition[] frozen = st.frozenOptimizedTransitions();
			int nt = frozen != null ? frozen.length : st.getNumberOfOptimizedTransitions();
			for (int j = 0; j < nt; j++) {
				Transition t = frozen != null ? frozen[j] : st.getOptimizedTransition(j);
				if (t.serializationType == Transition.RULE) {
					if (st.stateType == ATNState.RULE_STOP) {
						return true;
					}
					RuleTransition rt = (RuleTransition) t;
					ATNState target = rt.target;
					int callee = target != null ? target.ruleIndex : -1;
					if (callee < 0 || callee >= nRules || target != ruleStarts[callee]
						|| !isValidState(rt.followState)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private int scanRuleZeroToken(int r, RuleStartState start, boolean[] optNull,
								  ZeroTokenCallGraph graph, boolean recordEdges)
	{
		final int curStamp = OpenTableBase.nextStamp(stamp, visited);
		stamp = curStamp;
		final int edgeTag = recordEdges ? graph.nextEdgeTag() : 0;
		boolean newlyNullable = false;
		int sp = 0;
		visited[start.stateNumber] = curStamp;
		workStack[sp++] = start.stateNumber;

		while (sp > 0) {
			ATNState s = states[workStack[--sp]];
			if (s.stateType == ATNState.RULE_STOP) {
				if (!optNull[r]) {
					newlyNullable = true;
				}
				continue;
			}
			Transition[] frozen = s.frozenOptimizedTransitions();
			int nt = frozen != null ? frozen.length : s.getNumberOfOptimizedTransitions();
			for (int i = 0; i < nt; i++) {
				Transition t = frozen != null ? frozen[i] : s.getOptimizedTransition(i);
				if (!t.epsilon) {
					continue;
				}
				if (t.serializationType == Transition.RULE) {
					RuleTransition rt = (RuleTransition) t;
					int callee = rt.target.ruleIndex;
					if (callee == r) {
						return SCAN_CYCLIC_OR_UNSAFE;
					}
					if (recordEdges && !newlyNullable && !graph.addEdge(r, callee, edgeTag)) {
						return SCAN_CYCLIC_OR_UNSAFE;
					}
					if (optNull[callee]) {
						if (rt.optimizedTailCall && !optNull[r]) {
							newlyNullable = true;
						}
						int fsn = rt.followState.stateNumber;
						if (visited[fsn] != curStamp) {
							visited[fsn] = curStamp;
							workStack[sp++] = fsn;
						}
					}
				}
				else {
					ATNState tgt = t.target;
					if (!isValidState(tgt)) {
						return SCAN_CYCLIC_OR_UNSAFE;
					}
					int tsn = tgt.stateNumber;
					if (visited[tsn] != curStamp) {
						visited[tsn] = curStamp;
						workStack[sp++] = tsn;
					}
				}
			}
		}
		return newlyNullable ? SCAN_DISCOVERED_NULL : SCAN_OK;
	}

	/** Compact adjacency-list builder and Kahn topological-sort cycle detector. */
	static final class ZeroTokenCallGraph {
		final int nRules;
		final int[] head;
		final int[] inDegree;
		final int[] edgeSeen;
		int[] edgeTo;
		int[] edgeNext;
		int edgeCount;
		int edgeTagBase;

		ZeroTokenCallGraph(int nRules) {
			this.nRules = nRules;
			this.head = new int[nRules];
			this.inDegree = new int[nRules];
			this.edgeSeen = new int[nRules];
			int cap = initialEdgeCapacity(nRules);
			this.edgeTo = new int[cap];
			this.edgeNext = new int[cap];
		}

		static int initialEdgeCapacity(int nRules) {
			return nRules <= (OpenTableBase.MAX_CAPACITY >>> 1)
				? Math.max(16, nRules << 1)
				: OpenTableBase.MAX_CAPACITY;
		}

		static int nextEdgeCapacity(int currentCap) {
			int next = currentCap << 1;
			return next > 0 ? next : -1;
		}

		void reset() {
			Arrays.fill(head, -1);
			Arrays.fill(inDegree, 0);
			edgeCount = 0;
		}

		int nextEdgeTag() {
			int next = OpenTableBase.nextStamp(edgeTagBase, edgeSeen);
			edgeTagBase = next;
			return next;
		}

		boolean addEdge(int from, int to, int edgeTag) {
			if (edgeSeen[to] == edgeTag) {
				return true;
			}
			edgeSeen[to] = edgeTag;
			if (edgeCount == edgeTo.length) {
				int newCap = nextEdgeCapacity(edgeTo.length);
				if (newCap < 0) {
					return false;
				}
				edgeTo = Arrays.copyOf(edgeTo, newCap);
				edgeNext = Arrays.copyOf(edgeNext, newCap);
			}
			edgeTo[edgeCount] = to;
			edgeNext[edgeCount] = head[from];
			head[from] = edgeCount++;
			inDegree[to]++;
			return true;
		}

		/** Runs Kahn's topological sort reusing {@link #edgeSeen} as the queue. */
		boolean hasCycle() {
			final int[] queue = edgeSeen;
			int qHead = 0;
			int qTail = 0;
			for (int r = 0; r < nRules; r++) {
				if (inDegree[r] == 0) {
					queue[qTail++] = r;
				}
			}
			while (qHead < qTail) {
				int u = queue[qHead++];
				for (int e = head[u]; e >= 0; e = edgeNext[e]) {
					int v = edgeTo[e];
					if (--inDegree[v] == 0) {
						queue[qTail++] = v;
					}
				}
			}
			return qTail < nRules;
		}
	}
}
