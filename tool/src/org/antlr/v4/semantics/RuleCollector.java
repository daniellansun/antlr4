/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.stringtemplate.v4.misc.MultiMap;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Walks a grammar tree and records rules, alternatives, and lexer commands.
 */
public class RuleCollector extends GrammarTreeVisitor {
	/** which grammar are we checking */
	public Grammar g;
	/**
	 * Err mgr of this rule collector.
	 */
	public ErrorManager errMgr;

	// stuff to collect. this is the output
	/**
	 * Rules of this rule collector.
	 */
	public OrderedHashMap<String, Rule> rules = new OrderedHashMap<String, Rule>();
	/**
	 * Rule to alt labels of this rule collector.
	 */
	public MultiMap<String,GrammarAST> ruleToAltLabels = new MultiMap<String, GrammarAST>();
	/**
	 * Alt label to rule name of this rule collector.
	 */
	public Map<String,String> altLabelToRuleName = new HashMap<String, String>();

	private final RuleCollectorData delegate;

	/**
	 * Creates a rule collector from {@code g}.
	 *
	 * @param g grammar being processed
	 */
	public RuleCollector(Grammar g) {
		this.g = g;
		this.errMgr = g.tool.errMgr;
		this.delegate = new RuleCollectorData(g, rules, ruleToAltLabels, altLabelToRuleName);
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
		delegate.currentOuterAltNumber = currentOuterAltNumber;
		delegate.discoverRule(rule, ID, modifiers, arg, returns, thrws, options, locals, actions, block);
	}

	/**
	 * Records outer alt.
	 *
	 * @param alt alternative being built
	 */
	@Override
	public void discoverOuterAlt(AltAST alt) {
		delegate.currentRuleName = currentRuleName;
		delegate.discoverOuterAlt(alt);
	}

	/**
	 * Records lexer rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param modifiers rule modifiers such as {@code fragment} or {@code protected}
	 * @param options options block, or {@code null}
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST options, GrammarAST block)
	{
		delegate.currentModeName = currentModeName;
		delegate.discoverLexerRule(rule, ID, modifiers, options, block);
	}
}
