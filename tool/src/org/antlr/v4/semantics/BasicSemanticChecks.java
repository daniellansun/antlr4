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

	/**
	 * G of this basic semantic checks.
	 */
	public Grammar g;
	/**
	 * Rule collector of this basic semantic checks.
	 */
	public RuleCollector ruleCollector;
	/**
	 * Err mgr of this basic semantic checks.
	 */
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

	/**
	 * Creates a basic semantic checks from {@code g}, {@code ruleCollector}.
	 *
	 * @param g grammar being processed
	 * @param ruleCollector the rule collector
	 */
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

	/**
	 * Returns the error manager.
	 *
	 * @return the error manager
	 */
	@Override
	public ErrorManager getErrorManager() { return errMgr; }

	/**
	 * Runs this pass.
	 */
	public void process() { visitGrammar(g.ast); }

	boolean hasSoftKeywords() {
		return engine.hasSoftKeywords;
	}

	private void syncEngineContext() {
		engine.currentRuleName = currentRuleName;
		engine.checkAssocElementOption = checkAssocElementOption;
	}

	/**
	 * Records grammar.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
		engine.discoverGrammar(root, ID);
	}

	/**
	 * Finishes prequels.
	 *
	 * @param firstPrequel first prequel construct, or {@code null} when the grammar has none
	 */
	@Override
	public void finishPrequels(GrammarAST firstPrequel) {
		engine.finishPrequels(firstPrequel);
	}

	/**
	 * Imports grammar.
	 *
	 * @param label label AST
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void importGrammar(GrammarAST label, GrammarAST ID) {
		engine.importGrammar(label, ID);
	}

	/**
	 * Records rules.
	 *
	 * @param rules the rules
	 */
	@Override
	public void discoverRules(GrammarAST rules) {
		engine.discoverRules(rules);
	}

	/**
	 * Enters mode.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterMode(GrammarAST tree) {
		engine.enterMode(tree);
	}

	/**
	 * Leaves mode.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void exitMode(GrammarAST tree) {
		engine.exitMode(tree);
	}

	/**
	 * Mode def.
	 *
	 * @param m the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void modeDef(GrammarAST m, GrammarAST ID) {
		engine.modeDef(m, ID);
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
							 List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns,
							 GrammarAST thrws, GrammarAST options,
							 ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block)
	{
		engine.discoverRule(rule, ID, modifiers, arg, returns, thrws, options, locals, actions, block);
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
		engine.discoverLexerRule(rule, ID, modifiers, block);
	}

	/**
	 * Leaves lexer rule.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void exitLexerRule(GrammarAST tree) {
		engine.exitLexerRule(tree);
	}

	/**
	 * Builds the ATN fragment for the rule ref.
	 *
	 * @param ref referencing AST node
	 * @param arg argument of a lexer command or rule reference
	 */
	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		syncEngineContext();
		engine.ruleRef(ref, arg);
	}

	/**
	 * Builds the ATN fragment for the rule option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		engine.ruleOption(ID, valueAST);
	}

	/**
	 * Builds the ATN fragment for the block option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		engine.blockOption(ID, valueAST);
	}

	/**
	 * Handles the grammar option.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		engine.grammarOption(ID, valueAST);
	}

	/**
	 * Defines token.
	 *
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void defineToken(GrammarAST ID) {
		engine.defineToken(ID);
	}

	/**
	 * Enters channels spec.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterChannelsSpec(GrammarAST tree) {
		engine.enterChannelsSpec(tree);
	}

	/**
	 * Defines channel.
	 *
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void defineChannel(GrammarAST ID) {
		checkChannelDefinition(ID.token);
	}

	/**
	 * Handles the element option.
	 *
	 * @param elem the elem
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 */
	@Override
	public void elementOption(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		syncEngineContext();
		engine.elementOption(elem, ID, valueAST);
	}

	/**
	 * Finishes grammar.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 */
	@Override
	public void finishGrammar(GrammarRootAST root, GrammarAST ID) {
		engine.finishGrammar(root, ID);
	}

	/**
	 * Finishes rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param block block being built or rewritten
	 */
	@Override
	public void finishRule(RuleAST rule, GrammarAST ID, GrammarAST block) {
		engine.finishRule(rule, ID, block);
	}

	/**
	 * Checks grammar name.
	 *
	 * @param nameToken the name token
	 */
	void checkGrammarName(Token nameToken) {
		engine.checkGrammarName(nameToken);
	}

	/**
	 * Checks num rules.
	 *
	 * @param rulesNode the rules node
	 */
	void checkNumRules(GrammarAST rulesNode) {
		engine.checkNumRules(rulesNode);
	}

	/**
	 * Checks num prequels.
	 *
	 * @param options options block, or {@code null}
	 * @param imports the imports
	 * @param tokens the tokens
	 */
	void checkNumPrequels(List<GrammarAST> options, List<GrammarAST> imports, List<GrammarAST> tokens) {
		engine.checkNumPrequels(options, imports, tokens);
	}

	/**
	 * Checks invalid rule def.
	 *
	 * @param ruleID the rule ID
	 */
	void checkInvalidRuleDef(Token ruleID) {
		engine.checkInvalidRuleDef(ruleID);
	}

	/**
	 * Checks invalid rule ref.
	 *
	 * @param ruleID the rule ID
	 */
	void checkInvalidRuleRef(Token ruleID) {
		syncEngineContext();
		engine.checkInvalidRuleRef(ruleID);
	}

	/**
	 * Checks token definition.
	 *
	 * @param tokenID the token ID
	 */
	void checkTokenDefinition(Token tokenID) {
		engine.checkTokenDefinition(tokenID);
	}

	/**
	 * Hook for check channel definition. The base implementation does nothing.
	 *
	 * @param tokenID the token ID
	 */
	void checkChannelDefinition(Token tokenID) {
	}

	/**
	 * Called when the walker enters a lexer element.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterLexerElement(GrammarAST tree) {
	}

	/**
	 * Enters lexer command.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterLexerCommand(GrammarAST tree) {
		syncEngineContext();
		engine.enterLexerCommand(tree);
	}

	/**
	 * Builds the ATN fragment for the action in alt.
	 *
	 * @param action action text or action AST
	 */
	@Override
	public void actionInAlt(ActionAST action) {
		syncEngineContext();
		engine.actionInAlt(action);
	}

	/**
	 * Checks element is outer most in single alt.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	protected void checkElementIsOuterMostInSingleAlt(GrammarAST tree) {
		engine.checkElementIsOuterMostInSingleAlt(tree);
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
		engine.label(op, ID, element);
	}

	/**
	 * Enters labeled lexer element.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterLabeledLexerElement(GrammarAST tree) {
		engine.enterLabeledLexerElement(tree);
	}

	/**
	 * Enters terminal.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	@Override
	protected void enterTerminal(GrammarAST tree) {
		engine.enterTerminal(tree);
	}

	/**
	 * Checks that the option is legal on its block or rule.
	 *
	 * @param parent the parent
	 * @param optionID the option ID
	 * @param valueAST the value AST
	 * @return {@code true} when the option is legal
	 */
	boolean checkOptions(GrammarAST parent, Token optionID, GrammarAST valueAST) {
		return engine.checkOptions(parent, optionID, valueAST);
	}

	/**
	 * Checks that an element option is legal.
	 *
	 * @param elem the elem
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @return {@code true} when the element option is legal
	 */
	boolean checkElementOptions(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		syncEngineContext();
		return engine.checkElementOptions(elem, ID, valueAST);
	}

	/**
	 * Checks that an option on a rule reference is legal.
	 *
	 * @param elem the elem
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @return {@code true} when the rule-reference option is legal
	 */
	boolean checkRuleRefOptions(RuleRefAST elem, GrammarAST ID, GrammarAST valueAST) {
		return engine.checkRuleRefOptions(ID, valueAST);
	}

	/**
	 * Checks that an option on a token reference is legal.
	 *
	 * @param elem the elem
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @return {@code true} when the token option is legal
	 */
	boolean checkTokenOptions(TerminalAST elem, GrammarAST ID, GrammarAST valueAST) {
		return engine.checkTokenOptions(ID, valueAST);
	}

	/**
	 * Returns whether {@code key} is a legal grammar-level option.
	 *
	 * @param key key to look up
	 * @return {@code true} when {@code key} is a legal grammar option
	 */
	boolean legalGrammarOption(String key) {
		return engine.legalGrammarOption(key);
	}

	/**
	 * Checks import.
	 *
	 * @param importID the import ID
	 */
	void checkImport(Token importID) {
		engine.checkImport(importID);
	}
}
