/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single-source-of-truth basic semantic checker driven directly by
 * {@link DirectGrammarAstWalker} without classloading
 * {@link org.antlr.v4.parse.GrammarTreeVisitor} or ST4 {@code MultiMap}.
 * Shared by {@link SemanticPipeline} and legacy {@link BasicSemanticChecks}.
 */
class BasicSemanticCheckEngine extends DirectGrammarAstHandler {
	/**
	 * Default import pairs of this basic semantic check engine.
	 */
	static final int[] DEFAULT_IMPORT_PAIRS = {
		ANTLRParser.LEXER, ANTLRParser.LEXER,
		ANTLRParser.LEXER, ANTLRParser.COMBINED,
		ANTLRParser.PARSER, ANTLRParser.PARSER,
		ANTLRParser.PARSER, ANTLRParser.COMBINED,
		ANTLRParser.COMBINED, ANTLRParser.COMBINED
	};

	/**
	 * Supplies the token-type vocabulary of a grammar imported by the grammar under check.
	 */
	interface ImportTypesSupplier {
		/**
		 * Get.
		 *
		 * @return the resulting {@code Map}
		 * @since 4.13.2.25
		 */
		Map<Integer, List<Integer>> get();
	}

	/**
	 * External import types of this basic semantic check engine.
	 */
	static volatile ImportTypesSupplier externalImportTypes;

	boolean hasSoftKeywords;

	/**
	 * Returns whether valid import.
	 *
	 * @param delegateType the delegate type
	 * @param delegatorType the delegator type
	 * @return {@code true} when valid import
	 */
	static boolean isValidImport(int delegateType, int delegatorType) {
		ImportTypesSupplier supplier = externalImportTypes;
		if (supplier != null) {
			Map<Integer, List<Integer>> map = supplier.get();
			if (map == null) {
				return true;
			}
			List<Integer> validDelegators = map.get(delegateType);
			return validDelegators == null || validDelegators.contains(delegatorType);
		}
		boolean foundDelegate = false;
		for (int i = 0; i < DEFAULT_IMPORT_PAIRS.length; i += 2) {
			if (DEFAULT_IMPORT_PAIRS[i] == delegateType) {
				foundDelegate = true;
				if (DEFAULT_IMPORT_PAIRS[i + 1] == delegatorType) {
					return true;
				}
			}
		}
		return !foundDelegate;
	}

	/**
	 * G of this basic semantic check engine.
	 */
	final Grammar g;
	/**
	 * Rules of this basic semantic check engine.
	 */
	final OrderedHashMap<String, Rule> rules;
	/**
	 * Rule to alt labels of this basic semantic check engine.
	 */
	final Map<String, List<GrammarAST>> ruleToAltLabels;
	/**
	 * Alt label to rule name of this basic semantic check engine.
	 */
	final Map<String, String> altLabelToRuleName;
	/**
	 * Whether check assoc element option is enabled.
	 */
	boolean checkAssocElementOption = true;
	private int nonFragmentRuleCount;
	private boolean inFragmentRule;
	private final boolean grammarCaseInsensitive;

	/**
	 * Returns {@code nonFragmentRuleCount}.
	 *
	 * @return {@code nonFragmentRuleCount}
	 */
	int getNonFragmentRuleCount() {
		return nonFragmentRuleCount;
	}

	/**
	 * Sets {@code nonFragmentRuleCount}.
	 *
	 * @param count the count
	 */
	void setNonFragmentRuleCount(int count) {
		this.nonFragmentRuleCount = count;
	}

	/**
	 * Creates a basic semantic check engine from {@code g}, {@code data}.
	 *
	 * @param g grammar being processed
	 * @param data the data
	 */
	BasicSemanticCheckEngine(Grammar g, RuleCollectorData data) {
		this(g, data.rules, data.ruleToAltLabels, data.altLabelToRuleName);
	}

