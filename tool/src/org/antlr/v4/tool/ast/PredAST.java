/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * A semantic predicate attached to an alternative or element.
 */
public class PredAST extends ActionAST {
	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public PredAST(PredAST node) {
		super(node);
	}

	/**
	 * Creates a semantic predicate node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public PredAST(Token t) { super(t); }
    /**
     * Creates a semantic predicate node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public PredAST(int type) { super(type); }
    /**
     * Creates a semantic predicate node of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public PredAST(int type, Token t) { super(type, t); }

	/**
	 * Returns a copy of this semantic predicate node.
	 *
	 * @return a copy of this semantic predicate node
	 */
	@Override
	public PredAST dupNode() { return new PredAST(this); }

	/**
	 * Visits this semantic predicate node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
