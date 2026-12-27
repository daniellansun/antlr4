/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.Grammar;

/**
 * The AST for one parser or lexer rule.
 */
public class RuleAST extends GrammarASTWithOptions {
	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public RuleAST(RuleAST node) {
		super(node);
	}

	/**
	 * Creates a rule node anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public RuleAST(Token t) { super(t); }
    /**
     * Creates a rule node of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public RuleAST(int type) { super(type); }

	/**
	 * Returns whether this rule's name is a lexer rule name.
	 *
	 * @return {@code true} when this rule's name is a lexer rule name
	 */
	public boolean isLexerRule() {
		String name = getRuleName();
		return name!=null && Grammar.isTokenName(name);
	}

	/**
	 * Returns the rule name, which is the text of the first child.
	 *
	 * @return the rule name, which is the text of the first child
	 */
	public String getRuleName() {
		GrammarAST nameNode = (GrammarAST)getChild(0);
		if ( nameNode!=null ) return nameNode.getText();
		return null;
	}

	/**
	 * Returns a copy of this rule node.
	 *
	 * @return a copy of this rule node
	 */
	@Override
	public RuleAST dupNode() { return new RuleAST(this); }

	/**
	 * Returns the trailing action of a single-alternative lexer rule, or {@code null} when there is none.
	 *
	 * @return the trailing action of a single-alternative lexer rule, or {@code null} when there is none
	 */
	public ActionAST getLexerAction() {
		Tree blk = getFirstChildWithType(ANTLRParser.BLOCK);
		if ( blk.getChildCount()==1 ) {
			Tree onlyAlt = blk.getChild(0);
			Tree lastChild = onlyAlt.getChild(onlyAlt.getChildCount()-1);
			if ( lastChild.getType()==ANTLRParser.ACTION ) {
				return (ActionAST)lastChild;
			}
		}
		return null;
	}

	/**
	 * Visits this rule node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
