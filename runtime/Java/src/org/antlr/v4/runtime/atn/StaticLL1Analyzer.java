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
 * Bitset fixed-point static partial-LL(1) analyzer that seeds provably
 * unambiguous, predicate-free {@code (decision, token) -> alt} entries into
 * {@link ATN#ll1Dense}.
 *
 * <p>For every greedy parser decision {@code d} and alternative {@code a}, the
 * analyzer computes two bit-vector lookahead sets using shared per-rule
 * {@code FIRST}/{@code FOLLOW} fixed points:</p>
 * <ul>
 *   <li>{@code U[a]} (over-approximation): all tokens reachable along
 *       alternative {@code a} assuming every semantic and precedence predicate
 *       evaluates to {@code true} and walking all global caller {@code FOLLOW}
 *       edges (including {@link Token#EOF}).</li>
 *   <li>{@code S[a]} (under-approximation): tokens reachable along a guaranteed
 *       predicate-free path in alternative {@code a}, mirroring ALL(*)
 *       {@link EpsilonClosure} predicate dropping (all predicates at depth 0
 *       skipped; context-independent predicates skipped at all depths;
 *       precedence predicates traversed only at callee depth &gt; 0 and skipped
 *       at depth &lt;= 0).</li>
 * </ul>
 *
 * <p>Whenever a token {@code t} appears in {@code S[a]} and in no other
 * {@code U[b]} ({@code b != a}), alternative {@code a} is the unique viable
 * prediction for {@code t} under every predicate valuation and every outer
 * context—including for precedence decisions such as left-recursive operator
 * loops on non-operator exit tokens. Seeding these entries once into
 * {@link ATN#ll1Dense} allows {@link org.antlr.v4.runtime.Parser} to resolve
 * them in a single array load without DFA traversal and avoids constructing
 * cold DFA states for trivially LL(1) tokens.</p>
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
	 * Computes static partial-LL(1) entries for {@code atn} and writes any
	 * empty ({@code 0}) slots in {@code dense}.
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
		new StaticLL1Analyzer(states, maxTok).run(atn, ruleStarts, ruleStops, dense, stride);
	}

	private void run(ATN atn, RuleStartState[] ruleStarts, RuleStopState[] ruleStops, byte[] dense, int stride) {
		final int nRules = ruleStarts.length;
		final int nDecs = atn.decisionToState.size();

		final long[][] firstOver = new long[nRules][words];
		final boolean[] nullOver = new boolean[nRules];
		final long[][] firstUnder = new long[nRules][words];
		final boolean[] nullUnder = new boolean[nRules];
		final long[][] followOver = new long[nRules][words];
		final long[][] followUnder = new long[nRules][words];

		// Phases 1 & 2: Per-rule FIRST / nullable (over-approx and callee under-approx).
		computeFirst(ruleStarts, true, firstOver, nullOver);
		computeFirst(ruleStarts, false, firstUnder, nullUnder);

		// Phase 3: Per-rule FOLLOW_over (any rule may be entered as start rule, so EOF is possible).
		final int eofWord = eofBit >>> 6;
		final long eofMask = 1L << eofBit;
		for (int r = 0; r < nRules; r++) {
			followOver[r][eofWord] |= eofMask;
		}
		computeFollow(ruleStops, true, firstOver, nullOver, followOver);

		// Phase 4: Per-rule FOLLOW_under (predicate-free caller FOLLOW at depth < 0; no synthetic EOF).
		computeFollow(ruleStops, false, firstUnder, nullUnder, followUnder);

		// Phase 5: Per-decision bitwise uniqueness check and seeding into dense[].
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
			for (int a = 0; a < nAlts; a++) {
				Transition tr = ds.transition(a);
				long[] ua = uBuf[a];
				long[] sa = sBuf[a];
				Arrays.fill(ua, 0L);
				Arrays.fill(sa, 0L);
				if (tr.isEpsilon()) {
					if (tr instanceof AbstractPredicateTransition) {
						// Depth-0 predicate on decision edge itself:
						// included in U[a] (over-approx), skipped in S[a] (under-approx).
						walkFresh(tr.target, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua);
					}
					else if (tr instanceof RuleTransition) {
						RuleTransition rt = (RuleTransition) tr;
						int callee = rt.ruleIndex;
						if (callee >= 0 && callee < nRules) {
							orInto(ua, firstOver[callee]);
							if (nullOver[callee] && rt.followState != null) {
								walkFresh(rt.followState, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua);
							}
							orInto(sa, firstUnder[callee]);
							if (nullUnder[callee] && rt.followState != null) {
								walkFresh(rt.followState, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], sa);
							}
						}
					}
					else if (tr.target != null) {
						walkFresh(tr.target, true, DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], ua);
						walkFresh(tr.target, false, DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], sa);
					}
				}
				else {
					addTransitionTokens(tr, ua);
					orInto(sa, ua);
				}
			}

			final boolean isPrecDfa = atn.decisionToDFA != null && d < atn.decisionToDFA.length
				&& atn.decisionToDFA[d] != null && atn.decisionToDFA[d].isPrecedenceDfa();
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
				if (unique == 0L) {
					continue;
				}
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
		}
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
				boolean nul = walkFresh(start, seeAll, DEPTH_CALLEE, firstOut, nullOut, null, tmpBits);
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
				boolean reachesStop = walkFresh(callerFollow, seeAll, DEPTH_CALLER, firstRef, nullRef, null, tmpBits);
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

	private boolean walkFresh(@Nullable ATNState start,
							  boolean seeAll,
							  int depthKind,
							  long[][] firstRef,
							  boolean[] nullRef,
							  @Nullable long[] followOnStop,
							  long[] outBits)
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
				else if (t instanceof AbstractPredicateTransition) {
					boolean traverse = seeAll;
					if (!traverse) {
						if (depthKind == DEPTH_CALLEE) {
							traverse = (t instanceof PrecedencePredicateTransition)
								|| (t instanceof PredicateTransition && ((PredicateTransition) t).isCtxDependent);
						}
						else if (depthKind == DEPTH_CALLER) {
							traverse = (t instanceof PredicateTransition && ((PredicateTransition) t).isCtxDependent);
						}
					}
					if (traverse) {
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
}
