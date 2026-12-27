/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;

/** A problem with the syntax of your antlr grammar such as
 *  "The '{' came as a complete surprise to me at this point in your program"
 */
public class GrammarSyntaxMessage extends ANTLRMessage {
	/**
	 * Creates a grammar syntax message from {@code etype}, {@code fileName}, {@code offendingToken}, {@code antlrException}, {@code args}.
	 *
	 * @param etype diagnostic kind
	 * @param fileName path of the file to read or write
	 * @param offendingToken token the diagnostic points at
	 * @param antlrException recognition exception that caused the syntax error
	 * @param args command-line or template arguments
	 */
	public GrammarSyntaxMessage(ErrorType etype,
								String fileName,
								Token offendingToken,
								RecognitionException antlrException,
								Object... args)
	{
		super(etype, antlrException, offendingToken, args);
		this.fileName = fileName;
		this.offendingToken = offendingToken;
		if ( offendingToken!=null ) {
			line = offendingToken.getLine();
			charPosition = offendingToken.getCharPositionInLine();
		}
	}

    /**
     * Returns the recognition exception that caused this syntax diagnostic.
     *
     * @return the recognition exception that caused this syntax diagnostic
     */
    @Override
    public RecognitionException getCause() {
        return (RecognitionException)super.getCause();
    }
}
