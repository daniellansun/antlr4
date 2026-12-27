/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.misc.AbstractEqualityComparator;
import org.antlr.v4.runtime.misc.FlexibleHashMap;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentMap;

/**
 * Immutable structural DAG node representing a parser invocation call stack
 * (or set of merged call stacks) for SLL and LL ATN prediction.
 */
public abstract class PredictionContext {
	/**
	 * Shared empty context for SLL (local) prediction.
	 */
	@NotNull
	public static final PredictionContext EMPTY_LOCAL = EmptyPredictionContext.LOCAL_CONTEXT;

	/**
	 * Shared empty context for LL (full) prediction.
	 */
	@NotNull
	public static final PredictionContext EMPTY_FULL = EmptyPredictionContext.FULL_CONTEXT;

	/**
	 * Return-state sentinel for {@link #EMPTY_LOCAL}. Not an ATN state number.
	 */
	public static final int EMPTY_LOCAL_STATE_KEY = Integer.MIN_VALUE;

	/**
	 * Return-state sentinel for an empty full context inside a merged context.
	 * Not an ATN state number.
	 */
	public static final int EMPTY_FULL_STATE_KEY = Integer.MAX_VALUE;

	private static final int INITIAL_HASH = 1;

	/**
	 * Stores the computed hash code of this {@link PredictionContext}. The hash
	 * code is computed in parts to match the following reference algorithm.
	 *
	 * <pre>
	 *  private int referenceHashCode() {
	 *      int hash = {@link MurmurHash#initialize MurmurHash.initialize}({@link #INITIAL_HASH});
	 *
	 *      for (int i = 0; i &lt; {@link #size()}; i++) {
	 *          hash = {@link MurmurHash#update MurmurHash.update}(hash, {@link #getParent getParent}(i));
	 *      }
	 *
	 *      for (int i = 0; i &lt; {@link #size()}; i++) {
	 *          hash = {@link MurmurHash#update MurmurHash.update}(hash, {@link #getReturnState getReturnState}(i));
	 *      }
	 *
	 *      hash = {@link MurmurHash#finish MurmurHash.finish}(hash, 2 * {@link #size()});
	 *      return hash;
	 *  }
	 * </pre>
	 */
	final int cachedHashCode;

	protected PredictionContext(int cachedHashCode) {
		this.cachedHashCode = cachedHashCode;
	}

	protected static int calculateEmptyHashCode() {
		int hash = INITIAL_HASH;
		hash ^= (hash >>> 16);
		hash *= 0x85EBCA6B;
		hash ^= (hash >>> 13);
		hash *= 0xC2B2AE35;
		hash ^= (hash >>> 16);
		return hash;
	}

	protected static int calculateHashCode(PredictionContext parent, int returnState) {
		// Bit-identical inlined 2-word MurmurHash3 matching MurmurHash.initialize(1) -> update(parent) -> update(returnState) -> finish(2).
		int k1 = (parent != null ? parent.cachedHashCode : 0) * 0xCC9E2D51;
		k1 = Integer.rotateLeft(k1, 15) * 0x1B873593;
		int hash = Integer.rotateLeft(INITIAL_HASH ^ k1, 13) * 5 + 0xE6546B64;

		int k2 = returnState * 0xCC9E2D51;
		k2 = Integer.rotateLeft(k2, 15) * 0x1B873593;
		hash = Integer.rotateLeft(hash ^ k2, 13) * 5 + 0xE6546B64;

		hash ^= 8;
		hash ^= (hash >>> 16);
		hash *= 0x85EBCA6B;
		hash ^= (hash >>> 13);
		hash *= 0xC2B2AE35;
		hash ^= (hash >>> 16);
		return hash;
	}

	protected static int calculateHashCode(PredictionContext[] parents, int[] returnStates) {
		return calculateHashCode(parents, returnStates, parents.length);
	}

