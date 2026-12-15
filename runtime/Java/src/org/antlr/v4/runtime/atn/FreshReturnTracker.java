/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Arrays;

/**
 * Wave-bounded iterative fresh-return push tracker for BFS epsilon closures
 * ({@link EpsilonClosure#close} and standalone {@link EpsilonClosure#closeOne}).
 *
 * <p>Records only the fresh {@link RuleTransition} pushes performed during the
 * active closure call in a compact primitive DAG arena (handle {@code 0}
 * denotes {@link #EMPTY_FRESH}, representing pre-existing
 * {@link PredictionContext} frames). Never traverses pre-existing
 * {@link PredictionContext} chains, keeping per-closure cycle checks strictly
 * independent of input nesting depth {@code D} and fully iterative (zero Java
 * recursion).</p>
 *
 * <p><strong>Key invariants:</strong></p>
 * <ol>
 *   <li><em>Existential union monoid:</em> {@link #EMPTY_FRESH} ({@code 0}) is
 *       the identity of {@link #union(int, int)}. Under BFS config merging,
 *       {@link #hasTwoFresh(int, int)} returns {@code true} iff some merged
 *       fresh path already holds two occurrences of {@code returnState}
 *       (matching pre-arena {@code ArrayPredictionContext} merge semantics;
 *       valid acyclic parser ATNs bypass this tracker completely via
 *       {@link ATNStaticSummary#hasZeroTokenRuleCycle}).</li>
 *   <li><em>Topological arena order:</em> Every allocated node satisfies
 *       {@code child < id}, guaranteeing acyclic post-order evaluation and
 *       bounds-safe {@code memoStamp} indexing during {@link #popUnion} even
 *       when {@link #union} grows the arena mid-loop.</li>
 * </ol>
 *
 * <p>Package-private; never exposed on any {@code public} or {@code protected}
 * API.</p>
 */
final class FreshReturnTracker {
	static final int EMPTY_FRESH = 0;
	static final int UNION_TAG = Integer.MIN_VALUE;
	static final int INITIAL_NODE_CAP = 32;

	@Nullable int[] nodeRs;
	@Nullable int[] nodeLeft;
	@Nullable int[] nodeRight;
	int nodeCount = 1;

	@Nullable int[] memoStamp;
	@Nullable int[] memoVal;
	int memoEpoch;
	@Nullable int[] workStack;

	final StampedConfigTable waveA = new StampedConfigTable();
	final StampedConfigTable waveB = new StampedConfigTable();

	/** Computes the next doubled arena capacity or throws {@link OutOfMemoryError} on 32-bit overflow. */
	static int nextArenaCapacity(int currentCap) {
		int newCap = currentCap << 1;
		if (newCap <= 0) {
			throw new OutOfMemoryError("FreshReturnTracker arena capacity overflow");
		}
		return newCap;
	}

	void reset() {
		nodeCount = 1;
		waveA.advanceStamp();
		waveB.advanceStamp();
	}

	void clearAndTrim() {
		nodeCount = 1;
		if (nodeRs != null && nodeRs.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
			nodeRs = null;
			nodeLeft = null;
			nodeRight = null;
			memoStamp = null;
			memoVal = null;
			memoEpoch = 0;
		}
		if (workStack != null && workStack.length > OpenTableBase.DEFAULT_MAX_RETAINED_CAPACITY) {
			workStack = null;
		}
		waveA.clearAndTrim();
		waveB.clearAndTrim();
	}

	boolean isOversized(int maxCap) {
		return (nodeRs != null && nodeRs.length > maxCap)
			|| (workStack != null && workStack.length > maxCap)
			|| waveA.isOversized(maxCap)
			|| waveB.isOversized(maxCap);
	}

	void advanceWave(boolean nextIsA) {
		if (nextIsA) {
			waveA.advanceStamp();
		}
		else {
			waveB.advanceStamp();
		}
	}

	int getCurrentWaveFresh(@NotNull ATNConfig cfg, boolean curIsA) {
		int id = (curIsA ? waveA : waveB).get(cfg);
		return id == StampedConfigTable.NOT_FOUND ? EMPTY_FRESH : id;
	}

