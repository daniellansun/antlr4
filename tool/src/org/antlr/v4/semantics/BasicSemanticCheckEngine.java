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

import java.io.File;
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
	static final int[] DEFAULT_IMPORT_PAIRS = {
		ANTLRParser.LEXER, ANTLRParser.LEXER,
		ANTLRParser.LEXER, ANTLRParser.COMBINED,
		ANTLRParser.PARSER, ANTLRParser.PARSER,
		ANTLRParser.PARSER, ANTLRParser.COMBINED,
		ANTLRParser.COMBINED, ANTLRParser.COMBINED
	};

	interface ImportTypesSupplier {
		Map<Integer, List<Integer>> get();
	}

	static volatile ImportTypesSupplier externalImportTypes;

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

	final Grammar g;
	final OrderedHashMap<String, Rule> rules;
	final Map<String, List<GrammarAST>> ruleToAltLabels;
	final Map<String, String> altLabelToRuleName;
	boolean checkAssocElementOption = true;
	private int nonFragmentRuleCount;
	private boolean inFragmentRule;
	private final boolean grammarCaseInsensitive;

	int getNonFragmentRuleCount() {
		return nonFragmentRuleCount;
	}

	void setNonFragmentRuleCount(int count) {
		this.nonFragmentRuleCount = count;
	}

	BasicSemanticCheckEngine(Grammar g, RuleCollectorData data) {
		this(g, data.rules, data.ruleToAltLabels, data.altLabelToRuleName);
	}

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

	void processGrammar(GrammarAST ast) {
		DirectGrammarAstWalker.visitGrammar(ast, this);
	}

	void processRule(GrammarAST ruleAST) {
		DirectGrammarAstWalker.visitRule(ruleAST, this);
	}

	@Override
	public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
		checkGrammarName(ID.token);
	}

	@Override
	public void finishPrequels(GrammarAST firstPrequel) {
		if ( firstPrequel==null ) return;
		GrammarAST parent = (GrammarAST)firstPrequel.parent;
		List<GrammarAST> options = parent.getAllChildrenWithType(ANTLRParser.OPTIONS);
		List<GrammarAST> imports = parent.getAllChildrenWithType(ANTLRParser.IMPORT);
		List<GrammarAST> tokens = parent.getAllChildrenWithType(ANTLRParser.TOKENS_SPEC);
		checkNumPrequels(options, imports, tokens);
	}

	@Override
	public void importGrammar(GrammarAST label, GrammarAST ID) {
		checkImport(ID.token);
	}

	@Override
	public void discoverRules(GrammarAST rulesNode) {
		checkNumRules(rulesNode);
	}

	@Override
	public void enterMode(GrammarAST tree) {
		setNonFragmentRuleCount(0);
	}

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

	@Override
	public void modeDef(GrammarAST m, GrammarAST ID) {
		if ( !g.isLexer() ) {
			g.tool.errMgr.grammarError(ErrorType.MODE_NOT_IN_LEXER, g.fileName,
									   ID.token, ID.token.getText(), g);
		}
	}

	@Override
	public void discoverRule(RuleAST rule, GrammarAST ID,
							 List<GrammarAST> modifiers,
							 ActionAST arg, ActionAST returns,
							 GrammarAST thrws, GrammarAST options,
							 ActionAST locals,
							 List<GrammarAST> actions, GrammarAST block)
	{
		checkInvalidRuleDef(ID.token);
	}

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

	@Override
	public void exitLexerRule(GrammarAST tree) {
		inFragmentRule = false;
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		checkInvalidRuleRef(ref.token);
	}

	@Override
	public void ruleOption(GrammarAST ID, GrammarAST valueAST) {
		checkOptions((GrammarAST)ID.getAncestor(ANTLRParser.RULE), ID.token, valueAST);
	}

	@Override
	public void blockOption(GrammarAST ID, GrammarAST valueAST) {
		checkOptions((GrammarAST)ID.getAncestor(ANTLRParser.BLOCK), ID.token, valueAST);
	}

	@Override
	public void grammarOption(GrammarAST ID, GrammarAST valueAST) {
		checkOptions(g.ast, ID.token, valueAST);
	}

	@Override
	public void defineToken(GrammarAST ID) {
		checkTokenDefinition(ID.token);
	}

	@Override
	public void enterChannelsSpec(GrammarAST tree) {
		if (g.isParser()) {
			g.tool.errMgr.grammarError(ErrorType.CHANNELS_BLOCK_IN_PARSER_GRAMMAR, g.fileName, tree.token);
		}
		else if (g.isCombined()) {
			g.tool.errMgr.grammarError(ErrorType.CHANNELS_BLOCK_IN_COMBINED_GRAMMAR, g.fileName, tree.token);
		}
	}

	@Override
	public void elementOption(GrammarASTWithOptions elem, GrammarAST ID, GrammarAST valueAST) {
		checkElementOptions(elem, ID, valueAST);
	}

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

	void checkGrammarName(Token nameToken) {
		String fullyQualifiedName = nameToken.getInputStream().getSourceName();
		if (fullyQualifiedName == null) {
			return;
		}
		File f = new File(fullyQualifiedName);
		String fileName = f.getName();
		if ( g.originalGrammar!=null ) return;
		if ( !Utils.stripFileExtension(fileName).equals(nameToken.getText()) &&
		     !fileName.equals(Grammar.GRAMMAR_FROM_STRING_NAME)) {
			g.tool.errMgr.grammarError(ErrorType.FILE_AND_GRAMMAR_NAME_DIFFER,
									   fileName, nameToken, nameToken.getText(), fileName);
		}
	}

	void checkNumRules(GrammarAST rulesNode) {
		if ( rulesNode.getChildCount()==0 ) {
			GrammarAST root = (GrammarAST)rulesNode.getParent();
			GrammarAST IDNode = (GrammarAST)root.getChild(0);
			g.tool.errMgr.grammarError(ErrorType.NO_RULES, g.fileName,
					null, IDNode.getText(), g);
		}
	}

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

	void checkInvalidRuleRef(Token ruleID) {
		String fileName = ruleID.getInputStream().getSourceName();
		if ( g.isLexer() && Character.isLowerCase(ruleID.getText().charAt(0)) ) {
			g.tool.errMgr.grammarError(ErrorType.PARSER_RULE_REF_IN_LEXER_RULE,
									   fileName, ruleID, ruleID.getText(), currentRuleName);
		}
	}

	void checkTokenDefinition(Token tokenID) {
		String fileName = tokenID.getInputStream().getSourceName();
		if ( !Grammar.isTokenName(tokenID.getText()) ) {
			g.tool.errMgr.grammarError(ErrorType.TOKEN_NAMES_MUST_START_UPPER,
									   fileName,
									   tokenID,
									   tokenID.getText());
		}
	}

	@Override
	public void enterLexerCommand(GrammarAST tree) {
		checkElementIsOuterMostInSingleAlt(tree);
		if (inFragmentRule) {
			String fileName = tree.token.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.FRAGMENT_ACTION_IGNORED, fileName, tree.token, currentRuleName);
		}
	}

	@Override
	public void actionInAlt(ActionAST action) {
		if (inFragmentRule) {
			String fileName = action.token.getInputStream().getSourceName();
			g.tool.errMgr.grammarError(ErrorType.FRAGMENT_ACTION_IGNORED, fileName, action.token, currentRuleName);
		}
	}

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

	@Override
	public void enterLabeledLexerElement(GrammarAST tree) {
		Token label = ((GrammarAST)tree.getChild(0)).getToken();
		g.tool.errMgr.grammarError(ErrorType.V3_LEXER_LABEL,
								   g.fileName,
								   label,
								   label.getText());
	}

	@Override
	public void enterTerminal(GrammarAST tree) {
		if ("''".equals(tree.getText())) {
			g.tool.errMgr.grammarError(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, g.fileName, tree.token, "''");
		}
	}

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

	boolean checkRuleRefOptions(GrammarAST ID, GrammarAST valueAST) {
		return checkOptionSet(Grammar.ruleRefOptions, ID, valueAST);
	}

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
