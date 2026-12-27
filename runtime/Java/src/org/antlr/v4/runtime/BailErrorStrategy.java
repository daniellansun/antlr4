/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.ParseCancellationException;

/**
 * This implementation of {@link ANTLRErrorStrategy} responds to syntax errors
 * by immediately canceling the parse operation with a
 * {@link ParseCancellationException}. The implementation ensures that the
 * {@link ParserRuleContext#exception} field is set for all parse tree nodes
 * that were not completed prior to encountering the error.
 *
 * <p>
 * This error strategy is useful in the following scenarios.</p>
 *
 * <ul>
 * <li><strong>Two-stage parsing:</strong> This error strategy allows the first
 * stage of two-stage parsing to immediately terminate if an error is
 * encountered, and immediately fall back to the second stage. In addition to
 * avoiding wasted work by attempting to recover from errors here, the empty
 * implementation of {@link BailErrorStrategy#sync} improves the performance of
 * the first stage.</li>
 * <li><strong>Silent validation:</strong> When syntax errors are not being
 * reported or logged, and the parse result is simply ignored if errors occur,
 * the {@link BailErrorStrategy} avoids wasting work on recovering from errors
 * when the result will be ignored either way.</li>
 * </ul>
 *
 * <p>
 * {@code myparser.setErrorHandler(new BailErrorStrategy());}</p>
 *
 * @see Parser#setErrorHandler(ANTLRErrorStrategy)
 */
public class BailErrorStrategy extends DefaultErrorStrategy {
    /**
     * Instead of recovering from exception {@code e}, re-throw it wrapped
     * in a {@link ParseCancellationException} so it is not caught by the
     * rule function catches.  Use {@link Exception#getCause()} to get the
     * original {@link RecognitionException}.
     *
     * <p>Also stores {@code e} in {@link ParserRuleContext#exception} on
     * {@code recognizer}'s context and each of its parents.</p>
     *
     * @param recognizer parser whose context chain is marked
     * @param e exception that cancelled the parse
     * @throws ParseCancellationException always, with {@code e} as its cause
     */
    @Override
    public void recover(Parser recognizer, RecognitionException e) {
		for (ParserRuleContext context = recognizer.getContext(); context != null; context = context.getParent()) {
			context.exception = e;
		}

        throw new ParseCancellationException(e);
    }

    /**
     * Make sure we don't attempt to recover inline; if the parser
     * successfully recovers, it won't throw an exception.
     *
     * <p>Creates an {@link InputMismatchException}, stores it on
     * {@code recognizer}'s context chain, and throws
     * {@link ParseCancellationException}.</p>
     *
     * @param recognizer parser whose context chain is marked
     * @return nothing; this method always throws
     * @throws ParseCancellationException always
     */
    @Override
    public Token recoverInline(Parser recognizer)
        throws RecognitionException
    {
		InputMismatchException e = new InputMismatchException(recognizer);
		for (ParserRuleContext context = recognizer.getContext(); context != null; context = context.getParent()) {
			context.exception = e;
		}

        throw new ParseCancellationException(e);
    }

    /**
     * Make sure we don't attempt to recover from problems in subrules.
     *
     * @param recognizer parser that requested a sync; ignored
     */
    @Override
    public void sync(Parser recognizer) { }

	/**
	 * {@inheritDoc}
	 *
	 * <p>{@link #sync} is empty. Generated parsers skip the virtual call for
	 * the two-stage SLL / silent-validation path. Subclasses that override
	 * {@link #sync} to do work must also override this method and return
	 * {@code true}.</p>
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean isSyncRequired() {
		return false;
	}
}
