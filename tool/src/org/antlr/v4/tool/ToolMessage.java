/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.Token;

/** A generic message from the tool such as "file not found" type errors; there
 *  is no reason to create a special object for each error unlike the grammar
 *  errors, which may be rather complex.
 *
 *  Sometimes you need to pass in a filename or something to say it is "bad".
 *  Allow a generic object to be passed in and the string template can deal
 *  with just printing it or pulling a property out of it.
 */
public class ToolMessage extends ANTLRMessage {
	/**
	 * Creates a tool message with no arguments.
	 *
	 * @param errorType diagnostic kind
	 */
	public ToolMessage(ErrorType errorType) {
		super(errorType);
	}
    /**
     * Creates a tool message from {@code errorType}, {@code args}.
     *
     * @param errorType diagnostic kind
     * @param args command-line or template arguments
     */
    public ToolMessage(ErrorType errorType, Object... args) {
        super(errorType, null, Token.INVALID_TOKEN, args);
    }
    /**
     * Creates a tool message from {@code errorType}, {@code e}, {@code args}.
     *
     * @param errorType diagnostic kind
     * @param e the {@code Throwable} value
     * @param args command-line or template arguments
     */
    public ToolMessage(ErrorType errorType, Throwable e, Object... args) {
        super(errorType, e, Token.INVALID_TOKEN, args);
    }
}
