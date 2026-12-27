/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * A token reference, string literal, or character literal.
 */
public class TerminalAST extends GrammarASTWithOptions implements RuleElementAST {

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public TerminalAST(TerminalAST node) {
		super(node);
	}

	/**
	 * Creates a terminal node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public TerminalAST(Token t) { super(t); }
    /**
     * Creates a terminal node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public TerminalAST(int type) { super(type); }
    /**
     * Creates a terminal node of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public TerminalAST(int type, Token t) { super(type, t); }

	/**
	 * Returns a copy of this terminal node.
	 *
	 * @return a copy of this terminal node
	 */
	@Override
	public TerminalAST dupNode() { return new TerminalAST(this); }

	/**
	 * Visits this terminal node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