	static int calculateHashCodePair(PredictionContext p0, int r0, PredictionContext p1, int r1) {
		// Bit-identical inlined 4-word MurmurHash3 matching MurmurHash.initialize(1) -> 4 updates -> finish(4).
		int k0 = (p0 != null ? p0.cachedHashCode : 0) * 0xCC9E2D51;
		k0 = Integer.rotateLeft(k0, 15) * 0x1B873593;
		int hash = Integer.rotateLeft(INITIAL_HASH ^ k0, 13) * 5 + 0xE6546B64;

		int k1 = (p1 != null ? p1.cachedHashCode : 0) * 0xCC9E2D51;
		k1 = Integer.rotateLeft(k1, 15) * 0x1B873593;
		hash = Integer.rotateLeft(hash ^ k1, 13) * 5 + 0xE6546B64;

		int k2 = r0 * 0xCC9E2D51;
		k2 = Integer.rotateLeft(k2, 15) * 0x1B873593;
		hash = Integer.rotateLeft(hash ^ k2, 13) * 5 + 0xE6546B64;

		int k3 = r1 * 0xCC9E2D51;
		k3 = Integer.rotateLeft(k3, 15) * 0x1B873593;
		hash = Integer.rotateLeft(hash ^ k3, 13) * 5 + 0xE6546B64;

		hash ^= 16;
		hash ^= (hash >>> 16);
		hash *= 0x85EBCA6B;
		hash ^= (hash >>> 13);
		hash *= 0xC2B2AE35;
		hash ^= (hash >>> 16);
		return hash;
	}

	static int calculateHashCode(PredictionContext[] parents, int[] returnStates, int count) {
		int hash = MurmurHash.initialize(INITIAL_HASH);

		for (int i = 0; i < count; i++) {
			PredictionContext p = parents[i];
			hash = MurmurHash.update(hash, p != null ? p.cachedHashCode : 0);
		}

		for (int i = 0; i < count; i++) {
			hash = MurmurHash.update(hash, returnStates[i]);
		}

		return MurmurHash.finish(hash, 2 * count);
	}

	static int calculateHashCodeInsert(PredictionContext[] aps, int[] rs, int ins, PredictionContext sp, int r) {
		final int len = rs.length;
		int hash = INITIAL_HASH;
		for (int i = 0; i < ins; i++) {
			PredictionContext p = aps[i];
			hash = MurmurHash.update(hash, p != null ? p.cachedHashCode : 0);
		}
		hash = MurmurHash.update(hash, sp != null ? sp.cachedHashCode : 0);
		for (int i = ins; i < len; i++) {
			PredictionContext p = aps[i];
			hash = MurmurHash.update(hash, p != null ? p.cachedHashCode : 0);
		}
		for (int i = 0; i < ins; i++) {
			hash = MurmurHash.update(hash, rs[i]);
		}
		hash = MurmurHash.update(hash, r);
		for (int i = ins; i < len; i++) {
			hash = MurmurHash.update(hash, rs[i]);
		}
		return MurmurHash.finish(hash, (len + 1) << 1);
	}

	static int calculateHashCodeReplace(PredictionContext[] aps, int[] rs, int idx, PredictionContext merged) {
		final int len = rs.length;
		int hash = INITIAL_HASH;
		for (int i = 0; i < idx; i++) {
			PredictionContext p = aps[i];
			hash = MurmurHash.update(hash, p != null ? p.cachedHashCode : 0);
		}
		hash = MurmurHash.update(hash, merged != null ? merged.cachedHashCode : 0);
		for (int i = idx + 1; i < len; i++) {
			PredictionContext p = aps[i];
			hash = MurmurHash.update(hash, p != null ? p.cachedHashCode : 0);
		}
		for (int i = 0; i < len; i++) {
			hash = MurmurHash.update(hash, rs[i]);
		}
		return MurmurHash.finish(hash, len << 1);
	}

	public abstract int size();

	public abstract int getReturnState(int index);

	public abstract int findReturnState(int returnState);

	@NotNull
	public abstract PredictionContext getParent(int index);

	protected abstract PredictionContext addEmptyContext();

	protected abstract PredictionContext removeEmptyContext();

	public static PredictionContext fromRuleContext(@NotNull ATN atn, @NotNull RuleContext outerContext) {
		return fromRuleContext(atn, outerContext, true);
	}

