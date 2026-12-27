/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CharStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorType;

/**
 * Grammar lexer that reports syntax errors through the owning {@link org.antlr.v4.Tool}.
 */
public class ToolANTLRLexer extends ANTLRLexer {
	/**
	 * Tool of this tool antlr lexer.
	 */
	public Tool tool;

	/**
	 * Creates a grammar lexer over {@code input} that reports errors through {@code tool}.
	 *
	 * @param input character or token stream to parse
	 * @param tool tool that owns this run
	 */
	public ToolANTLRLexer(CharStream input, Tool tool) {
		super(input);
		this.tool = tool;
	}

	/**
	 * Reports {@code e} as a syntax error on {@code tool}.
	 *
	 * @param tokenNames token names used to display the offending token
	 * @param e the {@code RecognitionException} value
	 */
	@Override
	public void displayRecognitionError(String[] tokenNames, RecognitionException e) {
		String msg = getErrorMessage(e, tokenNames);
		tool.errMgr.syntaxError(ErrorType.SYNTAX_ERROR, getSourceName(), e.token, e, msg);
	}

	/**
	 * Handles the grammar error.
	 *
	 * @param etype diagnostic kind
	 * @param token token associated with the diagnostic
	 * @param args command-line or template arguments
	 */
	@Override
	public void grammarError(ErrorType etype, Token token, Object... args) {
		tool.errMgr.grammarError(etype, getSourceName(), token, args);
	}
}
