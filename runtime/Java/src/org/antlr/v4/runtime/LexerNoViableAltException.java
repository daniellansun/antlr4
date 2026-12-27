/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;

import java.util.Locale;

/**
 * Indicates that the lexer could not match the input at {@link #getStartIndex()}
 * to any lexer rule.
 */
public class LexerNoViableAltException extends RecognitionException {
	private static final long serialVersionUID = -730999203913001726L;

	/** Matching attempted at what input index? */
	private final int startIndex;

	/** Which configurations did we try at input.index() that couldn't match input.LA(1)? */
	@Nullable
	private final ATNConfigSet deadEndConfigs;

	/**
	 * Creates an exception for a lexer match that failed at {@code startIndex}.
	 *
	 * @param lexer lexer that failed, or {@code null}
	 * @param input input the lexer was reading
	 * @param startIndex input index where matching was attempted
	 * @param deadEndConfigs configurations that could not match the next character
	 */
	public LexerNoViableAltException(@Nullable Lexer lexer,
									 @NotNull CharStream input,
									 int startIndex,
									 @Nullable ATNConfigSet deadEndConfigs) {
		super(lexer, input);
		this.startIndex = startIndex;
		this.deadEndConfigs = deadEndConfigs;
	}

	/**
	 * Returns the input index where matching was attempted.
	 *
	 * @return the start index passed to the constructor
	 */
	public int getStartIndex() {
		return startIndex;
	}

	/**
	 * Returns the configurations that could not match the next character.
	 *
	 * @return the dead-end configurations, or {@code null} when none were recorded
	 */
	@Nullable
	public ATNConfigSet getDeadEndConfigs() {
		return deadEndConfigs;
	}

	/**
	 * Returns the input stream narrowed to {@link CharStream}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the character stream passed to the constructor
	 */
	@Override
	public CharStream getInputStream() {
		return (CharStream)super.getInputStream();
	}

	/**
	 * Returns the exception name and the text of the character at
	 * {@link #getStartIndex()}, or an empty symbol when that index is outside
	 * the input.
	 *
	 * @return a debug description of this exception
	 */
	@Override
	public String toString() {
		String symbol = "";
		if (startIndex >= 0 && startIndex < getInputStream().size()) {
			symbol = getInputStream().getText(Interval.of(startIndex,startIndex));
			symbol = Utils.escapeWhitespace(symbol, false);
		}

		return String.format(Locale.getDefault(), "%s('%s')", LexerNoViableAltException.class.getSimpleName(), symbol);
	}
}
