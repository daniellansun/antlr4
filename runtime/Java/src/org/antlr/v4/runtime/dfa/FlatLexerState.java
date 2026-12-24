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
 * Leading 128-byte padding superclass isolating {@link FlatLexerStateFields}
 * from preceding TLAB neighbors allocated inside {@link DFA}'s constructor
 * ({@code DFA.s0}, {@code s0full}, {@code nextStateNumber}). Uses 32
 * {@code int} fields (128 B) rather than {@code long}s so there is zero
 * 4-byte alignment gap after an 8 B/12 B/16 B header that JDK 15+
 * {@code FieldLayoutBuilder} could backfill with subclass fields.
 */
abstract class FlatLexerStateLhsPad {
	@SuppressWarnings("unused")
	int p00, p01, p02, p03, p04, p05, p06, p07,
		p08, p09, p10, p11, p12, p13, p14, p15,
		p16, p17, p18, p19, p20, p21, p22, p23,
		p24, p25, p26, p27, p28, p29, p30, p31;
}

/**
 * Superclass holding {@link FlatLexerState}'s five mutable warmup, tick, and
 * miss-tracking fields between the 128-byte LHS and RHS padding layers.
 * Kept package-private so {@link AtomicIntegerFieldUpdater} resolves
 * {@link #edgeTick} and {@link #missesAndRebuilds} directly without reflection
 * failures or synthetic access bridges.
 */
abstract class FlatLexerStateFields extends FlatLexerStateLhsPad {

	/**
	 * Strictly monotonic counter of cold ASCII edge insertions into this lexer
	 * mode {@link DFA} while flat-table probing or a built table is active.
	 * Never reset on {@link DFA#clear()} so snapshot comparisons remain free of
	 * ABA wrap races.
	 */
	volatile int edgeTick;

	/** Snapshot of {@link #edgeTick} at the start of the current clear epoch. */
	int epochStartEdgeTick;

	/** Last observed {@link #edgeTick} during warmup stability probing. */
	int lastEdgeTick;

	/**
	 * Bit-packed {@code (stableTokens << 14) | (clampedLastStateCount & 0x3FFF)}
	 * updated exclusively under {@code synchronized (this)}.
	 */
	int stateAndStable;

	/**
	 * Atomically updated bit-packed
	 * {@code PROBE_ACTIVE_FLAG | ((rebuildCount & 0x7FFF) << 16) | (misses & 0xFFFF)}.
	 * Sign bit {@code < 0} arms {@link FlatLexerState#noteAsciiEdge()} once batch
	 * flat-table probing or building starts in the current clear epoch.
	 */
	volatile int missesAndRebuilds;
}

/**
 * Mutable cold-path warmup, edge-version, build/invalidation, and miss-tracking
 * state isolated off {@link DFA} and {@link FlatLexerTable} cache line 0.
 *
 * <p>Allocated exclusively for lexer-mode {@link DFA} instances ({@code null} on
 * all parser DFAs) so parser DFAs pay zero heap overhead and warm steady-state
 * flat-lexer readers never experience cross-core MESI cache-line invalidation
 * from concurrent warmup or miss writes. Surrounded by 128-byte LHS and RHS
 * inheritance padding ({@code 0/16} 128-byte cache-line overlap with preceding
 * and following heap objects under COOPS, Non-COOPS, and JDK 25 compact object
 * headers).</p>
 *
 * <p>Uses lock-free O(1) {@link DFA#stateCount()} warmup probing with
 * state- and epoch-edge-proportional base thresholds
 * ({@code max(512, min(clampedStates << 4, 20480), tickThreshold)}), bounded
 * rebuild backoff ({@code << min(rebuilds, 2)}, capped at
 * {@value #MAX_WARMUP_THRESHOLD}), and post-{@link DFA#clear()} backoff
 * ({@code << min(clearEpoch, 3)}, capped at
 * {@value #MAX_POST_CLEAR_WARMUP_THRESHOLD}) packed into
 * {@link #missesAndRebuilds} and {@link #stateAndStable}. Bit 31 of
 * {@link #missesAndRebuilds} ({@code PROBE_ACTIVE_FLAG}) gates
 * {@link #noteAsciiEdge()} so streaming parsers that never invoke flat batch
 * probing incur zero atomic {@code lock xadd} traffic on cold DFA builds.</p>
 */