	void recordNextWaveFresh(@NotNull ATNConfig slot, int freshId, boolean nextIsA) {
		(nextIsA ? waveA : waveB).putOrMergeFresh(slot, freshId, this);
	}

	void recordNextWavePush(@NotNull ATNConfig slot, int parentFresh, int returnState, boolean isTail, boolean nextIsA) {
		(nextIsA ? waveA : waveB).putOrMergePush(slot, parentFresh, returnState, isTail, this);
	}

	private int allocNode() {
		int[] rs = nodeRs;
		if (rs == null) {
			int[] newRs = new int[INITIAL_NODE_CAP];
			int[] newLeft = new int[INITIAL_NODE_CAP];
			int[] newRight = new int[INITIAL_NODE_CAP];
			nodeRs = newRs;
			nodeLeft = newLeft;
			nodeRight = newRight;
		}
		else if (nodeCount == rs.length) {
			int newCap = nextArenaCapacity(rs.length);
			int[] newRs = Arrays.copyOf(rs, newCap);
			int[] newLeft = Arrays.copyOf(nodeLeft, newCap);
			int[] newRight = Arrays.copyOf(nodeRight, newCap);
			nodeRs = newRs;
			nodeLeft = newLeft;
			nodeRight = newRight;
		}
		return nodeCount++;
	}

	int push(int parentId, int returnState) {
		int id = allocNode();
		nodeRs[id] = returnState;
		nodeLeft[id] = parentId;
		nodeRight[id] = 0;
		return id;
	}

	/**
	 * Returns {@code true} iff {@code existing} is already structurally equal
	 * to {@code PUSH(parentId, returnState)} or a direct 1-level {@code UNION}
	 * containing such a node, avoiding redundant arena allocation on diamond merges.
	 */
	boolean alreadyContainsPush(int existing, int parentId, int returnState) {
		if (existing <= EMPTY_FRESH || nodeRs == null) {
			return false;
		}
		final int[] rs = nodeRs;
		final int[] left = nodeLeft;
		int ers = rs[existing];
		if (ers != UNION_TAG) {
			return ers == returnState && left[existing] == parentId;
		}
		int a = left[existing];
		if (rs[a] == returnState && left[a] == parentId) {
			return true;
		}
		int b = nodeRight[existing];
		return rs[b] == returnState && left[b] == parentId;
	}

	int union(int a, int b) {
		if (a == EMPTY_FRESH) {
			return b;
		}
		if (b == EMPTY_FRESH || a == b) {
			return a;
		}
		final int[] rs = nodeRs;
		final int[] left = nodeLeft;
		final int rsa = rs[a];
		final int rsb = rs[b];
		if (rsa != UNION_TAG && rsa == rsb && left[a] == left[b]) {
			return a;
		}
		if (rsa == UNION_TAG && (left[a] == b || nodeRight[a] == b)) {
			return a;
		}
		if (rsb == UNION_TAG && (left[b] == a || nodeRight[b] == a)) {
			return b;
		}
		int id = allocNode();
		nodeRs[id] = UNION_TAG;
		nodeLeft[id] = a;
		nodeRight[id] = b;
		return id;
	}

	/**
	 * Pops one frame matching {@code returnState} from the fresh history
	 * {@code id}. Pre-existing frames ({@link #EMPTY_FRESH}) remain
	 * {@link #EMPTY_FRESH}; top-level unions filter branches matching
	 * {@code returnState} iteratively without descending past PUSH nodes.
	 */
	int pop(int id, int returnState) {
		if (id <= EMPTY_FRESH || nodeRs == null) {
			return EMPTY_FRESH;
		}
		final int rs = nodeRs[id];
		if (rs != UNION_TAG) {
			return rs == returnState ? nodeLeft[id] : EMPTY_FRESH;
		}
		return popUnion(id, returnState);
	}

