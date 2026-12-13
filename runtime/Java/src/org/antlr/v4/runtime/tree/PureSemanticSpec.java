/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.List;

/**
 * Post-parse bottom-up evaluation and validation callback for parse trees
 * materialized by {@link org.antlr.v4.runtime.ParserInterpreter#parseAndEvaluate}
 * and {@link org.antlr.v4.runtime.msll.MSLLParserInterpreter#parseAndEvaluate}.
 *
 * <p>Callbacks run strictly after parsing and tree materialization (on each
 * surviving tree in {@code MSLLParserInterpreter} or on the single tree in
 * {@code ParserInterpreter}). Neither interpreter runs these callbacks during
 * speculative lookahead, snapshots parser state, or performs speculative
 * rollback.</p>
 *
 * @param <V> the semantic value type produced for each parse-tree node
 * @since 4.13.2.21
 */
public interface PureSemanticSpec<V> {

	/**
	 * Maps a matched terminal {@link Token} to its semantic value.
	 *
	 * @param token the matched terminal token
	 * @return the semantic value for {@code token} (may be {@code null})
	 */
	@Nullable
	V onTerminal(@NotNull Token token);

	/**
	 * Performs pure dynamic input validation on a completed rule alternative
	 * prior to reduction. Returning {@code false} rejects the alternative.
	 *
	 * @param ruleIndex the parser rule index
	 * @param altNum the 1-based alternative number (or {@code 0} if unspecified)
	 * @param childValues evaluated semantic values for each direct child in order
	 * @param tokens direct terminal tokens matched by this rule context in order
	 * @return {@code true} if the alternative is semantically valid
	 */
	default boolean validateAlt(int ruleIndex, int altNum, @NotNull List<V> childValues, @NotNull List<Token> tokens) {
		return true;
	}

	/**
	 * Reduces a validated rule alternative's child semantic values into a
	 * single semantic value for the rule node.
	 *
	 * @param ruleIndex the parser rule index
	 * @param altNum the 1-based alternative number (or {@code 0} if unspecified)
	 * @param childValues evaluated semantic values for each direct child in order
	 * @param tokens direct terminal tokens matched by this rule context in order
	 * @return the reduced semantic value (may be {@code null})
	 */
	@Nullable
	V reduceAlt(int ruleIndex, int altNum, @NotNull List<V> childValues, @NotNull List<Token> tokens);
}
