/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.tree.ErrorNode;

/**
 * The interface for defining strategies to deal with syntax errors encountered
 * during a parse by ANTLR-generated parsers. We distinguish between three
 * different kinds of errors:
 *
 * <ul>
 * <li>The parser could not figure out which path to take in the ATN (none of
 * the available alternatives could possibly match)</li>
 * <li>The current input does not match what we were looking for</li>
 * <li>A predicate evaluated to false</li>
 * </ul>
 *
 * Implementations of this interface report syntax errors by calling
 * {@link Parser#notifyErrorListeners}.
 *
 * <p>TODO: what to do about lexers</p>
 */
public interface ANTLRErrorStrategy {
	/**
	 * Reset the error handler state for the specified {@code recognizer}.
	 * @param recognizer the parser instance
	 */
	void reset(@NotNull Parser recognizer);

	/**
	 * This method is called when an unexpected symbol is encountered during an
	 * inline match operation, such as {@link Parser#match}. If the error
	 * strategy successfully recovers from the match failure, this method
	 * returns the {@link Token} instance which should be treated as the
	 * successful result of the match.
	 *
	 * <p>This method handles the consumption of any tokens - the caller should
	 * <em>not</em> call {@link Parser#consume} after a successful recovery.</p>
	 *
	 * <p>Note that the calling code will not report an error if this method
	 * returns successfully. The error strategy implementation is responsible
	 * for calling {@link Parser#notifyErrorListeners} as appropriate.</p>
	 *
	 * @param recognizer the parser instance
	 * @return the token to treat as the successful match
	 * @throws RecognitionException if the error strategy was not able to
	 * recover from the unexpected input symbol
	 */
	@NotNull
	Token recoverInline(@NotNull Parser recognizer)
		throws RecognitionException;

	/**
	 * This method is called to recover from exception {@code e}. This method is
	 * called after {@link #reportError} by the default exception handler
	 * generated for a rule method.
	 *
	 * @see #reportError
	 *
	 * @param recognizer the parser instance
	 * @param e the recognition exception to recover from
	 * @throws RecognitionException if the error strategy could not recover from
	 * the recognition exception
	 */
	void recover(@NotNull Parser recognizer,
				 @NotNull RecognitionException e)
		throws RecognitionException;

	/**
	 * This method provides the error handler with an opportunity to handle
	 * syntactic or semantic errors in the input stream before they result in a
	 * {@link RecognitionException}.
	 *
	 * <p>The generated code currently contains calls to {@link #sync} after
	 * entering the decision state of a closure block ({@code (...)*} or
	 * {@code (...)+}).</p>
	 *
	 * <p>For an implementation based on Jim Idle's "magic sync" mechanism, see
	 * {@link DefaultErrorStrategy#sync}.</p>
	 *
	 * @see DefaultErrorStrategy#sync
	 *
	 * @param recognizer the parser instance
	 * @throws RecognitionException if an error is detected by the error
	 * strategy but cannot be automatically recovered at the current state in
	 * the parsing process
	 */
	void sync(@NotNull Parser recognizer)
		throws RecognitionException;

	/**
	 * Whether generated parsers must invoke {@link #sync} at decision and
	 * loop sites. {@code false} means {@link #sync} is a documented no-op and
	 * the generated {@code _sync()} helper may skip the virtual call.
	 *
	 * <p>The default is {@code true}. Strategies whose {@link #sync} is empty
	 * (notably {@link BailErrorStrategy}) return {@code false}. A subclass
	 * that overrides {@link #sync} to do work must also return {@code true}
	 * here.</p>
	 *
	 * @return {@code true} when generated parsers must call {@link #sync}
	 * @since 4.13.2.14
	 */
	default boolean isSyncRequired() {
		return true;
	}

	/**
	 * Tests whether or not {@code recognizer} is in the process of recovering
	 * from an error. In error recovery mode, {@link Parser#consume} adds
	 * symbols to the parse tree by calling
	 * {@link Parser#createErrorNode(ParserRuleContext, Token)} then
	 * {@link ParserRuleContext#addErrorNode(ErrorNode)} instead of
	 * {@link Parser#createTerminalNode(ParserRuleContext, Token)}.
	 *
	 * @param recognizer the parser instance
	 * @return {@code true} if the parser is currently recovering from a parse
	 * error, otherwise {@code false}
	 */
	boolean inErrorRecoveryMode(@NotNull Parser recognizer);

	/**
	 * Whether a successful match must call {@link #reportMatch} and consult
	 * {@link #inErrorRecoveryMode} instead of {@link Parser}'s cached recovery
	 * flag. {@code false} means {@link DefaultErrorStrategy#reportMatch} is a
	 * no-op except while the strategy is already recovering, so generated
	 * match sites may skip the virtual call.
	 *
	 * <p>The default is {@code true} (a strategy that implements this interface
	 * directly keeps the historical "every match reports" contract).
	 * {@link DefaultErrorStrategy} returns {@code false}. A subclass that
	 * overrides {@link #reportMatch} or {@link #inErrorRecoveryMode} and needs
	 * those methods on the success path must return {@code true} here, the
	 * same way a {@link #sync} override must return {@code true} from
	 * {@link #isSyncRequired}.</p>
	 *
	 * @return {@code true} when a successful match must call {@link #reportMatch}
	 * @since 4.13.2.18
	 */
	default boolean isReportMatchRequired() {
		return true;
	}

	/**
	 * This method is called when the parser successfully matches an input
	 * symbol, unless {@link #isReportMatchRequired()} is {@code false} and the
	 * parser is not already recovering.
	 *
	 * @param recognizer the parser instance
	 */
	void reportMatch(@NotNull Parser recognizer);

	/**
	 * Report any kind of {@link RecognitionException}. This method is called by
	 * the default exception handler generated for a rule method.
	 *
	 * @param recognizer the parser instance
	 * @param e the recognition exception to report
	 */
	void reportError(@NotNull Parser recognizer,
					 @NotNull RecognitionException e);
}
