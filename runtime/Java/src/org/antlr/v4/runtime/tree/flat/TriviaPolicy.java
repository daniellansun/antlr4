/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.flat;

/**
 * Deterministic trivia ownership policy partitioning hidden/off-channel tokens
 * between adjacent syntax leaves in {@link FlatCstTriviaIndex} ({@code NG5}).
 *
 * @since 4.13.2.25
 */
public enum TriviaPolicy {
	/**
	 * Trailing trivia of syntax token {@code s_i} consumes hidden tokens up to
	 * and including the first hidden token containing a line break ({@code '\n'}
	 * or {@code '\r'}); all remaining hidden tokens in the gap become leading
	 * trivia of {@code s_{i+1}} (attaching doc comments and indentation to the
	 * following construct).
	 *
	 * @since 4.13.2.25
	 */
	TRAILING_TO_NEWLINE,

	/**
	 * All hidden tokens between {@code s_i} and {@code s_{i+1}} attach as
	 * leading trivia of {@code s_{i+1}} (and any tokens past the final syntax
	 * token attach to the root tail slot).
	 *
	 * @since 4.13.2.25
	 */
	ALL_LEADING,

	/**
	 * All hidden tokens between {@code s_i} and {@code s_{i+1}} attach as
	 * trailing trivia of {@code s_i} (and any non-EOF tokens past the final
	 * syntax token attach as trailing trivia of {@code s_{K-1}}).
	 *
	 * @since 4.13.2.25
	 */
	ALL_TRAILING
}
