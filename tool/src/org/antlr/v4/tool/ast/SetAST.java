/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

/**
 * A parenthesized or bracketed set of lexer elements.
 */
public class SetAST extends GrammarAST implements RuleElementAST {

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public SetAST(SetAST node) {
		super(node);
	}

	/**
	 * Creates a set node of token type {@code type} with text {@code text}, anchored at {@code t}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param text literal action text
	 */
	public SetAST(int type, Token t, String text) { super(type,t,text); }

	/**
	 * Returns a copy of this set node.
	 *
	 * @return a copy of this set node
	 */
	@Override
	public SetAST dupNode() {
		return new SetAST(this);
	}

	/**
	 * Visits this set node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
