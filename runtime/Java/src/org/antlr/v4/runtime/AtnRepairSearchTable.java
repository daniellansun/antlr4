/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNStaticSummary;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntegerStack;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Package-private data structures, deterministic value-based hashing,
 * bounded visited-set deduplication, and binary min-heap operations backing
 * {@link AtnRepairSimulator} ({@code NG7}).
 */
final class AtnRepairSearchTable {

	static final int VISITED_CAPACITY = 1024;
	static final int MAX_VISITED_ENTRIES = 512;
	static final int MAX_PRECEDENCE_SNAPSHOT = 16;

	/** Visited-table update result: rejected because an equal-or-better entry exists or table is full. */
	static final int VISIT_REJECT = 0;
	/** Visited-table update result: updated an existing key with a strictly better score. */
	static final int VISIT_UPDATE = 1;
	/** Visited-table update result: inserted a brand-new key into an empty slot. */
	static final int VISIT_INSERT = 2;

	private AtnRepairSearchTable() {
	}

	/**
	 * Immutable value-hashed precedence stack node (deterministic across JVMs,
	 * zero reliance on {@link System#identityHashCode}).
	 */
	static final class PrecNode {
		final int prec;
		@Nullable
		final PrecNode parent;
		final int hash;

		PrecNode(int prec, @Nullable PrecNode parent) {
			this.prec = prec;
			this.parent = parent;
			int ph = parent != null ? parent.hash : 0;
			this.hash = ph * 31 + prec + 17;
		}
	}

	static final class SimConfig {
		final ATNState state;
		final PredictionContext ctx;
		@Nullable
		final PrecNode prec;
		final int ruleDepth;
		final boolean opaquePred;

		SimConfig(@NotNull ATNState state,
				  @NotNull PredictionContext ctx,
				  @Nullable PrecNode prec,
				  int ruleDepth,
				  boolean opaquePred)
		{
			this.state = state;
			this.ctx = ctx;
			this.prec = prec;
			this.ruleDepth = ruleDepth;
			this.opaquePred = opaquePred;
		}
	}

	static final class ClosureResult {
		final SimConfig[] configs;
		final int count;
		final boolean reachedRootStop;
		final boolean crossedDecision;
		final boolean anyOpaquePred;

		ClosureResult(SimConfig[] configs, int count, boolean reachedRootStop,
					  boolean crossedDecision, boolean anyOpaquePred)
		{
			this.configs = configs;
			this.count = count;
			this.reachedRootStop = reachedRootStop;
			this.crossedDecision = crossedDecision;
			this.anyOpaquePred = anyOpaquePred;
		}
	}

	static final class SearchNode {
		final ClosureResult closure;
		final int inputOffset;
		final int totalCost;
		final int opaquePenalty;
		final int editCount;
		final int deleteCount;
		final int shiftStreak;
		final int initialDeletes;
		@Nullable
		final int[] initialInserts;
		final int initialInsertCount;
		final boolean hasShifted;
		final boolean canChainInsert;
		final boolean closesOpenCloser;
		final int seqId;

		SearchNode(ClosureResult closure,
				   int inputOffset,
				   int totalCost,
				   int opaquePenalty,
				   int editCount,
				   int deleteCount,
				   int shiftStreak,
				   int initialDeletes,
				   @Nullable int[] initialInserts,
				   int initialInsertCount,
				   boolean hasShifted,
				   boolean canChainInsert,
				   boolean closesOpenCloser,
				   int seqId)
		{
			this.closure = closure;
			this.inputOffset = inputOffset;
			this.totalCost = totalCost;
			this.opaquePenalty = opaquePenalty;
			this.editCount = editCount;
			this.deleteCount = deleteCount;
			this.shiftStreak = shiftStreak;
			this.initialDeletes = initialDeletes;
			this.initialInserts = initialInserts;
			this.initialInsertCount = initialInsertCount;
			this.hasShifted = hasShifted;
			this.canChainInsert = canChainInsert;
			this.closesOpenCloser = closesOpenCloser;
			this.seqId = seqId;
		}

		int effectiveScore() {
			return saturatingAddCost(totalCost, opaquePenalty);
		}
	}

	static int saturatingAddCost(int a, int b) {
		long sum = (long) a + (long) b;
		if (sum >= Integer.MAX_VALUE) {
			return Integer.MAX_VALUE - 1;
		}
		return sum < 0L ? 0 : (int) sum;
	}

