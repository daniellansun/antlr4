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
	 * Lazily allocated per-decision warmup, miss, and publication state. Created
	 * strictly for decisions that take a warm multi-token walk after the ATN
	 * passes global cold-build quiescence.
	 */
	static final class DecisionSlot {
		volatile int edgeTick;
		volatile int buildState;
		int warmHits;
		int observedEdgeTick;
		int missCount;
		int clearGen;
		int rebuildCount;

		synchronized void onEdgeAdded() {
			edgeTick++;
		}
	}

	/**
	 * Lazy per-{@link ATN} container for published {@link FlatParserDfaTable}
	 * instances and lazy per-decision {@link DecisionSlot}s. Allocated only
	 * after the ATN passes global cold-build quiescence, avoiding eager
	 * per-decision {@code AtomicIntegerArray} and counter arrays during cold
	 * builds.
	 */
	static final class FlatParserState {
		final AtomicReferenceArray<FlatParserDfaTable> tables;
		final AtomicReferenceArray<DecisionSlot> slots;

		FlatParserState(int decisionCount) {
			int n = Math.max(0, decisionCount);
			this.tables = new AtomicReferenceArray<FlatParserDfaTable>(n);
			this.slots = new AtomicReferenceArray<DecisionSlot>(n);
		}

		@Nullable
		FlatParserDfaTable getTable(int decision) {
			return decision >= 0 && decision < tables.length() ? tables.get(decision) : null;
		}

		@Nullable
		DecisionSlot getSlot(int decision) {
			return decision >= 0 && decision < slots.length() ? slots.get(decision) : null;
		}

		@Nullable
		DecisionSlot getOrCreateSlot(int decision) {
			if (decision < 0 || decision >= slots.length()) {
				return null;
			}
			DecisionSlot slot = slots.get(decision);
			if (slot != null) {
				return slot;
			}
			DecisionSlot created = new DecisionSlot();
			return slots.compareAndSet(decision, null, created) ? created : slots.get(decision);
		}

		void onEdgeAdded(int decision) {
			if (decision >= 0 && decision < slots.length()) {
				DecisionSlot slot = slots.get(decision);
				if (slot != null) {
					slot.onEdgeAdded();
				}
			}
		}

		void clearDecision(int decision) {
			if (decision < 0 || decision >= tables.length()) {
				return;
			}
			DecisionSlot slot = slots.get(decision);
			if (slot != null) {
				clearSlot(decision, slot);
			}
			else if (tables.get(decision) != null) {
				tables.set(decision, null);
			}
		}

		void clearAll() {
			for (int d = 0, n = tables.length(); d < n; d++) {
				DecisionSlot slot = slots.get(d);
				if (slot != null) {
					clearSlot(d, slot);
				}
				else if (tables.get(d) != null) {
					tables.set(d, null);
				}
			}
		}

		private void clearSlot(int decision, @NotNull DecisionSlot slot) {
			synchronized (slot) {
				tables.set(decision, null);
				int tick = ++slot.edgeTick;
				slot.clearGen++;
				slot.warmHits = 0;
				slot.observedEdgeTick = tick;
				slot.missCount = 0;
				slot.rebuildCount = 0;
				slot.buildState = 0;
			}
		}
	}

	/**
	 * Compact ({@code <= 35 B MaxInlineSize}) cold-edge notification hook called
	 * from {@link ParserATNSimulator#addDFAEdge}. While the ATN is in cold-build
	 * phase ({@code !reg.flatAtnQuiescent}), resets the heuristic warm streak
	 * without allocating {@link FlatParserState} or writing when already zero.
	 */
	static void onParserEdgeAdded(@NotNull AtnOptRegistry reg, @Nullable DFA dfa) {
		if (!reg.flatAtnQuiescent) {
			if (reg.flatGlobalWarmHits != 0) {
				reg.flatGlobalWarmHits = 0;
			}
			return;
		}
		onQuiescentEdgeAdded(reg, dfa);
	}

	private static void onQuiescentEdgeAdded(@NotNull AtnOptRegistry reg, @Nullable DFA dfa) {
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
