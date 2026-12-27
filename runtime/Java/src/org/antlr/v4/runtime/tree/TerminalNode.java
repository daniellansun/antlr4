/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.Token;

/**
 * A parse-tree leaf that wraps one {@link Token}.
 */
public interface TerminalNode extends ParseTree {
	/**
	 * Returns the token matched by this leaf.
	 *
	 * @return the token symbol
	 */
	Token getSymbol();

	/**
	 * Returns the parent narrowed to {@link RuleNode}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the parent rule node, or {@code null} at the root
	 */
	@Override
	RuleNode getParent();
}