	@Nullable
	static PrecNode snapshotPrecedence(@Nullable IntegerStack stack) {
		if (stack == null || stack.isEmpty()) {
			return null;
		}
		int sz = stack.size();
		int start = Math.max(0, sz - MAX_PRECEDENCE_SNAPSHOT);
		PrecNode head = null;
		for (int i = start; i < sz; i++) {
			head = new PrecNode(stack.get(i), head);
		}
		return head;
	}

	static boolean isBitSet(@Nullable long[] bits, int tok) {
		if (bits == null || tok < 1) {
			return false;
		}
		int word = tok >>> 6;
		return word < bits.length && (bits[word] & (1L << tok)) != 0L;
	}

	static long configVisitKey(int stateNum, @NotNull PredictionContext ctx, @Nullable PrecNode prec) {
		int h1 = stateNum * 0x9E3779B9 ^ ctx.hashCode();
		int h2 = (prec != null ? prec.hash : 0) ^ (stateNum << 16);
		long k = (((long) h1) << 32) | (h2 & 0xFFFFFFFFL);
		return k == 0L ? 1L : k;
	}

	static boolean addClosureVisited(@NotNull long[] table, long key) {
		int mask = table.length - 1;
		int slot = ((int) (key ^ (key >>> 32))) & mask;
		for (int probe = 0; probe < 16; probe++) {
			long cur = table[slot];
			if (cur == key) {
				return false;
			}
			if (cur == 0L) {
				table[slot] = key;
				return true;
			}
			slot = (slot + 1) & mask;
		}
		return true;
	}

	/**
	 * Computes a search-state deduplication key preserving {@code editCount},
	 * {@code shiftStreak}, {@code closesOpenCloser}, and value-hashed
	 * {@link PrecNode} stacks so strictly better tie-breakers or remaining
	 * edit budgets are never pruned.
	 */
	static long stateKey(@NotNull SearchNode node) {
		int flags = (node.hasShifted ? 1 : 0)
			| (node.canChainInsert ? 2 : 0)
			| (node.closesOpenCloser ? 4 : 0)
			| (node.closure.reachedRootStop ? 8 : 0);
		int h1 = (((node.inputOffset * 31 + node.editCount) * 31 + node.shiftStreak) * 31) + flags;
		int h2 = node.closure.count * 131 + node.deleteCount * 17;
		for (int i = 0; i < node.closure.count; i++) {
			SimConfig c = node.closure.configs[i];
			h1 = h1 * 31 + c.state.stateNumber;
			h2 = h2 * 37 + c.ctx.hashCode() + (c.prec != null ? c.prec.hash : 0);
		}
		long k = (((long) h1) << 32) | (h2 & 0xFFFFFFFFL);
		return k == 0L ? 1L : k;
	}

	static int markVisited(@NotNull long[] keys,
						   @NotNull int[] scores,
						   long key,
						   int score,
						   int currentCount)
	{
		int mask = keys.length - 1;
		int slot = ((int) (key ^ (key >>> 32))) & mask;
		for (int probe = 0; probe < 16; probe++) {
			long cur = keys[slot];
			if (cur == key) {
				if (score < scores[slot]) {
					scores[slot] = score;
					return VISIT_UPDATE;
				}
				return VISIT_REJECT;
			}
			if (cur == 0L) {
				if (currentCount >= MAX_VISITED_ENTRIES) {
					return VISIT_REJECT;
				}
				keys[slot] = key;
				scores[slot] = score;
				return VISIT_INSERT;
			}
			slot = (slot + 1) & mask;
		}
		return VISIT_REJECT;
	}

	static boolean isBetter(@NotNull SearchNode a, @NotNull SearchNode b) {
		int sa = a.effectiveScore();
		int sb = b.effectiveScore();
		if (sa != sb) {
			return sa < sb;
		}
		if (a.deleteCount != b.deleteCount) {
			return a.deleteCount < b.deleteCount;
		}
		if (a.closesOpenCloser != b.closesOpenCloser) {
			return a.closesOpenCloser;
		}
		if (a.editCount != b.editCount) {
			return a.editCount < b.editCount;
		}
		return a.seqId < b.seqId;
	}

	@NotNull
	static SearchNode[] heapPush(@NotNull SearchNode[] heap, int size, @NotNull SearchNode node) {
		if (size == heap.length) {
			heap = Arrays.copyOf(heap, size << 1);
		}
		int idx = size;
		while (idx > 0) {
			int parent = (idx - 1) >>> 1;
			if (!isBetter(node, heap[parent])) {
				break;
			}
			heap[idx] = heap[parent];
			idx = parent;
		}
		heap[idx] = node;
		return heap;
	}

