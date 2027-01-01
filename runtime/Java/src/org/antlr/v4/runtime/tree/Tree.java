/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;


/** The basic notion of a tree has a parent, a payload, and a list of children.
 *  It is the most abstract interface for all the trees used by ANTLR.
 */
public interface Tree {
	/**
	 * The parent of this node. If the return value is null, then this
	 * node is the root of the tree.
	 *
	 * @return the parent, or {@code null} when this node is the root
	 */
	Tree getParent();

	/**
	 * This method returns whatever object represents the data at this node. For
	 * example, for parse trees, the payload can be a {@link Token} representing
	 * a leaf node or a {@link RuleContext} object representing a rule
	 * invocation. For abstract syntax trees (ASTs), this is a {@link Token}
	 * object.
	 *
	 * @return the payload stored in this node
	 */
	Object getPayload();

	/**
	 * If there are children, get the {@code i}th value indexed from 0.
	 *
	 * @param i child index, counting from 0
	 * @return the child at {@code i}
	 */
	Tree getChild(int i);

	/**
	 * How many children are there? If there is none, then this
	 * node represents a leaf node.
	 *
	 * @return the number of children
	 */
	int getChildCount();

	/**
	 * Print out a whole tree, not just a node, in LISP format.
	 * Uses {@code (root child1 .. childN)} for interior nodes and prints just
	 * a node if this is a leaf.
	 *
	 * @return the LISP-style text of this tree
	 */
	String toStringTree();
}
