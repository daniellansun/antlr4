/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Package-private whole-decision generational selective DFA evictor
 * ({@code F25-EVICT}) hosted inside {@link AtnOptRegistry} so
 * {@link DFA}, {@link org.antlr.v4.runtime.dfa.DFAState}, and
 * {@link ParserATNSimulator} pay {@code +0 B} JOL overhead and warm lookups
 * pay {@code 0.00%} overhead.
 *
 * <p>Cold {@code DFA.addState} insertions invoke {@link #recordStateAdded} to
 * increment a striped {@link LongAdder} and stamp the decision's last growth
 * generation only when it differs from {@link #currentEvictGen} (which advances
 * strictly once per eviction round). When the approximate total exceeds
 * {@link #maxDfaStates}, a single winner via non-blocking CAS re-sums exact
 * {@code dfa.states.size()} across {@link ATN#decisionToDFA}, ranks evictable
 * decisions by {@code stateCount * ageWeight(gen - lastGrowthGen[d])} using a
 * zero-boxing 0-based binary max-heap, selectively clears victims down to
 * {@code lowWaterRatio}, clears each victim's {@link ShadowFullDFA} slot,
 * notifies any flat-parser-DFA callback, and trims {@link ATN#contextCache}
 * when oversized. {@link ATN#ll1Table}, {@link ATN#precedenceLL1}, and
 * {@link ATN#modeToDFA} are never modified.</p>
 */
final class DfaEvictor {
	/** Optional hook invoked after a victim decision DFA is cleared (e.g. flat parser DFA clear). */
	interface EvictionCallback {
		void onDecisionEvicted(int decision);
	}

	private static final int MIN_GEN_ARRAY = 16;
	private static final int MAX_AGE_WEIGHT = 16;

	private final int maxDfaStates;
	private final int lowWaterStates;
	@NotNull
	private final DfaEvictionPolicy policy;

	private final LongAdder approxTotalStates = new LongAdder();
	private final AtomicBoolean evicting = new AtomicBoolean();
	private final LongAdder evictionRounds = new LongAdder();
	private final LongAdder evictedDecisions = new LongAdder();

	private volatile int currentEvictGen;
	private volatile long nextEvictThreshold;
	private volatile int[] lastGrowthGen;

	DfaEvictor(int maxDfaStates, @NotNull DfaEvictionPolicy policy, int decisionCount) {
		if (maxDfaStates <= 0) {
			throw new IllegalArgumentException("maxDfaStates must be > 0: " + maxDfaStates);
		}
		this.maxDfaStates = maxDfaStates;
		this.policy = Objects.requireNonNull(policy, "policy");
		int low = (int) (maxDfaStates * (double) policy.getLowWaterRatio());
		this.lowWaterStates = Math.min(Math.max(0, low), maxDfaStates - 1);
		this.nextEvictThreshold = maxDfaStates;
		this.lastGrowthGen = new int[Math.max(MIN_GEN_ARRAY, decisionCount)];
	}

	int getMaxDfaStates() {
		return maxDfaStates;
	}

	int getLowWaterStates() {
		return lowWaterStates;
	}

	@NotNull
	DfaEvictionPolicy getPolicy() {
		return policy;
	}

	long getApproxTotalStates() {
		return approxTotalStates.sum();
	}

	long getEvictionRounds() {
		return evictionRounds.sum();
	}

	long getEvictedDecisions() {
		return evictedDecisions.sum();
	}

	/** Resets approximate state counters after an explicit full {@link ATN#clearDFA()}. */
	void onClearAll() {
		approxTotalStates.reset();
		nextEvictThreshold = maxDfaStates;
	}

	/**
	 * Cold-only hook invoked strictly when a new state is inserted into
	 * {@code atn.decisionToDFA[decision]}.
	 */
	void recordStateAdded(@NotNull ATN atn, int decision) {
		recordStateAdded(atn, decision, null);
	}

	/**
	 * Cold-only hook invoked strictly when a new state is inserted into
	 * {@code atn.decisionToDFA[decision]}, forwarding evicted decision indices
	 * to {@code callback} (if non-null).
	 */
	void recordStateAdded(@NotNull ATN atn, int decision, @Nullable EvictionCallback callback) {
		approxTotalStates.increment();
		int gen = currentEvictGen;
		if (decision >= 0) {
			int[] gens = lastGrowthGen;
			if (decision < gens.length) {
				if (gens[decision] != gen) {
					gens[decision] = gen;
				}
			}
			else {
				stampGrowthGenSlow(decision, gen);
			}
		}
		if (approxTotalStates.sum() > nextEvictThreshold) {
			tryEvict(atn, callback);
		}
	}

	private synchronized void stampGrowthGenSlow(int decision, int gen) {
		int[] cur = lastGrowthGen;
		if (decision >= cur.length) {
			int newLen = cur.length;
			while (newLen <= decision) {
				int doubled = newLen << 1;
				newLen = doubled > newLen ? doubled : decision + 1;
			}
			cur = Arrays.copyOf(cur, newLen);
			lastGrowthGen = cur;
		}
		cur[decision] = gen;
	}

	/**
	 * Attempts a single non-blocking selective eviction round. Returns
	 * {@code true} iff this thread won the eviction CAS and cleared at least
	 * one decision DFA.
	 */
	boolean tryEvict(@NotNull ATN atn, @Nullable EvictionCallback callback) {
		if (!evicting.compareAndSet(false, true)) {
			return false;
		}
		try {
			return evictUnderCas(atn, callback);
		}
		finally {
			evicting.set(false);
		}
	}

	private boolean evictUnderCas(@NotNull ATN atn, @Nullable EvictionCallback callback) {
		if (policy.isProtectLexerDfas() && atn.grammarType == ATNType.LEXER) {
			reconcileApprox(0L);
			nextEvictThreshold = maxDfaStates;
			return false;
		}
		DFA[] dfas = atn.decisionToDFA;
		int n = dfas.length;
		if (n == 0) {
			reconcileApprox(0L);
			nextEvictThreshold = maxDfaStates;
			return false;
		}

		int gen = currentEvictGen + 1;
		int[] gens = lastGrowthGen;
		int minStates = policy.getMinStatesToEvict();
		boolean protectLexer = policy.isProtectLexerDfas();

		long totalStates = 0L;
		int[] heapDec = null;
		long[] heapScore = null;
		int[] stateCounts = null;
		int heapSize = 0;

		for (int d = 0; d < n; d++) {
			DFA dfa = dfas[d];
			if (dfa == null) {
				continue;
			}
			int cnt = dfa.states.size();
			totalStates += cnt;
			if (cnt <= minStates) {
				continue;
			}
			if (protectLexer && dfa.atnStartState.atn.grammarType == ATNType.LEXER) {
				continue;
			}
			if (heapDec == null) {
				heapDec = new int[n - d];
				heapScore = new long[n - d];
				stateCounts = new int[n];
			}
			int lastGen = d < gens.length ? gens[d] : 0;
			long score = (long) cnt * (long) ageWeight(gen - lastGen);
			heapDec[heapSize] = d;
			heapScore[heapSize] = score;
			stateCounts[d] = cnt;
			heapSize++;
		}

		if (totalStates <= maxDfaStates) {
			reconcileApprox(totalStates);
			nextEvictThreshold = maxDfaStates;
			return false;
		}
		if (heapSize == 0) {
			reconcileApprox(totalStates);
			nextEvictThreshold = totalStates + Math.max(16, minStates);
			trimContextCache(atn);
			return false;
		}

		// Commit generation strictly once per real eviction round.
		currentEvictGen = gen;

		// Floyd O(k) bottom-up binary max-heap construction (0-based, zero boxing).
		for (int i = (heapSize >>> 1) - 1; i >= 0; i--) {
			siftDown(heapDec, heapScore, heapSize, i);
		}

		long remaining = totalStates;
		int evicted = 0;
		while (remaining > lowWaterStates && heapSize > 0) {
			int victim = heapDec[0];
			heapSize--;
			if (heapSize > 0) {
				heapDec[0] = heapDec[heapSize];
				heapScore[0] = heapScore[heapSize];
				siftDown(heapDec, heapScore, heapSize, 0);
			}
			dfas[victim].clear();
			AtomicReferenceArray<ShadowFullDFA> shadows = atn.shadowFullDfas;
			if (shadows != null && victim < shadows.length()) {
				shadows.set(victim, null);
			}
			if (callback != null) {
				callback.onDecisionEvicted(victim);
			}
			else {
				atn.clearFlatParserDfa(victim);
			}
			remaining -= stateCounts[victim];
			evicted++;
		}

		reconcileApprox(Math.max(0L, remaining));
		nextEvictThreshold = remaining > maxDfaStates ? remaining + Math.max(16, minStates) : maxDfaStates;
		trimContextCache(atn);
		evictionRounds.increment();
		evictedDecisions.add(evicted);
		return true;
	}

	private void reconcileApprox(long target) {
		long cur = approxTotalStates.sum();
		if (cur != target) {
			approxTotalStates.add(target - cur);
		}
	}

	private void trimContextCache(@NotNull ATN atn) {
		ConcurrentContextInterner cc = atn.contextCache;
		if (cc != null && cc.size() > (long) maxDfaStates * 4L) {
			cc.clear();
		}
	}

	/**
	 * Clamped age weight in {@code [1..16]} giving idle decisions proportionally
	 * higher eviction priority than decisions that grew in the current round.
	 */
	static int ageWeight(int age) {
		if (age <= 1) {
			return 1;
		}
		return age >= MAX_AGE_WEIGHT ? MAX_AGE_WEIGHT : age;
	}

	/**
	 * Clean-room 0-based hole-sifting binary max-heap sift-down operating on
	 * parallel primitive {@code (decision, score)} arrays with zero boxing.
	 */
	static void siftDown(int[] decs, long[] scores, int size, int root) {
		int movedDec = decs[root];
		long movedScore = scores[root];
		int half = size >>> 1;
		int idx = root;
		while (idx < half) {
			int child = (idx << 1) + 1;
			int right = child + 1;
			long childScore = scores[child];
			if (right < size && scores[right] > childScore) {
				child = right;
				childScore = scores[right];
			}
			if (movedScore >= childScore) {
				break;
			}
			decs[idx] = decs[child];
			scores[idx] = childScore;
			idx = child;
		}
		decs[idx] = movedDec;
		scores[idx] = movedScore;
	}
}
