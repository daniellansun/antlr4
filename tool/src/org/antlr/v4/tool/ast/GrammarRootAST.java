/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.runtime.misc.NotNull;

import java.util.HashMap;
import java.util.Map;

/**
 * Root of a parsed grammar, including its token stream and grammar options.
 */
public class GrammarRootAST extends GrammarASTWithOptions {
	/**
	 * Default {@code language} and {@code abstract} options applied when the grammar does not set them.
	 */
	public static final Map<String, String> defaultOptions = new HashMap<String, String>();
	static {
		defaultOptions.put("language","Java");
		defaultOptions.put("abstract","false");
	}

    /**
     * Whether this file is a lexer, parser, or combined grammar.
     */
    public int grammarType; // LEXER, PARSER, GRAMMAR (combined)
	/**
	 * Whether the lexer or parser reported a syntax error while building this tree.
	 */
	public boolean hasErrors;
	/** Track stream used to create this tree */
	@NotNull
	public final TokenStream tokenStream;
	/**
	 * Grammar options forced from the command line with {@code -D}.
	 */
	public Map<String, String> cmdLineOptions; // -DsuperClass=T on command line
	/**
	 * Path of the grammar file this tree was parsed from.
	 */
	public String fileName;

	/**
	 * Parameterized-construct presence state is unknown (for example, a
	 * hand-constructed AST not produced by {@code ANTLRParser}).
	 *
	 * @since 4.13.2.25
	 */
	public static final byte PARAM_UNKNOWN = 0;
	/**
	 * Confirmed during parsing that the grammar contains neither
	 * {@code RULE_PARAMS} nor {@code TEMPLATE_ARGS}.
	 *
	 * @since 4.13.2.25
	 */
	public static final byte PARAM_ABSENT = 1;
	/**
	 * Confirmed during parsing that the grammar contains at least one
	 * {@code RULE_PARAMS} or {@code TEMPLATE_ARGS} node.
	 *
	 * @since 4.13.2.25
	 */
	public static final byte PARAM_PRESENT = 2;
	/**
	 * Tri-state cache indicating whether this grammar tree contains any
	 * parameterized rule definitions or template invocations ({@link #PARAM_UNKNOWN},
	 * {@link #PARAM_ABSENT}, or {@link #PARAM_PRESENT}).
	 *
	 * @since 4.13.2.25
	 */
	public byte parameterizedState;

	/**
	 * Copies {@code node}, including its grammar type, error flag, and token stream.
	 *
	 * @param node grammar AST node for this construct
	 */
	public GrammarRootAST(GrammarRootAST node) {
		super(node);
		this.grammarType = node.grammarType;
		this.hasErrors = node.hasErrors;
		this.tokenStream = node.tokenStream;
		this.parameterizedState = node.parameterizedState;
	}

	/**
	 * Creates a grammar root anchored at {@code t} and parsed from {@code tokenStream}.
	 *
	 * @param t token that anchors this node
	 * @param tokenStream token stream the grammar was parsed from
	 */
	public GrammarRootAST(Token t, TokenStream tokenStream) {
		super(t);
		if (tokenStream == null) {
			throw new NullPointerException("tokenStream");
		}

		this.tokenStream = tokenStream;
	}

	/**
	 * Creates a grammar root of token type {@code type}, anchored at {@code t}, parsed from {@code tokenStream}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param tokenStream token stream the grammar was parsed from
	 */
	public GrammarRootAST(int type, Token t, TokenStream tokenStream) {
		super(type, t);
		if (tokenStream == null) {
			throw new NullPointerException("tokenStream");
		}

		this.tokenStream = tokenStream;
	}

	/**
	 * Creates a grammar root of token type {@code type} and text {@code text}, parsed from {@code tokenStream}.
	 *
	 * @param type token type or result kind
	 * @param t token that anchors this node
	 * @param text literal action text
	 * @param tokenStream token stream the grammar was parsed from
	 */
	public GrammarRootAST(int type, Token t, String text, TokenStream tokenStream) {
		super(type,t,text);
		if (tokenStream == null) {
			throw new NullPointerException("tokenStream");
		}

		this.tokenStream = tokenStream;
    }

	/**
	 * Returns the grammar name, which is the text of the first child.
	 *
	 * @return the grammar name, which is the text of the first child
	 */
	public String getGrammarName() {
		Tree t = getChild(0);
		if ( t!=null ) return t.getText();
		return null;
	}

	/**
	 * Returns option {@code key} from the command line, then the grammar, then the defaults.
	 *
	 * @param key key to look up
	 * @return option {@code key} from the command line, then the grammar, then the defaults
	 */
	@Override
	public String getOptionString(String key) {
		if ( cmdLineOptions!=null && cmdLineOptions.containsKey(key) ) {
			return cmdLineOptions.get(key);
		}
		String value = super.getOptionString(key);
		if ( value==null ) {
			value = defaultOptions.get(key);
		}
		return value;
	}

	/**
	 * Visits this grammar root.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	@Override
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }

	/**
	 * Returns a copy of this grammar root.
	 *
	 * @return a copy of this grammar root
	 */
	@Override
	public GrammarRootAST dupNode() { return new GrammarRootAST(this); }
}
