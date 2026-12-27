/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.Collection;

/**
 * This implementation of {@link ANTLRErrorListener} dispatches all calls to a
 * collection of delegate listeners. This reduces the effort required to support multiple
 * listeners.
 *
 * @author Sam Harwell
 */
public class ProxyErrorListener<Symbol> implements ANTLRErrorListener<Symbol> {
	private final Collection<? extends ANTLRErrorListener<? super Symbol>> delegates;

	/**
	 * Creates a listener that forwards to every element of {@code delegates}.
	 *
	 * @param delegates listeners that receive each call
	 * @throws NullPointerException when {@code delegates} is {@code null}
	 */
	public ProxyErrorListener(Collection<? extends ANTLRErrorListener<? super Symbol>> delegates) {
		if (delegates == null) {
			throw new NullPointerException("delegates");
		}

		this.delegates = delegates;
	}

	/**
	 * Returns the listeners passed to the constructor.
	 *
	 * @return the delegate listeners
	 */
	protected Collection<? extends ANTLRErrorListener<? super Symbol>> getDelegates() {
		return delegates;
	}

	/**
	 * Forwards the syntax error to each delegate.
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
	public <T extends Symbol> void syntaxError(@NotNull Recognizer<T, ?> recognizer,
											   @Nullable T offendingSymbol,
											   int line,
											   int charPositionInLine,
											   @NotNull String msg,
											   @Nullable RecognitionException e)
	{
		for (ANTLRErrorListener<? super Symbol> listener : delegates) {
			listener.syntaxError(recognizer, offendingSymbol, line, charPositionInLine, msg, e);
		}
	}
}