final class FlatLexerState extends FlatLexerStateFields {

	/** Minimum consecutive stable tokens before building a {@link FlatLexerTable}. */
	static final int FLAT_LEXER_STABLE_TOKENS = 512;

	/** Maximum per-probe warmup credit preventing a single large {@code fill()} from firing mid-build. */
	static final int MAX_WARMUP_CREDIT_PER_PROBE = 256;

	/** Maximum warmup threshold on initial epoch ({@code clearEpoch == 0}). */
	static final int MAX_WARMUP_THRESHOLD = 32768;

	/** Maximum warmup threshold under repeated {@link DFA#clear()} or rebuild churn ({@code >= MAX_WARMUP_THRESHOLD}). */
	static final int MAX_POST_CLEAR_WARMUP_THRESHOLD = 32768;

	private static final int PROBE_ACTIVE_FLAG = 1 << 31;
	private static final int MISSES_MASK = 0xFFFF;
	private static final int REBUILD_SHIFT = 16;
	private static final int REBUILD_MASK = 0x7FFF;
	private static final int STATE_MASK = 0x3FFF;
	private static final int STABLE_SHIFT = 14;
	private static final int MAX_REBUILD_BACKOFF_SHIFT = 2;
	private static final int MAX_CLEAR_BACKOFF_SHIFT = 3;
	private static final int MAX_MISS_BACKOFF_SHIFT = 3;
	private static final int MAX_STATE_BASE_THRESHOLD = 20480;

	private static final AtomicIntegerFieldUpdater<FlatLexerStateFields> EDGE_TICK_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(FlatLexerStateFields.class, "edgeTick");

	private static final AtomicIntegerFieldUpdater<FlatLexerStateFields> MISSES_AND_REBUILDS_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(FlatLexerStateFields.class, "missesAndRebuilds");

	/** Trailing 128-byte padding isolating {@link FlatLexerStateFields} from following heap objects. */
	@SuppressWarnings("unused")
	int q00, q01, q02, q03, q04, q05, q06, q07,
		q08, q09, q10, q11, q12, q13, q14, q15,
		q16, q17, q18, q19, q20, q21, q22, q23,
		q24, q25, q26, q27, q28, q29, q30, q31;

	void noteAsciiEdge() {
		if (missesAndRebuilds < 0) {
			EDGE_TICK_UPDATER.incrementAndGet(this);
		}
	}

	/**
	 * Arms {@link #PROBE_ACTIVE_FLAG} under monitor exclusion against
	 * {@link #resetForClear()} when a batch lexer encounters an uninitialized
	 * {@code ds0 == null}, ensuring initial cold ASCII edges are counted in
	 * {@link #edgeTick} rather than silently dropped.
	 */
	synchronized void armProbing() {
		activateProbing();
	}

