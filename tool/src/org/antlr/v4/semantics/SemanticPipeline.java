/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.analysis.DirectLeftRecursiveRuleAnalyzer;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.analysis.LeftRecursiveRuleTransformer;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Do as much semantic checking as we can and fill in grammar
 *  with rules, actions, and token definitions.
 *  The only side effects are in the grammar passed to process().
 *  We consume a bunch of memory here while we build up data structures
 *  to perform checking, but all of it goes away after this pipeline object
 *  gets garbage collected.
 *
 *  After this pipeline finishes, we can be sure that the grammar
 *  is syntactically correct and that it's semantically correct enough for us
 *  to attempt grammar analysis. We have assigned all token types.
 *  Note that imported grammars bring in token and rule definitions
 *  but only the root grammar and any implicitly created lexer grammar
 *  get their token definitions filled up. We are treating the
 *  imported grammars like includes.
 *
 *  The semantic pipeline works on root grammars (those that do the importing,
 *  if any). Upon entry to the semantic pipeline, all imported grammars
 *  should have been loaded into delegate grammar objects with their
 *  ASTs created.  The pipeline does the BasicSemanticChecks on the
 *  imported grammar before collecting symbols. We cannot perform the
 *  simple checks such as undefined rule until we have collected all
 *  tokens and rules from the imported grammars into a single collection.
 */
public class SemanticPipeline {
	/**
	 * G of this semantic pipeline.
	 */
	public Grammar g;

	/**
	 * {@code true} if any terminal in {@link #g} declares a {@code text}
	 * soft-keyword option.
	 *
	 * @since 4.13.2.25
	 */
	public boolean hasSoftKeywords;

	/**
	 * Creates a semantic pipeline from {@code g}.
	 *
	 * @param g grammar being processed
	 */
	public SemanticPipeline(Grammar g) {
		this.g = g;
	}

	/**
	 * Runs this pass.
	 */
	public void process() {
		if ( g.ast==null ) return;
		// Errors that belong to another file must not skip this grammar's
		// action-reference pass.
		final int errorsAtStart = g.tool.getNumErrors();

		// COLLECT RULE OBJECTS
		RuleCollectorData ruleCollector = collectRules(g, g.ast);

		// CLONE RULE ASTs FOR CONTEXT REFERENCE (only parser grammars generate rule contexts,
		// and only left-recursive or left-factored rules mutate rule.ast after this point)
		boolean anyLeftFactored = hasLeftFactoredRule(ruleCollector.rules.values());
		if ( !g.isLexer() ) {
			for (Rule rule : ruleCollector.rules.values()) {
				List<RuleAST> list = org.antlr.v4.misc.Utils.getOrCreateList(g.contextASTs, rule.getBaseContext());
				RuleAST ctxAst = (anyLeftFactored
						|| DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(rule.ast, rule.name))
					? (RuleAST)rule.ast.dupTree()
					: rule.ast;
				list.add(ctxAst);
			}
		}

		// DO BASIC / EASY SEMANTIC CHECKS
		int prevErrors = g.tool.errMgr.getNumErrors();
		hasSoftKeywords = runBasicSemanticChecks(g, ruleCollector);
		if ( g.tool.errMgr.getNumErrors()>prevErrors ) return;

		// TRANSFORM LEFT-RECURSIVE RULES (parser grammars only)
		if ( !g.isLexer() ) {
			prevErrors = g.tool.errMgr.getNumErrors();
			LeftRecursiveRuleTransformer lrtrans =
				new LeftRecursiveRuleTransformer(g.ast, ruleCollector.rules.values(), g);
			lrtrans.translateLeftRecursiveRules();

			// don't continue if we got errors during left-recursion elimination
			if ( g.tool.errMgr.getNumErrors()>prevErrors ) {
				return;
			}
		}

		// AUTO LEFT FACTORING (skip transformer classload and JUL initialization when unused)
		if (anyLeftFactored) {
			LeftFactoringRuleTransformer lftrans = new LeftFactoringRuleTransformer(g.ast, ruleCollector.rules, g);
			lftrans.translateLeftFactoredRules();
		}

		// STORE RULES IN GRAMMAR
		for (Rule r : ruleCollector.rules.values()) {
			g.defineRule(r);
		}

		// COLLECT SYMBOLS: RULES, ACTIONS, TERMINALS, ...
		SymbolCollectorData collector = collectSymbols(g, g.ast);

		// CHECK FOR SYMBOL COLLISIONS
		SymbolChecks symcheck = new SymbolChecks(g, collector);
		symcheck.process(); // side-effect: strip away redef'd rules.

		for (GrammarAST a : collector.namedActions) {
			g.defineAction(a);
		}

		// LINK (outermost) ALT NODES WITH Alternatives
		for (Rule r : g.rules.values()) {
			for (int i=1; i<=r.numberOfAlts; i++) {
				r.alt[i].ast.alt = r.alt[i];
			}
		}

		// ASSIGN TOKEN TYPES
		g.importTokensFromTokensFile();
		if ( g.isLexer() ) {
			assignLexerTokenTypes(g, collector.tokensDefs);
		}
		else {
			assignTokenTypes(g, collector.tokensDefs,
							 collector.tokenIDRefs, collector.terminals);
		}

		symcheck.checkForModeConflicts(g);
		symcheck.checkForUnreachableTokens(g);

		assignChannelTypes(g, collector.channelDefs);

		// CHECK RULE REFS NOW (that we've defined rules in grammar)
		symcheck.checkRuleArgs(g, collector.rulerefs);
		identifyStartRules(collector.rulerefs);
		symcheck.checkForQualifiedRuleIssues(g, collector.qualifiedRulerefs);

		// don't continue if this grammar got symbol errors
		if ( g.tool.getNumErrors()>errorsAtStart ) return;

		// CHECK ATTRIBUTE EXPRESSIONS FOR SEMANTIC VALIDITY (skip classloads when no action/pred contains '$')
		if ( hasAnyDollarAction(g) ) {
			AttributeChecks.checkAllAttributeExpressions(g);
			UseDefAnalyzer.trackTokenRuleRefsInActions(g);
		}
	}

