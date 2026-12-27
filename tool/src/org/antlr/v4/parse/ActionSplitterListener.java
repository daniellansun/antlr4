/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.Token;

/** Listener interface invoked by {@code ActionSplitter} when parsing embedded grammar actions. */
public interface ActionSplitterListener {
    /**
     * Called for a {@code $x.y} attribute reference.
     *
     * @param expr action text that contained the reference
     * @param x left-hand token in the attribute expression
     * @param y right-hand token in the attribute expression
     */
    void qualifiedAttr(String expr, Token x, Token y);
	/**
	 * Called for a {@code $x = expr;} assignment.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	void setAttr(String expr, Token x, Token rhs);
	/**
	 * Called for a {@code $x} attribute reference.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 */
	void attr(String expr, Token x);

	/**
	 * Called for a {@code $x::y = expr;} assignment.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	void setNonLocalAttr(String expr, Token x, Token y, Token rhs);
	/**
	 * Called for a {@code $x::y} attribute reference.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 */
	void nonLocalAttr(String expr, Token x, Token y);

    /**
     * Called for a run of action text that is not an attribute expression.
     *
     * @param text literal action text
     */
    void text(String text);
}
