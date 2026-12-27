/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.Token;
import org.antlr.v4.parse.ActionSplitterListener;

/**
 * No-op {@link org.antlr.v4.parse.ActionSplitterListener} used when action text is scanned but not checked.
 */
public class BlankActionSplitterListener implements ActionSplitterListener {
	/**
	 * Ignores a {@code $x.y} reference.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 */
	@Override
	public void qualifiedAttr(String expr, Token x, Token y) {
	}

	/**
	 * Ignores a {@code $x = expr;} assignment.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	@Override
	public void setAttr(String expr, Token x, Token rhs) {
	}

	/**
	 * Ignores a {@code $x} reference.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 */
	@Override
	public void attr(String expr, Token x) {
	}

	/**
	 * Ignores a template instance. This callback is not part of {@link org.antlr.v4.parse.ActionSplitterListener}.
	 *
	 * @param expr action text that contained the reference
	 */
	public void templateInstance(String expr) {
	}

	/**
	 * Ignores a {@code $x::y} reference.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 */
	@Override
	public void nonLocalAttr(String expr, Token x, Token y) {
	}

	/**
	 * Ignores a {@code $x::y = expr;} assignment.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	@Override
	public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) {
	}

	/**
	 * Ignores an indirect template instance. This callback is not part of {@link org.antlr.v4.parse.ActionSplitterListener}.
	 *
	 * @param expr action text that contained the reference
	 */
	public void indirectTemplateInstance(String expr) {
	}

	/**
	 * Ignores a set-expression attribute. This callback is not part of {@link org.antlr.v4.parse.ActionSplitterListener}.
	 *
	 * @param expr action text that contained the reference
	 */
	public void setExprAttribute(String expr) {
	}

	/**
	 * Ignores a StringTemplate attribute assignment. This callback is not part of {@link org.antlr.v4.parse.ActionSplitterListener}.
	 *
	 * @param expr action text that contained the reference
	 */
	public void setSTAttribute(String expr) {
	}

	/**
	 * Ignores a template expression. This callback is not part of {@link org.antlr.v4.parse.ActionSplitterListener}.
	 *
	 * @param expr action text that contained the reference
	 */
	public void templateExpr(String expr) {
	}

	/**
	 * Ignores a run of literal action text.
	 *
	 * @param text literal action text
	 */
	@Override
	public void text(String text) {
	}
}