	public static PredictionContext fromRuleContext(@NotNull ATN atn, @NotNull RuleContext outerContext, boolean fullContext) {
		final PredictionContext base = fullContext ? EMPTY_FULL : EMPTY_LOCAL;
		if (outerContext.isEmpty()) {
			return base;
		}
		// Iterative bottom-up construction prevents StackOverflowError on deep parse trees.
		int[] returnStates = new int[16];
		int depth = 0;
		RuleContext cur = outerContext;
		while (cur != null && !cur.isEmpty()) {
			ATNState state = atn.getCachedState(cur.invokingState);
			RuleTransition transition = (RuleTransition) state.transition(0);
			if (depth == returnStates.length) {
				returnStates = Arrays.copyOf(returnStates, depth << 1);
			}
			returnStates[depth++] = transition.followState.stateNumber;
			cur = cur.parent;
		}
		PredictionContext result = base;
		for (int i = depth - 1; i >= 0; i--) {
			result = result.getChild(returnStates[i]);
		}
		return result;
	}

	/**
	 * Zero-allocation read-only join-semilattice subsumption test: determines
	 * whether {@code join(sup, sub).equals(sup)} without allocating joined
	 * contexts or mutating {@link PredictionContextCache}.
	 *
	 * @return {@code > 0} if {@code sup} definitely subsumes {@code sub},
	 * {@code 0} if {@code sup} definitely does not subsume {@code sub}, or
	 * {@code -1} if the visit budget was exhausted or a custom subclass was
	 * encountered (caller should fall back to {@code contextCache.join}).
	 */
	static int subsumes(@NotNull PredictionContext sup, @NotNull PredictionContext sub) {
		return subsumesBounded(sup, sub, 65);
	}

	private static int subsumesBounded(@NotNull PredictionContext sup, @NotNull PredictionContext sub, int budget) {
		while (true) {
			if (sup == sub || sup == EMPTY_LOCAL) {
				return budget;
			}
			if (sub == EMPTY_LOCAL || sup == EMPTY_FULL) {
				return 0;
			}
			if (sub == EMPTY_FULL) {
				return sup.hasEmpty() ? budget : 0;
			}
			if (sup instanceof SingletonPredictionContext) {
				if (sub instanceof SingletonPredictionContext) {
					SingletonPredictionContext s1 = (SingletonPredictionContext) sup;
					SingletonPredictionContext s2 = (SingletonPredictionContext) sub;
					if (s1.returnState != s2.returnState) {
						return 0;
					}
					sup = s1.parent;
					sub = s2.parent;
					continue;
				}
				if (sub instanceof ArrayPredictionContext) {
					return 0;
				}
				return -1;
			}
			if (sup instanceof ArrayPredictionContext) {
				if (budget <= 1) {
					return -1;
				}
				budget--;
				ArrayPredictionContext aSup = (ArrayPredictionContext) sup;
				if (sub instanceof SingletonPredictionContext) {
					SingletonPredictionContext sSub = (SingletonPredictionContext) sub;
					int idx = ArrayPredictionContext.findReturnState(aSup.returnStates, sSub.returnState);
					if (idx < 0) {
						return 0;
					}
					sup = aSup.parents[idx];
					sub = sSub.parent;
					continue;
				}
				if (sub instanceof ArrayPredictionContext) {
					ArrayPredictionContext aSub = (ArrayPredictionContext) sub;
					int[] rSup = aSup.returnStates;
					int[] rSub = aSub.returnStates;
					int nSup = rSup.length;
					int nSub = rSub.length;
					if (nSup < nSub) {
						return 0;
					}
					PredictionContext[] pSup = aSup.parents;
					PredictionContext[] pSub = aSub.parents;
					int i = 0;
					for (int j = 0; j < nSub; j++) {
						int target = rSub[j];
						while (i < nSup && rSup[i] < target) {
							i++;
						}
						if (i >= nSup || rSup[i] != target) {
							return 0;
						}
						PredictionContext ps = pSup[i];
						PredictionContext pb = pSub[j];
						if (ps != pb) {
							budget = subsumesBounded(ps, pb, budget);
							if (budget <= 0) {
								return budget;
							}
						}
						i++;
					}
					return budget;
				}
				return -1;
			}
			return -1;
		}
	}

	private static PredictionContext addEmptyContext(PredictionContext context) {
		return context.addEmptyContext();
	}

	private static PredictionContext removeEmptyContext(PredictionContext context) {
		return context.removeEmptyContext();
	}

	public static PredictionContext join(PredictionContext context0, PredictionContext context1) {
		return join(context0, context1, PredictionContextCache.UNCACHED);
	}

