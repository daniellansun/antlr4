/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AbstractPredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Locale;

/** A semantic predicate failed during validation.  Validation of predicates
 *  occurs when normally parsing the alternative just like matching a token.
 *  Disambiguating predicate evaluation occurs when we test a predicate during
 *  prediction.
 */
public class FailedPredicateException extends RecognitionException {
	private static final long serialVersionUID = 5379330841495778709L;

	private final int ruleIndex;
	private final int predicateIndex;
	private final String predicate;

	/**
	 * Creates an exception for the predicate transition leaving
	 * {@code recognizer}'s current ATN state.
	 *
	 * @param recognizer parser whose current state failed a predicate
	 */
	public FailedPredicateException(@NotNull Parser recognizer) {
		this(recognizer, null);
	}

	/**
	 * Creates an exception for {@code predicate} at {@code recognizer}'s current state.
	 *
	 * @param recognizer parser whose current state failed a predicate
	 * @param predicate predicate text stored by this exception
	 */
	public FailedPredicateException(@NotNull Parser recognizer, @Nullable String predicate) {
		this(recognizer, predicate, null);
	}

	/**
	 * Creates an exception for {@code predicate}. When {@code message} is
	 * {@code null}, the message is {@code failed predicate: {predicate}?}.
	 * Rule and predicate indexes are taken from a {@link PredicateTransition}
	 * on the current state, or left at {@code 0} for any other transition.
	 *
	 * @param recognizer parser whose current state failed a predicate
	 * @param predicate predicate text stored by this exception
	 * @param message detail message, or {@code null} to format one from {@code predicate}
	 */
	public FailedPredicateException(@NotNull Parser recognizer,
									@Nullable String predicate,
									@Nullable String message)
	{
		super(formatMessage(predicate, message), recognizer, recognizer.getInputStream(), recognizer._ctx);
		ATNState s = recognizer.getInterpreter().atn.states.get(recognizer.getState());

		AbstractPredicateTransition trans = (AbstractPredicateTransition)s.transition(0);
		if (trans instanceof PredicateTransition) {
			this.ruleIndex = ((PredicateTransition)trans).ruleIndex;
			this.predicateIndex = ((PredicateTransition)trans).predIndex;
		}
		else {
			this.ruleIndex = 0;
			this.predicateIndex = 0;
		}

		this.predicate = predicate;
		this.setOffendingToken(recognizer, recognizer.getCurrentToken());
	}

	/**
	 * Returns the rule index recorded from the failed {@link PredicateTransition}.
	 *
	 * @return the rule index, or {@code 0} when the transition was not a predicate
	 */
	public int getRuleIndex() {
		return ruleIndex;
	}

	/**
	 * Returns the predicate index recorded from the failed {@link PredicateTransition}.
	 *
	 * @return the predicate index, or {@code 0} when the transition was not a predicate
	 */
	public int getPredIndex() {
		return predicateIndex;
	}

	/**
	 * Returns the predicate text passed to the constructor.
	 *
	 * @return the predicate text, or {@code null} when none was supplied
	 */
	@Nullable
	public String getPredicate() {
		return predicate;
	}

	@NotNull
	private static String formatMessage(@Nullable String predicate, @Nullable String message) {
		if (message != null) {
			return message;
		}

		return String.format(Locale.getDefault(), "failed predicate: {%s}?", predicate);
	}
}
