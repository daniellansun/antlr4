/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Lexer configuration set that merges configs only when they are fully equal
 * (including prediction context and lexer actions), preserving first-match
 * preference order among alternatives.
 *
 * <p>PERF: The merge index keys configs by {@link ATNConfig#hashCode()}, which
 * is cached on {@link ATNConfig} after the first computation. Capacity-aware
 * construction reduces rehashing during lexer reach/closure fan-out.</p>
 *
 * @author Sam Harwell
 */
public class OrderedATNConfigSet extends ATNConfigSet {

	/**
	 * Creates an empty writable ordered config set.
	 */
	public OrderedATNConfigSet() {
	}

	/**
	 * Constructs an empty, writable ordered config set with the given capacity
	 * hint for primary storage. See {@link ATNConfigSet#ATNConfigSet(int)}.
	 *
	 * @param expectedSize expected number of configurations, or {@code <= 0}
	 * for the default map/list capacities
	 */
	public OrderedATNConfigSet(int expectedSize) {
		super(expectedSize);
	}

	/**
	 * Copies {@code set}, making the copy read-only when {@code readonly} is
	 * {@code true}.
	 *
	 * @param set config set to copy
	 * @param readonly {@code true} to make the copy read-only
	 */
	public OrderedATNConfigSet(ATNConfigSet set, boolean readonly) {
		super(set, readonly);
	}

	/**
	 * Returns an ordered copy of this set. When this set is read-only and
	 * {@code readonly} is {@code false}, the configs are added to the copy.
	 *
	 * @param readonly {@code true} to make the copy read-only
	 * @return the ordered copy
	 */
	@Override
	public ATNConfigSet clone(boolean readonly) {
		OrderedATNConfigSet copy = new OrderedATNConfigSet(this, readonly);
		if (!readonly && this.isReadOnly()) {
			copy.addAll(this);
		}

		return copy;
	}

	/**
	 * Returns {@code e}'s hash code as the merge key, so only equal configs share
	 * a bucket probe.
	 *
	 * @param e config being indexed
	 * @return {@code e.hashCode()} widened to {@code long}
	 */
	@Override
	protected long getKey(ATNConfig e) {
		return e.hashCode();
	}

	/**
	 * Merges configs only when {@link ATNConfig#equals(ATNConfig)} holds.
	 * Prediction context and lexer actions are part of that equality.
	 *
	 * @param left config already in the set
	 * @param leftKey merge key of {@code left}; not used
	 * @param right config being added
	 * @return {@code true} when {@code left.equals(right)}
	 */
	@Override
	protected boolean canMerge(ATNConfig left, long leftKey, ATNConfig right) {
		return left.equals(right);
	}

}
