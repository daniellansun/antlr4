/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.SimulatorState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.BitSet;

/**
 * Provides an empty default implementation of {@link ANTLRErrorListener}. The
 * default implementation of each method does nothing, but can be overridden as
 * necessary.
 *
 * @author Sam Harwell
 */
public class BaseErrorListener implements ParserErrorListener {
	/**
	 * Does nothing.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer recognizer that reported the error
	 * @param offendingSymbol offending symbol supplied by the recognizer
	 * @param line line number supplied by the recognizer
	 * @param charPositionInLine character position in {@code line}
	 * @param msg error message
	 * @param e recognition exception supplied by the recognizer
	 */
	@Override
	public <T extends Token> void syntaxError(@NotNull Recognizer<T, ?> recognizer,
											  @Nullable T offendingSymbol,
											  int line,
											  int charPositionInLine,
											  @NotNull String msg,
											  @Nullable RecognitionException e)
	{
	}

	/**
	 * Does nothing.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that found the ambiguity
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param exact whether {@code ambigAlts} is the exact ambiguous set
	 * @param ambigAlts ambiguous alternatives reported by the parser
	 * @param configs configuration set at the ambiguity
	 */
	@Override
	public void reportAmbiguity(@NotNull Parser recognizer,
								@NotNull DFA dfa,
								int startIndex,
								int stopIndex,
								boolean exact,
								@Nullable BitSet ambigAlts,
								@NotNull ATNConfigSet configs)
	{
	}

	/**
	 * Does nothing.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that is falling back to full context
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param conflictingAlts alternatives that conflicted in SLL
	 * @param conflictState simulator state at the conflict
	 */
	@Override
	public void reportAttemptingFullContext(@NotNull Parser recognizer,
											@NotNull DFA dfa,
											int startIndex,
											int stopIndex,
											@Nullable BitSet conflictingAlts,
											@NotNull SimulatorState conflictState)
	{
	}

	/**
	 * Does nothing.
	 *
	 * {@inheritDoc}
	 *
	 * @param recognizer parser that resolved a context-sensitive decision
	 * @param dfa decision DFA
	 * @param startIndex index of the first input token in the decision
	 * @param stopIndex index of the last input token in the decision
	 * @param prediction alternative chosen by full-context prediction
	 * @param acceptState simulator state that accepted {@code prediction}
	 */
	@Override
	public void reportContextSensitivity(@NotNull Parser recognizer,
										 @NotNull DFA dfa,
										 int startIndex,
										 int stopIndex,
										 int prediction,
										 @NotNull SimulatorState acceptState)
	{
	}
}