	private int popUnion(int rootId, int returnState) {
		final int curStamp = nextMemoStamp(rootId + 1, false);
		final int[] stamps = memoStamp;
		int[] stack = ensureStack(16);
		int sp = 0;
		stack[sp++] = rootId;
		int result = EMPTY_FRESH;
		while (sp > 0) {
			int u = stack[--sp];
			if (stamps[u] == curStamp) {
				continue;
			}
			stamps[u] = curStamp;
			int urs = nodeRs[u];
			if (urs == UNION_TAG) {
				if (sp + 2 > stack.length) {
					stack = ensureStack(sp + 2);
				}
				stack[sp++] = nodeRight[u];
				stack[sp++] = nodeLeft[u];
			}
			else if (urs == returnState) {
				result = union(result, nodeLeft[u]);
			}
		}
		return result;
	}

	/**
	 * Returns {@code true} iff some path in the fresh arena from
	 * {@code rootId} down to {@link #EMPTY_FRESH} already contains at least
	 * two fresh pushes of {@code returnState}.
	 */
	boolean hasTwoFresh(int rootId, int returnState) {
		if (rootId <= EMPTY_FRESH || nodeRs == null) {
			return false;
		}
		final int[] rsArr = nodeRs;
		final int[] leftArr = nodeLeft;
		int hits = 0;
		int cur = rootId;
		while (cur > EMPTY_FRESH) {
			int rs = rsArr[cur];
			if (rs == UNION_TAG) {
				return hasTwoFreshDag(cur, returnState, 2 - hits);
			}
			if (rs == returnState && ++hits >= 2) {
				return true;
			}
			cur = leftArr[cur];
		}
		return false;
	}

	private boolean hasTwoFreshDag(int startId, int returnState, int needed) {
		final int curStamp = nextMemoStamp(startId + 1, true);
		final int[] stamps = memoStamp;
		final int[] vals = memoVal;
		final int[] rsArr = nodeRs;
		final int[] leftArr = nodeLeft;
		final int[] rightArr = nodeRight;
		int[] stack = ensureStack(16);
		int sp = 0;
		stack[sp++] = startId;
		while (sp > 0) {
			int frame = stack[--sp];
			if (frame < 0) {
				int u = ~frame;
				int rs = rsArr[u];
				if (rs == UNION_TAG) {
					vals[u] = Math.max(vals[leftArr[u]], vals[rightArr[u]]);
				}
				else {
					int v = vals[leftArr[u]] + (rs == returnState ? 1 : 0);
					if (v >= needed) {
						return true;
					}
					vals[u] = v;
				}
				stamps[u] = curStamp;
				continue;
			}
			if (stamps[frame] == curStamp) {
				continue;
			}
			int rs = rsArr[frame];
			if (rs == UNION_TAG) {
				int a = leftArr[frame];
				int b = rightArr[frame];
				boolean aReady = stamps[a] == curStamp;
				boolean bReady = stamps[b] == curStamp;
				if (aReady && bReady) {
					vals[frame] = Math.max(vals[a], vals[b]);
					stamps[frame] = curStamp;
				}
				else {
					if (sp + 3 > stack.length) {
						stack = ensureStack(sp + 3);
					}
					stack[sp++] = ~frame;
					if (!bReady) {
						stack[sp++] = b;
					}
					if (!aReady) {
						stack[sp++] = a;
					}
				}
			}
			else {
				int p = leftArr[frame];
				if (p == EMPTY_FRESH || stamps[p] == curStamp) {
					int v = (p == EMPTY_FRESH ? 0 : vals[p]) + (rs == returnState ? 1 : 0);
					if (v >= needed) {
						return true;
					}
					vals[frame] = v;
					stamps[frame] = curStamp;
				}
				else {
					if (sp + 2 > stack.length) {
						stack = ensureStack(sp + 2);
					}
					stack[sp++] = ~frame;
					stack[sp++] = p;
				}
			}
		}
		return false;
	}