	private static boolean hasDollar(ActionAST a) {
		if ( a == null || a.token == null ) {
			return false;
		}
		String text = a.token.getText();
		return text != null && text.indexOf('$') >= 0;
	}

	private static boolean hasAnyDollarAction(Grammar g) {
		for (ActionAST a : g.namedActions.values()) {
			if ( hasDollar(a) ) {
				return true;
			}
		}
		for (Rule r : g.rules.values()) {
			if ( ruleHasDollarAction(r) ) {
				return true;
			}
		}
		return false;
	}

	private static boolean ruleHasDollarAction(Rule r) {
		if ( hasDollar(r.finallyAction) ) {
			return true;
		}
		for (ActionAST a : r.namedActions.values()) {
			if ( hasDollar(a) ) {
				return true;
			}
		}
		for (int i = 1; i <= r.numberOfAlts; i++) {
			for (ActionAST a : r.alt[i].actions) {
				if ( hasDollar(a) ) {
					return true;
				}
			}
		}
		for (GrammarAST e : r.exceptions) {
			if ( hasDollar((ActionAST) e.getChild(1)) ) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Runs rule collection and basic semantic checks (with {@code assoc}
	 * element-option verification disabled) on a freshly rewritten
	 * left-recursive {@link RuleAST} without classloading
	 * {@link org.antlr.v4.parse.GrammarTreeVisitor}.
	 *
	 * @param g owning grammar
	 * @param ruleAST transformed rule AST to validate
	 * @since 4.13.2.25
	 */
	public static void checkTransformedRule(Grammar g, RuleAST ruleAST) {
		try {
			RuleCollectorData ruleCollector = new RuleCollectorData(g);
			ruleCollector.processRule(ruleAST);
			BasicSemanticCheckEngine basics = new BasicSemanticCheckEngine(g, ruleCollector);
			basics.checkAssocElementOption = false;
			basics.processRule(ruleAST);
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			LegacySemanticFallback.checkTransformedRule(g, ruleAST);
		}
	}

	private static RuleCollectorData collectRules(Grammar g, GrammarAST ast) {
		try {
			RuleCollectorData data = new RuleCollectorData(g);
			data.processGrammar(ast);
			return data;
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacySemanticFallback.collectRules(g, ast);
		}
	}

	private static boolean runBasicSemanticChecks(Grammar g, RuleCollectorData ruleCollector) {
		try {
			BasicSemanticCheckEngine basics = new BasicSemanticCheckEngine(g, ruleCollector);
			basics.processGrammar(g.ast);
			return basics.hasSoftKeywords;
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacySemanticFallback.checkBasicSemantics(g, ruleCollector);
		}
	}

	private static SymbolCollectorData collectSymbols(Grammar g, GrammarAST ast) {
		try {
			SymbolCollectorData data = new SymbolCollectorData(g);
			data.processGrammar(ast);
			return data;
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacySemanticFallback.collectSymbols(g, ast);
		}
	}

	private static boolean hasLeftFactoredRule(Collection<Rule> rules) {
		for (Rule r : rules) {
			if (!Grammar.isTokenName(r.name)
				&& r.namedActions.get(LeftFactoringRuleTransformer.LEFTFACTOR) instanceof ActionAST) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Identify start rules.
	 *
	 * @param collector the collector
	 */
	void identifyStartRules(SymbolCollector collector) {
		identifyStartRules(collector.rulerefs);
	}

	private void identifyStartRules(List<GrammarAST> rulerefs) {
		for (GrammarAST ref : rulerefs) {
			String ruleName = ref.getText();
			Rule r = g.getRule(ruleName);
			if ( r!=null ) r.isStartRule = false;
		}
	}

	/**
	 * Assigns lexer token types.
	 *
	 * @param g grammar being processed
	 * @param tokensDefs the tokens defs
	 */
	void assignLexerTokenTypes(Grammar g, List<GrammarAST> tokensDefs) {
		Grammar G = g.getOutermostGrammar(); // put in root, even if imported
		for (GrammarAST def : tokensDefs) {
			// tokens { id (',' id)* } so must check IDs not TOKEN_REF
			if ( Grammar.isTokenName(def.getText()) ) {
				G.defineTokenName(def.getText());
			}
		}

		/* Define token types for nonfragment rules which do not include a 'type(...)'
		 * or 'more' lexer command.
		 */
		for (Rule r : g.rules.values()) {
			if ( !r.isFragment() && !hasTypeOrMoreCommand(r) ) {
				G.defineTokenName(r.name);
			}
		}

		// FOR ALL X : 'xxx'; RULES, DEFINE 'xxx' AS TYPE X
		List<Tuple2<GrammarAST,GrammarAST>> litAliases = Grammar.getStringLiteralAliasesFromLexerRules(g.ast);
		Set<String> conflictingLiterals = new HashSet<String>();
		if ( litAliases!=null ) {
			for (Tuple2<GrammarAST,GrammarAST> pair : litAliases) {
				GrammarAST nameAST = pair.getItem1();
				GrammarAST litAST = pair.getItem2();
				if ( !G.stringLiteralToTypeMap.containsKey(litAST.getText()) ) {
					G.defineTokenAlias(nameAST.getText(), litAST.getText());
				}
				else {
					// oops two literal defs in two rules (within or across modes).
					conflictingLiterals.add(litAST.getText());
				}
			}
			for (String lit : conflictingLiterals) {
				// Remove literal if repeated across rules so it's not
				// found by parser grammar.
				Integer value = G.stringLiteralToTypeMap.remove(lit);
				if (value != null && value > 0 && value < G.typeToStringLiteralList.size() && lit.equals(G.typeToStringLiteralList.get(value))) {
					G.typeToStringLiteralList.set(value, null);
				}
			}
		}

	}

	/**
	 * True only when every outermost alternative uses {@code -> type} or
	 * {@code more}. {@code skip} still receives a token type, matching the
	 * historical numbering of generated token constants.
	 *
	 * @param r rule being checked
	 * @return {@code true} when type or more command is present
	 */
	boolean hasTypeOrMoreCommand(@NotNull Rule r) {
		GrammarAST ast = r.ast;
		if (ast == null) {
			return false;
		}

		GrammarAST block = null;
		for (int i = 0; i < ast.getChildCount(); i++) {
			GrammarAST child = (GrammarAST) ast.getChild(i);
			if (child.getType() == ANTLRParser.BLOCK) {
				block = child;
				break;
			}
		}
		if (block == null) {
			return false;
		}

		boolean sawAlt = false;
		for (int i = 0; i < block.getChildCount(); i++) {
			GrammarAST child = (GrammarAST) block.getChild(i);
			if (child.getType() != ANTLRParser.ALT && child.getType() != ANTLRParser.LEXER_ALT_ACTION) {
				continue;
			}
			sawAlt = true;
			if (!altSuppressesRuleTokenType(child)) {
				return false;
			}
		}
		return sawAlt;
	}

	private static boolean altSuppressesRuleTokenType(GrammarAST alt) {
		if (alt.getType() != ANTLRParser.LEXER_ALT_ACTION) {
			return false;
		}
		for (int i = 1; i < alt.getChildCount(); i++) {
			GrammarAST node = (GrammarAST) alt.getChild(i);
			if (node.getType() == ANTLRParser.LEXER_ACTION_CALL) {
				String cmd = node.getChild(0).getText();
				if ("type".equals(cmd) || "more".equals(cmd)) {
					return true;
				}
			}
			else if ("more".equals(node.getText())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Assigns token types.
	 *
	 * @param g grammar being processed
	 * @param tokensDefs the tokens defs
	 * @param tokenIDs the token I ds
	 * @param terminals the terminals
	 */
	void assignTokenTypes(Grammar g, List<GrammarAST> tokensDefs,
						  List<GrammarAST> tokenIDs, List<GrammarAST> terminals)
	{
		//Grammar G = g.getOutermostGrammar(); // put in root, even if imported

		// create token types for tokens { A, B, C } ALIASES
		for (GrammarAST alias : tokensDefs) {
			if (g.getTokenType(alias.getText()) != Token.INVALID_TYPE) {
				g.tool.errMgr.grammarError(ErrorType.TOKEN_NAME_REASSIGNMENT, g.fileName, alias.token, alias.getText());
			}

			g.defineTokenName(alias.getText());
		}

		// DEFINE TOKEN TYPES FOR TOKEN REFS LIKE ID, INT
		for (GrammarAST idAST : tokenIDs) {
			if (g.getTokenType(idAST.getText()) == Token.INVALID_TYPE) {
				g.tool.errMgr.grammarError(ErrorType.IMPLICIT_TOKEN_DEFINITION, g.fileName, idAST.token, idAST.getText());
			}

			g.defineTokenName(idAST.getText());
		}

		// VERIFY TOKEN TYPES FOR STRING LITERAL REFS LIKE 'while', ';'
		for (GrammarAST termAST : terminals) {
			if (termAST.getType() != ANTLRParser.STRING_LITERAL) {
				continue;
			}

			if (g.getTokenType(termAST.getText()) == Token.INVALID_TYPE) {
				g.tool.errMgr.grammarError(ErrorType.IMPLICIT_STRING_DEFINITION, g.fileName, termAST.token, termAST.getText());
			}
		}

		if (g.tool.log) {
			g.tool.log("semantics", "tokens=" + g.tokenNameToTypeMap);
			g.tool.log("semantics", "strings=" + g.stringLiteralToTypeMap);
		}
	}

	/**
	 * Assign constant values to custom channels defined in a grammar.
	 *
	 * @param g The grammar.
	 * @param channelDefs A collection of AST nodes defining individual channels
	 * within a {@code channels{}} block in the grammar.
	 */
	void assignChannelTypes(Grammar g, List<GrammarAST> channelDefs) {
		Grammar outermost = g.getOutermostGrammar();
		for (GrammarAST channel : channelDefs) {
			String channelName = channel.getText();

			// Channel names can't alias tokens or modes, because constant
			// values are also assigned to them and the ->channel(NAME) lexer
			// command does not distinguish between the various ways a constant
			// can be declared. This method does not verify that channels do not
			// alias rules, because rule names are not associated with constant
			// values in ANTLR grammar semantics.

			if (g.getTokenType(channelName) != Token.INVALID_TYPE) {
				g.tool.errMgr.grammarError(ErrorType.CHANNEL_CONFLICTS_WITH_TOKEN, g.fileName, channel.token, channelName);
			}

			if (LexerATNFactory.COMMON_CONSTANTS.containsKey(channelName)) {
				g.tool.errMgr.grammarError(ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS, g.fileName, channel.token, channelName);
			}

			if (outermost instanceof LexerGrammar) {
				LexerGrammar lexerGrammar = (LexerGrammar)outermost;
				if (lexerGrammar.modes.containsKey(channelName)) {
					g.tool.errMgr.grammarError(ErrorType.CHANNEL_CONFLICTS_WITH_MODE, g.fileName, channel.token, channelName);
				}
			}

			outermost.defineChannelName(channel.getText());
		}
	}
}
