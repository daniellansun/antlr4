/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

/**
 * Immutable configuration policy governing selective whole-decision DFA
 * eviction when an {@link ATN} is configured with a finite maximum DFA state
 * budget.
 *
 * <p>Whole-decision eviction selectively clears the oldest, largest parser
 * decision DFAs back to {@link #getLowWaterRatio()} of the budget while
 * preserving static LL(1) / precedence-LL(1) tables and (by default) lexer
 * mode DFAs.</p>
 *
 * @since 4.13.2.25
 */
public final class DfaEvictionPolicy {
	/**
	 * Default eviction policy: protects lexer DFAs, skips decisions with
	 * {@code <= 16} states, and evicts down to {@code 75%} of the configured
	 * state budget.
	 *
	 * @since 4.13.2.25
	 */
	public static final DfaEvictionPolicy DEFAULT = new DfaEvictionPolicy(true, 16, 0.75f);

	private final boolean protectLexerDfas;
	private final int minStatesToEvict;
	private final float lowWaterRatio;

	/**
	 * Creates an immutable DFA eviction policy.
	 *
	 * @param protectLexerDfas {@code true} to exempt lexer DFAs from eviction
	 * @param minStatesToEvict minimum state count a decision DFA must strictly
	 *        exceed ({@code states > minStatesToEvict}) to be eligible for
	 *        eviction; must be {@code >= 0}
	 * @param lowWaterRatio target fraction of {@code maxDfaStates} to evict
	 *        down to during each eviction round; must be strictly between
	 *        {@code 0.0f} and {@code 1.0f}
	 * @throws IllegalArgumentException if {@code minStatesToEvict < 0} or
	 *         {@code lowWaterRatio} is not finite or outside {@code (0.0f, 1.0f)}
	 * @since 4.13.2.25
	 */
	public DfaEvictionPolicy(boolean protectLexerDfas, int minStatesToEvict, float lowWaterRatio) {
		if (minStatesToEvict < 0) {
			throw new IllegalArgumentException("minStatesToEvict must be >= 0: " + minStatesToEvict);
		}
		if (!Float.isFinite(lowWaterRatio) || lowWaterRatio <= 0.0f || lowWaterRatio >= 1.0f) {
			throw new IllegalArgumentException("lowWaterRatio must be in (0.0, 1.0): " + lowWaterRatio);
		}
		this.protectLexerDfas = protectLexerDfas;
		this.minStatesToEvict = minStatesToEvict;
		this.lowWaterRatio = lowWaterRatio;
	}

	/**
	 * Returns whether lexer DFAs are protected from eviction.
	 *
	 * @return {@code true} if lexer DFAs are never evicted
	 * @since 4.13.2.25
	 */
	public boolean isProtectLexerDfas() {
		return protectLexerDfas;
	}

	/**
	 * Returns the minimum DFA state count a decision must strictly exceed to
	 * become an eviction candidate.
	 *
	 * @return the minimum evictable state count threshold ({@code >= 0})
	 * @since 4.13.2.25
	 */
	public int getMinStatesToEvict() {
		return minStatesToEvict;
	}

	/**
	 * Returns the low-water ratio (fraction of {@code maxDfaStates}) targeted
	 * when selectively clearing decision DFAs.
	 *
	 * @return the low-water ratio in {@code (0.0f, 1.0f)}
	 * @since 4.13.2.25
	 */
	public float getLowWaterRatio() {
		return lowWaterRatio;
	}

	/**
	 * Returns {@code true} when {@code obj} is a {@link DfaEvictionPolicy} with
	 * the same lexer protection, minimum state count, and low-water ratio.
	 *
	 * @param obj object to compare
	 * @return {@code true} when all three policy fields are equal
	 * @since 4.13.2.25
	 */
	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof DfaEvictionPolicy)) {
			return false;
		}
		DfaEvictionPolicy other = (DfaEvictionPolicy) obj;
		return protectLexerDfas == other.protectLexerDfas
			&& minStatesToEvict == other.minStatesToEvict
			&& Float.compare(lowWaterRatio, other.lowWaterRatio) == 0;
	}

	/**
	 * Mixes lexer protection, {@link #getMinStatesToEvict()}, and
	 * {@link #getLowWaterRatio()} into a hash code.
	 *
	 * @return the policy hash code
	 * @since 4.13.2.25
	 */
	@Override
	public int hashCode() {
		int h = protectLexerDfas ? 1231 : 1237;
		h = 31 * h + minStatesToEvict;
		h = 31 * h + Float.floatToIntBits(lowWaterRatio);
		return h;
	}

	/**
	 * Returns {@code DfaEvictionPolicy{protectLexerDfas=..., minStatesToEvict=..., lowWaterRatio=...}}.
	 *
	 * @return the policy text
	 * @since 4.13.2.25
	 */
	@Override
	public String toString() {
		return "DfaEvictionPolicy{protectLexerDfas=" + protectLexerDfas
			+ ", minStatesToEvict=" + minStatesToEvict
			+ ", lowWaterRatio=" + lowWaterRatio + '}';
	}
}