	private int nextMemoStamp(int minLen, boolean needVals) {
		if (memoStamp == null || memoStamp.length < minLen) {
			int cap = nodeRs.length;
			memoStamp = new int[cap];
			if (needVals) {
				memoVal = new int[cap];
			}
			memoEpoch = 1;
			return 1;
		}
		if (needVals && (memoVal == null || memoVal.length < minLen)) {
			memoVal = new int[memoStamp.length];
		}
		int next = OpenTableBase.nextStamp(memoEpoch, memoStamp);
		memoEpoch = next;
		return next;
	}

	@NotNull
	int[] ensureStack(int needed) {
		if (needed < 0 || needed > OpenTableBase.MAX_CAPACITY) {
			throw new OutOfMemoryError("FreshReturnTracker work stack capacity overflow");
		}
		int[] st = workStack;
		if (st != null && st.length >= needed) {
			return st;
		}
		int cap = st == null ? INITIAL_NODE_CAP : st.length;
		while (cap < needed) {
			cap <<= 1;
		}
		st = st == null ? new int[cap] : Arrays.copyOf(st, cap);
		workStack = st;
		return st;
	}

	/**
	 * Reusable stamped open-addressed identity map {@code ATNConfig -> int}
	 * extending {@link OpenTableBase} (power-of-two capacity, 0.5 load factor,
	 * amortized O(1) epoch reset, and O(k) sparse key clearing on
	 * {@link #clearAndTrim()} for tables of capacity {@code >= MIN_TRACK_TABLE_LEN}).
	 */
	static final class StampedConfigTable extends OpenTableBase {
		static final int INITIAL_CAP = 32;
		static final int NOT_FOUND = -1;

		@Nullable ATNConfig[] keys;
		@Nullable int[] vals;
		@Nullable int[] stamps;
		int stamp;
		boolean dirty;

		private void alloc(int cap) {
			int[] newVals = new int[cap];
			int[] newStamps = new int[cap];
			ATNConfig[] newKeys = new ATNConfig[cap];
			vals = newVals;
			stamps = newStamps;
			initMeta(cap, true);
			assigned = 0;
			stamp = 1;
			keys = newKeys;
		}

		void advanceStamp() {
			if (assigned == 0) {
				return;
			}
			assigned = 0;
			stamp = nextStamp(stamp, stamps);
		}

