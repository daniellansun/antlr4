/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

import java.util.Arrays;

/**
 * Immutable merged parser call-stack node pairing parallel arrays of parent
 * {@link PredictionContext} links and follow/return ATN states.
 */
public class ArrayPredictionContext extends PredictionContext {

	/**
	 * Parent context of each edge, parallel to {@link #returnStates}.
	 */
	@NotNull
	public final PredictionContext[] parents;

	/**
	 * Return state of each edge, sorted, parallel to {@link #parents}.
	 * {@link PredictionContext#EMPTY_FULL_STATE_KEY} in the last slot marks an empty context.
	 */
	@NotNull
	public final int[] returnStates;

	/*package*/ ArrayPredictionContext(@NotNull PredictionContext[] parents, int[] returnStates) {
		super(calculateHashCode(parents, returnStates));
		assert parents.length == returnStates.length;
		assert returnStates.length > 1 || returnStates[0] != EMPTY_FULL_STATE_KEY : "Should be using PredictionContext.EMPTY instead.";

		this.parents = parents;
		this.returnStates = returnStates;
	}

	/*package*/ ArrayPredictionContext(@NotNull PredictionContext[] parents, int[] returnStates, int hashCode) {
		super(hashCode);
		assert parents.length == returnStates.length;
		assert returnStates.length > 1 || returnStates[0] != EMPTY_FULL_STATE_KEY : "Should be using PredictionContext.EMPTY instead.";

		this.parents = parents;
		this.returnStates = returnStates;
	}

	/**
	 * Returns the parent at {@code index}.
	 *
	 * @param index edge index
	 * @return {@code parents[index]}
	 */
	@Override
	public PredictionContext getParent(int index) {
		return parents[index];
	}

	/**
	 * Returns the return state at {@code index}.
	 *
	 * @param index edge index
	 * @return {@code returnStates[index]}
	 */
	@Override
	public int getReturnState(int index) {
		return returnStates[index];
	}

	/**
	 * Searches the sorted return states for {@code returnState}.
	 *
	 * @param returnState return state to find
	 * @return the edge index, or a negative insertion point when it is absent
	 */
	@Override
	public int findReturnState(int returnState) {
		return findReturnState(returnStates, returnState);
	}

	/**
	 * Searches sorted {@code returnStates} for {@code returnState}, using a
	 * branch-friendly linear scan for small arrays ({@code len <= 8}) and
	 * {@link Arrays#binarySearch} for larger ones.
	 */
	static int findReturnState(int[] returnStates, int returnState) {
		int len = returnStates.length;
		if (len <= 8) {
			for (int i = 0; i < len; i++) {
				int rs = returnStates[i];
				if (rs == returnState) {
					return i;
				}
				if (rs > returnState) {
					return -(i + 1);
				}
			}
			return -(len + 1);
		}
		return Arrays.binarySearch(returnStates, returnState);
	}

	/**
	 * Returns the number of edges.
	 *
	 * @return {@code returnStates.length}
	 */
	@Override
	public int size() {
		return returnStates.length;
	}

	/**
	 * An array context is not itself the empty context.
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean isEmpty() {
		return false;
	}

	/**
	 * Returns whether the last return state is {@link PredictionContext#EMPTY_FULL_STATE_KEY}.
	 *
	 * @return {@code true} when this merged context includes the empty full context
	 */
	@Override
	public boolean hasEmpty() {
		return returnStates[returnStates.length - 1] == EMPTY_FULL_STATE_KEY;
	}

	/**
	 * Returns this context, or a copy with {@link PredictionContext#EMPTY_FULL}
	 * appended when it is not already present.
	 *
	 * @return a context that {@link #hasEmpty()}
	 */
	@Override
	protected PredictionContext addEmptyContext() {
		if (hasEmpty()) {
			return this;
		}

		PredictionContext[] parents2 = Arrays.copyOf(parents, parents.length + 1);
		int[] returnStates2 = Arrays.copyOf(returnStates, returnStates.length + 1);
		parents2[parents2.length - 1] = PredictionContext.EMPTY_FULL;
		returnStates2[returnStates2.length - 1] = PredictionContext.EMPTY_FULL_STATE_KEY;
		return new ArrayPredictionContext(parents2, returnStates2);
	}

