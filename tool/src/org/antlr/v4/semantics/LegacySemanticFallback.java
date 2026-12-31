/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;

/**
 * Cold fallback delegating malformed ASTs to the legacy ANTLR 3
 * {@link org.antlr.v4.parse.GrammarTreeVisitor}-based semantic collectors,
 * isolated in its own class so valid grammars never trigger classloading of
 * {@code GrammarTreeVisitor}.
 */
final class LegacySemanticFallback {
	private LegacySemanticFallback() {
	}

	/**
	 * Collects rules.
	 *
	 * @param g grammar being processed
	 * @param ast grammar AST to convert or walk
	 * @return the resulting {@code RuleCollectorData}
	 */
	static RuleCollectorData collectRules(Grammar g, GrammarAST ast) {
		RuleCollector legacy = new RuleCollector(g);
		legacy.process(ast);
		return new RuleCollectorData(g, legacy.rules, legacy.ruleToAltLabels, legacy.altLabelToRuleName);
	}

	/**
	 * Checks basic semantics.
	 *
	 * @param g grammar being processed
	 * @param ruleData the rule data
	 * @return {@code true} when any soft-keyword {@code <text='...'>} option was observed
	 */
	static boolean checkBasicSemantics(Grammar g, RuleCollectorData ruleData) {
		RuleCollector wrapper = new RuleCollector(g);
		wrapper.rules = ruleData.rules;
		wrapper.ruleToAltLabels.putAll(ruleData.ruleToAltLabels);
		wrapper.altLabelToRuleName = ruleData.altLabelToRuleName;
		BasicSemanticChecks basics = new BasicSemanticChecks(g, wrapper);
		basics.process();
		return basics.hasSoftKeywords();
	}

	/**
	 * Collects symbols.
	 *
	 * @param g grammar being processed
	 * @param ast grammar AST to convert or walk
	 * @return the resulting {@code SymbolCollectorData}
	 */
	static SymbolCollectorData collectSymbols(Grammar g, GrammarAST ast) {
		SymbolCollector legacy = new SymbolCollector(g);
		legacy.process(ast);
		return new SymbolCollectorData(
			g, legacy.rulerefs, legacy.qualifiedRulerefs, legacy.terminals,
			legacy.tokenIDRefs, legacy.strings, legacy.tokensDefs,
			legacy.channelDefs, legacy.namedActions);
	}

	/**
	 * Checks transformed rule.
	 *
	 * @param g grammar being processed
	 * @param ruleAST rule AST being entered or finished
	 */
	static void checkTransformedRule(Grammar g, RuleAST ruleAST) {
		RuleCollector ruleCollector = new RuleCollector(g);
		ruleCollector.visit(ruleAST, "rule");
		BasicSemanticChecks basics = new BasicSemanticChecks(g, ruleCollector);
		basics.checkAssocElementOption = false;
		basics.visit(ruleAST, "rule");
	}
}
