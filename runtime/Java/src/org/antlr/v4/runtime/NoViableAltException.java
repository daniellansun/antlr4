/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

/** Indicates that the parser could not decide which of two or more paths
 *  to take based upon the remaining input. It tracks the starting token
 *  of the offending input and also knows where the parser was
 *  in the various paths when the error. Reported by reportNoViableAlternative()
 */
public class NoViableAltException extends RecognitionException {
	private static final long serialVersionUID = 5096000008992867052L;

	/** Which configurations did we try at input.index() that couldn't match input.LT(1)? */
	@Nullable
	private final ATNConfigSet deadEndConfigs;

	/**
	 * Over-approximate expected-token set attached to a static {@code 0xFF}
	 * LL(1) reject certificate, or {@code null} for dynamic exceptions.
	 */
	@Nullable
	private final IntervalSet staticExpectedTokens;

	/** The token object at the start index; the input stream might
	 * 	not be buffering tokens so get a reference to it. (At the
	 *  time the error occurred, of course the stream needs to keep a
	 *  buffer all of the tokens but later we might not have access to those.)
	 */
	@NotNull
	private final Token startToken;

	/**
	 * Creates an LL(1) exception at {@code recognizer}'s current token.
	 * The start and offending tokens are that current token, and no dead-end
	 * configurations are recorded.
	 *
	 * @param recognizer parser that found no viable alternative
	 */
	public NoViableAltException(@NotNull Parser recognizer) { // LL(1) error
		this(recognizer,
			 recognizer.getInputStream(),
			 recognizer.getCurrentToken(),
			 recognizer.getCurrentToken(),
			 null,
			 recognizer._ctx);
	}

	/**
	 * Creates an exception with no static expected-token set.
	 *
	 * @param recognizer recognizer that failed
	 * @param input token stream being parsed
	 * @param startToken token where the unsuccessful decision started
	 * @param offendingToken token that could not be matched
	 * @param deadEndConfigs configurations that could not match the input
	 * @param ctx parse context at the failure
	 */
	public NoViableAltException(@NotNull Recognizer<Token, ?> recognizer,
								@NotNull TokenStream input,
								@NotNull Token startToken,
								@NotNull Token offendingToken,
								@Nullable ATNConfigSet deadEndConfigs,
								@NotNull ParserRuleContext ctx)
	{
		this(recognizer, input, startToken, offendingToken, deadEndConfigs, ctx, null);
	}

	/**
	 * Constructs a {@link NoViableAltException} with an optional static
	 * over-approximate expected-token set from a {@code 0xFF} LL(1) reject
	 * certificate.
	 *
	 * @param recognizer recognizer that failed, or {@code null}
	 * @param input token stream being parsed
	 * @param startToken token where the unsuccessful decision started
	 * @param offendingToken token that could not be matched
	 * @param deadEndConfigs configurations that could not match the input
	 * @param ctx parse context at the failure
	 * @param staticExpectedTokens over-approximate expected tokens, or {@code null}
	 */
	public NoViableAltException(@Nullable Recognizer<Token, ?> recognizer,
								@NotNull TokenStream input,
								@NotNull Token startToken,
								@NotNull Token offendingToken,
								@Nullable ATNConfigSet deadEndConfigs,
								@NotNull ParserRuleContext ctx,
								@Nullable IntervalSet staticExpectedTokens)
	{
		super(recognizer, input, ctx);
		this.deadEndConfigs = deadEndConfigs;
		this.staticExpectedTokens = staticExpectedTokens;
		this.startToken = startToken;
		this.setOffendingToken(recognizer, offendingToken);
	}

	/**
	 * Returns the token at which the unsuccessful decision started.
	 *
	 * @return the start token
	 */
	public Token getStartToken() {
		return startToken;
	}

	/**
	 * Returns the configurations that could not match the input.
	 *
	 * @return the dead-end configurations, or {@code null} when none were recorded
	 */
	@Nullable
	public ATNConfigSet getDeadEndConfigs() {
		return deadEndConfigs;
	}

	/**
	 * Returns the over-approximate expected-token set for a static
	 * {@code 0xFF} LL(1) reject certificate (or an empty read-only
	 * {@link IntervalSet} if the static summary was unavailable), or
	 * {@code null} when this exception was not raised by a static {@code 0xFF}
	 * reject.
	 *
	 * <p>This set reflects the static certificate's over-approximation
	 * (assuming predicates true), not
	 * {@link org.antlr.v4.runtime.atn.LL1Analyzer} and not
	 * {@link DefaultErrorStrategy#reportNoViableAlternative}'s listener text.</p>
	 *
	 * @return the static expected-token set, or {@code null} when this exception
	 * was not raised by a static {@code 0xFF} reject
	 */
	@Nullable
	public IntervalSet getStaticExpectedTokens() {
		return staticExpectedTokens;
	}

	/**
	 * Computes the expected continuation token types at the point where this
	 * exception was raised, combining static reject certificates, predicate-filtered
	 * {@link #getDeadEndConfigs()}, and context-aware {@link org.antlr.v4.runtime.atn.LL1Analyzer}
	 * follow sets.
	 *
	 * @return the expected continuation token set, or {@code null} if unavailable
	 * @since 4.13.2.24
	 */
	@Nullable
	public IntervalSet getExpectedContinuationTokens() {
		return ParserDiagnostics.getExpectedContinuationTokens(this);
	}

}
