/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * Mutable cold-path warmup, edge-version, build/invalidation, and miss-tracking
 * state isolated off {@link DFA} and {@link FlatLexerTable} cache line 0.
 *
 * <p>Allocated exclusively for lexer-mode {@link DFA} instances ({@code null} on
 * all parser DFAs) so parser DFAs pay zero heap overhead and warm steady-state
 * flat-lexer readers never experience cross-core MESI cache-line invalidation
 * from concurrent warmup or miss writes.</p>
 *
 * <p>Uses lock-free O(1) {@link DFA#stateCount()} warmup probing with
 * state-proportional base thresholds
 * ({@code max(512, min(clampedStates << 4, 2048))}), bounded rebuild backoff
 * ({@code << min(rebuilds, 2)}, capped at {@value #MAX_WARMUP_THRESHOLD}), and
 * post-{@link DFA#clear()} backoff ({@code << min(clearEpoch, 3)}, capped at
 * {@value #MAX_POST_CLEAR_WARMUP_THRESHOLD}) packed into
 * {@link #missesAndRebuilds} ({@code 0 B} JOL growth: {@code 32 B} COOPS /
 * {@code 40 B} non-COOPS), deferring {@code dfa.states.size()} strictly to
 * post-threshold invalidation checks and keeping saturated misses zero-write
 * and zero-lock.</p>
 */
final class FlatLexerState {

	/** Minimum consecutive stable tokens before building a {@link FlatLexerTable}. */
	static final int FLAT_LEXER_STABLE_TOKENS = 512;

	/** Maximum per-probe warmup credit preventing a single large {@code fill()} from firing mid-build. */
	static final int MAX_WARMUP_CREDIT_PER_PROBE = 256;

	/** Maximum warmup threshold after rebuild backoff, avoiding permanent post-clear starvation. */
	static final int MAX_WARMUP_THRESHOLD = 8192;

	/** Maximum warmup threshold under repeated {@link DFA#clear()} cold-build churn. */
	static final int MAX_POST_CLEAR_WARMUP_THRESHOLD = 32768;

	private static final int MISSES_MASK = 0xFFFF;
	private static final int REBUILD_SHIFT = 16;
	private static final int MAX_REBUILD_BACKOFF_SHIFT = 2;
	private static final int MAX_CLEAR_BACKOFF_SHIFT = 3;
	private static final int MAX_MISS_BACKOFF_SHIFT = 3;

	private static final AtomicIntegerFieldUpdater<FlatLexerState> EDGE_TICK_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(FlatLexerState.class, "edgeTick");

	private static final AtomicIntegerFieldUpdater<FlatLexerState> MISSES_AND_REBUILDS_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(FlatLexerState.class, "missesAndRebuilds");

	/**
	 * Strictly monotonic counter of cold ASCII edge insertions into this lexer
	 * mode {@link DFA}. Never reset on {@link DFA#clear()} so snapshot
	 * comparisons remain free of ABA wrap races.
	 */
	volatile int edgeTick;

	/** Last observed {@link DFA} state count during warmup stability probing. */
	int lastStateCount;

	/** Last observed {@link #edgeTick} during warmup stability probing. */
	int lastEdgeTick;

	/** Accumulated stable token count across consecutive zero-growth probes. */
	int stableTokens;

	/**
	 * Atomically updated bit-packed {@code (rebuildCount << 16) | (misses & 0xFFFF)}
	 * retaining exact {@code 32 B} COOPS / {@code 40 B} non-COOPS layout.
	 */
	volatile int missesAndRebuilds;

	void noteAsciiEdge() {
		EDGE_TICK_UPDATER.incrementAndGet(this);
	}

	synchronized void resetForClear() {
		lastStateCount = 0;
		lastEdgeTick = 0;
		stableTokens = 0;
		missesAndRebuilds = 0;
	}

	void resetAfterInvalidate(int curStates) {
		synchronized (this) {
			lastStateCount = curStates;
			lastEdgeTick = edgeTick;
			stableTokens = 0;
		}
		for (;;) {
			int packed = missesAndRebuilds;
			int rebuilds = packed >>> REBUILD_SHIFT;
			int nextRebuilds = rebuilds < MISSES_MASK ? rebuilds + 1 : MISSES_MASK;
			if (MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, nextRebuilds << REBUILD_SHIFT)) {
				return;
			}
		}
	}

	void invalidateIfSame(@NotNull DFA dfa, @NotNull FlatLexerTable expected) {
		if (dfa.casFlatLexer(expected, null)) {
			resetAfterInvalidate(dfa.stateCount());
		}
	}

	boolean advanceStability(int curStates, int tokensHint) {
		return advanceStability(curStates, tokensHint, 0);
	}

	boolean advanceStability(int curStates, int tokensHint, int clearEpoch) {
		if (curStates <= 1) {
			return false;
		}
		synchronized (this) {
			int tick = edgeTick;
			if (curStates != lastStateCount || tick != lastEdgeTick) {
				lastStateCount = curStates;
				lastEdgeTick = tick;
				stableTokens = 0;
				return false;
			}
			int credit = tokensHint <= 0 ? 1 : Math.min(tokensHint, MAX_WARMUP_CREDIT_PER_PROBE);
			int next = stableTokens + credit;
			int rebuilds = missesAndRebuilds >>> REBUILD_SHIFT;
			int shift = Math.min(rebuilds, MAX_REBUILD_BACKOFF_SHIFT);
			int clampedStates = Math.min(curStates, FlatLexerTable.MAX_FLAT_STATES);
			int clampedTick = Math.min(Math.max(tick, 0), 4096);
			int tickThreshold = clampedTick > 128
				? Math.min(clampedTick << 5, 40960)
				: (clampedTick << 3);
			int baseThreshold = Math.max(FLAT_LEXER_STABLE_TOKENS,
				Math.max(Math.min(clampedStates << 4, 20480), tickThreshold));
			int threshold;
			if (clearEpoch > 0) {
				int clearShift = Math.min(clearEpoch, MAX_CLEAR_BACKOFF_SHIFT);
				threshold = Math.min(Math.max(4096, baseThreshold << shift) << clearShift, MAX_POST_CLEAR_WARMUP_THRESHOLD);
			}
			else {
				threshold = Math.min(baseThreshold << shift, 40960);
			}
			if (next < threshold) {
				stableTokens = next;
				return false;
			}
			stableTokens = 0;
			return true;
		}
	}

	boolean recordMissAndShouldInvalidate(@NotNull DFA dfa, int buildStateCount, int buildEdgeTick) {
		for (;;) {
			int packed = missesAndRebuilds;
			int cur = packed & MISSES_MASK;
			int rebuilds = packed >>> REBUILD_SHIFT;
			int missThreshold = FlatLexerTable.REBUILD_MISS_THRESHOLD << Math.min(rebuilds, MAX_MISS_BACKOFF_SHIFT);
			if (cur + 1 < missThreshold) {
				int next = (rebuilds << REBUILD_SHIFT) | (cur + 1);
				if (MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, next)) {
					return false;
				}
				continue;
			}
			if (dfa.states.size() > buildStateCount || edgeTick != buildEdgeTick) {
				MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, rebuilds << REBUILD_SHIFT);
				return true;
			}
			if (cur != missThreshold) {
				int sat = (rebuilds << REBUILD_SHIFT) | missThreshold;
				if (!MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, sat)) {
					continue;
				}
			}
			return false;
		}
	}

	@Nullable
	FlatLexerTable tryWarmupAndBuild(@NotNull DFA dfa, @NotNull DFAState ds0, int requested) {
		return advanceStability(dfa.stateCount(), requested, dfa.getClearEpoch())
			? buildAndPublish(dfa, ds0)
			: null;
	}

	@Nullable
	FlatLexerTable buildAndPublish(@NotNull DFA dfa, @NotNull DFAState ds0) {
		int epoch = dfa.getClearEpoch();
		FlatLexerTable existing = dfa.rawFlatLexer();
		if (existing != null && existing.buildEpoch == epoch) {
			if (existing.startState == ds0) {
				return existing;
			}
			if (existing.startState == null) {
				return null;
			}
		}
		FlatLexerTable marker = FlatLexerTable.newBuildingMarker(epoch);
		if (!dfa.casFlatLexer(existing, marker)) {
			FlatLexerTable cur = dfa.rawFlatLexer();
			return (cur != null && cur.startState == ds0 && cur.buildEpoch == dfa.getClearEpoch()) ? cur : null;
		}
		boolean published = false;
		try {
			int startEdgeTick = edgeTick;
			FlatLexerTable built = FlatLexerTableBuilder.build(dfa, ds0, epoch, startEdgeTick);
			if (built != null && dfa.getClearEpoch() == epoch && dfa.s0.get() == ds0) {
				published = dfa.casFlatLexer(marker, built);
				if (published) {
					return built;
				}
			}
			return null;
		}
		finally {
			if (!published) {
				dfa.casFlatLexer(marker, null);
			}
		}
	}

	void recordMiss(@NotNull DFA dfa, @NotNull FlatLexerTable expected) {
		int packed = missesAndRebuilds;
		int cur = packed & MISSES_MASK;
		int rebuilds = packed >>> REBUILD_SHIFT;
		int missThreshold = FlatLexerTable.REBUILD_MISS_THRESHOLD << Math.min(rebuilds, MAX_MISS_BACKOFF_SHIFT);
		if (cur >= missThreshold && edgeTick == expected.buildEdgeTick
				&& dfa.stateCount() <= expected.buildStateCount) {
			return;
		}
		recordMissSlow(dfa, expected);
	}

	private void recordMissSlow(@NotNull DFA dfa, @NotNull FlatLexerTable expected) {
		if (recordMissAndShouldInvalidate(dfa, expected.buildStateCount, expected.buildEdgeTick)) {
			invalidateIfSame(dfa, expected);
		}
	}
}
