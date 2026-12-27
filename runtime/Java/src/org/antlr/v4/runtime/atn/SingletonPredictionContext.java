/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Single-edge parser call-stack node linking a {@link #parent} context with
 * its single follow {@link #returnState}.
 */
public class SingletonPredictionContext extends PredictionContext {

	/**
	 * Call stack above this edge.
	 */
	@NotNull
	public final PredictionContext parent;

	/**
	 * Follow state entered when this edge returns. Not an empty-context sentinel.
	 */
	public final int returnState;

	/*package*/ SingletonPredictionContext(@NotNull PredictionContext parent, int returnState) {
		this(parent, returnState, calculateHashCode(parent, returnState));
	}

	/*package*/ SingletonPredictionContext(@NotNull PredictionContext parent, int returnState, int hashCode) {
		super(hashCode);
		assert returnState != EMPTY_FULL_STATE_KEY && returnState != EMPTY_LOCAL_STATE_KEY;
		this.parent = parent;
		this.returnState = returnState;
	}

	/**
	 * Returns {@link #parent}. Only index 0 is valid.
	 *
	 * @param index edge index; must be 0
	 * @return {@link #parent}
	 */
	@Override
	public PredictionContext getParent(int index) {
		assert index == 0;
		return parent;
	}

	/**
	 * Returns {@link #returnState}. Only index 0 is valid.
	 *
	 * @param index edge index; must be 0
	 * @return {@link #returnState}
	 */
	@Override
	public int getReturnState(int index) {
		assert index == 0;
		return returnState;
	}

	/**
	 * Returns 0 when {@code returnState} is this edge's return state.
	 *
	 * @param returnState return state to find
	 * @return {@code 0} when it matches, otherwise {@code -1}
	 */
	@Override
	public int findReturnState(int returnState) {
		return this.returnState == returnState ? 0 : -1;
	}

	/**
	 * A singleton context has one edge.
	 *
	 * @return {@code 1}
	 */
	@Override
	public int size() {
		return 1;
	}

	/**
	 * A singleton context is not empty.
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean isEmpty() {
		return false;
	}

	/**
	 * A singleton context does not include the empty context.
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean hasEmpty() {
		return false;
	}

	/**
	 * Appends {@code suffix} to {@link #parent} and rebuilds this return state above it.
	 *
	 * @param suffix context appended above the parent
	 * @param contextCache cache that interns the result
	 * @return the appended context
	 */
	@Override
	public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) {
		return contextCache.getChild(parent.appendContext(suffix, contextCache), returnState);
	}

	/**
	 * Returns an array context that adds {@link PredictionContext#EMPTY_FULL}
	 * beside this edge.
	 *
	 * @return the two-edge context
	 */
	@Override
	protected PredictionContext addEmptyContext() {
		PredictionContext[] parents = new PredictionContext[] { parent, EMPTY_FULL };
		int[] returnStates = new int[] { returnState, EMPTY_FULL_STATE_KEY };
		return new ArrayPredictionContext(parents, returnStates);
	}

	/**
	 * A singleton context has no empty edge to remove.
	 *
	 * @return {@code this}
	 */
	@Override
	protected PredictionContext removeEmptyContext() {
		return this;
	}

	/**
	 * Walks both singleton chains. Equal when every return state matches and the
	 * parents are the same object or compare equal.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o} is the same singleton chain
	 */
	@Override
	public boolean equals(Object o) {
		if (o == this) {
			return true;
		}
		if (!(o instanceof SingletonPredictionContext)) {
			return false;
		}
		PredictionContext a = this;
		PredictionContext b = (PredictionContext) o;
		while (true) {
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
				return true;
			}
			if (!(a instanceof SingletonPredictionContext) || !(b instanceof SingletonPredictionContext)) {
				return a.equals(b);
			}
		}
	}

}
