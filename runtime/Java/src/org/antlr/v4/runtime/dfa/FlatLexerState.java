/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/**
 * Mutable cold-path warmup, edge-version, and miss-tracking state isolated off
 * {@link DFA} and {@link FlatLexerTable} cache line 0.
 *
 * <p>Allocated exclusively for lexer-mode {@link DFA} instances ({@code null} on
 * all parser DFAs) so parser DFAs pay zero heap overhead and warm steady-state
 * flat-lexer readers never experience cross-core MESI cache-line invalidation
 * from concurrent warmup or miss writes.</p>
 */
final class FlatLexerState {

	/** Minimum consecutive stable tokens before building a {@link FlatLexerTable}. */
	static final int FLAT_LEXER_STABLE_TOKENS = 512;

	/** Maximum per-probe warmup credit preventing a single large {@code fill()} from firing mid-build. */
	static final int MAX_WARMUP_CREDIT_PER_PROBE = 256;

	private static final AtomicIntegerFieldUpdater<FlatLexerState> EDGE_TICK_UPDATER =
		AtomicIntegerFieldUpdater.newUpdater(FlatLexerState.class, "edgeTick");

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

	/** Best-effort miss counter against the active {@link FlatLexerTable}. */
	int misses;

	void noteAsciiEdge() {
		EDGE_TICK_UPDATER.incrementAndGet(this);
	}

	void resetForClear() {
		lastStateCount = 0;
		lastEdgeTick = 0;
		stableTokens = 0;
		misses = 0;
	}

	void resetAfterInvalidate(int curStates) {
		lastStateCount = curStates;
		lastEdgeTick = edgeTick;
		stableTokens = 0;
		misses = 0;
	}

	boolean advanceStability(int curStates, int tokensHint) {
		int tick = edgeTick;
		if (curStates <= 1 || curStates != lastStateCount || tick != lastEdgeTick) {
			lastStateCount = curStates;
			lastEdgeTick = tick;
			stableTokens = 0;
			return false;
		}
		int credit = tokensHint <= 0 ? 1 : Math.min(tokensHint, MAX_WARMUP_CREDIT_PER_PROBE);
		int next = stableTokens + credit;
		if (next < FLAT_LEXER_STABLE_TOKENS) {
			stableTokens = next;
			return false;
		}
		stableTokens = 0;
		return true;
	}

	boolean recordMissAndShouldInvalidate(@NotNull DFA dfa, int buildStateCount, int buildEdgeTick) {
		int cur = misses;
		if (cur + 1 < FlatLexerTable.REBUILD_MISS_THRESHOLD) {
			misses = cur + 1;
			return false;
		}
		if (dfa.states.size() > buildStateCount || edgeTick != buildEdgeTick) {
			misses = 0;
			return true;
		}
		if (cur != FlatLexerTable.REBUILD_MISS_THRESHOLD) {
			misses = FlatLexerTable.REBUILD_MISS_THRESHOLD;
		}
		return false;
	}
}
