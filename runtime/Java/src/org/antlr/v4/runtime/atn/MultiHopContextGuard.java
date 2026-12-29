/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Lazy, formally sound multi-hop caller-context runtime stack guard ({@code EF7})
 * generalizing {@link ContextFollowAnalyzer} ({@code F07-1Hop}) to arbitrary
 * bounded caller depth ({@value #MAX_GUARD_HOPS} hops) for both LL(1)
 * ({@code 0xFD}) and {@code k >= 2} {@link FlatParserDfaTable} SLL conflicts.
 *
 * <p>For a target rule {@code R}, unique proven local alternative
 * {@code localAlt}, and over-approximate competing exit token set
 * {@code T_exit}, a transitive backward {@code pass}-closure over all callers
 * classifies every reachable invoking state {@code inv} using
 * {@link StaticLL1Analyzer#walkFresh} with {@code seeAll == true}:</p>
 * <ul>
 *   <li>{@link #FLAG_DANGER}: {@code localFollowOver(inv.followState)} intersects
 *       {@code T_exit} (always checked before {@code pass}, neutralizing
 *       {@code danger ∩ pass} stack-hijack callers);</li>
 *   <li>{@link #FLAG_PASS}: not in {@code danger}, and {@code inv.followState}
 *       can reach its enclosing {@link RuleStopState} (climb to parent frame);</li>
 *   <li>{@link #FLAG_SAFE}: in the backward closure and in neither {@code danger}
 *       nor {@code pass} (immediately accept {@code localAlt}).</li>
 * </ul>
 *
 * <p>Any unmapped, synthetic, or out-of-closure frame yields flag {@code 0} and
 * conservatively defers to full-context prediction without throwing.</p>
 */
final class MultiHopContextGuard {

	/** Maximum non-tail-call caller frames climbed before conservative deferral. */
	static final int MAX_GUARD_HOPS = 16;

	/** Maximum consecutive optimized tail-call skips guarding against cyclic manual contexts. */
	static final int MAX_TAIL_SKIPS = 256;

	private static final byte FLAG_DANGER = 1;
	private static final byte FLAG_PASS = 2;
	private static final byte FLAG_SAFE = 4;

	private static final int EMPTY_KEY = -1;
	private static final int[] EMPTY_KEYS = new int[0];
	private static final byte[] EMPTY_FLAGS = new byte[0];

	/**
	 * Immutable per-decision sidecar holding {@code k >= 2} multi-hop guards
	 * bound by identity to a specific {@link FlatParserDfaTable} instance.
	 * Stored on {@link AtnOptRegistry#flatParserGuards} ({@code +0 B} JOL on
	 * {@link FlatParserDfaTable}).
	 */
	static final class FlatGuardSet {
		@NotNull final FlatParserDfaTable ownerToken;
		@NotNull final MultiHopContextGuard[] guards;
		@NotNull final int[] invokingReturnStates;

		FlatGuardSet(@NotNull FlatParserDfaTable ownerToken,
					 @NotNull MultiHopContextGuard[] guards,
					 @NotNull int[] invokingReturnStates)
		{
			this.ownerToken = ownerToken;
			this.guards = guards;
			this.invokingReturnStates = invokingReturnStates;
		}
	}

	/** Transient caller adjacency index reused across all guards built for one decision. */
	static final class CallerIndex {
		final int[] head;
		final int[] inv;
		final int[] next;

		CallerIndex(@NotNull ATNState[] states, int nRules) {
			int[] h = new int[nRules];
			Arrays.fill(h, -1);
			int[] iv = new int[Math.max(16, nRules * 2)];
			int[] nx = new int[iv.length];
			int cnt = 0;
			for (int sn = 0, nStates = states.length; sn < nStates; sn++) {
				ATNState s = states[sn];
				if (s == null || s.stateNumber != sn || s.getNumberOfTransitions() != 1) {
					continue;
				}
				Transition tr = s.transition(0);
				if (tr instanceof RuleTransition) {
					RuleTransition rt = (RuleTransition) tr;
					int callee = rt.ruleIndex;
					if (callee >= 0 && callee < nRules && rt.followState != null) {
						if (cnt == iv.length) {
							int cap = cnt << 1;
							iv = Arrays.copyOf(iv, cap);
							nx = Arrays.copyOf(nx, cap);
						}
						iv[cnt] = sn;
						nx[cnt] = h[callee];
						h[callee] = cnt++;
					}
				}
			}
			this.head = h;
			this.inv = iv;
			this.next = nx;
		}
	}

	final int localAlt;
	private final int[] keys;
	private final byte[] flags;
	private final int mask;

	private MultiHopContextGuard(int localAlt,
								 @NotNull int[] rawKeys, @NotNull byte[] rawFlags, int count)
	{
		this.localAlt = localAlt;
		if (count == 0) {
			this.keys = EMPTY_KEYS;
			this.flags = EMPTY_FLAGS;
			this.mask = 0;
			return;
		}
		int cap = 4;
		while (cap < count * 2) {
			cap <<= 1;
		}
		int[] k = new int[cap];
		byte[] f = new byte[cap];
		Arrays.fill(k, EMPTY_KEY);
		int m = cap - 1;
		for (int i = 0; i < count; i++) {
			int key = rawKeys[i];
			int slot = (key * 0x9E3779B9) & m;
			while (k[slot] != EMPTY_KEY) {
				slot = (slot + 1) & m;
			}
			k[slot] = key;
			f[slot] = rawFlags[i];
		}
		this.keys = k;
		this.flags = f;
		this.mask = m;
	}

	private byte lookupFlags(int inv) {
		int[] k = this.keys;
		if (k.length == 0) {
			return 0;
		}
		int m = this.mask;
		int slot = (inv * 0x9E3779B9) & m;
		while (true) {
			int cur = k[slot];
			if (cur == inv) {
				return this.flags[slot];
			}
			if (cur == EMPTY_KEY) {
				return 0;
			}
			slot = (slot + 1) & m;
		}
	}

	/**
	 * Evaluates this multi-hop stack guard against {@code outerContext}.
	 * Completely bounds-checked and exception-safe even on manually constructed
	 * or cyclic {@link ParserRuleContext} chains.
	 *
	 * @param sim active parser simulator
	 * @param retTable flat invoking-return-state table from {@link InvokingReturnStateSupport}
	 * @param outerContext non-null starting rule context
	 * @return {@link #localAlt} when proven safe, or {@link ATN#INVALID_ALT_NUMBER} to defer
	 */
	int eval(@NotNull ParserATNSimulator sim,
			 @NotNull int[] retTable,
			 @NotNull ParserRuleContext outerContext)
	{
		if (!sim.tail_call_preserves_sll) {
			return ATN.INVALID_ALT_NUMBER;
		}
		final boolean skipTail = sim.optimize_tail_calls;
		final int retLen = retTable.length;
		ParserRuleContext rem = outerContext;
		int tailSkips = 0;
		for (int hops = 0; hops < MAX_GUARD_HOPS; hops++) {
			while (rem != null && !rem.isEmpty()) {
				int inv = rem.invokingState;
				if (inv < 0 || inv >= retLen) {
					return ATN.INVALID_ALT_NUMBER;
				}
				int entry = retTable[inv];
				if (entry == Integer.MIN_VALUE) {
					return ATN.INVALID_ALT_NUMBER;
				}
				if (!skipTail || entry >= 0) {
					break;
				}
				if (++tailSkips > MAX_TAIL_SKIPS) {
					return ATN.INVALID_ALT_NUMBER;
				}
				rem = rem.getParent();
			}
			if (rem == null || rem.isEmpty()) {
				// Root (EMPTY_FULL) stop configs survive via skippedStopStates on
				// arbitrary trailing tokens in ANTLR 4 LL prediction: always defer.
				return ATN.INVALID_ALT_NUMBER;
			}
			byte f = lookupFlags(rem.invokingState);
			if (f == FLAG_SAFE) {
				return localAlt;
			}
			if (f != FLAG_PASS) {
				return ATN.INVALID_ALT_NUMBER;
			}
			rem = rem.getParent();
		}
		return ATN.INVALID_ALT_NUMBER;
	}

	/**
	 * Builds a multi-hop guard for a single LL(1) token {@code tok} (where
	 * {@code localAlt} is the unique dual Over/Under local winner) or returns
	 * {@code null} if no caller path can ever accept without deferring.
	 */
	@Nullable
	static MultiHopContextGuard buildForToken(@NotNull ATNStaticSummary summary,
											  @NotNull StaticLL1Analyzer analyzer,
											  @NotNull CallerIndex callers,
											  int ruleIdx,
											  int localAlt,
											  int tok)
	{
		long[] exitBits = new long[summary.wordStride];
		boolean rootDanger = (tok == Token.EOF);
		if (!rootDanger && tok >= Token.MIN_USER_TOKEN_TYPE && tok <= summary.maxTokenType) {
			exitBits[tok >>> 6] |= 1L << tok;
		}
		return buildFromExitBits(summary, analyzer, callers, ruleIdx, localAlt, exitBits, rootDanger);
	}

	/**
	 * Builds a multi-hop guard for {@code (ruleIdx, localAlt, exitBits, rootDanger)}
	 * using transitive backward {@code pass}-closure with {@code seeAll == true}
	 * over-approximation.
	 */
	@Nullable
	static MultiHopContextGuard buildFromExitBits(@NotNull ATNStaticSummary summary,
												  @NotNull StaticLL1Analyzer analyzer,
												  @NotNull CallerIndex callers,
												  int ruleIdx,
												  int localAlt,
												  @NotNull long[] exitBits,
												  boolean rootDanger)
	{
		final ATNState[] states = summary.statesSnapshot;
		final int nStates = states.length;
		final int nRules = summary.ruleCount;
		final int words = summary.wordStride;
		if (ruleIdx < 0 || ruleIdx >= nRules) {
			return null;
		}
		final long[][] firstOver = summary.ruleFirstOver;
		final boolean[] nullOver = summary.nullableRules;
		final int eofBit = summary.maxTokenType + 1;
		final int eofWord = eofBit >>> 6;
		final long eofMask = 1L << eofBit;

		boolean[] invSeen = new boolean[nStates];
		boolean[] ruleSeen = new boolean[nRules];
		int[] ruleQueue = new int[Math.min(nRules, 16)];
		int rqHead = 0;
		int rqTail = 0;
		ruleSeen[ruleIdx] = true;
		ruleQueue[rqTail++] = ruleIdx;

		long[] cfOverBuf = new long[words];
		int[] rawKeys = new int[16];
		byte[] rawFlags = new byte[16];
		int count = 0;
		boolean anySafe = false;

		while (rqHead < rqTail) {
			int r = ruleQueue[rqHead++];
			for (int e = callers.head[r]; e != -1; e = callers.next[e]) {
				int invSn = callers.inv[e];
				if (invSeen[invSn]) {
					continue;
				}
				invSeen[invSn] = true;
				ATNState invState = states[invSn];
				RuleTransition rt = (RuleTransition) invState.transition(0);
				Arrays.fill(cfOverBuf, 0L);
				boolean reachesStop = analyzer.walkFresh(rt.followState, true, StaticLL1Analyzer.DEPTH_CALLER,
					firstOver, nullOver, null, cfOverBuf, -1);
				boolean isDanger = intersects(cfOverBuf, exitBits, words)
					|| (rootDanger && eofWord < words && (cfOverBuf[eofWord] & eofMask) != 0L);
				byte flag;
				if (isDanger) {
					flag = FLAG_DANGER;
				}
				else if (reachesStop) {
					flag = FLAG_PASS;
					int callerRule = invState.ruleIndex;
					if (callerRule >= 0 && callerRule < nRules && !ruleSeen[callerRule]) {
						ruleSeen[callerRule] = true;
						if (rqTail == ruleQueue.length) {
							ruleQueue = Arrays.copyOf(ruleQueue, rqTail << 1);
						}
						ruleQueue[rqTail++] = callerRule;
					}
				}
				else {
					flag = FLAG_SAFE;
					anySafe = true;
				}
				if (count == rawKeys.length) {
					int nextCap = count << 1;
					rawKeys = Arrays.copyOf(rawKeys, nextCap);
					rawFlags = Arrays.copyOf(rawFlags, nextCap);
				}
				rawKeys[count] = invSn;
				rawFlags[count] = flag;
				count++;
			}
		}
		if (!anySafe) {
			return null;
		}
		return new MultiHopContextGuard(localAlt, rawKeys, rawFlags, count);
	}

	private static boolean intersects(@NotNull long[] a, @NotNull long[] b, int words) {
		for (int w = 0; w < words; w++) {
			if ((a[w] & b[w]) != 0L) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Attempts to prove and construct a {@code k >= 2} multi-hop stack guard
	 * for an SLL-conflict accept state {@code target} inside an untruncated
	 * flattened non-terminal subgraph ({@code nonTerms[1..numNonTerm]}).
	 *
	 * <p>Enforces the full {@code EF7} {@code k >= 2} soundness theorem:
	 * predicate-free {@code target.configs}, unique strictly local alt
	 * {@code localAlt}, all competing alts strictly outer-context, exact
	 * {@code j == k} empty-outer-suffix disqualification over all predecessor
	 * edges, and exact {@code T_exit(D)} union over all exit-step outgoing
	 * edges along paths {@code s0 -> D}.</p>
	 */
	@Nullable
	static MultiHopContextGuard tryBuildForFlatConflict(@NotNull ATNStaticSummary summary,
														@NotNull StaticLL1Analyzer analyzer,
														@NotNull CallerIndex callers,
														int ruleIdx,
														@NotNull DFAState target,
														@NotNull DFAState[] nonTerms,
														int numNonTerm,
														@NotNull java.util.IdentityHashMap<DFAState, Integer> stateToId,
														@NotNull int[] edgeBounds,
														@NotNull int[] edgeSyms,
														@NotNull DFAState[] edgeTargets)
	{
		ATNConfigSet configs = target.configs;
		if (configs == null || !configs.isReadOnly() || configs.isEmpty() || configs.hasSemanticContext()) {
			return null;
		}
		// 1. Verify predicate-free, unique strictly local alt, and all competing alts strictly outer-context.
		int localAlt = 0;
		boolean hasCompeting = false;
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getSemanticContext() != SemanticContext.NONE) {
				return null;
			}
			int alt = c.getAlt();
			if (!c.getReachesIntoOuterContext()) {
				if (localAlt == 0) {
					localAlt = alt;
				}
				else if (localAlt != alt) {
					return null;
				}
			}
		}
		if (localAlt <= 0 || localAlt > FlatParserDfaTable.MAX_DIRECT_ALT) {
			return null;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getAlt() != localAlt) {
				if (!c.getReachesIntoOuterContext()) {
					return null;
				}
				hasCompeting = true;
			}
		}
		if (!hasCompeting) {
			return null;
		}

		final int maxTok = summary.maxTokenType;
		// 2. Build reverse adjacency within nonTerms[1..numNonTerm] and check j == k disqualification on edges into target.
		int[] revHead = new int[numNonTerm + 1];
		Arrays.fill(revHead, -1);
		int edgeTotal = edgeBounds[numNonTerm + 1];
		int[] revSrc = new int[Math.max(1, edgeTotal)];
		int[] revNext = new int[Math.max(1, edgeTotal)];
		int revCount = 0;

		boolean[] canReachD = new boolean[numNonTerm + 1];
		int[] bQueue = new int[Math.min(numNonTerm, 32)];
		int bqHead = 0;
		int bqTail = 0;
		for (int st = 1; st <= numNonTerm; st++) {
			boolean hitsTarget = false;
			for (int e = edgeBounds[st], end = edgeBounds[st + 1]; e < end; e++) {
				DFAState dst = edgeTargets[e];
				if (dst == target) {
					hitsTarget = true;
					if (hasCompetingLocalMatch(nonTerms[st].configs, localAlt, edgeSyms[e], maxTok)) {
						return null;
					}
				}
				else if (dst != null && !dst.isAcceptState()) {
					Integer dstIdObj = stateToId.get(dst);
					if (dstIdObj != null) {
						int dstId = dstIdObj.intValue();
						revSrc[revCount] = st;
						revNext[revCount] = revHead[dstId];
						revHead[dstId] = revCount++;
					}
				}
			}
			if (hitsTarget) {
				canReachD[st] = true;
				if (bqTail == bQueue.length) {
					bQueue = Arrays.copyOf(bQueue, bqTail << 1);
				}
				bQueue[bqTail++] = st;
			}
		}
		if (bqTail == 0) {
			return null;
		}
		while (bqHead < bqTail) {
			int dstId = bQueue[bqHead++];
			for (int r = revHead[dstId]; r != -1; r = revNext[r]) {
				int srcId = revSrc[r];
				if (!canReachD[srcId]) {
					canReachD[srcId] = true;
					if (bqTail == bQueue.length) {
						bQueue = Arrays.copyOf(bQueue, bqTail << 1);
					}
					bQueue[bqTail++] = srcId;
				}
			}
		}
		if (!canReachD[1]) {
			return null;
		}

		// 3. Identify every exit-step state u (on paths s0 -> D) where a competing alt has exited RuleStopState(R).
		boolean[] hasOuterCompeting = new boolean[numNonTerm + 1];
		for (int st = 1; st <= numNonTerm; st++) {
			if (canReachD[st]) {
				hasOuterCompeting[st] = hasCompetingOuter(nonTerms[st].configs, localAlt);
			}
		}
		boolean[] isExitStep = new boolean[numNonTerm + 1];
		if (hasOuterCompeting[1]) {
			isExitStep[1] = true;
		}
		for (int st = 1; st <= numNonTerm; st++) {
			if (!canReachD[st]) {
				continue;
			}
			for (int e = edgeBounds[st], end = edgeBounds[st + 1]; e < end; e++) {
				DFAState dst = edgeTargets[e];
				if (dst == null || dst == target || dst.isAcceptState()) {
					continue;
				}
				Integer dstIdObj = stateToId.get(dst);
				if (dstIdObj != null) {
					int dstId = dstIdObj.intValue();
					if (canReachD[dstId] && hasOuterCompeting[dstId] && !isExitStep[dstId]
							&& hasCompetingLocalMatch(nonTerms[st].configs, localAlt, edgeSyms[e], maxTok)) {
						isExitStep[dstId] = true;
					}
				}
			}
		}

		// 4. Collect T_exit(D): union of tokens on outgoing edges from exit-step states along paths to target.
		long[] exitBits = new long[summary.wordStride];
		boolean rootDanger = false;
		boolean anyExitToken = false;
		for (int st = 1; st <= numNonTerm; st++) {
			if (!isExitStep[st]) {
				continue;
			}
			for (int e = edgeBounds[st], end = edgeBounds[st + 1]; e < end; e++) {
				DFAState dst = edgeTargets[e];
				boolean onPath = (dst == target);
				if (!onPath && dst != null && !dst.isAcceptState()) {
					Integer dstIdObj = stateToId.get(dst);
					onPath = dstIdObj != null && canReachD[dstIdObj.intValue()];
				}
				if (!onPath) {
					continue;
				}
				int sym = edgeSyms[e];
				if (sym == Token.EOF) {
					rootDanger = true;
					anyExitToken = true;
				}
				else if (sym >= Token.MIN_USER_TOKEN_TYPE && sym <= maxTok) {
					exitBits[sym >>> 6] |= 1L << sym;
					anyExitToken = true;
				}
				else {
					return null;
				}
			}
		}
		if (!anyExitToken) {
			return null;
		}
		return buildFromExitBits(summary, analyzer, callers, ruleIdx, localAlt, exitBits, rootDanger);
	}

	private static boolean hasCompetingOuter(@Nullable ATNConfigSet configs, int localAlt) {
		if (configs == null) {
			return false;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getAlt() != localAlt && c.getReachesIntoOuterContext()) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasCompetingLocalMatch(@Nullable ATNConfigSet configs, int localAlt, int sym, int maxTok) {
		if (configs == null) {
			return false;
		}
		for (int i = 0, n = configs.size(); i < n; i++) {
			ATNConfig c = configs.get(i);
			if (c.getAlt() != localAlt && !c.getReachesIntoOuterContext()) {
				ATNState st = c.getState();
				for (int j = 0, nt = st.getNumberOfTransitions(); j < nt; j++) {
					Transition tr = st.transition(j);
					if (!tr.isEpsilon() && tr.matches(sym, Token.MIN_USER_TOKEN_TYPE, maxTok)) {
						return true;
					}
				}
			}
		}
		return false;
	}
}
