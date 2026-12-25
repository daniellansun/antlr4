/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LabelElementPair;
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

/**
 * Single-source-of-truth symbol collector driven directly by
 * {@link DirectGrammarAstWalker} without classloading
 * {@link org.antlr.v4.parse.GrammarTreeVisitor}. Shared by
 * {@link SemanticPipeline} and legacy {@link SymbolCollector}.
 */
final class SymbolCollectorData extends DirectGrammarAstHandler {
	final Grammar g;
	final List<GrammarAST> rulerefs;
	final List<GrammarAST> qualifiedRulerefs;
	final List<GrammarAST> terminals;
	final List<GrammarAST> tokenIDRefs;
	final Set<String> strings;
	final List<GrammarAST> tokensDefs;
	final List<GrammarAST> channelDefs;
	final List<GrammarAST> namedActions;
	Rule currentRule;

	SymbolCollectorData(Grammar g) {
		this(g,
			new ArrayList<GrammarAST>(),
			new ArrayList<GrammarAST>(),
			new ArrayList<GrammarAST>(),
			new ArrayList<GrammarAST>(),
			new HashSet<String>(),
			new ArrayList<GrammarAST>(),
			new ArrayList<GrammarAST>(),
			new ArrayList<GrammarAST>());
	}

	SymbolCollectorData(Grammar g,
						List<GrammarAST> rulerefs,
						List<GrammarAST> qualifiedRulerefs,
						List<GrammarAST> terminals,
						List<GrammarAST> tokenIDRefs,
						Set<String> strings,
						List<GrammarAST> tokensDefs,
						List<GrammarAST> channelDefs,
						List<GrammarAST> namedActions)
	{
		this.g = g;
		this.rulerefs = rulerefs;
		this.qualifiedRulerefs = qualifiedRulerefs;
		this.terminals = terminals;
		this.tokenIDRefs = tokenIDRefs;
		this.strings = strings;
		this.tokensDefs = tokensDefs;
		this.channelDefs = channelDefs;
		this.namedActions = namedActions;
	}

	void processGrammar(GrammarAST ast) {
		DirectGrammarAstWalker.visitGrammar(ast, this);
	}

	@Override
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) {
		action.setScope(scope);
		namedActions.add((GrammarAST)ID.getParent());
		action.resolver = g;
	}

	@Override
	public void defineToken(GrammarAST ID) {
		terminals.add(ID);
		tokenIDRefs.add(ID);
		tokensDefs.add(ID);
	}

	@Override
	public void defineChannel(GrammarAST ID) {
		channelDefs.add(ID);
	}

	@Override
	public void discoverRule(RuleAST rule, GrammarAST ID,
							 List<GrammarAST> modifiers, ActionAST arg,
							 ActionAST returns, GrammarAST thrws,
							 GrammarAST options, ActionAST locals,
							 List<GrammarAST> actions,
							 GrammarAST block)
	{
		currentRule = g.getRule(ID.getText());
	}

	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST options, GrammarAST block)
	{
		currentRule = g.getRule(ID.getText());
	}

	@Override
	public void discoverOuterAlt(AltAST alt) {
		currentRule.alt[currentOuterAltNumber].ast = alt;
	}

	@Override
	public void actionInAlt(ActionAST action) {
		currentRule.defineActionInAlt(currentOuterAltNumber, action);
		action.resolver = currentRule.alt[currentOuterAltNumber];
	}

	@Override
	public void sempredInAlt(PredAST pred) {
		currentRule.definePredicateInAlt(currentOuterAltNumber, pred);
		pred.resolver = currentRule.alt[currentOuterAltNumber];
	}

	@Override
	public void ruleCatch(GrammarAST arg, ActionAST action) {
		GrammarAST catchme = (GrammarAST)action.getParent();
		currentRule.exceptions.add(catchme);
		action.resolver = currentRule;
	}

	@Override
	public void finallyAction(ActionAST action) {
		currentRule.finallyAction = action;
		action.resolver = currentRule;
	}

	@Override
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) {
		LabelElementPair lp = new LabelElementPair(g, ID, element, op.getType());
		currentRule.alt[currentOuterAltNumber].labelDefs.map(ID.getText(), lp);
	}

	@Override
	public void stringRef(TerminalAST ref) {
		terminals.add(ref);
		strings.add(ref.getText());
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].tokenRefs.map(ref.getText(), ref);
		}
	}

	@Override
	public void tokenRef(TerminalAST ref) {
		terminals.add(ref);
		tokenIDRefs.add(ref);
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].tokenRefs.map(ref.getText(), ref);
		}
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		rulerefs.add(ref);
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].ruleRefs.map(ref.getText(), ref);
		}
	}

	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	@Override
	public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	private void setActionResolver(GrammarAST valueAST) {
		if ( valueAST instanceof ActionAST && currentRule != null ) {
			((ActionAST)valueAST).resolver = currentRule.alt[currentOuterAltNumber];
		}
	}
}
