/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;

/** This signifies any kind of mismatched input exceptions such as
 *  when the current input does not match the expected token.
 */
public class InputMismatchException extends RecognitionException {
	private static final long serialVersionUID = 1532568338707443067L;

	/**
	 * Creates an exception for the current token of {@code recognizer}.
	 *
	 * @param recognizer parser that failed to match
	 */
	public InputMismatchException(@NotNull Parser recognizer) {
		super(recognizer, recognizer.getInputStream(), recognizer._ctx);
		this.setOffendingToken(recognizer, recognizer.getCurrentToken());
	}

	/**
	 * Creates an exception for {@code recognizer}'s current token at ATN state
	 * {@code state} and context {@code ctx}.
	 *
	 * @param recognizer parser that failed to match
	 * @param state ATN state stored as the offending state
	 * @param ctx context stored on this exception
	 */
	public InputMismatchException(Parser recognizer, int state, ParserRuleContext ctx) {
		super(recognizer, recognizer.getInputStream(), ctx);
		this.setOffendingState(state);
		this.setOffendingToken(recognizer, recognizer.getCurrentToken());
	}
}
