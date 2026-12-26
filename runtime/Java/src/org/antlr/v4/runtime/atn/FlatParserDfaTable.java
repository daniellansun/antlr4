/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Deeply immutable, L1d/L2-resident flat transition table for a quiescent,
 * non-precedence multi-token parser {@link DFA} ({@code F20}).
 *
 * <p>Eliminates per-hop {@code DFAState} pointer chasing, volatile
 * {@code fastEdges}/{@code edges} reads, and {@code SingletonEdgeMap} /
 * {@code HashEdgeMap} probes on warm multi-token SLL walks by compressing
 * token columns into {@code M <= 256} equivalence classes and encoding every
 * transition cell in a single {@code short}:</p>
 * <ul>
 *   <li>{@code > 0}: next non-terminal flat state ID ({@code 1..numNonTerminal});</li>
 *   <li>{@code -2 .. -16384}: unconditional direct accept
 *       ({@code alt = -(next + 1)}), emitted strictly for unconflicted
 *       unpredicated accepts and {@code B2} {@code FLAG_LOCAL_EXACT_CONFLICT}
 *       accepts (sound in both {@code SLL} and {@code LL} when
 *       {@code !reportAmbiguities && mode != LL_EXACT_AMBIG_DETECTION});</li>
 *   <li>{@code -16385 .. -32767}: SLL-only conflict direct accept
 *       ({@code alt = -(next + 16384)}), accepted when
 *       {@code allowSllConflict == true} and returning {@link #EDGE_BAIL}
 *       without incrementing {@code missCount} in {@code LL} mode;</li>
 *   <li>{@code -1} ({@link #EDGE_BAIL}): permanent non-flattenable exit
 *       (predicated accept, {@code ERROR}, {@code > 512}-state BFS boundary,
 *       or out-of-range symbol) — falls back cleanly without triggering rebuild
 *       thrashing;</li>
 *   <li>{@code 0} ({@link #EDGE_MISS}): unmaterialized cold edge — falls back
 *       and advances lazy miss-driven invalidation.</li>
 * </ul>
 *
 * <p>All fields are {@code final} for safe lock-free publication under
 * JLS &sect;17.5, and {@link #walkMulti} never mutates
 * {@link CommonTokenStream} cursor state so any fallback resumes seamlessly in
 * the live {@code DFAState} walker.</p>
 */
final class FlatParserDfaTable {
	/** Unmaterialized cold edge: fall back to live DFA and increment miss count. */
	static final short EDGE_MISS = 0;

	/** Permanent non-flattenable exit: fall back to live DFA without incrementing miss count. */
	static final short EDGE_BAIL = -1;

	/** Maximum directly encoded alternative ({@code 1..16383}). */
	static final int MAX_DIRECT_ALT = 16383;

	/** Bias separating unconditional accepts ({@code -2..-16384}) from SLL-only conflict accepts ({@code -16385..-32767}). */
	static final int SLL_CONFLICT_BIAS = 16384;

	final byte[] tokenClass;
	final short[] startTrans;
	final short[] trans;
	final int classShift;
	final int numNonTerminal;
	final int numClasses;

	FlatParserDfaTable(@NotNull byte[] tokenClass,
					   @NotNull short[] startTrans,
					   @NotNull short[] trans,
					   int classShift,
					   int numNonTerminal,
					   int numClasses)
	{
		this.tokenClass = tokenClass;
		this.startTrans = startTrans;
		this.trans = trans;
		this.classShift = classShift;
		this.numNonTerminal = numNonTerminal;
		this.numClasses = numClasses;
	}

	/**
	 * Hot-path probe shared by {@link ParserATNSimulator#execDFASllWarmMulti}
	 * and {@link ParserATNSimulator#walkFastSllMultiToken} ({@code <= 80 B},
	 * 6 GPRs, {@code exc = 0}). Returns a predicted alternative ({@code > 0})
	 * on a flat accept hit, or {@code <= 0} to fall through to the live
	 * {@code DFAState} walk.
	 */
	static int tryWalkMulti(@NotNull ATN atn,
							@NotNull DFA dfa,
							@NotNull CommonTokenStream cts,
							int la,
							int startIndex,
							boolean allowSllConflict)
	{
		AtnOptRegistry reg = atn.optRegistry;
		FlatParserDfaTable flat = reg != null ? reg.getFlatParserDfa(dfa.decision) : null;
		if (flat != null) {
			int res = flat.walkMulti(cts, la, startIndex, allowSllConflict);
			if (res != EDGE_MISS) {
				return res;
			}
			FlatParserDfaBuilder.onFlatMiss(atn, dfa, flat);
			return 0;
		}
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
		return 0;
	}

	/**
	 * Lazy per-{@link ATN} container for published {@link FlatParserDfaTable}
	 * instances and compact quiescence/miss counters. Allocated only when a
	 * parser executes a multi-token warm SLL decision.
	 */
	static final class FlatParserState {
		final AtomicReferenceArray<FlatParserDfaTable> tables;
		final AtomicIntegerArray edgeTicks;
		final AtomicIntegerArray buildStates;
		final int[] warmHits;
		final int[] observedEdgeTicks;
		final int[] missCounts;
		final int[] clearGens;
		final byte[] rebuildCounts;

		FlatParserState(int decisionCount) {
			int n = Math.max(0, decisionCount);
			this.tables = new AtomicReferenceArray<FlatParserDfaTable>(n);
			this.edgeTicks = new AtomicIntegerArray(n);
			this.buildStates = new AtomicIntegerArray(n);
			this.warmHits = new int[n];
			this.observedEdgeTicks = new int[n];
			this.missCounts = new int[n];
			this.clearGens = new int[n];
			this.rebuildCounts = new byte[n];
		}

		@Nullable
		FlatParserDfaTable getTable(int decision) {
			return decision >= 0 && decision < tables.length() ? tables.get(decision) : null;
		}

		void onEdgeAdded(int decision) {
			if (decision >= 0 && decision < edgeTicks.length()) {
				edgeTicks.incrementAndGet(decision);
			}
		}

		synchronized void clearDecision(int decision) {
			if (decision >= 0 && decision < tables.length()) {
				clearDecisionLocked(decision);
			}
		}

		synchronized void clearAll() {
			for (int d = 0, n = tables.length(); d < n; d++) {
				clearDecisionLocked(d);
			}
		}

		private void clearDecisionLocked(int decision) {
			tables.set(decision, null);
			int tick = edgeTicks.incrementAndGet(decision);
			clearGens[decision]++;
			warmHits[decision] = 0;
			observedEdgeTicks[decision] = tick;
			missCounts[decision] = 0;
			rebuildCounts[decision] = 0;
			buildStates.set(decision, 0);
		}
	}

	/**
	 * Compact ({@code <= 35 B MaxInlineSize}) cold-edge notification hook called
	 * from {@link ParserATNSimulator#addDFAEdge} to advance a decision's
	 * quiescence edge tick without touching {@link DFA} or {@link DFAState}.
	 */
	static void onParserEdgeAdded(@NotNull AtnOptRegistry reg, @Nullable DFA dfa) {
		FlatParserState st = reg.flatParserState;
		if (st != null && dfa != null && !dfa.isPrecedenceDfa()) {
			st.onEdgeAdded(dfa.decision);
		}
	}

	/**
	 * Cursorless L1d multi-token flat walk ({@code <= 220 B <= 325 B}, 5 GPRs,
	 * {@code exc = 0}). Performs two primitive array loads and one branch per
	 * extra lookahead token without mutating {@code cts}.
	 *
	 * @param cts exact {@link CommonTokenStream} providing channel lookahead
	 * @param la first lookahead token type ({@code LA(1)})
	 * @param startIndex current token buffer index ({@code cts.index()})
	 * @param allowSllConflict {@code true} when SLL-only conflicts accept directly
	 * @return predicted alternative ({@code > 0}), {@link #EDGE_MISS} ({@code 0}),
	 *         or {@link #EDGE_BAIL} ({@code -1})
	 */
	int walkMulti(@NotNull CommonTokenStream cts, int la, int startIndex, boolean allowSllConflict) {
		final short[] stArr = startTrans;
		int idx = la + 1;
		if (idx < 0 || idx >= stArr.length) {
			return EDGE_BAIL;
		}
		int st = stArr[idx];
		if (st <= 0) {
			return st;
		}
		final byte[] clsArr = tokenClass;
		final int clsLen = clsArr.length;
		final short[] tr = trans;
		final int shift = classShift;
		int bufIdx = startIndex;
		int t = la;
		boolean sawEof = false;
		while (true) {
			if (t != IntStream.EOF) {
				long packed = cts.nextOnChannelIndexAndType(bufIdx);
				if (packed < 0L) {
					return EDGE_BAIL;
				}
				bufIdx = (int) (packed >>> 32);
				t = (int) packed;
			}
			else if (sawEof) {
				return EDGE_BAIL;
			}
			else {
				sawEof = true;
			}
			int tIdx = t + 1;
			if (tIdx < 0 || tIdx >= clsLen) {
				return EDGE_BAIL;
			}
			int next = tr[(st << shift) | (clsArr[tIdx] & 0xFF)];
			if (next > 0) {
				st = next;
				continue;
			}
			if (next <= -2) {
				if (next >= -SLL_CONFLICT_BIAS) {
					return -(next + 1);
				}
				return allowSllConflict ? -(next + SLL_CONFLICT_BIAS) : EDGE_BAIL;
			}
			return next;
		}
	}
}
