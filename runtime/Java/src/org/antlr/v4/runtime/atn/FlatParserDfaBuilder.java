/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DfaEdgeConsumer;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.IdentityHashMap;

/**
 * Quiescence-gated bounded BFS compiler and per-{@link ATN} warmup/miss state
 * controller for {@link FlatParserDfaTable} ({@code F20}).
 *
 * <p>Hosted strictly inside {@link AtnOptRegistry} ({@code +0 B} JOL on
 * {@link DFA}, {@link DFAState}, and {@link ParserATNSimulator}). Defers
 * {@link FlatParserDfaTable.FlatParserState} allocation and flat-table builds
 * until the ATN passes {@link #GLOBAL_QUIESCENCE_HITS} consecutive warm
 * multi-token hits with zero new parser DFA edges, then compiles individual
 * quiescent decisions with at least {@link #MIN_FLAT_STATES} non-terminal
 * states after {@link #QUIESCENCE_HITS} hits (marking smaller/ineligible or
 * disabled decisions with {@link FlatParserDfaTable#SKIP} so warm hits exit
 * inline without calling {@link #onWarmMultiHit}).</p>
 */
final class FlatParserDfaBuilder {
	static final int GLOBAL_QUIESCENCE_HITS = 8192;
	static final int QUIESCENCE_HITS = 512;
	static final int MIN_FLAT_STATES = 16;
	static final int MAX_FLAT_STATES = 512;
	static final int MAX_CLASSES = 256;
	static final int MAX_SUPPORTED_TOKEN_TYPE = 65533;
	static final int MISS_REBUILD_THRESHOLD = 16;
	static final int MAX_REBUILDS = 4;

	private static final int STATE_WARMING = 0;
	private static final int STATE_BUILDING = 1;
	static final int STATE_DEFERRED = 2;
	private static final int STATE_DISABLED = 3;

	/** Reusable zero-boxing collector flattening per-state edges into parallel primitive/ref slices. */
	private static final class EdgeCollector implements DfaEdgeConsumer {
		int[] syms = new int[16];
		DFAState[] targets = new DFAState[16];
		int count;

		@Override
		public void accept(int symbol, @NotNull DFAState target) {
			int i = count;
			if (i == syms.length) {
				int next = i << 1;
				syms = Arrays.copyOf(syms, next);
				targets = Arrays.copyOf(targets, next);
			}
			syms[i] = symbol;
			targets[i] = target;
			count = i + 1;
		}
	}

	private FlatParserDfaBuilder() {}

	/** Exponential quiescence threshold ({@code 512 -> 1024 -> 2048 -> 4096}) curbing rebuild churn. */
	static int quiescenceThreshold(int rebuildCount) {
		return QUIESCENCE_HITS << (rebuildCount <= 0 ? 0 : Math.min(rebuildCount, 4));
	}

	/**
	 * Advances ATN global quiescence and, once quiescent, the per-decision
	 * quiescence counter on a warm multi-token hit when no flat table is active
	 * for {@code dfa}. Allocates {@code 0 B} during active cold builds.
	 */
	static void onWarmMultiHit(@NotNull ATN atn, @NotNull DFA dfa) {
		int d = dfa.decision;
		if (d < 0) return;
		AtnOptRegistry reg = atn.optRegistry;
		if (reg == null) reg = atn.getOptRegistry();
		if (dfa.isPrecedenceDfa()) {
			reg.publishFlatTable(d, FlatParserDfaTable.SKIP);
			return;
		}
		if (!reg.flatAtnQuiescent) {
			int gh = reg.flatGlobalWarmHits + 1;
			reg.flatGlobalWarmHits = gh;
			if (gh < GLOBAL_QUIESCENCE_HITS) return;
			reg.flatAtnQuiescent = true;
		}
		FlatParserDfaTable.FlatParserState st = reg.getOrCreateFlatParserState();
		FlatParserDfaTable.DecisionSlot slot = st.getOrCreateSlot(d);
		if (slot == null) return;
		int flag = slot.buildState;
		if (flag == STATE_DISABLED || flag == STATE_BUILDING) return;
		int curTick = slot.edgeTick;
		if (flag == STATE_DEFERRED) {
			if (curTick != slot.observedEdgeTick) wakeDeferred(slot);
			return;
		}
		if (curTick != slot.observedEdgeTick) {
			slot.observedEdgeTick = curTick;
			slot.warmHits = 1;
			return;
		}
		int hits = slot.warmHits + 1;
		slot.warmHits = hits;
		if (hits >= quiescenceThreshold(slot.rebuildCount)) {
			tryBuildAndPublish(reg, slot, dfa, d, curTick);
		}
	}