	/**
	 * Creates a basic semantic check engine from {@code g}, {@code rules}, {@code ruleToAltLabels}, {@code altLabelToRuleName}.
	 *
	 * @param g grammar being processed
	 * @param rules the rules
	 * @param ruleToAltLabels the rule to alt labels
	 * @param altLabelToRuleName the alt label to rule name
	 */
	BasicSemanticCheckEngine(Grammar g,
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
	 * Runs grammar for this basic semantic check engine.
	 *
	 * @param ast grammar AST to convert or walk
	 */
	void processGrammar(GrammarAST ast) {
		DirectGrammarAstWalker.visitGrammar(ast, this);
	}

	/**
	 * Runs rule for this basic semantic check engine.
	 *
	 * @param ruleAST rule AST being entered or finished
	 */
	void processRule(GrammarAST ruleAST) {
		DirectGrammarAstWalker.visitRule(ruleAST, this);
	}

	/**
	 * Records grammar.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
		checkGrammarName(ID.token);
	}

	/**
	 * Finishes prequels.
	 *
	 * @param firstPrequel first prequel construct, or {@code null} when the grammar has none
	 * @since 4.13.2.25
	 */
	@Override
	public void finishPrequels(GrammarAST firstPrequel) {
		if ( firstPrequel==null ) return;
		GrammarAST parent = (GrammarAST)firstPrequel.parent;
		List<GrammarAST> options = parent.getAllChildrenWithType(ANTLRParser.OPTIONS);
		List<GrammarAST> imports = parent.getAllChildrenWithType(ANTLRParser.IMPORT);
		List<GrammarAST> tokens = parent.getAllChildrenWithType(ANTLRParser.TOKENS_SPEC);
		checkNumPrequels(options, imports, tokens);
	}

	/**
	 * Imports grammar.
	 *
	 * @param label label AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void importGrammar(GrammarAST label, GrammarAST ID) {
		checkImport(ID.token);
	}

	/**
	 * Records rules.
	 *
	 * @param rulesNode the rules node
	 * @since 4.13.2.25
	 */
	@Override
	public void discoverRules(GrammarAST rulesNode) {
		checkNumRules(rulesNode);
	}

	/**
	 * Enters mode.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void enterMode(GrammarAST tree) {
		setNonFragmentRuleCount(0);
	}

	/**
	 * Leaves mode.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void exitMode(GrammarAST tree) {
		if (getNonFragmentRuleCount() == 0) {
			Token token = tree.getToken();
			String name = "?";
			if (tree.getChildCount() > 0) {
				name = tree.getChild(0).getText();
				if (name == null || name.isEmpty()) {
					name = "?";
				}
				token = ((GrammarAST)tree.getChild(0)).getToken();
			}
			g.tool.errMgr.grammarError(ErrorType.MODE_WITHOUT_RULES, g.fileName, token, name, g);
		}
	}

	/**
	 * Mode def.
	 *
	 * @param m the {@code GrammarAST} value
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void modeDef(GrammarAST m, GrammarAST ID) {
		if ( !g.isLexer() ) {
			g.tool.errMgr.grammarError(ErrorType.MODE_NOT_IN_LEXER, g.fileName,
									   ID.token, ID.token.getText(), g);
		}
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
							 List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns,
							 GrammarAST thrws, GrammarAST options,
							 ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block)
	{
		checkInvalidRuleDef(ID.token);
		if (actions != null) {
			for (GrammarAST a : actions) {
				if (a != null && (a.getChildCount() < 2 || !(a.getChild(1) instanceof ActionAST))) {
					GrammarAST nameAst = a.getChildCount() > 0 ? (GrammarAST) a.getChild(0) : a;
					String actionName = nameAst != null ? nameAst.getText() : "inline";
					g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, g.fileName,
						nameAst != null ? nameAst.token : a.token,
						"'@" + actionName + "' without action block is only allowed on parameterized rules");
				}
			}
		}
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
		checkInvalidRuleDef(ID.token);

		if (modifiers != null) {
			for (GrammarAST tree : modifiers) {
				if (tree.getType() == ANTLRParser.FRAGMENT) {
					inFragmentRule = true;
				}
			}
		}

		if (!inFragmentRule) {
			setNonFragmentRuleCount(getNonFragmentRuleCount() + 1);
		}
	}

	/**
	 * Sets {@code inFragmentRule}.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void exitLexerRule(GrammarAST tree) {
		inFragmentRule = false;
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
		checkInvalidRuleRef(ref.token);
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
		checkOptions((GrammarAST)ID.getAncestor(ANTLRParser.RULE), ID.token, valueAST);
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
		checkOptions((GrammarAST)ID.getAncestor(ANTLRParser.BLOCK), ID.token, valueAST);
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
		checkOptions(g.ast, ID.token, valueAST);
	}

	/**
	 * Defines token.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void defineToken(GrammarAST ID) {
		checkTokenDefinition(ID.token);
	}

	/**
	 * Enters channels spec.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void enterChannelsSpec(GrammarAST tree) {
		if (g.isParser()) {
			g.tool.errMgr.grammarError(ErrorType.CHANNELS_BLOCK_IN_PARSER_GRAMMAR, g.fileName, tree.token);
		}
		else if (g.isCombined()) {
			g.tool.errMgr.grammarError(ErrorType.CHANNELS_BLOCK_IN_COMBINED_GRAMMAR, g.fileName, tree.token);
		}
	}

	/**
	 * Handles the element option.
	 *
	 * @param elem the elem
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @since 4.13.2.25
	 */
	@Override
	public void elementOption(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		checkElementOptions(elem, ID, valueAST);
	}

	/**
	 * Finishes grammar.
	 *
	 * @param root root of the grammar AST
	 * @param ID the {@code GrammarAST} value
	 * @since 4.13.2.25
	 */
	@Override
	public void finishGrammar(GrammarRootAST root, GrammarAST ID) {
		MultiMap<String, Rule> baseContexts = new MultiMap<String, Rule>();
		for (Rule r : rules.values()) {
			GrammarAST optionAST = r.ast.getOptionAST("baseContext");

			if (r.ast.isLexerRule()) {
				if (optionAST != null) {
					Token errorToken = optionAST.getToken();
					g.tool.errMgr.grammarError(ErrorType.LEXER_RULE_CANNOT_HAVE_BASE_CONTEXT,
											   g.fileName, errorToken, r.name);
				}
				continue;
			}

			baseContexts.map(r.getBaseContext(), r);

			if (optionAST != null) {
				Rule targetRule = rules.get(r.getBaseContext());
				boolean targetSpecifiesBaseContext =
					targetRule != null
					&& targetRule.ast != null
					&& (targetRule.ast.getOptionAST("baseContext") != null
						|| !targetRule.name.equals(targetRule.getBaseContext()));

				if (targetSpecifiesBaseContext) {
					Token errorToken = optionAST.getToken();
					g.tool.errMgr.grammarError(ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE,
											   g.fileName, errorToken, r.name);
				}
			}

			if (!rules.containsKey(r.getBaseContext())) {
				Token errorToken;
				if (optionAST != null) {
					errorToken = optionAST.getToken();
				}
				else {
					errorToken = ((CommonTree)r.ast.getChild(0)).getToken();
				}

				g.tool.errMgr.grammarError(ErrorType.BASE_CONTEXT_MUST_BE_RULE_NAME,
										   g.fileName, errorToken, r.name);
			}
		}

		for (Map.Entry<String, List<Rule>> entry : baseContexts.entrySet()) {
			boolean suppressError = false;
			int altLabelCount = 0;
			int outerAltCount = 0;
			Rule firstUnlabeledRule = null;
			for (Rule rule : entry.getValue()) {
				int ruleAltCount = getRuleAltCount(rule);
				outerAltCount += ruleAltCount;
				List<GrammarAST> altLabels = ruleToAltLabels.get(rule.name);
				if (altLabels != null && !altLabels.isEmpty()) {
					if (altLabels.size() != ruleAltCount) {
						suppressError = true;
						break;
					}
					altLabelCount += altLabels.size();
				}
				else if (firstUnlabeledRule == null) {
					firstUnlabeledRule = rule;
				}
			}

			if (suppressError) {
				continue;
			}

			if (altLabelCount != 0 && altLabelCount != outerAltCount) {
				Rule errorRule = firstUnlabeledRule != null ? firstUnlabeledRule : entry.getValue().get(0);
				g.tool.errMgr.grammarError(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS_GROUP,
										   g.fileName, ((CommonTree)errorRule.ast.getChild(0)).getToken(), errorRule.name);
			}
		}
	}

	private static int getRuleAltCount(Rule rule) {
		if (rule.ast != null) {
			BlockAST blk = (BlockAST)rule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
			if (blk != null) {
				return blk.getChildCount();
			}
		}
		return rule.numberOfAlts;
	}

	/**
	 * Finishes rule.
	 *
	 * @param rule rule being transformed or checked
	 * @param ID the {@code GrammarAST} value
	 * @param block block being built or rewritten
	 * @since 4.13.2.25
	 */
	@Override
	public void finishRule(RuleAST rule, GrammarAST ID, GrammarAST block) {
		if ( rule.isLexerRule() ) return;
		BlockAST blk = (BlockAST)rule.getFirstChildWithType(ANTLRParser.BLOCK);
		int nalts = blk.getChildCount();
		GrammarAST idAST = (GrammarAST)rule.getChild(0);
		for (int i=0; i< nalts; i++) {
			AltAST altAST = (AltAST)blk.getChild(i);
			if ( altAST.altLabel!=null ) {
				String altLabel = altAST.altLabel.getText();
				Rule r = rules.get(Utils.decapitalize(altLabel));
				if ( r!=null ) {
					g.tool.errMgr.grammarError(ErrorType.ALT_LABEL_CONFLICTS_WITH_RULE,
											   g.fileName, altAST.altLabel.token,
											   altLabel,
											   r.name);
				}
				String prevRuleForLabel = altLabelToRuleName.get(altLabel);
				if (prevRuleForLabel == null) {
					continue;
				}

				String prevContextForLabel = rules.get(prevRuleForLabel).getBaseContext();
				String currentContextForLabel = rules.get(rule.getRuleName()).getBaseContext();
				if ( !prevContextForLabel.equals(currentContextForLabel) ) {
					g.tool.errMgr.grammarError(ErrorType.ALT_LABEL_REDEF,
											   g.fileName, altAST.altLabel.token,
											   altLabel,
											   rule.getRuleName(),
											   prevRuleForLabel);
				}
			}
		}
		List<GrammarAST> altLabels = ruleToAltLabels.get(rule.getRuleName());
		int numAltLabels = 0;
		if ( altLabels!=null ) numAltLabels = altLabels.size();
		if ( numAltLabels>0 && nalts != numAltLabels ) {
			g.tool.errMgr.grammarError(ErrorType.RULE_WITH_TOO_FEW_ALT_LABELS,
									   g.fileName, idAST.token, rule.getRuleName());
		}
	}

	/**
	 * Checks grammar name.
	 *
	 * @param nameToken the name token
	 */
	void checkGrammarName(Token nameToken) {
		String fullyQualifiedName = nameToken.getInputStream().getSourceName();
		if (fullyQualifiedName == null) {
			return;
		}
		String fileName = Utils.extractFileName(fullyQualifiedName);
		if ( g.originalGrammar!=null ) return;
		if ( !Utils.stripFileExtension(fileName).equals(nameToken.getText()) &&
		     !fileName.equals(Grammar.GRAMMAR_FROM_STRING_NAME)) {
			g.tool.errMgr.grammarError(ErrorType.FILE_AND_GRAMMAR_NAME_DIFFER,
									   fileName, nameToken, nameToken.getText(), fileName);
		}
	}

	/**
	 * Checks num rules.
	 *
	 * @param rulesNode the rules node
	 */
	void checkNumRules(GrammarAST rulesNode) {
		if ( rulesNode.getChildCount()==0 ) {
			GrammarAST root = (GrammarAST)rulesNode.getParent();
			GrammarAST IDNode = (GrammarAST)root.getChild(0);
			g.tool.errMgr.grammarError(ErrorType.NO_RULES, g.fileName,
					null, IDNode.getText(), g);
		}
	}

	/**
	 * Checks num prequels.
	 *
	 * @param options options block, or {@code null}
	 * @param imports the imports
	 * @param tokens the tokens
	 */
	void checkNumPrequels(List<GrammarAST> options,
						  List<GrammarAST> imports,
						  List<GrammarAST> tokens)
	{
		List<Token> secondOptionTokens = new ArrayList<Token>();
		if ( options!=null && options.size()>1 ) {
			secondOptionTokens.add(options.get(1).token);
		}
		if ( imports!=null && imports.size()>1 ) {
			secondOptionTokens.add(imports.get(1).token);
		}
		if ( tokens!=null && tokens.size()>1 ) {
			secondOptionTokens.add(tokens.get(1).token);
		}
		for (Token t : secondOptionTokens) {
			String fileName = t.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.REPEATED_PREQUEL,
									   fileName, t);
		}
	}

