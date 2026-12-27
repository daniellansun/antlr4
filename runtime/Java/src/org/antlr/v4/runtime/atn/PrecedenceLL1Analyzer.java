/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private static precedence-LL(1) analyzer extracted from
 * {@link StaticLL1Analyzer}.
 *
 * <p>Builds immutable {@link ATN.PrecedenceTable} seed templates across
 * precedence levels {@code 0..maxPrec} for both:</p>
 * <ul>
 *   <li>left-recursive {@link StarLoopEntryState} decisions (proving exit
 *       via {@code (~u0[p]) & (s1Caller | ~u1)} under structural loop-end,
 *       action-free enter, and non-nullable enter invariants, and proving enter
 *       via {@code s0[p] & (~uExt) & (~u0Blocked[p])} by partitioning
 *       {@link RuleStopState} returns into direct self-loopbacks vs. external
 *       callers); and</li>
 *   <li>non-{@link StarLoopEntryState} pure-precedence decisions (such as the
 *       inner operator switch of a left-recursive rule) using unpruned
 *       disjointness {@code unique & uBuf[a] & sBuf[a](p) & (~uCustomPred[a])}.</li>
 * </ul>
 *
 * <p>Whenever any depth-0 epsilon path can cross an {@link ActionTransition}
 * (including via a nullable callee rule with {@code reachesAction[callee]}),
 * ALL(*) disables {@code collectPredicates} for subsequent
 * {@link PrecedencePredicateTransition}s; this analyzer conservatively disables
 * precedence pruning in {@code u0} and suppresses enhanced Theorem 1A/1B/2A
 * seeding so the static table never disagrees with ALL(*).</p>
 *
 * <p>Marks empty ({@code 0}) slots in the static LL(1) dense template with
 * {@link ATN#LL1_CHECK_PRECEDENCE} ({@code 0xFE}) wherever a precedence table
 * holds at least one proven entry, while never overwriting positive LL(1)
 * alternatives or {@link ATN#LL1_NO_VIABLE_ALT} reject certificates.</p>
 */
final class PrecedenceLL1Analyzer {

	/** Global byte budget across all static precedence tables in one ATN (1 MiB). */
	static final int MAX_TOTAL_STATIC_PRECEDENCE_BYTES = 1024 * 1024;

	private final StaticLL1Analyzer parent;
	private final ATNState[] states;
	private final int maxTok;
	private final int eofBit;
	private final int words;
	private final int nRules;
	private final long[][] firstOver;
	private final boolean[] nullOver;
	private final long[][] firstUnder;
	private final boolean[] nullUnder;
	private final long[][] followOver;
	private final long[][] followUnder;
	private final boolean[] reachesPred;
	private final boolean[] reachesAction;

	private final long[] u0;
	private final long[] s0;
	private final long[] u0Blocked;
	private final long[] uExt;
	private final long[] u1;
	private final long[] s1;
	private final long[] sAlt;
	private final long[] unique;
	private final long[] seededTokens;
	private long[][] uBuf = new long[0][];
	private long[][] uCustomPred = new long[0][];
	private int[] blockedRoots;
	private final int[] blockedWalked;
	private int blockedWalkStamp;
	private final int[] auxStack;
	private final int[] auxVisited;
	private int auxStamp;

	/**
	 * Stores the parent analyzer's state geometry and the FIRST, nullability, FOLLOW, predicate, and action rows.
	 *
	 * @param parent analyzer that supplies states, token width, and the EOF bit
	 * @param firstOver over-approximate FIRST sets, one row per rule
	 * @param nullOver over-approximate nullability of each rule
	 * @param firstUnder under-approximate FIRST sets, one row per rule
	 * @param nullUnder under-approximate nullability of each rule
	 * @param followOver over-approximate FOLLOW sets, one row per rule
	 * @param followUnder under-approximate FOLLOW sets, one row per rule
	 * @param reachesPred whether each rule's epsilon closure reaches a predicate
	 * @param reachesAction whether each rule's epsilon closure reaches an action
	 */
	PrecedenceLL1Analyzer(@NotNull StaticLL1Analyzer parent,
						  @NotNull long[][] firstOver,
						  @NotNull boolean[] nullOver,
						  @NotNull long[][] firstUnder,
						  @NotNull boolean[] nullUnder,
						  @NotNull long[][] followOver,
						  @NotNull long[][] followUnder,
						  @NotNull boolean[] reachesPred,
						  @NotNull boolean[] reachesAction)
	{
		this.parent = parent;
		this.states = parent.states;
		this.maxTok = parent.maxTok;
		this.eofBit = parent.eofBit;
		this.words = parent.words;
		this.nRules = firstOver.length;
		this.firstOver = firstOver;
		this.nullOver = nullOver;
		this.firstUnder = firstUnder;
		this.nullUnder = nullUnder;
		this.followOver = followOver;
		this.followUnder = followUnder;
		this.reachesPred = reachesPred;
		this.reachesAction = reachesAction;
		this.u0 = new long[words];
		this.s0 = new long[words];
		this.u0Blocked = new long[words];
		this.uExt = new long[words];
		this.u1 = new long[words];
		this.s1 = new long[words];
		this.sAlt = new long[words];
		this.unique = new long[words];
		this.seededTokens = new long[words];
		this.blockedRoots = new int[states.length];
		this.blockedWalked = new int[states.length];
		this.auxStack = new int[states.length];
		this.auxVisited = new int[states.length];
	}

	/**
	 * Builds a precedence-LL(1) seed table for each eligible decision.
	 * Non-greedy decisions and rules without a recorded precedence are skipped.
	 *
	 * @param atn parser ATN
	 * @param ruleStops stop state of each rule
	 * @param nRules number of rules
	 * @param nDecs number of decisions
	 * @param stride token columns in each precedence row
	 * @param ll1Template static LL(1) template whose precedence slots are marked, or {@code null}
	 * @return one table per decision, with null slots for skipped decisions, or {@code null} when none are built
	 */
	@Nullable
	ATN.PrecedenceTable[] computeStaticPrecedenceTables(@NotNull ATN atn,
														@NotNull RuleStopState[] ruleStops,
														int nRules,
														int nDecs,
														int stride,
														@Nullable byte[] ll1Template)
	{
		int[] maxPrecByRule = new int[nRules];
		long[] precMaskByRule = new long[nRules];
		boolean[] highPrecByRule = new boolean[nRules];
		collectRulePrecedenceInfo(nRules, maxPrecByRule, precMaskByRule, highPrecByRule);
		ATN.PrecedenceTable[] tables = null;
		int totalBytes = 0;

		for (int d = 0; d < nDecs; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy) {
				continue;
			}
			int ruleIdx = ds.ruleIndex;
			if (ruleIdx < 0 || ruleIdx >= nRules) {
				continue;
			}
			int maxPrec = maxPrecByRule[ruleIdx];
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
			long tableBytesL = (long) rows * (long) stride;
			if (tableBytesL <= 0L || totalBytes + tableBytesL > MAX_TOTAL_STATIC_PRECEDENCE_BYTES) {
				continue;
			}
			final long precMask = precMaskByRule[ruleIdx];
			final boolean hasHighPrec = highPrecByRule[ruleIdx];
			final boolean isStarPrec = (ds instanceof StarLoopEntryState)
				&& ((StarLoopEntryState) ds).precedenceRuleDecision;
			Arrays.fill(seededTokens, 0L);
			ATN.PrecedenceTable pt;
			if (isStarPrec) {
				pt = buildStarLoopPrecedenceTable(ds, ruleStops[ruleIdx], ruleIdx, rows, stride, maxPrec, precMask, hasHighPrec);
			}
			else {
				int nAlts = ds.getNumberOfTransitions();
				if (nAlts <= 0 || nAlts > ATN.MAX_LL1_DENSE_ALT || !reachesDepthZeroPrecedence(ds)) {
					continue;
				}
				if (uBuf.length < nAlts) {
					uBuf = new long[nAlts][words];
					uCustomPred = new long[nAlts][words];
				}
				pt = buildPurePrecedenceBlockTable(ds, ruleIdx, nAlts, rows, stride, maxPrec, precMask, hasHighPrec);
			}
			if (pt != null) {
				if (tables == null) {
					tables = new ATN.PrecedenceTable[nDecs];
				}
				tables[d] = pt;
				totalBytes += pt.data.length;
				if (ll1Template != null) {
					markLl1TemplatePrecedenceSlots(ll1Template, d, stride);
				}
			}
		}
		return tables;
	}

	private static boolean rowRepeatsPrevious(int p, int maxPrec, long precMask, boolean hasHighPrec) {
		if (p <= 0) {
			return false;
		}
		int prev = p - 1;
		if (prev > maxPrec) {
			return true;
		}
		return prev < 64 && !hasHighPrec && ((precMask >>> prev) & 1L) == 0L;
	}

	@Nullable
	private ATN.PrecedenceTable buildStarLoopPrecedenceTable(@NotNull DecisionState ds,
															 @Nullable RuleStopState ruleStop,
															 int ruleIdx,
															 int rows,
															 int stride,
															 int maxPrec,
															 long precMask,
															 boolean hasHighPrec)
	{
		if (ds.getNumberOfTransitions() != 2) {
			return null;
		}
		ATNState enterTarget = ds.transition(0).target;
		ATNState exitTarget = ds.transition(1).target;
		if (enterTarget == null || exitTarget == null) {
			return null;
		}
		final boolean eStruct = isDirectLoopEndToStop(exitTarget, ruleStop);
		final boolean noAction = !hasActionOnEpsilonPath(enterTarget);

		Arrays.fill(u1, 0L);
		Arrays.fill(s1, 0L);
		parent.walkFresh(exitTarget, true, StaticLL1Analyzer.DEPTH_ZERO, firstOver, nullOver, followOver[ruleIdx], u1, -1);
		parent.walkFresh(exitTarget, false, StaticLL1Analyzer.DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], s1, -1);

		if (eStruct && noAction && ruleStop != null) {
			computeExternalFollow(ruleStop, ds);
		}

		// u0Blocked(p) is monotonically non-decreasing in p; accumulate walks incrementally
		// across rows so each blocked root is walked at most once per decision (O(maxPrec)).
		Arrays.fill(u0Blocked, 0L);
		final int curBlockedStamp = OpenTableBase.nextStamp(blockedWalkStamp, blockedWalked);
		blockedWalkStamp = curBlockedStamp;

		byte[] data = new byte[rows * stride];
		boolean anySeeded = false;
		for (int p = 0; p < rows; p++) {
			int rowBase = p * stride;
			if (rowRepeatsPrevious(p, maxPrec, precMask, hasHighPrec)) {
				System.arraycopy(data, rowBase - stride, data, rowBase, stride);
				continue;
			}
			Arrays.fill(u0, 0L);
			Arrays.fill(s0, 0L);
			// When enterTarget can cross an ActionTransition, ALL(*) sets continueCollecting = false
			// and skips subsequent PrecedencePredicateTransitions; keep u0 unpruned (minPrec = -1).
			int u0MinPrec = noAction ? p : -1;
			boolean enterNullOrTail = walkEnterOverCheckNullOrTail(enterTarget, u0MinPrec, followOver[ruleIdx]);
			parent.walkFresh(enterTarget, false, StaticLL1Analyzer.DEPTH_ZERO, firstUnder, nullUnder, followUnder[ruleIdx], s0, p);

			boolean enhanced = eStruct && noAction && !enterNullOrTail;
			if (enhanced) {
				collectBlockedOver(enterTarget, p, ruleIdx, u0Blocked, curBlockedStamp);
			}

			for (int w = 0; w < words; w++) {
				long exitDecided = enhanced
					? ((~u0[w]) & (s1[w] | ~u1[w]))
					: ((~u0[w]) & s1[w]);
				if (w == 0) {
					exitDecided &= ~1L;
				}
				if (writeDecidedWord(data, rowBase, w, exitDecided, (byte) 2)) {
					anySeeded = true;
				}
				long enterDecided = enhanced
					? (s0[w] & (~uExt[w]) & (~u0Blocked[w]))
					: (s0[w] & (~u1[w]));
				if (writeDecidedWord(data, rowBase, w, enterDecided, (byte) 1)) {
					anySeeded = true;
				}
			}
		}
		return anySeeded ? new ATN.PrecedenceTable(data, stride, rows, true) : null;
	}

	@Nullable
	private ATN.PrecedenceTable buildPurePrecedenceBlockTable(@NotNull DecisionState ds,
															  int ruleIdx,
															  int nAlts,
															  int rows,
															  int stride,
															  int maxPrec,
															  long precMask,
															  boolean hasHighPrec)
	{
		if (hasActionOnEpsilonPath(ds) || !collectPurePrecOverAndUnique(ds, ruleIdx, nAlts)) {
			return null;
		}
		byte[] data = new byte[rows * stride];
		boolean anySeeded = seedPurePrecAlts(ds, ruleIdx, nAlts, rows, stride, maxPrec, precMask, hasHighPrec, data);
		return anySeeded ? new ATN.PrecedenceTable(data, stride, rows, true) : null;
	}

	private boolean collectPurePrecOverAndUnique(@NotNull DecisionState ds, int ruleIdx, int nAlts) {
		boolean anyNullable = false;
		for (int a = 0; a < nAlts; a++) {
			Transition tr = ds.transition(a);
			long[] ua = uBuf[a];
			long[] up = uCustomPred[a];
			Arrays.fill(ua, 0L);
			Arrays.fill(up, 0L);
			if (tr.isEpsilon()) {
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						parent.orInto(ua, firstOver[callee]);
						if (reachesPred[callee]) {
							parent.orInto(up, firstOver[callee]);
						}
						if (nullOver[callee] && rt.followState != null) {
							anyNullable |= parent.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_ZERO,
								firstOver, nullOver, followOver[ruleIdx], ua, -1);
							if (reachesPred[callee]) {
								parent.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_ZERO,
									firstOver, nullOver, followOver[ruleIdx], up, -1);
							}
							else {
								collectBlockedOver(rt.followState, -1, ruleIdx, up);
							}
						}
					}
				}
				else if (tr instanceof PredicateTransition) {
					anyNullable |= parent.walkFresh(tr.target, true, StaticLL1Analyzer.DEPTH_ZERO,
						firstOver, nullOver, followOver[ruleIdx], ua, -1);
					parent.orInto(up, ua);
				}
				else if (tr.target != null) {
					anyNullable |= parent.walkFresh(tr.target, true, StaticLL1Analyzer.DEPTH_ZERO,
						firstOver, nullOver, followOver[ruleIdx], ua, -1);
					collectBlockedOver(tr.target, -1, ruleIdx, up);
				}
			}
			else {
				parent.addTransitionTokens(tr, ua, 0);
			}
		}
		if (anyNullable) {
			return false;
		}
		boolean anyUnique = false;
		for (int w = 0; w < words; w++) {
			long once = 0L;
			long multi = 0L;
			for (int a = 0; a < nAlts; a++) {
				long u = uBuf[a][w];
				multi |= (once & u);
				once |= u;
			}
			long uniq = once & ~multi;
			unique[w] = uniq;
			if (uniq != 0L) {
				anyUnique = true;
			}
		}
		return anyUnique;
	}

	private boolean seedPurePrecAlts(@NotNull DecisionState ds,
									 int ruleIdx,
									 int nAlts,
									 int rows,
									 int stride,
									 int maxPrec,
									 long precMask,
									 boolean hasHighPrec,
									 byte[] data)
	{
		boolean anySeeded = false;
		boolean hasComplexAlt = false;
		boolean[] complexPrecAlt = null;
		for (int a = 0; a < nAlts; a++) {
			Transition tr = ds.transition(a);
			byte altVal = (byte) (a + 1);
			if (!tr.isEpsilon()) {
				Arrays.fill(sAlt, 0L);
				parent.addTransitionTokens(tr, sAlt, 0);
				if (stampDecidedAcrossRows(data, stride, rows, a, altVal)) {
					anySeeded = true;
				}
			}
			else if (tr instanceof PrecedencePredicateTransition) {
				PrecedencePredicateTransition ppt = (PrecedencePredicateTransition) tr;
				if (ppt.target == null) {
					continue;
				}
				if (!reachesDepthZeroPrecedence(ppt.target)) {
					int activeRows = ppt.precedence >= rows ? rows : Math.max(0, ppt.precedence + 1);
					if (activeRows > 0) {
						Arrays.fill(sAlt, 0L);
						parent.walkFresh(ppt.target, false, StaticLL1Analyzer.DEPTH_ZERO,
							firstUnder, nullUnder, followUnder[ruleIdx], sAlt, 0);
						if (stampDecidedAcrossRows(data, stride, activeRows, a, altVal)) {
							anySeeded = true;
						}
					}
				}
				else {
					if (complexPrecAlt == null) {
						complexPrecAlt = new boolean[nAlts];
					}
					complexPrecAlt[a] = true;
					hasComplexAlt = true;
				}
			}
			else if (!(tr instanceof AbstractPredicateTransition)) {
				hasComplexAlt = true;
			}
		}
		if (!hasComplexAlt) {
			return anySeeded;
		}
		for (int p = 0; p < rows; p++) {
			int rowBase = p * stride;
			if (rowRepeatsPrevious(p, maxPrec, precMask, hasHighPrec)) {
				System.arraycopy(data, rowBase - stride, data, rowBase, stride);
				continue;
			}
			for (int a = 0; a < nAlts; a++) {
				Transition tr = ds.transition(a);
				if (!tr.isEpsilon() || tr instanceof AbstractPredicateTransition) {
					if (complexPrecAlt == null || !complexPrecAlt[a]) {
						continue;
					}
					PrecedencePredicateTransition ppt = (PrecedencePredicateTransition) tr;
					if (ppt.precedence < p) {
						continue;
					}
					Arrays.fill(sAlt, 0L);
					parent.walkFresh(ppt.target, false, StaticLL1Analyzer.DEPTH_ZERO,
						firstUnder, nullUnder, followUnder[ruleIdx], sAlt, p);
				}
				else if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					Arrays.fill(sAlt, 0L);
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						parent.orInto(sAlt, firstUnder[callee]);
						if (nullUnder[callee] && rt.followState != null) {
							parent.walkFresh(rt.followState, false, StaticLL1Analyzer.DEPTH_ZERO,
								firstUnder, nullUnder, followUnder[ruleIdx], sAlt, p);
						}
					}
				}
				else if (tr.target != null) {
					Arrays.fill(sAlt, 0L);
					parent.walkFresh(tr.target, false, StaticLL1Analyzer.DEPTH_ZERO,
						firstUnder, nullUnder, followUnder[ruleIdx], sAlt, p);
				}
				else {
					continue;
				}
				byte altVal = (byte) (a + 1);
				for (int w = 0; w < words; w++) {
					long decided = unique[w] & uBuf[a][w] & sAlt[w] & (~uCustomPred[a][w]);
					if (writeDecidedWord(data, rowBase, w, decided, altVal)) {
						anySeeded = true;
					}
				}
			}
		}
		return anySeeded;
	}

	private boolean stampDecidedAcrossRows(byte[] data, int stride, int activeRows, int altIdx, byte altVal) {
		boolean wrote = false;
		for (int w = 0; w < words; w++) {
			long mask = unique[w] & uBuf[altIdx][w] & sAlt[w] & (~uCustomPred[altIdx][w]);
			long writtenMask = 0L;
			while (mask != 0L) {
				int bit = Long.numberOfTrailingZeros(mask);
				mask &= mask - 1L;
				int tok = (w << 6) + bit;
				if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
					for (int p = 0; p < activeRows; p++) {
						data[p * stride + tok] = altVal;
					}
					writtenMask |= 1L << bit;
					wrote = true;
				}
			}
			if (writtenMask != 0L) {
				seededTokens[w] |= writtenMask;
			}
		}
		return wrote;
	}

	private boolean writeDecidedWord(byte[] data, int rowBase, int wordIdx, long mask, byte altVal) {
		boolean wrote = false;
		long writtenMask = 0L;
		while (mask != 0L) {
			int bit = Long.numberOfTrailingZeros(mask);
			mask &= mask - 1L;
			int tok = (wordIdx << 6) + bit;
			if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
				data[rowBase + tok] = altVal;
				writtenMask |= 1L << bit;
				wrote = true;
			}
		}
		if (writtenMask != 0L) {
			seededTokens[wordIdx] |= writtenMask;
		}
		return wrote;
	}

	private void markLl1TemplatePrecedenceSlots(@NotNull byte[] ll1Template,
												int decision,
												int stride)
	{
		int base = decision * stride;
		if (base + maxTok >= ll1Template.length) {
			return;
		}
		for (int w = 0; w < words; w++) {
			long mask = seededTokens[w];
			while (mask != 0L) {
				int bit = Long.numberOfTrailingZeros(mask);
				mask &= mask - 1L;
				int tok = (w << 6) + bit;
				if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
					byte cur = ll1Template[base + tok];
					if (cur == 0 || cur == (byte) ATN.LL1_CHECK_CTX_FOLLOW) {
						ll1Template[base + tok] = (byte) ATN.LL1_CHECK_PRECEDENCE;
					}
				}
			}
		}
	}

	private static boolean isDirectLoopEndToStop(@NotNull ATNState exitTarget, @Nullable RuleStopState ruleStop) {
		if (ruleStop == null || !(exitTarget instanceof LoopEndState) || exitTarget.getNumberOfTransitions() != 1) {
			return false;
		}
		Transition tr = exitTarget.transition(0);
		return tr.getClass() == EpsilonTransition.class && tr.target == ruleStop;
	}

	private boolean isDirectSelfLoopback(@NotNull Transition stopTr, @NotNull DecisionState loopEntry) {
		if (stopTr.getClass() != EpsilonTransition.class) {
			return false;
		}
		EpsilonTransition et = (EpsilonTransition) stopTr;
		if (et.outermostPrecedenceReturn() != -1 || et.target == null) {
			return false;
		}
		int sp = initAuxWalk(et.target);
		if (sp == 0) {
			return false;
		}
		int curStamp = auxStamp;
		boolean sawLoopEntry = false;
		while (sp > 0) {
			ATNState s = states[auxStack[--sp]];
			if (s == null) {
				return false;
			}
			if (s == loopEntry) {
				sawLoopEntry = true;
				continue;
			}
			int nt = s.getNumberOfTransitions();
			if (nt == 0 || s instanceof RuleStopState) {
				return false;
			}
			for (int i = 0; i < nt; i++) {
				Transition t = s.transition(i);
				if (t.getClass() == EpsilonTransition.class) {
					if (((EpsilonTransition) t).outermostPrecedenceReturn() != -1) {
						return false;
					}
				}
				else if (!(t instanceof ActionTransition)) {
					return false;
				}
				ATNState tgt = t.target;
				if (tgt == null) {
					return false;
				}
				int tn = tgt.stateNumber;
				if (tn < 0 || tn >= states.length) {
					return false;
				}
				if (auxVisited[tn] != curStamp) {
					auxVisited[tn] = curStamp;
					auxStack[sp++] = tn;
				}
			}
		}
		return sawLoopEntry;
	}

	private void computeExternalFollow(@NotNull RuleStopState ruleStop, @NotNull DecisionState loopEntry) {
		Arrays.fill(uExt, 0L);
		uExt[eofBit >>> 6] |= 1L << eofBit;
		for (int i = 0, nt = ruleStop.getNumberOfTransitions(); i < nt; i++) {
			Transition tr = ruleStop.transition(i);
			if (isDirectSelfLoopback(tr, loopEntry)) {
				continue;
			}
			if (!tr.isEpsilon()) {
				parent.addTransitionTokens(tr, uExt, 0);
				continue;
			}
			ATNState callerFollow = tr.target;
			if (callerFollow == null) {
				continue;
			}
			int callerRule = callerFollow.ruleIndex;
			long[] callerFollowBits = (callerRule >= 0 && callerRule < nRules) ? followOver[callerRule] : null;
			parent.walkFresh(callerFollow, true, StaticLL1Analyzer.DEPTH_CALLER,
				firstOver, nullOver, callerFollowBits, uExt, -1);
		}
	}

	private boolean walkEnterOverCheckNullOrTail(@NotNull ATNState start, int minPrec, @Nullable long[] followOnStop) {
		int sp = initAuxWalk(start);
		int curStamp = auxStamp;
		boolean nullOrTail = false;
		while (sp > 0) {
			ATNState s = states[auxStack[--sp]];
			if (s == null) {
				continue;
			}
			if (s instanceof RuleStopState) {
				nullOrTail = true;
				if (followOnStop != null) {
					parent.orInto(u0, followOnStop);
				}
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					if (rt.optimizedTailCall) {
						nullOrTail = true;
					}
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						parent.orInto(u0, firstOver[callee]);
						if (nullOver[callee]) {
							sp = pushAux(rt.followState, curStamp, sp);
						}
					}
				}
				else if (t instanceof PrecedencePredicateTransition) {
					if (minPrec < 0 || ((PrecedencePredicateTransition) t).precedence >= minPrec) {
						sp = pushAux(t.target, curStamp, sp);
					}
				}
				else if (t.isEpsilon()) {
					sp = pushAux(t.target, curStamp, sp);
				}
				else {
					parent.addTransitionTokens(t, u0, 0);
				}
			}
		}
		return nullOrTail;
	}

	/**
	 * Over-approximates lookahead tokens reachable behind predicates or
	 * predicate-bearing callees into {@code outBits}. When {@code minPrec >= 0},
	 * failing {@link PrecedencePredicateTransition}s ({@code precedence < minPrec})
	 * are treated as blocked alongside non-precedence predicates (Theorem 1B);
	 * when {@code minPrec < 0}, precedence predicates are traversed transparently
	 * and only custom semantic predicates are collected (Theorem 2A).
	 */
	private void collectBlockedOver(@NotNull ATNState start, int minPrec, int ruleIdx, long[] outBits) {
		int walkStamp = OpenTableBase.nextStamp(blockedWalkStamp, blockedWalked);
		blockedWalkStamp = walkStamp;
		collectBlockedOver(start, minPrec, ruleIdx, outBits, walkStamp);
	}

	private void collectBlockedOver(@NotNull ATNState start, int minPrec, int ruleIdx, long[] outBits, int walkStamp) {
		int sp = initAuxWalk(start);
		int curStamp = auxStamp;
		int blockedCount = 0;
		while (sp > 0) {
			ATNState s = states[auxStack[--sp]];
			if (s == null || s instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						if (reachesPred[callee]) {
							parent.orInto(outBits, firstOver[callee]);
							if (nullOver[callee]) {
								blockedCount = appendBlockedRoot(blockedCount, rt.followState);
							}
						}
						else if (nullOver[callee]) {
							sp = pushAux(rt.followState, curStamp, sp);
						}
					}
				}
				else if (t instanceof PrecedencePredicateTransition) {
					if (minPrec < 0 || ((PrecedencePredicateTransition) t).precedence >= minPrec) {
						sp = pushAux(t.target, curStamp, sp);
					}
					else {
						blockedCount = appendBlockedRoot(blockedCount, t.target);
					}
				}
				else if (t instanceof AbstractPredicateTransition) {
					blockedCount = appendBlockedRoot(blockedCount, t.target);
				}
				else if (t.isEpsilon()) {
					sp = pushAux(t.target, curStamp, sp);
				}
			}
		}
		for (int i = 0; i < blockedCount; i++) {
			int rootNum = blockedRoots[i];
			if (rootNum >= 0 && rootNum < states.length && blockedWalked[rootNum] != walkStamp) {
				blockedWalked[rootNum] = walkStamp;
				parent.walkFresh(states[rootNum], true, StaticLL1Analyzer.DEPTH_ZERO,
					firstOver, nullOver, followOver[ruleIdx], outBits, -1);
			}
		}
	}

	private int appendBlockedRoot(int blockedCount, @Nullable ATNState target) {
		if (target == null) {
			return blockedCount;
		}
		if (blockedCount == blockedRoots.length) {
			blockedRoots = Arrays.copyOf(blockedRoots, Math.max(8, blockedRoots.length << 1));
		}
		blockedRoots[blockedCount] = target.stateNumber;
		return blockedCount + 1;
	}

	private boolean reachesDepthZeroPrecedence(@NotNull ATNState start) {
		int sp = initAuxWalk(start);
		int curStamp = auxStamp;
		while (sp > 0) {
			ATNState s = states[auxStack[--sp]];
			if (s == null || s instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition t = s.transition(i);
				if (t instanceof PrecedencePredicateTransition) {
					return true;
				}
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules && nullOver[callee]) {
						sp = pushAux(rt.followState, curStamp, sp);
					}
				}
				else if (t.isEpsilon()) {
					sp = pushAux(t.target, curStamp, sp);
				}
			}
		}
		return false;
	}

	/**
	 * Returns {@code true} iff any depth-0 epsilon path from {@code start}
	 * (traversing through {@link PrecedencePredicateTransition}s and nullable
	 * callees) can cross an {@link ActionTransition}, which disables
	 * {@code collectPredicates} in ALL(*) for subsequent precedence predicates.
	 */
	private boolean hasActionOnEpsilonPath(@NotNull ATNState start) {
		int sp = initAuxWalk(start);
		int curStamp = auxStamp;
		while (sp > 0) {
			ATNState s = states[auxStack[--sp]];
			if (s == null || s instanceof RuleStopState) {
				continue;
			}
			for (int i = 0, nt = s.getNumberOfTransitions(); i < nt; i++) {
				Transition t = s.transition(i);
				if (t instanceof ActionTransition) {
					return true;
				}
				if (t instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) t;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules && nullOver[callee]) {
						if (reachesAction[callee]) {
							return true;
						}
						sp = pushAux(rt.followState, curStamp, sp);
					}
				}
				else if (t.isEpsilon()) {
					sp = pushAux(t.target, curStamp, sp);
				}
			}
		}
		return false;
	}

	private void collectRulePrecedenceInfo(int ruleCount,
										   int[] maxPrecByRule,
										   long[] precMaskByRule,
										   boolean[] highPrecByRule)
	{
		Arrays.fill(maxPrecByRule, -1);
		for (int i = 0, n = states.length; i < n; i++) {
			ATNState st = states[i];
			if (st == null) {
				continue;
			}
			int r = st.ruleIndex;
			if (r < 0 || r >= ruleCount) {
				continue;
			}
			int maxPrec = maxPrecByRule[r];
			long mask = precMaskByRule[r];
			for (int j = 0, nt = st.getNumberOfTransitions(); j < nt; j++) {
				Transition t = st.transition(j);
				if (t instanceof PrecedencePredicateTransition) {
					int prec = ((PrecedencePredicateTransition) t).precedence;
					if (prec > maxPrec) {
						maxPrec = prec;
					}
					if (prec >= 0 && prec < 64) {
						mask |= 1L << prec;
					}
					else if (prec >= 64) {
						highPrecByRule[r] = true;
					}
				}
			}
			maxPrecByRule[r] = maxPrec;
			precMaskByRule[r] = mask;
		}
	}

	private int initAuxWalk(@NotNull ATNState start) {
		int startNum = start.stateNumber;
		if (startNum < 0 || startNum >= states.length) {
			return 0;
		}
		int curStamp = OpenTableBase.nextStamp(auxStamp, auxVisited);
		auxStamp = curStamp;
		auxVisited[startNum] = curStamp;
		auxStack[0] = startNum;
		return 1;
	}

	private int pushAux(@Nullable ATNState target, int curStamp, int sp) {
		if (target != null) {
			int tn = target.stateNumber;
			if (tn >= 0 && tn < states.length && auxVisited[tn] != curStamp) {
				auxVisited[tn] = curStamp;
				auxStack[sp++] = tn;
			}
		}
		return sp;
	}
}
