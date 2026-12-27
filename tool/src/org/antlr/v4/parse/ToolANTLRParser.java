/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.NoViableAltException;
import org.antlr.runtime.Parser;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.TokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorType;

/** Override error handling for use with ANTLR tool itself; leaves
 *  nothing in grammar associated with Tool so others can use in IDEs, ...
 */
public class ToolANTLRParser extends ANTLRParser {
	/**
	 * Tool of this tool antlr parser.
	 */
	public Tool tool;

	/**
	 * Creates a grammar parser over {@code input} that reports errors through {@code tool}.
	 *
	 * @param input character or token stream to parse
	 * @param tool tool that owns this run
	 */
	public ToolANTLRParser(TokenStream input, Tool tool) {
		super(input);
		this.tool = tool;
	}

	/**
	 * Reports {@code e} as a syntax error, appending the current paraphrase when one is active.
	 *
	 * @param tokenNames token names used to display the offending token
	 * @param e the {@code RecognitionException} value
	 */
	@Override
	public void displayRecognitionError(String[] tokenNames,
										RecognitionException e)
	{
		String msg = getParserErrorMessage(this, e);
		if ( !paraphrases.isEmpty() ) {
			String paraphrase = paraphrases.peek();
			msg = msg+" while "+paraphrase;
		}
	//	List stack = getRuleInvocationStack(e, this.getClass().getName());
	//	msg += ", rule stack = "+stack;
		tool.errMgr.syntaxError(ErrorType.SYNTAX_ERROR, getSourceName(), e.token, e, msg);
	}

	/**
	 * Returns the text to show for {@code e}, including the surprise-token wording for a no-viable-alternative failure.
	 *
	 * @param parser parser that owns the recognition exception
	 * @param e the {@code RecognitionException} value
	 * @return the text to show for {@code e}, including the surprise-token wording for a no-viable-alternative failure
	 */
	public String getParserErrorMessage(Parser parser, RecognitionException e) {
		String msg;
		if ( e instanceof NoViableAltException) {
			String name = parser.getTokenErrorDisplay(e.token);
			msg = name+" came as a complete surprise to me";
		}
		else if ( e instanceof v4ParserException) {
			msg = ((v4ParserException)e).msg;
		}
		else {
			msg = parser.getErrorMessage(e, parser.getTokenNames());
		}
		return msg;
	}

	/**
	 * Handles the grammar error.
	 *
	 * @param etype diagnostic kind
	 * @param token token associated with the diagnostic
	 * @param args command-line or template arguments
	 */
	@Override
	public void grammarError(ErrorType etype, org.antlr.runtime.Token token, Object... args) {
		tool.errMgr.grammarError(etype, getSourceName(), token, args);
	}
}
