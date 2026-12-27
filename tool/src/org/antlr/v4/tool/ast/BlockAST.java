/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;

import java.util.HashMap;
import java.util.Map;

/**
 * A parenthesized or rule-level block of alternatives.
 */
public class BlockAST extends GrammarASTWithOptions implements RuleElementAST {
    // TODO: maybe I need a Subrule object like Rule so these options mov to that?
    /** What are the default options for a subrule? */
    @SuppressWarnings("serial")
    public static final Map<String, String> defaultBlockOptions =
            new HashMap<String, String>();

    /**
     * Default options assumed for a lexer subrule.
     */
    @SuppressWarnings("serial")
    public static final Map<String, String> defaultLexerBlockOptions =
            new HashMap<String, String>();

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public BlockAST(BlockAST node) {
		super(node);
	}

	/**
	 * Creates a block node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public BlockAST(Token t) { super(t); }
    /**
     * Creates a block node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public BlockAST(int type) { super(type); }
    /**
     * Creates a block node of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public BlockAST(int type, Token t) { super(type, t); }
	/**
	 * Creates a block node of token type {@code type} with text {@code text}, anchored at {@code t}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param text literal action text
	 */
	public BlockAST(int type, Token t, String text) { super(type,t,text); }

	/**
	 * Returns a copy of this block node.
	 *
	 * @return a copy of this block node
	 */
	@Override
	public BlockAST dupNode() { return new BlockAST(this); }

	/**
	 * Visits this block node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