	/*package*/ static PredictionContext join(@NotNull final PredictionContext context0, @NotNull final PredictionContext context1, @NotNull PredictionContextCache contextCache) {
		if (context0 == context1) {
			return context0;
		}

		final Class<?> c0 = context0.getClass();
		final Class<?> c1 = context1.getClass();
		if (c0 == SingletonPredictionContext.class) {
			if (c1 == SingletonPredictionContext.class) {
				final SingletonPredictionContext s0 = (SingletonPredictionContext) context0;
				final SingletonPredictionContext s1 = (SingletonPredictionContext) context1;
				final int r0 = s0.returnState;
				final int r1 = s1.returnState;
				if (r0 == r1) {
					PredictionContext merged = contextCache.join(s0.parent, s1.parent);
					if (merged == s0.parent) {
						return s0;
					}
					if (merged == s1.parent) {
						return s1;
					}
					return contextCache.getAsCachedSingleton(merged, r0);
				}
				if (r0 < r1) {
					return contextCache.getAsCachedPair(s0.parent, r0, s1.parent, r1);
				}
				return contextCache.getAsCachedPair(s1.parent, r1, s0.parent, r0);
			}
			if (c1 == ArrayPredictionContext.class) {
				return joinArrayAndSingleton((ArrayPredictionContext) context1, (SingletonPredictionContext) context0, contextCache);
			}
		}
		else if (c0 == ArrayPredictionContext.class) {
			if (c1 == SingletonPredictionContext.class) {
				return joinArrayAndSingleton((ArrayPredictionContext) context0, (SingletonPredictionContext) context1, contextCache);
			}
			if (c1 == ArrayPredictionContext.class) {
				return ArrayPredictionContext.joinArrays((ArrayPredictionContext) context0, (ArrayPredictionContext) context1, contextCache);
			}
		}

		if (context0.isEmpty()) {
			return isEmptyLocal(context0) ? context0 : addEmptyContext(context1);
		} else if (context1.isEmpty()) {
			return isEmptyLocal(context1) ? context1 : addEmptyContext(context0);
		}

		return joinGeneral(context0, context1, contextCache);
	}

	private static PredictionContext joinGeneral(@NotNull final PredictionContext context0,
												 @NotNull final PredictionContext context1,
												 @NotNull final PredictionContextCache contextCache)
	{
		final int context0size = context0.size();
		final int context1size = context1.size();
		if (context0size == 1 && context1size == 1) {
			final int r0 = context0.getReturnState(0);
			final int r1 = context1.getReturnState(0);
			if (r0 == r1) {
				PredictionContext merged = contextCache.join(context0.getParent(0), context1.getParent(0));
				if (merged == context0.getParent(0)) {
					return context0;
				}
				if (merged == context1.getParent(0)) {
					return context1;
				}
				return contextCache.getAsCachedSingleton(merged, r0);
			}
			if (r0 < r1) {
				return contextCache.getAsCachedPair(context0.getParent(0), r0, context1.getParent(0), r1);
			}
			return contextCache.getAsCachedPair(context1.getParent(0), r1, context0.getParent(0), r0);
		}

		int count = 0;
		PredictionContext[] parentsList = new PredictionContext[context0size + context1size];
		int[] returnStatesList = new int[parentsList.length];
		int leftIndex = 0;
		int rightIndex = 0;
		boolean canReturnLeft = true;
		boolean canReturnRight = true;
		while (leftIndex < context0size && rightIndex < context1size) {
			final int context0ReturnState = context0.getReturnState(leftIndex);
			final int context1ReturnState = context1.getReturnState(rightIndex);
			if (context0ReturnState == context1ReturnState) {
				PredictionContext lp = context0.getParent(leftIndex);
				PredictionContext rp = context1.getParent(rightIndex);
				PredictionContext merged = (lp == rp) ? lp : contextCache.join(lp, rp);
				parentsList[count] = merged;
				returnStatesList[count] = context0ReturnState;
				canReturnLeft = canReturnLeft && merged == lp;
				canReturnRight = canReturnRight && merged == rp;
				leftIndex++;
				rightIndex++;
			}
			else if (context0ReturnState < context1ReturnState) {
				parentsList[count] = context0.getParent(leftIndex);
				returnStatesList[count] = context0ReturnState;
				canReturnRight = false;
				leftIndex++;
			}
			else {
				parentsList[count] = context1.getParent(rightIndex);
				returnStatesList[count] = context1ReturnState;
				canReturnLeft = false;
				rightIndex++;
			}
			count++;
		}
		while (leftIndex < context0size) {
			parentsList[count] = context0.getParent(leftIndex);
			returnStatesList[count] = context0.getReturnState(leftIndex);
			leftIndex++;
			canReturnRight = false;
			count++;
		}
		while (rightIndex < context1size) {
			parentsList[count] = context1.getParent(rightIndex);
			returnStatesList[count] = context1.getReturnState(rightIndex);
			rightIndex++;
			canReturnLeft = false;
			count++;
		}
		if (canReturnLeft) {
			return context0;
		}
		if (canReturnRight) {
			return context1;
		}
		if (count == 0) {
			return EMPTY_FULL;
		}
		return count == 1
			? contextCache.getAsCachedSingleton(parentsList[0], returnStatesList[0])
			: contextCache.getAsCachedArray(parentsList, returnStatesList, count);
	}

