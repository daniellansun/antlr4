/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * A {@code ~} element that negates a set, range, or character.
 */
public class NotAST extends GrammarAST implements RuleElementAST {

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public NotAST(NotAST node) {
		super(node);
	}

	/**
	 * Creates a negated element node of token type {@code type}, anchored at {@code t}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 */
	public NotAST(int type, Token t) { super(type, t); }

	/**
	 * Returns a copy of this negated element node.
	 *
	 * @return a copy of this negated element node
	 */
	@Override
	public NotAST dupNode() {
		return new NotAST(this);
	}

	/**
	 * Visits this negated element node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
