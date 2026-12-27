/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.v4.tool.AttributeResolver;

import java.util.List;

/**
 * An embedded action, predicate, or argument block in the grammar AST.
 */
public class ActionAST extends GrammarASTWithOptions implements RuleElementAST {
    // Alt, rule, grammar space
	/**
	 * Scope of this embedded action node.
	 */
	GrammarAST scope = null;
	/**
	 * Scope used to resolve attribute references inside this action.
	 */
	public AttributeResolver resolver;
	/**
	 * Tokens of the action text, retained for IDE tooling.
	 */
	public List<Token> chunks; // useful for ANTLR IDE developers

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public ActionAST(ActionAST node) {
		super(node);
		this.scope = node.scope;
		this.resolver = node.resolver;
		this.chunks = node.chunks;
	}

	/**
	 * Creates a embedded action node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public ActionAST(Token t) { super(t); }
    /**
     * Creates a embedded action node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public ActionAST(int type) { super(type); }
    /**
     * Creates a embedded action node of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public ActionAST(int type, Token t) { super(type, t); }

	/**
	 * Returns a copy of this embedded action node.
	 *
	 * @return a copy of this embedded action node
	 */
	@Override
	public ActionAST dupNode() { return new ActionAST(this); }

	/**
	 * Visits this embedded action node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }

	/**
	 * Records the alt, rule, or grammar scope that contains this action.
	 *
	 * @param scope scope of a named action, such as {@code header} or {@code members}
	 */
	public void setScope(GrammarAST scope) {
		this.scope = scope;
	}

	/**
	 * Returns the scope that contains this action.
	 *
	 * @return the scope that contains this action
	 */
	public GrammarAST getScope() {
		return scope;
	}


}
