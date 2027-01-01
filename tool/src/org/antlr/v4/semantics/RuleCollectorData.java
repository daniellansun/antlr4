/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.analysis.DirectLeftRecursiveRuleAnalyzer;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Single-source-of-truth rule collector driven directly by
 * {@link DirectGrammarAstWalker} without classloading
 * {@link org.antlr.v4.parse.GrammarTreeVisitor}. Shared by
 * {@link SemanticPipeline} and legacy {@link RuleCollector}.
 */
final class RuleCollectorData extends DirectGrammarAstHandler {
	/**
	 * G of this rule collector data.
	 */
	final Grammar g;
	/**
	 * Rules of this rule collector data.
	 */
	final OrderedHashMap<String, Rule> rules;
	/**
	 * Rule to alt labels of this rule collector data.
	 */
	final Map<String, List<GrammarAST>> ruleToAltLabels;
	/**
	 * Alt label to rule name of this rule collector data.
	 */
	final Map<String, String> altLabelToRuleName;
	private final boolean grammarCaseInsensitive;

	/**
	 * Creates a rule collector data from {@code g}.
	 *
	 * @param g grammar being processed
	 */
	RuleCollectorData(Grammar g) {
		this(g,
			new OrderedHashMap<String, Rule>(),
			new HashMap<String, List<GrammarAST>>(),
			new HashMap<String, String>());
	}

	/**
	 * Creates a rule collector data from {@code g}, {@code rules}, {@code ruleToAltLabels}, {@code altLabelToRuleName}.
	 *
	 * @param g grammar being processed
	 * @param rules the rules
	 * @param ruleToAltLabels the rule to alt labels
	 * @param altLabelToRuleName the alt label to rule name
	 */
	RuleCollectorData(Grammar g,
					  OrderedHashMap<String, Rule> rules,
					  Map<String, List<GrammarAST>> ruleToAltLabels,
					  Map<String, String> altLabelToRuleName)
	{
		this.g = g;
		this.rules = rules;
		this.ruleToAltLabels = ruleToAltLabels;
		this.altLabelToRuleName = altLabelToRuleName;
		String initial = g.getOptionString(Grammar.CASE_INSENSITIVE_OPTION_NAME);
		this.grammarCaseInsensitive = "true".equals(initial);
	}

	/**
	 * Runs grammar for this rule collector data.
	 *
	 * @param ast grammar AST to convert or walk
	 */
	void processGrammar(GrammarAST ast) {
		DirectGrammarAstWalker.visitGrammar(ast, this);
	}

	/**
	 * Runs rule for this rule collector data.
	 *
	 * @param ruleAST rule AST being entered or finished
	 */
	void processRule(GrammarAST ruleAST) {
		DirectGrammarAstWalker.visitRule(ruleAST, this);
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
		int numAlts = block.getChildCount();
		Rule r;
		if ( DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(rule, ID.getText()) ) {
			r = new LeftRecursiveRule(g, ID.getText(), rule);
		}
		else {
			r = new Rule(g, ID.getText(), rule, numAlts);
		}
		rules.put(r.name, r);

		if ( arg!=null ) {
			r.args = ScopeParser.parseTypedArgList(arg, arg.getText(), g);
			r.args.type = AttributeDict.DictType.ARG;
			r.args.ast = arg;
			arg.resolver = r.alt[currentOuterAltNumber];
		}

		if ( returns!=null ) {
			r.retvals = ScopeParser.parseTypedArgList(returns, returns.getText(), g);
			r.retvals.type = AttributeDict.DictType.RET;
			r.retvals.ast = returns;
		}

		if ( locals!=null ) {
			r.locals = ScopeParser.parseTypedArgList(locals, locals.getText(), g);
			r.locals.type = AttributeDict.DictType.LOCAL;
			r.locals.ast = locals;
		}

		for (GrammarAST a : actions) {
			if (a.getChildCount() >= 2 && a.getChild(1) instanceof ActionAST) {
				ActionAST action = (ActionAST) a.getChild(1);
				r.namedActions.put(a.getChild(0).getText(), action);
				action.resolver = r;
			}
		}
	}

	/**
	 * Records outer alt.
	 *
	 * @param alt alternative being built
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverOuterAlt(AltAST alt) {
		if ( alt.altLabel!=null ) {
			List<GrammarAST> labels = ruleToAltLabels.get(currentRuleName);
			if (labels == null) {
				labels = new ArrayList<GrammarAST>();
				ruleToAltLabels.put(currentRuleName, labels);
			}
			labels.add(alt.altLabel);
			String altLabel = alt.altLabel.getText();
			altLabelToRuleName.put(Utils.capitalize(altLabel), currentRuleName);
			altLabelToRuleName.put(Utils.decapitalize(altLabel), currentRuleName);
		}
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
		boolean currentCaseInsensitive = grammarCaseInsensitive;
		if (options != null && options.getChildren() != null) {
			for (Object child : options.getChildren()) {
				GrammarAST childAST = (GrammarAST) child;
				Boolean caseInsensitive = parseCaseInsensitiveOption(
					(GrammarAST) childAST.getChild(0), (GrammarAST) childAST.getChild(1));
				if (caseInsensitive != null) {
					currentCaseInsensitive = caseInsensitive.booleanValue();
				}
			}
		}

		int numAlts = block.getChildCount();
		Rule r = new Rule(g, ID.getText(), rule, numAlts, currentModeName, currentCaseInsensitive);
		if ( !modifiers.isEmpty() ) r.modifiers = modifiers;
		rules.put(r.name, r);
	}

	private static Boolean parseCaseInsensitiveOption(GrammarAST optionID, GrammarAST valueAST) {
		if (optionID == null || valueAST == null) {
			return null;
		}
		if (Grammar.CASE_INSENSITIVE_OPTION_NAME.equals(optionID.getText())) {
			String valueText = valueAST.getText();
			if ("true".equals(valueText) || "false".equals(valueText)) {
				return Boolean.valueOf(valueText);
			}
		}
		return null;
	}
}
