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
	/**
	 * Rulerefs of this symbol collector.
	 */
	public List<GrammarAST> rulerefs = new ArrayList<GrammarAST>();
	/**
	 * Qualified rulerefs of this symbol collector.
	 */
	public List<GrammarAST> qualifiedRulerefs = new ArrayList<GrammarAST>();
	/**
	 * Terminals of this symbol collector.
	 */
	public List<GrammarAST> terminals = new ArrayList<GrammarAST>();
	/**
	 * Token ID refs of this symbol collector.
	 */
	public List<GrammarAST> tokenIDRefs = new ArrayList<GrammarAST>();
	/**
	 * Strings of this symbol collector.
	 */
	public Set<String> strings = new HashSet<String>();
	/**
	 * Tokens defs of this symbol collector.
	 */
	public List<GrammarAST> tokensDefs = new ArrayList<GrammarAST>();
	/**
	 * Channel defs of this symbol collector.
	 */
	public List<GrammarAST> channelDefs = new ArrayList<GrammarAST>();

	/** Track action name node in @parser::members {...} or @members {...} */
	List<GrammarAST> namedActions = new ArrayList<GrammarAST>();

	/**
	 * Err mgr of this symbol collector.
	 */
	public ErrorManager errMgr;

	// context
	/**
	 * Current rule of this symbol collector.
	 */
	public Rule currentRule;

	private final SymbolCollectorData delegate;

	/**
	 * Creates a symbol collector from {@code g}.
	 *
	 * @param g grammar being processed
	 */
	public SymbolCollector(Grammar g) {
		this.g = g;
		this.errMgr = g.tool.errMgr;
		this.delegate = new SymbolCollectorData(
			g, rulerefs, qualifiedRulerefs, terminals, tokenIDRefs,
			strings, tokensDefs, channelDefs, namedActions);
	}

	/**
	 * Returns the error manager.
	 *
	 * @return the error manager
	 */
	@Override
	public ErrorManager getErrorManager() { return errMgr; }

	/**
	 * Runs this pass.
	 *
	 * @param ast grammar AST to convert or walk
	 */
	public void process(GrammarAST ast) { visitGrammar(ast); }

	private void syncDelegate() {
		delegate.currentRule = currentRule;
		delegate.currentOuterAltNumber = currentOuterAltNumber;
	}

	/**
	 * Global named action.
	 *
	 * @param scope scope of a named action, such as {@code header} or {@code members}
	 * @param ID the {@code GrammarAST} value
	 * @param action action text or action AST
	 */
	@Override
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) {
		delegate.globalNamedAction(scope, ID, action);
	}

	/**
	 * Defines token.
	 *
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void defineToken(GrammarAST ID) {
		delegate.defineToken(ID);
	}

	/**
	 * Defines channel.
	 *
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void defineChannel(GrammarAST ID) {
		delegate.defineChannel(ID);
	}

	/**
	 * Records rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param arg argument of a lexer command or rule reference
	 * @param returns returns clause of the rule, or {@code null}
	 * @param thrws throws clause of the rule, or {@code null}
	 * @param options options block, or {@code null}
	 * @param locals locals clause of the rule, or {@code null}
	 * @param actions named actions on the rule
	 * @param block block being built or rewritten
	 */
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

	/**
	 * Records lexer rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param block block being built or rewritten
	 */
	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block)
	{
		delegate.discoverLexerRule(rule, ID, modifiers, block);
		currentRule = delegate.currentRule;
	}

	/**
	 * Records outer alt.
	 *
	 * @param alt alternative being built
	 */
	@Override
	public void discoverOuterAlt(AltAST alt) {
		syncDelegate();
		delegate.discoverOuterAlt(alt);
	}

	/**
	 * Builds the ATN fragment for the action in alt.
	 *
	 * @param action action text or action AST
	 */
	@Override
	public void actionInAlt(ActionAST action) {
		syncDelegate();
		delegate.actionInAlt(action);
	}

	/**
	 * Builds the ATN fragment for the semantic predicate in alt.
	 *
	 * @param pred semantic predicate
	 */
	@Override
	public void sempredInAlt(PredAST pred) {
		syncDelegate();
		delegate.sempredInAlt(pred);
	}

	/**
	 * Builds the ATN fragment for the rule catch.
	 *
	 * @param arg argument of a lexer command or rule reference
	 * @param action action text or action AST
	 */
	@Override
	public void ruleCatch(GrammarAST arg, ActionAST action) {
		syncDelegate();
		delegate.ruleCatch(arg, action);
	}

	/**
	 * Finally action.
	 *
	 * @param action action text or action AST
	 */
	@Override
	public void finallyAction(ActionAST action) {
		syncDelegate();
		delegate.finallyAction(action);
	}

	/**
	 * Label.
	 *
	 * @param op the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 * @param element element the label names
	 */
	@Override
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) {
		syncDelegate();
		delegate.label(op, ID, element);
	}

	/**
	 * Matches the string literal ref.
	 *
	 * @param ref referencing AST node
	 */
	@Override
	public void stringRef(TerminalAST ref) {
		syncDelegate();
		delegate.stringRef(ref);
	}

	/**
	 * Matches the token ref.
	 *
	 * @param ref referencing AST node
	 */
	@Override
	public void tokenRef(TerminalAST ref) {
		syncDelegate();
		delegate.tokenRef(ref);
	}

	/**
	 * Builds the ATN fragment for the rule ref.
	 *
	 * @param ref referencing AST node
	 * @param arg argument of a lexer command or rule reference
	 */
	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		syncDelegate();
		delegate.ruleRef(ref, arg);
	}

	/**
	 * Handles the grammar option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.grammarOption(ID, valueAST);
	}

	/**
	 * Builds the ATN fragment for the rule option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.ruleOption(ID, valueAST);
	}

	/**
	 * Builds the ATN fragment for the block option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.blockOption(ID, valueAST);
	}

	/**
	 * Handles the element option.
	 *
	 * @param t the {@code GrammarASTWithOptions} value
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST valueAST) {
		syncDelegate();
		delegate.elementOption(t, ID, valueAST);
	}
}
