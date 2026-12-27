/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.ErrorType;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Grammar AST node that can carry element, block, or rule options.
 */
public abstract class GrammarASTWithOptions extends GrammarAST {
    /**
     * Options of this grammar AST node that carries options.
     */
    protected Map<String, GrammarAST> options;

	/**
	 * Copies {@code node}.
	 *
	 * @param node grammar AST node for this construct
	 */
	public GrammarASTWithOptions(GrammarASTWithOptions node) {
		super(node);
		this.options = node.options;
	}

	/**
	 * Creates a grammar AST node that carries options anchored at {@code t}.
	 *
	 * @param t token that anchors this node
	 */
	public GrammarASTWithOptions(Token t) { super(t); }
    /**
     * Creates a grammar AST node that carries options of token type {@code type}.
     *
     * @param type token type or result kind
     */
    public GrammarASTWithOptions(int type) { super(type); }
    /**
     * Creates a grammar AST node that carries options of token type {@code type}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public GrammarASTWithOptions(int type, Token t) { super(type, t); }
    /**
     * Creates a grammar AST node that carries options of token type {@code type} with text {@code text}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     * @param text literal action text
     */
    public GrammarASTWithOptions(int type, Token t, String text) { super(type,t,text); }

    /**
     * Stores option {@code key} with value node {@code node}.
     *
     * @param key key to look up
     * @param node grammar AST node for this construct
     */
    public void setOption(String key, GrammarAST node) {
        if ( options==null ) options = new HashMap<String, GrammarAST>(4);
        options.put(key, node);
    }

	/**
	 * Returns the string value of option {@code key}, decoding a quoted literal.
	 *
	 * @param key key to look up
	 * @return the string value of option {@code key}, decoding a quoted literal
	 */
	public String getOptionString(String key) {
		GrammarAST value = getOptionAST(key);
		if ( value == null ) return null;
		if ( value instanceof ActionAST ) {
			return value.getText();
		}
		else {
			String v = value.getText();
			if ( v.startsWith("'") || v.startsWith("\"") ) {
				v = CharSupport.getStringFromGrammarStringLiteral(v);
				if (v == null) {
					g.tool.errMgr.grammarError(ErrorType.INVALID_ESCAPE_SEQUENCE, g.fileName, value.getToken(), value.getText());
					v = "";
				}
			}
			return v;
		}
	}

	/** Gets AST node holding value for option key; ignores default options
	 *  and command-line forced options.
	 *
	 * @param key key to look up
	 * @return the option AST
	 */
    public GrammarAST getOptionAST(String key) {
        if ( options==null ) return null;
        return options.get(key);
    }

	/**
	 * Returns how many options are set directly on this node.
	 *
	 * @return how many options are set directly on this node
	 */
	public int getNumberOfOptions() {
		return options==null ? 0 : options.size();
	}

	/**
	 * Returns a copy of this grammar AST node that carries options.
	 *
	 * @return a copy of this grammar AST node that carries options
	 */
	@Override
	public abstract GrammarASTWithOptions dupNode();

	/**
	 * Returns the options set on this node, or an empty map when none are set.
	 *
	 * @return the options set on this node, or an empty map when none are set
	 */
	@NotNull
	public Map<String, GrammarAST> getOptions() {
		if (options == null) {
			return Collections.emptyMap();
		}

		return options;
	}
}
