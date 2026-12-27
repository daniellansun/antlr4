/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Nullable;

/** The root of the ANTLR exception hierarchy. In general, ANTLR tracks just
 *  3 kinds of errors: prediction errors, failed predicate errors, and
 *  mismatched input errors. In each case, the parser knows where it is
 *  in the input, where it is in the ATN, the rule invocation stack,
 *  and what kind of problem occurred.
 */
public class RecognitionException extends RuntimeException {
	private static final long serialVersionUID = -3861826954750022374L;

	/** The {@link Recognizer} where this exception originated. */
	@Nullable
	private final Recognizer<?, ?> recognizer;

	@Nullable
	private final RuleContext ctx;

	@Nullable
	private final IntStream input;

	/**
	 * The current {@link Token} when an error occurred. Since not all streams
	 * support accessing symbols by index, we have to track the {@link Token}
	 * instance itself.
	 */
	private Token offendingToken;

	private int offendingState = -1;

	/**
	 * Creates an exception raised by {@code lexer} while reading {@code input}.
	 * The context is left unset.
	 *
	 * @param lexer lexer that failed, or {@code null}
	 * @param input character stream being lexed
	 */
	public RecognitionException(@Nullable Lexer lexer,
								CharStream input)
	{
		this.recognizer = lexer;
		this.input = input;
		this.ctx = null;
	}

	/**
	 * Creates an exception for {@code recognizer}. When {@code recognizer} is
	 * not {@code null}, the offending state is {@code recognizer.getState()}.
	 *
	 * @param recognizer recognizer that failed, or {@code null}
	 * @param input input stream at the failure
	 * @param ctx parse context at the failure
	 */
	public RecognitionException(@Nullable Recognizer<Token, ?> recognizer,
								@Nullable IntStream input,
								@Nullable ParserRuleContext ctx)
	{
		this.recognizer = recognizer;
		this.input = input;
		this.ctx = ctx;
		if ( recognizer!=null ) this.offendingState = recognizer.getState();
	}

	/**
	 * Creates an exception with {@code message}. When {@code recognizer} is
	 * not {@code null}, the offending state is {@code recognizer.getState()}.
	 *
	 * @param message detail message
	 * @param recognizer recognizer that failed, or {@code null}
	 * @param input input stream at the failure
	 * @param ctx parse context at the failure
	 */
	public RecognitionException(String message,
								@Nullable Recognizer<Token, ?> recognizer,
								@Nullable IntStream input,
								@Nullable ParserRuleContext ctx)
	{
		super(message);
		this.recognizer = recognizer;
		this.input = input;
		this.ctx = ctx;
		if ( recognizer!=null ) this.offendingState = recognizer.getState();
	}

	/**
	 * Get the ATN state number the parser was in at the time the error
	 * occurred. For {@link NoViableAltException} and
	 * {@link LexerNoViableAltException} exceptions, this is the
	 * {@link DecisionState} number. For others, it is the state whose outgoing
	 * edge we couldn't match.
	 *
	 * <p>If the state number is not known, this method returns -1.</p>
	 *
	 * @return the offending ATN state number, or -1 when it is not known
	 */
	public int getOffendingState() {
		return offendingState;
	}

	/**
	 * Stores the ATN state returned by {@link #getOffendingState}.
	 *
	 * @param offendingState ATN state number to store
	 */
	protected final void setOffendingState(int offendingState) {
		this.offendingState = offendingState;
	}

	/**
	 * Gets the set of input symbols which could potentially follow the
	 * previously matched symbol at the time this exception was thrown.
	 *
	 * <p>If the set of expected tokens is not known and could not be computed,
	 * this method returns {@code null}.</p>
	 *
	 * @return The set of token types that could potentially follow the current
	 * state in the ATN, or {@code null} if the information is not available.
	 */
	@Nullable
	public IntervalSet getExpectedTokens() {
		if (recognizer != null) {
			return recognizer.getATN().getExpectedTokens(offendingState, ctx);
		}

		return null;
	}

	/**
	 * Gets the {@link RuleContext} at the time this exception was thrown.
	 *
	 * <p>If the context is not available, this method returns {@code null}.</p>
	 *
	 * @return The {@link RuleContext} at the time this exception was thrown.
	 * If the context is not available, this method returns {@code null}.
	 */
	@Nullable
	public RuleContext getContext() {
		return ctx;
	}

	/**
	 * Alias for {@link #getContext()} providing source/binary compatibility with
	 * upstream {@code org.antlr:4.13.2}.
	 *
	 * @return the {@link RuleContext} at the time this exception was thrown, or {@code null}
	 * @since 4.13.2.24
	 */
	@Nullable
	public RuleContext getCtx() {
		return getContext();
	}

	/**
	 * Gets the input stream which is the symbol source for the recognizer where
	 * this exception was thrown.
	 *
	 * <p>If the input stream is not available, this method returns {@code null}.</p>
	 *
	 * @return The input stream which is the symbol source for the recognizer
	 * where this exception was thrown, or {@code null} if the stream is not
	 * available.
	 */
	@Nullable
	public IntStream getInputStream() {
		return input;
	}

	/**
	 * Returns the token stored for this exception.
	 *
	 * @return the offending token, or {@code null} when none was stored
	 */
	@Nullable
	public Token getOffendingToken() {
		return offendingToken;
	}

	/**
	 * Stores {@code offendingToken} when {@code recognizer} is the recognizer
	 * passed to the constructor. Otherwise the stored token is left unchanged.
	 *
	 * @param recognizer recognizer that must match {@link #getRecognizer()}
	 * @param offendingToken token to store
	 */
	protected final <Symbol extends Token> void setOffendingToken(Recognizer<Symbol, ?> recognizer, @Nullable Symbol offendingToken) {
		if (recognizer == this.recognizer) {
			this.offendingToken = offendingToken;
		}
	}

	/**
	 * Sets the offending {@link Token} associated with this exception.
	 *
	 * @param offendingToken the offending token, or {@code null}
	 * @since 4.13.2.25
	 */
	protected final void setOffendingToken(@Nullable Token offendingToken) {
		this.offendingToken = offendingToken;
	}

	/**
	 * Gets the {@link Recognizer} where this exception occurred.
	 *
	 * <p>If the recognizer is not available, this method returns {@code null}.</p>
	 *
	 * @return The recognizer where this exception occurred, or {@code null} if
	 * the recognizer is not available.
	 */
	@Nullable
	public Recognizer<?, ?> getRecognizer() {
		return recognizer;
	}

	/**
	 * Returns the offending token when {@code recognizer} is the recognizer
	 * stored by this exception, and {@code null} otherwise.
	 *
	 * @param recognizer recognizer to compare with {@link #getRecognizer()}
	 * @param <T> token type expected by {@code recognizer}
	 * @return the offending token, or {@code null} when {@code recognizer} does not match
	 */
	@SuppressWarnings("unchecked") // safe
	public <T> T getOffendingToken(Recognizer<T, ?> recognizer) {
		return this.recognizer == recognizer ? (T)offendingToken : null;
	}
}