	private void activateProbing() {
		if (missesAndRebuilds < 0) {
			return;
		}
		for (;;) {
			int packed = missesAndRebuilds;
			if (packed < 0 || MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, packed | PROBE_ACTIVE_FLAG)) {
				return;
			}
		}
	}

	synchronized void resetForClear() {
		int tick = edgeTick;
		epochStartEdgeTick = tick;
		lastEdgeTick = tick;
		stateAndStable = 0;
		missesAndRebuilds = 0;
	}

	void resetAfterInvalidate(int curStates) {
		int clamped = curStates > STATE_MASK ? STATE_MASK : Math.max(curStates, 0);
		synchronized (this) {
			stateAndStable = clamped;
			lastEdgeTick = edgeTick;
			for (;;) {
				int packed = missesAndRebuilds;
				int rebuilds = (packed >>> REBUILD_SHIFT) & REBUILD_MASK;
				int nextRebuilds = rebuilds < REBUILD_MASK ? rebuilds + 1 : REBUILD_MASK;
				int updated = PROBE_ACTIVE_FLAG | (nextRebuilds << REBUILD_SHIFT);
				if (MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, updated)) {
					return;
				}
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
		int stateKey = curStates > STATE_MASK ? STATE_MASK : curStates;
		synchronized (this) {
			activateProbing();
			int tick = edgeTick;
			int packedState = stateAndStable;
			int prevStates = packedState & STATE_MASK;
			if (stateKey != prevStates || tick != lastEdgeTick) {
				stateAndStable = stateKey;
				lastEdgeTick = tick;
				return false;
			}
			int credit = tokensHint <= 0 ? 1 : Math.min(tokensHint, MAX_WARMUP_CREDIT_PER_PROBE);
			int next = (packedState >>> STABLE_SHIFT) + credit;
			int rebuilds = (missesAndRebuilds >>> REBUILD_SHIFT) & REBUILD_MASK;
			int shift = Math.min(rebuilds, MAX_REBUILD_BACKOFF_SHIFT);
			int clampedStates = Math.min(curStates, FlatLexerTable.MAX_FLAT_STATES);
			int epochEdges = Math.max(tick - epochStartEdgeTick, 0);
			int clampedTick = Math.min(epochEdges, 4096);
			int tickThreshold = clampedTick > 128
				? Math.min(clampedTick << 5, MAX_WARMUP_THRESHOLD)
				: (clampedTick << 3);
			int stateThreshold = Math.min(clampedStates << 4, MAX_STATE_BASE_THRESHOLD);
			int baseThreshold = Math.max(FLAT_LEXER_STABLE_TOKENS, Math.max(stateThreshold, tickThreshold));
			int threshold;
			if (clearEpoch > 0) {
				int clearShift = Math.min(clearEpoch, MAX_CLEAR_BACKOFF_SHIFT);
				threshold = Math.min(Math.max(4096, baseThreshold << shift) << clearShift, MAX_POST_CLEAR_WARMUP_THRESHOLD);
			}
			else {
				int epoch0Cap = shift == 0 ? MAX_WARMUP_THRESHOLD : MAX_POST_CLEAR_WARMUP_THRESHOLD;
				threshold = Math.min(baseThreshold << shift, epoch0Cap);
			}
			if (next < threshold) {
				stateAndStable = (next << STABLE_SHIFT) | stateKey;
				return false;
			}
			stateAndStable = stateKey;
			return true;
		}
	}

	boolean recordMissAndShouldInvalidate(@NotNull DFA dfa, int buildStateCount, int buildEdgeTick) {
		for (;;) {
			int packed = missesAndRebuilds;
			int cur = packed & MISSES_MASK;
			int rebuilds = (packed >>> REBUILD_SHIFT) & REBUILD_MASK;
			int activeBit = packed & PROBE_ACTIVE_FLAG;
			int missThreshold = FlatLexerTable.REBUILD_MISS_THRESHOLD << Math.min(rebuilds, MAX_MISS_BACKOFF_SHIFT);
			if (cur + 1 < missThreshold) {
				int next = activeBit | (rebuilds << REBUILD_SHIFT) | (cur + 1);
				if (MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, next)) {
					return false;
				}
				continue;
			}
			if (dfa.stateCount() > buildStateCount || edgeTick != buildEdgeTick) {
				MISSES_AND_REBUILDS_UPDATER.compareAndSet(this, packed, activeBit | (rebuilds << REBUILD_SHIFT));
				return true;
			}
			if (cur != missThreshold) {
				int sat = activeBit | (rebuilds << REBUILD_SHIFT) | missThreshold;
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
			int startEdgeTick;
			synchronized (this) {
				if (dfa.getClearEpoch() != epoch) {
					return null;
				}
				activateProbing();
				startEdgeTick = edgeTick;
			}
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
		int rebuilds = (packed >>> REBUILD_SHIFT) & REBUILD_MASK;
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
