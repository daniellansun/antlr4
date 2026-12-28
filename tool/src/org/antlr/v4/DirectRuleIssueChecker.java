/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Direct AST checker for rule redefinitions and undefined rule references in
 * {@link Tool#checkForRuleIssues}, replacing the anonymous
 * {@link GrammarTreeVisitor} subclass without classloading ANTLR 3's 57-class
 * visitor hierarchy on valid grammar trees.
 */
final class DirectRuleIssueChecker {
	private DirectRuleIssueChecker() {
	}

	/**
	 * Checks {@code g} for redefined rules and undefined or illegal rule references.
	 *
	 * @param g grammar being processed
	 * @param errMgr tool error manager for undefined-reference diagnostics
	 * @return {@code true} when any redefinition or undefined/illegal reference was found
	 */
	static boolean checkForRuleIssues(final Grammar g, final ErrorManager errMgr) {
		GrammarAST rulesNode = (GrammarAST) g.ast.getFirstChildWithType(ANTLRParser.RULES);
		List<GrammarAST> rules = new ArrayList<GrammarAST>(rulesNode.getAllChildrenWithType(ANTLRParser.RULE));
		for (GrammarAST mode : g.ast.getAllChildrenWithType(ANTLRParser.MODE)) {
			rules.addAll(mode.getAllChildrenWithType(ANTLRParser.RULE));
		}

		boolean redefinition = false;
		final Map<String, RuleAST> ruleToAST = new HashMap<String, RuleAST>();
		for (GrammarAST r : rules) {
			RuleAST ruleAST = (RuleAST) r;
			GrammarAST idNode = (GrammarAST) ruleAST.getChild(0);
			String ruleName = idNode.getText();
			RuleAST prev = ruleToAST.get(ruleName);
			if (prev != null) {
				GrammarAST prevChild = (GrammarAST) prev.getChild(0);
				g.tool.errMgr.grammarError(ErrorType.RULE_REDEFINITION,
										   g.fileName,
										   idNode.getToken(),
										   ruleName,
										   prevChild.getToken().getLine());
				redefinition = true;
				continue;
			}
			ruleToAST.put(ruleName, ruleAST);
		}

		boolean badref = hasUndefinedRefs(g, ruleToAST, errMgr);
		return redefinition || badref;
	}

	/**
	 * Reports undefined rule references and parser-rule references inside lexer rules. Returns {@code true} when any such reference was found.
	 *
	 * @param g grammar being processed
	 * @param ruleToAST map from rule name to the rule AST
	 * @param errMgr error manager that receives diagnostics
	 * @return {@code true} when any such reference was found
	 */
	static boolean hasUndefinedRefs(final Grammar g,
									final Map<String, RuleAST> ruleToAST,
									final ErrorManager errMgr)
	{
		final boolean[] badref = new boolean[] { false };
		DirectGrammarAstHandler checker = new DirectGrammarAstHandler() {
			@Override
			public void tokenRef(TerminalAST ref) {
				if (checkTokenRef(g, ruleToAST, errMgr, ref, currentRuleName)) {
					badref[0] = true;
				}
			}

			@Override
			public void ruleRef(GrammarAST ref, ActionAST arg) {
				if (checkRuleRef(ruleToAST, errMgr, ref, currentRuleName)) {
					badref[0] = true;
				}
			}
		};
		try {
			DirectGrammarAstWalker.visitGrammar(g.ast, checker);
			return badref[0];
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacyFallback.check(g, ruleToAST, errMgr);
		}
	}

	/**
	 * Checks a token reference in a lexer rule, ignoring {@code EOF}. Returns {@code true} when the reference is illegal.
	 *
	 * @param g grammar being processed
	 * @param ruleToAST map from rule name to the rule AST
	 * @param errMgr error manager that receives diagnostics
	 * @param ref referencing AST node
	 * @param currentRuleName name of the rule that contains the reference
	 * @return {@code true} when the reference is illegal
	 */
	static boolean checkTokenRef(Grammar g,
								 Map<String, RuleAST> ruleToAST,
								 ErrorManager errMgr,
								 TerminalAST ref,
								 String currentRuleName)
	{
		return !"EOF".equals(ref.getText())
			&& g.isLexer()
			&& checkRuleRef(ruleToAST, errMgr, ref, currentRuleName);
	}

	/**
	 * Reports a parser-rule reference used from a lexer rule, or a reference to a rule that was never defined.
	 *
	 * @param ruleToAST map from rule name to the rule AST
	 * @param errMgr error manager that receives diagnostics
	 * @param ref referencing AST node
	 * @param currentRuleName name of the rule that contains the reference
	 * @return {@code true} when the reference is reported
	 */
	static boolean checkRuleRef(Map<String, RuleAST> ruleToAST,
								ErrorManager errMgr,
								GrammarAST ref,
								String currentRuleName)
	{
		RuleAST ruleAST = ruleToAST.get(ref.getText());
		String fileName = ref.getToken().getInputStream().getSourceName();
		if (Character.isUpperCase(currentRuleName.charAt(0))
				&& Character.isLowerCase(ref.getText().charAt(0))) {
			errMgr.grammarError(ErrorType.PARSER_RULE_REF_IN_LEXER_RULE,
								fileName, ref.getToken(), ref.getText(), currentRuleName);
			return true;
		}
		if (ruleAST == null) {
			errMgr.grammarError(ErrorType.UNDEFINED_RULE_REF,
								fileName, ref.token, ref.getText());
			return true;
		}
		return false;
	}

	private static final class LegacyFallback {
		/**
		 * Runs the undefined-reference check with the legacy tree visitor.
		 *
		 * @param g grammar being processed
		 * @param ruleToAST map from rule name to the rule AST
		 * @param errMgr error manager that receives diagnostics
		 * @return {@code true} when an undefined or illegal rule reference is found
		 */
		static boolean check(final Grammar g,
							 final Map<String, RuleAST> ruleToAST,
							 final ErrorManager errMgr)
		{
			final boolean[] badref = new boolean[] { false };
			GrammarTreeVisitor chk = new GrammarTreeVisitor() {
				@Override
				public void tokenRef(TerminalAST ref) {
					if (checkTokenRef(g, ruleToAST, errMgr, ref, currentRuleName)) {
						badref[0] = true;
					}
				}

				@Override
				public void ruleRef(GrammarAST ref, ActionAST arg) {
					if (checkRuleRef(ruleToAST, errMgr, ref, currentRuleName)) {
						badref[0] = true;
					}
				}

				@Override
				public ErrorManager getErrorManager() {
					return errMgr;
				}
			};
			chk.visitGrammar(g.ast);
			return badref[0];
		}
	}
}
