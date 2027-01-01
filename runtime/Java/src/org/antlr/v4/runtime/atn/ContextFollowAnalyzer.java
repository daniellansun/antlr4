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
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Lazy per-decision runtime 1-hop caller-context {@code FOLLOW} specialization
 * analyzer ({@code F07-1Hop}) attached to {@link ATNStaticSummary}.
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
 * <p>{@link StaticLL1Analyzer} stamps candidate unresolved {@code FOLLOW(R)}
 * slots with {@link ATN#LL1_CHECK_CTX_FOLLOW} ({@code 0xFD}) at zero heap cost,
 * while {@link ContextFollowTable} and each per-decision {@link DecisionTable}
 * are built lazily on the first {@code PredictionMode.LL} full-context
 * {@code 0xFD} probe reaching that decision (strictly after SLL conflict when
 * {@code always_try_local_context} is {@code true}, or on direct full-context
 * entry when {@code force_global_context} / {@code !always_try_local_context},
 * so unambiguous SLL predictions are never preempted). Cold SLL builds and
 * unprobed decisions allocate {@code 0 B}; {@link ContextFollowTable} retains
 * zero cold-analysis scratch arrays; warm probes are strictly lock-free and
 * epoch-checked against {@link ATN#invalidateClosureTables()}.</p>
 */
final class ContextFollowAnalyzer {

	private ContextFollowAnalyzer() {
	}

	/**
	 * Lazily populated per-{@link ATNStaticSummary} 1-hop caller-context lookup
	 * container retaining strictly {@link #invokingReturnStates} and
	 * {@link #byDecision} (zero permanent cold-analysis scratch). Warm reads
	 * are lock-free; cold per-decision builds synchronize on this table and
	 * verify {@link ATNStaticSummary#structuralEpoch}.
	 */
	static final class ContextFollowTable {
		final int[] invokingReturnStates;
		final AtomicReferenceArray<DecisionTable> byDecision;

		ContextFollowTable(@NotNull int[] invokingReturnStates, int nDecs) {
			this.invokingReturnStates = invokingReturnStates;
			this.byDecision = new AtomicReferenceArray<DecisionTable>(Math.max(0, nDecs));
		}

		int lookup(@NotNull ParserATNSimulator sim,
				   @NotNull ATNStaticSummary summary,
				   int decision,
				   @NotNull ParserRuleContext outerContext,
				   int la)
		{
			if (decision < 0 || decision >= byDecision.length()) {
				return ATN.INVALID_ALT_NUMBER;
			}
			DecisionTable dt = byDecision.get(decision);
			if (dt == null) {
				dt = computeDecision(sim.atn, summary, decision);
			}
			if (dt == DecisionTable.EMPTY) {
				return ATN.INVALID_ALT_NUMBER;
			}
			ParserRuleContext rem = skipTailCallsSafe(invokingReturnStates, outerContext, sim.optimize_tail_calls);
			if (rem == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
			int invState = rem.isEmpty() ? -1 : rem.invokingState;
			int oneHop = dt.get(invState, la);
			if (oneHop != ATN.INVALID_ALT_NUMBER) {
				return oneHop;
			}
			MultiHopContextGuard guard = dt.getMultiHopGuard(la);
			return guard != null ? guard.eval(sim, invokingReturnStates, rem) : ATN.INVALID_ALT_NUMBER;
		}

		@Nullable
		private static ParserRuleContext skipTailCallsSafe(@NotNull int[] retTable,
														   @NotNull ParserRuleContext context,
														   boolean optimizeTailCalls)
		{
			final int len = retTable.length;
			ParserRuleContext rem = context;
			int skips = 0;
			while (rem != null && !rem.isEmpty()) {
				int inv = rem.invokingState;
				if (inv < 0 || inv >= len) {
					return null;
				}
				int entry = retTable[inv];
				if (entry == Integer.MIN_VALUE) {
					return null;
				}
				if (!optimizeTailCalls || entry >= 0) {
					return rem;
				}
				if (++skips > MultiHopContextGuard.MAX_TAIL_SKIPS) {
					return null;
				}
				rem = rem.getParent();
			}
			return rem != null ? rem : ParserRuleContext.EMPTY;
		}

		@NotNull
		synchronized DecisionTable computeDecision(@NotNull ATN atn,
												   @NotNull ATNStaticSummary summary,
												   int decision)
		{
			DecisionTable existing = byDecision.get(decision);
			if (existing != null) {
				return existing;
			}
			if (summary.structuralEpoch != atn.structuralEpoch() || summary.ll1SeedTemplate == null) {
				return DecisionTable.EMPTY;
			}
			DecisionTable built = analyzeDecision(atn, summary, decision);
			if (summary.structuralEpoch != atn.structuralEpoch()) {
				return DecisionTable.EMPTY;
			}
			byDecision.set(decision, built);
			return built;
		}

		@NotNull
		private static DecisionTable analyzeDecision(@NotNull ATN atn, @NotNull ATNStaticSummary summary, int d) {
			final int nRules = summary.ruleCount;
			final byte[] ll1Template = summary.ll1SeedTemplate;
			if (ll1Template == null || d < 0 || d >= atn.decisionToState.size() || nRules <= 0
				|| summary.maxTokenType < Token.MIN_USER_TOKEN_TYPE) {
				return DecisionTable.EMPTY;
			}
			DecisionState ds = atn.decisionToState.get(d);
			if (ds == null || ds.nonGreedy || ds.sll) {
				return DecisionTable.EMPTY;
			}
			boolean isPrecDfa = (ds instanceof StarLoopEntryState && ((StarLoopEntryState) ds).precedenceRuleDecision)
				|| (atn.decisionToDFA != null && d < atn.decisionToDFA.length
					&& atn.decisionToDFA[d] != null && atn.decisionToDFA[d].isPrecedenceDfa());
			int nAlts = ds.getNumberOfTransitions();
			int ruleIdx = ds.ruleIndex;
			if (isPrecDfa || nAlts <= 1 || nAlts > ATN.MAX_LL1_DENSE_ALT || ruleIdx < 0 || ruleIdx >= nRules) {
				return DecisionTable.EMPTY;
			}

			final ATNState[] states = summary.statesSnapshot;
			final int nStates = states.length;
			final int words = summary.wordStride;
			final int maxTok = summary.maxTokenType;
			final int stride = summary.ll1Stride;
			final long[][] firstOver = summary.ruleFirstOver;
			final boolean[] nullOver = summary.nullableRules;
			final long[][] followOver = summary.ruleFollowOver;

			// Transient caller index & predicate check (all GC-reclaimed on return; 0 B retained).
			MultiHopContextGuard.CallerIndex callers = new MultiHopContextGuard.CallerIndex(states, nRules);
			boolean hasPred = false;
			for (int sn = 0; sn < nStates; sn++) {
				ATNState s = states[sn];
				if (s == null || s.stateNumber != sn) {
					continue;
				}
				int nt = s.getNumberOfTransitions();
				if (!(nt == 1 && s.transition(0) instanceof RuleTransition)) {
					for (int i = 0; i < nt; i++) {
						if (s.transition(i) instanceof AbstractPredicateTransition) {
							hasPred = true;
							break;
						}
					}
					if (hasPred) {
						break;
					}
				}
			}

			final StaticLL1Analyzer analyzer = StaticLL1Analyzer.createForSummary(summary);
			final long[][] firstUnder;
			final boolean[] nullUnder;
			if (!hasPred) {
				firstUnder = firstOver;
				nullUnder = nullOver;
			}
			else {
				firstUnder = new long[nRules][words];
				nullUnder = new boolean[nRules];
				analyzer.computeFirstUnderAll(atn.ruleToStartState, firstUnder, nullUnder);
			}

			long[][] localOver = new long[nAlts][words];
			long[][] localUnder = new long[nAlts][words];
			boolean[] stopOver = new boolean[nAlts];
			boolean[] stopUnder = new boolean[nAlts];
			if (!computeLocalAltSets(analyzer, ds, nAlts, nRules, firstOver, nullOver,
				firstUnder, nullUnder, localOver, localUnder, stopOver, stopUnder)) {
				return DecisionTable.EMPTY;
			}

			// Collect candidate tokens (0xFD or unresolved 0) that do NOT already collide locally.
			int base = d * stride;
			int[] candToks = new int[Math.min(maxTok + 1, 32)];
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
					if (tok >= Token.MIN_USER_TOKEN_TYPE && tok <= maxTok) {
						int cell = ll1Template[base + tok] & 0xFF;
						if (cell == 0 || cell == ATN.LL1_CHECK_CTX_FOLLOW) {
							if (candCount == candToks.length) candToks = Arrays.copyOf(candToks, candCount << 1);
							candToks[candCount++] = tok;
						}
					}
				}
			}
			if (candCount == 0) {
				return DecisionTable.EMPTY;
			}

			// Collect root (-1) plus all unique 1-hop callers (including non-elidable callers of tail-call ancestors).
			int[] invList = new int[16];
			int invCount = 0;
			invList[invCount++] = -1;
			boolean[] invSeen = new boolean[nStates];
			boolean[] ruleSeen = new boolean[nRules];
			int[] ruleQueue = new int[Math.min(nRules, 16)];
			int rqHead = 0, rqTail = 0;
			ruleSeen[ruleIdx] = true;
			ruleQueue[rqTail++] = ruleIdx;
			while (rqHead < rqTail) {
				int r = ruleQueue[rqHead++];
				for (int e = callers.head[r]; e != -1; e = callers.next[e]) {
					int invSn = callers.inv[e];
					if (invSeen[invSn]) continue;
					invSeen[invSn] = true;
					if (invCount == invList.length) invList = Arrays.copyOf(invList, invCount << 1);
					invList[invCount++] = invSn;
					RuleTransition rt = (RuleTransition) states[invSn].transition(0);
					int callerRule = states[invSn].ruleIndex;
					if (rt.tailCall && rt.optimizedTailCall
						&& callerRule >= 0 && callerRule < nRules && !ruleSeen[callerRule]) {
						ruleSeen[callerRule] = true;
						if (rqTail == ruleQueue.length) ruleQueue = Arrays.copyOf(ruleQueue, rqTail << 1);
						ruleQueue[rqTail++] = callerRule;
					}
				}
			}

			// Single reusable cfOver/cfUnder scratch row (each unique caller invSn is visited exactly once).
			long[] cfOverBuf = new long[words];
			long[] cfUnderBuf = new long[words];
			long[] rawKeys = new long[16];
			byte[] rawAlts = new byte[16];
			int entryCount = 0;
			boolean[] unresolvedForSomePassCaller = new boolean[candCount];
			for (int ci = 0; ci < invCount; ci++) {
				int invSn = invList[ci];
				long[] cfOver = null;
				long[] cfUnder = null;
				boolean invPassesToOuter = false;
				if (invSn >= 0) {
					Arrays.fill(cfOverBuf, 0L);
					Arrays.fill(cfUnderBuf, 0L);
					RuleTransition rt = (RuleTransition) states[invSn].transition(0);
					int callerRule = states[invSn].ruleIndex;
					long[] callerFollowOver = (callerRule >= 0 && callerRule < nRules) ? followOver[callerRule] : null;
					invPassesToOuter = analyzer.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_CALLER,
						firstOver, nullOver, callerFollowOver, cfOverBuf, -1);
					analyzer.walkFresh(rt.followState, false, StaticLL1Analyzer.DEPTH_CALLER,
						firstUnder, nullUnder, null, cfUnderBuf, -1);
					cfOver = cfOverBuf;
					cfUnder = cfUnderBuf;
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
					if (winAlt <= 0) {
						if (invPassesToOuter) {
							unresolvedForSomePassCaller[ti] = true;
						}
						continue;
					}
					int aIdx = winAlt - 1;
					boolean inCfUnder = cfUnder != null && (cfUnder[w] & mask) != 0L;
					if (((localUnder[aIdx][w] & mask) == 0L) && !(stopUnder[aIdx] && inCfUnder)) {
						if (invPassesToOuter) {
							unresolvedForSomePassCaller[ti] = true;
						}
						continue;
					}
					if (entryCount == rawKeys.length) {
						int nextCap = entryCount << 1;
						rawKeys = Arrays.copyOf(rawKeys, nextCap);
						rawAlts = Arrays.copyOf(rawAlts, nextCap);
					}
					rawKeys[entryCount] = DecisionTable.packKey(invSn, tok);
					rawAlts[entryCount] = (byte) winAlt;
					entryCount++;
				}
			}

			// EF7: Build multi-hop stack guards for candidate tokens unresolved at 1-hop because a pass caller
			// inherited global followOver[callerRule], where a unique local alternative satisfies dual Over/Under.
			int[] guardToks = null;
			MultiHopContextGuard[] guards = null;
			int guardCount = 0;
			for (int ti = 0; ti < candCount; ti++) {
				if (!unresolvedForSomePassCaller[ti]) {
					continue;
				}
				int tok = candToks[ti];
				int w = tok >>> 6;
				long mask = 1L << tok;
				int localWin = 0;
				boolean competingExits = false;
				for (int a = 0; a < nAlts; a++) {
					if ((localOver[a][w] & mask) != 0L) {
						if (localWin == 0) {
							localWin = a + 1;
						}
						else {
							localWin = -1;
							break;
						}
					}
					else if (stopOver[a]) {
						competingExits = true;
					}
				}
				if (localWin <= 0 || !competingExits || (localUnder[localWin - 1][w] & mask) == 0L) {
					continue;
				}
				MultiHopContextGuard g = MultiHopContextGuard.buildForToken(
					summary, analyzer, callers, ruleIdx, localWin, tok);
				if (g != null) {
					if (guardToks == null) {
						guardToks = new int[4];
						guards = new MultiHopContextGuard[4];
					}
					else if (guardCount == guardToks.length) {
						int nextCap = guardCount << 1;
						guardToks = Arrays.copyOf(guardToks, nextCap);
						guards = Arrays.copyOf(guards, nextCap);
					}
					guardToks[guardCount] = tok;
					guards[guardCount] = g;
					guardCount++;
				}
			}

			if (entryCount == 0 && guardCount == 0) {
				return DecisionTable.EMPTY;
			}
			return new DecisionTable(rawKeys, rawAlts, entryCount, guardToks, guards, guardCount);
		}
	}

	/**
	 * Compact power-of-2 open-addressed primitive hash table mapping
	 * {@code (invokingState, token)} to a unique alternative ({@code 1..252}),
	 * with optional {@code EF7} multi-hop stack guards for tokens unresolved at 1-hop.
	 */
	static final class DecisionTable {
		private static final long EMPTY_KEY = Long.MIN_VALUE;
		private static final int EMPTY_GUARD_TOK = Integer.MIN_VALUE;

		/** Shared zero-footprint sentinel for probed decisions with no qualifying entries. */
		static final DecisionTable EMPTY = new DecisionTable();

		final long[] keys;
		final byte[] alts;
		final int mask;
		@Nullable final int[] guardToks;
		@Nullable final MultiHopContextGuard[] guards;
		final int guardMask;

		private DecisionTable() {
			this.keys = new long[0];
			this.alts = new byte[0];
			this.mask = 0;
			this.guardToks = null;
			this.guards = null;
			this.guardMask = 0;
		}

		DecisionTable(@NotNull long[] rawKeys, @NotNull byte[] rawAlts, int count,
					  @Nullable int[] rawGuardToks, @Nullable MultiHopContextGuard[] rawGuards, int guardCount)
		{
			if (count == 0) {
				this.keys = new long[0];
				this.alts = new byte[0];
				this.mask = 0;
			}
			else {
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
			if (guardCount == 0 || rawGuardToks == null || rawGuards == null) {
				this.guardToks = null;
				this.guards = null;
				this.guardMask = 0;
			}
			else {
				int gCap = 4;
				while (gCap < guardCount * 2) {
					gCap <<= 1;
				}
				int[] gt = new int[gCap];
				MultiHopContextGuard[] gs = new MultiHopContextGuard[gCap];
				Arrays.fill(gt, EMPTY_GUARD_TOK);
				int gm = gCap - 1;
				for (int i = 0; i < guardCount; i++) {
					int tok = rawGuardToks[i];
					int idx = (tok * 0x9E3779B9) & gm;
					while (gt[idx] != EMPTY_GUARD_TOK) {
						idx = (idx + 1) & gm;
					}
					gt[idx] = tok;
					gs[idx] = rawGuards[i];
				}
				this.guardToks = gt;
				this.guards = gs;
				this.guardMask = gm;
			}
		}

		int get(int invState, int token) {
			if (keys.length == 0) {
				return ATN.INVALID_ALT_NUMBER;
			}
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

		@Nullable
		MultiHopContextGuard getMultiHopGuard(int token) {
			int[] gt = this.guardToks;
			if (gt == null) {
				return null;
			}
			int gm = this.guardMask;
			int idx = (token * 0x9E3779B9) & gm;
			while (true) {
				int cur = gt[idx];
				if (cur == token) {
					return this.guards[idx];
				}
				if (cur == EMPTY_GUARD_TOK) {
					return null;
				}
				idx = (idx + 1) & gm;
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
	 * Creates the empty lazy {@link ContextFollowTable} shell on the first
	 * {@code PredictionMode.LL} {@code 0xFD} probe against {@code summary}.
	 */
	@NotNull
	static ContextFollowTable createLazyTable(@NotNull ATN atn, @NotNull ATNStaticSummary summary) {
		return new ContextFollowTable(InvokingReturnStateSupport.buildInvokingReturnStates(atn), summary.ll1NumDecisions);
	}

	/**
	 * Post-SLL-conflict / full-context LL entry point for {@code F07-1Hop}
	 * caller-context {@code FOLLOW} specialization. Returns a positive
	 * alternative strictly when the simulator permits static LL(1)
	 * specialization, {@link ATNStaticSummary#ll1SeedTemplate} marks
	 * {@code (decision, la)} as {@link ATN#LL1_CHECK_CTX_FOLLOW} ({@code 0xFD}),
	 * and {@link #probe} proves a unique caller-context alternative at
	 * {@code k = 1}. Invoked strictly upon full-context LL escalation (never
	 * before SLL when {@code always_try_local_context} is {@code true}), so
	 * unambiguous SLL predictions and syntax-error localization remain exact.
	 *
	 * @param sim active parser simulator
	 * @param decision parser decision index
	 * @param outerContext caller rule context, or {@code null}
	 * @param la lookahead token type at the decision start index
	 * @return predicted alternative ({@code > 0}), or {@link ATN#INVALID_ALT_NUMBER}
	 */
	static int probeOnFullContext(@NotNull ParserATNSimulator sim,
								  int decision,
								  @Nullable ParserRuleContext outerContext,
								  int la)
	{
		if (!sim.isBaseSimulator || !sim.optimize_ll1 || sim.enable_global_context_dfa
			|| ParserATNSimulator.debug || ParserATNSimulator.dfa_debug) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ATNStaticSummary summary = sim.atn.staticSummary;
		if (summary == null || summary.ll1SeedTemplate == null
			|| decision < 0 || decision >= summary.ll1NumDecisions
			|| la <= 0 || la >= summary.ll1Stride
			|| summary.ll1SeedTemplate[decision * summary.ll1Stride + la] != (byte) ATN.LL1_CHECK_CTX_FOLLOW) {
			return ATN.INVALID_ALT_NUMBER;
		}
		int alt = probe(sim, decision, outerContext, la);
		if (alt > 0) {
			sim.publishStaticLl1Seeds();
		}
		return alt;
	}

	/**
	 * Runtime entry point called on {@link ATN#LL1_CHECK_CTX_FOLLOW}
	 * ({@code 0xFD}) full-context probes. Enforces all mandatory
	 * {@code LL}-only / non-reporting guards before consulting (and lazily
	 * populating) {@link ATNStaticSummary#contextFollowTable}.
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
		if (summary == null || summary.structuralEpoch != sim.atn.structuralEpoch()) {
			return ATN.INVALID_ALT_NUMBER;
		}
		ContextFollowTable table = summary.contextFollowTable;
		if (table == null) {
			table = summary.getOrCreateContextFollowTable(sim.atn);
			if (table == null) {
				return ATN.INVALID_ALT_NUMBER;
			}
		}
		return table.lookup(sim, summary, decision, outerContext, la);
	}

	static boolean computeLocalAltSets(@NotNull StaticLL1Analyzer analyzer, @NotNull DecisionState ds,
									   int nAlts, int nRules, long[][] firstOver, boolean[] nullOver,
									   long[][] firstUnder, boolean[] nullUnder, long[][] localOver,
									   long[][] localUnder, boolean[] stopOver, boolean[] stopUnder)
	{
		boolean anyStopOver = false;
		for (int a = 0; a < nAlts; a++) {
			Transition tr = ds.transition(a);
			long[] lo = localOver[a];
			long[] lu = localUnder[a];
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
