/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * An {@code ?} block, remembering whether the quantifier is greedy.
 */
public class OptionalBlockAST extends GrammarAST implements RuleElementAST, QuantifierAST {
	private final boolean _greedy;

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public OptionalBlockAST(OptionalBlockAST node) {
		super(node);
		_greedy = node._greedy;
	}

	/**
	 * Creates an optional block. It is greedy when {@code nongreedy} is {@code null}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param nongreedy non-greedy marker token, or {@code null} when the quantifier is greedy
	 */
	public OptionalBlockAST(int type, Token t, Token nongreedy) {
		super(type, t);
		_greedy = nongreedy == null;
	}

	/**
	 * Returns whether this {@code ?} block is greedy.
	 *
	 * @return {@code true} when this {@code ?} block is greedy
	 */
	@Override
	public boolean isGreedy() {
		return _greedy;
	}

	/**
	 * Returns a copy of this optional-block node.
	 *
	 * @return a copy of this optional-block node
	 */
	@Override
	public OptionalBlockAST dupNode() { return new OptionalBlockAST(this); }

	/**
	 * Visits this optional-block node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }

}