	private static PredictionContext joinArrayAndSingleton(@NotNull ArrayPredictionContext arr,
														   @NotNull SingletonPredictionContext single,
														   @NotNull PredictionContextCache contextCache)
	{
		final int r = single.returnState;
		final PredictionContext sp = single.parent;
		final int[] rs = arr.returnStates;
		final PredictionContext[] aps = arr.parents;
		final int idx = ArrayPredictionContext.findReturnState(rs, r);
		if (idx >= 0) {
			return joinArrayAndSingletonMatch(arr, aps, rs, idx, sp, contextCache);
		}
		final int ins = ~idx;
		if (contextCache.isEnableCache()) {
			return contextCache.getAsCachedArrayInsertCached(aps, rs, ins, sp, r);
		}
		final int len = rs.length;
		if (len > 4) {
			return PredictionContextCache.buildInsertedArrayLarge(
				aps, rs, ins, sp, r, calculateHashCodeInsert(aps, rs, ins, sp, r));
		}
		final PredictionContext[] nextParents = new PredictionContext[len + 1];
		final int[] nextStates = new int[len + 1];
		for (int i = 0; i < ins; i++) {
			nextParents[i] = aps[i];
			nextStates[i] = rs[i];
		}
		nextParents[ins] = sp;
		nextStates[ins] = r;
		for (int i = ins; i < len; i++) {
			nextParents[i + 1] = aps[i];
			nextStates[i + 1] = rs[i];
		}
		return new ArrayPredictionContext(nextParents, nextStates);
	}

	private static PredictionContext joinArrayAndSingletonMatch(@NotNull ArrayPredictionContext arr,
																@NotNull PredictionContext[] aps,
																@NotNull int[] rs,
																int idx,
																@NotNull PredictionContext sp,
																@NotNull PredictionContextCache contextCache)
	{
		PredictionContext ap = aps[idx];
		PredictionContext merged = (ap == sp) ? ap : contextCache.join(ap, sp);
		if (merged == ap) {
			return arr;
		}
		return contextCache.getAsCachedArrayReplace(aps, rs, idx, merged);
	}

	public static boolean isEmptyLocal(PredictionContext context) {
		return context == EMPTY_LOCAL;
	}

	public static PredictionContext getCachedContext(
		@NotNull PredictionContext context,
		@NotNull ConcurrentMap<PredictionContext, PredictionContext> contextCache,
		@NotNull PredictionContext.IdentityHashMap visited) {
		if (context.isEmpty()) {
			return context;
		}

		PredictionContext existing = visited.get(context);
		if (existing != null) {
			return existing;
		}

		existing = contextCache.get(context);
		if (existing != null) {
			visited.put(context, existing);
			return existing;
		}

		boolean changed = false;
		final int size = context.size();
		PredictionContext[] parents = null;
		for (int i = 0; i < size; i++) {
			PredictionContext parent = getCachedContext(context.getParent(i), contextCache, visited);
			if (changed || parent != context.getParent(i)) {
				if (!changed) {
					parents = new PredictionContext[size];
					for (int j = 0; j < size; j++) {
						parents[j] = context.getParent(j);
					}

					changed = true;
				}

				parents[i] = parent;
			}
		}

		if (!changed) {
			existing = contextCache.putIfAbsent(context, context);
			PredictionContext canonical = existing != null ? existing : context;
			visited.put(context, canonical);
			// Return the cache winner so later identity checks see one node.
			return canonical;
		}

		// We know parents.length>0 because context.isEmpty() is checked at the beginning of the method.
		PredictionContext updated;
		if (parents.length == 1) {
			updated = new SingletonPredictionContext(parents[0], context.getReturnState(0));
		}
		else {
			ArrayPredictionContext arrayPredictionContext = (ArrayPredictionContext)context;
			updated = new ArrayPredictionContext(parents, arrayPredictionContext.returnStates, context.cachedHashCode);
		}

		existing = contextCache.putIfAbsent(updated, updated);
		PredictionContext canonical = existing != null ? existing : updated;
		visited.put(updated, canonical);
		visited.put(context, canonical);

		return canonical;
	}

