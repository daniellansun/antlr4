/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Collects (create) rules, terminals, strings, actions, scopes etc... from AST.
 *  Delegates collection logic to {@link SymbolCollectorData} while preserving
 *  the full public {@link GrammarTreeVisitor} ABI.
 */
public class SymbolCollector extends GrammarTreeVisitor {
	/** which grammar are we checking */
	public Grammar g;

	// stuff to collect
	public List<GrammarAST> rulerefs = new ArrayList<GrammarAST>();
	public List<GrammarAST> qualifiedRulerefs = new ArrayList<GrammarAST>();
	public List<GrammarAST> terminals = new ArrayList<GrammarAST>();
	public List<GrammarAST> tokenIDRefs = new ArrayList<GrammarAST>();
	public Set<String> strings = new HashSet<String>();
	public List<GrammarAST> tokensDefs = new ArrayList<GrammarAST>();
	public List<GrammarAST> channelDefs = new ArrayList<GrammarAST>();

	/** Track action name node in @parser::members {...} or @members {...} */
	List<GrammarAST> namedActions = new ArrayList<GrammarAST>();

	public ErrorManager errMgr;

	// context
	public Rule currentRule;

	private final SymbolCollectorData delegate;

	public SymbolCollector(Grammar g) {
		this.g = g;
		this.errMgr = g.tool.errMgr;
		this.delegate = new SymbolCollectorData(
			g, rulerefs, qualifiedRulerefs, terminals, tokenIDRefs,
			strings, tokensDefs, channelDefs, namedActions);
	}

	@Override
	public ErrorManager getErrorManager() { return errMgr; }

	public void process(GrammarAST ast) { visitGrammar(ast); }

	private void syncDelegate() {
		delegate.currentRule = currentRule;
		delegate.currentOuterAltNumber = currentOuterAltNumber;
	}

	@Override
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) {
		delegate.globalNamedAction(scope, ID, action);
	}

	@Override
	public void defineToken(GrammarAST ID) {
		delegate.defineToken(ID);
	}

	@Override
	public void defineChannel(GrammarAST ID) {
		delegate.defineChannel(ID);
	}

	@Override
	public void discoverRule(RuleAST rule, GrammarAST ID,
							 List<GrammarAST> modifiers, ActionAST arg,
							 ActionAST returns, GrammarAST thrws,
							 GrammarAST options, ActionAST locals,
							 List<GrammarAST> actions,
							 GrammarAST block)
	{
		delegate.discoverRule(rule, ID, modifiers, arg, returns, thrws, options, locals, actions, block);
		currentRule = delegate.currentRule;
	}

	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block)
	{
		delegate.discoverLexerRule(rule, ID, modifiers, null, block);
		currentRule = delegate.currentRule;
	}

	@Override
	public void discoverOuterAlt(AltAST alt) {
		syncDelegate();
		delegate.discoverOuterAlt(alt);
	}

	@Override
	public void actionInAlt(ActionAST action) {
		syncDelegate();
		delegate.actionInAlt(action);
	}

	@Override
	public void sempredInAlt(PredAST pred) {
		syncDelegate();
		delegate.sempredInAlt(pred);
	}

	@Override
	public void ruleCatch(GrammarAST arg, ActionAST action) {
		syncDelegate();
		delegate.ruleCatch(arg, action);
	}

	@Override
	public void finallyAction(ActionAST action) {
		syncDelegate();
		delegate.finallyAction(action);
	}

	@Override
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) {
		syncDelegate();
		delegate.label(op, ID, element);
	}

	@Override
	public void stringRef(TerminalAST ref) {
		syncDelegate();
		delegate.stringRef(ref);
	}

	@Override
	public void tokenRef(TerminalAST ref) {
		syncDelegate();
		delegate.tokenRef(ref);
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		syncDelegate();
		delegate.ruleRef(ref, arg);
	}

	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.grammarOption(ID, valueAST);
	}

	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.ruleOption(ID, valueAST);
	}

	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.blockOption(ID, valueAST);
	}

	@Override
	public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.elementOption(t, ID, valueAST);
	}
}
