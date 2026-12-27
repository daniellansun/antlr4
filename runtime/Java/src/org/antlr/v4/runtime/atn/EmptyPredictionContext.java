/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.Recognizer;

/**
 * Empty prediction context. {@link #LOCAL_CONTEXT} is the SLL root and
 * {@link #FULL_CONTEXT} is the LL root. Both have size {@code 0}.
 */
public final class EmptyPredictionContext extends PredictionContext {
	/**
	 * Shared empty context for SLL (local) prediction.
	 * {@link #isFullContext()} is {@code false}.
	 */
	public static final EmptyPredictionContext LOCAL_CONTEXT = new EmptyPredictionContext(false);

	/**
	 * Shared empty context for LL (full) prediction.
	 * {@link #isFullContext()} is {@code true}.
	 */
	public static final EmptyPredictionContext FULL_CONTEXT = new EmptyPredictionContext(true);

	private final boolean fullContext;

	private EmptyPredictionContext(boolean fullContext) {
		super(calculateEmptyHashCode());
		this.fullContext = fullContext;
	}

	/**
	 * Returns whether this is the full (LL) empty context.
	 *
	 * @return {@code true} for {@link #FULL_CONTEXT}; {@code false} for
	 * {@link #LOCAL_CONTEXT}
	 */
	public boolean isFullContext() {
		return fullContext;
	}

	/**
	 * Returns this empty context. Adding empty to empty is a no-op.
	 *
	 * @return {@code this}
	 */
	@Override
	protected PredictionContext addEmptyContext() {
		return this;
	}

	/**
	 * Rejects removal of the empty context from itself.
	 *
	 * @return nothing
	 * @throws UnsupportedOperationException always
	 */
	@Override
	protected PredictionContext removeEmptyContext() {
		throw new UnsupportedOperationException("Cannot remove the empty context from itself.");
	}

	/**
	 * There is no parent. An empty context has no edges.
	 *
	 * @param index edge index
	 * @return nothing
	 * @throws IndexOutOfBoundsException always
	 */
	@Override
	public PredictionContext getParent(int index) {
		throw new IndexOutOfBoundsException();
	}

	/**
	 * There is no return state. An empty context has no edges.
	 *
	 * @param index edge index
	 * @return nothing
	 * @throws IndexOutOfBoundsException always
	 */
	@Override
	public int getReturnState(int index) {
		throw new IndexOutOfBoundsException();
	}

	/**
	 * An empty context contains no return state.
	 *
	 * @param returnState return state to search for
	 * @return {@code -1}
	 */
	@Override
	public int findReturnState(int returnState) {
		return -1;
	}

	/**
	 * Returns {@code 0}. An empty context has no parent/return-state pairs.
	 *
	 * @return {@code 0}
	 */
	@Override
	public int size() {
		return 0;
	}

	/**
	 * Returns the singleton child of this empty context cached for
	 * {@code returnContext}.
	 *
	 * @param returnContext follow-state number pushed above this empty context
	 * @param contextCache cache that interns the child
	 * @return {@code contextCache.getChild(this, returnContext)}
	 */
	@Override
	public PredictionContext appendContext(int returnContext, PredictionContextCache contextCache) {
		return contextCache.getChild(this, returnContext);
	}

	/**
	 * Returns {@code suffix}. Appending to an empty context yields the suffix.
	 *
	 * @param suffix context appended above this empty root
	 * @param contextCache unused
	 * @return {@code suffix}
	 */
	@Override
	public PredictionContext appendContext(PredictionContext suffix, PredictionContextCache contextCache) {
		return suffix;
	}

	/**
	 * Returns {@code true}. This context is empty.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean isEmpty() {
		return true;
	}

	/**
	 * Returns {@code true}. This context is the empty context.
	 *
	 * @return {@code true}
	 */
	@Override
	public boolean hasEmpty() {
		return true;
	}

	/**
	 * Compares by identity. The two shared empty contexts are not equal to
	 * each other.
	 *
	 * @param o object to compare
	 * @return {@code true} when {@code o == this}
	 */
	@Override
	public boolean equals(Object o) {
		return this == o;
	}

	/**
	 * Returns the single text {@code []}. The arguments are not consulted.
	 *
	 * @param recognizer unused
	 * @param currentState unused
	 * @return an array containing {@code []}
	 */
	@Override
	public String[] toStrings(Recognizer<?, ?> recognizer, int currentState) {
		return new String[] { "[]" };
	}

	/**
	 * Returns the single text {@code []}. The arguments are not consulted.
	 *
	 * @param recognizer unused
	 * @param stop unused
	 * @param currentState unused
	 * @return an array containing {@code []}
	 */
	@Override
	public String[] toStrings(Recognizer<?, ?> recognizer, PredictionContext stop, int currentState) {
		return new String[] { "[]" };
	}

}
