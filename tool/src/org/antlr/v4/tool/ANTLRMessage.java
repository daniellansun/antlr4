/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.stringtemplate.v4.ST;

import java.util.Arrays;

/**
 * One diagnostic or informational message produced by the tool.
 */
public class ANTLRMessage {
	private static final Object[] EMPTY_ARGS = new Object[0];

	@NotNull
    private final ErrorType errorType;
	@Nullable
    private final Object[] args;
	@Nullable
    private final Throwable e;

    // used for location template
    /**
     * File name of this tool message.
     */
    public String fileName;
    /**
     * Line of this tool message.
     */
    public int line = -1;
    /**
     * Char position of this tool message.
     */
    public int charPosition = -1;

	/**
	 * G of this tool message.
	 */
	public Grammar g;
	/** Most of the time, we'll have a token such as an undefined rule ref
     *  and so this will be set.
     */
    public Token offendingToken;

	/**
	 * Creates a tool message from {@code errorType}.
	 *
	 * @param errorType diagnostic kind
	 */
	public ANTLRMessage(@NotNull ErrorType errorType) {
        this(errorType, (Throwable)null, Token.INVALID_TOKEN);
    }

    /**
     * Creates a tool message from {@code errorType}, {@code offendingToken}, {@code args}.
     *
     * @param errorType diagnostic kind
     * @param offendingToken token the diagnostic points at
     * @param args command-line or template arguments
     */
    public ANTLRMessage(@NotNull ErrorType errorType, Token offendingToken, Object... args) {
        this(errorType, null, offendingToken, args);
	}

    /**
     * Creates a tool message from {@code errorType}, {@code e}, {@code offendingToken}, {@code args}.
     *
     * @param errorType diagnostic kind
     * @param e the {@code Throwable} value
     * @param offendingToken token the diagnostic points at
     * @param args command-line or template arguments
     */
    public ANTLRMessage(@NotNull ErrorType errorType, @Nullable Throwable e, Token offendingToken, Object... args) {
        this.errorType = errorType;
        this.e = e;
        this.args = args;
		this.offendingToken = offendingToken;
    }

	/**
	 * Returns {@code errorType}.
	 *
	 * @return {@code errorType}
	 */
	@NotNull
    public ErrorType getErrorType() {
        return errorType;
    }

	/**
	 * Returns the args.
	 *
	 * @return the args
	 */
	@NotNull
    public Object[] getArgs() {
		if (args == null) {
			return EMPTY_ARGS;
		}

		return args;
    }

	/**
	 * Returns the message template.
	 *
	 * @param verbose the verbose
	 * @return the message template
	 */
	public ST getMessageTemplate(boolean verbose) {
		ST messageST = new ST(getErrorType().msg);
		messageST.impl.name = errorType.name();

		messageST.add("verbose", verbose);
		Object[] args = getArgs();
		for (int i=0; i<args.length; i++) {
			String attr = "arg";
			if ( i>0 ) attr += i + 1;
			messageST.add(attr, args[i]);
		}
		if ( args.length<1 ) messageST.add("arg", null); // some messages ref arg
		if ( args.length<2 ) messageST.add("arg2", null); // some messages ref arg2

		Throwable cause = getCause();
		if ( cause!=null ) {
			messageST.add("exception", cause);
			messageST.add("stackTrace", cause.getStackTrace());
		}
		else {
			messageST.add("exception", null); // avoid ST error msg
			messageST.add("stackTrace", null);
		}

		return messageST;
	}

	/**
	 * Returns {@code e}.
	 *
	 * @return {@code e}
	 */
	@Nullable
    public Throwable getCause() {
        return e;
    }

	/**
	 * Returns the debug text of this tool message.
	 *
	 * @return the debug text of this tool message
	 */
	@Override
	public String toString() {
		return "Message{" +
			   "errorType=" + getErrorType() +
			   ", args=" + Arrays.asList(getArgs()) +
			   ", e=" + getCause() +
			   ", fileName='" + fileName + '\'' +
			   ", line=" + line +
			   ", charPosition=" + charPosition +
			   '}';
	}
}
