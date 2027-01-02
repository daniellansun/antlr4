/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Package-private whole-decision and whole-lexer-mode generational selective
 * DFA evictor ({@code F25-EVICT} + {@code NG1}) hosted inside
 * {@link AtnOptRegistry} so {@link DFA},
 * {@link org.antlr.v4.runtime.dfa.DFAState}, and {@link ParserATNSimulator}
 * pay {@code +0 B} JOL overhead and default unbounded runs pay {@code 0.00%}
 * overhead.
 *
 * <p>{@code NG1} fixes three structural limitations:</p>
 * <ol>
 *   <li>Warm-hit recency ({@link #lastTouchGen} / {@link #modeLastTouchGen})
 *       uses check-before-write stamping ({@code <= 1} store per decision/mode
 *       per eviction round) plus hot-{@link FlatParserDfaTable} damping so
 *       fully-warmed hot decisions are never inverted behind cold ones.</li>
 *   <li>Lexer {@link ATN#modeToDFA} eviction (encoded via negative mode IDs
 *       {@code -(mode + 1)}) clears mode DFAs, non-ASCII sidecars, and COW
 *       minterm edge caches whenever {@code !policy.isProtectLexerDfas()}.</li>
 *   <li>Opt-in byte-budgeted eviction ({@link ATN#setMaxDfaBytes(long)})
 *       accounts for {@code 34x} per-state byte skew plus {@link ShadowFullDFA}
 *       and {@link FlatParserDfaTable} arrays using saturating multiplication,
 *       recalibrated {@code avgStateBytes >= 128 B}, and byte-mode backoff to
 *       prevent eviction livelock.</li>
 * </ol>
 */
final class DfaEvictor {
	/** Optional hook invoked after a victim decision DFA is cleared (e.g. flat parser DFA clear). */
	interface EvictionCallback {
		void onDecisionEvicted(int decision);
	}

	private static final int MIN_GEN_ARRAY = 16;
	private static final int MAX_AGE_WEIGHT = 16;
	private static final long INITIAL_AVG_STATE_BYTES = 512L;
	private static final long MIN_AVG_STATE_BYTES = 128L;
	private static final long MIN_BYTE_BACKOFF = 4096L;

	private final int maxDfaStates;
	private final int lowWaterStates;
	private final long maxDfaBytes;
	private final long lowWaterBytes;
	private final int sumCheckMask;
	@NotNull
	private final DfaEvictionPolicy policy;

	private final LongAdder approxTotalStates = new LongAdder();
	private final LongAdder approxTotalBytes = new LongAdder();
	private final AtomicBoolean evicting = new AtomicBoolean();
	private final LongAdder evictionRounds = new LongAdder();
	private final LongAdder evictedDecisions = new LongAdder();

	volatile int currentEvictGen;
	private int stateAddTicks;
	private volatile long nextEvictThreshold;
	private volatile long nextByteThreshold;
	private volatile long avgStateBytes = INITIAL_AVG_STATE_BYTES;
	private volatile int[] lastGrowthGen;
	private volatile int[] modeLastGrowthGen;
	volatile int[] lastTouchGen;
	volatile int[] modeLastTouchGen;

	DfaEvictor(int maxDfaStates, @NotNull DfaEvictionPolicy policy, int decisionCount) {
		this(maxDfaStates, 0L, policy, decisionCount, 0);
	}

	DfaEvictor(int maxDfaStates, long maxDfaBytes, @NotNull DfaEvictionPolicy policy, int decisionCount, int modeCount) {
		if (maxDfaStates < 0) {
			throw new IllegalArgumentException("maxDfaStates must be >= 0: " + maxDfaStates);
		}
		if (maxDfaBytes < 0L) {
			throw new IllegalArgumentException("maxDfaBytes must be >= 0: " + maxDfaBytes);
		}
		if (maxDfaStates == 0 && maxDfaBytes == 0L) {
			throw new IllegalArgumentException("Either maxDfaStates or maxDfaBytes must be > 0");
		}
		this.maxDfaStates = maxDfaStates;
		this.maxDfaBytes = maxDfaBytes;
		this.sumCheckMask = ((maxDfaStates > 0 && maxDfaStates < 1024)
			|| (maxDfaBytes > 0L && maxDfaBytes < 524288L)) ? 0 : 15;
		this.policy = Objects.requireNonNull(policy, "policy");
		if (maxDfaStates > 0) {
			int low = (int) (maxDfaStates * (double) policy.getLowWaterRatio());
			this.lowWaterStates = Math.min(Math.max(0, low), maxDfaStates - 1);
			this.nextEvictThreshold = maxDfaStates;
		}
		else {
			this.lowWaterStates = 0;
			this.nextEvictThreshold = Long.MAX_VALUE;
		}
		if (maxDfaBytes > 0L) {
			long lowB = (long) (maxDfaBytes * (double) policy.getLowWaterRatio());
			this.lowWaterBytes = Math.min(Math.max(0L, lowB), maxDfaBytes - 1L);
			this.nextByteThreshold = maxDfaBytes;
		}
		else {
			this.lowWaterBytes = 0L;
			this.nextByteThreshold = Long.MAX_VALUE;
		}
		int decLen = Math.max(MIN_GEN_ARRAY, decisionCount);
		int modeLen = Math.max(MIN_GEN_ARRAY, modeCount);
		this.lastGrowthGen = new int[decLen];
		this.modeLastGrowthGen = new int[modeLen];
		this.lastTouchGen = new int[decLen];
		this.modeLastTouchGen = new int[modeLen];
	}

	static void configureMaxDfaStates(@NotNull ATN atn, int maxStates, @NotNull DfaEvictionPolicy policy) {
		if (maxStates < 0) {
			throw new IllegalArgumentException("maxStates must be >= 0: " + maxStates);
		}
		Objects.requireNonNull(policy, "policy");
		configureLocked(atn, true, maxStates, 0L, policy);
	}

	static void configureMaxDfaBytes(@NotNull ATN atn, long maxBytes, @NotNull DfaEvictionPolicy policy) {
		if (maxBytes < 0L) {
			throw new IllegalArgumentException("maxBytes must be >= 0: " + maxBytes);
		}
		Objects.requireNonNull(policy, "policy");
		configureLocked(atn, false, 0, maxBytes, policy);
	}

	private static void configureLocked(@NotNull ATN atn,
										boolean updateStates,
										int newStates,
										long newBytes,
										@NotNull DfaEvictionPolicy policy)
	{
		for (int attempt = 0; attempt < 8; attempt++) {
			if ((updateStates ? newStates == 0 : newBytes == 0L) && atn.optRegistry == null) {
				return;
			}
			AtnOptRegistry reg = atn.getOptRegistry();
			DfaEvictor installed;
			synchronized (reg) {
				if (reg.dropped || !reg.isCurrent()) {
					continue;
				}
				DfaEvictor prev = reg.dfaEvictor;
				int maxStates = updateStates ? newStates : (prev != null ? prev.getMaxDfaStates() : 0);
				long maxBytes = updateStates ? (prev != null ? prev.getMaxDfaBytes() : 0L) : newBytes;
				if (maxStates == 0 && maxBytes == 0L) {
					reg.setDfaEvictor(null);
					return;
				}
				int decisionCount = Math.max(atn.decisionToDFA != null ? atn.decisionToDFA.length : 0, atn.decisionToState.size());
				int modeCount = Math.max(atn.modeToDFA != null ? atn.modeToDFA.length : 0, atn.modeToStartState.size());
				installed = new DfaEvictor(maxStates, maxBytes, policy, decisionCount, modeCount);
				if (!reg.setDfaEvictor(installed)) {
					continue;
				}
			}
			installed.tryEvict(atn, null);
			return;
		}
	}

	int getMaxDfaStates() {
		return maxDfaStates;
	}

	long getMaxDfaBytes() {
		return maxDfaBytes;
	}

	int getLowWaterStates() {
		return lowWaterStates;
	}

	long getLowWaterBytes() {
		return lowWaterBytes;
	}

	@NotNull
	DfaEvictionPolicy getPolicy() {
		return policy;
	}

	long getApproxTotalStates() {
		return approxTotalStates.sum();
	}

	long getApproxTotalBytes() {
		return approxTotalBytes.sum();
	}

	long getAvgStateBytes() {
		return avgStateBytes;
	}

	long getEvictionRounds() {
		return evictionRounds.sum();
	}

	long getEvictedDecisions() {
		return evictedDecisions.sum();
	}

	/** Check-before-write warm parser decision touch ({@code <= 35 B MaxInlineSize}). */
	static void touch(@NotNull ATN atn, @NotNull DFA dfa) {
		touchDecisionIfActive(atn, dfa.decision);
	}

	/** Check-before-write warm parser decision touch ({@code <= 35 B MaxInlineSize}). */
	static void touchDecisionIfActive(@NotNull ATN atn, int decision) {
		AtnOptRegistry reg = atn.optRegistry;
		DfaEvictor ev = reg != null ? reg.dfaEvictor : null;
		if (ev != null) {
			ev.recordDecisionWarmTouch(decision);
		}
	}

	/** Check-before-write warm parser decision stamp ({@code <= 35 B MaxInlineSize}). */
	void recordDecisionWarmTouch(int decision) {
		int g = currentEvictGen;
		int[] tg = lastTouchGen;
		if (decision >= 0 && decision < tg.length && tg[decision] != g) {
			tg[decision] = g;
		}
	}

	/** Check-before-write warm lexer mode touch at page/buffer boundary ({@code <= 35 B MaxInlineSize}). */
	void recordModeWarmTouch(int mode) {
		int g = currentEvictGen;
		int[] tg = modeLastTouchGen;
		if (mode >= 0 && mode < tg.length && tg[mode] != g) {
			tg[mode] = g;
		}
	}

	/** Resets approximate counters after an explicit full {@link ATN#clearDFA()}. */
	void onClearAll() {
		approxTotalStates.reset();
		approxTotalBytes.reset();
		nextEvictThreshold = maxDfaStates > 0 ? maxDfaStates : Long.MAX_VALUE;
		nextByteThreshold = maxDfaBytes > 0L ? maxDfaBytes : Long.MAX_VALUE;
	}

	/**
	 * Cold-only hook invoked strictly when a new state is inserted into a
	 * parser decision DFA ({@code id >= 0}) or lexer mode DFA
	 * ({@code id = -(mode + 1) < 0}).
	 */
	void recordStateAdded(@NotNull ATN atn, int id) {
		recordStateAdded(atn, id, null);
	}

	/**
	 * Cold-only hook invoked strictly when a new state is inserted, forwarding
	 * evicted decision indices to {@code callback} (if non-null).
	 */
	void recordStateAdded(@NotNull ATN atn, int id, @Nullable EvictionCallback callback) {
		approxTotalStates.increment();
		if (maxDfaBytes > 0L) {
			approxTotalBytes.add(avgStateBytes);
		}
		int gen = currentEvictGen;
		if (id >= 0) {
			int[] gens = lastGrowthGen;
			if (id < gens.length) {
				if (gens[id] != gen) {
					gens[id] = gen;
				}
			}
			else {
				stampGrowthGenSlow(id, gen);
			}
		}
		else {
			int mode = -(id + 1);
			if (mode >= 0) {
				int[] mgens = modeLastGrowthGen;
				if (mode < mgens.length) {
					if (mgens[mode] != gen) {
						mgens[mode] = gen;
					}
				}
				else {
					stampModeGrowthGenSlow(mode, gen);
				}
			}
		}
		if ((sumCheckMask == 0 || ((++stateAddTicks) & sumCheckMask) == 0)
				&& ((maxDfaStates > 0 && approxTotalStates.sum() > nextEvictThreshold)
					|| (maxDfaBytes > 0L && approxTotalBytes.sum() > nextByteThreshold))) {
			tryEvict(atn, callback);
		}
	}

	private synchronized void stampGrowthGenSlow(int decision, int gen) {
		int[] cur = lastGrowthGen;
		if (decision >= cur.length) {
			int newLen = growLength(cur.length, decision);
			cur = Arrays.copyOf(cur, newLen);
			lastGrowthGen = cur;
			int[] curTouch = lastTouchGen;
			if (curTouch.length < newLen) {
				lastTouchGen = Arrays.copyOf(curTouch, newLen);
			}
		}
		cur[decision] = gen;
	}

	private synchronized void stampModeGrowthGenSlow(int mode, int gen) {
		int[] cur = modeLastGrowthGen;
		if (mode >= cur.length) {
			int newLen = growLength(cur.length, mode);
			cur = Arrays.copyOf(cur, newLen);
			modeLastGrowthGen = cur;
			int[] curTouch = modeLastTouchGen;
			if (curTouch.length < newLen) {
				modeLastTouchGen = Arrays.copyOf(curTouch, newLen);
			}
		}
		cur[mode] = gen;
	}

	private static int growLength(int curLen, int index) {
		int newLen = Math.max(MIN_GEN_ARRAY, curLen);
		while (newLen <= index) {
			int doubled = newLen << 1;
			newLen = doubled > newLen ? doubled : index + 1;
		}
		return newLen;
	}

	/**
	 * Attempts a single non-blocking selective eviction round. Returns
	 * {@code true} iff this thread won the eviction CAS and cleared at least
	 * one decision or mode DFA.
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
		boolean protectLexer = policy.isProtectLexerDfas();
		if (protectLexer && atn.grammarType == ATNType.LEXER) {
			reconcileApprox(0L, 0L);
			nextEvictThreshold = maxDfaStates > 0 ? maxDfaStates : Long.MAX_VALUE;
			nextByteThreshold = maxDfaBytes > 0L ? maxDfaBytes : Long.MAX_VALUE;
			return false;
		}
		DFA[] decDfas = atn.decisionToDFA;
		DFA[] modeDfas = (atn.grammarType == ATNType.LEXER && !protectLexer) ? atn.modeToDFA : null;
		int decN = decDfas != null ? decDfas.length : 0;
		int modeN = modeDfas != null ? modeDfas.length : 0;
		if (decN == 0 && modeN == 0) {
			reconcileApprox(0L, 0L);
			nextEvictThreshold = maxDfaStates > 0 ? maxDfaStates : Long.MAX_VALUE;
			nextByteThreshold = maxDfaBytes > 0L ? maxDfaBytes : Long.MAX_VALUE;
			return false;
		}

		int gen = currentEvictGen + 1;
		int minStates = policy.getMinStatesToEvict();
		boolean trackBytes = maxDfaBytes > 0L;
		EvictionHeap heap = new EvictionHeap(decN + modeN, trackBytes);
		collectCandidates(atn, decDfas, decN, modeDfas, modeN, protectLexer, gen, minStates, heap);

		if (trackBytes && heap.totalStates > 0L) {
			avgStateBytes = Math.max(MIN_AVG_STATE_BYTES, heap.totalBytes / heap.totalStates);
		}

		boolean stateOver = maxDfaStates > 0 && heap.totalStates > maxDfaStates;
		boolean byteOver = trackBytes && heap.totalBytes > maxDfaBytes;
		if (!stateOver && !byteOver) {
			reconcileApprox(heap.totalStates, heap.totalBytes);
			nextEvictThreshold = maxDfaStates > 0 ? maxDfaStates : Long.MAX_VALUE;
			nextByteThreshold = trackBytes ? maxDfaBytes : Long.MAX_VALUE;
			return false;
		}
		if (heap.size == 0) {
			reconcileApprox(heap.totalStates, heap.totalBytes);
			nextEvictThreshold = stateOver ? heap.totalStates + Math.max(16, minStates)
				: (maxDfaStates > 0 ? maxDfaStates : Long.MAX_VALUE);
			nextByteThreshold = byteOver
				? saturatingAdd(heap.totalBytes, Math.max(MIN_BYTE_BACKOFF, saturatingMul(avgStateBytes, Math.max(1, minStates))))
				: (trackBytes ? maxDfaBytes : Long.MAX_VALUE);
			trimContextCache(atn);
			return false;
		}

		// Commit generation strictly once per real eviction round.
		currentEvictGen = gen;
		evictVictimsFromHeap(atn, decDfas, modeDfas, callback, heap, stateOver, byteOver, trackBytes, minStates);
		return true;
	}

	private static final class EvictionHeap {
		final int[] id;
		final long[] score;
		final int[] states;
		@Nullable final long[] bytes;
		int size;
		long totalStates;
		long totalBytes;

		EvictionHeap(int cap, boolean trackBytes) {
			this.id = new int[cap];
			this.score = new long[cap];
			this.states = new int[cap];
			this.bytes = trackBytes ? new long[cap] : null;
		}

		void add(int entryId, long entryScore, int entryStates, long entryBytes) {
			int idx = size++;
			id[idx] = entryId;
			score[idx] = entryScore;
			states[idx] = entryStates;
			if (bytes != null) {
				bytes[idx] = entryBytes;
			}
		}
	}

	private void collectCandidates(@NotNull ATN atn,
								   @Nullable DFA[] decDfas,
								   int decN,
								   @Nullable DFA[] modeDfas,
								   int modeN,
								   boolean protectLexer,
								   int gen,
								   int minStates,
								   @NotNull EvictionHeap heap)
	{
		boolean trackBytes = heap.bytes != null;
		AtnOptRegistry reg = atn.optRegistry;
		AtomicReferenceArray<ShadowFullDFA> shadows = atn.shadowFullDfas;
		boolean allowFlatDamp = currentEvictGen > 0;
		int[] decGrowth = lastGrowthGen;
		int[] decTouch = lastTouchGen;

		for (int d = 0; d < decN; d++) {
			DFA dfa = decDfas[d];
			if (dfa == null) {
				continue;
			}
			ShadowFullDFA sh = (shadows != null && d < shadows.length()) ? shadows.get(d) : null;
			int cnt = dfa.states.size() + (sh != null ? sh.stateCount() : 0);
			heap.totalStates += cnt;
			long dBytes = trackBytes ? estimateParserDecisionBytes(dfa, sh, reg, d) : 0L;
			heap.totalBytes += dBytes;
			if (cnt <= minStates) {
				continue;
			}
			if (protectLexer && dfa.atnStartState != null && dfa.atnStartState.atn != null
					&& dfa.atnStartState.atn.grammarType == ATNType.LEXER) {
				continue;
			}
			int lastGen = Math.max(d < decGrowth.length ? decGrowth[d] : 0, d < decTouch.length ? decTouch[d] : 0);
			int age = gen - lastGen;
			long score = saturatingMul(trackBytes ? dBytes : (long) cnt, ageWeight(age));
			if (allowFlatDamp && age <= 1 && reg != null && reg.getFlatParserDfa(d) != null) {
				score = Math.max(1L, score >>> 2);
			}
			heap.add(d, score, cnt, dBytes);
		}

		if (modeDfas != null) {
			int[] mGrowth = modeLastGrowthGen;
			int[] mTouch = modeLastTouchGen;
			for (int m = 0; m < modeN; m++) {
				DFA dfa = modeDfas[m];
				if (dfa == null) {
					continue;
				}
				int cnt = dfa.states.size();
				heap.totalStates += cnt;
				long mBytes = trackBytes ? DfaStats.estimateLiveStateBytes(dfa) : 0L;
				heap.totalBytes += mBytes;
				if (cnt <= minStates) {
					continue;
				}
				int lastGen = Math.max(m < mGrowth.length ? mGrowth[m] : 0, m < mTouch.length ? mTouch[m] : 0);
				long score = saturatingMul(trackBytes ? mBytes : (long) cnt, ageWeight(gen - lastGen));
				heap.add(-(m + 1), score, cnt, mBytes);
			}
		}
	}

	private void evictVictimsFromHeap(@NotNull ATN atn,
									  @Nullable DFA[] decDfas,
									  @Nullable DFA[] modeDfas,
									  @Nullable EvictionCallback callback,
									  @NotNull EvictionHeap heap,
									  boolean stateOver,
									  boolean byteOver,
									  boolean trackBytes,
									  int minStates)
	{
		AtnOptRegistry reg = atn.optRegistry;
		AtomicReferenceArray<ShadowFullDFA> shadows = atn.shadowFullDfas;
		int heapSize = heap.size;
		for (int i = (heapSize >>> 1) - 1; i >= 0; i--) {
			siftDown(heap.id, heap.score, heap.states, heap.bytes, heapSize, i);
		}
		long remainingStates = heap.totalStates;
		long remainingBytes = heap.totalBytes;
		int evicted = 0;
		while (((stateOver && remainingStates > lowWaterStates) || (byteOver && remainingBytes > lowWaterBytes))
				&& heapSize > 0) {
			int victim = heap.id[0];
			int vStates = heap.states[0];
			long vBytes = trackBytes ? heap.bytes[0] : 0L;
			heapSize--;
			if (heapSize > 0) {
				heap.id[0] = heap.id[heapSize];
				heap.score[0] = heap.score[heapSize];
				heap.states[0] = heap.states[heapSize];
				if (trackBytes) {
					heap.bytes[0] = heap.bytes[heapSize];
				}
				siftDown(heap.id, heap.score, heap.states, heap.bytes, heapSize, 0);
			}
			clearVictim(atn, decDfas, modeDfas, shadows, reg, callback, victim);
			remainingStates -= vStates;
			remainingBytes -= vBytes;
			evicted++;
		}
		long clampedStates = Math.max(0L, remainingStates);
		long clampedBytes = Math.max(0L, remainingBytes);
		reconcileApprox(clampedStates, clampedBytes);
		nextEvictThreshold = (maxDfaStates > 0)
			? (clampedStates > maxDfaStates ? clampedStates + Math.max(16, minStates) : maxDfaStates)
			: Long.MAX_VALUE;
		nextByteThreshold = trackBytes
			? (clampedBytes > maxDfaBytes
				? saturatingAdd(clampedBytes, Math.max(MIN_BYTE_BACKOFF, saturatingMul(avgStateBytes, Math.max(1, minStates))))
				: maxDfaBytes)
			: Long.MAX_VALUE;
		trimContextCache(atn);
		evictionRounds.increment();
		evictedDecisions.add(evicted);
	}

	private static void clearVictim(@NotNull ATN atn,
									@Nullable DFA[] decDfas,
									@Nullable DFA[] modeDfas,
									@Nullable AtomicReferenceArray<ShadowFullDFA> shadows,
									@Nullable AtnOptRegistry reg,
									@Nullable EvictionCallback callback,
									int victim)
	{
		if (victim >= 0) {
			decDfas[victim].clear();
			if (shadows != null && victim < shadows.length()) {
				shadows.set(victim, null);
			}
			if (callback != null) {
				callback.onDecisionEvicted(victim);
			}
			else {
				atn.clearFlatParserDfa(victim);
			}
		}
		else {
			int mode = -(victim + 1);
			if (modeDfas != null && mode >= 0 && mode < modeDfas.length && modeDfas[mode] != null) {
				modeDfas[mode].clear();
			}
			if (reg != null) {
				reg.clearNonAsciiSidecar(mode);
				reg.clearMintermEdgeCache(mode);
			}
			if (callback != null) {
				callback.onDecisionEvicted(victim);
			}
		}
	}

	private static long estimateParserDecisionBytes(
		@NotNull DFA dfa,
		@Nullable ShadowFullDFA sh,
		@Nullable AtnOptRegistry reg,
		int decision)
	{
		long bytes = DfaStats.estimateLiveStateBytes(dfa);
		if (sh != null) {
			bytes = saturatingAdd(bytes, sh.estimateRetainedBytes());
		}
		if (reg != null) {
			FlatParserDfaTable flat = reg.getFlatParserDfa(decision);
			if (flat != null) {
				bytes = saturatingAdd(bytes, flat.estimateRetainedBytes());
			}
		}
		return bytes;
	}

	private void reconcileApprox(long targetStates, long targetBytes) {
		long curS = approxTotalStates.sum();
		if (curS != targetStates) {
			approxTotalStates.add(targetStates - curS);
		}
		if (maxDfaBytes > 0L) {
			long curB = approxTotalBytes.sum();
			if (curB != targetBytes) {
				approxTotalBytes.add(targetBytes - curB);
			}
		}
	}

	private void trimContextCache(@NotNull ATN atn) {
		ConcurrentContextInterner cc = atn.contextCache;
		if (cc == null) {
			return;
		}
		long maxEntries = maxDfaStates > 0
			? (long) maxDfaStates * 4L
			: Math.max(1024L, maxDfaBytes / 64L);
		if (cc.size() > maxEntries) {
			cc.clear();
		}
	}

	static long saturatingMul(long a, long b) {
		if (a <= 0L || b <= 0L) {
			return 0L;
		}
		return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
	}

	static long saturatingAdd(long a, long b) {
		long sum = a + b;
		return (a > 0L && b > 0L && sum < 0L) ? Long.MAX_VALUE : sum;
	}

	/**
	 * Clamped age weight in {@code [1..16]} giving idle decisions proportionally
	 * higher eviction priority than decisions accessed in the current round.
	 */
	static int ageWeight(int age) {
		if (age <= 1) {
			return 1;
		}
		return age >= MAX_AGE_WEIGHT ? MAX_AGE_WEIGHT : age;
	}

	/**
	 * Clean-room 0-based hole-sifting binary max-heap sift-down retained for
	 * direct unit-test compatibility.
	 */
	static void siftDown(int[] decs, long[] scores, int size, int root) {
		siftDown(decs, scores, null, null, size, root);
	}

	private static void siftDown(int[] decs, long[] scores, @Nullable int[] states,
								 @Nullable long[] bytes, int size, int root) {
		int movedDec = decs[root];
		long movedScore = scores[root];
		int movedStates = states != null ? states[root] : 0;
		long movedBytes = bytes != null ? bytes[root] : 0L;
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
			if (states != null) {
				states[idx] = states[child];
			}
			if (bytes != null) {
				bytes[idx] = bytes[child];
			}
			idx = child;
		}
		decs[idx] = movedDec;
		scores[idx] = movedScore;
		if (states != null) {
			states[idx] = movedStates;
		}
		if (bytes != null) {
			bytes[idx] = movedBytes;
		}
	}
}
