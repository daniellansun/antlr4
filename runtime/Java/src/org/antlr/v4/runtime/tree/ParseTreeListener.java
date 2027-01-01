/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.tree;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.misc.NotNull;

/** This interface describes the minimal core of methods triggered
 *  by {@link ParseTreeWalker}. E.g.,
 *
 *  	ParseTreeWalker walker = new ParseTreeWalker();
 *		walker.walk(myParseTreeListener, myParseTree); &lt;-- triggers events in your listener
 *
 *  If you want to trigger events in multiple listeners during a single
 *  tree walk, you can use the ParseTreeDispatcher object available at
 *
 * 		https://github.com/antlr/antlr4/issues/841
 */
public interface ParseTreeListener {
	/**
	 * Called when the walker reaches a terminal node.
	 *
	 * @param node the terminal that was visited
	 */
	void visitTerminal(@NotNull TerminalNode node);

	/**
	 * Called when the walker reaches an error node.
	 *
	 * @param node the error node that was visited
	 */
	void visitErrorNode(@NotNull ErrorNode node);

	/**
	 * Called when the walker enters a rule node, before its children.
	 *
	 * @param ctx the rule context that was entered
	 */
    void enterEveryRule(@NotNull ParserRuleContext ctx);

	/**
	 * Called when the walker exits a rule node, after its children.
	 *
	 * @param ctx the rule context that was exited
	 */
    void exitEveryRule(@NotNull ParserRuleContext ctx);
}
