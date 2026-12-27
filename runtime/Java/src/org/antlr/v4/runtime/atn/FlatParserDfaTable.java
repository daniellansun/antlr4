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
 * {@code HashEdgeMap} probes on warm large multi-token SLL/LL walks by
 * compressing token columns into {@code M <= 256} equivalence classes and
 * encoding every transition cell in a single {@code short}:</p>
 * <ul>
 *   <li>{@code > 0}: next non-terminal flat state ID ({@code 1..numNonTerminal});</li>
 *   <li>{@code -2 .. -16384}: unconditional direct accept
 *       ({@code alt = -(next + 1)}), emitted strictly for unconflicted
 *       unpredicated accepts and {@code B2} {@code FLAG_LOCAL_EXACT_CONFLICT}
 *       accepts (sound in both {@code SLL} and {@code LL} when
 *       {@code !reportAmbiguities && mode != LL_EXACT_AMBIG_DETECTION});</li>
 *   <li>{@code -16385 .. -32767}: SLL-only conflict direct accept
 *       ({@code alt = -(next + 16384)}), accepted when
 *       {@code allowSllConflict == true}; tables containing any such cell set
 *       {@link #hasSllConflicts} so {@code LL} mode skips before walking a
 *       single token (eliminating LL double-walks);</li>
 *   <li>{@code -1} ({@link #EDGE_BAIL}): permanent non-flattenable exit
 *       (predicated accept, {@code ERROR}, {@code > 512}-state BFS boundary,
 *       or out-of-range symbol) — falls back cleanly without triggering rebuild
 *       thrashing;</li>
 *   <li>{@code 0} ({@link #EDGE_MISS}): unmaterialized cold edge — falls back
 *       and advances lazy miss-driven invalidation.</li>
 * </ul>
 *
 * <p>All fields are {@code final} for safe lock-free publication under
 * JLS &sect;17.5 via copy-on-write {@link AtnOptRegistry#flatTables}, and
 * {@link #walkMulti} never mutates {@link CommonTokenStream} cursor state so
 * any fallback resumes seamlessly in the live {@code DFAState} walker.</p>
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

	/**
	 * Published sentinel marking an ineligible (tiny {@code < MIN_FLAT_STATES},
	 * {@code M > 256}, or {@code STATE_DISABLED}) decision in
	 * {@link AtnOptRegistry#flatTables} so warm hits exit inline without
	 * invoking {@link FlatParserDfaBuilder#onWarmMultiHit}.
	 */
	static final FlatParserDfaTable SKIP = new FlatParserDfaTable();

	final byte[] tokenClass;
	final short[] startTrans;
	final short[] trans;
	final int classShift;
	final int numNonTerminal;
	final int numClasses;
	final boolean hasSllConflicts;
	/**
	 * Single-compare mode gate paired with {@link ParserATNSimulator}'s
	 * {@code allowConflictMask} ({@code -1} in SLL, {@code 0} in LL):
	 * {@code -2} for {@link #SKIP} (never walk), {@code -1} when
	 * {@link #hasSllConflicts} (SLL only), {@code 0} for unconditional tables
	 * (both SLL and LL). Packs into existing object padding ({@code +0 B} JOL).
	 */
	final byte minAllow;

	private FlatParserDfaTable() {
		this.tokenClass = new byte[0];
		this.startTrans = new short[0];
		this.trans = new short[0];
		this.classShift = 0;
		this.numNonTerminal = 0;
		this.numClasses = 0;
		this.hasSllConflicts = false;
		this.minAllow = -2;
	}

	FlatParserDfaTable(@NotNull byte[] tokenClass,
					   @NotNull short[] startTrans,
					   @NotNull short[] trans,
					   int classShift,
					   int numNonTerminal,
					   int numClasses,
					   boolean hasSllConflicts)
	{
		this.tokenClass = tokenClass;
		this.startTrans = startTrans;
		this.trans = trans;
		this.classShift = classShift;
		this.numNonTerminal = numNonTerminal;
		this.numClasses = numClasses;
		this.hasSllConflicts = hasSllConflicts;
		this.minAllow = (byte) (hasSllConflicts ? -1 : 0);
	}

	/**
	 * Ultra-compact ({@code <= 35 B MaxInlineSize}) lock-free table slot probe
	 * inlined directly into {@link ParserATNSimulator#execDFASllWarmMulti} and
	 * {@link ParserATNSimulator#walkFastSllMultiToken}. Returns {@link #SKIP}
	 * for ineligible/disabled decisions so callers bypass {@link #walkOrWarm}
	 * completely with zero out-of-line calls and zero warmup code bloat.
	 */
	@Nullable
	static FlatParserDfaTable lookup(@NotNull ATN atn, int decision) {
		AtnOptRegistry reg = atn.optRegistry;
		FlatParserDfaTable[] tables;
		if (reg != null && (tables = reg.flatTables) != null && decision >= 0 && decision < tables.length) {
			return tables[decision];
		}
		return null;
	}

	/**
	 * Walks an eligible published {@link FlatParserDfaTable} (recording
	 * {@link #EDGE_MISS} fallback), or advances quiescence warmup when
	 * {@code flat == null}. Callers pre-gate {@link #SKIP} and LL
	 * SLL-conflict tables via {@link #minAllow} before invoking this method.
	 */
	static int walkOrWarm(@NotNull ATN atn,
						  @NotNull DFA dfa,
						  @Nullable FlatParserDfaTable flat,
						  @NotNull CommonTokenStream cts,
						  int la,
						  int startIndex,
						  boolean allowSllConflict)
	{
		if (flat != null) {
			int res = flat.walkMulti(cts, la, startIndex, allowSllConflict);
			if (res != EDGE_MISS) {
				return res;
			}
			FlatParserDfaBuilder.onFlatMiss(atn, dfa, flat);
			return 0;
		}
		AtnOptRegistry reg = atn.optRegistry;
		if (reg != null && !reg.flatAtnQuiescent && ++reg.flatGlobalWarmHits < FlatParserDfaBuilder.GLOBAL_QUIESCENCE_HITS) {
			return 0;
		}
		FlatParserDfaBuilder.onWarmMultiHit(atn, dfa);
		return 0;
	}

	/**
	 * Combined probe-and-walk entry point retained for direct tests and callers.
	 */
	static int tryWalkMulti(@NotNull ATN atn,
							@NotNull DFA dfa,
							@NotNull CommonTokenStream cts,
							int la,
							int startIndex,
							boolean allowSllConflict)
	{
		FlatParserDfaTable flat = lookup(atn, dfa.decision);
		return (flat == null || flat.minAllow >= (allowSllConflict ? -1 : 0))
			? walkOrWarm(atn, dfa, flat, cts, la, startIndex, allowSllConflict)
			: 0;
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

		synchronized void onEdgeAdded(@NotNull AtnOptRegistry reg, int decision) {
			edgeTick++;
			if (buildState == FlatParserDfaBuilder.STATE_DEFERRED) {
				reg.compareAndClearFlatTable(decision, SKIP);
			}
		}
	}

	/**
	 * Lazy per-{@link ATN} container of per-decision {@link DecisionSlot}s.
	 * Published tables live directly in {@link AtnOptRegistry#flatTables} for
	 * plain-array hot reads; slots are created only after global quiescence.
	 */
	static final class FlatParserState {
		final AtomicReferenceArray<DecisionSlot> slots;

		FlatParserState(int decisionCount) {
			this.slots = new AtomicReferenceArray<DecisionSlot>(Math.max(0, decisionCount));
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

		void onEdgeAdded(@NotNull AtnOptRegistry reg, int decision) {
			if (decision >= 0 && decision < slots.length()) {
				DecisionSlot slot = slots.get(decision);
				if (slot != null) {
					slot.onEdgeAdded(reg, decision);
				}
			}
		}

		void clearDecision(@NotNull AtnOptRegistry reg, int decision) {
			if (decision < 0 || decision >= slots.length()) {
				return;
			}
			DecisionSlot slot = slots.get(decision);
			if (slot != null) {
				synchronized (slot) {
					reg.publishFlatTable(decision, null);
					resetSlotLocked(slot);
				}
			}
			else {
				reg.publishFlatTable(decision, null);
			}
		}

		void clearAll() {
			for (int d = 0, n = slots.length(); d < n; d++) {
				DecisionSlot slot = slots.get(d);
				if (slot != null) {
					synchronized (slot) {
						resetSlotLocked(slot);
					}
				}
			}
		}

		private static void resetSlotLocked(@NotNull DecisionSlot slot) {
			int tick = ++slot.edgeTick;
			slot.clearGen++;
			slot.warmHits = 0;
			slot.observedEdgeTick = tick;
			slot.missCount = 0;
			slot.rebuildCount = 0;
			slot.buildState = 0;
		}
	}

	/**
	 * Compact ({@code 26 B <= 35 B MaxInlineSize}) cold-edge notification hook
	 * called from {@link ParserATNSimulator#addDFAEdge}. While the ATN is in
	 * cold-build phase ({@code !reg.flatAtnQuiescent}), resets the heuristic
	 * warm streak without allocating {@link FlatParserState} or writing when
	 * already zero.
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
			st.onEdgeAdded(reg, dfa.decision);
		}
	}

	/**
	 * Cursorless L1d multi-token flat walk ({@code <= 260 B <= 325 B}, 5 GPRs,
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
			if (st <= -2) {
				return st >= -SLL_CONFLICT_BIAS
					? -(st + 1)
					: (allowSllConflict ? -(st + SLL_CONFLICT_BIAS) : EDGE_BAIL);
			}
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