	/**
	 * Package-private fast path for {@link ATN#getCachedContext(PredictionContext)}
	 * after an initial {@code isEmpty()} and {@code contextCache.get(context)}
	 * check has missed. Walks pure {@link SingletonPredictionContext} chains
	 * iteratively without allocating a visited map, and uses an internal
	 * {@link ContextIdentityMap} only if an {@link ArrayPredictionContext} is reached.
	 */
	static PredictionContext getCachedContextInternal(
		@NotNull PredictionContext context,
		@NotNull ConcurrentContextInterner contextCache)
	{
		return getCachedContextInternal(context, contextCache, null);
	}

	static PredictionContext getCachedContextInternal(
		@NotNull PredictionContext context,
		@NotNull ConcurrentMap<PredictionContext, PredictionContext> contextCache)
	{
		if (context.isEmpty()) {
			return context;
		}
		PredictionContext existing = contextCache.get(context);
		if (existing != null) {
			return existing;
		}
		return getCachedContext(context, contextCache, new IdentityHashMap());
	}

	/**
	 * Variant accepting an optional caller-owned {@link ContextIdentityMap} so
	 * {@link ATNConfigSet#optimizeConfigs} shares memoization across sibling configs.
	 */
	static PredictionContext getCachedContextInternal(
		@NotNull PredictionContext context,
		@NotNull ConcurrentContextInterner contextCache,
		@Nullable ContextIdentityMap sharedVisited)
	{
		if (context instanceof SingletonPredictionContext) {
			SingletonPredictionContext head = (SingletonPredictionContext) context;
			PredictionContext parent = head.parent;
			if (parent.isEmpty()) {
				PredictionContext canonical = contextCache.internAfterMiss(head);
				if (sharedVisited != null) {
					sharedVisited.put(head, canonical);
				}
				return canonical;
			}
			PredictionContext hit = sharedVisited != null ? sharedVisited.get(parent) : null;
			if (hit == null) {
				hit = contextCache.get(parent);
				if (hit != null && sharedVisited != null) {
					sharedVisited.put(parent, hit);
				}
			}
			if (hit != null) {
				PredictionContext candidate = hit == parent
					? head
					: new SingletonPredictionContext(hit, head.returnState, head.hashCode());
				PredictionContext canonical = contextCache.internAfterMiss(candidate);
				if (sharedVisited != null) {
					sharedVisited.put(head, canonical);
				}
				return canonical;
			}
			// Walk pure singleton chain iteratively without allocating a visited map.
			SingletonPredictionContext[] chain = new SingletonPredictionContext[8];
			int depth = 0;
			chain[depth++] = head;
			PredictionContext cur = parent;
			PredictionContext canonicalParent;
			while (true) {
				if (cur.isEmpty()) {
					canonicalParent = cur;
					break;
				}
				if (!(cur instanceof SingletonPredictionContext)) {
					ContextIdentityMap visited = sharedVisited != null ? sharedVisited : new ContextIdentityMap(8);
					canonicalParent = getCachedContextVisitedMissed(cur, contextCache, visited);
					break;
				}
				SingletonPredictionContext sc = (SingletonPredictionContext) cur;
				if (depth == chain.length) {
					chain = Arrays.copyOf(chain, chain.length << 1);
				}
				chain[depth++] = sc;
				PredictionContext next = sc.parent;
				if (next.isEmpty()) {
					canonicalParent = next;
					break;
				}
				PredictionContext cachedNext = sharedVisited != null ? sharedVisited.get(next) : null;
				if (cachedNext != null) {
					canonicalParent = cachedNext;
					break;
				}
				cachedNext = contextCache.get(next);
				if (cachedNext != null) {
					if (sharedVisited != null) {
						sharedVisited.put(next, cachedNext);
					}
					canonicalParent = cachedNext;
					break;
				}
				cur = next;
			}

			for (int i = depth - 1; i >= 0; i--) {
				SingletonPredictionContext node = chain[i];
				PredictionContext candidate = canonicalParent == node.parent
					? node
					: new SingletonPredictionContext(canonicalParent, node.returnState, node.hashCode());
				canonicalParent = contextCache.internAfterMiss(candidate);
				if (sharedVisited != null) {
					sharedVisited.put(node, canonicalParent);
				}
			}
			return canonicalParent;
		}
		ContextIdentityMap visited = sharedVisited != null ? sharedVisited : new ContextIdentityMap(8);
		return getCachedContextVisitedMissed(context, contextCache, visited);
	}

