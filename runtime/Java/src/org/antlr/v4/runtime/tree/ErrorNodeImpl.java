/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.Token;

/** Represents a token that was consumed during resynchronization
 *  rather than during a valid match operation. For example,
 *  we will create this kind of a node during single token insertion
 *  and deletion as well as during "consume until error recovery set"
 *  upon no viable alternative exceptions.
 */
public class ErrorNodeImpl extends TerminalNodeImpl implements ErrorNode
{
	/**
	 * Creates an error node for {@code token}.
	 *
	 * @param token token consumed during recovery
	 */
	public ErrorNodeImpl(Token token) {
		super(token);
	}

	/**
	 * Dispatches to {@link ParseTreeVisitor#visitErrorNode}.
	 *
	 * {@inheritDoc}
	 *
	 * @param visitor visitor to accept
	 * @param <T> result type of {@code visitor}
	 * @return the value returned by {@code visitor}
	 */
	@Override
	public <T> T accept(ParseTreeVisitor<? extends T> visitor) {
		return visitor.visitErrorNode(this);
	}
}