	/**
	 * Checks invalid rule def.
	 *
	 * @param ruleID the rule ID
	 */
	void checkInvalidRuleDef(Token ruleID) {
		String fileName = null;
		if ( ruleID.getInputStream()!=null ) {
			fileName = ruleID.getInputStream().getSourceName();
		}
		if ( g.isLexer() && Character.isLowerCase(ruleID.getText().charAt(0)) ) {
			g.tool.errMgr.grammarError(ErrorType.PARSER_RULES_NOT_ALLOWED,
									   fileName, ruleID, ruleID.getText());
		}
		if ( g.isParser() && Grammar.isTokenName(ruleID.getText()) ) {
			g.tool.errMgr.grammarError(ErrorType.LEXER_RULES_NOT_ALLOWED,
									   fileName, ruleID, ruleID.getText());
		}
	}

	/**
	 * Checks invalid rule ref.
	 *
	 * @param ruleID the rule ID
	 */
	void checkInvalidRuleRef(Token ruleID) {
		String fileName = ruleID.getInputStream().getSourceName();
		if ( g.isLexer() && Character.isLowerCase(ruleID.getText().charAt(0)) ) {
			g.tool.errMgr.grammarError(ErrorType.PARSER_RULE_REF_IN_LEXER_RULE,
									   fileName, ruleID, ruleID.getText(), currentRuleName);
		}
	}