	private static void wakeDeferred(@NotNull FlatParserDfaTable.DecisionSlot slot) {
		synchronized (slot) {
			int curTick = slot.edgeTick;
			if (slot.buildState == STATE_DEFERRED && curTick != slot.observedEdgeTick) {
				slot.buildState = STATE_WARMING;
				slot.observedEdgeTick = curTick;
				slot.warmHits = 1;
			}
		}
	}

	/**
	 * Records an {@link FlatParserDfaTable#EDGE_MISS} fallback, invalidating
	 * the stale flat table after {@link #MISS_REBUILD_THRESHOLD} misses so it
	 * can re-pass quiescence and rebuild (capped at {@link #MAX_REBUILDS} per
	 * {@link DFA#clear()} cycle). Never invoked for {@code EDGE_BAIL}.
	 */
	static void onFlatMiss(@NotNull ATN atn, @NotNull DFA dfa, @NotNull FlatParserDfaTable expected) {
		AtnOptRegistry reg = atn.optRegistry;
		FlatParserDfaTable.FlatParserState st = reg != null ? reg.flatParserState : null;
		FlatParserDfaTable.DecisionSlot slot = st != null ? st.getSlot(dfa.decision) : null;
		if (slot == null) return;
		int misses = slot.missCount + 1;
		slot.missCount = misses;
		if (misses >= MISS_REBUILD_THRESHOLD) invalidateOnMiss(reg, slot, dfa.decision, expected);
	}

	private static void invalidateOnMiss(@NotNull AtnOptRegistry reg,
										 @NotNull FlatParserDfaTable.DecisionSlot slot,
										 int d, @NotNull FlatParserDfaTable expected) {
		synchronized (slot) {
			if (reg.getFlatParserDfa(d) != expected) return;
			slot.missCount = 0;
			slot.warmHits = 0;
			slot.observedEdgeTick = slot.edgeTick;
			int rc = slot.rebuildCount + 1;
			slot.rebuildCount = rc;
			if (rc >= MAX_REBUILDS) {
				slot.buildState = STATE_DISABLED;
				reg.publishFlatTable(d, FlatParserDfaTable.SKIP);
			}
			else {
				reg.publishFlatTable(d, null);
			}
		}
	}

	private static void tryBuildAndPublish(@NotNull AtnOptRegistry reg,
										   @NotNull FlatParserDfaTable.DecisionSlot slot,
										   @NotNull DFA dfa, int d, int expectedTick) {
		final int myGen;
		final int epoch;
		synchronized (slot) {
			if (reg.getFlatParserDfa(d) != null || slot.buildState != STATE_WARMING
				|| slot.edgeTick != expectedTick || !reg.isCurrent()) {
				return;
			}
			myGen = slot.clearGen;
			epoch = dfa.getClearEpoch();
			slot.buildState = STATE_BUILDING;
		}
		DFAState s0 = dfa.s0.get();
		FlatParserDfaTable built = null;
		try {
			if (s0 != null && !s0.isAcceptState() && !dfa.isPrecedenceDfa()) {
				built = build(reg.atn, dfa, s0);
			}
		}
		finally {
			synchronized (slot) {
				if (slot.clearGen != myGen || slot.buildState != STATE_BUILDING) return;
				slot.warmHits = 0;
				if (built != null && dfa.getClearEpoch() == epoch && dfa.s0.get() == s0
					&& reg.isCurrent() && slot.edgeTick == expectedTick) {
					slot.missCount = 0;
					reg.publishFlatTable(d, built);
					slot.buildState = STATE_WARMING;
					if (dfa.getClearEpoch() != epoch || !reg.isCurrent()) reg.compareAndClearFlatTable(d, built);
				}
				else if (built == null && dfa.getClearEpoch() == epoch && slot.edgeTick == expectedTick) {
					slot.observedEdgeTick = expectedTick;
					slot.buildState = STATE_DEFERRED;
					reg.publishFlatTable(d, FlatParserDfaTable.SKIP);
				}
				else {
					slot.buildState = STATE_WARMING;
				}
			}
		}
	}

