/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.Token;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.stringtemplate.v4.misc.MultiMap;

import java.util.List;
import java.util.Map;

/** No side-effects except for setting options into the appropriate node.
 *  Delegates checking logic to {@link BasicSemanticCheckEngine} while
 *  preserving the full public/protected {@link GrammarTreeVisitor} ABI.
 */
public class BasicSemanticChecks extends GrammarTreeVisitor {
	/** Set of valid imports. Maps delegate to set of delegator grammar types. */
	public static MultiMap<Integer,Integer> validImportTypes = createDefaultValidImportTypes();

	static {
		BasicSemanticCheckEngine.externalImportTypes = new BasicSemanticCheckEngine.ImportTypesSupplier() {
			@Override
			public Map<Integer, List<Integer>> get() {
				return validImportTypes;
			}
		};
	}

	private static MultiMap<Integer, Integer> createDefaultValidImportTypes() {
		MultiMap<Integer, Integer> m = new MultiMap<Integer, Integer>();
		int[] pairs = BasicSemanticCheckEngine.DEFAULT_IMPORT_PAIRS;
		for (int i = 0; i < pairs.length; i += 2) {
			m.map(pairs[i], pairs[i + 1]);
		}
		return m;
	}

	public Grammar g;
	public RuleCollector ruleCollector;
	public ErrorManager errMgr;

	/**
	 * When this is {@code true}, the semantic checks will report
	 * {@link ErrorType#UNRECOGNIZED_ASSOC_OPTION} where appropriate. This may
	 * be set to {@code false} to disable this specific check.
	 *
	 * <p>The default value is {@code true}.</p>
	 */
	public boolean checkAssocElementOption = true;

	/**
	 * This field is used for reporting the {@link ErrorType#MODE_WITHOUT_RULES}
	 * error when necessary.
	 */
	protected int nonFragmentRuleCount;

	private final BasicSemanticCheckEngine engine;

	public BasicSemanticChecks(Grammar g, RuleCollector ruleCollector) {
		this.g = g;
		this.ruleCollector = ruleCollector;
		this.errMgr = g.tool.errMgr;
		this.engine = new BasicSemanticCheckEngine(
			g, ruleCollector.rules, ruleCollector.ruleToAltLabels, ruleCollector.altLabelToRuleName) {
			@Override
			int getNonFragmentRuleCount() {
				return nonFragmentRuleCount;
			}

			@Override
			void setNonFragmentRuleCount(int count) {
				nonFragmentRuleCount = count;
			}
		};
	}

	@Override
	public ErrorManager getErrorManager() { return errMgr; }

	public void process() { visitGrammar(g.ast); }

	private void syncEngineContext() {
		engine.currentRuleName = currentRuleName;
		engine.checkAssocElementOption = checkAssocElementOption;
	}

	@Override
	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
		engine.discoverGrammar(root, ID);
	}

	@Override
	public void finishPrequels(GrammarAST firstPrequel) {
		engine.finishPrequels(firstPrequel);
	}

	@Override
	public void importGrammar(GrammarAST label, GrammarAST ID) {
		engine.importGrammar(label, ID);
	}

	@Override
	public void discoverRules(GrammarAST rules) {
		engine.discoverRules(rules);
	}

	@Override
	protected void enterMode(GrammarAST tree) {
		engine.enterMode(tree);
	}

	@Override
	protected void exitMode(GrammarAST tree) {
		engine.exitMode(tree);
	}

	@Override
	public void modeDef(GrammarAST m, GrammarAST ID) {
		engine.modeDef(m, ID);
	}

	@Override
	public void discoverRule(RuleAST rule, GrammarAST ID,
							 List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns,
							 GrammarAST thrws, GrammarAST options,
							 ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block)
	{
		engine.discoverRule(rule, ID, modifiers, arg, returns, thrws, options, locals, actions, block);
	}

	@Override
	public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers,
								  GrammarAST block)
	{
		engine.discoverLexerRule(rule, ID, modifiers, block);
	}

	@Override
	protected void exitLexerRule(GrammarAST tree) {
		engine.exitLexerRule(tree);
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		syncEngineContext();
		engine.ruleRef(ref, arg);
	}

	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		engine.ruleOption(ID, valueAST);
	}

	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		engine.blockOption(ID, valueAST);
	}

	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		engine.grammarOption(ID, valueAST);
	}

	@Override
	public void defineToken(GrammarAST ID) {
		engine.defineToken(ID);
	}

	@Override
	protected void enterChannelsSpec(GrammarAST tree) {
		engine.enterChannelsSpec(tree);
	}

	@Override
	public void defineChannel(GrammarAST ID) {
		checkChannelDefinition(ID.token);
	}

	@Override
	public void elementOption(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		syncEngineContext();
		engine.elementOption(elem, ID, valueAST);
	}

	@Override
	public void finishGrammar(GrammarRootAST root, GrammarAST ID) {
		engine.finishGrammar(root, ID);
	}

	@Override
	public void finishRule(RuleAST rule, GrammarAST ID, GrammarAST block) {
		engine.finishRule(rule, ID, block);
	}

	void checkGrammarName(Token nameToken) {
		engine.checkGrammarName(nameToken);
	}

	void checkNumRules(GrammarAST rulesNode) {
		engine.checkNumRules(rulesNode);
	}

	void checkNumPrequels(List<GrammarAST> options, List<GrammarAST> imports, List<GrammarAST> tokens) {
		engine.checkNumPrequels(options, imports, tokens);
	}

	void checkInvalidRuleDef(Token ruleID) {
		engine.checkInvalidRuleDef(ruleID);
	}

	void checkInvalidRuleRef(Token ruleID) {
		syncEngineContext();
		engine.checkInvalidRuleRef(ruleID);
	}

	void checkTokenDefinition(Token tokenID) {
		engine.checkTokenDefinition(tokenID);
	}

	void checkChannelDefinition(Token tokenID) {
	}

	@Override
	protected void enterLexerElement(GrammarAST tree) {
	}

	@Override
	protected void enterLexerCommand(GrammarAST tree) {
		syncEngineContext();
		engine.enterLexerCommand(tree);
	}

	@Override
	public void actionInAlt(ActionAST action) {
		syncEngineContext();
		engine.actionInAlt(action);
	}

	protected void checkElementIsOuterMostInSingleAlt(GrammarAST tree) {
		engine.checkElementIsOuterMostInSingleAlt(tree);
	}

	@Override
	public void label(GrammarAST op, GrammarAST ID, GrammarAST element) {
		engine.label(op, ID, element);
	}

	@Override
	protected void enterLabeledLexerElement(GrammarAST tree) {
		engine.enterLabeledLexerElement(tree);
	}

	@Override
	protected void enterTerminal(GrammarAST tree) {
		engine.enterTerminal(tree);
	}

	boolean checkOptions(GrammarAST parent, Token optionID, GrammarAST valueAST) {
		return engine.checkOptions(parent, optionID, valueAST);
	}

	boolean checkElementOptions(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		syncEngineContext();
		return engine.checkElementOptions(elem, ID, valueAST);
	}

	boolean checkRuleRefOptions(RuleRefAST elem, GrammarAST ID, GrammarAST valueAST) {
		return engine.checkRuleRefOptions(ID, valueAST);
	}

	boolean checkTokenOptions(TerminalAST elem, GrammarAST ID, GrammarAST valueAST) {
		return engine.checkTokenOptions(ID, valueAST);
	}

	boolean legalGrammarOption(String key) {
		return engine.legalGrammarOption(key);
	}

	void checkImport(Token importID) {
		engine.checkImport(importID);
	}
}
