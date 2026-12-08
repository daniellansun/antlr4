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

public abstract class PredictionContext {
	@NotNull
	public static final PredictionContext EMPTY_LOCAL = EmptyPredictionContext.LOCAL_CONTEXT;
	@NotNull
	public static final PredictionContext EMPTY_FULL = EmptyPredictionContext.FULL_CONTEXT;

	public static final int EMPTY_LOCAL_STATE_KEY = Integer.MIN_VALUE;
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
	private final int cachedHashCode;

	protected PredictionContext(int cachedHashCode) {
		this.cachedHashCode = cachedHashCode;
	}

	protected static int calculateEmptyHashCode() {
		int hash = MurmurHash.initialize(INITIAL_HASH);
		hash = MurmurHash.finish(hash, 0);
		return hash;
	}

	protected static int calculateHashCode(PredictionContext parent, int returnState) {
		int hash = MurmurHash.initialize(INITIAL_HASH);
		hash = MurmurHash.update(hash, parent);
		hash = MurmurHash.update(hash, returnState);
		hash = MurmurHash.finish(hash, 2);
		return hash;
	}

	protected static int calculateHashCode(PredictionContext[] parents, int[] returnStates) {
		return calculateHashCode(parents, returnStates, parents.length);
	}

	static int calculateHashCodePair(PredictionContext p0, int r0, PredictionContext p1, int r1) {
		int hash = MurmurHash.initialize(INITIAL_HASH);
		hash = MurmurHash.update(hash, p0);
		hash = MurmurHash.update(hash, p1);
		hash = MurmurHash.update(hash, r0);
		hash = MurmurHash.update(hash, r1);
		return MurmurHash.finish(hash, 4);
	}

	static int calculateHashCode(PredictionContext[] parents, int[] returnStates, int count) {
		int hash = MurmurHash.initialize(INITIAL_HASH);

		for (int i = 0; i < count; i++) {
			hash = MurmurHash.update(hash, parents[i]);
		}

		for (int i = 0; i < count; i++) {
			hash = MurmurHash.update(hash, returnStates[i]);
		}

		return MurmurHash.finish(hash, 2 * count);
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
		if (outerContext.isEmpty()) {
			return fullContext ? EMPTY_FULL : EMPTY_LOCAL;
		}

		PredictionContext parent;
		if (outerContext.parent != null) {
			parent = PredictionContext.fromRuleContext(atn, outerContext.parent, fullContext);
		} else {
			parent = fullContext ? EMPTY_FULL : EMPTY_LOCAL;
		}

		ATNState state = atn.states.get(outerContext.invokingState);
		RuleTransition transition = (RuleTransition)state.transition(0);
		return parent.getChild(transition.followState.stateNumber);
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

		if (context0.isEmpty()) {
			return isEmptyLocal(context0) ? context0 : addEmptyContext(context1);
		} else if (context1.isEmpty()) {
			return isEmptyLocal(context1) ? context1 : addEmptyContext(context0);
		}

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

		// Fast path for Array + Singleton (or Singleton + Array): avoids
		// allocating temporary merge arrays when the singleton is absorbed
		// by the array, and shares immutable returnStates when updating in place.
		if (context1size == 1 && context0.getClass() == ArrayPredictionContext.class
			&& context1.getClass() == SingletonPredictionContext.class) {
			return joinArrayAndSingleton((ArrayPredictionContext) context0, (SingletonPredictionContext) context1, contextCache);
		}
		if (context0size == 1 && context1.getClass() == ArrayPredictionContext.class
			&& context0.getClass() == SingletonPredictionContext.class) {
			return joinArrayAndSingleton((ArrayPredictionContext) context1, (SingletonPredictionContext) context0, contextCache);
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
		final int idx = ArrayPredictionContext.findReturnState(rs, r);
		if (idx >= 0) {
			PredictionContext ap = arr.parents[idx];
			PredictionContext merged = (ap == sp) ? ap : contextCache.join(ap, sp);
			if (merged == ap) {
				return arr;
			}
			PredictionContext[] nextParents = arr.parents.clone();
			nextParents[idx] = merged;
			return contextCache.getAsCachedArray(nextParents, rs, nextParents.length);
		}
		final int ins = -(idx + 1);
		final int len = rs.length;
		final PredictionContext[] nextParents = new PredictionContext[len + 1];
		final int[] nextStates = new int[len + 1];
		if (ins > 0) {
			System.arraycopy(arr.parents, 0, nextParents, 0, ins);
			System.arraycopy(rs, 0, nextStates, 0, ins);
		}
		nextParents[ins] = sp;
		nextStates[ins] = r;
		if (ins < len) {
			System.arraycopy(arr.parents, ins, nextParents, ins + 1, len - ins);
			System.arraycopy(rs, ins, nextStates, ins + 1, len - ins);
		}
		return contextCache.getAsCachedArray(nextParents, nextStates, len + 1);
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
					: new SingletonPredictionContext(hit, head.returnState);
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
					canonicalParent = getCachedContextHppcMissed(cur, contextCache, visited);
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
					: new SingletonPredictionContext(canonicalParent, node.returnState);
				canonicalParent = contextCache.internAfterMiss(candidate);
				if (sharedVisited != null) {
					sharedVisited.put(node, canonicalParent);
				}
			}
			return canonicalParent;
		}
		ContextIdentityMap visited = sharedVisited != null ? sharedVisited : new ContextIdentityMap(8);
		return getCachedContextHppcMissed(context, contextCache, visited);
	}

	private static PredictionContext getCachedContextHppc(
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

		return getCachedContextHppcMissed(context, contextCache, visited);
	}

	private static PredictionContext getCachedContextHppcMissed(
		@NotNull PredictionContext context,
		@NotNull ConcurrentContextInterner contextCache,
		@NotNull ContextIdentityMap visited)
	{
		if (context instanceof SingletonPredictionContext) {
			SingletonPredictionContext sc = (SingletonPredictionContext) context;
			PredictionContext origParent = sc.parent;
			PredictionContext parent = getCachedContextHppc(origParent, contextCache, visited);
			PredictionContext candidate = (parent == origParent)
				? sc
				: new SingletonPredictionContext(parent, sc.returnState);
			PredictionContext canonical = contextCache.internAfterMiss(candidate);
			visited.put(context, canonical);
			if (candidate != context) {
				visited.put(candidate, canonical);
			}
			return canonical;
		}

		boolean changed = false;
		final int size = context.size();
		PredictionContext[] parents = null;
		if (context instanceof ArrayPredictionContext) {
			ArrayPredictionContext apc = (ArrayPredictionContext) context;
			PredictionContext[] origParents = apc.parents;
			for (int i = 0; i < size; i++) {
				PredictionContext origParent = origParents[i];
				PredictionContext parent = getCachedContextHppc(origParent, contextCache, visited);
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
				PredictionContext parent = getCachedContextHppc(origParent, contextCache, visited);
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
