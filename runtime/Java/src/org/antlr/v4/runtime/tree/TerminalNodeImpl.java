/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Interval;


/**
 * Default {@link TerminalNode} that stores a token and an optional parent.
 */
public class TerminalNodeImpl implements TerminalNode {
	/**
	 * Token matched by this leaf.
	 */
	public Token symbol;

	/**
	 * Parent rule node, or {@code null} when this leaf is the root.
	 */
	public RuleNode parent;

	/**
	 * Creates a terminal whose parent is unset.
	 *
	 * @param symbol token matched by this leaf
	 */
	public TerminalNodeImpl(Token symbol) {	this.symbol = symbol;	}

	/**
	 * Constructs a terminal node with both its token symbol and parent rule node.
	 *
	 * @param symbol token matched by this leaf
	 * @param parent parent rule node
	 * @since 4.13.2.19
	 */
	public TerminalNodeImpl(Token symbol, RuleNode parent) {
		this.symbol = symbol;
		this.parent = parent;
	}

	/**
	 * Returns {@code null}. A terminal has no children.
	 *
	 * {@inheritDoc}
	 *
	 * @param i child index; ignored
	 * @return {@code null}
	 */
	@Override
	public ParseTree getChild(int i) {return null;}

	/**
	 * Returns {@link #symbol}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the token stored in this leaf
	 */
	@Override
	public Token getSymbol() {return symbol;}

	/**
	 * Returns {@link #parent}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the parent rule node
	 */
	@Override
	public RuleNode getParent() { return parent; }

	/**
	 * Stores {@code parent} in {@link #parent}.
	 *
	 * {@inheritDoc}
	 *
	 * @param parent the new parent
	 */
	@Override
	public void setParent(RuleContext parent) {
		this.parent = parent;
	}

	/**
	 * Returns {@link #symbol}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the token stored in this leaf
	 */
	@Override
	public Token getPayload() { return symbol; }

	/**
	 * Returns the token index of {@link #symbol} as a one-token interval.
	 * Returns {@link Interval#INVALID} when {@link #symbol} is {@code null}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the source interval of this leaf
	 */
	@Override
	public Interval getSourceInterval() {
		if (symbol != null) {
			int tokenIndex = symbol.getTokenIndex();
			return new Interval(tokenIndex, tokenIndex);
		}

		return Interval.INVALID;
	}

	/**
	 * Returns {@code 0}. A terminal has no children.
	 *
	 * {@inheritDoc}
	 *
	 * @return {@code 0}
	 */
	@Override
	public int getChildCount() { return 0; }

	/**
	 * Dispatches to {@link ParseTreeVisitor#visitTerminal}.
	 *
	 * {@inheritDoc}
	 *
	 * @param visitor visitor to accept
	 * @param <T> result type of {@code visitor}
	 * @return the value returned by {@code visitor}
	 */
	@Override
	public <T> T accept(ParseTreeVisitor<? extends T> visitor) {
		return visitor.visitTerminal(this);
	}

	/**
	 * Returns {@link Token#getText()} of {@link #symbol}, or {@code null}
	 * when {@link #symbol} is {@code null}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the token text
	 */
	@Override
	public String getText() {
		if (symbol != null) {
			return symbol.getText();
		}

		return null;
	}

	/**
	 * Forwards to {@link #toString()}. {@code parser} is not consulted.
	 *
	 * {@inheritDoc}
	 *
	 * @param parser parser supplied by the caller; ignored
	 * @return the same text as {@link #toString()}
	 */
	@Override
	public String toStringTree(Parser parser) {
		return toString();
	}

	/**
	 * Returns {@code <EOF>} for an end-of-file token, {@code <null>} when
	 * {@link #symbol} is {@code null}, and otherwise the token text.
	 *
	 * @return the display text of this leaf
	 */
	@Override
	public String toString() {
		if (symbol != null) {
			if ( symbol.getType() == Token.EOF ) {
				return "<EOF>";
			}

			return symbol.getText();
		}
		else {
			return "<null>";
		}
	}

	/**
	 * Forwards to {@link #toString()}.
	 *
	 * {@inheritDoc}
	 *
	 * @return the same text as {@link #toString()}
	 */
	@Override
	public String toStringTree() {
		return toString();
	}
}
