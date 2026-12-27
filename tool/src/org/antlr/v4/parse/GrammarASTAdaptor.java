/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTreeAdaptor;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTErrorNode;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

/**
 * Tree adaptor that builds {@link org.antlr.v4.tool.ast.GrammarAST} nodes for the grammar parser.
 */
public class GrammarASTAdaptor extends CommonTreeAdaptor {
    /**
     * Where we can find chars ref'd by tokens in tree.
     */
    org.antlr.runtime.CharStream input; // where we can find chars ref'd by tokens in tree
    /**
     * Creates an empty grammar AST adaptor.
     */
    public GrammarASTAdaptor() { }
    /**
     * Creates a grammar AST adaptor from {@code input}.
     *
     * @param input character or token stream to parse
     */
    public GrammarASTAdaptor(org.antlr.runtime.CharStream input) { this.input = input; }

	/**
	 * Creates a nil node.
	 *
	 * @return the resulting {@code GrammarAST}
	 */
	@Override
	public GrammarAST nil() {
		return (GrammarAST)super.nil();
	}

    /**
     * Creates a node for the requested token.
     *
     * @param token token associated with the diagnostic
     * @return the resulting {@code GrammarAST}
     */
    @Override
    public GrammarAST create(Token token) {
        return new GrammarAST(token);
    }

    /**
     * Creates a node for the requested token.
     *
     * @param tokenType the token type
     * @param text literal action text
     * @return the resulting {@code GrammarAST}
     */
    @Override
    /** Make sure even imaginary nodes know the input stream */
    public GrammarAST create(int tokenType, String text) {
		GrammarAST t;
		if ( tokenType==ANTLRParser.RULE ) {
			// needed by TreeWizard to make RULE tree
        	t = new RuleAST(new CommonToken(tokenType, text));
		}
		else if ( tokenType==ANTLRParser.STRING_LITERAL ) {
			// implicit lexer construction done with wizard; needs this node type
			// whereas grammar ANTLRParser.g can use token option to spec node type
			t = new TerminalAST(new CommonToken(tokenType, text));
		}
		else {
			t = (GrammarAST)super.create(tokenType, text);
		}
        t.token.setInputStream(input);
        return t;
    }

	/**
	 * Creates a node for the requested token.
	 *
	 * @param tokenType the token type
	 * @param fromToken the from token
	 * @param text literal action text
	 * @return the resulting {@code GrammarAST}
	 */
	@Override
	public GrammarAST create(int tokenType, Token fromToken, String text) {
		return (GrammarAST)super.create(tokenType, fromToken, text);
	}

	/**
	 * Creates a node for the requested token.
	 *
	 * @param tokenType the token type
	 * @param fromToken the from token
	 * @return the resulting {@code GrammarAST}
	 */
	@Override
	public GrammarAST create(int tokenType, Token fromToken) {
		return (GrammarAST)super.create(tokenType, fromToken);
	}

    /**
     * Returns a copy of this grammar AST adaptor.
     *
     * @param t the {@code Object} value
     * @return a copy of this grammar AST adaptor
     */
    @Override
    public GrammarAST dupNode(Object t) {
        if ( t==null ) return null;
        return ((GrammarAST)t).dupNode(); //create(((GrammarAST)t).token);
    }

    /**
     * Reports the error node.
     *
     * @param input character or token stream to parse
     * @param start the start
     * @param stop the stop
     * @param e the {@code RecognitionException} value
     * @return the resulting {@code GrammarASTErrorNode}
     */
    @Override
    public GrammarASTErrorNode errorNode(org.antlr.runtime.TokenStream input, org.antlr.runtime.Token start, org.antlr.runtime.Token stop,
                            org.antlr.runtime.RecognitionException e)
    {
        return new GrammarASTErrorNode(input, start, stop, e);
    }
}