		int get(@NotNull ATNConfig key) {
			final ATNConfig[] kArr = keys;
			if (kArr == null) {
				return NOT_FOUND;
			}
			final int curStamp = stamp;
			final int[] sArr = stamps;
			final int m = mask;
			int slot = mix32(System.identityHashCode(key)) & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					return vals[slot];
				}
				slot = (slot + 1) & m;
			}
			return NOT_FOUND;
		}

		void put(@NotNull ATNConfig key, int val) {
			int[] sArr = stamps;
			if (sArr == null) {
				alloc(INITIAL_CAP);
				sArr = stamps;
			}
			final int curStamp = stamp;
			final int m = mask;
			final ATNConfig[] kArr = keys;
			final int hash = mix32(System.identityHashCode(key));
			int slot = hash & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					vals[slot] = val;
					return;
				}
				slot = (slot + 1) & m;
			}
			insertAtMiss(slot, hash, key, val);
		}

		void putOrMergeFresh(@NotNull ATNConfig key, int freshId, @NotNull FreshReturnTracker tracker) {
			int[] sArr = stamps;
			if (sArr == null) {
				alloc(INITIAL_CAP);
				sArr = stamps;
			}
			final int curStamp = stamp;
			final int m = mask;
			final ATNConfig[] kArr = keys;
			final int hash = mix32(System.identityHashCode(key));
			int slot = hash & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					int existing = vals[slot];
					if (existing != freshId) {
						vals[slot] = tracker.union(existing, freshId);
					}
					return;
				}
				slot = (slot + 1) & m;
			}
			insertAtMiss(slot, hash, key, freshId);
		}

		void putOrMergePush(@NotNull ATNConfig key, int parentFresh, int returnState, boolean isTail,
							@NotNull FreshReturnTracker tracker) {
			int[] sArr = stamps;
			if (sArr == null) {
				alloc(INITIAL_CAP);
				sArr = stamps;
			}
			final int curStamp = stamp;
			final int m = mask;
			final ATNConfig[] kArr = keys;
			final int hash = mix32(System.identityHashCode(key));
			int slot = hash & m;
			while (sArr[slot] == curStamp) {
				if (kArr[slot] == key) {
					int existing = vals[slot];
					if (isTail) {
						if (existing != parentFresh) {
							vals[slot] = tracker.union(existing, parentFresh);
						}
					}
					else if (!tracker.alreadyContainsPush(existing, parentFresh, returnState)) {
						vals[slot] = tracker.union(existing, tracker.push(parentFresh, returnState));
					}
					return;
				}
				slot = (slot + 1) & m;
			}
			int val = isTail ? parentFresh : tracker.push(parentFresh, returnState);
			insertAtMiss(slot, hash, key, val);
		}

		private void insertAtMiss(int slot, int hash, @NotNull ATNConfig key, int val) {
			if (assigned >= resizeAt) {
				if (rehash()) {
					final int curStamp = stamp;
					final int m = mask;
					final int[] sArr = stamps;
					slot = hash & m;
					while (sArr[slot] == curStamp) {
						slot = (slot + 1) & m;
					}
				}
			}
			final ATNConfig[] kArr = keys;
			if (kArr[slot] == null) {
				recordUsedSlotGrowable(slot, DEFAULT_SPARSE_TRACK);
			}
			kArr[slot] = key;
			vals[slot] = val;
			stamps[slot] = stamp;
			assigned++;
			dirty = true;
		}

		/** Grows and rehashes live entries; returns {@code true} iff capacity actually grew. */
		private boolean rehash() {
			disableTracking();
			final ATNConfig[] oldKeys = keys;
			final int oldCap = oldKeys.length;
			final int newCap = growCapacityOrThrow(oldCap, assigned, MAX_CAPACITY, "StampedConfigTable");
			if (newCap == oldCap) {
				resizeAt = oldCap - 1;
				return false;
			}
			final int[] oldVals = vals;
			final int[] oldStamps = stamps;
			final int curStamp = stamp;
			final ATNConfig[] newKeys = new ATNConfig[newCap];
			final int[] newVals = new int[newCap];
			final int[] newStamps = new int[newCap];
			final int newMask = newCap - 1;
			int copied = 0;
			for (int i = 0; i < oldCap; i++) {
				if (oldStamps[i] == curStamp) {
					ATNConfig k = oldKeys[i];
					int slot = mix32(System.identityHashCode(k)) & newMask;
					while (newStamps[slot] == 1) {
						slot = (slot + 1) & newMask;
					}
					newKeys[slot] = k;
					newVals[slot] = oldVals[i];
					newStamps[slot] = 1;
					copied++;
				}
			}
			keys = newKeys;
			vals = newVals;
			stamps = newStamps;
			initMeta(newCap, true);
			assigned = copied;
			stamp = 1;
			return true;
		}

		void clearAndTrim() {
			if (!dirty) {
				return;
			}
			final int cap = keys.length;
			if (shouldShrinkOnDenseClear(cap, DEFAULT_MAX_RETAINED_CAPACITY)) {
				keys = null;
				vals = null;
				stamps = null;
				usedSlots = null;
				usedCount = -1;
				mask = 0;
				resizeAt = 0;
				assigned = 0;
				stamp = 0;
				dirty = false;
				return;
			}
			if (canSparseClear(cap)) {
				final ATNConfig[] kArr = keys;
				final int[] slots = usedSlots;
				for (int i = 0, uc = usedCount; i < uc; i++) {
					kArr[slots[i]] = null;
				}
				usedCount = 0;
				assigned = 0;
				stamp = nextStamp(stamp, stamps);
				dirty = false;
				return;
			}
			Arrays.fill(keys, null);
			finishDenseClear(cap, MIN_TRACK_TABLE_LEN, DEFAULT_SPARSE_TRACK);
			stamp = nextStamp(stamp, stamps);
			dirty = false;
		}

		boolean isOversized(int maxCap) {
			return keys != null && keys.length > maxCap;
		}
	}
}
