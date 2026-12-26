/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Runtime 1-hop caller-context {@code FOLLOW} specialization analyzer
 * ({@code F07-1Hop}) attached to {@link ATNStaticSummary}.
 *
 * <p>Identifies non-precedence, greedy, non-SLL-only decisions in rule
 * {@code R} whose static LL(1) entry is unresolved because at least one
 * alternative reaches {@link RuleStopState}({@code R}) and collides with
 * global {@code FOLLOW(R)}, yet specific 1-hop caller invoking states (and
 * root {@code invokingState == -1}, where {@code FOLLOW == {EOF}}) uniquely
 * disambiguate the lookahead token under dual Over ({@code U}) / predicate-free
 * Under ({@code S}) analysis:</p>
 *
 * <blockquote>{@code tok in S(a)} and {@code tok not in U(b)} for all
 * {@code b != a}.</blockquote>
 *
 * <p>Marks qualifying unresolved slots in {@code ll1SeedTemplate} with
 * {@link ATN#LL1_CHECK_CTX_FOLLOW} ({@code 0xFD}) and serves lock-free O(1)
 * probes strictly under {@code predictionMode == PredictionMode.LL &&
 * !reportAmbiguities && !ReachComputation.needsContextSensitivityReport(sim) &&
 * outerContext != null}, unwrapping optimized tail calls via
 * {@link ATNCacheSupport#skipOptimizedTailCallsFast}.</p>
 */
final class ContextFollowAnalyzer {

	private ContextFollowAnalyzer() {
	}

	/**
	 * Immutable per-{@link ATNStaticSummary} 1-hop caller-context lookup table.
	 */
	static final class ContextFollowTable {
		final int[] invokingReturnStates;
		final DecisionTable[] byDecision;

		ContextFollowTable(@NotNull int[] invokingReturnStates, @NotNull DecisionTable[] byDecision) {
			this.invokingReturnStates = invokingReturnStates;
			this.byDecision = byDecision;
		}

		int lookup(@NotNull ParserATNSimulator sim,
				   int decision,
				   @NotNull ParserRuleContext outerContext,
				   int la)
		{
			if (decision < 0 || decision >= byDecision.length) {
				return ATN.INVALID_ALT_NUMBER;
			}
			DecisionTable dt = byDecision[decision];
			if (dt == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
			ParserRuleContext rem = ATNCacheSupport.skipOptimizedTailCallsFast(sim, invokingReturnStates, outerContext);
			int invState = rem.isEmpty() ? -1 : rem.invokingState;
			return dt.get(invState, la);
		}
	}

	/**
	 * Compact power-of-2 open-addressed primitive hash table mapping
	 * {@code (invokingState, token)} to a unique alternative ({@code 1..252}).
	 */
	static final class DecisionTable {
		private static final long EMPTY_KEY = Long.MIN_VALUE;

		final long[] keys;
		final byte[] alts;
		final int mask;

		DecisionTable(@NotNull long[] rawKeys, @NotNull byte[] rawAlts, int count) {
			int cap = 4;
			while (cap < count * 2) {
				cap <<= 1;
			}
			long[] k = new long[cap];
			byte[] a = new byte[cap];
			Arrays.fill(k, EMPTY_KEY);
			int m = cap - 1;
			for (int i = 0; i < count; i++) {
				long key = rawKeys[i];
				int idx = mixHash(key) & m;
				while (k[idx] != EMPTY_KEY) {
					idx = (idx + 1) & m;
				}
				k[idx] = key;
				a[idx] = rawAlts[i];
			}
			this.keys = k;
			this.alts = a;
			this.mask = m;
		}

		int get(int invState, int token) {
			long key = packKey(invState, token);
			int idx = mixHash(key) & mask;
			while (true) {
				long cur = keys[idx];
				if (cur == key) {
					return alts[idx] & 0xFF;
				}
				if (cur == EMPTY_KEY) {
					return ATN.INVALID_ALT_NUMBER;
				}
				idx = (idx + 1) & mask;
			}
		}

		static long packKey(int invState, int token) {
			return (((long) invState) << 32) | (token & 0xFFFFFFFFL);
		}

		private static int mixHash(long key) {
			int h = (int) (key ^ (key >>> 32));
			h ^= (h >>> 16);
			return h;
		}
	}

	/**
	 * Runtime entry point called strictly when {@code ll1Table} yields
	 * {@link ATN#LL1_CHECK_CTX_FOLLOW} ({@code 0xFD}). Enforces all mandatory
	 * {@code LL}-only / non-reporting guards before consulting
	 * {@link ATNStaticSummary#contextFollowTable}.
	 */
	static int probe(@NotNull ParserATNSimulator sim,
					 int decision,
					 @Nullable ParserRuleContext outerContext,
					 int la)
	{
		if (outerContext == null
			|| sim.predictionMode != PredictionMode.LL
			|| sim.reportAmbiguities
			|| ReachComputation.needsContextSensitivityReport(sim)) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ATNStaticSummary summary = sim.atn.staticSummary;
		ContextFollowTable table = (summary != null && summary.structuralEpoch == sim.atn.structuralEpoch())
			? summary.contextFollowTable
			: null;
		return table != null ? table.lookup(sim, decision, outerContext, la) : ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Analyzes all eligible parser decisions and stamps
	 * {@link ATN#LL1_CHECK_CTX_FOLLOW} into empty ({@code 0}) slots of
	 * {@code ll1Template} whenever at least one 1-hop caller uniquely resolves
	 * the token under dual Over/Under analysis. Returns {@code null} when zero
	 * decisions qualify (zero runtime footprint on unaffected grammars).
	 */
	@Nullable
	static ContextFollowTable analyze(@NotNull StaticLL1Analyzer analyzer, @NotNull ATN atn, int nRules, int nDecs,
									  long[][] firstOver, boolean[] nullOver, long[][] firstUnder,
									  boolean[] nullUnder, long[][] followOver, @Nullable byte[] ll1Template, int stride)
	{
		if (ll1Template == null || nDecs <= 0 || nRules <= 0 || analyzer.maxTok < Token.MIN_USER_TOKEN_TYPE) {
			return null;
		}
		final ATNState[] states = analyzer.states;
		final int nStates = states.length;
		final int words = analyzer.words;
		final int maxTok = analyzer.maxTok;

		// Build caller invoking-state index per target rule in one linear scan.
		int[] callerHead = new int[nRules];
		Arrays.fill(callerHead, -1);
		int[] callerInv = new int[Math.max(16, nRules * 2)];
		int[] callerNext = new int[callerInv.length];
		int callerCount = 0;
		for (int sn = 0; sn < nStates; sn++) {
			ATNState s = states[sn];
			if (s != null && s.stateNumber == sn && s.getNumberOfTransitions() == 1
				&& s.transition(0) instanceof RuleTransition) {
				RuleTransition rt = (RuleTransition) s.transition(0);
				int callee = rt.ruleIndex;
				if (callee >= 0 && callee < nRules && rt.followState != null) {
					if (callerCount == callerInv.length) {
						int nextCap = callerCount << 1;
						callerInv = Arrays.copyOf(callerInv, nextCap);
						callerNext = Arrays.copyOf(callerNext, nextCap);
					}
					callerInv[callerCount] = sn;
					callerNext[callerCount] = callerHead[callee];
					callerHead[callee] = callerCount++;
				}
			}
		}

		// Lazily cached per-invoking-state Over/Under caller FOLLOW bitsets.
		long[][] cachedCfOver = null;
		long[][] cachedCfUnder = null;
		DecisionTable[] byDecision = null;
		long[][] localOver = new long[0][];
		long[][] localUnder = new long[0][];
		boolean[] stopOver = new boolean[0];
		boolean[] stopUnder = new boolean[0];
		int[] candToks = new int[Math.min(maxTok + 1, 64)];
		int[] invList = new int[16];
		int[] invStamp = new int[nStates];
		int[] ruleQueue = new int[nRules];
		int[] ruleStamp = new int[nRules];
		int curInvStamp = 0;
		long[] rawKeys = new long[32];
		byte[] rawAlts = new byte[32];

		for (int d = 0; d < nDecs; d++) {
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy || ds.sll) continue;
			boolean isPrecDfa = (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision)
				|| (atn.decisionToDFA != null && d < atn.decisionToDFA.length
					&& atn.decisionToDFA[d] != null && atn.decisionToDFA[d].isPrecedenceDfa());
			int nAlts = ds.getNumberOfTransitions();
			int ruleIdx = ds.ruleIndex;
			if (isPrecDfa || nAlts <= 1 || nAlts > ATN.MAX_LL1_DENSE_ALT || ruleIdx < 0 || ruleIdx >= nRules) continue;
			if (localOver.length < nAlts) {
				localOver = new long[nAlts][words];
				localUnder = new long[nAlts][words];
				stopOver = new boolean[nAlts];
				stopUnder = new boolean[nAlts];
			}

			if (!computeLocalAltSets(analyzer, ds, nAlts, nRules, firstOver, nullOver,
				firstUnder, nullUnder, localOver, localUnder, stopOver, stopUnder)) {
				continue;
			}

			// Collect unresolved tokens (ll1Template == 0) that do NOT already collide locally.
			int base = d * stride;
			int candCount = 0;
			for (int w = 0; w < words; w++) {
				long once = 0L;
				long multi = 0L;
				for (int a = 0; a < nAlts; a++) {
					long u = localOver[a][w];
					multi |= (once & u);
					once |= u;
				}
				long relevant = (once | followOver[ruleIdx][w]) & ~multi;
				if (w == 0) relevant &= ~1L;
				while (relevant != 0L) {
					int bit = Long.numberOfTrailingZeros(relevant);
					relevant &= relevant - 1L;
					int tok = (w << 6) + bit;
					if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok && ll1Template[base + tok] == 0) {
						if (candCount == candToks.length) candToks = Arrays.copyOf(candToks, candCount << 1);
						candToks[candCount++] = tok;
					}
				}
			}
			if (candCount == 0) continue;

			// Collect root (-1) plus all 1-hop callers (including non-elidable callers of tail-call ancestors).
			curInvStamp++;
			int invCount = 0;
			invList[invCount++] = -1;
			int rqHead = 0, rqTail = 0;
			ruleStamp[ruleIdx] = curInvStamp;
			ruleQueue[rqTail++] = ruleIdx;
			while (rqHead < rqTail) {
				int r = ruleQueue[rqHead++];
				for (int e = callerHead[r]; e != -1; e = callerNext[e]) {
					int invSn = callerInv[e];
					if (invStamp[invSn] == curInvStamp) continue;
					invStamp[invSn] = curInvStamp;
					if (invCount == invList.length) invList = Arrays.copyOf(invList, invCount << 1);
					invList[invCount++] = invSn;
					RuleTransition rt = (RuleTransition) states[invSn].transition(0);
					int callerRule = states[invSn].ruleIndex;
					if (rt.tailCall && rt.optimizedTailCall
						&& callerRule >= 0 && callerRule < nRules && ruleStamp[callerRule] != curInvStamp) {
						ruleStamp[callerRule] = curInvStamp;
						ruleQueue[rqTail++] = callerRule;
					}
				}
			}

			int entryCount = 0;
			for (int ci = 0; ci < invCount; ci++) {
				int invSn = invList[ci];
				long[] cfOver = null;
				long[] cfUnder = null;
				if (invSn >= 0) {
					if (cachedCfOver == null) {
						cachedCfOver = new long[nStates][];
						cachedCfUnder = new long[nStates][];
					}
					cfOver = cachedCfOver[invSn];
					cfUnder = cachedCfUnder[invSn];
					if (cfOver == null) {
						cfOver = new long[words];
						cfUnder = new long[words];
						RuleTransition rt = (RuleTransition) states[invSn].transition(0);
						int callerRule = states[invSn].ruleIndex;
						long[] callerFollowOver = (callerRule >= 0 && callerRule < nRules) ? followOver[callerRule] : null;
						analyzer.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_CALLER,
							firstOver, nullOver, callerFollowOver, cfOver, -1);
						analyzer.walkFresh(rt.followState, false, StaticLL1Analyzer.DEPTH_CALLER,
							firstUnder, nullUnder, null, cfUnder, -1);
						cachedCfOver[invSn] = cfOver;
						cachedCfUnder[invSn] = cfUnder;
					}
				}

				for (int ti = 0; ti < candCount; ti++) {
					int tok = candToks[ti];
					int w = tok >>> 6;
					long mask = 1L << tok;
					boolean inCfOver = cfOver != null && (cfOver[w] & mask) != 0L;
					int winAlt = 0;
					for (int a = 0; a < nAlts; a++) {
						if (((localOver[a][w] & mask) != 0L) || (stopOver[a] && inCfOver)) {
							if (winAlt == 0) winAlt = a + 1;
							else { winAlt = -1; break; }
						}
					}
					if (winAlt <= 0) continue;
					int aIdx = winAlt - 1;
					boolean inCfUnder = cfUnder != null && (cfUnder[w] & mask) != 0L;
					if (((localUnder[aIdx][w] & mask) == 0L) && !(stopUnder[aIdx] && inCfUnder)) continue;
					if (entryCount == rawKeys.length) {
						int nextCap = entryCount << 1;
						rawKeys = Arrays.copyOf(rawKeys, nextCap);
						rawAlts = Arrays.copyOf(rawAlts, nextCap);
					}
					rawKeys[entryCount] = DecisionTable.packKey(invSn, tok);
					rawAlts[entryCount] = (byte) winAlt;
					entryCount++;
					ll1Template[base + tok] = (byte) ATN.LL1_CHECK_CTX_FOLLOW;
				}
			}

			if (entryCount > 0) {
				if (byDecision == null) byDecision = new DecisionTable[nDecs];
				byDecision[d] = new DecisionTable(rawKeys, rawAlts, entryCount);
			}
		}

		return byDecision == null ? null : new ContextFollowTable(ATNCacheSupport.buildInvokingReturnStates(atn), byDecision);
	}

	private static boolean computeLocalAltSets(@NotNull StaticLL1Analyzer analyzer, @NotNull DecisionState ds,
											   int nAlts, int nRules, long[][] firstOver, boolean[] nullOver,
											   long[][] firstUnder, boolean[] nullUnder, long[][] localOver,
											   long[][] localUnder, boolean[] stopOver, boolean[] stopUnder)
	{
		boolean anyStopOver = false;
		for (int a = 0; a < nAlts; a++) {
			Transition tr = ds.transition(a);
			long[] lo = localOver[a];
			long[] lu = localUnder[a];
			Arrays.fill(lo, 0L);
			Arrays.fill(lu, 0L);
			boolean so = false;
			boolean su = false;
			if (tr.isEpsilon()) {
				if (tr instanceof AbstractPredicateTransition) {
					so = analyzer.walkFresh(tr.target, true, StaticLL1Analyzer.DEPTH_ZERO,
						firstOver, nullOver, null, lo, -1);
				}
				else if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules) {
						analyzer.orInto(lo, firstOver[callee]);
						if (nullOver[callee] && rt.followState != null) {
							so = analyzer.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_ZERO,
								firstOver, nullOver, null, lo, -1);
						}
						analyzer.orInto(lu, firstUnder[callee]);
						if (nullUnder[callee] && rt.followState != null) {
							su = analyzer.walkFresh(rt.followState, false, StaticLL1Analyzer.DEPTH_ZERO,
								firstUnder, nullUnder, null, lu, -1);
						}
					}
				}
				else if (tr.target != null) {
					so = analyzer.walkFresh(tr.target, true, StaticLL1Analyzer.DEPTH_ZERO,
						firstOver, nullOver, null, lo, -1);
					su = analyzer.walkFresh(tr.target, false, StaticLL1Analyzer.DEPTH_ZERO,
						firstUnder, nullUnder, null, lu, -1);
				}
			}
			else {
				analyzer.addTransitionTokens(tr, lo, 0);
				analyzer.orInto(lu, lo);
			}
			stopOver[a] = so;
			stopUnder[a] = su;
			anyStopOver |= so;
		}
		return anyStopOver;
	}
}