	/**
	 * Drops a trailing empty edge. Two edges collapse to a
	 * {@link SingletonPredictionContext}.
	 *
	 * @return this context when it has no empty edge; otherwise the context without that edge
	 */
	@Override
	protected PredictionContext removeEmptyContext() {
		if (!hasEmpty()) {
			return this;
		}

		if (returnStates.length == 2) {
			return new SingletonPredictionContext(parents[0], returnStates[0]);
		}
		else {
			PredictionContext[] parents2 = Arrays.copyOf(parents, parents.length - 1);
			int[] returnStates2 = Arrays.copyOf(returnStates, returnStates.length - 1);
			return new ArrayPredictionContext(parents2, returnStates2);
		}
	}

	/**
	 * Appends {@code suffix} above every parent. An empty local suffix becomes
	 * {@link PredictionContext#EMPTY_LOCAL} when this context already has an empty
	 * edge. A suffix with more than one edge is rejected.
	 *
	 * @param suffix context appended above each parent
	 * @param contextCache cache that interns the result, or {@code null} to use {@link PredictionContextCache#UNCACHED}
	 * @return the appended context
	 * @throws UnsupportedOperationException when an empty local suffix meets a context without an empty edge, or when {@code suffix} has more than one edge
	 */
	@Override
	public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) {
		if (contextCache == null) {
			contextCache = PredictionContextCache.UNCACHED;
		}
		if (suffix.isEmpty()) {
			if (isEmptyLocal(suffix)) {
				if (hasEmpty()) {
					return EMPTY_LOCAL;
				}
				throw new UnsupportedOperationException("what to do here?");
			}
			return this;
		}
		if (suffix.size() != 1) {
			throw new UnsupportedOperationException("Appending a tree suffix is not yet supported.");
		}
		return appendContext(this, suffix, new ContextIdentityMap(8), contextCache);
	}

	/**
	 * Package-private DAG-memoized context append sharing a caller-owned
	 * {@link ContextIdentityMap} and pre-built single-state {@code suffix}
	 * across an entire {@link ATNConfigSet}.
	 */
	static PredictionContext appendContext(PredictionContext context,
										   PredictionContext suffix,
										   ContextIdentityMap visited,
										   PredictionContextCache contextCache)
	{
		if (context.isEmpty()) {
			return suffix;
		}
		PredictionContext result = visited.get(context);
		if (result != null) {
			return result;
		}

		if (context instanceof SingletonPredictionContext) {
			SingletonPredictionContext head = (SingletonPredictionContext) context;
			PredictionContext parent = head.parent;
			if (!(parent instanceof SingletonPredictionContext)) {
				PredictionContext updatedParent = appendContext(parent, suffix, visited, contextCache);
				result = updatedParent == parent ? head : contextCache.getAsCachedSingleton(updatedParent, head.returnState);
				visited.put(head, result);
				return result;
			}
			// Iteratively unwind deep singleton chains to prevent StackOverflowError (S3).
			SingletonPredictionContext[] chain = new SingletonPredictionContext[8];
			int depth = 0;
			chain[depth++] = head;
			PredictionContext cur = parent;
			PredictionContext updatedParent;
			while (true) {
				if (cur.isEmpty()) {
					updatedParent = suffix;
					break;
				}
				PredictionContext memo = visited.get(cur);
				if (memo != null) {
					updatedParent = memo;
					break;
				}
				if (!(cur instanceof SingletonPredictionContext)) {
					updatedParent = appendContext(cur, suffix, visited, contextCache);
					break;
				}
				SingletonPredictionContext sc = (SingletonPredictionContext) cur;
				if (depth == chain.length) {
					chain = Arrays.copyOf(chain, depth << 1);
				}
				chain[depth++] = sc;
				cur = sc.parent;
			}
			for (int i = depth - 1; i >= 0; i--) {
				SingletonPredictionContext node = chain[i];
				PredictionContext nextRes = updatedParent == node.parent
					? node
					: contextCache.getAsCachedSingleton(updatedParent, node.returnState);
				visited.put(node, nextRes);
				updatedParent = nextRes;
			}
			return updatedParent;
		}
		else if (context instanceof ArrayPredictionContext) {
			ArrayPredictionContext ac = (ArrayPredictionContext) context;
			boolean hasEmpty = ac.hasEmpty();
			int parentCount = hasEmpty ? ac.returnStates.length - 1 : ac.returnStates.length;
			if (parentCount == 1) {
				PredictionContext updatedParent = appendContext(ac.parents[0], suffix, visited, contextCache);
				result = contextCache.getAsCachedSingleton(updatedParent, ac.returnStates[0]);
				if (hasEmpty) {
					result = contextCache.join(result, suffix);
				}
			}
			else {
				PredictionContext[] updatedParents = new PredictionContext[parentCount];
				boolean changed = false;
				for (int i = 0; i < parentCount; i++) {
					PredictionContext orig = ac.parents[i];
					PredictionContext upd = appendContext(orig, suffix, visited, contextCache);
					updatedParents[i] = upd;
					if (upd != orig) {
						changed = true;
					}
				}
				if (!hasEmpty) {
					result = changed ? contextCache.getAsCachedArray(updatedParents, ac.returnStates, parentCount) : ac;
				}
				else {
					int[] updatedReturnStates = Arrays.copyOf(ac.returnStates, parentCount);
					PredictionContext baseArr = contextCache.getAsCachedArray(updatedParents, updatedReturnStates, parentCount);
					result = contextCache.join(baseArr, suffix);
				}
			}
		}
		else {
			int parentCount = context.size();
			boolean hasEmpty = context.hasEmpty();
			if (hasEmpty) {
				parentCount--;
			}
			PredictionContext[] updatedParents = new PredictionContext[parentCount];
			int[] updatedReturnStates = new int[parentCount];
			for (int i = 0; i < parentCount; i++) {
				updatedReturnStates[i] = context.getReturnState(i);
				updatedParents[i] = appendContext(context.getParent(i), suffix, visited, contextCache);
			}
			result = parentCount == 1
				? contextCache.getAsCachedSingleton(updatedParents[0], updatedReturnStates[0])
				: contextCache.getAsCachedArray(updatedParents, updatedReturnStates, parentCount);
			if (hasEmpty) {
				result = contextCache.join(result, suffix);
			}
		}

		visited.put(context, result);
		return result;
	}

	/**
	 * Compares return states and parent graphs. Equal hashes are required.
	 * Singleton parents are walked in place; nested arrays use a bounded check
	 * and then a graph comparison.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o} is an array context with the same edges
	 */
	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof ArrayPredictionContext)) {
			return false;
		}
		if (this.hashCode() != o.hashCode()) {
			return false; // can't be same if hash is different
		}

		ArrayPredictionContext other = (ArrayPredictionContext) o;
		int[] r1 = this.returnStates;
		int[] r2 = other.returnStates;
		if (r1 != r2) {
			int len = r1.length;
			if (len != r2.length) {
				return false;
			}
			for (int i = 0; i < len; i++) {
				if (r1[i] != r2[i]) {
					return false;
				}
			}
		}
		// Zero-allocation fast path: interned parent graphs typically share
		// identical references, differ in a child hashCode, unwind through
		// shallow SingletonPredictionContext chains, or match within a bounded
		// 16-node budget without allocating any visited set or worklist.
		PredictionContext[] p1 = this.parents;
		PredictionContext[] p2 = other.parents;
		int firstComplex = -1;
		int budget = 17;
		for (int i = 0; i < p1.length; i++) {
			PredictionContext a = p1[i];
			PredictionContext b = p2[i];
			if (a == b) {
				continue;
			}
			while (a instanceof SingletonPredictionContext && b instanceof SingletonPredictionContext) {
				if (a.hashCode() != b.hashCode()) {
					return false;
				}
				SingletonPredictionContext sa = (SingletonPredictionContext) a;
				SingletonPredictionContext sb = (SingletonPredictionContext) b;
				if (sa.returnState != sb.returnState) {
					return false;
				}
				a = sa.parent;
				b = sb.parent;
				if (a == b) {
					break;
				}
			}
			if (a == b) {
				continue;
			}
			if (a.hashCode() != b.hashCode()) {
				return false;
			}
			if (a instanceof ArrayPredictionContext && b instanceof ArrayPredictionContext) {
				budget = equalsBounded((ArrayPredictionContext) a, (ArrayPredictionContext) b, budget);
				if (budget == 0) {
					return false;
				}
				if (budget > 0) {
					continue;
				}
				firstComplex = i;
				break;
			}
			if (a instanceof EmptyPredictionContext || b instanceof EmptyPredictionContext
				|| a instanceof SingletonPredictionContext || b instanceof SingletonPredictionContext) {
				return false;
			}
			firstComplex = i;
			break;
		}
		if (firstComplex < 0) {
			return true;
		}
		return equalsGraph(this, other, firstComplex);
	}

	/**
	 * Bounded zero-allocation recursive structural check for small nested
	 * {@link ArrayPredictionContext} trees. Returns {@code > 0} (remaining
	 * budget) if equal, {@code 0} if definitely unequal, or {@code -1} if the
	 * visit budget is exhausted (caller falls back to {@link #equalsGraph}
	 * with full DAG memoization).
	 */
	private static int equalsBounded(ArrayPredictionContext x, ArrayPredictionContext y, int budget) {
		if (x == y) {
			return budget;
		}
		if (x.hashCode() != y.hashCode()) {
			return 0;
		}
		if (budget <= 1) {
			return -1;
		}
		int[] rx = x.returnStates;
		int[] ry = y.returnStates;
		int len = rx.length;
		if (rx != ry) {
			if (len != ry.length) {
				return 0;
			}
			for (int i = 0; i < len; i++) {
				if (rx[i] != ry[i]) {
					return 0;
				}
			}
		}
		budget--;
		PredictionContext[] px = x.parents;
		PredictionContext[] py = y.parents;
		for (int i = 0; i < len; i++) {
			PredictionContext a = px[i];
			PredictionContext b = py[i];
			if (a == b) {
				continue;
			}
			while (a instanceof SingletonPredictionContext && b instanceof SingletonPredictionContext) {
				if (a.hashCode() != b.hashCode()) {
					return 0;
				}
				SingletonPredictionContext sa = (SingletonPredictionContext) a;
				SingletonPredictionContext sb = (SingletonPredictionContext) b;
				if (sa.returnState != sb.returnState) {
					return 0;
				}
				a = sa.parent;
				b = sb.parent;
				if (a == b) {
					break;
				}
			}
			if (a == b) {
				continue;
			}
			if (a.hashCode() != b.hashCode()) {
				return 0;
			}
			if (a instanceof ArrayPredictionContext && b instanceof ArrayPredictionContext) {
				budget = equalsBounded((ArrayPredictionContext) a, (ArrayPredictionContext) b, budget);
				if (budget <= 0) {
					return budget;
				}
				continue;
			}
			if (a instanceof EmptyPredictionContext || b instanceof EmptyPredictionContext
				|| a instanceof SingletonPredictionContext || b instanceof SingletonPredictionContext) {
				return 0;
			}
			return -1;
		}
		return budget;
	}

	/**
	 * Zero-allocation structural equality check against candidate prefix
	 * {@code (candParents[0..count), candStates[0..count))} before slicing
	 * or instantiating a new {@link ArrayPredictionContext}.
	 */
	boolean matchesParts(PredictionContext[] candParents, int[] candStates, int count) {
		int[] r1 = this.returnStates;
		if (r1.length != count) {
			return false;
		}
		if (r1 != candStates) {
			for (int i = 0; i < count; i++) {
				if (r1[i] != candStates[i]) {
					return false;
				}
			}
		}
		PredictionContext[] p1 = this.parents;
		for (int i = 0; i < count; i++) {
			if (!parentEquals(p1[i], candParents[i])) {
				return false;
			}
		}
		return true;
	}

	private static boolean parentEquals(PredictionContext a, PredictionContext b) {
		return a == b || (a.cachedHashCode == b.cachedHashCode && a.equals(b));
	}

	/**
	 * Zero-allocation structural equality check against virtual insertion of
	 * {@code (sp, r)} at index {@code ins} into {@code (aps, rs)}.
	 */
	boolean matchesInsert(PredictionContext[] aps, int[] rs, int ins, PredictionContext sp, int r) {
		final int len = rs.length;
		final int[] r1 = this.returnStates;
		if (r1.length != len + 1 || r1[ins] != r) {
			return false;
		}
		for (int i = 0; i < ins; i++) {
			if (r1[i] != rs[i]) {
				return false;
			}
		}
		for (int i = ins; i < len; i++) {
			if (r1[i + 1] != rs[i]) {
				return false;
			}
		}
		final PredictionContext[] p1 = this.parents;
		if (!parentEquals(p1[ins], sp)) {
			return false;
		}
		for (int i = 0; i < ins; i++) {
			if (!parentEquals(p1[i], aps[i])) {
				return false;
			}
		}
		for (int i = ins; i < len; i++) {
			if (!parentEquals(p1[i + 1], aps[i])) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Zero-allocation structural equality check against virtual replacement of
	 * {@code aps[idx]} with {@code merged} preserving {@code rs}.
	 */
	boolean matchesReplace(PredictionContext[] aps, int[] rs, int idx, PredictionContext merged) {
		final int len = rs.length;
		final int[] r1 = this.returnStates;
		if (r1.length != len) {
			return false;
		}
		if (r1 != rs) {
			for (int i = 0; i < len; i++) {
				if (r1[i] != rs[i]) {
					return false;
				}
			}
		}
		final PredictionContext[] p1 = this.parents;
		if (!parentEquals(p1[idx], merged)) {
			return false;
		}
		for (int i = 0; i < idx; i++) {
			if (!parentEquals(p1[i], aps[i])) {
				return false;
			}
		}
		for (int i = idx + 1; i < len; i++) {
			if (!parentEquals(p1[i], aps[i])) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Direct-array {@code Array + Array} join that defers allocating merged
	 * {@code parentsList}/{@code returnStatesList} arrays until both
	 * {@code canReturnLeft} and {@code canReturnRight} become {@code false},
	 * yielding zero heap allocations whenever one array subsumes the other.
	 */
	static PredictionContext joinArrays(@NotNull ArrayPredictionContext a0,
										@NotNull ArrayPredictionContext a1,
										@NotNull PredictionContextCache contextCache)
	{
		final int[] r0 = a0.returnStates;
		final int[] r1 = a1.returnStates;
		final PredictionContext[] p0 = a0.parents;
		final PredictionContext[] p1 = a1.parents;
		final int n0 = r0.length;
		final int n1 = r1.length;

		PredictionContext[] parentsList = null;
		int[] returnStatesList = null;
		int count = 0;
		int i0 = 0;
		int i1 = 0;
		boolean canReturnLeft = true;
		boolean canReturnRight = true;

		while (i0 < n0 && i1 < n1) {
			final int s0 = r0[i0];
			final int s1 = r1[i1];
			final PredictionContext nextP;
			final int nextR;
			final boolean prevLeft = canReturnLeft;
			if (s0 == s1) {
				PredictionContext lp = p0[i0];
				PredictionContext rp = p1[i1];
				nextP = (lp == rp) ? lp : contextCache.join(lp, rp);
				nextR = s0;
				canReturnLeft = canReturnLeft && nextP == lp;
				canReturnRight = canReturnRight && nextP == rp;
				i0++;
				i1++;
			}
			else if (s0 < s1) {
				nextP = p0[i0];
				nextR = s0;
				canReturnRight = false;
				i0++;
			}
			else {
				nextP = p1[i1];
				nextR = s1;
				canReturnLeft = false;
				i1++;
			}
			if (parentsList == null) {
				if (!canReturnLeft && !canReturnRight) {
					parentsList = new PredictionContext[n0 + n1];
					returnStatesList = new int[n0 + n1];
					if (count > 0) {
						System.arraycopy(prevLeft ? p0 : p1, 0, parentsList, 0, count);
						System.arraycopy(prevLeft ? r0 : r1, 0, returnStatesList, 0, count);
					}
					parentsList[count] = nextP;
					returnStatesList[count] = nextR;
				}
			}
			else {
				parentsList[count] = nextP;
				returnStatesList[count] = nextR;
			}
			count++;
		}
		if (i0 < n0) {
			if (parentsList == null) {
				if (canReturnLeft) {
					return a0;
				}
				parentsList = new PredictionContext[n0 + n1];
				returnStatesList = new int[n0 + n1];
				if (count > 0) {
					System.arraycopy(p1, 0, parentsList, 0, count);
					System.arraycopy(r1, 0, returnStatesList, 0, count);
				}
			}
			int rem = n0 - i0;
			System.arraycopy(p0, i0, parentsList, count, rem);
			System.arraycopy(r0, i0, returnStatesList, count, rem);
			count += rem;
			canReturnRight = false;
		}
		else if (i1 < n1) {
			if (parentsList == null) {
				if (canReturnRight) {
					return a1;
				}
				parentsList = new PredictionContext[n0 + n1];
				returnStatesList = new int[n0 + n1];
				if (count > 0) {
					System.arraycopy(p0, 0, parentsList, 0, count);
					System.arraycopy(r0, 0, returnStatesList, 0, count);
				}
			}
			int rem = n1 - i1;
			System.arraycopy(p1, i1, parentsList, count, rem);
			System.arraycopy(r1, i1, returnStatesList, count, rem);
			count += rem;
			canReturnLeft = false;
		}
		if (canReturnLeft) {
			return a0;
		}
		if (canReturnRight) {
			return a1;
		}
		if (count == 0) {
			return EMPTY_FULL;
		}
		return count == 1
			? contextCache.getAsCachedSingleton(parentsList[0], returnStatesList[0])
			: contextCache.getAsCachedArray(parentsList, returnStatesList, count);
	}

	/**
	 * Iterative DAG equality using a flat stride-2 stack and flat stride-2
	 * commutative open-addressed identity pair set (zero {@link java.util.HashSet},
	 * {@link java.util.ArrayDeque}, or pair-wrapper allocations).
	 */
	private static boolean equalsGraph(ArrayPredictionContext rootA, ArrayPredictionContext rootB, int startIdx) {
		PredictionContext[] stack = new PredictionContext[16];
		int top = 0;
		PredictionContext[] p1 = rootA.parents;
		PredictionContext[] p2 = rootB.parents;
		for (int i = startIdx; i < p1.length; i++) {
			PredictionContext a = p1[i];
			PredictionContext b = p2[i];
			if (a != b) {
				if (a.hashCode() != b.hashCode()) {
					return false;
				}
				if (top + 2 > stack.length) {
					stack = Arrays.copyOf(stack, stack.length << 1);
				}
				stack[top++] = a;
				stack[top++] = b;
			}
		}

		// Flat stride-2 commutative open-addressed visited pair table.
		PredictionContext[] visited = new PredictionContext[32]; // 16 pair slots
		int visitedMask = 15;
		int visitedCount = 0;

		while (top > 0) {
			PredictionContext y = stack[--top];
			PredictionContext x = stack[--top];
			while (x instanceof SingletonPredictionContext && y instanceof SingletonPredictionContext) {
				if (x.hashCode() != y.hashCode()) {
					return false;
				}
				SingletonPredictionContext sx = (SingletonPredictionContext) x;
				SingletonPredictionContext sy = (SingletonPredictionContext) y;
				if (sx.returnState != sy.returnState) {
					return false;
				}
				x = sx.parent;
				y = sy.parent;
				if (x == y) {
					break;
				}
			}
			if (x == y) {
				continue;
			}
			if (x.hashCode() != y.hashCode()) {
				return false;
			}
			int xSize = x.size();
			if (xSize == 0) {
				if (!x.equals(y)) {
					return false;
				}
				continue;
			}
			if (xSize != y.size()) {
				return false;
			}
			if ((x instanceof SingletonPredictionContext) != (y instanceof SingletonPredictionContext)) {
				return false;
			}

			// Probe/insert commutative identity pair (x, y) in visited table.
			int slot = mixPairHash(x, y) & visitedMask;
			boolean seen = false;
			while (true) {
				PredictionContext vx = visited[slot << 1];
				if (vx == null) {
					if ((visitedCount + 1) * 4 >= (visitedMask + 1) * 3) {
						visited = growVisited(visited);
						visitedMask = (visited.length >>> 1) - 1;
						slot = mixPairHash(x, y) & visitedMask;
						while (visited[slot << 1] != null) {
							slot = (slot + 1) & visitedMask;
						}
					}
					visited[slot << 1] = x;
					visited[(slot << 1) | 1] = y;
					visitedCount++;
					break;
				}
				PredictionContext vy = visited[(slot << 1) | 1];
				if ((vx == x && vy == y) || (vx == y && vy == x)) {
					seen = true;
					break;
				}
				slot = (slot + 1) & visitedMask;
			}
			if (seen) {
				continue;
			}

			if (x instanceof ArrayPredictionContext && y instanceof ArrayPredictionContext) {
				ArrayPredictionContext ax = (ArrayPredictionContext) x;
				ArrayPredictionContext ay = (ArrayPredictionContext) y;
				int[] rx = ax.returnStates;
				int[] ry = ay.returnStates;
				PredictionContext[] px = ax.parents;
				PredictionContext[] py = ay.parents;
				for (int i = 0; i < xSize; i++) {
					if (rx[i] != ry[i]) {
						return false;
					}
					PredictionContext cx = px[i];
					PredictionContext cy = py[i];
					if (cx != cy) {
						if (cx.hashCode() != cy.hashCode()) {
							return false;
						}
						if (top + 2 > stack.length) {
							stack = Arrays.copyOf(stack, stack.length << 1);
						}
						stack[top++] = cx;
						stack[top++] = cy;
					}
				}
			}
			else {
				for (int i = 0; i < xSize; i++) {
					if (x.getReturnState(i) != y.getReturnState(i)) {
						return false;
					}
					PredictionContext cx = x.getParent(i);
					PredictionContext cy = y.getParent(i);
					if (cx != cy) {
						if (cx.hashCode() != cy.hashCode()) {
							return false;
						}
						if (top + 2 > stack.length) {
							stack = Arrays.copyOf(stack, stack.length << 1);
						}
						stack[top++] = cx;
						stack[top++] = cy;
					}
				}
			}
		}

		return true;
	}

	private static int mixPairHash(PredictionContext x, PredictionContext y) {
		int h = System.identityHashCode(x) ^ System.identityHashCode(y);
		h ^= (h >>> 16);
		h *= 0x85EBCA6B;
		h ^= (h >>> 13);
		return h;
	}

	private static PredictionContext[] growVisited(PredictionContext[] old) {
		int oldSlots = old.length >>> 1;
		int newSlots = oldSlots << 1;
		int newMask = newSlots - 1;
		PredictionContext[] next = new PredictionContext[newSlots << 1];
		for (int i = 0; i < oldSlots; i++) {
			PredictionContext vx = old[i << 1];
			if (vx != null) {
				PredictionContext vy = old[(i << 1) | 1];
				int slot = mixPairHash(vx, vy) & newMask;
				while (next[slot << 1] != null) {
					slot = (slot + 1) & newMask;
				}
				next[slot << 1] = vx;
				next[(slot << 1) | 1] = vy;
			}
		}
		return next;
	}

}
