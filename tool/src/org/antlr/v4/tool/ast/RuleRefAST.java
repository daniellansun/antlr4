/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;

/**
 * A reference to another rule, optionally with arguments.
 */
public class RuleRefAST extends GrammarASTWithOptions implements RuleElementAST {
	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public RuleRefAST(RuleRefAST node) {
		super(node);
	}

	/**
	 * Creates a rule-reference node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public RuleRefAST(Token t) { super(t); }
    /**
     * Creates a rule-reference node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public RuleRefAST(int type) { super(type); }
    /**
     * Creates a rule-reference node of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public RuleRefAST(int type, Token t) { super(type, t); }

	/** Dup token too since we overwrite during LR rule transform
	 *
	 * @return a copy that keeps the original token, because left-recursion rewriting overwrites token text
	 */
	@Override
	public RuleRefAST dupNode() {
		RuleRefAST r = new RuleRefAST(this);
		// In LR transform, we alter original token stream to make e -> e[n]
		// Since we will be altering the dup, we need dup to have the
		// original token.  We can set this tree (the original) to have
		// a new token.
		r.token = this.token;
		this.token = new CommonToken(r.token);
		return r;
	}

	/**
	 * Visits this rule-reference node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
