/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.List;

/** Find token and rule refs plus refs to them in actions;
 *  side-effect: update Alternatives
 */
public class ActionSniffer extends BlankActionSplitterListener {
	/**
	 * G of this action sniffer.
	 */
	public Grammar g;
	/**
	 * Null if action outside of rule.
	 */
	public Rule r;          // null if action outside of rule
	/**
	 * Null if action outside of alt; could be in rule.
	 */
	public Alternative alt; // null if action outside of alt; could be in rule
	/**
	 * Node of this action sniffer.
	 */
	public ActionAST node;
	/**
	 * Token within action.
	 */
	public Token actionToken; // token within action
	/**
	 * Err mgr of this action sniffer.
	 */
	public ErrorManager errMgr;

	/**
	 * Creates a action sniffer from {@code g}, {@code r}, {@code alt}, {@code node}, {@code actionToken}.
	 *
	 * @param g grammar being processed
	 * @param r rule being checked
	 * @param alt alternative being built
	 * @param node grammar AST node for this construct
	 * @param actionToken the action token
	 */
	public ActionSniffer(Grammar g, Rule r, Alternative alt, ActionAST node, Token actionToken) {
		this.g = g;
		this.r = r;
		this.alt = alt;
		this.node = node;
		this.actionToken = actionToken;
		this.errMgr = g.tool.errMgr;
	}

	/**
	 * Examines action.
	 */
	public void examineAction() {
		//System.out.println("examine "+actionToken);
		String text = actionToken.getText();
		if (text == null || text.indexOf('$') < 0) {
			return;
		}
		ANTLRStringStream in = new ANTLRStringStream(text);
		in.setLine(actionToken.getLine());
		in.setCharPositionInLine(actionToken.getCharPositionInLine());
		ActionSplitter splitter = new ActionSplitter(in, this);
		// forces eval, triggers listener methods
		node.chunks = splitter.getActionTokens();
	}

	/**
	 * Runs nested for this action sniffer.
	 *
	 * @param actionToken the action token
	 */
	public void processNested(Token actionToken) {
		String text = actionToken.getText();
		if (text == null || text.indexOf('$') < 0) {
			return;
		}
		ANTLRStringStream in = new ANTLRStringStream(text);
		in.setLine(actionToken.getLine());
		in.setCharPositionInLine(actionToken.getCharPositionInLine());
		ActionSplitter splitter = new ActionSplitter(in, this);
		// forces eval, triggers listener methods
		splitter.getActionTokens();
	}


	/**
	 * Attr.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 */
	@Override
	public void attr(String expr, Token x) { trackRef(x); }

	/**
	 * Records the qualified attribute attr.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 */
	@Override
	public void qualifiedAttr(String expr, Token x, Token y) { trackRef(x); }

	/**
	 * Sets the attr.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	@Override
	public void setAttr(String expr, Token x, Token rhs) {
		trackRef(x);
		processNested(rhs);
	}

	/**
	 * Sets the non local attr.
	 *
	 * @param expr action text that contained the reference
	 * @param x left-hand token in the attribute expression
	 * @param y right-hand token in the attribute expression
	 * @param rhs right-hand side of the assignment
	 */
	@Override
	public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) {
		processNested(rhs);
	}

	/**
	 * Records ref.
	 *
	 * @param x left-hand token in the attribute expression
	 */
	public void trackRef(Token x) {
		List<TerminalAST> xRefs = alt.tokenRefs.get(x.getText());
		if ( xRefs!=null ) {
			alt.tokenRefsInActions.map(x.getText(), node);
		}
		List<GrammarAST> rRefs = alt.ruleRefs.get(x.getText());
		if ( rRefs!=null ) {
			alt.ruleRefsInActions.map(x.getText(), node);
		}
	}
}
