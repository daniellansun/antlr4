/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private JOL-calibrated, lock-free DFA telemetry collector backing
 * {@link DfaStats#fromDfas}.
 */
final class DfaStatsCollector {

	// JOL-calibrated shallow object sizes aligned with DfaByteEstimator (COOPS and non-COOPS)
	private static final long DFA_SHALLOW_BYTES = DfaByteEstimator.DFA_SHALLOW_BYTES;
	private static final long CHM_BASE_BYTES = DfaByteEstimator.CHM_BASE_BYTES;
	private static final long CHM_NODE_BYTES = DfaByteEstimator.CHM_NODE_BYTES;
	private static final long CONTEXT_CACHE_ENTRY_BYTES = DfaByteEstimator.NON_COOPS ? 56L : 40L;

	private static final DecisionDfaStats[] EMPTY_DECISIONS = new DecisionDfaStats[0];

	private DfaStatsCollector() {
	}

	/**
	 * Collects one {@link DfaStats} snapshot.
	 *
	 * <p>A null {@code dfas} is an empty snapshot. Negative
	 * {@code contextCacheSize}, {@code ll1TableBytes}, and
	 * {@code precedenceTableBytes} are treated as zero. Each slot is
	 * counted even when its DFA is null.</p>
	 *
	 * @param dfas decision or mode DFAs, or {@code null}
	 * @param lexer {@code true} when {@code names} are lexer mode names
	 * @param names rule or mode names aligned with {@code dfas}, or
	 * {@code null}
	 * @param contextCacheSize ATN context-cache entry count
	 * @param ll1TableBytes estimated retained bytes of the dense LL(1) table
	 * @param precedenceTableBytes estimated retained bytes of the precedence
	 * tables
	 * @return the immutable snapshot
	 */
	@NotNull
	static DfaStats collect(@Nullable DFA[] dfas,
							boolean lexer,
							@Nullable String[] names,
							int contextCacheSize,
							long ll1TableBytes,
							long precedenceTableBytes)
	{
		final int totalDecisions = dfas != null ? dfas.length : 0;
		final int safeCtxCache = Math.max(0, contextCacheSize);
		final long safeLl1 = Math.max(0L, ll1TableBytes);
		final long safePrec = Math.max(0L, precedenceTableBytes);
		if (totalDecisions == 0) {
			long totalBytes = safeLl1 + safePrec + safeCtxCache * CONTEXT_CACHE_ENTRY_BYTES;
			return new DfaStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
				safeCtxCache, safeLl1, safePrec, totalBytes, EMPTY_DECISIONS);
		}

		final DecisionDfaStats[] perDecision = new DecisionDfaStats[totalDecisions];
		int nonEmpty = 0;
		int totalStates = 0;
		int ctxSensitiveDecisions = 0;
		int totalFullCtx = 0;
		int totalAccept = 0;
		int totalPred = 0;
		int totalPredTree = 0;
		long dfaBytesSum = 0L;

		for (int i = 0; i < totalDecisions; i++) {
			DecisionDfaStats ds = collectDecision(dfas[i], i, lexer, names);
			perDecision[i] = ds;
			if (ds.getStateCount() > 0) {
				nonEmpty++;
			}
			totalStates += ds.getStateCount();
			if (ds.isContextSensitive()) {
				ctxSensitiveDecisions++;
			}
			totalFullCtx += ds.getFullContextStates();
			totalAccept += ds.getAcceptStates();
			totalPred += ds.getPredicatedStates();
			totalPredTree += ds.getPredDecisionTreeStates();
			dfaBytesSum += ds.getEstimatedBytes();
		}

		long estimatedTotal = dfaBytesSum + safeLl1 + safePrec + safeCtxCache * CONTEXT_CACHE_ENTRY_BYTES;
		return new DfaStats(
			totalDecisions, nonEmpty, totalStates, 0, 0,
			ctxSensitiveDecisions, totalFullCtx, totalAccept, totalPred, totalPredTree,
			safeCtxCache, safeLl1, safePrec, estimatedTotal, perDecision);
	}

	@NotNull
	private static DecisionDfaStats collectDecision(@Nullable DFA dfa,
													int index,
													boolean lexer,
													@Nullable String[] names)
	{
		if (dfa == null) {
			return new DecisionDfaStats(index, resolveName(null, index, lexer, names),
				false, false, 0, 0, 0, 0, 0, 0, 0, 0L);
		}
		int states = 0;
		int fullCtx = 0;
		int accept = 0;
		int predicated = 0;
		int predTree = 0;
		long bytes = DFA_SHALLOW_BYTES + CHM_BASE_BYTES;

		for (DFAState s : dfa.states.values()) {
			if (s == null) {
				continue;
			}
			states++;
			if (s.configs != null && s.configs.isOutermostConfigSet()) {
				fullCtx++;
			}
			if (s.isAcceptState()) {
				accept++;
			}
			if (s.predicates != null) {
				predicated++;
			}
			if (s.getPredTree() != null) {
				predTree++;
			}
			bytes += CHM_NODE_BYTES + estimateStateBytes(s);
		}

		String name = resolveName(dfa, index, lexer, names);
		return new DecisionDfaStats(
			index, name, dfa.isPrecedenceDfa(), dfa.isContextSensitive(),
			states, 0, 0, fullCtx, accept, predicated, predTree, bytes);
	}

	@Nullable
	private static String resolveName(@Nullable DFA dfa, int index, boolean lexer, @Nullable String[] names) {
		if (names == null) {
			return null;
		}
		int nameIdx = lexer
			? index
			: (dfa != null && dfa.atnStartState != null ? dfa.atnStartState.ruleIndex : -1);
		return (nameIdx >= 0 && nameIdx < names.length) ? names[nameIdx] : null;
	}

	private static long estimateStateBytes(@NotNull DFAState s) {
		return DfaByteEstimator.estimateStateBytes(s);
	}
}
