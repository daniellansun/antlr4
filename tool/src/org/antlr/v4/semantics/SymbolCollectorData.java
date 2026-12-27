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
	/**
	 * G of this symbol collector data.
	 */
	final Grammar g;
	/**
	 * Rulerefs of this symbol collector data.
	 */
	final List<GrammarAST> rulerefs;
	/**
	 * Qualified rulerefs of this symbol collector data.
	 */
	final List<GrammarAST> qualifiedRulerefs;
	/**
	 * Terminals of this symbol collector data.
	 */
	final List<GrammarAST> terminals;
	/**
	 * Token ID refs of this symbol collector data.
	 */
	final List<GrammarAST> tokenIDRefs;
	/**
	 * Strings of this symbol collector data.
	 */
	final Set<String> strings;
	/**
	 * Tokens defs of this symbol collector data.
	 */
	final List<GrammarAST> tokensDefs;
	/**
	 * Channel defs of this symbol collector data.
	 */
	final List<GrammarAST> channelDefs;
	/**
	 * Named actions of this symbol collector data.
	 */
	final List<GrammarAST> namedActions;
	/**
	 * Current rule of this symbol collector data.
	 */
	Rule currentRule;

	/**
	 * Creates a symbol collector data from {@code g}.
	 *
	 * @param g grammar being processed
	 */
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

	/**
	 * Creates a symbol collector data from {@code g}, {@code rulerefs}, {@code qualifiedRulerefs}, {@code terminals}, {@code tokenIDRefs}, {@code strings}, {@code tokensDefs}, {@code channelDefs}, {@code namedActions}.
	 *
	 * @param g grammar being processed
	 * @param rulerefs the rulerefs
	 * @param qualifiedRulerefs the qualified rulerefs
	 * @param terminals the terminals
	 * @param tokenIDRefs the token ID refs
	 * @param strings the strings
	 * @param tokensDefs the tokens defs
	 * @param channelDefs the channel defs
	 * @param namedActions the named actions
	 */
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

	/**
	 * Runs grammar for this symbol collector data.
	 *
	 * @param ast grammar AST to convert or walk
	 */
	void processGrammar(GrammarAST ast) {
		DirectGrammarAstWalker.visitGrammar(ast, this);
	}

	/**
	 * Global named action.
	 *
	 * @param scope scope of a named action, such as {@code header} or {@code members}
	 * @param ID the {@code GrammarAST} value
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	@Override
	public void globalNamedAction(GrammarAST scope, GrammarAST ID, ActionAST action) {
		action.setScope(scope);
		namedActions.add((GrammarAST)ID.getParent());
		action.resolver = g;
	}

	/**
	 * Defines token.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void defineToken(GrammarAST ID) {
		terminals.add(ID);
		tokenIDRefs.add(ID);
		tokensDefs.add(ID);
	}

	/**
	 * Defines channel.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void defineChannel(GrammarAST ID) {
		channelDefs.add(ID);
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
	 * @since 4.13.2.25
	 */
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

	/**
	 * Records lexer rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block)
	{
		currentRule = g.getRule(ID.getText());
	}

	/**
	 * Records outer alt.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverOuterAlt(AltAST alt) {
		currentRule.alt[currentOuterAltNumber].ast = alt;
	}

	/**
	 * Builds the ATN fragment for the action in alt.
	 *
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	@Override
	public void actionInAlt(ActionAST action) {
		currentRule.defineActionInAlt(currentOuterAltNumber, action);
		action.resolver = currentRule.alt[currentOuterAltNumber];
	}

	/**
	 * Builds the ATN fragment for the semantic predicate in alt.
	 *
	 * @param pred semantic predicate
	 * @since 4.13.2.25
	 */
	@Override
	public void sempredInAlt(PredAST pred) {
		currentRule.definePredicateInAlt(currentOuterAltNumber, pred);
		pred.resolver = currentRule.alt[currentOuterAltNumber];
	}

	/**
	 * Builds the ATN fragment for the rule catch.
	 *
	 * @param arg argument of a lexer command or rule reference
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	@Override
	public void ruleCatch(GrammarAST arg, ActionAST action) {
		GrammarAST catchme = (GrammarAST)action.getParent();
		currentRule.exceptions.add(catchme);
		action.resolver = currentRule;
	}

	/**
	 * Finally action.
	 *
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	@Override
	public void finallyAction(ActionAST action) {
		currentRule.finallyAction = action;
		action.resolver = currentRule;
	}

	/**
	 * Label.
	 *
	 * @param op the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 * @param element element the label names
	 * @since 4.13.2.25
	 */
	@Override
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) {
		LabelElementPair lp = new LabelElementPair(g, ID, element, op.getType());
		currentRule.alt[currentOuterAltNumber].labelDefs.map(ID.getText(), lp);
	}

	/**
	 * Matches the string literal ref.
	 *
	 * @param ref referencing AST node
	 * @since 4.13.2.25
	 */
	@Override
	public void stringRef(TerminalAST ref) {
		terminals.add(ref);
		strings.add(ref.getText());
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].tokenRefs.map(ref.getText(), ref);
		}
	}

	/**
	 * Matches the token ref.
	 *
	 * @param ref referencing AST node
	 * @since 4.13.2.25
	 */
	@Override
	public void tokenRef(TerminalAST ref) {
		terminals.add(ref);
		tokenIDRefs.add(ref);
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].tokenRefs.map(ref.getText(), ref);
		}
	}

	/**
	 * Builds the ATN fragment for the rule ref.
	 *
	 * @param ref referencing AST node
	 * @param arg argument of a lexer command or rule reference
	 * @since 4.13.2.25
	 */
	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		rulerefs.add(ref);
		if ( currentRule!=null ) {
			currentRule.alt[currentOuterAltNumber].ruleRefs.map(ref.getText(), ref);
		}
	}

	/**
	 * Handles the grammar option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	/**
	 * Builds the ATN fragment for the rule option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	/**
	 * Builds the ATN fragment for the block option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		setActionResolver(valueAST);
	}

	/**
	 * Handles the element option.
	 *
	 * @param t the {@code GrammarASTWithOptions} value
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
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
