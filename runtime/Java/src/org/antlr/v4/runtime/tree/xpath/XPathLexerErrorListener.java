/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree.xpath;

import org.antlr.v4.runtime.ANTLRErrorListener;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

/**
 * Error listener that ignores syntax errors raised while lexing an XPath.
 */
public class XPathLexerErrorListener implements ANTLRErrorListener<Integer> {
	/**
	 * Ignores a syntax error reported by the XPath lexer.
	 *
	 * @param recognizer recognizer that reported the error
	 * @param offendingSymbol offending symbol supplied by the recognizer
	 * @param line line number supplied by the recognizer
	 * @param charPositionInLine character position in {@code line}
	 * @param msg error message
	 * @param e recognition exception supplied by the recognizer
	 */
	@Override
	public <T extends Integer> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
							int line, int charPositionInLine, String msg,
							RecognitionException e)
	{
	}
}
