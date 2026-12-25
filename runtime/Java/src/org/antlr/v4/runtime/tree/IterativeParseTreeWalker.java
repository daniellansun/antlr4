/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.ParserRuleContext;

/**
 * An iterative (zero-recursion) {@link ParseTreeWalker} that uses an explicit
 * heap stack instead of the JVM call stack, avoiding {@link StackOverflowError}
 * on arbitrarily deep parse trees.
 *
 * @since 4.13.2.24
 */
public class IterativeParseTreeWalker extends ParseTreeWalker {

	/**
	 * Performs an iterative depth-first walk of {@code t} using an explicit
	 * heap stack.
	 *
	 * @param listener the listener receiving enter/exit and leaf callbacks
	 * @param t the parse tree root to traverse, or {@code null}
	 */
	@Override
	public void walk(ParseTreeListener listener, ParseTree t) {
		if (this.getClass() == IterativeParseTreeWalker.class && t instanceof ParserRuleContext) {
			((ParserRuleContext) t)._walkSubtree(listener);
			return;
		}
		walkIterative(listener, t);
	}
}
