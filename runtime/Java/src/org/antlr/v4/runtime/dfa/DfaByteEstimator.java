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
 * Package-private JOL-calibrated lock-free retained-byte estimator for
 * {@link DFA} and {@link DFAState} ({@code NG1}), shared by
 * {@link DfaStatsCollector} and byte-budgeted {@code DfaEvictor} with
 * {@code +0} LOC on {@link DFAState} and {@code +0 B} JOL overhead.
 *
 * <p>Snapshots each volatile reference field once into a local variable and
 * explicitly excludes shared static {@link DFAState#EMPTY_ASCII_EDGES} and
 * {@link DFAState#EMPTY_FAST_EDGES} sentinels so sparse parser states are
 * never over-counted.</p>
 */
final class DfaByteEstimator {

	static final boolean NON_COOPS = Runtime.getRuntime().maxMemory() > (32L << 30);
	private static final long REF_BYTES = NON_COOPS ? 8L : 4L;
	private static final long ARRAY_HEADER_BYTES = NON_COOPS ? 24L : 16L;
	static final long DFA_SHALLOW_BYTES = NON_COOPS ? 128L : 88L;
	static final long CHM_BASE_BYTES = 128L;
	static final long CHM_NODE_BYTES = NON_COOPS ? 48L : 32L;
	private static final long DFA_STATE_SHALLOW_BYTES = NON_COOPS ? 112L : 80L;
	private static final long ASCII_EDGE_TABLE_BYTES = NON_COOPS ? 1048L : 528L;
	private static final long SINGLETON_EDGE_MAP_BYTES = NON_COOPS ? 48L : 40L;
	private static final long HASH_EDGE_MAP_SHALLOW_BYTES = NON_COOPS ? 56L : 40L;
	private static final long ARRAY_EDGE_MAP_SHALLOW_BYTES = NON_COOPS ? 40L : 32L;
	private static final long PRED_PREDICTION_BYTES = NON_COOPS ? 32L : 24L;
	private static final long PRED_TREE_ESTIMATE_BYTES = 64L;
	private static final long CONFIG_SET_SHALLOW_BYTES = NON_COOPS ? 64L : 48L;
	private static final long CONFIG_ENTRY_ESTIMATE_BYTES = 32L;

	private DfaByteEstimator() {
	}

	/**
	 * Estimates retained heap bytes for {@code dfa} and its live
	 * {@link DFAState} entries without acquiring locks or mutating state.
	 *
	 * @param dfa DFA to estimate, or {@code null}
	 * @return estimated retained bytes ({@code >= 0})
	 */
	static long estimateDfaBytes(@Nullable DFA dfa) {
		if (dfa == null) {
			return 0L;
		}
		return DFA_SHALLOW_BYTES + CHM_BASE_BYTES + estimateLiveStateBytes(dfa);
	}

	/**
	 * Estimates evictable retained bytes strictly for live {@link DFAState}
	 * entries in {@code dfa}, returning {@code 0} for empty DFA shells.
	 *
	 * @param dfa DFA to estimate, or {@code null}
	 * @return estimated evictable live-state bytes ({@code >= 0})
	 */
	static long estimateLiveStateBytes(@Nullable DFA dfa) {
		if (dfa == null || dfa.states.isEmpty()) {
			return 0L;
		}
		long bytes = 0L;
		for (DFAState s : dfa.states.values()) {
			if (s != null) {
				bytes += CHM_NODE_BYTES + estimateStateBytes(s);
			}
		}
		return bytes;
	}

	/**
	 * Estimates retained heap bytes for one {@link DFAState}, snapshotting
	 * each volatile field once and excluding shared empty-edge sentinels.
	 *
	 * @param s state to estimate
	 * @return estimated retained bytes ({@code >= 80})
	 */
	static long estimateStateBytes(@NotNull DFAState s) {
		long bytes = DFA_STATE_SHALLOW_BYTES;
		DFAState[] ascii = s.asciiEdges;
		if (ascii != null && ascii != DFAState.EMPTY_FAST_EDGES && ascii != DFAState.EMPTY_ASCII_EDGES) {
			bytes += ASCII_EDGE_TABLE_BYTES;
		}
		AbstractEdgeMap<DFAState> edgeMap = s.edges;
		bytes += estimateEdgeMapBytes(edgeMap);
		DFAState[] fast = s.fastEdges;
		if (fast != null && fast != DFAState.EMPTY_FAST_EDGES && fast != DFAState.EMPTY_ASCII_EDGES
				&& !isAliasedFastTable(edgeMap, fast)) {
			bytes += arrayRefBytes(fast.length);
		}
		bytes += estimateEdgeMapBytes(s.contextEdges);

		DFAState.PredPrediction[] preds = s.predicates;
		if (preds != null) {
			bytes += arrayRefBytes(preds.length) + (long) preds.length * PRED_PREDICTION_BYTES;
		}
		if (s.getPredTree() != null) {
			bytes += PRED_TREE_ESTIMATE_BYTES;
		}
		ATNConfigSet configs = s.configs;
		if (configs != null) {
			int sz = configs.size();
			bytes += CONFIG_SET_SHALLOW_BYTES + arrayRefBytes(sz) + (long) sz * CONFIG_ENTRY_ESTIMATE_BYTES;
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
			return HASH_EDGE_MAP_SHALLOW_BYTES + arrayIntBytes(len) + arrayRefBytes(len);
		}
		if (map instanceof ArrayEdgeMap) {
			int len = ((ArrayEdgeMap<DFAState>) map).tableSnapshot().length;
			return ARRAY_EDGE_MAP_SHALLOW_BYTES + arrayRefBytes(len);
		}
		return SINGLETON_EDGE_MAP_BYTES + arrayRefBytes(map.size());
	}

	private static long arrayRefBytes(int length) {
		return align8(ARRAY_HEADER_BYTES + (long) length * REF_BYTES);
	}

	private static long arrayIntBytes(int length) {
		return align8(ARRAY_HEADER_BYTES + (long) length * 4L);
	}

	private static long align8(long bytes) {
		return (bytes + 7L) & ~7L;
	}
}