	/**
	 * Compiles a deeply immutable {@link FlatParserDfaTable} from the live
	 * non-precedence parser {@link DFA} rooted at {@code s0}, or returns
	 * {@code null} if {@code numNonTerminal < MIN_FLAT_STATES},
	 * {@code maxTokenType} exceeds {@link #MAX_SUPPORTED_TOKEN_TYPE}, or
	 * column equivalence compression exceeds {@link #MAX_CLASSES}.
	 */
	@Nullable
	static FlatParserDfaTable build(@NotNull ATN atn, @NotNull DFA dfa, @NotNull DFAState s0) {
		return build(atn, dfa, s0, MIN_FLAT_STATES);
	}

	@Nullable
	static FlatParserDfaTable build(@NotNull ATN atn, @NotNull DFA dfa, @NotNull DFAState s0, int minNonTerm) {
		final int maxTok = atn.maxTokenType;
		if (dfa.isPrecedenceDfa() || s0.isAcceptState() || maxTok < 0 || maxTok > MAX_SUPPORTED_TOKEN_TYPE) return null;
		final int alphaLen = maxTok + 2; // [-1..maxTok] shifted by +1

		// 1. Bounded BFS over reachable non-terminal states with dynamically sized scratch (ID 1 = s0, max 512).
		final IdentityHashMap<DFAState, Integer> stateToId = new IdentityHashMap<DFAState, Integer>(16);
		DFAState[] nonTerms = new DFAState[16];
		int[] edgeBounds = new int[17];
		final EdgeCollector edges = new EdgeCollector();
		stateToId.put(s0, Integer.valueOf(1));
		nonTerms[1] = s0;
		int numNonTerm = 1;
		for (int q = 1; q <= numNonTerm; q++) {
			int start = edges.count;
			edgeBounds[q] = start;
			nonTerms[q].forEachEdge(Token.EOF, maxTok, edges);
			int end = edges.count;
			edgeBounds[q + 1] = end;
			DFAState[] targets = edges.targets;
			for (int e = start; e < end; e++) {
				DFAState target = targets[e];
				if (target != ATNSimulator.ERROR && !target.isAcceptState()
					&& !stateToId.containsKey(target) && numNonTerm < MAX_FLAT_STATES) {
					int id = ++numNonTerm;
					if (id >= nonTerms.length) {
						int nextLen = Math.min(MAX_FLAT_STATES + 1, nonTerms.length << 1);
						nonTerms = Arrays.copyOf(nonTerms, nextLen);
						edgeBounds = Arrays.copyOf(edgeBounds, nextLen + 1);
					}
					stateToId.put(target, Integer.valueOf(id));
					nonTerms[id] = target;
				}
			}
		}
		if (numNonTerm < minNonTerm) return null;

		// 2. O(E log E) sparse partition refinement over columns [0..alphaLen-1] into <= 256 equivalence classes.
		final int[] edgeSyms = edges.syms;
		final DFAState[] edgeTargets = edges.targets;
		final int[] colClass = new int[alphaLen];
		int[] classSize = new int[16];
		classSize[0] = alphaLen;
		int numClasses = 1;
		long[] sortBuf = new long[32];
		for (int st = 1; st <= numNonTerm; st++) {
			int start = edgeBounds[st], end = edgeBounds[st + 1];
			if (start == end) continue;
			int m = 0;
			for (int e = start; e < end; e++) {
				short enc = encodeTarget(edgeTargets[e], stateToId);
				if (enc == FlatParserDfaTable.EDGE_MISS) continue;
				int col = edgeSyms[e] + 1;
				if (m == sortBuf.length) sortBuf = Arrays.copyOf(sortBuf, m << 1);
				sortBuf[m++] = (((long) colClass[col]) << 48) | (((long) (enc & 0xFFFF)) << 32) | (col & 0xFFFFL);
			}
			if (m == 0) continue;
			Arrays.sort(sortBuf, 0, m);
			if (numClasses + m > classSize.length && classSize.length < MAX_CLASSES) {
				classSize = Arrays.copyOf(classSize, Math.min(MAX_CLASSES, Math.max(classSize.length << 1, numClasses + m)));
			}
			numClasses = refineClasses(sortBuf, m, colClass, classSize, numClasses);
			if (numClasses < 0) return null;
		}

		// 3. Emit immutable tokenClass[], startTrans[], and flat trans[].
		final byte[] tokenClass = new byte[alphaLen];
		for (int c = 0; c < alphaLen; c++) tokenClass[c] = (byte) colClass[c];
		int classShift = 0;
		while ((1 << classShift) < numClasses) classShift++;
		boolean hasSllConflicts = false;
		final short[] startTrans = new short[alphaLen];
		for (int e = edgeBounds[1], end = edgeBounds[2]; e < end; e++) {
			short enc = encodeTarget(edgeTargets[e], stateToId);
			if (enc < -FlatParserDfaTable.SLL_CONFLICT_BIAS) hasSllConflicts = true;
			startTrans[edgeSyms[e] + 1] = enc;
		}
		final short[] trans = new short[(numNonTerm + 1) << classShift];
		for (int st = 1; st <= numNonTerm; st++) {
			int rowBase = st << classShift;
			for (int e = edgeBounds[st], end = edgeBounds[st + 1]; e < end; e++) {
				short enc = encodeTarget(edgeTargets[e], stateToId);
				if (enc < -FlatParserDfaTable.SLL_CONFLICT_BIAS) hasSllConflicts = true;
				if (enc != FlatParserDfaTable.EDGE_MISS) trans[rowBase | (tokenClass[edgeSyms[e] + 1] & 0xFF)] = enc;
			}
		}
		return new FlatParserDfaTable(tokenClass, startTrans, trans, classShift, numNonTerm, numClasses, hasSllConflicts);
	}

