/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.RuleContext;

/**
 * A parse-tree node that records one invocation of a parser rule.
 */
public interface RuleNode extends ParseTree {
	/**
	 * Returns the rule invocation stored in this node.
	 *
	 * @return the {@link RuleContext} for this node
	 */
	RuleContext getRuleContext();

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
