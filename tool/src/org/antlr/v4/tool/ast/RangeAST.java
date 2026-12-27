/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * A character range {@code a..b} in a lexer rule.
 */
public class RangeAST extends GrammarAST implements RuleElementAST {

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public RangeAST(RangeAST node) {
		super(node);
	}

	/**
	 * Creates a character-range node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public RangeAST(Token t) { super(t); }

	/**
	 * Returns a copy of this character-range node.
	 *
	 * @return a copy of this character-range node
	 */
	@Override
	public RangeAST dupNode() {
		return new RangeAST(this);
	}

	/**
	 * Visits this character-range node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
