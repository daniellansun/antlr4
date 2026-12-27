/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/**
 * Package-private JOL-calibrated, lock-free DFA telemetry collector backing
 * {@link DfaStats#fromDfas}.
 */
final class DfaStatsCollector {

	// JOL-calibrated 64-bit COOPS shallow object sizes (bytes)
	private static final long DFA_SHALLOW_BYTES = 80L;
	private static final long CHM_BASE_BYTES = 128L;
	private static final long CHM_NODE_BYTES = 32L;
	private static final long DFA_STATE_SHALLOW_BYTES = 80L;
	private static final long ASCII_EDGE_TABLE_BYTES = 528L; // 16 + 128 * 4
	private static final long SINGLETON_EDGE_MAP_BYTES = 40L;
	private static final long HASH_EDGE_MAP_SHALLOW_BYTES = 40L;
	private static final long ARRAY_EDGE_MAP_SHALLOW_BYTES = 32L;
	private static final long PRED_PREDICTION_BYTES = 24L;
	private static final long PRED_TREE_ESTIMATE_BYTES = 64L;
	private static final long CONFIG_SET_SHALLOW_BYTES = 48L;
	private static final long CONFIG_ENTRY_ESTIMATE_BYTES = 40L;
	private static final long CONTEXT_CACHE_ENTRY_BYTES = 40L;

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
		long bytes = DFA_STATE_SHALLOW_BYTES;
		DFAState[] ascii = s.asciiEdges;
		if (ascii != DFAState.EMPTY_FAST_EDGES && ascii != DFAState.EMPTY_ASCII_EDGES) {
			bytes += ASCII_EDGE_TABLE_BYTES;
		}
		AbstractEdgeMap<DFAState> edgeMap = s.edges;
		bytes += estimateEdgeMapBytes(edgeMap);
		DFAState[] fast = s.fastEdges;
		if (fast != null && !isAliasedFastTable(edgeMap, fast)) {
			bytes += arrayRefBytes(fast.length);
		}
		bytes += estimateEdgeMapBytes(s.contextEdges);

		DFAState.PredPrediction[] preds = s.predicates;
		if (preds != null) {
			bytes += arrayRefBytes(preds.length) + preds.length * PRED_PREDICTION_BYTES;
		}
		if (s.getPredTree() != null) {
			bytes += PRED_TREE_ESTIMATE_BYTES;
		}
		ATNConfigSet configs = s.configs;
		if (configs != null) {
			int sz = configs.size();
			bytes += CONFIG_SET_SHALLOW_BYTES + arrayRefBytes(sz) + sz * CONFIG_ENTRY_ESTIMATE_BYTES;
		}
		return bytes;
	}

	private static boolean isAliasedFastTable(@Nullable AbstractEdgeMap<DFAState> map, @NotNull DFAState[] fast) {
		if (map instanceof ArrayEdgeMap) {
			return ((ArrayEdgeMap<DFAState>) map).tableSnapshot() == fast;
		}
		if (map instanceof HashEdgeMap) {
			return ((HashEdgeMap<DFAState>) map).directTable() == fast;
		}
		return false;
	}

	private static long estimateEdgeMapBytes(@Nullable AbstractEdgeMap<DFAState> map) {
		if (map == null || map instanceof EmptyEdgeMap) {
			return 0L;
		}
		if (map instanceof SingletonEdgeMap) {
			return SINGLETON_EDGE_MAP_BYTES;
		}
		if (map instanceof HashEdgeMap) {
			int len = ((HashEdgeMap<DFAState>) map).tableLength();
			// keys int[] + fastValues Object[]
			return HASH_EDGE_MAP_SHALLOW_BYTES + arrayRefBytes(len) * 2L;
		}
		if (map instanceof ArrayEdgeMap) {
			int len = ((ArrayEdgeMap<DFAState>) map).tableSnapshot().length;
			return ARRAY_EDGE_MAP_SHALLOW_BYTES + arrayRefBytes(len);
		}
		return SINGLETON_EDGE_MAP_BYTES + arrayRefBytes(map.size());
	}

	private static long arrayRefBytes(int length) {
		return align8(16L + (long) length * 4L);
	}

	private static long align8(long bytes) {
		return (bytes + 7L) & ~7L;
	}
}
