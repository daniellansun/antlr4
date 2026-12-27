/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple2;

/**
 * This default implementation of {@link TokenFactory} creates
 * {@link CommonToken} objects.
 */
public class CommonTokenFactory implements TokenFactory {
	/**
	 * The default {@link CommonTokenFactory} instance.
	 *
	 * <p>
	 * This token factory does not explicitly copy token text when constructing
	 * tokens.</p>
	 */
	public static final TokenFactory DEFAULT = new CommonTokenFactory();

	/**
	 * Indicates whether {@link CommonToken#setText} should be called after
	 * constructing tokens to explicitly set the text. This is useful for cases
	 * where the input stream might not be able to provide arbitrary substrings
	 * of text from the input after the lexer creates a token (e.g. the
	 * implementation of {@link CharStream#getText} in
	 * {@link UnbufferedCharStream} throws an
	 * {@link UnsupportedOperationException}). Explicitly setting the token text
	 * allows {@link Token#getText} to be called at any time regardless of the
	 * input stream implementation.
	 *
	 * <p>
	 * The default value is {@code false} to avoid the performance and memory
	 * overhead of copying text for every token unless explicitly requested.</p>
	 */
	protected final boolean copyText;

	/**
	 * Constructs a {@link CommonTokenFactory} with the specified value for
	 * {@link #copyText}.
	 *
	 * <p>
	 * When {@code copyText} is {@code false}, the {@link #DEFAULT} instance
	 * should be used instead of constructing a new instance.</p>
	 *
	 * @param copyText The value for {@link #copyText}.
	 */
	public CommonTokenFactory(boolean copyText) { this.copyText = copyText; }

	/**
	 * Constructs a {@link CommonTokenFactory} with {@link #copyText} set to
	 * {@code false}.
	 *
	 * <p>
	 * The {@link #DEFAULT} instance should be used instead of calling this
	 * directly.</p>
	 */
	public CommonTokenFactory() { this(false); }

	/**
	 * Creates a {@link CommonToken}. When {@code text} is not {@code null},
	 * that text is stored on the token. Otherwise, when {@link #copyText} is
	 * set and {@code source} has a character stream, the token text is copied
	 * from that stream.
	 *
	 * {@inheritDoc}
	 *
	 * @param source token source and character stream pair
	 * @param type token type
	 * @param text explicit text, or {@code null} to derive it
	 * @param channel token channel
	 * @param start start character index
	 * @param stop stop character index
	 * @param line line number
	 * @param charPositionInLine character position in {@code line}
	 * @return the new token
	 */
	@Override
	public CommonToken create(Tuple2<? extends TokenSource, CharStream> source, int type, String text,
							  int channel, int start, int stop,
							  int line, int charPositionInLine)
	{
		CommonToken t = new CommonToken(source, type, channel, start, stop, line, charPositionInLine);
		if ( text!=null ) {
			t.setText(text);
		}
		else if ( copyText && source.getItem2() != null ) {
			CharStream input = source.getItem2();
			t.setText(input instanceof CodePointCharStream
				? t.codePointTokenText((CodePointCharStream) input)
				: input.getText(Interval.of(start, stop)));
		}

		return t;
	}

	/**
	 * Creates a {@link CommonToken} of {@code type} with {@code text}.
	 *
	 * {@inheritDoc}
	 *
	 * @param type token type
	 * @param text token text
	 * @return the new token
	 */
	@Override
	public CommonToken create(int type, String text) {
		return new CommonToken(type, text);
	}
}
