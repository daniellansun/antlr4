/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;

/** An interface to access the tree of {@link RuleContext} objects created
 *  during a parse that makes the data structure look like a simple parse tree.
 *  This node represents both internal nodes, rule invocations,
 *  and leaf nodes, token matches.
 *
 *  <p>The payload is either a {@link Token} or a {@link RuleContext} object.</p>
 */
public interface ParseTree extends SyntaxTree {
	// the following methods narrow the return type; they are not additional methods
	/**
	 * Returns the parent narrowed to {@link ParseTree}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the parent parse-tree node, or {@code null} at the root
	 */
	@Override
	ParseTree getParent();

	/**
	 * Sets the parent of this parse tree node.
	 *
	 * <p>Implemented as a Java 8 {@code default} method throwing
	 * {@link UnsupportedOperationException} so existing third-party
	 * {@link ParseTree} implementations remain source- and binary-compatible.</p>
	 *
	 * @param parent the new parent {@link RuleContext}, or {@code null}
	 * @throws UnsupportedOperationException when this node does not support reparenting
	 * @since 4.13.2.24
	 */
	default void setParent(RuleContext parent) {
		throw new UnsupportedOperationException();
	}

	/**
	 * Returns the child at {@code i} narrowed to {@link ParseTree}.
	 *
	 * {@inheritDoc}
	 *
	 * @param i child index, counting from 0
	 * @return the child at {@code i}
	 */
	@Override
	ParseTree getChild(int i);

	/**
	 * The {@link ParseTreeVisitor} needs a double dispatch method.
	 *
	 * @param visitor visitor to accept
	 * @param <T> result type of {@code visitor}
	 * @return the value returned by {@code visitor}
	 */
	<T> T accept(ParseTreeVisitor<? extends T> visitor);

	/**
	 * Return the combined text of all leaf nodes. Does not get any
	 * off-channel tokens (if any) so won't return whitespace and
	 * comments if they are sent to parser on hidden channel.
	 *
	 * @return the concatenated leaf text
	 */
	String getText();

	/**
	 * Specialize toStringTree so that it can print out more information
	 * based upon the parser.
	 *
	 * @param parser parser whose rule and token names are used
	 * @return the LISP-style text of this tree
	 */
	String toStringTree(Parser parser);
}
