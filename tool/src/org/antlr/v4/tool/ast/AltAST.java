/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.tool.Alternative;

/** Any ALT (which can be child of ALT_REWRITE node) */
public class AltAST extends GrammarASTWithOptions {
	/**
	 * Alternative model filled in while the rule is analyzed.
	 */
	public Alternative alt;

	/** If we transformed this alt from a left-recursive one, need info on it */
	public LeftRecursiveRuleAltInfo leftRecursiveAltInfo;

	/** If someone specified an outermost alternative label with #foo.
	 *  Token type will be ID.
	 */
	public GrammarAST altLabel;

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public AltAST(AltAST node) {
		super(node);
		this.alt = node.alt;
		this.altLabel = node.altLabel;
		this.leftRecursiveAltInfo = node.leftRecursiveAltInfo;
	}

	/**
	 * Creates a alternative node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public AltAST(Token t) { super(t); }
	/**
	 * Creates a alternative node of token type {@code type}.
	 *
	 * @param type token type or result kind
	 */
	public AltAST(int type) { super(type); }
	/**
	 * Creates a alternative node of token type {@code type}, anchored at {@code t}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 */
	public AltAST(int type, Token t) { super(type, t); }
	/**
	 * Creates a alternative node of token type {@code type} with text {@code text}, anchored at {@code t}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param text literal action text
	 */
	public AltAST(int type, Token t, String text) { super(type,t,text); }

	/**
	 * Returns a copy of this alternative node.
	 *
	 * @return a copy of this alternative node
	 */
	@Override
	public AltAST dupNode() { return new AltAST(this); }

	/**
	 * Visits this alternative node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