	private static PredictionContext getCachedContextVisited(
		@NotNull PredictionContext context,
		@NotNull ConcurrentContextInterner contextCache,
		@NotNull ContextIdentityMap visited)
	{
		if (context.isEmpty()) {
			return context;
		}

		PredictionContext existing = visited.get(context);
		if (existing != null) {
			return existing;
		}

		existing = contextCache.get(context);
		if (existing != null) {
			visited.put(context, existing);
			return existing;
		}

		return getCachedContextVisitedMissed(context, contextCache, visited);
	}

	private static PredictionContext getCachedContextVisitedMissed(
		@NotNull PredictionContext context,
		@NotNull ConcurrentContextInterner contextCache,
		@NotNull ContextIdentityMap visited)
	{
		if (context instanceof SingletonPredictionContext) {
			SingletonPredictionContext head = (SingletonPredictionContext) context;
			PredictionContext origParent = head.parent;
			if (!(origParent instanceof SingletonPredictionContext)) {
				PredictionContext parent = getCachedContextVisited(origParent, contextCache, visited);
				PredictionContext candidate = (parent == origParent)
					? head
					: new SingletonPredictionContext(parent, head.returnState, head.hashCode());
				PredictionContext canonical = contextCache.internAfterMiss(candidate);
				visited.put(head, canonical);
				if (candidate != head) {
					visited.put(candidate, canonical);
				}
				return canonical;
			}
			// Iteratively unwind deep singleton chains to prevent StackOverflowError (S3).
			SingletonPredictionContext[] chain = new SingletonPredictionContext[8];
			int depth = 0;
			chain[depth++] = head;
			PredictionContext cur = origParent;
			PredictionContext canonicalParent;
			while (true) {
				if (cur.isEmpty()) {
					canonicalParent = cur;
					break;
				}
				PredictionContext hit = visited.get(cur);
				if (hit != null) {
					canonicalParent = hit;
					break;
				}
				hit = contextCache.get(cur);
				if (hit != null) {
					visited.put(cur, hit);
					canonicalParent = hit;
					break;
				}
				if (!(cur instanceof SingletonPredictionContext)) {
					canonicalParent = getCachedContextVisitedMissed(cur, contextCache, visited);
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
				PredictionContext candidate = (canonicalParent == node.parent)
					? node
					: new SingletonPredictionContext(canonicalParent, node.returnState, node.hashCode());
				canonicalParent = contextCache.internAfterMiss(candidate);
				visited.put(node, canonicalParent);
				if (candidate != node) {
					visited.put(candidate, canonicalParent);
				}
			}
			return canonicalParent;
		}

		boolean changed = false;
		final int size = context.size();
		PredictionContext[] parents = null;
		if (context instanceof ArrayPredictionContext) {
			ArrayPredictionContext apc = (ArrayPredictionContext) context;
			PredictionContext[] origParents = apc.parents;
			for (int i = 0; i < size; i++) {
				PredictionContext origParent = origParents[i];
				PredictionContext parent = getCachedContextVisited(origParent, contextCache, visited);
				if (changed || parent != origParent) {
					if (!changed) {
						parents = origParents.clone();
						changed = true;
					}
					parents[i] = parent;
				}
			}
		}
		else {
			for (int i = 0; i < size; i++) {
				PredictionContext origParent = context.getParent(i);
				PredictionContext parent = getCachedContextVisited(origParent, contextCache, visited);
				if (changed || parent != origParent) {
					if (!changed) {
						parents = new PredictionContext[size];
						for (int j = 0; j < size; j++) {
							parents[j] = context.getParent(j);
						}
						changed = true;
					}
					parents[i] = parent;
				}
			}
		}

		if (!changed) {
			PredictionContext canonical = contextCache.internAfterMiss(context);
			visited.put(context, canonical);
			return canonical;
		}

		PredictionContext updated;
		if (parents.length == 1) {
			updated = new SingletonPredictionContext(parents[0], context.getReturnState(0));
		}
		else {
			ArrayPredictionContext arrayPredictionContext = (ArrayPredictionContext) context;
			updated = new ArrayPredictionContext(parents, arrayPredictionContext.returnStates, context.cachedHashCode);
		}

		PredictionContext canonical = contextCache.internAfterMiss(updated);
		visited.put(updated, canonical);
		visited.put(context, canonical);
		return canonical;
	}

	public PredictionContext appendContext(int returnContext, PredictionContextCache contextCache) {
		return appendContext(PredictionContext.EMPTY_FULL.getChild(returnContext), contextCache);
	}

	public abstract PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache);