	/**
	 * Checks token definition.
	 *
	 * @param tokenID the token ID
	 */
	void checkTokenDefinition(Token tokenID) {
		String fileName = tokenID.getInputStream().getSourceName();
		if ( !Grammar.isTokenName(tokenID.getText()) ) {
			g.tool.errMgr.grammarError(ErrorType.TOKEN_NAMES_MUST_START_UPPER,
									   fileName,
									   tokenID,
									   tokenID.getText());
		}
	}

	/**
	 * Enters lexer command.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void enterLexerCommand(GrammarAST tree) {
		checkElementIsOuterMostInSingleAlt(tree);
		if (inFragmentRule) {
			String fileName = tree.token.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.FRAGMENT_ACTION_IGNORED, fileName, tree.token, currentRuleName);
		}
	}

	/**
	 * Builds the ATN fragment for the action in alt.
	 *
	 * @param action action text or action AST
	 * @since 4.13.2.25
	 */
	@Override
	public void actionInAlt(ActionAST action) {
		if (inFragmentRule) {
			String fileName = action.token.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.FRAGMENT_ACTION_IGNORED, fileName, action.token, currentRuleName);
		}
	}

	/**
	 * Checks element is outer most in single alt.
	 *
	 * @param tree subtree the walker just entered or left
	 */
	void checkElementIsOuterMostInSingleAlt(GrammarAST tree) {
		CommonTree alt = tree.parent;
		CommonTree blk = alt.parent;
		boolean outerMostAlt = blk.parent.getType() == ANTLRParser.RULE;
		Tree rule = tree.getAncestor(ANTLRParser.RULE);
		String fileName = tree.getToken().getInputStream().getSourceName();
		if ( !outerMostAlt || blk.getChildCount()>1 ) {
			g.tool.errMgr.grammarError(ErrorType.LEXER_COMMAND_PLACEMENT_ISSUE,
									   fileName,
									   tree.getToken(),
									   rule.getChild(0).getText());
		}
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
		switch (element.getType()) {
			case ANTLRParser.TOKEN_REF:
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.RANGE:
			case ANTLRParser.SET:
			case ANTLRParser.NOT:
			case ANTLRParser.RULE_REF:
			case ANTLRParser.WILDCARD:
				return;
			default:
				String fileName = ID.token.getInputStream().getSourceName();
				g.tool.errMgr.grammarError(ErrorType.LABEL_BLOCK_NOT_A_SET, fileName, ID.token, ID.getText());
				break;
		}
	}

	/**
	 * Enters labeled lexer element.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void enterLabeledLexerElement(GrammarAST tree) {
		Token label = ((GrammarAST)tree.getChild(0)).getToken();
		g.tool.errMgr.grammarError(ErrorType.V3_LEXER_LABEL,
								   g.fileName,
								   label,
								   label.getText());
	}

	/**
	 * Enters terminal.
	 *
	 * @param tree subtree the walker just entered or left
	 * @since 4.13.2.25
	 */
	@Override
	public void enterTerminal(GrammarAST tree) {
		if ("''".equals(tree.getText())) {
			g.tool.errMgr.grammarError(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, g.fileName, tree.token, "''");
		}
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
		boolean ok = true;
		if ( parent.getType()==ANTLRParser.BLOCK ) {
			if ( g.isLexer() && !Grammar.LexerBlockOptions.contains(optionID.getText()) ) {
				g.tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION, g.fileName, optionID, optionID.getText());
				ok = false;
			}
			if ( !g.isLexer() && !Grammar.ParserBlockOptions.contains(optionID.getText()) ) {
				g.tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION, g.fileName, optionID, optionID.getText());
				ok = false;
			}
		}
		else if ( parent.getType()==ANTLRParser.RULE ) {
			boolean isLexerRule = parent instanceof RuleAST && ((RuleAST) parent).isLexerRule();
			boolean legal = isLexerRule
				? Grammar.lexerRuleOptions.contains(optionID.getText())
				: Grammar.ruleOptions.contains(optionID.getText());
			if ( !legal ) {
				g.tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION, g.fileName, optionID, optionID.getText());
				ok = false;
			}
		}
		else if ( parent.getType()==ANTLRParser.GRAMMAR && !legalGrammarOption(optionID.getText()) ) {
			g.tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION, g.fileName, optionID, optionID.getText());
			ok = false;
		}

		if ( ok ) {
			checkCaseInsensitiveOption(optionID, valueAST, parent.getType());
		}
		return ok;
	}

	private void checkCaseInsensitiveOption(Token optionID, GrammarAST valueAST, int parentType) {
		String optionName = optionID.getText();
		if (!Grammar.CASE_INSENSITIVE_OPTION_NAME.equals(optionName) || valueAST == null) {
			return;
		}
		String valueText = valueAST.getText();
		if ("true".equals(valueText) || "false".equals(valueText)) {
			boolean currentValue = Boolean.parseBoolean(valueText);
			if (parentType != ANTLRParser.GRAMMAR && grammarCaseInsensitive == currentValue) {
				g.tool.errMgr.grammarError(
					ErrorType.REDUNDANT_CASE_INSENSITIVE_LEXER_RULE_OPTION,
					g.fileName, optionID, currentValue);
			}
		}
		else {
			g.tool.errMgr.grammarError(
				ErrorType.ILLEGAL_OPTION_VALUE,
				g.fileName, valueAST.getToken(), optionName, valueText);
		}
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
		if (ID == null) {
			return false;
		}
		if (checkAssocElementOption && "assoc".equals(ID.getText()) && elem.getType() != ANTLRParser.ALT) {
			Token optionID = ID.token;
			String fileName = optionID.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.UNRECOGNIZED_ASSOC_OPTION,
									   fileName, optionID, currentRuleName);
		}

		if ( elem instanceof RuleRefAST ) {
			return checkRuleRefOptions(ID, valueAST);
		}
		if ( elem instanceof TerminalAST ) {
			if ( "text".equals(ID.getText()) ) {
				hasSoftKeywords = true;
				return SoftKeywordLowerer.validateOption(g, currentRuleName, elem, ID, valueAST);
			}
			return checkTokenOptions(ID, valueAST);
		}
		if ( elem.getType()==ANTLRParser.ACTION ) {
			return false;
		}
		if ( elem.getType()==ANTLRParser.SEMPRED ) {
			checkOptionSet(Grammar.semPredOptions, ID, valueAST);
		}
		return false;
	}

	/**
	 * Checks that an option on a rule reference is legal.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @return {@code true} when the rule-reference option is legal
	 */
	boolean checkRuleRefOptions(GrammarAST ID, GrammarAST valueAST) {
		return checkOptionSet(Grammar.ruleRefOptions, ID, valueAST);
	}

	/**
	 * Checks that an option on a token reference is legal.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param valueAST the value AST
	 * @return {@code true} when the token option is legal
	 */
	boolean checkTokenOptions(GrammarAST ID, GrammarAST valueAST) {
		return checkOptionSet(Grammar.tokenOptions, ID, valueAST);
	}

	private boolean checkOptionSet(Set<String> allowed, GrammarAST ID, GrammarAST valueAST) {
		Token optionID = ID.token;
		String fileName = optionID.getInputStream().getSourceName();
		if ( valueAST!=null && !allowed.contains(optionID.getText()) ) {
			g.tool.errMgr.grammarError(ErrorType.ILLEGAL_OPTION,
									   fileName, optionID, optionID.getText());
			return false;
		}
		return true;
	}

	/**
	 * Returns whether {@code key} is a legal grammar-level option.
	 *
	 * @param key key to look up
	 * @return {@code true} when {@code key} is a legal grammar option
	 */
	boolean legalGrammarOption(String key) {
		switch ( g.getType() ) {
			case ANTLRParser.LEXER :
				return Grammar.lexerOptions.contains(key);
			case ANTLRParser.PARSER :
				return Grammar.parserOptions.contains(key);
			default :
				return Grammar.parserOptions.contains(key) || Grammar.lexerOptions.contains(key);
		}
	}

	/**
	 * Checks import.
	 *
	 * @param importID the import ID
	 */
	void checkImport(Token importID) {
		Grammar delegate = g.getImportedGrammar(importID.getText());
		if ( delegate==null ) return;
		if ( !isValidImport(delegate.getType(), g.getType()) ) {
			g.tool.errMgr.grammarError(ErrorType.INVALID_IMPORT,
									   g.fileName, importID, g, delegate);
		}
		if ( g.isCombined() &&
			 (delegate.name.equals(g.name+Grammar.getGrammarTypeToFileNameSuffix(ANTLRParser.LEXER))||
			  delegate.name.equals(g.name+Grammar.getGrammarTypeToFileNameSuffix(ANTLRParser.PARSER))) )
		{
			g.tool.errMgr.grammarError(ErrorType.IMPORT_NAME_CLASH,
									   g.fileName, importID, g, delegate);
		}
	}
}