	private static int refineClasses(long[] sortBuf, int m, int[] colClass, int[] classSize, int numClasses) {
		for (int i = 0; i < m; ) {
			int oldClass = (int) (sortBuf[i] >>> 48);
			int runEnd = i + 1;
			while (runEnd < m && (int) (sortBuf[runEnd] >>> 48) == oldClass) runEnd++;
			boolean allTouched = (runEnd - i) == classSize[oldClass];
			for (int sub = i; sub < runEnd; ) {
				long keyPrefix = sortBuf[sub] >>> 32;
				int subEnd = sub + 1;
				while (subEnd < runEnd && (sortBuf[subEnd] >>> 32) == keyPrefix) subEnd++;
				int subLen = subEnd - sub;
				if (allTouched && sub == i) classSize[oldClass] = subLen;
				else {
					if (numClasses >= MAX_CLASSES) return -1;
					int newClass = numClasses++;
					classSize[newClass] = subLen;
					if (!allTouched) classSize[oldClass] -= subLen;
					for (int k = sub; k < subEnd; k++) colClass[(int) (sortBuf[k] & 0xFFFFL)] = newClass;
				}
				sub = subEnd;
			}
			i = runEnd;
		}
		return numClasses;
	}

	private static short encodeTarget(@Nullable DFAState target, @NotNull IdentityHashMap<DFAState, Integer> stateToId) {
		if (target == null) return FlatParserDfaTable.EDGE_MISS;
		if (target == ATNSimulator.ERROR) return FlatParserDfaTable.EDGE_BAIL;
		if (!target.isAcceptState()) {
			Integer id = stateToId.get(target);
			return id != null ? (short) id.intValue() : FlatParserDfaTable.EDGE_BAIL;
		}
		if (target.predicates != null) return FlatParserDfaTable.EDGE_BAIL;
		int unconf = target.getUnconflictedPrediction();
		if (unconf > 0) return unconf <= FlatParserDfaTable.MAX_DIRECT_ALT ? (short) (-(unconf + 1)) : FlatParserDfaTable.EDGE_BAIL;
		int pred = target.getPrediction();
		if (pred <= 0 || pred > FlatParserDfaTable.MAX_DIRECT_ALT) return FlatParserDfaTable.EDGE_BAIL;
		return target.isLocalExactConflict() ? (short) (-(pred + 1)) : (short) (-(pred + FlatParserDfaTable.SLL_CONFLICT_BIAS));
	}
}