	public PredictionContext getChild(int returnState) {
		return new SingletonPredictionContext(this, returnState);
	}

	public abstract boolean isEmpty();

	public abstract boolean hasEmpty();

	@Override
	public final int hashCode() {
		return cachedHashCode;
	}

	@Override
	public abstract boolean equals(Object o);

	//@Override
	//public String toString() {
	//	return toString(null, Integer.MAX_VALUE);
	//}

	public String[] toStrings(Recognizer<?, ?> recognizer, int currentState) {
		return toStrings(recognizer, PredictionContext.EMPTY_FULL, currentState);
	}

	public String[] toStrings(Recognizer<?, ?> recognizer, PredictionContext stop, int currentState) {
		List<String> result = new ArrayList<>();

		outer:
		for (long perm = 0L; ; perm++) {
			int offset = 0;
			boolean last = true;
			PredictionContext p = this;
			int stateNumber = currentState;
			StringBuilder localBuffer = new StringBuilder();
			localBuffer.append("[");
			while ( !p.isEmpty() && p != stop ) {
				int index = 0;
				if (p.size() > 1) {
					int bits = 1;
					while ((1 << bits) < p.size()) {
						bits++;
					}
					if (offset + bits > 63) {
						// Exceeds permutation bit width; stop enumeration safely instead of wrapping.
						last = true;
						break;
					}
					long mask = (1L << bits) - 1L;
					index = (int) ((perm >>> offset) & mask);
					last &= index >= p.size() - 1;
					if (index >= p.size()) {
						continue outer;
					}
					offset += bits;
				}

				if ( recognizer!=null ) {
					if (localBuffer.length() > 1) {
						// first char is '[', if more than that this isn't the first rule
						localBuffer.append(' ');
					}

					ATN atn = recognizer.getATN();
					ATNState s = atn.states.get(stateNumber);
					String ruleName = recognizer.getRuleNames()[s.ruleIndex];
					localBuffer.append(ruleName);
				}
				else if ( p.getReturnState(index)!=EMPTY_FULL_STATE_KEY ) {
					if ( !p.isEmpty() ) {
						if (localBuffer.length() > 1) {
							// first char is '[', if more than that this isn't the first rule
							localBuffer.append(' ');
						}

						localBuffer.append(p.getReturnState(index));
					}
				}
				stateNumber = p.getReturnState(index);
				p = p.getParent(index);
			}
			localBuffer.append("]");
			result.add(localBuffer.toString());

			if (last) {
				break;
			}
		}

		return result.toArray(new String[0]);
	}

	public static final class IdentityHashMap extends FlexibleHashMap<PredictionContext, PredictionContext> {

		public IdentityHashMap() {
			super(IdentityEqualityComparator.INSTANCE);
		}
	}

	public static final class IdentityEqualityComparator extends AbstractEqualityComparator<PredictionContext> {
		public static final IdentityEqualityComparator INSTANCE = new IdentityEqualityComparator();

		private IdentityEqualityComparator() {
		}

		@Override
		public int hashCode(PredictionContext obj) {
			return obj.hashCode();
		}

		@Override
		public boolean equals(PredictionContext a, PredictionContext b) {
			return a == b;
		}
	}
}