	static int heapPop(@NotNull SearchNode[] heap, int size) {
		int newSize = size - 1;
		SearchNode last = heap[newSize];
		heap[newSize] = null;
		if (newSize > 0) {
			int idx = 0;
			int half = newSize >>> 1;
			while (idx < half) {
				int child = (idx << 1) + 1;
				int right = child + 1;
				if (right < newSize && isBetter(heap[right], heap[child])) {
					child = right;
				}
				if (!isBetter(heap[child], last)) {
					break;
				}
				heap[idx] = heap[child];
				idx = child;
			}
			heap[idx] = last;
		}
		return newSize;
	}

	static int collectInsertCandidates(@NotNull ClosureResult closure,
									   @NotNull ATN atn,
									   @Nullable ATNStaticSummary summary,
									   @Nullable long[] unclosedClosers,
									   @NotNull DelimiterRecoveryTable table,
									   @NotNull int[] dst)
	{
		int count = 0;
		int maxTok = Math.max(1, atn.maxTokenType);
		for (int i = 0; i < closure.count && count < dst.length; i++) {
			ATNState s = closure.configs[i].state;
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt && count < dst.length; ti++) {
				Transition tr = s.transition(ti);
				if (!tr.isEpsilon()) {
					count = collectFromTransition(tr, s.stateNumber, maxTok, summary, unclosedClosers, table, dst, count);
				}
			}
		}
		return count;
	}

	private static int collectFromTransition(@NotNull Transition tr,
											 int stateNum,
											 int maxTok,
											 @Nullable ATNStaticSummary summary,
											 @Nullable long[] unclosedClosers,
											 @NotNull DelimiterRecoveryTable table,
											 @NotNull int[] dst,
											 int count)
	{
		if (tr instanceof AtomTransition) {
			return addCandidate(dst, count, ((AtomTransition) tr).label, stateNum, summary);
		}
		if (tr instanceof RangeTransition) {
			RangeTransition rt = (RangeTransition) tr;
			int lo = Math.max(Token.MIN_USER_TOKEN_TYPE, rt.from);
			int hi = Math.min(maxTok, rt.to);
			for (int t = lo; t <= hi && count < dst.length; t++) {
				count = addCandidate(dst, count, t, stateNum, summary);
			}
			return count;
		}
		if (tr instanceof NotSetTransition) {
			return addWildcardCandidates(dst, count, maxTok, ((NotSetTransition) tr).set, stateNum, summary, unclosedClosers, table);
		}
		if (tr instanceof SetTransition) {
			for (Interval iv : ((SetTransition) tr).set.getIntervals()) {
				int lo = Math.max(Token.MIN_USER_TOKEN_TYPE, iv.a);
				int hi = Math.min(maxTok, iv.b);
				for (int t = lo; t <= hi && count < dst.length; t++) {
					count = addCandidate(dst, count, t, stateNum, summary);
				}
			}
			return count;
		}
		if (tr instanceof WildcardTransition) {
			return addWildcardCandidates(dst, count, maxTok, null, stateNum, summary, unclosedClosers, table);
		}
		return count;
	}

	private static int addWildcardCandidates(@NotNull int[] dst,
											 int count,
											 int maxTok,
											 @Nullable IntervalSet excluded,
											 int stateNum,
											 @Nullable ATNStaticSummary summary,
											 @Nullable long[] unclosedClosers,
											 @NotNull DelimiterRecoveryTable table)
	{
		if (unclosedClosers != null) {
			for (int t = Token.MIN_USER_TOKEN_TYPE; t <= maxTok && count < dst.length; t++) {
				if (isBitSet(unclosedClosers, t) && (excluded == null || !excluded.contains(t))) {
					count = addCandidate(dst, count, t, stateNum, summary);
				}
			}
		}
		int probeLimit = Math.min(maxTok, Token.MIN_USER_TOKEN_TYPE + dst.length * 2);
		for (int t = Token.MIN_USER_TOKEN_TYPE; t <= probeLimit && count < dst.length; t++) {
			if (!table.isOpener(t) && (excluded == null || !excluded.contains(t))) {
				count = addCandidate(dst, count, t, stateNum, summary);
			}
		}
		return count;
	}

	private static int addCandidate(@NotNull int[] dst,
									int count,
									int tokenType,
									int stateNum,
									@Nullable ATNStaticSummary summary)
	{
		if (tokenType < Token.MIN_USER_TOKEN_TYPE || count >= dst.length) {
			return count;
		}
		if (summary != null && !summary.stateAcceptsToken(stateNum, tokenType)) {
			return count;
		}
		for (int i = 0; i < count; i++) {
			if (dst[i] == tokenType) {
				return count;
			}
		}
		dst[count++] = tokenType;
		return count;
	}
}
