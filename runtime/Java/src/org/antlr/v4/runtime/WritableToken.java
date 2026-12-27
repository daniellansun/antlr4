/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

/**
 * A {@link Token} whose text, type, position, channel, and index can be changed.
 */
public interface WritableToken extends Token {
	/**
	 * Replaces the text returned by {@link #getText()}.
	 *
	 * @param text the new token text
	 */
	public void setText(String text);

	/**
	 * Replaces the type returned by {@link #getType()}.
	 *
	 * @param ttype the new token type
	 */
	public void setType(int ttype);

	/**
	 * Replaces the line returned by {@link #getLine()}.
	 *
	 * @param line the new line number
	 */
	public void setLine(int line);

	/**
	 * Replaces the position returned by {@link #getCharPositionInLine()}.
	 *
	 * @param pos the new character position in the line
	 */
	public void setCharPositionInLine(int pos);

	/**
	 * Replaces the channel returned by {@link #getChannel()}.
	 *
	 * @param channel the new channel
	 */
	public void setChannel(int channel);

	/**
	 * Replaces the index returned by {@link #getTokenIndex()}.
	 *
	 * @param index the new token index
	 */
	public void setTokenIndex(int index);
}
